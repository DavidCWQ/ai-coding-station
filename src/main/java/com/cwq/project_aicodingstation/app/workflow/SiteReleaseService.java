package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.dto.AppDeployRequest;
import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.Map;
import java.util.UUID;

/** 确认 ID 在提交后即为发布 ID。线上入口只解析已提交的指针，不复制或修改 dist。 */
@Service
public class SiteReleaseService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SiteVersions versions;
    private final SiteBuilder builder;

    public SiteReleaseService(@Qualifier("dataSource") DataSource mysql, SiteVersions versions, SiteBuilder builder) {
        this.jdbc = new JdbcTemplate(mysql);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(mysql));
        this.versions = versions;
        this.builder = builder;
    }

    public Map<String, Object> prepare(AppDeployRequest req, UserLoginVO user) {
        Target target = target(req, user);
        Online online = ownedApp(target, false);
        // 旧快照的导入、构建和校验必须在签发确认之前完成，且不占用发布事务。
        SiteVersions.Version version = versions.require(target.appId(), null, target.messageId());
        verifyDist(version.key(), version.digest());
        String id = UUID.randomUUID().toString();
        String key = online.deployKey();
        if (key == null || key.isBlank()) {
            key = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        String url = deployUrl(key);
        String preview = versions.preview(version.key());
        jdbc.update("""
                INSERT INTO site_release
                  (id, app_id, user_id, message_id, storage_key, digest, previous_release_id,
                   previous_deploy_key, deploy_key, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, TIMESTAMPADD(MINUTE, 10, CURRENT_TIMESTAMP))
                """, id, target.appId(), target.userId(), target.messageId(), version.key(), version.digest(),
                online.releaseId(), online.deployKey(), key);
        return Map.of("confirmationId", id, "deployUrl", url, "previewUrl", preview,
                "messageId", Long.toString(target.messageId()));
    }

    public String confirm(AppDeployRequest req, UserLoginVO user) {
        Target target = target(req, user);
        String id = req.getConfirmationId();
        if (id == null || id.isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_MISSING, "请先预览并确认发布");
        }
        ownedApp(target, false);
        Release prepared = release(target, id, false);
        if (prepared.confirmed()) {
            return deployUrl(prepared.deployKey());
        }
        // 不在行锁下读文件。提交时再次锁定并比对确认记录、线上指针及版本元数据。
        SiteVersions.Version version = versions.require(target.appId(), null, target.messageId());
        if (!prepared.key().equals(version.key()) || !prepared.digest().equals(version.digest())) {
            throw changedDist();
        }
        verifyDist(prepared.key(), prepared.digest());
        return transaction.execute(status -> {
            Online current = ownedApp(target, true);
            Release locked = release(target, id, true);
            if (locked.confirmed()) {
                return deployUrl(locked.deployKey());
            }
            if (!locked.equals(prepared) || !current.equals(locked.previous())) {
                throw new BusinessException(ErrorCode.DATA_CONFLICT, "线上版本已变化，请重新确认");
            }
            Boolean unchanged = jdbc.query("""
                    SELECT storage_key, digest FROM site_version WHERE app_id=? AND message_id=? FOR UPDATE
                    """, rs -> rs.next() && locked.key().equals(rs.getString(1))
                    && locked.digest().equals(rs.getString(2)), target.appId(), target.messageId());
            if (!Boolean.TRUE.equals(unchanged)) {
                throw changedDist();
            }
            int confirmed = jdbc.update("""
                    UPDATE site_release SET confirmed_at=CURRENT_TIMESTAMP,
                        cover_status='PENDING', cover_next_at=CURRENT_TIMESTAMP
                    WHERE id=? AND confirmed_at IS NULL AND expires_at>CURRENT_TIMESTAMP
                    """, id);
            if (confirmed != 1) {
                throw expired();
            }
            if (jdbc.update("UPDATE site_state SET release_id=? WHERE app_id=?", id, target.appId()) == 0) {
                jdbc.update("INSERT INTO site_state (app_id, release_id) VALUES (?, ?)", target.appId(), id);
            }
            jdbc.update("UPDATE app SET deploy_key=?, deployed_time=CURRENT_TIMESTAMP WHERE id=?",
                    locked.deployKey(), target.appId());
            return deployUrl(locked.deployKey());
        });
    }

    public String publishedKey(String deployKey) {
        if (deployKey == null || !deployKey.matches("[a-zA-Z0-9_-]{1,16}")) {
            return null;
        }
        return jdbc.query("""
                SELECT r.storage_key, a.deploy_key FROM app a
                JOIN site_state s ON s.app_id=a.id
                JOIN site_release r ON r.id=s.release_id AND r.app_id=a.id
                WHERE a.deploy_key=? AND r.deploy_key=? AND a.is_deleted=0 AND r.confirmed_at IS NOT NULL
                """, rs -> rs.next() && deployKey.equals(rs.getString(2)) ? rs.getString(1) : null,
                deployKey, deployKey);
    }

    public String deployUrl(String deployKey) {
        return versions.origin() + "/s/" + deployKey + "/";
    }

    private Target target(AppDeployRequest req, UserLoginVO user) {
        if (user == null || user.getId() == null) {
            throw new BusinessException(ErrorCode.NOT_LOGIN);
        }
        if (req == null || req.getAppId() == null || req.getMessageId() == null) {
            throw new BusinessException(ErrorCode.PARAMS_MISSING, "请指定应用及发布版本");
        }
        return new Target(req.getAppId(), req.getMessageId(), user.getId());
    }

    private Online ownedApp(Target target, boolean lock) {
        return jdbc.query("""
                SELECT a.user_id, a.deploy_key, s.release_id FROM app a
                LEFT JOIN site_state s ON s.app_id=a.id WHERE a.id=? AND a.is_deleted=0
                """ + (lock ? " FOR UPDATE" : ""), rs -> {
            if (!rs.next()) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "应用不存在");
            }
            if (rs.getLong("user_id") != target.userId()) {
                throw new BusinessException(ErrorCode.NO_PERMISSION, "仅应用所有者可发布");
            }
            return new Online(rs.getString("deploy_key"), rs.getString("release_id"));
        }, target.appId());
    }

    private Release release(Target target, String id, boolean lock) {
        return jdbc.query("""
                SELECT id, storage_key, digest, deploy_key, previous_deploy_key, previous_release_id,
                       confirmed_at, expires_at<=CURRENT_TIMESTAMP AS expired
                FROM site_release WHERE id=? AND app_id=? AND user_id=? AND message_id=?
                """ + (lock ? " FOR UPDATE" : ""), rs -> {
            if (!rs.next() || !id.equals(rs.getString("id"))) {
                throw new BusinessException(ErrorCode.PARAMS_INVALID, "发布确认与应用或版本不匹配");
            }
            boolean confirmed = rs.getTimestamp("confirmed_at") != null;
            if (!confirmed && rs.getBoolean("expired")) {
                throw expired();
            }
            return new Release(rs.getString("storage_key"), rs.getString("digest"), rs.getString("deploy_key"),
                    new Online(rs.getString("previous_deploy_key"), rs.getString("previous_release_id")), confirmed);
        }, id, target.appId(), target.userId(), target.messageId());
    }

    private void verifyDist(String key, String digest) {
        try {
            if (digest == null || digest.isBlank() || !digest.equals(builder.digest(versions.dist(key)))) {
                throw changedDist();
            }
        } catch (SiteBuilder.Failure e) {
            throw new BusinessException(ErrorCode.BUSINESS_ERROR, "无法校验版本产物，请检查构建文件");
        }
    }

    private BusinessException changedDist() {
        return new BusinessException(ErrorCode.DATA_CONFLICT, "版本产物已变化，请重新校验");
    }

    private BusinessException expired() {
        return new BusinessException(ErrorCode.DATA_CONFLICT, "发布确认已过期，请重新确认");
    }

    private record Target(long appId, long messageId, long userId) {}
    private record Online(String deployKey, String releaseId) {}
    private record Release(String key, String digest, String deployKey, Online previous, boolean confirmed) {}
}
