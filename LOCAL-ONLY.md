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
- **Markdown links.** CommonMark sanitizes link destinations with `sanitizeUrls(true)`, clearing targets such as `javascript:`. A permitted URL may still point to an external site. The host application decides whether to open it.
- **Parsing.** CommonMark and its extensions parse the supplied text. MarkdownFx handles resource loading separately.
- **Images.** Java resolves relative paths against a valid base and checks each address before use.
  - **Local files.** Java selects the image type by extension (`png`, `jpg`, `jpeg`, `gif`, `svg`, `webp`, `bmp`, `ico`). It checks for a regular file of at most 16 MiB and embeds its bytes as a `data:` URL. WebView decodes the image. Each renderer caches up to 64 × 1024² characters of encoded URLs. It compares file size and modification time in milliseconds, so a change preserving both can go unnoticed.
  - **`http` or `https` on `localhost` or `127.0.0.1`:** read by Java (layer 5) and put in as `data:` once it has arrived. Until then the page has an empty `<img data-local>`; one that's refused shows as not loaded, with the reason. The image's `src` is never an HTTP or HTTPS URL.
  - **Embedded images.** A `data:image/…` URL already contains its data. The 16 MiB file and download limit applies only to images read from disk or HTTP.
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

MarkdownFx includes this `Content-Security-Policy` in the preview and standalone HTML pages. A fragment from `toHtml()` relies on the page that embeds it.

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
- **`default-src 'none'`** supplies the fallback for fetch directives without their own source list.
  - The page cannot load scripts or run inline script tags. Java supplies the preview runtime separately.
  - The policy blocks script connections such as `fetch`, XMLHttpRequest and WebSocket, including those attempted by bundled scripts.
  - It blocks external frame and object resources.
- **Images** may use `data:` URLs, including images embedded directly in the Markdown.
- **No media at all,** from anywhere, local files and `data:` included.
- **Resource loading.** The policy permits no `http:`, `https:` or `file:` sources for page resources. Link handling is described in layer 4.
- **Styles.** The policy allows inline styles, including the bundled CSS and styles in Mermaid drawings. It blocks external stylesheets.
- **Fonts.** The styles use installed fonts and an embedded icon font. The policy permits only `data:` URLs for font resources.
- **Document base and forms.** MarkdownFx emits no `<base>` element. `base-uri 'none'` blocks changes to the base URL through that element, and `form-action 'none'` blocks submissions.

Java runs the bundled scripts through `WebEngine.executeScript`. WebKit still applies the page's resource restrictions to requests those scripts initiate. Layer 4 describes navigation separately.

## Layer 3: only the jar's scripts run

| Script | What it does |
|---|---|
| [processLinks.js](src/main/resources/com/flower/markdownfx/processLinks.js) | Cancels every click on a link. Anchors scroll, and the rest go to Java as text (layer 4). Also cancels form submits and drops |
| [markdownfx.js](src/main/resources/com/flower/markdownfx/markdownfx.js) | Replaces the body when the Markdown changes, places images, which must be `data:image/…`, as they arrive, and draws diagrams |
| [scrollToLine.js](src/main/resources/com/flower/markdownfx/scrollToLine.js) | Scrolls to the block of a source line |
| [mermaid/mermaid.min.js](src/main/resources/com/flower/markdownfx/mermaid/) | Java loads the bundled Mermaid 13.0.0 script on the first enabled diagram render for a page. [VERSION](src/main/resources/com/flower/markdownfx/mermaid/VERSION) records the npm integrity check and the file's SHA-256. MarkdownFx does not recheck the checksum at runtime. |

The rules for any script added later:
- Pinned, in resources, with its licence, version and checksum.
- Self-contained.
- Read before it's added.
- Never a `<script src>`, a CDN, or anything fetched at run time.

