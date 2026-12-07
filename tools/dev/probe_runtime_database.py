"""仅对本次随机创建、无公网端口的 P5 临时 MySQL 验证迁移和生产运行权限。

不读取部署 .env、不创建/停止既有业务资源；运行结束只删除本次名称和标签匹配的夹具。
最终 JAR 必须已稳定；包含 V1–V12，结果不替代业务、真实接入或生产验收。
"""
from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time
import uuid

from backup_safety import checked_path, read_checked, write_exclusive
from verify_backup import P5_TABLES, P5_TRIGGER_NAMES

ROOT = Path(__file__).absolute().parents[2]
FIXTURE = ROOT / ".runtime/p5-runtime-probes"
OUTPUT = None
MYSQL = None
NETWORK = None
MYSQL_IMAGE = "mysql:8.4.9@sha256:c36050afdca850f23cef85703f84c7531a5ae155a11b5ee1c60acb09937c4084"
IMAGE = "maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82"
JAR = ROOT / "services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
LABEL = "cn.meijia.buildcare.runtime-probe"
GUARD = "生产数据库必须先完成受控迁移、关闭运行时Flyway并使用本项目逐表最小权限账号"


def command(arguments, *, data=None, check=True, timeout=90):
    result = subprocess.run(arguments, cwd=ROOT, input=data, text=True, encoding="utf-8",
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if check and result.returncode:
        raise RuntimeError("fixture 命令失败；请检查本次脱敏日志（不打印命令或环境变量）")
    return result


def docker(*arguments, **kwargs):
    return command(["docker", *arguments], **kwargs)


def inspect(kind, name):
    return json.loads(docker(kind, "inspect", name).stdout)[0]


def sql(statement):
    return docker("exec", "-i", MYSQL, "sh", "-c",
                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --protocol=socket -uroot --batch --skip-column-names',
                  data=statement).stdout.strip()


def env_file(name, values):
    if OUTPUT is None:
        raise RuntimeError("probe输出目录尚未准备")
    path = checked_path(OUTPUT / name, missing=True)
    if any("\n" in str(value) or "\r" in str(value) for value in values.values()):
        raise RuntimeError("fixture 配置不允许换行")
    write_exclusive(path, "".join(f"{key}={value}\n" for key, value in values.items()).encode("utf-8"))
    return path


def main():
    global OUTPUT, MYSQL, NETWORK
    if len(sys.argv) != 1:
        raise RuntimeError("不接受数据库、容器或环境路径覆盖参数")
    checked_path(FIXTURE, directory=True, missing=True).mkdir(parents=True, exist_ok=True)
    root_password = "fixture-" + uuid.uuid4().hex
    identifier = "buildcare-runtime-probe-" + uuid.uuid4().hex
    MYSQL, NETWORK = identifier + "-mysql", identifier
    OUTPUT = checked_path(FIXTURE / identifier, directory=True, missing=True)
    OUTPUT.mkdir(mode=0o700)
    report = {"startedAt": datetime.now(timezone.utc).isoformat(), "jarSha256": hashlib.sha256(read_checked(JAR, maximum=200 * 1024 * 1024)).hexdigest(),
              "mysqlFixture": MYSQL, "database": "nux_buildcare", "scope": "隔离fixture；不代表生产部署、真实OAuth或公网验收", "checks": {}}
    created = []
    runtime_created = False
    extra_delete = False
    extra_project_delete = False
    extra_file_delete = False
    network_created = False
    extra_reviewed_grants = []
    report_path = OUTPUT / "report.json"
    secrets = (root_password, "public-runtime-fixture-only", "public-all-fixture-only")

    def save_log(name, content):
        for secret in secrets:
            content = content.replace(secret, "[fixture-redacted]")
        write_exclusive(checked_path(OUTPUT / ("runtime-probe-" + name + ".log"), missing=True), content.encode("utf-8"))

    def container(name, environment, *, migrate=False):
        full = identifier + "-" + name
        env = env_file("runtime-probe-" + name + ".env", environment)
        arguments = ["create", "--name", full, "--label", LABEL + "=" + identifier,
                     "--network", NETWORK, "--memory", "768m", "--cpus", "1.5", "--read-only", "--tmpfs", "/tmp:rw,nosuid,nodev,size=128m",
                     "--user", "65534:65534", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                     "--env-file", str(env), "--mount", "type=bind,source=" + str(JAR) + ",target=/app/api.jar,readonly",
                     "--mount", "type=bind,source=" + str(OUTPUT) + ",target=/fixture,readonly"]
        if migrate:
            monitor = ('java -Dfile.encoding=UTF-8 -jar /app/api.jar --migrate-only & pid=$!; seen=0; '
                       'while kill -0 "$pid" 2>/dev/null; do '
                       'if awk \'$2 ~ /:4704$/ && $4=="0A" {found=1} END {exit !found}\' /proc/net/tcp /proc/net/tcp6; then seen=1; fi; '
                       'sleep 0.05; done; wait "$pid"; status=$?; '
                       'if [ "$seen" != 0 ]; then echo PROBE_HTTP_LISTENER_FOUND; exit 97; fi; '
                       'echo PROBE_NO_HTTP_LISTENER_OBSERVED; exit "$status"')
            arguments += ["--entrypoint", "sh", IMAGE, "-c", monitor]
        else:
            arguments += ["--entrypoint", "java", IMAGE, "-Dfile.encoding=UTF-8", "-jar", "/app/api.jar"]
        docker(*arguments)
        created.append(full)
        docker("start", full)
        if inspect("container", full)["HostConfig"].get("PortBindings"):
            raise RuntimeError("测试容器不得映射宿主端口")
        return full

    def finish(name, full, *, expected_success, migration=False):
        deadline = time.monotonic() + 65
        while inspect("container", full)["State"]["Running"]:
            if time.monotonic() > deadline:
                raise RuntimeError("fixture 进程未在期限内结束")
            time.sleep(0.3)
        code = inspect("container", full)["State"]["ExitCode"]
        log = docker("logs", full).stdout + docker("logs", full).stderr
        save_log(name, log)
        if (code == 0) != expected_success:
            raise RuntimeError("fixture 退出状态不符合预期：" + name)
        if migration:
            if "PROBE_NO_HTTP_LISTENER_OBSERVED" not in log or any(marker in log for marker in ("Tomcat", ":: Spring Boot ::", "Starting P0Application", "Started P0Application")):
                raise RuntimeError("迁移入口出现Web上下文或HTTP监听证据")
        elif GUARD not in log:
            raise RuntimeError("反向启动未证实由数据库权限守卫拒绝")
        report["checks"][name] = {"passed": True, "exitCode": code}
        return log

    common = {"MYSQL_HOST": MYSQL, "MYSQL_PORT": "3306", "MYSQL_DATABASE": "nux_buildcare", "MYSQL_SSL_MODE": "DISABLED"}
    root_env = {**common, "MYSQL_USERNAME": "root", "MYSQL_PASSWORD": root_password}
    production = {**common, "MYSQL_USERNAME": "buildcare_runtime", "MYSQL_PASSWORD": secrets[1],
                  "P0_ENVIRONMENT": "production", "P0_PUBLIC_BASE_URL": "https://gczg.mmjai.cn",
                  "SESSION_COOKIE_SECURE": "true", "P0_EGRESS_PROXY_HOST": "unconnected-egress-fixture",
                  "P0_EGRESS_PROXY_PORT": "3128", "SPRING_FLYWAY_ENABLED": "false", "SERVER_PORT": "18180",
                  "NAS_ARCHIVE_ENABLED": "false", "NAS_HISTORY_ENABLED": "false", "ARCHIVE_ENQUEUE_ENABLED": "false",
                  "NAS_CLEANUP_ENABLED": "false", "NOTIFICATIONS_ENABLED": "false"}
    try:
        docker("network", "create", "--internal", "--label", LABEL + "=" + identifier, NETWORK)
        network_created = True
        mysql_env = env_file("runtime-probe-mysql.env", {"MYSQL_ROOT_PASSWORD": root_password})
        docker("create", "--name", MYSQL, "--label", LABEL + "=" + identifier, "--network", NETWORK,
               "--memory", "768m", "--cpus", "1", "--tmpfs", "/var/lib/mysql:rw,nosuid,nodev,size=512m",
               "--env-file", str(mysql_env), MYSQL_IMAGE, "--skip-log-bin")
        created.append(MYSQL)
        docker("start", MYSQL)
        deadline = time.monotonic() + 120
        while True:
            ready = docker("exec", MYSQL, "sh", "-c", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --protocol=socket -uroot -e "SELECT 1"', check=False)
            if ready.returncode == 0: break
            if time.monotonic() > deadline: raise RuntimeError("本次随机MySQL未在期限内就绪")
            time.sleep(0.5)
        current = inspect("container", MYSQL)
        if current["HostConfig"].get("PortBindings") or "/var/lib/mysql" not in current["HostConfig"].get("Tmpfs", {}):
            raise RuntimeError("本次MySQL夹具必须无宿主端口且使用tmpfs")
        if set(current["NetworkSettings"]["Networks"]) != {NETWORK} or not inspect("network", NETWORK)["Internal"]:
            raise RuntimeError("本次MySQL必须只连接随机internal网络")
        if sql("SELECT @@log_bin;") != "0": raise RuntimeError("本次夹具必须关闭binlog，不修改全局参数")
        if sql("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='nux_buildcare';") != "0":
            raise RuntimeError("库已存在，拒绝覆盖")
        sql("CREATE DATABASE nux_buildcare CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
        report["checks"]["new_fixture_database_only"] = {"passed": True}
        first_log = finish("migration_first", container("migration-first", root_env, migrate=True), expected_success=True, migration=True)
        before = sql("SELECT installed_rank,version,checksum,success FROM nux_buildcare.flyway_schema_history ORDER BY installed_rank;")
        if [row.split("\t")[1] for row in before.splitlines()] != [str(v) for v in range(1, 13)] or not all(row.endswith("\t1") for row in before.splitlines()):
            raise RuntimeError("前向迁移历史不符合 V1–V12 预期")
        finish("migration_idempotent", container("migration-repeat", root_env, migrate=True), expected_success=True, migration=True)
        if before != sql("SELECT installed_rank,version,checksum,success FROM nux_buildcare.flyway_schema_history ORDER BY installed_rank;"):
            raise RuntimeError("二次迁移改变了既有迁移历史")
        report["migrationHistory"] = before.splitlines()
        actual_tables = set(sql("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='nux_buildcare' AND TABLE_TYPE='BASE TABLE';").splitlines())
        actual_triggers = set(sql("SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA='nux_buildcare';").splitlines())
        if actual_tables != P5_TABLES or actual_triggers != P5_TRIGGER_NAMES:
            raise RuntimeError("迁移实际对象不符合P5四十一表/四十五trigger预期")
        report["checks"]["migration_objects"] = {"passed": True, "tables": len(actual_tables), "triggers": len(actual_triggers)}
        sql("CREATE USER 'buildcare_runtime'@'%' IDENTIFIED BY 'public-runtime-fixture-only';")
        runtime_created = True
        sql(read_checked(ROOT / "infra/mysql/runtime-grants.sql").decode("utf-8"))
        report["runtimeGrants"] = sql("SHOW GRANTS FOR 'buildcare_runtime'@'%';").splitlines()
        api = container("minimal", production)
        deadline = time.monotonic() + 65
        while True:
            state = inspect("container", api)["State"]
            logs = docker("logs", api)
            content = logs.stdout + logs.stderr
            if "Started P0Application" in content:
                break
            if not state["Running"] or time.monotonic() > deadline:
                save_log("minimal", content)
                raise RuntimeError("最小权限 production API 未成功启动")
            time.sleep(0.5)
        save_log("minimal", content)
        http_script = OUTPUT / "runtime-probe-http.jsh"
        write_exclusive(http_script, ('import java.net.*;\nimport java.net.http.*;\nimport java.time.*;\n'
                              'var c=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();\n'
                              'var h=c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:18180/api/v1/health")).timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofString());\n'
                              'var m=c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:18180/api/v1/me")).timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofString());\n'
                              'if(h.statusCode()==200 && h.body().equals("{\\"status\\":\\"UP\\"}") && m.statusCode()==401) System.out.println("PROBE_ANONYMOUS_HEALTH_200_MINIMAL_UP_ME_401");\n/exit\n').encode("utf-8"))
        http = docker("exec", api, "jshell", "-J-Duser.home=/tmp", "--feedback", "silent", "/fixture/runtime-probe-http.jsh", timeout=25)
        save_log("http", http.stdout + http.stderr)
        if "PROBE_ANONYMOUS_HEALTH_200_MINIMAL_UP_ME_401" not in http.stdout:
            raise RuntimeError("匿名health/me实际HTTP结果不符合预期")
        report["checks"]["production_minimal_grants_real_show_grants"] = {"passed": True}
        report["checks"]["anonymous_http"] = {"passed": True, "health": 200, "me": 401}
        docker("stop", "-t", "5", api)
        sql("CREATE USER 'buildcare_probe_all'@'%' IDENTIFIED BY 'public-all-fixture-only'; GRANT ALL PRIVILEGES ON nux_buildcare.* TO 'buildcare_probe_all'@'%';")
        all_env = {**production, "MYSQL_USERNAME": "buildcare_probe_all", "MYSQL_PASSWORD": secrets[2]}
        finish("production_reject_all", container("all", all_env), expected_success=False)
        sql("GRANT DELETE ON nux_buildcare.personnel_audit_events TO 'buildcare_runtime'@'%';")
        extra_delete = True
        finish("production_reject_audit_delete", container("audit-delete", production), expected_success=False)
        sql("REVOKE DELETE ON nux_buildcare.personnel_audit_events FROM 'buildcare_runtime'@'%';")
        extra_delete = False
        sql("GRANT DELETE ON nux_buildcare.project_audit_events TO 'buildcare_runtime'@'%';")
        extra_project_delete = True
        finish("production_reject_project_audit_delete", container("project-extra-delete", production), expected_success=False)
        sql("REVOKE DELETE ON nux_buildcare.project_audit_events FROM 'buildcare_runtime'@'%';")
        extra_project_delete = False
        sql("GRANT DELETE ON nux_buildcare.files TO 'buildcare_runtime'@'%';")
        extra_file_delete = True
        finish("production_reject_file_delete", container("file-extra-delete", production), expected_success=False)
        sql("REVOKE DELETE ON nux_buildcare.files FROM 'buildcare_runtime'@'%';")
        extra_file_delete = False
        for table, privilege in (("aftersale_submissions", "UPDATE"), ("super_deleted_records", "DELETE"),
                                 ("file_archive_receipts", "INSERT"), ("file_archive_receipts", "UPDATE"),
                                 ("notification_attempt_events", "DELETE"),
                                 ("notification_manual_retries", "UPDATE"),
                                 ("notification_manual_retries", "DELETE")):
            sql(f"GRANT {privilege} ON nux_buildcare.{table} TO 'buildcare_runtime'@'%';")
            extra_reviewed_grants.append((table, privilege))
            name = "production_reject_" + table + "_" + privilege.lower()
            finish(name, container(name, production), expected_success=False)
            sql(f"REVOKE {privilege} ON nux_buildcare.{table} FROM 'buildcare_runtime'@'%';")
            extra_reviewed_grants.remove((table, privilege))
        if report["jarSha256"] != hashlib.sha256(read_checked(JAR, maximum=200 * 1024 * 1024)).hexdigest():
            raise RuntimeError("验证期间 JAR 发生变化，结果不可归属")
        report["passed"] = True
    except Exception as failure:
        report["passed"] = False
        report["failure"] = str(failure)
        raise
    finally:
        for table, privilege in extra_reviewed_grants:
            sql(f"REVOKE {privilege} ON nux_buildcare.{table} FROM 'buildcare_runtime'@'%';")
        if extra_file_delete and runtime_created:
            sql("REVOKE DELETE ON nux_buildcare.files FROM 'buildcare_runtime'@'%';")
        if extra_project_delete and runtime_created:
            sql("REVOKE DELETE ON nux_buildcare.project_audit_events FROM 'buildcare_runtime'@'%';")
        if extra_delete and runtime_created:
            sql("REVOKE DELETE ON nux_buildcare.personnel_audit_events FROM 'buildcare_runtime'@'%';")
        cleanup = []
        for name in reversed(created):
            state = inspect("container", name)
            if state["Config"].get("Labels", {}).get(LABEL) == identifier:
                cleanup.append(docker("rm", "-f", name, check=False).returncode == 0)
        report["createdContainersRemoved"] = all(cleanup) and len(cleanup) == len(created)
        report["createdNetworkRemoved"] = not network_created
        if network_created:
            network = inspect("network", NETWORK)
            if network.get("Labels", {}).get(LABEL) == identifier:
                report["createdNetworkRemoved"] = docker("network", "rm", NETWORK, check=False).returncode == 0
        report["passed"] = report.get("passed", False) and report["createdContainersRemoved"] and report["createdNetworkRemoved"]
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        write_exclusive(report_path, (json.dumps(report, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
        print(json.dumps({"passed": report.get("passed", False), "checks": report["checks"],
                          "report": str(report_path), "createdContainersRemoved": report["createdContainersRemoved"], "createdNetworkRemoved": report["createdNetworkRemoved"]}, ensure_ascii=False))
        if not report["createdContainersRemoved"] or not report["createdNetworkRemoved"]:
            raise RuntimeError("本次probe容器未全部确认清理，结果不标通过")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.SubprocessError) as failure:
        raise SystemExit("隔离验证未完成：" + str(failure)) from None
