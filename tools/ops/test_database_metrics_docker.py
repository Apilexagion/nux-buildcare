"""真实固定列权限/TLS/聚合；仅本次随机internal网络/tmpfs，不接现有数据库。"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import unittest
import uuid

import database_metrics as metrics

ROOT = Path(__file__).absolute().parents[2]
MYSQL_IMAGE = "mysql:8.4.9"
CLIENT_IMAGE = os.environ.get("BUILDCARE_METRICS_CLIENT_IMAGE", "nux-buildcare-binlog-client:8.4.9-python-full-20261208-6b26")
JRE_IMAGE = "maven:3.9.11-eclipse-temurin-17"
JAR = ROOT / ".runtime/p5-delivery/final-20261208/api-ci.jar"
JAR_SHA = "2e3dc72fb8a9332ace4592611103b95f1ea8d09a67bdc94ed60f839c82b78b0e"
LABEL = "cn.mmjai.buildcare.database-metrics-fixture"


class DockerTest(unittest.TestCase):
    def command(self, args, *, content=None, timeout=60, success=True):
        result = subprocess.run(args, input=content, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
        if success and result.returncode:
            # 一切原始命令输出隐藏；仅通过协议解析出固定错误码帮助诊断。
            code = ""
            try:
                result_json = json.loads(result.stdout)
                if type(result_json) is dict and result_json.get("error") in {
                    "CLIENT_TLS_FAILED", "CLIENT_PRIVILEGE_OR_AUTH_FAILED", "CLIENT_EXECUTION_FAILED",
                    "SOURCE_RESPONSE_REJECTED", "SOURCE_IDENTITY_REJECTED", "GRANTS_REJECTED", "SCHEMA_REJECTED"}:
                    code = ": " + result_json["error"]
            except (ValueError, UnicodeError):
                pass
            self.fail("FIXTURE_COMMAND_FAILED" + code + "（原始输出隐藏）")
        return result

    def docker(self, *args, **options):
        return self.command(["docker", *args], **options)

    def write(self, container, target, content):
        self.docker("exec", "-i", container, "sh", "-c", "umask 077; cat > " + target + "; chmod 600 " + target, content=content)

    def sql(self, sql, *, account=False, success=True):
        container = self.client if account else self.source
        connection = ["--defaults-file=/work/metrics.cnf", "--no-login-paths", "--protocol=TCP", "--host=source", "--port=3306",
                      "--ssl-mode=VERIFY_IDENTITY", "--ssl-ca=/work/ca.pem"] if account else ["--defaults-file=/tmp/root.cnf", "--no-login-paths"]
        return self.docker("exec", "-i", container, "mysql", *connection, "--batch", "--skip-column-names", content=sql.encode(), success=success)

    def tool(self, config=None, expected=0, ambient=False):
        if config is not None:
            self.write(self.client, "/work/config.json", json.dumps(config).encode())
        inherited = ["-e", "MYSQL_PWD=ambient-fixture-only", "-e", "MYSQL_HOST=wrong-name", "-e", "MYSQL_TEST_LOGIN_FILE=/work/ambient-login.cnf"] if ambient else []
        result = self.docker("exec", *inherited, self.client, "python", "-B", "/repo/tools/ops/database_metrics.py", "--config", "/work/config.json", success=False)
        payload = json.loads(result.stdout)
        error = payload.get("error", "")
        safe_error = error if isinstance(error, str) and all(character in "ABCDEFGHIJKLMNOPQRSTUVWXYZ_" for character in error) else "PROTOCOL_REJECTED"
        self.assertEqual(result.returncode, expected, "UNEXPECTED_TOOL_EXIT: " + safe_error + "（原始输出隐藏）")
        self.assertFalse(result.stderr, "UNEXPECTED_STDERR（原始输出隐藏）")
        # 结果不能包含本次实例、路径、账号、SQL或测试敏感正文。
        for secret in (self.password, self.root_password, self.source_uuid, "sensitive-recipient", "sensitive-error", "/work", "SELECT "):
            self.assertNotIn(secret.encode(), result.stdout)
        return payload

    def wait_mysql(self):
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            if self.sql("SELECT 1;", success=False).returncode == 0:
                return
            time.sleep(.5)
        self.fail("FIXTURE_MYSQL_NOT_READY")

    def test_actual_migrations_tls_aggregates_and_privilege_boundaries(self):
        token = uuid.uuid4().hex
        prefix = "buildcare-dbmetrics-" + token
        network = prefix + "-net"
        self.source, self.client = prefix + "-mysql", prefix + "-client"
        created = []
        evidence = {"kind": "real-isolated-mysql-database-metrics", "startedAtUtc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                    "deployed": False, "checks": [], "jarSha256": JAR_SHA}
        evidence_path = ROOT / ".runtime/database-metrics" / token
        evidence_path.mkdir(parents=True, exist_ok=False)
        self.root_password, self.password = secrets.token_hex(24), secrets.token_hex(24)
        self.assertEqual(hashlib.sha256(JAR.read_bytes()).hexdigest(), JAR_SHA, "FINAL_MIGRATION_JAR_HASH_MISMATCH")
        try:
            for kind, image in (("mysqlImageId", MYSQL_IMAGE), ("clientImageId", CLIENT_IMAGE), ("jreImageId", JRE_IMAGE)):
                evidence[kind] = self.docker("image", "inspect", image, "--format", "{{.Id}}").stdout.decode().strip()
            self.docker("network", "create", "--internal", "--label", LABEL + "=" + token, network)
            created.append(("network", network))
            with tempfile.TemporaryDirectory(prefix="buildcare-dbmetrics-fixture-") as temporary:
                fixtures = Path(temporary)
                self.docker("run", "--rm", "--network", "none", "--label", LABEL + "=" + token,
                            "--mount", "type=bind,source=" + str(fixtures) + ",target=/fixture", "--entrypoint", "/bin/sh", MYSQL_IMAGE, "-c",
                            "umask 077; openssl req -x509 -newkey rsa:2048 -nodes -keyout /fixture/ca-key.pem -out /fixture/ca.pem -days 1 -subj /CN=buildcare-metrics-ca "
                            "&& openssl req -newkey rsa:2048 -nodes -keyout /fixture/server-key.pem -out /fixture/server.csr -subj /CN=source "
                            "&& printf 'subjectAltName=DNS:source\n' > /fixture/extensions "
                            "&& openssl x509 -req -in /fixture/server.csr -CA /fixture/ca.pem -CAkey /fixture/ca-key.pem -CAcreateserial -out /fixture/server-cert.pem -days 1 -extfile /fixture/extensions "
                            "&& chmod 644 /fixture/ca.pem /fixture/server-cert.pem /fixture/server-key.pem")
                envfile = fixtures / "mysql-fixture.env"
                envfile.write_text("MYSQL_ROOT_PASSWORD=" + self.root_password + "\n", encoding="utf-8")
                os.chmod(envfile, 0o600)
                self.docker("run", "-d", "--name", self.source, "--label", LABEL + "=" + token, "--network", network,
                            "--network-alias", "source", "--network-alias", "wrong-name", "--env-file", str(envfile),
                            "--tmpfs", "/var/lib/mysql:rw,size=512m", "--tmpfs", "/tmp:rw,size=32m",
                            "--mount", "type=bind,source=" + str(fixtures) + ",target=/fixture,readonly", MYSQL_IMAGE,
                            "--skip-log-bin", "--require-secure-transport=ON", "--ssl-ca=/fixture/ca.pem",
                            "--ssl-cert=/fixture/server-cert.pem", "--ssl-key=/fixture/server-key.pem")
                created.append(("container", self.source))
                self.write(self.source, "/tmp/root.cnf", ("[client]\nuser=root\npassword=" + self.root_password + "\n").encode())
                self.wait_mysql()
                self.sql("CREATE DATABASE nux_buildcare;")
                migration_env = fixtures / "migration-fixture.env"
                migration_env.write_text("MYSQL_HOST=source\nMYSQL_PORT=3306\nMYSQL_DATABASE=nux_buildcare\nMYSQL_SSL_MODE=REQUIRED\nMYSQL_USERNAME=root\nMYSQL_PASSWORD=" + self.root_password + "\n", encoding="utf-8")
                os.chmod(migration_env, 0o600)
                migration = prefix + "-migration"
                self.docker("create", "--name", migration, "--label", LABEL + "=" + token, "--network", network,
                            "--read-only", "--tmpfs", "/tmp:rw,size=128m", "--env-file", str(migration_env),
                            "--mount", "type=bind,source=" + str(JAR) + ",target=/app/api.jar,readonly",
                            "--entrypoint", "java", JRE_IMAGE, "-jar", "/app/api.jar", "--migrate-only")
                created.append(("container", migration))
                self.docker("start", "-a", migration, timeout=90)
                self.assertEqual(self.docker("inspect", "--format", "{{.State.ExitCode}}", migration).stdout.strip(), b"0")
                self.assertEqual(self.sql("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='nux_buildcare';").stdout.strip(), b"41")
                evidence["checks"].append("sha_bound_final_jar_real_v1_v12_41_tables")
                self.docker("run", "-d", "--name", self.client, "--label", LABEL + "=" + token, "--network", network,
                            "--tmpfs", "/work:rw,size=64m", "--mount", "type=bind,source=" + str(ROOT) + ",target=/repo,readonly", CLIENT_IMAGE, "sleep", "1200")
                created.append(("container", self.client))
                self.docker("exec", self.client, "chmod", "700", "/work")
                self.write(self.client, "/work/ca.pem", (fixtures / "ca.pem").read_bytes())
                self.write(self.client, "/work/metrics.cnf", ("[client]\nuser=buildcare_metrics\npassword=" + self.password + "\n").encode())
                self.sql("CREATE USER 'buildcare_metrics'@'%' IDENTIFIED BY '" + self.password + "' REQUIRE SSL;\n" + (ROOT / "infra/mysql/metrics-grants.sql").read_text(encoding="utf-8"))
                self.source_uuid = self.sql("SELECT @@server_uuid;").stdout.decode().strip()
                config = {"format": metrics.FORMAT, "project": metrics.PROJECT, "host": "source", "port": 3306,
                          "sourceUuid": self.source_uuid, "tlsCa": "/work/ca.pem", "defaultsFile": "/work/metrics.cnf", "mysql": "/usr/local/bin/mysql",
                          "timeoutSeconds": 15, "maximumReportAgeSeconds": 120, "thresholds": dict.fromkeys(metrics.THRESHOLDS, 0)}
                empty = self.tool(config)
                self.assertEqual(empty["overall_status"], "OK")
                self.assertEqual(sum(empty["notification_counts"].values()), 0)
                self.assertEqual(sum(empty["archive_counts"].values()), 0)
                self.assertTrue(all(check["value"] is None and check["reason"] == "EMPTY" for check in empty["checks"] if "oldest" in check["id"]))
                evidence["checks"].append("empty_queue_zero_counts_but_null_ages")
                self.write(self.client, "/root/.my.cnf", b"[client]\nuser=root\npassword=ambient-fixture-only\nhost=wrong-name\nssl-mode=DISABLED\n")
                self.write(self.client, "/work/ambient-login.cnf", b"fixture-invalid-login-file-not-to-be-read")
                self.assertEqual(self.tool(config, ambient=True)["overall_status"], "OK")
                evidence["checks"].append("real_ambient_mycnf_loginfile_mysql_environment_ignored")
                for statement in ("SELECT recipient_user_id FROM nux_buildcare.notification_outbox;", "SELECT last_error FROM nux_buildcare.file_archive_jobs;",
                                  "SELECT object_key FROM nux_buildcare.file_archive_receipts;", "SELECT * FROM nux_buildcare.p0_users;",
                                  "UPDATE nux_buildcare.notification_outbox SET status='SENT';", "DELETE FROM nux_buildcare.file_archive_jobs;",
                                  "INSERT INTO nux_buildcare.file_archive_jobs(object_id) VALUES(UUID());", "CREATE TABLE nux_buildcare.denied(id INT);", "SET GLOBAL long_query_time=0;"):
                    denied = self.sql(statement, account=True, success=False)
                    self.assertNotEqual(denied.returncode, 0, "MINIMAL_ACCOUNT_PRIVILEGE_ESCAPED")
                evidence["checks"].append("real_sensitive_columns_identity_receipts_write_ddl_global_change_denied")
                # 仅本次夹具内用管理账号种队列；保持正式CHECK与表结构，外键关联的文件业务不在采集范围。
                statements = ["USE nux_buildcare; SET FOREIGN_KEY_CHECKS=0;"]
                for state in metrics.NOTIFICATION_STATES + ("SENDING", "SENDING"):
                    count = len(statements)
                    lease = "NULL" if count == 9 else ("UTC_TIMESTAMP(6)-INTERVAL 10 SECOND" if count == 8 else "UTC_TIMESTAMP(6)+INTERVAL 1 HOUR")
                    statements.append("INSERT INTO notification_outbox(id,event_id,recipient_user_id,status,lease_until,created_at) VALUES(UUID(),UUID(),'sensitive-recipient','" + state + "'," + lease + ",UTC_TIMESTAMP(6)-INTERVAL 2 HOUR);")
                for index, state in enumerate(("PENDING", "RUNNING", "RETRY_WAIT", "DONE", "RUNNING", "RUNNING", "RETRY_WAIT")):
                    oid = str(uuid.uuid4())
                    lease = "NULL" if index == 5 else ("UTC_TIMESTAMP(6)-INTERVAL 10 SECOND" if index == 4 else "UTC_TIMESTAMP(6)+INTERVAL 1 HOUR")
                    due = "UTC_TIMESTAMP(6)-INTERVAL 10 SECOND" if index == 6 else "UTC_TIMESTAMP(6)+INTERVAL 1 HOUR"
                    statements += ["INSERT INTO file_archive_objects(id,file_id,project_id,storage_version,variant,byte_size,sha256,created_at) VALUES('" + oid + "',UUID(),UUID(),1,'ORIGINAL',1,REPEAT('a',64),UTC_TIMESTAMP(6)-INTERVAL 48 HOUR);",
                                   "INSERT INTO file_archive_jobs(object_id,job_state,lease_until,next_attempt_at,last_error) VALUES('" + oid + "','" + state + "'," + lease + "," + due + ",'sensitive-error');"]
                self.sql("\n".join(statements))
                result = self.tool(config, expected=1)
                self.assertEqual(result["notification_counts"], dict(zip(metrics.NOTIFICATION_STATES, (1, 3, 1, 1, 1, 1, 1))))
                self.assertEqual(result["archive_counts"], dict(zip(metrics.ARCHIVE_STATES, (1, 3, 2, 1))))
                checks = {item["id"]: item for item in result["checks"]}
                for name in ("notification_expired_sending", "notification_missing_sending_lease", "archive_expired_running", "archive_missing_running_lease", "archive_retry_due"):
                    self.assertEqual(checks[name]["value"], 1, name)
                self.assertGreaterEqual(checks["notification_oldest_pending_seconds"]["value"], 7200)
                self.assertGreaterEqual(checks["archive_oldest_unfinished_seconds"]["value"], 172800)
                self.assertIn("slow_queries_total", result["mysql"])
                self.assertIn("uptime_seconds", result["mysql"])
                evidence["checks"].append("real_all_states_expired_missing_leases_due_retries_original_age_and_global_counters")
                evidence["sample"] = result
                wrong = dict(config, sourceUuid=str(uuid.uuid4()))
                self.assertEqual(self.tool(wrong, expected=3)["error"], "SOURCE_IDENTITY_REJECTED")
                evidence["checks"].append("wrong_uuid_unknown_no_metric_values")
                wrong = dict(config, host="wrong-name")
                self.assertEqual(self.tool(wrong, expected=3)["error"], "CLIENT_TLS_FAILED")
                evidence["checks"].append("real_tls_wrong_hostname_rejected_no_fallback")
                self.sql("GRANT SELECT ON nux_buildcare.notification_outbox TO 'buildcare_metrics'@'%';")
                self.assertEqual(self.tool(config, expected=3)["error"], "GRANTS_REJECTED")
                self.sql("REVOKE SELECT ON nux_buildcare.notification_outbox FROM 'buildcare_metrics'@'%';")
                self.sql((ROOT / "infra/mysql/metrics-grants.sql").read_text(encoding="utf-8"))
                evidence["checks"].append("extra_table_select_rejected_even_with_required_column_grants")
                self.sql("CREATE ROLE 'metrics_fixture_role'; GRANT 'metrics_fixture_role' TO 'buildcare_metrics'@'%';")
                self.assertEqual(self.tool(config, expected=3)["error"], "GRANTS_REJECTED")
                self.sql("REVOKE 'metrics_fixture_role' FROM 'buildcare_metrics'@'%'; DROP ROLE 'metrics_fixture_role';")
                evidence["checks"].append("inactive_granted_role_rejected")
                self.write(self.client, "/work/metrics.cnf", ("[client]\nuser=buildcare_metrics\npassword=incorrect-fixture-password\n").encode())
                failed = self.tool(config, expected=3)
                self.assertEqual(failed["error"], "CLIENT_PRIVILEGE_OR_AUTH_FAILED")
                self.assertNotIn("notification_counts", failed)
                evidence["checks"].append("real_auth_failure_redacted_unknown_without_zero_values")
        finally:
            clean = True
            for kind, name in reversed(created):
                command = ("inspect", "--format", '{{index .Config.Labels "' + LABEL + '"}}', name) if kind == "container" else ("network", "inspect", "--format", '{{index .Labels "' + LABEL + '"}}', name)
                inspected = self.docker(*command, success=False)
                if inspected.returncode or inspected.stdout.decode().strip() != token:
                    clean = False
                    continue
                removed = self.docker("rm", "-f", name, success=False) if kind == "container" else self.docker("network", "rm", name, success=False)
                if removed.returncode:
                    clean = False
            evidence["resourcesCleaned"] = clean
            evidence["finishedAtUtc"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
            (evidence_path / "evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            self.assertTrue(clean, "FIXTURE_CLEANUP_NOT_CONFIRMED")


if __name__ == "__main__":
    unittest.main(verbosity=2)