**Mermaid** uses restricted settings and a separate check of its SVG output.
- **Only the view draws.** MarkdownFx uses `class="markdownfx-diagram"` to avoid Mermaid's automatic processing of `.mermaid` elements. Java runs the initialization code with `startOnLoad: false` in the same script call that loads Mermaid.
- **Configuration.** MarkdownFx requests `securityLevel: 'strict'` and `htmlLabels: false` and suppresses Mermaid's own error rendering. The SVG check below also rejects HTML labels inside `foreignObject`.
- **Settings diagrams may not change:** the theme, its CSS and variables, fonts, labels, icons and the security settings are on Mermaid's `secure` list.
- **Checked before it's shown.** Every drawing is read back and cleaned before it goes into the page or the cache:
  - The cleaner rejects malformed SVG and drawings containing `script`, `iframe` or `foreignObject`. It checks CSS for `@import` and `url(…)` references outside the allowed fragment and `data:` forms. A match in a `<style>` block rejects the drawing. A match in a `style` attribute removes that attribute.
  - Every `on…` attribute is removed.
  - Every `href` or `src` that isn't `#…` is removed.
- **On a refusal**, the diagram's source shows with the reason.
- **Diagrams and embedded images.** Bundled Mermaid draws shapes, lines and text as inline SVG. WebView does not download an image of the diagram. Image references inside Mermaid source do not go through Java's Markdown image loader. While Mermaid draws, `img-src data:` blocks image loads from files and HTTP servers, including localhost. Before display, the SVG cleaner removes `href` and `src` values other than fragment references such as `#arrow`, including `data:` URLs. To show a local image alongside a diagram, use Markdown image syntax outside the fence.

## Layer 4: navigation and the view lifecycle

- **Link clicks.** `processLinks.js` cancels normal link navigation. Fragment links scroll to a matching element. Java passes valid absolute targets and relative links it can resolve to `onLinkClicked`. A relative link without a valid base produces no callback.
- **Page messages.** The preview uses `alert()` to send text to Java without exposing a Java object to the page. A link message carries an address after `markdownfx:open:`. A play message carries an item index after `markdownfx:play:`. Java looks up that item in the current document.
- **No popups.** `setCreatePopupHandler(features -> null)` refuses `window.open` and `target="_blank"`.
- **No dialogs:** confirm answers no, and prompt answers nothing.
- **No context menu:** `setContextMenuEnabled(false)`, so there's no "Reload" or "Open in new window".
- **Navigation recovery.** After `loadContent` succeeds, the view remembers the page location. If it detects a different location outside an active page load, it schedules a reload from the current Markdown. This is a recovery step after a location change.
- **Scroll position.** The preview tries to restore the previous position as diagrams and images appear. Reader input or a caret jump stops restoration. A shorter document may have less room to scroll.
- **No forms or drops.** Submits and dropped links or files are cancelled.
- **Media released.** Before the body is replaced, any `<audio>` or `<video>` that got into the page is paused, emptied and reloaded. Removing one, or replacing the body, wouldn't release what it holds: a test of JavaFX's media engine showed the transfer still running 15 s later. The page is given none and its policy loads none, so this is a second line.
- **`dispose()`** ends the view's lifecycle and releases its resources.
  - It cancels pending loads, reads and localhost image downloads. It closes active HTTP response bodies and requests cancellation of exchanges still waiting for headers; in HTTP/1.1 tests on JDK 17, the connection closed promptly. A local file read already running may finish.
  - It cancels exports waiting on the localhost image cache. A final rendering pass already in progress may finish.
  - It stops playback, revokes the relay address and disposes the player.
  - It attempts to release any page media and empties the page with `load(null)`, even if the page script is already gone.
  - Later edits and late load results cannot repopulate the preview.
  - Call `dispose()` when the view is no longer needed. Closing a window or removing the view from the scene does not call it automatically. The demo calls it on close.
- **Storage.** The preview does not use cookies or browser storage to load document resources. Java caches images separately, and JavaFX Media may buffer streams in temporary files.

## Layer 5: Java resource loading

For Markdown and images, [LoopbackHttp](src/main/java/com/flower/markdownfx/LoopbackHttp.java) applies these rules to HTTP and HTTPS requests:
- **Loopback only:** the host must resolve only to loopback addresses, checked before anything connects.
- **No redirects:** one could point off the machine. A redirect is refused, never followed.
- **No proxy:** a configured proxy could forward the request elsewhere.
- **Status 200 only,** and only the content types the caller takes.
- **A deadline for the whole response,** body included: a server that trickles bytes is cut off when it passes, and the transfer stops.
- **Size limit.** The application reads at most one byte beyond the limit from the response body to detect oversized content, regardless of `Content-Length`. The HTTP client may buffer additional bytes.

