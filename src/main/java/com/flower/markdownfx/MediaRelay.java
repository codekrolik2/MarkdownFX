package com.flower.markdownfx;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * Passes localhost media to JavaFX's {@code MediaPlayer}, never to WebView, which may load no media at all. Listens on
 * {@code 127.0.0.1}, on a port the system picks, from the first playback until the last has ended; nothing in any page
 * names it. Each playback has its own unguessable address, which stops working when the playback ends.
 *
 * <p>Upstream, the same rules as for images and Markdown: loopback hosts only, no redirects, no proxy, status 200 or
 * 206, and only audio and video types. Range requests are passed on, so seeking works; a HEAD answer carries the
 * server's {@code Content-Length} when it gives one, which the player needs. Each request from the player can be let go
 * of from the moment it arrives: while waiting for the server's answer, reading it, or asking again. What's sent is paced by {@link MediaPacing}. A server that sends
 * nothing for the stall timeout, while the relay is waiting for it, fails the transfer; time the relay holds back on
 * purpose doesn't count. If the server drops the connection, say during a long pause, the relay asks again from where
 * it was, once or twice, if the server takes ranges.
 */
final class MediaRelay {
  /** The only content types played: never a generic one, as nothing would check what it really is. */
  static final Set<String> TYPES =
      Set.of(
          "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/mpeg", "audio/mp3", "audio/mp4",
          "audio/x-m4a", "audio/m4a", "audio/aac", "audio/aiff", "audio/x-aiff", "video/mp4", "video/x-m4v");

