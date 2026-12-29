# Local only: how MarkdownFx stays safe

MarkdownFx shows Markdown that can come from anywhere: a file someone sent you, a page on a local server. This file is the exact technique that keeps that safe.

WebView itself is a full browser engine. It will fetch whatever a page asks for, over `http`, `https`, `file:`, and through Java's URL handling even `ftp:` and `jar:`. Nothing in JavaFX makes it local only, so MarkdownFx does, in five layers, any one of which stops what the others miss.

What follows is the design. [What's verified](#whats-verified-and-whats-assumed), at the end, says which parts are checked by tests or by hand, and which rest on assumptions about WebKit, Java or Mermaid.

## The rule

1. **Nothing from the network.** The component never downloads anything from another machine.
2. **Local files and localhost only.** It reads `file:` addresses, and `http` or `https` on loopback addresses.
3. **From those, only Markdown, images and media.** Never JavaScript, CSS, fonts, HTML, frames, objects or anything else that's interpreted or run.
4. **The only scripts are in the jar.** They're pinned, checked, and given to WebKit by MarkdownFx itself. The page loads none.

What it guards against: Markdown written to make the view fetch something from the network, run script, navigate away, or reach into Java.

## Two sneaky paths, and how they're cut

**Remote images.** Markdown like `![x](https://some-server/pixel.png)` would make WebView fetch from that server, and tell it you opened the file. Such images aren't written into the page (layer 1), and the page's policy refuses any host but localhost (layer 2).

**`file:` addresses with a host.** WebView loads `file:` through Java, and Java fetches a `file:` address that names a host, such as `file://some-server/pic.png`, **by FTP from that host**. A page policy can't help here: it can allow `file:` only as a whole. A `<base>` of `file:///home/you/docs/` would make the relative `//some-server/pic.png` into exactly such an address, and so would a diagram that named one. So:

- **No `file:` for images at all.** The page's policy doesn't allow `file:` in `img-src`. Local images are read by Java and put into the page as `data:` addresses (layer 1).
- **No `<base>`.** Java resolves every relative address itself, against a base it has checked. A stray `//host/…` in the page has nothing to resolve against.
- **`file:` only for audio and video,** which need a real file. Only MarkdownFx writes those addresses, and only after checking they have no host.

## Layer 1: the Markdown becomes inert HTML

[MarkdownRenderer](src/main/java/com/flower/markdownfx/MarkdownRenderer.java) and [LocalAddresses](src/main/java/com/flower/markdownfx/LocalAddresses.java), with [commonmark-java](https://github.com/commonmark/commonmark-java) 0.33.0 (BSD-2-Clause).

- **HTML in the Markdown is shown as text:** `escapeHtml(true)`, so `<script>`, `<iframe>` and `<img onerror=…>` come out as `&lt;script&gt;`.
- **Links keep only safe targets:** `sanitizeUrls(true)` keeps http, https, mailto and relative targets, and empties `javascript:` and the like. Links also get `rel="nofollow"`. A link is never followed by the view (layer 4).
- **The parser never touches the network:** commonmark, its seven extensions and `org.nibor.autolink` use no `java.net` class and emit no `<script>`.
- **Images.** Every image address is resolved by Java against the base, then:
  - **A local file:** read by Java and put in as `data:`. Only image files are read (png, jpg, gif, svg, webp, bmp, ico), up to 16 MB, cached until the file changes. The view sends each image to the page once.
  - **`http` or `https` on `localhost` or `127.0.0.1`:** written as an absolute address, which WebKit fetches.
  - **`data:image/…`:** kept.
  - **Anything else:** shown as its alt text, marked as not loaded, with no `<img>`.
- **Addresses refused for images and media:**
  - any other host, including `localhost.example.com`, `127.0.0.1.nip.io`, `0.0.0.0` and `localhost.`
  - user info, as in `http://localhost@example.com/`
  - any backslash, and anything starting with `//`
  - `file:` with a host, or a path starting with `//` (a network share)
  - `ftp:`, `jar:`, `javascript:`, and `data:` that isn't an image, audio or video
  - `[::1]`, as a policy can't name it (use `localhost`)
- **Media.** An image-style link to `.mp4` or `.m4v` becomes `<video controls>`, and one to `.mp3`, `.m4a`, `.wav` or `.aiff` becomes `<audio controls>`, by the same rule. Local media is written as `file:///…`, checked to have no host. Formats JavaFX can't play, such as WebM, Ogg, MKV and FLAC, become links.
- **Mermaid fences.** With Mermaid on, a ```` ```mermaid ```` fence becomes `<div class="markdownfx-diagram">` with its source as escaped text. Until it's drawn, it's only text. It's never `class="mermaid"`: Mermaid draws into those by itself (see layer 3).

## Layer 2: the page's content security policy

Every page carries this `Content-Security-Policy`, and WebKit enforces it, whatever HTML might get past layer 1:

```
default-src 'none';
img-src data: http://localhost:* https://localhost:* http://127.0.0.1:* https://127.0.0.1:*;
media-src file: data: http://localhost:* https://localhost:* http://127.0.0.1:* https://127.0.0.1:*;
style-src 'unsafe-inline';
font-src data:;
base-uri 'none';
form-action 'none'
```

What it allows and blocks:
- **`default-src 'none'`** blocks everything not listed.
  - With no `script-src`, the page can run no script at all, inline or loaded.
  - With no `connect-src`, no script can make a request. That includes Mermaid and a localhost server's redirects.
  - With no `frame-src` or `object-src`, there are no frames or plugins.
- **Images** come from `data:` and localhost only, never `file:` and never another host. A localhost image that redirects elsewhere is refused at the redirect.
- **Media** come from local files, `data:` and localhost only.
- **Styles** are the inline ones MarkdownFx writes from the jar. No style sheet is loaded from anywhere.
- **Fonts** are only the icon font embedded in the style sheet as `data:`.
- **`base-uri 'none'` and `form-action 'none'`:** no `<base>`, and no form can send anything.

Scripts that MarkdownFx gives WebKit through `WebEngine.executeScript` aren't subject to the policy. That's the only way script gets in (layer 3).

## Layer 3: only the jar's scripts run

| Script | What it does |
|---|---|
| [processLinks.js](src/main/resources/com/flower/markdownfx/processLinks.js) | Cancels every click on a link. Anchors scroll, and the rest go to Java as text (layer 4). Also cancels form submits and drops |
| [markdownfx.js](src/main/resources/com/flower/markdownfx/markdownfx.js) | Replaces the body when the Markdown changes, places local images, which must be `data:image/…`, and draws diagrams |
| [scrollToLine.js](src/main/resources/com/flower/markdownfx/scrollToLine.js) | Scrolls to the block of a source line |
| [mermaid/mermaid.min.js](src/main/resources/com/flower/markdownfx/mermaid/) | Mermaid 13.0.0, unchanged. Checked by npm's SHA-512, its SHA-256 recorded in [VERSION](src/main/resources/com/flower/markdownfx/mermaid/VERSION). Self-contained: no `import()`, no chunk files, no `eval`. Loaded only once a page has a diagram, and only while `mermaidEnabled` |

The rules for any script added later:
- Pinned, in resources, with its licence, version and checksum.
- Self-contained.
- Read before it's added.
- Never a `<script src>`, a CDN, or anything fetched at run time.

**Mermaid** is configured and checked so that a diagram can't reach outside the page:
- **Only the view draws.** Left to itself, Mermaid draws every `class="mermaid"` element as soon as its script runs, with its own defaults and past the checks below. A test confirmed Mermaid 13 does so. So MarkdownFx's diagrams have a class Mermaid doesn't look for, and its configuration, with `startOnLoad: false`, is applied in the same script call that loads Mermaid, before anything else can run.
- **Configuration:** `securityLevel: 'strict'` (labels cleaned with DOMPurify, click handlers off), `htmlLabels: false` (labels as SVG text, not HTML), and Mermaid's errors not drawn into the page.
- **Settings diagrams may not change:** the theme, its CSS and variables, fonts, labels, icons and the security settings are on Mermaid's `secure` list.
- **Checked before it's shown.** Every drawing is read back and cleaned before it goes into the page or the cache:
  - A drawing is refused if its styles refer outside the page (`url(…)` that isn't `#` or `data:`, or `@import`), or if it holds a `script`, `iframe` or `foreignObject`.
  - Every `on…` attribute is removed.
  - Every `href` or `src` that isn't `#…` is removed.
- **On a refusal**, the diagram's source shows with the reason.
- **Without a base and without `file:` for images,** an address Mermaid wrote while drawing has nothing to resolve against and nowhere the policy allows.

## Layer 4: the view can't be steered

- **Links never navigate the view.** `processLinks.js` cancels every click on a link. Anchors in the page scroll. The rest go to `onLinkClicked` as absolute URIs, resolved by Java against the checked base. Whether to open one is the application's choice.
- **No Java object in the page.** Link clicks reach Java as plain text: the page calls `alert('markdownfx:open:' + href)`, and `WebEngine.setOnAlert` takes only messages with that prefix. A Java object set on `window` would have let any script call its public methods, `getClass()` included, which leads into Java. Even script that got in could now only ask to open a link.
- **No popups.** `setCreatePopupHandler(features -> null)` refuses `window.open` and `target="_blank"`.
- **No dialogs:** confirm answers no, and prompt answers nothing.
- **No context menu:** `setContextMenuEnabled(false)`, so there's no "Reload" or "Open in new window".
- **The page stays the page.** The page is loaded once with `loadContent` and its location is remembered. If the location ever changes, the page is loaded again from the current Markdown.
- **Changes don't move the reader.** Each change keeps the scroll, again once cached diagrams, new diagrams and images have changed the page's height, until the reader scrolls (wheel, keys, mouse, touch, or the scrollbar) or the view scrolls to the caret.
- **No forms or drops.** Submits and dropped links or files are cancelled.
- **Nothing kept.** No storage or cookies are used, and no request carries any, other than to localhost.

## Layer 5: loading Markdown

[LocalSource](src/main/java/com/flower/markdownfx/LocalSource.java), and `MarkdownView.load(URI)`, which reads in the background and then sets `markdown` and `baseUri`.

- **When `load` is done:** its future completes on the JavaFX thread once the view has the document. If the document is refused or fails, the reason shows in the view and the future fails with it.
- **Later loads win:** a later `load` supersedes an earlier one. The earlier future completes with a `CancellationException`, and its result is ignored whenever it arrives. Cancelling the future does the same.

- **Schemes:** `file:`, or `http`/`https` only.
- **Hosts:** for http and https, the host must be `localhost`, `127.x.x.x` or `[::1]`.
  - It must also resolve only to loopback addresses before anything connects.
  - Refused before any connection: `localhost.example.com`, `127.0.0.1.nip.io`, `http://me@localhost/`, and other machines on your network.
- **Files:** `file:` must have no host and not be a network share's path.
- **No redirects:** one could point off the machine.
- **No proxy:** a configured proxy could forward the request elsewhere.
- **Content types:** only `text/markdown`, `text/x-markdown` and `text/plain`. HTML and anything else is refused.
- **Size:** at most 5 MB.
- **Encoding:** the response's charset, or UTF-8.
- **Failures:** anything refused or failed is shown in the view with the reason, or by `LocalSource.read` as an `IllegalArgumentException` saying why.
- **Base:** `setBaseUri` takes the same schemes and hosts, and refuses others. A bound base that isn't allowed is ignored.

## What stays outside

- **`onLinkClicked`:** what the application does with a clicked link. The demo opens it in your browser: the user's choice, made by clicking.
- **Local files your account can read can be shown.** An image or video by path shows on screen, but nothing can send it anywhere, as there's no network.
- **WebKit and JavaFX Media themselves:** bugs in them are outside MarkdownFx. Keeping JavaFX up to date matters.
- **`getHtml()` and `MarkdownRenderer.toPage`:** a page to save, standing alone, with local images in it, diagrams as their source, and the same policy. Its relative links are resolved against the base, after sanitizing, keeping their query and fragment; links to an anchor in the page stay as they are.

## What's verified, and what's assumed

**Verified by unit tests** (no network, no display; a JDK HTTP server on `127.0.0.1` where one is needed):

| Test | What it checks |
|---|---|
| [MarkdownRendererTest](src/test/java/com/flower/markdownfx/MarkdownRendererTest.java) | Escaping, `javascript:` links dropped, the exact policy (no script, request, frame or remote source, no whole scheme, no `file:` for images), no `<base>`, relative links resolved in standalone HTML only and after sanitizing, 19 sneaky image addresses against three bases, local images as `data:`, localhost images, players and unplayable formats, diagram blocks never `class="mermaid"` |
| [LocalAddressesTest](src/test/java/com/flower/markdownfx/LocalAddressesTest.java) | What the page may load and what may be read, with the tricks above |
| [LocalSourceTest](src/test/java/com/flower/markdownfx/LocalSourceTest.java) | Markdown and charsets from localhost; HTML, untyped and over 5 MB refused; redirects not followed; other machines refused before connecting; local files |
| [PageTextTest](src/test/java/com/flower/markdownfx/PageTextTest.java) | Only `markdownfx:open:` messages open links, relative links resolved only against a local base, strings that can't end a script early |

**Verified by JavaFX integration tests**, in a real WebView ([MarkdownViewIT](src/test/java/com/flower/markdownfx/MarkdownViewIT.java)):
- **Where they run:** on a display, with every wait a condition with a timeout. The build makes them fail rather than skip when there's a display, and fails if any is skipped.
- **Each test fails with its bug put back.** For the regression tests this was checked by restoring each bug once.

| Test | What it checks in the running view |
|---|---|
| `aLoadIsDoneOnlyOnceTheViewShowsIt`, `aFailedLoadShowsWhyAndFails` | `load` completes after the view has the document, and fails with the reason |
| `aLaterLoadWinsOverAnEarlierSlowerOne` | A slow localhost load is cancelled by a later one, and its late answer is ignored |
| `anImageReplacedByOneOfTheSameSizeShowsTheNewOne` | A changed local image is sent again, whatever its size |
| `imagesOfADocumentNoLongerShownAreDropped` | The page and Java keep only the current document's images |
| `anEditKeepsTheScrollWithDiagramsAboveIt` | An edit at the bottom of a page with diagrams keeps the scroll, and it stays |
| `theCaretMovingWinsOverAScrollStillBeingKept`, `theReaderScrollingWinsOverAScrollStillBeingKept` | A late restore never undoes the caret or the reader |
| `switchingThemesQuicklyStillDrawsTheDiagrams` | Light, dark, light within the pause still ends drawn |
| `onlyTheViewDrawsDiagrams` | Mermaid never draws a `class="mermaid"` element by itself, and every diagram shown was drawn and cleaned by the view |
| `linksReachTheApplicationAsText` | Clicks reach `onLinkClicked` through `alert()`, relative ones resolved, anchors not, and there's no Java object in the page |
| `popupsAreRefusedAndThePageStaysThePage` | `window.open` gives nothing, and a page that's moved is loaded again |
| `nothingIsRequestedFromWhereThePageMayNotLoad` | Images from `127.0.0.1` load, while ones from `127.0.0.2`, a loopback address the page may not use, make no request, whether written as Markdown, as HTML, or put in by script past the renderer |
| `aLocalImagePutInByScriptIsRefusedByThePolicy` | A real 1×1 PNG loads as `data:` in the view, and from its `file:` address in a plain WebView page without the policy, but not from its `file:` address in the view: the policy is what refuses it |

**Verified by hand** in the demo, by the reviewer:
- links, anchors and footnotes
- the external link callback
- caret scrolling
- the remote image placeholder
- local images
- Open URL on localhost, and a remote address refused
- flowchart and sequence diagrams in both themes
- diagrams off, and syntax errors

**Not verified independently yet:**
- media playback through JavaFX Media
- the native file chooser
- visual flicker
- diagram types other than flowchart and sequence, and whether any of them draw HTML labels despite `htmlLabels: false` (they'd be refused, not shown)

**Design assumptions**, which the layers rely on but no test here can prove:
- **WebKit enforces the content security policy** for every image, media, style, font, frame and request, including redirects. The tests show it does for images from a refused host and, against a page without the policy, from `file:`.
- **Scripts run only through `executeScript`.** With no `script-src`, WebKit runs no script from the page itself.
- **Java fetches `file:` with a host by FTP.** This is a property of Java's URL handling. The layers are built so that such an address never reaches WebView, rather than relying on how Java behaves.
- **commonmark escapes all HTML** with `escapeHtml(true)`, and its URL sanitizer works as documented.
- **Mermaid's strict mode and `secure` settings** do what Mermaid documents. The view's own cleaning of each drawing is the check that doesn't depend on Mermaid.
- **JavaFX's `alert`, popup and location hooks** behave as documented: tested for clicks, `window.open` and navigating away.
