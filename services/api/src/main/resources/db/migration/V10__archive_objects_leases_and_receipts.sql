-- P5候选：固定原件版本1；业务提交版本不能充当存储版本。无删除、清理或配额释放入口。
ALTER TABLE files ADD COLUMN storage_version BIGINT NOT NULL DEFAULT 1,
 ADD CONSTRAINT ck_files_storage_version CHECK (storage_version=1);

CREATE TABLE file_archive_objects (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 storage_version BIGINT NOT NULL,
 variant VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 byte_size BIGINT NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 archive_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 receipt_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_archive_variant (file_id,storage_version,variant),
 KEY ix_archive_project (project_id,file_id),
 CONSTRAINT fk_archive_file FOREIGN KEY (file_id) REFERENCES files(id),
 CONSTRAINT ck_archive_version CHECK (storage_version=1),
 CONSTRAINT ck_archive_variant CHECK (variant IN ('ORIGINAL','THUMBNAIL','PREVIEW')),
 CONSTRAINT ck_archive_bytes CHECK (byte_size BETWEEN 1 AND 52428800),
 CONSTRAINT ck_archive_object_state CHECK (archive_state IN ('PENDING','ARCHIVING','NAS_VERIFIED'))
) ENGINE=InnoDB;

CREATE TABLE file_archive_jobs (
 object_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 job_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
 attempt_count INT NOT NULL DEFAULT 0,
 lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 lease_until TIMESTAMP(6) NULL,
 next_attempt_at TIMESTAMP(6) NULL,
 last_error VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 KEY ix_archive_due (job_state,next_attempt_at,lease_until),
 CONSTRAINT fk_archive_job_object FOREIGN KEY (object_id) REFERENCES file_archive_objects(id),
 CONSTRAINT ck_archive_job_state CHECK (job_state IN ('PENDING','RUNNING','RETRY_WAIT','DONE')),
 CONSTRAINT ck_archive_attempts CHECK (attempt_count>=0)
) ENGINE=InnoDB;

CREATE TABLE file_archive_receipts (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 object_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 storage_version BIGINT NOT NULL,
 variant VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 byte_size BIGINT NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 object_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 manifest_key VARCHAR(192) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 manifest_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 storage_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 nas_verified BOOLEAN NOT NULL,
 mount_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 verified_at TIMESTAMP(6) NOT NULL,
 recovered BOOLEAN NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_archive_receipt (object_id,lease_owner),
 KEY ix_archive_receipt_file (file_id,storage_version,variant,created_at),
 CONSTRAINT fk_archive_receipt_object FOREIGN KEY (object_id) REFERENCES file_archive_objects(id),
 CONSTRAINT ck_archive_receipt_verified CHECK (nas_verified=TRUE AND storage_kind='NAS_NETWORK_MOUNT'),
 CONSTRAINT ck_archive_receipt_version CHECK (storage_version=1),
 CONSTRAINT ck_archive_receipt_variant CHECK (variant IN ('ORIGINAL','THUMBNAIL','PREVIEW')),
 CONSTRAINT ck_archive_receipt_bytes CHECK (byte_size BETWEEN 1 AND 52428800)
) ENGINE=InnoDB;

CREATE TABLE file_archive_events (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 object_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 action VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 KEY ix_archive_events_file (file_id,id)
) ENGINE=InnoDB;

CREATE TRIGGER file_archive_receipts_no_update BEFORE UPDATE ON file_archive_receipts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER file_archive_receipts_no_delete BEFORE DELETE ON file_archive_receipts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER file_archive_events_no_update BEFORE UPDATE ON file_archive_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER file_archive_events_no_delete BEFORE DELETE ON file_archive_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
