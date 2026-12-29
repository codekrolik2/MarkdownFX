/*
 * Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 *
 * Adapted from MarkdownJavaFxHtmlPanel of IntelliJ IDEA Community Edition's Markdown plugin (idea/193.7288.26):
 * without IntelliJ, as a JavaFX control with properties, made for local use only. See LOCAL-ONLY.md.
 */
package com.flower.markdownfx;

import static com.flower.markdownfx.PageText.js;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.concurrent.Worker;
import javafx.geometry.HPos;
import javafx.geometry.VPos;
import javafx.scene.layout.Region;
import javafx.scene.text.FontSmoothingType;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebEvent;
import javafx.scene.web.WebView;
import javax.annotation.Nullable;

/**
 * Shows Markdown as GitHub does, in a {@link WebView}, for local use only: nothing from the network, and from local
 * files and localhost only Markdown, images and media. See LOCAL-ONLY.md.
 *
 * <p>Set {@link #markdownProperty() markdown}, and for relative images and links {@link #baseUriProperty() baseUri}, a
 * local folder or localhost; or {@link #load(URI) load} a file. The page is loaded once: changes replace its body, and
 * keep the scroll. Links don't navigate the view: those to an anchor in the page scroll to it, and the others go to
 * {@link #onLinkClickedProperty() onLinkClicked}, for example {@code view.setOnLinkClicked(uri ->
 * getHostServices().showDocument(uri.toString()))} in an {@code Application}. Mermaid diagrams are drawn while {@link
 * #mermaidEnabledProperty() mermaidEnabled}. Use it on the JavaFX thread.
 */
public class MarkdownView extends Region {
  private static final String PROCESS_LINKS = Theme.read("processLinks.js");
  private static final String RUNTIME = Theme.read("markdownfx.js");
  private static final String SCROLL_TO_LINE = Theme.read("scrollToLine.js");
  private static final MarkdownRenderer PLAIN = new MarkdownRenderer(false);
  private static final MarkdownRenderer WITH_MERMAID = new MarkdownRenderer(true);
  private static volatile @Nullable String mermaid;

  private final WebView webView = new WebView();
  private final StringProperty markdown = new SimpleStringProperty(this, "markdown", "");
  private final ObjectProperty<URI> baseUri = new SimpleObjectProperty<>(this, "baseUri");
  private final ObjectProperty<Theme> theme = new SimpleObjectProperty<>(this, "theme", Theme.LIGHT);
  private final ObjectProperty<Consumer<URI>> onLinkClicked = new SimpleObjectProperty<>(this, "onLinkClicked");
  private final BooleanProperty mermaidEnabled = new SimpleBooleanProperty(this, "mermaidEnabled", true);

  /** The page is ours and its scripts are in. */
  private boolean ready;
  /** loadContent was called and hasn't finished. */
  private boolean loading;
  /** Where the page is once loadContent has finished: anywhere else, and it's loaded again. */
  private @Nullable String ownLocation;
  private boolean mermaidLoaded;
  /** What the page has of each local image of the current document: exactly the data sent. */
  private final Map<String, String> sentImages = new HashMap<>();
  /** The load whose result is still wanted, if any: an earlier one is cancelled when a later one starts. */
  private @Nullable CompletableFuture<Void> latestLoad;
  /** For MarkdownViewIT: loads whose result has come back, wanted or not. */
  private int loadsHandled;

  public MarkdownView() {
    getStyleClass().add("markdown-view");
    getChildren().add(webView);
    webView.setContextMenuEnabled(false);
    WebEngine engine = webView.getEngine();
    engine.setJavaScriptEnabled(true);
    engine.setCreatePopupHandler(features -> null);
    engine.setOnAlert(this::alert);
    engine.setConfirmHandler(message -> false);
    engine.setPromptHandler(prompt -> null);
    engine.getLoadWorker().stateProperty().addListener((o, was, is) -> loaded(is));
    engine.locationProperty().addListener((o, was, is) -> guard(is));
    markdown.addListener((o, was, is) -> update());
    baseUri.addListener((o, was, is) -> update());
    mermaidEnabled.addListener((o, was, is) -> update());
    theme.addListener((o, was, is) -> retheme());
    loadPage();
  }

  public MarkdownView(String markdown) {
    this();
    setMarkdown(markdown);
  }

  private void loadPage() {
    ready = false;
    loading = true;
    ownLocation = null;
    webView.getEngine().loadContent(MarkdownRenderer.page(getTheme(), ""));
  }

