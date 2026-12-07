-- 由受控管理会话先创建独立 buildcare_archive 账号并安全配置密码/TLS和来源网络。
-- 不创建账号、不改密码、不运行迁移，不给HTTP账号复用。账号若限定了Host，须核对并替换下方所有'%'。
-- 先受控执行V1--V11迁移及备份恢复验证；worker只读检查版本，绝不执行Flyway。
-- 必须与 ArchiveWorkerRuntime.REQUIRED 完全一致，CURRENT_ROLE()必须为NONE。
-- 这是仅增加列级授权的脚本，不会收窄既有表级/全局权限；已有账号须先受控审查并移除超额权限，直至SHOW GRANTS精确匹配，否则worker拒绝启动。
GRANT SELECT (id,project_id,storage_version,byte_size,sha256,storage_state,wedrive_file_id,thumbnail_ready,preview_ready,created_at),
      UPDATE (storage_state)
ON nux_buildcare.files TO 'buildcare_archive'@'%';
GRANT SELECT (id,file_id,project_id,storage_version,variant,byte_size,sha256,archive_state,receipt_id),
      INSERT (id,file_id,project_id,storage_version,variant,byte_size,sha256),
      UPDATE (archive_state,receipt_id)
ON nux_buildcare.file_archive_objects TO 'buildcare_archive'@'%';
GRANT SELECT (object_id,job_state,attempt_count,lease_owner,lease_until,next_attempt_at,updated_at),
      INSERT (object_id),
      UPDATE (job_state,attempt_count,lease_owner,lease_until,next_attempt_at,last_error)
ON nux_buildcare.file_archive_jobs TO 'buildcare_archive'@'%';
GRANT SELECT (id,object_id,lease_owner,manifest_sha256),
      INSERT (id,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,object_key,lease_owner,manifest_key,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered)
ON nux_buildcare.file_archive_receipts TO 'buildcare_archive'@'%';
GRANT INSERT (file_id,object_id,action,lease_owner,error_code)
ON nux_buildcare.file_archive_events TO 'buildcare_archive'@'%';
GRANT SELECT (version,success,script)
ON nux_buildcare.flyway_schema_history TO 'buildcare_archive'@'%';
-- 禁止库级/全局权限、角色、DDL、DELETE、回执/事件UPDATE和GRANT OPTION。
-- 本文件不撤销既有权限；不能把已有账号上更宽的表级授权与本列级授权叠加后当成已收敛。
-- HTTP buildcare_runtime 对 file_archive_receipts 仍只能SELECT，详见runtime-grants.sql。
