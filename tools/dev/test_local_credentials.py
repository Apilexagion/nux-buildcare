"""本机配置工具测试：仅在临时目录使用虚构凭证，不读取仓库真实 .env。"""
from __future__ import annotations

import getpass
from contextlib import redirect_stderr
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import warnings

DIRECTORY = Path(__file__).parent
sys.path.insert(0, str(DIRECTORY))
import prepare_env as prepare
import configure_local as configure


class LocalCredentialsTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="buildcare-config-test-")
        self.root = Path(self.temp.name).absolute()
        self.env = self.root / ".env"
        self.example = self.root / ".env.example"
        self.example.write_text("MYSQL_ROOT_PASSWORD=\nMYSQL_PASSWORD=\nP0_ENVIRONMENT=development\nSESSION_COOKIE_SECURE=false\nWECOM_AGENT_ID=\n", encoding="utf-8")

    def tearDown(self):
        self.assertTrue(self.root.name.startswith("buildcare-config-test-"))
        self.temp.cleanup()

    def values(self, name=".env"):
        return prepare.read_env(self.root / name)

    def configure(self, group, answers, secret="test-secret-only"):
        messages, prompts, secret_prompts = [], [], []
        iterator = iter(answers)
        def ordinary(prompt): prompts.append(prompt); return next(iterator)
        def hidden(prompt): secret_prompts.append(prompt); return secret
        changed = configure.configure(self.root, [group], input_fn=ordinary, secret_fn=hidden, output_fn=messages.append)
        return changed, "\n".join(messages + prompts + secret_prompts)

    def test_prepare_is_idempotent_preserves_existing_passwords_and_comments_and_bom(self):
        original = b"\xef\xbb\xbf# keep header\r\nMYSQL_ROOT_PASSWORD='existing-root' # root comment\r\nMYSQL_PASSWORD='existing-user'\r\nUNKNOWN_KEY='unknown $ value' # retain\r\n"
        self.env.write_bytes(original)
        prepare.prepare(self.root)
        result = self.env.read_bytes()
        self.assertTrue(result.startswith(original))
        self.assertEqual(self.values()["MYSQL_PASSWORD"], "existing-user")
        self.assertEqual(self.values()["MYSQL_ROOT_PASSWORD"], "existing-root")
        prepare.prepare(self.root)
        self.assertEqual(self.env.read_bytes(), result)

    def test_missing_or_empty_passwords_are_randomly_initialized_once(self):
        self.env.write_text("# retain\nMYSQL_PASSWORD=\nMYSQL_ROOT_PASSWORD=\n", encoding="utf-8")
        prepare.prepare(self.root)
        first = self.values()
        for key in prepare.PASSWORD_KEYS:
            self.assertRegex(first[key], r"^[0-9a-f]{64}$")
        self.assertNotEqual(first["MYSQL_PASSWORD"], first["MYSQL_ROOT_PASSWORD"])
        self.assertEqual(self.env.read_text(encoding="utf-8").count("MYSQL_PASSWORD="), 1)
        prepare.prepare(self.root)
        self.assertEqual(first, self.values())

    def test_prepare_never_enables_production_or_secure_cookie_from_example(self):
        self.example.write_text("P0_ENVIRONMENT=production\nSESSION_COOKIE_SECURE=true\n", encoding="utf-8")
        prepare.prepare(self.root)
        self.assertEqual(self.values()["P0_ENVIRONMENT"], "development")
        self.assertEqual(self.values()["SESSION_COOKIE_SECURE"], "false")
        self.env.write_text("MYSQL_PASSWORD=preserved\nMYSQL_ROOT_PASSWORD=preserved-root\nP0_ENVIRONMENT=production\nSESSION_COOKIE_SECURE=true\n", encoding="utf-8")
        original = self.env.read_bytes()
        prepare.prepare(self.root)
        self.assertEqual(self.env.read_bytes(), original)

    def test_api_whitelist_and_test_credentials_are_isolated(self):
        self.env.write_text("MYSQL_ROOT_PASSWORD=never-in-containers\nMYSQL_PASSWORD=test-db-only\nWECOM_SECRET=api-only-secret\nWECHAT_APP_SECRET=api-only-wechat\nWECOM_WEDRIVE_SECRET=probe-only-secret\nWEDRIVE_DOWNLOAD_HOSTS=probe-only-host\nUNKNOWN_SECRET=never-export\n", encoding="utf-8")
        prepare.prepare(self.root)
        api = self.values(".private/api.env")
        test_lines = (self.root / ".private/test.env").read_text(encoding="utf-8").splitlines()
        test = dict(line.split("=", 1) for line in test_lines)
        self.assertEqual(set(api), set(prepare.API_KEYS))
        self.assertNotIn("MYSQL_ROOT_PASSWORD", api)
        self.assertNotIn("TEST_DB_PASSWORD", api)
        self.assertEqual(api["WECOM_WEDRIVE_SECRET"], "probe-only-secret")
        self.assertEqual(api["WEDRIVE_ENABLED"], "false")
        self.assertEqual(api["FILES_STORAGE_ROOT"], "/var/lib/buildcare/files")
        self.assertEqual(api["FILES_WORKER_ENABLED"], "true")
        self.assertEqual(api["FILES_MAX_PIXELS"], "20000000")
        self.assertNotIn("UNKNOWN_SECRET", api)
        self.assertEqual(set(test), {"TEST_DB_URL", "TEST_DB_USERNAME", "TEST_DB_PASSWORD"})
        self.assertEqual(test["TEST_DB_PASSWORD"], "test-db-only")
        self.assertIn("/nux_buildcare_test?", test["TEST_DB_URL"])
        self.assertNotIn("api-only", "\n".join(test_lines))
        self.assertNotIn("never-in-containers", "\n".join(test_lines))

    def test_selected_group_preserves_unknown_lines_db_passwords_and_production_flags(self):
        original = "# original\r\nMYSQL_PASSWORD='keep user pass' # database\r\nMYSQL_ROOT_PASSWORD='keep root pass'\r\nUNKNOWN=a=b # unknown comment\r\nP0_ENVIRONMENT=development\r\nSESSION_COOKIE_SECURE=false\r\nWECOM_CORP_ID=old-corp # inline\r\nWECOM_AGENT_ID=\r\nWECOM_SECRET=\r\n"
        self.env.write_bytes(b"\xef\xbb\xbf" + original.encode())
        changed, output = self.configure("wecom", ["new-corp", "", "", "yes"])
        self.assertTrue(changed)
        values = self.values()
        self.assertEqual(values["WECOM_AGENT_ID"], "1000025")
        self.assertEqual(values["WECOM_SECRET"], "test-secret-only")
        self.assertEqual(values["MYSQL_PASSWORD"], "keep user pass")
        self.assertEqual(values["MYSQL_ROOT_PASSWORD"], "keep root pass")
        self.assertEqual(values["P0_ENVIRONMENT"], "development")
        self.assertEqual(values["SESSION_COOKIE_SECURE"], "false")
        written = self.env.read_bytes()
        self.assertTrue(written.startswith(b"\xef\xbb\xbf"))
        self.assertIn(b"UNKNOWN=a=b # unknown comment\r\n", written)
        self.assertIn(b"MYSQL_PASSWORD='keep user pass' # database\r\n", written)
        self.assertIn(b"WECOM_CORP_ID='new-corp' # inline\r\n", written)
        self.assertNotIn("test-secret-only", output)
        self.assertNotIn("keep user pass", output)
        self.assertNotIn("new-corp", output)

    def test_existing_agent_id_is_preserved_without_suggestion(self):
        self.env.write_text("WECOM_CORP_ID=existing\nWECOM_AGENT_ID=existing-id\nWECOM_SECRET=existing-secret\nP0_BOOTSTRAP_SUPERADMIN_USER_ID=existing-admin\n", encoding="utf-8")
        original = self.env.read_bytes()
        changed, output = self.configure("wecom", ["", "", ""], secret="")
        self.assertFalse(changed)
        self.assertEqual(self.env.read_bytes(), original)
        self.assertNotIn("1000025", output)
        self.assertNotIn("existing-secret", output)

    def test_cancellation_and_newline_injection_never_write(self):
        self.env.write_text("MYSQL_PASSWORD=keep\n", encoding="utf-8")
        original = self.env.read_bytes()
        changed, _ = self.configure("wechat", ["app", "no"])
        self.assertFalse(changed)
        self.assertEqual(self.env.read_bytes(), original)
        with self.assertRaises(prepare.ConfigurationError):
            self.configure("wechat", ["app"], secret="bad\nMYSQL_PASSWORD=replaced")
        self.assertEqual(self.env.read_bytes(), original)

    def test_group_must_be_explicit_and_cannot_edit_database_or_security_modes(self):
        for groups in ([], ["mysql"], ["production"], ["wecom", "wecom"]):
            with self.assertRaises(prepare.ConfigurationError): configure.configure(self.root, groups)
        editable = {field[0] for _, fields in configure.GROUPS.values() for field in fields}
        self.assertTrue(prepare.PASSWORD_KEYS.isdisjoint(editable))
        self.assertNotIn("P0_ENVIRONMENT", editable)
        self.assertNotIn("SESSION_COOKIE_SECURE", editable)
        self.assertFalse(self.env.exists())

    def test_getpass_refuses_visible_input_fallback(self):
        def fallback(prompt):
            warnings.warn("unable to hide input", getpass.GetPassWarning)
            raise AssertionError("不得继续可见输入")
        with patch.object(configure.getpass, "getpass", side_effect=fallback):
            with self.assertRaises(prepare.ConfigurationError): configure.hidden_input("secret:")

    def test_invalid_cli_arguments_never_echo_accidentally_supplied_secret(self):
        output = io.StringIO()
        with patch.object(sys, "argv", ["configure_local.py", "--secret", "accidental-secret-only"]), redirect_stderr(output):
            with self.assertRaises(SystemExit): configure.main()
        self.assertNotIn("accidental-secret-only", output.getvalue())

    def test_literal_secrets_round_trip_without_interpolation_or_escaping_changes(self):
        values = ["test$literal#hash", r"test\path", r"\\fixture\folder", "test'quote", 'test"double', "space value", "end\\", "mix$'\\end"]
        for value in values:
            with self.subTest(case=values.index(value)):
                self.assertEqual(prepare.split_value(prepare.quote_value(value))[0], value)
        document = prepare.EnvDocument("WECOM_SECRET= # preserve empty comment\n")
        self.assertEqual(document.values()["WECOM_SECRET"], "")
        document.update({"WECOM_SECRET": "new"})
        self.assertIn("# preserve empty comment", document.text)
        self.assertEqual(document.values()["WECOM_SECRET"], "new")

    def test_concurrent_unknown_edits_are_kept_and_selected_field_conflicts_abort(self):
        self.env.write_text("WECHAT_APP_ID=old\nMYSQL_PASSWORD=keep\n", encoding="utf-8")
        def inputs(prompt):
            if "写入" in prompt:
                self.env.write_text(self.env.read_text(encoding="utf-8") + "# concurrent comment\nUNKNOWN=added\n", encoding="utf-8")
                return "yes"
            return "new"
        configure.configure(self.root, ["wechat"], input_fn=inputs, secret_fn=lambda _: "secret", output_fn=lambda _: None)
        self.assertIn("# concurrent comment\nUNKNOWN=added\n", self.env.read_text(encoding="utf-8"))
        def conflict(prompt):
            if "写入" in prompt:
                self.env.write_text(self.env.read_text(encoding="utf-8").replace("WECHAT_APP_ID='new'", "WECHAT_APP_ID='another'"), encoding="utf-8")
                return "yes"
            return "third"
        with self.assertRaises(prepare.ConfigurationError):
            configure.configure(self.root, ["wechat"], input_fn=conflict, secret_fn=lambda _: "secret", output_fn=lambda _: None)
        self.assertEqual(self.values()["WECHAT_APP_ID"], "another")

    def test_maven_script_is_bom_utf8_and_never_passes_api_env_to_build(self):
        raw = (DIRECTORY / "maven.ps1").read_bytes()
        self.assertTrue(raw.startswith(b"\xef\xbb\xbf"))
        text = raw.decode("utf-8-sig")
        self.assertNotIn(".private/api.env", text)
        self.assertNotIn(".private/test.env", text)
        self.assertNotIn("prepare_env", text)
        self.assertNotIn("nux-buildcare-p0_default", text)
        self.assertNotIn("--env-file", text)
        integration = text.split("if ($Integration) {", 1)[1].split("\n  }", 1)[0]
        self.assertIn("'tools/dev/ci_api.py', '--local'", integration)
        self.assertIn("& python @testArguments", integration)
        self.assertIn("if ($LASTEXITCODE -ne 0)", integration)
        self.assertIn("return", integration)

    def test_safe_path_allows_plain_new_output_and_rejects_escape_directory_or_network(self):
        prepare.safe_path(self.root / "new-private" / "api.env")
        prepare.safe_path(self.example)
        directory = self.root / "directory.env"
        directory.mkdir()
        for invalid in [directory, self.root / ".." / "escaped.env", Path(r"\\fixture.invalid\share\api.env")]:
            with self.subTest(case=invalid.name):
                with self.assertRaises(prepare.ConfigurationError): prepare.safe_path(invalid)
        ordinary_file = self.root / "not-directory"
        ordinary_file.write_text("fixture", encoding="utf-8")
        with self.assertRaises(prepare.ConfigurationError): prepare.safe_path(ordinary_file / "api.env")

    def test_hardlinked_configuration_is_never_read_or_replaced(self):
        original = self.root / "original.env"
        original.write_bytes(b"MYSQL_PASSWORD=fixture-only\n")
        os.link(original, self.env)
        for operation in [lambda: prepare.EnvDocument.load(self.env), lambda: prepare.atomic_private_write(self.env, b"changed")]:
            with self.assertRaises(prepare.ConfigurationError): operation()
        self.assertEqual(original.read_bytes(), b"MYSQL_PASSWORD=fixture-only\n")
        self.assertEqual(self.env.stat().st_nlink, 2)

    def test_reparse_metadata_is_rejected_on_final_file_and_existing_ancestor(self):
        private = self.root / "private"
        private.mkdir()
        output = private / "api.env"
        output.write_bytes(b"fixture-only")
        original_lstat = Path.lstat
        for marked in (private, output):
            def marked_lstat(path, *, _marked=marked):
                info = original_lstat(path)
                return SimpleNamespace(st_mode=info.st_mode, st_nlink=info.st_nlink, st_file_attributes=0x400) if path == _marked else info
            with self.subTest(case=marked.name), patch.object(Path, "lstat", marked_lstat):
                with self.assertRaises(prepare.ConfigurationError): prepare.safe_path(output)
        self.assertEqual(output.read_bytes(), b"fixture-only")

    def test_symbolic_link_file_and_ancestor_are_rejected_before_read_or_write(self):
        target = self.root / "target"
        target.mkdir()
        original = target / "original.env"
        original.write_bytes(b"fixture-only")
        alias = self.root / "alias"
        try:
            alias.symlink_to(target, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("当前账户无法创建符号链接；reparse元数据和真实junction另有覆盖")
        try:
            with self.assertRaises(prepare.ConfigurationError): prepare.EnvDocument.load(alias / "original.env")
            with self.assertRaises(prepare.ConfigurationError): prepare.atomic_private_write(alias / "new.env", b"changed")
            self.env.symlink_to(original)
            with self.assertRaises(prepare.ConfigurationError): prepare.EnvDocument.load(self.env)
            self.assertEqual(original.read_bytes(), b"fixture-only")
            self.assertFalse((target / "new.env").exists())
        finally:
            if self.env.is_symlink(): self.env.unlink()
            alias.unlink()

    @unittest.skipUnless(os.name == "nt", "真实NTFS junction仅Windows运行")
    def test_real_windows_junction_ancestor_cannot_redirect_configuration(self):
        target = self.root / "junction-target"
        target.mkdir()
        (target / "api.env").write_bytes(b"fixture-only")
        alias = self.root / "junction-alias"
        created = subprocess.run(["cmd", "/d", "/c", "mklink", "/J", str(alias), str(target)], capture_output=True)
        self.assertEqual(created.returncode, 0, "仅临时目录junction创建失败；未输出系统命令原文")
        try:
            self.assertTrue(alias.lstat().st_file_attributes & 0x400)
            with self.assertRaises(prepare.ConfigurationError): prepare.EnvDocument.load(alias / "api.env")
            with self.assertRaises(prepare.ConfigurationError): prepare.atomic_private_write(alias / "new.env", b"changed")
            self.assertEqual((target / "api.env").read_bytes(), b"fixture-only")
            self.assertFalse((target / "new.env").exists())
        finally:
            alias.rmdir()  # 只移除本测试junction，不递归访问目标。


if __name__ == "__main__":
    unittest.main()
