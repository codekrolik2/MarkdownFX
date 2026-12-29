package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MediaPacingTest {
  private static final long MB = 1L << 20;
  private static final MediaPacing.Settings SETTINGS = MediaPacing.Settings.DEFAULT;

  /** A player at {@code position} of {@code duration} seconds. */
  private record Player(double position, double duration, boolean paused, boolean stalled)
      implements MediaPacing.Player {}

  private static Player playing(double position, double duration) {
    return new Player(position, duration, false, false);
  }

  @Test
  void eachResponseStartsWithABurst() {
    // 1 MB/s media, an hour long: three minutes of it, 180 MB, but at most the 64 MB limit
    long total = 3600 * MB;
    assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, playing(0, 3600), total, 0, 63 * MB));
    assertTrue(MediaPacing.pace(SETTINGS, playing(0, 3600), total, 0, 64 * MB) instanceof MediaPacing.Paced);
    // A seek's response gets its own burst
    assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, playing(1800, 3600), total, 1800 * MB, MB));
  }

  @Test
  void theBurstHasAnUpperLimitHoweverHighTheBitrate() {
    // 50 Mbit/s: three minutes would be over a gigabyte
    long rate = 50_000_000L / 8;
    long total = rate * 3600;
    MediaPacing.Settings small = SETTINGS.withBufferLimit(16 * MB);
    assertEquals(MediaPacing.NOW, MediaPacing.pace(small, playing(0, 3600), total, 0, 16 * MB - 1));
    MediaPacing.Pace after = MediaPacing.pace(small, playing(0, 3600), total, 0, 16 * MB);
    assertTrue(after instanceof MediaPacing.Paced, String.valueOf(after));
    assertEquals(1.25 * rate, ((MediaPacing.Paced) after).bytesPerSecond(), 1);
    // The lead has the same limit
    assertTrue(MediaPacing.pace(small, playing(1, 3600), total, 0, 16 * MB + rate)
        instanceof MediaPacing.Paced);
  }

  @Test
  void theLeadIsKeptAheadOfThePosition() {
    long total = 3600 * MB;
    MediaPacing.Settings settings = SETTINGS.withBufferLimit(256 * MB);
    // 200 MB sent, played to 100 s: 100 MB ahead, less than the 120 s lead
    assertEquals(MediaPacing.NOW, MediaPacing.pace(settings, playing(100, 3600), total, 0, 200 * MB));
    // Played to 50 s: 150 MB ahead, more than the lead: a little faster than it plays
    MediaPacing.Pace pace = MediaPacing.pace(settings, playing(50, 3600), total, 0, 200 * MB);
    assertEquals(1.25 * MB, ((MediaPacing.Paced) pace).bytesPerSecond(), 1);
  }

  @Test
  void pausedBeyondTheLeadNothingIsSentUnlessHoldingIsOff() {
    long total = 3600 * MB;
    Player paused = new Player(10, 3600, true, false);
    assertEquals(MediaPacing.HOLD, MediaPacing.pace(SETTINGS, paused, total, 0, 200 * MB));
    // Within the lead, paused or not, it's sent
    assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, new Player(190, 3600, true, false), total, 0, 200 * MB));
    MediaPacing.Settings trickle = new MediaPacing.Settings(32 * MB, 64 * MB, 180, 120, 1.25, 2 * MB, false);
    assertEquals(MB, ((MediaPacing.Paced) MediaPacing.pace(trickle, paused, total, 0, 200 * MB)).bytesPerSecond(), 1);
  }

  @Test
  void aStalledPlayerIsNeverHeldBack() {
    long total = 3600 * MB;
    assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, new Player(10, 3600, false, true), total, 0, 500 * MB));
    assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, new Player(10, 3600, true, true), total, 0, 500 * MB));
  }

  @Test
  void withoutALengthOrDurationItNeverWaitsForThem() {
    // Neither known: the burst, then the fallback rate, never held while it isn't paused
    for (long total : new long[] {-1, 100 * MB}) {
      for (double duration : new double[] {Double.NaN, Double.POSITIVE_INFINITY, 0}) {
        if (total > 0 && duration > 0 && !Double.isInfinite(duration)) {
          continue;
        }
        Player player = new Player(Double.NaN, duration, false, false);
        assertEquals(MediaPacing.NOW, MediaPacing.pace(SETTINGS, player, total, 0, MB));
        MediaPacing.Pace after = MediaPacing.pace(SETTINGS, player, total, 0, 40 * MB);
        assertEquals(2.0 * MB, ((MediaPacing.Paced) after).bytesPerSecond(), 1, total + " " + duration);
      }
    }
    // Before playback starts: not paused, so never held
    assertTrue(MediaPacing.pace(SETTINGS, new Player(Double.NaN, Double.NaN, false, false), -1, 0, 40 * MB)
        instanceof MediaPacing.Paced);
  }

  @Test
  void theRateIsTheLengthOverTheDuration() {
    assertEquals(176_400, MediaPacing.byteRate(176_400L * 600, 600), 0.001);
    assertEquals(-1, MediaPacing.byteRate(-1, 600), 0);
    assertEquals(-1, MediaPacing.byteRate(1000, Double.NaN), 0);
    assertEquals(-1, MediaPacing.byteRate(1000, Double.POSITIVE_INFINITY), 0);
  }
}
