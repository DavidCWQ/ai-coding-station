package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.config.AppDeployConfig;
import com.cwq.project_aicodingstation.app.dto.AppDeployRequest;
import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.core.screenshot.ScreenshotConfig;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 使用真实迁移、版本导入和事务；只有浏览器/打包器由离线替身代替。 */
class SiteReleaseServiceTest {
    private static final long FIRST = 9007199254740993L;
    private static final long SECOND = FIRST + 1;
    private static final String ORIGIN = "https://sites.example";
    private final UserLoginVO owner = new UserLoginVO();
    private final SiteBuilder builder = mock(SiteBuilder.class);
    private final JdbcDataSource mysql = new JdbcDataSource();
    @TempDir Path temp;
    private JdbcTemplate db;
    private SiteVersions versions;
    private SiteReleaseService releases;
    private SiteCoverJob covers;

    @BeforeEach
    void setup() throws Exception {
        mysql.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS ai_coding_station_memo\\;SET SCHEMA ai_coding_station_memo");
        db = new JdbcTemplate(mysql);
        db.execute("""
                CREATE TABLE app(id BIGINT PRIMARY KEY, user_id BIGINT, is_deleted INT, code_gen_type VARCHAR(32),
                    deploy_key VARCHAR(16) UNIQUE, deployed_time DATETIME, cover VARCHAR(512))
                """);
        db.execute("CREATE TABLE site_state(app_id BIGINT PRIMARY KEY, edit_id BIGINT, release_id VARCHAR(36))");
        db.execute("""
                CREATE TABLE site_version(message_id BIGINT PRIMARY KEY, app_id BIGINT, session_id BIGINT, base_id BIGINT,
                    run_id VARCHAR, storage_key VARCHAR(36), digest VARCHAR(128), assets VARCHAR, validation VARCHAR, builder VARCHAR)
                """);
        db.execute("CREATE TABLE chat_session(id BIGINT, app_id BIGINT, user_id BIGINT, is_deleted INT)");
        db.execute("CREATE TABLE chat_history(id BIGINT, app_id BIGINT, session_id BIGINT, user_id BIGINT, message_type VARCHAR, is_deleted INT)");
        var migration = new ResourceDatabasePopulator(new FileSystemResource("sql/011_site_release.sql"));
        migration.execute(mysql);
        migration.execute(mysql);
        owner.setId(7L);
        db.update("INSERT INTO app VALUES(1,7,0,'html',NULL,NULL,'old.png')");
        db.update("INSERT INTO chat_session VALUES(12,1,7,0)");
        db.update("INSERT INTO site_state VALUES(1,?,NULL)", SECOND);
        var deploy = new AppDeployConfig();
        deploy.setOutputDir(temp.resolve("legacy").toString());
        versions = new SiteVersions(new SiteAccess(mysql, "*"), builder, deploy, temp.resolve("data").toString(), ORIGIN);
        releases = new SiteReleaseService(mysql, versions, builder);
        var config = new ScreenshotConfig();
        config.setBaseUrl("/covers/");
        config.setOutputDir(temp.resolve("covers").toString());
        covers = new SiteCoverJob(mysql, versions, builder, config);
        for (long message : new long[]{FIRST, SECOND}) {
            db.update("INSERT INTO chat_history VALUES(?,1,12,7,'ai',0)", message);
            Path snapshot = temp.resolve("legacy/html_1/.versions/" + message);
            Files.writeString(Files.createDirectories(snapshot).resolve("index.html"), Long.toString(message));
        }
        Files.writeString(temp.resolve("legacy/html_1/index.html"), "not a version");
        when(builder.buildImported(any(), any())).thenAnswer(call -> {
            Path src = call.getArgument(0);
            Path dist = call.getArgument(1);
            Files.copy(src.resolve("index.html"), Files.createDirectories(dist).resolve("index.html"));
            return builder.digest(dist);
        });
        when(builder.digest(any())).thenCallRealMethod();
    }

