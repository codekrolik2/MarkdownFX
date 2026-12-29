package com.flower.markdownfx;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The look of the preview: the style sheets of IntelliJ IDEA's Markdown preview, and MarkdownFx's own for what they
 * don't style, such as alerts and footnotes.
 */
public enum Theme {
  LIGHT("default.css", "markdownfx-light.css"),
  DARK("darcula.css", "markdownfx-dark.css");

  private final String css;

  Theme(String file, String more) {
    this.css = read(file) + "\n" + read(more);
  }

  /** The style sheet, read once. */
  public String css() {
    return css;
  }

  static String read(String name) {
    try (InputStream in =
        Objects.requireNonNull(Theme.class.getResourceAsStream(name), () -> name + " is missing")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
