package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The relay between localhost media and the player, with JDK HTTP servers on 127.0.0.1 and no JavaFX. */
class MediaRelayTest {
  private static final HttpClient CLIENT = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
  private static final int KB = 1024;

  private final List<HttpServer> servers = new CopyOnWriteArrayList<>();
  private final List<MediaRelay.Ticket> tickets = new CopyOnWriteArrayList<>();
  private final List<String> events = new CopyOnWriteArrayList<>();
  private final List<String> ranges = new CopyOnWriteArrayList<>();

  /** The player, as the relay sees it. */
  private static final class FakePlayer implements MediaPacing.Player {
    volatile double position;
    volatile double duration = Double.NaN;
    volatile boolean paused;
    volatile boolean stalled;

    @Override
    public double position() {
      return position;
    }

    @Override
    public double duration() {
      return duration;
    }

    @Override
    public boolean paused() {
      return paused;
    }

    @Override
    public boolean stalled() {
      return stalled;
    }
  }

  @AfterEach
  void stop() {
    tickets.forEach(MediaRelay.Ticket::revoke);
    servers.forEach(server -> server.stop(0));
  }

  private static byte[] media(int length) {
    byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) (i * 31 + i / 7);
    }
    return bytes;
  }

  private HttpServer server() throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    servers.add(server);
    return server;
  }

  /** Serves {@code body} at {@code path} as {@code type}, with ranges, recording each Range asked for. */
  private void serve(HttpServer server, String path, String type, byte[] body) {
    server.createContext(path, exchange -> {
      String range = exchange.getRequestHeaders().getFirst("Range");
      ranges.add(range == null ? "" : range);
      exchange.getResponseHeaders().set("Content-Type", type);
      exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
      int from = 0;
      int to = body.length - 1;
      if (range != null && range.startsWith("bytes=")) {
        String[] parts = range.substring(6).split("-", -1);
        from = Integer.parseInt(parts[0]);
        if (!parts[1].isEmpty()) {
          to = Integer.parseInt(parts[1]);
        }
        exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + body.length);
      }
      int length = to - from + 1;
      if (exchange.getRequestMethod().equals("HEAD")) {
        exchange.getResponseHeaders().set("Content-Length", String.valueOf(length));
        exchange.sendResponseHeaders(range == null ? 200 : 206, -1);
      } else {
        exchange.sendResponseHeaders(range == null ? 200 : 206, length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(body, from, length);
        } catch (IOException e) {
          // The relay stopped reading
        }
      }
      exchange.close();
    });
  }

  private MediaRelay.Ticket open(URI upstream, FakePlayer player, MediaPacing.Settings settings, Duration stall)
      throws IOException {
    MediaRelay.Ticket ticket = MediaRelay.open(upstream, "wav", player, settings, stall,
        (id, phase, reason, bytes) -> events.add(phase + (reason == null ? "" : " " + reason)));
    tickets.add(ticket);
    return ticket;
  }

  private MediaRelay.Ticket open(URI upstream, FakePlayer player) throws IOException {
    return open(upstream, player, MediaPacing.Settings.DEFAULT, MediaRelay.STALL_TIMEOUT);
  }

  private static URI at(HttpServer server, String path) {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
  }

  private static HttpResponse<byte[]> get(URI uri, String range) throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30));
    if (range != null) {
      request.header("Range", range);
    }
    return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  /** A request as written, for what HttpClient won't send, and the answer's head. */
  private static String raw(int port, String request) throws IOException {
    try (Socket socket = new Socket(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port)) {
      socket.setSoTimeout(10_000);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
      socket.getOutputStream().flush();
      byte[] answer = socket.getInputStream().readNBytes(512);
      return new String(answer, StandardCharsets.ISO_8859_1);
    }
  }

  private void waitFor(String what, java.util.function.BooleanSupplier condition) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (System.nanoTime() < end) {
      if (condition.getAsBoolean()) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("waited for " + what + "; events " + events);
  }

  @Test
  void passesMediaOnWithRangesAndAHeadWithItsLength() throws Exception {
    byte[] body = media(300 * KB);
    HttpServer server = server();
    serve(server, "/tone.wav", "audio/wav", body);
    server.start();
    MediaRelay.Ticket ticket = open(at(server, "/tone.wav"), new FakePlayer());
    assertTrue(ticket.address().toString().startsWith("http://127.0.0.1:"));
    assertFalse(ticket.address().toString().contains(String.valueOf(server.getAddress().getPort())));

    HttpResponse<byte[]> whole = get(ticket.address(), null);
    assertEquals(200, whole.statusCode());
    assertArrayEquals(body, whole.body());
    assertEquals("audio/wav", whole.headers().firstValue("Content-Type").orElse(""));
    assertEquals(body.length, ticket.totalBytes);

    HttpResponse<byte[]> part = get(ticket.address(), "bytes=1000-1999");
    assertEquals(206, part.statusCode());
    assertEquals("bytes 1000-1999/" + body.length, part.headers().firstValue("Content-Range").orElse(""));
    assertArrayEquals(Arrays.copyOfRange(body, 1000, 2000), part.body());
    assertEquals(List.of("", "bytes=1000-1999"), ranges);

    String head = raw(ticket.address().getPort(), "HEAD " + ticket.address().getRawPath() + " HTTP/1.1\r\nHost: 127.0.0.1:"
        + ticket.address().getPort() + "\r\nConnection: close\r\n\r\n");
    assertTrue(head.startsWith("HTTP/1.1 200"), head);
    assertTrue(head.toLowerCase(java.util.Locale.ROOT).contains("content-length: " + body.length), head);
    waitFor("both transfers told", () -> events.stream().filter(e -> e.startsWith("COMPLETED")).count() == 2);
    assertEquals(List.of("STARTED", "COMPLETED", "STARTED", "COMPLETED"),
        events.stream().filter(e -> !e.startsWith("PROGRESS")).toList());
  }

  @Test
  void onlyItsOwnAddressAndHostAreAnswered() throws Exception {
    HttpServer server = server();
    AtomicInteger asked = new AtomicInteger();
    server.createContext("/tone.wav", exchange -> {
      asked.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    server.start();
    MediaRelay.Ticket ticket = open(at(server, "/tone.wav"), new FakePlayer());
    URI address = ticket.address();
    int port = address.getPort();
    String path = address.getRawPath();
    String token = path.substring(1, path.lastIndexOf('/'));
    assertTrue(token.length() >= 22, token);
    assertEquals(404, get(URI.create("http://127.0.0.1:" + port + "/someone-elses/media.wav"), null).statusCode());
    assertEquals(404, get(URI.create("http://127.0.0.1:" + port + "/" + token + "/other.wav"), null).statusCode());
    assertTrue(raw(port, "GET " + path + " HTTP/1.1\r\nHost: localhost:" + port + "\r\nConnection: close\r\n\r\n")
        .startsWith("HTTP/1.1 403"));
    assertTrue(raw(port, "GET " + path + " HTTP/1.1\r\nHost: evil.example:" + port + "\r\nConnection: close\r\n\r\n")
        .startsWith("HTTP/1.1 403"));
    assertTrue(raw(port, "POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 405"));
    assertEquals(0, asked.get(), "the server was asked for what the relay refuses");

    ticket.revoke();
    assertTrue(ticket.isRevoked());
    waitFor("the relay stopped", () -> !MediaRelay.isRunning());
  }

  @Test
  void refusesWhatIsntLocalhostAudioOrVideo() throws Exception {
    HttpServer server = server();
    serve(server, "/blob.bin", "application/octet-stream", media(KB));
    serve(server, "/page.html", "text/html", media(KB));
    server.createContext("/moved.wav", exchange -> {
      exchange.getResponseHeaders().set("Location", "http://127.0.0.2/tone.wav");
      exchange.sendResponseHeaders(302, -1);
      exchange.close();
    });
    server.start();
    assertEquals(502, get(open(at(server, "/blob.bin"), new FakePlayer()).address(), null).statusCode());
    assertEquals(502, get(open(at(server, "/page.html"), new FakePlayer()).address(), null).statusCode());
    assertEquals(502, get(open(at(server, "/moved.wav"), new FakePlayer()).address(), null).statusCode());
    // Refused before anything connects: no network here
    assertEquals(502, get(open(URI.create("http://example.com/tone.wav"), new FakePlayer()).address(), null).statusCode());
    waitFor("four failures told", () -> events.stream().filter(e -> e.startsWith("FAILED")).count() == 4);
    events.removeIf(e -> e.equals("STARTED"));
    assertTrue(events.get(0).contains("application/octet-stream, and only audio and video are played"), events.get(0));
    assertTrue(events.get(1).contains("text/html"), events.get(1));
    assertTrue(events.get(2).contains("a redirect, which isn't followed"), events.get(2));
    assertTrue(events.get(3).contains("only localhost"), events.get(3));
    assertTrue(events.stream().allMatch(e -> e.startsWith("FAILED")), events.toString());
  }

  @Test
  void revokingOneSessionLetsGoOfItsRequestWhileItWaitsForTheAnswer() throws Exception {
    // A server that takes requests and never answers: when each connection closes is when it's let go of
    java.net.ServerSocket silent = new java.net.ServerSocket(0, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    java.util.Map<String, CountDownLatch> closed = new java.util.concurrent.ConcurrentHashMap<>();
    java.util.Map<String, CountDownLatch> asked = new java.util.concurrent.ConcurrentHashMap<>();
    for (String name : List.of("/a.wav", "/b.wav")) {
      closed.put(name, new CountDownLatch(1));
      asked.put(name, new CountDownLatch(1));
    }
    Thread acceptor = new Thread(() -> {
      while (!silent.isClosed()) {
        try {
          Socket socket = silent.accept();
          new Thread(() -> {
            try (socket) {
              InputStream in = socket.getInputStream();
              StringBuilder request = new StringBuilder();
              int c;
              while (request.indexOf("\r\n\r\n") < 0 && (c = in.read()) >= 0) {
                request.append((char) c);
              }
              String line = request.toString();
              String path = line.substring(line.indexOf(' ') + 1, line.indexOf(' ', line.indexOf(' ') + 1));
              asked.get(path).countDown();
              // Never answers; read until the relay hangs up
              while (in.read() >= 0) {
                // nothing
              }
              closed.get(path).countDown();
            } catch (IOException | RuntimeException e) {
              // Gone
            }
          }).start();
        } catch (IOException e) {
          return;
        }
      }
    });
    acceptor.setDaemon(true);
    acceptor.start();
    try {
      URI base = URI.create("http://127.0.0.1:" + silent.getLocalPort());
      List<String> eventsA = new CopyOnWriteArrayList<>();
      List<String> eventsB = new CopyOnWriteArrayList<>();
      FakePlayer player = new FakePlayer();
      MediaRelay.Ticket a = MediaRelay.open(base.resolve("/a.wav"), "wav", player, MediaPacing.Settings.DEFAULT,
          MediaRelay.STALL_TIMEOUT, (id, phase, reason, bytes) -> eventsA.add(phase.toString()));
      MediaRelay.Ticket b = MediaRelay.open(base.resolve("/b.wav"), "wav", player, MediaPacing.Settings.DEFAULT,
          MediaRelay.STALL_TIMEOUT, (id, phase, reason, bytes) -> eventsB.add(phase.toString()));
      tickets.add(a);
      tickets.add(b);
      var answerA = CLIENT.sendAsync(HttpRequest.newBuilder(a.address()).build(), HttpResponse.BodyHandlers.ofByteArray());
      var answerB = CLIENT.sendAsync(HttpRequest.newBuilder(b.address()).build(), HttpResponse.BodyHandlers.ofByteArray());
      assertTrue(asked.get("/a.wav").await(10, TimeUnit.SECONDS));
      assertTrue(asked.get("/b.wav").await(10, TimeUnit.SECONDS));
      // Waiting for the answer counts as a transfer, and can be let go of
      assertEquals(1, a.transfers());
      assertEquals(1, b.transfers());
      long revoked = System.nanoTime();
      a.revoke();
      assertTrue(closed.get("/a.wav").await(5, TimeUnit.SECONDS), "a's request is still waiting");
      double took = (System.nanoTime() - revoked) / 1e9;
      assertTrue(took < 1, "a's request closed after " + took + " s");
      waitFor("a's transfer gone", () -> a.transfers() == 0);
      waitFor("a's cancel told", () -> eventsA.contains("CANCELLED"));
      assertEquals(List.of("STARTED", "CANCELLED"), eventsA);
      // The other session is untouched
      assertEquals(1, closed.get("/b.wav").getCount(), "b's request was closed too");
      assertEquals(1, b.transfers());
      assertEquals(List.of("STARTED"), eventsB);
      try {
        answerA.get(5, TimeUnit.SECONDS);
      } catch (java.util.concurrent.ExecutionException expected) {
        // Hung up on
      }
      assertFalse(answerB.isDone());
      b.revoke();
      assertTrue(closed.get("/b.wav").await(5, TimeUnit.SECONDS));
    } finally {
      silent.close();
    }
  }

  @Test
  void revokingStopsTheTransferItself() throws Exception {
    CountDownLatch gone = new CountDownLatch(1);
    HttpServer server = server();
    server.createContext("/slow.wav", exchange -> {
      exchange.getResponseHeaders().set("Content-Type", "audio/wav");
      exchange.sendResponseHeaders(200, 10_000);
      try (OutputStream out = exchange.getResponseBody()) {
        for (int i = 0; i < 10_000; i++) {
          out.write(i);
          out.flush();
          Thread.sleep(20);
        }
      } catch (IOException | InterruptedException e) {
        gone.countDown();
      }
    });
    server.start();
    FakePlayer player = new FakePlayer();
    player.stalled = true;
    MediaRelay.Ticket ticket = open(at(server, "/slow.wav"), player);
    InputStream stream = CLIENT.send(HttpRequest.newBuilder(ticket.address()).build(),
        HttpResponse.BodyHandlers.ofInputStream()).body();
    assertTrue(stream.read() >= 0);
    waitFor("the transfer", () -> ticket.transfers() == 1);
    ticket.revoke();
    assertTrue(gone.await(15, TimeUnit.SECONDS), "the server is still sending");
    waitFor("the cancel told", () -> events.stream().anyMatch(e -> e.startsWith("CANCELLED")));
    waitFor("no transfer left", () -> ticket.transfers() == 0);
    stream.close();
  }

  @Test
  void beyondTheBurstAndLeadItIsPacedUnlessThePlayerStalls() throws Exception {
    // 1 MB that plays for 2.5 s: 400 KB/s, so paced at 500 KB/s after a 64 KB burst
    byte[] body = media(1024 * KB);
    HttpServer server = server();
    serve(server, "/tone.wav", "audio/wav", body);
    server.start();
    FakePlayer player = new FakePlayer();
    player.duration = 2.5;
    MediaPacing.Settings settings = new MediaPacing.Settings(64 * KB, 64 * KB, 180, 120, 1.25, 2L << 20, true);
    MediaRelay.Ticket ticket = open(at(server, "/tone.wav"), player, settings, MediaRelay.STALL_TIMEOUT);
    // The first response says the length: until then the rate isn't known
    get(ticket.address(), "bytes=0-0");
    long started = System.nanoTime();
    assertArrayEquals(body, get(ticket.address(), null).body());
    double paced = (System.nanoTime() - started) / 1e9;
    assertTrue(paced > 1.4, "paced took " + paced + " s");

    player.stalled = true;
    started = System.nanoTime();
    assertArrayEquals(body, get(ticket.address(), null).body());
    double unpaced = (System.nanoTime() - started) / 1e9;
    assertTrue(unpaced < 1.0, "stalled took " + unpaced + " s");
  }

  @Test
  void holdingBackWhilePausedIsntAStall() throws Exception {
    byte[] body = media(1024 * KB);
    HttpServer server = server();
    serve(server, "/tone.wav", "audio/wav", body);
    server.start();
    FakePlayer player = new FakePlayer();
    player.duration = 2.5;
    player.paused = true;
    MediaPacing.Settings settings = new MediaPacing.Settings(64 * KB, 64 * KB, 180, 120, 1.25, 2L << 20, true);
    MediaRelay.Ticket ticket = open(at(server, "/tone.wav"), player, settings, Duration.ofSeconds(1));
    get(ticket.address(), "bytes=0-0");
    InputStream stream = CLIENT.send(HttpRequest.newBuilder(ticket.address()).build(),
        HttpResponse.BodyHandlers.ofInputStream()).body();
    byte[] first = stream.readNBytes(64 * KB);
    assertArrayEquals(Arrays.copyOf(body, 64 * KB), first);
    // Held for well over the stall timeout
    Thread.sleep(2500);
    assertTrue(events.stream().noneMatch(e -> e.startsWith("FAILED")), events.toString());
    assertEquals(1, ticket.transfers());
    player.paused = false;
    player.stalled = true;
    byte[] rest = stream.readAllBytes();
    assertArrayEquals(Arrays.copyOfRange(body, 64 * KB, body.length), rest);
    waitFor("completed", () -> events.stream().filter(e -> e.startsWith("COMPLETED")).count() == 2);
  }

  @Test
  void aServerThatSendsNothingFails() throws Exception {
    HttpServer server = server();
    server.createContext("/stuck.wav", exchange -> {
      exchange.getResponseHeaders().set("Content-Type", "audio/wav");
      exchange.sendResponseHeaders(200, 100_000);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(new byte[10]);
        out.flush();
        Thread.sleep(20_000);
      } catch (IOException | InterruptedException e) {
        // Gone
      }
    });
    server.start();
    FakePlayer player = new FakePlayer();
    player.stalled = true;
    MediaRelay.Ticket ticket = open(at(server, "/stuck.wav"), player, MediaPacing.Settings.DEFAULT, Duration.ofSeconds(1));
    long started = System.nanoTime();
    try (InputStream stream = CLIENT.send(HttpRequest.newBuilder(ticket.address()).build(),
        HttpResponse.BodyHandlers.ofInputStream()).body()) {
      stream.readAllBytes();
    } catch (IOException expected) {
      // Cut short
    }
    waitFor("the failure", () -> events.stream().anyMatch(e -> e.startsWith("FAILED")));
    assertTrue((System.nanoTime() - started) / 1e9 < 10, "took too long");
    assertTrue(events.stream().anyMatch(e -> e.contains("the server sent nothing for 1 s")), events.toString());
  }

  @Test
  void aDroppedConnectionIsResumedWhereItWas() throws Exception {
    byte[] body = media(600 * KB);
    AtomicInteger answers = new AtomicInteger();
    HttpServer server = server();
    server.createContext("/tone.wav", exchange -> {
      String range = exchange.getRequestHeaders().getFirst("Range");
      ranges.add(range == null ? "" : range);
      exchange.getResponseHeaders().set("Content-Type", "audio/wav");
      exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
      int from = range == null ? 0 : Integer.parseInt(range.substring(6, range.indexOf('-')));
      if (range != null) {
        exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + (body.length - 1) + "/" + body.length);
      }
      exchange.sendResponseHeaders(range == null ? 200 : 206, body.length - from);
      OutputStream out = exchange.getResponseBody();
      try {
        if (answers.getAndIncrement() == 0) {
          // The first answer breaks off after 200 KB
          out.write(body, 0, 200 * KB);
          out.flush();
          Thread.sleep(200);
          throw new IOException("dropped");
        }
        out.write(body, from, body.length - from);
        out.close();
      } catch (IOException | InterruptedException e) {
        // Dropped on purpose
      } finally {
        exchange.close();
      }
    });
    server.start();
    FakePlayer player = new FakePlayer();
    player.stalled = true;
    MediaRelay.Ticket ticket = open(at(server, "/tone.wav"), player);
    assertArrayEquals(body, get(ticket.address(), null).body());
    assertEquals(2, ranges.size(), ranges.toString());
    assertTrue(ranges.get(1).startsWith("bytes=") && !ranges.get(1).equals("bytes=0-"), ranges.toString());
    waitFor("completed", () -> events.stream().anyMatch(e -> e.startsWith("COMPLETED")));
  }
}
