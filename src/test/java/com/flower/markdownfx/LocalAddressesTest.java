package com.flower.markdownfx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import org.junit.jupiter.api.Test;

class LocalAddressesTest {
  private static final URI FOLDER = URI.create("file:///home/me/docs/");

  @Test
  void thePageLoadsFromLocalFilesAndLocalhostOnly() {
    assertEquals(LocalAddresses.Kind.FILE, LocalAddresses.pageTarget("img/a.png", FOLDER).kind());
    assertEquals(URI.create("file:///home/me/docs/img/a.png"), LocalAddresses.pageTarget("img/a.png", FOLDER).uri());
    assertEquals(LocalAddresses.Kind.FILE, LocalAddresses.pageTarget("file:///tmp/a.png", null).kind());
    assertEquals(LocalAddresses.Kind.FILE, LocalAddresses.pageTarget("file://localhost/tmp/a.png", null).kind());
    assertEquals(LocalAddresses.Kind.LOCALHOST, LocalAddresses.pageTarget("http://localhost:1/a.png", null).kind());
    assertEquals(LocalAddresses.Kind.LOCALHOST, LocalAddresses.pageTarget("https://127.0.0.1/a.png", null).kind());
    assertEquals(LocalAddresses.Kind.DATA, LocalAddresses.pageTarget("data:image/png;base64,AA==", null).kind());
    assertNotNull(LocalAddresses.pageTarget("a b.png", FOLDER));

    for (String refused : new String[] {
        "", " ", "https://example.com/a.png", "//example.com/a.png", "\\\\example.com\\a.png", "/\\example.com/a.png",
        "img\\a.png", "file://example.com/a.png", "file:////example.com/share/a.png", "file:a.png",
        "http://localhost@example.com/", "http://user@localhost/", "http://localhost.example.com/",
        "http://127.0.0.1.nip.io/", "http://127.0.0.2/a.png", "http://[::1]/a.png", "ftp://localhost/a.png",
        "jar:file:///a.jar!/a.png", "javascript:alert(1)", "data:text/html,x", "mailto:me@example.com"}) {
      assertNull(LocalAddresses.pageTarget(refused, FOLDER), refused);
    }
    // Relative, without a base, or against one that isn't local
    assertNull(LocalAddresses.pageTarget("a.png", null));
    assertNull(LocalAddresses.pageTarget("a.png", URI.create("https://example.com/docs/")));
  }

  @Test
  void loopbackHostsAreReadable() {
    for (String host : new String[] {"localhost", "LOCALHOST", "127.0.0.1", "127.1.2.3", "127.255.255.255", "[::1]"}) {
      assertTrue(LocalAddresses.isReadable(URI.create("http://" + host + ":8080/a.md")), host);
    }
    for (String address : new String[] {
        "http://127.0.0.256/a.md", "http://128.0.0.1/a.md", "http://localhost.example.com/a.md", "http://0.0.0.0/a.md",
        "http://[::2]/a.md", "http://me@localhost/a.md", "ftp://localhost/a.md", "https://example.com/a.md",
        "file://example.com/a.md", "file:////server/share/a.md"}) {
      assertFalse(LocalAddresses.isReadable(URI.create(address)), address);
    }
    assertTrue(LocalAddresses.isReadable(URI.create("file:///home/me/a.md")));
  }
}
