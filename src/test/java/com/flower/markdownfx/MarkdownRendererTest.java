package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarkdownRendererTest {
  private final MarkdownRenderer renderer = new MarkdownRenderer();

  @Test
  void headingsHaveIdsForAnchors() {
    String html = renderer.toHtml("# Getting started\n");
    assertTrue(html.contains("<h1 id=\"getting-started\""), html);
  }

  @Test
  void topLevelBlocksSayTheirFirstLine() {
    String html = renderer.toHtml("# Title\n\nFirst\nparagraph\n\n- one\n- two\n");
    assertTrue(html.contains("<h1 id=\"title\" data-line=\"0\">"), html);
    assertTrue(html.contains("<p data-line=\"2\">"), html);
    assertTrue(html.contains("<ul data-line=\"5\">"), html);
    // Only the top level: not the items
    assertFalse(html.contains("<li data-line"), html);
    String code = renderer.toHtml("```\nx\n```\n");
    assertTrue(code.contains("<pre data-line=\"0\"><code>"), code);
  }

  @Test
  void htmlInTheMarkdownIsShownNotRun() {
    String html = renderer.toHtml("<script>alert(1)</script>\n\nA <img src=x onerror=alert(1)> b\n");
    assertFalse(html.contains("<script"), html);
    assertFalse(html.contains("<img src=x"), html);
    assertTrue(html.contains("&lt;script&gt;"), html);
  }

  @Test
  void linksOnlyGoWhereTheyMay() {
    String html = renderer.toHtml("[a](javascript:alert(1)) [b](https://example.com) [c](notes.md) [d](#top)\n");
    assertFalse(html.contains("javascript:"), html);
    assertTrue(html.contains("href=\"https://example.com\""), html);
    assertTrue(html.contains("href=\"notes.md\""), html);
    assertTrue(html.contains("href=\"#top\""), html);
  }

  @Test
  void standaloneHtmlHasItsRelativeLinksResolved(@TempDir Path folder) {
    String links = "[next](next.md) [query](next.md?part=2#intro) [up](../other/page.md#x) [top](#top)"
        + " [abs](https://example.com/a?b=1) [js](javascript:alert(1)) [proto](//example.com/x) [note][^1]\n\n"
        + "[^1]: A note.\n";
    URI page = URI.create("http://localhost:8080/docs/start.md");

    String html = renderer.toHtml(links, page);
    assertTrue(html.contains("href=\"http://localhost:8080/docs/next.md\""), html);
    assertTrue(html.contains("href=\"http://localhost:8080/docs/next.md?part=2#intro\""), html);
    assertTrue(html.contains("href=\"http://localhost:8080/other/page.md#x\""), html);
    assertTrue(html.contains("href=\"#top\""), html);
    assertTrue(html.contains("href=\"https://example.com/a?b=1\""), html);
    assertTrue(html.contains("href=\"//example.com/x\""), "not given the base's host: " + html);
    // Sanitized first: what's dropped isn't brought back by resolving
    assertFalse(html.contains("javascript:"), html);
    assertFalse(html.contains("localhost:8080/docs/javascript"), html);
    assertTrue(html.contains("href=\"#fn-1\""), "footnotes stay in the page: " + html);
    assertTrue(renderer.toPage(links, page, Theme.LIGHT).contains("href=\"http://localhost:8080/docs/next.md\""));

    String local = renderer.toHtml("[next](sub/next%20one.md?q=1#h) [top](#top)", folder.toUri());
    assertTrue(local.contains("href=\"" + folder.toUri() + "sub/next%20one.md?q=1#h\""), local);
    assertTrue(local.contains("href=\"#top\""), local);

    // Only a query: the same document. Spaces encoded, and what's encoded already not again
    String edges = renderer.toHtml("[q](?part=2#intro) [sp](<Next Page.md>) [enc](Next%20Page.md#a%20b) [pct](100%25.md)",
        URI.create("http://localhost:8080/docs/start.md?old=1"));
    assertTrue(edges.contains("href=\"http://localhost:8080/docs/start.md?part=2#intro\""), edges);
    assertTrue(edges.contains("href=\"http://localhost:8080/docs/Next%20Page.md\""), edges);
    assertTrue(edges.contains("href=\"http://localhost:8080/docs/Next%20Page.md#a%20b\""), edges);
    assertTrue(edges.contains("href=\"http://localhost:8080/docs/100%25.md\""), edges);
    assertFalse(edges.contains("%2520"), edges);
    String folderEdges = renderer.toHtml("[q](?q=1) [sp](<a b.md>)", folder.toUri());
    assertTrue(folderEdges.contains("href=\"" + folder.toUri() + "?q=1\""), folderEdges);
    assertTrue(folderEdges.contains("href=\"" + folder.toUri() + "a%20b.md\""), folderEdges);

    // Without a base, and in the view, links stay as written: there Java resolves them on a click
    assertTrue(renderer.toHtml(links).contains("href=\"next.md\""));
    assertTrue(renderer.toHtml(links, URI.create("https://example.com/docs/")).contains("href=\"next.md\""));
    String live = renderer.render(links, page, false).html();
    assertTrue(live.contains("href=\"next.md\""), live);
    assertTrue(live.contains("href=\"next.md?part=2#intro\""), live);
  }

  @Test
  void hasGitHubsTablesStrikethroughTasksAndAutolinks() {
    String html =
        renderer.toHtml(
            "| a | b |\n|---|---|\n| 1 | 2 |\n\n~~gone~~\n\n- [x] done\n- [ ] to do\n\nhttps://example.com\n");
    assertTrue(html.contains("<table"), html);
    assertTrue(html.contains("<del>gone</del>"), html);
    assertTrue(html.contains("<li class=\"task-list-item\">"), html);
    assertTrue(html.contains("type=\"checkbox\""), html);
    assertTrue(html.contains("<a rel=\"nofollow\" href=\"https://example.com\">https://example.com</a>"), html);
  }

  @Test
  void aPageHasItsThemeAndPolicyAndNoBase() {
    String page = renderer.toPage("# Hi\n", null, Theme.DARK);
    assertTrue(page.startsWith("<!DOCTYPE html>"), page);
    assertTrue(page.contains("content=\"" + MarkdownRenderer.CONTENT_SECURITY_POLICY + "\""), page);
    assertTrue(page.contains(Theme.DARK.css()), "the dark style sheet");
    assertFalse(page.contains(Theme.LIGHT.css()), "not the light one");
    assertTrue(page.contains("<body class=\"markdown-body\">"), page);
    assertFalse(page.contains("<base"), page);
  }

  @Test
  void thePolicyLetsInOnlyLocalImagesAndMediaAndNoScript() {
    String policy = MarkdownRenderer.CONTENT_SECURITY_POLICY;
    assertTrue(policy.startsWith("default-src 'none'; "), policy);
    assertTrue(policy.contains("base-uri 'none'") && policy.contains("form-action 'none'"), policy);
    for (String never : List.of("script-src", "connect-src", "frame-src", "object-src", "unsafe-eval", "img-src file:",
        "img-src data: file:")) {
      assertFalse(policy.contains(never), never + " in " + policy);
    }
    // Exactly this: no http or https source at all, not even localhost, which Java reads instead
    assertEquals("default-src 'none'; img-src data:; media-src 'none'; style-src 'unsafe-inline'; font-src data:;"
        + " base-uri 'none'; form-action 'none'", policy);
    assertFalse(policy.contains("file:"), "no file: at all");
    for (String part : policy.split(";", -1)) {
      for (String source : part.strip().split(" ", -1)) {
        assertFalse(source.contains("http") || source.contains("://") || source.contains("*"), source);
      }
    }
  }

  private static String[] sneaky() {
    return new String[] {
      "https://example.com/pixel.png",
      "HTTP://EXAMPLE.COM/pixel.png",
      "//example.com/pixel.png",
      "\\\\example.com\\pixel.png",
      "/\\example.com/pixel.png",
      "file://example.com/pixel.png",
      "file:////example.com/share/pixel.png",
      "http://localhost@example.com/pixel.png",
      "http://user@localhost/pixel.png",
      "http://localhost.example.com/pixel.png",
      "http://127.0.0.1.nip.io/pixel.png",
      "http://localhost./pixel.png",
      "http://[::1]/pixel.png",
      "http://0.0.0.0/pixel.png",
      "ftp://localhost/pixel.png",
      "jar:file:///tmp/a.jar!/pixel.png",
      "javascript:alert(1)",
      "data:text/html,<script>alert(1)</script>",
      "data:image/svg+xml",
    };
  }

  @Test
  void imagesFromAnywhereButHereAreNotLoaded(@TempDir Path folder) {
    for (String address : sneaky()) {
      for (URI base : new URI[] {null, folder.toUri(), URI.create("http://localhost:8080/docs/readme.md")}) {
        if (address.equals("data:image/svg+xml")) {
          continue;
        }
        String html = renderer.toHtml("![pixel](<" + address + ">)\n", base);
        String where = address + " from " + base + ": " + html;
        assertFalse(html.contains("<img"), where);
        assertFalse(html.contains("<video") || html.contains("<audio"), where);
        assertFalse(html.contains("example.com/pixel") && html.contains("src="), where);
      }
    }
  }

  @Test
  void anImageNotLoadedShowsItsText() {
    String html = renderer.toHtml("![a pixel](https://example.com/pixel.png)\n");
    assertTrue(html.contains("<span class=\"markdownfx-blocked\""), html);
    assertTrue(html.contains("a pixel (not loaded)"), html);
    assertFalse(html.contains("<img"), html);
  }

  @Test
  void localImagesArePutInThePage(@TempDir Path folder) throws Exception {
    Files.createDirectories(folder.resolve("img"));
    Files.write(folder.resolve("img/logo.png"), new byte[] {1, 2, 3});
    String expected = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[] {1, 2, 3});
    String html = renderer.toHtml("![logo](img/logo.png)\n", folder.toUri());
    assertTrue(html.contains("src=\"" + expected + "\""), html);
    assertFalse(html.contains("file:"), html);

    MarkdownRenderer.Rendered keyed = renderer.render("![logo](img/logo.png) ![again](img/logo.png)\n", folder.toUri(), false);
    assertFalse(keyed.html().contains("data:"), keyed.html());
    assertTrue(keyed.html().contains("data-local=\""), keyed.html());
    assertEquals(1, keyed.images().size(), keyed.images().toString());
    assertEquals(expected, keyed.images().values().iterator().next());

    // Not without a base, nor files that aren't images, nor missing ones
    assertFalse(renderer.toHtml("![logo](img/logo.png)\n").contains("<img"));
    Files.writeString(folder.resolve("notes.txt"), "secret");
    assertFalse(renderer.toHtml("![notes](notes.txt)\n", folder.toUri()).contains("<img"));
    assertFalse(renderer.toHtml("![gone](gone.png)\n", folder.toUri()).contains("<img"));
  }

  @Test
  void exportsAreRenderedInTheBackgroundEvenWhenEverythingIsKnown(@TempDir Path folder) throws Exception {
    Files.write(folder.resolve("local.png"), new byte[] {1, 2, 3});
    Thread caller = Thread.currentThread();
    List<Thread> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    MarkdownRenderer.Gate gate = request -> {
      asked.add(Thread.currentThread());
      return null;
    };
    LocalhostImages images = new LocalhostImages(() -> {});
    String page = new MarkdownRenderer()
        .pageAsync("![local](local.png)\n", folder.toUri(), Theme.LIGHT, images, gate)
        .get(10, java.util.concurrent.TimeUnit.SECONDS);
    assertTrue(page.contains("data:image/png"));
    assertFalse(asked.isEmpty());
    assertTrue(asked.stream().noneMatch(caller::equals), "rendered on the caller's thread");
  }

  @Test
  void localhostImagesAreNeverAddressedToThePage() {
    URI a = URI.create("http://localhost:8080/a.png");
    URI b = URI.create("https://127.0.0.1/b.png");
    URI c = URI.create("http://127.0.0.1:9000/docs/img/c.png");
    String markdown = "![a](http://localhost:8080/a.png) ![b](https://127.0.0.1/b.png) ![c](img/c.png)\n";
    URI base = URI.create("http://127.0.0.1:9000/docs/readme.md");
    String data = "data:image/png;base64,AAAA";
    MarkdownRenderer.ImageLookup lookup =
        uri -> uri.equals(a) ? new MarkdownRenderer.Found(data, null)
            : uri.equals(b) ? new MarkdownRenderer.Found(null, "the server answered 404") : null;

    // In the view: a by key, b refused, c to come, and no http source anywhere
    MarkdownRenderer.Rendered live = renderer.render(markdown, base, false, lookup);
    assertEquals(java.util.Map.of(a.toString(), data), live.images());
    assertEquals(List.of(c), live.pending());
    assertEquals(List.of(a, b, c), live.localhost(), "all of them, known or not");
    assertTrue(live.html().contains("data-local=\"" + a + "\""), live.html());
    assertTrue(live.html().contains("b (not loaded)") && live.html().contains("the server answered 404"), live.html());
    assertTrue(live.html().contains("class=\"markdownfx-pending\" data-local=\"" + c + "\""), live.html());
    assertFalse(live.html().contains("src="), live.html());

    // Standing alone: what's known is in it, the rest not loaded
    MarkdownRenderer.Rendered alone = renderer.render(markdown, base, true, lookup);
    assertTrue(alone.html().contains("src=\"" + data + "\""), alone.html());
    assertTrue(alone.html().contains("c (not loaded)") && alone.html().contains("not downloaded yet"), alone.html());
    assertFalse(alone.html().contains("src=\"http"), alone.html());
    // A renderer of its own downloads nothing by itself
    assertFalse(renderer.toHtml(markdown, base).contains("src=\"http"));
  }

  @Test
  void mediaBecomeButtonsThatNameNoAddress(@TempDir Path folder) {
    // Never a player in the page, which may load no media, and never a media address: only a place in a list
    String markdown = "![clip](clip.mp4) ![song](audio/song.mp3) ![](talk.wav) ![web](web.webm)"
        + " ![tone](data:audio/wav;base64,AAAA) ![far](https://example.com/far.mp4)\n";
    MarkdownRenderer.Rendered live = renderer.render(markdown, folder.toUri(), false);
    String html = live.html();
    assertTrue(html.contains("role=\"button\" tabindex=\"0\" data-media=\"0\" title=\"Play video\">▶ clip</span>"), html);
    assertTrue(html.contains("data-media=\"1\" title=\"Play audio\">▶ song</span>"), html);
    assertTrue(html.contains("data-media=\"2\" title=\"Play audio\">▶ audio</span>"), html);
    assertEquals(List.of(
        new MarkdownRenderer.MediaItem("video", "clip.mp4", folder.toUri().resolve("clip.mp4"), ResourceEvent.Source.FILE, "clip"),
        new MarkdownRenderer.MediaItem("audio", "audio/song.mp3", folder.toUri().resolve("audio/song.mp3"),
            ResourceEvent.Source.FILE, "song"),
        new MarkdownRenderer.MediaItem("audio", "talk.wav", folder.toUri().resolve("talk.wav"), ResourceEvent.Source.FILE,
            "talk.wav")),
        live.media());
    // Unplayable formats stay links, as before
    assertTrue(html.contains("<a href=\"file://" + folder.toUri().getRawPath() + "web.webm\">web (can't be played here)</a>"), html);
    assertTrue(html.contains("tone (not played)") && html.contains("far (not played)"), html);
    for (String address : List.of("clip.mp4", "song.mp3", "talk.wav", "far.mp4", "base64,AAAA")) {
      assertFalse(html.contains(address), address + " in " + html);
    }
    MarkdownRenderer.Rendered localhost = renderer.render("![clip](videos/demo.mp4)\n",
        URI.create("http://localhost:8080/docs/readme.md"), false);
    assertEquals(URI.create("http://localhost:8080/docs/videos/demo.mp4"), localhost.media().get(0).resolved());
    assertEquals(ResourceEvent.Source.LOCALHOST, localhost.media().get(0).source());
    assertFalse(localhost.html().contains("localhost") || localhost.html().contains("demo.mp4"), localhost.html());
    // Standing alone, with no player: no buttons
    String inline = renderer.toHtml("![clip](clip.mp4)\n", folder.toUri());
    assertTrue(inline.contains("clip (video)") && !inline.contains("role=\"button\"") && !inline.contains("clip.mp4"), inline);
    for (String page : List.of(html, inline, localhost.html())) {
      assertFalse(page.contains("<video") || page.contains("<audio") || page.contains("src="), page);
    }
    // Refused by the application: not played, saying why, still without the address
    MarkdownRenderer.Rendered refused = renderer.render("![clip](clip.mp4)\n", folder.toUri(), false, uri -> null,
        request -> request.kind() == ResourceEvent.Kind.MEDIA ? "no media here" : null);
    assertTrue(refused.media().isEmpty());
    assertTrue(refused.html().contains("title=\"Not played: no media here\">clip (not played)"), refused.html());
    assertFalse(refused.html().contains("clip.mp4"), refused.html());
  }

  @Test
  void mermaidFencesAreDiagramsOnlyWhenAskedFor() {
    String markdown = "```mermaid\ngraph TD\n  A-->B\n```\n\n```java\nint a;\n```\n";
    MarkdownRenderer.Rendered drawn = new MarkdownRenderer(true).render(markdown, null, false);
    assertTrue(drawn.hasMermaid());
    assertTrue(drawn.html().contains(
        "<div class=\"markdownfx-diagram\" data-line=\"0\"><pre class=\"markdownfx-diagram-source\">graph TD\n  A--&gt;B\n</pre></div>"),
        drawn.html());
    assertTrue(drawn.html().contains("<pre data-line=\"5\"><code class=\"language-java\">int a;\n</code></pre>"), drawn.html());

    MarkdownRenderer.Rendered plain = renderer.render(markdown, null, false);
    assertFalse(plain.hasMermaid());
    assertTrue(plain.html().contains("<code class=\"language-mermaid\">"), plain.html());
    assertFalse(plain.html().contains("markdownfx-diagram"), plain.html());
    // Never the class Mermaid draws into by itself
    assertFalse(drawn.html().contains("class=\"mermaid\""), drawn.html());
  }

  @Test
  void bothThemesAreThere() {
    for (Theme theme : Theme.values()) {
      assertTrue(theme.css().contains(".markdown-body"), theme.name());
    }
  }

  @Test
  void hasGitHubsAlertsAndFootnotes() {
    String html = renderer.toHtml("> [!WARNING]\n> Careful.\n\nText[^1].\n\n[^1]: The note.\n");
    assertTrue(html.contains("class=\"markdown-alert markdown-alert-warning\" data-alert-type=\"warning\" data-line=\"0\""), html);
    // Only the outermost tag says the line
    assertTrue(html.contains("<p class=\"markdown-alert-title\">Warning</p>"), html);
    assertTrue(html.contains("<a href=\"#fn-1\""), html);
    assertTrue(html.contains("<section class=\"footnotes\""), html);
    assertTrue(html.contains("<li id=\"fn-1\">"), html);
    assertTrue(html.contains("aria-label=\"Back to reference 1\">"), html);
  }

  @Test
  void bothThemesStyleAlertsAndFootnotes() {
    for (Theme theme : Theme.values()) {
      assertTrue(theme.css().contains(".markdown-alert-warning"), theme.name());
      assertTrue(theme.css().contains(".footnotes"), theme.name());
    }
  }
}
