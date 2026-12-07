"""在随机专属资源中构建候选镜像并验证非 root 文件卷复建；从不加载部署配置。"""
from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import subprocess
import uuid

from backup_safety import checked_path, read_checked, write_exclusive

ROOT = Path(__file__).absolute().parents[2]
LABEL = "cn.meijia.buildcare.file-volume-probe"


def main():
    identifier = "buildcare-file-volume-" + uuid.uuid4().hex[:12]
    output = checked_path(ROOT / ".runtime/p3-tests" / identifier, directory=True, missing=True)
    output.mkdir()
    context = output / "context"
    context.mkdir()
    inputs = ("infra/Dockerfile.api-local", "services/api/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar")
    hashes = {}
    for name in inputs:
        data = read_checked(ROOT / name)
        target = context / name
        target.parent.mkdir(parents=True, exist_ok=True)
        write_exclusive(target, data)
        hashes[name] = hashlib.sha256(data).hexdigest()
    image = identifier + ":local"
    volume = identifier + "-data"
    containers = []
    report = {"startedAt": datetime.now(timezone.utc).isoformat(), "identifier": identifier,
              "inputSha256": hashes, "scope": "隔离候选镜像与新空Linux卷；不是部署或NAS验收", "checks": {}}
    sequence = 0

    def docker(*args, check=True, timeout=90):
        nonlocal sequence
        result = subprocess.run(["docker", *args], cwd=ROOT, text=True, encoding="utf-8",
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
        sequence += 1
        write_exclusive(output / f"docker-{sequence:02}.log", (result.stdout + result.stderr).encode("utf-8"))
        if check and result.returncode:
            raise RuntimeError(f"本次专属fixture命令失败，见docker-{sequence:02}.log")
        return result

    def inspect(kind, name):
        return json.loads(docker(kind, "inspect", name).stdout)[0]

    def own(kind, name):
        value = inspect(kind, name)
        labels = value.get("Labels", {}) if kind == "volume" else value.get("Config", {}).get("Labels", {})
        if labels.get(LABEL) != identifier:
            raise RuntimeError("资源标签不属于本次fixture，拒绝操作")
        return value

    def run_fixture(suffix, script):
        name = identifier + "-" + suffix
        docker("create", "--name", name, "--label", LABEL + "=" + identifier,
               "--network", "none", "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
               "--memory", "128m", "--cpus", "0.5", "--mount", "type=volume,source=" + volume + ",target=/var/lib/buildcare/files",
               "--entrypoint", "sh", image, "-c", script)
        containers.append(name)
        state = own("container", name)
        if not state["HostConfig"]["ReadonlyRootfs"] or state["HostConfig"]["NetworkMode"] != "none" or state["HostConfig"].get("PortBindings"):
            raise RuntimeError("fixture隔离配置不符合预期")
        if state["Config"]["User"] != "buildcare":
            raise RuntimeError("镜像未使用buildcare非root用户")
        mounts = state.get("Mounts", [])
        if len(mounts) != 1 or mounts[0].get("Name") != volume or mounts[0]["Destination"] != "/var/lib/buildcare/files":
            raise RuntimeError("fixture出现意外挂载")
        result = docker("start", "-a", name, timeout=30)
        state = own("container", name)
        if state["State"]["Running"] or state["State"]["ExitCode"] != 0:
            raise RuntimeError("卷读写fixture执行失败")
        docker("rm", name)
        containers.remove(name)
        return result.stdout.strip()

    try:
        docker("build", "--network", "none", "--pull=false", "--label", LABEL + "=" + identifier,
               "--tag", image, "--file", str(context / inputs[0]), str(context), timeout=180)
        candidate = own("image", image)
        report["imageId"] = candidate["Id"]
        report["checks"]["only_public_dockerfile_and_verified_jar_context"] = True
        docker("volume", "create", "--label", LABEL + "=" + identifier, volume)
        if own("volume", volume).get("Driver") != "local":
            raise RuntimeError("fixture必须为本机Linux named volume")
        report["checks"]["new_independent_linux_named_volume"] = True
        sentinel = identifier.encode("ascii")
        digest = hashlib.sha256(sentinel).hexdigest()
        first = run_fixture("write", 'set -eu; test "$(id -u)" -ne 0; '
                            'if touch /app/unexpected-probe-write >/dev/null 2>&1; then exit 81; fi; '
                            f"printf '%s' '{identifier}' > /var/lib/buildcare/files/probe-original; "
                            'printf "uid=%s gid=%s\\n" "$(id -u)" "$(id -g)"; '
                            'sha256sum /var/lib/buildcare/files/probe-original')
        if digest not in first:
            raise RuntimeError("首次卷写入摘要不符")
        report["firstContainer"] = first
        report["checks"]["nonroot_readonly_root_no_network_or_ports"] = True
        report["checks"]["new_volume_copyup_owner_writable"] = True
        # 首容器已删除；用同一卷创建全新容器，验证并非容器可写层保留。
        second = run_fixture("read", 'set -eu; test "$(id -u)" -ne 0; '
                             'sha256sum /var/lib/buildcare/files/probe-original; '
                             'printf persisted > /var/lib/buildcare/files/probe-second; '
                             'test "$(cat /var/lib/buildcare/files/probe-second)" = persisted')
        if digest not in second:
            raise RuntimeError("容器复建后原件摘要不符")
        report["secondContainer"] = second
        report["checks"]["recreated_container_same_original_sha256"] = True
        report["checks"]["recreated_container_still_writable"] = True
        for name, expected in hashes.items():
            if hashlib.sha256(read_checked(ROOT / name)).hexdigest() != expected:
                raise RuntimeError("验证期间构建输入变化，证据不可归属")
        report["checks"]["inputs_unchanged"] = True
        report["passed"] = True
    except Exception as failure:
        report["passed"] = False
        report["failure"] = str(failure)
        raise
    finally:
        cleanup_errors = []
        for name in list(containers):
            try:
                own("container", name)
                docker("rm", "-f", name)
            except Exception as failure:
                cleanup_errors.append(str(failure))
        if docker("volume", "inspect", volume, check=False).returncode == 0:
            try:
                own("volume", volume)
                if docker("ps", "-aq", "--filter", "volume=" + volume).stdout.strip():
                    raise RuntimeError("fixture卷仍被容器挂载，保留以供核查")
                docker("volume", "rm", volume)
            except Exception as failure:
                cleanup_errors.append(str(failure))
        if docker("image", "inspect", image, check=False).returncode == 0:
            try:
                own("image", image)
                docker("image", "rm", image)
            except Exception as failure:
                cleanup_errors.append(str(failure))
        report["cleanupErrors"] = cleanup_errors
        if cleanup_errors:
            report["passed"] = False
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        write_exclusive(output / "report.json", json.dumps(report, ensure_ascii=False, indent=2).encode("utf-8"))
        print(json.dumps({"report": str(output / "report.json"), "passed": report["passed"], "checks": len(report["checks"]),
                          "cleanupErrors": cleanup_errors}, ensure_ascii=False))
        if cleanup_errors:
            raise RuntimeError("本次fixture清理不完整；未触及其他资源")


if __name__ == "__main__":
    main()
