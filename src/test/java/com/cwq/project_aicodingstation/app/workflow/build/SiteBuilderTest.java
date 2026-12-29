package com.cwq.project_aicodingstation.app.workflow.build;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SiteBuilderTest {
    @TempDir Path tmp;

    @Test
    void digestBindsPathsAndContentButNotSidecar() throws IOException {
        SiteBuilder builder = new SiteBuilder(tmp.resolve("jobs").toString(), 1);
        Path dist = Files.createDirectory(tmp.resolve("dist"));
        Files.writeString(dist.resolve("index.html"), "body");
        Files.writeString(dist.resolve("script.js"), "abc");
        String digest = builder.digest(dist);
        assertTrue(digest.matches("[0-9a-f]{64}"));
        Files.writeString(tmp.resolve("dist.sha256"), "outside");
        assertEquals(digest, builder.digest(dist));
        Files.move(dist.resolve("script.js"), dist.resolve("style.css"));
        assertNotEquals(digest, builder.digest(dist));
        Files.move(dist.resolve("style.css"), dist.resolve("script.js"));
        Files.writeString(dist.resolve("script.js"), "abcd");
        assertNotEquals(digest, builder.digest(dist));
    }

    @Test
    void badSourceAndMissingWorkerNeverProduceDist() throws IOException {
        assumeTrue(Files.exists(Path.of("scripts/node_modules/esbuild")));
        Path jobs = tmp.resolve("jobs");
        SiteBuilder builder = new SiteBuilder(jobs.toString(), 1);
        Path src = Files.createDirectory(tmp.resolve("src"));
        Path dist = tmp.resolve("dist");
        Files.writeString(src.resolve("index.html"), "<html><body>private<script>let = ;</script></body></html>");
        var syntax = assertThrows(SiteBuilder.Failure.class, () -> builder.build(src, dist));
        assertTrue(syntax.retryable(), syntax::getMessage);
        assertTrue(syntax.getMessage().contains("JS_SYNTAX"));
        assertFalse(syntax.getMessage().contains("private"));
        assertFalse(Files.exists(jobs));
        Files.writeString(src.resolve("index.html"), "<html><body>hello</body></html>");
        var timeout = assertThrows(SiteBuilder.Failure.class, () -> builder.build(src, dist));
        assertFalse(timeout.retryable());
        assertTrue(timeout.getMessage().contains("WORKER_UNAVAILABLE"));
        assertFalse(Files.exists(dist));
        assertFalse(Files.exists(tmp.resolve("dist.sha256")));
        try (var list = Files.list(jobs)) {
            assertEquals(0, list.count());
        }
    }

    /** Opt in only on a local non-root machine with the pinned Chromium installed. */
    @Test
    @EnabledIfSystemProperty(named = "site.test.browser", matches = "true")
    void workerRoundTrip() throws Exception {
        Path jobs = Files.createDirectory(tmp.resolve("jobs"));
        SiteBuilder builder = new SiteBuilder(jobs.toString(), 180);
        Path src = Files.createDirectory(tmp.resolve("src"));
        Path dist = tmp.resolve("dist");
        Files.writeString(src.resolve("index.html"), "<html><body><p>coffee</p></body></html>");
        Process worker = new ProcessBuilder("node", "scripts/site-worker.js", jobs.toString()).inheritIO().start();
        try {
            String digest = builder.build(src, dist);
            assertEquals(digest, builder.digest(dist));
            assertTrue(Files.readString(tmp.resolve("dist.sha256")).contains("index.html"));
            assertTrue(builder.screenshot(dist).length > 100);
            Files.writeString(src.resolve("index.html"), "<html><body>bad<script>throw Error('private')</script></body></html>");
            var failure = assertThrows(SiteBuilder.Failure.class, () -> builder.build(src, tmp.resolve("bad")));
            assertTrue(failure.getMessage().contains("PAGE_ERROR"), failure::getMessage);
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(Files.exists(tmp.resolve("bad")));
            assertEquals(digest, builder.digest(dist));
        } finally {
            worker.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }
}
