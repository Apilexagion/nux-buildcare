"""仅临时目录、虚构密钥和命令替身；不读取实际 .ssh/.private，不连接或授权远端。"""
from __future__ import annotations

import base64
from contextlib import ExitStack
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import prepare_ssh as ssh


class SshPreparationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="buildcare-ssh-test-")
        self.directory = Path(self.temp.name).absolute()
        self.root = self.directory / "project"
        self.profile = self.directory / "profile"
        self.root.mkdir()
        self.profile.mkdir()
        self.base = self.profile / ".ssh" / "nux-buildcare"
        self.base.mkdir(parents=True)
        self.key = self.base / "id_ed25519"
        self.pub = self.base / "id_ed25519.pub"
        self.private = self.root / ".private" / "ssh"
        self.private.mkdir(parents=True)
        self.state = self.private / "connection.json"
        self.key.write_bytes(b"fixture-only-no-real-private-key")
        blob = b"\x00\x00\x00\x0bssh-ed25519\x00\x00\x00\x20" + bytes(range(32))
        self.pub.write_text("ssh-ed25519 " + base64.b64encode(blob).decode() + " fixture-only\n", encoding="ascii")
        self.junctions = []

    def tearDown(self):
        for junction in self.junctions:
            self.assertTrue(junction.is_relative_to(self.directory))
            junction.rmdir()  # 删除重解析点本身，不递归进入其目标。
        self.assertTrue(self.directory.name.startswith("buildcare-ssh-test-"))
        self.temp.cleanup()

    def mocked(self, **kwargs):
        stack = ExitStack()
        self.addCleanup(stack.close)
        acl = stack.enter_context(patch.object(ssh, "powershell", side_effect=kwargs.get("acl", ["", '{"protected":true,"allowedSids":["fixture-user","S-1-5-18"]}'])))
        command = stack.enter_context(patch.object(ssh.subprocess, "run", side_effect=kwargs.get("command")))
        fingerprint = stack.enter_context(patch.object(ssh.subprocess, "check_output", return_value="256 SHA256:fixture-only fixture-only (ED25519)\n"))
        return acl, command, fingerprint

    def junction(self, link, target):
        if os.name != "nt":
            self.skipTest("Windows junction 专项")
        subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-Command", "New-Item -ItemType Junction -Path $env:BUILDCARE_TEST_LINK -Target $env:BUILDCARE_TEST_TARGET | Out-Null"], env=dict(os.environ, BUILDCARE_TEST_LINK=str(link), BUILDCARE_TEST_TARGET=str(target)), check=True, capture_output=True)
        self.junctions.append(link)

    def test_reuses_existing_key_without_reading_private_content_or_generating_script(self):
        original = self.key.read_bytes()
        original_mtime = self.key.stat().st_mtime_ns
        acl, command, fingerprint = self.mocked()
        read_text, read_bytes = Path.read_text, Path.read_bytes
        def guarded_text(path, *args, **kwargs):
            if path == self.key:
                self.fail("不得读取私钥")
            return read_text(path, *args, **kwargs)
        def guarded_bytes(path, *args, **kwargs):
            if path == self.key:
                self.fail("不得读取私钥")
            return read_bytes(path, *args, **kwargs)
        with patch.object(Path, "read_text", guarded_text), patch.object(Path, "read_bytes", guarded_bytes):
            result = ssh.prepare(self.root, self.profile)
        self.assertEqual(self.key.read_bytes(), original)
        self.assertEqual(self.key.stat().st_mtime_ns, original_mtime)
        self.assertEqual(acl.call_count, 2)
        command.assert_not_called()
        self.assertEqual(fingerprint.call_args[0][0][2], str(self.pub))
        self.assertEqual(result["status"], "LOCAL_KEY_READY_REMOTE_UNVERIFIED")
        self.assertEqual(result["targetOperatingSystem"], "Windows")
        self.assertIsNone(result["authorizationScript"])
        self.assertFalse((self.private / "authorize-buildcare-key.sh").exists())

    def test_preserves_old_linux_script_and_marks_previous_connection_unverified_idempotently(self):
        script = self.private / "authorize-buildcare-key.sh"
        script.write_text("fixture old script -- do not execute\n", encoding="utf-8")
        original = script.read_bytes()
        self.state.write_text(json.dumps({"authorizationScript": str(script), "status": "AWAITING_CONSOLE_AUTHORIZATION", "username": "fixture-user", "port": 22}), encoding="utf-8")
        self.mocked(acl=["", "{}", "", "{}"])
        first = ssh.prepare(self.root, self.profile)
        second = ssh.prepare(self.root, self.profile)
        self.assertEqual(first, second)
        self.assertEqual(script.read_bytes(), original)
        self.assertEqual(second["legacyAuthorizationScript"]["status"], "HISTORICAL_LINUX_NOT_APPLICABLE_DO_NOT_EXECUTE")
        self.assertEqual(second["previousConnectionMetadataUnverified"]["username"], "fixture-user")
        self.assertEqual(second["status"], "LOCAL_KEY_READY_REMOTE_UNVERIFIED")

    def test_incomplete_key_pair_fails_before_permission_changes(self):
        self.pub.unlink()
        acl, command, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        acl.assert_not_called()
        command.assert_not_called()

    def test_new_key_only_uses_local_keygen_and_still_has_no_authorization_script(self):
        public = self.pub.read_bytes()
        self.key.unlink()
        self.pub.unlink()
        def generate(arguments, **kwargs):
            self.assertEqual(arguments[0], "ssh-keygen")
            self.assertNotIn("47.109.102.198", arguments)
            self.key.write_bytes(b"new fixture-only key")
            self.pub.write_bytes(public)
            return subprocess.CompletedProcess(arguments, 0)
        _, command, _ = self.mocked(command=generate)
        result = ssh.prepare(self.root, self.profile)
        self.assertEqual(command.call_count, 1)
        self.assertIsNone(result["authorizationScript"])

    def test_rejects_junction_in_key_directory_ancestor_before_acl_or_read(self):
        target = self.directory / "linked-profile"
        link = self.directory / "profile-junction"
        target.mkdir()
        self.junction(link, target)
        acl, command, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, link)
        acl.assert_not_called()
        command.assert_not_called()
        self.assertEqual(list(target.iterdir()), [])

    def test_rejects_junction_in_project_metadata_ancestor(self):
        target = self.directory / "metadata-target"
        target.mkdir()
        self.state.parent.rmdir()
        self.junction(self.state.parent, target)
        acl, _, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        acl.assert_not_called()
        self.assertEqual(list(target.iterdir()), [])

    def test_rejects_hardlinked_key_without_modifying_its_other_name(self):
        other = self.directory / "hardlink-fixture"
        os.link(self.key, other)
        acl, _, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        acl.assert_not_called()
        self.assertEqual(other.read_bytes(), b"fixture-only-no-real-private-key")

    def test_rejects_parent_traversal_before_any_command(self):
        acl, _, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile / ".." / "profile")
        acl.assert_not_called()

    def test_invalid_state_keeps_existing_record_and_key(self):
        self.state.write_bytes(b"not-json-fixture")
        acl, _, _ = self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        self.assertEqual(self.state.read_bytes(), b"not-json-fixture")
        acl.assert_not_called()

    def test_concurrent_state_change_is_not_overwritten(self):
        self.state.write_text("{}", encoding="utf-8")
        def concurrent(script, env):
            if "FileSecurity" in script:
                self.state.write_text('{"concurrent":"preserved"}', encoding="utf-8")
                return "{}"
            return ""
        self.mocked(acl=concurrent)
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        self.assertEqual(json.loads(self.state.read_text(encoding="utf-8")), {"concurrent": "preserved"})
        self.assertEqual(list(self.private.glob(".connection-*.tmp")), [])

    def test_malformed_multiline_public_key_is_rejected(self):
        self.pub.write_bytes(self.pub.read_bytes() * 2)
        self.mocked()
        with self.assertRaises(ssh.SshPreparationError):
            ssh.prepare(self.root, self.profile)
        self.assertFalse(self.state.exists())

    def test_permission_error_never_exposes_native_error_or_secret(self):
        with patch.object(ssh.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, b"", b"fixture-secret-never-print")):
            with self.assertRaises(ssh.SshPreparationError) as raised:
                ssh.powershell("fixture", {})
        self.assertNotIn("fixture-secret", str(raised.exception))


if __name__ == "__main__":
    unittest.main()
