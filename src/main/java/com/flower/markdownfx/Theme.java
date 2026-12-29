package com.flower.markdownfx;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** The look of the preview: the style sheets of IntelliJ IDEA's Markdown preview. */
public enum Theme {
  LIGHT("default.css"),
  DARK("darcula.css");

  private final String file;
  private volatile String css = "";

  Theme(String file) {
    this.file = file;
  }

  /** The style sheet, read once. */
  public String css() {
    String read = css;
    if (read.isEmpty()) {
      read = read(file);
      css = read;
    }
    return read;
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
