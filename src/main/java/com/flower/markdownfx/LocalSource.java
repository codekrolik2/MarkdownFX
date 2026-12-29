package com.flower.markdownfx;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.annotation.Nullable;

/**
 * Reads Markdown from a local file, or over http or https from localhost, and nowhere else. See LOCAL-ONLY.md.
 *
 * <p>For http and https the host must be {@code localhost}, {@code 127.x.x.x} or {@code [::1]}, and resolve only to
 * loopback addresses. Redirects aren't followed, no proxy is used, and only {@code text/markdown}, {@code
 * text/x-markdown} and {@code text/plain} are taken. At most {@link #MAX_BYTES}.
 */
public final class LocalSource {
  private LocalSource() {}

  /** The most that's read: 5 MB. */
  public static final int MAX_BYTES = 5 * 1024 * 1024;

  static final Set<String> TYPES = Set.of("text/markdown", "text/x-markdown", "text/plain");

  /** The Markdown, and where relative addresses in it are. */
  public record Loaded(String markdown, URI base) {}

  private static final ExecutorService READERS =
      Executors.newCachedThreadPool(
          task -> {
            Thread thread = new Thread(task, "markdownfx-reader");
            thread.setDaemon(true);
            return thread;
          });

  private static final HttpClient HTTP =
      HttpClient.newBuilder()
          .followRedirects(HttpClient.Redirect.NEVER)
          .proxy(HttpClient.Builder.NO_PROXY)
          .connectTimeout(Duration.ofSeconds(10))
          .executor(READERS)
          .build();

  /**
   * Reads {@code uri} in the background. Fails with an {@link IllegalArgumentException} saying why, if it may not be
   * read, or with an {@link IOException}.
   */
  public static CompletableFuture<Loaded> read(URI uri) {
    try {
      check(uri);
    } catch (IllegalArgumentException e) {
      return CompletableFuture.failedFuture(e);
    }
    if (LocalAddresses.lower(uri.getScheme()).equals("file")) {
      return CompletableFuture.supplyAsync(() -> readFile(uri), READERS);
    }
    return CompletableFuture.runAsync(() -> resolvesToLoopback(uri), READERS)
        .thenCompose(nothing -> readHttp(uri));
  }

  /** Refuses with the reason, if {@code uri} may not be read. */
  static void check(URI uri) {
    if (!uri.isAbsolute()) {
      throw new IllegalArgumentException(uri + " isn't absolute");
    }
    String scheme = LocalAddresses.lower(uri.getScheme());
    if (!scheme.equals("file") && !scheme.equals("http") && !scheme.equals("https")) {
      throw new IllegalArgumentException(uri + ": only file, http and https are read");
    }
    if (scheme.equals("file") && !LocalAddresses.isLocalFile(uri)) {
      throw new IllegalArgumentException(uri + ": only files on this machine are read");
    }
    if (!scheme.equals("file") && uri.getRawUserInfo() != null) {
      throw new IllegalArgumentException(uri + ": addresses with a user name aren't read");
    }
    if (!LocalAddresses.isReadable(uri)) {
      throw new IllegalArgumentException(uri + ": only localhost, 127.x.x.x and [::1] are read");
    }
  }

  private static void resolvesToLoopback(URI uri) {
    String host = uri.getHost();
    String bare = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
    try {
      InetAddress[] addresses = InetAddress.getAllByName(bare);
      for (InetAddress address : addresses) {
        if (!address.isLoopbackAddress()) {
          throw new IllegalArgumentException(uri + ": " + host + " is also " + address.getHostAddress() + ", not this machine");
        }
      }
    } catch (UnknownHostException e) {
      throw new IllegalArgumentException(uri + ": " + host + " isn't known", e);
    }
  }

  private static Loaded readFile(URI uri) {
    Path path = Path.of(URI.create("file://" + uri.getRawPath()));
    try {
      if (!Files.isRegularFile(path)) {
        throw new IllegalArgumentException(uri + " isn't a file");
      }
      if (Files.size(path) > MAX_BYTES) {
        throw new IllegalArgumentException(uri + " is larger than " + MAX_BYTES / 1024 / 1024 + " MB");
      }
      Path parent = path.toAbsolutePath().getParent();
      return new Loaded(decode(Files.readAllBytes(path), StandardCharsets.UTF_8), (parent == null ? path : parent).toUri());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static CompletableFuture<Loaded> readHttp(URI uri) {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(30))
            .header("Accept", "text/markdown, text/x-markdown;q=0.9, text/plain;q=0.8")
            .GET()
            .build();
    return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
        .thenApply(
            response -> {
              try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                  throw new IllegalArgumentException(uri + ": the server answered " + response.statusCode()
                      + (response.statusCode() / 100 == 3 ? ", a redirect, which isn't followed" : ""));
                }
                String type = response.headers().firstValue("Content-Type").orElse("");
                if (!TYPES.contains(mediaType(type))) {
                  throw new IllegalArgumentException(uri + ": it's " + (type.isEmpty() ? "of no type" : type)
                      + ", and only Markdown and plain text are read");
                }
                byte[] bytes = body.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) {
                  throw new IllegalArgumentException(uri + " is larger than " + MAX_BYTES / 1024 / 1024 + " MB");
                }
                return new Loaded(decode(bytes, charset(type)), uri);
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
            });
  }

  /** {@code text/markdown} of {@code text/markdown; charset=utf-8}. */
  static String mediaType(String contentType) {
    int semicolon = contentType.indexOf(';');
    return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).strip().toLowerCase(Locale.ROOT);
  }

  /** The charset the content type names, or UTF-8. */
  static Charset charset(String contentType) {
    for (String parameter : contentType.split(";", -1)) {
      String[] pair = parameter.strip().split("=", 2);
      if (pair.length == 2 && pair[0].strip().equalsIgnoreCase("charset")) {
        try {
          return Charset.forName(pair[1].strip().replace("\"", ""));
        } catch (IllegalArgumentException e) {
          return StandardCharsets.UTF_8;
        }
      }
    }
    return StandardCharsets.UTF_8;
  }

  private static String decode(byte[] bytes, Charset charset) {
    try {
      return charset.newDecoder()
          .onMalformedInput(CodingErrorAction.REPLACE)
          .onUnmappableCharacter(CodingErrorAction.REPLACE)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The reason {@code failure} gives, without the wrappers of the future. */
  public static String reason(Throwable failure) {
    Throwable cause = failure;
    while (cause instanceof CompletionException || cause instanceof ExecutionException
        || cause instanceof UncheckedIOException) {
      Throwable inner = cause.getCause();
      if (inner == null) {
        break;
      }
      cause = inner;
    }
    @Nullable String message = cause.getMessage();
    return message == null ? cause.toString() : message;
  }
}
