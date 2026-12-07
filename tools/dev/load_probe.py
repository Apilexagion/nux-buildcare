"""显式stdin会话计划的只读回环GET探测；不读取env/部署配置，不记录Cookie/路径/响应体。"""
from __future__ import annotations
import concurrent.futures
import hashlib
import http.client
import ipaddress
import json
import math
import re
import statistics
import sys
import threading
import time
import urllib.parse


def percentile(values, quantile):
    ordered = sorted(values)
    if not ordered or not 0 < quantile <= 1:
        raise ValueError("PROBE_SAMPLES_INVALID")
    return ordered[max(0, math.ceil(len(ordered) * quantile) - 1)]


def validate(plan):
    if not isinstance(plan, dict):
        raise ValueError("PROBE_PLAN_INVALID")
    origin = urllib.parse.urlsplit(plan.get("origin", ""))
    if origin.scheme != "http" or origin.username or origin.password or origin.path not in ("", "/") or origin.query or origin.fragment:
        raise ValueError("PROBE_LOOPBACK_ONLY")
    try:
        address = ipaddress.ip_address(origin.hostname)
        if not address.is_loopback or origin.port is None:
            raise ValueError()
    except (ValueError, TypeError):
        raise ValueError("PROBE_LOOPBACK_ONLY") from None
    sessions = plan.get("sessions")
    if not isinstance(sessions, list) or not 1 <= len(sessions) <= 20:
        raise ValueError("PROBE_SESSIONS_INVALID")
    seen = set()
    for session in sessions:
        if not isinstance(session, dict):
            raise ValueError("PROBE_SESSION_INVALID")
        cookie, path = session.get("cookie", ""), session.get("path", "")
        if not isinstance(cookie, str) or not cookie or len(cookie) > 16384 or any(ord(c) < 32 or ord(c) > 126 for c in cookie) or cookie in seen:
            raise ValueError("PROBE_SESSION_INVALID")
        seen.add(cookie)
        if not isinstance(path, str) or any(ord(c) < 33 or ord(c) > 126 for c in path):
            raise ValueError("PROBE_PATH_INVALID")
        parsed = urllib.parse.urlsplit(path)
        if parsed.scheme or parsed.netloc or parsed.fragment or not re.fullmatch(r"/api/v1/(?:projects(?:/[0-9a-f-]{36})?|todos|files/[0-9a-f-]{36}/content)", parsed.path):
            raise ValueError("PROBE_PATH_INVALID")
        query = urllib.parse.parse_qs(parsed.query, strict_parsing=True)
        if any(k not in {"page", "pageSize", "status", "variant"} or len(v) != 1 for k, v in query.items()):
            raise ValueError("PROBE_PATH_INVALID")
        if "variant" in query and query["variant"] != ["original"]:
            raise ValueError("PROBE_PATH_INVALID")
        if type(session.get("expectedStatus", 200)) is not int or not 100 <= session.get("expectedStatus", 200) <= 599:
            raise ValueError("PROBE_EXPECTATION_INVALID")
        if session.get("sha256") is not None and not re.fullmatch("[0-9a-f]{64}", session["sha256"]):
            raise ValueError("PROBE_EXPECTATION_INVALID")
        if session.get("bytes") is not None and (type(session["bytes"]) is not int or not 0 <= session["bytes"] <= 52428800):
            raise ValueError("PROBE_EXPECTATION_INVALID")
    for key, fallback, low, high in (("iterations", 10, 1, 50), ("warmup", 2, 0, 5), ("timeoutSeconds", 10, 1, 30)):
        value = plan.get(key, fallback)
        if type(value) is not int or not low <= value <= high:
            raise ValueError("PROBE_PLAN_INVALID")
    budget = plan.get("p95BudgetMs")
    if budget is not None and (type(budget) not in (int, float) or isinstance(budget, bool) or not math.isfinite(budget) or not 1 <= budget <= 60000):
        raise ValueError("PROBE_PLAN_INVALID")
    return origin, sessions


def run_probe(plan):
    origin, sessions = validate(plan)
    start_gate = threading.Barrier(len(sessions))

    def worker(session):
        samples = []
        connection = http.client.HTTPConnection(origin.hostname, origin.port, timeout=plan.get("timeoutSeconds", 10))
        def request(measured):
            started = time.perf_counter_ns()
            code, total, valid = 0, 0, False
            try:
                connection.request("GET", session["path"], headers={"Cookie": session["cookie"], "Connection": "keep-alive"})
                response = connection.getresponse()
                code = response.status
                digest = hashlib.sha256()
                while True:
                    chunk = response.read(65536)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > 52428800:
                        raise ValueError("PROBE_BODY_TOO_LARGE")
                    digest.update(chunk)
                valid = code == session.get("expectedStatus", 200) and (session.get("bytes") is None or total == session["bytes"]) and (session.get("sha256") is None or digest.hexdigest() == session["sha256"])
            except Exception:
                connection.close()
            if measured:
                samples.append({"milliseconds": (time.perf_counter_ns() - started) / 1_000_000, "status": code, "bytes": total, "valid": valid})
            return valid
        try:
            warmup_ok = all(request(False) for _ in range(plan.get("warmup", 2)))
            start_gate.wait(timeout=40)
            for _ in range(plan.get("iterations", 10)):
                request(True)
            return warmup_ok, samples
        finally:
            connection.close()

    with concurrent.futures.ThreadPoolExecutor(max_workers=len(sessions)) as pool:
        results = list(pool.map(worker, sessions))
    samples = [sample for _, group in results for sample in group]
    durations = [sample["milliseconds"] for sample in samples]
    errors = sum(not sample["valid"] for sample in samples)
    p95 = percentile(durations, .95)
    return {"mode": "LOOPBACK_GET_ONLY", "sessionCount": len(sessions), "samples": len(samples), "errors": errors,
            "warmupErrors": sum(not ok for ok, _ in results), "p50Ms": percentile(durations, .5), "p95Ms": p95,
            "maxMs": max(durations), "p95BudgetMs": plan.get("p95BudgetMs"),
            "passed": errors == 0 and all(ok for ok, _ in results) and (plan.get("p95BudgetMs") is None or p95 <= plan["p95BudgetMs"]),
            "measurements": samples, "limitations": ["not production network", "not shaped 10Mbps/RTT", "does not prove external OAuth, WeDrive or NAS"]}


def main():
    try:
        raw = sys.stdin.buffer.read(262145)
        if len(raw) > 262144:
            raise ValueError("PROBE_PLAN_INVALID")
        result = run_probe(json.loads(raw))
        print(json.dumps(result, ensure_ascii=False, allow_nan=False))
        return 0 if result["passed"] else 1
    except Exception:
        print(json.dumps({"passed": False, "error": "PROBE_INVALID_OR_UNAVAILABLE"}))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