  static final Duration STALL_TIMEOUT = Duration.ofSeconds(30);
  private static final int CHUNK = 64 * 1024;
  private static final int RECONNECTS = 2;
  private static final long HOLD_NANOS = 100_000_000L;
  private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
  private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)");
  private static final SecureRandom RANDOM = new SecureRandom();

  private static final ExecutorService EXCHANGES =
      Executors.newCachedThreadPool(
          task -> {
            Thread thread = new Thread(task, "markdownfx-relay");
            thread.setDaemon(true);
            return thread;
          });

  private static final ScheduledExecutorService WATCH =
      Executors.newSingleThreadScheduledExecutor(
          task -> {
            Thread thread = new Thread(task, "markdownfx-relay-watch");
            thread.setDaemon(true);
            return thread;
          });

  private static @Nullable MediaRelay running;

  /** Told about each transfer of a playback, on a relay thread: quickly, and without calling back. */
  interface Events {
    void transfer(long id, ResourceEvent.Phase phase, @Nullable String reason, long bytes);
  }

  /** One playback's access to one localhost address: its own token, until revoked. */
  static final class Ticket {
    private final MediaRelay relay;
    private final String token;
    private final String name;
    final URI upstream;
    final MediaPacing.Player player;
    final MediaPacing.Settings settings;
    final Duration stallTimeout;
    final Events events;
    /** The media's length, once a response has said it; -1 until then. */
    volatile long totalBytes = -1;
    private volatile boolean revoked;
    private final Map<Long, Runnable> open = new ConcurrentHashMap<>();

    private Ticket(MediaRelay relay, String token, String name, URI upstream, MediaPacing.Player player,
        MediaPacing.Settings settings, Duration stallTimeout, Events events) {
      this.relay = relay;
      this.token = token;
      this.name = name;
      this.upstream = upstream;
      this.player = player;
      this.settings = settings;
      this.stallTimeout = stallTimeout;
      this.events = events;
    }

    /** Where the player reads it. */
    URI address() {
      return URI.create("http://127.0.0.1:" + relay.port + "/" + token + "/" + name);
    }

    /** Ends every transfer in flight; the address keeps working, for the player to read again. */
    void closeStreams() {
      for (Runnable close : open.values()) {
        close.run();
      }
    }

    /** Ends every transfer in flight, and the address stops working for good. */
    void revoke() {
      revoked = true;
      closeStreams();
      relay.forget(this);
    }

    boolean isRevoked() {
      return revoked;
    }

    /** Transfers in flight, for tests. */
    int transfers() {
      return open.size();
    }
  }

  private final HttpServer server;
  private final int port;
  private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

  private MediaRelay() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.setExecutor(EXCHANGES);
    server.createContext("/", this::handle);
    port = server.getAddress().getPort();
    server.start();
  }

  /**
   * A new address for playing {@code upstream}, a localhost address already allowed. {@code extension} ends the
   * address, as the player tells formats by it.
   */
  static synchronized Ticket open(URI upstream, String extension, MediaPacing.Player player,
      MediaPacing.Settings settings, Duration stallTimeout, Events events) throws IOException {
    MediaRelay relay = running;
    if (relay == null) {
      relay = new MediaRelay();
      running = relay;
    }
    byte[] bytes = new byte[16];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    String name = "media" + (extension.matches("[a-z0-9]{1,5}") ? "." + extension : "");
    Ticket ticket = new Ticket(relay, token, name, upstream, player, settings, stallTimeout, events);
    relay.tickets.put(token, ticket);
    return ticket;
  }

  /** Whether the relay is listening, for tests: it stops when the last playback has ended. */
  static synchronized boolean isRunning() {
    return running != null;
  }

  private void forget(Ticket ticket) {
    synchronized (MediaRelay.class) {
      tickets.remove(ticket.token);
      if (tickets.isEmpty() && running == this) {
        running = null;
        // Not on the caller's thread, which may be the JavaFX thread: stopping waits for the server's own thread
        EXCHANGES.execute(() -> server.stop(0));
      }
    }
  }

  private void handle(HttpExchange exchange) {
    try {
      serve(exchange);
    } catch (IOException | RuntimeException e) {
      // The player went, or the relay stopped: nothing to answer
    } finally {
      exchange.close();
    }
  }

  private void serve(HttpExchange exchange) throws IOException {
    String host = exchange.getRequestHeaders().getFirst("Host");
    if (!("127.0.0.1:" + port).equals(host)) {
      exchange.sendResponseHeaders(403, -1);
      return;
    }
    String method = exchange.getRequestMethod();
    boolean head = method.equals("HEAD");
    if (!head && !method.equals("GET")) {
      exchange.sendResponseHeaders(405, -1);
      return;
    }
    String path = exchange.getRequestURI().getRawPath();
    int slash = path.indexOf('/', 1);
    Ticket ticket = slash < 0 ? null : tickets.get(path.substring(1, slash));
    if (ticket == null || ticket.revoked || !path.substring(slash + 1).equals(ticket.name)) {
      exchange.sendResponseHeaders(404, -1);
      return;
    }
    String range = exchange.getRequestHeaders().getFirst("Range");
    if (range != null && !RANGE.matcher(range.strip()).matches()) {
      range = null;
    }
    // Let go of from here on, while waiting for the server's answer too, and while asking again
    Transfer transfer = new Transfer(LocalhostImages.nextId(), exchange);
    ticket.open.put(transfer.id, transfer::close);
    try {
      if (ticket.revoked) {
        return;
      }
      if (!head) {
        ticket.events.transfer(transfer.id, ResourceEvent.Phase.STARTED, null, 0);
      }
      Upstream answer;
      try {
        answer = ask(ticket, transfer, head, range == null ? null : range.strip(), -1);
      } catch (IllegalArgumentException | IOException e) {
        if (!head) {
          if (transfer.closed.get()) {
            ticket.events.transfer(transfer.id, ResourceEvent.Phase.CANCELLED, ended(ticket), 0);
          } else {
            ticket.events.transfer(transfer.id, ResourceEvent.Phase.FAILED, reason(ticket, e), 0);
          }
        }
        if (!transfer.closed.get()) {
          exchange.sendResponseHeaders(502, -1);
        }
        return;
      }
      copyHeaders(answer, exchange);
      if (head || answer.status == 416) {
        transfer.disconnect();
        if (answer.length >= 0) {
          exchange.getResponseHeaders().set("Content-Length", String.valueOf(answer.length));
        }
        exchange.sendResponseHeaders(answer.status, -1);
        if (!head) {
          ticket.events.transfer(transfer.id, ResourceEvent.Phase.COMPLETED, null, 0);
        }
        return;
      }
      exchange.sendResponseHeaders(answer.status, answer.length == 0 ? -1 : Math.max(answer.length, 0));
      copy(ticket, transfer, exchange, answer);
    } finally {
      ticket.open.remove(transfer.id);
      transfer.disconnect();
    }
  }

  /** One request from the player, from its arrival to its end: what to close to let go of it at once. */
  private static final class Transfer {
    final long id;
    final HttpExchange exchange;
    final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    /** When the current read began, or 0: only time spent waiting for the server counts as a stall. */
    final java.util.concurrent.atomic.AtomicLong readingSince = new java.util.concurrent.atomic.AtomicLong();
    volatile boolean stalled;
    private volatile @Nullable CompletableFuture<?> waiting;
    private volatile @Nullable InputStream body;

    Transfer(long id, HttpExchange exchange) {
      this.id = id;
      this.exchange = exchange;
    }

    /** Waiting for the server's answer: cancelling it closes the request, answered or not. */
    void waitFor(CompletableFuture<?> answer) throws IOException {
      waiting = answer;
      if (closed.get()) {
        answer.cancel(true);
        throw new IOException("let go of");
      }
    }

    /** Reading the server's answer: closing it closes the connection. */
    void read(InputStream stream) throws IOException {
      body = stream;
      waiting = null;
      if (closed.get()) {
        closeQuietly(stream);
        throw new IOException("let go of");
      }
    }

    /** The server's side: the request waiting for an answer is cancelled, the answer being read is closed. */
    void disconnect() {
      CompletableFuture<?> answer = waiting;
      if (answer != null) {
        answer.cancel(true);
      }
      closeQuietly(body);
    }

    /** From any thread: the server's side and the player's close at once. */
    void close() {
      closed.set(true);
      disconnect();
      exchange.close();
    }
  }

  /** What the server answered. */
  private static final class Upstream {
    int status;
    @Nullable InputStream body;
    String contentType = "";
    long start;
    long length = -1;
    long total = -1;
    boolean ranges;
    @Nullable String contentRange;
  }

  /** Asks the server, as the player asked, or from {@code from} on. Fails with why it isn't played. */
  private static Upstream ask(Ticket ticket, Transfer transfer, boolean head, @Nullable String range, long from)
      throws IOException {
    LoopbackHttp.resolvesToLoopback(ticket.upstream);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(ticket.upstream)
            .timeout(ticket.stallTimeout)
            .header("Accept", "audio/*, video/*");
    if (from >= 0) {
      request.header("Range", "bytes=" + from + "-");
    } else if (range != null) {
      request.header("Range", range);
    }
    request.method(head ? "HEAD" : "GET", HttpRequest.BodyPublishers.noBody());
    // Cancelling this future closes the request while it waits for its answer, as measured on JDK 17
    CompletableFuture<HttpResponse<InputStream>> sent =
        LoopbackHttp.HTTP.sendAsync(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    transfer.waitFor(sent);
    HttpResponse<InputStream> response;
    try {
      response = sent.get();
    } catch (java.util.concurrent.CancellationException e) {
      throw new IOException("let go of", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      sent.cancel(true);
      throw new IOException("interrupted", e);
    } catch (java.util.concurrent.ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof IOException io) {
        throw io;
      }
      throw new IOException(cause == null ? "no answer" : cause.toString(), cause);
    }
    transfer.read(response.body());
    Upstream answer = new Upstream();
    answer.status = response.statusCode();
    answer.body = response.body();
    try {
      if (answer.status / 100 == 3) {
        throw new IllegalArgumentException(ticket.upstream + " is a redirect, which isn't followed");
      }
      if (answer.status == 416 && from < 0) {
        return answer;
      }
      if (answer.status != 200 && answer.status != 206) {
        throw new IllegalArgumentException(ticket.upstream + ": the server answered " + answer.status);
      }
      String type = response.headers().firstValue("Content-Type").orElse("");
      String media = LoopbackHttp.mediaType(type);
      if (!TYPES.contains(media)) {
        throw new IllegalArgumentException(
            ticket.upstream + (media.isEmpty() ? " is of no type" : " is " + media) + ", and only audio and video are played");
      }
      answer.contentType = type;
      answer.length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
      answer.ranges =
          answer.status == 206 || response.headers().firstValue("Accept-Ranges").orElse("").strip().equalsIgnoreCase("bytes");
      if (answer.status == 206) {
        String contentRange = response.headers().firstValue("Content-Range").orElse("").strip();
        Matcher matcher = CONTENT_RANGE.matcher(contentRange);
        if (!matcher.matches()) {
          throw new IllegalArgumentException(ticket.upstream + ": a partial answer without its range");
        }
        answer.contentRange = contentRange;
        answer.start = Long.parseLong(matcher.group(1));
        answer.total = matcher.group(3).equals("*") ? -1 : Long.parseLong(matcher.group(3));
        if (from >= 0 && answer.start != from) {
          throw new IllegalArgumentException(ticket.upstream + ": asked again, the server answered another range");
        }
      } else {
        if (from >= 0) {
          throw new IllegalArgumentException(ticket.upstream + ": asked again, the server didn't answer the range");
        }
        answer.total = answer.length;
      }
      if (answer.total > 0) {
        ticket.totalBytes = answer.total;
      }
      return answer;
    } catch (IllegalArgumentException e) {
      closeQuietly(answer.body);
      throw e;
    }
  }

  private static void copyHeaders(Upstream answer, HttpExchange exchange) {
    if (!answer.contentType.isEmpty()) {
      exchange.getResponseHeaders().set("Content-Type", answer.contentType);
    }
    if (answer.ranges) {
      exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
    }
    if (answer.contentRange != null) {
      exchange.getResponseHeaders().set("Content-Range", answer.contentRange);
    }
  }

  private static String ended(Ticket ticket) {
    return ticket.revoked ? "the playback ended" : "the player was let go of";
  }

  private static String reason(Ticket ticket, Exception e) {
    if (e instanceof java.net.http.HttpTimeoutException) {
      return "the server sent nothing for " + ticket.stallTimeout.toSeconds() + " s";
    }
    return reason(e);
  }

  /** The server's body to the player, paced, until it ends, fails or is let go of. */
  private static void copy(Ticket ticket, Transfer transfer, HttpExchange exchange, Upstream first) {
    Events events = ticket.events;
    long id = transfer.id;
    InputStream body = first.body;
    // Only time spent waiting for the server counts: holding back on purpose doesn't
    var watch = WATCH.scheduleAtFixedRate(() -> {
      long since = transfer.readingSince.get();
      if (since != 0 && System.nanoTime() - since > ticket.stallTimeout.toNanos()) {
        transfer.stalled = true;
        transfer.disconnect();
      }
    }, 250, 250, TimeUnit.MILLISECONDS);
    long sent = 0;
    long told = System.nanoTime();
    int reconnects = 0;
    byte[] chunk = new byte[CHUNK];
    OutputStream out = exchange.getResponseBody();
    try {
      while (true) {
        if (ticket.revoked || transfer.closed.get()) {
          events.transfer(id, ResourceEvent.Phase.CANCELLED, ended(ticket), sent);
          return;
        }
        MediaPacing.Pace pace = MediaPacing.pace(ticket.settings, ticket.player, ticket.totalBytes, first.start, sent);
        if (pace instanceof MediaPacing.Hold) {
          sleep(HOLD_NANOS);
          continue;
        }
        int n;
        try {
          transfer.readingSince.set(System.nanoTime());
          n = body == null ? -1 : body.read(chunk);
          transfer.readingSince.set(0);
          if (n < 0 && first.length >= 0 && sent < first.length) {
            throw new IOException("the server ended the answer early");
          }
        } catch (IOException e) {
          transfer.readingSince.set(0);
          if (ticket.revoked || transfer.closed.get()) {
            continue;
          }
          String why = transfer.stalled
              ? "the server sent nothing for " + ticket.stallTimeout.toSeconds() + " s"
              : "the connection to the server broke: " + e.getMessage();
          if (first.ranges && reconnects < RECONNECTS) {
            reconnects++;
            transfer.stalled = false;
            closeQuietly(body);
            try {
              body = ask(ticket, transfer, false, null, first.start + sent).body;
              continue;
            } catch (IllegalArgumentException | IOException again) {
              if (ticket.revoked || transfer.closed.get()) {
                continue;
              }
              why += "; asked again: " + reason(ticket, again);
            }
          }
          events.transfer(id, ResourceEvent.Phase.FAILED, why, sent);
          return;
        }
        if (n < 0) {
          out.flush();
          events.transfer(id, ResourceEvent.Phase.COMPLETED, null, sent);
          return;
        }
        if (pace instanceof MediaPacing.Paced paced) {
          sleep((long) (n / paced.bytesPerSecond() * 1e9));
        }
        try {
          out.write(chunk, 0, n);
          // Not left in a buffer while pacing or holding back
          out.flush();
        } catch (IOException e) {
          events.transfer(id, ResourceEvent.Phase.CANCELLED,
              ticket.revoked || transfer.closed.get() ? ended(ticket) : "the player stopped reading", sent);
          return;
        }
        sent += n;
        long now = System.nanoTime();
        if (now - told >= LoopbackHttp.PROGRESS_EVERY_NANOS) {
          told = now;
          events.transfer(id, ResourceEvent.Phase.PROGRESS, null, sent);
        }
      }
    } catch (IOException e) {
      events.transfer(id, ResourceEvent.Phase.CANCELLED, "the player stopped reading", sent);
    } finally {
      watch.cancel(false);
      closeQuietly(body);
    }
  }

  /** Sleeps {@code nanos}, waking early if interrupted. */
  private static void sleep(long nanos) {
    try {
      TimeUnit.NANOSECONDS.sleep(Math.max(0, nanos));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static String reason(Exception e) {
    String message = e.getMessage();
    return message == null ? e.getClass().getSimpleName() : message;
  }

  private static void closeQuietly(@Nullable InputStream stream) {
    if (stream != null) {
      try {
        stream.close();
      } catch (IOException ignored) {
        // Closing anyway
      }
    }
  }
}
