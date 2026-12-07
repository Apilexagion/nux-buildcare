-- 只做前向扩展，沿用既有人员、真实身份与邀请；不创建种子人员。
ALTER TABLE p0_users
    ADD COLUMN phone VARCHAR(32) NULL,
    ADD COLUMN preferred_provider VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN permission_version BIGINT NOT NULL DEFAULT 1,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 1,
    ADD COLUMN deleted_at TIMESTAMP(6) NULL,
    ADD CONSTRAINT ck_p0_user_preferred_provider CHECK (preferred_provider IS NULL OR preferred_provider IN ('wecom','wechat')),
    ADD CONSTRAINT ck_p0_user_versions CHECK (permission_version > 0 AND version > 0),
    ADD KEY ix_p0_users_directory (deleted_at,status,role,created_at);

-- 仅单一既有来源可以无歧义回填；多来源绑定原样保留，未绑定不猜测来源。
UPDATE p0_users u JOIN (
    SELECT user_id, MIN(provider) AS provider FROM p0_user_identities
    GROUP BY user_id HAVING COUNT(DISTINCT provider)=1
) i ON i.user_id=u.id SET u.preferred_provider=i.provider;

CREATE TABLE personnel_security_lock (
    id TINYINT PRIMARY KEY,
    CONSTRAINT ck_personnel_singleton CHECK (id=1)
) ENGINE=InnoDB;
INSERT INTO personnel_security_lock(id) VALUES (1);

-- 这是P1经理/成员守卫所需的真实关系基础，不代表项目业务或P2已经实现。
CREATE TABLE projects (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    manager_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PREPARING',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    KEY ix_projects_manager (manager_id),
    CONSTRAINT fk_projects_manager FOREIGN KEY (manager_id) REFERENCES p0_users(id),
    CONSTRAINT ck_projects_status CHECK (status IN ('PREPARING','IN_PROGRESS','COMPLETED','PAUSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE project_members (
    project_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (project_id,user_id),
    KEY ix_project_members_user (user_id),
    CONSTRAINT fk_project_members_project FOREIGN KEY (project_id) REFERENCES projects(id),
    CONSTRAINT fk_project_members_user FOREIGN KEY (user_id) REFERENCES p0_users(id)
) ENGINE=InnoDB;

CREATE TABLE personnel_audit_events (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    action VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    before_snapshot JSON NULL,
    after_snapshot JSON NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_personnel_audit_created (created_at,id),
    KEY ix_personnel_audit_target (target_user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- 不给应用或超管提供审计改删通道；数据库也拒绝普通UPDATE/DELETE。
CREATE TRIGGER personnel_audit_no_update BEFORE UPDATE ON personnel_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER personnel_audit_no_delete BEFORE DELETE ON personnel_audit_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER p0_auth_audit_no_update BEFORE UPDATE ON p0_auth_audit
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';
CREATE TRIGGER p0_auth_audit_no_delete BEFORE DELETE ON p0_auth_audit
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Audit events are immutable';

CREATE TRIGGER p0_users_versions BEFORE UPDATE ON p0_users FOR EACH ROW
SET NEW.version=OLD.version+1,
    NEW.permission_version=OLD.permission_version +
        (NOT (NEW.role <=> OLD.role) OR NOT (NEW.status <=> OLD.status) OR NOT (NEW.deleted_at <=> OLD.deleted_at));
