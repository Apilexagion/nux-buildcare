"""本机 P0 HTTP 边界检查；不读取凭证、不跟随 OAuth、不证明真实接入。"""
from datetime import datetime, timedelta, timezone
from pathlib import Path
import json
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
BASE = "http://127.0.0.1:15173"
PROJECT = "nux-buildcare-p0"
MAX_RESPONSE_BYTES = 2 * 1024 * 1024


class SmokeFailure(Exception):
    """错误消息仅使用本工具固定说明，不拼接响应、日志或敏感查询。"""


def require(condition, message):
    if not condition:
        raise SmokeFailure(message)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        return None


def docker_output(arguments):
    try:
        result = subprocess.run(
            ["docker", *arguments], capture_output=True, timeout=20,
            encoding="utf-8", errors="replace", check=False,
        )
    except (OSError, subprocess.SubprocessError):
        raise SmokeFailure("无法执行本项目容器只读检查；未输出原始错误。") from None
    require(result.returncode == 0, "本项目容器只读检查失败；未输出原始日志或错误。")
    return result.stdout + result.stderr


def project_containers():
    """只按两个 Compose 标签查本项目；不解析 Compose 或读取 .env。"""
    containers = {}
    for service in ("api", "web"):
        output = docker_output([
            "ps", "--filter", f"label=com.docker.compose.project={PROJECT}",
            "--filter", f"label=com.docker.compose.service={service}",
            "--format", "{{.ID}}",
        ])
        identifiers = output.splitlines()
        require(len(identifiers) == 1 and re.fullmatch(r"[0-9a-f]{12,64}", identifiers[0]),
                "必须且只能有一个本项目 API 和 Web 运行容器，日志检查未跳过。")
        containers[service] = identifiers[0]
    return containers


