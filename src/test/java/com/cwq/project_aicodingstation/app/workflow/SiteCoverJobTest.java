package com.cwq.project_aicodingstation.app.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SiteCoverJobTest {
    @TempDir Path temp;

    @Test
    void coverFileIsReadableByTheStaticServer() throws Exception {
        Path file = temp.resolve("cover.png");
        Files.write(file, new byte[] {1, 2, 3});
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
        SiteCoverJob.makeReadable(file);
        assertTrue(Files.isRegularFile(file));
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
    }
}
