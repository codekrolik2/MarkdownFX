# MarkdownFx

A JavaFX control that shows Markdown as GitHub does: `MarkdownView`, a `WebView` with the style sheets of IntelliJ IDEA's Markdown preview, light and dark. Parsed by [commonmark-java](https://github.com/commonmark/commonmark-java), with GitHub's tables, strikethrough, task lists, autolinks, footnotes and alerts (`> [!NOTE]`), and ids on headings.

```java
MarkdownView view = new MarkdownView("# Hello");
view.setBaseUri(file.getParent().toUri());   // for relative images and links
view.setTheme(Theme.DARK);
view.setOnLinkClicked(uri -> getHostServices().showDocument(uri.toString()));
view.markdownProperty().bind(editor.textProperty());
view.scrollToLine(caretLine);                // the block that line of the Markdown is in
```

- The view keeps its scroll when the Markdown changes.
- Links never navigate the view: those to an anchor in the page scroll to it, and the others go to `onLinkClicked`.
- HTML in the Markdown is shown as text, not run. Links and images that aren't http, https, mailto or relative get no target. The page has a content security policy that loads only inline styles, data fonts and images, and runs no scripts of its own.
- `MarkdownRenderer` gives the HTML, or the whole page, without JavaFX.

## Build

Needs JDK 17 and Gradle 8.14. Error Prone and NullAway check the code.

```sh
gradle build
gradle :MarkdownFxDemo:run    # an editor with the preview beside it
```

## License

Apache 2.0. Adapted from the Markdown plugin of IntelliJ IDEA Community Edition 2019.3.5: see [NOTICE](NOTICE).
