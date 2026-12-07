from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import prepare_database_access as access
from prepare_env import ConfigurationError, prepare as prepare_environment


class DatabaseAccessTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="buildcare-db-access-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / "infra/mysql").mkdir(parents=True)
        (self.root / "infra/mysql/runtime-grants.sql").write_text("GRANT SELECT ON nux_buildcare.p0_users TO 'buildcare_runtime'@'%';\n", encoding="utf-8")
        (self.root / ".env").write_text("MYSQL_ROOT_PASSWORD='fixture-root-secret'\nMYSQL_PASSWORD='old-user-secret'\nWECOM_SECRET='unrelated-fixture'\n", encoding="utf-8")

    def test_migration_has_only_database_keys_and_preserves_original(self):
        before = (self.root / ".env").read_bytes()
        result = access.prepare("migration", self.root)
        self.assertFalse(result["executed"])
        self.assertEqual(before, (self.root / ".env").read_bytes())
        text = Path(result["envFile"]).read_text()
        self.assertIn("MYSQL_USERNAME=root\n", text)
        self.assertIn("MYSQL_PASSWORD=fixture-root-secret\n", text)
        self.assertNotIn("WECOM", text)
        self.assertNotIn("old-user-secret", text)
        self.assertNotIn("fixture-root-secret", json.dumps(result))

    def test_runtime_generates_new_credentials_without_reading_env_or_overwriting(self):
        (self.root / ".env").unlink()
        first = access.prepare("runtime", self.root)
        second = access.prepare("runtime", self.root)
        self.assertNotEqual(first["envFile"], second["envFile"])
        text = Path(first["envFile"]).read_text()
        self.assertIn("SPRING_FLYWAY_ENABLED=false", text)
        password = next(line.split("=", 1)[1] for line in text.splitlines() if line.startswith("API_MYSQL_PASSWORD="))
        self.assertRegex(password, r"^[0-9a-f]{64}$")
        sql = Path(first["sqlFile"]).read_text()
        self.assertIn("CREATE USER 'buildcare_runtime'@'%' IDENTIFIED BY '" + password + "'", sql)
        self.assertNotIn("IF NOT EXISTS", sql)
        self.assertNotIn(password, json.dumps(first))

    def test_missing_root_password_fails_before_private_output(self):
        (self.root / ".env").write_text("MYSQL_PASSWORD='fixture'\n", encoding="utf-8")
        with self.assertRaises(ConfigurationError): access.prepare("migration", self.root)
        self.assertFalse((self.root / ".private").exists())

    def test_multiline_password_rejected_without_output(self):
        (self.root / ".env").write_text("MYSQL_ROOT_PASSWORD='fixture\ninvalid'\n", encoding="utf-8")
        with self.assertRaises(ConfigurationError): access.prepare("migration", self.root)
        self.assertFalse((self.root / ".private").exists())

    def test_acl_failure_happens_before_sensitive_write(self):
        with patch.object(access, "create_private_directory", side_effect=access.BackupPathError("ACL拒绝")):
            with self.assertRaises(access.BackupPathError): access.prepare("migration", self.root)
        self.assertEqual([], list((self.root / ".private").rglob("*.env")))

    def test_hardlink_input_rejected(self):
        linked = self.root / ".source"
        linked.hardlink_to(self.root / ".env")
        with self.assertRaises(access.BackupPathError): access.prepare("migration", self.root)

    def test_prepare_environment_defaults_flyway_without_overriding_explicit_false(self):
        (self.root / ".env.example").write_text("MYSQL_ROOT_PASSWORD=\nMYSQL_PASSWORD=\n", encoding="utf-8")
        prepare_environment(self.root)
        self.assertIn("SPRING_FLYWAY_ENABLED='true'", (self.root / ".private/api.env").read_text())
        with (self.root / ".env").open("a", encoding="utf-8") as output: output.write("SPRING_FLYWAY_ENABLED=false\n")
        prepare_environment(self.root)
        self.assertIn("SPRING_FLYWAY_ENABLED='false'", (self.root / ".private/api.env").read_text())

    def test_runtime_override_does_not_change_mysql_initial_or_backup_credentials(self):
        (self.root / ".env.example").write_text("MYSQL_ROOT_PASSWORD=\nMYSQL_PASSWORD=\n", encoding="utf-8")
        with (self.root / ".env").open("a", encoding="utf-8") as output:
            output.write("API_MYSQL_USERNAME=buildcare_runtime\nAPI_MYSQL_PASSWORD=runtime-fixture\nSPRING_FLYWAY_ENABLED=false\nP0_ENVIRONMENT=development\nSESSION_COOKIE_SECURE=false\n")
        before = (self.root / ".env").read_bytes()
        prepare_environment(self.root)
        self.assertEqual(before, (self.root / ".env").read_bytes())
        api = (self.root / ".private/api.env").read_text()
        self.assertIn("MYSQL_USERNAME='buildcare_runtime'", api)
        self.assertIn("MYSQL_PASSWORD='runtime-fixture'", api)
        self.assertNotIn("old-user-secret", api)
        self.assertNotIn("fixture-root-secret", api)
        self.assertIn("TEST_DB_PASSWORD=old-user-secret", (self.root / ".private/test.env").read_text())

    def test_incomplete_runtime_override_does_not_write_api_environment(self):
        (self.root / ".env.example").write_text("", encoding="utf-8")
        with (self.root / ".env").open("a", encoding="utf-8") as output: output.write("API_MYSQL_USERNAME=buildcare_runtime\n")
        with self.assertRaises(ConfigurationError): prepare_environment(self.root)
        self.assertFalse((self.root / ".private/api.env").exists())


if __name__ == "__main__": unittest.main()
