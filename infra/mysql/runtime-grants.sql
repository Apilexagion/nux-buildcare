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
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.files TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.file_uploads TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.file_upload_parts TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.file_transfer_jobs TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.file_links TO 'buildcare_runtime'@'%';
GRANT SELECT,UPDATE ON nux_buildcare.file_capacity TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.file_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.rectifications TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.rectification_submissions TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.rectification_reviews TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.hidden_records TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.hidden_record_versions TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.aftersales TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.aftersale_submissions TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.aftersale_reviews TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.super_data_revisions TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.super_deleted_records TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.business_command_keys TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.business_audit_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.business_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.work_todos TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.notification_outbox TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.file_archive_objects TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT,UPDATE ON nux_buildcare.file_archive_jobs TO 'buildcare_runtime'@'%';
-- NAS回执仅独立归档账号可追加；普通HTTP运行账号只能读已有回执。
GRANT SELECT ON nux_buildcare.file_archive_receipts TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.file_archive_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.notification_attempt_events TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.notification_daily_buckets TO 'buildcare_runtime'@'%';
GRANT SELECT,INSERT ON nux_buildcare.notification_daily_items TO 'buildcare_runtime'@'%';
-- 人工补发仅记录精确一次授权；历史记录不可更新或删除。
GRANT SELECT,INSERT ON nux_buildcare.notification_manual_retries TO 'buildcare_runtime'@'%';
