package com.flower.markdownfx;

import java.net.URI;
import javax.annotation.Nullable;

/** What MarkdownView says to its page, and what the page says back: text only, with no Java object in the page. */
final class PageText {
  private PageText() {}

  /** What a link click says through {@code alert()}. */
  static final String OPEN = "markdownfx:open:";

  /**
   * The link a message from the page asks to open, made absolute against {@code base}, or null if it isn't such a
   * message, or no link anyone could follow.
   */
  static @Nullable URI linkTarget(@Nullable String message, @Nullable URI base) {
    if (message == null || !message.startsWith(OPEN)) {
      return null;
    }
    URI written = LocalAddresses.parse(message.substring(OPEN.length()).strip());
    if (written == null || written.toString().isEmpty()) {
      return null;
    }
    if (written.isAbsolute()) {
      return written;
    }
    return base == null ? null : LocalAddresses.resolveLink(message.substring(OPEN.length()).strip(), base);
  }

  /** {@code text} as a JavaScript string. */
  static String js(String text) {
    StringBuilder quoted = new StringBuilder(text.length() + 16).append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> quoted.append("\\\"");
        case '\\' -> quoted.append("\\\\");
        case '\n' -> quoted.append("\\n");
        case '\r' -> quoted.append("\\r");
        case '\t' -> quoted.append("\\t");
        case '<' -> quoted.append("\\u003c");
        case '\u2028' -> quoted.append("\\u2028");
        case '\u2029' -> quoted.append("\\u2029");
        default -> {
          if (c < 0x20) {
            quoted.append(String.format("\\u%04x", (int) c));
          } else {
            quoted.append(c);
          }
        }
      }
    }
    return quoted.append('"').toString();
  }

  /** What's shown when {@code uri} isn't loaded. */
  static String failed(URI uri, String reason) {
    return "> [!CAUTION]\n> **Not loaded:** `" + uri.toString().replace("`", "'") + "`\n>\n> "
        + reason.replace("\n", " ") + "\n";
  }
}