class HttpSmoke:
    def __init__(self):
        # 不使用系统代理、CookieJar或自动跳转，所有请求固定到本机回环入口。
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
        self.checks = []

    def call(self, path, expected, method="GET", body=None, headers=None):
        require(path.startswith("/") and not path.startswith("//"), "检查路径必须位于固定本机入口。")
        request_headers = {"Accept": "application/json, text/html;q=0.8", **(headers or {})}
        if body is not None:
            request_headers["Content-Type"] = "application/json"
        request = urllib.request.Request(BASE + path, data=body, method=method, headers=request_headers)
        try:
            try:
                response = self.opener.open(request, timeout=10)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                data = response.read(MAX_RESPONSE_BYTES + 1)
                status = response.status
                response_headers = {key.lower(): value for key, value in response.headers.items()}
        except (OSError, urllib.error.URLError, ValueError):
            raise SmokeFailure("本机 HTTP 检查无法完成；未输出请求参数或原始错误。") from None
        safe_path = path.split("?", 1)[0]
        require(len(data) <= MAX_RESPONSE_BYTES, "HTTP 响应超出本地检查大小上限。")
        require(status == expected, f"HTTP 检查失败：{safe_path} 期望{expected}，实际{status}。")
        self.checks.append({"path": safe_path, "method": method, "status": status,
                            "expected": expected, "passed": True})
        return data, response_headers

    def api(self, path, expected, method="GET", body=None, headers=None):
        data, response_headers = self.call(path, expected, method, body, headers)
        require(response_headers.get("cache-control", "").lower() == "no-store", "API 响应必须禁止缓存。")
        require(response_headers.get("pragma", "").lower() == "no-cache", "API 响应缺少禁止缓存兼容头。")
        require(response_headers.get("x-content-type-options", "").lower() == "nosniff", "API 响应缺少 nosniff。")
        require(response_headers.get("referrer-policy", "").lower() == "no-referrer", "API 响应缺少 no-referrer。")
        require("application/json" in response_headers.get("content-type", "").lower(), "API 响应必须是 JSON。")
        request_id = response_headers.get("x-request-id", "")
        require(bool(re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", request_id)),
                "API 响应必须包含有效请求编号。")
        try:
            value = json.loads(data)
        except (ValueError, UnicodeError):
            raise SmokeFailure("API 返回无效 JSON；响应内容未输出。") from None
        require(isinstance(value, dict), "API JSON 顶层必须是对象。")
        if expected >= 400:
            require(set(value) == {"code", "message", "requestId"}, "API 错误结构暴露额外字段或缺少约定字段。")
            require(isinstance(value["code"], str) and re.fullmatch(r"[A-Z][A-Z0-9_]{0,63}", value["code"]),
                    "API 错误码结构无效。")
            require(isinstance(value["message"], str) and 0 < len(value["message"]) <= 500,
                    "API 错误消息结构无效。")
            require(value["requestId"] == request_id, "API 错误请求编号与响应头不一致。")
        return value, response_headers

    def html(self, path):
        data, headers = self.call(path, 200)
        require(b'<div id="app"></div>' in data, "H5 路由未返回应用入口。")
        require("text/html" in headers.get("content-type", "").lower(), "H5 路由内容类型无效。")
        require(headers.get("cache-control", "").lower() == "no-store", "H5 入口及邀请页面必须禁止缓存。")
        require(headers.get("x-content-type-options", "").lower() == "nosniff", "H5 缺少 nosniff。")
        require(headers.get("referrer-policy", "").lower() == "no-referrer", "H5 缺少 no-referrer。")
        require(headers.get("x-frame-options", "").upper() == "DENY", "H5 必须禁止被框架嵌入。")
        policy = headers.get("content-security-policy", "")
        for directive in ("default-src 'self'", "script-src 'self'", "connect-src 'self'", "frame-ancestors 'none'"):
            require(directive in policy, "H5 内容安全策略缺少必要限制。")
        return data

    def missing(self, path, method="GET"):
        data, headers = self.call(path, 404, method)
        require(b'<div id="app"></div>' not in data, "敏感或缺失静态路径不能返回 H5 首页。")
        cache = headers.get("cache-control", "").lower()
        require("public" not in cache and "immutable" not in cache, "404 响应不能误用静态资源长期缓存。")


def verify_authorize(value, provider):
    require(set(value) == {"authorizationUrl"} and isinstance(value["authorizationUrl"], str),
            "授权地址响应结构无效。")
    try:
        url = urllib.parse.urlsplit(value["authorizationUrl"])
        query = urllib.parse.parse_qs(url.query, strict_parsing=True)
        redirect = urllib.parse.urlsplit(query.get("redirect_uri", [""])[0])
    except ValueError:
        raise SmokeFailure("授权地址格式无效；地址内容未输出。") from None
    expected_keys = {"appid", "redirect_uri", "response_type", "scope", "state"}
    if provider == "wecom":
        expected_keys.add("agentid")
    require(url.scheme == "https" and url.netloc == "open.weixin.qq.com"
            and url.path == "/connect/oauth2/authorize" and url.fragment == "wechat_redirect",
            "授权地址必须为固定腾讯 HTTPS 页面。")
    require(set(query) == expected_keys and all(len(values) == 1 and values[0] for values in query.values()),
            "授权地址参数结构无效。")
    require(query["scope"] == ["snsapi_base"] and query["response_type"] == ["code"], "授权 scope/响应类型与 P0 约定不符。")
    require(bool(re.fullmatch(r"[0-9a-f]{64}", query["state"][0])), "OAuth state 必须为64位随机十六进制。")
    require((redirect.scheme == "https" or (redirect.scheme == "http" and redirect.hostname in ("localhost", "127.0.0.1")))
            and bool(redirect.hostname)
            and redirect.username is None and redirect.password is None
            and redirect.path == f"/api/v1/auth/{provider}/callback"
            and not redirect.query and not redirect.fragment, "OAuth 回调地址结构无效。")


def main():
    started = datetime.now(timezone.utc)
    since = (started - timedelta(seconds=2)).isoformat(timespec="seconds").replace("+00:00", "Z")
    containers = project_containers()
    smoke = HttpSmoke()
    marker = "P0_SENTINEL_" + uuid.uuid4().hex
    fake_headers = {"Authorization": "Bearer " + marker, "Cookie": "BUILDCARE_SESSION=" + marker,
                    "X-Role": "SUPER_ADMIN", "X-User-Id": marker}

    health, _ = smoke.api("/api/v1/health", 200)
    require(health == {"status": "UP"}, "健康响应必须只包含最小状态。")
    status, _ = smoke.api("/api/v1/p0/status", 200)
    require(set(status) == {"capabilities"} and isinstance(status["capabilities"], dict),
            "匿名状态只能返回登录能力，不能公开内部诊断。")
    capabilities = status["capabilities"]
    require(set(capabilities) == {"wecom", "wechat"} and all(type(value) is bool for value in capabilities.values()),
            "匿名登录能力必须仅包含两类布尔配置状态。")

    for path in ("/api/v1/me", "/api/v1/p0/status/details",
                 "/api/v1/p0/status/details?role=SUPER_ADMIN&token=" + marker):
        error, _ = smoke.api(path, 401, headers=fake_headers if "?" in path else None)
        require(error["code"] == "AUTHENTICATION_REQUIRED", "匿名或伪造角色不能获得详细诊断或身份。")
    body = json.dumps({"token": marker, "verificationCode": "00000000"}).encode("utf-8")
    smoke.api("/api/v1/invites/consume", 401, "POST", body, fake_headers)
    smoke.api("/api/v1/auth/logout", 401, "POST", headers=fake_headers)

    for provider in ("wecom", "wechat"):
        configured = capabilities[provider]
        value, headers = smoke.api(f"/api/v1/auth/{provider}/authorize", 200 if configured else 503)
        if configured:
            verify_authorize(value, provider)
            cookie = headers.get("set-cookie", "")
            require("HttpOnly" in cookie and "SameSite=Lax" in cookie, "OAuth 会话Cookie缺少必要保护。")
        else:
            require(value["code"] == "PROVIDER_NOT_CONFIGURED", "未配置来源必须明确失败。")
        # 无 CookieJar且state为无效哨兵：必须在任何腾讯兑换请求之前拒绝。
        value, _ = smoke.api(f"/api/v1/auth/{provider}/callback?code={marker}&state={marker}",
                             400 if configured else 503, headers=fake_headers)
        require(value["code"] == ("OAUTH_STATE_INVALID" if configured else "PROVIDER_NOT_CONFIGURED"),
                "无效回调必须在身份兑换前失败。")
        require(marker not in json.dumps(value), "回调错误不能回显敏感请求参数。")

    smoke.api("/api/v1/auth/unsupported/authorize", 404)
    smoke.api("/api/v1/p0/smoke-does-not-exist", 404)
    smoke.api("/api/v1/p0/status", 405, "POST", b"{}")
    html = smoke.html("/p0")
    for path in ("/auth/result?code=" + marker, "/bind?token=" + marker, "/p0/media", "/p0/storage"):
        smoke.html(path)

    sensitive_paths = (
        "/.env", "/.env.example", "/.git/config", "/.private/api.env", "/.private/test.env",
        "/.private/domain-verification/manifest.json", "/.runtime/releases/", "/.ssh/id_ed25519",
        "/src/main.ts", "/services/api/pom.xml", "/infra/compose.p0.yml", "/tools/dev/prepare_env.py",
        "/docs/handoff.md", "/backups/", "/node_modules/", "/target/", "/package.json", "/package-lock.json",
    )
    for path in sensitive_paths:
        smoke.missing(path)
    for prefix in ("WW", "MP"):
        missing_file = f"/{prefix}_verify_P0SMOKE{uuid.uuid4().hex}.txt"
        smoke.missing(missing_file)
        smoke.missing(missing_file, "HEAD")
    smoke.missing("/assets/p0-smoke-does-not-exist-" + uuid.uuid4().hex + ".js")

    assets = set(re.findall(rb'(?:src|href)="(/assets/[A-Za-z0-9._-]+\.(?:js|css))"', html))
    require(any(path.endswith(b".js") for path in assets) and any(path.endswith(b".css") for path in assets),
            "H5 入口缺少可核对的构建 JS/CSS 资源。")
    for path in sorted(assets):
        data, headers = smoke.call(path.decode("ascii"), 200)
        cache = headers.get("cache-control", "").lower()
        require(all(value in cache for value in ("public", "max-age=31536000", "immutable")),
                "构建资源必须使用带版本的长期缓存。")
        require(data and b'<div id="app"></div>' not in data, "构建资源不能返回 H5 首页。")
        require(headers.get("x-content-type-options", "").lower() == "nosniff", "构建资源缺少 nosniff。")
        require("text/html" not in headers.get("content-type", "").lower(), "构建资源内容类型错误。")

    for container_id in containers.values():
        logs = docker_output(["logs", "--since", since, container_id])
        require(marker not in logs, "本轮敏感query/body/header哨兵进入容器日志；原始日志未输出。")
    require(project_containers() == containers, "检查期间本项目容器发生变更，日志结果不能作为完整证据。")

    finished = datetime.now(timezone.utc)
    output = {
        "recordedAt": finished.isoformat(timespec="seconds"), "scope": "LOCAL_RUNNING_CONTAINERS_ONLY",
        "checks": smoke.checks, "sensitiveQueryAbsentFromLogs": True,
        "sensitiveBodyAndHeadersAbsentFromLogs": True, "logScope": "CURRENT_RUN_PROJECT_API_AND_WEB_ONLY",
        "anonymousDiagnosticsHidden": True, "localCredentialFilesRead": False,
        "realOAuthExecuted": False, "publicIngressVerified": False, "overallExternalGate": "BLOCKED",
    }
    evidence_dir = ROOT / "docs" / "testing"
    evidence_dir.mkdir(parents=True, exist_ok=True)
    evidence_file = evidence_dir / ("http-smoke-" + finished.strftime("%Y-%m-%d-public-boundary-%H%M%S%fZ") + ".json")
    with evidence_file.open("x", encoding="utf-8") as target:
        target.write(json.dumps(output, ensure_ascii=False, indent=2) + "\n")
    print(f"{len(smoke.checks)}项本地HTTP/路由检查通过；本轮敏感query/body/header未进入项目API/Web日志。")
    print("证据：" + str(evidence_file))
    print("仅验证本机部署边界，真实OAuth、公网入口与固定出口仍BLOCKED。")


if __name__ == "__main__":
    try:
        main()
    except SmokeFailure as error:
        raise SystemExit(str(error)) from None
    except Exception:
        raise SystemExit("本机冒烟检查失败；未输出可能含敏感信息的原始错误。") from None
