"""独立、单次运行的项目健康监控；不发现目标，不读取业务凭证，不注册计划任务。"""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import http.client
import ipaddress
import json
import math
import os
from pathlib import Path
import queue
import re
import ssl
import stat
import sys
import tempfile
import threading
import time
import urllib.parse
import uuid

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import BackupPathError, checked_path, read_checked


PROJECT = "nux-buildcare"
HEALTH_PATHS = {"/health", "/healthz", "/livez", "/readyz", "/api/v1/health",
                "/actuator/health/liveness", "/actuator/health/readiness"}
DELIVERY_STATES = {"SENT", "FAILED", "UNKNOWN", "NOT_CONFIGURED", "DISABLED", "NOT_REQUIRED"}
METRIC_FORMATS = {"buildcare-project-metrics-v1": "nux-buildcare-p0",
                  "buildcare-host-metrics-v1": PROJECT,
                  "buildcare-database-metrics-v1": PROJECT}


class MonitorError(Exception):
    """只携带固定错误码，禁止包含路径、URL或原始网络异常。"""


def _url(value, allowed_hosts, *, webhook=False):
    if not isinstance(value, str) or not value or len(value) > 4096 or any(ord(c) < 33 or ord(c) > 126 for c in value) or "\\" in value:
        raise MonitorError("CONFIG_URL_INVALID")
    try:
        parsed = urllib.parse.urlsplit(value)
        port = parsed.port
        host = parsed.hostname
    except ValueError:
        raise MonitorError("CONFIG_URL_INVALID") from None
    if parsed.scheme not in {"http", "https"} or not host or host not in allowed_hosts or parsed.username is not None or parsed.password is not None or parsed.fragment or (port is not None and not 1 <= port <= 65535):
        raise MonitorError("CONFIG_URL_INVALID")
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        address = None
        if not re.fullmatch(r"[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?", host) or ".." in host or host.endswith("."):
            raise MonitorError("CONFIG_URL_INVALID") from None
    if address and (address.is_link_local or address.is_multicast or address.is_unspecified or (address.is_reserved and not address.is_loopback)):
        raise MonitorError("CONFIG_URL_INVALID")
    # 明文只允许显式列出的回环/私网/CGNAT字面IP，不通过DNS将明文请求带到公网。
    if parsed.scheme == "http" and (webhook or address is None or not (address.is_loopback or address.is_private or address in ipaddress.ip_network("100.64.0.0/10"))):
        raise MonitorError("CONFIG_HTTPS_REQUIRED")
    if not webhook and (parsed.query or parsed.path not in HEALTH_PATHS):
        raise MonitorError("CONFIG_HEALTH_PATH_INVALID")
    return parsed


