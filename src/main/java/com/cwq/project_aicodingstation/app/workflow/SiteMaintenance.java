package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.version.CodeVersionFiles;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Component
@Profile("!test")
@Slf4j
class SiteMaintenance {
    private final SiteAccess access;
    private final SiteVersions versions;
    private final int timeout;
    private final Path jobs;

    SiteMaintenance(SiteAccess access, SiteVersions versions, @Value("${site.timeout-seconds:420}") int timeout,
                    @Value("${site.worker-dir:./tmp/site_worker}") String jobs) {
        this.access = access;
        this.versions = versions;
        this.timeout = timeout;
        this.jobs = Path.of(jobs);
    }

    @Scheduled(fixedDelay = 60000)
    void expire() {
        access.db.update("""
                update site_run set status='FAILED',error_code='EXPIRED',failure='任务已超时，请重新发起',
                updated_at=current_timestamp(3) where status='RUNNING' and created_at<timestampadd(second,?,current_timestamp)
                """, -timeout - 30);
    }

    @Scheduled(cron = "0 40 3 * * ?")
    void clean() throws IOException {
        access.db.update("delete from site_release where confirmed_at is null and expires_at<current_timestamp");
        cleanDirectory(versions.root.resolve("runs"), false);
        cleanDirectory(versions.root.resolve("versions"), true);
        cleanDirectory(jobs, false);
    }

    private void cleanDirectory(Path parent, boolean version) throws IOException {
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return;
        Instant cutoff = Instant.now().minus(1, ChronoUnit.DAYS);
        try (var entries = Files.list(parent)) {
            for (var entry : entries.toList()) {
                String key = entry.getFileName().toString();
                if (!key.matches("[a-f0-9-]{36}") || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    if (Files.getLastModifiedTime(entry).toInstant().isAfter(cutoff)) continue;
                    if (version && !access.db.queryForList("select message_id from site_version where storage_key=?", key).isEmpty()) continue;
                    CodeVersionFiles.deleteRecursively(entry);
                } catch (IOException e) {
                    log.warn("site orphan cleanup deferred key={}", key);
                }
            }
        }
    }
}
