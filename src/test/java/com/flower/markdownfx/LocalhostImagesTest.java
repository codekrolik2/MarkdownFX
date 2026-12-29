package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The scheduling and caching of localhost images, with downloads that finish when the test says. */
class LocalhostImagesTest {
  private final Map<URI, List<CompletableFuture<String>>> asked = new LinkedHashMap<>();
  private final AtomicInteger changes = new AtomicInteger();
  private final AtomicLong now = new AtomicLong();
  /** When each download's transfer ends: with its result, unless {@link #heldTransfers} keeps them going. */
  private final Map<URI, List<CompletableFuture<Void>>> ends = new LinkedHashMap<>();
  private boolean heldTransfers;
  private final LocalhostImages images =
      new LocalhostImages(
          changes::incrementAndGet,
          (uri, progress) -> {
            CompletableFuture<String> download = new CompletableFuture<>();
            CompletableFuture<Void> ended = new CompletableFuture<>();
            if (!heldTransfers) {
              var unused = download.whenComplete((data, failure) -> ended.complete(null));
            }
            asked.computeIfAbsent(uri, u -> new ArrayList<>()).add(download);
            ends.computeIfAbsent(uri, u -> new ArrayList<>()).add(ended);
            return new LocalhostImages.Download(download, ended);
          },
          now::get);

  private static URI image(int i) {
    return URI.create("http://127.0.0.1:9/" + i + ".png");
  }

  private CompletableFuture<String> last(URI uri) {
    List<CompletableFuture<String>> downloads = asked.get(uri);
    return downloads.get(downloads.size() - 1);
  }

  @Test
  void oneDownloadPerAddressAtATime() {
    images.want(List.of(image(1), image(1), image(2)));
    images.want(List.of(image(1), image(2)));
    assertEquals(2, images.started());
    last(image(1)).complete("data:image/png;base64,AQ==");
    assertEquals("data:image/png;base64,AQ==", images.find(image(1)).data());
    assertEquals(1, changes.get());
    // Known now: not downloaded again
    images.want(List.of(image(1), image(2)));
    assertEquals(2, images.started());
  }

