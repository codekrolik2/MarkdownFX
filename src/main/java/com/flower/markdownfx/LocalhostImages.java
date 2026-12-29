package com.flower.markdownfx;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import javax.annotation.Nullable;

/**
 * Images from localhost, read by Java and kept as {@code data:} addresses, for one view or one renderer: refreshing
 * one doesn't touch another's. See LOCAL-ONLY.md.
 *
 * <ul>
 *   <li>At most {@link #ACTIVE} downloads at once. What's wanted waits in order, as the current document's list and
 *       the exports' lists, and starts as others finish: none is turned away.
 *   <li>One download per address at a time, whoever asks.
 *   <li>Images kept up to {@link #LIMIT} bytes of {@code data:} addresses, the least recently used dropped first, but
 *       not those the current document uses, up to {@link #HARD_LIMIT}.
 *       Refusals kept for {@link #REFUSED_FOR}, at most {@link #MAX_REFUSED} besides the current document's own, which
 *       aren't dropped: they'd only be asked for again.
 *   <li>{@link #refresh()} forgets them all; what a download started before it brings back is thrown away.
 * </ul>
 *
 * Thread safe. {@code changed} is told, on a download thread, whenever an image's state has changed.
 */
final class LocalhostImages implements MarkdownRenderer.ImageLookup {
  static final int ACTIVE = 4;
  static final long LIMIT = 64L * 1024 * 1024;
  /** The most kept even for the current document. */
  static final long HARD_LIMIT = 256L * 1024 * 1024;
  static final Duration REFUSED_FOR = Duration.ofSeconds(30);
  static final int MAX_REFUSED = 256;
  static final int MAX_EXPORTS = 4;
  static final Duration DEADLINE = Duration.ofSeconds(30);

  /** What MIME types are taken as images: those of the image extensions shown. */
  static final Set<String> TYPES = Set.copyOf(MarkdownRenderer.IMAGES.values());

  /**
   * One image being read: its {@code data:} address, which cancelling stops the transfer, and when the transfer has
   * actually ended. A download's place among the {@link #ACTIVE} is taken until then, not just until its result.
   */
  record Download(CompletableFuture<String> data, CompletableFuture<Void> ended) {}

  /** Reads one image, telling {@code progress} the bytes read so far. Replaceable for tests. */
  interface Reader {
    Download read(URI uri, java.util.function.LongConsumer progress);
  }

  /** Told about each download, on whatever thread it happens: quickly, and without calling back. */
  interface Events {
    void started(URI uri, long id);

    void progress(URI uri, long id, long bytes);

    void ended(URI uri, long id, ResourceEvent.Phase phase, @Nullable String reason, long bytes);

    Events NONE = new Events() {
      @Override
      public void started(URI uri, long id) {}

      @Override
      public void progress(URI uri, long id, long bytes) {}

      @Override
      public void ended(URI uri, long id, ResourceEvent.Phase phase, @Nullable String reason, long bytes) {}
    };
  }

  private static final java.util.concurrent.atomic.AtomicLong IDS = new java.util.concurrent.atomic.AtomicLong();

  /** A new id for a resource event, unique in this JVM. */
  static long nextId() {
    return IDS.incrementAndGet();
  }

  private final Runnable changed;
  private final Reader reader;
  private volatile Events events = Events.NONE;
  private final LongSupplier clock;

  private int generation;
  private long size;
  private final LinkedHashMap<String, String> images = new LinkedHashMap<>(16, 0.75f, true);
  private final LinkedHashMap<String, Refusal> refused = new LinkedHashMap<>(16, 0.75f, true);
  private final Map<String, CompletableFuture<String>> downloading = new HashMap<>();
  /** Transfers that haven't ended yet, including those whose result is no longer wanted. */
  private int transferring;
  private List<URI> wanted = List.of();
  private final List<Export> exports = new ArrayList<>();
  private int started;
  private boolean closed;

  private record Refusal(String reason, long until) {}

  private static final class Export {
    final List<URI> uris;
    final Map<URI, MarkdownRenderer.Found> found = new HashMap<>();
    final CompletableFuture<Map<URI, MarkdownRenderer.Found>> done = new CompletableFuture<>();

    Export(List<URI> uris) {
      this.uris = uris;
    }
  }

  LocalhostImages(Runnable changed) {
    this(changed, LocalhostImages::download, System::nanoTime);
  }

  LocalhostImages(Runnable changed, Reader reader, LongSupplier clock) {
    this.changed = changed;
    this.reader = reader;
    this.clock = clock;
  }

  /** Who's told about each download from now on. */
  void setEvents(Events events) {
    this.events = events;
  }

