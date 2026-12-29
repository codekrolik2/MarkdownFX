package com.flower.markdownfx.demo.forms;

import static java.util.Objects.requireNonNull;

import com.flower.markdownfx.MarkdownView;
import com.flower.markdownfx.Theme;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javafx.application.HostServices;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javax.annotation.Nullable;

/** Markdown on the left, as it looks on the right. */
public class MainForm {
  @FXML @Nullable TextArea editor;
  @FXML @Nullable MarkdownView preview;
  @FXML @Nullable ToggleButton darkToggle;

  @Nullable Stage mainStage;

  public void init(Stage mainStage, HostServices hostServices) throws IOException {
    this.mainStage = mainStage;
    TextArea editor = requireNonNull(this.editor);
    MarkdownView preview = requireNonNull(this.preview);
    preview.markdownProperty().bind(editor.textProperty());
    preview.setOnLinkClicked(uri -> hostServices.showDocument(uri.toString()));
    // The preview follows the caret
    editor.caretPositionProperty().addListener((o, was, is) -> preview.scrollToLine(lineAt(editor.getText(), is.intValue())));
    try (InputStream sample = requireNonNull(MainForm.class.getResourceAsStream("/com/flower/markdownfx/demo/sample.md"))) {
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
    if (file == null) {
      return;
    }
    try {
      String text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
      File directory = file.getAbsoluteFile().getParentFile();
      requireNonNull(preview).setBaseUri(directory == null ? null : directory.toURI());
      requireNonNull(editor).setText(text);
      editor.positionCaret(0);
      requireNonNull(mainStage).setTitle("MarkdownFx - " + file.getName());
    } catch (IOException e) {
      new Alert(Alert.AlertType.ERROR, "Couldn't read " + file + ": " + e.getMessage()).showAndWait();
    }
  }

  @FXML
  void onTheme() {
    requireNonNull(preview).setTheme(requireNonNull(darkToggle).isSelected() ? Theme.DARK : Theme.LIGHT);
  }
}
