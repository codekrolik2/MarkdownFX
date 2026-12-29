/*
 * Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 *
 * Adapted from MarkdownJavaFxHtmlPanel of IntelliJ IDEA Community Edition's Markdown plugin (idea/193.7288.26):
 * without IntelliJ, as a JavaFX control with properties, and the scroll kept by the same means.
 */
package com.flower.markdownfx;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.function.Consumer;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ObservableValue;
import javafx.concurrent.Worker;
import javafx.geometry.HPos;
import javafx.geometry.VPos;
import javafx.scene.layout.Region;
import javafx.scene.text.FontSmoothingType;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javax.annotation.Nullable;
import netscape.javascript.JSObject;

/**
 * Shows Markdown as GitHub does, in a {@link WebView}. Set {@link #markdownProperty() markdown}, and for relative
 * images and links {@link #baseUriProperty() baseUri}; the view keeps its scroll when either changes. Links don't
 * navigate the view: those to an anchor in the page scroll to it, and the others go to {@link
 * #onLinkClickedProperty() onLinkClicked}, for example {@code view.setOnLinkClicked(uri ->
 * getHostServices().showDocument(uri.toString()))} in an {@code Application}. Use it on the JavaFX thread.
 */
public class MarkdownView extends Region {
  private static final String PROCESS_LINKS = Theme.read("processLinks.js");
  private static final String SCROLL_TO_LINE = Theme.read("scrollToLine.js");
  private static final MarkdownRenderer RENDERER = new MarkdownRenderer();

  private final WebView webView = new WebView();
  private final StringProperty markdown = new SimpleStringProperty(this, "markdown", "");
  private final ObjectProperty<URI> baseUri = new SimpleObjectProperty<>(this, "baseUri");
  private final ObjectProperty<Theme> theme = new SimpleObjectProperty<>(this, "theme", Theme.LIGHT);
  private final ObjectProperty<Consumer<URI>> onLinkClicked = new SimpleObjectProperty<>(this, "onLinkClicked");
  /** WebKit holds the members of window weakly. */
  private final Bridge bridge = new Bridge();

  private int scrollY;

  public MarkdownView() {
    getStyleClass().add("markdown-view");
    getChildren().add(webView);
    webView.setContextMenuEnabled(false);
    WebEngine engine = webView.getEngine();
    engine.setJavaScriptEnabled(true);
    engine.getLoadWorker().stateProperty().addListener(this::loading);
    markdown.addListener((o, was, is) -> refresh());
    baseUri.addListener((o, was, is) -> refresh());
    theme.addListener((o, was, is) -> refresh());
    refresh();
  }

  public MarkdownView(String markdown) {
    this();
    setMarkdown(markdown);
  }

  private void refresh() {
    webView.getEngine().loadContent(getHtml());
  }

  /** From MarkdownJavaFxHtmlPanel's ScrollPreservingListener and BridgeSettingListener. */
  private void loading(ObservableValue<? extends Worker.State> state, Worker.State was, Worker.State is) {
    WebEngine engine = webView.getEngine();
    if (is == Worker.State.RUNNING) {
      Object y =
          engine.executeScript("document.documentElement.scrollTop || (document.body && document.body.scrollTop)");
      if (y instanceof Number) {
        scrollY = ((Number) y).intValue();
      }
    } else if (is == Worker.State.SUCCEEDED) {
      ((JSObject) engine.executeScript("window")).setMember("MarkdownFxBridge", bridge);
      engine.executeScript(PROCESS_LINKS);
      engine.executeScript("document.documentElement.scrollTop = document.body.scrollTop = " + scrollY);
    }
  }

  /** Scrolls to the block that line {@code line} of the Markdown is in, counted from 0, at the top of the view. */
  public void scrollToLine(int line) {
    webView.getEngine().executeScript(SCROLL_TO_LINE + "(" + Math.max(0, line) + ")");
  }

  /** What the page shows now, as HTML: for copying, or saving. */
  public String getHtml() {
    return RENDERER.toPage(getMarkdown(), getBaseUri(), getTheme());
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

  /** The Markdown shown. Never null: null shows nothing. */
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

  /** Where relative links and images are, such as the directory of the Markdown file. None by default. */
  public final ObjectProperty<URI> baseUriProperty() {
    return baseUri;
  }

  public final @Nullable URI getBaseUri() {
    return baseUri.get();
  }

  public final void setBaseUri(@Nullable URI value) {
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

  /** What the page calls: it must be public. */
  public final class Bridge {
    private Bridge() {}

    public void openLink(String href) {
      Consumer<URI> handler = onLinkClicked.get();
      if (handler == null) {
        return;
      }
      try {
        handler.accept(new URI(href));
      } catch (URISyntaxException e) {
        // Not a link anyone could follow
      }
    }
  }
}
