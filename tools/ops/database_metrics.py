"""专用 MySQL 8.4.9 的单次固定聚合；不发现实例、不读取 .env、不发送消息。"""
from __future__ import annotations

import argparse
import base64
import configparser
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

sys.path.insert(0, str(Path(__file__).absolute().parents[1] / "dev"))
from backup_safety import checked_path, read_checked

PROJECT = "nux-buildcare"
FORMAT = "buildcare-database-metrics-v1"
VERSION = "8.4.9"
ACCOUNT = "buildcare_metrics"
REQUIRED = {
    "notification_outbox": {"status", "lease_until", "created_at"},
    "file_archive_jobs": {"object_id", "job_state", "lease_until", "next_attempt_at"},
    "file_archive_objects": {"id", "created_at"},
    "flyway_schema_history": {"version", "success"},
}
NOTIFICATION_STATES = ("PENDING", "SENDING", "SENT", "FAILED", "BLOCKED", "UNKNOWN", "CANCELED")
ARCHIVE_STATES = ("PENDING", "RUNNING", "RETRY_WAIT", "DONE")
THRESHOLDS = ("notification_expired_sending", "notification_missing_sending_lease", "notification_failed",
              "notification_unknown", "notification_backlog", "notification_oldest_pending_seconds",
              "archive_expired_running", "archive_missing_running_lease", "archive_retry_due",
              "archive_backlog", "archive_oldest_unfinished_seconds")

# 不接受任意 SQL。SUM/COUNT 只有在完整成功且身份/授权/版本均通过后才能解释为0。
SQL = """
SET SESSION time_zone='+00:00';
SET SESSION MAX_EXECUTION_TIME=5000;
SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SELECT 'SOURCE',@@version,@@server_uuid,CURRENT_USER(),CURRENT_ROLE(),@@global.long_query_time;
SHOW SESSION STATUS LIKE 'Ssl_cipher';
SHOW GRANTS FOR CURRENT_USER();
SELECT 'SCHEMA',COUNT(DISTINCT version),COUNT(IF(success=0,1,NULL)),
 COUNT(IF(version NOT IN ('1','2','3','4','5','6','7','8','9','10','11','12'),1,NULL))
 FROM nux_buildcare.flyway_schema_history WHERE version IS NOT NULL;
SELECT 'CLOCK',UNIX_TIMESTAMP(UTC_TIMESTAMP(6));
SELECT 'NOTIFICATION',COUNT(*),
 COUNT(IF(status='PENDING',1,NULL)),COUNT(IF(status='SENDING',1,NULL)),COUNT(IF(status='SENT',1,NULL)),
 COUNT(IF(status='FAILED',1,NULL)),COUNT(IF(status='BLOCKED',1,NULL)),COUNT(IF(status='UNKNOWN',1,NULL)),
 COUNT(IF(status='CANCELED',1,NULL)),
 COUNT(IF(status='SENDING' AND lease_until<UTC_TIMESTAMP(6),1,NULL)),
 COUNT(IF(status='SENDING' AND lease_until IS NULL,1,NULL)),
 MAX(IF(status IN ('PENDING','SENDING'),TIMESTAMPDIFF(SECOND,created_at,UTC_TIMESTAMP(6)),NULL))
 FROM nux_buildcare.notification_outbox;
SELECT 'ARCHIVE',COUNT(*),
 COUNT(IF(j.job_state='PENDING',1,NULL)),COUNT(IF(j.job_state='RUNNING',1,NULL)),
 COUNT(IF(j.job_state='RETRY_WAIT',1,NULL)),COUNT(IF(j.job_state='DONE',1,NULL)),
 COUNT(IF(j.job_state='RUNNING' AND j.lease_until<UTC_TIMESTAMP(6),1,NULL)),
 COUNT(IF(j.job_state='RUNNING' AND j.lease_until IS NULL,1,NULL)),
 COUNT(IF(j.job_state='RETRY_WAIT' AND (j.next_attempt_at IS NULL OR j.next_attempt_at<=UTC_TIMESTAMP(6)),1,NULL)),
 MAX(IF(j.job_state<>'DONE',TIMESTAMPDIFF(SECOND,o.created_at,UTC_TIMESTAMP(6)),NULL)),
 COUNT(IF(o.id IS NULL,1,NULL))
 FROM nux_buildcare.file_archive_jobs j LEFT JOIN nux_buildcare.file_archive_objects o ON o.id=j.object_id;
SHOW GLOBAL STATUS WHERE Variable_name IN ('Slow_queries','Uptime');
COMMIT;
SELECT 'END',@@server_uuid;
"""


class MetricsError(ValueError):
    """固定脱敏错误码，不包含原始错误、路径、账号、SQL或连接目标。"""


def need(condition, code):
    if not condition:
        raise MetricsError(code)


