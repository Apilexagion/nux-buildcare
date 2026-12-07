-- P3整改与隐蔽：历史无人员/项目外键，归档与停用不删除业务证据。
CREATE TABLE rectifications (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 title VARCHAR(80) NOT NULL, area VARCHAR(100) NOT NULL, requirement VARCHAR(500) NOT NULL,
 due_date DATE NULL, status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 responsible_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 initiator_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 before_file_ids JSON NOT NULL, latest_submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL, version BIGINT NOT NULL DEFAULT 1,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), deleted_at TIMESTAMP(6) NULL,
 KEY ix_rectifications_project (project_id,deleted_at,status,created_at,id),
 KEY ix_rectifications_review (status,deleted_at,created_at,id),
 CONSTRAINT ck_rectifications_status CHECK (status IN ('PENDING','REVIEW','REWORK','CLOSED')),
 CONSTRAINT ck_rectifications_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE rectification_submissions (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 rectification_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 submitted_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 attempt_number INT NOT NULL, after_file_ids JSON NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_rectification_attempt (rectification_id,attempt_number), KEY ix_rectification_submissions (rectification_id,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE rectification_reviews (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 rectification_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reviewer_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 decision VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, note VARCHAR(500) NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_rectification_review_submission (submission_id),
 KEY ix_rectification_reviews (rectification_id,created_at,id),
 CONSTRAINT ck_rectification_decision CHECK (decision IN ('APPROVE','REJECT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE hidden_records (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 uploader_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 area VARCHAR(100) NULL, description VARCHAR(500) NOT NULL, captured_at TIMESTAMP(6) NULL,
 file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version BIGINT NOT NULL DEFAULT 1,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), deleted_at TIMESTAMP(6) NULL,
 UNIQUE KEY uk_hidden_file (file_id), KEY ix_hidden_records_project (project_id,deleted_at,created_at,id),
 CONSTRAINT ck_hidden_records_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE hidden_record_versions (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 hidden_record_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 record_version BIGINT NOT NULL, area VARCHAR(100) NULL, description VARCHAR(500) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_hidden_version (hidden_record_id,record_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE business_command_keys (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 operation VARCHAR(120) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 idempotency_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 response_json JSON NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_business_command (actor_id,operation,idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE business_audit_events (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 action VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 before_snapshot JSON NULL, after_snapshot JSON NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 KEY ix_business_audit_resource (resource_type,resource_id,id), KEY ix_business_audit_project (project_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TRIGGER rectifications_versions BEFORE UPDATE ON rectifications FOR EACH ROW SET NEW.version=OLD.version+1;
CREATE TRIGGER hidden_records_versions BEFORE UPDATE ON hidden_records FOR EACH ROW SET NEW.version=OLD.version+1;
CREATE TRIGGER rectification_submissions_no_update BEFORE UPDATE ON rectification_submissions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER rectification_submissions_no_delete BEFORE DELETE ON rectification_submissions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER rectification_reviews_no_update BEFORE UPDATE ON rectification_reviews
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER rectification_reviews_no_delete BEFORE DELETE ON rectification_reviews
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER hidden_record_versions_no_update BEFORE UPDATE ON hidden_record_versions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER hidden_record_versions_no_delete BEFORE DELETE ON hidden_record_versions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER business_command_keys_no_update BEFORE UPDATE ON business_command_keys
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER business_command_keys_no_delete BEFORE DELETE ON business_command_keys
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER business_audit_no_update BEFORE UPDATE ON business_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER business_audit_no_delete BEFORE DELETE ON business_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
