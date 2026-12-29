package com.flower.markdownfx;

import java.net.URI;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.footnotes.FootnotesExtension;
import org.commonmark.ext.gfm.alerts.AlertsExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Document;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlRenderer;

/**
 * Markdown to HTML, with GitHub's tables, strikethrough, task lists, autolinks, footnotes and alerts ({@code > [!NOTE]}),
 * and ids on headings.
 *
 * <p>HTML in the Markdown is shown as text, not run, and links and images that aren't http, https, mailto or
 * relative are left without a target. Top-level blocks say which line of the Markdown they start at, in
 * {@value #LINE_ATTRIBUTE}, counted from 0. Thread-safe.
 */
public final class MarkdownRenderer {
  /** The attribute with a block's first line. */
  public static final String LINE_ATTRIBUTE = "data-line";

  /**
   * Nothing but inline styles, data fonts and images is loaded. Scripts are run only by the view, not by the
   * page.
   */
  static final String CONTENT_SECURITY_POLICY =
      "default-src 'none'; style-src 'unsafe-inline'; font-src data:; img-src file: data: http: https:";

  private static final List<Extension> EXTENSIONS =
      List.of(
          TablesExtension.create(),
          StrikethroughExtension.create(),
          TaskListItemsExtension.create(),
          AutolinkExtension.create(),
          HeadingAnchorExtension.create(),
          FootnotesExtension.create(),
          AlertsExtension.create());

  private final Parser parser =
      Parser.builder().extensions(EXTENSIONS).includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
  private final HtmlRenderer renderer =
      HtmlRenderer.builder()
          .extensions(EXTENSIONS)
          .escapeHtml(true)
          .sanitizeUrls(true)
          .attributeProviderFactory(context -> new Attributes())
          .build();

  /** The HTML of the Markdown, without a page around it. */
  public String toHtml(String markdown) {
    return renderer.render(parser.parse(markdown));
  }

  /**
   * A whole page: the HTML of the Markdown, styled by {@code theme}. Relative links and images are taken from
   * {@code base}, if there is one, such as the directory of the Markdown file.
   */
  public String toPage(String markdown, @Nullable URI base, Theme theme) {
    StringBuilder page =
        new StringBuilder("<!DOCTYPE html>\n<html><head><meta charset=\"UTF-8\">")
            .append("<meta http-equiv=\"Content-Security-Policy\" content=\"")
            .append(CONTENT_SECURITY_POLICY)
            .append("\">");
    if (base != null) {
      page.append("<base href=\"").append(escape(base.toString())).append("\">");
    }
    return page.append("<style>\n")
        .append(theme.css())
        .append("\n</style></head>\n<body class=\"markdown-body\">\n")
        .append(toHtml(markdown))
        .append("</body></html>\n")
        .toString();
  }

  static String escape(String attribute) {
    return attribute
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;");
  }

  /** Made for each rendering: the first tag of a node is its outermost. */
  private static final class Attributes implements AttributeProvider {
    private @Nullable Node lined;

    @Override
    public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
      if (node.getParent() instanceof Document && node != lined) {
        lined = node;
        List<SourceSpan> spans = node.getSourceSpans();
        if (!spans.isEmpty()) {
          attributes.put(LINE_ATTRIBUTE, String.valueOf(spans.get(0).getLineIndex()));
        }
      }
      if (node instanceof ListItem && isTask(node)) {
        attributes.put("class", "task-list-item");
      }
    }

    /** The marker is the item's first child, or that of its first paragraph. */
    private static boolean isTask(Node item) {
      Node first = item.getFirstChild();
      return first instanceof TaskListItemMarker
          || (first != null && first.getFirstChild() instanceof TaskListItemMarker);
    }
  }
}