  /** Downloads {@code uri} as an image, as a {@code data:} address. Cancelling it stops the transfer itself. */
  static Download download(URI uri, java.util.function.LongConsumer progress) {
    LoopbackHttp.Transfer transfer =
        LoopbackHttp.transfer(uri, "image/*", TYPES, "images", MarkdownRenderer.MAX_IMAGE_BYTES, DEADLINE, progress);
    CompletableFuture<String> data = new CompletableFuture<>();
    var unused = transfer.result().whenComplete((fetched, failure) -> {
      if (fetched != null) {
        data.complete("data:" + fetched.mediaType() + ";base64," + Base64.getEncoder().encodeToString(fetched.bytes()));
      } else {
        data.completeExceptionally(failure == null ? new IllegalStateException("no image") : failure);
      }
    });
    // A transformed future wouldn't pass a cancel on: this one does
    var unused2 = data.whenComplete((image, failure) -> {
      if (data.isCancelled()) {
        transfer.result().cancel(true);
      }
    });
    return new Download(data, transfer.ended());
  }

  /** What's known of {@code uri}: its image, why it was refused, or null if neither yet. */
  @Override
  public synchronized @Nullable MarkdownRenderer.Found find(URI uri) {
    String key = uri.toASCIIString();
    String data = images.get(key);
    if (data != null) {
      return new MarkdownRenderer.Found(data, null);
    }
    Refusal refusal = refused.get(key);
    if (refusal != null) {
      if (clock.getAsLong() - refusal.until() < 0) {
        return new MarkdownRenderer.Found(null, refusal.reason());
      }
      refused.remove(key);
    }
    return null;
  }

  /**
   * The current document's localhost images, all of them, in order, in place of the last document's: those not known
   * yet are downloaded, and those known aren't dropped to make room while it has them.
   */
  synchronized void want(List<URI> uris) {
    if (closed) {
      return;
    }
    wanted = List.copyOf(uris);
    pump();
  }

  /**
   * Everything known of {@code uris}, once each has been downloaded or refused: for an export, which then doesn't
   * change, whatever happens here after.
   */
  synchronized CompletableFuture<Map<URI, MarkdownRenderer.Found>> all(List<URI> uris) {
    if (closed) {
      return CompletableFuture.failedFuture(new java.util.concurrent.CancellationException("closed"));
    }
    if (exports.size() >= MAX_EXPORTS) {
      return CompletableFuture.failedFuture(new IllegalStateException("too many exports at once"));
    }
    Export export = new Export(List.copyOf(new java.util.LinkedHashSet<>(uris)));
    for (URI uri : export.uris) {
      MarkdownRenderer.Found found = find(uri);
      if (found != null) {
        export.found.put(uri, found);
      }
    }
    if (export.found.size() == export.uris.size()) {
      export.done.complete(Map.copyOf(export.found));
      return export.done;
    }
    exports.add(export);
    pump();
    return export.done;
  }

  /**
   * Forgets every image and refusal, and the document's list, and stops the downloads: what they'd bring is thrown
   * away. Nothing's downloaded again until {@link #want} names it, or an export still needs it.
   */
  void refresh() {
    List<CompletableFuture<String>> stopped;
    synchronized (this) {
      generation++;
      wanted = List.of();
      images.clear();
      refused.clear();
      size = 0;
      stopped = new ArrayList<>(downloading.values());
      downloading.clear();
      pump();
    }
    stopped.forEach(download -> download.cancel(true));
  }

  /**
   * Stops every download and export for good, and forgets everything: nothing more is downloaded, and {@code changed}
   * isn't told again. Exports still waiting end with a {@link java.util.concurrent.CancellationException}. Calling it
   * again does nothing.
   */
  void close() {
    List<Export> waiting;
    synchronized (this) {
      if (closed) {
        return;
      }
      closed = true;
      waiting = new ArrayList<>(exports);
      exports.clear();
    }
    refresh();
    waiting.forEach(export -> export.done.cancel(false));
  }

  /** How many downloads were started, for tests. */
  synchronized int started() {
    return started;
  }

  /** The current document's images, as last told, for tests. */
  synchronized List<URI> wanted() {
    return wanted;
  }

  /** How many transfers haven't ended yet, for tests. */
  synchronized int transferring() {
    return transferring;
  }

  private void pump() {
    while (!closed && transferring < ACTIVE) {
      URI next = next();
      if (next == null) {
        return;
      }
      start(next);
    }
  }

  /** The first address an export, then the document, still needs. */
  private @Nullable URI next() {
    for (Export export : exports) {
      for (URI uri : export.uris) {
        if (!export.found.containsKey(uri) && needs(uri)) {
          return uri;
        }
      }
    }
    for (URI uri : wanted) {
      if (needs(uri)) {
        return uri;
      }
    }
    return null;
  }

  private boolean needs(URI uri) {
    return find(uri) == null && !downloading.containsKey(uri.toASCIIString());
  }

