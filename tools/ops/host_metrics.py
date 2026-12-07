"""单次只读主机总量采样；不枚举进程/用户/设备、不联网、不注册调度。"""
from __future__ import annotations

import argparse
import ctypes
from datetime import datetime, timezone
import json
import math
import os
from pathlib import Path
import sys
import time

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import BackupPathError, read_checked

FORMAT = "buildcare-host-metrics-v1"
PROJECT = "nux-buildcare"
SAMPLE_SECONDS = 1.0
MAX_SAMPLE_SECONDS = 5.0


class HostMetricsError(ValueError):
    """仅携带固定错误码，不输出路径、主机标识或原始异常。"""


class FileTime(ctypes.Structure):
    _fields_ = [("low", ctypes.c_uint32), ("high", ctypes.c_uint32)]


class MemoryStatus(ctypes.Structure):
    _fields_ = [("length", ctypes.c_uint32), ("load", ctypes.c_uint32),
                ("total_physical", ctypes.c_uint64), ("available_physical", ctypes.c_uint64),
                ("total_pagefile", ctypes.c_uint64), ("available_pagefile", ctypes.c_uint64),
                ("total_virtual", ctypes.c_uint64), ("available_virtual", ctypes.c_uint64),
                ("available_extended_virtual", ctypes.c_uint64)]


def _ticks(value):
    return (value.high << 32) | value.low


def _number(value, minimum, maximum):
    return type(value) in (int, float) and minimum <= value <= maximum and math.isfinite(value)


def _integer(value, minimum, maximum):
    return type(value) is int and minimum <= value <= maximum


def _pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise HostMetricsError("JSON_DUPLICATE_KEY")
        result[key] = value
    return result


def validate_config(config):
    fields = {"project", "maximum_cpu_used_percent", "maximum_memory_used_percent",
              "minimum_available_memory_bytes", "maximum_report_age_seconds"}
    if not isinstance(config, dict) or set(config) != fields or config["project"] != PROJECT:
        raise HostMetricsError("CONFIG_INVALID")
    if not _number(config["maximum_cpu_used_percent"], 1, 100) or not _number(config["maximum_memory_used_percent"], 1, 100):
        raise HostMetricsError("CONFIG_THRESHOLD_INVALID")
    if not _integer(config["minimum_available_memory_bytes"], 1, 2**63 - 1) or not _integer(config["maximum_report_age_seconds"], 10, 3600):
        raise HostMetricsError("CONFIG_BOUNDS_INVALID")
    return config


class WindowsReader:
    cpu_source = "windows_GetSystemTimes"
    memory_source = "windows_GlobalMemoryStatusEx"

    def __init__(self, native=None):
        try:
            self.native = native if native is not None else ctypes.WinDLL("kernel32", use_last_error=True)
            self.native.GetSystemTimes.argtypes = [ctypes.POINTER(FileTime)] * 3
            self.native.GetSystemTimes.restype = ctypes.c_int
            self.native.GlobalMemoryStatusEx.argtypes = [ctypes.POINTER(MemoryStatus)]
            self.native.GlobalMemoryStatusEx.restype = ctypes.c_int
            self.native.GetActiveProcessorGroupCount.argtypes = []
            self.native.GetActiveProcessorGroupCount.restype = ctypes.c_uint16
        except (OSError, AttributeError):
            raise HostMetricsError("WINDOWS_TOTAL_API_UNAVAILABLE") from None

    def cpu(self):
        groups = self.native.GetActiveProcessorGroupCount()
        if groups != 1:
            # GetSystemTimes在多处理器组主机上不能声称是全主机总量；只取数量，不枚举。
            raise HostMetricsError("CPU_MULTIPLE_PROCESSOR_GROUPS_UNSUPPORTED" if groups > 1 else "CPU_GROUP_COUNT_INVALID")
        idle, kernel, user = FileTime(), FileTime(), FileTime()
        if not self.native.GetSystemTimes(ctypes.byref(idle), ctypes.byref(kernel), ctypes.byref(user)):
            raise HostMetricsError("CPU_TOTAL_API_FAILED")
        # Windows kernel累计时间已包含idle，不得再次相加。
        return {"total_ticks": _ticks(kernel) + _ticks(user), "idle_ticks": _ticks(idle)}

    def memory(self):
        status = MemoryStatus()
        status.length = ctypes.sizeof(status)
        if not self.native.GlobalMemoryStatusEx(ctypes.byref(status)):
            raise HostMetricsError("MEMORY_TOTAL_API_FAILED")
        return {"total_bytes": status.total_physical, "available_bytes": status.available_physical}


