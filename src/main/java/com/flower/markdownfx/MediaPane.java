package com.flower.markdownfx;

import java.util.Locale;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.MediaView;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.annotation.Nullable;

/**
 * The player under the preview: a row of controls for audio, and above it a resizable video for video. Collapsible to
 * a single short row; video can go full screen, in a window of its own, and back, playing on as it was.
 */
final class MediaPane extends VBox {
  /** The view's side. */
  interface Host {
    /** Close: the playback ends. */
    void close();

    /** Play the item again, after it ended. */
    void replay();
  }

  static final double MIN_VIDEO = 80;

  private final Host host;
  private final Region handle = new Region();
  private final StackPane video = new StackPane();
  private final HBox controls = new HBox(6);
  private final Button play = button("▶", "Play");
  private final Label time = new Label("0:00 / 0:00");
  private final Slider seek = new Slider(0, 1, 0);
  private final ToggleButton mute = new ToggleButton();
  private final Slider volume = new Slider(0, 1, 1);
  private final Label title = new Label();
  private final Button fullScreen = button("⤢", "Full screen");
  private final ToggleButton collapse = new ToggleButton("▾");
  private final Button close = button("✕", "Close the player");
  private final Label message = new Label();
  private double videoHeight = 240;
  private boolean collapsed;
  private @Nullable MediaSession session;
  private @Nullable Stage fullScreenStage;
  private boolean seeking;
  private final ChangeListener<Object> refresh = (o, was, is) -> refresh();

  MediaPane(Host host) {
    this.host = host;
    getStyleClass().add("markdownfx-player");
    var css = MediaPane.class.getResource("markdownfx-player.css");
    if (css != null) {
      getStylesheets().add(css.toExternalForm());
    }
    handle.getStyleClass().add("markdownfx-player-handle");
    handle.setCursor(Cursor.N_RESIZE);
    handle.setMinHeight(6);
    handle.setPrefHeight(6);
    handle.setFocusTraversable(false);
    double[] from = new double[2];
    handle.setOnMousePressed(e -> {
      from[0] = e.getScreenY();
      from[1] = videoHeight;
    });
    handle.setOnMouseDragged(e -> setVideoHeight(from[1] + from[0] - e.getScreenY()));
    video.getStyleClass().add("markdownfx-player-video");
    video.setMinHeight(0);
    video.setMinWidth(0);
    play.setOnAction(e -> togglePlay());
    seek.setFocusTraversable(true);
    seek.setAccessibleText("Position");
    seek.setMinWidth(40);
    HBox.setHgrow(seek, Priority.ALWAYS);
    seek.valueChangingProperty().addListener((o, was, is) -> {
      seeking = is;
      if (!is) {
        seekTo(seek.getValue());
      }
    });
    seek.valueProperty().addListener((o, was, is) -> {
      if (!seeking && seek.isFocused() && Math.abs(is.doubleValue() - shownTime()) > 0.5) {
        seekTo(is.doubleValue());
      }
    });
    mute.setAccessibleText("Mute");
    mute.setFocusTraversable(true);
    // Drawn, not a font's emoji, which may not be installed
    mute.setGraphic(speaker(false));
    enter(mute);
    mute.selectedProperty().addListener((o, was, is) -> {
      mute.setGraphic(speaker(is));
      MediaSession current = session;
      if (current != null) {
        current.setMute(is);
      }
    });
    volume.setAccessibleText("Volume");
    volume.setPrefWidth(80);
    volume.setMinWidth(50);
    volume.valueProperty().addListener((o, was, is) -> {
      MediaSession current = session;
      if (current != null) {
        current.setVolume(is.doubleValue());
      }
    });
    title.setTextOverrun(OverrunStyle.ELLIPSIS);
    title.setMinWidth(0);
    title.setMaxWidth(220);
    title.getStyleClass().add("markdownfx-player-title");
    time.setMinWidth(Region.USE_PREF_SIZE);
    time.getStyleClass().add("markdownfx-player-time");
    fullScreen.setOnAction(e -> enterFullScreen());
    collapse.setAccessibleText("Collapse the player");
    collapse.setFocusTraversable(true);
    enter(collapse);
    collapse.selectedProperty().addListener((o, was, is) -> setCollapsed(is));
    close.setOnAction(e -> host.close());
    message.getStyleClass().add("markdownfx-player-message");
    message.setTextOverrun(OverrunStyle.ELLIPSIS);
    message.setMinWidth(0);
    controls.getStyleClass().add("markdownfx-player-controls");
    controls.setAlignment(Pos.CENTER_LEFT);
    controls.getChildren().addAll(play, time, seek, mute, volume, title, message, fullScreen, collapse, close);
    getChildren().addAll(handle, video, controls);
    widthProperty().addListener((o, was, is) -> fit(is.doubleValue()));
    addEventFilter(KeyEvent.KEY_PRESSED, e -> {
      if (e.getCode() == KeyCode.ESCAPE && fullScreenStage != null) {
        exitFullScreen();
        e.consume();
      }
    });
    setVisible(false);
    setManaged(false);
  }