  private void start(URI uri) {
    String key = uri.toASCIIString();
    int mine = generation;
    started++;
    long id = nextId();
    Events told = events;
    told.started(uri, id);
    Download read;
    try {
      read = reader.read(uri, bytes -> told.progress(uri, id, bytes));
    } catch (RuntimeException e) {
      read = new Download(CompletableFuture.failedFuture(e), CompletableFuture.completedFuture(null));
    }
    CompletableFuture<String> download = read.data();
    CompletableFuture<Void> ended = read.ended();
    downloading.put(key, download);
    transferring++;
    // Runs once, whenever the transfer ends
    var unusedEnding = ended.whenComplete((nothing, failure) -> transferEnded());
    CompletableFuture<String> current = download;
    // Told outside the lock: whoever's told may ask at once
    var unused = download.whenComplete((data, failure) -> {
      Arrival arrival = arrived(uri, mine, current, data, failure);
      if (current.isCancelled() || (arrival.reason() == null && !arrival.kept())) {
        told.ended(uri, id, ResourceEvent.Phase.CANCELLED, null, -1);
      } else if (arrival.kept()) {
        told.ended(uri, id, ResourceEvent.Phase.COMPLETED, null, decodedLength(String.valueOf(data)));
      } else {
        told.ended(uri, id, ResourceEvent.Phase.FAILED, arrival.reason(), -1);
      }
      if (arrival.kept() || arrival.reason() != null) {
        changed.run();
      }
    });
  }

  private synchronized void transferEnded() {
    transferring--;
    pump();
  }

  /** Kept; or refused, and why; or neither: thrown away, as from before a refresh. */
  private record Arrival(boolean kept, @Nullable String reason) {}

  private static long decodedLength(String data) {
    int comma = data.indexOf(',');
    int length = data.length() - comma - 1;
    int padding = data.endsWith("==") ? 2 : data.endsWith("=") ? 1 : 0;
    return length / 4L * 3 - padding;
  }

  private synchronized Arrival arrived(
      URI uri, int mine, CompletableFuture<String> download, @Nullable String data, @Nullable Throwable failure) {
    String key = uri.toASCIIString();
    if (closed || mine != generation || downloading.get(key) != download) {
      // From before a refresh: thrown away
      return new Arrival(false, null);
    }
    downloading.remove(key);
    MarkdownRenderer.Found found;
    Arrival outcome = new Arrival(true, null);
    if (data != null && put(key, data)) {
      found = new MarkdownRenderer.Found(data, null);
    } else {
      String reason =
          data != null
              ? "this document's localhost images are over " + HARD_LIMIT / 1024 / 1024 + " MB"
              : failure == null ? "it couldn't be read" : LocalSource.reason(failure);
      refused.put(key, new Refusal(reason, clock.getAsLong() + REFUSED_FOR.toNanos()));
      // Not those the current document has, or they'd be asked for again at once, and again
      Set<String> inUse = new HashSet<>();
      wanted.forEach(each -> inUse.add(each.toASCIIString()));
      for (Iterator<String> oldest = refused.keySet().iterator(); refused.size() > MAX_REFUSED && oldest.hasNext(); ) {
        if (!inUse.contains(oldest.next())) {
          oldest.remove();
        }
      }
      found = new MarkdownRenderer.Found(null, reason);
      outcome = new Arrival(false, reason);
    }
    for (Iterator<Export> each = exports.iterator(); each.hasNext(); ) {
      Export export = each.next();
      if (export.uris.contains(uri)) {
        export.found.put(uri, found);
      }
      if (export.found.size() == export.uris.size()) {
        each.remove();
        export.done.complete(Map.copyOf(export.found));
      }
    }
    pump();
    return outcome;
  }

  /**
   * Keeps {@code data}, dropping the least recently used images the current document doesn't use, down to {@link
   * #LIMIT}. Those it uses aren't dropped, or they'd be downloaded again at once; false, and not kept, if they'd be
   * over {@link #HARD_LIMIT} with it.
   */
  private boolean put(String key, String data) {
    Set<String> inUse = new HashSet<>();
    wanted.forEach(uri -> inUse.add(uri.toASCIIString()));
    String old = images.put(key, data);
    size += data.length() - (old == null ? 0 : old.length());
    for (Iterator<Map.Entry<String, String>> oldest = images.entrySet().iterator(); size > LIMIT && oldest.hasNext(); ) {
      Map.Entry<String, String> entry = oldest.next();
      if (!entry.getKey().equals(key) && !inUse.contains(entry.getKey())) {
        size -= entry.getValue().length();
        oldest.remove();
      }
    }
    if (size > HARD_LIMIT) {
      images.remove(key);
      size -= data.length();
      return false;
    }
    return true;
  }
}
