package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import org.junit.jupiter.api.Test;

class PageTextTest {
  private static final URI FOLDER = URI.create("file:///home/me/docs/");

  @Test
  void onlyLinkMessagesOpenLinks() {
    assertNull(PageText.linkTarget(null, FOLDER));
    assertNull(PageText.linkTarget("hello", FOLDER));
    assertNull(PageText.linkTarget("markdownfx:other:https://example.com", FOLDER));
    assertNull(PageText.linkTarget(PageText.OPEN, FOLDER));
    assertEquals(URI.create("https://example.com/a"), PageText.linkTarget(PageText.OPEN + "https://example.com/a", null));
  }

  @Test
  void relativeLinksAreResolvedAgainstALocalBaseOnly() {
    assertEquals(URI.create("file:///home/me/docs/other.md"), PageText.linkTarget(PageText.OPEN + "other.md", FOLDER));
    assertEquals(URI.create("file:///home/me/other.md"), PageText.linkTarget(PageText.OPEN + "../other.md", FOLDER));
    assertNull(PageText.linkTarget(PageText.OPEN + "other.md", null));
    assertNull(PageText.linkTarget(PageText.OPEN + "other.md", URI.create("https://example.com/")));
    // One that names a host isn't relative to anything
    assertNull(PageText.linkTarget(PageText.OPEN + "//example.com/x", FOLDER));
  }

  @Test
  void queriesAndSpacesResolveAsTheyShould() {
    URI page = URI.create("http://localhost:8080/docs/start.md?old=1#top");
    // Only a query: the same document, with the new query and fragment
    assertEquals(URI.create("http://localhost:8080/docs/start.md?part=2#intro"),
        PageText.linkTarget(PageText.OPEN + "?part=2#intro", page));
    assertEquals(URI.create("http://localhost:8080/docs/start.md?part=2"), PageText.linkTarget(PageText.OPEN + "?part=2", page));
    assertEquals(URI.create("file:///home/me/docs/?q=1"), PageText.linkTarget(PageText.OPEN + "?q=1", FOLDER));
    // Spaces are encoded, and what's encoded already stays so
    assertEquals(URI.create("http://localhost:8080/docs/Next%20Page.md"), PageText.linkTarget(PageText.OPEN + "Next Page.md", page));
    assertEquals(URI.create("http://localhost:8080/docs/Next%20Page.md"), PageText.linkTarget(PageText.OPEN + "Next%20Page.md", page));
    assertEquals(URI.create("file:///home/me/docs/a%20b/c%25d%20e.md?x=%20#f%20g"),
        PageText.linkTarget(PageText.OPEN + "a b/c%25d e.md?x=%20#f g", FOLDER));
  }

  @Test
  void textBecomesAJavaScriptStringThatCantEndEarly() {
    assertEquals("\"a\\\"b\\\\c\\nd\\u003c/script>\\u2028\\u0001\"", PageText.js("a\"b\\c\nd</script>\u2028\u0001"));
    assertFalse(PageText.js("</script><script>").contains("<"));
  }

  @Test
  void whatIsntLoadedSaysWhy() {
    String shown = PageText.failed(URI.create("http://example.com/x.md"), "only localhost\nis read");
    assertTrue(shown.startsWith("> [!CAUTION]\n"), shown);
    assertTrue(shown.contains("`http://example.com/x.md`"), shown);
    assertTrue(shown.contains("only localhost is read"), shown);
  }
}
