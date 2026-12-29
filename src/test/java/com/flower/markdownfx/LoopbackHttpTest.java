package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoopbackHttpTest {
  private HttpServer server;
  private String at;
  private final AtomicLong sent = new AtomicLong();
  private final CountDownLatch broken = new CountDownLatch(1);

  @BeforeEach
  void serve() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.createContext("/pixel.png", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "image/png");
      exchange.sendResponseHeaders(200, 3);
      exchange.getResponseBody().write(new byte[] {1, 2, 3});
      exchange.close();
    });
    // A byte every 200 ms, for 10 s
    server.createContext("/trickle.png", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "image/png");
      exchange.sendResponseHeaders(200, 50);
      try (OutputStream out = exchange.getResponseBody()) {
        for (int i = 0; i < 50; i++) {
          out.write(i);
          out.flush();
          sent.incrementAndGet();
          Thread.sleep(200);
        }
      } catch (IOException | InterruptedException e) {
        broken.countDown();
      }
    });
    // No length said: chunked, and far more than allowed
    server.createContext("/endless.png", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "image/png");
      exchange.sendResponseHeaders(200, 0);
      byte[] chunk = new byte[64 * 1024];
      try (OutputStream out = exchange.getResponseBody()) {
        for (int i = 0; i < 1024; i++) {
          out.write(chunk);
          sent.addAndGet(chunk.length);
        }
      } catch (IOException e) {
        broken.countDown();
      }
    });
    server.start();
    at = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private static LoopbackHttp.Fetched fetch(String address, int max, Duration deadline) throws Exception {
    return LoopbackHttp.fetch(URI.create(address), "image/*", Set.of("image/png"), "images", max, deadline)
        .get(30, TimeUnit.SECONDS);
  }

  @Test
  void readsWhatsAllowed() throws Exception {
    LoopbackHttp.Fetched fetched = fetch(at + "/pixel.png", 1024, Duration.ofSeconds(5));
    assertArrayEquals(new byte[] {1, 2, 3}, fetched.bytes());
    assertEquals("image/png", fetched.mediaType());
  }

  @Test
  void theDeadlineCoversTheWholeBody() throws Exception {
    long start = System.nanoTime();
    ExecutionException e =
        assertThrows(ExecutionException.class, () -> fetch(at + "/trickle.png", 1024, Duration.ofSeconds(1)));
    assertTrue(e.getCause() instanceof HttpTimeoutException, String.valueOf(e.getCause()));
    assertTrue(System.nanoTime() - start < Duration.ofSeconds(5).toNanos(), "ended by the deadline");
    // And the transfer stops: the server finds the connection gone
    assertTrue(broken.await(15, TimeUnit.SECONDS), "still sending");
    assertTrue(sent.get() < 50, "sent " + sent.get());
  }

  @Test
  void theLimitHoldsWithoutAContentLength() throws Exception {
    ExecutionException e =
        assertThrows(ExecutionException.class, () -> fetch(at + "/endless.png", 1024 * 1024, Duration.ofSeconds(20)));
    assertTrue(LocalSource.reason(e).contains("larger than 1 MB"), LocalSource.reason(e));
    assertTrue(broken.await(15, TimeUnit.SECONDS), "still sending");
    assertTrue(sent.get() < 64L * 1024 * 1024, "sent " + sent.get());
  }

  @Test
  void cancellingAnImageDownloadStopsItsTransfer() throws Exception {
    LocalhostImages.Download download = LocalhostImages.download(URI.create(at + "/trickle.png"), bytes -> {});
    long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (sent.get() < 2 && System.nanoTime() < until) {
      Thread.sleep(20);
    }
    assertTrue(sent.get() >= 2, "started");
    assertTrue(download.data().cancel(true));
    // The server finds the connection gone, and the transfer says it has ended
    assertTrue(broken.await(15, TimeUnit.SECONDS), "still sending: " + sent.get());
    download.ended().get(15, TimeUnit.SECONDS);
    assertTrue(sent.get() < 50, "sent " + sent.get());
  }

  @Test
  void cancellingARequestStillWaitingForItsAnswerClosesIt() throws Exception {
    // A server that takes the request and never answers: when the connection closes is when it's let go of
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch closed = new CountDownLatch(1);
    try (java.net.ServerSocket silent =
        new java.net.ServerSocket(0, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      Thread server = new Thread(() -> {
        try (java.net.Socket socket = silent.accept()) {
          java.io.InputStream in = socket.getInputStream();
          StringBuilder request = new StringBuilder();
          int c;
          while (request.indexOf("\r\n\r\n") < 0 && (c = in.read()) >= 0) {
            request.append((char) c);
          }
          asked.countDown();
          while (in.read() >= 0) {
            // Never answers; reads until the client hangs up
          }
          closed.countDown();
        } catch (IOException e) {
          closed.countDown();
        }
      });
      server.setDaemon(true);
      server.start();
      LocalhostImages.Download download = LocalhostImages.download(
          URI.create("http://127.0.0.1:" + silent.getLocalPort() + "/never.png"), bytes -> {});
      assertTrue(asked.await(10, TimeUnit.SECONDS), "never asked");
      long cancelled = System.nanoTime();
      assertTrue(download.data().cancel(true));
      assertTrue(closed.await(5, TimeUnit.SECONDS), "the request is still waiting for its answer");
      double took = (System.nanoTime() - cancelled) / 1e9;
      assertTrue(took < 1, "closed after " + took + " s");
      download.ended().get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void onlyLoopbackIsAsked() {
    for (String address : new String[] {"http://example.com/a.png", "http://10.0.0.1/a.png", "http://localhost.example/a.png"}) {
      ExecutionException e =
          assertThrows(ExecutionException.class, () -> fetch(address, 1024, Duration.ofSeconds(5)), address);
      assertTrue(e.getCause() instanceof IllegalArgumentException, address + ": " + e.getCause());
    }
  }
}
