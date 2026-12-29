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
    // Allowed: localhost, as the control that requests are seen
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
    // The policy, if HTML ever got past the renderer: an image put in by script, from there
    js("window.__blocked = 0; var i = new Image(); i.onerror = function () { window.__blocked++; };"
        + " i.src = '" + to + "/script.png'; document.body.appendChild(i)");
    waitUntil("refused", () -> ((Number) view.script("window.__blocked")).intValue() == 1);
    assertEquals(0, refused.get(), "requests to where the page may not load");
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
}
