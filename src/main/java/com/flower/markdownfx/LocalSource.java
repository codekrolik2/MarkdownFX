package com.flower.markdownfx;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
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

  /**
   * Reads {@code uri} in the background. Fails with an {@link IllegalArgumentException} saying why, if it may not be
   * read, or with an {@link IOException}. Cancelling the future stops an http or https transfer.
   */
  public static CompletableFuture<Loaded> read(URI uri) {
    CompletableFuture<Counted> counted = read(uri, bytes -> {});
    CompletableFuture<Loaded> loaded = counted.thenApply(Counted::loaded);
    var unused = loaded.whenComplete((markdown, failure) -> {
      if (loaded.isCancelled()) {
        counted.cancel(true);
      }
    });
    return loaded;
  }

  /** What was read, and how many bytes. */
  record Counted(Loaded loaded, long bytes) {}

  /**
   * As {@link #read(URI)}, with the bytes, and {@code progress} told the bytes read so far, at most every 250 ms, for
   * http and https. Cancelling it stops the transfer.
   */
  static CompletableFuture<Counted> read(URI uri, java.util.function.LongConsumer progress) {
    try {
      check(uri);
    } catch (IllegalArgumentException e) {
      return CompletableFuture.failedFuture(e);
    }
    if (LocalAddresses.lower(uri.getScheme()).equals("file")) {
      return CompletableFuture.supplyAsync(() -> readFile(uri), LoopbackHttp.READERS);
    }
    CompletableFuture<LoopbackHttp.Fetched> transfer =
        LoopbackHttp.transfer(
                uri,
                "text/markdown, text/x-markdown;q=0.9, text/plain;q=0.8",
                TYPES,
                "Markdown and plain text",
                MAX_BYTES,
                Duration.ofSeconds(30),
                progress)
            .result();
    CompletableFuture<Counted> loaded = new CompletableFuture<>();
    var unused = transfer.whenComplete((fetched, failure) -> {
      if (fetched == null) {
        loaded.completeExceptionally(failure == null ? new IllegalStateException(uri + ": nothing read") : failure);
        return;
      }
      try {
        loaded.complete(new Counted(
            new Loaded(decode(fetched.bytes(), charset(fetched.contentType())), uri), fetched.bytes().length));
      } catch (RuntimeException e) {
        loaded.completeExceptionally(e);
      }
    });
    // A transformed future wouldn't pass a cancel on: this one stops the transfer
    var unused2 = loaded.whenComplete((markdown, failure) -> {
      if (loaded.isCancelled()) {
        transfer.cancel(true);
      }
    });
    return loaded;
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


  private static Counted readFile(URI uri) {
    Path path = Path.of(URI.create("file://" + uri.getRawPath()));
    try {
      if (!Files.isRegularFile(path)) {
        throw new IllegalArgumentException(uri + " isn't a file");
      }
      if (Files.size(path) > MAX_BYTES) {
        throw new IllegalArgumentException(uri + " is larger than " + MAX_BYTES / 1024 / 1024 + " MB");
      }
      Path parent = path.toAbsolutePath().getParent();
      byte[] bytes = Files.readAllBytes(path);
      return new Counted(
          new Loaded(decode(bytes, StandardCharsets.UTF_8), (parent == null ? path : parent).toUri()), bytes.length);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }


  /** {@code text/markdown} of {@code text/markdown; charset=utf-8}. */
  static String mediaType(String contentType) {
    return LoopbackHttp.mediaType(contentType);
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