def parse_linux_cpu(line):
    fields = line.split()
    if len(fields) < 9 or len(fields) > 11 or fields[0] != "cpu" or any(not value.isascii() or not value.isdecimal() or len(value) > 20 for value in fields[1:]):
        raise HostMetricsError("LINUX_CPU_TOTAL_INVALID")
    values = [int(value) for value in fields[1:]]
    if any(value > 2**64 - 1 for value in values):
        raise HostMetricsError("LINUX_CPU_TOTAL_INVALID")
    # guest/guest_nice已包含在user/nice，不能再加；iowait按非忙碌时间处理。
    return {"total_ticks": sum(values[:8]), "idle_ticks": values[3] + values[4],
            "component_ticks": tuple(values[:8])}


def parse_linux_memory(text):
    wanted = {}
    for line in text.splitlines():
        fields = line.split()
        if fields and fields[0] in {"MemTotal:", "MemAvailable:"}:
            if len(fields) != 3 or fields[2] != "kB" or not fields[1].isascii() or not fields[1].isdecimal() or len(fields[1]) > 18 or fields[0] in wanted:
                raise HostMetricsError("LINUX_MEMORY_TOTAL_INVALID")
            wanted[fields[0]] = int(fields[1]) * 1024
    if set(wanted) != {"MemTotal:", "MemAvailable:"}:
        # 不把MemFree或自行拼接缓存当作MemAvailable。
        raise HostMetricsError("LINUX_MEMORY_AVAILABLE_MISSING")
    return {"total_bytes": wanted["MemTotal:"], "available_bytes": wanted["MemAvailable:"]}


class LinuxReader:
    cpu_source = "linux_proc_stat_total"
    memory_source = "linux_proc_meminfo_total"

    def cpu(self):
        try:
            with open("/proc/stat", "r", encoding="ascii") as source:
                line = source.readline(8193)
            if len(line) > 8192:
                raise HostMetricsError("LINUX_CPU_TOTAL_TOO_LARGE")
            return parse_linux_cpu(line)
        except (OSError, UnicodeError):
            raise HostMetricsError("LINUX_CPU_TOTAL_UNAVAILABLE") from None

    def memory(self):
        try:
            with open("/proc/meminfo", "r", encoding="ascii") as source:
                text = source.read(65537)
            if len(text) > 65536:
                raise HostMetricsError("LINUX_MEMORY_TOTAL_TOO_LARGE")
            return parse_linux_memory(text)
        except (OSError, UnicodeError):
            raise HostMetricsError("LINUX_MEMORY_TOTAL_UNAVAILABLE") from None


class UnavailableReader:
    cpu_source = "unsupported_platform"
    memory_source = "unsupported_platform"

    def cpu(self):
        raise HostMetricsError("HOST_TOTAL_PLATFORM_UNSUPPORTED")

    def memory(self):
        raise HostMetricsError("HOST_TOTAL_PLATFORM_UNSUPPORTED")


def reader_for_platform():
    if sys.platform == "win32":
        try:
            return WindowsReader()
        except HostMetricsError:
            return UnavailableReader()
    return LinuxReader() if sys.platform.startswith("linux") else UnavailableReader()


def cpu_usage(first, second):
    fields = {"total_ticks", "idle_ticks"}
    for value in (first, second):
        if not isinstance(value, dict) or set(value) not in (fields, fields | {"component_ticks"}) or not _integer(value["total_ticks"], 0, 2**68 - 1) or not _integer(value["idle_ticks"], 0, value["total_ticks"]):
            raise HostMetricsError("CPU_TOTAL_COUNTER_INVALID")
        if "component_ticks" in value:
            components = value["component_ticks"]
            if not isinstance(components, tuple) or len(components) != 8 or any(not _integer(item, 0, 2**64 - 1) for item in components) or sum(components) != value["total_ticks"] or components[3] + components[4] != value["idle_ticks"]:
                raise HostMetricsError("CPU_COMPONENT_COUNTER_INVALID")
    if set(first) != set(second):
        raise HostMetricsError("CPU_COMPONENT_COUNTER_INVALID")
    if "component_ticks" in first and any(after < before for before, after in zip(first["component_ticks"], second["component_ticks"])):
        # 单项回退可被其他分量增长掩盖，必须在聚合差分前拒绝。
        raise HostMetricsError("CPU_COMPONENT_COUNTER_RESET_OR_INVALID")
    total = second["total_ticks"] - first["total_ticks"]
    idle = second["idle_ticks"] - first["idle_ticks"]
    if total <= 0 or not 0 <= idle <= total:
        raise HostMetricsError("CPU_TOTAL_COUNTER_RESET_OR_INVALID")
    return (total - idle) / total * 100