    @AfterEach
    void close() {
        db.execute("SHUTDOWN");
    }

    @Test
    void importsSnapshotButCreatesNoLiveSiteUntilExplicitConfirmation() throws Exception {
        AppDeployRequest req = request(FIRST);
        assertThrows(BusinessException.class, () -> releases.confirm(req, owner));
        var preview = releases.prepare(req, owner);
        String key = value("SELECT storage_key FROM site_version");
        assertEquals(Long.toString(FIRST), preview.get("messageId"));
        assertEquals(versions.preview(key), preview.get("previewUrl"));
        assertEquals(Long.toString(FIRST), Files.readString(versions.dist(key).resolve("index.html")));
        String deployKey = value("SELECT deploy_key FROM site_release");
        assertEquals(ORIGIN + "/s/" + deployKey + "/", preview.get("deployUrl"));
        assertNull(value("SELECT deploy_key FROM app"));
        assertNull(releases.publishedKey(deployKey));
        covers.processNext();
        verify(builder, never()).screenshot(any());
        req.setConfirmationId((String) preview.get("confirmationId"));
        assertEquals(preview.get("deployUrl"), releases.confirm(req, owner));
        assertEquals(key, releases.publishedKey(deployKey));
        assertEquals(Long.toString(SECOND), value("SELECT edit_id FROM site_state"));
        db.update("UPDATE app SET is_deleted=1");
        assertNull(releases.publishedKey(deployKey));
        assertThrows(BusinessException.class, () -> releases.confirm(req, owner));
    }

    @Test
    void rejectsUnownedMissingMismatchedAndExpiredTargets() {
        var other = new UserLoginVO();
        other.setId(8L);
        var empty = request(null);
        assertThrows(BusinessException.class, () -> releases.prepare(empty, owner));
        assertThrows(BusinessException.class, () -> releases.prepare(request(FIRST), other));
        verifyNoInteractions(builder);
        var req = prepare(FIRST);
        assertThrows(BusinessException.class, () -> releases.confirm(req, other));
        req.setMessageId(SECOND);
        assertThrows(BusinessException.class, () -> releases.confirm(req, owner));
        req.setMessageId(FIRST);
        db.update("UPDATE site_release SET expires_at=TIMESTAMPADD(MINUTE,-1,CURRENT_TIMESTAMP)");
        assertThrows(BusinessException.class, () -> releases.confirm(req, owner));
        assertNull(value("SELECT release_id FROM site_state"));
    }

    @Test
    void refusesChangedDistOrMetadataAndRollsBackFailedPointerSwitch() throws Exception {
        db.update("UPDATE app SET deploy_key='legacy'");
        var first = prepare(FIRST);
        assertEquals(ORIGIN + "/s/legacy/", releases.confirm(first, owner));
        var second = prepare(SECOND);
        Path index = versions.dist(storage(SECOND)).resolve("index.html");
        String digest = builder.digest(index.getParent());
        Files.writeString(index, "changed");
        assertThrows(BusinessException.class, () -> releases.confirm(second, owner));
        Files.writeString(index, Long.toString(SECOND));
        db.update("UPDATE site_version SET digest='changed' WHERE message_id=?", SECOND);
        assertThrows(BusinessException.class, () -> releases.confirm(second, owner));
        db.update("UPDATE site_version SET digest=? WHERE message_id=?", digest, SECOND);
        db.update("UPDATE app SET deployed_time=NULL");
        db.execute("ALTER TABLE app ADD CONSTRAINT fail_write CHECK (deployed_time IS NULL)");
        assertThrows(DataAccessException.class, () -> releases.confirm(second, owner));
        assertEquals(storage(FIRST), releases.publishedKey("legacy"));
        assertNull(coverState(second));
        db.execute("ALTER TABLE app DROP CONSTRAINT fail_write");
        releases.confirm(second, owner);
        assertEquals(storage(SECOND), releases.publishedKey("legacy"));
    }

