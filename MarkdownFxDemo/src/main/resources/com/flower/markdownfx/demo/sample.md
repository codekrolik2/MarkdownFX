# MarkdownFx

A JavaFX view of **Markdown**, styled as GitHub shows it. Type on the left; the right follows the caret.

## Contents

- [Text](#text)
- [Lists](#lists)
- [Tables](#tables)
- [Code](#code)
- [Alerts and footnotes](#alerts-and-footnotes)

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

---

Back to [the top](#markdownfx).
