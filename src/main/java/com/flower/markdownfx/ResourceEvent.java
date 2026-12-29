package com.flower.markdownfx;

import java.net.URI;
import java.time.Instant;
import javax.annotation.Nullable;

/**
 * Something that happened to a resource a {@link MarkdownView} was asked for: see {@link
 * MarkdownView#setResourceObserver}. Every event of one acquisition has the same {@code id}.
 *
 * @param id the same for every event of one acquisition: refused, a cache hit, or a transfer; or of one playback
 * @param playback the playback a media transfer serves, or that the event is about; 0 if none. A playback's own
 *     events have {@code id == playback}; each transfer it causes (the first request, and one for each seek) has its
 *     own {@code id} and this {@code playback}
 * @param kind what it is for
 * @param source where it is
 * @param written the address as the Markdown has it; null for {@link MarkdownView#load}
 * @param resolved the address once resolved against the base; null if it couldn't be
 * @param phase what happened
 * @param reason why, for {@link Phase#REFUSED}, {@link Phase#FAILED} and {@link Phase#PLAYBACK_ENDED}
 * @param bytes bytes read so far, or in all for {@link Phase#COMPLETED} and {@link Phase#CACHE_HIT}; -1 if not known
 * @param at when
 */
public record ResourceEvent(
    long id,
    long playback,
    Kind kind,
    Source source,
    @Nullable String written,
    @Nullable URI resolved,
    Phase phase,
    @Nullable String reason,
    long bytes,
    Instant at) {

  /** What a resource is for. */
  public enum Kind {
    /** A document, read by {@link MarkdownView#load}. */
    MARKDOWN,
    /** An image in the document. */
    IMAGE,
    /** Audio or video in the document, played outside the page. */
    MEDIA
  }

  /** Where a resource is. */
  public enum Source {
    /** A file on this machine. */
    FILE,
    /** {@code http} or {@code https} on localhost. */
    LOCALHOST,
    /** A {@code data:} address in the Markdown itself. */
    DATA,
    /** Anywhere else: always refused. */
    OTHER
  }

  /**
   * What happened. {@link #REFUSED}, {@link #CACHE_HIT}, and a transfer's {@link #STARTED}, {@link #PROGRESS} and then
   * one of {@link #COMPLETED}, {@link #FAILED} or {@link #CANCELLED}, are about getting it. {@link #PLAYBACK_STARTED}
   * and then {@link #PLAYBACK_ENDED} are about playing media: a transfer can complete long before playback ends, or
   * playback be stopped before a transfer completes.
   */
  public enum Phase {
    /** Not allowed, by MarkdownFx's rules or the application's {@link ResourcePolicy}: nothing was read. */
    REFUSED,
    /** Already had: nothing was read now. */
    CACHE_HIT,
    /** A transfer began. */
    STARTED,
    /** Bytes read so far, at most a few times a second, for longer transfers. */
    PROGRESS,
    /** The transfer finished, and what was read was accepted. */
    COMPLETED,
    /** The transfer failed, or what was read wasn't accepted. */
    FAILED,
    /** The transfer was stopped: superseded, refreshed or disposed. */
    CANCELLED,
    /** Media began playing. Not the end of anything: {@link #PLAYBACK_ENDED} follows. */
    PLAYBACK_STARTED,
    /**
     * A playback ended: played to the end, stopped, failed, refused, or its document or view went. The reason says
     * which. Pausing, and letting go of the player after a long pause, don't end it.
     */
    PLAYBACK_ENDED;

    /** Whether nothing more of an acquisition or playback follows this. */
    public boolean isFinal() {
      return this != STARTED && this != PROGRESS && this != PLAYBACK_STARTED;
    }
  }
}
