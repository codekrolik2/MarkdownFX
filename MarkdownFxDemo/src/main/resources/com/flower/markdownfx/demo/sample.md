# MarkdownFx

A JavaFX view of **Markdown**, styled as GitHub shows it. Type on the left; the right follows the caret.

## Contents

- [Text](#text)
- [Lists](#lists)
- [Tables](#tables)
- [Code](#code)
- [Alerts and footnotes](#alerts-and-footnotes)
- [Diagrams](#diagrams)
- [Local only](#local-only)

## Text

*Emphasis*, **strong**, ~~strikethrough~~, `code`, and links: [OpenJFX](https://openjfx.io), or just
https://github.com/commonmark/commonmark-java. Links open in your browser.

> A quote, which can go on
> over several lines.

HTML is shown as text, not run: <b>this isn't bold</b>.

## Lists

1. First
2. Second
   - nested
   - and more

- [x] Tables
- [x] Task lists
- [ ] Your idea here

## Tables

| Theme | Style sheet  |
|-------|--------------|
| Light | default.css  |
| Dark  | darcula.css  |

## Code

```java
MarkdownView view = new MarkdownView("# Hello");
view.setOnLinkClicked(uri -> getHostServices().showDocument(uri.toString()));
```

## Alerts and footnotes

> [!NOTE]
> Parsed by commonmark-java[^parser], styled by IntelliJ IDEA's preview.

> [!WARNING]
> HTML in the Markdown is shown as text.

[^parser]: https://github.com/commonmark/commonmark-java

## Diagrams

```mermaid
flowchart LR
  A[Markdown] --> B{commonmark}
  B -->|HTML| C[WebView]
  B -->|mermaid fence| D((Mermaid))
  D -->|SVG| C
```

```mermaid
sequenceDiagram
  Editor->>View: markdown
  View->>Mermaid: render, after typing pauses
  Mermaid-->>View: svg, cached
```

Untick **Diagrams** to see their source.

## Local only

Images come from local files and localhost, and from nowhere else:

![A remote image](https://example.com/pixel.png)

Open a file to see its images, or a Markdown page on localhost with **Open URL**.

---

Back to [the top](#markdownfx).