def validate_config(config):
    if not isinstance(config, dict) or set(config) != {"project", "allowed_hosts", "targets", "failure_threshold", "timeout_seconds"} or config["project"] != PROJECT:
        raise MonitorError("CONFIG_INVALID")
    hosts = config["allowed_hosts"]
    if not isinstance(hosts, list) or len(hosts) > 8 or any(not isinstance(h, str) or not h for h in hosts) or len(set(hosts)) != len(hosts):
        raise MonitorError("CONFIG_HOSTS_INVALID")
    if type(config["failure_threshold"]) is not int or not 1 <= config["failure_threshold"] <= 60 or type(config["timeout_seconds"]) is not int or not 1 <= config["timeout_seconds"] <= 30:
        raise MonitorError("CONFIG_BOUNDS_INVALID")
    targets = config["targets"]
    if not isinstance(targets, list) or not 1 <= len(targets) <= 8:
        raise MonitorError("CONFIG_TARGETS_INVALID")
    seen = set()
    for target in targets:
        if not isinstance(target, dict) or not isinstance(target.get("id"), str) or not re.fullmatch("[a-z][a-z0-9_-]{0,47}", target["id"]) or target["id"] in seen:
            raise MonitorError("CONFIG_TARGET_INVALID")
        seen.add(target["id"])
        if target.get("kind") == "metrics":
            if set(target) != {"id", "kind", "path", "format", "maximum_age_seconds"} or not isinstance(target["format"], str) or target["format"] not in METRIC_FORMATS or type(target["maximum_age_seconds"]) is not int or not 10 <= target["maximum_age_seconds"] <= 3600:
                raise MonitorError("CONFIG_METRICS_INVALID")
            value = target["path"]
            if not isinstance(value, str) or not value or len(value) > 4096 or not Path(value).is_absolute() or ".." in Path(value).parts or value.startswith(("\\\\", "//")) or Path(value).suffix != ".json" or "\x00" in value or any(":" in part for part in Path(value).parts[1:]):
                raise MonitorError("CONFIG_METRICS_PATH_INVALID")
            continue
        if set(target) != {"id", "kind", "url", "expect"}:
            raise MonitorError("CONFIG_TARGET_INVALID")
        if target["kind"] not in {"liveness", "readiness"} or target["expect"] not in {"http_200", "json_up"}:
            raise MonitorError("CONFIG_TARGET_INVALID")
        _url(target["url"], hosts)
        # 现有API端点含数据库就绪检查，不能将它标为纯存活。
        if urllib.parse.urlsplit(target["url"]).path == "/api/v1/health" and (target["kind"] != "readiness" or target["expect"] != "json_up"):
            raise MonitorError("CONFIG_READINESS_REQUIRED")
    return config


def _http_request(method, url, timeout, body=None):
    """直连、正常TLS验证、无代理/重定向；守护线程为DNS/慢响应提供总时限。"""
    result = queue.Queue(maxsize=1)

    def request():
        connection = None
        try:
            parsed = urllib.parse.urlsplit(url)
            if parsed.scheme == "https":
                connection = http.client.HTTPSConnection(parsed.hostname, parsed.port or 443, timeout=timeout, context=ssl.create_default_context())
            else:
                connection = http.client.HTTPConnection(parsed.hostname, parsed.port or 80, timeout=timeout)
            path = parsed.path or "/"
            if parsed.query:
                path += "?" + parsed.query
            headers = {"Accept": "application/json", "User-Agent": "nux-buildcare-health-monitor/1", "Connection": "close"}
            if body is not None:
                headers["Content-Type"] = "application/json"
            connection.request(method, path, body=body, headers=headers)
            response = connection.getresponse()
            payload = response.read(8193)
            result.put({"status": response.status, "body": payload if len(payload) <= 8192 else b"", "error": "RESPONSE_TOO_LARGE" if len(payload) > 8192 else None})
        except ssl.SSLError:
            result.put({"status": None, "body": b"", "error": "TLS_FAILED"})
        except (TimeoutError, queue.Empty):
            result.put({"status": None, "body": b"", "error": "TIMEOUT"})
        except Exception:
            result.put({"status": None, "body": b"", "error": "TRANSPORT_FAILED"})
        finally:
            if connection is not None:
                connection.close()

    threading.Thread(target=request, daemon=True).start()
    try:
        return result.get(timeout=timeout)
    except queue.Empty:
        return {"status": None, "body": b"", "error": "TIMEOUT"}


def _metric_json(raw):
    def number(value):
        result = float(value)
        if not math.isfinite(result):
            raise ValueError()
        return result

    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError()
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=pairs, parse_float=number,
                      parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))


def _metric_number(value):
    return type(value) in (int, float) and 0 <= value <= 253402300799 and math.isfinite(value)


