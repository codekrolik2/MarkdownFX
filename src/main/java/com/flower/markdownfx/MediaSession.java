package com.flower.markdownfx;

import java.io.IOException;
import java.net.URI;
import javafx.animation.PauseTransition;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.media.Media;
import javafx.scene.media.MediaException;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;
import javafx.util.Duration;
import javax.annotation.Nullable;

/**
 * One playback of one item, outside the page, on the JavaFX thread: a {@link MediaPlayer}, reading a local file
 * directly or localhost through {@link MediaRelay}. Pausing for {@code releaseAfterPause} lets go of the player and
 * everything it holds, its temporary file included; playing again resumes where it was, in the same playback. {@link
 * #end} lets go of everything for good.
 */
final class MediaSession implements MediaPacing.Player {
  /** What the pane shows. */
  enum State {
    LOADING,
    PLAYING,
    PAUSED,
    ENDED,
    FAILED
  }

  /** The view's side. */
  interface Host {
    void tell(ResourceEvent event);

    /** The playback ended by itself: played to the end, or failed. */
    void ended(MediaSession session);
  }

  final MarkdownRenderer.MediaItem item;
  final long playback = LocalhostImages.nextId();
  private final Host host;
  private final MediaPacing.Settings settings;
  private final java.time.Duration stallTimeout;
  private final @Nullable Duration releaseAfterPause;
  private final MediaView view = new MediaView();
  private @Nullable MediaPlayer player;
  private @Nullable MediaRelay.Ticket ticket;
  private @Nullable PauseTransition releaseTimer;
  private boolean released;
  private boolean over;
  private boolean toldStarted;
  private double saved;
  private double volume = 1;
  private boolean muted;

  private volatile double position = Double.NaN;
  private volatile double length = Double.NaN;
  private volatile boolean paused;
  private volatile boolean stalled;

  private final ReadOnlyObjectWrapper<State> state = new ReadOnlyObjectWrapper<>(State.LOADING);
  private final ReadOnlyDoubleWrapper time = new ReadOnlyDoubleWrapper();
  private final ReadOnlyDoubleWrapper duration = new ReadOnlyDoubleWrapper(Double.NaN);
  private final ReadOnlyStringWrapper message = new ReadOnlyStringWrapper("");
  private final ObjectProperty<MediaPlayer> current = new SimpleObjectProperty<>();

  MediaSession(MarkdownRenderer.MediaItem item, Host host, MediaPacing.Settings settings,
      java.time.Duration stallTimeout, @Nullable Duration releaseAfterPause) {
    this.item = item;
    this.host = host;
    this.settings = settings;
    this.stallTimeout = stallTimeout;
    this.releaseAfterPause = releaseAfterPause;
    view.setPreserveRatio(true);
  }

  /** Starts playing. */
  void start() {
    if (item.source() == ResourceEvent.Source.LOCALHOST) {
      try {
        ticket = MediaRelay.open(item.resolved(), MarkdownRenderer.extension(item.resolved().getPath()), this,
            settings, stallTimeout, (id, phase, reason, bytes) -> host.tell(new ResourceEvent(id, playback,
                ResourceEvent.Kind.MEDIA, item.source(), item.written(), item.resolved(), phase, reason, bytes,
                java.time.Instant.now())));
      } catch (IOException e) {
        fail("the relay couldn't start: " + e.getMessage());
        return;
      }
    }
    open(0, true);
  }

  private URI address() {
    MediaRelay.Ticket relay = ticket;
    return relay != null ? relay.address() : item.resolved();
  }

  /** A new player, at {@code at} seconds, playing or not. */
  private void open(double at, boolean play) {
    MediaPlayer created;
    try {
      created = new MediaPlayer(new Media(address().toASCIIString()));
    } catch (MediaException | IllegalArgumentException | UnsupportedOperationException e) {
      fail("can't be played here: " + e.getMessage());
      return;
    }
    player = created;
    current.set(created);
    created.setVolume(volume);
    created.setMute(muted);
    created.setOnReady(() -> {
      if (player != created) {
        return;
      }
      Duration total = created.getMedia().getDuration();
      length = total == null || total.isUnknown() || total.isIndefinite() ? Double.NaN : total.toSeconds();
      duration.set(length);
      if (at > 0) {
        created.seek(Duration.seconds(at));
        time.set(at);
        position = at;
      }
      if (play) {
        created.play();
      } else {
        paused = true;
        state.set(State.PAUSED);
      }
    });
    created.currentTimeProperty().addListener((o, was, is) -> {
      if (player == created && is != null) {
        position = is.toSeconds();
        time.set(position);
      }
    });
    created.statusProperty().addListener((o, was, is) -> {
      if (player == created && is != null) {
        status(is);
      }
    });
    created.setOnError(() -> {
      if (player == created) {
        MediaException error = created.getError();
        fail("can't be played here: " + (error == null ? "unknown error" : error.getMessage()));
      }
    });
    created.setOnEndOfMedia(() -> {
      if (player == created) {
        finish(State.ENDED, "played to the end");
      }
    });
    view.setMediaPlayer(created);
  }

