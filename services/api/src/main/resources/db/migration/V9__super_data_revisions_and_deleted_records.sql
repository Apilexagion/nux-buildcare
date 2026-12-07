-- P4超管更正/逻辑留档，不提供恢复、物理擦除或NAS_VERIFIED声明。
ALTER TABLE projects ADD COLUMN deleted_at TIMESTAMP(6) NULL,
 ADD KEY ix_projects_deleted (deleted_at,created_at,id);

CREATE TABLE super_data_revisions (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 resource_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reason VARCHAR(500) NOT NULL,
 request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 previous_version BIGINT NOT NULL,
 resulting_version BIGINT NOT NULL,
 before_snapshot JSON NOT NULL,
 after_snapshot JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 KEY ix_super_revisions_resource (resource_kind,resource_id,created_at,id),
 CONSTRAINT ck_super_revisions_kind CHECK (resource_kind IN ('project','person','rectification','aftersale','hidden')),
 CONSTRAINT ck_super_revisions_version CHECK (previous_version>0 AND resulting_version>previous_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE super_deleted_records (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 resource_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 actor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reason VARCHAR(500) NOT NULL,
 request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 record_version BIGINT NOT NULL,
 snapshot JSON NOT NULL,
 effects JSON NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY uk_super_deleted_resource (resource_kind,resource_id),
 KEY ix_super_deleted_created (created_at,id),
 CONSTRAINT ck_super_deleted_kind CHECK (resource_kind IN ('project','person','rectification','aftersale','hidden')),
 CONSTRAINT ck_super_deleted_version CHECK (record_version>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TRIGGER super_data_revisions_no_update BEFORE UPDATE ON super_data_revisions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER super_data_revisions_no_delete BEFORE DELETE ON super_data_revisions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER super_deleted_records_no_update BEFORE UPDATE ON super_deleted_records
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER super_deleted_records_no_delete BEFORE DELETE ON super_deleted_records
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
