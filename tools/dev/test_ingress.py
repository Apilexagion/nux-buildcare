"""入口测试仅使用临时凭证；Docker 实测须显式 BUILDCARE_INGRESS_DOCKER_TESTS=1。"""
from __future__ import annotations

from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import stat
import subprocess
import tempfile
import unittest
import uuid

ROOT = Path(__file__).resolve().parents[2]
IMAGE = "nginx:1.31.1@sha256:608a100c71651bf5b773c89083b4a1ad7ef4b2bd05d7a7e552271e03123692ad"
HOST = "gczg.mmjai.cn"


def module_at(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


tool = module_at("prepare_ingress_tests", Path(__file__).with_name("prepare_ingress.py"))
domain = module_at("domain_verification_ingress_tests", Path(__file__).with_name("domain_verification.py"))


class GeneratorTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="buildcare-ingress-unit-")
        self.root = Path(self.temporary.name).absolute()
        self.output = self.root / "private" / "ingress"

    def tearDown(self):
        self.temporary.cleanup()

    def test_generation_preserves_credential_and_does_not_print_it(self):
        stream = io.StringIO()
        with redirect_stdout(stream):
            tool.prepare(self.output)
            token = (self.output / "proxy-token").read_text(encoding="ascii")
            tool.prepare(self.output)
        self.assertEqual(stream.getvalue(), "")
        self.assertRegex(token, r"^[a-f0-9]{64}$")
        self.assertEqual((self.output / "proxy-token").read_text(encoding="ascii"), token)
        config = (self.output / "nginx.conf").read_text(encoding="ascii")
        self.assertIn("map_hash_bucket_size 128;", config)
        self.assertIn('"' + token + '" 1;', config)
        self.assertIn("set $buildcare_forwarded_proto https;", config)
        self.assertEqual((self.output / "gateway-header.conf").read_text(encoding="ascii"),
                         '# Private location-level include; never print or commit.\n'
                         + 'proxy_set_header X-Buildcare-Ingress "' + token + '";\n')
        if os.name != "nt":
            for name in ["proxy-token", "nginx.conf", "gateway-header.conf"]:
                self.assertEqual(stat.S_IMODE((self.output / name).stat().st_mode), 0o600)

    def test_invalid_existing_credential_is_not_overwritten(self):
        self.output.mkdir(parents=True)
        source = self.output / "proxy-token"
        source.write_bytes(b"invalid-fixture")
        with self.assertRaises(ValueError):
            tool.prepare(self.output)
        self.assertEqual(source.read_bytes(), b"invalid-fixture")
        self.assertFalse((self.output / "nginx.conf").exists())

    def test_existing_artifact_hard_link_is_rejected(self):
        tool.prepare(self.output)
        original = self.root / "original.conf"
        original.write_text("fixture", encoding="ascii")
        destination = self.output / "nginx.conf"
        destination.unlink()
        os.link(original, destination)
        with self.assertRaises(ValueError):
            tool.prepare(self.output)
        self.assertEqual(original.read_text(), "fixture")

    def test_parent_escape_is_rejected_before_writing(self):
        with self.assertRaises(ValueError):
            tool.prepare(self.root / "private" / ".." / "escaped")
        self.assertFalse((self.root / "escaped").exists())

    def test_gateway_requires_exact_private_include(self):
        template = (ROOT / "infra/nginx/gateway.p0.conf.example").read_text(encoding="utf-8-sig")
        self.assertIn("include /etc/nginx/private/nux-buildcare-ingress-header.conf;", template)
        self.assertNotIn("$http_x_buildcare_ingress", template)
        self.assertNotIn("include /etc/nginx/private/*", template)