  @Test
  void aLongDocumentLoadsEveryImageFewAtATime() {
    List<URI> document = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      document.add(image(i));
    }
    images.want(document);
    assertEquals(LocalhostImages.ACTIVE, images.started());
    // As each finishes, the next starts, with no one asking again
    for (int i = 0; i < 100; i++) {
      assertTrue(images.started() - i <= LocalhostImages.ACTIVE, "at most four at once");
      last(image(i)).complete("data:image/png;base64,AQ==");
    }
    assertEquals(100, images.started());
    for (URI uri : document) {
      assertNotNull(images.find(uri), uri.toString());
    }
  }

  @Test
  void onlyTheCurrentDocumentIsDownloaded() {
    images.want(List.of(image(1), image(2), image(3), image(4), image(5), image(6)));
    images.want(List.of(image(7)));
    for (int i = 1; i <= 4; i++) {
      last(image(i)).complete("data:image/png;base64,AQ==");
    }
    assertTrue(asked.containsKey(image(7)));
    assertFalse(asked.containsKey(image(5)) || asked.containsKey(image(6)), "not wanted any more");
  }

  @Test
  void refusalsAreKeptForAWhile() {
    images.want(List.of(image(1)));
    last(image(1)).completeExceptionally(new IllegalArgumentException("the server answered 404"));
    assertEquals("the server answered 404", images.find(image(1)).refusal());
    images.want(List.of(image(1)));
    assertEquals(1, images.started());
    now.addAndGet(LocalhostImages.REFUSED_FOR.toNanos() + 1);
    assertNull(images.find(image(1)), "expired");
    images.want(List.of(image(1)));
    assertEquals(2, images.started());
  }

  @Test
  void whatADownloadFromBeforeARefreshBringsIsThrownAway() {
    images.want(List.of(image(1)));
    CompletableFuture<String> old = last(image(1));
    images.refresh();
    assertTrue(old.isCancelled(), "stopped");
    images.want(List.of(image(1)));
    CompletableFuture<String> fresh = last(image(1));
    assertEquals(2, images.started());
    // Even if the old one still answers, it doesn't count
    old.obtrudeValue("data:image/png;base64,T0xE");
    assertNull(images.find(image(1)));
    fresh.complete("data:image/png;base64,TkVX");
    assertEquals("data:image/png;base64,TkVX", images.find(image(1)).data());
  }

  @Test
  void aRefreshDoesntRestartThePreviousDocumentsDownloads() {
    images.want(List.of(image(1), image(2), image(3), image(4), image(5), image(6)));
    assertEquals(4, images.started());
    images.refresh();
    // The old document's 5 and 6 aren't started, nor 1 to 4 again
    assertEquals(4, images.started());
    assertEquals(List.of(), images.wanted());
    images.want(List.of(image(7)));
    assertEquals(5, images.started());
    assertEquals(List.of(image(7)), new ArrayList<>(asked.keySet()).subList(4, 5));
  }

  @Test
  void aDownloadKeepsItsPlaceUntilItsTransferHasEnded() {
    heldTransfers = true;
    images.want(List.of(image(1), image(2), image(3), image(4)));
    images.refresh();
    for (int i = 1; i <= 4; i++) {
      assertTrue(last(image(i)).isCancelled(), "cancelled " + i);
    }
    // Cancelled, but still transferring: no more than four at once, refresh or not
    images.want(List.of(image(5), image(6), image(7), image(8)));
    assertEquals(4, images.started());
    assertEquals(4, images.transferring());
    ends.get(image(1)).get(0).complete(null);
    ends.get(image(2)).get(0).complete(null);
    assertEquals(6, images.started());
    assertEquals(4, images.transferring());
  }

  @Test
  void imagesTheDocumentShowsArentDroppedForNewOnes() {
    String big = "data:image/png;base64," + "A".repeat(20 * 1024 * 1024);
    List<URI> shown = List.of(image(1), image(2), image(3), image(4));
    images.want(shown);
    shown.forEach(uri -> last(uri).complete(big));
    // The same document, with one more: all of them are told, the known ones too
    List<URI> more = new ArrayList<>(shown);
    more.add(image(5));
    images.want(more);
    last(image(5)).complete(big);
    for (URI uri : more) {
      assertNotNull(images.find(uri), "dropped " + uri);
    }
    assertEquals(5, images.started());
  }

  @Test
  void moreRefusalsThanAreKeptDontStartEndlessRetries() {
    List<URI> document = new ArrayList<>();
    for (int i = 0; i < LocalhostImages.MAX_REFUSED + 50; i++) {
      document.add(image(i));
    }
    images.want(document);
    for (int i = 0; i < document.size(); i++) {
      last(image(i)).completeExceptionally(new IllegalArgumentException("the server answered 404"));
    }
    assertEquals(document.size(), images.started());
    // Rendered again and again: none is asked for again while its refusal holds
    for (int i = 0; i < 5; i++) {
      images.want(document);
    }
    assertEquals(document.size(), images.started());
    for (URI uri : document) {
      assertNotNull(images.find(uri), "forgotten " + uri);
    }
  }

  @Test
  void closingStopsEverythingForGood() {
    images.want(List.of(image(1), image(2)));
    CompletableFuture<Map<URI, MarkdownRenderer.Found>> export = images.all(List.of(image(3)));
    images.close();
    images.close();
    assertTrue(last(image(1)).isCancelled() && last(image(2)).isCancelled(), "downloads stopped");
    assertTrue(export.isCancelled(), "export cancelled");
    images.want(List.of(image(4)));
    assertTrue(images.all(List.of(image(5))).isCompletedExceptionally());
    assertFalse(asked.containsKey(image(4)) || asked.containsKey(image(5)), "nothing after closing");
  }

  @Test
  void refreshForgetsImagesAndRefusals() {
    images.want(List.of(image(1), image(2)));
    last(image(1)).complete("data:image/png;base64,AQ==");
    last(image(2)).completeExceptionally(new IllegalArgumentException("no"));
    images.refresh();
    assertNull(images.find(image(1)));
    assertNull(images.find(image(2)));
  }

  @Test
  void anExportGetsWhatWasFoundThenAndKeepsIt() throws Exception {
    images.want(List.of(image(1)));
    last(image(1)).complete("data:image/png;base64,AQ==");
    CompletableFuture<Map<URI, MarkdownRenderer.Found>> export = images.all(List.of(image(1), image(2), image(3)));
    assertFalse(export.isDone());
    last(image(2)).complete("data:image/png;base64,Ag==");
    last(image(3)).completeExceptionally(new IllegalArgumentException("no"));
    Map<URI, MarkdownRenderer.Found> found = export.get();
    assertEquals(3, found.size());
    assertEquals("data:image/png;base64,AQ==", found.get(image(1)).data());
    assertEquals("no", found.get(image(3)).refusal());
    images.refresh();
    assertEquals("data:image/png;base64,Ag==", found.get(image(2)).data(), "unchanged by what happens after");
  }

  @Test
  void theCurrentDocumentsImagesAreKeptWhileOthersMakeRoom() {
    String big = "data:image/png;base64," + "A".repeat(20 * 1024 * 1024);
    List<URI> document = List.of(image(1), image(2), image(3), image(4));
    images.want(document);
    for (URI uri : document) {
      last(uri).complete(big);
    }
    // 80 MB, over the 64 MB, but all in use
    for (URI uri : document) {
      assertNotNull(images.find(uri), uri.toString());
    }
    images.want(List.of(image(5)));
    last(image(5)).complete(big);
    int kept = 0;
    for (URI uri : document) {
      kept += images.find(uri) == null ? 0 : 1;
    }
    assertTrue(kept < 4, "the old document's images make room");
    assertNotNull(images.find(image(5)));
  }
}