  private void loaded(Worker.State state) {
    if (state == Worker.State.SUCCEEDED && loading) {
      loading = false;
      WebEngine engine = webView.getEngine();
      ownLocation = engine.getLocation();
      sentImages.clear();
      mermaidLoaded = false;
      engine.executeScript(PROCESS_LINKS);
      engine.executeScript(RUNTIME);
      ready = true;
      update();
    }
  }

  /** If the page ever goes anywhere other than our own content, it's loaded again. */
  private void guard(@Nullable String location) {
    if (!loading && ownLocation != null && !Objects.equals(location, ownLocation)) {
      Platform.runLater(this::loadPage);
    }
  }

  private void update() {
    if (!ready) {
      return;
    }
    boolean diagrams = isMermaidEnabled();
    MarkdownRenderer.Rendered rendered =
        (diagrams ? WITH_MERMAID : PLAIN).render(getMarkdown(), getBaseUri(), false);
    WebEngine engine = webView.getEngine();
    if (rendered.hasMermaid() && !mermaidLoaded) {
      // Our settings at once: Mermaid draws nothing by itself, and our diagrams aren't class="mermaid" anyway
      engine.executeScript(mermaidScript() + "\n;__markdownfx.mermaidLoaded();");
      mermaidLoaded = true;
    }
    // Each image is sent when the page doesn't have exactly this data for it, and the page keeps only those in use
    StringBuilder images = new StringBuilder("{");
    StringBuilder keep = new StringBuilder("[");
    rendered.images().forEach((key, data) -> {
      keep.append(keep.length() > 1 ? "," : "").append(js(key));
      if (!data.equals(sentImages.get(key))) {
        images.append(images.length() > 1 ? "," : "").append(js(key)).append(':').append(js(data));
        sentImages.put(key, data);
      }
    });
    sentImages.keySet().retainAll(rendered.images().keySet());
    engine.executeScript(
        "__markdownfx.update(" + js(rendered.html()) + "," + images.append('}') + "," + keep.append(']') + ","
            + js(mermaidTheme()) + ")");
  }

  private void retheme() {
    if (ready) {
      webView.getEngine()
          .executeScript("__markdownfx.setTheme(" + js(getTheme().css()) + "," + js(mermaidTheme()) + ")");
    } else {
      loadPage();
    }
  }

  private String mermaidTheme() {
    return getTheme() == Theme.DARK ? "dark" : "default";
  }

  private static String mermaidScript() {
    String script = mermaid;
    if (script == null) {
      script = Theme.read("mermaid/mermaid.min.js");
      mermaid = script;
    }
    return script;
  }

  private void alert(WebEvent<String> event) {
    URI target = PageText.linkTarget(event.getData(), getBaseUri());
    Consumer<URI> handler = onLinkClicked.get();
    if (target != null && handler != null) {
      handler.accept(target);
    }
  }

  /**
   * Reads Markdown from a local file, or from localhost, as {@link LocalSource#read(URI)} does, and shows it, with its
   * folder or address as the base. Call it on the JavaFX thread, and not while {@code markdown} or {@code baseUri} are
   * bound.
   *
   * <p>The future completes on the JavaFX thread once the view has the document. If it's refused or fails, the reason
   * is shown in its place, and the future fails with it. A later {@code load} supersedes this one: its future is then
   * completed with a {@link CancellationException}, and its result, whenever it comes, is ignored. Cancelling the
   * future does the same.
   */
  public CompletableFuture<Void> load(URI uri) {
    CompletableFuture<Void> done = new CompletableFuture<>();
    CompletableFuture<Void> superseded = latestLoad;
    latestLoad = done;
    if (superseded != null) {
      superseded.cancel(false);
    }
    var unused =
        LocalSource.read(uri)
            .whenComplete((loaded, failure) -> Platform.runLater(() -> show(done, uri, loaded, failure)));
    return done;
  }

  private void show(
      CompletableFuture<Void> done, URI uri, @Nullable LocalSource.Loaded loaded, @Nullable Throwable failure) {
    loadsHandled++;
    if (latestLoad == done) {
      latestLoad = null;
    }
    if (done.isDone()) {
      // Superseded, or cancelled
      return;
    }
    try {
      if (loaded != null) {
        setBaseUri(loaded.base());
        setMarkdown(loaded.markdown());
        done.complete(null);
      } else {
        String reason = failure == null ? "it couldn't be read" : LocalSource.reason(failure);
        setBaseUri(null);
        setMarkdown(PageText.failed(uri, reason));
        done.completeExceptionally(failure == null ? new IllegalStateException(reason) : unwrap(failure));
      }
    } catch (RuntimeException e) {
      done.completeExceptionally(e);
    }
  }