def memory_usage(value):
    if not isinstance(value, dict) or set(value) != {"total_bytes", "available_bytes"} or not _integer(value["total_bytes"], 1, 2**64 - 1) or not _integer(value["available_bytes"], 0, value["total_bytes"]):
        raise HostMetricsError("MEMORY_TOTAL_COUNTER_INVALID")
    return (value["total_bytes"] - value["available_bytes"]) / value["total_bytes"] * 100


def collect(config, reader=None, *, sleep=time.sleep, wall=time.time, monotonic=time.monotonic):
    config = validate_config(config)
    reader = reader_for_platform() if reader is None else reader
    started_wall, started_mono = wall(), monotonic()
    if not _number(started_wall, 0, 253402300799) or not _number(started_mono, 0, 2**53):
        raise HostMetricsError("CLOCK_INVALID")
    cpu = {"source": reader.cpu_source, "scope": "executing_os_total", "status": "UNKNOWN", "reason": "CPU_NOT_SAMPLED"}
    memory = {"source": reader.memory_source, "scope": "executing_os_physical_total", "status": "UNKNOWN", "reason": "MEMORY_NOT_SAMPLED"}
    first = None
    try:
        first = reader.cpu()
    except (HostMetricsError, OSError) as error:
        cpu["reason"] = str(error) if isinstance(error, HostMetricsError) else "CPU_TOTAL_UNAVAILABLE"
    sleep(SAMPLE_SECONDS)
    duration = monotonic() - started_mono
    try:
        if not _number(duration, SAMPLE_SECONDS * .8, MAX_SAMPLE_SECONDS):
            raise HostMetricsError("CPU_SAMPLE_WINDOW_INVALID")
        if first is not None:
            used = cpu_usage(first, reader.cpu())
            failed = used > config["maximum_cpu_used_percent"]
            cpu.update(used_percent=round(used, 4), status="CRITICAL" if failed else "OK", reason="CPU_THRESHOLD" if failed else "OK")
    except (HostMetricsError, OSError) as error:
        cpu["reason"] = str(error) if isinstance(error, HostMetricsError) else "CPU_TOTAL_UNAVAILABLE"
    try:
        measured = reader.memory()
        used = memory_usage(measured)
        failed = used > config["maximum_memory_used_percent"] or measured["available_bytes"] < config["minimum_available_memory_bytes"]
        memory.update(measured, used_bytes=measured["total_bytes"] - measured["available_bytes"], used_percent=round(used, 4),
                      status="CRITICAL" if failed else "OK", reason="MEMORY_THRESHOLD" if failed else "OK")
    except (HostMetricsError, OSError) as error:
        memory["reason"] = str(error) if isinstance(error, HostMetricsError) else "MEMORY_TOTAL_UNAVAILABLE"
    finished_wall = wall()
    if not _number(finished_wall, 0, 253402300799) or not _number(duration, 0, 2**53) or abs((finished_wall - started_wall) - duration) > 2:
        raise HostMetricsError("CLOCK_CHANGED_OR_INVALID")
    overall = "CRITICAL" if "CRITICAL" in {cpu["status"], memory["status"]} else "UNKNOWN" if "UNKNOWN" in {cpu["status"], memory["status"]} else "OK"
    return {"format": FORMAT, "project": PROJECT, "platform": "windows" if sys.platform == "win32" else "linux" if sys.platform.startswith("linux") else "unsupported",
            "sample_started_at": datetime.fromtimestamp(started_wall, timezone.utc).isoformat(),
            "collected_at": datetime.fromtimestamp(finished_wall, timezone.utc).isoformat(),
            "collected_at_seconds": finished_wall, "expires_at_seconds": started_wall + config["maximum_report_age_seconds"],
            "sample_requested_seconds": SAMPLE_SECONDS, "sample_actual_seconds": round(duration, 6),
            "cpu": cpu, "memory": memory, "overall_status": overall,
            "exit_code": 1 if overall == "CRITICAL" else 3 if overall == "UNKNOWN" else 0,
            "coverage": "host_cpu_and_physical_memory_only"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    args = parser.parse_args()
    try:
        raw = read_checked(Path(args.config), maximum=65536)
        config = json.loads(raw, object_pairs_hook=_pairs, parse_constant=lambda _: (_ for _ in ()).throw(HostMetricsError("JSON_NONFINITE")))
        report = collect(config)
        print(json.dumps(report, ensure_ascii=False, allow_nan=False))
        return report["exit_code"]
    except (HostMetricsError, BackupPathError, OSError, ValueError, RecursionError):
        print(json.dumps({"format": FORMAT, "project": PROJECT, "overall_status": "UNKNOWN", "error": "HOST_METRICS_CONFIGURATION_OR_IO_FAILED", "exit_code": 2}))
        return 2


if __name__ == "__main__":
    sys.exit(main())
