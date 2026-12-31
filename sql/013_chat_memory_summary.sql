USE `ai_coding_station_memo`;

-- Long-term overflow memory. Redis only caches this row; MySQL is the source of truth.
CREATE TABLE IF NOT EXISTS chat_memory_summary (
    scope VARCHAR(16) NOT NULL COMMENT 'agent or app',
    session_id BIGINT NOT NULL COMMENT 'agent_chat_session.id or chat_session.id',
    summarized_until_id BIGINT NOT NULL COMMENT 'last message id included in the summary',
    summary TEXT NOT NULL COMMENT 'text reinjected after the near window overflows',
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (scope, session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话超窗摘要';
