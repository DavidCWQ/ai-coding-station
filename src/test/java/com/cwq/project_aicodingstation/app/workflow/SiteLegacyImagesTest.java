package com.cwq.project_aicodingstation.app.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SiteLegacyImagesTest {
    private static final byte[] JPEG = HexFormat.of().parseHex(
            "ffd8ffe000104a46494600010100000100010000ffdb004300080606070605080707070909080a0c140d0c0b0b0c1912130f141d1a1f1e1d1a1c1c20242e2720222c231c1c2837292c30313434341f27393d38323c2e333432ffdb0043010909090c0b0c180d0d1832211c213232323232323232323232323232323232323232323232323232323232323232323232323232323232323232323232ffc00011080001000103011100021100031101ffc40014000100000000000000000000000000000000ffc40014100100000000000000000000000000000000ffda000c03010002110311003f00bf800fffd9");

    @TempDir Path temp;

    @Test
    void downloadsRemoteImagesAndRewritesEveryCopy() throws Exception {
        Path source = Files.createDirectories(temp.resolve("src"));
        Files.writeString(source.resolve("index.html"), """
                <html><body>
                <img src="https://picsum.photos/400/300?random=1" alt="a">
                <button data-image="https://picsum.photos/400/300?random=1">cart</button>
                <a href="https://example.com/docs">docs</a>
                </body></html>
                """);
        var images = new SiteLegacyImages(uri -> {
            assertEquals("picsum.photos", uri.getHost());
            return new SiteLegacyImages.Downloaded(JPEG, "jpg");
        });
        images.localize(source);
        String html = Files.readString(source.resolve("index.html"));
        assertFalse(html.contains("picsum.photos"));
        assertTrue(html.contains("imgs/legacy-1.jpg"));
        assertTrue(html.contains("https://example.com/docs"));
        assertArrayEquals(JPEG, Files.readAllBytes(source.resolve("imgs/legacy-1.jpg")));
        images.localize(source);
        assertEquals(html, Files.readString(source.resolve("index.html")));
    }

    @Test
    void rejectsPrivateAndCredentialedAddresses() {
        assertThrows(Exception.class, () -> SiteLegacyImages.requirePublic(URI.create("http://127.0.0.1/a.jpg")));
        assertThrows(Exception.class, () -> SiteLegacyImages.requirePublic(URI.create("http://localhost/a.jpg")));
        assertThrows(Exception.class, () -> SiteLegacyImages.requirePublic(URI.create("http://192.168.1.8/a.jpg")));
        assertThrows(Exception.class, () -> SiteLegacyImages.requirePublic(URI.create("https://user:pass@picsum.photos/1.jpg")));
        assertThrows(Exception.class, () -> SiteLegacyImages.requirePublic(URI.create("file:///etc/passwd")));
    }

    @Test
    void usesPlaceholderWhenDownloadFailsOrSourceIsEmpty() throws Exception {
        Path source = Files.createDirectories(temp.resolve("broken"));
        Files.writeString(source.resolve("index.html"), """
                <html><body>
                <img src="https://cdn.example/missing.jpg" alt="a">
                <img src="" alt="modal">
                <link rel="icon" href="data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg'></svg>">
                </body></html>
                """);
        var images = new SiteLegacyImages(uri -> {
            throw new java.io.IOException("图片返回 HTTP 401");
        });
        images.localize(source);
        String html = Files.readString(source.resolve("index.html"));
        assertFalse(html.contains("https://cdn.example/missing.jpg"));
        assertFalse(html.contains("src=\"\""));
        assertFalse(html.contains("data:image"));
        assertTrue(html.contains("imgs/legacy-"));
        try (var files = Files.list(source.resolve("imgs"))) {
            assertTrue(files.findAny().isPresent());
        }
    }

    @Test
    void downloadAsksForFormatsTheSiteCanSave() {
        assertFalse(SiteLegacyImages.ACCEPT.contains("avif"));
        assertTrue(SiteLegacyImages.ACCEPT.contains("image/jpeg"));
        assertTrue(SiteLegacyImages.ACCEPT.contains("image/png"));
    }

    @Test
    void collectsImageAttributesAndKnownHosts() {
        var urls = SiteLegacyImages.candidates(Map.of("index.html", """
                <img src="https://images.unsplash.com/photo-1">
                <img srcset="https://cdn.example/a.jpg 1x, https://cdn.example/b.jpg 2x">
                <a href="https://example.com/about">about</a>
                """));
        assertEquals(java.util.List.of(
                "https://images.unsplash.com/photo-1",
                "https://cdn.example/a.jpg",
                "https://cdn.example/b.jpg"), urls);
    }
}
