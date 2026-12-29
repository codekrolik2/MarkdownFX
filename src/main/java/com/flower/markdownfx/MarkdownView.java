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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
  private final ObjectProperty<ResourceObserver> resourceObserver =
      new SimpleObjectProperty<>(this, "resourceObserver");
  private final ObjectProperty<ResourcePolicy> resourcePolicy = new SimpleObjectProperty<>(this, "resourcePolicy");
  /** The policy, for whatever thread renders. */
  private volatile @Nullable ResourcePolicy policy;
  /** The policy's answers, by kind and address: the reason, or "" if allowed. */
  private final java.util.concurrent.ConcurrentHashMap<String, String> decisions =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** What rendering found that was told already, so typing doesn't tell it again. */
  private final java.util.LinkedHashSet<String> told = new java.util.LinkedHashSet<>();
  /** Acquisitions that have ended: nothing more of them is told. */
  private final java.util.LinkedHashSet<Long> ended = new java.util.LinkedHashSet<>();
  /** Each localhost image of the document, by its address, as written: for its download's events. */
  private volatile Map<String, String> writtenAs = Map.of();
  /** How each image download in flight was written when it started, by id: its events keep that, whatever changes. */
  private final java.util.concurrent.ConcurrentHashMap<Long, java.util.Optional<String>> acquisitions =
      new java.util.concurrent.ConcurrentHashMap<>();
  /** The player, under the page, made when something is first played. */
  private @Nullable MediaPane mediaPane;
  /** What's playing, or was last: ended once over. */
  private @Nullable MediaSession mediaSession;
  /** The audio and video of the document in the page, by their place, as its placeholders name them. */
  private List<MarkdownRenderer.MediaItem> media = List.of();
  private final ObjectProperty<javafx.util.Duration> releaseAfterPause =
      new SimpleObjectProperty<>(this, "releaseAfterPause", javafx.util.Duration.minutes(5));
  private final javafx.beans.property.LongProperty mediaBufferLimit =
      new javafx.beans.property.SimpleLongProperty(this, "mediaBufferLimit", MediaPacing.Settings.DEFAULT.bufferLimit());
  /** For tests: pacing and the stall timeout, otherwise as measured. */
  private @Nullable MediaPacing.Settings pacingForTest;
  private java.time.Duration stallTimeout = MediaRelay.STALL_TIMEOUT;
  /** Reads in flight, for {@link #dispose()} to cancel. On the JavaFX thread. */
  private final Map<Long, CompletableFuture<LocalSource.Loaded>> reads = new java.util.LinkedHashMap<>();
  private long readsStarted;

  /** The page is ours and its scripts are in. */
  private boolean ready;
  /** {@link #dispose()} was called: nothing is shown, loaded or reloaded any more. */
  private boolean disposed;
  /** Inside {@link #batch}: changes are put in the page once, when it ends. */
  private int batching;
  private boolean changedWhileBatching;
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
  /** This view's localhost images: read by Java, never by WebView. */
  private final LocalhostImages localhostImages = new LocalhostImages(this::imagesChanged);
  /** The localhost images of the current document that weren't known when it was put in the page. */
  private List<URI> pendingImages = List.of();
  private final java.util.concurrent.atomic.AtomicBoolean imagesChangeQueued =
      new java.util.concurrent.atomic.AtomicBoolean();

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
    resourcePolicy.addListener((o, was, is) -> {
      // Every earlier answer goes, and the document is put in again by the new one. What plays and is now refused
      // stops
      policy = is;
      decisions.clear();
      told.clear();
      MediaSession playing = mediaSession;
      if (playing != null && !playing.isOver()) {
        MarkdownRenderer.MediaItem item = playing.item();
        String refusal = refuse(new ResourceRequest(ResourceEvent.Kind.MEDIA, item.source(), item.written(),
            item.resolved()));
        if (refusal != null) {
          stopMedia(refusal);
        }
      }
      update();
    });
    localhostImages.setEvents(new LocalhostImages.Events() {
      @Override
      public void started(URI uri, long id) {
        // As written now, kept for the whole download
        String written = writtenAs.get(uri.toASCIIString());
        acquisitions.put(id, java.util.Optional.ofNullable(written));
        tell(id, ResourceEvent.Kind.IMAGE, ResourceEvent.Source.LOCALHOST, written, uri,
            ResourceEvent.Phase.STARTED, null, 0);
      }

      @Override
      public void progress(URI uri, long id, long bytes) {
        tell(id, ResourceEvent.Kind.IMAGE, ResourceEvent.Source.LOCALHOST, writtenAtStart(id), uri,
            ResourceEvent.Phase.PROGRESS, null, bytes);
      }

      @Override
      public void ended(URI uri, long id, ResourceEvent.Phase phase, @Nullable String reason, long bytes) {
        String written = writtenAtStart(id);
        acquisitions.remove(id);
        tell(id, ResourceEvent.Kind.IMAGE, ResourceEvent.Source.LOCALHOST, written, uri, phase, reason, bytes);
      }

      private @Nullable String writtenAtStart(long id) {
        java.util.Optional<String> written = acquisitions.get(id);
        return written == null ? null : written.orElse(null);
      }
    });
    loadPage();
  }

  public MarkdownView(String markdown) {
    this();
    setMarkdown(markdown);
  }

  private void loadPage() {
    if (disposed) {
      return;
    }
    ready = false;
    loading = true;
    ownLocation = null;
    webView.getEngine().loadContent(MarkdownRenderer.page(getTheme(), ""));
  }

  private void loaded(Worker.State state) {
    if (state == Worker.State.SUCCEEDED && loading && !disposed) {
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
    if (!disposed && !loading && ownLocation != null && !Objects.equals(location, ownLocation)) {
      Platform.runLater(this::loadPage);
    }
  }

  private void update() {
    if (batching > 0) {
      changedWhileBatching = true;
      return;
    }
    if (!ready) {
      return;
    }
    boolean diagrams = isMermaidEnabled();
    MarkdownRenderer.Rendered rendered =
        (diagrams ? WITH_MERMAID : PLAIN).render(getMarkdown(), getBaseUri(), false, localhostImages, this::refuse);
    tellSeen(rendered.seen());
    media = rendered.media();
    keepOrStopMedia();
    pendingImages = rendered.pending();
    // All of them, shown or to come: those shown aren't dropped to make room while the document has them
    localhostImages.want(rendered.localhost());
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
            + js(mermaidTheme()) + ");__markdownfx.playing(" + playingIndex() + ")");
  }

  // --------------------------------------------------------------------------------------------------------- media

  /** Playback goes on across edits while the document still has what plays; otherwise it stops. */
  private void keepOrStopMedia() {
    MediaSession playing = mediaSession;
    if (playing == null) {
      return;
    }
    if (indexOf(playing.item()) < 0) {
      if (!playing.isOver()) {
        stopMedia("the document no longer has it");
      } else {
        closePlayer();
      }
    }
  }

  private int indexOf(MarkdownRenderer.MediaItem item) {
    for (int i = 0; i < media.size(); i++) {
      MarkdownRenderer.MediaItem each = media.get(i);
      if (each.resolved().equals(item.resolved()) && each.kind().equals(item.kind())) {
        return i;
      }
    }
    return -1;
  }

  private int playingIndex() {
    MediaSession playing = mediaSession;
    return playing == null || playing.isOver() ? -1 : indexOf(playing.item());
  }

  /**
   * Shows on the page which button is playing. Only a mark: the page may be between documents, or navigating, with no
   * runtime, and nothing that stops or disposes may depend on it.
   */
  private void markPlaying() {
    if (ready) {
      try {
        webView.getEngine().executeScript(
            "if (window.__markdownfx) { __markdownfx.playing(" + playingIndex() + "); }");
      } catch (RuntimeException e) {
        // No page to mark: the next document is marked when it's shown
      }
    }
  }

  /** Plays the document's {@code index}th audio or video, as its placeholder asked, in place of anything playing. */
  void play(int index) {
    if (disposed || index < 0 || index >= media.size()) {
      return;
    }
    play(media.get(index));
  }

  private void play(MarkdownRenderer.MediaItem item) {
    MediaSession old = mediaSession;
    if (old != null && !old.isOver()) {
      old.end("another was played");
    }
    // The rules were applied when it was rendered. The policy's decision is checked again: usually the one kept from
    // rendering, but a policy set since then has cleared those, so its own answer counts
    String refusal =
        refuse(new ResourceRequest(ResourceEvent.Kind.MEDIA, item.source(), item.written(), item.resolved()));
    if (refusal != null) {
      tell(LocalhostImages.nextId(), ResourceEvent.Kind.MEDIA, item.source(), item.written(), item.resolved(),
          ResourceEvent.Phase.REFUSED, refusal, -1);
      return;
    }
    MediaPacing.Settings pacing = pacingForTest != null
        ? pacingForTest
        : MediaPacing.Settings.DEFAULT.withBufferLimit(Math.max(1L << 20, getMediaBufferLimit()));
    MediaSession session = new MediaSession(item, new MediaSession.Host() {
      @Override
      public void tell(ResourceEvent event) {
        MarkdownView.this.tell(event);
      }

      @Override
      public void ended(MediaSession ended) {
        markPlaying();
      }
    }, pacing, stallTimeout, getReleaseAfterPause());
    mediaSession = session;
    MediaPane pane = pane();
    pane.setDark(getTheme() == Theme.DARK);
    pane.show(session);
    session.start();
    markPlaying();
    requestLayout();
  }

  private MediaPane pane() {
    MediaPane pane = mediaPane;
    if (pane == null) {
      pane = new MediaPane(new MediaPane.Host() {
        @Override
        public void close() {
          stopMedia("stopped");
        }

        @Override
        public void replay() {
          MediaSession last = mediaSession;
          if (last != null && last.isOver() && indexOf(last.item()) >= 0) {
            play(last.item());
          }
        }
      });
      mediaPane = pane;
      getChildren().add(pane);
    }
    return pane;
  }

  /**
   * Stops what's playing, if anything, and closes the player: the player, its connections and its temporary file are
   * let go of at once. Told to the observer with {@code reason}.
   */
  private void stopMedia(String reason) {
    MediaSession playing = mediaSession;
    if (playing != null) {
      playing.end(reason);
    }
    closePlayer();
  }

  private void closePlayer() {
    mediaSession = null;
    MediaPane pane = mediaPane;
    if (pane != null) {
      pane.hidePane();
    }
    markPlaying();
    requestLayout();
  }

  /** Stops what's playing, if anything, and closes the player, letting go of everything it held. */
  public void stopMedia() {
    stopMedia("stopped");
  }

  /**
   * How long playback may stay paused before the player, its connections and its temporary file are let go of; playing
   * again resumes where it was, after a moment. Null for never. Five minutes by default: JavaFX's media engine keeps
   * what it has read in a temporary file, which may be in memory. Applies from the next playback.
   */
  public final ObjectProperty<javafx.util.Duration> releaseAfterPauseProperty() {
    return releaseAfterPause;
  }

  public final @Nullable javafx.util.Duration getReleaseAfterPause() {
    return releaseAfterPause.get();
  }

  public final void setReleaseAfterPause(@Nullable javafx.util.Duration value) {
    releaseAfterPause.set(value);
  }

  /**
   * The most localhost media given to the player at once, in bytes, at the start of each response and as the lead
   * kept ahead of playback: 64 MB by default, at least 1 MB. Beyond it, media is given a little faster than it plays.
   * It limits how fast JavaFX's temporary file grows, not how large it gets over long playback. Applies from the next
   * playback.
   */
  public final javafx.beans.property.LongProperty mediaBufferLimitProperty() {
    return mediaBufferLimit;
  }

  public final long getMediaBufferLimit() {
    return mediaBufferLimit.get();
  }

  public final void setMediaBufferLimit(long bytes) {
    mediaBufferLimit.set(bytes);
  }

  /** For tests: what plays, or played last. */
  @Nullable MediaSession mediaForTest() {
    return mediaSession;
  }

  /** For tests: the player pane, if made. */
  @Nullable MediaPane mediaPaneForTest() {
    return mediaPane;
  }

  /** For tests: pacing and the stall timeout. */
  void setMediaTimingForTest(@Nullable MediaPacing.Settings pacing, java.time.Duration stall) {
    pacingForTest = pacing;
    stallTimeout = stall;
  }

  /** On a download thread: a localhost image arrived, or was refused. Handled once per pulse, on the JavaFX thread. */
  private void imagesChanged() {
    if (imagesChangeQueued.compareAndSet(false, true)) {
      Platform.runLater(
          () -> {
            imagesChangeQueued.set(false);
            placeImages();
          });
    }
  }

  /**
   * Puts in the localhost images of the current document that have arrived, without replacing the body. One that was
   * refused needs its placeholder, so the document is put in again. Those of an earlier document are no concern.
   */
  private void placeImages() {
    if (!ready || pendingImages.isEmpty()) {
      return;
    }
    StringBuilder images = new StringBuilder("{");
    List<URI> still = new ArrayList<>();
    for (URI uri : pendingImages) {
      MarkdownRenderer.Found found = localhostImages.find(uri);
      if (found == null) {
        still.add(uri);
        continue;
      }
      String data = found.data();
      if (data == null) {
        update();
        return;
      }
      String key = uri.toASCIIString();
      if (!data.equals(sentImages.get(key))) {
        images.append(images.length() > 1 ? "," : "").append(js(key)).append(':').append(js(data));
        sentImages.put(key, data);
      }
    }
    pendingImages = List.copyOf(still);
    if (images.length() > 1) {
      webView.getEngine().executeScript("__markdownfx.addImages(" + images.append('}') + ")");
    }
  }

  /**
   * Forgets this view's localhost images, and those refused, and reads them again; other views keep theirs. {@link
   * #load(URI)} does this too. Local images are read again whenever their file's time or size changes.
   */
  public void refreshImages() {
    decisions.clear();
    told.clear();
    localhostImages.refresh();
    update();
  }

  // ------------------------------------------------------------------------------------------------- resources

  /** Why the application's policy refuses {@code request}, or null if it allows it, or there's none. Any thread. */
  private @Nullable String refuse(ResourceRequest request) {
    ResourcePolicy current = policy;
    if (current == null) {
      return null;
    }
    String key = request.kind() + " " + request.resolved();
    String known = decisions.get(key);
    if (known == null) {
      String reason;
      try {
        ResourcePolicy.Decision decision = current.check(request);
        reason = decision.allowed() ? "" : String.valueOf(decision.reason() == null ? "refused" : decision.reason());
      } catch (RuntimeException e) {
        reason = "the application's policy failed: " + e;
      }
      // Kept only if the policy is still the one that answered
      if (policy == current) {
        decisions.put(key, reason);
      }
      known = reason;
    }
    return known.isEmpty() ? null : "refused by the application: " + known;
  }

  /** What rendering found, told once for each address and outcome until the document or the rules change. */
  private void tellSeen(List<MarkdownRenderer.Seen> seen) {
    Map<String, String> written = new HashMap<>();
    for (MarkdownRenderer.Seen each : seen) {
      URI resolved = each.resolved();
      if (each.source() == ResourceEvent.Source.LOCALHOST && resolved != null) {
        written.putIfAbsent(resolved.toASCIIString(), each.written());
      }
      ResourceEvent.Phase phase = each.phase();
      if (phase == null || resourceObserver.get() == null) {
        continue;
      }
      if (told.add(phase + " " + each.kind() + " " + each.written() + " " + resolved)) {
        tell(LocalhostImages.nextId(), each.kind(), each.source(), each.written(), resolved, phase, each.reason(),
            each.bytes());
      }
    }
    writtenAs = Map.copyOf(written);
    while (told.size() > 4096) {
      told.remove(told.iterator().next());
    }
  }

  private void tell(long id, ResourceEvent.Kind kind, ResourceEvent.Source source, @Nullable String written,
      @Nullable URI resolved, ResourceEvent.Phase phase, @Nullable String reason, long bytes) {
    tell(new ResourceEvent(id, 0, kind, source, written, resolved, phase, reason, bytes, java.time.Instant.now()));
  }

  /** Tells the observer, on the JavaFX thread, in the order told; nothing more of an acquisition once it has ended. */
  private void tell(ResourceEvent event) {
    long id = event.id();
    ResourceEvent.Phase phase = event.phase();
    Platform.runLater(() -> {
      ResourceObserver observer = resourceObserver.get();
      // Once disposed, only the ends of what was in flight
      if (observer == null || ended.contains(id) || (disposed && phase != ResourceEvent.Phase.CANCELLED
          && phase != ResourceEvent.Phase.PLAYBACK_ENDED)) {
        return;
      }
      if (phase.isFinal()) {
        ended.add(id);
        while (ended.size() > 4096) {
          ended.remove(ended.iterator().next());
        }
      }
      try {
        observer.onResource(event);
      } catch (RuntimeException e) {
        // The observer's own trouble: the view goes on
      }
    });
  }

  /**
   * Told what happens to each resource the view is asked for: images and documents, as {@link ResourceEvent}s, on the
   * JavaFX thread. Refusals, cache hits and local reads found while rendering are told once for each address until
   * the document, the policy or {@link #refreshImages()} changes things, not on every keystroke; but an address being
   * typed is a new address at each keystroke. {@code data:} images aren't acquired, and aren't told.
   */
  public final ObjectProperty<ResourceObserver> resourceObserverProperty() {
    return resourceObserver;
  }

  public final @Nullable ResourceObserver getResourceObserver() {
    return resourceObserver.get();
  }

  public final void setResourceObserver(@Nullable ResourceObserver observer) {
    resourceObserver.set(observer);
  }

  /**
   * The application's say over resources, within what MarkdownFx allows: it can only refuse. Setting it forgets every
   * earlier answer, and puts the document in again. See {@link ResourcePolicy}.
   */
  public final ObjectProperty<ResourcePolicy> resourcePolicyProperty() {
    return resourcePolicy;
  }

  public final @Nullable ResourcePolicy getResourcePolicy() {
    return resourcePolicy.get();
  }

  public final void setResourcePolicy(@Nullable ResourcePolicy policy) {
    resourcePolicy.set(policy);
  }

  private void retheme() {
    if (disposed) {
      return;
    }
    MediaPane pane = mediaPane;
    if (pane != null) {
      pane.setDark(getTheme() == Theme.DARK);
    }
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
    if (disposed) {
      return;
    }
    int index = PageText.mediaIndex(event.getData());
    if (index >= 0) {
      play(index);
      return;
    }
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
    if (disposed) {
      done.cancel(false);
      return done;
    }
    stopMedia("another document is loaded");
    CompletableFuture<Void> superseded = latestLoad;
    latestLoad = done;
    if (superseded != null) {
      superseded.cancel(false);
    }
    CompletableFuture<LocalSource.Loaded> read = read(uri);
    var unused = read.whenComplete((loaded, failure) -> show(done, uri, loaded, failure));
    // Superseded, cancelled or disposed: the transfer stops too
    var unused2 = done.whenComplete((nothing, failure) -> {
      if (done.isCancelled()) {
        read.cancel(true);
      }
    });
    return done;
  }

  /**
   * Reads Markdown as {@link #load} does, without showing it: for applications that set {@code markdown} themselves,
   * for example bound to an editor, and then set it and the base together in {@link #batch}. Call it on the JavaFX
   * thread.
   *
   * <p>As with {@code load}, MarkdownFx's rules and then the {@link #setResourcePolicy policy} decide whether it's
   * read, and the {@link #setResourceObserver observer} is told about it. The future completes on the JavaFX thread,
   * failing with the reason if it's refused or fails. Cancelling it stops the transfer, and {@link #dispose()} cancels
   * it. Reads don't supersede each other: cancel an earlier one if a later one replaces it.
   */
  public CompletableFuture<LocalSource.Loaded> read(URI uri) {
    CompletableFuture<LocalSource.Loaded> result = new CompletableFuture<>();
    if (disposed) {
      result.cancel(false);
      return result;
    }
    CompletableFuture<LocalSource.Counted> acquired = acquire(uri);
    var unused = acquired.whenComplete((counted, failure) -> Platform.runLater(() -> {
      if (disposed) {
        result.cancel(false);
      } else if (counted != null) {
        result.complete(counted.loaded());
      } else {
        Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
            ? failure.getCause()
            : failure;
        result.completeExceptionally(cause == null ? new IllegalStateException(uri + ": nothing read") : cause);
      }
    }));
    long number = ++readsStarted;
    reads.put(number, result);
    var unused2 = result.whenComplete((loaded, failure) -> {
      reads.remove(number);
      if (result.isCancelled()) {
        acquired.cancel(true);
      }
    });
    return result;
  }

  /** Reads {@code uri} if the rules and the policy allow it, telling the observer. Cancelling it stops the transfer. */
  private CompletableFuture<LocalSource.Counted> acquire(URI uri) {
    long id = LocalhostImages.nextId();
    ResourceEvent.Source source =
        uri.getScheme() != null && LocalAddresses.lower(uri.getScheme()).equals("file")
            ? ResourceEvent.Source.FILE
            : uri.getHost() != null && LocalAddresses.isLoopbackHost(uri.getHost())
                ? ResourceEvent.Source.LOCALHOST
                : ResourceEvent.Source.OTHER;
    // MarkdownFx's rules, then the application's
    String refusal;
    try {
      LocalSource.check(uri);
      refusal = refuse(new ResourceRequest(ResourceEvent.Kind.MARKDOWN, source, null, uri));
    } catch (IllegalArgumentException e) {
      refusal = e.getMessage();
    }
    if (refusal != null) {
      tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.REFUSED, refusal, -1);
      return CompletableFuture.failedFuture(new IllegalArgumentException(refusal));
    }
    tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.STARTED, null, 0);
    CompletableFuture<LocalSource.Counted> read = LocalSource.read(uri, bytes ->
        tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.PROGRESS, null, bytes));
    var unused = read.whenComplete((counted, failure) -> {
      if (counted != null) {
        tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.COMPLETED, null, counted.bytes());
      } else if (read.isCancelled()) {
        tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.CANCELLED, null, -1);
      } else {
        tell(id, ResourceEvent.Kind.MARKDOWN, source, null, uri, ResourceEvent.Phase.FAILED,
            failure == null ? null : LocalSource.reason(failure), -1);
      }
    });
    return read;
  }

  private void show(
      CompletableFuture<Void> done, URI uri, @Nullable LocalSource.Loaded loaded, @Nullable Throwable failure) {
    loadsHandled++;
    if (latestLoad == done) {
      latestLoad = null;
    }
    if (done.isDone() || disposed) {
      // Superseded, cancelled, or the view is gone
      done.cancel(false);
      return;
    }
    try {
      if (loaded != null) {
        localhostImages.refresh();
        told.clear();
        // Together: the old document is never rendered against the new base. The same document again changes
        // neither, and its images are read again all the same
        batch(() -> {
          setBaseUri(loaded.base());
          setMarkdown(loaded.markdown());
          changedWhileBatching = true;
        });
        done.complete(null);
      } else {
        String reason = failure == null ? "it couldn't be read" : LocalSource.reason(failure);
        batch(() -> {
          setBaseUri(null);
          setMarkdown(PageText.failed(uri, reason));
        });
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

  /**
   * Makes {@code changes}, for example a new {@code baseUri} and {@code markdown}, and puts the result in the page
   * once, after all of them: the old Markdown is never rendered against the new base, nor the new against the old, so
   * no image of either is asked for where it doesn't belong. Bound properties changing inside count too. Batches may
   * nest. On the JavaFX thread.
   */
  public void batch(Runnable changes) {
    batching++;
    try {
      changes.run();
    } finally {
      batching--;
      if (batching == 0 && changedWhileBatching) {
        changedWhileBatching = false;
        update();
      }
    }
  }

  /**
   * Lets go of everything the view holds, for good: loads and image downloads are stopped, exports still waiting are
   * cancelled, the page releases anything it has and is emptied, and nothing is shown, loaded or reloaded after,
   * whatever is set. Closing the window or removing the view from the scene does none of this: call it when the view
   * is no longer wanted. Calling it again does nothing. On the JavaFX thread.
   */
  public void dispose() {
    if (disposed) {
      return;
    }
    try {
      stopMedia("the view was disposed");
    } finally {
      // Whatever happened to the playback, the rest is let go of too
      disposed = true;
      releaseAll();
    }
  }

  private void releaseAll() {
    CompletableFuture<Void> load = latestLoad;
    latestLoad = null;
    if (load != null) {
      load.cancel(false);
    }
    for (CompletableFuture<LocalSource.Loaded> read : List.copyOf(reads.values())) {
      read.cancel(false);
    }
    localhostImages.close();
    pendingImages = List.of();
    sentImages.clear();
    WebEngine engine = webView.getEngine();
    if (ready) {
      try {
        engine.executeScript("__markdownfx.release()");
      } catch (RuntimeException e) {
        // The page is emptied next anyway
      }
    }
    ready = false;
    loading = false;
    ownLocation = null;
    engine.load(null);
  }

  /** Whether {@link #dispose()} was called. */
  public boolean isDisposed() {
    return disposed;
  }

  /** For MarkdownViewIT: the engine, to look at the page after {@link #dispose()}. */
  WebEngine engineForTest() {
    return webView.getEngine();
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

  /**
   * The page, standing alone, with local images in it, the localhost images read already, and diagrams as their
   * source: for copying, or saving. See {@link #exportHtml()} for all localhost images.
   */
  public String getHtml() {
    return MarkdownRenderer.page(
        getTheme(), PLAIN.render(getMarkdown(), getBaseUri(), true, localhostImages, this::refuse).html());
  }

  /**
   * The page as {@link #getHtml()} gives it, once every localhost image in it has been read or refused, so they're all
   * in it. Of the document as it is when this is called, whatever changes meanwhile. Completes on a background thread.
   */
  public CompletableFuture<String> exportHtml() {
    return PLAIN.pageAsync(getMarkdown(), getBaseUri(), getTheme(), localhostImages, this::refuse);
  }

  /** For MarkdownViewIT: whether this view has {@code uri}, or knows why not. */
  boolean knowsImage(URI uri) {
    return localhostImages.find(uri) != null;
  }

  /** For MarkdownViewIT: the localhost images this view's document has, as told to its cache. */
  List<URI> wantedImages() {
    return localhostImages.wanted();
  }

  /** For MarkdownViewIT: how many localhost image downloads this view has started. */
  int localhostDownloads() {
    return localhostImages.started();
  }

  @Override
  protected void layoutChildren() {
    MediaPane pane = mediaPane;
    double player = 0;
    if (pane != null && pane.isManaged()) {
      // The player under the page, never more than three quarters of the view
      player = Math.min(pane.prefHeight(getWidth()), getHeight() * 0.75);
      layoutInArea(pane, 0, getHeight() - player, getWidth(), player, 0, HPos.CENTER, VPos.BOTTOM);
    }
    layoutInArea(webView, 0, 0, getWidth(), getHeight() - player, 0, HPos.CENTER, VPos.CENTER);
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