  private void status(MediaPlayer.Status status) {
    switch (status) {
      case PLAYING -> {
        paused = false;
        stalled = false;
        state.set(State.PLAYING);
        cancelRelease();
        if (!toldStarted) {
          toldStarted = true;
          host.tell(event(ResourceEvent.Phase.PLAYBACK_STARTED, null));
        }
      }
      case PAUSED -> {
        paused = true;
        stalled = false;
        state.set(State.PAUSED);
        scheduleRelease();
      }
      case STALLED -> stalled = true;
      default -> {
        // READY, UNKNOWN, STOPPED, HALTED, DISPOSED: handled where they're caused
      }
    }
  }

  private ResourceEvent event(ResourceEvent.Phase phase, @Nullable String reason) {
    return new ResourceEvent(playback, playback, ResourceEvent.Kind.MEDIA, item.source(), item.written(),
        item.resolved(), phase, reason, -1, java.time.Instant.now());
  }

  void play() {
    if (over) {
      return;
    }
    if (released) {
      released = false;
      state.set(State.LOADING);
      open(saved, true);
      return;
    }
    MediaPlayer playing = player;
    if (playing != null) {
      playing.play();
    }
  }

  void pause() {
    MediaPlayer playing = player;
    if (playing != null && !over) {
      paused = true;
      playing.pause();
    }
  }

  void togglePause() {
    if (state.get() == State.PLAYING) {
      pause();
    } else {
      play();
    }
  }

  void seek(double seconds) {
    if (released) {
      saved = seconds;
      time.set(seconds);
      return;
    }
    MediaPlayer playing = player;
    if (playing != null && !over) {
      playing.seek(Duration.seconds(seconds));
    }
  }

  void setVolume(double value) {
    volume = value;
    MediaPlayer playing = player;
    if (playing != null) {
      playing.setVolume(value);
    }
  }

  void setMute(boolean value) {
    muted = value;
    MediaPlayer playing = player;
    if (playing != null) {
      playing.setMute(value);
    }
  }

  double volume() {
    return volume;
  }

  boolean muted() {
    return muted;
  }

  private void scheduleRelease() {
    cancelRelease();
    if (releaseAfterPause == null || over) {
      return;
    }
    PauseTransition timer = new PauseTransition(releaseAfterPause);
    timer.setOnFinished(e -> release());
    releaseTimer = timer;
    timer.play();
  }

  private void cancelRelease() {
    PauseTransition timer = releaseTimer;
    releaseTimer = null;
    if (timer != null) {
      timer.stop();
    }
  }

  /** Lets go of the player, its connections and its temporary file, keeping the position to resume from. */
  void release() {
    MediaPlayer playing = player;
    if (over || released || playing == null) {
      return;
    }
    Duration at = playing.getCurrentTime();
    saved = at == null ? position : at.toSeconds();
    released = true;
    paused = true;
    // The relay's streams first: disposing waits for the player's reader, which may be waiting on the relay
    MediaRelay.Ticket relay = ticket;
    if (relay != null) {
      relay.closeStreams();
    }
    disposePlayer();
    state.set(State.PAUSED);
  }

  private void disposePlayer() {
    MediaPlayer playing = player;
    player = null;
    current.set(null);
    view.setMediaPlayer(null);
    if (playing != null) {
      playing.dispose();
    }
  }

  private void fail(String reason) {
    message.set(reason);
    finish(State.FAILED, reason);
  }

  private void finish(State how, String reason) {
    if (over) {
      return;
    }
    end(reason);
    state.set(how);
    host.ended(this);
  }

  /** Ends the playback for good, letting go of everything; {@code reason} is told. */
  void end(String reason) {
    if (over) {
      return;
    }
    over = true;
    cancelRelease();
    // The relay first: disposing waits for the player's reader, which may be waiting on the relay
    MediaRelay.Ticket relay = ticket;
    ticket = null;
    if (relay != null) {
      relay.revoke();
    }
    disposePlayer();
    if (state.get() != State.FAILED) {
      state.set(State.ENDED);
    }
    host.tell(event(ResourceEvent.Phase.PLAYBACK_ENDED, reason));
  }

  MarkdownRenderer.MediaItem item() {
    return item;
  }

  boolean isOver() {
    return over;
  }

  boolean isReleased() {
    return released;
  }

  MediaView view() {
    return view;
  }

  @Nullable MediaPlayer player() {
    return player;
  }

  @Nullable MediaRelay.Ticket ticket() {
    return ticket;
  }

  ReadOnlyObjectProperty<State> stateProperty() {
    return state.getReadOnlyProperty();
  }

  ReadOnlyDoubleProperty timeProperty() {
    return time.getReadOnlyProperty();
  }

  ReadOnlyDoubleProperty durationProperty() {
    return duration.getReadOnlyProperty();
  }

  ReadOnlyStringProperty messageProperty() {
    return message.getReadOnlyProperty();
  }

  ReadOnlyObjectProperty<MediaPlayer> playerProperty() {
    return current;
  }

  @Override
  public double position() {
    return position;
  }

  @Override
  public double duration() {
    return length;
  }

  @Override
  public boolean paused() {
    return paused;
  }

  @Override
  public boolean stalled() {
    return stalled;
  }
}
