package com.cwq.project_aicodingstation.app.workflow.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Builds a new candidate only. No browser, shell command or model code runs in the application JVM. */
@Service
public class SiteBuilder {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a");
    private final Path jobs;
    private final int timeout;

    public SiteBuilder(@Value("${site.worker-dir:./tmp/site_worker}") String workerDir,
                       @Value("${site.worker-timeout-seconds:165}") int timeout) {
        this.jobs = Path.of(workerDir).toAbsolutePath().normalize();
        this.timeout = Math.clamp(timeout, 1, 180);
    }

    /** Only a successful smoke check makes dist and the sibling dist.sha256 visible. */
    public String build(Path src, Path dist) {
        return build(src, dist, () -> {});
    }

    public String build(Path src, Path dist, Runnable beforeSmoke) {
        return build(src, dist, beforeSmoke, "smoke");
    }

    /** 旧快照导入允许保留原页已有的运行时异常，其余校验与新建相同。 */
    public String buildImported(Path src, Path dist) {
        return build(src, dist, () -> {}, "smoke-legacy");
    }

    private String build(Path src, Path dist, Runnable beforeSmoke, String smokeAction) {
        Path scratch = null;
        try {
            Path target = dist.toAbsolutePath().normalize();
            Files.createDirectories(target.getParent());
            scratch = Files.createTempDirectory(target.getParent(), ".build-");
            Path candidate = scratch.resolve("dist");
            compile(src.toAbsolutePath().normalize(), candidate);
            byte[] manifest = manifest(candidate);
            beforeSmoke.run();
            browser(candidate, smokeAction);
            Path sidecar = target.resolveSibling(target.getFileName() + ".sha256");
            Files.write(scratch.resolve("manifest"), manifest, CREATE_NEW);
            if (Files.isDirectory(target, NOFOLLOW_LINKS)) Files.delete(target); // only if empty
            Files.move(scratch.resolve("manifest"), sidecar);
            try {
                Files.move(candidate, target);
            } catch (IOException e) {
                Files.deleteIfExists(sidecar);
                throw e;
            }
            return hash(manifest);
        } catch (IOException e) {
            throw new Failure(Code.BUILD_UNAVAILABLE);
        } finally {
            cleanup(scratch);
        }
    }

    public String digest(Path dist) {
        try {
            return hash(manifest(dist));
        } catch (IOException e) {
            throw new Failure(Code.BUILD_UNAVAILABLE);
        }
    }

    public byte[] screenshot(Path dist) {
        return browser(dist, "screenshot");
    }

