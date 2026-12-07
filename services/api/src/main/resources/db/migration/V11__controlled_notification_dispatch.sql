-- 仅受控前向迁移。旧队列没有身份/权限快照，禁止升级后自动补发；既往发送中结果保守UNKNOWN。
ALTER TABLE notification_outbox
 ADD COLUMN notification_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'EVENT',
 ADD COLUMN recipient_permission_version BIGINT NULL,
 ADD COLUMN recipient_identity_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD COLUMN recipient_identity_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD COLUMN resource_version BIGINT NULL,
 ADD COLUMN resource_submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD COLUMN lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 ADD CONSTRAINT ck_notification_kind CHECK (notification_kind IN ('EVENT','DAILY'));
UPDATE notification_outbox SET status='UNKNOWN',last_error_code='LEGACY_SEND_OUTCOME_UNKNOWN',lease_until=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE status='SENDING';
UPDATE notification_outbox SET status='BLOCKED',last_error_code='LEGACY_REVALIDATION_REQUIRED',lease_until=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE status IN ('PENDING','FAILED','BLOCKED');

CREATE TABLE notification_attempt_events (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 outbox_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 attempt_number INT NOT NULL,
 lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 stage VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 platform_message_id VARCHAR(256) NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_notification_attempt_stage (outbox_id,attempt_number,stage),
 KEY ix_notification_attempt_history (outbox_id,id),
 CONSTRAINT ck_notification_attempt_stage CHECK (stage IN ('CLAIMED','SEND_STARTED','SENT','FAILED','RATE_LIMITED','UNKNOWN','CANCELED','BLOCKED')),
 CONSTRAINT ck_notification_attempt_number CHECK (attempt_number > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE notification_daily_buckets (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 recipient_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 day_bucket DATE NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_notification_daily_recipient (recipient_user_id,day_bucket)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE notification_daily_items (
 bucket_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 PRIMARY KEY (bucket_id,resource_type,resource_id),
 CONSTRAINT ck_notification_daily_resource CHECK (resource_type IN ('RECTIFICATION','AFTERSALE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TRIGGER notification_attempts_no_update BEFORE UPDATE ON notification_attempt_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER notification_attempts_no_delete BEFORE DELETE ON notification_attempt_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER notification_daily_buckets_no_update BEFORE UPDATE ON notification_daily_buckets
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER notification_daily_buckets_no_delete BEFORE DELETE ON notification_daily_buckets
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER notification_daily_items_no_update BEFORE UPDATE ON notification_daily_items
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER notification_daily_items_no_delete BEFORE DELETE ON notification_daily_items
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
