package com.flower.markdownfx;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.Document;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.SourceSpan;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlNodeRendererContext;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.HtmlWriter;

/**
 * Markdown to HTML, with GitHub's tables, strikethrough, task lists, autolinks, footnotes and alerts ({@code > [!NOTE]}),
 * and ids on headings. Made for local use: see LOCAL-ONLY.md.
 *
 * <ul>
 *   <li>HTML in the Markdown is shown as text, not run. Links that aren't http, https, mailto or relative lose their
 *       target.
 *   <li>Images come only from local files, which are put in as {@code data:}, from {@code data:}, or from {@code
 *       localhost} and {@code 127.0.0.1}. Any other is shown as its text, marked as not loaded.
 *   <li>An image-style link to audio or video becomes a player, by the same rule. Formats JavaFX can't play stay
 *       links.
 *   <li>With Mermaid on, a {@code mermaid} fence becomes {@code <div class="markdownfx-diagram">} with its source as
 *       text, for the view to draw. Not {@code class="mermaid"}, which Mermaid would draw into by itself, past the
 *       view's checks.
 * </ul>
 *
 * <p>Relative addresses are resolved against a base, a local folder or localhost, by the renderer itself: the page has
 * no {@code <base>}. Top-level blocks say which line of the Markdown they start at, in {@value #LINE_ATTRIBUTE}, counted
 * from 0. Thread-safe.
 */
public final class MarkdownRenderer {
  /** The attribute with a block's first line. */
  public static final String LINE_ATTRIBUTE = "data-line";

  /** The largest local image put in a page. */
  public static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;

  private static final String LOCALHOST =
      "http://localhost:* https://localhost:* http://127.0.0.1:* https://127.0.0.1:*";

  /**
   * What WebKit lets the page load: images from {@code data:} and localhost, media from local files, {@code data:}
   * and localhost, the inline styles and the data font of the jar, and nothing else. No script source, no requests,
   * no frames, objects, forms or base.
   */
  static final String CONTENT_SECURITY_POLICY =
      "default-src 'none'; img-src data: " + LOCALHOST + "; media-src file: data: " + LOCALHOST
          + "; style-src 'unsafe-inline'; font-src data:; base-uri 'none'; form-action 'none'";

  static final Map<String, String> IMAGES =
      Map.of(
          "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg", "gif", "image/gif", "svg", "image/svg+xml",
          "webp", "image/webp", "bmp", "image/bmp", "ico", "image/x-icon");
  static final Set<String> VIDEO = Set.of("mp4", "m4v");
  static final Set<String> AUDIO = Set.of("mp3", "m4a", "wav", "aif", "aiff");
  /** Media JavaFX can't play: shown as links. */
  static final Set<String> UNPLAYABLE = Set.of("webm", "ogg", "ogv", "oga", "opus", "mkv", "flac", "avi", "mov");

  private static final List<Extension> EXTENSIONS =
      List.of(
          TablesExtension.create(),
          StrikethroughExtension.create(),
          TaskListItemsExtension.create(),
          AutolinkExtension.create(),
          HeadingAnchorExtension.create(),
          FootnotesExtension.create(),
          AlertsExtension.create());

  private final boolean mermaid;
  private final Parser parser =
      Parser.builder().extensions(EXTENSIONS).includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
  private final ImageCache cache = new ImageCache(64L * 1024 * 1024);

  /** Without Mermaid: its fences are code. */
  public MarkdownRenderer() {
    this(false);
  }

  public MarkdownRenderer(boolean mermaid) {
    this.mermaid = mermaid;
  }

  /** The HTML of the Markdown, without a page around it, and without a base: relative images aren't shown. */
  public String toHtml(String markdown) {
    return toHtml(markdown, null);
  }

  /** The HTML, with relative addresses taken from {@code base}, a local folder or localhost. */
  public String toHtml(String markdown, @Nullable URI base) {
    return render(markdown, base, true).html();
  }

  /** A whole page, styled by {@code theme}, that stands alone: local images are in it. */
  public String toPage(String markdown, @Nullable URI base, Theme theme) {
    return page(theme, toHtml(markdown, base));
  }

  /** The page around {@code body}: its policy, and the theme's style sheet. */
  static String page(Theme theme, String body) {
    return "<!DOCTYPE html>\n<html><head><meta charset=\"UTF-8\">"
        + "<meta http-equiv=\"Content-Security-Policy\" content=\"" + CONTENT_SECURITY_POLICY + "\">"
        + "<style id=\"markdownfx-theme\">\n" + theme.css() + "\n</style></head>\n"
        + "<body class=\"markdown-body\">\n" + body + "</body></html>\n";
  }