  private static Button button(String text, String accessible) {
    Button button = new Button(text);
    button.setAccessibleText(accessible);
    button.setFocusTraversable(true);
    enter(button);
    return button;
  }

  /** Enter presses a button too, as Space does. */
  private static void enter(ButtonBase button) {
    button.addEventHandler(KeyEvent.KEY_PRESSED, e -> {
      if (e.getCode() == KeyCode.ENTER) {
        button.fire();
        e.consume();
      }
    });
  }

  /** Shows {@code next}, the playback now, in place of any other. */
  void show(MediaSession next) {
    detach();
    session = next;
    next.stateProperty().addListener(refresh);
    next.timeProperty().addListener(refresh);
    next.durationProperty().addListener(refresh);
    next.messageProperty().addListener(refresh);
    next.setVolume(volume.getValue());
    next.setMute(mute.isSelected());
    boolean isVideo = next.item().kind().equals("video");
    MediaView view = next.view();
    view.fitWidthProperty().bind(video.widthProperty());
    view.fitHeightProperty().bind(video.heightProperty());
    video.getChildren().setAll(view);
    title.setText(next.item().title());
    seek.setValue(0);
    fullScreen.setVisible(isVideo);
    fullScreen.setManaged(isVideo);
    handle.setVisible(isVideo && !collapsed);
    handle.setManaged(isVideo && !collapsed);
    video.setVisible(isVideo && !collapsed);
    video.setManaged(isVideo && !collapsed);
    video.setPrefHeight(videoHeight);
    setVisible(true);
    setManaged(true);
    refresh();
    fit(getWidth());
  }

  private void detach() {
    MediaSession old = session;
    if (old != null) {
      exitFullScreen();
      old.stateProperty().removeListener(refresh);
      old.timeProperty().removeListener(refresh);
      old.durationProperty().removeListener(refresh);
      old.messageProperty().removeListener(refresh);
      MediaView view = old.view();
      view.fitWidthProperty().unbind();
      view.fitHeightProperty().unbind();
      video.getChildren().clear();
    }
    session = null;
  }

  /** Hides the pane: the playback is over and closed. */
  void hidePane() {
    detach();
    setVisible(false);
    setManaged(false);
  }

  private void togglePlay() {
    MediaSession current = session;
    if (current == null) {
      return;
    }
    MediaSession.State state = current.stateProperty().get();
    if (state == MediaSession.State.ENDED || state == MediaSession.State.FAILED) {
      host.replay();
    } else {
      current.togglePause();
    }
  }

  private void seekTo(double seconds) {
    MediaSession current = session;
    if (current != null) {
      current.seek(seconds);
    }
  }

  private double shownTime() {
    MediaSession current = session;
    return current == null ? 0 : current.timeProperty().get();
  }

  private void refresh() {
    MediaSession current = session;
    if (current == null) {
      return;
    }
    MediaSession.State state = current.stateProperty().get();
    play.setText(state == MediaSession.State.PLAYING ? "❚❚" : "▶");
    play.setAccessibleText(state == MediaSession.State.PLAYING ? "Pause" : "Play");
    double at = current.timeProperty().get();
    double total = current.durationProperty().get();
    time.setText(clock(at) + " / " + (Double.isNaN(total) ? "–:––" : clock(total)));
    seek.setDisable(Double.isNaN(total));
    if (!Double.isNaN(total) && total > 0) {
      seek.setMax(total);
      if (!seeking && !seek.isValueChanging()) {
        seek.setValue(Math.min(at, total));
      }
    }
    String why = current.messageProperty().get();
    message.setText(why);
    message.setVisible(!why.isEmpty());
    message.setManaged(!why.isEmpty());
    pseudo("ended", state == MediaSession.State.ENDED);
    pseudo("failed", state == MediaSession.State.FAILED);
  }

  private void pseudo(String name, boolean on) {
    if (on && !getStyleClass().contains(name)) {
      getStyleClass().add(name);
    } else if (!on) {
      getStyleClass().remove(name);
    }
  }

