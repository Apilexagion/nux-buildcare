"""项目指标：最小范围、失败关闭、无凭证输出及真实临时文件测试。"""
from __future__ import annotations

from collections import namedtuple
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import project_metrics as metrics

NOW = datetime(2026, 12, 8, 4, 0, tzinfo=timezone.utc).timestamp()
FULL_ID = "a" * 64
Usage = namedtuple("Usage", "total used free")


def config():
    return {"project": metrics.PROJECT, "docker_timeout_seconds": 3, "maximum_report_age_seconds": 120,
            "services": [{"id": "api", "maximum_cpu_percent": 200, "maximum_memory_percent": 90}],
            "disk_roots": [], "backup_receipts": []}


class FixtureDocker:
    def __init__(self):
        self.calls = []
        self.inventory = FULL_ID[:12]
        self.record = {"id": FULL_ID, "project": metrics.PROJECT, "service": "api", "state": "running", "health": "healthy", "restarts": 2}
        self.stats = {"id": FULL_ID, "cpu": "10.25%", "memory": "4.25MiB / 2GiB", "memory_percent": "0.21%", "network": "13.2kB / 2.1MB"}

    def __call__(self, args):
        self.calls.append(args)
        if args[0] == "ps":
            return self.inventory
        if args[0] == "inspect":
            return json.dumps(self.record)
        if args[0] == "stats":
            return json.dumps(self.stats)
        raise AssertionError(args)


