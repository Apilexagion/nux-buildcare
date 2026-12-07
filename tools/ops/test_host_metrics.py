"""主机总量采样的Windows API/Linux proc夹具与失败关闭测试。"""
from __future__ import annotations

import ctypes
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, mock_open, patch

import host_metrics as host


def config():
    return {"project": "nux-buildcare", "maximum_cpu_used_percent": 90, "maximum_memory_used_percent": 90,
            "minimum_available_memory_bytes": 20, "maximum_report_age_seconds": 120}


class FixtureReader:
    cpu_source = "fixture_total_cpu"
    memory_source = "fixture_total_physical_memory"

    def __init__(self):
        self.values = iter(({"total_ticks": 1000, "idle_ticks": 500}, {"total_ticks": 1100, "idle_ticks": 540}))
        self.memory_value = {"total_bytes": 1000, "available_bytes": 300}

    def cpu(self):
        return next(self.values)

    def memory(self):
        return self.memory_value


def collect(reader=None, settings=None, *, duration=1, wall_delta=None):
    sleep = Mock()
    wall_values = iter((10000, 10000 + (duration if wall_delta is None else wall_delta)))
    mono_values = iter((100, 100 + duration))
    report = host.collect(config() if settings is None else settings, FixtureReader() if reader is None else reader,
                          sleep=sleep, wall=lambda: next(wall_values), monotonic=lambda: next(mono_values))
    sleep.assert_called_once_with(1.0)
    return report


