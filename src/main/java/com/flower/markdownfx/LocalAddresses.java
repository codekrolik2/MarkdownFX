package com.flower.markdownfx;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * Which addresses MarkdownFx may use: local files, and localhost. See LOCAL-ONLY.md.
 *
 * <p>Two sets of hosts: the page may only load from {@code localhost} and {@code 127.0.0.1}, as its content security
 * policy can name no others, while {@link LocalSource} may read from any loopback address.
 */
final class LocalAddresses {
  private LocalAddresses() {}

  /** Hosts the page's policy allows images and media from. */
  static final Set<String> PAGE_HOSTS = Set.of("localhost", "127.0.0.1");

  private static final Pattern LOOPBACK_V4 =
      Pattern.compile("127\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)");

  private static final Set<String> LOOPBACK_V6 = Set.of("[::1]", "::1", "[0:0:0:0:0:0:0:1]", "0:0:0:0:0:0:0:1");

  /** Where something on the page comes from. */
  enum Kind {
    FILE,
    LOCALHOST,
    DATA
  }

  record Target(Kind kind, URI uri) {}

  /**
   * Where {@code address}, as written in the Markdown, would load from, resolved against {@code base}, or null if the
   * page may not load it. Refused: anything with a backslash or starting with {@code //}, which WebKit could make into
   * a host; {@code file:} with a host, which Java fetches by FTP; and http or https other than on {@link #PAGE_HOSTS}.
   */
  static @Nullable Target pageTarget(String address, @Nullable URI base) {
    String written = address.strip();
    if (written.isEmpty() || written.indexOf('\\') >= 0 || written.startsWith("//")) {
      return null;
    }
    if (written.regionMatches(true, 0, "data:", 0, 5)) {
      String type = written.substring(5).toLowerCase(Locale.ROOT);
      return type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/")
          ? new Target(Kind.DATA, URI.create("data:,"))
          : null;
    }
    URI uri = parse(written);
    if (uri == null) {
      return null;
    }
    if (!uri.isAbsolute()) {
      if (base == null || !isBase(base) || uri.getRawAuthority() != null) {
        return null;
      }
      uri = base.resolve(uri);
    }
    String scheme = lower(uri.getScheme());
    if (scheme.equals("file")) {
      return isLocalFile(uri) ? new Target(Kind.FILE, uri) : null;
    }
    if ((scheme.equals("http") || scheme.equals("https")) && uri.getRawUserInfo() == null) {
      return PAGE_HOSTS.contains(lower(uri.getHost())) ? new Target(Kind.LOCALHOST, uri) : null;
    }
    return null;
  }

  /** The URI of {@code written}, with spaces allowed, or null. */
  /**
   * A relative link, as written, made absolute against {@code base}, a checked base; null if it isn't a plain relative
   * address. Spaces become {@code %20}, and what's percent-encoded already stays as it is. As RFC 3986 says, and
   * unlike {@link URI#resolve}, a link that's only a query keeps the base's path: {@code ?part=2} on {@code
   * /docs/start.md} is {@code /docs/start.md?part=2}. Its query and fragment are kept.
   */
  static @Nullable URI resolveLink(String written, URI base) {
    if (written.isEmpty() || written.indexOf('\\') >= 0 || written.startsWith("//") || !isBase(base)) {
      return null;
    }
    URI link = parse(written);
    if (link == null || link.isAbsolute() || link.getRawAuthority() != null) {
      return null;
    }
    String path = link.getRawPath();
    if (path == null || path.isEmpty()) {
      // Only a query, or only a fragment: the base, with them in place of its own
      String document = base.toString();
      int cut = document.indexOf('#');
      document = cut < 0 ? document : document.substring(0, cut);
      String query = link.getRawQuery();
      if (query != null) {
        cut = document.indexOf('?');
        document = (cut < 0 ? document : document.substring(0, cut)) + "?" + query;
      }
      String fragment = link.getRawFragment();
      return URI.create(fragment == null ? document : document + "#" + fragment);
    }
    URI resolved = base.resolve(link);
    // URI.resolve drops a file: base's empty authority, giving file:/path: keep the file:///path the base had
    if ("file".equalsIgnoreCase(resolved.getScheme()) && resolved.getRawAuthority() == null) {
      String query = resolved.getRawQuery();
      String fragment = resolved.getRawFragment();
      return URI.create("file://" + resolved.getRawPath() + (query == null ? "" : "?" + query)
          + (fragment == null ? "" : "#" + fragment));
    }
    return resolved;
  }

  static @Nullable URI parse(String written) {
    try {
      return new URI(written.replace(" ", "%20"));
    } catch (URISyntaxException e) {
      return null;
    }
  }

  /** {@code file:} without a host, or with {@code localhost}, and not a network share's path. */
  static boolean isLocalFile(URI uri) {
    if (!lower(uri.getScheme()).equals("file") || uri.isOpaque()) {
      return false;
    }
    String authority = uri.getRawAuthority();
    if (authority != null && !authority.isEmpty() && !authority.equalsIgnoreCase("localhost")) {
      return false;
    }
    String path = uri.getPath();
    return path != null && path.startsWith("/") && !path.startsWith("//") && path.indexOf('\\') < 0;
  }

  /** A loopback host as written in a URI: localhost, 127.x.x.x or ::1. */
  static boolean isLoopbackHost(@Nullable String host) {
    String written = lower(host);
    return written.equals("localhost") || LOOPBACK_V4.matcher(written).matches() || LOOPBACK_V6.contains(written);
  }

  /** What {@link LocalSource} may read: a local file, or http or https on a loopback host, without user info. */
  static boolean isReadable(URI uri) {
    String scheme = lower(uri.getScheme());
    if (scheme.equals("file")) {
      return isLocalFile(uri);
    }
    return (scheme.equals("http") || scheme.equals("https"))
        && !uri.isOpaque()
        && uri.getRawUserInfo() == null
        && isLoopbackHost(uri.getHost());
  }

  /** What may be a base for relative addresses: the same as what may be read. */
  static boolean isBase(URI uri) {
    return uri.isAbsolute() && isReadable(uri);
  }

  static String lower(@Nullable String text) {
    return text == null ? "" : text.toLowerCase(Locale.ROOT);
  }
}
