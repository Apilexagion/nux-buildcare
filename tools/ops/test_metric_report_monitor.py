"""本地指标报告到持久告警状态的契约与故障回归；不发送真实通知。"""
import copy
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest
from unittest import mock

import health_monitor as monitor


class MetricReportMonitorTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.path = self.root / "metrics.json"
        self.state = self.root / "state.json"
        self.now = time.time()
        self.target = {"id": "host_resources", "kind": "metrics", "path": str(self.path),
                       "format": "buildcare-host-metrics-v1", "maximum_age_seconds": 120}
        self.config = {"project": "nux-buildcare", "allowed_hosts": [], "targets": [self.target],
                       "failure_threshold": 2, "timeout_seconds": 1}
        self.report = {"format": self.target["format"], "project": "nux-buildcare",
                       "collected_at_seconds": self.now - 1, "expires_at_seconds": self.now + 100,
                       "overall_status": "OK", "exit_code": 0,
                       "cpu": {"status": "OK"}, "memory": {"status": "OK"}}

    def write(self):
        self.path.write_text(json.dumps(self.report), encoding="utf-8")

    def measured(self):
        self.write()
        return monitor.probe_metrics(self.target, now=self.now)

    def assert_invalid(self):
        self.assertEqual("METRIC_REPORT_INVALID", self.measured()["reason"])

    def test_three_collector_envelopes_and_no_network(self):
        for format_name, project in monitor.METRIC_FORMATS.items():
            with self.subTest(format=format_name):
                self.target["format"] = self.report["format"] = format_name
                self.report["project"] = project
                self.report.update(containers=[{"status": "OK"}], disk_roots=[], backup_receipts=[],
                                   unavailable_metrics=[], checks=[{"status": "OK"}])
                monitor.validate_config(self.config)
                self.write()
                with mock.patch.object(monitor, "_http_request", side_effect=AssertionError("network forbidden")):
                    result = monitor.probe(self.target, 1, lambda *_: self.fail("network forbidden"))
                self.assertTrue(result["healthy"])
                self.assertIsNone(result["status_code"])

    def test_critical_unknown_and_aggregation_order(self):
        for status, code, reason in (("CRITICAL", 1, "METRIC_CRITICAL"), ("UNKNOWN", 3, "METRIC_UNKNOWN"), ("UNKNOWN", 2, "METRIC_UNKNOWN")):
            self.report.update(overall_status=status, exit_code=code)
            self.report["cpu"]["status"] = status
            self.assertEqual(reason, self.measured()["reason"])
        self.report.update(overall_status="CRITICAL", exit_code=1)
        self.report["memory"]["status"] = "CRITICAL"
        self.assertEqual("METRIC_CRITICAL", self.measured()["reason"])

    def test_wrong_format_project_exit_or_aggregate_rejected(self):
        for key, value in (("format", "unknown"), ("project", "unrelated"), ("exit_code", True),
                           ("exit_code", 3), ("overall_status", "UNKNOWN")):
            before = copy.deepcopy(self.report)
            self.report[key] = value
            self.assert_invalid()
            self.report = before

    def test_missing_or_malformed_checks_rejected(self):
        for value in (None, [], "OK", {}, {"status": "UP"}, {"status": []}):
            self.report["cpu"] = value
            self.assert_invalid()
        del self.report["cpu"]
        self.assert_invalid()
        self.target["format"] = self.report["format"] = "buildcare-database-metrics-v1"
        for checks in (None, [], {}, ["OK"], [{"status": "UP"}]):
            self.report["checks"] = checks
            self.assert_invalid()

    def test_project_requires_all_groups_and_container(self):
        self.target["format"] = self.report["format"] = "buildcare-project-metrics-v1"
        self.report.update(project="nux-buildcare-p0", containers=[], disk_roots=[], backup_receipts=[], unavailable_metrics=[])
        self.assert_invalid()
        self.report["containers"] = [{"status": "OK"}]
        self.assertTrue(self.measured()["healthy"])
        for key in ("disk_roots", "backup_receipts", "unavailable_metrics"):
            value = self.report.pop(key)
            self.assert_invalid()
            self.report[key] = value

    def test_stale_future_and_maximum_age_fail_closed(self):
        for collected, expires, reason in ((self.now-121, self.now-1, "METRIC_REPORT_STALE"),
                (self.now, self.now, "METRIC_REPORT_INVALID"), (self.now+61, self.now+120, "METRIC_REPORT_STALE"),
                (self.now-1, self.now+120, "METRIC_REPORT_INVALID")):
            self.report.update(collected_at_seconds=collected, expires_at_seconds=expires)
            self.assertEqual(reason, self.measured()["reason"])
        self.report.update(collected_at_seconds=self.now, expires_at_seconds=self.now+120)
        self.assertTrue(self.measured()["healthy"])

    def test_boolean_nonfinite_and_huge_times_rejected(self):
        for value in (True, None, "123", -1, float("nan"), float("inf"), 10**500):
            self.report["collected_at_seconds"] = value
            self.assert_invalid()

    def test_duplicate_json_and_overflow_in_unused_field_rejected(self):
        self.write()
        raw = self.path.read_text()
        for suffix in (',"exit_code":0}', ',"unused":1e999}', ',"unused":NaN}'):
            self.path.write_text(raw[:-1] + suffix)
            self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target, now=self.now)["reason"])

    def test_missing_directory_and_oversized_input_rejected(self):
        self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])
        self.path.mkdir()
        self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])
        self.path.rmdir()
        self.path.write_bytes(b" " * (1024 * 1024 + 1))
        self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])

    def test_hardlink_and_path_change_rejected(self):
        self.write()
        linked = self.root / "hardlink.json"
        os.link(self.path, linked)
        self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])
        linked.unlink()
        with mock.patch.object(monitor, "read_checked", side_effect=monitor.BackupPathError("sensitive path")):
            self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])

    @unittest.skipUnless(os.name == "nt", "Windows实际目录联接")
    def test_actual_windows_junction_rejected(self):
        self.write()
        junction = self.root / "junction"
        command = "$ErrorActionPreference='Stop'; New-Item -ItemType Junction -Path $env:BUILDCARE_TEST_LINK -Target $env:BUILDCARE_TEST_TARGET | Out-Null"
        result = subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-Command", command],
                                env=dict(os.environ, BUILDCARE_TEST_LINK=str(junction), BUILDCARE_TEST_TARGET=str(self.root)),
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
        self.assertEqual(0, result.returncode)
        try:
            self.target["path"] = str(junction / self.path.name)
            self.assertEqual("METRIC_REPORT_INVALID", monitor.probe_metrics(self.target)["reason"])
        finally:
            os.rmdir(junction)

    def test_invalid_target_config_is_fixed_error(self):
        for key, value in (("format", []), ("format", "unknown"), ("maximum_age_seconds", True),
                ("maximum_age_seconds", 9), ("maximum_age_seconds", 3601), ("path", "relative.json"),
                ("path", str(self.root / ".." / "data.json")), ("path", str(self.root / "data.env")),
                ("path", "//server/share/data.json"), ("path", str(self.path) + ":stream")):
            config = copy.deepcopy(self.config)
            config["targets"][0][key] = value
            with self.assertRaises(monitor.MonitorError):
                monitor.validate_config(config)

    def test_real_files_threshold_stable_id_ambiguous_delivery_and_recovery(self):
        events = []
        delivery = ["UNKNOWN"]
        def sink(event):
            events.append(event.copy())
            return delivery[0]
        def run():
            self.write()
            return monitor.run_once(self.config, self.state, sink=sink,
                                    transport=lambda *_: self.fail("network forbidden"))["targets"][0]
        self.report.update(overall_status="CRITICAL", exit_code=1)
        self.report["cpu"]["status"] = "CRITICAL"
        self.assertEqual("FAILING", run()["health"])
        self.assertEqual([], events)
        self.assertEqual("UNKNOWN", run()["notification"]["delivery"])
        self.report.update(overall_status="OK", exit_code=0)
        self.report["cpu"]["status"] = "OK"
        self.assertEqual("HEALTHY", run()["health"])
        self.assertEqual(events[0], events[1])
        delivery[0] = "SENT"
        self.assertEqual("ALERT", run()["notification"]["event"])
        self.assertEqual("RECOVERY", run()["notification"]["event"])
        self.assertEqual("NOT_REQUIRED", run()["notification"]["delivery"])
        combined = json.dumps(events) + self.state.read_text() + json.dumps(run())
        self.assertNotIn(str(self.path), combined)
        self.assertNotIn("collected_at_seconds", combined)

    def test_expired_good_report_counts_failure_without_reusing_previous_health(self):
        self.write()
        first = monitor.run_once(self.config, self.state)
        self.assertTrue(first["all_healthy"])
        self.report.update(collected_at_seconds=self.now-122, expires_at_seconds=self.now-2)
        self.write()
        second = monitor.run_once(self.config, self.state)
        self.assertFalse(second["all_healthy"])
        self.assertEqual("METRIC_REPORT_STALE", second["targets"][0]["reason"])


if __name__ == "__main__":
    unittest.main()