@unittest.skipUnless(os.environ.get("BUILDCARE_INGRESS_DOCKER_TESTS") == "1", "Docker 隔离实测需显式启用")
class IsolatedNginxTests(unittest.TestCase):
    @classmethod
    def run_command(cls, args):
        # 不输出命令参数、配置文本或 Docker 原始异常；其中可能含本测试入口凭证。
        return subprocess.run(args, capture_output=True, timeout=30)

    @classmethod
    def setUpClass(cls):
        if not shutil.which("docker"):
            raise AssertionError("显式要求 Docker 实测，但找不到 Docker")
        cls.temporary = tempfile.TemporaryDirectory(prefix="buildcare-ingress-docker-")
        cls.base = Path(cls.temporary.name).absolute()
        cls.container = "nux-buildcare-p0-ingress-test-" + uuid.uuid4().hex[:12]
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.addClassCleanup(lambda: cls.run_command(["docker", "rm", "-f", cls.container]))
        (cls.base / "snippets").mkdir()
        (cls.base / "html/assets").mkdir(parents=True)
        (cls.base / "html/backups").mkdir()
        (cls.base / "public").mkdir()
        cls.html = b"<!doctype html><title>isolated review fixture</title>"
        (cls.base / "html/index.html").write_bytes(cls.html)
        (cls.base / "html/.env").write_text("fixture-not-a-credential", encoding="ascii")
        (cls.base / "html/backups/private.sql").write_text("fixture-not-real-data", encoding="ascii")
        (cls.base / "html/assets/test-a1b2c3.js").write_text("/* fixture */", encoding="ascii")
        cls.verification = b"\xef\xbb\xbfverification-fixture\r\n"
        (cls.base / "public/WW_verify_Test123.txt").write_bytes(cls.verification)
        (cls.base / "public/private.txt").write_text("unpublished fixture", encoding="ascii")
        tool.prepare(cls.base / "ingress")
        cls.token = (cls.base / "ingress/proxy-token").read_text(encoding="ascii")
        shutil.copyfile(ROOT / "infra/nginx/routes.conf", cls.base / "snippets/buildcare-routes.conf")
        cls.verification_path = cls.base / "snippets/domain-verification.conf"
        cls.verification_path.write_text(domain.render_include(["WW_verify_Test123.txt"]).replace(
            "/var/lib/buildcare-domain-verification", "/review/public"), encoding="ascii")
        def adapt(text):
            return text.replace("/etc/nginx/snippets/", "/review/snippets/").replace("/usr/share/nginx/html", "/review/html")
        local = adapt((ROOT / "infra/nginx/p0.conf").read_text(encoding="utf-8-sig"))
        ingress = adapt((cls.base / "ingress/nginx.conf").read_text(encoding="ascii"))
        gateway = (ROOT / "infra/nginx/gateway.p0.conf.example").read_text(encoding="utf-8-sig")
        # 仅测试夹具改为容器内明文链路，不声称验证 TLS 或真实 EasyTier。
        gateway = re.sub(r"^\s*ssl_[^;]+;", "", gateway, flags=re.MULTILINE)
        gateway = gateway.replace("listen 443 ssl;", "listen 8081;").replace("http://10.126.126.3:8300", "http://127.0.0.1:8080")
        gateway = gateway.replace("/etc/nginx/private/nux-buildcare-ingress-header.conf", "/review/ingress/gateway-header.conf")
        (cls.base / "part-exact.bin").write_bytes(b"x" * 2097152)
        (cls.base / "part-over.bin").write_bytes(b"x" * 2097153)
        mock = '''server { listen 18180; access_log off; error_log /dev/null crit; client_max_body_size 3m;
            add_header Cache-Control no-store always;
            location = /api/v1/p0/status { default_type application/json; return 200 '{"capabilities":{"wecom":false,"wechat":false}}'; }
            location = /api/v1/p0/status/details { default_type application/json; return 401 '{"code":"AUTHENTICATION_REQUIRED","message":"fixture"}'; }
            location = /api/v1/review-disconnect { return 444; }
            location / { default_type application/json; return 200 '{"proto":"$http_x_forwarded_proto","host":"$http_host","xfh":"$http_x_forwarded_host","xff":"$http_x_forwarded_for","forwarded":"$http_forwarded","realIp":"$http_x_real_ip","ingress":"$http_x_buildcare_ingress"}'; }
        }'''
        cls.main = cls.base / "nginx.conf"
        cls.main.write_text("events {}\nhttp { include /etc/nginx/mime.types;\n" + mock + local + ingress + gateway + "\n}", encoding="utf-8")
        cls.docker_base = ["docker", "run", "--network", "none", "--add-host", "api:127.0.0.1",
                           "--mount", "type=bind,source=" + str(cls.base) + ",target=/review,readonly",
                           "--entrypoint", "nginx"]
        check = cls.run_command(cls.docker_base + ["--rm", IMAGE, "-t", "-c", "/review/nginx.conf"])
        if check.returncode:
            raise AssertionError("隔离 Nginx 配置检查失败，原始异常已隐藏")
        started = cls.run_command(cls.docker_base + ["-d", "--name", cls.container, IMAGE, "-c", "/review/nginx.conf", "-g", "daemon off;"])
        if started.returncode:
            raise AssertionError("无法启动隔离 Nginx")

    def request(self, port, path, *, authorized=True, host=HOST, method="GET", headers=(), data_file=None):
        args = ["docker", "exec", self.container, "curl", "--noproxy", "*", "-sS", "--path-as-is", "--max-time", "3",
                "-X", method, "-D", "-", "http://127.0.0.1:" + str(port) + path, "-H", "Host: " + host]
        if authorized:
            args.extend(["-H", "X-Buildcare-Ingress: " + self.token])
        for header in headers:
            args.extend(["-H", header])
        if data_file:
            args.extend(["-H", "Expect:", "--data-binary", "@/review/" + data_file])
        response = self.run_command(args)
        if response.returncode:
            return 0, {}, b""
        head, body = response.stdout.split(b"\r\n\r\n", 1)
        lines = head.decode("ascii").split("\r\n")
        parsed = dict((key.lower(), value) for line in lines[1:] if ": " in line for key, value in [line.split(": ", 1)])
        return int(lines[0].split()[1]), parsed, body

    def test_ingress_rejects_missing_wrong_and_repeated_credentials(self):
        self.assertEqual(self.request(8080, "/p0", authorized=False)[0], 404)
        self.assertEqual(self.request(8080, "/p0", authorized=False, headers=["X-Buildcare-Ingress: " + secrets.token_hex(32)])[0], 404)
        self.assertEqual(self.request(8080, "/p0", headers=["X-Buildcare-Ingress: repeated-fixture"])[0], 404)
        self.assertEqual(self.request(8080, "/p0", host="wrong.example")[0], 0)

    def test_public_health_rejects_each_segment_matrix_parameter_and_normalization(self):
        paths = ["/api/v1/health", "/api/v1/health?fixture=1", "/api/v1/health;x=1", "/api;x=1/v1/health",
                 "/api/v1;x=1/health", "/api;x=1/v1;y=2/health;z=3", "/api;/v1;/health;", "/api;a;b/v1;c;d/health;e;f",
                 "/api%3Bx=1/v1%3By=2/health%3Bz=3", "/api//v1//health", "/api/v1/x/../health", "/api/v1/health/",
                 "/api/v1/%68ealth", "/api/v1/health;jsessionid=fixture/anything"]
        for port in [8080, 8081]:
            for path in paths:
                with self.subTest(port=port, path=path):
                    self.assertEqual(self.request(port, path)[0], 404)
        self.assertEqual(self.request(80, "/api/v1/health")[0], 200)

    def test_scheme_host_and_client_forwarding_headers_are_overwritten(self):
        spoof = ["X-Forwarded-Proto: attacker", "X-Forwarded-Host: wrong.example", "X-Forwarded-For: 203.0.113.1",
                 "Forwarded: proto=attacker", "X-Real-IP: 203.0.113.2"]
        for port, protocol in [(80, "http"), (8080, "https"), (8081, "https")]:
            with self.subTest(port=port):
                status, _, body = self.request(port, "/api/v1/review-headers", headers=spoof)
                self.assertEqual(status, 200)
                self.assertEqual(json.loads(body), {"proto": protocol, "host": HOST, "xfh": HOST, "xff": "127.0.0.1",
                                                    "forwarded": "", "realIp": "", "ingress": ""})

    def test_only_exact_upload_part_route_accepts_two_mib_and_preserves_header_boundary(self):
        part = "/api/v1/file-uploads/00000000-0000-0000-0000-000000000001/parts/25"
        spoof = ["X-Forwarded-Proto: attacker", "X-Forwarded-Host: wrong.example", "X-Forwarded-For: 203.0.113.1", "Forwarded: proto=attacker", "X-Real-IP: 203.0.113.2"]
        for port, protocol in [(80, "http"), (8080, "https"), (8081, "https")]:
            with self.subTest(port=port):
                status, _, body = self.request(port, part, method="PUT", headers=spoof, data_file="part-exact.bin")
                self.assertEqual(status, 200)
                self.assertEqual(json.loads(body), {"proto": protocol, "host": HOST, "xfh": HOST, "xff": "127.0.0.1", "forwarded": "", "realIp": "", "ingress": ""})
                self.assertEqual(self.request(port, part, method="PUT", data_file="part-over.bin")[0], 413)
                for other in ("/api/v1/projects", part.replace("/25", "/26"), part.replace("000000000001", "invalid")):
                    self.assertEqual(self.request(port, other, method="PUT", data_file="part-exact.bin")[0], 413)

    def test_gateway_replaces_untrusted_ingress_header_with_private_include(self):
        status, _, body = self.request(8081, "/p0", authorized=False, headers=["X-Buildcare-Ingress: attacker"])
        self.assertEqual(status, 200)
        self.assertEqual(body, self.html)
        self.assertEqual(self.request(8081, "/p0", host="wrong.example")[0], 0)

    def test_html_api_and_hashed_assets_have_separate_cache_policy(self):
        for port in [80, 8080, 8081]:
            with self.subTest(port=port):
                self.assertEqual(self.request(port, "/p0")[1].get("cache-control"), "no-store")
                status, headers, body = self.request(port, "/api/v1/p0/status")
                self.assertEqual(status, 200)
                self.assertEqual(headers.get("cache-control"), "no-store")
                self.assertEqual(json.loads(body), {"capabilities": {"wecom": False, "wechat": False}})
                self.assertEqual(self.request(port, "/assets/test-a1b2c3.js")[1].get("cache-control"), "public, max-age=31536000, immutable")
                self.assertEqual(self.request(port, "/assets/missing.js")[0], 404)
                status, headers, _ = self.request(port, "/api/v1/p0/status/details")
                self.assertEqual(status, 401)
                self.assertEqual(headers.get("cache-control"), "no-store")

    def test_private_files_encoded_paths_and_public_matrix_variants_are_denied(self):
        paths = ["/.env", "/.private/ingress/proxy-token", "/%2eprivate/manifest.json", "/backups/private.sql", "/assets/../backups/private.sql",
                 "/src/main.ts", "/services/api", "/infra/compose.p0.yml", "/tools/dev", "/docs/handoff.md", "/node_modules/vue", "/package.json"]
        for port in [80, 8080, 8081]:
            for path in paths:
                with self.subTest(port=port, path=path):
                    self.assertEqual(self.request(port, path)[0], 404)
        for port in [8080, 8081]:
            for path in ["/backups;x=1/private.sql", "/src;matrix/main.ts", "/package.json;matrix", "/infra%3Bmatrix/compose.p0.yml"]:
                with self.subTest(port=port, path=path):
                    self.assertEqual(self.request(port, path)[0], 404)

    def test_verification_files_are_exact_bytes_no_store_and_read_only(self):
        for port in [80, 8080, 8081]:
            with self.subTest(port=port):
                status, headers, body = self.request(port, "/WW_verify_Test123.txt")
                self.assertEqual((status, body), (200, self.verification))
                self.assertEqual(headers.get("cache-control"), "no-store")
                self.assertEqual(headers.get("content-type"), "text/plain")
                self.assertEqual(headers.get("x-content-type-options"), "nosniff")
                self.assertEqual(self.request(port, "/WW_verify_Test123.txt", method="POST")[0], 403)
                self.assertEqual(self.request(port, "/MP_verify_Missing.txt")[0], 404)
                # 未声明的文件只能落到 H5；不得公开校验源目录中的私有内容。
                self.assertEqual(self.request(port, "/private.txt")[2], self.html)

    def test_authorization_query_is_absent_from_access_and_upstream_error_logs(self):
        sentinel = "INGRESS_TEST_CODE_STATE_" + uuid.uuid4().hex
        for port in [80, 8080, 8081]:
            self.request(port, "/api/v1/auth/wechat/callback?code=" + sentinel + "&state=" + sentinel)
            self.assertEqual(self.request(port, "/api/v1/review-disconnect?code=" + sentinel)[0], 502)
        logs = self.run_command(["docker", "logs", self.container])
        self.assertNotIn(sentinel.encode(), logs.stdout + logs.stderr)

    def test_missing_gateway_private_include_fails_closed(self):
        config = self.main.read_text(encoding="utf-8").replace("/review/ingress/gateway-header.conf", "/review/missing-private-header.conf")
        (self.base / "missing-include.conf").write_text(config, encoding="utf-8")
        check = self.run_command(["docker", "exec", self.container, "nginx", "-t", "-c", "/review/missing-include.conf"])
        self.assertNotEqual(check.returncode, 0)

    def test_single_file_bind_recreation_observes_atomic_replacement(self):
        # Windows Docker Desktop 可能立即可见；Linux bind 可能仍指向旧 inode。
        # 无论文件字节是否可见，实际 Nginx location 仍须显式重载/重建才生效。
        fixture = self.base / "bind-fixture.conf"
        fixture.write_bytes(b"old-fixture\n")
        container = "nux-buildcare-p0-bind-test-" + uuid.uuid4().hex[:12]
        def start():
            result = self.run_command(["docker", "run", "-d", "--name", container, "--network", "none", "--mount",
                                       "type=bind,source=" + str(fixture) + ",target=/bind-fixture.conf,readonly",
                                       "--entrypoint", "tail", IMAGE, "-f", "/dev/null"])
            self.assertEqual(result.returncode, 0)
        try:
            start()
            replacement = fixture.with_name("replacement.conf")
            replacement.write_bytes(b"new-fixture\n")
            os.replace(replacement, fixture)
            observed = self.run_command(["docker", "exec", container, "cat", "/bind-fixture.conf"])
            self.assertIn(observed.stdout, [b"old-fixture\n", b"new-fixture\n"])
            print("\n单文件挂载原子替换立即可见：" + str(observed.stdout == b"new-fixture\n"))
            self.run_command(["docker", "rm", "-f", container])
            start()
            recreated = self.run_command(["docker", "exec", container, "cat", "/bind-fixture.conf"])
            self.assertEqual(recreated.stdout, b"new-fixture\n")
        finally:
            self.run_command(["docker", "rm", "-f", container])


if __name__ == "__main__":
    unittest.main()