    private static void compile(Path src, Path dist) throws IOException {
        ProcessBuilder command = new ProcessBuilder("node", "--max-old-space-size=256",
                Path.of("scripts/build-site.js").toAbsolutePath().toString(), src.toString(), dist.toString());
        command.environment().keySet().removeIf(k -> !List.of("PATH", "SYSTEMROOT", "TEMP", "TMP", "TMPDIR")
                .contains(k.toUpperCase(java.util.Locale.ROOT)));
        Process process = command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(45, TimeUnit.SECONDS)) throw new Failure(Code.BUILD_UNAVAILABLE);
            JsonNode result = JSON.readTree(process.getInputStream().readNBytes(4096));
            if (process.exitValue() != 0 || result == null || !result.path("ok").isBoolean() || !result.path("ok").booleanValue()) {
                throw diagnostic(result, Code.BUILD_UNAVAILABLE);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(Code.INTERRUPTED);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    private byte[] browser(Path dist, String action) {
        Path job = null;
        try {
            Files.createDirectories(jobs);
            job = Files.createDirectory(jobs.resolve(UUID.randomUUID().toString()));
            Path out = Files.createDirectory(job.resolve("out"));
            // On Linux the API owns the task and input. Only out is writable by the separate worker UID.
            if (Files.getFileAttributeView(out, PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(out, PosixFilePermissions.fromString("rwx-wx-wx"));
            }
            Path input = Files.createDirectory(job.resolve("dist"));
            for (Path file : regularFiles(dist)) {
                Path dest = input.resolve(dist.relativize(file));
                Files.createDirectories(dest.getParent());
                Files.copy(file, dest, NOFOLLOW_LINKS);
            }
            long expires = System.currentTimeMillis() + timeout * 1000L;
            Files.write(job.resolve("request.tmp"), JSON.writeValueAsBytes(Map.of("action", action, "expires", expires)), CREATE_NEW);
            Files.move(job.resolve("request.tmp"), job.resolve("request.json"), ATOMIC_MOVE);
            Path done = out.resolve("result.json");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
            while (!Files.exists(done, NOFOLLOW_LINKS)) {
                if (System.nanoTime() >= deadline) throw new Failure(Code.WORKER_UNAVAILABLE);
                Thread.sleep(100);
            }
            JsonNode result = JSON.readTree(readOutput(done, 4096));
            if (result == null || !result.path("ok").booleanValue() || !action.equals(result.path("action").textValue())) {
                throw diagnostic(result, Code.WORKER_UNAVAILABLE);
            }
            if (!"screenshot".equals(action)) return new byte[0];
            byte[] png = readOutput(out.resolve("cover.png"), 8 * 1024 * 1024);
            if (png.length < 33 || !Arrays.equals(PNG, 0, PNG.length, png, 0, PNG.length)) {
                throw new Failure(Code.WORKER_UNAVAILABLE);
            }
            return png;
        } catch (IOException e) {
            throw new Failure(Code.WORKER_UNAVAILABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(Code.INTERRUPTED);
        } finally {
            cleanup(job);
        }
    }

    private static byte[] readOutput(Path file, int limit) throws IOException {
        if (Files.isSymbolicLink(file.getParent()) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new Failure(Code.WORKER_UNAVAILABLE);
        }
        try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(limit + 1);
            if (bytes.length > limit) throw new Failure(Code.WORKER_UNAVAILABLE);
            return bytes;
        }
    }

    private static List<Path> regularFiles(Path root) throws IOException {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw new Failure(Code.INVALID_FILE);
        if (!Files.isRegularFile(root.resolve("index.html"), NOFOLLOW_LINKS)) throw new Failure(Code.MISSING_ENTRY);
        try (var stream = Files.walk(root, 8)) {
            var files = new java.util.ArrayList<Path>();
            long total = 0;
            int count = 0;
            for (Path file : stream.limit(514).toList()) {
                if (++count > 513 || root.relativize(file).getNameCount() >= 8) throw new Failure(Code.SITE_LIMIT);
                if (Files.isDirectory(file, NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new Failure(Code.INVALID_FILE);
                long size = Files.size(file);
                total += size;
                if (size > 16 * 1024 * 1024L || total > 108 * 1024 * 1024L) {
                    throw new Failure(Code.SITE_LIMIT);
                }
                files.add(file);
            }
            return files;
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static byte[] manifest(Path dist) throws IOException {
        var entries = new java.util.TreeMap<String, String>();
        for (Path file : regularFiles(dist)) {
            String name = dist.relativize(file).toString().replace(java.io.File.separatorChar, '/');
            if (name.contains("\n") || name.contains("\r")) throw new Failure(Code.INVALID_FILE);
            entries.put(name, hash(Files.readAllBytes(file)));
        }
        StringBuilder text = new StringBuilder();
        entries.forEach((name, digest) -> text.append(digest).append("  ").append(name).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void cleanup(Path path) {
        if (path == null) return;
        try {
            FileSystemUtils.deleteRecursively(path);
        } catch (IOException ignored) {
            // An expired job is never reused. Do not mask the original validation failure.
        }
    }

    private static Failure diagnostic(JsonNode result, Code fallback) {
        if (result == null) return new Failure(fallback);
        try {
            Code code = Code.valueOf(result.path("code").asText(""));
            String file = result.path("file").asText("");
            if (!List.of("index.html", "style.css", "script.js").contains(file)) file = "";
            return new Failure(code, file, Math.clamp(result.path("line").asInt(), 0, 2_000_000));
        } catch (IllegalArgumentException e) {
            return new Failure(fallback);
        }
    }

    public static class Failure extends RuntimeException {
        private final Code code;

        private Failure(Code code) {
            this(code, "", 0);
        }

        private Failure(Code code, String file, int line) {
            super(JSON.createObjectNode().put("stage", code.stage).put("code", code.name())
                    .put("file", file).put("line", line).put("message", code.message)
                    .put("retryable", code.retryable).toString());
            this.code = code;
        }

        public String code() { return code.name(); }

        public String stage() { return code.stage; }

        public boolean retryable() {
            return code.retryable;
        }
    }

    private enum Code {
        MISSING_ENTRY("structure", "缺少 index.html"),
        INVALID_HTML("structure", "HTML 标记不合法"),
        INCOMPLETE_HTML("structure", "需要完整的 html、body 和闭合标签"),
        EMPTY_BODY("structure", "页面缺少可见主体"),
        DUPLICATE_ID("structure", "存在重复 ID"),
        MISSING_TARGET("structure", "页面锚点目标不存在"),
        MISSING_FILE("structure", "多文件模式须提供并引用 style.css 和 script.js"),
        INVALID_SCRIPT("structure", "仅允许普通 JavaScript 脚本"),
        INVALID_FILE("structure", "包含未允许的文件或链接"),
        SITE_LIMIT("structure", "文件数量或大小超限"),
        INVALID_URL("build", "只允许本地脚本、样式及 img/imgs/images/assets 下的相对图片"),
        MISSING_IMAGE("build", "引用了不存在的图片"),
        INVALID_IMAGE("build", "图片格式或内容不受支持"),
        JS_SYNTAX("build", "JavaScript 语法错误"),
        CSS_SYNTAX("build", "CSS 语法错误"),
        BLOCKED_REQUEST("smoke", "页面访问了站点外资源或未打包路径"),
        PAGE_ERROR("smoke", "页面存在未捕获的运行时异常"),
        RESOURCE_ERROR("smoke", "页面资源加载失败"),
        IMAGE_DECODE("smoke", "图片无法解码"),
        BUILD_UNAVAILABLE("build", "构建环境或文件系统不可用", false),
        WORKER_UNAVAILABLE("smoke", "隔离浏览器不可用或任务超时", false),
        INTERRUPTED("build", "构建任务已中断", false);

        final String stage;
        final String message;
        final boolean retryable;

        Code(String stage, String message) {
            this(stage, message, true);
        }

        Code(String stage, String message, boolean retryable) {
            this.stage = stage;
            this.message = message;
            this.retryable = retryable;
        }
    }
}