  /**
   * The HTML, and the local images in it. With {@code inline}, they're in the HTML. Otherwise each is {@code <img
   * data-local="key">}, with its {@code data:} address in {@link Rendered#images()}, so the view sends each only once.
   */
  Rendered render(String markdown, @Nullable URI base, boolean inline) {
    Context context = new Context(base != null && LocalAddresses.isBase(base) ? base : null, inline, cache);
    HtmlRenderer.Builder builder =
        HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .escapeHtml(true)
            .sanitizeUrls(true)
            // Standing alone, the HTML has its relative links resolved: in the view, Java resolves them on a click
            .attributeProviderFactory(c -> new Attributes(inline ? context.base : null))
            .nodeRendererFactory(c -> new MediaRenderer(c, context));
    if (mermaid) {
      builder.nodeRendererFactory(c -> new MermaidRenderer(c, context));
    }
    String html = builder.build().render(parser.parse(markdown));
    return new Rendered(html, Map.copyOf(context.images), context.diagrams);
  }

  record Rendered(String html, Map<String, String> images, boolean hasMermaid) {}

  /** What one rendering needs and finds. */
  private static final class Context {
    final @Nullable URI base;
    final boolean inline;
    final ImageCache cache;
    final Map<String, String> images = new HashMap<>();
    boolean diagrams;

    Context(@Nullable URI base, boolean inline, ImageCache cache) {
      this.base = base;
      this.inline = inline;
      this.cache = cache;
    }
  }

  /** Images, audio and video, by the rule of LocalAddresses. */
  private static final class MediaRenderer implements NodeRenderer {
    private final HtmlNodeRendererContext html;
    private final Context context;

    MediaRenderer(HtmlNodeRendererContext html, Context context) {
      this.html = html;
      this.context = context;
    }

    @Override
    public Set<Class<? extends Node>> getNodeTypes() {
      return Set.of(Image.class);
    }

    @Override
    public void render(Node node) {
      Image image = (Image) node;
      String alt = altText(image);
      String written = image.getDestination();
      LocalAddresses.Target target = LocalAddresses.pageTarget(written, context.base);
      HtmlWriter writer = html.getWriter();
      if (target == null) {
        blocked(writer, alt, written, "only local files and localhost are shown");
        return;
      }
      String kind;
      String address;
      if (target.kind() == LocalAddresses.Kind.DATA) {
        address = written.strip();
        String type = address.substring(5, 11).toLowerCase(Locale.ROOT);
        kind = type.startsWith("image/") ? "image" : type.startsWith("video/") ? "video" : "audio";
      } else {
        address =
            target.kind() == LocalAddresses.Kind.FILE
                ? "file://" + target.uri().getRawPath()
                : target.uri().toASCIIString();
        String extension = extension(target.uri().getPath());
        kind =
            VIDEO.contains(extension)
                ? "video"
                : AUDIO.contains(extension) ? "audio" : UNPLAYABLE.contains(extension) ? "unplayable" : "image";
      }
      Map<String, String> attributes = new LinkedHashMap<>();
      String title = image.getTitle();
      if (title != null) {
        attributes.put("title", title);
      }
      switch (kind) {
        case "video", "audio" -> {
          attributes.put("controls", "");
          attributes.put("preload", "metadata");
          attributes.put("src", address);
          writer.tag(kind, html.extendAttributes(image, kind, attributes));
          writer.text(alt);
          writer.tag("/" + kind);
        }
        case "unplayable" -> {
          attributes.put("href", address);
          writer.tag("a", html.extendAttributes(image, "a", attributes));
          writer.text(alt.isEmpty() ? address : alt);
          writer.text(" (can't be played here)");
          writer.tag("/a");
        }
        default -> {
          if (target.kind() == LocalAddresses.Kind.FILE) {
            String data = context.cache.dataAddress(target.uri());
            if (data == null) {
              blocked(writer, alt, written, "not an image file, or larger than " + MAX_IMAGE_BYTES / 1024 / 1024 + " MB");
              return;
            }
            if (context.inline) {
              attributes.put("src", data);
            } else {
              String key = target.uri().getRawPath();
              context.images.put(key, data);
              attributes.put("data-local", key);
            }
          } else {
            attributes.put("src", address);
          }
          attributes.put("alt", alt);
          writer.tag("img", html.extendAttributes(image, "img", attributes), true);
        }
      }
    }

    private void blocked(HtmlWriter writer, String alt, String written, String why) {
      Map<String, String> attributes = new LinkedHashMap<>();
      attributes.put("class", "markdownfx-blocked");
      attributes.put("title", "Not loaded, " + why + ": " + written);
      writer.tag("span", attributes);
      writer.text(alt.isEmpty() ? "image" : alt);
      writer.text(" (not loaded)");
      writer.tag("/span");
    }
  }

  /** Mermaid fences as diagrams for the view to draw; other fences as commonmark writes them. */
  private static final class MermaidRenderer implements NodeRenderer {
    private final HtmlNodeRendererContext html;
    private final Context context;

    MermaidRenderer(HtmlNodeRendererContext html, Context context) {
      this.html = html;
      this.context = context;
    }

    @Override
    public Set<Class<? extends Node>> getNodeTypes() {
      return Set.of(FencedCodeBlock.class);
    }

