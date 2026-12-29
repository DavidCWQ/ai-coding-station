package com.cwq.project_aicodingstation.app.workflow;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.Pattern;

/** Served through a dedicated, cookie-free virtual host. Never expose src or the worker queue. */
@RestController
@RequestMapping("/site")
public class SiteResourceController {
    private static final Pattern ASSET = Pattern.compile(
            "(?:img|imgs|images|assets)/(?:[\\p{L}\\p{N}_-][\\p{L}\\p{N}_.-]*/){0,4}[\\p{L}\\p{N}_-][\\p{L}\\p{N}_.-]*\\.(?i:png|jpe?g|gif|webp|svg)");
    private final SiteVersions versions;
    private final SiteReleaseService releases;
    private final String platform;
    private final String authority;
    private final boolean accel;

    public SiteResourceController(SiteVersions versions, SiteReleaseService releases,
                                  @Value("${APP_PUBLIC_BASE_URL:http://localhost:5876}") String platform,
                                  @Value("${site.nginx:false}") boolean accel) {
        this.versions = versions;
        this.releases = releases;
        this.platform = platform.replaceAll("/+$", "");
        this.authority = URI.create(versions.origin()).getAuthority();
        this.accel = accel;
        if (!this.platform.matches("https?://[a-zA-Z0-9.:-]+") || authority == null ||
                authority.equalsIgnoreCase(URI.create(this.platform).getAuthority())) {
            throw new IllegalArgumentException("站点域和平台域必须独立配置");
        }
    }

    @GetMapping("/preview/{key:[a-f0-9-]{36}}/**")
    public ResponseEntity<?> preview(@PathVariable String key, HttpServletRequest request) throws IOException {
        if (!authority.equalsIgnoreCase(request.getHeader("Host"))) return ResponseEntity.notFound().build();
        return file(request, key, versions.previewDir(key), true);
    }

    @GetMapping("/live/{key:[a-zA-Z0-9_-]{1,16}}/**")
    public ResponseEntity<?> live(@PathVariable String key, HttpServletRequest request) throws IOException {
        if (!authority.equalsIgnoreCase(request.getHeader("Host"))) return ResponseEntity.notFound().build();
        String storage = releases.publishedKey(key);
        return file(request, key, storage == null ? null : versions.dist(storage), false);
    }

    /** Old links and cards using the deploy key keep resolving after a v2 release. */
    @GetMapping("/legacy/{key:[a-zA-Z0-9]{6,16}}")
    public ResponseEntity<Void> legacy(@PathVariable String key) {
        if (releases.publishedKey(key) == null) return ResponseEntity.notFound().build();
        return ResponseEntity.status(302).cacheControl(CacheControl.noStore())
                .location(URI.create(releases.deployUrl(key))).build();
    }

    private ResponseEntity<?> file(HttpServletRequest request, String key, Path dir, boolean preview) throws IOException {
        if (dir == null) return ResponseEntity.notFound().build();
        String prefix = request.getContextPath() + "/site/" + (preview ? "preview/" : "live/") + key + "/";
        if (!request.getRequestURI().startsWith(prefix)) return ResponseEntity.notFound().build();
        String path = UriUtils.decode(request.getRequestURI().substring(prefix.length()), StandardCharsets.UTF_8);
        if (path.isEmpty()) path = "index.html";
        boolean html = path.equals("index.html");
        if (!html && !path.equals("script.js") && !path.equals("style.css") && !ASSET.matcher(path).matches()) {
            return ResponseEntity.notFound().build();
        }
        Path target = dir.resolve(path);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || !target.toRealPath().startsWith(dir.toRealPath())) {
            return ResponseEntity.notFound().build();
        }
        String policy = "default-src 'none'; style-src 'self' 'unsafe-inline'; img-src 'self'; " +
                "script-src 'self' 'unsafe-inline'" + (preview ? " " + platform + "/site-editor.js" : "") +
                "; base-uri 'none'; form-action 'none'; frame-ancestors " + (preview ? platform : "'none'");
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", policy);
        if (preview && html) {
            String bridge = "<script defer crossorigin=\"anonymous\" data-parent-origin=\"" + platform +
                    "\" src=\"" + platform + "/site-editor.js\"></script>";
            String document = Files.readString(target);
            int end = document.lastIndexOf("</body>");
            if (end < 0) end = document.length();
            return response.contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                    .body(document.substring(0, end) + bridge + document.substring(end));
        }
        if (accel && !preview) {
            return response.header("X-Accel-Redirect", "/_published/" + dir.getParent().getFileName() + "/dist/"
                    + UriUtils.encodePath(path, StandardCharsets.UTF_8)).build();
        }
        return response.contentType(MediaTypeFactory.getMediaType(path).orElse(MediaType.APPLICATION_OCTET_STREAM))
                .body(new FileSystemResource(target));
    }
}
