package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * MarkdownView in a real WebView, in a small window: needs a display. With {@code -Dmarkdownfx.requireFx=true}, as
 * the build sets when there's one, a missing display fails these tests instead of skipping them.
 *
 * <p>Every wait is for a condition, with a timeout.
 */
class MarkdownViewIT {
  private static final Duration WAIT = Duration.ofSeconds(30);

  private Stage stage;
  private MarkdownView view;
  private final List<HttpServer> servers = new ArrayList<>();

  @BeforeAll
  static void startJavaFx() throws Exception {
    boolean display =
        System.getenv("DISPLAY") != null
            || System.getenv("WAYLAND_DISPLAY") != null
            || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    if (Boolean.getBoolean("markdownfx.requireFx") && !display) {
      fail("markdownfx.requireFx is set, but there's no display");
    }
    assumeTrue(display, "no display");
    CountDownLatch started = new CountDownLatch(1);
    try {
      Platform.startup(started::countDown);
    } catch (IllegalStateException alreadyStarted) {
      started.countDown();
    }
    assertTrue(started.await(30, TimeUnit.SECONDS), "JavaFX didn't start");
    Platform.setImplicitExit(false);
  }

  @BeforeEach
  void show() throws Exception {
    onFx(() -> {
      view = new MarkdownView();
      stage = new Stage();
      stage.setScene(new Scene(view, 640, 400));
      stage.show();
      return null;
    });
    waitUntil("the page is ready", () -> "object".equals(view.script("typeof __markdownfx")));
  }

  @AfterEach
  void close() throws Exception {
    servers.forEach(server -> server.stop(0));
    onFx(() -> {
      stage.close();
      return null;
    });
  }

  // ------------------------------------------------------------------------------------------------------- helpers

