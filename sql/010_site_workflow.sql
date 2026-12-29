USE `ai_coding_station_memo`;

-- One row per migrated app. Editing and publishing advance independently.
CREATE TABLE IF NOT EXISTS site_state (
    app_id BIGINT PRIMARY KEY,
    edit_id BIGINT NULL,
    release_id VARCHAR(36) NULL,
    FOREIGN KEY (app_id) REFERENCES app(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS site_run (
    run_id VARCHAR(36) PRIMARY KEY,
    app_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    request_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) NOT NULL,
    base_id BIGINT NULL,
    expected_edit_id BIGINT NULL,
    intent VARCHAR(20),
    publish_requested BOOLEAN NOT NULL DEFAULT FALSE,
    stage VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    error_code VARCHAR(48),
    failure VARCHAR(512),
    user_message_id BIGINT,
    message_id BIGINT,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (user_id,app_id,request_id),
    INDEX ix_site_timeout (status,created_at),
    INDEX ix_site_retry (session_id,user_message_id),
    FOREIGN KEY (app_id) REFERENCES app(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS site_version (
    message_id BIGINT PRIMARY KEY,
    app_id BIGINT NOT NULL,
    session_id BIGINT NOT NULL,
    base_id BIGINT NULL,
    run_id VARCHAR(36) UNIQUE,
    storage_key VARCHAR(36) NOT NULL UNIQUE,
    digest VARCHAR(128) NOT NULL,
    assets JSON NOT NULL,
    validation JSON NOT NULL,
    builder VARCHAR(48) NOT NULL,
    created_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),
    INDEX ix_site_timeline (app_id,session_id,message_id),
    FOREIGN KEY (app_id) REFERENCES app(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Full-file replies may exceed TEXT's 64 KiB, especially for multilingual pages.
SET @site_history_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
            AND table_name='chat_history' AND column_name='message' AND data_type='text'),
    'ALTER TABLE chat_history MODIFY message MEDIUMTEXT NOT NULL', 'SELECT 1');
PREPARE site_history_stmt FROM @site_history_ddl;
EXECUTE site_history_stmt;
DEALLOCATE PREPARE site_history_stmt;
