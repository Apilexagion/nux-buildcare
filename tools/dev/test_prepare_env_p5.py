"""P5环境白名单专项；仅在专用临时目录使用虚构配置，不读仓库真实env。"""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import prepare_env as prepare


P5_DEFAULTS = {
    "ARCHIVE_ENQUEUE_ENABLED": "false", "NAS_HISTORY_ENABLED": "false", "NAS_ARCHIVE_ENABLED": "false", "NAS_CLEANUP_ENABLED": "false",
    "NAS_ARCHIVE_ROOT": "", "NAS_ARCHIVE_MOUNT": "", "NAS_ARCHIVE_SOURCE": "", "NAS_ARCHIVE_FS": "", "NAS_ARCHIVE_IDENTITY": "",
    "NAS_ARCHIVE_BATCH": "20", "NAS_ARCHIVE_RECONCILE_PAGES": "5", "NAS_ARCHIVE_LEASE_SECONDS": "900", "NAS_ARCHIVE_CYCLE_SECONDS": "240",
    "NOTIFICATIONS_ENABLED": "false", "NOTIFICATIONS_DAILY_ENABLED": "false", "NOTIFICATIONS_BATCH_SIZE": "5", "NOTIFICATIONS_MAX_ATTEMPTS": "3",
}


class PrepareP5EnvironmentTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="buildcare-p5-config-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.env = self.root / ".env"
        self.example = self.root / ".env.example"
        self.example.write_text("", encoding="utf-8")
        self.env.write_text("# fixture retained\nMYSQL_ROOT_PASSWORD=fixture-root-only\nMYSQL_PASSWORD=fixture-test-only\n", encoding="utf-8")

    def api(self):
        return prepare.read_env(self.root / ".private/api.env")

    def test_p5_api_whitelist_has_exact_reviewed_fields_and_disabled_defaults(self):
        self.assertEqual(len(prepare.API_KEYS), len(set(prepare.API_KEYS)))
        self.assertEqual({key: prepare.API_DEFAULTS.get(key) for key in P5_DEFAULTS}, P5_DEFAULTS)
        prepare.prepare(self.root)
        api = self.api()
        self.assertEqual(set(api), set(prepare.API_KEYS))
        self.assertEqual({key: api[key] for key in P5_DEFAULTS}, P5_DEFAULTS)
        self.assertEqual(
            {key for key in api if key.startswith(("NAS_", "ARCHIVE_", "NOTIFICATIONS_"))},
            set(P5_DEFAULTS),
        )

    def test_example_cannot_implicitly_enable_p5_actions(self):
        self.example.write_text("".join(f"{key}=true\n" for key in prepare.API_OPT_IN_KEYS), encoding="utf-8")
        prepare.prepare(self.root)
        current, api = prepare.read_env(self.env), self.api()
        for key in prepare.API_OPT_IN_KEYS:
            with self.subTest(key=key):
                self.assertEqual(current[key], "false")
                self.assertEqual(api[key], "false")

    def test_explicit_p5_values_remain_local_and_api_never_enables_worker_or_cleanup(self):
        explicit = {
            "ARCHIVE_ENQUEUE_ENABLED": "true", "NAS_HISTORY_ENABLED": "true",
            "NAS_ARCHIVE_ENABLED": "true", "NAS_CLEANUP_ENABLED": "true",
            "NAS_ARCHIVE_ROOT": "/fixture/mount/archive", "NAS_ARCHIVE_MOUNT": "/fixture/mount",
            "NAS_ARCHIVE_SOURCE": "fixture.invalid:/project", "NAS_ARCHIVE_FS": "nfs4",
            "NAS_ARCHIVE_IDENTITY": "00000000-0000-0000-0000-000000000001",
            "NAS_ARCHIVE_BATCH": "7", "NAS_ARCHIVE_RECONCILE_PAGES": "2",
            "NAS_ARCHIVE_LEASE_SECONDS": "600", "NAS_ARCHIVE_CYCLE_SECONDS": "120",
            "NOTIFICATIONS_ENABLED": "true", "NOTIFICATIONS_DAILY_ENABLED": "true",
            "NOTIFICATIONS_BATCH_SIZE": "2", "NOTIFICATIONS_MAX_ATTEMPTS": "4",
            "P0_ENVIRONMENT": "development", "SESSION_COOKIE_SECURE": "false",
        }
        with self.env.open("a", encoding="utf-8") as output:
            output.write("".join(f"{key}={prepare.quote_value(value)} # fixture\n" for key, value in explicit.items()))
        before = self.env.read_bytes()
        captured = StringIO()
        with redirect_stdout(captured), redirect_stderr(captured):
            prepare.prepare(self.root)
            first_api = (self.root / ".private/api.env").read_bytes()
            prepare.prepare(self.root)
        self.assertEqual(self.env.read_bytes(), before)
        self.assertEqual((self.root / ".private/api.env").read_bytes(), first_api)
        api = self.api()
        for key, value in explicit.items():
            with self.subTest(key=key):
                self.assertEqual(api[key], "false" if key in {"NAS_ARCHIVE_ENABLED", "NAS_CLEANUP_ENABLED"} else value)
        self.assertEqual(captured.getvalue(), "")

    def test_worker_environment_is_not_read_or_exported_and_tests_keep_only_database_keys(self):
        worker = self.root / "worker-only.env"
        worker.write_bytes(b"\xff\x00not-a-readable-dotenv")
        worker_keys = {
            "ARCHIVE_WORKER_ENV_FILE": str(worker), "ARCHIVE_WORKER_JAR": "/fixture/worker-secret-path.jar",
            "ARCHIVE_WORKER_JAR_SHA256": "fixture-worker-hash-only", "ARCHIVE_WORKER_DB_PASSWORD": "fixture-worker-secret-only",
            "ARCHIVE_WORKER_IMAGE": "fixture.invalid/worker", "ARCHIVE_WORKER_NETWORK": "fixture-only-network",
        }
        with self.env.open("a", encoding="utf-8") as output:
            output.write("".join(f"{key}={prepare.quote_value(value)}\n" for key, value in worker_keys.items()))
        original = self.env.read_bytes()
        loaded = []
        original_load = prepare.EnvDocument.load
        def fixture_load(path):
            self.assertIn(path, {self.env, self.example})
            loaded.append(path)
            return original_load(path)
        with patch.object(prepare.EnvDocument, "load", side_effect=fixture_load):
            prepare.prepare(self.root)
        self.assertEqual(set(loaded), {self.env, self.example})
        self.assertTrue(self.env.read_bytes().startswith(original))
        api = self.api()
        self.assertTrue(set(worker_keys).isdisjoint(api))
        api_text = (self.root / ".private/api.env").read_text(encoding="utf-8")
        for value in worker_keys.values():
            self.assertNotIn(value, api_text)
        test_text = (self.root / ".private/test.env").read_text(encoding="utf-8")
        test = dict(line.split("=", 1) for line in test_text.splitlines())
        self.assertEqual(set(test), {"TEST_DB_URL", "TEST_DB_USERNAME", "TEST_DB_PASSWORD"})
        self.assertEqual(test["TEST_DB_PASSWORD"], "fixture-test-only")
        self.assertNotIn("fixture-worker", test_text)
        self.assertNotIn("NOTIFICATIONS", test_text)
        self.assertNotIn("NAS_", test_text)


if __name__ == "__main__":
    unittest.main()
