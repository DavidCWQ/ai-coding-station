-- 预发布记录在确认后直接成为发布记录；未确认的记录不参与站点解析和截图。
USE `ai_coding_station_memo`;

CREATE TABLE IF NOT EXISTS `site_release` (
    `id`                  VARCHAR(36)  NOT NULL PRIMARY KEY COMMENT '确认 ID，同时是发布 ID',
    `app_id`              BIGINT       NOT NULL,
    `user_id`             BIGINT       NOT NULL,
    `message_id`          BIGINT       NOT NULL,
    `storage_key`         VARCHAR(36)  NOT NULL,
    `digest`              VARCHAR(128) NOT NULL,
    `previous_release_id` VARCHAR(36)  NULL,
    `previous_deploy_key` VARCHAR(16)  NULL,
    `deploy_key`          VARCHAR(16)  NOT NULL,
    `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `expires_at`          DATETIME     NOT NULL,
    `confirmed_at`        DATETIME     NULL,
    `cover_status`        VARCHAR(16)  NULL COMMENT 'PENDING/RUNNING/READY/FAILED/STALE',
    `cover_attempts`      INT          NOT NULL DEFAULT 0,
    `cover_next_at`       DATETIME     NULL COMMENT '下次可执行时间，执行中表示租约截止时间',
    KEY `idx_site_release_app` (`app_id`, `confirmed_at`),
    KEY `idx_site_release_cover` (`cover_status`, `cover_next_at`),
    FOREIGN KEY (`app_id`) REFERENCES `app` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站点发布确认与封面补偿';
