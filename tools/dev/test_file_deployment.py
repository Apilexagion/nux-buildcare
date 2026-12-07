"""仅渲染公开临时配置，验证文件使用独立Linux卷；不创建部署资源。"""
from pathlib import Path
import json
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).absolute().parents[2]


class FileDeploymentTests(unittest.TestCase):
    def test_readonly_nonroot_api_has_own_writable_named_volume_without_host_publish_changes(self):
        with tempfile.TemporaryDirectory(prefix="buildcare-file-compose-") as temporary:
            base = Path(temporary)
            (base / "infra").mkdir()
            (base / ".private").mkdir()
            compose = base / "infra/compose.p0.yml"
            compose.write_bytes((ROOT / "infra/compose.p0.yml").read_bytes())
            (base / ".private/api.env").write_text("MYSQL_PASSWORD=public-api-fixture-only\n", encoding="utf-8")
            environment = base / "fixture.env"
            environment.write_text("MYSQL_ROOT_PASSWORD=public-root-fixture-only\nMYSQL_PASSWORD=public-db-fixture-only\n", encoding="utf-8")
            result = subprocess.run(["docker", "compose", "--env-file", str(environment), "-f", str(compose), "config", "--format", "json"],
                                    cwd=base, env=dict(os.environ, MYSQL_ROOT_PASSWORD="public-root-fixture-only", MYSQL_PASSWORD="public-db-fixture-only"),
                                    capture_output=True, timeout=30)
            self.assertEqual(result.returncode, 0, "公开fixture的Compose渲染失败；未启动服务")
            config = json.loads(result.stdout)
            api = config["services"]["api"]
            self.assertTrue(api["read_only"])
            self.assertEqual(api["environment"]["FILES_STORAGE_ROOT"], "/var/lib/buildcare/files")
            volume, = api["volumes"]
            self.assertEqual((volume["type"], volume["source"], volume["target"]), ("volume", "file-data", "/var/lib/buildcare/files"))
            self.assertFalse(volume.get("read_only", False))
            self.assertNotEqual(volume["source"], config["services"]["mysql"]["volumes"][0]["source"])
            self.assertEqual(config["volumes"]["file-data"]["name"], "nux-buildcare-p0_file-data")
            self.assertEqual([(item["host_ip"], str(item["published"])) for item in api["ports"]], [("127.0.0.1", "18180")])
            self.assertNotIn("ports", config["services"]["mysql"])
        dockerfile = (ROOT / "infra/Dockerfile.api-local").read_text(encoding="utf-8-sig")
        self.assertIn("USER buildcare", dockerfile)
        self.assertIn("chown buildcare:buildcare /var/lib/buildcare/files", dockerfile)


if __name__ == "__main__":
    unittest.main()
