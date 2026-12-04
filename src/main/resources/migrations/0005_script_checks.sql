CREATE TABLE IF NOT EXISTS script_checks (
    service_id BIGINT NOT NULL PRIMARY KEY,
    script_key VARCHAR(120) NOT NULL,
    interval_seconds INT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    revision CHAR(36) NOT NULL,
    last_checked_at TIMESTAMP NULL,
    last_exit_ok BOOLEAN,
    last_message VARCHAR(200),
    FOREIGN KEY (service_id) REFERENCES services(id) ON DELETE CASCADE
);