def pairs(items):
    result = {}
    for key, value in items:
        need(key not in result, "JSON_DUPLICATE_KEY")
        result[key] = value
    return result


def local_path(value):
    need(isinstance(value, str) and bool(value) and len(value) <= 4096
         and Path(value).is_absolute() and ".." not in Path(value).parts
         and not value.startswith(("\\\\", "//")) and "\x00" not in value
         and not any(":" in part for part in Path(value).parts[1:]), "PATH_REJECTED")
    try:
        return checked_path(Path(value))
    except (ValueError, OSError):
        raise MetricsError("PATH_REJECTED") from None


def protected(value):
    value = local_path(str(value))
    if os.name == "nt":
        script = """
$ErrorActionPreference='Stop'
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$acl=Get-Acl -LiteralPath $env:BUILDCARE_METRICS_PRIVATE_FILE
if(-not $acl.AreAccessRulesProtected) { exit 2 }
foreach($rule in $acl.Access) {
 if($rule.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value -notin @($sid,'S-1-5-18')) { exit 3 }
}
"""
        try:
            result = subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-EncodedCommand",
                                     base64.b64encode(script.encode("utf-16-le")).decode("ascii")],
                                    env=dict(os.environ, BUILDCARE_METRICS_PRIVATE_FILE=str(value)),
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
        except (OSError, subprocess.TimeoutExpired):
            raise MetricsError("DEFAULTS_PERMISSIONS_REJECTED") from None
        need(result.returncode == 0, "DEFAULTS_PERMISSIONS_REJECTED")
    else:
        info = value.stat()
        need(info.st_uid == os.getuid() and info.st_mode & 0o077 == 0, "DEFAULTS_PERMISSIONS_REJECTED")
    return value


