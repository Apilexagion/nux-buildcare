-- 必须先由受控管理会话创建专用 buildcare_runtime 账号，密码仅在本机安全配置。
-- 此文件只向该账号授予本项目所需逐表权限，不创建/改密码，不修改已有buildcare账号。
-- 先运行 JAR --migrate-only，再执行本文件；运行API必须 SPRING_FLYWAY_ENABLED=false。
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.p0_users TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.p0_user_identities TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.p0_identity_invites TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.p0_auth_audit TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.p0_oauth_diagnostics TO 'buildcare_runtime'@'%';
GRANT SELECT,UPDATE ON nux_buildcare.personnel_security_lock TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.personnel_audit_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.projects TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,DELETE ON nux_buildcare.project_members TO 'buildcare_runtime'@'%';
GRANT SELECT ON nux_buildcare.flyway_schema_history TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.project_audit_events TO 'buildcare_runtime'@'%';
