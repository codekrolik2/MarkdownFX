package com.flower.markdownfx.demo.forms;

import static java.util.Objects.requireNonNull;

import com.flower.markdownfx.LocalSource;
import com.flower.markdownfx.MarkdownView;
import com.flower.markdownfx.Theme;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import javafx.application.HostServices;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.CheckBox;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javax.annotation.Nullable;

/** Markdown on the left, as it looks on the right. */
public class MainForm {
  @FXML @Nullable TextArea editor;
  @FXML @Nullable MarkdownView preview;
  @FXML @Nullable ToggleButton darkToggle;
  @FXML @Nullable CheckBox diagramsCheckBox;
  @FXML @Nullable TextField urlField;

  @Nullable Stage mainStage;
  /** Only the latest open shows: an earlier one that finishes later is ignored. */
  private long opens;
  /** The document being opened, cancelled by a later one. */
  private @Nullable CompletableFuture<LocalSource.Loaded> opening;
  private @Nullable URI lastOpened;
  private String lastName = "";

  public void init(Stage mainStage, HostServices hostServices) throws IOException {
    this.mainStage = mainStage;
    TextArea editor = requireNonNull(this.editor);
    MarkdownView preview = requireNonNull(this.preview);
    preview.markdownProperty().bind(editor.textProperty());
    preview.mermaidEnabledProperty().bind(requireNonNull(diagramsCheckBox).selectedProperty());
    preview.setOnLinkClicked(uri -> hostServices.showDocument(uri.toString()));
    // The preview follows the caret
    editor.caretPositionProperty()
        .addListener((o, was, is) -> preview.scrollToLine(lineAt(editor.getText(), is.intValue())));
    try (InputStream sample =
        requireNonNull(MainForm.class.getResourceAsStream("/com/flower/markdownfx/demo/sample.md"))) {
      editor.setText(new String(sample.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  private static int lineAt(String text, int position) {
    int line = 0;
    for (int i = 0; i < Math.min(position, text.length()); i++) {
      if (text.charAt(i) == '\n') {
        line++;
      }
    }
    return line;
  }

  @FXML
  void onOpen() {
    FileChooser chooser = new FileChooser();
    chooser.setTitle("Open Markdown");
    chooser.getExtensionFilters().addAll(
        new FileChooser.ExtensionFilter("Markdown", "*.md", "*.markdown", "*.txt"),
        new FileChooser.ExtensionFilter("All files", "*.*"));
    File file = chooser.showOpenDialog(mainStage);
    if (file != null) {
      open(file.toURI(), file.getName());
    }
  }

  /** A file, or a page on localhost: anything else is refused, with the reason. */
  @FXML
  void onOpenUrl() {
    String written = requireNonNull(urlField).getText().strip();
    if (written.isEmpty()) {
      return;
    }
    URI uri;
    try {
      uri = URI.create(written);
    } catch (IllegalArgumentException e) {
      new Alert(Alert.AlertType.ERROR, "That's not an address: " + e.getMessage()).showAndWait();
      return;
    }
    open(uri, written);
  }

  /** Lets go of the preview: its downloads, and its page. */
  public void dispose() {
    MarkdownView view = preview;
    if (view != null) {
      view.dispose();
    }
  }

  /** Reads the document opened last again, with its localhost images; or just the images, if none was opened. */
  @FXML
  void onReload() {
    URI last = lastOpened;
    if (last != null) {
      open(last, lastName);
    }
    requireNonNull(preview).refreshImages();
  }

  private void open(URI uri, String name) {
    long mine = ++opens;
    lastOpened = uri;
    lastName = name;
    // Through the view: its policy decides, its observer is told, and disposing it cancels the read
    CompletableFuture<LocalSource.Loaded> earlier = opening;
    if (earlier != null) {
      earlier.cancel(false);
    }
    CompletableFuture<LocalSource.Loaded> read = requireNonNull(preview).read(uri);
    opening = read;
    var unused = read.whenComplete((loaded, failure) -> {
      if (mine != opens || read.isCancelled()) {
        return;
      }
      opening = null;
      if (loaded == null) {
        String reason = failure == null ? "" : LocalSource.reason(failure);
        new Alert(Alert.AlertType.ERROR, "Not opened: " + reason).showAndWait();
        return;
      }
      TextArea editor = requireNonNull(this.editor);
      // Base and text together: the old text is never rendered against the new base
      requireNonNull(preview).batch(() -> {
        requireNonNull(preview).setBaseUri(loaded.base());
        editor.setText(loaded.markdown());
      });
      editor.positionCaret(0);
      requireNonNull(mainStage).setTitle("MarkdownFx - " + name);
    });
  }

  @FXML
  void onTheme() {
    requireNonNull(preview).setTheme(requireNonNull(darkToggle).isSelected() ? Theme.DARK : Theme.LIGHT);
  }
}