    @Override
    public void render(Node node) {
      FencedCodeBlock block = (FencedCodeBlock) node;
      String info = block.getInfo() == null ? "" : block.getInfo().strip();
      int space = info.indexOf(' ');
      String language = space < 0 ? info : info.substring(0, space);
      String literal = block.getLiteral() == null ? "" : block.getLiteral();
      HtmlWriter writer = html.getWriter();
      writer.line();
      if (language.equalsIgnoreCase("mermaid")) {
        context.diagrams = true;
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("class", "markdownfx-diagram");
        writer.tag("div", html.extendAttributes(block, "div", attributes));
        writer.tag("pre", Map.of("class", "markdownfx-diagram-source"));
        writer.text(literal);
        writer.tag("/pre");
        writer.tag("/div");
      } else {
        // As commonmark's own renderer writes them
        Map<String, String> code = new LinkedHashMap<>();
        if (!language.isEmpty()) {
          code.put("class", "language-" + language);
        }
        writer.tag("pre", html.extendAttributes(block, "pre", new LinkedHashMap<>()));
        writer.tag("code", html.extendAttributes(block, "code", code));
        writer.text(literal);
        writer.tag("/code");
        writer.tag("/pre");
      }
      writer.line();
    }
  }

  /** The text of an image's description, for {@code alt}. */
  static String altText(Node image) {
    StringBuilder text = new StringBuilder();
    image.accept(
        new AbstractVisitor() {
          @Override
          public void visit(Text node) {
            text.append(node.getLiteral());
          }

          @Override
          public void visit(Code node) {
            text.append(node.getLiteral());
          }

          @Override
          public void visit(SoftLineBreak node) {
            text.append(' ');
          }

          @Override
          public void visit(HardLineBreak node) {
            text.append(' ');
          }
        });
    return text.toString();
  }

  static String extension(@Nullable String path) {
    if (path == null) {
      return "";
    }
    int slash = path.lastIndexOf('/');
    int dot = path.lastIndexOf('.');
    return dot > slash ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
  }

  /** Local images as {@code data:} addresses, read again only when the file changes. */
  static final class ImageCache {
    private final long limit;
    private long size;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

    private record Entry(long modified, long bytes, String data) {}

    ImageCache(long limit) {
      this.limit = limit;
    }

    /** The image at {@code file} as a {@code data:} address, or null if it isn't a readable image file. */
    synchronized @Nullable String dataAddress(URI file) {
      String type = IMAGES.get(extension(file.getPath()));
      if (type == null) {
        return null;
      }
      String key = file.getRawPath();
      try {
        Path path = Path.of(URI.create("file://" + key));
        if (!Files.isRegularFile(path)) {
          return null;
        }
        long modified = Files.getLastModifiedTime(path).toMillis();
        long bytes = Files.size(path);
        Entry known = entries.get(key);
        if (known != null && known.modified() == modified && known.bytes() == bytes) {
          return known.data();
        }
        if (bytes > MAX_IMAGE_BYTES) {
          return null;
        }
        String data = "data:" + type + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(path));
        put(key, new Entry(modified, bytes, data));
        return data;
      } catch (IOException | RuntimeException e) {
        return null;
      }
    }

    private void put(String key, Entry entry) {
      Entry old = entries.put(key, entry);
      size += entry.data().length() - (old == null ? 0 : old.data().length());
      var oldest = entries.entrySet().iterator();
      while (size > limit && oldest.hasNext()) {
        var next = oldest.next();
        if (next.getKey().equals(key)) {
          continue;
        }
        size -= next.getValue().data().length();
        oldest.remove();
      }
    }
  }

  /** Made for each rendering: the first tag of a node is its outermost. */
  private static final class Attributes implements AttributeProvider {
    private final @Nullable URI linkBase;
    private @Nullable Node lined;

    Attributes(@Nullable URI linkBase) {
      this.linkBase = linkBase;
    }

    @Override
    public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
      if (linkBase != null && node instanceof Link && "a".equals(tagName)) {
        String href = attributes.get("href");
        if (href != null) {
          attributes.put("href", resolveLink(href, linkBase));
        }
      }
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

    /**
     * {@code href}, as commonmark wrote it, already sanitized, resolved against {@code base} as a click would be (see
     * {@link LocalAddresses#resolveLink}). As written if it's only a fragment, absolute, or not a plain relative address.
     */
    static String resolveLink(String href, URI base) {
      if (href.startsWith("#")) {
        return href;
      }
      URI resolved = LocalAddresses.resolveLink(href, base);
      return resolved == null ? href : resolved.toASCIIString();
    }

    /** The marker is the item's first child, or that of its first paragraph. */
    private static boolean isTask(Node item) {
      Node first = item.getFirstChild();
      return first instanceof TaskListItemMarker
          || (first != null && first.getFirstChild() instanceof TaskListItemMarker);
    }
  }
}