  private static Throwable unwrap(Throwable failure) {
    Throwable inner = failure.getCause();
    return failure instanceof java.util.concurrent.CompletionException && inner != null ? inner : failure;
  }

  /** Scrolls to the block that line {@code line} of the Markdown is in, counted from 0, at the top of the view. */
  public void scrollToLine(int line) {
    if (ready) {
      // The caret moved: the place kept from before the last change no longer is
      webView.getEngine().executeScript("__markdownfx.stopKeeping();" + SCROLL_TO_LINE + "(" + Math.max(0, line) + ")");
    }
  }

  /** For MarkdownViewIT: runs {@code script} in the page, or returns null before it's ready. */
  @Nullable Object script(String script) {
    return ready ? webView.getEngine().executeScript(script) : null;
  }

  /** For MarkdownViewIT: loads whose result has come back. */
  int loadsHandled() {
    return loadsHandled;
  }

  /** For MarkdownViewIT: the images the page has, as Java knows them. */
  int sentImageCount() {
    return sentImages.size();
  }

  /** The page, standing alone, with local images in it, and diagrams as their source: for copying, or saving. */
  public String getHtml() {
    return PLAIN.toPage(getMarkdown(), getBaseUri(), getTheme());
  }

  @Override
  protected void layoutChildren() {
    layoutInArea(webView, 0, 0, getWidth(), getHeight(), 0, HPos.CENTER, VPos.CENTER);
  }

  @Override
  protected double computePrefWidth(double height) {
    return webView.prefWidth(height);
  }

  @Override
  protected double computePrefHeight(double width) {
    return webView.prefHeight(width);
  }

  /** The Markdown shown. Null shows nothing. */
  public final StringProperty markdownProperty() {
    return markdown;
  }

  public final String getMarkdown() {
    String shown = markdown.get();
    return shown == null ? "" : shown;
  }

  public final void setMarkdown(String value) {
    markdown.set(value);
  }

  /**
   * Where relative links and images are: a local folder, or an address on localhost. None by default. Others are
   * refused by {@link #setBaseUri}, and ignored if bound.
   */
  public final ObjectProperty<URI> baseUriProperty() {
    return baseUri;
  }

  public final @Nullable URI getBaseUri() {
    URI base = baseUri.get();
    return base != null && LocalAddresses.isBase(base) ? base : null;
  }

  public final void setBaseUri(@Nullable URI value) {
    if (value != null && !LocalAddresses.isBase(value)) {
      throw new IllegalArgumentException(value + ": only a local folder or localhost can be the base");
    }
    baseUri.set(value);
  }

  /** {@link Theme#LIGHT} by default. */
  public final ObjectProperty<Theme> themeProperty() {
    return theme;
  }

  public final Theme getTheme() {
    Theme shown = theme.get();
    return shown == null ? Theme.LIGHT : shown;
  }

  public final void setTheme(Theme value) {
    theme.set(value);
  }

  /** Gets the links clicked that aren't to an anchor in the page, made absolute. None by default. */
  public final ObjectProperty<Consumer<URI>> onLinkClickedProperty() {
    return onLinkClicked;
  }

  public final @Nullable Consumer<URI> getOnLinkClicked() {
    return onLinkClicked.get();
  }

  public final void setOnLinkClicked(@Nullable Consumer<URI> value) {
    onLinkClicked.set(value);
  }

  /** Whether {@code mermaid} fences are drawn as diagrams: on by default. Off, they're code. */
  public final BooleanProperty mermaidEnabledProperty() {
    return mermaidEnabled;
  }

  public final boolean isMermaidEnabled() {
    return mermaidEnabled.get();
  }

  public final void setMermaidEnabled(boolean value) {
    mermaidEnabled.set(value);
  }

  /** How the text is smoothed: {@link FontSmoothingType#LCD} by default, as in a {@link WebView}. */
  public final ObjectProperty<FontSmoothingType> fontSmoothingTypeProperty() {
    return webView.fontSmoothingTypeProperty();
  }

  /** The text's zoom, 1 by default. */
  public final void setFontScale(double scale) {
    webView.setFontScale(scale);
  }

  public final double getFontScale() {
    return webView.getFontScale();
  }
}
