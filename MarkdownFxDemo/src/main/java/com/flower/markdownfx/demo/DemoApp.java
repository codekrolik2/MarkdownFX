package com.flower.markdownfx.demo;

import com.flower.markdownfx.demo.forms.MainForm;
import java.io.IOException;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

/** Don't run this class directly, use {@link DemoLauncher}. */
public class DemoApp extends Application {
  public static void main(String[] args) {
    launch(args);
  }

  @Override
  public void start(Stage mainStage) throws IOException {
    FXMLLoader fxmlLoader = new FXMLLoader(DemoApp.class.getResource("forms/MainForm.fxml"));
    Parent rootNode = fxmlLoader.load();

    MainForm mainForm = fxmlLoader.getController();
    mainForm.init(mainStage, getHostServices());

    mainStage.setOnHidden(event -> {
      // Closing the window doesn't release the view: dispose of it, then leave
      mainForm.dispose();
      Platform.exit();
    });
    mainStage.setTitle("MarkdownFx");
    mainStage.setScene(new Scene(rootNode, 1200, 800));
    mainStage.setResizable(true);
    mainStage.show();
  }
}