def environment():
    # 仅保留启动本地客户端必须的环境；不继承MYSQL_PWD/HOST/TEST_LOGIN_FILE、HOME等。
    names = {"SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "PATH", "PATHEXT", "LANG", "LC_ALL"}
    return {key: value for key, value in os.environ.items() if key.upper() in names}


def run(command, *, content=None, timeout=15):
    try:
        result = subprocess.run(command, input=content, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                timeout=timeout, env=environment())
    except subprocess.TimeoutExpired:
        raise MetricsError("CLIENT_TIMEOUT") from None
    except OSError:
        raise MetricsError("CLIENT_EXECUTION_FAILED") from None
    need(len(result.stdout) <= 65536 and len(result.stderr) <= 65536, "CLIENT_RESPONSE_TOO_LARGE")
    if result.returncode:
        raw = result.stderr.lower()
        if b"ssl" in raw or b"tls" in raw or b"certificate" in raw:
            raise MetricsError("CLIENT_TLS_FAILED")
        if b"access denied" in raw or b"command denied" in raw:
            raise MetricsError("CLIENT_PRIVILEGE_OR_AUTH_FAILED")
        raise MetricsError("CLIENT_EXECUTION_FAILED")
    return result.stdout


class Configuration:
    def __init__(self, filename):
        try:
            data = json.loads(read_checked(local_path(str(filename)), maximum=32768), object_pairs_hook=pairs,
                              parse_constant=lambda _: (_ for _ in ()).throw(MetricsError("JSON_INVALID")))
        except (ValueError, UnicodeError, OSError, RecursionError):
            raise MetricsError("CONFIG_REJECTED") from None
        need(type(data) is dict and set(data) == {"project", "format", "host", "port", "sourceUuid", "tlsCa",
             "defaultsFile", "mysql", "timeoutSeconds", "maximumReportAgeSeconds", "thresholds"}
             and data["project"] == PROJECT and data["format"] == FORMAT, "CONFIG_REJECTED")
        need(isinstance(data["host"], str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]{0,252}", data["host"])
             and ".." not in data["host"] and not data["host"].endswith("."), "HOST_REJECTED")
        need(type(data["port"]) is int and 1 <= data["port"] <= 65535, "PORT_REJECTED")
        try:
            need(str(uuid.UUID(data["sourceUuid"])) == data["sourceUuid"], "UUID_REJECTED")
        except (ValueError, TypeError, AttributeError):
            raise MetricsError("UUID_REJECTED") from None
        for key, low, high in (("timeoutSeconds", 1, 30), ("maximumReportAgeSeconds", 10, 3600)):
            need(type(data[key]) is int and low <= data[key] <= high, "CONFIG_BOUNDS_REJECTED")
        thresholds = data["thresholds"]
        need(type(thresholds) is dict and set(thresholds) == set(THRESHOLDS)
             and all(type(value) is int and 0 <= value <= 2**53 - 1 for value in thresholds.values()), "THRESHOLDS_REJECTED")
        self.data = data
        self.defaults = protected(data["defaultsFile"])
        self.ca, self.mysql = local_path(data["tlsCa"]), local_path(data["mysql"])
        parser = configparser.ConfigParser(interpolation=None, strict=True)
        try:
            parser.read_string(read_checked(self.defaults, maximum=16384).decode("utf-8"))
            need(parser.sections() == ["client"] and not parser.defaults()
                 and set(parser["client"]) == {"user", "password"}
                 and parser["client"]["user"] == ACCOUNT and bool(parser["client"]["password"]), "DEFAULTS_REJECTED")
        except (ValueError, UnicodeError, configparser.Error):
            raise MetricsError("DEFAULTS_REJECTED") from None

    def collect(self):
        version = run([str(self.mysql), "--no-defaults", "--no-login-paths", "--version"], timeout=self.data["timeoutSeconds"])
        need(re.search(rb"\b8\.4\.9\b", version) is not None, "CLIENT_VERSION_REJECTED")
        protected(self.defaults)
        local_path(str(self.ca))
        command = [str(self.mysql), "--defaults-file=" + str(self.defaults), "--no-login-paths", "--protocol=TCP",
                   "--host=" + self.data["host"], "--port=" + str(self.data["port"]),
                   "--ssl-mode=VERIFY_IDENTITY", "--ssl-ca=" + str(self.ca), "--connect-timeout=5",
                   "--local-infile=0", "--batch", "--raw", "--skip-column-names", "--skip-auto-rehash"]
        return parse_response(run(command, content=SQL.encode("ascii"), timeout=self.data["timeoutSeconds"]), self.data)


def grants(lines, grantee):
    prefix = "GRANT SELECT ("
    found = {}
    usage = False
    for line in lines:
        # MySQL 8.4 SHOW GRANTS不展示账号REQUIRE SSL属性；仅强制本连接TLS身份验证。
        # 不为读取账号认证定义而要求mysql系统表或输出SHOW CREATE USER中的认证摘要。
        if line in {"GRANT USAGE ON *.* TO " + grantee, "GRANT USAGE ON *.* TO " + grantee + " REQUIRE SSL"}:
            need(not usage, "GRANTS_REJECTED")
            usage = True
            continue
        need(line.startswith(prefix), "GRANTS_REJECTED")
        match = re.fullmatch(r"GRANT SELECT \(([^)]+)\) ON `nux_buildcare`\.`([a-z_]+)` TO " + re.escape(grantee), line)
        need(match is not None, "GRANTS_REJECTED")
        table = match[2]
        columns = match[1].split(", ")
        need(table in REQUIRED and table not in found and all(re.fullmatch(r"`[a-z_]+`", column) for column in columns), "GRANTS_REJECTED")
        names = [column[1:-1] for column in columns]
        need(len(names) == len(set(names)) and set(names) == REQUIRED[table], "GRANTS_REJECTED")
        found[table] = set(names)
    need(usage and found == REQUIRED, "GRANTS_REJECTED")


def integer(value):
    need(isinstance(value, str) and re.fullmatch(r"[0-9]{1,20}", value), "SOURCE_RESPONSE_REJECTED")
    number = int(value)
    need(number <= 2**63 - 1, "SOURCE_RESPONSE_REJECTED")
    return number


def age(value, nonempty):
    if not nonempty:
        need(value == "NULL", "SOURCE_RESPONSE_REJECTED")
        return None
    return integer(value)


def parse_response(raw, config):
    try:
        lines = raw.decode("ascii").splitlines()
    except UnicodeError:
        raise MetricsError("SOURCE_RESPONSE_REJECTED") from None
    need(12 <= len(lines) <= 24, "SOURCE_RESPONSE_REJECTED")
    source = lines.pop(0).split("\t")
    need(len(source) == 6 and source[:3] == ["SOURCE", VERSION, config["sourceUuid"]]
         and source[4] == "NONE", "SOURCE_IDENTITY_REJECTED")
    account = re.fullmatch(ACCOUNT + r"@([a-zA-Z0-9_.:%-]+)", source[3])
    need(account is not None, "ACCOUNT_REJECTED")
    need(re.fullmatch(r"[0-9]+(?:\.[0-9]+)?", source[5]) is not None, "SOURCE_RESPONSE_REJECTED")
    long_query_time = float(source[5])
    need(math.isfinite(long_query_time), "SOURCE_RESPONSE_REJECTED")
    tls = lines.pop(0).split("\t")
    need(len(tls) == 2 and tls[0].lower() == "ssl_cipher" and bool(tls[1]), "TLS_NOT_ACTIVE")
    permissions = []
    while lines and lines[0].startswith("GRANT "):
        permissions.append(lines.pop(0))
    grants(permissions, "`" + ACCOUNT + "`@`" + account[1] + "`")
    rows = [line.split("\t") for line in lines]
    need(len(rows) == 7 and rows[0] == ["SCHEMA", "12", "0", "0"], "SCHEMA_REJECTED")
    need(len(rows[1]) == 2 and rows[1][0] == "CLOCK", "SOURCE_RESPONSE_REJECTED")
    try:
        database_time = float(rows[1][1])
    except ValueError:
        raise MetricsError("SOURCE_RESPONSE_REJECTED") from None
    need(math.isfinite(database_time) and abs(database_time - time.time()) <= 60, "SOURCE_CLOCK_REJECTED")
    n, a = rows[2], rows[3]
    need(len(n) == 12 and n[0] == "NOTIFICATION" and len(a) == 11 and a[0] == "ARCHIVE", "SOURCE_RESPONSE_REJECTED")
    nv, av = [integer(value) for value in n[1:11]], [integer(value) for value in a[1:9]]
    need(nv[0] == sum(nv[1:8]) and av[0] == sum(av[1:5]) and integer(a[10]) == 0, "SOURCE_RESPONSE_REJECTED")
    notifications = dict(zip(NOTIFICATION_STATES, nv[1:8]))
    archives = dict(zip(ARCHIVE_STATES, av[1:5]))
    notification_backlog = nv[1] + nv[2]
    archive_backlog = av[1] + av[2] + av[3]
    notification_age = age(n[11], notification_backlog)
    archive_age = age(a[9], archive_backlog)
    status = {}
    for row in rows[4:6]:
        need(len(row) == 2 and row[0] in {"Slow_queries", "Uptime"} and row[0] not in status, "SOURCE_RESPONSE_REJECTED")
        status[row[0]] = integer(row[1])
    need(set(status) == {"Slow_queries", "Uptime"} and rows[6] == ["END", config["sourceUuid"]], "SOURCE_RESPONSE_REJECTED")
    values = dict(zip(THRESHOLDS, (nv[8], nv[9], nv[4], nv[6], notification_backlog, notification_age,
                                  av[5], av[6], av[7], archive_backlog, archive_age)))
    checks = []
    for name, value in values.items():
        # 没有未完成项时年龄无定义，用EMPTY说明；不伪造年龄0。
        checks.append({"id": name, "status": "OK" if value is None or value <= config["thresholds"][name] else "CRITICAL",
                       "value": value, "maximum": config["thresholds"][name], "reason": "EMPTY" if value is None else "MEASURED"})
    return {"source_verified": True, "schema_verified": True, "tls_verified": True, "grants_verified": True,
            "notification_counts": notifications, "archive_counts": archives, "checks": checks,
            "mysql": {"slow_queries_total": status["Slow_queries"], "uptime_seconds": status["Uptime"],
                      "global_long_query_time_seconds": long_query_time,
                      "slow_query_semantics": "cumulative_since_status_reset_not_slow_log_or_rate"}}


def report(configuration, *, collector=None, clock=time.time):
    collected = clock()
    result = {"format": FORMAT, "project": PROJECT, "collected_at_seconds": collected,
              "expires_at_seconds": collected, "overall_status": "UNKNOWN", "exit_code": 2,
              "source_verified": False, "checks": []}
    try:
        config = Configuration(configuration)
        result["expires_at_seconds"] = collected + config.data["maximumReportAgeSeconds"]
    except MetricsError as error:
        result["error"] = str(error)
        return result
    try:
        result.update((collector or (lambda c: c.collect()))(config))
        if clock() > result["expires_at_seconds"]:
            raise MetricsError("SAMPLE_EXPIRED_DURING_COLLECTION")
        result["overall_status"] = "CRITICAL" if any(item["status"] == "CRITICAL" for item in result["checks"]) else "OK"
        result["exit_code"] = 1 if result["overall_status"] == "CRITICAL" else 0
    except MetricsError as error:
        # 不保留任何可能来自错误来源、过期或未完成采集的数值。
        result = {key: result[key] for key in ("format", "project", "collected_at_seconds", "expires_at_seconds")}
        result.update(overall_status="UNKNOWN", exit_code=3, source_verified=False, checks=[], error=str(error))
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True)
    args = parser.parse_args(argv)
    try:
        result = report(args.config)
    except (OSError, ValueError, RecursionError):
        stamp = time.time()
        result = {"format": FORMAT, "project": PROJECT, "collected_at_seconds": stamp, "expires_at_seconds": stamp,
                  "overall_status": "UNKNOWN", "exit_code": 2, "source_verified": False, "checks": [], "error": "LOCAL_INPUT_FAILED"}
    print(json.dumps(result, ensure_ascii=False, sort_keys=True, allow_nan=False))
    return result["exit_code"]


if __name__ == "__main__":
    sys.exit(main())
