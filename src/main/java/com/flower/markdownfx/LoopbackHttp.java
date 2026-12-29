package com.flower.markdownfx;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;

/**
 * The one way MarkdownFx reads over HTTP: from loopback addresses only, with no redirects and no proxy, within a
 * deadline for the whole response, body included, and at most a given number of bytes, whatever the server says the
 * length is. See LOCAL-ONLY.md.
 */
final class LoopbackHttp {
  private LoopbackHttp() {}

  /** A response that was accepted: its bytes, and its media type, lower case, without parameters. */
  @SuppressWarnings("ArrayRecordComponent") // Handed on once, never compared
  record Fetched(byte[] bytes, String contentType, String mediaType) {}

  static final ExecutorService READERS =
      Executors.newCachedThreadPool(
          task -> {
            Thread thread = new Thread(task, "markdownfx-reader");
            thread.setDaemon(true);
            return thread;
          });

  private static final ScheduledExecutorService WATCHDOG =
      Executors.newSingleThreadScheduledExecutor(
          task -> {
            Thread thread = new Thread(task, "markdownfx-deadline");
            thread.setDaemon(true);
            return thread;
          });

  static final HttpClient HTTP =
      HttpClient.newBuilder()
          .followRedirects(HttpClient.Redirect.NEVER)
          .proxy(HttpClient.Builder.NO_PROXY)
          .connectTimeout(Duration.ofSeconds(10))
          .executor(READERS)
          .build();

  /**
   * Reads {@code uri}, which must be http or https on a loopback host, in the background. It fails, with an {@link
   * IllegalArgumentException} saying why, unless the host resolves only to loopback addresses, the answer is 200, its
   * media type is one of {@code types}, and it has at most {@code maxBytes}; with an {@link HttpTimeoutException} if
   * the whole response takes longer than {@code deadline}. {@code what} names what's taken, for the reason: "only
   * {@code what} are read". Cancelling the future stops the transfer.
   */
  static CompletableFuture<Fetched> fetch(
      URI uri, String accept, Set<String> types, String what, int maxBytes, Duration deadline) {
    return transfer(uri, accept, types, what, maxBytes, deadline, bytes -> {}).result();
  }

  /**
   * A transfer: its result, which cancelling stops the transfer, and when the transfer has actually ended, its
   * connection given up, whatever the result.
   */
  record Transfer(CompletableFuture<Fetched> result, CompletableFuture<Void> ended) {}

  /** How often, at most, {@code progress} is told. */
  static final long PROGRESS_EVERY_NANOS = 250_000_000L;

  /**
   * As {@link #fetch}, with when the transfer has ended, for those who count transfers rather than results; {@code
   * progress} is told the bytes read so far, on a reader thread, at most every 250 ms.
   */
  static Transfer transfer(
      URI uri,
      String accept,
      Set<String> types,
      String what,
      int maxBytes,
      Duration deadline,
      java.util.function.LongConsumer progress) {
    CompletableFuture<Fetched> result = new CompletableFuture<>();
    CompletableFuture<Void> ended = new CompletableFuture<>();
    AtomicReference<InputStream> body = new AtomicReference<>();
    AtomicReference<CompletableFuture<?>> waiting = new AtomicReference<>();
    ScheduledFuture<?> alarm =
        WATCHDOG.schedule(
            () -> {
              result.completeExceptionally(
                  new HttpTimeoutException(uri + " took longer than " + deadline.toSeconds() + " s"));
            },
            deadline.toMillis(),
            TimeUnit.MILLISECONDS);
    // However it ends, by the deadline or a cancel too, the transfer stops: a body being read is closed, and a request
    // still waiting for its answer is cancelled, which closes its connection (measured on JDK 17). An answer that comes
    // anyway is closed as soon as it does (below).
    var unused = result.whenComplete(
        (fetched, failure) -> {
          alarm.cancel(false);
          closeQuietly(body.getAndSet(null));
          CompletableFuture<?> sent = waiting.getAndSet(null);
          if (sent != null) {
            sent.cancel(true);
          }
        });
    HttpRequest request =
        HttpRequest.newBuilder(uri).timeout(deadline).header("Accept", accept).GET().build();
    READERS.execute(
        () -> {
          try {
            resolvesToLoopback(uri);
          } catch (RuntimeException e) {
            result.completeExceptionally(e);
            ended.complete(null);
            return;
          }
          if (result.isDone()) {
            ended.complete(null);
            return;
          }
          CompletableFuture<HttpResponse<InputStream>> sent =
              HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
          waiting.set(sent);
          if (result.isDone() && waiting.compareAndSet(sent, null)) {
            // Ended while it was being sent
            sent.cancel(true);
          }
          var unused2 = sent.whenCompleteAsync(
              (response, failure) -> {
                try {
                  read(uri, response, failure, result, body, types, what, maxBytes, progress);
                } finally {
                  ended.complete(null);
                }
              },
              READERS);
        });
    return new Transfer(result, ended);
  }

