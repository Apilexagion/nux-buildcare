"""部署包边界测试，只在专用临时仓库使用虚构配置与最小产物。"""
from __future__ import annotations

import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).parent))
import package_release as release


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="buildcare-release-test-")
        self.root = Path(self.temp.name).absolute()
        self.write(".gitignore", ".runtime/\nservices/api/target/\napps/web/dist/\n.env\n.private/\n")
        self.write("README.md", "本地P0，不代表外部验收\n")
        self.write(".env.example", "WECOM_SECRET=\n")
        self.write("services/api/pom.xml", "<project/>\n")
        self.write("services/api/src/main/Fixture.java", "class Fixture {}\n")
        self.write("apps/web/src/main.ts", "console.log('fixture');\n")
        self.write("docs/testing/passed.md", "虚构仓库测试证据，不使用真实凭证。\n")
        self.write(release.DIST + "/index.html", "<script src='/assets/index.js'></script>")
        self.write(release.DIST + "/assets/index.js", "console.log('fixture');")
        self.api_jar = Path(".runtime/ci-evidence/api-ci.jar")
        self.jar()
        self.git("init", "-q")
        self.git("add", ".")
        self.commit()

    def tearDown(self):
        self.assertTrue(self.root.name.startswith("buildcare-release-test-"))
        self.temp.cleanup()

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def jar(self, extra=None):
        path = self.root / release.JAR
        path.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
            jar.writestr("BOOT-INF/classes/Fixture.class", b"fixture-class")
            for name, value in (extra or {}).items():
                jar.writestr(name, value)
        safe_copy = self.root / self.api_jar
        safe_copy.parent.mkdir(parents=True, exist_ok=True)
        safe_copy.write_bytes(path.read_bytes())

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, stderr=subprocess.DEVNULL)

    def commit(self):
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "-qm", "fixture")

    def evidence(self):
        return self.record_evidence()

    def record_evidence(self, web_dist=None, *, source_manifest=None, receipt=None):
        state = release.capture(self.root, web_dist, self.api_jar)
        files = sorted([
            {"path": record["path"].removeprefix("services/api/"), "sha256": record["sha256"]}
            for record in state["sourceFiles"]
            if record["path"] == "services/api/pom.xml" or record["path"].startswith("services/api/src/")
        ], key=lambda item: item["path"])
        manifest_path = self.root / ".runtime/ci-evidence/source-manifest.json"
        receipt_path = self.root / ".runtime/ci-evidence/final-jar-evidence.json"
        manifest_path.parent.mkdir(parents=True, exist_ok=True)
        manifest = source_manifest or {"scope": "ISOLATED_PUBLIC_POM_SRC_ONLY", "files": files}
        jar_hash = next(item["sha256"] for item in state["artifacts"] if item["path"] == release.JAR)
        build_receipt = receipt or {
            "sourceFiles": len(files), "sourceManifestMatchesCurrent": True,
            "counts": {"surefire-reports": {"tests": 1, "failures": 0, "errors": 0, "skipped": 0},
                       "failsafe-reports": {"tests": 1, "failures": 0, "errors": 0, "skipped": 0}},
            "finalJarSha256": jar_hash, "artifactOrigin": ".runtime/ci-evidence/api-ci.jar",
        }
        manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
        receipt_path.write_text(json.dumps(build_receipt), encoding="utf-8")
        return release.record_evidence(self.root, ["docs/testing/passed.md"], web_dist, self.api_jar, manifest_path, receipt_path)

    def package(self):
        self.evidence()
        return release.package_release(self.root, api_jar=self.api_jar)

    def test_end_to_end_complete_package_and_ci_evidence_are_verifiable(self):
        package = self.package()
        manifest = release.verify_release(self.root, package)
        self.assertEqual(manifest["sourceCommit"], self.git("rev-parse", "HEAD").decode().strip())
        self.assertEqual(manifest["buildProvenance"]["evidenceMode"], release.MODE)
        self.assertIn("不是独立可复现", manifest["buildProvenance"]["limitations"])
        self.assertEqual(manifest["externalAcceptance"], "BLOCKED")
        names = {x["path"] for x in manifest["files"]}
        self.assertIn(".env.example", names)
        self.assertIn(release.JAR, names)
        self.assertIn(release.DIST + "/index.html", names)
        self.assertNotIn(".git/config", names)
        self.assertEqual(len(names), len(self.git("ls-files", "-z").split(b"\0")) - 1 + 3)

    def test_real_credentials_are_not_read_or_included(self):
        self.write(".env", "WECOM_SECRET=fixture-only-never-real")
        self.write(".private/key", "fixture-only-never-real")
        package = self.package()
        with zipfile.ZipFile(package) as archive:
            self.assertNotIn(".env", archive.namelist())
            self.assertNotIn(".private/key", archive.namelist())
            self.assertNotIn(b"fixture-only-never-real", b"".join(archive.read(x) for x in archive.namelist()))

    def test_sensitive_artifact_names_and_secret_directories_are_rejected(self):
        names = [".aws/credentials", "secrets/token.json", "nested/credentials.json", "id_ed25519_work", "api.p8", "db.sqlite3", "service-account.json", ".docker/config.json"]
        for name in names:
            with self.subTest(name=name), self.assertRaises(release.ReleaseError):
                release.allowed_name(name)

    def test_forced_tracked_credentials_are_rejected_before_content_read(self):
        self.write(".env", "fixture-only")
        self.git("add", "-f", ".env")
        self.commit()
        with patch.object(release, "read_checked", side_effect=AssertionError("禁止读取凭证")):
            with self.assertRaises(release.ReleaseError):
                release.capture(self.root)

    def test_tracked_invite_delivery_material_is_rejected_before_read(self):
        self.write("fixture.delivery.json", '{"token":"fixture-only"}')
        self.git("add", "fixture.delivery.json")
        self.commit()
        with patch.object(release, "read_checked", side_effect=AssertionError("禁止读取交付材料")):
            with self.assertRaises(release.ReleaseError):
                release.capture(self.root)
        with self.assertRaises(release.ReleaseError):
            release.allowed_name("fixture.invite.sql")

    def test_secret_and_windows_ambiguous_names_are_rejected(self):
        names = [".env", ".ENV.production", "nested/.env.local", ".env/secret", "x/key.PEM", "id_ed25519", ".ssh/config", "runtime/a", "evidence/raw/a", "x/file.log", "CON", "x/nul.txt", "name.", "x/a ", "x/../a", "/outside", "x\\a", "x:a"]
        for name in names:
            with self.subTest(name=name), self.assertRaises(release.ReleaseError):
                release.allowed_name(name)
        for name in [".env.example", ".env.production.example", "docs/p0/local-credentials.md"]:
            release.allowed_name(name)

    def test_sensitive_dist_file_is_rejected_before_read(self):
        self.write(release.DIST + "/.env.production", "fixture-only")
        with patch.object(release, "read_checked", side_effect=AssertionError("禁止读取凭证")):
            with self.assertRaises(release.ReleaseError):
                release.capture(self.root)

    def test_private_key_in_unexpected_tracked_file_is_rejected_without_echo(self):
        marker = "-----BEGIN " + "OPENSSH PRIVATE KEY-----\nfixture-only\n"
        self.write("unexpected.txt", marker)
        self.git("add", "unexpected.txt")
        self.commit()
        with self.assertRaises(release.ReleaseError) as caught:
            self.evidence()
        self.assertNotIn("fixture-only", str(caught.exception))

    def test_missing_or_dirty_source_and_skip_worktree_prevent_packaging(self):
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root)
        self.write("README.md", "changed")
        with self.assertRaises(release.ReleaseError):
            self.evidence()
        self.git("checkout", "--", "README.md")
        self.git("update-index", "--skip-worktree", "README.md")
        with self.assertRaises(release.ReleaseError):
            self.evidence()

    def test_recovered_legacy_snapshot_cannot_create_new_package(self):
        release.record_evidence(self.root, ["docs/testing/passed.md"])
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root, api_jar=self.api_jar)

    def test_api_source_manifest_and_final_jar_must_match(self):
        state = release.capture(self.root, api_jar=self.api_jar)
        files = sorted([
            {"path": record["path"].removeprefix("services/api/"), "sha256": record["sha256"]}
            for record in state["sourceFiles"]
            if record["path"] == "services/api/pom.xml" or record["path"].startswith("services/api/src/")
        ], key=lambda item: item["path"])
        altered = [dict(item) for item in files]
        altered[0]["sha256"] = "0" * 64
        with self.assertRaisesRegex(release.ReleaseError, "源码与当前提交"):
            self.record_evidence(source_manifest={"scope": "ISOLATED_PUBLIC_POM_SRC_ONLY", "files": altered})
        wrong_receipt = {
            "sourceFiles": len(files), "sourceManifestMatchesCurrent": True,
            "counts": {"surefire-reports": {"tests": 1, "failures": 0, "errors": 0, "skipped": 0}},
            "finalJarSha256": "0" * 64, "artifactOrigin": ".runtime/ci-evidence/api-ci.jar",
        }
        with self.assertRaisesRegex(release.ReleaseError, "收据与部署JAR不一致"):
            self.record_evidence(receipt=wrong_receipt)

    def test_artifact_drift_even_with_preserved_mtime_is_rejected(self):
        self.evidence()
        asset = self.root / release.DIST / "assets/index.js"
        before = asset.stat()
        asset.write_text("changed-artifact", encoding="utf-8")
        os.utime(asset, ns=(before.st_atime_ns, before.st_mtime_ns))
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root, api_jar=self.api_jar)
        self.assertFalse(list((self.root / ".runtime/releases").glob("*.zip")))

    def test_alternate_web_build_is_canonical_in_zip_and_leaves_running_dist_untouched(self):
        alternate = self.root / ".runtime/p1-build/web-dist"
        self.write(".runtime/p1-build/web-dist/index.html", "P1 isolated index")
        self.write(".runtime/p1-build/web-dist/assets/p1.js", "P1 isolated code")
        running = (self.root / release.DIST / "index.html").read_bytes()
        self.record_evidence(alternate)
        package = release.package_release(self.root, alternate, self.api_jar)
        manifest = release.verify_release(self.root, package)
        self.assertEqual(manifest["buildProvenance"]["webDistInput"], ".runtime/p1-build/web-dist")
        with zipfile.ZipFile(package) as archive:
            self.assertEqual(archive.read(release.DIST + "/index.html"), b"P1 isolated index")
            self.assertIn(release.DIST + "/assets/p1.js", archive.namelist())
            self.assertFalse(any(x.startswith(".runtime/") for x in archive.namelist()))
        self.assertEqual((self.root / release.DIST / "index.html").read_bytes(), running)
        # 验包不依赖当前本机产物，允许在另一台机器验证。
        (alternate / "index.html").unlink()
        (self.root / release.DIST / "index.html").unlink()
        release.verify_release(self.root, package)

    def test_alternate_build_drift_and_accidental_default_mix_are_rejected(self):
        alternate = self.root / ".runtime/p1-build/web-dist"
        self.write(".runtime/p1-build/web-dist/index.html", "P1 isolated index")
        self.record_evidence(alternate)
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root, api_jar=self.api_jar)  # 不能把默认P0 dist混入P1恢复快照。
        (alternate / "index.html").write_text("changed", encoding="utf-8")
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root, alternate, self.api_jar)

    def test_alternate_build_rejects_private_paths_escape_and_hardlinks(self):
        self.write(".private/build/index.html", "fixture-only")
        for directory in [self.root / ".private/build", self.root / ".." / "outside"]:
            with self.assertRaises(release.ReleaseError):
                release.capture(self.root, directory)
        alternate = self.root / ".runtime/p1-build/web-dist"
        alternate.mkdir(parents=True)
        os.link(self.root / release.DIST / "index.html", alternate / "index.html")
        with self.assertRaises(release.ReleaseError):
            release.capture(self.root, alternate, self.api_jar)

    def test_same_commit_evidence_and_release_are_never_overwritten(self):
        package = self.package()
        original = package.read_bytes()
        with self.assertRaises(release.ReleaseError):
            self.evidence()
        with self.assertRaises(release.ReleaseError):
            release.package_release(self.root, api_jar=self.api_jar)
        self.assertEqual(package.read_bytes(), original)

    def test_required_build_outputs_and_test_adapter_check(self):
        self.jar({"BOOT-INF/classes/P0IntegrationIT$GatewayConfiguration.class": b"fixture"})
        with self.assertRaises(release.ReleaseError):
            self.evidence()
        self.jar()
        (self.root / release.DIST / "index.html").unlink()
        with self.assertRaises(release.ReleaseError):
            self.evidence()

    def rewrite_archive(self, package, transform):
        with zipfile.ZipFile(package) as archive:
            entries = {x: archive.read(x) for x in archive.namelist()}
        transform(entries)
        with zipfile.ZipFile(package, "w") as archive:
            for name, data in entries.items():
                archive.writestr(name, data)

    def test_archive_hash_or_missing_or_extra_files_fail_verification(self):
        package = self.package()
        pristine = package.read_bytes()
        transforms = [lambda x: x.__setitem__("README.md", b"tampered"), lambda x: x.pop("README.md"), lambda x: x.__setitem__("unexpected.txt", b"extra")]
        for operation in transforms:
            package.write_bytes(pristine)
            self.rewrite_archive(package, operation)
            with self.assertRaises(release.ReleaseError):
                release.verify_release(self.root, package)

    def test_archive_provenance_must_match_file_manifest(self):
        package = self.package()
        def mutate(entries):
            manifest = json.loads(entries[release.MANIFEST])
            manifest["buildProvenance"]["artifacts"][0]["sha256"] = "0" * 64
            entries[release.MANIFEST] = json.dumps(manifest).encode()
        self.rewrite_archive(package, mutate)
        with self.assertRaises(release.ReleaseError):
            release.verify_release(self.root, package)

    def test_archive_symbolic_link_metadata_is_rejected(self):
        package = self.package()
        with zipfile.ZipFile(package) as archive:
            entries = {x: archive.read(x) for x in archive.namelist()}
        with zipfile.ZipFile(package, "w") as archive:
            for name, data in entries.items():
                item = zipfile.ZipInfo(name)
                item.create_system = 3
                item.external_attr = ((stat.S_IFLNK if name == "README.md" else stat.S_IFREG) | 0o600) << 16
                archive.writestr(item, data)
        with self.assertRaises(release.ReleaseError):
            release.verify_release(self.root, package)

    def test_safe_path_rejects_parent_escape_and_non_directory_ancestor(self):
        for path in [self.root / ".." / "escaped", self.root / "README.md" / "output", self.root.parent / "outside"]:
            with self.subTest(path=path.name), self.assertRaises(release.ReleaseError):
                release.checked_path(self.root, path, missing=True)

    def test_packaging_failure_removes_partial_output(self):
        self.evidence()
        with patch.object(release, "verify_release", side_effect=release.ReleaseError("fixture failure")):
            with self.assertRaises(release.ReleaseError):
                release.package_release(self.root, api_jar=self.api_jar)
        self.assertFalse(list((self.root / ".runtime/releases").glob("*.zip")))
        self.assertFalse(list((self.root / ".runtime/releases").glob("*.tmp")))

    def test_hardlinked_input_is_rejected(self):
        os.link(self.root / "README.md", self.root / "readme-hardlink")
        with self.assertRaises(release.ReleaseError):
            release.read_checked(self.root, self.root / "README.md")

    def test_reparse_metadata_on_file_and_existing_ancestor_is_rejected(self):
        file = self.root / release.DIST / "index.html"
        original = Path.lstat
        for marked in (self.root, file.parent, file):
            def lstat(path, *, _marked=marked):
                info = original(path)
                return SimpleNamespace(st_mode=info.st_mode, st_nlink=info.st_nlink, st_file_attributes=0x400) if path == _marked else info
            with self.subTest(path=marked.name), patch.object(Path, "lstat", lstat):
                with self.assertRaises(release.ReleaseError):
                    release.read_checked(self.root, file)
        output = self.root / ".runtime"
        output.mkdir(exist_ok=True)
        def output_reparse(path):
            info = original(path)
            return SimpleNamespace(st_mode=info.st_mode, st_nlink=info.st_nlink, st_file_attributes=0x400) if path == output else info
        with patch.object(Path, "lstat", output_reparse), self.assertRaises(release.ReleaseError):
            release.output_dir(self.root)

    @unittest.skipUnless(os.name == "nt", "真实NTFS junction仅Windows运行")
    def test_real_junction_input_and_output_ancestors_are_rejected(self):
        target = self.root / "junction-target"
        target.mkdir()
        alias = self.root / "junction-alias"
        result = subprocess.run(["cmd", "/d", "/c", "mklink", "/J", str(alias), str(target)], capture_output=True)
        self.assertEqual(result.returncode, 0, "临时目录junction创建失败")
        try:
            self.assertTrue(alias.lstat().st_file_attributes & 0x400)
            with self.assertRaises(release.ReleaseError):
                release.checked_path(self.root, alias / "new.zip", missing=True)
            # 即使传入的仓库根本身是junction，也不得先resolve后绕过检查。
            with self.assertRaises(release.ReleaseError):
                release.checked_path(alias, alias / "new.zip", missing=True)
            self.assertFalse((target / "new.zip").exists())
        finally:
            alias.rmdir()  # 仅移除测试junction，不递归访问目标。

    @unittest.skipUnless(os.name == "nt", "真实NTFS目录联接仅Windows运行")
    def test_real_junction_nested_in_web_tree_is_rejected_before_traversal(self):
        target = self.root / "outside-web-target"
        target.mkdir()
        self.write("outside-web-target/secret.txt", "must not traverse")
        alias = self.root / release.DIST / "linked-dir"
        result = subprocess.run(["cmd", "/d", "/c", "mklink", "/J", str(alias), str(target)], capture_output=True)
        self.assertEqual(result.returncode, 0, "临时目录junction创建失败")
        try:
            self.assertTrue(alias.lstat().st_file_attributes & 0x400)
            with self.assertRaises(release.ReleaseError):
                release.walk_files(self.root, self.root / release.DIST)
        finally:
            alias.rmdir()


if __name__ == "__main__":
    unittest.main()
