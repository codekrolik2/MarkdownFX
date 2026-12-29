# MarkdownFX backlog

## Browser-style preview zoom

Let readers zoom the entire Markdown preview while keeping their place.

- [ ] Use `WebView.setZoom()` to scale text, code, tables, images and Mermaid diagrams together. Keep the player controls at their normal size and preserve the existing `fontScale` API.
- [ ] Expose `zoomProperty()`, `getZoom()`, `setZoom()`, `zoomIn()`, `zoomOut()` and `resetZoom()` on `MarkdownView`. Start at 100%, step by 10 percentage points and make the default 25–500% limits configurable.
- [ ] Support the shortcuts below, including numeric keypad equivalents. Use Command on macOS. Let hosting applications disable built-in shortcuts.
- [ ] Add compact `[ − ] [ 100% ] [ + ]` controls to the demo toolbar. Show the current percentage and reset to 100% when clicked.
- [ ] Preserve the reader's position when zooming. Keep the zoom level across edits, document loads and theme changes.
- [ ] Add JavaFX integration tests and document the controls in the README. Keep resource loading and network restrictions unchanged.

| Shortcut | Action |
| --- | --- |
| Ctrl + `+` or Ctrl + `=` | Zoom in |
| Ctrl + `-` | Zoom out |
| Ctrl + `0` | Reset to 100% |
| Ctrl + mouse wheel | Zoom in or out |

## Local images inside Mermaid diagrams

Let authors reference images inside Mermaid diagrams using the same relative paths as ordinary Markdown images.

- [ ] Resolve paths against the document's base URI. Use the existing Java image loader, resource policy and observer for local files and permitted localhost images.
- [ ] Allow only images supplied by the Java loader in the cleaned SVG. Keep `img-src data:` and block direct file and network requests from WebView.
- [ ] Show a fallback for missing or refused images while keeping the rest of the diagram readable.
- [ ] Add JavaFX tests for local files, localhost images, blocked remote images and image refresh. Include a working example in the README.

## M3U and M3U8 playlists

Let users open an ordinary `.m3u` or `.m3u8` playlist directly or select one in Markdown with `![Meeting recordings](audio/meetings.m3u)`. HLS streaming is a separate feature.

- [ ] Parse audio, video and mixed playlists in Java. Read titles and durations from `#EXTINF` when available. Resolve relative entries against the playlist's own location.
- [ ] Show a collapsible queue in the player pane. Highlight the current track and support track selection, previous, next, automatic advancement, shuffle and repeat.
- [ ] Start playback on user action. Fetch each track only when selected or reached. Explain missing, refused or unsupported entries and let the user continue.
- [ ] Apply the resource policy and observer to the playlist and each track. Allow local files and permitted localhost sources only. Stream localhost tracks through the private relay and keep WebView's `media-src 'none'` policy.
- [ ] Test direct opening, Markdown references, relative paths, track changes, blocked remote entries and HLS detection. Document a sample playlist in the README.

## Attachment downloads with confirmation

Let readers save a local file or a file served on localhost after confirming the source and choosing a destination.

- [ ] Keep downloads disabled until the host application enables them. Consider `[Download report](files/report.pdf "download")` for explicit download links. Preserve ordinary link behavior.
- [ ] On click, resolve the address in Java, apply the existing local file and localhost rules, and check `ResourcePolicy` with `Kind.DOWNLOAD`. Keep WebView's policy unchanged.
- [ ] Show a JavaFX confirmation dialog with the file name, resolved source, a reminder to trust the source, and **Cancel** and **Download** buttons. Let the host customize the dialog.
- [ ] After **Download**, open **Save As**. Wait until the reader chooses a destination before reading the source or making any HTTP request, including a size check. Cancelling either dialog leaves files untouched.
- [ ] Stream large files to disk in Java with bounded memory, no redirects and no proxy. Show progress and **Cancel** below the preview. Show bytes received and a percentage when the total is known. Report transfers through `ResourceObserver`.
- [ ] On cancellation or failure, stop the transfer and remove partial data without damaging an existing destination file. On success, offer **Show in folder**. Never open or execute the file automatically.
- [ ] Test both cancellation points, policy refusals, zero requests before approval, large and unknown-size transfers, progress and partial-file cleanup. Document the flow in the README.

## Markdown extensions to consider

Consider supporting the following features while preserving offline rendering and Java-controlled resource loading.

- Inline and display mathematics using LaTeX syntax
- Syntax highlighting for fenced code blocks
- Wiki links to documents and headings
- Collapsible sections
- Automatic tables of contents and a document outline
- Highlighting, superscripts, subscripts, keyboard shortcuts, emoji and underlining
- Definition lists
- Charts and graphs
- Inclusion of other Markdown documents or selected sections
- Image sizing, alignment, captions, galleries and a fullscreen viewer
- YAML front matter and document metadata
- Tabbed content
- Citations and bibliographies
- Embedded PDF previews
- Additional diagram and notation formats such as PlantUML, Graphviz/DOT, D2, Pikchr, ABC and chemical notation

Consider an extension API so hosting applications can enable, disable or register extensions.
