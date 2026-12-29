package com.flower.markdownfx;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;

/**
 * Run in a JVM of its own by MarkdownViewIT, with {@code TMPDIR} set: plays localhost media with JavaFX's player, and
 * prints where its hidden temporary file is, one line per file, as {@code temp <path>}.
 */
public final class TmpdirProbe {
  private TmpdirProbe() {}

  public static void main(String[] args) throws Exception {
    // Ten minutes of silence, 44.1 kHz stereo, made up as it's read
    long seconds = 600;
    long data = seconds * 176_400;
    ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
    header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt((int) (36 + data)).put("WAVE".getBytes(StandardCharsets.US_ASCII));
    header.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 2).putInt(44_100)
        .putInt(176_400).putShort((short) 4).putShort((short) 16);
    header.put("data".getBytes(StandardCharsets.US_ASCII)).putInt((int) data);
    byte[] head = header.array();
    HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.createContext("/silence.wav", exchange -> {
      exchange.getResponseHeaders().set("Content-Type", "audio/wav");
      exchange.getResponseHeaders().set("Content-Length", String.valueOf(44 + data));
      if (exchange.getRequestMethod().equals("HEAD")) {
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
        return;
      }
      exchange.sendResponseHeaders(200, 44 + data);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(head);
        byte[] zeros = new byte[64 * 1024];
        for (long left = data; left > 0; left -= zeros.length) {
          out.write(zeros, 0, (int) Math.min(zeros.length, left));
        }
      } catch (java.io.IOException e) {
        // The player let go
      }
      exchange.close();
    });
    server.start();
    CountDownLatch started = new CountDownLatch(1);
    Platform.startup(started::countDown);
    started.await(30, TimeUnit.SECONDS);
    CountDownLatch playing = new CountDownLatch(1);
    MediaPlayer[] player = new MediaPlayer[1];
    Platform.runLater(() -> {
      player[0] = new MediaPlayer(new Media("http://127.0.0.1:" + server.getAddress().getPort() + "/silence.wav"));
      player[0].setMute(true);
      player[0].setOnPlaying(playing::countDown);
      player[0].play();
    });
    System.out.println("playing " + playing.await(30, TimeUnit.SECONDS));
    Thread.sleep(2000);
    try (Stream<Path> fds = Files.list(Path.of("/proc/self/fd"))) {
      fds.forEach(fd -> {
        try {
          String target = Files.readSymbolicLink(fd).toString();
          if (target.contains("jfxmpb")) {
            System.out.println("temp " + target);
          }
        } catch (java.io.IOException | UnsupportedOperationException e) {
          // Gone meanwhile
        }
      });
    }
    System.out.flush();
    Platform.runLater(() -> player[0].dispose());
    Thread.sleep(300);
    server.stop(0);
    Runtime.getRuntime().halt(0);
  }
}
