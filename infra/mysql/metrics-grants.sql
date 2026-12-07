-- 仅模板：由受控管理会话先创建独立 buildcare_metrics 账号，使用REQUIRE SSL并限定来源Host。
-- 密码只写本机专用defaults文件；不创建/改密码，不修改现有运行账号，不在生产自动执行。
-- 将下列全部'%'替换为核实的同一来源Host。采集器拒绝角色、额外权限及非列级SELECT。
-- 本脚本只增加权限，不能收窄旧账号；已有超额权限需另行受控审查/撤销。
GRANT SELECT (status,lease_until,created_at)
ON nux_buildcare.notification_outbox TO 'buildcare_metrics'@'%';
GRANT SELECT (object_id,job_state,lease_until,next_attempt_at)
ON nux_buildcare.file_archive_jobs TO 'buildcare_metrics'@'%';
GRANT SELECT (id,created_at)
ON nux_buildcare.file_archive_objects TO 'buildcare_metrics'@'%';
GRANT SELECT (version,success)
ON nux_buildcare.flyway_schema_history TO 'buildcare_metrics'@'%';
-- SHOW GLOBAL STATUS / @@global.long_query_time不需要全局PROCESS/SELECT权限。
-- 禁止身份、消息、路径、照片、错误正文、租约token和审计表的读取；禁止任何写权限。
