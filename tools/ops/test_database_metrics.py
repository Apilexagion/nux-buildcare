"""固定聚合解析、权限边界、凭证隔离与失败信封测试。"""
from __future__ import annotations

import copy
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest import mock
import uuid

import database_metrics as metrics


IDENTITY = "68e0ca12-8466-46af-b1c2-93e762963602"
GRANTEE = "`buildcare_metrics`@`%`"


def configuration():
    return {"project": metrics.PROJECT, "format": metrics.FORMAT, "host": "source", "port": 3306,
            "sourceUuid": IDENTITY, "tlsCa": "/work/ca.pem", "defaultsFile": "/work/metrics.cnf",
            "mysql": "/usr/local/bin/mysql", "timeoutSeconds": 10, "maximumReportAgeSeconds": 120,
            "thresholds": dict.fromkeys(metrics.THRESHOLDS, 0)}


def response(*, empty=False):
    rows = ["SOURCE\t8.4.9\t" + IDENTITY + "\tbuildcare_metrics@%\tNONE\t10.000000", "Ssl_cipher\tTLS_AES_256_GCM_SHA384",
            "GRANT USAGE ON *.* TO " + GRANTEE]
    for table, columns in metrics.REQUIRED.items():
        rows.append("GRANT SELECT (" + ", ".join("`" + column + "`" for column in sorted(columns)) + ") ON `nux_buildcare`.`" + table + "` TO " + GRANTEE)
    rows += ["SCHEMA\t12\t0\t0", "CLOCK\t" + str(time.time())]
    if empty:
        rows += ["NOTIFICATION\t0\t0\t0\t0\t0\t0\t0\t0\t0\t0\tNULL", "ARCHIVE\t0\t0\t0\t0\t0\t0\t0\t0\tNULL\t0"]
    else:
        rows += ["NOTIFICATION\t9\t1\t3\t1\t1\t1\t1\t1\t1\t1\t7200", "ARCHIVE\t7\t1\t3\t2\t1\t1\t1\t1\t172800\t0"]
    rows += ["Slow_queries\t4", "Uptime\t300", "END\t" + IDENTITY]
    return ("\n".join(rows) + "\n").encode("ascii")


