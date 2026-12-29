# Local only: how MarkdownFx stays safe

MarkdownFx limits what Java reads and what WebView can load when previewing Markdown. The five layers below describe how those checks work together.

The preview uses WebView for rendering. Its content security policy permits embedded images and fonts, inline styles and no media. Java supplies the HTML and runs the bundled scripts. The JavaFX player runs outside WebView.

```
Markdown and images  →  Java validation and loading  →  WebView
Local media files    →  Java validation              →  JavaFX MediaPlayer
Localhost media      →  Java streaming relay         →  JavaFX MediaPlayer
```

These are restrictions inside the application, not network isolation by the operating system. See [What stays outside](#what-stays-outside).

What follows is the design. [What's verified](#whats-verified-and-whats-assumed), at the end, says which parts are checked by tests or by hand, and which rest on assumptions about WebKit, Java or Mermaid.

## The rule

1. **WebView has no network or filesystem access for loading page resources.** It receives generated HTML, embedded images and fonts, inline styles and bundled scripts. Its content security policy prohibits HTTP, HTTPS, file and media sources.
2. **Java controls resource loading.** MarkdownFX reads documents and images from permitted local files and loopback HTTP or HTTPS addresses. Redirects and proxies are disabled. A local server may itself retrieve content from elsewhere.
3. **Media plays outside WebView.** JavaFX MediaPlayer opens permitted local files directly and streams localhost media through MarkdownFX's private loopback relay.
4. **Documents cannot supply executable scripts.** Raw HTML is escaped. The preview runs only JavaScript bundled with MarkdownFX, including the pinned Mermaid distribution.
5. **Links require explicit action.** In-page links navigate within the document. Other supported links are passed to the host application, which decides whether to open them.

## How the preview handles images and media

Java resolves relative paths against the document's validated base URI. For example, `![Logo](images/logo.png)` in `notes.md` refers to the `images` folder next to that document, whether the document is on disk or on a permitted localhost server. The page has no `<base>` element.

- **Images.** Java reads permitted files and localhost images and embeds the bytes as `data:` URLs. WebView's policy allows only `data:` image sources. A remote image such as `![Logo](https://example.com/logo.png)` appears as “Logo (not loaded)” without a request to that server.
- **Audio and video.** The page's policy sets `media-src 'none'`, which blocks playback in WebView even for local files, localhost and embedded data. Java handles playback outside the page.
- **Links.** An address can appear in a link without being fetched. The preview handles in-page jumps itself and passes other supported links to the host application when clicked. The application decides whether to open them.

## Layer 1: the Markdown becomes inert HTML

[MarkdownRenderer](src/main/java/com/flower/markdownfx/MarkdownRenderer.java) and [LocalAddresses](src/main/java/com/flower/markdownfx/LocalAddresses.java), with [commonmark-java](https://github.com/commonmark/commonmark-java) 0.33.0 (BSD-2-Clause).

- **HTML in the Markdown is shown as text:** `escapeHtml(true)`, so `<script>`, `<iframe>` and `<img onerror=…>` come out as `&lt;script&gt;`.
- **Links keep only safe targets:** `sanitizeUrls(true)` keeps http, https, mailto and relative targets, and empties `javascript:` and the like. Links also get `rel="nofollow"`. A link is never followed by the view (layer 4).
- **The parser never touches the network:** commonmark, its seven extensions and `org.nibor.autolink` use no `java.net` class and emit no `<script>`.
- **Images.** Every image address is resolved by Java against the base, then:
  - **A local file:** read by Java and put in as `data:`. Only image files are read (png, jpg, gif, svg, webp, bmp, ico), up to 16 MB. Kept in a cache of up to 64 MB, and read again when the file's modification time or size changes; a change that keeps both the same goes unnoticed while the image is cached. The view sends each image to the page once.
  - **`http` or `https` on `localhost` or `127.0.0.1`:** read by Java (layer 5) and put in as `data:` once it has arrived. Until then the page has an empty `<img data-local>`; one that's refused shows as not loaded, with the reason. The image's `src` is never an HTTP or HTTPS URL.
  - **`data:image/…`:** kept.
  - **Anything else:** shown as its alt text, marked as not loaded, with no `<img>`.
- **Addresses refused for images and media:**
  - any other host, including `localhost.example.com`, `127.0.0.1.nip.io`, `0.0.0.0` and `localhost.`
  - user info, as in `http://localhost@example.com/`
  - any backslash, and anything starting with `//`
  - `file:` with a host other than `localhost`, or a path starting with `//` (a network share)
  - `ftp:`, `jar:`, `javascript:`, and `data:` that isn't an image, audio or video
  - `[::1]` and `127.x.x.x` other than `127.0.0.1`, for images and media (use `localhost`)
- **Media.** Java resolves paths such as `![Recording](audio/meeting.mp3)` using the same base as images. The preview represents permitted audio and video with a placeholder. A play button identifies the item by its index in Java's list. The page contains no `<audio>` or `<video>` player. Standalone exports show the label without playback controls.
- **Mermaid fences.** With Mermaid on, a ```` ```mermaid ```` fence becomes `<div class="markdownfx-diagram">` with its source as escaped text. Until it's drawn, it's only text. It's never `class="mermaid"`: Mermaid draws into those by itself (see layer 3).

## Layer 2: the page's content security policy

Every page carries this `Content-Security-Policy`, and WebKit enforces it, whatever HTML might get past layer 1:

```
default-src 'none';
img-src data:;
media-src 'none';
style-src 'unsafe-inline';
font-src data:;
base-uri 'none';
form-action 'none'
```

What it allows and blocks:
- **`default-src 'none'`** blocks everything not listed.
  - With no `script-src`, the page can run no script at all, inline or loaded.
  - With no `connect-src`, no script can make a request. That includes Mermaid.
  - With no `frame-src` or `object-src`, there are no frames or plugins.
- **Images** come from `data:` only: never `file:`, and never `http` or `https`, localhost included. Java puts every image in.
- **No media at all,** from anywhere, local files and `data:` included.
- **Resource loading.** The policy permits no `http:`, `https:` or `file:` sources for page resources. Link handling is described in layer 4.
- **Styles** are the inline ones MarkdownFx writes from the jar. No style sheet is loaded from anywhere.
- **Fonts** are only the icon font embedded in the style sheet as `data:`.
- **`base-uri 'none'` and `form-action 'none'`:** no `<base>`, and no form can send anything.

Scripts that MarkdownFx gives WebKit through `WebEngine.executeScript` aren't subject to the policy. That's the only way script gets in (layer 3).

## Layer 3: only the jar's scripts run

| Script | What it does |
|---|---|
| [processLinks.js](src/main/resources/com/flower/markdownfx/processLinks.js) | Cancels every click on a link. Anchors scroll, and the rest go to Java as text (layer 4). Also cancels form submits and drops |
| [markdownfx.js](src/main/resources/com/flower/markdownfx/markdownfx.js) | Replaces the body when the Markdown changes, places images, which must be `data:image/…`, as they arrive, and draws diagrams |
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
- **Diagrams and embedded images.** Bundled Mermaid draws shapes, lines and text as inline SVG. WebView does not download an image of the diagram. Image references inside Mermaid source do not go through Java's Markdown image loader. While Mermaid draws, `img-src data:` blocks image loads from files and HTTP servers, including localhost. Before display, the SVG cleaner removes `href` and `src` values other than fragment references such as `#arrow`, including `data:` URLs. To show a local image alongside a diagram, use Markdown image syntax outside the fence.

## Layer 4: the view can't be steered

- **Links never navigate the view.** `processLinks.js` cancels every click on a link. Anchors in the page scroll. The rest go to `onLinkClicked` as absolute URIs, resolved by Java against the checked base. Whether to open one is the application's choice.
- **Page messages.** The preview uses `alert()` to send text to Java without exposing a Java object to the page. A link message carries an address after `markdownfx:open:`. A play message carries an item index after `markdownfx:play:`. Java looks up that item in the current document.
- **No popups.** `setCreatePopupHandler(features -> null)` refuses `window.open` and `target="_blank"`.
- **No dialogs:** confirm answers no, and prompt answers nothing.
- **No context menu:** `setContextMenuEnabled(false)`, so there's no "Reload" or "Open in new window".
- **The page stays the page.** The page is loaded once with `loadContent` and its location is remembered. If the location ever changes, the page is loaded again from the current Markdown.
- **Changes don't move the reader.** Each change keeps the scroll, again once cached diagrams, new diagrams and images have changed the page's height, until the reader scrolls (wheel, keys, mouse, touch, or the scrollbar) or the view scrolls to the caret.
- **No forms or drops.** Submits and dropped links or files are cancelled.
- **Media released.** Before the body is replaced, any `<audio>` or `<video>` that got into the page is paused, emptied and reloaded. Removing one, or replacing the body, wouldn't release what it holds: a test of JavaFX's media engine showed the transfer still running 15 s later. The page is given none and its policy loads none, so this is a second line.
- **`dispose()`** lets go of everything, for good:
  - loads and localhost image downloads are stopped, their transfers included
  - exports still waiting are cancelled
  - playback stops, and the player, its relay address and its temporary file are let go of
  - the page releases its media and is emptied with `load(null)`
  - nothing is shown, loaded or reloaded afterwards, whatever is set, and late callbacks change nothing
  - closing the window or removing the view from the scene does none of this, as the media test showed, so call `dispose()` when the view goes; the demo does on closing
- **Storage.** The preview does not use cookies or browser storage to load document resources. Java caches images separately, and JavaFX Media may buffer streams in temporary files.

## Layer 5: Java reads everything

For Markdown and images, [LoopbackHttp](src/main/java/com/flower/markdownfx/LoopbackHttp.java) applies these rules to HTTP and HTTPS requests:
- **Loopback only:** the host must resolve only to loopback addresses, checked before anything connects.
- **No redirects:** one could point off the machine. A redirect is refused, never followed.
- **No proxy:** a configured proxy could forward the request elsewhere.
- **Status 200 only,** and only the content types the caller takes.
- **A deadline for the whole response,** body included: a server that trickles bytes is cut off when it passes, and the transfer stops.
- **A size limit for what's read,** whatever `Content-Length` says, or if it says nothing: at most one byte more than the limit is read.

**Media playback.** JavaFX MediaPlayer opens validated local files directly. For localhost playback, [MediaRelay](src/main/java/com/flower/markdownfx/MediaRelay.java) streams the selected resource through a private loopback endpoint. The relay can accept partial responses (HTTP 206) for seeking. WebView needs no permission to reach the relay. The details are in [Playing audio and video](#playing-audio-and-video).

**Localhost images** ([LocalhostImages](src/main/java/com/flower/markdownfx/LocalhostImages.java), one per view):
- **Content types:** only the image types shown (png, jpeg, gif, svg, webp, bmp, ico), up to 16 MB, within 30 s. Put in as `data:`.
- **Never on the JavaFX thread:** rendering only looks up what's known. Images arrive afterwards and are put into the page without replacing the body, keeping the scroll.
- **At most four transfers at once:** the rest wait in document order and start as others finish. A document with hundreds of images loads them all. A cancelled download keeps its place until its transfer has actually ended, so cancels and refreshes can't push past four.
- **One download per address:** however often the document has it, and however often it's rendered. Editing doesn't download again.
- **Kept per view:** up to 64 MB, least recently used first, except the current document's own images, shown or still to come, up to 256 MB. Refusals are kept for 30 s: at most 256 besides the current document's own, which are never dropped early, so a document with more broken images than that doesn't ask for them again and again.
- **Only the current document:** an image that arrives after the document changed is kept, but doesn't change the page.
- **`refreshImages()`** forgets that view's images, refusals and document list, and reads the current document's images again; `load(URI)` does too, for the new document only. Downloads from before a refresh are stopped, the transfer itself included, and what they bring back is thrown away. Other views keep theirs.

**Markdown** ([LocalSource](src/main/java/com/flower/markdownfx/LocalSource.java), and `MarkdownView.load(URI)`, which reads in the background and then sets `markdown` and `baseUri`):

- **When `load` is done:** its future completes on the JavaFX thread once the view has the document. If the document is refused or fails, the reason shows in the view and the future fails with it.
- **Later loads win:** a later `load` supersedes an earlier one. The earlier future completes with a `CancellationException`, and its result is ignored whenever it arrives. Cancelling the future does the same.
- **Cancellation.** Cancelling a read stops an active body transfer. A request already waiting for headers can remain connected until the response arrives or the request times out. Java closes an unwanted response when it arrives.
- **Document and base together:** `load` changes `markdown` and `baseUri` as one, so the old document is never rendered against the new base, which could ask the new place for the old document's images. Applications that set both themselves do it inside `batch(...)`, as the demo does when it opens a file.
- **`read(URI)`** reads as `load` does, through the policy and told to the observer, without showing anything: for applications whose `markdown` is bound, like the demo's editor. `dispose()` cancels it, and the transfer with it.

- **Schemes:** `file:`, or `http`/`https` only.
- **Hosts:** for http and https, the host must be `localhost`, `127.x.x.x` or `[::1]`.
  - It must also resolve only to loopback addresses before anything connects.
  - Refused before any connection: `localhost.example.com`, `127.0.0.1.nip.io`, `http://me@localhost/`, and other machines on your network.
- **Files.** Java accepts a file URI with no host or with `localhost` as its host. It rejects paths starting with `//` and paths containing a backslash.
- **Content types:** only `text/markdown`, `text/x-markdown` and `text/plain`. HTML and anything else is refused.
- **Size:** at most 5 MB, within 30 s.
- **Encoding:** the response's charset, or UTF-8.
- **Failures:** anything refused or failed is shown in the view with the reason, or by `LocalSource.read` as an `IllegalArgumentException` saying why.
- **Base:** `setBaseUri` takes the same schemes and hosts, and refuses others. A bound base that isn't allowed is ignored.

## Playing audio and video

**Architecture.** Playback never happens in WebView. Its policy keeps `media-src 'none'`, and the page holds no media address, relay address or token: a play button says only its index in the list Java made while rendering (`data-media="0"`), and asks Java to play it with `markdownfx:play:0`. A play button inside a link plays; the link isn't followed. Java looks the item up in the current document, asks the policy again, and plays it in a JavaFX `MediaPlayer` in a pane under the preview.

```
Play button in the page  →  markdownfx:play:<index>  →  Java: the item, the policy
Local file               →  JavaFX MediaPlayer (file:)
Localhost media          →  MediaRelay on 127.0.0.1  →  JavaFX MediaPlayer
```

**The player pane** ([MediaPane](src/main/java/com/flower/markdownfx/MediaPane.java)):
- **Controls:** play/pause, seek, elapsed and total time, mute, volume, title, full screen (video), collapse and close. One row for audio; for video, the picture above it, resized by dragging the bar on top, never more than three quarters of the view.
- **Keyboard:** the play buttons in the page take Enter and Space; so do the player's buttons. Esc leaves full screen; Space pauses there.
- **Narrow windows:** volume, title, mute and time drop out as the pane narrows; play, seek and close stay.
- **Themes:** light, and dark with the view's dark theme.
- **Full screen** is a window of its own. The picture moves there and back; the player, its position, volume, mute and state stay as they were.
- **One player per view.** Playing another item ends the current playback. Nothing plays until asked.

**Sources:**
- **Local files** are opened by `MediaPlayer` directly, after the same path rules as images and the policy. No temporary copy was made in the tests, and nothing goes through the relay.
- **Localhost media** goes through [MediaRelay](src/main/java/com/flower/markdownfx/MediaRelay.java), never straight to the player:
  - it listens on `127.0.0.1`, on a port the system picks, from the first localhost playback until the last has ended
  - each playback has an address with an unguessable 128-bit token, revoked when the playback ends; other tokens, other paths and any `Host` other than `127.0.0.1:<port>` are refused
  - upstream, the same rules as for images: the host must resolve only to loopback addresses, no redirects, no proxy, status 200 or 206
  - content types: `audio/wav` (and its variants), `audio/mpeg`, `audio/mp4`, `audio/aac`, `audio/aiff`, `video/mp4` and `video/x-m4v`. Never `application/octet-stream` or another generic type, as nothing would check what it really is
  - `Range` requests are passed on, so seeking works; a HEAD answer carries the server's `Content-Length` when the server gives one, which the player needs to start and seek
  - each request from the player can be let go of from the moment it arrives: while the relay waits for the server's answer, reads it, or asks again
- **Formats.** Media files by extension: `.mp4` and `.m4v` as video, `.mp3`, `.m4a`, `.wav`, `.aif` and `.aiff` as audio. WebM, Ogg, MKV, FLAC and the like remain links. `data:` audio and video aren't played. Whether a format decodes depends on the JavaFX build and the system's codecs; a failure shows in the pane and ends the playback.

**Pacing** ([MediaPacing](src/main/java/com/flower/markdownfx/MediaPacing.java)). JavaFX's media engine copies what it's given into a temporary file as fast as it's given, playing or paused. The relay ties that to playback, as measured in the media spikes:
- **A burst** at the start of each response, the first and each seek's: 180 s of media, at least 32 MB.
- **A lead** of 120 s of media kept ahead of the playback position.
- **A limit on both:** `mediaBufferLimit`, 64 MB by default. Without it, three minutes of 50 Mbit/s video would be over a gigabyte.
- **Beyond the lead,** 1.25× the media's rate while playing. The rate is the length over the duration the player reports.
- **Paused beyond the lead,** nothing is sent. Playing again sends at once.
- **Never held back while the player is stalled,** waiting for data it hasn't got: this covers variable bitrates and estimates that are off.
- **When the length or duration isn't known,** the burst, then 2 MB/s. Playback never waits for metadata.
- **No byte windows and no lifetime cap.** Both end playback early, as the spikes showed. There are no periodic interruptions.
- **Servers without ranges** are played from the start; a seek ahead waits for what's sent.

**Stalls and broken connections:**
- **A stalled server.** A server that sends nothing for 30 s while the relay waits for it fails the transfer. Time the relay holds back on purpose, as while paused, doesn't count.
- **A dropped connection,** say after a long pause, is asked again from where it was, with a `Range`, up to twice, if the server takes ranges. The player sees one unbroken response.

**Cancellation and disposal.** Each of these ends the playback and lets go of the player, its connections and its temporary file:
- the close button, or `stopMedia()`
- an edit that removes the item; an edit that keeps it, anywhere in the document, keeps it playing
- `load()` of another document
- a policy that now refuses it
- `dispose()`

The relay's streams are closed before the player is disposed: disposing waits for the player's reader, which may be waiting on the relay.

**Release after a pause.** After `releaseAfterPause`, 5 minutes by default, a paused player is let go of, with its connections and temporary file. Playing again resumes at the saved position, after about two seconds, in the same playback. Set it to `null` to keep paused players.

**Observer and policy:**
- **The policy** is asked about media while rendering (a refused item shows why and has no play button), again when play is pressed, and when the policy is replaced, which stops a playback it now refuses.
- **Events.** A playback has its own id, with `PLAYBACK_STARTED` when it first plays and `PLAYBACK_ENDED` with the reason (played to the end, stopped, failed, refused, the document no longer has it, another document is loaded, the view was disposed). Each transfer the relay makes, the first and one per seek, has its own id, its `STARTED`, `PROGRESS` and a final `COMPLETED`, `FAILED` or `CANCELLED`, and the playback's id in `playback`. Pausing, and letting go after a long pause, don't end a playback. `PLAYBACK_STARTED` isn't final: the end always follows.

## The application's say: observer and policy

- **`setResourceObserver`** receives events on the JavaFX thread. Each acquisition has an ID and retains its original address. Transfers report `STARTED`, optional `PROGRESS` updates and a final `COMPLETED`, `FAILED` or `CANCELLED` event. Local image reads report completion. Refusals and cache hits found while rendering are deduplicated across edits.
- **Playback events.** `PLAYBACK_STARTED` and `PLAYBACK_ENDED` describe the player session. A transfer can finish while playback continues. Displaying a play button does not start a transfer. Media transfers carry their playback's id in `playback`; see [Playing audio and video](#playing-audio-and-video).
- **`setResourcePolicy`** can only refuse. It's asked only about what MarkdownFx's own rules allow, never about other addresses, and before anything is read. Its answers are kept for each kind and address until it's set again, which puts the document in again, or `refreshImages()`. What it throws is a refusal. It may be asked on any thread, as exports render in the background.
- **Refusals by the policy** show in the view with the reason, like MarkdownFx's own, and a refused `load` fails with it, reading nothing.

## What stays outside

- **This is the application, not the operating system.** MarkdownFx makes WebView request nothing over the network, and reads only from local files and loopback addresses itself. It doesn't isolate the process: other code in the same JVM, the host application, JavaFX's media engine and the operating system can still use the network. A localhost server may itself fetch from the internet; that's its business, and MarkdownFx only ever talks to it. Real network isolation needs the operating system: a sandbox, a firewall rule or a network namespace.
- **`onLinkClicked`:** what the application does with a clicked link. The demo opens it in your browser: the user's choice, made by clicking.
- **Local file access.** Relative paths use the document base for resolution. That base does not restrict file access to the document's directory.
- **WebKit and JavaFX Media themselves:** bugs in them are outside MarkdownFx. Keeping JavaFX up to date matters.
- **JavaFX Media and temporary storage.** In local streaming tests, JavaFX MediaPlayer buffered incoming data in a temporary file, even while paused. The file was released when the player was disposed. On systems where the temporary directory is memory-backed, the buffer consumes RAM. Pacing limits the rate of growth and provides no fixed storage bound.
  - **How much:** roughly the burst, plus the lead, plus whatever has played continuously. An hour played from one point keeps about an hour of media, around 2.3 GB at 5 Mbit/s, until the player is let go of: on stop, a document change, `load()`, `dispose()`, or after `releaseAfterPause`.
  - **Where:** the file is made in glib's temporary directory, which follows the `TMPDIR` environment variable, not `java.io.tmpdir`. A test started a JVM with `TMPDIR` set to a folder on disk, and the file was made there. An application can only set it in its launcher.
  - **Local files** were played without a temporary file in the tests.
  - **File descriptors.** Each local-file playback leaves one or two descriptors open in JavaFX until the next garbage collection, which releases them. Twenty plays left none behind after a collection.
- **`getHtml()` and `MarkdownRenderer.toPage`:** a page to save, standing alone, with local images in it, the localhost images read already (the rest shown as not loaded), diagrams as their source, and the same policy. Links can still contain HTTP or HTTPS addresses.
- **`exportHtml()` and `MarkdownRenderer.toPageAsync`:** the same, once every localhost image has been read or refused, rendered in the background even when every image is known already. Of the document as it was when asked, whatever changes meanwhile. Its relative links are resolved against the base, after sanitizing, keeping their query and fragment; links to an anchor in the page stay as they are.

## What's verified, and what's assumed

**Verified by unit tests** (no display or internet access required, with a local HTTP server where needed):

| Test | What it checks |
|---|---|
| [MarkdownRendererTest](src/test/java/com/flower/markdownfx/MarkdownRendererTest.java) | Escaping, `javascript:` links dropped, the exact policy (no `http`, `https` or other source with an address, no script, request, frame or object, no `file:` for images), no `<base>`, localhost images embedded as data: known ones as `data:`, refused ones with the reason, the rest waiting, relative links resolved in standalone HTML only and after sanitizing, 19 sneaky image addresses against three bases, local images as `data:`, localhost images, media placeholders and unsupported formats, play buttons that name only an index and no media address, refused media without the address, diagram blocks never `class="mermaid"`; exports rendered in the background, never on the caller's thread |
| [LocalAddressesTest](src/test/java/com/flower/markdownfx/LocalAddressesTest.java) | What the page may load and what may be read, with the tricks above |
| [LocalSourceTest](src/test/java/com/flower/markdownfx/LocalSourceTest.java) | Markdown and charsets from localhost; HTML, untyped and over 5 MB refused; redirects not followed; other machines refused before connecting; local files; cancelling a read stops its transfer |
| [LoopbackHttpTest](src/test/java/com/flower/markdownfx/LoopbackHttpTest.java) | The deadline cuts off a trickling body and the transfer stops; cancelling an image download stops its transfer; the size limit holds with no `Content-Length`; only loopback hosts are asked |
| [LocalhostImagesTest](src/test/java/com/flower/markdownfx/LocalhostImagesTest.java) | Closing stops everything for good; one download per address; 100 images four at a time, all loaded; only the current document's; refusals expire; a refresh starts none of the previous document's downloads; a cancelled download keeps its place until its transfer ends; downloads from before a refresh thrown away; exports keep what they found; the current document's images, shown or to come, aren't evicted; more broken images than refusals are kept aren't asked for again before their refusals expire |
| [MediaPacingTest](src/test/java/com/flower/markdownfx/MediaPacingTest.java) | A burst per response; its upper limit at 50 Mbit/s; the lead ahead of the position; nothing sent while paused beyond the lead, or 1× with holding off; never held back while stalled; without a length or duration, the burst and then a fallback rate, never waiting for metadata |
| [MediaRelayTest](src/test/java/com/flower/markdownfx/MediaRelayTest.java) | Media passed on whole and by range, with `Content-Range`, and a HEAD with `Content-Length`; only its own token, path and `Host`, and GET or HEAD; `application/octet-stream`, HTML, a redirect and another host refused, the last before connecting; revoking stops the transfer itself and the relay; of two sessions waiting for a server that never answers, revoking one closes its request at once, tells `STARTED` and `CANCELLED`, and leaves the other waiting; paced beyond the burst and lead, not while stalled; holding back while paused, longer than the stall timeout, isn't a stall; a server that sends nothing fails; a dropped connection resumed with a range, the bytes intact |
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
| `nothingIsRequestedFromWhereThePageMayNotLoad` | Java reads a Markdown image from `127.0.0.1`, while ones from `127.0.0.2`, a loopback address images may not use, make no request, whether written as Markdown, as HTML, or put in by script past the renderer; nor does an image put in by script from `127.0.0.1` |
| `theViewItselfRequestsNothingOverHttp` | Images, a video and a CSS background put in by script, from `127.0.0.1` and `localhost`, make no request |
| `localhostImagesArriveThroughJavaAndOnlyOnce` | A localhost image shows as `data:`, ten edits don't download it again, and once shown it's still counted as the document's, so it isn't evicted |
| `refusedLocalhostImagesSayWhy` | A redirect (not followed), HTML, no type, over 16 MB (not read to the end), and 404 each show as not loaded with the reason |
| `aLateImageDoesntChangeTheNextDocument` | An image arriving after the document changed leaves the new one alone |
| `anAnswerFromBeforeARefreshDoesntOverwriteTheNewOne` | After `refreshImages()`, the new image shows, and the old answer arriving later changes nothing, even after rendering again |
| `moreImagesThanFitAtOnceAllArriveFewAtATime` | 100 images all arrive, with at most four requests at once |
| `oneImageInManyPlacesIsDownloadedOnce` | Five uses, and an edit while it's downloading: one request |
| `eachViewKeepsItsOwnImages` | Refreshing one view reads its images again, and another view's stay |
| `anArrivingImageKeepsTheScroll` | An image arriving above the reader keeps the scroll |
| `exportsHaveEveryLocalhostImageOfTheirDocument` | `getHtml()` shows a waiting image as not loaded; `exportHtml()` has it as `data:`, of the document as it was when asked, with no second download |
| `diagramsAreDrawnUnderTheStrictPolicy` | Mermaid draws under the policy, with no outside reference |
| `theViewLoadsNoMediaAtAllFromAnywhere` | A real WAV file loads in a plain WebView page without the policy, but in the view `<audio>` and `<video>` put in by script are refused from that `file:`, from `127.0.0.1` and `localhost`, and as `data:`, with no request made |
| `mediaInTheMarkdownNeverBecomesAPlayerInThePage` | Relative local audio and video and localhost audio become placeholders: no `<audio>`, `<video>` or `<source>`, and no request |
| `disposingLetsGoOfEverythingAndStaysDisposed` | `dispose()`, twice, cancels a load and an export, stops a trickling image transfer, empties the page, and afterwards a late answer, setting properties, a theme change or a refresh bring nothing back |
| `disposingWhileThePageNavigatesStillLetsGoOfEverything` | `dispose()` while the page navigates away, its script already gone, still ends the playback, cancels a read and stops its transfer |
| `aSupersededOrDisposedLoadStopsItsTransfer` | A localhost load superseded by another, and one cut short by `dispose()`, close their connections |
| `theOldDocumentIsNeverAskedForAgainstTheNewBase` | Changing document and base in `batch`, or by `load`, never asks the new base for the old document's relative image |
| `theObserverIsToldOfEveryAcquisitionOnce` | A local read, a localhost download (started and completed, one id, its size) and a refusal are each told once, however often the document is rendered |
| `loadsAreToldWithProgressAndCancellation` | A load is told started, with progress, and completed with its size; a superseded one is told cancelled |
| `thePolicyCanOnlyRefuse` | A refused localhost image isn't downloaded and shows why; the policy isn't asked about what MarkdownFx refuses anyway, nor again while typing; a new policy forgets earlier answers; one that throws refuses |
| `aLoadThePolicyRefusesIsNeverRead` | A refused `load` fails with the reason and is never started |
| `anObserverThatThrowsDoesntBreakTheView` | The view goes on rendering |
| `aDownloadsEventsKeepTheAddressItStartedWith` | An image download's events keep the address the Markdown had when it started, though the document changes during the transfer |
| `readGoesThroughThePolicyAndTheObserverAndShowsNothing` | `read` gives the document without showing it, is told to the observer, and a refused one fails with the reason and is never started |
| `disposingCancelsReads` | `dispose()` cancels a `read` in flight and closes its connection; a `read` afterwards is cancelled at once |
| `aLocalImagePutInByScriptIsRefusedByThePolicy` | A real 1×1 PNG loads as `data:` in the view, and from its `file:` address in a plain WebView page without the policy, but not from its `file:` address in the view: the policy is what refuses it |
| `aPlaceholderPlaysOutsideThePageAndTheClockRuns` | A click plays a local WAV in the pane; the clock runs; the page has no `<audio>`, `<video>` or `src`; the button shows it's playing; close ends it, the player is gone, and the playback is told started and ended, with one id |
| `enterOrSpaceOnAPlaceholderPlaysIt` | Enter and Space on a play button play its item |
| `aPlayButtonInsideALinkPlaysAndTheLinkIsntFollowed` | A click on a play button inside a link plays it and doesn't open the link; a click on the rest of the link opens it |
| `localhostMediaPlaysThroughTheRelayAndTheSeekAsksForARange` | Localhost media plays through the relay; neither port, the token nor the file name is in the page; every request comes from Java; a seek asks for a range and plays from there; transfers carry the playback's id |
| `pausedDeliveryHoldsAndResumesAfterMoreThanTheStallTimeout` | Paused, nothing more is sent for longer than the stall timeout, nothing fails, and playback goes on when played |
| `aLongPauseLetsGoOfEverythingAndPlayResumesWhereItWas` | After `releaseAfterPause` the player, the transfers, the temporary file and the server's answer are gone; play resumes near where it was, in the same playback |
| `stopAnotherDocumentLoadAndDisposeEachLetGoOfEverything` | Stop, an edit that removes the item, `load()` and `dispose()` each end the playback and stop the relay, the temporary file and the server's answer, told with the reason |
| `anEditThatKeepsTheItemKeepsItPlaying` | An edit that moves the item and adds another keeps the same playback going, and the right button shows it |
| `thePolicyDecidesWhatPlaysAndARefusalStopsIt` | A refused item has no play button and is told refused; a policy set during playback that refuses it stops it |
| `fullScreenAndBackKeepsThePlayerAsItWas` | The picture moves to full screen and back; the playback, volume, mute and state are unchanged |
| `thePlayerFitsNarrowWindowsAndTheDarkTheme` | At 260 px play and close stay, volume goes; the pane takes at most three quarters; dark theme, with the drawn speaker icon in its colour and crossed out when muted; collapsing; Enter presses a player button |
| `localFilesPlayWithoutATemporaryCopy` | A local file plays not through the relay, and on Linux with no temporary file |

**Linux only** ([MediaLinuxIT](src/test/java/com/flower/markdownfx/MediaLinuxIT.java)): diagnostics that list the process's open files, through `/proc/self/fd`, and recognise JavaFX's temporary media file by its name. Disabled on other systems; on Linux the build checks none was skipped, as for MarkdownViewIT. The temporary-file checks inside the release, stop and local-file tests above run on Linux only too; the rest of those tests runs everywhere.

| Test | What it checks |
|---|---|
| `twentyPlaysLeaveNoDescriptorsBehind` | Twenty plays and stops leave no descriptors behind, after a garbage collection |
| `tmpdirMovesJavaFxsTemporaryFile` | In a JVM of its own, with `TMPDIR` set, JavaFX's temporary media file is made in that folder; a probe that hangs is killed after 60 s |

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
- sound from the integrated JavaFX player. The tests check that it plays, keeps time, seeks, pauses and releases; the separate listening check confirmed that both JavaFX MediaPlayer and WebView produced an audible test tone.
- video decoding. JavaFX 21.0.2 supports FFmpeg up to version 6 and this machine has version 7, so MP4, AAC and MP3 likely don't decode here. The full-screen test plays WAV under a video name: it checks the picture moving and the player's state, not a decoded picture.
- the player pane's look in the demo, and dragging its bar
- the native file chooser
- visual flicker
- diagram types other than flowchart and sequence, and whether any of them draw HTML labels despite `htmlLabels: false` (they'd be refused, not shown)

**Design assumptions**, which the layers rely on but no test here can prove:
- **WebKit enforces the content security policy** for every image, media, style, font, frame and request, including redirects. The tests show it does for images from a refused host and, against a page without the policy, from `file:`.
- **Scripts run only through `executeScript`.** With no `script-src`, WebKit runs no script from the page itself.
- **commonmark escapes all HTML** with `escapeHtml(true)`, and its URL sanitizer works as documented.
- **Mermaid's strict mode and `secure` settings** do what Mermaid documents. The view's own cleaning of each drawing is the check that doesn't depend on Mermaid.
- **JavaFX's `alert`, popup and location hooks** behave as documented: tested for clicks, `window.open` and navigating away.