def probe_metrics(target, *, now=None):
    """仅消费本地明确报告，不运行采集命令，不访问网络或输出原始内容。"""
    started = time.monotonic()
    reason = "METRIC_REPORT_INVALID"
    try:
        report = _metric_json(read_checked(checked_path(Path(target["path"])), maximum=1024 * 1024))
        if not isinstance(report, dict) or report.get("format") != target["format"] or report.get("project") != METRIC_FORMATS[target["format"]]:
            raise ValueError()
        collected, expires = report.get("collected_at_seconds"), report.get("expires_at_seconds")
        current = time.time() if now is None else now
        if not all(_metric_number(value) for value in (collected, expires, current)) or not collected < expires or expires - collected > target["maximum_age_seconds"]:
            raise ValueError()
        if collected > current + 60 or current >= expires or current - collected > target["maximum_age_seconds"]:
            reason = "METRIC_REPORT_STALE"
        else:
            if target["format"] == "buildcare-project-metrics-v1":
                groups = [report[name] for name in ("containers", "disk_roots", "backup_receipts", "unavailable_metrics")]
                if any(not isinstance(group, list) for group in groups) or not groups[0]:
                    raise ValueError()
                checks = [item for group in groups for item in group]
            elif target["format"] == "buildcare-host-metrics-v1":
                checks = [report["cpu"], report["memory"]]
            else:
                checks = report["checks"]
                if not isinstance(checks, list) or not checks:
                    raise ValueError()
            if any(not isinstance(item, dict) or item.get("status") not in {"OK", "CRITICAL", "UNKNOWN"} for item in checks):
                raise ValueError()
            aggregate = "CRITICAL" if any(item["status"] == "CRITICAL" for item in checks) else "UNKNOWN" if any(item["status"] == "UNKNOWN" for item in checks) else "OK"
            codes = {"OK": {0}, "CRITICAL": {1}, "UNKNOWN": {2, 3}}
            if report.get("overall_status") != aggregate or type(report.get("exit_code")) is not int or report["exit_code"] not in codes[aggregate]:
                raise ValueError()
            reason = {"OK": "OK", "CRITICAL": "METRIC_CRITICAL", "UNKNOWN": "METRIC_UNKNOWN"}[aggregate]
    except (BackupPathError, OSError, ValueError, TypeError, KeyError, RecursionError, OverflowError):
        reason = "METRIC_REPORT_INVALID"
    return {"healthy": reason == "OK", "reason": reason, "status_code": None,
            "elapsed_ms": round((time.monotonic() - started) * 1000)}


def probe(target, timeout, transport=_http_request):
    if target["kind"] == "metrics":
        return probe_metrics(target)
    started = time.monotonic()
    result = transport("GET", target["url"], timeout)
    reason = result["error"]
    if reason is None:
        if result["status"] != 200:
            reason = "HTTP_STATUS"  # 3xx与200维护页不能当正常就绪。
        elif target["expect"] == "json_up":
            try:
                payload = json.loads(result["body"])
                if not isinstance(payload, dict) or payload.get("status") != "UP":
                    reason = "HEALTH_BODY_INVALID"
            except (ValueError, UnicodeError):
                reason = "HEALTH_BODY_INVALID"
    return {"healthy": reason is None, "reason": reason or "OK", "status_code": result["status"], "elapsed_ms": round((time.monotonic() - started) * 1000)}


def deliver(event, timeout, env=None, transport=_http_request):
    """通用确认式HTTPS webhook；接收方必须按eventId幂等且确认已接受消息。"""
    env = os.environ if env is None else env
    url, host = env.get("BUILDCARE_MONITOR_WEBHOOK_URL"), env.get("BUILDCARE_MONITOR_WEBHOOK_HOST")
    if not url or not host:
        return "NOT_CONFIGURED"
    if env.get("BUILDCARE_MONITOR_SEND_ENABLED") != "true":
        return "DISABLED"
    try:
        _url(url, [host], webhook=True)
    except MonitorError:
        return "FAILED"
    result = transport("POST", url, timeout, json.dumps(event, separators=(",", ":")).encode("utf-8"))
    if result["error"] is not None:
        # 请求可能已经送达，保持同一事件ID，不能宣称未发送或投递成功。
        return "UNKNOWN"
    if result["status"] != 200:
        return "FAILED"
    try:
        ack = json.loads(result["body"])
        return "SENT" if isinstance(ack, dict) and ack.get("accepted") is True and ack.get("eventId") == event["eventId"] else "FAILED"
    except (ValueError, UnicodeError):
        return "FAILED"


