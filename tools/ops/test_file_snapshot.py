import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

import file_snapshot as tool


class FileSnapshotTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "project-files"
        self.source.mkdir()
        self.backup = self.root / "backup"
        self.restored = self.root / "restored"
        (self.source / "ab").mkdir()
        (self.source / "empty").mkdir()
        self.original = b"\x89PNG\r\n\x1a\n" + bytes(range(256)) * 8192
        (self.source / "ab" / "original.blob").write_bytes(self.original)
        (self.source / "ab" / "original.manifest-verified.json").write_text(
            json.dumps({"formatVersion": 1, "storageKind": "NAS", "sha256": "a" * 64}), encoding="utf-8")

    def snapshot(self):
        return tool.snapshot(self.source, self.backup, root_kind="nas-archive")

    def rewrite_manifest(self, transform):
        path = self.backup / "manifest.json"
        manifest = json.loads(path.read_bytes())
        transform(manifest)
        raw = tool._json_bytes(manifest)
        path.write_bytes(raw)
        (self.backup / "COMPLETE.json").write_bytes(tool._json_bytes(
            {"format": tool.FORMAT, "manifest_sha256": hashlib.sha256(raw).hexdigest()}))

    def test_stream_snapshot_verify_restore_preserves_bytes_and_empty_directories(self):
        result = self.snapshot()
        self.assertEqual(result["result"], "SNAPSHOT_VERIFIED")
        self.assertEqual(tool.verify(self.backup)["manifest_sha256"], result["manifest_sha256"])
        self.assertEqual(tool.restore(self.backup, self.restored)["result"], "RESTORE_VERIFIED")
        self.assertEqual((self.restored / "data/ab/original.blob").read_bytes(), self.original)
        self.assertTrue((self.restored / "data/empty").is_dir())
        self.assertTrue((self.restored / "RESTORE-COMPLETE.json").is_file())
        self.assertEqual((self.source / "ab/original.blob").read_bytes(), self.original)

    def test_empty_source_roundtrip(self):
        source = self.root / "empty-source"
        source.mkdir()
        tool.snapshot(source, self.backup, root_kind="staging-export")
        tool.restore(self.backup, self.restored)
        self.assertEqual(list((self.restored / "data").iterdir()), [])

    def test_manifest_contains_per_file_size_and_sha256(self):
        self.snapshot()
        manifest = json.loads((self.backup / "manifest.json").read_bytes())
        entry = next(item for item in manifest["files"] if item["path"] == "ab/original.blob")
        self.assertEqual(entry["size"], len(self.original))
        self.assertEqual(entry["sha256"], hashlib.sha256(self.original).hexdigest())
        self.assertEqual(manifest["project"], "nux-buildcare")
        self.assertNotIn(str(self.source), json.dumps(manifest))

    def test_snapshot_destination_is_exclusive_and_does_not_change_existing_file(self):
        self.backup.mkdir()
        existing = self.backup / "keep.blob"
        existing.write_bytes(b"existing")
        with self.assertRaises(tool.SnapshotError):
            self.snapshot()
        self.assertEqual(existing.read_bytes(), b"existing")

    def test_restore_destination_is_exclusive(self):
        self.snapshot()
        self.restored.mkdir()
        (self.restored / "keep.blob").write_bytes(b"keep")
        with self.assertRaises(tool.SnapshotError):
            tool.restore(self.backup, self.restored)
        self.assertEqual((self.restored / "keep.blob").read_bytes(), b"keep")

    def test_destination_inside_source_rejected_before_creation(self):
        nested = self.source / "backup"
        with self.assertRaises(tool.SnapshotError):
            tool.snapshot(self.source, nested, root_kind="staging-export")
        self.assertFalse(nested.exists())

    def test_source_inside_destination_and_equal_roots_rejected(self):
        for destination in (self.source, self.root):
            with self.subTest(destination=destination), self.assertRaises(tool.SnapshotError):
                tool.snapshot(self.source, destination, root_kind="staging-export")

    def test_raw_parent_traversal_rejected(self):
        with self.assertRaises(tool.SnapshotError):
            tool.snapshot(self.source, self.root / "absent/../backup", root_kind="staging-export")
        self.assertFalse(self.backup.exists())

    def test_unrecognized_root_kind_rejected(self):
        with self.assertRaises(tool.SnapshotError):
            tool.snapshot(self.source, self.backup, root_kind="configuration")
        self.assertFalse(self.backup.exists())

    def test_sensitive_file_names_rejected_before_output(self):
        for name in (".env", ".env.production", ".envrc", "id_ed25519", "backup.sql.gz", "api.properties", "worker.yaml", "private-key.json", "application.json", "mixed.zip"):
            with self.subTest(name=name):
                path = self.source / name
                path.write_bytes(b"test")
                try:
                    with self.assertRaises(tool.SnapshotError):
                        self.snapshot()
                    self.assertFalse(self.backup.exists())
                finally:
                    path.unlink()

    def test_sensitive_content_refuses_success_marker(self):
        (self.source / "captured.blob").write_bytes(b"-----BEGIN OPENSSH PRIVATE KEY-----\ntest\n")
        with self.assertRaisesRegex(tool.SnapshotError, "SENSITIVE_CONTENT_REJECTED"):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())
        self.assertTrue((self.source / "captured.blob").exists())

    def test_json_credentials_and_utf16_are_detected(self):
        for content in (b'{"client_secret":"x"}', '{"password":"x"}'.encode("utf-16-le"), b"CREATE TABLE users (id int);"):
            with self.subTest(content_type=type(content).__name__), self.assertRaises(tool.SnapshotError):
                tool._sensitive(content)

    def test_sensitive_header_crossing_stream_boundary_rejected(self):
        (self.source / "ab/original.blob").write_bytes(b"x" * (tool.CHUNK_BYTES - 10) + b"-----BEGIN RSA PRIVATE KEY-----\n")
        with self.assertRaisesRegex(tool.SnapshotError, "SENSITIVE_CONTENT_REJECTED"):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())

    def test_credential_with_whitespace_across_multiple_blocks_rejected(self):
        content = b"x" * (tool.CHUNK_BYTES - 16) + b"\npassword=" + b" " * (tool.CHUNK_BYTES + 20_000) + b"x"
        (self.source / "ab/original.blob").write_bytes(content)
        with self.assertRaisesRegex(tool.SnapshotError, "SENSITIVE_CONTENT_REJECTED"):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())

    def test_changed_backup_bytes_rejected_before_restore_directory(self):
        self.snapshot()
        path = self.backup / "data/ab/original.blob"
        content = path.read_bytes()
        path.write_bytes(b"x" + content[1:])
        with self.assertRaises(tool.SnapshotError):
            tool.restore(self.backup, self.restored)
        self.assertFalse(self.restored.exists())

    def test_manifest_hash_tampering_rejected(self):
        self.snapshot()
        path = self.backup / "manifest.json"
        path.write_bytes(path.read_bytes() + b" ")
        with self.assertRaisesRegex(tool.SnapshotError, "COMPLETION_MARKER_REJECTED"):
            tool.verify(self.backup)

    def test_missing_completion_marker_rejected(self):
        self.snapshot()
        (self.backup / "COMPLETE.json").unlink()
        with self.assertRaises(tool.SnapshotError):
            tool.restore(self.backup, self.restored)
        self.assertFalse(self.restored.exists())

    def test_extra_backup_file_rejected(self):
        self.snapshot()
        (self.backup / "data/unlisted.blob").write_bytes(b"unlisted")
        with self.assertRaises(tool.SnapshotError):
            tool.verify(self.backup)

    def test_manifest_traversal_and_windows_paths_rejected_even_with_recomputed_digest(self):
        self.snapshot()
        for path in ("../outside.blob", "/outside.blob", "C:/outside.blob", "ab\\outside.blob", "ab/../outside.blob", "ab/CON.blob"):
            with self.subTest(path=path):
                self.rewrite_manifest(lambda value: value["files"][0].update(path=path))
                with self.assertRaises(tool.SnapshotError):
                    tool.restore(self.backup, self.restored)
                self.assertFalse(self.restored.exists())

    def test_manifest_duplicate_case_alias_rejected(self):
        self.snapshot()
        self.rewrite_manifest(lambda value: value["directories"].append("AB"))
        with self.assertRaises(tool.SnapshotError):
            tool.verify(self.backup)

    def test_manifest_wrong_byte_count_rejected(self):
        self.snapshot()
        self.rewrite_manifest(lambda value: value.update(total_bytes=-1))
        with self.assertRaises(tool.SnapshotError):
            tool.verify(self.backup)

    def test_changed_source_after_copy_rejected_without_completion(self):
        original = tool._stream
        changed = False

        def stream(path, expected=None, target=None):
            nonlocal changed
            result = original(path, expected, target)
            if target is not None and not changed:
                changed = True
                (self.source / "ab/original.blob").write_bytes(b"changed")
            return result

        with mock.patch.object(tool, "_stream", side_effect=stream), self.assertRaises(tool.SnapshotError):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())
        self.assertEqual((self.source / "ab/original.blob").read_bytes(), b"changed")

    def test_source_added_file_after_copy_rejected(self):
        original = tool._stream

        def stream(path, expected=None, target=None):
            result = original(path, expected, target)
            if target is not None:
                (self.source / "new.blob").write_bytes(b"new")
            return result

        with mock.patch.object(tool, "_stream", side_effect=stream), self.assertRaises(tool.SnapshotError):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())

    def test_source_change_during_read_rejected(self):
        original = tool._sensitive
        changed = False

        def inspect(data):
            nonlocal changed
            original(data)
            if not changed:
                changed = True
                with (self.source / "ab/original.blob").open("ab") as output:
                    output.write(b"change")

        with mock.patch.object(tool, "_sensitive", side_effect=inspect), self.assertRaises(tool.SnapshotError):
            self.snapshot()
        self.assertFalse((self.backup / "COMPLETE.json").exists())

    def test_restore_snapshot_changes_after_preflight_fails_without_marker(self):
        self.snapshot()
        original = tool._stream
        changed = False

        def stream(path, expected=None, target=None):
            nonlocal changed
            result = original(path, expected, target)
            if target is not None and not changed:
                changed = True
                (self.backup / "data/ab/original.blob").write_bytes(b"changed")
            return result

        with mock.patch.object(tool, "_stream", side_effect=stream), self.assertRaises(tool.SnapshotError):
            tool.restore(self.backup, self.restored)
        self.assertFalse((self.restored / "RESTORE-COMPLETE.json").exists())

    def test_hard_link_rejected(self):
        alias = self.source / "hardlink.blob"
        os.link(self.source / "ab/original.blob", alias)
        with self.assertRaisesRegex(tool.SnapshotError, "SPECIAL_OR_HARDLINK_REJECTED"):
            self.snapshot()
        self.assertFalse(self.backup.exists())

    def test_directory_link_rejected_without_following_target(self):
        outside = self.root / "outside"
        outside.mkdir()
        (outside / "id_ed25519").write_bytes(b"must not be read")
        link = self.source / "linked"
        if os.name == "nt":
            # 实际NTFS junction，不依赖Windows创建符号链接的额外权限。
            result = subprocess.run(["cmd.exe", "/d", "/c", "mklink", "/J", str(link), str(outside)],
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            self.assertEqual(result.returncode, 0)
            self.addCleanup(lambda: os.rmdir(link) if link.exists() else None)
        else:
            link.symlink_to(outside, target_is_directory=True)
        with self.assertRaisesRegex(tool.SnapshotError, "LINK_REJECTED"):
            self.snapshot()
        self.assertFalse(self.backup.exists())
        self.assertEqual((outside / "id_ed25519").read_bytes(), b"must not be read")

    def test_special_file_rejected(self):
        if os.name == "nt":
            import stat
            actual = (self.source / "ab/original.blob").lstat()

            def info(path):
                if path.name == "original.blob":
                    return os.stat_result((stat.S_IFIFO, actual.st_ino, actual.st_dev, 1, 0, 0, 0, 0, 0, 0))
                return original(path)

            original = Path.lstat
            with mock.patch.object(Path, "lstat", info), self.assertRaises(tool.SnapshotError):
                self.snapshot()
        else:
            os.mkfifo(self.source / "named-pipe")
            with self.assertRaises(tool.SnapshotError):
                self.snapshot()

    def test_cli_outputs_only_fixed_code_on_sensitive_failure(self):
        (self.source / ".env").write_bytes(b"SECRET=do-not-print")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = tool.main(["snapshot", "--source", str(self.source), "--destination", str(self.backup),
                              "--root-kind", "staging-export", "--confirm-project-only", "--confirm-consistency-window"])
        self.assertEqual(code, 1)
        self.assertEqual(json.loads(output.getvalue()), {"result": "FAILED", "code": "SENSITIVE_ENTRY_REJECTED"})
        self.assertNotIn(str(self.source), output.getvalue())
        self.assertNotIn("do-not-print", output.getvalue())

    def test_cli_requires_explicit_confirmation(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = tool.main(["snapshot", "--source", str(self.source), "--destination", str(self.backup),
                              "--root-kind", "staging-export"])
        self.assertEqual(code, 1)
        self.assertEqual(json.loads(output.getvalue())["code"], "ARGUMENTS_REJECTED")
        self.assertFalse(self.backup.exists())

    def test_cli_success_has_no_file_list_or_contents(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = tool.main(["snapshot", "--source", str(self.source), "--destination", str(self.backup),
                              "--root-kind", "nas-archive", "--confirm-project-only", "--confirm-consistency-window"])
        self.assertEqual(code, 0)
        value = json.loads(output.getvalue())
        self.assertEqual(set(value), {"result", "output_directory", "manifest_sha256"})
        self.assertNotIn("original.blob", output.getvalue())


if __name__ == "__main__":
    unittest.main()