**Media playback.** JavaFX MediaPlayer opens validated local files directly. For localhost playback, [MediaRelay](src/main/java/com/flower/markdownfx/MediaRelay.java) streams the selected resource through a private loopback endpoint. The relay can accept partial responses (HTTP 206) for seeking. WebView needs no permission to reach the relay. The details are in [Playing audio and video](#playing-audio-and-video).

**Localhost images** ([LocalhostImages](src/main/java/com/flower/markdownfx/LocalhostImages.java), one per view):
- **Content types.** The loader accepts `image/png`, `image/jpeg`, `image/gif`, `image/svg+xml`, `image/webp`, `image/bmp` and `image/x-icon`. Each response has a 16 MiB limit and a 30-second deadline.
- **Background downloads.** Rendering looks up localhost images in the cache. The view inserts successful downloads into the current page. A refusal triggers a new render to show the reason.
- **Concurrency.** Each cache allows four active downloads. Remaining images wait in document order. A cancelled download occupies its slot until the transfer ends.
- **Repeated references.** Requests for the same address share a download. Edits reuse cached results. Eviction, expiry of a refusal or a refresh can cause another request.
- **Cache limits.** The cache counts characters in encoded `data:` URLs. Above 64 × 1024² characters it evicts older entries the current document no longer uses. It refuses an incoming image if the total would still exceed 256 × 1024² characters. These limits measure neither original file sizes nor JVM memory. Refusals expire after 30 seconds. The cache trims older refusals toward 256 entries while retaining those for the current document.
- **Late arrivals.** A completed download can enter the cache after an edit. The view only places it if the current document still needs that address.
- **`refreshImages()`** clears the view's localhost cache, pending image list and cached policy decisions, then renders again. A successful `load(URI)` refreshes localhost images for the new document. Both discard results from the previous download generation. Local files still use the renderer's size and modification-time checks.

**Markdown** ([LocalSource](src/main/java/com/flower/markdownfx/LocalSource.java), and `MarkdownView.load(URI)`, which reads in the background and then sets `markdown` and `baseUri`):

- **Completion.** A successful `load` completes on the JavaFX thread after setting `markdown` and `baseUri`. It does not wait for WebView to paint, localhost images to arrive or diagrams to finish drawing. Use `read` instead when either property is bound.
- **Later loads win:** a later `load` supersedes an earlier one. The earlier future completes with a `CancellationException`, and its result is ignored whenever it arrives. Cancelling the future does the same.
- **Cancellation.** Cancelling a read closes an active response body and requests cancellation of an exchange still waiting for headers. In HTTP/1.1 tests on JDK 17, the connection closed promptly. Java's HttpClient documents cancellation as best-effort, and HTTP/2 may reset only the stream. A response that arrives anyway is closed when it does.
- **Document and base together:** `load` changes `markdown` and `baseUri` as one, so the old document is never rendered against the new base, which could ask the new place for the old document's images. Applications that set both themselves do it inside `batch(...)`, as the demo does when it opens a file.
- **`MarkdownView.read(URI)`** applies the view's policy and reports events to its observer without changing the displayed document. The demo uses it with a bound editor. `dispose()` cancels pending reads subject to the timing above.

- **Schemes:** `file:`, or `http`/`https` only.
- **Hosts:** for http and https, the host must be `localhost`, `127.x.x.x` or `[::1]`.
  - It must also resolve only to loopback addresses before anything connects.
  - Refused before any connection: `localhost.example.com`, `127.0.0.1.nip.io`, `http://me@localhost/`, and other machines on your network.
- **Files.** Java accepts a file URI with no host or with `localhost` as its host. It rejects paths starting with `//` and paths containing a backslash.
- **Local documents.** Java checks that the path is a regular file of at most 5 MiB, reads it as UTF-8 Markdown regardless of extension and uses its parent directory as the base. The HTTP deadline and content-type checks apply only to server responses.
- **HTTP documents.** The response must declare `text/markdown`, `text/x-markdown` or `text/plain`. The loader rejects `text/html` and missing types. The body limit is 5 MiB and the deadline is 30 seconds.
- **HTTP encoding.** The loader uses the response charset when supported and otherwise falls back to UTF-8.
- **Failures.** `load` displays a read failure and completes exceptionally. `read` reports failure through its future without changing the page. A refusal can raise `IllegalArgumentException`. File or network failures can also produce I/O exceptions.
- **Base:** `setBaseUri` takes the same schemes and hosts, and refuses others. A bound base that isn't allowed is ignored.

## Playing audio and video

**Architecture.** The preview keeps `media-src 'none'`. A play button carries an index such as `data-media="0"` and sends `markdownfx:play:0` to Java. Java looks up the current item, checks the policy decision and starts a JavaFX `MediaPlayer` below the preview. A play button inside a link takes precedence over the link. The button contains no playback URL or relay token. Ordinary links, including links for unsupported formats, can still contain media addresses.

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
- **Full screen** moves the `MediaView` into a separate window and back while keeping the same player and audio settings.
- **One player per view.** Playing another item ends the current playback. Nothing plays until asked.

**Sources:**
- **Local files** are opened by `MediaPlayer` directly, after the same path rules as images and the policy. No temporary copy was made in the tests, and nothing goes through the relay.
- **Localhost media** goes through [MediaRelay](src/main/java/com/flower/markdownfx/MediaRelay.java), never straight to the player:
  - it listens on `127.0.0.1`, on a port the system picks, from the first localhost playback until the last has ended
  - each playback has an address with an unguessable 128-bit token, revoked when the playback ends; other tokens, other paths and any `Host` other than `127.0.0.1:<port>` are refused
  - the relay checks loopback resolution and uses no proxy or redirects upstream. It accepts 200 and 206 for media data and can pass back 416 for an unsatisfiable range.
  - permitted response types are `audio/wav`, `audio/x-wav`, `audio/wave`, `audio/vnd.wave`, `audio/mpeg`, `audio/mp3`, `audio/mp4`, `audio/x-m4a`, `audio/m4a`, `audio/aac`, `audio/aiff`, `audio/x-aiff`, `video/mp4` and `video/x-m4v`. The relay rejects `application/octet-stream`. The declared type alone cannot establish whether the player can decode the bytes.
  - the relay forwards `Range` requests and includes `Content-Length` in a HEAD response when the server supplies it. Seeking depends on server support and the media format.
  - each request from the player can be let go of from the moment it arrives: while the relay waits for the server's answer, reads it, or asks again
- **Formats.** The renderer selects video for `.mp4` and `.m4v`, and audio for `.mp3`, `.m4a`, `.wav`, `.aif` and `.aiff`. It shows `.webm`, `.ogg`, `.ogv`, `.oga`, `.opus`, `.mkv`, `.flac`, `.avi` and `.mov` as links. It does not play `data:` audio or video. Decoding depends on the JavaFX build and system codecs.

**Pacing.** [MediaPacing](src/main/java/com/flower/markdownfx/MediaPacing.java) controls how quickly the relay sends data to the player. When the total size and duration are known, it estimates the average byte rate by dividing size by duration.
- **Initial burst.** Each response starts at full speed. The default burst is 180 seconds of estimated media, with a minimum of 32 MiB and a maximum of 64 MiB.
- **Lead.** After the burst, delivery continues at full speed while the estimated bytes ahead of playback are below the smaller of two thresholds, 120 seconds of media and `mediaBufferLimit`.
- **`mediaBufferLimit`** caps the burst and lead thresholds, including the minimum burst if the limit is set below 32 MiB. The default is 64 MiB. Delivery continues beyond those thresholds, so the player can buffer more than this amount.
- **Beyond the lead.** During playback the relay targets 1.25 times the estimated average byte rate.
- **Pause.** After the burst, delivery pauses once the lead threshold is reached. The relay checks periodically for playback to resume.
- **Stalled player.** When the player reports that it is waiting for data, the relay suspends pacing.
- **Unknown length or duration.** The relay uses the minimum burst, then targets 2 MiB/s while playing and holds delivery while paused.
- **Long streams.** The relay sets no lifetime byte cap and does not periodically restart the player to reclaim storage.
- **Servers without range support.** Playback may have to start at the beginning. Seeking ahead may be slow or unavailable.

**Stalls and broken connections:**
- **Timeouts.** The relay allows 30 seconds for response headers. While reading a body, it treats a read blocked for 30 seconds as a stall. Intentional pauses in delivery do not count toward that timer.
- **Recovery.** After a body read fails or stalls, the relay can request the remaining bytes if the server supports ranges. It allows up to two reconnections per response. If recovery fails, the transfer fails.

**Cancellation and disposal.** Each of these ends the playback and lets go of the player, its connections and its temporary file:
- the close button, or `stopMedia()`
- an edit that removes the item. Playback continues if the document still has the same resolved URI and media kind.
- calling `load()`, even for the same document or if the new read fails
- a policy that now refuses it
- `dispose()`

The relay's streams are closed before the player is disposed: disposing waits for the player's reader, which may be waiting on the relay.

**Release after a pause.** After `releaseAfterPause` (five minutes by default), the session disposes the paused player and closes active transfers. Pressing Play creates a new player in the same session and attempts to resume at the saved position. Resume time depends on the source and player. Set the property to `null` to keep paused players.

**Observer and policy:**
- **Policy decisions.** Rendering and Play both check the media decision. Play normally reuses the decision cached during rendering. Replacing the policy clears the cache and stops playback if the new policy refuses the item. Refused items show a reason instead of a play button.
- **Events.** A session reports `PLAYBACK_STARTED` on first playback and `PLAYBACK_ENDED` with a reason when it ends. A failure before playback starts can produce only the end event. Pausing and releasing a paused player leave the session open. Each relay GET has a transfer ID and a `playback` ID linking it to the session. HEAD requests produce no transfer events. A seek can use buffered data or trigger new requests. Internal retries reuse the transfer ID.

## The application's say: observer and policy

- **`setResourceObserver`** receives events on the JavaFX thread. Transfers use one ID and the original address for `STARTED`, optional `PROGRESS` updates and a final `COMPLETED`, `FAILED` or `CANCELLED`. Local image reads report completion. The view suppresses repeated render events using a history of up to 4,096 entries.
- **Playback events.** `PLAYBACK_STARTED` and `PLAYBACK_ENDED` describe the player session. A transfer can finish while playback continues. Displaying a play button does not start a transfer. Media transfers carry their playback's id in `playback`; see [Playing audio and video](#playing-audio-and-video).
- **`setResourcePolicy`** lets an application refuse resources that passed the initial address checks. Further checks such as file size, server response type and loopback resolution still apply. The view caches decisions by resource kind and resolved address until the policy changes or `refreshImages()` clears them. A runtime exception in the policy counts as a refusal. Exports may call the policy on a background thread.
- **Refusals by the policy** show in the view with the reason, like MarkdownFx's own, and a refused `load` fails with it, reading nothing.

## What stays outside

- **Scope.** These restrictions govern the MarkdownFx preview and its loaders. They do not isolate the host process, other JVM code, JavaFX Media or the operating system. A permitted loopback service may itself fetch remote content. Use operating-system controls when the entire process needs network isolation.
- **`onLinkClicked`.** The application decides how to handle a link. The demo passes it to JavaFX `HostServices.showDocument`, which delegates to the system.
- **Local file access.** MarkdownFx accepts absolute local `file:` addresses. The document base resolves relative paths without confining them to the document's directory. A host application can restrict access further through the view's `ResourcePolicy`.
- **WebKit and JavaFX Media themselves:** bugs in them are outside MarkdownFx. Keeping JavaFX up to date matters.
- **JavaFX Media and temporary storage.** In local streaming tests, JavaFX MediaPlayer buffered incoming data in a temporary file, even while paused. The file was released when the player was disposed. On systems where the temporary directory is memory-backed, the buffer consumes RAM. Pacing limits the rate of growth and provides no fixed storage bound.
  - **Size.** At 5 Mbit/s, one hour of media contains about 2.25 GB of data. This illustrates the scale of storage a long session may need. Actual temporary file size depends on delivery rate, playback history and the media engine.
  - **Location.** In the Linux probe, setting `TMPDIR` before starting the child JVM placed the media file in the selected folder. The probe did not establish the behavior on other systems.
  - **Local files.** The Linux WAV test found no open JavaFX `jfxmpb` temporary file during direct local playback.
  - **File descriptors.** The Linux test compares open descriptor counts before and after twenty play/stop cycles and garbage collection. It allows a net increase of up to four descriptors.
- **`getHtml()` and `MarkdownRenderer.toPage`** produce standalone pages with the same content security policy. They embed permitted local images and cached localhost images. Missing localhost images appear as placeholders. Diagrams appear as source. Links can still contain HTTP or HTTPS addresses.
- **`exportHtml()` and `MarkdownRenderer.toPageAsync`** capture the Markdown, base and theme at the time of the call. They render in the background and wait for localhost image results. Each image cache permits four waiting exports; a fifth fails at once with "too many exports at once". Changes to local files or the view's policy can still affect rendering. Standalone pages resolve ordinary relative links against a valid base after sanitization, preserving queries and fragments. In-page anchors stay relative.

## What's verified, and what's assumed

**Verified by unit tests** (no display or internet access required, with a local HTTP server where needed):

| Test | What it checks |
|---|---|
| [MarkdownRendererTest](src/test/java/com/flower/markdownfx/MarkdownRendererTest.java) | HTML escaping, URL sanitization, the exact policy, absence of `<base>`, image address checks, embedded images, placeholders, relative links in exports, media button indices, Mermaid block classes and background rendering of exports. |
| [LocalAddressesTest](src/test/java/com/flower/markdownfx/LocalAddressesTest.java) | The address rules for images, media and documents. |
| [LocalSourceTest](src/test/java/com/flower/markdownfx/LocalSourceTest.java) | Markdown and charsets from localhost; HTML, untyped and over 5 MB refused; redirects not followed; other machines refused before connecting; local files; cancelling a read stops its transfer, and a read still waiting for its answer has its connection closed within a second |
| [LoopbackHttpTest](src/test/java/com/flower/markdownfx/LoopbackHttpTest.java) | The deadline cuts off a trickling body and the transfer stops; cancelling an image download stops its transfer, and a request still waiting for its answer has its connection closed within a second; the size limit holds with no `Content-Length`; only loopback hosts are asked |
| [LocalhostImagesTest](src/test/java/com/flower/markdownfx/LocalhostImagesTest.java) | Shared downloads, 100 images with four active at once, retention of current images and refusals, expiry, refresh, cancellation, stale results, waiting exports and cache shutdown. |
| [MediaPacingTest](src/test/java/com/flower/markdownfx/MediaPacingTest.java) | A burst per response; its upper limit at 50 Mbit/s; the lead ahead of the position; nothing sent while paused beyond the lead, or 1× with holding off; never held back while stalled; without a length or duration, the burst and then a fallback rate, never waiting for metadata |
| [MediaRelayTest](src/test/java/com/flower/markdownfx/MediaRelayTest.java) | Media passed on whole and by range, with `Content-Range`, and a HEAD with `Content-Length`; only its own token, path and `Host`, and GET or HEAD; `application/octet-stream`, HTML, a redirect and another host refused, the last before connecting; revoking stops the transfer itself and the relay; of two sessions waiting for a server that never answers, revoking one closes its request at once, tells `STARTED` and `CANCELLED`, and leaves the other waiting; paced beyond the burst and lead, not while stalled; holding back while paused, longer than the stall timeout, isn't a stall; a server that sends nothing fails; a dropped connection resumed with a range, the bytes intact |
| [PageTextTest](src/test/java/com/flower/markdownfx/PageTextTest.java) | Only `markdownfx:open:` messages open links, relative links resolved only against a local base, strings that can't end a script early |

**Verified by JavaFX integration tests**, in a real WebView ([MarkdownViewIT](src/test/java/com/flower/markdownfx/MarkdownViewIT.java)):
- **Display requirements.** By default Gradle requires JavaFX tests when it detects a display on Linux and on all other operating systems. `-Dmarkdownfx.requireFx=true` requires them explicitly. With `false`, tests still run when a display is available, but Gradle allows skips.
- **Regression checks.** Selected fixes were also checked by temporarily restoring the bug and confirming that the associated test failed.

| Test | What it checks in the running view |
|---|---|
| `aLoadIsDoneOnlyOnceTheViewShowsIt`, `aFailedLoadShowsWhyAndFails` | The view's Markdown and base URI are set when a successful load completes. A refused load fails and displays the reason. |
| `aLaterLoadWinsOverAnEarlierSlowerOne` | A slow localhost load is cancelled by a later one, and its late answer is ignored |
| `anImageReplacedByOneOfTheSameSizeShowsTheNewOne` | A same-size replacement with a later modification time updates the image in the page. |
| `imagesOfADocumentNoLongerShownAreDropped` | The page's image map and the view's record of sent images drop unused entries. The renderer has a separate cache. |
| `anEditKeepsTheScrollWithDiagramsAboveIt` | An edit at the bottom of a page with diagrams keeps the scroll, and it stays |
| `theCaretMovingWinsOverAScrollStillBeingKept`, `theReaderScrollingWinsOverAScrollStillBeingKept` | A late scroll restoration respects caret movement and simulated reader scrolling. |
| `switchingThemesQuicklyStillDrawsTheDiagrams` | Light, dark, light within the pause still ends drawn |
| `onlyTheViewDrawsDiagrams` | A test element with `class="mermaid"` stays untouched while the view draws its own diagram blocks. |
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
| `disposingLetsGoOfEverythingAndStaysDisposed` | Calling `dispose()` twice cancels a load and an export waiting for an image, stops an active image transfer and leaves the page empty through later updates. |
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
| `fullScreenAndBackKeepsThePlayerAsItWas` | A WAV served under a video filename exercises moving the `MediaView` to full screen and back while retaining playback, volume, mute and state. |
| `thePlayerFitsNarrowWindowsAndTheDarkTheme` | At 260 px play and close stay, volume goes; the pane takes at most three quarters; dark theme, with the drawn speaker icon in its colour and crossed out when muted; collapsing; Enter presses a player button |
| `localFilesPlayWithoutATemporaryCopy` | Local playback bypasses the relay. On Linux the test also checks for an open `jfxmpb` temporary file. |

**Linux only** ([MediaLinuxIT](src/test/java/com/flower/markdownfx/MediaLinuxIT.java)). These diagnostics use `/proc/self/fd` and JavaFX's temporary file naming convention. Gradle rejects skips in this class only on Linux when JavaFX tests are required. Portable tests omit their `/proc` assertions on other systems.

| Test | What it checks |
|---|---|
| `twentyPlaysLeaveNoDescriptorsBehind` | After twenty play/stop cycles and garbage collection, the open descriptor count is at most four above the baseline. |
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
- the audio controls and mute icons in both themes, inspected in screenshots from the demo harness

**Not verified independently yet:**
- sound from the integrated JavaFX player. The tests check that it plays, keeps time, seeks, pauses and releases; the separate listening check confirmed that both JavaFX MediaPlayer and WebView produced an audible test tone.
- decoding and display of actual video, and playback of MP3 and AAC on the target systems. The full-screen test uses WAV audio under a video filename.
- resizing the pane by hand while watching a decoded video
- the native file chooser
- visual flicker
- diagram types beyond flowcharts and sequence diagrams. Drawings containing `foreignObject` are refused even when Mermaid was asked to use SVG text.

**Design assumptions**, which the layers rely on but no test here can prove:
- **WebKit enforces the content security policy.** The integration tests exercise specific file, loopback and embedded resources. Coverage varies by resource type and does not establish behavior for every WebKit version or redirect.
- **Script execution.** The design relies on WebKit blocking page-supplied scripts under `default-src 'none'` while letting Java run the bundled code through `executeScript`.
- **commonmark escapes all HTML** with `escapeHtml(true)`, and its URL sanitizer works as documented.
- **Mermaid's strict mode and `secure` settings** do what Mermaid documents. The view's own cleaning of each drawing is the check that doesn't depend on Mermaid.
- **JavaFX's `alert`, popup and location hooks** behave as documented: tested for clicks, `window.open` and navigating away.
