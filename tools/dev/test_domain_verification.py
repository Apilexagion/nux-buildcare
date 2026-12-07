"""域名校验导入测试：只使用临时文件，不访问平台、网络或真实校验原件。"""
from __future__ import annotations

import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("domain_verification.py")
SPEC = importlib.util.spec_from_file_location("domain_verification", SCRIPT)
assert SPEC and SPEC.loader
tool = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(tool)


class DomainVerificationTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="buildcare-domain-test-")
        self.root = Path(self.temporary.name).absolute()
        self.originals = self.root / "originals"
        self.originals.mkdir()
        self.output = self.root / "private" / "domain-verification"

    def tearDown(self):
        # TemporaryDirectory 仅清理由本测试创建且已确认的独立临时根。
        self.assertTrue(self.root.is_absolute())
        self.assertTrue(self.root.name.startswith("buildcare-domain-test-"))
        self.temporary.cleanup()

    def original(self, name="WW_verify_AbC123.txt", content=b"platform-test\n"):
        source = self.originals / name
        source.write_bytes(content)
        return source

    def import_files(self, sources):
        return tool.import_files(sources, self.output)

    def symlink(self, target, link, *, directory=False):
        try:
            link.symlink_to(target, target_is_directory=directory)
        except (OSError, NotImplementedError):
            self.skipTest("当前系统不允许创建符号链接")

    def test_no_files_generates_safe_include_and_unverified_manifest(self):
        manifest = self.import_files([])
        fragment = (self.output / "nginx.conf").read_text(encoding="ascii")
        self.assertEqual(manifest["files"], [])
        self.assertEqual(manifest["localImportStatus"], "NO_FILES")
        self.assertEqual(manifest["publicVerificationStatus"], "NOT_VERIFIED")
        self.assertNotIn("alias ", fragment)
        self.assertIn("return 404;", fragment)
        self.assertTrue((self.output / "public").is_dir())

    def test_bom_crlf_and_trailing_newline_are_preserved_byte_for_byte(self):
        raw = b"\xef\xbb\xbfverify-test\r\nsecond-line\n"
        source = self.original(content=raw)
        manifest = self.import_files([source])
        target = self.output / "public" / source.name
        self.assertEqual(source.read_bytes(), raw)
        self.assertEqual(target.read_bytes(), raw)
        self.assertEqual(manifest["files"][0]["sha256"], hashlib.sha256(raw).hexdigest())
        self.assertEqual(manifest["files"][0]["bytes"], len(raw))

    def test_two_platform_files_generate_only_exact_locations(self):
        first = self.original()
        second = self.original("MP_verify_WeChat42.txt", b"wechat-test")
        manifest = self.import_files([first, second])
        fragment = (self.output / "nginx.conf").read_text(encoding="ascii")
        self.assertIn("location = /" + first.name + " {", fragment)
        self.assertIn("location = /" + second.name + " {", fragment)
        self.assertEqual(fragment.count("    alias "), 2)
        self.assertNotIn("autoindex", fragment)
        self.assertNotIn("location / ", fragment)
        self.assertIn("charset off;", fragment)
        self.assertIn("gzip off;", fragment)
        self.assertIn("limit_except GET", fragment)
        self.assertEqual({entry["platform"] for entry in manifest["files"]}, {"wecom", "wechat"})

    def test_invalid_names_are_rejected_without_creating_output(self):
        names = ["verification.txt", "ww_verify_ABC.txt", "WW_verify_abc.TXT", "WW_verify_a-b.txt",
                 "WW_verify_中文.txt", "WW_verify_.txt", "MP_verify_a.txt.exe", "MP_verify_a_b.txt",
                 "WW_verify_" + "a" * 120 + ".txt"]
        for name in names:
            with self.subTest(name=name):
                with self.assertRaises(tool.ImportRejected):
                    self.import_files([self.original(name)])
        self.assertFalse(self.output.exists())

    def test_size_boundaries(self):
        source = self.original(content=b"a" * tool.MAX_FILE_BYTES)
        self.import_files([source])
        self.assertEqual((self.output / "public" / source.name).stat().st_size, tool.MAX_FILE_BYTES)
        for content in (b"", b"a" * (tool.MAX_FILE_BYTES + 1)):
            source.write_bytes(content)
            with self.assertRaises(tool.ImportRejected):
                self.import_files([source])

    def test_missing_source_is_rejected(self):
        with self.assertRaises(tool.ImportRejected):
            self.import_files([self.originals / "WW_verify_missing.txt"])

    def test_parent_escape_is_rejected_even_if_it_would_resolve_inside(self):
        source = self.original()
        escaped = self.originals / ".." / "originals" / source.name
        with self.assertRaises(tool.ImportRejected):
            self.import_files([escaped])

    def test_directory_masquerading_as_original_is_rejected(self):
        source = self.originals / "WW_verify_Directory.txt"
        source.mkdir()
        with self.assertRaises(tool.ImportRejected):
            self.import_files([source])

    def test_hard_link_original_is_rejected(self):
        source = self.original()
        link = self.originals / "WW_verify_Linked.txt"
        try:
            os.link(source, link)
        except (OSError, NotImplementedError):
            self.skipTest("当前文件系统不支持硬链接")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([link])

    def test_symlink_original_is_rejected(self):
        source = self.original()
        link = self.originals / "WW_verify_Linked.txt"
        self.symlink(source, link)
        with self.assertRaises(tool.ImportRejected):
            self.import_files([link])

    def test_parent_directory_symlink_is_rejected(self):
        source = self.original()
        link = self.root / "linked-originals"
        self.symlink(self.originals, link, directory=True)
        with self.assertRaises(tool.ImportRejected):
            self.import_files([link / source.name])

    def test_destination_directory_symlink_is_rejected(self):
        outside = self.root / "outside"
        outside.mkdir()
        self.output.parent.mkdir()
        self.symlink(outside, self.output, directory=True)
        with self.assertRaises(tool.ImportRejected):
            self.import_files([])
        self.assertEqual(list(outside.iterdir()), [])

    def test_same_content_can_be_imported_again_and_new_file_is_additive(self):
        first = self.original()
        self.import_files([first])
        self.import_files([first])
        second = self.original("MP_verify_Second.txt", b"different-platform")
        manifest = self.import_files([second])
        self.assertEqual(len(manifest["files"]), 2)
        self.assertEqual(self.import_files([])["files"], manifest["files"])

    def test_same_name_different_content_does_not_overwrite(self):
        source = self.original(content=b"keep-original")
        self.import_files([source])
        source.write_bytes(b"replacement")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([source])
        self.assertEqual((self.output / "public" / source.name).read_bytes(), b"keep-original")

    def test_conflicting_inputs_fail_before_partial_copy(self):
        source = self.original()
        other = self.root / "other"
        other.mkdir()
        duplicate = other / source.name
        duplicate.write_bytes(b"different")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([source, duplicate])
        self.assertFalse(self.output.exists())

    def test_invalid_second_input_does_not_partially_copy_first(self):
        with self.assertRaises(tool.ImportRejected):
            self.import_files([self.original(), self.original("invalid.txt")])
        self.assertFalse(self.output.exists())

    def test_tampered_public_bytes_fail_hash_validation(self):
        source = self.original()
        self.import_files([source])
        (self.output / "public" / source.name).write_bytes(b"tampered")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([])

    def test_unmanaged_public_file_is_not_adopted(self):
        self.import_files([])
        (self.output / "public" / "WW_verify_Unmanaged.txt").write_bytes(b"unmanaged")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([])

    def test_manifest_cannot_claim_public_verification_passed(self):
        source = self.original()
        manifest = self.import_files([source])
        self.assertEqual(manifest["publicVerificationStatus"], "NOT_VERIFIED")
        public = self.output / "public"
        self.assertNotIn("manifest.json", [item.name for item in public.iterdir()])
        serialized = (self.output / "manifest.json").read_text(encoding="utf-8")
        self.assertNotIn(str(self.originals), serialized)
        self.assertNotIn("platform-test", serialized)

    def test_tampered_manifest_is_rejected(self):
        source = self.original()
        self.import_files([source])
        path = self.output / "manifest.json"
        manifest = json.loads(path.read_text(encoding="utf-8"))
        manifest["files"][0]["sha256"] = "0" * 64
        path.write_text(json.dumps(manifest), encoding="utf-8")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([])

    def test_existing_import_lock_is_not_removed_or_ignored(self):
        self.import_files([])
        lock = self.output / ".import.lock"
        lock.write_bytes(b"existing-lock")
        with self.assertRaises(tool.ImportRejected):
            self.import_files([])
        self.assertEqual(lock.read_bytes(), b"existing-lock")

    def test_more_than_32_inputs_are_rejected(self):
        source = self.original()
        with self.assertRaises(tool.ImportRejected):
            self.import_files([source] * 33)
        self.assertFalse(self.output.exists())

    def test_renderer_rejects_location_injection(self):
        with self.assertRaises(tool.ImportRejected):
            tool.render_include(["WW_verify_a.txt { root /; }"])


if __name__ == "__main__":
    unittest.main()
