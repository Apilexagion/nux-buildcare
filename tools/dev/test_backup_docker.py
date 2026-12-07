"""显式启用的全新 MySQL 夹具；不使用部署 Compose/.env/既有容器/宿主端口或卷。"""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).parent))
import verify_backup as verify

IMAGE = "mysql:8.4.9@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084"
ROOT = Path(__file__).absolute().parents[2]


@unittest.skipUnless(os.environ.get("BUILDCARE_BACKUP_DOCKER_TESTS") == "1", "MySQL 隔离备份恢复实测需显式启用")
class IsolatedBackupTests(unittest.TestCase):
    MAX_MIGRATION = 3
    EXPECTED_TABLES = 10
    @classmethod
    def command(cls, arguments, content=None, check=True):
        result = subprocess.run(arguments, input=content, capture_output=True, timeout=60)
        if check and result.returncode:
            raise AssertionError("隔离 MySQL 命令失败；未输出 SQL、数据或凭证。")
        return result

    @classmethod
    def sql(cls, text, *, schema=None, app=False, check=True):
        password = "MYSQL_PASSWORD" if app else "MYSQL_ROOT_PASSWORD"
        user = "buildcare" if app else "root"
        shell = 'MYSQL_PWD="$' + password + '" exec mysql --protocol=socket --binary-mode --default-character-set=utf8mb4 --batch --skip-column-names -u' + user
        if schema:
            shell += " --database=" + schema
        return cls.command(["docker", "exec", "-i", cls.container, "sh", "-c", shell], text.encode() if isinstance(text, str) else text, check=check)

    @classmethod
    def setUpClass(cls):
        if not shutil.which("docker"):
            raise AssertionError("显式要求 MySQL 实测，但找不到 Docker。")
        cls.container = "nux-buildcare-backup-test-" + uuid.uuid4().hex[:16]
        cls.temporary = tempfile.TemporaryDirectory(prefix="buildcare-backup-docker-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.addClassCleanup(lambda: cls.command(["docker", "rm", "-f", cls.container], check=False))
        # 不改 log_bin_trust_function_creators；普通应用账号导数据，root 仅在新库建审阅trigger。
        cls.command(["docker", "run", "-d", "--name", cls.container, "--label", "cn.meijia.buildcare.backup-test=true", "--network", "none", "--memory", "768m", "--cpus", "1", "--tmpfs", "/var/lib/mysql:rw,nosuid,nodev,size=512m",
                     "-e", "MYSQL_ROOT_PASSWORD=backup-test-root-fixture", "-e", "MYSQL_DATABASE=nux_buildcare", "-e", "MYSQL_USER=buildcare", "-e", "MYSQL_PASSWORD=backup-test-app-fixture", IMAGE])
        deadline = time.monotonic() + 120
        while cls.sql("SELECT 1;", schema="nux_buildcare", app=True, check=False).returncode:
            if time.monotonic() >= deadline:
                raise AssertionError("隔离 MySQL 未在期限内就绪。")
            time.sleep(1)
        for version in range(1, cls.MAX_MIGRATION + 1):
            migrations = list((ROOT / "services/api/src/main/resources/db/migration").glob(f"V{version}__*.sql"))
            if len(migrations) != 1: raise AssertionError("缺失或重复的已知迁移")
            cls.sql(migrations[0].read_bytes(), schema="nux_buildcare")
        cls.sql("CREATE TABLE flyway_schema_history(installed_rank int PRIMARY KEY,version varchar(50),description varchar(200),type varchar(20),script varchar(1000),checksum int,success boolean) ENGINE=InnoDB; INSERT INTO flyway_schema_history VALUES (1,'3','fixture','SQL','fixture',123,1); INSERT INTO p0_users(id,display_name,role,status) VALUES ('00000000-0000-0000-0000-000000000001','fixture-only','SUPER_ADMIN','ACTIVE'); INSERT INTO p0_auth_audit(action,user_id) VALUES ('FIXTURE','00000000-0000-0000-0000-000000000001');", schema="nux_buildcare")

        if cls.MAX_MIGRATION >= 4:
            cls.sql("INSERT INTO projects(id,name,manager_id) VALUES ('00000000-0000-0000-0000-000000000002','fixture-project','00000000-0000-0000-0000-000000000001'); INSERT INTO project_audit_events(project_id,actor_user_id,action) VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','FIXTURE');", schema="nux_buildcare")
        if cls.MAX_MIGRATION >= 7:
            cls.sql("INSERT INTO files(id,project_id,uploader_id,purpose,file_name,media_type,byte_size,sha256) VALUES ('00000000-0000-0000-0000-000000000003','00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001','HIDDEN','fixture.png','image/png',3,REPEAT('a',64)); INSERT INTO file_uploads(id,file_id,expires_at,part_count) VALUES ('00000000-0000-0000-0000-000000000004','00000000-0000-0000-0000-000000000003',TIMESTAMPADD(DAY,1,CURRENT_TIMESTAMP),1); INSERT INTO file_upload_parts(upload_id,part_index,byte_size,sha256) VALUES ('00000000-0000-0000-0000-000000000004',1,3,REPEAT('a',64)); UPDATE file_capacity SET reserved_bytes=3; INSERT INTO business_events(id,project_id,resource_type,resource_id,event_type,actor_user_id,responsible_user_id,initiator_user_id) VALUES ('00000000-0000-0000-0000-000000000005','00000000-0000-0000-0000-000000000002','HIDDEN','00000000-0000-0000-0000-000000000003','FIXTURE','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001'); INSERT INTO notification_outbox(id,event_id,recipient_user_id) VALUES ('00000000-0000-0000-0000-000000000006','00000000-0000-0000-0000-000000000005','00000000-0000-0000-0000-000000000001');", schema="nux_buildcare")

    def test_real_dump_restore_has_same_rows_and_immutable_triggers_under_binlog_trust_zero(self):
        dump = self.command(["docker", "exec", self.container, "sh", "-c", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --quick --skip-lock-tables --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 --hex-blob --triggers nux_buildcare']).stdout
        original = Path(self.temporary.name) / "original-fixture-mysqldump.sql"
        original.write_bytes(dump)
        plan = verify.normalize_dump(dump.decode("utf-8"))
        self.assertEqual(len(plan.rows), self.EXPECTED_TABLES)
        self.assertEqual(plan.rows["p0_users"], 1)
        self.assertEqual(plan.rows["p0_auth_audit"], 1)
        self.sql("CREATE DATABASE nux_buildcare_fixture_restore CHARACTER SET utf8mb4; GRANT ALL ON nux_buildcare_fixture_restore.* TO 'buildcare'@'%';")
        self.sql(plan.table_sql, schema="nux_buildcare_fixture_restore", app=True)
        self.sql(plan.trigger_sql, schema="nux_buildcare_fixture_restore")
        names = self.sql("SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA='nux_buildcare_fixture_restore' ORDER BY TRIGGER_NAME;", schema="nux_buildcare_fixture_restore", app=True).stdout.decode().splitlines()
        # MySQL排序规则和Python对下划线的排序不同；比较完整名称集合及数量。
        self.assertEqual(sorted(names), sorted(plan.trigger_names))
        for table, expected in plan.rows.items():
            actual = self.sql("SELECT COUNT(*) FROM " + verify.quoted(table), schema="nux_buildcare_fixture_restore", app=True).stdout.strip()
            self.assertEqual(int(actual), expected)
        self.assertNotEqual(self.sql("UPDATE p0_auth_audit SET action='MUTATED';", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
        self.assertNotEqual(self.sql("DELETE FROM p0_auth_audit;", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
        self.sql("UPDATE p0_users SET display_name='fixture-updated';", schema="nux_buildcare_fixture_restore", app=True)
        self.assertEqual(self.sql("SELECT version,permission_version FROM p0_users;", schema="nux_buildcare_fixture_restore", app=True).stdout.strip(), b"2\t1")
        self.sql("UPDATE p0_users SET status='DISABLED';", schema="nux_buildcare_fixture_restore", app=True)
        self.assertEqual(self.sql("SELECT version,permission_version FROM p0_users;", schema="nux_buildcare_fixture_restore", app=True).stdout.strip(), b"3\t2")
        if self.MAX_MIGRATION >= 4:
            self.assertEqual(len(plan.trigger_names), 24 if self.MAX_MIGRATION >= 7 else 8)
            self.assertNotEqual(self.sql("UPDATE project_audit_events SET action='MUTATED';", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
            self.assertNotEqual(self.sql("DELETE FROM project_audit_events;", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
            self.sql("UPDATE projects SET name='fixture-renamed';", schema="nux_buildcare_fixture_restore", app=True)
            self.assertEqual(self.sql("SELECT version FROM projects;", schema="nux_buildcare_fixture_restore", app=True).stdout.strip(), b"2")
            self.assertEqual(self.sql("SELECT name,version FROM projects;", schema="nux_buildcare", app=True).stdout.strip(), b"fixture-project\t1")
        if self.MAX_MIGRATION >= 7:
            self.assertEqual(self.sql("SELECT reserved_bytes,stored_bytes FROM file_capacity;", schema="nux_buildcare_fixture_restore", app=True).stdout.strip(), b"3\t0")
            self.assertEqual(self.sql("SELECT status,attempts FROM notification_outbox;", schema="nux_buildcare_fixture_restore", app=True).stdout.strip(), b"PENDING\t0")
            # 无行时 BEFORE 触发器不会运行；实际有行的不可变事件必须拒绝改删。
            self.assertNotEqual(self.sql("UPDATE business_events SET event_type='MUTATED';", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
            self.assertNotEqual(self.sql("DELETE FROM business_events;", schema="nux_buildcare_fixture_restore", app=True, check=False).returncode, 0)
        self.assertEqual(original.read_bytes(), dump)
        self.assertEqual(self.sql("SELECT display_name,status,version FROM p0_users;", schema="nux_buildcare", app=True).stdout.strip(), b"fixture-only\tACTIVE\t1")


class IsolatedP2BackupTests(IsolatedBackupTests):
    MAX_MIGRATION = 4
    EXPECTED_TABLES = 11


class IsolatedP3BackupTests(IsolatedBackupTests):
    MAX_MIGRATION = 7
    EXPECTED_TABLES = 28


if __name__ == "__main__":
    unittest.main()
