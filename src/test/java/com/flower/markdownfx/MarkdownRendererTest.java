package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import org.junit.jupiter.api.Test;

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
  void aPageHasItsThemeItsBaseAndAPolicy() {
    String page = renderer.toPage("![logo](img/logo.png)\n", URI.create("file:///home/me/docs/"), Theme.DARK);
    assertTrue(page.startsWith("<!DOCTYPE html>"), page);
    assertTrue(page.contains("<base href=\"file:///home/me/docs/\">"), page);
    assertTrue(page.contains("content=\"" + MarkdownRenderer.CONTENT_SECURITY_POLICY + "\""), page);
    assertTrue(page.contains(Theme.DARK.css()), "the dark style sheet");
    assertFalse(page.contains(Theme.LIGHT.css()), "not the light one");
    assertTrue(page.contains("<body class=\"markdown-body\">"), page);
    assertTrue(page.contains("src=\"img/logo.png\""), page);
  }

  @Test
  void aBaseCantBreakOutOfItsAttribute() {
    String page = renderer.toPage("", URI.create("file:///tmp/a%22b/"), Theme.LIGHT);
    assertTrue(page.contains("<base href=\"file:///tmp/a%22b/\">"), page);
    assertTrue(MarkdownRenderer.escape("\"><script>").equals("&quot;&gt;&lt;script&gt;"));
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
