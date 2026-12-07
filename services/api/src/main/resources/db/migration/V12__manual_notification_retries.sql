CREATE TABLE notification_manual_retries (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    outbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    next_attempt_number INT NOT NULL,
    actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(200) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_notification_manual_retry (outbox_id,next_attempt_number),
    KEY ix_notification_manual_retry_outbox (outbox_id,created_at),
    CONSTRAINT ck_notification_manual_retry_attempt CHECK (next_attempt_number > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TRIGGER notification_manual_retries_no_update BEFORE UPDATE ON notification_manual_retries
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Manual retry records are immutable';
CREATE TRIGGER notification_manual_retries_no_delete BEFORE DELETE ON notification_manual_retries
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Manual retry records are immutable';
