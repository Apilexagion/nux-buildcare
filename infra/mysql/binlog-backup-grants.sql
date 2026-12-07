-- 仅供核实为本项目独占的MySQL 8.4.9实例；这是人工审阅模板，不被Compose自动执行。
-- 先用本机受保护管理连接独立创建下面两个账号，设置高熵密码及REQUIRE SSL，
-- 并把 '%' 替换为实际专用备份节点的最小host范围；不得复用/修改API运行账号。
-- 密码只存受保护defaults文件；本模板故意不包含CREATE USER或示例密码。
-- 若账号有其他授权/角色/GRANT OPTION，应停止并新建独立账号，不盲目REVOKE旧业务账号。

GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'buildcare_binlog'@'%';

-- 一致性全备：仅InnoDB，操作员维持DDL冻结；source-data=2需要短时FLUSH TABLES读锁。
GRANT SELECT, SHOW VIEW, TRIGGER ON nux_buildcare.* TO 'buildcare_fullbackup'@'%';
GRANT FLUSH_TABLES, REPLICATION CLIENT ON *.* TO 'buildcare_fullbackup'@'%';

-- 不授予FILE、SUPER、SHUTDOWN、BINLOG_ADMIN、GRANT OPTION或任何清理权限。
-- 流账号无FLUSH_TABLES/RELOAD，不轮转或purge源日志；源端定期轮转另行安排与验收。
