package com.flower.markdownfx;

import static com.flower.markdownfx.MarkdownViewIT.onFx;
import static com.flower.markdownfx.MarkdownViewIT.tone;
import static com.flower.markdownfx.MarkdownViewIT.waitUntil;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Diagnostics of JavaFX's media engine that only Linux allows: the process's open files, listed in {@code /proc/self/fd},
 * and JavaFX's temporary media file, found by its name. Disabled elsewhere; on Linux, with a display or {@code
 * -Dmarkdownfx.requireFx=true}, the build checks that none was skipped, as for {@link MarkdownViewIT}.
 */
@EnabledOnOs(OS.LINUX)
class MediaLinuxIT {
  private Stage stage;
  private MarkdownView view;

  @BeforeAll
  static void startJavaFx() throws Exception {
    MarkdownViewIT.startJavaFx();
  }

  @BeforeEach
  void show() throws Exception {
    onFx(() -> {
      view = new MarkdownView();
      stage = new Stage();
      stage.setScene(new Scene(view, 640, 400));
      stage.show();
      return null;
    });
    waitUntil("the page is ready", () -> "object".equals(view.script("typeof __markdownfx")));
  }

  @AfterEach
  void close() throws Exception {
    onFx(() -> {
      view.dispose();
      stage.close();
      return null;
    });
  }

  @Test
  void twentyPlaysLeaveNoDescriptorsBehind(@TempDir Path folder) throws Exception {
    Files.write(folder.resolve("tone.wav"), tone(5));
    onFx(() -> {
      view.batch(() -> {
        view.setBaseUri(folder.toUri());
        view.setMarkdown("![Tone](tone.wav)\n");
      });
      return null;
    });
    waitUntil("the play button", () -> Boolean.TRUE.equals(view.script("!!document.querySelector('[data-media=\"0\"]')")));
    playAndStop();
    frames(10);
    long before = descriptors();
    List<String> was = descriptorTargets();
    for (int i = 0; i < 20; i++) {
      playAndStop();
    }
    frames(10);
    System.gc();
    Thread.sleep(500);
    System.gc();
    frames(10);
    long after = descriptors();
    List<String> added = new ArrayList<>(descriptorTargets());
    for (String target : was) {
      added.remove(target);
    }
    assertTrue(after - before <= 4, "descriptors " + before + " -> " + after + ", new: " + added);
  }

  @Test
  void tmpdirMovesJavaFxsTemporaryFile(@TempDir Path folder) throws Exception {
    Path chosen = Files.createDirectory(folder.resolve("media-temp"));
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    String modules = System.getProperty("jdk.module.path");
    if (modules != null && !modules.isEmpty()) {
      command.add("--module-path");
      command.add(modules);
      command.add("--add-modules");
      command.add("javafx.media,javafx.graphics");
    }
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(TmpdirProbe.class.getName());
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("TMPDIR", chosen.toString());
    Process process = builder.start();
    // Read on a thread of its own, so a child that hangs can't hold the test past the timeout
    CompletableFuture<String> read = CompletableFuture.supplyAsync(() -> {
      try {
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      } catch (java.io.IOException e) {
        return "unreadable: " + e;
      }
    });
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
      process.waitFor(10, TimeUnit.SECONDS);
      fail("the probe didn't finish in 60 s: " + read.getNow("(nothing read)"));
    }
    String output = read.get(10, TimeUnit.SECONDS);
    List<String> temps = output.lines().filter(line -> line.startsWith("temp ")).toList();
    assertTrue(output.contains("playing true"), output);
    assertFalse(temps.isEmpty(), "no temporary file: " + output);
    assertTrue(temps.stream().allMatch(line -> line.substring(5).startsWith(chosen.toString())), output);
  }

  /** Plays the first play button until its clock runs, then stops it. */
  private void playAndStop() throws Exception {
    onFx(() -> view.script("document.querySelector('[data-media=\"0\"]').click()"));
    waitUntil("playing", () -> view.mediaForTest() != null
        && view.mediaForTest().stateProperty().get() == MediaSession.State.PLAYING
        && view.mediaForTest().timeProperty().get() > 0.3);
    onFx(() -> {
      view.stopMedia();
      return null;
    });
  }

  private void frames(int count) throws Exception {
    onFx(() -> view.script(
        "window.__frames = 0; (function f() { if (++window.__frames < " + count + ") window.requestAnimationFrame(f); })()"));
    waitUntil(count + " frames", () -> ((Number) view.script("window.__frames")).intValue() >= count);
  }

  private static long descriptors() throws java.io.IOException {
    try (var fds = Files.list(Path.of("/proc/self/fd"))) {
      return fds.count();
    }
  }

  private static List<String> descriptorTargets() throws java.io.IOException {
    try (var fds = Files.list(Path.of("/proc/self/fd"))) {
      return fds.map(fd -> {
        try {
          return Files.readSymbolicLink(fd).toString();
        } catch (java.io.IOException | UnsupportedOperationException e) {
          return "?";
        }
      }).map(target -> target.replaceAll("\\[\\d+\\]", "[n]")).sorted().toList();
    }
  }
}
