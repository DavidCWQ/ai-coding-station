package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserAvatarStoreTest {

    @TempDir
    Path directory;

    @Test
    void storeBytes_replacesPreviousFileForTheSameUser() throws Exception {
        UserAvatarStore store = new UserAvatarStore(directory, uri -> png());
        String first = store.storeBytes(42L, png());
        String second = store.storeBytes(42L, jpeg());

        assertTrue(first.startsWith("/api/avatars/42.png?v="));
        assertTrue(second.startsWith("/api/avatars/42.jpg?v="));
        assertFalse(Files.exists(directory.resolve("42.png")));
        assertTrue(Files.exists(directory.resolve("42.jpg")));
        assertArrayEquals(jpeg(), Files.readAllBytes(directory.resolve("42.jpg")));
    }

    @Test
    void localize_downloadsExternalUrlAndKeepsStoredPath() throws Exception {
        byte[] image = png();
        UserAvatarStore store = new UserAvatarStore(directory, uri -> {
            assertEquals("https://cdn.example/avatar.png", uri.toString());
            return image;
        });

        String stored = store.localize(7L, "https://cdn.example/avatar.png");
        String again = store.localize(7L, stored);

        assertEquals(stored, again);
        assertArrayEquals(image, Files.readAllBytes(store.resolvePublicFile("7.png")));
    }

    @Test
    void localize_blankClearsStoredFile() throws Exception {
        UserAvatarStore store = new UserAvatarStore(directory, uri -> png());
        store.storeBytes(9L, png());

        assertEquals("", store.localize(9L, "  "));
        assertFalse(Files.exists(directory.resolve("9.png")));
    }

    @Test
    void resolvePublicFile_rejectsPathTraversal() throws Exception {
        UserAvatarStore store = new UserAvatarStore(directory, uri -> png());
        store.storeBytes(3L, png());

        assertEquals(null, store.resolvePublicFile("../3.png"));
        assertEquals(null, store.resolvePublicFile("3.png.exe"));
    }

    @Test
    void downloader_rejectsLoopbackAndPrivateHosts() throws Exception {
        assertThrows(BusinessException.class,
                () -> HttpAvatarDownloader.assertPublicHttp(URI.create("http://127.0.0.1/avatar.png")));
        assertThrows(BusinessException.class,
                () -> HttpAvatarDownloader.assertPublicHttp(URI.create("file:///tmp/avatar.png")));
        assertFalse(HttpAvatarDownloader.isPublic(InetAddress.getByName("10.0.0.8")));
        assertTrue(HttpAvatarDownloader.isPublic(InetAddress.getByName("1.1.1.1")));
    }

    private static byte[] png() {
        return image("png");
    }

    private static byte[] jpeg() {
        return image("jpg");
    }

    private static byte[] image(String format) {
        try {
            BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(image, format, output);
            return output.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