  private static <T> T onFx(Callable<T> work) throws Exception {
    FutureTask<T> task = new FutureTask<>(work);
    Platform.runLater(task);
    try {
      return task.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof Exception cause) {
        throw cause;
      }
      throw e;
    }
  }

  /** Checks {@code condition} on the JavaFX thread until it holds, or fails after {@link #WAIT}. */
  private static void waitUntil(String what, Callable<Boolean> condition) throws Exception {
    long end = System.nanoTime() + WAIT.toNanos();
    while (System.nanoTime() < end) {
      if (Boolean.TRUE.equals(onFx(condition))) {
        return;
      }
      Thread.sleep(25);
    }
    fail("Waited " + WAIT.toSeconds() + " s for " + what);
  }

  private Object js(String script) throws Exception {
    return onFx(() -> view.script(script));
  }

  private int scroll() throws Exception {
    return ((Number) js("document.documentElement.scrollTop || document.body.scrollTop")).intValue();
  }

  private HttpServer server(String address) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(address), 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    servers.add(server);
    return server;
  }

  private static String longDocument(String diagram) {
    StringBuilder text = new StringBuilder("# Long\n\n");
    for (int i = 0; i < 60; i++) {
      text.append("Paragraph ").append(i).append(", long enough to take a line of its own in the view.\n\n");
    }
    text.append("```mermaid\n").append(diagram).append("\n```\n\n");
    for (int i = 0; i < 30; i++) {
      text.append("More ").append(i).append(".\n\n");
    }
    return text.append("```mermaid\nsequenceDiagram\n  A->>B: hi\n```\n\nThe end.\n").toString();
  }

  private boolean allDrawn() {
    return Boolean.TRUE.equals(view.script(
        "(function () { var d = document.querySelectorAll('div.markdownfx-diagram'); if (!d.length) return false;"
            + " for (var i = 0; i < d.length; i++) { if (!d[i].querySelector('svg')) return false; } return true; })()"));
  }

  // ----------------------------------------------------------------------------------------------- finding 1 and 2

  @Test
  void aLoadIsDoneOnlyOnceTheViewShowsIt(@TempDir Path folder) throws Exception {
    Path file = Files.writeString(folder.resolve("loaded.md"), "# Loaded");
    AtomicReference<String> shownWhenDone = new AtomicReference<>();
    CompletableFuture<Void> load = onFx(() -> view.load(file.toUri()));
    load.thenRun(() -> shownWhenDone.set(view.getMarkdown())).get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertEquals("# Loaded", shownWhenDone.get());
    assertEquals(folder.toUri(), onFx(() -> view.getBaseUri()));
  }

  @Test
  void aFailedLoadShowsWhyAndFails() throws Exception {
    CompletableFuture<Void> load = onFx(() -> view.load(URI.create("https://example.com/notes.md")));
    ExecutionException failed = assertThrows(ExecutionException.class, () -> load.get(WAIT.toSeconds(), TimeUnit.SECONDS));
    assertTrue(failed.getCause() instanceof IllegalArgumentException, String.valueOf(failed.getCause()));
    assertTrue(onFx(() -> view.getMarkdown()).contains("Not loaded"), onFx(() -> view.getMarkdown()));
  }

  @Test
  void aLaterLoadWinsOverAnEarlierSlowerOne(@TempDir Path folder) throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch answered = new CountDownLatch(1);
    HttpServer slow = server("127.0.0.1");
    slow.createContext("/slow.md", exchange -> {
      try {
        release.await(WAIT.toSeconds(), TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      byte[] body = "# Slow".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
      answered.countDown();
    });
    slow.start();
    Path fast = Files.writeString(folder.resolve("fast.md"), "# Fast");

    CompletableFuture<Void> first =
        onFx(() -> view.load(URI.create("http://127.0.0.1:" + slow.getAddress().getPort() + "/slow.md")));
    CompletableFuture<Void> second = onFx(() -> view.load(fast.toUri()));
    second.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertTrue(first.isCancelled(), "the superseded load is cancelled");
    assertThrows(CancellationException.class, first::join);

    release.countDown();
    assertTrue(answered.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    waitUntil("the slow answer is handled", () -> view.loadsHandled() == 2);
    assertEquals("# Fast", onFx(() -> view.getMarkdown()));
  }

  // ------------------------------------------------------------------------------------------------- finding 3, 6

  @Test
  void anImageReplacedByOneOfTheSameSizeShowsTheNewOne(@TempDir Path folder) throws Exception {
    String red = "<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'><rect width='10' height='10' fill='#ff0000'/></svg>";
    String blue = red.replace("#ff0000", "#0000ff");
    assertEquals(red.length(), blue.length());
    Path image = Files.writeString(folder.resolve("a.svg"), red);
    onFx(() -> {
      view.setBaseUri(folder.toUri());
      view.setMarkdown("![a](a.svg)");
      return null;
    });
    String redData = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(red.getBytes(StandardCharsets.UTF_8));
    String blueData = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(blue.getBytes(StandardCharsets.UTF_8));
    waitUntil("the red image", () -> redData.equals(view.script("document.querySelector('img').getAttribute('src')")));

    Files.writeString(image, blue);
    Files.setLastModifiedTime(image, FileTime.fromMillis(Files.getLastModifiedTime(image).toMillis() + 5000));
    onFx(() -> {
      view.setMarkdown("![a](a.svg)\n");
      return null;
    });
    waitUntil("the blue image", () -> blueData.equals(view.script("document.querySelector('img').getAttribute('src')")));
  }

  @Test
  void imagesOfADocumentNoLongerShownAreDropped(@TempDir Path folder) throws Exception {
    Files.write(folder.resolve("a.png"), new byte[] {1, 2, 3});
    Files.write(folder.resolve("b.png"), new byte[] {4, 5, 6});
    onFx(() -> {
      view.setBaseUri(folder.toUri());
      view.setMarkdown("![a](a.png) ![b](b.png)");
      return null;
    });
    waitUntil("two images in the page", () -> {
      Object keys = view.script("__markdownfx.imageKeys()");
      return keys != null && keys.toString().split("\n", -1).length == 2;
    });
    assertEquals(2, (int) onFx(() -> view.sentImageCount()));

    onFx(() -> {
      view.setMarkdown("![b](b.png)");
      return null;
    });
    waitUntil("one image in the page", () -> String.valueOf(view.script("__markdownfx.imageKeys()")).endsWith("b.png"));
    assertEquals(1, (int) onFx(() -> view.sentImageCount()));

    onFx(() -> {
      view.setMarkdown("# None");
      return null;
    });
    waitUntil("no image in the page", () -> "".equals(view.script("__markdownfx.imageKeys()")));
    assertEquals(0, (int) onFx(() -> view.sentImageCount()));
  }

  // --------------------------------------------------------------------------------------------------- finding 4

  @Test
  void anEditKeepsTheScrollWithDiagramsAboveIt() throws Exception {
    String document = longDocument("flowchart LR\n  A --> B --> C");
    onFx(() -> {
      view.setMarkdown(document);
      return null;
    });
    waitUntil("the diagrams", this::allDrawn);
    js("document.documentElement.scrollTop = document.body.scrollTop = 1000000");
    int bottom = scroll();
    assertTrue(bottom > 500, "scrolled to " + bottom);

    onFx(() -> {
      view.setMarkdown(document + "\nOne more line.\n");
      return null;
    });
    waitUntil("the diagrams again", this::allDrawn);
    waitUntil("the scroll back at " + bottom, () -> Math.abs(
        ((Number) view.script("document.documentElement.scrollTop || document.body.scrollTop")).intValue() - bottom) <= 2);
    // And still there after the next frames
    js("window.__frames = 0; (function f() { if (++window.__frames < 5) window.requestAnimationFrame(f); })()");
    waitUntil("five frames", () -> ((Number) view.script("window.__frames")).intValue() >= 5);
    assertTrue(Math.abs(scroll() - bottom) <= 2, "scrolled to " + scroll() + ", not " + bottom);
  }

  @Test
  void theCaretMovingWinsOverAScrollStillBeingKept() throws Exception {
    String document = longDocument("flowchart LR\n  A --> B");
    onFx(() -> {
      view.setMarkdown(document);
      return null;
    });
    waitUntil("the diagrams", this::allDrawn);
    js("document.documentElement.scrollTop = document.body.scrollTop = 1000000");
    // A new diagram, so it's drawn after a pause, which would restore the scroll then; the caret moves to the top first
    onFx(() -> {
      view.setMarkdown(longDocument("flowchart LR\n  X --> Y --> Z"));
      view.scrollToLine(0);
      return null;
    });
    waitUntil("the new diagram", this::allDrawn);
    js("window.__frames = 0; (function f() { if (++window.__frames < 5) window.requestAnimationFrame(f); })()");
    waitUntil("five frames", () -> ((Number) view.script("window.__frames")).intValue() >= 5);
    assertTrue(scroll() < 50, "the caret's place, not the old one: " + scroll());
  }

  @Test
  void theReaderScrollingWinsOverAScrollStillBeingKept() throws Exception {
    String document = longDocument("flowchart LR\n  A --> B");
    onFx(() -> {
      view.setMarkdown(document);
      return null;
    });
    waitUntil("the diagrams", this::allDrawn);
    js("document.documentElement.scrollTop = document.body.scrollTop = 1000000");
    onFx(() -> {
      view.setMarkdown(longDocument("flowchart LR\n  P --> Q --> R"));
      return null;
    });
    // The reader turns the wheel and scrolls to the top before the new diagram is drawn
    js("window.dispatchEvent(new WheelEvent('wheel', {deltaY: -100}));"
        + " document.documentElement.scrollTop = document.body.scrollTop = 0");
    waitUntil("the new diagram", this::allDrawn);
    js("window.__frames = 0; (function f() { if (++window.__frames < 5) window.requestAnimationFrame(f); })()");
    waitUntil("five frames", () -> ((Number) view.script("window.__frames")).intValue() >= 5);
    assertTrue(scroll() < 50, "where the reader went, not the old place: " + scroll());
  }

  // --------------------------------------------------------------------------------------------------- finding 5

  @Test
  void switchingThemesQuicklyStillDrawsTheDiagrams() throws Exception {
    onFx(() -> {
      view.setMarkdown("```mermaid\nflowchart LR\n  A --> B\n```\n\n```mermaid\nsequenceDiagram\n  A->>B: hi\n```\n");
      return null;
    });
    waitUntil("the light diagrams", this::allDrawn);
    onFx(() -> {
      view.setTheme(Theme.DARK);
      view.setTheme(Theme.LIGHT);
      return null;
    });
    waitUntil("the light diagrams again", this::allDrawn);
    onFx(() -> {
      view.setTheme(Theme.DARK);
      view.setTheme(Theme.LIGHT);
      view.setTheme(Theme.DARK);
      return null;
    });
    waitUntil("the dark diagrams", this::allDrawn);
  }

  /** Mermaid draws into class="mermaid" by itself, past the cleaning: only the view may draw, and only its own. */
  @Test
  void onlyTheViewDrawsDiagrams() throws Exception {
    // Outside the body, which updates replace, before Mermaid is loaded
    js("var d = document.createElement('div'); d.id = 'planted'; d.className = 'mermaid';"
        + " d.textContent = 'flowchart LR\\n  P --> Q'; document.documentElement.appendChild(d)");
    onFx(() -> {
      view.setMarkdown("```mermaid\nflowchart LR\n  A --> B\n```\n");
      return null;
    });
    waitUntil("the diagram", this::allDrawn);
    js("window.__frames = 0; (function f() { if (++window.__frames < 10) window.requestAnimationFrame(f); })()");
    waitUntil("ten frames", () -> ((Number) view.script("window.__frames")).intValue() >= 10);
    assertEquals(false, js("!!document.querySelector('#planted svg')"), "Mermaid drew by itself");
    assertEquals(false, js("document.getElementById('planted').hasAttribute('data-processed')"));
    assertEquals(true, js("Array.prototype.every.call(document.querySelectorAll('div.markdownfx-diagram'),"
        + " function (d) { return d.hasAttribute('data-drawn'); })"), "drawn, but not by the view");
  }

  // ------------------------------------------------------------------------------------------------- local only

  @Test
  void linksReachTheApplicationAsText(@TempDir Path folder) throws Exception {
    List<URI> clicked = new CopyOnWriteArrayList<>();
    onFx(() -> {
      view.setOnLinkClicked(clicked::add);
      view.setBaseUri(folder.toUri());
      view.setMarkdown("[out](https://example.com/a) [next](next.md) [top](#top)\n\n# Top\n");
      return null;
    });
    waitUntil("the links", () -> Boolean.TRUE.equals(view.script("document.querySelectorAll('a').length === 3")));
    js("document.querySelectorAll('a')[0].click(); document.querySelectorAll('a')[1].click();"
        + " document.querySelectorAll('a')[2].click()");
    waitUntil("two links", () -> clicked.size() == 2);
    assertEquals(List.of(URI.create("https://example.com/a"), folder.toUri().resolve("next.md")), clicked);
    assertEquals(true, js("typeof MarkdownFxBridge === 'undefined'"), "no Java object in the page");
  }

  @Test
  void popupsAreRefusedAndThePageStaysThePage() throws Exception {
    onFx(() -> {
      view.setMarkdown("# Here");
      return null;
    });
    waitUntil("the page", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('here')")));
    assertEquals(true, js("window.open('https://example.com/') === null"));
    // Navigated away somehow: it's loaded again, with the same Markdown
    js("window.location.href = 'about:blank#away'");
    waitUntil("the page back", () -> Boolean.TRUE.equals(view.script(
        "typeof __markdownfx === 'object' && !!document.getElementById('here')")));
  }

  @Test
  void nothingIsRequestedFromWhereThePageMayNotLoad() throws Exception {
    // Java reads the Markdown's localhost images: the control that requests are seen
    AtomicInteger allowed = new AtomicInteger();
    HttpServer local = server("127.0.0.1");
    local.createContext("/", exchange -> {
      allowed.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    local.start();
    // Refused: 127.0.0.2 is this machine too, but not an address the page may load from
    AtomicInteger refused = new AtomicInteger();
    HttpServer other;
    try {
      other = server("127.0.0.2");
    } catch (java.io.IOException e) {
      fail("127.0.0.2 can't be listened on here: " + e);
      return;
    }
    other.createContext("/", exchange -> {
      refused.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    other.start();
    String to = "http://127.0.0.2:" + other.getAddress().getPort();
    onFx(() -> {
      view.setMarkdown("![remote](" + to + "/md.png)\n\n<img src=\"" + to + "/html.png\">\n\n"
          + "![control](http://127.0.0.1:" + local.getAddress().getPort() + "/control.png)\n");
      return null;
    });
    waitUntil("the control request", () -> allowed.get() > 0);
    int byJava = allowed.get();
    // The policy, if HTML ever got past the renderer: an image put in by script, from there, and from localhost too
    js("window.__blocked = 0; ['" + to + "/script.png', 'http://127.0.0.1:" + local.getAddress().getPort()
        + "/script.png'].forEach(function (src) { var i = new Image(); i.onerror = function () { window.__blocked++; };"
        + " i.src = src; document.body.appendChild(i); })");
    waitUntil("refused", () -> ((Number) view.script("window.__blocked")).intValue() == 2);
    assertEquals(0, refused.get(), "requests to where the page may not load");
    assertEquals(byJava, allowed.get(), "requests by WebView itself to localhost");
    assertNull(js("document.querySelector('img[src*=\"127.0.0.2\"]:not([src*=\"script\"])')"));
    assertFalse(String.valueOf(js("document.body.innerHTML")).contains("<img src=\"" + to + "/html.png"));
  }

  /** The policy has no file: for images: a real image, which loads as data:, doesn't load from its file. */
  @Test
  void aLocalImagePutInByScriptIsRefusedByThePolicy(@TempDir Path folder) throws Exception {
    java.awt.image.BufferedImage pixel = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
    pixel.setRGB(0, 0, 0xff0000);
    java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
    assertTrue(javax.imageio.ImageIO.write(pixel, "png", png));
    Path file = Files.write(folder.resolve("pixel.png"), png.toByteArray());
    String data = "data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray());
    String probe = "(function (src, name) { window[name] = 'waiting'; var i = new Image();"
        + " i.onload = function () { window[name] = 'loaded ' + i.naturalWidth + 'x' + i.naturalHeight; };"
        + " i.onerror = function () { window[name] = 'refused'; }; i.src = src; document.body.appendChild(i); })";
    onFx(() -> {
      view.setMarkdown("# Pixel");
      return null;
    });
    waitUntil("the page", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('pixel')")));

    // The control first: the same bytes are an image this WebView shows
    js(probe + "(" + PageText.js(data) + ", '__control')");
    waitUntil("the control", () -> !"waiting".equals(view.script("window.__control")));
    assertEquals("loaded 1x1", js("window.__control"));

    // The second control: without the policy, a page loaded the same way shows the file
    javafx.scene.web.WebEngine plain = onFx(() -> {
      javafx.scene.web.WebEngine engine = new javafx.scene.web.WebEngine();
      engine.loadContent("<!DOCTYPE html><html><body></body></html>");
      return engine;
    });
    waitUntil("the plain page", () -> plain.getLoadWorker().getState() == javafx.concurrent.Worker.State.SUCCEEDED);
    onFx(() -> plain.executeScript(probe + "(" + PageText.js(file.toUri().toString()) + ", '__file')"));
    waitUntil("the file in the plain page", () -> !"waiting".equals(plain.executeScript("window.__file")));
    assertEquals("loaded 1x1", onFx(() -> plain.executeScript("window.__file")), "without the policy");

    js(probe + "(" + PageText.js(file.toUri().toString()) + ", '__file')");
    waitUntil("the file image", () -> !"waiting".equals(view.script("window.__file")));
    assertEquals("refused", js("window.__file"), file.toUri().toString());
  }

  // ------------------------------------------------------------------------------------------- localhost images

  private static byte[] png(int width, int height, int rgb) throws java.io.IOException {
    java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
    for (int x = 0; x < width; x++) {
      for (int y = 0; y < height; y++) {
        image.setRGB(x, y, rgb);
      }
    }
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(image, "png", out);
    return out.toByteArray();
  }

  private static String dataOf(byte[] png) {
    return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
  }

  /** Serves {@code body} as a PNG at {@code path}, counting requests, after {@code gate} opens if there is one. */
  private static void servePng(HttpServer server, String path, byte[] body, AtomicInteger requests,
      CountDownLatch gate) {
    server.createContext(path, exchange -> {
      requests.incrementAndGet();
      try {
        if (gate != null) {
          gate.await(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        exchange.getResponseHeaders().add("Content-Type", "image/png");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      } catch (InterruptedException | java.io.IOException e) {
        // Gone: the client stopped
      } finally {
        exchange.close();
      }
    });
  }

  private void setMarkdown(String markdown) throws Exception {
    onFx(() -> {
      view.setMarkdown(markdown);
      return null;
    });
  }

  private Object srcs() throws Exception {
    return js("Array.prototype.map.call(document.querySelectorAll('img'), function (i) {"
        + " return i.getAttribute('src') || ''; }).join('\\n')");
  }

  private void frames(int count) throws Exception {
    js("window.__frames = 0; (function f() { if (++window.__frames < " + count + ") window.requestAnimationFrame(f); })()");
    waitUntil(count + " frames", () -> ((Number) view.script("window.__frames")).intValue() >= count);
  }

  @Test
  void localhostImagesArriveThroughJavaAndOnlyOnce() throws Exception {
    byte[] red = png(2, 2, 0xff0000);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    servePng(server, "/red.png", red, requests, new CountDownLatch(0));
    server.start();
    String image = "http://127.0.0.1:" + server.getAddress().getPort() + "/red.png";
    setMarkdown("# Pictures\n\n![red](" + image + ")\n");
    waitUntil("the image", () -> dataOf(red).equals(view.script("document.querySelector('img').getAttribute('src')")));
    assertEquals(true, js("document.querySelector('img').naturalWidth === 2"));
    // Typing: rendered again each time, never downloaded again
    for (int i = 0; i < 10; i++) {
      setMarkdown("# Pictures\n\n![red](" + image + ")\n\nTyping " + i + "\n");
    }
    waitUntil("the last edit", () -> String.valueOf(view.script("document.body.textContent")).contains("Typing 9"));
    assertEquals(dataOf(red), js("document.querySelector('img').getAttribute('src')"));
    assertEquals(1, requests.get());
    assertEquals(1, (int) onFx(() -> view.localhostDownloads()));
    // Shown, and still told to the cache as the document's, so it isn't dropped to make room
    assertEquals(List.of(URI.create(image)), onFx(() -> view.wantedImages()));
    assertFalse(String.valueOf(js("document.body.innerHTML")).contains("src=\"http"));
  }

  @Test
  void theViewItselfRequestsNothingOverHttp() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    server.start();
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    String also = "http://localhost:" + server.getAddress().getPort();
    setMarkdown("# Here");
    waitUntil("the page", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('here')")));
    js("window.__refused = 0; var count = function () { window.__refused++; };"
        + " ['" + at + "/a.png', '" + also + "/b.png'].forEach(function (src) {"
        + "   var i = new Image(); i.onerror = count; i.src = src; document.body.appendChild(i); });"
        + " var v = document.createElement('video'); v.onerror = count; v.src = '" + at + "/c.mp4';"
        + " document.body.appendChild(v);"
        + " var d = document.createElement('div'); d.style.width = '10px'; d.style.height = '10px';"
        + " d.style.backgroundImage = 'url(" + at + "/d.png)'; document.body.appendChild(d);");
    waitUntil("the images refused", () -> ((Number) view.script("window.__refused")).intValue() >= 2);
    frames(10);
    assertEquals(0, requests.get(), "requests made by WebView itself");
  }

  @Test
  void refusedLocalhostImagesSayWhy() throws Exception {
    AtomicInteger followed = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    server.createContext("/moved.png", exchange -> {
      exchange.getResponseHeaders().add("Location", at + "/target.png");
      exchange.sendResponseHeaders(302, -1);
      exchange.close();
    });
    servePng(server, "/target.png", png(1, 1, 0), followed, new CountDownLatch(0));
    server.createContext("/page.png", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "text/html");
      exchange.sendResponseHeaders(200, 3);
      exchange.getResponseBody().write("<p>".getBytes(StandardCharsets.UTF_8));
      exchange.close();
    });
    server.createContext("/untyped.png", exchange -> {
      exchange.sendResponseHeaders(200, 3);
      exchange.getResponseBody().write(new byte[3]);
      exchange.close();
    });
    AtomicLong sent = new AtomicLong();
    server.createContext("/huge.png", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "image/png");
      exchange.sendResponseHeaders(200, 0);
      byte[] chunk = new byte[64 * 1024];
      try (var out = exchange.getResponseBody()) {
        for (int i = 0; i < 1024; i++) {
          out.write(chunk);
          sent.addAndGet(chunk.length);
        }
      } catch (java.io.IOException e) {
        // Stopped by the client
      }
    });
    server.start();
    setMarkdown("![moved](" + at + "/moved.png) ![page](" + at + "/page.png) ![untyped](" + at + "/untyped.png)"
        + " ![huge](" + at + "/huge.png) ![missing](" + at + "/missing.png)\n");
    waitUntil("five refusals", () -> ((Number) view.script(
        "document.querySelectorAll('span.markdownfx-blocked').length")).intValue() == 5);
    String titles = String.valueOf(js("Array.prototype.map.call(document.querySelectorAll('span.markdownfx-blocked'),"
        + " function (s) { return s.getAttribute('title'); }).join('\\n')"));
    for (String why : List.of("redirect, which isn't followed", "text/html, and only images", "of no type",
        "larger than 16 MB", "answered 404")) {
      assertTrue(titles.contains(why), why + " in " + titles);
    }
    assertEquals(0, followed.get(), "the redirect followed");
    assertTrue(sent.get() < 64L * 1024 * 1024, "the whole huge image was read: " + sent.get());
    assertEquals(0, ((Number) js("document.querySelectorAll('img').length")).intValue());
  }

  @Test
  void aLateImageDoesntChangeTheNextDocument() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    servePng(server, "/slow.png", png(1, 1, 0xff0000), requests, gate);
    server.start();
    setMarkdown("# A\n\n![slow](http://127.0.0.1:" + server.getAddress().getPort() + "/slow.png)\n");
    waitUntil("the request", () -> requests.get() == 1);
    setMarkdown("# B\n\n![other](missing.png)\n");
    waitUntil("document B", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('b')")));
    gate.countDown();
    // The answer is in this view's cache, and nothing else changes
    URI slow = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/slow.png");
    waitUntil("the answer", () -> view.knowsImage(slow));
    frames(10);
    assertEquals(true, js("!!document.getElementById('b') && !document.getElementById('a')"));
    assertEquals(0, ((Number) js("document.querySelectorAll('img').length")).intValue(), "an image in document B");
  }

  @Test
  void anAnswerFromBeforeARefreshDoesntOverwriteTheNewOne() throws Exception {
    byte[] red = png(1, 1, 0xff0000);
    byte[] blue = png(1, 1, 0x0000ff);
    CountDownLatch gate = new CountDownLatch(1);
    CountDownLatch oldAnswered = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    server.createContext("/color.png", exchange -> {
      boolean first = requests.incrementAndGet() == 1;
      try {
        if (first) {
          gate.await(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        byte[] body = first ? red : blue;
        exchange.getResponseHeaders().add("Content-Type", "image/png");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      } catch (InterruptedException | java.io.IOException e) {
        // Gone
      } finally {
        exchange.close();
        if (first) {
          oldAnswered.countDown();
        }
      }
    });
    server.start();
    setMarkdown("![color](http://127.0.0.1:" + server.getAddress().getPort() + "/color.png)\n");
    waitUntil("the first request", () -> requests.get() == 1);
    onFx(() -> {
      view.refreshImages();
      return null;
    });
    waitUntil("blue", () -> dataOf(blue).equals(view.script("document.querySelector('img').getAttribute('src')")));
    gate.countDown();
    assertTrue(oldAnswered.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    frames(10);
    assertEquals(dataOf(blue), js("document.querySelector('img').getAttribute('src')"));
    // Rendered again, from what the view keeps: still the new one
    setMarkdown("![color](http://127.0.0.1:" + server.getAddress().getPort() + "/color.png)\n\nEdited.\n");
    waitUntil("the edit", () -> String.valueOf(view.script("document.body.textContent")).contains("Edited"));
    frames(5);
    assertEquals(dataOf(blue), srcs());
  }

  @Test
  void moreImagesThanFitAtOnceAllArriveFewAtATime() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    AtomicInteger active = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    byte[] pixel = png(1, 1, 0x00ff00);
    HttpServer server = server("127.0.0.1");
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      most.accumulateAndGet(active.incrementAndGet(), Math::max);
      try {
        Thread.sleep(20);
        exchange.getResponseHeaders().add("Content-Type", "image/png");
        exchange.sendResponseHeaders(200, pixel.length);
        exchange.getResponseBody().write(pixel);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        active.decrementAndGet();
        exchange.close();
      }
    });
    server.start();
    StringBuilder document = new StringBuilder("# Many\n\n");
    for (int i = 0; i < 100; i++) {
      document.append("![").append(i).append("](http://127.0.0.1:").append(server.getAddress().getPort())
          .append('/').append(i).append(".png)\n");
    }
    setMarkdown(document.toString());
    waitUntil("all 100", () -> ((Number) view.script("Array.prototype.filter.call(document.querySelectorAll('img'),"
        + " function (i) { return (i.getAttribute('src') || '').indexOf('data:image/png') === 0; }).length")).intValue() == 100);
    assertEquals(100, requests.get());
    assertTrue(most.get() <= LocalhostImages.ACTIVE, "at once: " + most.get());
  }

  @Test
  void oneImageInManyPlacesIsDownloadedOnce() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    byte[] pixel = png(1, 1, 0xff00ff);
    HttpServer server = server("127.0.0.1");
    servePng(server, "/same.png", pixel, requests, gate);
    server.start();
    String image = "![same](http://127.0.0.1:" + server.getAddress().getPort() + "/same.png)";
    setMarkdown(String.join("\n\n", image, image, image, image, image));
    waitUntil("the request", () -> requests.get() == 1);
    setMarkdown(String.join("\n\n", image, image, image, image, image, "And typing."));
    gate.countDown();
    waitUntil("all five", () -> String.valueOf(view.script("document.querySelectorAll('img[src^=\"data:image/png\"]').length"))
        .equals("5"));
    assertEquals(1, requests.get());
  }

  @Test
  void eachViewKeepsItsOwnImages() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    byte[] pixel = png(1, 1, 0xffff00);
    HttpServer server = server("127.0.0.1");
    servePng(server, "/shared.png", pixel, requests, new CountDownLatch(0));
    server.start();
    String image = "![shared](http://127.0.0.1:" + server.getAddress().getPort() + "/shared.png)\n";
    MarkdownView other = onFx(() -> {
      MarkdownView second = new MarkdownView(image);
      Stage window = new Stage();
      window.setScene(new Scene(second, 320, 200));
      window.show();
      second.getProperties().put("stage", window);
      return second;
    });
    try {
      setMarkdown(image);
      waitUntil("the image here", () -> String.valueOf(view.script("document.querySelector('img') &&"
          + " document.querySelector('img').getAttribute('src')")).startsWith("data:image/png"));
      waitUntil("the image there", () -> String.valueOf(other.script("document.querySelector('img') &&"
          + " document.querySelector('img').getAttribute('src')")).startsWith("data:image/png"));
      assertEquals(2, requests.get());
      onFx(() -> {
        view.refreshImages();
        return null;
      });
      waitUntil("read again here", () -> requests.get() == 3);
      onFx(() -> {
        other.setMarkdown(image + "\nEdited.\n");
        return null;
      });
      waitUntil("the edit there", () -> String.valueOf(other.script("document.body.textContent")).contains("Edited"));
      frames(5);
      assertEquals(3, requests.get(), "the other view read it again");
    } finally {
      onFx(() -> {
        ((Stage) other.getProperties().get("stage")).close();
        return null;
      });
    }
  }

  @Test
  void anArrivingImageKeepsTheScroll() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    byte[] tall = png(4, 600, 0x336699);
    HttpServer server = server("127.0.0.1");
    servePng(server, "/tall.png", tall, requests, gate);
    server.start();
    StringBuilder document = new StringBuilder("# Long\n\n![tall](http://127.0.0.1:" + server.getAddress().getPort()
        + "/tall.png)\n\n");
    for (int i = 0; i < 80; i++) {
      document.append("Paragraph ").append(i).append(", long enough to take a line of its own in the view.\n\n");
    }
    setMarkdown(document.toString());
    waitUntil("the request", () -> requests.get() == 1);
    js("document.documentElement.scrollTop = document.body.scrollTop = 1500");
    int before = scroll();
    assertTrue(before > 1000, "scrolled to " + before);
    setMarkdown(document + "One more line.\n");
    waitUntil("the edit", () -> String.valueOf(view.script("document.body.textContent")).contains("One more line"));
    gate.countDown();
    waitUntil("the image", () -> String.valueOf(view.script("document.querySelector('img').getAttribute('src')"))
        .startsWith("data:image/png"));
    frames(5);
    assertTrue(Math.abs(scroll() - before) <= 2, "scrolled to " + scroll() + ", not " + before);
  }

  @Test
  void exportsHaveEveryLocalhostImageOfTheirDocument() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    byte[] pixel = png(1, 1, 0x123456);
    HttpServer server = server("127.0.0.1");
    servePng(server, "/export.png", pixel, requests, gate);
    server.start();
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    setMarkdown("# Exported\n\n![export](" + at + "/export.png)\n");
    waitUntil("the request", () -> requests.get() == 1);
    String now = onFx(() -> view.getHtml());
    assertTrue(now.contains("not downloaded yet"), now);
    CompletableFuture<String> export = onFx(() -> view.exportHtml());
    setMarkdown("# Changed meanwhile\n");
    gate.countDown();
    String page = export.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertTrue(page.contains("src=\"" + dataOf(pixel) + "\""), page);
    assertTrue(page.contains("Exported") && !page.contains("Changed meanwhile"), "a snapshot");
    assertFalse(page.contains("src=\"http"), page);
    assertEquals(1, requests.get(), "downloaded once, for the view and the export");
    assertTrue(page.contains("img-src data:;"), "the strict policy");
  }

  @Test
  void diagramsAreDrawnUnderTheStrictPolicy() throws Exception {
    assertTrue(String.valueOf(js("document.querySelector('meta[http-equiv]').getAttribute('content')"))
        .contains("img-src data:;"));
    setMarkdown("```mermaid\nflowchart LR\n  A --> B\n```\n");
    waitUntil("the diagram", this::allDrawn);
    assertEquals(0, ((Number) js("document.querySelectorAll('div.markdownfx-diagram [href]:not([href^=\"#\"]),"
        + " div.markdownfx-diagram [src]').length")).intValue());
  }

  // ------------------------------------------------------------------------------------------------- no media, dispose

  /** A second of a 440 Hz tone, as a WAV file. */
  private static byte[] tone() {
    int rate = 8000;
    java.nio.ByteBuffer wav = java.nio.ByteBuffer.allocate(44 + rate * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + rate * 2).put("WAVE".getBytes(StandardCharsets.US_ASCII));
    wav.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1).putInt(rate)
        .putInt(rate * 2).putShort((short) 2).putShort((short) 16);
    wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(rate * 2);
    for (int i = 0; i < rate; i++) {
      wav.putShort((short) (Math.sin(2 * Math.PI * 440 * i / rate) * 3000));
    }
    return wav.array();
  }

  private static final String PROBE_MEDIA = "(function (tag, src, name) { window[name] = 'waiting';"
      + " var m = document.createElement(tag); m.preload = 'auto';"
      + " m.onloadedmetadata = function () { window[name] = 'loaded'; };"
      + " m.onerror = function () { window[name] = 'refused ' + (m.error ? m.error.code : '?'); };"
      + " m.src = src; document.body.appendChild(m); m.load(); })";

  @Test
  void theViewLoadsNoMediaAtAllFromAnywhere(@TempDir Path folder) throws Exception {
    Path wav = Files.write(folder.resolve("tone.wav"), tone());
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      exchange.getResponseHeaders().add("Content-Type", "audio/wav");
      exchange.sendResponseHeaders(200, tone().length);
      exchange.getResponseBody().write(tone());
      exchange.close();
    });
    server.start();
    int port = server.getAddress().getPort();

    // The control: without the policy, a page loaded the same way loads the local file
    javafx.scene.web.WebEngine plain = onFx(() -> {
      javafx.scene.web.WebEngine engine = new javafx.scene.web.WebEngine();
      engine.loadContent("<!DOCTYPE html><html><body></body></html>");
      return engine;
    });
    waitUntil("the plain page", () -> plain.getLoadWorker().getState() == javafx.concurrent.Worker.State.SUCCEEDED);
    onFx(() -> plain.executeScript(PROBE_MEDIA + "('audio', " + PageText.js(wav.toUri().toString()) + ", '__control')"));
    waitUntil("the control", () -> !"waiting".equals(plain.executeScript("window.__control")));
    assertEquals("loaded", onFx(() -> plain.executeScript("window.__control")), "without the policy");

    setMarkdown("# Here");
    waitUntil("the page", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('here')")));
    String data = "data:audio/wav;base64," + Base64.getEncoder().encodeToString(tone());
    String[][] cases = {
        {"audio", wav.toUri().toString()}, {"video", wav.toUri().toString()},
        {"audio", "http://127.0.0.1:" + port + "/a.wav"}, {"video", "http://127.0.0.1:" + port + "/v.mp4"},
        {"audio", "http://localhost:" + port + "/b.wav"}, {"audio", data},
    };
    for (int i = 0; i < cases.length; i++) {
      js(PROBE_MEDIA + "('" + cases[i][0] + "', " + PageText.js(cases[i][1]) + ", '__m" + i + "')");
    }
    for (int i = 0; i < cases.length; i++) {
      String name = "__m" + i;
      waitUntil(cases[i][0] + " " + cases[i][1], () -> !"waiting".equals(view.script("window." + name)));
      assertTrue(String.valueOf(js("window." + name)).startsWith("refused"), cases[i][0] + " " + cases[i][1] + ": "
          + js("window." + name));
    }
    assertEquals(0, requests.get(), "requests made by WebView for media");
  }

  @Test
  void mediaInTheMarkdownNeverBecomesAPlayerInThePage(@TempDir Path folder) throws Exception {
    Files.write(folder.resolve("tone.wav"), tone());
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    server.start();
    onFx(() -> {
      view.setBaseUri(folder.toUri());
      view.setMarkdown("![Meeting](tone.wav)\n\n![Demo](videos/demo.mp4)\n\n![Remote](http://127.0.0.1:"
          + server.getAddress().getPort() + "/talk.mp3)\n");
      return null;
    });
    waitUntil("three placeholders", () -> ((Number) view.script(
        "document.querySelectorAll('span.markdownfx-media').length")).intValue() == 3);
    assertEquals(0, ((Number) js("document.querySelectorAll('audio, video, source').length")).intValue());
    frames(5);
    assertEquals(0, requests.get());
  }

  @Test
  void disposingLetsGoOfEverythingAndStaysDisposed() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    CountDownLatch imageGone = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    // An image that trickles: its transfer must stop
    server.createContext("/slow.png", exchange -> {
      requests.incrementAndGet();
      exchange.getResponseHeaders().add("Content-Type", "image/png");
      exchange.sendResponseHeaders(200, 1000);
      try (var out = exchange.getResponseBody()) {
        for (int i = 0; i < 1000; i++) {
          out.write(0);
          out.flush();
          Thread.sleep(50);
        }
      } catch (java.io.IOException | InterruptedException e) {
        imageGone.countDown();
      }
    });
    server.createContext("/slow.md", exchange -> {
      try {
        gate.await(WAIT.toSeconds(), TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      byte[] body = "# Late".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    setMarkdown("# Before\n\n![slow](" + at + "/slow.png)\n");
    waitUntil("the image request", () -> requests.get() == 1);
    CompletableFuture<String> export = onFx(() -> view.exportHtml());
    CompletableFuture<Void> load = onFx(() -> view.load(URI.create(at + "/slow.md")));

    onFx(() -> {
      view.dispose();
      view.dispose();
      return null;
    });
    assertTrue(onFx(() -> view.isDisposed()));
    assertTrue(load.isCancelled(), "the load");
    assertTrue(export.isCompletedExceptionally(), "the export");
    assertTrue(imageGone.await(WAIT.toSeconds(), TimeUnit.SECONDS), "the image transfer");

    // The late answer, setting things, a theme change, moving the page: nothing comes back
    gate.countDown();
    onFx(() -> {
      view.setMarkdown("# After");
      view.setTheme(Theme.DARK);
      view.refreshImages();
      return null;
    });
    // Nothing happening can't be waited for: give the late answer time to arrive, then look
    Thread.sleep(500);
    onFx(() -> null);
    assertEquals("# After", onFx(() -> view.getMarkdown()), "the late load changed it");
    assertNull(js("1"), "the view says it's ready");
    Object runtime = onFx(() -> view.engineForTest().executeScript("typeof __markdownfx"));
    assertEquals("undefined", runtime, "the page was loaded again");
    assertTrue(onFx(() -> view.load(URI.create(at + "/slow.md"))).isCancelled());
  }

  // ------------------------------------------------------------------------------------------- loads and the base

  /**
   * Serves Markdown a byte at a time at {@code path}, counting down {@code sending} once it has begun, and {@code
   * gone} when the client stops reading.
   */
  private static void trickleMarkdown(HttpServer server, String path, CountDownLatch sending, CountDownLatch gone) {
    server.createContext(path, exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, 2000);
      sending.countDown();
      try (var out = exchange.getResponseBody()) {
        for (int i = 0; i < 2000; i++) {
          out.write('x');
          out.flush();
          Thread.sleep(25);
        }
      } catch (java.io.IOException | InterruptedException e) {
        gone.countDown();
      }
    });
  }

  @Test
  void aSupersededOrDisposedLoadStopsItsTransfer(@TempDir Path folder) throws Exception {
    CountDownLatch firstSending = new CountDownLatch(1);
    CountDownLatch firstGone = new CountDownLatch(1);
    CountDownLatch secondSending = new CountDownLatch(1);
    CountDownLatch secondGone = new CountDownLatch(1);
    HttpServer server = server("127.0.0.1");
    trickleMarkdown(server, "/first.md", firstSending, firstGone);
    trickleMarkdown(server, "/second.md", secondSending, secondGone);
    server.start();
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    Path local = Files.writeString(folder.resolve("local.md"), "# Local");

    CompletableFuture<Void> first = onFx(() -> view.load(URI.create(at + "/first.md")));
    // A load cut short before it connects has no connection to close: this one is under way
    assertTrue(firstSending.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    onFx(() -> view.load(local.toUri())).get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertTrue(first.isCancelled());
    assertTrue(firstGone.await(WAIT.toSeconds(), TimeUnit.SECONDS), "the superseded transfer goes on");

    CompletableFuture<Void> second = onFx(() -> view.load(URI.create(at + "/second.md")));
    assertTrue(secondSending.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    onFx(() -> {
      view.dispose();
      return null;
    });
    assertTrue(second.isCancelled());
    assertTrue(secondGone.await(WAIT.toSeconds(), TimeUnit.SECONDS), "the transfer goes on after dispose");
  }

  @Test
  void theOldDocumentIsNeverAskedForAgainstTheNewBase(@TempDir Path folder) throws Exception {
    AtomicInteger strays = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    server.createContext("/docs/pic.png", exchange -> {
      strays.incrementAndGet();
      exchange.sendResponseHeaders(404, -1);
      exchange.close();
    });
    server.createContext("/docs/next.md", exchange -> {
      byte[] body = "# Next".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    URI docs = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/docs/");
    String old = "# Old\n\n![pic](pic.png)\n";

    // Changed together by the application
    onFx(() -> {
      view.setBaseUri(folder.toUri());
      view.setMarkdown(old);
      return null;
    });
    waitUntil("the old document", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('old')")));
    onFx(() -> {
      view.batch(() -> {
        view.setBaseUri(docs);
        view.setMarkdown("# New\n");
      });
      return null;
    });
    waitUntil("the new document", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('new')")));

    // And by load()
    onFx(() -> {
      view.batch(() -> {
        view.setBaseUri(folder.toUri());
        view.setMarkdown(old);
      });
      return null;
    });
    waitUntil("the old document again", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('old')")));
    onFx(() -> view.load(docs.resolve("next.md"))).get(WAIT.toSeconds(), TimeUnit.SECONDS);
    waitUntil("the loaded document", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('next')")));
    frames(5);
    assertEquals(0, strays.get(), "the old document's image asked for against the new base");
  }

  // ------------------------------------------------------------------------------------------- observer and policy

  private List<ResourceEvent> observe() throws Exception {
    List<ResourceEvent> events = new CopyOnWriteArrayList<>();
    onFx(() -> {
      view.setResourceObserver(events::add);
      return null;
    });
    return events;
  }

  private static List<ResourceEvent> of(List<ResourceEvent> events, ResourceEvent.Phase phase, String written) {
    List<ResourceEvent> found = new ArrayList<>();
    for (ResourceEvent event : events) {
      if (event.phase() == phase && written.equals(event.written())) {
        found.add(event);
      }
    }
    return found;
  }

  @Test
  void theObserverIsToldOfEveryAcquisitionOnce(@TempDir Path folder) throws Exception {
    byte[] pixel = png(3, 3, 0x00aa00);
    Files.write(folder.resolve("local.png"), pixel);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    servePng(server, "/remote.png", pixel, requests, new CountDownLatch(0));
    server.start();
    String localhost = "http://127.0.0.1:" + server.getAddress().getPort() + "/remote.png";
    List<ResourceEvent> events = observe();
    String document = "![local](local.png) ![lh](" + localhost + ") ![far](https://example.com/far.png)\n";
    onFx(() -> {
      view.batch(() -> {
        view.setBaseUri(folder.toUri());
        view.setMarkdown(document);
      });
      return null;
    });
    waitUntil("the localhost image", () -> !of(events, ResourceEvent.Phase.COMPLETED, localhost).isEmpty());
    for (int i = 0; i < 5; i++) {
      setMarkdown(document + "\nTyping " + i + "\n");
    }
    waitUntil("the last edit", () -> String.valueOf(view.script("document.body.textContent")).contains("Typing 4"));
    frames(5);

    ResourceEvent read = of(events, ResourceEvent.Phase.COMPLETED, "local.png").get(0);
    assertEquals(ResourceEvent.Source.FILE, read.source());
    assertEquals(pixel.length, read.bytes());
    assertEquals(folder.toUri().resolve("local.png"), read.resolved());
    // Rendered six times: had already, told once
    assertEquals(1, of(events, ResourceEvent.Phase.CACHE_HIT, "local.png").size());

    ResourceEvent far = of(events, ResourceEvent.Phase.REFUSED, "https://example.com/far.png").get(0);
    assertEquals(ResourceEvent.Source.OTHER, far.source());
    assertEquals(1, of(events, ResourceEvent.Phase.REFUSED, "https://example.com/far.png").size());

    ResourceEvent started = of(events, ResourceEvent.Phase.STARTED, localhost).get(0);
    ResourceEvent done = of(events, ResourceEvent.Phase.COMPLETED, localhost).get(0);
    assertEquals(started.id(), done.id());
    assertEquals(ResourceEvent.Source.LOCALHOST, done.source());
    assertEquals(pixel.length, done.bytes());
    assertEquals(1, of(events, ResourceEvent.Phase.CACHE_HIT, localhost).size());
    assertEquals(1, requests.get());
  }

  @Test
  void loadsAreToldWithProgressAndCancellation(@TempDir Path folder) throws Exception {
    byte[] big = "x".repeat(400_000).getBytes(StandardCharsets.UTF_8);
    CountDownLatch slowSending = new CountDownLatch(1);
    CountDownLatch slowGone = new CountDownLatch(1);
    HttpServer server = server("127.0.0.1");
    server.createContext("/big.md", exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "text/markdown");
      exchange.sendResponseHeaders(200, big.length);
      try (var out = exchange.getResponseBody()) {
        for (int i = 0; i < 10; i++) {
          out.write(big, i * 40_000, 40_000);
          out.flush();
          Thread.sleep(150);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
    trickleMarkdown(server, "/slow.md", slowSending, slowGone);
    server.start();
    String at = "http://127.0.0.1:" + server.getAddress().getPort();
    List<ResourceEvent> events = observe();

    onFx(() -> view.load(URI.create(at + "/big.md"))).get(WAIT.toSeconds(), TimeUnit.SECONDS);
    waitUntil("the completed load", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.COMPLETED));
    List<ResourceEvent> load = new ArrayList<>(events);
    assertEquals(ResourceEvent.Phase.STARTED, load.get(0).phase());
    assertEquals(ResourceEvent.Kind.MARKDOWN, load.get(0).kind());
    assertNull(load.get(0).written());
    long progress = load.stream().filter(e -> e.phase() == ResourceEvent.Phase.PROGRESS).count();
    assertTrue(progress >= 2, "progress told " + progress + " times");
    ResourceEvent completed = load.stream().filter(e -> e.phase() == ResourceEvent.Phase.COMPLETED).findFirst().get();
    assertEquals(big.length, completed.bytes());
    assertTrue(load.stream().allMatch(e -> e.id() == completed.id()), "one acquisition");

    events.clear();
    CompletableFuture<Void> slow = onFx(() -> view.load(URI.create(at + "/slow.md")));
    waitUntil("the slow load started", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.STARTED));
    assertTrue(slowSending.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    onFx(() -> view.load(Files.writeString(folder.resolve("other.md"), "# Other").toUri()))
        .get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertTrue(slow.isCancelled());
    waitUntil("the cancel told", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.CANCELLED
        && String.valueOf(e.resolved()).endsWith("/slow.md")));
    assertTrue(slowGone.await(WAIT.toSeconds(), TimeUnit.SECONDS));
  }

  @Test
  void thePolicyCanOnlyRefuse(@TempDir Path folder) throws Exception {
    byte[] pixel = png(2, 2, 0x0000aa);
    Files.write(folder.resolve("local.png"), pixel);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    servePng(server, "/lh.png", pixel, requests, new CountDownLatch(0));
    server.start();
    String localhost = "http://127.0.0.1:" + server.getAddress().getPort() + "/lh.png";
    List<ResourceRequest> asked = new CopyOnWriteArrayList<>();
    List<ResourceEvent> events = observe();
    onFx(() -> {
      view.setResourcePolicy(request -> {
        asked.add(request);
        return request.source() == ResourceEvent.Source.LOCALHOST
            ? ResourcePolicy.Decision.refuse("no localhost here")
            : ResourcePolicy.Decision.allow();
      });
      view.batch(() -> {
        view.setBaseUri(folder.toUri());
        view.setMarkdown("![local](local.png) ![lh](" + localhost + ") ![far](https://example.com/far.png)\n");
      });
      return null;
    });
    waitUntil("the refusal shown", () -> String.valueOf(view.script("document.body.innerHTML"))
        .contains("refused by the application: no localhost here"));
    waitUntil("the local image", () -> String.valueOf(view.script("document.querySelector('img') &&"
        + " document.querySelector('img').getAttribute('src')")).startsWith("data:image/png"));
    frames(5);
    assertEquals(0, requests.get(), "a refused image downloaded");
    assertTrue(asked.stream().noneMatch(r -> r.source() == ResourceEvent.Source.OTHER),
        "asked about what MarkdownFx refuses anyway");
    ResourceEvent refused = of(events, ResourceEvent.Phase.REFUSED, localhost).get(0);
    assertTrue(String.valueOf(refused.reason()).contains("no localhost here"), refused.reason());

    // Typing: the policy isn't asked again
    int before = asked.size();
    for (int i = 0; i < 5; i++) {
      setMarkdown("![local](local.png) ![lh](" + localhost + ")\n\nTyping " + i + "\n");
    }
    waitUntil("the last edit", () -> String.valueOf(view.script("document.body.textContent")).contains("Typing 4"));
    assertEquals(before, asked.size(), "asked again for the same addresses");

    // A new policy: earlier answers forgotten, the document put in again, the image downloaded
    onFx(() -> {
      view.setResourcePolicy(request -> ResourcePolicy.Decision.allow());
      return null;
    });
    waitUntil("the localhost image", () -> requests.get() == 1);

    // One that throws refuses
    onFx(() -> {
      view.setResourcePolicy(request -> {
        throw new IllegalStateException("broken policy");
      });
      return null;
    });
    waitUntil("refused by a failing policy", () -> String.valueOf(view.script("document.body.innerHTML"))
        .contains("the application's policy failed"));
  }

  @Test
  void aLoadThePolicyRefusesIsNeverRead(@TempDir Path folder) throws Exception {
    Path file = Files.writeString(folder.resolve("secret.md"), "# Secret");
    List<ResourceEvent> events = observe();
    onFx(() -> {
      view.setResourcePolicy(request -> request.kind() == ResourceEvent.Kind.MARKDOWN
          ? ResourcePolicy.Decision.refuse("no documents") : ResourcePolicy.Decision.allow());
      return null;
    });
    CompletableFuture<Void> load = onFx(() -> view.load(file.toUri()));
    ExecutionException failed = assertThrows(ExecutionException.class, () -> load.get(WAIT.toSeconds(), TimeUnit.SECONDS));
    assertTrue(String.valueOf(failed.getCause().getMessage()).contains("no documents"));
    assertFalse(onFx(() -> view.getMarkdown()).contains("# Secret"));
    waitUntil("the refusal told", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.REFUSED
        && e.kind() == ResourceEvent.Kind.MARKDOWN));
    assertTrue(events.stream().noneMatch(e -> e.phase() == ResourceEvent.Phase.STARTED));
  }

  @Test
  void anObserverThatThrowsDoesntBreakTheView() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    onFx(() -> {
      view.setResourceObserver(event -> {
        calls.incrementAndGet();
        throw new IllegalStateException("broken observer");
      });
      view.setMarkdown("![far](https://example.com/a.png)\n\n# Still here\n");
      return null;
    });
    waitUntil("the page", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('still-here')")));
    waitUntil("the observer told", () -> calls.get() > 0);
    setMarkdown("# And again\n");
    waitUntil("the next edit", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('and-again')")));
  }

  // ------------------------------------------------------------------------------------- consistent and owned reads

  @Test
  void aDownloadsEventsKeepTheAddressItStartedWith() throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger requests = new AtomicInteger();
    HttpServer server = server("127.0.0.1");
    servePng(server, "/held.png", png(2, 2, 0xaa0000), requests, gate);
    server.start();
    String written = "http://127.0.0.1:" + server.getAddress().getPort() + "/held.png";
    List<ResourceEvent> events = observe();
    setMarkdown("![held](" + written + ")\n");
    waitUntil("the download asked for", () -> requests.get() == 1);
    // The document changes while the transfer goes on: what it said then still holds
    setMarkdown("# Something else\n");
    waitUntil("the new document", () -> Boolean.TRUE.equals(view.script("!!document.getElementById('something-else')")));
    gate.countDown();
    waitUntil("the download told completed", () -> events.stream()
        .anyMatch(e -> e.kind() == ResourceEvent.Kind.IMAGE && e.phase() == ResourceEvent.Phase.COMPLETED));
    ResourceEvent started = events.stream().filter(e -> e.phase() == ResourceEvent.Phase.STARTED).findFirst().get();
    ResourceEvent completed = events.stream().filter(e -> e.phase() == ResourceEvent.Phase.COMPLETED).findFirst().get();
    assertEquals(started.id(), completed.id());
    assertEquals(written, started.written());
    assertEquals(written, completed.written());
  }

  @Test
  void readGoesThroughThePolicyAndTheObserverAndShowsNothing(@TempDir Path folder) throws Exception {
    Path file = Files.writeString(folder.resolve("doc.md"), "# Read only");
    Path secret = Files.writeString(folder.resolve("secret.md"), "# Secret");
    List<ResourceEvent> events = observe();
    onFx(() -> {
      view.setMarkdown("# Shown");
      view.setResourcePolicy(request -> String.valueOf(request.resolved()).endsWith("secret.md")
          ? ResourcePolicy.Decision.refuse("not that one") : ResourcePolicy.Decision.allow());
      return null;
    });
    LocalSource.Loaded loaded = onFx(() -> view.read(file.toUri())).get(WAIT.toSeconds(), TimeUnit.SECONDS);
    assertEquals("# Read only", loaded.markdown());
    assertEquals("# Shown", onFx(() -> view.getMarkdown()));
    waitUntil("the read told", () -> events.stream().anyMatch(e -> e.kind() == ResourceEvent.Kind.MARKDOWN
        && e.phase() == ResourceEvent.Phase.COMPLETED && file.toUri().equals(e.resolved())));

    CompletableFuture<LocalSource.Loaded> refused = onFx(() -> view.read(secret.toUri()));
    ExecutionException failed =
        assertThrows(ExecutionException.class, () -> refused.get(WAIT.toSeconds(), TimeUnit.SECONDS));
    assertTrue(String.valueOf(failed.getCause().getMessage()).contains("not that one"));
    waitUntil("the refusal told", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.REFUSED
        && secret.toUri().equals(e.resolved())));
    assertTrue(events.stream().noneMatch(e -> e.phase() == ResourceEvent.Phase.STARTED
        && secret.toUri().equals(e.resolved())));
  }

  @Test
  void disposingCancelsReads() throws Exception {
    CountDownLatch sending = new CountDownLatch(1);
    CountDownLatch gone = new CountDownLatch(1);
    HttpServer server = server("127.0.0.1");
    trickleMarkdown(server, "/slow.md", sending, gone);
    server.start();
    List<ResourceEvent> events = observe();
    CompletableFuture<LocalSource.Loaded> read =
        onFx(() -> view.read(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/slow.md")));
    assertTrue(sending.await(WAIT.toSeconds(), TimeUnit.SECONDS));
    onFx(() -> {
      view.dispose();
      return null;
    });
    assertTrue(read.isCancelled());
    assertTrue(gone.await(WAIT.toSeconds(), TimeUnit.SECONDS), "the transfer goes on after dispose");
    waitUntil("the cancel told", () -> events.stream().anyMatch(e -> e.phase() == ResourceEvent.Phase.CANCELLED));
    assertTrue(onFx(() -> view.read(URI.create("file:///nothing.md"))).isCancelled(), "read after dispose");
  }
}
