"""本机明确项目的单次只读指标；不采集凭证、不发送消息、不代替全栈验收。"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import BackupPathError, checked_path, read_checked

PROJECT = "nux-buildcare-p0"
FORMAT = "buildcare-project-metrics-v1"
UNSUPPORTED = ("api_5xx_ratio", "api_latency", "mysql_slow_queries", "notification_backlog",
               "nas_archive_backlog", "nas_identity_and_heartbeat", "named_volume_bytes",
               "network_egress_rate", "host_cpu_and_memory", "ecs_liveness")
ID = re.compile(r"[a-z][a-z0-9_]{0,39}\Z")
SHA = re.compile(r"[0-9a-f]{64}\Z")
MAX_JSON = 32 * 1024 * 1024
INSPECT = ('{"id":{{json .Id}},"project":{{json (index .Config.Labels "com.docker.compose.project")}},'
           '"service":{{json (index .Config.Labels "com.docker.compose.service")}},'
           '"state":{{json .State.Status}},"health":{{if (index .State "Health")}}{{json (index .State "Health" "Status")}}'
           '{{else}}null{{end}},"restarts":{{json .RestartCount}}}')
STATS = ('{"id":{{json .ID}},"cpu":{{json .CPUPerc}},"memory":{{json .MemUsage}},'
         '"memory_percent":{{json .MemPerc}},"network":{{json .NetIO}}}')


class MetricsError(ValueError):
    """固定脱敏错误码。"""


def _number(value, minimum, maximum):
    # 先比较边界，避免超大JSON整数在isfinite转换为float时溢出。
    return type(value) in (int, float) and minimum <= value <= maximum and math.isfinite(value)


def _pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise MetricsError("JSON_DUPLICATE_KEY")
        result[key] = value
    return result


def _json(raw):
    try:
        return json.loads(raw, object_pairs_hook=_pairs,
                          parse_constant=lambda _: (_ for _ in ()).throw(MetricsError("JSON_NONFINITE")))
    except (ValueError, UnicodeError, RecursionError):
        raise MetricsError("JSON_INVALID") from None


def validate_config(config):
    if not isinstance(config, dict) or set(config) != {"project", "docker_timeout_seconds", "maximum_report_age_seconds", "services", "disk_roots", "backup_receipts"} or config["project"] != PROJECT:
        raise MetricsError("CONFIG_INVALID")
    if type(config["docker_timeout_seconds"]) is not int or not 1 <= config["docker_timeout_seconds"] <= 30:
        raise MetricsError("CONFIG_TIMEOUT_INVALID")
    if type(config["maximum_report_age_seconds"]) is not int or not 10 <= config["maximum_report_age_seconds"] <= 3600:
        raise MetricsError("CONFIG_REPORT_AGE_INVALID")
    for field in ("services", "disk_roots", "backup_receipts"):
        values = config[field]
        if not isinstance(values, list) or len(values) > 8 or (field == "services" and not values):
            raise MetricsError("CONFIG_LIST_INVALID")
        seen = set()
        for item in values:
            if not isinstance(item, dict) or not isinstance(item.get("id"), str) or not ID.fullmatch(item["id"]) or item["id"] in seen:
                raise MetricsError("CONFIG_ID_INVALID")
            seen.add(item["id"])
            if field == "services":
                if set(item) != {"id", "maximum_cpu_percent", "maximum_memory_percent"} or not _number(item["maximum_cpu_percent"], 1, 100000) or not _number(item["maximum_memory_percent"], 1, 100):
                    raise MetricsError("CONFIG_SERVICE_INVALID")
            elif field == "disk_roots":
                if set(item) != {"id", "path", "minimum_free_bytes", "maximum_used_percent"} or type(item["minimum_free_bytes"]) is not int or not 1 <= item["minimum_free_bytes"] <= 2**63 - 1 or not _number(item["maximum_used_percent"], 1, 100):
                    raise MetricsError("CONFIG_DISK_INVALID")
                _configured_path(item["path"])
            else:
                if set(item) != {"id", "kind", "directory", "maximum_age_seconds"} or not isinstance(item["kind"], str) or item["kind"] not in {"database_manifest", "file_snapshot"} or type(item["maximum_age_seconds"]) is not int or not 1 <= item["maximum_age_seconds"] <= 366 * 86400:
                    raise MetricsError("CONFIG_RECEIPT_INVALID")
                _configured_path(item["directory"])
    return config


def _configured_path(value):
    if not isinstance(value, str) or not value or len(value) > 4096 or not Path(value).is_absolute() or ".." in Path(value).parts or value.startswith(("\\\\", "//")) or "\x00" in value or any(":" in part for part in Path(value).parts[1:]):
        raise MetricsError("CONFIG_PATH_INVALID")


def _docker_host():
    return "npipe:////./pipe/docker_engine" if os.name == "nt" else "unix:///var/run/docker.sock"


class DockerReader:
    """显式本机端点、空CLI配置、无shell；不继承Docker远端/认证设置。"""
    def __init__(self, config_directory, timeout):
        self.config_directory = str(config_directory)
        self.timeout = timeout

    def __call__(self, args):
        # PATH只用于已安装docker可执行程序，绝不执行shell或配置中的命令。
        environment = {key: os.environ[key] for key in ("PATH", "SystemRoot", "WINDIR", "TEMP", "TMP") if key in os.environ}
        try:
            result = subprocess.run(["docker", "--host", _docker_host(), "--config", self.config_directory, *args],
                                    env=environment, shell=False, stdout=subprocess.PIPE,
                                    stderr=subprocess.PIPE, timeout=self.timeout)
        except subprocess.TimeoutExpired:
            raise MetricsError("DOCKER_TIMEOUT") from None
        except OSError:
            raise MetricsError("DOCKER_UNAVAILABLE") from None
        if result.returncode:
            raise MetricsError("DOCKER_COMMAND_FAILED")
        if len(result.stdout) > 131072:
            raise MetricsError("DOCKER_RESPONSE_TOO_LARGE")
        try:
            return result.stdout.decode("utf-8")
        except UnicodeError:
            raise MetricsError("DOCKER_RESPONSE_INVALID") from None


def _percent(value):
    if not isinstance(value, str) or not re.fullmatch(r"\d+(?:\.\d+)?%", value):
        raise MetricsError("DOCKER_STATS_INVALID")
    number = float(value[:-1])
    if not _number(number, 0, 100000):
        raise MetricsError("DOCKER_STATS_INVALID")
    return number


def _bytes(value):
    match = re.fullmatch(r"(\d+(?:\.\d+)?)\s*(B|kB|KB|MB|GB|TB|KiB|MiB|GiB|TiB)", value.strip()) if isinstance(value, str) else None
    if not match:
        raise MetricsError("DOCKER_STATS_INVALID")
    powers = {"B": 1, "kB": 1000, "KB": 1000, "MB": 1000**2, "GB": 1000**3, "TB": 1000**4,
              "KiB": 1024, "MiB": 1024**2, "GiB": 1024**3, "TiB": 1024**4}
    number = float(match[1]) * powers[match[2]]
    if not _number(number, 0, 2**63 - 1):
        raise MetricsError("DOCKER_STATS_INVALID")
    return round(number)


def _byte_pair(value):
    parts = value.split("/") if isinstance(value, str) else []
    if len(parts) != 2:
        raise MetricsError("DOCKER_STATS_INVALID")
    return tuple(_bytes(part) for part in parts)


def containers(config, reader):
    expected = {item["id"]: item for item in config["services"]}
    output = {key: {"id": key, "status": "UNKNOWN", "reason": "DOCKER_NOT_SAMPLED"} for key in expected}
    try:
        ids = reader(["ps", "--all", "--filter", f"label=com.docker.compose.project={PROJECT}", "--format", "{{.ID}}"] ).splitlines()
        if len(ids) > 16 or len(ids) != len(set(ids)) or any(not re.fullmatch(r"[0-9a-f]{12,64}", item) for item in ids):
            raise MetricsError("DOCKER_INVENTORY_INVALID")
        seen, inspected = set(), []
        # 全部候选归属通过后才读取任何stats，意外服务或副本不悄悄纳入范围。
        for identifier in ids:
            record = _json(reader(["inspect", "--type", "container", "--format", INSPECT, identifier]))
            if not isinstance(record, dict) or set(record) != {"id", "project", "service", "state", "health", "restarts"} or record["project"] != PROJECT or not isinstance(record["service"], str) or record["service"] not in expected or record["service"] in seen:
                raise MetricsError("DOCKER_SCOPE_MISMATCH")
            if not isinstance(record["id"], str) or not SHA.fullmatch(record["id"]) or not record["id"].startswith(identifier) or not isinstance(record["state"], str) or record["state"] not in {"created", "running", "paused", "restarting", "removing", "exited", "dead"} or (record["health"] is not None and (not isinstance(record["health"], str) or record["health"] not in {"starting", "healthy", "unhealthy"})) or type(record["restarts"]) is not int or not 0 <= record["restarts"] <= 2**63 - 1:
                raise MetricsError("DOCKER_INSPECT_INVALID")
            seen.add(record["service"])
            inspected.append(record)
        for key in expected.keys() - seen:
            output[key] = {"id": key, "status": "CRITICAL", "reason": "CONTAINER_MISSING"}
        for record in inspected:
            key = record["service"]
            value = {"id": key, "container_id": record["id"], "state": record["state"],
                     "health": record["health"] or "NOT_CONFIGURED", "restart_count": record["restarts"],
                     "status": "CRITICAL", "reason": "CONTAINER_NOT_RUNNING"}
            output[key] = value
            if record["state"] != "running":
                continue
            try:
                data = _json(reader(["stats", "--no-stream", "--no-trunc", "--format", STATS, record["id"]]))
                if not isinstance(data, dict) or set(data) != {"id", "cpu", "memory", "memory_percent", "network"} or data["id"] != record["id"]:
                    raise MetricsError("DOCKER_STATS_ID_MISMATCH")
                cpu, memory_percent = _percent(data["cpu"]), _percent(data["memory_percent"])
                memory, limit = _byte_pair(data["memory"])
                received, sent = _byte_pair(data["network"])
                if not limit or memory > limit or memory_percent > 100:
                    raise MetricsError("DOCKER_STATS_INVALID")
                value.update(cpu_percent=cpu, memory_used_bytes_approx=memory, memory_limit_bytes_approx=limit,
                             memory_percent=memory_percent, network_received_bytes_approx=received,
                             network_sent_bytes_approx=sent)
                failed = cpu > expected[key]["maximum_cpu_percent"] or memory_percent > expected[key]["maximum_memory_percent"] or record["health"] == "unhealthy"
                value.update(status="CRITICAL" if failed else "UNKNOWN" if record["health"] == "starting" else "OK",
                             reason="CONTAINER_THRESHOLD_OR_HEALTH" if failed else "HEALTH_STARTING" if record["health"] == "starting" else "OBSERVED_RUNNING")
            except MetricsError as error:
                value.update(status="UNKNOWN", reason=str(error))
    except MetricsError as error:
        output = {key: {"id": key, "status": "UNKNOWN", "reason": str(error)} for key in expected}
    return list(output.values())


def disk(item, usage=shutil.disk_usage):
    result = {"id": item["id"], "status": "UNKNOWN", "reason": "DISK_UNAVAILABLE", "scope": "host_filesystem_capacity"}
    try:
        path = checked_path(Path(item["path"]), directory=True)
        measured = usage(path)
        total, used, free = measured.total, measured.used, measured.free
        if any(type(v) is not int for v in (total, used, free)) or total <= 0 or min(used, free) < 0 or used > total or free > total:
            raise MetricsError("DISK_RESPONSE_INVALID")
        percent = used / total * 100
        failed = free < item["minimum_free_bytes"] or percent > item["maximum_used_percent"]
        result.update(total_bytes=total, used_bytes=used, free_bytes=free, used_percent=round(percent, 4),
                      status="CRITICAL" if failed else "OK", reason="DISK_THRESHOLD" if failed else "OK")
    except (BackupPathError, OSError, MetricsError):
        pass
    return result


def receipt(item, now):
    result = {"id": item["id"], "kind": item["kind"], "verification": "metadata_only",
              "status": "UNKNOWN", "reason": "RECEIPT_UNAVAILABLE"}
    try:
        root = checked_path(Path(item["directory"]), directory=True)
        raw = read_checked(root / "manifest.json", maximum=MAX_JSON)
        manifest = _json(raw)
        if not isinstance(manifest, dict):
            raise MetricsError("RECEIPT_INVALID")
        if item["kind"] == "database_manifest":
            if manifest.get("database") != "nux_buildcare" or manifest.get("containsSecrets") is not True or not isinstance(manifest.get("createdAt"), str) or not re.fullmatch(r"\d{8}T\d{6}Z", manifest["createdAt"]) or root.name != manifest["createdAt"] or type(manifest.get("bytes")) is not int or manifest["bytes"] <= 0 or not isinstance(manifest.get("sha256"), str) or not SHA.fullmatch(manifest["sha256"]):
                raise MetricsError("RECEIPT_INVALID")
            created = datetime.strptime(manifest["createdAt"], "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc)
        else:
            complete = _json(read_checked(root / "COMPLETE.json", maximum=65536))
            if manifest.get("format") != "buildcare-file-snapshot-v1" or manifest.get("project") != "nux-buildcare" or not isinstance(manifest.get("root_kind"), str) or manifest["root_kind"] not in {"staging-export", "nas-archive"} or not isinstance(manifest.get("created_at"), str) or complete != {"format": "buildcare-file-snapshot-v1", "manifest_sha256": hashlib.sha256(raw).hexdigest()}:
                raise MetricsError("RECEIPT_INVALID")
            created = datetime.fromisoformat(manifest["created_at"])
            if created.tzinfo is None:
                raise MetricsError("RECEIPT_TIME_INVALID")
        age = now - created.timestamp()
        if not math.isfinite(age) or age < -60:
            raise MetricsError("RECEIPT_TIME_INVALID")
        age = max(0, age)
        failed = age > item["maximum_age_seconds"]
        result.update(age_seconds=round(age, 3), created_at=created.astimezone(timezone.utc).isoformat(),
                      status="CRITICAL" if failed else "OK", reason="RECEIPT_STALE" if failed else "METADATA_FRESH")
    except (BackupPathError, OSError, ValueError, OverflowError):
        pass
    return result


def collect(config, reader, *, now=None, usage=shutil.disk_usage):
    config = validate_config(config)
    now = time.time() if now is None else now
    if not _number(now, 0, 253402300799):
        raise MetricsError("CLOCK_INVALID")
    result = {"format": FORMAT, "project": PROJECT, "collected_at": datetime.fromtimestamp(now, timezone.utc).isoformat(),
              "collected_at_seconds": now, "expires_at_seconds": now + config["maximum_report_age_seconds"],
              "containers": containers(config, reader), "disk_roots": [disk(item, usage) for item in config["disk_roots"]],
              "backup_receipts": [receipt(item, now) for item in config["backup_receipts"]],
              "unavailable_metrics": [{"id": value, "status": "UNKNOWN", "reason": "NOT_IMPLEMENTED"} for value in UNSUPPORTED]}
    if not config["disk_roots"]:
        result["unavailable_metrics"].append({"id": "disk_capacity", "status": "UNKNOWN", "reason": "NOT_CONFIGURED"})
    if not config["backup_receipts"]:
        result["unavailable_metrics"].append({"id": "backup_receipt_age", "status": "UNKNOWN", "reason": "NOT_CONFIGURED"})
    records = result["containers"] + result["disk_roots"] + result["backup_receipts"] + result["unavailable_metrics"]
    result["overall_status"] = "CRITICAL" if any(item["status"] == "CRITICAL" for item in records) else "UNKNOWN" if any(item["status"] == "UNKNOWN" for item in records) else "OK"
    result["exit_code"] = 1 if result["overall_status"] == "CRITICAL" else 3 if result["overall_status"] == "UNKNOWN" else 0
    return result


def prometheus(report):
    lines = ["# 本项目本机观测；UNKNOWN数值省略，容器累计网络/内存字节来自Docker舍入显示。",
             f'buildcare_sample_collected_at_seconds {report["collected_at_seconds"]}',
             f'buildcare_sample_expires_at_seconds {report["expires_at_seconds"]}']
    for state in ("OK", "CRITICAL", "UNKNOWN"):
        lines.append(f'buildcare_overall_status{{state="{state}"}} {int(report["overall_status"] == state)}')
    groups = (("container", report["containers"], ("cpu_percent", "memory_used_bytes_approx", "memory_limit_bytes_approx", "memory_percent", "network_received_bytes_approx", "network_sent_bytes_approx", "restart_count")),
              ("disk", report["disk_roots"], ("total_bytes", "used_bytes", "free_bytes", "used_percent")),
              ("receipt", report["backup_receipts"], ("age_seconds",)),
              ("unavailable", report["unavailable_metrics"], ()))
    for kind, records, names in groups:
        for record in records:
            label = f'kind="{kind}",id="{record["id"]}"'
            for state in ("OK", "CRITICAL", "UNKNOWN"):
                lines.append(f'buildcare_check_status{{{label},state="{state}"}} {int(record["status"] == state)}')
            for name in names:
                if name in record:
                    lines.append(f'buildcare_{kind}_{name}{{id="{record["id"]}"}} {record[name]}')
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--format", choices=("json", "prometheus"), default="json")
    args = parser.parse_args()
    try:
        config = validate_config(_json(read_checked(Path(args.config), maximum=65536)))
        with tempfile.TemporaryDirectory(prefix="buildcare-metrics-cli-") as directory:
            report = collect(config, DockerReader(directory, config["docker_timeout_seconds"]))
        print(prometheus(report) if args.format == "prometheus" else json.dumps(report, ensure_ascii=False, allow_nan=False), end="" if args.format == "prometheus" else "\n")
        return report["exit_code"]
    except (MetricsError, BackupPathError, OSError, ValueError):
        print(json.dumps({"project": PROJECT, "overall_status": "UNKNOWN", "error": "METRICS_CONFIGURATION_OR_IO_FAILED", "exit_code": 2}))
        return 2


if __name__ == "__main__":
    sys.exit(main())
