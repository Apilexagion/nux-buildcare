-- P2项目基础前向扩展；可空业务字段兼容V3既有关系及测试夹具，不创建演示项目。
ALTER TABLE projects
    ADD COLUMN code VARCHAR(40) NULL,
    ADD COLUMN region_snapshot JSON NULL,
    ADD COLUMN detail_address VARCHAR(300) NULL,
    ADD COLUMN project_date DATE NULL,
    ADD COLUMN client_org VARCHAR(100) NULL,
    ADD COLUMN contact_name VARCHAR(80) NULL,
    ADD COLUMN contact_phone VARCHAR(40) NULL,
    ADD COLUMN area_square_meters DECIMAL(14,2) NULL,
    ADD COLUMN project_type VARCHAR(80) NULL,
    ADD COLUMN note VARCHAR(500) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 1,
    ADD UNIQUE KEY uk_projects_code (code),
    ADD KEY ix_projects_status_created (status,created_at,id),
    ADD CONSTRAINT ck_projects_area CHECK (area_square_meters IS NULL OR area_square_meters >= 0),
    ADD CONSTRAINT ck_projects_version CHECK (version > 0);

ALTER TABLE p0_identity_invites
    ADD COLUMN project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD KEY ix_p0_invites_project (project_id,target_user_id,created_at);

-- 无人员/项目外键：授权关系删除与后续业务归档不得删除操作历史。
CREATE TABLE project_audit_events (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    before_snapshot JSON NULL,
    after_snapshot JSON NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_project_audit_project (project_id,id),
    KEY ix_project_audit_created (created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TRIGGER projects_versions BEFORE UPDATE ON projects FOR EACH ROW SET NEW.version=OLD.version+1;
CREATE TRIGGER project_audit_no_update BEFORE UPDATE ON project_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER project_audit_no_delete BEFORE DELETE ON project_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
