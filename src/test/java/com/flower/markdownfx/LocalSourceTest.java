package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Against the JDK's own HTTP server, on 127.0.0.1 only. */
class LocalSourceTest {
  private HttpServer server;
  private String at;

  @BeforeEach
  void serve() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    reply("/doc.md", 200, "text/markdown; charset=utf-8", "# Hi ✓".getBytes(StandardCharsets.UTF_8));
    reply("/latin.txt", 200, "text/plain; charset=ISO-8859-1", "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1));
    reply("/page.html", 200, "text/html", "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
    reply("/untyped", 200, null, "# Hi".getBytes(StandardCharsets.UTF_8));
    reply("/big.md", 200, "text/markdown", new byte[LocalSource.MAX_BYTES + 1]);
    server.createContext("/moved", exchange -> {
      exchange.getResponseHeaders().add("Location", "https://example.com/doc.md");
      exchange.sendResponseHeaders(302, -1);
      exchange.close();
    });
    server.start();
    at = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private void reply(String path, int status, String type, byte[] body) {
    server.createContext(path, exchange -> {
      if (type != null) {
        exchange.getResponseHeaders().add("Content-Type", type);
      }
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private static LocalSource.Loaded read(String address) throws Exception {
    return LocalSource.read(URI.create(address)).get(30, TimeUnit.SECONDS);
  }

  private static String refusal(String address) {
    ExecutionException e = assertThrows(ExecutionException.class, () -> read(address));
    return LocalSource.reason(e);
  }

  @Test
  void readsMarkdownFromLocalhost() throws Exception {
    LocalSource.Loaded loaded = read(at + "/doc.md");
    assertEquals("# Hi ✓", loaded.markdown());
    assertEquals(URI.create(at + "/doc.md"), loaded.base());
    assertEquals("café", read(at + "/latin.txt").markdown());
  }

  @Test
  void refusesWhatIsntMarkdown() {
    assertTrue(refusal(at + "/page.html").contains("only Markdown and plain text"), refusal(at + "/page.html"));
    assertTrue(refusal(at + "/untyped").contains("of no type"), refusal(at + "/untyped"));
    assertTrue(refusal(at + "/big.md").contains("larger than 5 MB"), refusal(at + "/big.md"));
    assertTrue(refusal(at + "/missing.md").contains("answered 404"), refusal(at + "/missing.md"));
  }

  @Test
  void followsNoRedirect() {
    String why = refusal(at + "/moved");
    assertTrue(why.contains("302") && why.contains("redirect"), why);
  }

  @Test
  void refusesOtherMachinesBeforeConnecting() {
    for (String address : new String[] {
        "https://example.com/doc.md", "http://localhost.example.com/doc.md", "http://me@localhost/doc.md",
        "ftp://localhost/doc.md", "file://example.com/doc.md", "file:////server/share/doc.md", "doc.md",
        "jar:file:///a.jar!/doc.md"}) {
      assertThrows(IllegalArgumentException.class, () -> LocalSource.check(URI.create(address)), address);
      String why = refusal(address);
      assertTrue(why.contains(address) || why.contains("isn't absolute"), why);
    }
  }

  @Test
  void cancellingAReadStopsItsTransfer() throws Exception {
    java.util.concurrent.atomic.AtomicInteger sent = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.CountDownLatch broken = new java.util.concurrent.CountDownLatch(1);
    server.createContext("/trickle.md", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, 1000);
      try (var out = exchange.getResponseBody()) {
        for (int i = 0; i < 1000; i++) {
          out.write('x');
          out.flush();
          sent.incrementAndGet();
          Thread.sleep(50);
        }
      } catch (java.io.IOException | InterruptedException e) {
        broken.countDown();
      }
    });
    java.util.concurrent.CompletableFuture<LocalSource.Loaded> read = LocalSource.read(URI.create(at + "/trickle.md"));
    long until = System.nanoTime() + 10_000_000_000L;
    while (sent.get() < 2 && System.nanoTime() < until) {
      Thread.sleep(20);
    }
    assertTrue(read.cancel(true));
    assertTrue(broken.await(15, TimeUnit.SECONDS), "still sending: " + sent.get());
    assertTrue(sent.get() < 1000, "sent " + sent.get());
  }

  @Test
  void cancellingAReadStillWaitingForItsAnswerClosesIt() throws Exception {
    // A server that takes the request and never answers: when the connection closes is when it's let go of
    java.util.concurrent.CountDownLatch asked = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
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
        } catch (java.io.IOException e) {
          closed.countDown();
        }
      });
      server.setDaemon(true);
      server.start();
      java.util.concurrent.CompletableFuture<LocalSource.Loaded> read =
          LocalSource.read(URI.create("http://127.0.0.1:" + silent.getLocalPort() + "/never.md"));
      assertTrue(asked.await(10, TimeUnit.SECONDS), "never asked");
      long cancelled = System.nanoTime();
      assertTrue(read.cancel(true));
      assertTrue(closed.await(5, TimeUnit.SECONDS), "the request is still waiting for its answer");
      double took = (System.nanoTime() - cancelled) / 1e9;
      assertTrue(took < 1, "closed after " + took + " s");
    }
  }

  @Test
  void readsLocalFiles(@TempDir Path folder) throws Exception {
    Path file = Files.writeString(folder.resolve("notes.md"), "# Notes");
    LocalSource.Loaded loaded = read(file.toUri().toString());
    assertEquals("# Notes", loaded.markdown());
    assertEquals(folder.toUri(), loaded.base());
    assertTrue(refusal(folder.resolve("gone.md").toUri().toString()).contains("isn't a file"));
    assertTrue(refusal(folder.toUri().toString()).contains("isn't a file"));
  }

  @Test
  void saysWhatTheContentTypeIs() {
    assertEquals("text/markdown", LocalSource.mediaType("Text/Markdown ; charset=UTF-8"));
    assertEquals(StandardCharsets.ISO_8859_1, LocalSource.charset("text/plain; charset=\"ISO-8859-1\""));
    assertEquals(StandardCharsets.UTF_8, LocalSource.charset("text/plain; charset=nonsense"));
  }
}