class ProjectMetricsTests(unittest.TestCase):
    def test_explicit_scope_and_reduced_docker_templates(self):
        reader = FixtureDocker()
        result = metrics.collect(config(), reader, now=NOW)
        item = result["containers"][0]
        self.assertEqual(item["status"], "OK")
        self.assertEqual(item["memory_used_bytes_approx"], 4456448)
        self.assertEqual(item["network_received_bytes_approx"], 13200)
        self.assertEqual(reader.calls[0], ["ps", "--all", "--filter", "label=com.docker.compose.project=nux-buildcare-p0", "--format", "{{.ID}}"])
        self.assertEqual(reader.calls[1], ["inspect", "--type", "container", "--format", metrics.INSPECT, FULL_ID[:12]])
        self.assertEqual(reader.calls[2], ["stats", "--no-stream", "--no-trunc", "--format", metrics.STATS, FULL_ID])
        self.assertNotIn("Env", metrics.INSPECT)
        self.assertNotIn("Mounts", metrics.INSPECT)

    def test_unimplemented_metrics_are_unknown_never_zero(self):
        result = metrics.collect(config(), FixtureDocker(), now=NOW)
        self.assertEqual(result["overall_status"], "UNKNOWN")
        self.assertEqual(result["exit_code"], 3)
        self.assertTrue(all(v["status"] == "UNKNOWN" for v in result["unavailable_metrics"]))
        self.assertTrue(all("value" not in v for v in result["unavailable_metrics"]))
        self.assertEqual(result["expires_at_seconds"], NOW + 120)

    def test_wrong_project_or_service_rejected_before_stats(self):
        for key, value in (("project", "other-project"), ("service", "unrelated")):
            reader = FixtureDocker()
            reader.record[key] = value
            result = metrics.collect(config(), reader, now=NOW)
            self.assertEqual(result["containers"][0]["reason"], "DOCKER_SCOPE_MISMATCH")
            self.assertFalse(any(call[0] == "stats" for call in reader.calls))

    def test_nonstring_docker_enums_fail_closed_before_stats(self):
        for field in ("service", "state", "health"):
            for invalid in ([], {}, 17, True):
                with self.subTest(field=field, value=invalid):
                    reader = FixtureDocker()
                    reader.record[field] = invalid
                    result = metrics.collect(config(), reader, now=NOW)
                    item = result["containers"][0]
                    self.assertEqual(item["status"], "UNKNOWN")
                    self.assertNotIn("cpu_percent", item)
                    self.assertFalse(any(call[0] == "stats" for call in reader.calls))
                    self.assertNotIn("Traceback", json.dumps(result))

    def test_duplicate_or_excess_inventory_rejected(self):
        for inventory in ("a" * 12 + "\n" + "a" * 12, "\n".join(f"{n:012x}" for n in range(17)), "--bad-argument"):
            reader = FixtureDocker()
            reader.inventory = inventory
            result = metrics.collect(config(), reader, now=NOW)
            self.assertEqual(result["containers"][0]["status"], "UNKNOWN")
            self.assertEqual(len(reader.calls), 1)

    def test_duplicate_service_rejected_before_any_stats(self):
        reader = FixtureDocker()
        reader.inventory = FULL_ID[:12] + "\n" + "b" * 12
        def call(args):
            if args[0] == "inspect":
                reader.record["id"] = ("b" if args[-1].startswith("b") else "a") * 64
            return reader(args)
        result = metrics.collect(config(), call, now=NOW)
        self.assertEqual(result["containers"][0]["reason"], "DOCKER_SCOPE_MISMATCH")
        self.assertFalse(any(call[0] == "stats" for call in reader.calls))

    def test_missing_container_critical(self):
        reader = FixtureDocker()
        reader.inventory = ""
        result = metrics.collect(config(), reader, now=NOW)
        self.assertEqual(result["containers"][0]["reason"], "CONTAINER_MISSING")
        self.assertEqual(result["overall_status"], "CRITICAL")
        self.assertEqual(result["exit_code"], 1)

    def test_stopped_container_has_no_fabricated_stats(self):
        reader = FixtureDocker()
        reader.record["state"] = "exited"
        value = metrics.collect(config(), reader, now=NOW)["containers"][0]
        self.assertEqual(value["status"], "CRITICAL")
        self.assertNotIn("cpu_percent", value)
        self.assertEqual(len(reader.calls), 2)

    def test_cpu_memory_and_health_thresholds(self):
        for name, value, state in (("cpu", "200.01%", "CRITICAL"), ("memory_percent", "90.01%", "CRITICAL"), ("cpu", "200%", "OK")):
            reader = FixtureDocker()
            reader.stats[name] = value
            self.assertEqual(metrics.collect(config(), reader, now=NOW)["containers"][0]["status"], state)
        for health, expected in (("unhealthy", "CRITICAL"), ("starting", "UNKNOWN"), (None, "OK")):
            reader = FixtureDocker()
            reader.record["health"] = health
            record = metrics.collect(config(), reader, now=NOW)["containers"][0]
            self.assertEqual(record["status"], expected)
            if health is None:
                self.assertEqual(record["health"], "NOT_CONFIGURED")

    def test_invalid_stats_and_id_cannot_supply_numbers(self):
        for key, value in (("id", "b" * 64), ("cpu", "NaN%"), ("memory", "0B / 0B"), ("memory_percent", "100.1%"), ("network", "-1B / 3B"), ("memory", "5GiB / 2GiB")):
            reader = FixtureDocker()
            reader.stats[key] = value
            record = metrics.collect(config(), reader, now=NOW)["containers"][0]
            self.assertEqual(record["status"], "UNKNOWN")
            self.assertNotIn("cpu_percent", record)

    def test_inventory_error_is_sanitized(self):
        def reader(_):
            raise metrics.MetricsError("DOCKER_TIMEOUT")
        result = metrics.collect(config(), reader, now=NOW)
        self.assertEqual(result["containers"][0]["reason"], "DOCKER_TIMEOUT")
        self.assertEqual(result["overall_status"], "UNKNOWN")

    def test_config_rejects_scope_bounds_paths_and_duplicates(self):
        changes = [{"project": "other"}, {"docker_timeout_seconds": 0}, {"maximum_report_age_seconds": 0}, {"services": []},
                   {"services": config()["services"] * 2}, {"services": [{"id": "api\"injection", "maximum_cpu_percent": 1, "maximum_memory_percent": 1}]},
                   {"services": [{"id": "api", "maximum_cpu_percent": float("nan"), "maximum_memory_percent": 1}]},
                   {"disk_roots": [{"id": "files", "path": "../data", "minimum_free_bytes": 1, "maximum_used_percent": 99}]}]
        for change in changes:
            with self.subTest(change=change), self.assertRaises(metrics.MetricsError):
                metrics.validate_config(dict(config(), **change))

    def test_receipt_kind_rejects_nonstring_configuration(self):
        with tempfile.TemporaryDirectory() as root:
            for invalid in ([], {}, None, True, 17):
                value = config()
                value["backup_receipts"] = [{"id": "files", "kind": invalid, "directory": root, "maximum_age_seconds": 900}]
                with self.subTest(value=invalid), self.assertRaisesRegex(metrics.MetricsError, "CONFIG_RECEIPT_INVALID"):
                    metrics.validate_config(value)

    def test_strict_json_rejects_duplicates_and_nonfinite(self):
        for text in ('{"project":"x","project":"y"}', '{"value":NaN}', '{"value":Infinity}'):
            with self.assertRaises(metrics.MetricsError):
                metrics._json(text)

    def test_huge_json_integer_fails_closed_without_float_overflow(self):
        huge = metrics._json('1' + '0' * 400)
        value = config()
        value["services"][0]["maximum_cpu_percent"] = huge
        with self.assertRaises(metrics.MetricsError):
            metrics.validate_config(value)
        with self.assertRaisesRegex(metrics.MetricsError, "CLOCK_INVALID"):
            metrics.collect(config(), FixtureDocker(), now=huge)

    def test_disk_threshold_and_no_path_output(self):
        with tempfile.TemporaryDirectory() as root:
            item = {"id": "exports", "path": root, "minimum_free_bytes": 20, "maximum_used_percent": 90}
            record = metrics.disk(item, lambda _: Usage(100, 85, 15))
            self.assertEqual(record["status"], "CRITICAL")
            self.assertEqual(record["free_bytes"], 15)
            self.assertNotIn(root, json.dumps(record))
            self.assertEqual(metrics.disk(item, lambda _: Usage(100, 70, 30))["status"], "OK")

    def test_real_temporary_directory_disk_usage(self):
        with tempfile.TemporaryDirectory() as root:
            record = metrics.disk({"id": "exports", "path": root, "minimum_free_bytes": 1, "maximum_used_percent": 100})
            self.assertEqual(record["status"], "OK")
            self.assertGreater(record["total_bytes"], 0)

    def test_missing_or_invalid_disk_is_unknown(self):
        with tempfile.TemporaryDirectory() as root:
            item = {"id": "exports", "path": str(Path(root) / "missing"), "minimum_free_bytes": 1, "maximum_used_percent": 100}
            self.assertEqual(metrics.disk(item)["status"], "UNKNOWN")
            item["path"] = root
            self.assertEqual(metrics.disk(item, lambda _: Usage(0, 0, 0))["status"], "UNKNOWN")

    def _database(self, base, age=60):
        stamp = datetime.fromtimestamp(NOW - age, timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        directory = Path(base) / stamp
        directory.mkdir()
        manifest = {"database": "nux_buildcare", "createdAt": stamp, "bytes": 12, "sha256": "0" * 64, "containsSecrets": True}
        (directory / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        # 如果采集器误读这两个文件，应立即失败；它们不是采集输入。
        (directory / "database.sql").mkdir()
        (directory / "configuration.env").mkdir()
        return {"id": "database", "kind": "database_manifest", "directory": str(directory), "maximum_age_seconds": 900}

    def _snapshot(self, base, age=60):
        directory = Path(base) / "snapshot"
        directory.mkdir()
        manifest = {"format": "buildcare-file-snapshot-v1", "project": "nux-buildcare", "root_kind": "nas-archive",
                    "created_at": datetime.fromtimestamp(NOW - age, timezone.utc).isoformat(), "files": [], "directories": [], "total_bytes": 0}
        raw = json.dumps(manifest).encode()
        (directory / "manifest.json").write_bytes(raw)
        (directory / "COMPLETE.json").write_text(json.dumps({"format": "buildcare-file-snapshot-v1", "manifest_sha256": hashlib.sha256(raw).hexdigest()}), encoding="utf-8")
        return {"id": "files", "kind": "file_snapshot", "directory": str(directory), "maximum_age_seconds": 900}

    def test_database_receipt_fresh_metadata_only_without_secret_reads(self):
        with tempfile.TemporaryDirectory() as root:
            record = metrics.receipt(self._database(root), NOW)
            self.assertEqual(record["status"], "OK")
            self.assertEqual(record["age_seconds"], 60)
            self.assertEqual(record["verification"], "metadata_only")
            self.assertNotIn("restoreVerified", record)
            self.assertNotIn(root, json.dumps(record))

    def test_stale_database_receipt_is_critical(self):
        with tempfile.TemporaryDirectory() as root:
            record = metrics.receipt(self._database(root, age=901), NOW)
            self.assertEqual(record["status"], "CRITICAL")
            self.assertEqual(record["reason"], "RECEIPT_STALE")

    def test_future_database_receipt_is_unknown(self):
        with tempfile.TemporaryDirectory() as root:
            self.assertEqual(metrics.receipt(self._database(root, age=-61), NOW)["status"], "UNKNOWN")

    def test_file_snapshot_metadata_hash_is_required(self):
        with tempfile.TemporaryDirectory() as root:
            item = self._snapshot(root)
            self.assertEqual(metrics.receipt(item, NOW)["status"], "OK")
            (Path(item["directory"]) / "manifest.json").write_bytes(b'{"project":"other"}')
            self.assertEqual(metrics.receipt(item, NOW)["status"], "UNKNOWN")

    def test_file_snapshot_requires_completion_receipt(self):
        with tempfile.TemporaryDirectory() as root:
            item = self._snapshot(root)
            (Path(item["directory"]) / "COMPLETE.json").unlink()
            record = metrics.receipt(item, NOW)
            self.assertEqual(record["status"], "UNKNOWN")
            self.assertNotIn("age_seconds", record)

    def test_snapshot_nonstring_root_kind_is_unknown_without_age(self):
        with tempfile.TemporaryDirectory() as root:
            item = self._snapshot(root)
            path = Path(item["directory"]) / "manifest.json"
            manifest = json.loads(path.read_bytes())
            for invalid in ([], {}, None, True, 17):
                with self.subTest(value=invalid):
                    manifest["root_kind"] = invalid
                    raw = json.dumps(manifest).encode()
                    path.write_bytes(raw)
                    (path.parent / "COMPLETE.json").write_text(json.dumps({"format": "buildcare-file-snapshot-v1", "manifest_sha256": hashlib.sha256(raw).hexdigest()}))
                    result = metrics.receipt(item, NOW)
                    self.assertEqual(result["status"], "UNKNOWN")
                    self.assertNotIn("age_seconds", result)

    def test_receipt_hardlink_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            item = self._database(root)
            os.link(Path(item["directory"]) / "manifest.json", Path(root) / "duplicate.json")
            self.assertEqual(metrics.receipt(item, NOW)["status"], "UNKNOWN")

    def test_receipt_scope_rejects_other_database_or_directory_stamp(self):
        with tempfile.TemporaryDirectory() as root:
            item = self._database(root)
            path = Path(item["directory"]) / "manifest.json"
            manifest = json.loads(path.read_text())
            manifest["database"] = "other"
            path.write_text(json.dumps(manifest))
            self.assertEqual(metrics.receipt(item, NOW)["status"], "UNKNOWN")
            manifest["database"] = "nux_buildcare"
            manifest["createdAt"] = "20261207T000000Z"
            path.write_text(json.dumps(manifest))
            self.assertEqual(metrics.receipt(item, NOW)["status"], "UNKNOWN")

    def test_prometheus_omits_unknown_values_and_carries_freshness(self):
        reader = FixtureDocker()
        reader.inventory = ""
        text = metrics.prometheus(metrics.collect(config(), reader, now=NOW))
        self.assertIn('buildcare_check_status{kind="container",id="api",state="CRITICAL"} 1', text)
        self.assertNotIn("buildcare_container_cpu_percent", text)
        self.assertIn('buildcare_check_status{kind="unavailable",id="mysql_slow_queries",state="UNKNOWN"} 1', text)
        self.assertIn(f"buildcare_sample_expires_at_seconds {NOW + 120}", text)

    def test_docker_reader_is_local_and_does_not_inherit_credentials_or_remote_context(self):
        captured = {}
        def run(args, **kwargs):
            captured.update(args=args, **kwargs)
            return subprocess.CompletedProcess(args, 0, b"safe", b"do-not-print-secret")
        with patch.dict(os.environ, {"DOCKER_HOST": "tcp://other:2375", "DOCKER_CONTEXT": "other", "SECRET": "sensitive"}), patch.object(metrics.subprocess, "run", run):
            self.assertEqual(metrics.DockerReader("empty-config-directory", 3)(["ps"]), "safe")
        self.assertEqual(captured["args"][:5], ["docker", "--host", metrics._docker_host(), "--config", "empty-config-directory"])
        self.assertFalse(captured["shell"])
        for key in ("DOCKER_HOST", "DOCKER_CONTEXT", "SECRET", "HOME", "USERPROFILE"):
            self.assertNotIn(key, captured["env"])

    def test_docker_errors_are_fixed_codes(self):
        for effect, code in ((subprocess.TimeoutExpired(["docker"], 3), "DOCKER_TIMEOUT"), (OSError("secret"), "DOCKER_UNAVAILABLE")):
            with patch.object(metrics.subprocess, "run", side_effect=effect), self.assertRaisesRegex(metrics.MetricsError, code):
                metrics.DockerReader("empty", 3)(["ps"])
        with patch.object(metrics.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, b"", b"password=secret")), self.assertRaisesRegex(metrics.MetricsError, "DOCKER_COMMAND_FAILED"):
            metrics.DockerReader("empty", 3)(["ps"])

    def test_cli_invalid_config_never_echoes_secret_path_or_values(self):
        with tempfile.TemporaryDirectory(prefix="private-marker-") as root:
            path = Path(root) / "config.json"
            path.write_text('{"secret":"never-print-me"}', encoding="utf-8")
            result = subprocess.run([sys.executable, "-B", str(Path(metrics.__file__)), "--config", str(path)], capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 2)
            self.assertNotIn("never-print-me", result.stdout + result.stderr)
            self.assertNotIn(root, result.stdout + result.stderr)
            self.assertEqual(json.loads(result.stdout)["overall_status"], "UNKNOWN")

    def test_cli_nonstring_receipt_kind_returns_sanitized_error_envelope(self):
        with tempfile.TemporaryDirectory(prefix="private-enum-marker-") as root:
            path = Path(root) / "config.json"
            for invalid in ([], {}, None, True, 17):
                with self.subTest(value=invalid):
                    value = config()
                    value["backup_receipts"] = [{"id": "files", "kind": invalid, "directory": root, "maximum_age_seconds": 900}]
                    path.write_text(json.dumps(value), encoding="utf-8")
                    result = subprocess.run([sys.executable, "-B", metrics.__file__, "--config", str(path)], capture_output=True, text=True, timeout=10)
                    self.assertEqual(result.returncode, 2)
                    report = json.loads(result.stdout)
                    self.assertEqual(report["overall_status"], "UNKNOWN")
                    self.assertEqual(report["error"], "METRICS_CONFIGURATION_OR_IO_FAILED")
                    self.assertNotIn(root, result.stdout + result.stderr)
                    self.assertEqual(result.stderr, "")


if __name__ == "__main__":
    unittest.main()
