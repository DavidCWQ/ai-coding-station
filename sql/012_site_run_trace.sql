USE `ai_coding_station_memo`;

-- What happened during a run, for the owner's timeline. Losing a row never affects the site itself.
CREATE TABLE IF NOT EXISTS site_run_trace (
    run_id VARCHAR(36) PRIMARY KEY,
    trace JSON NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (run_id) REFERENCES site_run(run_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