  private static void read(
      URI uri,
      @Nullable HttpResponse<InputStream> response,
      @Nullable Throwable failure,
      CompletableFuture<Fetched> result,
      AtomicReference<InputStream> body,
      Set<String> types,
      String what,
      int maxBytes,
      java.util.function.LongConsumer progress) {
    if (response == null) {
      result.completeExceptionally(failure == null ? new IOException(uri + ": no answer") : failure);
      return;
    }
    InputStream stream = response.body();
    body.set(stream);
    if (result.isDone()) {
      closeQuietly(body.getAndSet(null));
      return;
    }
    try (stream) {
      int status = response.statusCode();
      if (status != 200) {
        throw new IllegalArgumentException(uri + ": the server answered " + status
            + (status / 100 == 3 ? ", a redirect, which isn't followed" : ""));
      }
      String type = response.headers().firstValue("Content-Type").orElse("");
      String media = mediaType(type);
      if (!types.contains(media)) {
        throw new IllegalArgumentException(uri + ": it's " + (type.isEmpty() ? "of no type" : type)
            + ", and only " + what + " are read");
      }
      // At most one byte more than allowed, whatever the length says, telling the progress as it goes
      java.io.ByteArrayOutputStream read = new java.io.ByteArrayOutputStream();
      byte[] chunk = new byte[64 * 1024];
      long told = System.nanoTime();
      while (read.size() <= maxBytes) {
        int n = stream.read(chunk, 0, Math.min(chunk.length, maxBytes + 1 - read.size()));
        if (n < 0) {
          break;
        }
        read.write(chunk, 0, n);
        long now = System.nanoTime();
        if (now - told >= PROGRESS_EVERY_NANOS) {
          told = now;
          progress.accept(read.size());
        }
      }
      if (read.size() > maxBytes) {
        throw new IllegalArgumentException(uri + " is larger than " + maxBytes / 1024 / 1024 + " MB");
      }
      result.complete(new Fetched(read.toByteArray(), type, media));
    } catch (IOException e) {
      result.completeExceptionally(result.isDone() ? e : new UncheckedIOException(e));
    } catch (RuntimeException e) {
      result.completeExceptionally(e);
    } finally {
      body.set(null);
    }
  }


  /** Refuses, saying why, unless every address {@code uri}'s host has is this machine's. */
  static void resolvesToLoopback(URI uri) {
    String host = uri.getHost();
    if (host == null || !LocalAddresses.isLoopbackHost(host)) {
      throw new IllegalArgumentException(uri + ": only localhost, 127.x.x.x and [::1] are read");
    }
    String bare = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
    try {
      for (InetAddress address : InetAddress.getAllByName(bare)) {
        if (!address.isLoopbackAddress()) {
          throw new IllegalArgumentException(uri + ": " + host + " is also " + address.getHostAddress() + ", not this machine");
        }
      }
    } catch (UnknownHostException e) {
      throw new IllegalArgumentException(uri + ": " + host + " isn't known", e);
    }
  }

  /** The media type of a {@code Content-Type}, lower case, without parameters. */
  static String mediaType(String contentType) {
    int semicolon = contentType.indexOf(';');
    return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).strip().toLowerCase(java.util.Locale.ROOT);
  }

  private static void closeQuietly(@Nullable InputStream stream) {
    if (stream != null) {
      try {
        stream.close();
      } catch (IOException ignored) {
        // Closing only to stop the transfer
      }
    }
  }
}
