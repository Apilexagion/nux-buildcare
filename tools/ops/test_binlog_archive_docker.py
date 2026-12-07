"""真实MySQL/TLS/原始流/增量恢复；只创建本次随机标签的隔离tmpfs夹具。

显式运行：python -X utf8 -B tools/ops/test_binlog_archive_docker.py
预先准备 docs/binlog-recovery.md 指定的8.4.9/Python客户端镜像。
"""
from __future__ import annotations

import hashlib
import json
import os
import re
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import unittest
import uuid

ROOT = Path(__file__).absolute().parents[2]
MYSQL_IMAGE = "mysql:8.4.9"
CLIENT_IMAGE = os.environ.get("BUILDCARE_BINLOG_CLIENT_IMAGE", "nux-buildcare-binlog-client:8.4.9-python-full-20261208-6b26")
LABEL = "cn.mmjai.buildcare.binlog-fixture"


class DockerTest(unittest.TestCase):
    def run_command(self, args, *, content=None, timeout=60):
        result = subprocess.run(args, input=content, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
        if result.returncode:
            code = ""
            for line in (result.stdout + result.stderr).splitlines():
                try:
                    parsed = json.loads(line)
                except (ValueError, UnicodeError):
                    continue
                if type(parsed) is dict and isinstance(parsed.get("error"), str) and re.fullmatch(r"[A-Z_]+", parsed["error"]):
                    code = ": " + parsed["error"]
            raise AssertionError("FIXTURE_COMMAND_FAILED: " + args[0] + code + " (原始输出已隐藏)")
        return result.stdout

    def docker(self, *args, **kwargs):
        return self.run_command(["docker", *args], **kwargs)

    def write_container(self, container, destination, content, mode="600"):
        # 凭证只通过stdin进入本次tmpfs，不出现在CLI、日志或证据中。
        self.docker("exec", "-i", container, "sh", "-c", "umask 077; cat > " + destination + "; chmod " + mode + " " + destination,
                    content=content)

    def sql(self, container, sql):
        return self.docker("exec", "-i", container, "mysql", "--defaults-file=/tmp/root.cnf", "--no-login-paths",
                           "--batch", "--skip-column-names", content=sql.encode("utf-8"))

    def wait_mysql(self, container):
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            result = subprocess.run(["docker", "exec", container, "mysql", "--defaults-file=/tmp/root.cnf",
                                     "--no-login-paths", "--batch", "--skip-column-names"], input=b"SELECT 1;",
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
            if result.returncode == 0:
                return
            time.sleep(1)
        self.fail("FIXTURE_MYSQL_NOT_READY")

    def tool(self, *args):
        return self.docker("exec", self.client, "python", "-B", "/repo/tools/ops/binlog_archive.py", *args, timeout=650)

    def start_capture(self, duration):
        return subprocess.Popen(["docker", "exec", self.client, "python", "-B", "/repo/tools/ops/binlog_archive.py",
                                 "capture", "--config", "/work/config.json", "--archive", "/work/archive",
                                 "--seconds", str(duration)], stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def wait_stream_file(self):
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            output = self.docker("exec", self.client, "python", "-c",
                                 "import json; from pathlib import Path; print(sum(p.name.startswith('buildcare-bin.') for d in Path('/work/archive/sessions').iterdir() if json.loads((d/'session.json').read_bytes()).get('firstLog') for p in d.iterdir()))")
            if int(output) >= self.sessions_started:
                return
            time.sleep(.2)
        self.fail("FIXTURE_STREAM_FILE_NOT_CREATED")

    def test_real_continuous_restart_and_point_recovery(self):
        token = uuid.uuid4().hex
        prefix = "buildcare-binlog-" + token
        network = prefix + "-net"
        source, target, self.client = prefix + "-source", prefix + "-restore", prefix + "-client"
        created = []
        self.sessions_started = 0
        evidence_root = ROOT / ".runtime" / "binlog-recovery" / token
        evidence_root.mkdir(parents=True, exist_ok=False)
        evidence = {"kind": "real-isolated-mysql-binlog-recovery", "resourceToken": token,
                    "startedAtUtc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "checks": [],
                    "deployed": False, "realRpoRtoAccepted": False}
        root_password, stream_password, backup_password = (secrets.token_hex(24) for _ in range(3))
        full_capture = None
        try:
            # 只检查明确的两个本地镜像；不pull、不查其他业务配置。
            evidence["mysqlImageId"] = self.docker("image", "inspect", MYSQL_IMAGE, "--format", "{{.Id}}").decode().strip()
            evidence["clientImageId"] = self.docker("image", "inspect", CLIENT_IMAGE, "--format", "{{.Id}}").decode().strip()
            self.docker("network", "create", "--internal", "--label", LABEL + "=" + token, network)
            created.append(("network", network))
            with tempfile.TemporaryDirectory(prefix="buildcare-binlog-fixture-") as temporary:
                fixtures = Path(temporary)
                # 独立临时CA仅用于本夹具；服务端SAN覆盖source和restore，实际启用VERIFY_IDENTITY。
                openssl = ["run", "--rm", "--network", "none", "--label", LABEL + "=" + token,
                           "--mount", "type=bind,source=" + str(fixtures) + ",target=/fixture",
                           "--entrypoint", "/bin/sh", MYSQL_IMAGE, "-c"]
                self.docker(*openssl, "umask 077; openssl req -x509 -newkey rsa:2048 -nodes -keyout /fixture/ca-key.pem "
                            "-out /fixture/ca.pem -days 1 -subj /CN=buildcare-binlog-fixture-ca "
                            "&& openssl req -newkey rsa:2048 -nodes -keyout /fixture/server-key.pem "
                            "-out /fixture/server.csr -subj /CN=source "
                            "&& printf 'subjectAltName=DNS:source,DNS:restore\n' > /fixture/extensions "
                            "&& openssl x509 -req -in /fixture/server.csr -CA /fixture/ca.pem -CAkey /fixture/ca-key.pem "
                            "-CAcreateserial -out /fixture/server-cert.pem -days 1 -extfile /fixture/extensions "
                            "&& chmod 644 /fixture/ca.pem /fixture/server-cert.pem /fixture/server-key.pem", timeout=60)
                envfile = fixtures / "mysql-fixture.env"
                envfile.write_text("MYSQL_ROOT_PASSWORD=" + root_password + "\n", encoding="utf-8")
                os.chmod(envfile, 0o600)
                for name, alias, server_id in ((source, "source", 7123), (target, "restore", 7124)):
                    self.docker("run", "-d", "--name", name, "--label", LABEL + "=" + token,
                                "--network", network, "--network-alias", alias, "--env-file", str(envfile),
                                "--tmpfs", "/var/lib/mysql:rw,size=512m", "--tmpfs", "/tmp:rw,size=32m",
                                "--mount", "type=bind,source=" + str(fixtures) + ",target=/fixture,readonly",
                                MYSQL_IMAGE, "--server-id=" + str(server_id), "--log-bin=buildcare-bin",
                                "--binlog-format=ROW", "--binlog-checksum=CRC32", "--gtid-mode=OFF",
                                "--require-secure-transport=ON", "--ssl-ca=/fixture/ca.pem",
                                "--ssl-cert=/fixture/server-cert.pem", "--ssl-key=/fixture/server-key.pem")
                    created.append(("container", name))
                    self.write_container(name, "/tmp/root.cnf", ("[client]\nuser=root\npassword=" + root_password + "\n").encode())
                    self.wait_mysql(name)
                self.docker("run", "-d", "--name", self.client, "--label", LABEL + "=" + token,
                            "--network", network, "--tmpfs", "/work:rw,size=128m",
                            "--mount", "type=bind,source=" + str(ROOT) + ",target=/repo,readonly",
                            CLIENT_IMAGE, "sleep", "1800")
                created.append(("container", self.client))
                self.docker("exec", self.client, "chmod", "700", "/work")
                self.write_container(self.client, "/work/ca.pem", (fixtures / "ca.pem").read_bytes())
                self.write_container(self.client, "/work/stream.cnf", ("[client]\nuser=buildcare_binlog\npassword=" + stream_password + "\n").encode())
                self.write_container(self.client, "/work/backup.cnf", ("[client]\nuser=buildcare_fullbackup\npassword=" + backup_password + "\n").encode())
                setup = ("CREATE DATABASE nux_buildcare; USE nux_buildcare; "
                         "CREATE TABLE recovery_probe(id BIGINT PRIMARY KEY,payload VARBINARY(200)) ENGINE=InnoDB; "
                         "CREATE TABLE recovery_audit(id BIGINT PRIMARY KEY,payload VARBINARY(200)) ENGINE=InnoDB; "
                         "CREATE TRIGGER audit_no_update BEFORE UPDATE ON recovery_audit FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='immutable'; "
                         "INSERT INTO recovery_probe VALUES (1,'baseline'); INSERT INTO recovery_audit VALUES(1,'baseline-audit'); "
                         "CREATE USER 'buildcare_binlog'@'%' IDENTIFIED BY '" + stream_password + "' REQUIRE SSL; "
                         "GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'buildcare_binlog'@'%'; "
                         "CREATE USER 'buildcare_fullbackup'@'%' IDENTIFIED BY '" + backup_password + "' REQUIRE SSL; "
                         "GRANT SELECT,SHOW VIEW,TRIGGER ON nux_buildcare.* TO 'buildcare_fullbackup'@'%'; "
                         "GRANT FLUSH_TABLES,REPLICATION CLIENT ON *.* TO 'buildcare_fullbackup'@'%';")
                self.sql(source, setup)
                source_uuid = self.sql(source, "SELECT @@server_uuid;").decode().strip()
                target_uuid = self.sql(target, "SELECT @@server_uuid;").decode().strip()
                self.assertNotEqual(source_uuid, target_uuid)
                config = {"format": "buildcare-binlog-archive-v1", "projectDedicatedInstance": True,
                          "host": "source", "port": 3306, "sourceUuid": source_uuid, "connectionServerId": 99123,
                          "tlsCa": "/work/ca.pem", "streamDefaults": "/work/stream.cnf", "backupDefaults": "/work/backup.cnf",
                          "mysql": "/usr/local/bin/mysql", "mysqlbinlog": "/usr/local/bin/mysqlbinlog", "mysqldump": "/usr/local/bin/mysqldump"}
                self.write_container(self.client, "/work/config.json", json.dumps(config).encode())
                self.tool("snapshot", "--config", "/work/config.json", "--destination", "/work/baseline", "--acknowledge-ddl-freeze")
                self.tool("init", "--config", "/work/config.json", "--snapshot", "/work/baseline", "--destination", "/work/archive")
                evidence["checks"].append("consistent_snapshot_with_source_uuid_and_binlog_position")
                full_capture = self.start_capture(4)
                self.sessions_started += 1
                self.wait_stream_file()
                self.sql(source, "USE nux_buildcare; START TRANSACTION; UPDATE recovery_probe SET payload='after-fullbackup' WHERE id=1; "
                         "INSERT INTO recovery_probe VALUES(2,UNHEX('00ff1020')); INSERT INTO recovery_audit VALUES(2,'first-increment'); COMMIT; FLUSH BINARY LOGS;")
                output, errors = full_capture.communicate(timeout=30)
                self.assertEqual(full_capture.returncode, 0, "FIRST_REAL_CAPTURE_FAILED (原始输出隐藏)")
                full_capture = None
                first_check = json.loads(self.tool("verify", "--archive", "/work/archive"))
                self.assertGreaterEqual(first_check["verifiedClosedLogs"], 1)
                evidence["checks"].append("raw_stream_tls_identity_and_rotation_sealing")
                # 捕获停止期间的新事务必须由第二会话重取，不能从当前位置跳过。
                self.sql(source, "USE nux_buildcare; START TRANSACTION; INSERT INTO recovery_probe VALUES(3,'during-stream-offline'); "
                         "INSERT INTO recovery_audit VALUES(3,'second-increment'); COMMIT;")
                point = self.sql(source, "SHOW BINARY LOG STATUS;").decode().strip().split("\t")
                full_capture = self.start_capture(4)
                self.sessions_started += 1
                self.wait_stream_file()
                self.sql(source, "USE nux_buildcare; START TRANSACTION; INSERT INTO recovery_probe VALUES(4,'after-selected-point'); "
                         "INSERT INTO recovery_audit VALUES(4,'later-increment'); COMMIT; FLUSH BINARY LOGS;")
                output, errors = full_capture.communicate(timeout=30)
                self.assertEqual(full_capture.returncode, 0, "SECOND_REAL_CAPTURE_FAILED (原始输出隐藏)")
                full_capture = None
                second_check = json.loads(self.tool("verify", "--archive", "/work/archive"))
                self.assertGreater(second_check["verifiedClosedLogs"], first_check["verifiedClosedLogs"])
                evidence["checks"].append("restart_redownloads_active_log_without_skipping_offline_transactions")
                evidence["checks"].append("partial_active_file_retained_and_excluded_from_closed_recovery")
                through_file, through_position = point[0], int(point[1])
                self.tool("plan", "--config", "/work/config.json", "--archive", "/work/archive", "--snapshot", "/work/baseline",
                          "--destination", "/work/point-plan", "--through-file", through_file, "--through-position", str(through_position))
                evidence["checks"].append("exact_complete_transaction_position_export")
                # 实际执行器在本测试内，严格核对本次资源标签、UUID、空用户schema；工具本身不连接恢复目标。
                for name in (source, target, self.client):
                    label = self.docker("inspect", "--format", '{{index .Config.Labels "' + LABEL + '"}}', name).decode().strip()
                    self.assertEqual(label, token)
                user_schemas = self.sql(target, "SELECT schema_name FROM information_schema.schemata WHERE schema_name NOT IN "
                                       "('mysql','sys','information_schema','performance_schema');")
                self.assertEqual(user_schemas, b"")
                self.assertEqual(self.sql(target, "SELECT @@server_uuid;").decode().strip(), target_uuid)
                self.assertNotEqual(source_uuid, target_uuid)
                point_directory = fixtures / "point-plan"
                point_directory.mkdir()
                for name in ("restore-plan.json", "database.sql", "incremental.sql"):
                    (point_directory / name).write_bytes(self.docker("exec", self.client, "cat", "/work/point-plan/" + name))
                plan = json.loads((point_directory / "restore-plan.json").read_bytes())
                for name, key in (("database.sql", "database"), ("incremental.sql", "incremental")):
                    data = (point_directory / name).read_bytes()
                    self.assertEqual({"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}, plan[key])
                    self.sql(target, data.decode("utf-8"))
                restored = self.sql(target, "SELECT id,HEX(payload) FROM nux_buildcare.recovery_probe ORDER BY id;")
                expected = self.sql(source, "SELECT id,HEX(payload) FROM nux_buildcare.recovery_probe WHERE id<=3 ORDER BY id;")
                self.assertEqual(restored, expected)
                self.assertNotIn(b"\n4\t", b"\n" + restored)
                restored_audit = self.sql(target, "SELECT id,HEX(payload) FROM nux_buildcare.recovery_audit ORDER BY id;")
                expected_audit = self.sql(source, "SELECT id,HEX(payload) FROM nux_buildcare.recovery_audit WHERE id<=3 ORDER BY id;")
                self.assertEqual(restored_audit, expected_audit)
                trigger_names = self.sql(target, "SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema='nux_buildcare';")
                self.assertEqual(trigger_names.strip(), b"audit_no_update")
                evidence["checks"].append("isolated_empty_target_full_plus_incremental_rows_bytes_audit_trigger_match")
                evidence["checks"].append("later_transaction_excluded_at_selected_commit_position")
                # 模拟本次夹具最后一次closed复制/journal落盘中断，必须原样保留损坏成果再修复。
                corrupt = ("from pathlib import Path; p=Path('/work/archive'); j=sorted((p/'journal').iterdir())[-1]; "
                           "import json; r=json.loads(j.read_bytes()); f=p/'closed'/r['log']; "
                           "f.write_bytes(b'interrupted-copy'); j.write_bytes(b'{\"number\":'); print(r['file']['sha256'])")
                original_closed_hash = self.docker("exec", self.client, "python", "-c", corrupt).decode().strip()
                self.tool("recover-pending", "--config", "/work/config.json", "--archive", "/work/archive")
                recovered_check = json.loads(self.tool("verify", "--archive", "/work/archive"))
                self.assertEqual(recovered_check["verifiedClosedLogs"], second_check["verifiedClosedLogs"])
                preserved = self.docker("exec", self.client, "python", "-c",
                           "from pathlib import Path; import json; p=Path('/work/archive'); "
                           "r=json.loads(sorted((p/'journal').iterdir())[-1].read_bytes()); "
                           "assert any(x.read_bytes()==b'interrupted-copy' for x in (p/'sessions').glob('*/interrupted-closed.bin')); "
                           "assert any(x.read_bytes()==b'{\"number\":' for x in (p/'sessions').glob('*/interrupted-journal.bin')); "
                           "print(r['file']['sha256'])").decode().strip()
                self.assertEqual(original_closed_hash, preserved)
                evidence["checks"].append("real_pending_copy_and_journal_recovery_preserves_interrupted_originals")
                # 仅重置本次一次性源，复用UUID和日志名必须拒绝继续旧归档。
                reset_rotations = int(through_file.rsplit(".", 1)[1])
                self.assertLessEqual(reset_rotations, 32)
                self.sql(source, "RESET BINARY LOGS AND GTIDS;" + "FLUSH BINARY LOGS;" * reset_rotations)
                self.assertEqual(self.sql(source, "SELECT @@server_uuid;").decode().strip(), source_uuid)
                reused = {line.split("\t")[0] for line in self.sql(source, "SHOW BINARY LOGS;").decode().strip().splitlines()}
                self.assertIn(through_file, reused)
                self.assertIn("buildcare-bin." + f"{reset_rotations + 1:06d}", reused)
                reset_probe = subprocess.run(["docker", "exec", self.client, "python", "-B", "/repo/tools/ops/binlog_archive.py",
                                              "capture", "--config", "/work/config.json", "--archive", "/work/archive", "--seconds", "1"],
                                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
                self.assertEqual(reset_probe.returncode, 2)
                reset_result = json.loads(reset_probe.stderr)
                self.assertIn(reset_result["error"], {"SOURCE_GENERATION_CHANGED", "ANCHOR_POSITION_REJECTED"})
                evidence["checks"].append("same_uuid_reset_and_reused_binlog_names_rejected")
                evidence.update({"sourceUuid": source_uuid, "targetUuid": target_uuid,
                                 "sealedLogs": second_check["verifiedClosedLogs"], "selectedStop": plan["stop"],
                                 "recoveredRowCount": 3, "recoveredAuditRowCount": 3,
                                 "restoredRowsSha256": hashlib.sha256(restored).hexdigest(),
                                 "restoredAuditSha256": hashlib.sha256(restored_audit).hexdigest(),
                                 "snapshotSha256": plan["database"]["sha256"], "incrementalSha256": plan["incremental"]["sha256"]})
                (evidence_root / "restore-plan.json").write_bytes(json.dumps(plan, ensure_ascii=False, indent=2).encode())
                # 凭证、证书私钥、SQL与原始binlog均不拷贝进普通测试证据。
                evidence["passed"] = True
        finally:
            if full_capture is not None and full_capture.poll() is None:
                full_capture.terminate()
                full_capture.communicate(timeout=20)
            cleanup = []
            cleanup_errors = []
            for kind, name in reversed(created):
                try:
                    if kind == "container":
                        found = self.docker("inspect", "--format", '{{index .Config.Labels "' + LABEL + '"}}', name).decode().strip()
                        self.assertEqual(found, token)
                        self.docker("rm", "-f", name)
                    else:
                        found = self.docker("network", "inspect", "--format", '{{index .Labels "' + LABEL + '"}}', name).decode().strip()
                        self.assertEqual(found, token)
                        self.docker("network", "rm", name)
                    cleanup.append({"kind": kind, "name": name, "removed": True})
                except (AssertionError, OSError, subprocess.SubprocessError):
                    cleanup_errors.append(name)
                    cleanup.append({"kind": kind, "name": name, "removed": False})
            evidence["cleanup"] = cleanup
            evidence["cleanupPassed"] = not cleanup_errors
            evidence["sourceHashes"] = {name: hashlib.sha256((ROOT / "tools" / "ops" / name).read_bytes()).hexdigest()
                                        for name in ("binlog_archive.py", "test_binlog_archive.py", "test_binlog_archive_docker.py")}
            (evidence_root / "evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            print("脱敏证据：" + str(evidence_root / "evidence.json"))
            self.assertFalse(cleanup_errors, "FIXTURE_EXACT_CLEANUP_FAILED; 仅按本次evidence资源名/标签补清理")


if __name__ == "__main__":
    unittest.main(verbosity=2)
