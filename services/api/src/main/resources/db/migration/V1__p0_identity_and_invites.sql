CREATE TABLE p0_users (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    display_name VARCHAR(100) NOT NULL,
    role VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT ck_p0_user_role CHECK (role IN ('SUPER_ADMIN','ADMIN','PROJECT_MANAGER','DESIGNER','WORKER','CUSTOMER','AFTERSALES_REVIEWER')),
    CONSTRAINT ck_p0_user_status CHECK (status IN ('ACTIVE','DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE p0_user_identities (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_key VARCHAR(128) NOT NULL,
    external_id VARCHAR(256) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_p0_external_identity (provider, tenant_key, external_id),
    UNIQUE KEY uk_p0_user_provider (user_id, provider, tenant_key),
    CONSTRAINT fk_p0_identity_user FOREIGN KEY (user_id) REFERENCES p0_users(id),
    CONSTRAINT ck_p0_identity_provider CHECK (provider IN ('wecom','wechat'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE p0_identity_invites (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    target_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tenant_key VARCHAR(128) NOT NULL,
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    verification_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    verification_attempts INT NOT NULL DEFAULT 0,
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    revoked_at TIMESTAMP(6) NULL,
    issued_by VARCHAR(100) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_p0_invite_token (token_hash),
    KEY ix_p0_invite_target (target_user_id),
    CONSTRAINT fk_p0_invite_user FOREIGN KEY (target_user_id) REFERENCES p0_users(id),
    CONSTRAINT ck_p0_invite_provider CHECK (provider IN ('wecom','wechat')),
    CONSTRAINT ck_p0_invite_attempts CHECK (verification_attempts BETWEEN 0 AND 5)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE p0_auth_audit (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    action VARCHAR(64) NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY ix_p0_audit_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
