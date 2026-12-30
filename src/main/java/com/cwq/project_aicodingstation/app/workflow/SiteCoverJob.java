package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.core.screenshot.ScreenshotConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.atomic.AtomicBoolean;

/** 发布记录兼作持久化截图队列。租约允许进程重启后接管，尝试序号隔离迟到的同版本任务。 */
@Slf4j
@Component
@Profile("!test")
public class SiteCoverJob {
    private static final int MAX_ATTEMPTS = 3;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SiteVersions versions;
    private final SiteBuilder builder;
    private final ScreenshotConfig config;

    public SiteCoverJob(@Qualifier("dataSource") DataSource mysql, SiteVersions versions,
                        SiteBuilder builder, ScreenshotConfig config) {
        this.jdbc = new JdbcTemplate(mysql);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(mysql));
        this.versions = versions;
        this.builder = builder;
        this.config = config;
    }

    @Scheduled(fixedDelayString = "${site.cover.poll-ms:3000}")
    public void poll() {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                processNext();
            } catch (Exception e) {
                log.warn("扫描站点封面任务失败", e);
            } finally {
                busy.set(false);
            }
        });
    }

    void processNext() {
        Task task = jdbc.query("""
                SELECT id, app_id, storage_key, digest, cover_attempts FROM site_release
                WHERE cover_status IN ('PENDING','RUNNING') AND cover_next_at<=CURRENT_TIMESTAMP
                ORDER BY cover_next_at, id LIMIT 1
                """, rs -> rs.next() ? new Task(rs.getString(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getInt(5) + 1) : null);
        if (task == null) {
            return;
        }
        if (task.attempt() > MAX_ATTEMPTS) {
            // 最后一次执行期间崩溃，租约已到期。
            jdbc.update("""
                    UPDATE site_release SET cover_status='FAILED', cover_next_at=NULL
                    WHERE id=? AND cover_status='RUNNING' AND cover_next_at<=CURRENT_TIMESTAMP
                    """, task.id());
            return;
        }
        int claimed = jdbc.update("""
                UPDATE site_release SET cover_status='RUNNING', cover_attempts=?,
                    cover_next_at=TIMESTAMPADD(MINUTE, 3, CURRENT_TIMESTAMP)
                WHERE id=? AND cover_attempts=? AND cover_status IN ('PENDING','RUNNING')
                    AND cover_next_at<=CURRENT_TIMESTAMP
                """, task.attempt(), task.id(), task.attempt() - 1);
        if (claimed == 0) {
            return;
        }
        try {
            if (!isCurrent(task, false)) {
                finish(task, "STALE");
                return;
            }
            Path dist = versions.dist(task.key());
            if (!task.digest().equals(builder.digest(dist))) {
                throw new IOException("站点产物摘要不匹配");
            }
            byte[] image = builder.screenshot(dist);
            if (image == null || image.length == 0) {
                throw new IOException("截图为空");
            }
            save(task, image);
        } catch (Exception e) {
            log.warn("生成站点封面失败 releaseId={} attempt={}", task.id(), task.attempt(), e);
            if (task.attempt() == MAX_ATTEMPTS) {
                finish(task, "FAILED");
            } else {
                jdbc.update("""
                        UPDATE site_release SET cover_status='PENDING',
                            cover_next_at=TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP)
                        WHERE id=? AND cover_status='RUNNING' AND cover_attempts=?
                        """, 15 * task.attempt(), task.id(), task.attempt());
            }
        }
    }

    private void save(Task task, byte[] image) throws IOException {
        Path dir = Files.createDirectories(Path.of(config.getOutputDir()));
        String name = "cover_" + task.appId() + "_" + task.id() + "_" + task.attempt() + ".png";
        String url = config.getBaseUrl().replaceAll("/+$", "") + "/" + name;
        Path temp = Files.createTempFile(dir, ".cover-", ".tmp");
        try {
            Files.write(temp, image);
            // createTempFile 默认 600，Nginx 读不到会 403，工坊卡片就是空白封面。
            makeReadable(temp);
            transaction.executeWithoutResult(status -> {
                // 与切换发布使用相同的锁顺序；锁内只移动已写好的文件，不启动浏览器。
                if (!isCurrent(task, true)) {
                    finish(task, "STALE");
                } else if (finish(task, "READY")) {
                    try {
                        Path saved = dir.resolve(name);
                        Files.move(temp, saved);
                        makeReadable(saved);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    jdbc.update("UPDATE app SET cover=? WHERE id=?", url, task.appId());
                }
            });
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static void makeReadable(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        }
    }

    private boolean isCurrent(Task task, boolean lock) {
        return !jdbc.queryForList("""
                SELECT a.id FROM app a JOIN site_state s ON s.app_id=a.id
                WHERE a.id=? AND a.is_deleted=0 AND s.release_id=?
                """ + (lock ? " FOR UPDATE" : ""), Long.class, task.appId(), task.id()).isEmpty();
    }

    private boolean finish(Task task, String state) {
        return jdbc.update("""
                UPDATE site_release SET cover_status=?, cover_next_at=NULL
                WHERE id=? AND cover_status='RUNNING' AND cover_attempts=?
                """, state, task.id(), task.attempt()) == 1;
    }

    private record Task(String id, long appId, String key, String digest, int attempt) {}
}
