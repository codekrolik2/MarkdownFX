# Local only: how MarkdownFx stays safe

MarkdownFx shows Markdown that can come from anywhere: a file someone sent you, a page on a local server. This file is the exact technique that keeps that safe.

WebView itself is a full browser engine. It will fetch whatever a page asks for, over `http`, `https`, `file:`, and through Java's URL handling even `ftp:` and `jar:`. Nothing in JavaFX makes it local only, so MarkdownFx does, in five layers, any one of which stops what the others miss.

Since this version, WebView itself requests nothing over `http` or `https` at all, not even from localhost, and loads no file and no media. It receives only rendered HTML, images put in as `data:`, and the jar's styles, fonts and scripts. Java reads what's allowed and hands it to the page:

```
Local files ─────────┐
                     ├── Java validation and loading ──► WebView
Localhost services ──┘                                      │
                                                            ✕ Direct HTTP/HTTPS
```

These are restrictions inside the application, not network isolation by the operating system. See [What stays outside](#what-stays-outside).

What follows is the design. [What's verified](#whats-verified-and-whats-assumed), at the end, says which parts are checked by tests or by hand, and which rest on assumptions about WebKit, Java or Mermaid.

## The rule

1. **Nothing from the network.** The component never downloads anything from another machine.
2. **Local files and localhost only.** It reads `file:` addresses, and `http` or `https` on loopback addresses. Java does that reading, never WebView.
3. **From those, only Markdown, images and media.** Never JavaScript, CSS, fonts, HTML, frames, objects or anything else that's interpreted or run.
4. **The only scripts are in the jar.** They're pinned, checked, and given to WebKit by MarkdownFx itself. The page loads none.

What it guards against: Markdown written to make the view fetch something from the network, run script, navigate away, or reach into Java.

## Two sneaky paths, and how they're cut

**Remote images.** Markdown like `![x](https://some-server/pixel.png)` would make WebView fetch from that server, and tell it you opened the file. Such images aren't written into the page (layer 1), and the page's policy refuses every `http` and `https` address (layer 2).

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
  - **A local file:** read by Java and put in as `data:`. Only image files are read (png, jpg, gif, svg, webp, bmp, ico), up to 16 MB. Kept in a cache of up to 64 MB, and read again when the file's modification time or size changes; a change that keeps both the same goes unnoticed while the image is cached. The view sends each image to the page once.
  - **`http` or `https` on `localhost` or `127.0.0.1`:** read by Java (layer 5) and put in as `data:` once it has arrived. Until then the page has an empty `<img data-local>`; one that's refused shows as not loaded, with the reason. The page never gets an `http` or `https` address.
  - **`data:image/…`:** kept.
  - **Anything else:** shown as its alt text, marked as not loaded, with no `<img>`.
- **Addresses refused for images and media:**
  - any other host, including `localhost.example.com`, `127.0.0.1.nip.io`, `0.0.0.0` and `localhost.`
  - user info, as in `http://localhost@example.com/`
  - any backslash, and anything starting with `//`
  - `file:` with a host, or a path starting with `//` (a network share)
  - `ftp:`, `jar:`, `javascript:`, and `data:` that isn't an image, audio or video
  - `[::1]` and `127.x.x.x` other than `127.0.0.1`, for images and media (use `localhost`)
- **Media is never put in the page.** An image-style link to `.mp4` or `.m4v` (video), or `.mp3`, `.m4a`, `.wav` or `.aiff` (audio), local, localhost or `data:`, becomes a placeholder, `<span class="markdownfx-media">`, never `<audio>` or `<video>`. Relative paths such as `![Recording](audio/meeting.mp3)` resolve as for images. Formats JavaFX can't play, such as WebM, Ogg, MKV and FLAC, become links. **Playback is still to come:** in a JavaFX player outside the page, fed by Java, not by WebView. Until then, media isn't played. This is a change: local files used to play in the page.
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
- **No `http`, `https` or `file:` source at all,** so WebView itself requests nothing over the network and reads no file, whatever gets into the page.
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
- **Media released.** Before the body is replaced, any `<audio>` or `<video>` that got into the page is paused, emptied and reloaded. Removing one, or replacing the body, wouldn't release what it holds: a test of JavaFX's media engine showed the transfer still running 15 s later. The page is given none and its policy loads none, so this is a second line.
- **`dispose()`** lets go of everything, for good:
  - loads and localhost image downloads are stopped, their transfers included
  - exports still waiting are cancelled
  - the page releases its media and is emptied with `load(null)`
  - nothing is shown, loaded or reloaded afterwards, whatever is set, and late callbacks change nothing
  - closing the window or removing the view from the scene does none of this, as the media test showed, so call `dispose()` when the view goes; the demo does on closing
- **Nothing kept.** No storage or cookies are used, and WebView makes no requests that could carry any.

## Layer 5: Java reads everything

Everything from localhost, Markdown and images, goes through one fetch, [LoopbackHttp](src/main/java/com/flower/markdownfx/LoopbackHttp.java):
- **Loopback only:** the host must resolve only to loopback addresses, checked before anything connects.
- **No redirects:** one could point off the machine. A redirect is refused, never followed.
- **No proxy:** a configured proxy could forward the request elsewhere.
- **Status 200 only,** and only the content types the caller takes.
- **A deadline for the whole response,** body included: a server that trickles bytes is cut off when it passes, and the transfer stops.
- **A size limit for what's read,** whatever `Content-Length` says, or if it says nothing: at most one byte more than the limit is read.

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
- **Cancelling stops the transfer:** a superseded, cancelled or disposed load closes its connection; so does cancelling `LocalSource.read`'s future.
- **Document and base together:** `load` changes `markdown` and `baseUri` as one, so the old document is never rendered against the new base, which could ask the new place for the old document's images. Applications that set both themselves do it inside `batch(...)`, as the demo does when it opens a file.
- **`read(URI)`** reads as `load` does, through the policy and told to the observer, without showing anything: for applications whose `markdown` is bound, like the demo's editor. `dispose()` cancels it, and the transfer with it.

- **Schemes:** `file:`, or `http`/`https` only.
- **Hosts:** for http and https, the host must be `localhost`, `127.x.x.x` or `[::1]`.
  - It must also resolve only to loopback addresses before anything connects.
  - Refused before any connection: `localhost.example.com`, `127.0.0.1.nip.io`, `http://me@localhost/`, and other machines on your network.
- **Files:** `file:` must have no host and not be a network share's path.
- **Content types:** only `text/markdown`, `text/x-markdown` and `text/plain`. HTML and anything else is refused.
- **Size:** at most 5 MB, within 30 s.
- **Encoding:** the response's charset, or UTF-8.
- **Failures:** anything refused or failed is shown in the view with the reason, or by `LocalSource.read` as an `IllegalArgumentException` saying why.
- **Base:** `setBaseUri` takes the same schemes and hosts, and refuses others. A bound base that isn't allowed is ignored.

## The application's say: observer and policy

- **`setResourceObserver`** is told, on the JavaFX thread, what happens to each document and image: `REFUSED`, `CACHE_HIT`, or a transfer's `STARTED`, `PROGRESS` (at most every 250 ms) and then `COMPLETED`, `FAILED` or `CANCELLED`, all with the same id, and the same address as the Markdown wrote it when the acquisition started, whatever the document says later. Local image reads count as completed transfers. What rendering finds, refusals and cache hits, is told once for each address until the document, the policy or `refreshImages()` changes, not at every keystroke. Nothing more of an acquisition is told once it has ended; after `dispose()` only the cancels of what was in flight are. What the observer throws is ignored. `PLAYBACK_STARTED` and `PLAYBACK_ENDED` are kept for the player to come: a transfer can complete long before playback ends. Media placeholders acquire nothing, and `data:` images aren't acquired, so neither is told.
- **`setResourcePolicy`** can only refuse. It's asked only about what MarkdownFx's own rules allow, never about other addresses, and before anything is read. Its answers are kept for each kind and address until it's set again, which puts the document in again, or `refreshImages()`. What it throws is a refusal. It may be asked on any thread, as exports render in the background.
- **Refusals by the policy** show in the view with the reason, like MarkdownFx's own, and a refused `load` fails with it, reading nothing.

## What stays outside

- **This is the application, not the operating system.** MarkdownFx makes WebView request nothing over the network, and reads only from local files and loopback addresses itself. It doesn't isolate the process: other code in the same JVM, the host application, JavaFX's media engine and the operating system can still use the network. A localhost server may itself fetch from the internet; that's its business, and MarkdownFx only ever talks to it. Real network isolation needs the operating system: a sandbox, a firewall rule or a network namespace.
- **`onLinkClicked`:** what the application does with a clicked link. The demo opens it in your browser: the user's choice, made by clicking.
- **Local files your account can read can be shown.** An image or video by path shows on screen, but nothing can send it anywhere, as there's no network.
- **WebKit and JavaFX Media themselves:** bugs in them are outside MarkdownFx. Keeping JavaFX up to date matters.
- **JavaFX's media engine and temporary storage.** When media playback comes, through JavaFX's `MediaPlayer`, its engine copies what it reads into a hidden temporary file under the system temp folder (on Linux `/tmp`, which may be RAM), released when the player is. The spikes measured this; the player's design will say how it's bounded.
- **`getHtml()` and `MarkdownRenderer.toPage`:** a page to save, standing alone, with local images in it, the localhost images read already (the rest shown as not loaded), diagrams as their source, and the same policy. No `http` address is ever written into it.
- **`exportHtml()` and `MarkdownRenderer.toPageAsync`:** the same, once every localhost image has been read or refused, rendered in the background even when every image is known already. Of the document as it was when asked, whatever changes meanwhile. Its relative links are resolved against the base, after sanitizing, keeping their query and fragment; links to an anchor in the page stay as they are.

## What's verified, and what's assumed

**Verified by unit tests** (no network, no display; a JDK HTTP server on `127.0.0.1` where one is needed):

| Test | What it checks |
|---|---|
| [MarkdownRendererTest](src/test/java/com/flower/markdownfx/MarkdownRendererTest.java) | Escaping, `javascript:` links dropped, the exact policy (no `http`, `https` or other source with an address, no script, request, frame or object, no `file:` for images), no `<base>`, localhost images never addressed to the page: known ones as `data:`, refused ones with the reason, the rest waiting, relative links resolved in standalone HTML only and after sanitizing, 19 sneaky image addresses against three bases, local images as `data:`, localhost images, players and unplayable formats, diagram blocks never `class="mermaid"`; exports rendered in the background, never on the caller's thread |
| [LocalAddressesTest](src/test/java/com/flower/markdownfx/LocalAddressesTest.java) | What the page may load and what may be read, with the tricks above |
| [LocalSourceTest](src/test/java/com/flower/markdownfx/LocalSourceTest.java) | Markdown and charsets from localhost; HTML, untyped and over 5 MB refused; redirects not followed; other machines refused before connecting; local files; cancelling a read stops its transfer |
| [LoopbackHttpTest](src/test/java/com/flower/markdownfx/LoopbackHttpTest.java) | The deadline cuts off a trickling body and the transfer stops; cancelling an image download stops its transfer; the size limit holds with no `Content-Length`; only loopback hosts are asked |
| [LocalhostImagesTest](src/test/java/com/flower/markdownfx/LocalhostImagesTest.java) | Closing stops everything for good; one download per address; 100 images four at a time, all loaded; only the current document's; refusals expire; a refresh starts none of the previous document's downloads; a cancelled download keeps its place until its transfer ends; downloads from before a refresh thrown away; exports keep what they found; the current document's images, shown or to come, aren't evicted; more broken images than refusals are kept aren't asked for again before their refusals expire |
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
- media playback: not offered for now (see Media above). A listening check of JavaFX's `MediaPlayer` comes first.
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