class HostMetricsTests(unittest.TestCase):
    def test_fixed_window_and_cpu_denominator_host_total(self):
        result = collect()
        self.assertEqual(result["cpu"]["used_percent"], 60)
        self.assertEqual(result["memory"]["used_percent"], 70)
        self.assertEqual(result["overall_status"], "OK")
        self.assertEqual(result["exit_code"], 0)
        self.assertEqual(result["sample_requested_seconds"], 1)
        self.assertEqual(result["sample_actual_seconds"], 1)
        self.assertEqual(result["collected_at_seconds"], 10001)
        self.assertEqual(result["expires_at_seconds"], 10120)
        self.assertEqual(result["format"], "buildcare-host-metrics-v1")

    def test_cpu_threshold_critical_memory_still_ok(self):
        settings = config()
        settings["maximum_cpu_used_percent"] = 59
        result = collect(settings=settings)
        self.assertEqual(result["cpu"]["status"], "CRITICAL")
        self.assertEqual(result["memory"]["status"], "OK")
        self.assertEqual(result["exit_code"], 1)

    def test_memory_percent_and_available_bytes_both_enforced(self):
        for change in ({"maximum_memory_used_percent": 69}, {"minimum_available_memory_bytes": 301}):
            result = collect(settings=dict(config(), **change))
            self.assertEqual(result["memory"]["status"], "CRITICAL")
            self.assertEqual(result["exit_code"], 1)

    def test_threshold_equality_is_normal(self):
        result = collect(settings=dict(config(), maximum_cpu_used_percent=60, maximum_memory_used_percent=70, minimum_available_memory_bytes=300))
        self.assertEqual(result["overall_status"], "OK")

    def test_invalid_or_reset_cpu_counters_are_unknown_without_numeric_value(self):
        bad = (({"total_ticks": 100, "idle_ticks": 90}, {"total_ticks": 100, "idle_ticks": 90}),
               ({"total_ticks": 100, "idle_ticks": 90}, {"total_ticks": 90, "idle_ticks": 80}),
               ({"total_ticks": 100, "idle_ticks": 90}, {"total_ticks": 120, "idle_ticks": 80}),
               ({"total_ticks": 100, "idle_ticks": 90}, {"total_ticks": 120, "idle_ticks": 115}),
               ({"total_ticks": True, "idle_ticks": 0}, {"total_ticks": 120, "idle_ticks": 80}))
        for values in bad:
            reader = FixtureReader()
            reader.values = iter(values)
            result = collect(reader)
            self.assertEqual(result["cpu"]["status"], "UNKNOWN")
            self.assertNotIn("used_percent", result["cpu"])
            self.assertEqual(result["memory"]["status"], "OK")
            self.assertEqual(result["exit_code"], 3)

    def test_too_short_or_delayed_cpu_window_is_unknown(self):
        for duration in (.5, 5.01):
            result = collect(duration=duration)
            self.assertEqual(result["cpu"]["reason"], "CPU_SAMPLE_WINDOW_INVALID")
            self.assertNotIn("used_percent", result["cpu"])
            self.assertEqual(result["memory"]["status"], "OK")

    def test_wall_clock_jump_is_rejected(self):
        for delta in (-10, 10):
            with self.assertRaisesRegex(host.HostMetricsError, "CLOCK_CHANGED_OR_INVALID"):
                collect(wall_delta=delta)

    def test_unavailable_cpu_does_not_hide_memory_threshold(self):
        reader = FixtureReader()
        reader.cpu = Mock(side_effect=host.HostMetricsError("CPU_TOTAL_API_FAILED"))
        reader.memory_value = {"total_bytes": 1000, "available_bytes": 10}
        result = collect(reader)
        self.assertEqual(result["cpu"]["status"], "UNKNOWN")
        self.assertEqual(result["memory"]["status"], "CRITICAL")
        self.assertEqual(result["exit_code"], 1)

    def test_memory_invalid_values_unknown_not_zero(self):
        for memory in ({"total_bytes": 0, "available_bytes": 0}, {"total_bytes": 100, "available_bytes": 101},
                       {"total_bytes": 100, "available_bytes": -1}, {"total_bytes": 100, "available_bytes": True}):
            reader = FixtureReader()
            reader.memory_value = memory
            result = collect(reader)
            self.assertEqual(result["memory"]["status"], "UNKNOWN")
            self.assertNotIn("total_bytes", result["memory"])

    def test_memory_os_error_is_sanitized(self):
        reader = FixtureReader()
        reader.memory = Mock(side_effect=OSError("sensitive-path-and-data"))
        result = collect(reader)
        self.assertEqual(result["memory"]["reason"], "MEMORY_TOTAL_UNAVAILABLE")
        self.assertNotIn("sensitive", json.dumps(result))

    def test_config_rejects_scope_extra_fields_nonfinite_and_huge_integers(self):
        for changes in ({"project": "other"}, {"extra": "ignored"}, {"maximum_cpu_used_percent": float("nan")},
                        {"maximum_memory_used_percent": 101}, {"maximum_report_age_seconds": 0},
                        {"maximum_cpu_used_percent": 10**400}, {"minimum_available_memory_bytes": True}):
            with self.assertRaises(host.HostMetricsError):
                host.validate_config(dict(config(), **changes))

    def test_native_structure_layout_and_filetime_high_word(self):
        self.assertEqual(ctypes.sizeof(host.FileTime), 8)
        self.assertEqual(ctypes.sizeof(host.MemoryStatus), 64)
        self.assertEqual(host._ticks(host.FileTime(7, 1)), 2**32 + 7)

    def _native(self, groups=1, cpu_result=1, memory_result=1):
        def system_times(idle, kernel, user):
            for pointer, value in ((idle, 500), (kernel, 700), (user, 300)):
                target = ctypes.cast(pointer, ctypes.POINTER(host.FileTime)).contents
                target.low, target.high = value, 0
            return cpu_result
        def memory_status(pointer):
            status = ctypes.cast(pointer, ctypes.POINTER(host.MemoryStatus)).contents
            self.assertEqual(status.length, 64)
            status.total_physical, status.available_physical = 1000, 300
            return memory_result
        return SimpleNamespace(GetActiveProcessorGroupCount=Mock(return_value=groups),
                               GetSystemTimes=Mock(side_effect=system_times), GlobalMemoryStatusEx=Mock(side_effect=memory_status))

    def test_windows_ffi_only_total_apis_and_idle_not_double_counted(self):
        native = self._native()
        reader = host.WindowsReader(native)
        self.assertEqual(reader.cpu(), {"total_ticks": 1000, "idle_ticks": 500})
        self.assertEqual(reader.memory(), {"total_bytes": 1000, "available_bytes": 300})
        native.GetSystemTimes.assert_called_once()
        native.GlobalMemoryStatusEx.assert_called_once()
        native.GetActiveProcessorGroupCount.assert_called_once_with()

    def test_windows_multiple_processor_groups_unknown_without_partial_cpu_claim(self):
        native = self._native(groups=2)
        reader = host.WindowsReader(native)
        with self.assertRaisesRegex(host.HostMetricsError, "CPU_MULTIPLE_PROCESSOR_GROUPS_UNSUPPORTED"):
            reader.cpu()
        native.GetSystemTimes.assert_not_called()
        self.assertEqual(reader.memory()["total_bytes"], 1000)

    def test_windows_api_failure_codes(self):
        with self.assertRaisesRegex(host.HostMetricsError, "CPU_TOTAL_API_FAILED"):
            host.WindowsReader(self._native(cpu_result=0)).cpu()
        with self.assertRaisesRegex(host.HostMetricsError, "MEMORY_TOTAL_API_FAILED"):
            host.WindowsReader(self._native(memory_result=0)).memory()
        with self.assertRaisesRegex(host.HostMetricsError, "CPU_GROUP_COUNT_INVALID"):
            host.WindowsReader(self._native(groups=0)).cpu()

    def test_linux_guest_not_double_counted_and_iowait_not_busy(self):
        value = host.parse_linux_cpu("cpu 100 20 40 500 30 5 5 10 60 10\n")
        self.assertEqual(value, {"total_ticks": 710, "idle_ticks": 530,
                                 "component_ticks": (100, 20, 40, 500, 30, 5, 5, 10)})

    def test_linux_masked_component_regressions_are_unknown_without_numeric_value(self):
        first = host.parse_linux_cpu("cpu " + " ".join(["100"] * 8))
        for index in range(8):
            with self.subTest(component=index):
                values = [120] * 8
                values[index] = 99
                second = host.parse_linux_cpu("cpu " + " ".join(map(str, values)))
                # total和idle合计仍增长，不能仅靠聚合差分发现单项回退。
                self.assertGreater(second["total_ticks"], first["total_ticks"])
                self.assertGreater(second["idle_ticks"], first["idle_ticks"])
                reader = FixtureReader()
                reader.values = iter((first, second))
                report = collect(reader)
                self.assertEqual(report["cpu"]["status"], "UNKNOWN")
                self.assertEqual(report["cpu"]["reason"], "CPU_COMPONENT_COUNTER_RESET_OR_INVALID")
                self.assertNotIn("used_percent", report["cpu"])
                self.assertEqual(report["memory"]["status"], "OK")
                self.assertEqual(report["exit_code"], 3)

    def test_linux_components_require_matching_shape_ranges_and_aggregates(self):
        first = host.parse_linux_cpu("cpu 10 0 10 100 10 0 0 0")
        second = host.parse_linux_cpu("cpu 20 0 20 120 15 0 0 0")
        malformed = [dict(second, component_ticks=[]),
                     dict(second, component_ticks=(20, 0, 20, 120, 15, 0, 0)),
                     dict(second, component_ticks=(True, 0, 20, 120, 15, 0, 0, 0)),
                     dict(second, component_ticks=(2**64, 0, 20, 120, 15, 0, 0, 0)),
                     dict(second, total_ticks=176), dict(second, idle_ticks=136),
                     {"total_ticks": second["total_ticks"], "idle_ticks": second["idle_ticks"]}]
        for value in malformed:
            with self.subTest(value=value), self.assertRaises(host.HostMetricsError):
                host.cpu_usage(first, value)

    def test_linux_increasing_components_keep_guest_exclusion_and_busy_formula(self):
        reader = FixtureReader()
        reader.values = iter((host.parse_linux_cpu("cpu 10 0 10 100 10 0 0 0 5 0"),
                              host.parse_linux_cpu("cpu 20 0 20 120 15 0 0 0 10 0")))
        report = collect(reader)
        self.assertEqual(report["cpu"]["status"], "OK")
        self.assertEqual(report["cpu"]["used_percent"], 44.4444)
        self.assertEqual(report["exit_code"], 0)

    def test_linux_invalid_cpu_line_rejected(self):
        for line in ("cpu0 1 2 3 4 5 6 7 8", "cpu 1 2 3 4", "cpu 1 2 3 4 5 6 7 -1", "cpu 1 2 3 4 5 6 7 ９", "cpu 1 2 3 4 5 6 7 " + "9" * 21):
            with self.assertRaises(host.HostMetricsError):
                host.parse_linux_cpu(line)

    def test_linux_memory_requires_available_not_free_fallback(self):
        self.assertEqual(host.parse_linux_memory("MemTotal: 1000 kB\nMemAvailable: 300 kB\nMemFree: 20 kB\n"),
                         {"total_bytes": 1024000, "available_bytes": 307200})
        for text in ("MemTotal: 100 kB\nMemFree: 30 kB\n", "MemTotal: 100 kB\nMemAvailable: 30 MB\n",
                     "MemTotal: 100 kB\nMemAvailable: 30 kB\nMemAvailable: 40 kB\n"):
            with self.assertRaises(host.HostMetricsError):
                host.parse_linux_memory(text)

    def test_linux_reader_reads_only_static_total_paths_and_first_cpu_line(self):
        opened = mock_open(read_data="cpu 1 2 3 4 5 6 7 8\ncpu0 999999 999999\n")
        with patch("builtins.open", opened):
            self.assertEqual(host.LinuxReader().cpu()["total_ticks"], 36)
        opened.assert_called_once_with("/proc/stat", "r", encoding="ascii")
        opened().readline.assert_called_once_with(8193)
        opened = mock_open(read_data="MemTotal: 100 kB\nMemAvailable: 30 kB\n")
        with patch("builtins.open", opened):
            self.assertEqual(host.LinuxReader().memory()["available_bytes"], 30720)
        opened.assert_called_once_with("/proc/meminfo", "r", encoding="ascii")
        opened().read.assert_called_once_with(65537)

    def test_linux_proc_failure_and_oversize_unknown(self):
        with patch("builtins.open", side_effect=OSError("private")), self.assertRaisesRegex(host.HostMetricsError, "LINUX_CPU_TOTAL_UNAVAILABLE"):
            host.LinuxReader().cpu()
        with patch("builtins.open", mock_open(read_data="x" * 8193)), self.assertRaisesRegex(host.HostMetricsError, "LINUX_CPU_TOTAL_TOO_LARGE"):
            host.LinuxReader().cpu()
        with patch("builtins.open", mock_open(read_data="x" * 65537)), self.assertRaisesRegex(host.HostMetricsError, "LINUX_MEMORY_TOTAL_TOO_LARGE"):
            host.LinuxReader().memory()

    def test_unsupported_platform_remains_unknown(self):
        result = collect(host.UnavailableReader())
        self.assertEqual(result["overall_status"], "UNKNOWN")
        self.assertEqual(result["exit_code"], 3)
        self.assertNotIn("used_percent", result["cpu"])

    def test_cli_rejects_duplicate_json_nonfinite_and_sensitive_unknown_fields(self):
        for raw in ('{"project":"nux-buildcare","project":"other"}', '{"x":NaN}', '{"password":"never-print-me"}'):
            with tempfile.TemporaryDirectory(prefix="private-host-metrics-") as root:
                path = Path(root) / "config.json"
                path.write_text(raw, encoding="utf-8")
                result = subprocess.run([sys.executable, "-B", host.__file__, "--config", str(path)], capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode, 2)
                self.assertEqual(json.loads(result.stdout)["overall_status"], "UNKNOWN")
                self.assertNotIn("never-print-me", result.stdout + result.stderr)
                self.assertNotIn(root, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
