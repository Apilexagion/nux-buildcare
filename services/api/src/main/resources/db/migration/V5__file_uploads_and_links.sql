-- P3上传分为本地可恢复会话和独立微盘任务；取消不删除原件、远端文件或历史。
CREATE TABLE files (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    uploader_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_name VARCHAR(150) NOT NULL,
    media_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    byte_size BIGINT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'RECEIVING',
    wedrive_file_id VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL,
    thumbnail_ready BOOLEAN NOT NULL DEFAULT FALSE,
    preview_ready BOOLEAN NOT NULL DEFAULT FALSE,
    derivative_error VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    KEY ix_files_project (project_id,created_at,id),
    CONSTRAINT ck_files_size CHECK (byte_size BETWEEN 1 AND 52428800),
    CONSTRAINT ck_files_purpose CHECK (purpose IN ('RECTIFICATION_BEFORE','RECTIFICATION_AFTER','HIDDEN')),
    CONSTRAINT ck_files_state CHECK (storage_state IN ('RECEIVING','TEMP_READY','UPLOADING','VERIFYING','WEDRIVE_READY','RECOVERY_REQUIRED','CANCELLED','EXPIRED','ARCHIVING','NAS_VERIFIED','CLEAN_ELIGIBLE','WEDRIVE_REMOVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE file_uploads (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    expires_at TIMESTAMP(6) NOT NULL,
    part_count INT NOT NULL,
    completed_at TIMESTAMP(6) NULL,
    cancelled_at TIMESTAMP(6) NULL,
    last_error VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_upload_file FOREIGN KEY (file_id) REFERENCES files(id),
    CONSTRAINT ck_upload_part_count CHECK (part_count BETWEEN 1 AND 25)
) ENGINE=InnoDB;

CREATE TABLE file_upload_parts (
    upload_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    part_index INT NOT NULL,
    byte_size INT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (upload_id,part_index),
    CONSTRAINT fk_upload_part FOREIGN KEY (upload_id) REFERENCES file_uploads(id),
    CONSTRAINT ck_upload_part CHECK (part_index BETWEEN 1 AND 25 AND byte_size BETWEEN 1 AND 2097152)
) ENGINE=InnoDB;

CREATE TABLE file_transfer_jobs (
    file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    job_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    lease_until TIMESTAMP(6) NULL,
    next_attempt_at TIMESTAMP(6) NULL,
    last_error VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_transfer_file FOREIGN KEY (file_id) REFERENCES files(id),
    CONSTRAINT ck_transfer_state CHECK (job_state IN ('PENDING','RUNNING','RETRY_WAIT','RECOVERY_REQUIRED','DONE','CANCELLED')),
    KEY ix_transfer_ready (job_state,next_attempt_at)
) ENGINE=InnoDB;

CREATE TABLE file_links (
    file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_type VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    purpose VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_by CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_link_file FOREIGN KEY (file_id) REFERENCES files(id),
    CONSTRAINT ck_link_type CHECK (resource_type IN ('RECTIFICATION','HIDDEN')),
    KEY ix_file_link_resource (resource_type,resource_id,purpose)
) ENGINE=InnoDB;

-- 本应用账本；不冒充企业实际配额或已释放容量。远端不确定时保留预留。
CREATE TABLE file_capacity (
    id TINYINT PRIMARY KEY,
    reserved_bytes BIGINT NOT NULL DEFAULT 0,
    stored_bytes BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_capacity_id CHECK (id=1),
    CONSTRAINT ck_capacity_nonnegative CHECK (reserved_bytes>=0 AND stored_bytes>=0)
) ENGINE=InnoDB;
INSERT INTO file_capacity(id) VALUES(1);

CREATE TABLE file_events (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    action VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_file_events_file (file_id,id)
) ENGINE=InnoDB;
CREATE TRIGGER file_events_no_update BEFORE UPDATE ON file_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER file_events_no_delete BEFORE DELETE ON file_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