    @Test
    void parallelDuplicateConfirmationIsIdempotentAndStaleTabsCannotRepublish() throws Exception {
        var first = prepare(FIRST);
        var stale = prepare(SECOND);
        CyclicBarrier barrier = new CyclicBarrier(2);
        Path dist = versions.dist(storage(FIRST));
        doAnswer(call -> {
            barrier.await(5, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(builder).digest(dist);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> releases.confirm(first, owner));
            var b = pool.submit(() -> releases.confirm(first, owner));
            assertEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        }
        doCallRealMethod().when(builder).digest(dist);
        assertThrows(BusinessException.class, () -> releases.confirm(stale, owner));
        String deployKey = value("SELECT deploy_key FROM app");
        String url = releases.confirm(prepare(SECOND), owner);
        db.update("UPDATE site_release SET expires_at=TIMESTAMPADD(MINUTE,-1,CURRENT_TIMESTAMP)");
        assertEquals(url, releases.confirm(first, owner));
        assertEquals(storage(SECOND), releases.publishedKey(deployKey));
        assertEquals(url, releases.confirm(prepare(FIRST), owner));
        assertEquals(storage(FIRST), releases.publishedKey(deployKey));
    }

    @Test
    void lateCoverCannotOverwriteNewReleaseAndRepublishKeepsOldFile() throws Exception {
        var first = prepare(FIRST);
        releases.confirm(first, owner);
        var second = prepare(SECOND);
        when(builder.screenshot(versions.dist(storage(SECOND)))).thenReturn(new byte[]{2});
        when(builder.screenshot(versions.dist(storage(FIRST)))).thenAnswer(call -> {
            releases.confirm(second, owner);
            covers.processNext();
            return new byte[]{1};
        }).thenReturn(new byte[]{3});
        covers.processNext();
        assertEquals("STALE", coverState(first));
        assertEquals("READY", coverState(second));
        String previous = value("SELECT cover FROM app");
        assertTrue(previous.contains(second.getConfirmationId()));
        var rollback = prepare(FIRST);
        releases.confirm(rollback, owner);
        covers.processNext();
        assertTrue(value("SELECT cover FROM app").contains(rollback.getConfirmationId()));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(temp.resolve(previous.substring(1))));
    }

    @Test
    void expiredWorkerLeaseIsReclaimedAndRetriesStopWithoutClearingCover() throws Exception {
        var first = prepare(FIRST);
        releases.confirm(first, owner);
        db.update("UPDATE site_release SET cover_status='RUNNING', cover_attempts=1, cover_next_at=CURRENT_TIMESTAMP");
        when(builder.screenshot(any())).thenReturn(new byte[0]);
        covers.processNext();
        assertEquals("PENDING", coverState(first));
        db.update("UPDATE site_release SET cover_next_at=CURRENT_TIMESTAMP");
        covers.processNext();
        covers.processNext();
        verify(builder, times(2)).screenshot(any());
        assertEquals("FAILED", coverState(first));
        assertEquals("old.png", value("SELECT cover FROM app"));
        assertEquals(first.getConfirmationId(), value("SELECT release_id FROM site_state"));
    }

    private AppDeployRequest request(Long messageId) {
        var req = new AppDeployRequest();
        req.setAppId(1L);
        req.setMessageId(messageId);
        return req;
    }

    private AppDeployRequest prepare(long messageId) {
        var req = request(messageId);
        req.setConfirmationId((String) releases.prepare(req, owner).get("confirmationId"));
        return req;
    }

    private String value(String sql, Object... params) {
        return db.queryForObject(sql, String.class, params);
    }

    private String storage(long messageId) {
        return value("SELECT storage_key FROM site_version WHERE message_id=?", messageId);
    }

    private String coverState(AppDeployRequest request) {
        return value("SELECT cover_status FROM site_release WHERE id=?", request.getConfirmationId());
    }
}