  static String clock(double seconds) {
    if (Double.isNaN(seconds) || seconds < 0) {
      return "0:00";
    }
    long whole = (long) seconds;
    long hours = whole / 3600;
    long minutes = whole / 60 % 60;
    long rest = whole % 60;
    return hours > 0
        ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, rest)
        : String.format(Locale.ROOT, "%d:%02d", minutes, rest);
  }

  /** Fewer controls as the pane narrows: the play button, the seek bar and close always stay. */
  private void fit(double width) {
    boolean collapsedNow = collapsed;
    show(volume, width >= 480 && !collapsedNow);
    show(title, width >= 360);
    show(time, width >= 240 && !collapsedNow);
    show(seek, !collapsedNow);
    show(mute, width >= 300 && !collapsedNow);
  }

  private static void show(javafx.scene.Node node, boolean shown) {
    node.setVisible(shown);
    node.setManaged(shown);
  }

  void setCollapsed(boolean value) {
    collapsed = value;
    collapse.setSelected(value);
    collapse.setText(value ? "▴" : "▾");
    collapse.setAccessibleText(value ? "Expand the player" : "Collapse the player");
    MediaSession current = session;
    boolean isVideo = current != null && current.item().kind().equals("video");
    show(video, isVideo && !value);
    show(handle, isVideo && !value);
    fit(getWidth());
    requestParentLayout();
  }

  boolean isCollapsed() {
    return collapsed;
  }

  void setVideoHeight(double height) {
    Region parent = getParent() instanceof Region region ? region : null;
    double most = parent == null ? 2000 : Math.max(MIN_VIDEO, parent.getHeight() - 120);
    videoHeight = Math.max(MIN_VIDEO, Math.min(most, height));
    video.setPrefHeight(videoHeight);
    requestParentLayout();
  }

  double videoHeight() {
    return videoHeight;
  }

  void setDark(boolean dark) {
    pseudo("dark", dark);
  }

  /** Video in a full-screen window of its own; the player goes on as it was. */
  void enterFullScreen() {
    MediaSession current = session;
    if (current == null || fullScreenStage != null || !current.item().kind().equals("video")) {
      return;
    }
    MediaView view = current.view();
    StackPane root = new StackPane();
    root.setStyle("-fx-background-color: black;");
    view.fitWidthProperty().unbind();
    view.fitHeightProperty().unbind();
    root.getChildren().add(view);
    view.fitWidthProperty().bind(root.widthProperty());
    view.fitHeightProperty().bind(root.heightProperty());
    Stage stage = new Stage();
    Window owner = getScene() == null ? null : getScene().getWindow();
    if (owner != null) {
      stage.initOwner(owner);
    }
    Scene scene = new Scene(root, 640, 360);
    scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
      if (e.getCode() == KeyCode.SPACE) {
        togglePlay();
        e.consume();
      } else if (e.getCode() == KeyCode.ESCAPE) {
        exitFullScreen();
        e.consume();
      }
    });
    stage.setScene(scene);
    stage.setTitle(current.item().title());
    stage.fullScreenProperty().addListener((o, was, is) -> {
      if (!is) {
        exitFullScreen();
      }
    });
    stage.setOnHidden(e -> exitFullScreen());
    fullScreenStage = stage;
    stage.setFullScreen(true);
    stage.show();
  }

  /** Back from full screen, playing on as it was. */
  void exitFullScreen() {
    Stage stage = fullScreenStage;
    if (stage == null) {
      return;
    }
    fullScreenStage = null;
    MediaSession current = session;
    if (current != null) {
      MediaView view = current.view();
      view.fitWidthProperty().unbind();
      view.fitHeightProperty().unbind();
      video.getChildren().setAll(view);
      view.fitWidthProperty().bind(video.widthProperty());
      view.fitHeightProperty().bind(video.heightProperty());
    }
    stage.close();
  }

  boolean isFullScreen() {
    return fullScreenStage != null;
  }

  @Nullable MediaSession session() {
    return session;
  }

  /** For tests: the controls, to press. */
  Button playButton() {
    return play;
  }

  Button closeButton() {
    return close;
  }

  Slider volumeSlider() {
    return volume;
  }

  /** A speaker, with sound waves or crossed out, in the theme's text colour. */
  private static javafx.scene.Node speaker(boolean muted) {
    javafx.scene.shape.SVGPath body = new javafx.scene.shape.SVGPath();
    body.setContent("M1 5 H4 L8 1 V13 L4 9 H1 Z");
    body.getStyleClass().add("markdownfx-player-icon");
    javafx.scene.shape.SVGPath marks = new javafx.scene.shape.SVGPath();
    marks.setContent(muted
        ? "M10 4.5 L14.5 9.5 M14.5 4.5 L10 9.5"
        : "M10 4.5 Q11.8 7 10 9.5 M12 2.5 Q15.2 7 12 11.5");
    marks.getStyleClass().add("markdownfx-player-icon-line");
    javafx.scene.Group icon = new javafx.scene.Group(body, marks);
    icon.getStyleClass().add(muted ? "markdownfx-player-muted" : "markdownfx-player-sound");
    return icon;
  }

  ToggleButton muteButton() {
    return mute;
  }

  Label messageLabel() {
    return message;
  }

  StackPane videoArea() {
    return video;
  }
}
