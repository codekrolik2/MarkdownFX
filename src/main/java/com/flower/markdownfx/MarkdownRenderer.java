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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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

  /** The largest image put in a page, from a local file or localhost. */
  public static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;

  /**
   * What WebKit lets the page load: images from {@code data:} only, which Java puts in, the inline styles and the
   * data font of the jar, and nothing else. No http, https or {@code file:} at all, not even localhost, and no media
   * whatever: Java reads what's allowed. No script source, no requests, no frames, objects, forms or base.
   */
  static final String CONTENT_SECURITY_POLICY =
      "default-src 'none'; img-src data:; media-src 'none'; style-src 'unsafe-inline'; font-src data:;"
          + " base-uri 'none'; form-action 'none'";

  /** What's known of a localhost image: its {@code data:} address, or why it was refused. */
  record Found(@Nullable String data, @Nullable String refusal) {}

  /** The application's say, after MarkdownFx's own rules: why a resource is refused, or null if it's allowed. */
  interface Gate {
    @Nullable String refuse(ResourceRequest request);

    Gate OPEN = request -> null;
  }

  /**
   * What rendering found of one image: refused, read from its file now, or had already. {@code phase} is null while a
   * localhost image is still to come; its download is reported as it happens.
   */
  record Seen(
      ResourceEvent.Kind kind,
      ResourceEvent.Source source,
      String written,
      @Nullable URI resolved,
      @Nullable ResourceEvent.Phase phase,
      @Nullable String reason,
      long bytes) {}

  /** Where rendering looks up localhost images; it never downloads them itself. */
  interface ImageLookup {
    /** What's known of {@code uri}, or null if nothing yet. */
    @Nullable Found find(URI uri);
  }

  /** Localhost images for this renderer's own {@link #toPage}, {@link #toHtml} and {@link #toPageAsync}. */
  private final LocalhostImages localhost = new LocalhostImages(() -> {});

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

  /**
   * A whole page, styled by {@code theme}, that stands alone: local images are in it, and localhost images this
   * renderer has downloaded already; see {@link #toPageAsync} for all of them.
   */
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
    return render(markdown, base, inline, localhost);
  }

  /**
   * As {@link #render(String, URI, boolean)}, with localhost images from {@code lookup}. Those it doesn't know yet are
   * in {@link Rendered#pending()}: inline, they show as not loaded; otherwise as {@code <img data-local="key">} with
   * no source, for the view to fill in once they're downloaded.
   */
  Rendered render(String markdown, @Nullable URI base, boolean inline, ImageLookup lookup) {
    return render(markdown, base, inline, lookup, Gate.OPEN);
  }

  /** As {@link #render(String, URI, boolean, ImageLookup)}, asking {@code gate} about each image MarkdownFx allows. */
  Rendered render(String markdown, @Nullable URI base, boolean inline, ImageLookup lookup, Gate gate) {
    Context context =
        new Context(base != null && LocalAddresses.isBase(base) ? base : null, inline, cache, lookup, gate);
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
    return new Rendered(
        html,
        Map.copyOf(context.images),
        context.diagrams,
        List.copyOf(context.pending),
        List.copyOf(context.localhost),
        List.copyOf(context.seen),
        List.copyOf(context.media));
  }

  /**
   * The HTML, the local images in it by key, whether it has diagrams, the localhost images it has but that weren't
   * known yet, all its localhost images, known or not, each in order, and what was found of each image.
   */
  record Rendered(
      String html,
      Map<String, String> images,
      boolean hasMermaid,
      List<URI> pending,
      List<URI> localhost,
      List<Seen> seen,
      List<MediaItem> media) {}

  /**
   * Audio or video the document has, that may be played: its placeholder in the page says only its place in {@link
   * Rendered#media()}, never its address.
   *
   * @param kind {@code "audio"} or {@code "video"}
   * @param title what the player shows: the description, or the file's name
   */
  record MediaItem(String kind, String written, URI resolved, ResourceEvent.Source source, String title) {}

  /**
   * A whole page, as {@link #toPage} gives it, once every localhost image in it has been downloaded or refused, so
   * they're all in it. The page is of {@code markdown} as it is now, whatever is downloaded meanwhile. Rendered in the
   * background: the future never completes on the calling thread.
   */
  public CompletableFuture<String> toPageAsync(String markdown, @Nullable URI base, Theme theme) {
    return pageAsync(markdown, base, theme, localhost);
  }

  /** {@link #toPageAsync}, with the localhost images of {@code images}. */
  CompletableFuture<String> pageAsync(String markdown, @Nullable URI base, Theme theme, LocalhostImages images) {
    return pageAsync(markdown, base, theme, images, Gate.OPEN);
  }

  /** {@link #pageAsync(String, URI, Theme, LocalhostImages)}, asking {@code gate} about each image. */
  CompletableFuture<String> pageAsync(
      String markdown, @Nullable URI base, Theme theme, LocalhostImages images, Gate gate) {
    // Every localhost image of this Markdown, then the page of the same Markdown, with exactly what was found for them.
    // Both renderings in the background, never on the caller's thread, even when everything is known already
    return CompletableFuture.supplyAsync(() -> render(markdown, base, true, uri -> null, gate).pending(), LoopbackHttp.READERS)
        .thenCompose(images::all)
        .thenApplyAsync(found -> page(theme, render(markdown, base, true, found::get, gate).html()), LoopbackHttp.READERS);
  }

  /** What one rendering needs and finds. */
  private static final class Context {
    final @Nullable URI base;
    final boolean inline;
    final ImageCache cache;
    final ImageLookup lookup;
    final Gate gate;
    final List<Seen> seen = new java.util.ArrayList<>();
    final List<MediaItem> media = new java.util.ArrayList<>();
    final Map<String, String> images = new HashMap<>();
    final java.util.LinkedHashSet<URI> pending = new java.util.LinkedHashSet<>();
    final java.util.LinkedHashSet<URI> localhost = new java.util.LinkedHashSet<>();
    boolean diagrams;

    Context(@Nullable URI base, boolean inline, ImageCache cache, ImageLookup lookup, Gate gate) {
      this.base = base;
      this.inline = inline;
      this.cache = cache;
      this.lookup = lookup;
      this.gate = gate;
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
        String why = "only local files and localhost are shown";
        refused(written, why);
        URI parsedWritten = LocalAddresses.parse(written.strip());
        String kindOf = extension(parsedWritten == null ? null : parsedWritten.getPath());
        if (VIDEO.contains(kindOf) || AUDIO.contains(kindOf)) {
          notPlayed(writer, alt.isEmpty() ? (VIDEO.contains(kindOf) ? "video" : "audio") : alt, why);
        } else {
          blocked(writer, alt, written, why);
        }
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
          // Never played by WebView, which may load no media at all: by the view's player, outside the page. The page
          // has only the item's place in the list, never its address
          String name = alt.isEmpty() ? kind : alt;
          if (target.kind() == LocalAddresses.Kind.DATA) {
            notPlayed(writer, name, kind + " in a data: address isn't played");
            return;
          }
          ResourceEvent.Source source = sourceOf(target.kind());
          String refusal =
              context.gate.refuse(new ResourceRequest(ResourceEvent.Kind.MEDIA, source, written, target.uri()));
          if (refusal != null) {
            context.seen.add(new Seen(ResourceEvent.Kind.MEDIA, source, written, target.uri(),
                ResourceEvent.Phase.REFUSED, refusal, -1));
            notPlayed(writer, name, refusal);
            return;
          }
          attributes.put("class", "markdownfx-media");
          if (context.inline) {
            // Standing alone, with no player
            writer.tag("span", html.extendAttributes(image, "span", attributes));
            writer.text(name + " (" + kind + ")");
            writer.tag("/span");
            return;
          }
          String path = target.uri().getPath();
          String file = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
          attributes.put("role", "button");
          attributes.put("tabindex", "0");
          attributes.put("data-media", String.valueOf(context.media.size()));
          attributes.put("title", "Play " + kind);
          context.media.add(new MediaItem(kind, written, target.uri(), source,
              alt.isEmpty() ? (file.isEmpty() ? kind : file) : alt));
          writer.tag("span", html.extendAttributes(image, "span", attributes));
          writer.text("▶ " + name);
          writer.tag("/span");
        }
        case "unplayable" -> {
          attributes.put("href", address);
          writer.tag("a", html.extendAttributes(image, "a", attributes));
          writer.text(alt.isEmpty() ? address : alt);
          writer.text(" (can't be played here)");
          writer.tag("/a");
        }
        default -> {
          ResourceEvent.Source source = sourceOf(target.kind());
          URI resolved = target.uri();
          if (target.kind() == LocalAddresses.Kind.DATA) {
            URI parsed = LocalAddresses.parse(written.strip());
            resolved = parsed == null ? resolved : parsed;
          }
          // The application's say, after MarkdownFx's own rules
          String refusal = context.gate.refuse(new ResourceRequest(ResourceEvent.Kind.IMAGE, source, written, resolved));
          if (refusal != null) {
            context.seen.add(new Seen(ResourceEvent.Kind.IMAGE, source, written, resolved,
                ResourceEvent.Phase.REFUSED, refusal, -1));
            blocked(writer, alt, written, refusal);
            return;
          }
          String data;
          String key;
          if (target.kind() == LocalAddresses.Kind.FILE) {
            ImageCache.Read read = context.cache.read(target.uri());
            key = target.uri().getRawPath();
            if (read == null) {
              String why = "not an image file, or larger than " + MAX_IMAGE_BYTES / 1024 / 1024 + " MB";
              context.seen.add(new Seen(ResourceEvent.Kind.IMAGE, source, written, target.uri(),
                  ResourceEvent.Phase.FAILED, why, -1));
              blocked(writer, alt, written, why);
              return;
            }
            data = read.data();
            context.seen.add(new Seen(ResourceEvent.Kind.IMAGE, source, written, target.uri(),
                read.hit() ? ResourceEvent.Phase.CACHE_HIT : ResourceEvent.Phase.COMPLETED, null, read.bytes()));
          } else if (target.kind() == LocalAddresses.Kind.LOCALHOST) {
            // Read by Java, never by WebView: what's known already, or wait for it
            key = target.uri().toASCIIString();
            context.localhost.add(target.uri());
            Found found = context.lookup.find(target.uri());
            data = found == null ? null : found.data();
            context.seen.add(new Seen(ResourceEvent.Kind.IMAGE, source, written, target.uri(),
                data != null ? ResourceEvent.Phase.CACHE_HIT : null, null, -1));
            if (found != null && data == null) {
              blocked(writer, alt, written, String.valueOf(found.refusal()));
              return;
            }
            if (data == null) {
              context.pending.add(target.uri());
              if (context.inline) {
                blocked(writer, alt, written, "not downloaded yet");
                return;
              }
            }
          } else {
            data = address;
            key = "";
          }
          if (context.inline || target.kind() == LocalAddresses.Kind.DATA) {
            attributes.put("src", Objects.requireNonNull(data));
          } else {
            if (data != null) {
              context.images.put(key, data);
            } else {
              attributes.put("class", "markdownfx-pending");
            }
            attributes.put("data-local", key);
          }
          attributes.put("alt", alt);
          writer.tag("img", html.extendAttributes(image, "img", attributes), true);
        }
      }
    }

    /** An address MarkdownFx's own rules refuse: where it would have been, as far as can be told. */
    private void refused(String written, String why) {
      URI parsed = LocalAddresses.parse(written.strip());
      URI resolved = parsed;
      if (parsed != null && !parsed.isAbsolute() && context.base != null && parsed.getRawAuthority() == null) {
        resolved = context.base.resolve(parsed);
      }
      ResourceEvent.Source source = ResourceEvent.Source.OTHER;
      if (resolved != null && resolved.getScheme() != null) {
        String scheme = LocalAddresses.lower(resolved.getScheme());
        if (scheme.equals("file")) {
          source = ResourceEvent.Source.FILE;
        } else if (scheme.equals("data")) {
          source = ResourceEvent.Source.DATA;
        } else if ((scheme.equals("http") || scheme.equals("https")) && LocalAddresses.isLoopbackHost(resolved.getHost())) {
          source = ResourceEvent.Source.LOCALHOST;
        }
      }
      context.seen.add(new Seen(ResourceEvent.Kind.IMAGE, source, written, resolved, ResourceEvent.Phase.REFUSED, why, -1));
    }

    private static ResourceEvent.Source sourceOf(LocalAddresses.Kind kind) {
      return switch (kind) {
        case FILE -> ResourceEvent.Source.FILE;
        case LOCALHOST -> ResourceEvent.Source.LOCALHOST;
        case DATA -> ResourceEvent.Source.DATA;
      };
    }

    /** Audio or video not played, saying why, without its address: the page is given no media address at all. */
    private void notPlayed(HtmlWriter writer, String name, String why) {
      Map<String, String> attributes = new LinkedHashMap<>();
      attributes.put("class", "markdownfx-blocked");
      attributes.put("title", "Not played: " + why);
      writer.tag("span", attributes);
      writer.text(name + " (not played)");
      writer.tag("/span");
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

    /** An image read: its {@code data:} address, whether it was cached already, and its size. */
    record Read(String data, boolean hit, long bytes) {}

    /** The image at {@code file} as a {@code data:} address, or null if it isn't a readable image file. */
    @Nullable String dataAddress(URI file) {
      Read read = read(file);
      return read == null ? null : read.data();
    }

    /** The image at {@code file}, or null if it isn't a readable image file. */
    synchronized @Nullable Read read(URI file) {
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
          return new Read(known.data(), true, bytes);
        }
        if (bytes > MAX_IMAGE_BYTES) {
          return null;
        }
        String data = "data:" + type + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(path));
        put(key, new Entry(modified, bytes, data));
        return new Read(data, false, bytes);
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
