-- P4售后四态；历史无级联外键，角色变化、停用、交接与软删不得抹除维修证据。
CREATE TABLE aftersales (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 title VARCHAR(100) NOT NULL,
 area VARCHAR(100) NOT NULL,
 description VARCHAR(1000) NOT NULL,
 status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 responsible_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 initiator_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 before_file_ids JSON NOT NULL,
 latest_submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 version BIGINT NOT NULL DEFAULT 1,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 deleted_at TIMESTAMP(6) NULL,
 KEY ix_aftersales_project (project_id,deleted_at,status,created_at,id),
 KEY ix_aftersales_review (status,deleted_at,created_at,id),
 CONSTRAINT ck_aftersales_status CHECK (status IN ('PENDING','REVIEW','REWORK','CLOSED')),
 CONSTRAINT ck_aftersales_version CHECK (version>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE aftersale_submissions (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 aftersale_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 submitted_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 attempt_number INT NOT NULL,
 repair_cause VARCHAR(2000) NOT NULL,
 repair_method VARCHAR(2000) NOT NULL,
 repair_result VARCHAR(2000) NOT NULL,
 after_file_ids JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_aftersale_submission_attempt (aftersale_id,attempt_number),
 KEY ix_aftersale_submissions (aftersale_id,created_at,id),
 CONSTRAINT ck_aftersale_attempt CHECK (attempt_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE aftersale_reviews (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 aftersale_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reviewer_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 decision VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 note VARCHAR(500) NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_aftersale_review_submission (submission_id),
 KEY ix_aftersale_reviews (aftersale_id,created_at,id),
 CONSTRAINT ck_aftersale_decision CHECK (decision IN ('APPROVE','REJECT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TRIGGER aftersales_versions BEFORE UPDATE ON aftersales FOR EACH ROW SET NEW.version=OLD.version+1;
CREATE TRIGGER aftersale_submissions_no_update BEFORE UPDATE ON aftersale_submissions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER aftersale_submissions_no_delete BEFORE DELETE ON aftersale_submissions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER aftersale_reviews_no_update BEFORE UPDATE ON aftersale_reviews
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER aftersale_reviews_no_delete BEFORE DELETE ON aftersale_reviews
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
-- 本迁移尚未发布；整合售后附件用途，既有V5迁移保持原字节。
ALTER TABLE files DROP CHECK ck_files_purpose,
    ADD CONSTRAINT ck_files_purpose CHECK (purpose IN ('RECTIFICATION_BEFORE','RECTIFICATION_AFTER','HIDDEN','AFTERSALE_BEFORE','AFTERSALE_AFTER'));
ALTER TABLE file_links DROP CHECK ck_link_type,
    ADD CONSTRAINT ck_link_type CHECK (resource_type IN ('RECTIFICATION','HIDDEN','AFTERSALE'));

