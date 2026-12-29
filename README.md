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
- **Images and media:** images come from local files and localhost. An image-style link to `.mp4`, `.mp3`, `.m4a` or `.wav` becomes a player.
- **Updates:** the page is loaded once, and changes replace its body, keeping the scroll.
- **Links** never navigate the view. Those to an anchor in the page scroll to it, and the others go to `onLinkClicked`.
- **`MarkdownRenderer`** gives the HTML, or a whole page, without JavaFX. **`LocalSource`** reads Markdown from a file or localhost, without JavaFX.

It's made for local use only: nothing from the network, and from local files and localhost only Markdown, images and media. No script is ever loaded, from anywhere. How that's enforced is in [LOCAL-ONLY.md](LOCAL-ONLY.md).

## Build

Needs JDK 17 and Gradle 8.14. Error Prone and NullAway check the code.

```sh
gradle build
gradle :MarkdownFxDemo:run    # an editor with the preview beside it, and Open URL for localhost
```

## License

Apache 2.0. Adapted from the Markdown plugin of IntelliJ IDEA Community Edition 2019.3.5: see [NOTICE](NOTICE).
