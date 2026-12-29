package com.flower.markdownfx;

/**
 * How fast {@link MediaRelay} passes localhost media to the player: measured in the media spikes (see LOCAL-ONLY.md).
 * JavaFX's media engine copies everything it's given into a temporary file, as fast as it's given, playing or paused.
 * So each response starts with a burst, enough to start playing at once, then keeps a lead of media ahead of the
 * playback position, and beyond that is paced a little faster than the media plays. That ties the temporary file's
 * growth to playback rather than to the connection's speed; it doesn't bound it: an hour played is about an hour kept,
 * until the player is let go of.
 *
 * <p>Never a byte window or a hard cap on what's sent, both of which end playback early; and whenever the player says
 * it's waiting for data, nothing is held back.
 */
final class MediaPacing {
  private MediaPacing() {}

  /**
   * @param minBurst sent at once at the start of each response, at least: the spike's 32 MB
   * @param bufferLimit the most sent at once, as burst or lead, however high the bitrate
   * @param burstSeconds media sent at once at the start of each response, within the two above
   * @param leadSeconds media kept ahead of the playback position, at most {@code bufferLimit}
   * @param playingRate beyond the lead, while playing: this many times the media's own rate
   * @param fallbackBytesPerSecond beyond the burst, while the media's rate isn't known
   * @param holdWhilePaused while paused beyond the lead, send nothing; otherwise as if playing at 1×
   */
  record Settings(
      long minBurst,
      long bufferLimit,
      double burstSeconds,
      double leadSeconds,
      double playingRate,
      long fallbackBytesPerSecond,
      boolean holdWhilePaused) {
    static final Settings DEFAULT =
        new Settings(32L << 20, 64L << 20, 180, 120, 1.25, 2L << 20, true);

    Settings withBufferLimit(long limit) {
      return new Settings(
          Math.min(minBurst, limit), limit, burstSeconds, leadSeconds, playingRate, fallbackBytesPerSecond,
          holdWhilePaused);
    }
  }

  /** What the player says, read on any thread. Positions and durations in seconds; NaN if not known. */
  interface Player {
    double position();

    double duration();

    /** Paused by the user: not merely not started yet. */
    boolean paused();

    /** Waiting for data it hasn't got. */
    boolean stalled();
  }

  /** Send now; or wait {@code nanosPerByte} for each byte sent; or send nothing for now. */
  sealed interface Pace {}

  record Now() implements Pace {}

  record Paced(double bytesPerSecond) implements Pace {}

  record Hold() implements Pace {}

  static final Pace NOW = new Now();
  static final Pace HOLD = new Hold();

  /** The media's bytes per second, or -1 if its length or duration isn't known. */
  static double byteRate(long totalBytes, double durationSeconds) {
    if (totalBytes <= 0 || !(durationSeconds > 0) || Double.isInfinite(durationSeconds)) {
      return -1;
    }
    return totalBytes / durationSeconds;
  }

  /**
   * How to send the next bytes of a response that started at byte {@code start} of the media and has sent {@code
   * sent}, of media of {@code totalBytes} (-1 if not known).
   */
  static Pace pace(Settings settings, Player player, long totalBytes, long start, long sent) {
    double rate = byteRate(totalBytes, player.duration());
    long burst =
        rate > 0
            ? Math.max(settings.minBurst(), (long) (settings.burstSeconds() * rate))
            : settings.minBurst();
    if (sent < Math.min(burst, settings.bufferLimit())) {
      return NOW;
    }
    if (player.stalled()) {
      // Waiting for data: never held back, whatever the estimate says (variable bitrates, seeks)
      return NOW;
    }
    if (rate > 0) {
      double lead = Math.min(settings.leadSeconds() * rate, (double) settings.bufferLimit());
      double position = player.position();
      double ahead = start + sent - (Double.isNaN(position) ? 0 : position * rate);
      if (ahead < lead) {
        return NOW;
      }
      if (player.paused()) {
        return settings.holdWhilePaused() ? HOLD : new Paced(rate);
      }
      return new Paced(settings.playingRate() * rate);
    }
    if (player.paused()) {
      return settings.holdWhilePaused() ? HOLD : new Paced(settings.fallbackBytesPerSecond());
    }
    return new Paced(settings.fallbackBytesPerSecond());
  }
}
