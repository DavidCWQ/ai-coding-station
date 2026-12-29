package com.cwq.project_aicodingstation.app.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SiteResourceControllerTest {
    @Test
    void onlyPreviewGetsBridgeAndOnlyDistCanBeServed(@TempDir Path dir) throws Exception {
        SiteVersions versions = mock(SiteVersions.class);
        SiteReleaseService releases = mock(SiteReleaseService.class);
        String id = UUID.randomUUID().toString();
        Path dist = Files.createDirectories(dir.resolve(id).resolve("dist"));
        String html = "<html><body>coffee</body></html>";
        Files.writeString(dist.resolve("index.html"), html);
        when(versions.origin()).thenReturn("https://sites.example");
        when(versions.previewDir(id)).thenReturn(dist);
        when(versions.dist(id)).thenReturn(dist);
        when(releases.publishedKey("coffee")).thenReturn(id);
        var controller = new SiteResourceController(versions, releases, "https://editor.example", false);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        String preview = "/site/preview/" + id + "/";
        mvc.perform(get(preview).header("Host", "editor.example")).andExpect(status().isNotFound());
        mvc.perform(get(preview + "index.html").header("Host", "sites.example"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("site-editor.js")))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors https://editor.example")));
        mvc.perform(get(preview + "src/index.html").header("Host", "sites.example")).andExpect(status().isNotFound());
        mvc.perform(get("/site/live/coffee/").header("Host", "sites.example"))
                .andExpect(status().isOk()).andExpect(content().string(html));
        mvc.perform(get("/site/live/coffee/style.css").header("Host", "sites.example")).andExpect(status().isNotFound());
        mvc.perform(get("/site/live/missing/").header("Host", "sites.example")).andExpect(status().isNotFound());
        var nginx = new SiteResourceController(versions, releases, "https://editor.example", true);
        MockMvcBuilders.standaloneSetup(nginx).build().perform(get("/site/live/coffee/").header("Host", "sites.example"))
                .andExpect(header().string("X-Accel-Redirect", "/_published/" + id + "/dist/index.html"));
    }
}
