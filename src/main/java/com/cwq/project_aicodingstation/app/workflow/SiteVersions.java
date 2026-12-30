package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.config.AppDeployConfig;
import com.cwq.project_aicodingstation.app.version.CodeVersionFiles;
import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.app.workflow.model.SiteTrace;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** Only a database reference makes a completed directory visible to readers. */
@Slf4j
@Service
public class SiteVersions {
    private static final ObjectMapper JSON = new ObjectMapper();
    public record Version(long messageId, Long baseMessageId, String key, String digest) {}
    record Candidate(String key, String digest, String assets, int attempts) {}
    record View(String messageId, String baseMessageId, String previewUrl) {}

    private final SiteAccess access;
    private final JdbcTemplate db;
    private final SiteBuilder builder;
    private final AppDeployConfig deploy;
    private final String origin;
    final Path root;
    private final Cache<String, Path> legacyLinks = Caffeine.newBuilder().maximumSize(5000)
            .expireAfterAccess(Duration.ofHours(2)).build();
    private final SiteLegacyImages legacyImages = new SiteLegacyImages();

    public SiteVersions(SiteAccess access, SiteBuilder builder, AppDeployConfig deploy,
                        @Value("${site.root:./tmp/site_data}") String root,
                        @Value("${site.origin:http://127.0.0.1:8142}") String origin) {
        this.access = access;
        this.db = access.db;
        this.builder = builder;
        this.deploy = deploy;
        this.origin = origin.replaceAll("/+$", "");
        this.root = Path.of(root).toAbsolutePath().normalize();
        if (this.root.startsWith(Path.of(deploy.getOutputDir()).toAbsolutePath().normalize())
                || this.root.startsWith(Path.of(deploy.getDeployDir()).toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("site.root 必须在静态目录之外");
        }
    }

    public String origin() { return origin; }
    public String preview(String key) { return origin + "/api/site/preview/" + key + "/index.html"; }
    public Path dist(String key) { return directory(key).resolve("dist"); }
    Path source(String key) { return directory(key).resolve("src"); }
    Path directory(String key) { return root.resolve("versions").resolve(UUID.fromString(key).toString()); }
    Path uploads(String type, long appId) { return CodeVersionFiles.appDir(deploy.getOutputDir(), type, appId); }

    boolean hasSnapshot(String type, long appId, long messageId) {
        return CodeVersionFiles.hasIndex(CodeVersionFiles.snapshotDir(uploads(type, appId), messageId));
    }

    /** Immutable inherited image paths retain the original author and license on every branch. */
    String inheritCredits(Long base, String assets) throws IOException {
        if (base == null || "[]".equals(assets)) return assets;
        String raw = db.queryForObject("select assets from site_version where message_id=?", String.class, base);
        JsonNode previous = json(raw);
        Map<String,JsonNode> byPath = new HashMap<>();
        previous.forEach(item -> byPath.put(item.path("path").asText(), item));
        ArrayNode current = (ArrayNode) JSON.readTree(assets);
        for (int i = 0; i < current.size(); i++) {
            JsonNode item = current.get(i);
            if ("baseline".equals(item.path("source").asText())) {
                current.set(i, byPath.getOrDefault(item.path("path").asText(), item));
            }
        }
        return JSON.writeValueAsString(current);
    }

    /** JSON 列在不同驱动下可能带一层字符串。空值返回 null。 */
    JsonNode json(String raw) {
        if (raw == null) return null;
        try {
            JsonNode node = JSON.readTree(raw);
            return node.isTextual() ? JSON.readTree(node.asText()) : node;
        } catch (IOException e) {
            throw new IllegalStateException("无效的版本数据", e);
        }
    }

    void describe(Map<String,Object> view, String assets, String validation) {
        JsonNode images = json(assets), checks = json(validation);
        if (images != null) {
            var list = JSON.createArrayNode();
            images.forEach(item -> list.add(SiteTrace.asset(item)));
            view.put("assets", list);
        }
        if (checks != null) view.put("validation", checks);
    }

    Path previewDir(String key) {
        Path legacy = legacyLinks.getIfPresent(key);
        if (legacy != null) return legacy;
        var visible = db.queryForList("""
                select v.message_id from site_version v join app a on a.id=v.app_id
                where v.storage_key=? and a.is_deleted=0
                """, key);
        return visible.isEmpty() ? null : dist(key);
    }

    List<View> list(long appId, long sessionId) {
        return db.query("""
                select h.id,h.message,v.base_id,v.storage_key,a.code_gen_type from chat_history h
                join app a on a.id=h.app_id left join site_version v on v.message_id=h.id
                where h.app_id=? and h.session_id=? and h.message_type='ai' and h.is_deleted=0
                order by h.create_time,h.id
                """, (rs, i) -> {
            String key = rs.getString("storage_key");
            if (key == null) {
                String type = rs.getString("code_gen_type");
                long messageId = rs.getLong("id");
                Path snapshot = CodeVersionFiles.snapshotDir(uploads(type, appId), messageId);
                if (!CodeVersionFiles.hasIndex(snapshot)) {
                    materializeLatest(appId, sessionId, type, messageId, rs.getString("message"));
                }
                if (!CodeVersionFiles.hasIndex(snapshot)) return null;
                key = UUID.randomUUID().toString();
                legacyLinks.put(key, snapshot);
            }
            return new View(rs.getString("id"), rs.getString("base_id"), preview(key));
        }, appId, sessionId).stream().filter(Objects::nonNull).toList();
    }

    private Optional<Version> find(long appId, long messageId) {
        return db.query("select base_id,storage_key,digest from site_version where app_id=? and message_id=?",
                (rs, i) -> new Version(messageId, rs.getObject(1, Long.class), rs.getString(2), rs.getString(3)),
                appId, messageId).stream().findFirst();
    }

    /** Old snapshots are imported once, never reconstructed from the unrelated live workspace. */
    public Version require(long appId, Long sessionId, long messageId) {
        var rows = db.queryForList("""
                select h.session_id,a.code_gen_type from chat_history h join app a on a.id=h.app_id
                join chat_session s on s.id=h.session_id and s.app_id=h.app_id
                where h.id=? and h.app_id=? and h.message_type='ai' and h.is_deleted=0
                and s.is_deleted=0 and a.is_deleted=0 and h.user_id=a.user_id and s.user_id=a.user_id
                """, messageId, appId);
        BusinessAssert.requireTrue(rows.size() == 1, ErrorCode.NOT_FOUND, "找不到指定版本");
        long ownerSession = ((Number) rows.getFirst().get("session_id")).longValue();
        BusinessAssert.requireTrue(sessionId == null || sessionId == ownerSession, ErrorCode.NO_PERMISSION, "版本不属于当前会话");
        var current = find(appId, messageId);
        if (current.isPresent()) return current.get();
        access.requireWritable(appId);
        String type = (String) rows.getFirst().get("code_gen_type");
        Path snapshot = CodeVersionFiles.snapshotDir(uploads(type, appId), messageId);
        if (!CodeVersionFiles.hasIndex(snapshot)) {
            String message = db.queryForObject("select message from chat_history where id=?", String.class, messageId);
            materializeLatest(appId, ownerSession, type, messageId, message);
        }
        BusinessAssert.requireTrue(CodeVersionFiles.hasIndex(snapshot), ErrorCode.NOT_FOUND, "原始快照缺失，请先恢复对应版本");
        String key = UUID.randomUUID().toString();
        try {
            copy(snapshot, source(key));
            legacyImages.localize(source(key));
            String digest = builder.buildImported(source(key), dist(key));
            access.activate(appId);
            save(appId, ownerSession, messageId, null, null, new Candidate(key, digest, "[]", 1));
            return new Version(messageId, null, key, digest);
        } catch (DuplicateKeyException race) {
            return find(appId, messageId).orElseThrow(() -> race);
        } catch (IOException | SiteBuilder.Failure e) {
            log.warn("legacy import failed app={} message={}", appId, messageId, e);
            try {
                CodeVersionFiles.deleteRecursively(directory(key));
            } catch (IOException ignored) {
                log.warn("legacy import cleanup deferred key={}", key);
            }
            throw new BusinessException(ErrorCode.BUSINESS_ERROR, "旧版导入或构建失败，请检查原快照及图片资源");
        }
    }

    void save(long appId, long sessionId, long messageId, Long base, String runId, Candidate result) {
        db.update("""
                insert into site_version(message_id,app_id,session_id,base_id,run_id,storage_key,digest,assets,validation,builder)
                values(?,?,?,?,?,?,?,?,?,?)
                """, messageId, appId, sessionId, base, runId, result.key(), result.digest(), result.assets(),
                "{\"structure\":true,\"build\":true,\"smoke\":true,\"attempts\":" + result.attempts() + "}", "static-v1");
    }

    /** 最新一版缺快照时，把当前工作目录冻成这一版，再按快照导入。 */
    private void materializeLatest(long appId, long sessionId, String type, long messageId, String message) {
        if (!CodeVersionFiles.hasSavableCode(message) || !latestCode(sessionId, messageId)) return;
        Path live = uploads(type, appId);
        Path snapshot = CodeVersionFiles.snapshotDir(live, messageId);
        if (!CodeVersionFiles.hasIndex(live) || CodeVersionFiles.hasIndex(snapshot)) return;
        try {
            CodeVersionFiles.replaceWithTreeExceptVersions(live, snapshot);
        } catch (IOException e) {
            log.warn("legacy snapshot materialize failed app={} message={}", appId, messageId, e);
        }
    }

    private boolean latestCode(long sessionId, long messageId) {
        var rows = db.query("""
                select id, message from chat_history
                where session_id=? and message_type='ai' and is_deleted=0
                order by create_time, id
                """, (rs, i) -> Map.entry(rs.getLong(1), rs.getString(2)), sessionId);
        Long latest = null;
        for (var row : rows) {
            if (CodeVersionFiles.hasSavableCode(row.getValue())) latest = row.getKey();
        }
        return latest != null && latest.equals(messageId);
    }

    static void copy(Path from, Path to) throws IOException {
        if (!CodeVersionFiles.hasIndex(from)) throw new IOException("Missing version source");
        try (var paths = Files.walk(from)) {
            if (paths.anyMatch(Files::isSymbolicLink)) throw new IOException("Unsupported link in snapshot");
        }
        CodeVersionFiles.replaceWithTreeExceptVersions(from, to);
    }

    public Path download(long appId, Long messageId) {
        BusinessAssert.notNull(messageId, ErrorCode.PARAMS_MISSING, "请选择下载版本");
        var version = find(appId, messageId);
        if (version.isPresent()) return source(version.get().key());
        var types = db.queryForList("""
                select a.code_gen_type from app a join chat_history h on a.id=h.app_id
                where a.id=? and h.id=? and h.is_deleted=0 and h.message_type='ai'
                """, String.class, appId, messageId);
        BusinessAssert.requireTrue(!types.isEmpty(), ErrorCode.NOT_FOUND, "版本不存在");
        return CodeVersionFiles.snapshotDir(uploads(types.getFirst(), appId), messageId);
    }
}
