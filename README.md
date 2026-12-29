# MarkdownFx

A JavaFX control that shows Markdown as GitHub does, for local use only: `MarkdownView`, a `WebView` with the style sheets of IntelliJ IDEA's Markdown preview, light and dark. Parsed by [commonmark-java](https://github.com/commonmark/commonmark-java), with GitHub's tables, strikethrough, task lists, autolinks, footnotes and alerts (`> [!NOTE]`), and ids on headings.

A preview beside an editor:

```java
MarkdownView view = new MarkdownView();
view.setBaseUri(file.getParent().toUri());   // a local folder, or localhost, for relative images and links
view.setTheme(Theme.DARK);
view.setOnLinkClicked(uri -> getHostServices().showDocument(uri.toString()));
view.markdownProperty().bind(editor.textProperty());
view.scrollToLine(caretLine);                // the block that line of the Markdown is in
```

A viewer for documents read from a local file or localhost, and nothing else:

```java
MarkdownView view = new MarkdownView();
view.setOnLinkClicked(uri -> view.load(uri));
view.load(URI.create("http://localhost:8080/notes.md"))   // sets markdown and baseUri
    .exceptionally(failure -> null);                       // the reason is shown in the view as well
```

`load` sets `markdown` and `baseUri` itself, so it can't be used while either is bound. A later `load` cancels an earlier one.

- **Diagrams:** ```` ```mermaid ```` fences are drawn by [Mermaid](https://mermaid.js.org) 13, bundled in the jar, while `mermaidEnabled`, which it is by default. They're drawn after typing pauses, and kept until they change.
- **Images:** from local files and localhost, read by Java and put in as `data:`. Localhost images arrive in the background, at most four downloads at once, each address once, and kept per view; `refreshImages()` reads them again.
- **Media:** an image-style link to `.mp4`, `.m4v`, `.mp3`, `.m4a`, `.wav` or `.aiff` shows as a play button. Clicking it, or Enter or Space on it, plays it in a JavaFX player under the preview, never in the page: compact controls for audio, a resizable video with full screen, both collapsible. Local files play directly; localhost media through a private relay in Java. `mediaBufferLimit` (64 MB) caps how far delivery runs ahead of playback, and `releaseAfterPause` (5 minutes by default) lets go of a paused player and its temporary file; neither bounds the file during continuous playback, which keeps what has played until the player is let go of; `stopMedia()` stops playback. Which formats decode depends on the JavaFX build and the system's codecs.
- **`dispose()`** stops the view's downloads and empties its page for good. Closing the window doesn't: call it when the view goes.
- **`batch(...)`** changes `baseUri` and `markdown` together, so the old document is never shown against the new base. **`read(URI)`** reads a document as `load` does without showing it, for an application whose `markdown` is bound.
- **`setResourceObserver`** is told what happens to each document and image, and **`setResourcePolicy`** can refuse any of them, within what MarkdownFx allows. See [LOCAL-ONLY.md](LOCAL-ONLY.md).
- **Saving:** `getHtml()` gives a page standing alone, with the images read so far; `exportHtml()` waits for every localhost image first.
- **Updates:** the page is loaded once, and changes replace its body, keeping the scroll.
- **Links** never navigate the view. Those to an anchor in the page scroll to it, and the others go to `onLinkClicked`.
- **`MarkdownRenderer`** gives the HTML, or a whole page, without JavaFX. **`LocalSource`** reads Markdown from a file or localhost, without JavaFX.

It's made for local use only: nothing from the network, and from local files and localhost only Markdown, images and media. Java does all the reading: the WebView itself requests nothing over `http` or `https`, not even from localhost, reads no file and loads no media, and no script is ever loaded, from anywhere.

```
Local files ─────────┐
                     ├── Java validation and loading ──► WebView
Localhost services ──┘                                      │
                                                            ✕ Direct HTTP/HTTPS
```

These are restrictions inside the application, not operating-system network isolation. How they're enforced, and what's outside them, is in [LOCAL-ONLY.md](LOCAL-ONLY.md).

## Build

Needs JDK 17 and Gradle 8.14. Error Prone and NullAway check the code.

```sh
gradle build
gradle :MarkdownFxDemo:run    # an editor with the preview beside it, Open URL for localhost, and Reload
```

## License

Apache 2.0. Adapted from the Markdown plugin of IntelliJ IDEA Community Edition 2019.3.5: see [NOTICE](NOTICE).