def _safe_path(path):
    path = Path(path).absolute()
    for part in [path, *path.parents]:
        if part.is_symlink():
            raise MonitorError("STATE_LINK_FORBIDDEN")
        if part.exists():
            info = part.lstat()
            if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x400):
                raise MonitorError("STATE_LINK_FORBIDDEN")
    return path


def _write_state(path, state):
    _safe_path(path)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, prefix=".monitor-", suffix=".tmp", delete=False) as out:
            temporary = Path(out.name)
            json.dump(state, out, ensure_ascii=False, allow_nan=False)
            out.flush()
            os.fsync(out.fileno())
        os.replace(temporary, path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


@contextlib.contextmanager
def _locked(path):
    lock_path = _safe_path(str(path) + ".lock")
    with lock_path.open("a+b") as handle:
        try:
            if os.name == "nt":
                import msvcrt
                if handle.tell() == 0:
                    handle.write(b"0"); handle.flush()
                handle.seek(0)
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise MonitorError("MONITOR_ALREADY_RUNNING") from None
        try:
            yield
        finally:
            if os.name == "nt":
                handle.seek(0)
                msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(handle.fileno(), fcntl.LOCK_UN)


def _load_state(path, fingerprint, target_ids):
    if not path.exists():
        return {"version": 1, "config_fingerprint": fingerprint, "targets": {}}
    try:
        if path.stat().st_size > 131072:
            raise ValueError()
        state = json.loads(path.read_text(encoding="utf-8"))
        if set(state) != {"version", "config_fingerprint", "targets"} or state["version"] != 1 or state["config_fingerprint"] != fingerprint or not isinstance(state["targets"], dict) or set(state["targets"]) - set(target_ids):
            raise ValueError()
        for item in state["targets"].values():
            if not isinstance(item, dict) or set(item) != {"failures", "incident", "alert_delivered", "pending", "last_delivery"} or type(item["failures"]) is not int or not 0 <= item["failures"] <= 1000000 or type(item["alert_delivered"]) is not bool or item["last_delivery"] not in DELIVERY_STATES:
                raise ValueError()
            if item["incident"] is not None and (not isinstance(item["incident"], str) or not re.fullmatch("[0-9a-f]{32}", item["incident"])):
                raise ValueError()
            pending = item["pending"]
            if pending is not None and (not isinstance(pending, dict) or set(pending) != {"event", "eventId", "created_at", "attempted"} or pending["event"] not in {"ALERT", "RECOVERY"} or not isinstance(pending["eventId"], str) or pending["eventId"] != str(item["incident"]) + "-" + pending["event"].lower() or type(pending["created_at"]) is not int or type(pending["attempted"]) is not bool):
                raise ValueError()
            if (item["alert_delivered"] or pending is not None) and item["incident"] is None:
                raise ValueError()
            if pending is not None and pending["event"] == "RECOVERY" and not item["alert_delivered"]:
                raise ValueError()
        return state
    except (OSError, ValueError, TypeError, KeyError):
        raise MonitorError("STATE_INVALID_OR_CONFIG_CHANGED") from None


def run_once(config, state_path, *, transport=_http_request, sink=None):
    config = validate_config(config)
    fingerprint = hashlib.sha256(json.dumps(config, sort_keys=True, separators=(",", ":")).encode()).hexdigest()
    path = _safe_path(state_path)
    if not path.parent.is_dir():
        raise MonitorError("STATE_DIRECTORY_MISSING")
    reports = []
    with _locked(path):
        state = _load_state(path, fingerprint, [t["id"] for t in config["targets"]])
        for target in config["targets"]:
            item = state["targets"].setdefault(target["id"], {"failures": 0, "incident": None, "alert_delivered": False, "pending": None, "last_delivery": "NOT_REQUIRED"})
            measured = probe(target, config["timeout_seconds"], transport)
            if measured["healthy"]:
                item["failures"] = 0
                if item["pending"] is not None and item["pending"]["event"] == "ALERT" and item["pending"]["attempted"]:
                    pass  # 投递结果不明的历史告警先用相同ID确认，再投递恢复。
                elif not item["alert_delivered"]:
                    item.update(incident=None, pending=None)
                elif item["pending"] is None or item["pending"]["event"] != "RECOVERY":
                    item["pending"] = {"event": "RECOVERY", "eventId": item["incident"] + "-recovery", "created_at": int(time.time()), "attempted": False}
            else:
                item["failures"] = min(1000000, item["failures"] + 1)
                if item["pending"] is not None and item["pending"]["event"] == "RECOVERY" and item["pending"]["attempted"]:
                    pass  # 不能撤销可能已到达的恢复；确认后下一轮创建新故障事件。
                elif item["alert_delivered"]:
                    item["pending"] = None
                elif item["failures"] >= config["failure_threshold"]:
                    if item["incident"] is None:
                        item["incident"] = uuid.uuid4().hex
                    if item["pending"] is None:
                        item["pending"] = {"event": "ALERT", "eventId": item["incident"] + "-alert", "created_at": int(time.time()), "attempted": False}
            pending = item["pending"]
            item["last_delivery"] = "NOT_REQUIRED"
            _write_state(path, state)  # 先持久化稳定事件ID，再访问外部接收端。
            delivery = "NOT_REQUIRED"
            if pending is not None:
                previously_attempted = pending["attempted"]
                pending["attempted"] = True
                _write_state(path, state)  # 崩溃时保守认为可能投递过，不能丢失恢复通知。
                event = {"project": PROJECT, "target": target["id"], "kind": target["kind"], **{k: v for k, v in pending.items() if k != "attempted"}}
                delivery = sink(event) if sink is not None else deliver(event, config["timeout_seconds"])
                if delivery not in DELIVERY_STATES - {"NOT_REQUIRED"}:
                    raise MonitorError("DELIVERY_RESULT_INVALID")
                item["last_delivery"] = delivery
                if delivery in {"NOT_CONFIGURED", "DISABLED"}:
                    pending["attempted"] = previously_attempted
                if delivery == "SENT":
                    item["pending"] = None
                    if pending["event"] == "ALERT":
                        item["alert_delivered"] = True
                    else:
                        item.update(incident=None, alert_delivered=False)
                _write_state(path, state)
            reports.append({"target": target["id"], "kind": target["kind"], "health": "HEALTHY" if measured["healthy"] else "UNHEALTHY" if item["failures"] >= config["failure_threshold"] else "FAILING", **measured,
                            "consecutive_failures": item["failures"], "notification": {"event": pending["event"] if pending else None, "delivery": delivery}})
    return {"project": PROJECT, "targets": reports, "all_healthy": all(r["healthy"] for r in reports)}


def main(argv=None):
    parser = argparse.ArgumentParser(description="本项目独立健康检查；默认不发送告警，配置须显式启用投递。")
    parser.add_argument("--config", required=True)
    parser.add_argument("--state", required=True)
    args = parser.parse_args(argv)
    try:
        config_path = Path(args.config)
        if config_path.stat().st_size > 32768:
            raise MonitorError("CONFIG_TOO_LARGE")
        report = run_once(json.loads(config_path.read_text(encoding="utf-8-sig")), args.state)
        print(json.dumps(report, ensure_ascii=False, allow_nan=False))
        deliveries = [r["notification"]["delivery"] for r in report["targets"]]
        if any(d in {"FAILED", "UNKNOWN", "NOT_CONFIGURED", "DISABLED"} for d in deliveries):
            return 3
        return 0 if report["all_healthy"] else 1
    except MonitorError as error:
        print(json.dumps({"project": PROJECT, "error": str(error)}, ensure_ascii=False))
        return 2
    except Exception:
        print(json.dumps({"project": PROJECT, "error": "MONITOR_UNAVAILABLE"}))
        return 2


if __name__ == "__main__":
    sys.exit(main())