class MetricsTest(unittest.TestCase):
    def test_real_shapes_and_thresholds(self):
        result = metrics.parse_response(response(), configuration())
        self.assertTrue(result["source_verified"])
        self.assertEqual(result["notification_counts"], dict(zip(metrics.NOTIFICATION_STATES, (1, 3, 1, 1, 1, 1, 1))))
        self.assertEqual(result["archive_counts"], dict(zip(metrics.ARCHIVE_STATES, (1, 3, 2, 1))))
        self.assertEqual(result["mysql"]["slow_queries_total"], 4)
        self.assertTrue(all(check["status"] == "CRITICAL" for check in result["checks"]))

    def test_empty_counts_valid_but_age_absent(self):
        result = metrics.parse_response(response(empty=True), configuration())
        ages = [check for check in result["checks"] if "oldest" in check["id"]]
        self.assertTrue(all(check["value"] is None and check["reason"] == "EMPTY" for check in ages))
        self.assertTrue(all(check["status"] == "OK" for check in result["checks"]))

    def test_threshold_equality_is_ok(self):
        config = configuration()
        config["thresholds"] = dict.fromkeys(metrics.THRESHOLDS, 200000)
        config["thresholds"]["notification_expired_sending"] = 1
        self.assertTrue(all(item["status"] == "OK" for item in metrics.parse_response(response(), config)["checks"]))

    def test_unknown_source_and_version_rejected_before_exposing_values(self):
        for old, new in ((IDENTITY, str(uuid.uuid4())), ("8.4.9", "8.4.10"), ("\tNONE\t", "\t`role`@`%`\t"), ("buildcare_metrics@%", "root@localhost")):
            with self.subTest(new=new), self.assertRaises(metrics.MetricsError):
                metrics.parse_response(response().replace(old.encode(), new.encode()), configuration())

    def test_source_clock_skew_unknown(self):
        raw = response()
        for seconds in (-61, 61, float("inf"), float("nan")):
            replacement = raw.split(b"CLOCK\t", 1)[0] + b"CLOCK\t" + str(time.time() + seconds).encode() + b"\n" + raw.split(b"CLOCK\t", 1)[1].split(b"\n", 1)[1]
            with self.subTest(seconds=seconds), self.assertRaises(metrics.MetricsError):
                metrics.parse_response(replacement, configuration())

    def test_end_uuid_drift_rejected(self):
        with self.assertRaisesRegex(metrics.MetricsError, "SOURCE_RESPONSE_REJECTED"):
            metrics.parse_response(response().replace(("END\t" + IDENTITY).encode(), b"END\t00000000-0000-0000-0000-000000000000"), configuration())

    def test_tls_mandatory(self):
        with self.assertRaisesRegex(metrics.MetricsError, "TLS_NOT_ACTIVE"):
            metrics.parse_response(response().replace(b"Ssl_cipher\tTLS_AES_256_GCM_SHA384", b"Ssl_cipher\t"), configuration())

    def test_extra_grants_and_roles_rejected(self):
        for grant in ("GRANT SELECT ON *.* TO " + GRANTEE, "GRANT SELECT ON `nux_buildcare`.* TO " + GRANTEE,
                      "GRANT PROCESS ON *.* TO " + GRANTEE, "GRANT `metrics_role`@`%` TO " + GRANTEE,
                      "GRANT USAGE ON *.* TO " + GRANTEE + " REQUIRE SSL WITH GRANT OPTION"):
            raw = response().replace(b"SCHEMA\t", grant.encode() + b"\nSCHEMA\t")
            with self.subTest(grant=grant), self.assertRaises(metrics.MetricsError):
                metrics.parse_response(raw, configuration())

    def test_extra_sensitive_column_rejected(self):
        raw = response().replace(b"`lease_until`, `status`", b"`lease_until`, `recipient_user_id`, `status`")
        with self.assertRaisesRegex(metrics.MetricsError, "GRANTS_REJECTED"):
            metrics.parse_response(raw, configuration())

    def test_missing_duplicated_column_or_table_rejected(self):
        raw = response()
        line = next(line for line in raw.splitlines() if b"ON `nux_buildcare`.`notification_outbox`" in line)
        for changed in (raw.replace(line + b"\n", b""), raw.replace(line, line + b"\n" + line), raw.replace(b"`lease_until`, `status`", b"`lease_until`, `status`, `status`")):
            with self.subTest(changed=changed), self.assertRaises(metrics.MetricsError):
                metrics.parse_response(changed, configuration())

    def test_schema_missing_newer_and_failed_rejected(self):
        for schema in (b"11\t0\t0", b"13\t0\t1", b"12\t1\t0"):
            with self.subTest(schema=schema), self.assertRaisesRegex(metrics.MetricsError, "SCHEMA_REJECTED"):
                metrics.parse_response(response().replace(b"SCHEMA\t12\t0\t0", b"SCHEMA\t" + schema), configuration())

    def test_partial_and_non_numeric_response_rejected(self):
        for changed in (response()[:-45], response().replace(b"Slow_queries\t4", b"Slow_queries\tNULL"), response().replace(b"Slow_queries\t4", b"Uptime\t4"),
                        response().replace(b"NOTIFICATION\t9", b"NOTIFICATION\t10"), response().replace(b"\t172800\t0\n", b"\t172800\t1\n"),
                        response().replace(b"\t7200\n", b"\t-1\n"), response().replace(b"\t7200\n", b"\tNULL\n"), b"\xff" + response()):
            with self.subTest(changed=changed), self.assertRaises(metrics.MetricsError):
                metrics.parse_response(changed, configuration())

    def test_empty_requires_null_ages(self):
        with self.assertRaises(metrics.MetricsError):
            metrics.parse_response(response(empty=True).replace(b"NULL", b"0"), configuration())

    def test_safe_environment_excludes_ambient_mysql_login_and_home(self):
        with mock.patch.dict(os.environ, {"MYSQL_PWD": "secret", "MYSQL_HOST": "other", "MYSQL_TEST_LOGIN_FILE": "other", "HOME": "other", "LIBMYSQL_PLUGIN_DIR": "other", "PATH": "safe"}, clear=True):
            self.assertEqual(metrics.environment(), {"PATH": "safe"})

    def test_cli_failure_redacted(self):
        for message, expected in ((b"SSL certificate secret-host password=123", "CLIENT_TLS_FAILED"),
                                  (b"Access denied secret-user password=123", "CLIENT_PRIVILEGE_OR_AUTH_FAILED"),
                                  (b"secret path /data/sql", "CLIENT_EXECUTION_FAILED")):
            with mock.patch.object(metrics.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, b"", message)):
                with self.assertRaisesRegex(metrics.MetricsError, "^" + expected + "$"):
                    metrics.run(["mysql"])

    def test_timeout_is_bounded_and_redacted(self):
        with mock.patch.object(metrics.subprocess, "run", side_effect=subprocess.TimeoutExpired(["secret"], 1)):
            with self.assertRaisesRegex(metrics.MetricsError, "^CLIENT_TIMEOUT$"):
                metrics.run(["mysql"])

    def test_oversized_output_rejected(self):
        with mock.patch.object(metrics.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, b"X" * 65537, b"")):
            with self.assertRaisesRegex(metrics.MetricsError, "CLIENT_RESPONSE_TOO_LARGE"):
                metrics.run(["mysql"])

    def test_fixed_read_only_queries_have_no_sensitive_projection(self):
        self.assertIn("READ ONLY", metrics.SQL)
        self.assertNotIn("SELECT *", metrics.SQL)
        for forbidden in ("recipient_user_id", "identity", "last_error", "object_key", "message", "UPDATE ", "DELETE ", "INSERT "):
            self.assertNotIn(forbidden, metrics.SQL)

    def test_report_known_failure_exit_one(self):
        config = mock.Mock(data=configuration())
        with mock.patch.object(metrics, "Configuration", return_value=config):
            result = metrics.report("ignored", collector=lambda _: metrics.parse_response(response(), configuration()))
        self.assertEqual((result["overall_status"], result["exit_code"]), ("CRITICAL", 1))
        self.assertNotIn(IDENTITY, json.dumps(result))

    def test_report_unknown_never_inserts_zero_or_retains_counts(self):
        with mock.patch.object(metrics, "Configuration", return_value=mock.Mock(data=configuration())):
            result = metrics.report("ignored", collector=mock.Mock(side_effect=metrics.MetricsError("CLIENT_TLS_FAILED")))
        self.assertEqual((result["overall_status"], result["exit_code"]), ("UNKNOWN", 3))
        self.assertNotIn("notification_counts", result)
        self.assertEqual(result["checks"], [])

    def test_expired_collection_clears_values(self):
        clock = mock.Mock(side_effect=[1000, 1121])
        with mock.patch.object(metrics, "Configuration", return_value=mock.Mock(data=configuration())):
            result = metrics.report("ignored", collector=lambda _: metrics.parse_response(response(empty=True), configuration()), clock=clock)
        self.assertEqual(result["error"], "SAMPLE_EXPIRED_DURING_COLLECTION")
        self.assertNotIn("archive_counts", result)

    def test_config_failure_has_unknown_signal(self):
        with mock.patch.object(metrics, "Configuration", side_effect=metrics.MetricsError("CONFIG_REJECTED")):
            result = metrics.report("ignored")
        self.assertEqual((result["overall_status"], result["exit_code"]), ("UNKNOWN", 2))
        self.assertEqual(result["collected_at_seconds"], result["expires_at_seconds"])

    def test_configuration_strict_and_duplicate_keys_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            defaults, ca, binary, config_path = (root / name for name in ("metrics.cnf", "ca.pem", "mysql", "config.json"))
            defaults.write_text("[client]\nuser=buildcare_metrics\npassword=fixture-only\n", encoding="utf-8")
            ca.write_text("test-ca", encoding="ascii")
            binary.write_text("test-client", encoding="ascii")
            config = configuration()
            config.update(defaultsFile=str(defaults), tlsCa=str(ca), mysql=str(binary))
            def load(data):
                config_path.write_text(json.dumps(data), encoding="utf-8")
                return metrics.Configuration(config_path)
            with mock.patch.object(metrics, "protected", side_effect=lambda path: metrics.local_path(str(path))):
                self.assertEqual(load(config).data, config)
                for change in ({"host": "x --password=leak"}, {"port": True}, {"sourceUuid": "not-a-uuid"}, {"timeoutSeconds": 31},
                               {"maximumReportAgeSeconds": 0}, {"project": "other"}, {"extra": 1}, {"thresholds": {}}, {"mysql": "relative"}):
                    changed = dict(config, **change)
                    with self.subTest(change=change), self.assertRaises(metrics.MetricsError):
                        load(changed)
                config_path.write_text('{"project":1,"project":2}', encoding="ascii")
                with self.assertRaises(metrics.MetricsError):
                    metrics.Configuration(config_path)

    def test_defaults_cannot_override_transport_or_user(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name in ("ca.pem", "mysql"):
                (root / name).write_text("fixture", encoding="ascii")
            config = configuration()
            config.update(defaultsFile=str(root / "metrics.cnf"), tlsCa=str(root / "ca.pem"), mysql=str(root / "mysql"))
            (root / "config.json").write_text(json.dumps(config), encoding="utf-8")
            with mock.patch.object(metrics, "protected", side_effect=lambda path: metrics.local_path(str(path))):
                for content in ("[client]\nuser=root\npassword=x\n", "[client]\nuser=buildcare_metrics\npassword=x\nhost=other\n", "[client]\nuser=buildcare_metrics\npassword=x\n[mysqld]\nport=1\n", "[client]\nuser=buildcare_metrics\npassword=\n"):
                    (root / "metrics.cnf").write_text(content, encoding="ascii")
                    with self.subTest(content=content), self.assertRaises(metrics.MetricsError):
                        metrics.Configuration(root / "config.json")

    def test_connection_has_fixed_tls_options_password_stdin_only_and_no_sql_cli(self):
        config = metrics.Configuration.__new__(metrics.Configuration)
        config.data = configuration()
        config.defaults, config.ca, config.mysql = Path("/work/metrics.cnf"), Path("/work/ca.pem"), Path("/mysql")
        with mock.patch.object(metrics, "protected"), mock.patch.object(metrics, "local_path"), \
             mock.patch.object(metrics, "run", side_effect=[b"mysql Ver 8.4.9", response(empty=True)]) as runner:
            config.collect()
        args, options = runner.call_args
        command = args[0]
        self.assertEqual(command[1], "--defaults-file=" + str(config.defaults))
        self.assertIn("--no-login-paths", command)
        self.assertIn("--ssl-mode=VERIFY_IDENTITY", command)
        self.assertIn("--protocol=TCP", command)
        self.assertEqual(options["content"], metrics.SQL.encode("ascii"))
        self.assertFalse(any("password" in option or "SELECT" in option for option in command))


if __name__ == "__main__":
    unittest.main(verbosity=2)
