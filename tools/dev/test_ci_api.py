"""隔离集成运行器：临时源码/公开凭证与 Docker 替身；不读取实际环境。"""
from __future__ import annotations

from contextlib import redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).parent))
import ci_api as ci


class IsolatedRunnerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="buildcare-ci-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / ".gitignore").write_text(".runtime/\n", encoding="utf-8")
        (self.root / "services/api/src/main").mkdir(parents=True)
        (self.root / "services/api/pom.xml").write_text("<project/>", encoding="utf-8")
        (self.root / "services/api/src/main/Fixture.java").write_text("class Fixture {}", encoding="utf-8")
        (self.root / ".env").write_text("DO_NOT_READ=fixture-only", encoding="utf-8")
        self.identifier = "buildcare-ci-" + "1" * 32
        self.calls = []
        self.patch = patch.object(ci, "ROOT", self.root)
        self.patch.start()
        self.addCleanup(self.patch.stop)

    def docker(self, arguments, **kwargs):
        self.calls.append(arguments)
        output = b""
        if arguments[1] == "exec":
            output = b"1\n"
        elif arguments[1] == "inspect":
            output = b"0\n"
        elif arguments[1:3] in (["container", "inspect"], ["network", "inspect"]):
            output = self.identifier.encode() + b"\n"
        return subprocess.CompletedProcess(arguments, 0, output, b"")

    def execute(self, arguments=None, docker=None):
        with patch.object(ci, "run", side_effect=docker or self.docker), patch.object(ci.uuid, "uuid4") as unique, redirect_stdout(io.StringIO()):
            unique.return_value.hex = "1" * 32
            ci.main(["--local"] if arguments is None else arguments)

    def test_default_guard_and_unknown_arguments_do_not_call_docker(self):
        for arguments in ([], ["--keep-cache"], ["--local", "--database", "fixture-secret-never-echo"], ["--local=fixture-secret-never-echo"]):
            with self.subTest(arguments=arguments), patch.dict(os.environ, {}, clear=True), patch.object(ci, "run") as command, redirect_stderr(io.StringIO()) as errors:
                with self.assertRaises(SystemExit) as raised:
                    ci.main(arguments)
                command.assert_not_called()
                self.assertNotIn("fixture-secret-never-echo", str(raised.exception) + errors.getvalue())

    def test_export_jar_is_local_runtime_only_validated_and_non_overwriting(self):
        workspace = self.root / "isolated-build"
        artifact = workspace / "target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
        self.make_ci_outputs(workspace, artifact, b"isolated fixture")
        output, digest = ci.export_ci_jar(self.root, workspace, artifact, Path(".runtime/p5/api-ci.jar"))
        self.assertEqual(output.read_bytes(), artifact.read_bytes())
        self.assertEqual(digest, ci.hashlib.sha256(artifact.read_bytes()).hexdigest())
        manifest_path = output.parent / "ci-source-manifest.json"
        receipt_path = output.parent / "final-jar-evidence.json"
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
        self.assertEqual(manifest["scope"], "ISOLATED_PUBLIC_POM_SRC_ONLY")
        self.assertEqual({item["path"] for item in manifest["files"]}, {"pom.xml", "src/main/Fixture.java"})
        self.assertTrue(receipt["sourceManifestMatchesCurrent"])
        self.assertEqual(receipt["sourceFiles"], len(manifest["files"]))
        self.assertEqual(receipt["finalJarSha256"], digest)
        self.assertEqual(receipt["artifactOrigin"], ".runtime/p5/api-ci.jar")
        self.assertEqual(receipt["counts"]["surefire-reports"]["tests"], 2)
        self.assertEqual(receipt["counts"]["failsafe-reports"]["tests"], 3)
        with self.assertRaises(ValueError):
            ci.export_ci_jar(self.root, workspace, artifact, Path(".runtime/p5/api-ci.jar"))
        self.assertEqual(output.read_bytes(), artifact.read_bytes())
        for unsafe in (Path("target/api.jar"), Path(".runtime/../.runtime/api.jar"), self.root.parent / "outside.jar"):
            with self.subTest(path=unsafe), self.assertRaises(ValueError):
                ci.export_destination(self.root, unsafe)

    @staticmethod
    def make_ci_outputs(workspace, artifact, jar_payload):
        (workspace / "src/main").mkdir(parents=True, exist_ok=True)
        (workspace / "pom.xml").write_text("<project/>", encoding="utf-8")
        (workspace / "src/main/Fixture.java").write_text("class Fixture {}", encoding="utf-8")
        (workspace / "target/surefire-reports").mkdir(parents=True, exist_ok=True)
        (workspace / "target/failsafe-reports").mkdir(parents=True, exist_ok=True)
        (workspace / "target/surefire-reports/TEST-Unit.xml").write_text('<testsuite tests="2" failures="0" errors="0" skipped="0"/>', encoding="utf-8")
        (workspace / "target/failsafe-reports/TEST-Integration.xml").write_text('<testsuite tests="3" failures="0" errors="0" skipped="0"/>', encoding="utf-8")
        artifact.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(artifact, "w") as jar:
            jar.writestr("BOOT-INF/classes/Fixture.class", jar_payload)

    def test_export_cli_is_limited_to_local_ci_and_outputs_only_after_success(self):
        with patch.object(ci, "run") as command, redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit):
                ci.main(["--export-jar", ".runtime/api-ci.jar"])
            command.assert_not_called()
        def build(arguments, **kwargs):
            result = self.docker(arguments, **kwargs)
            if arguments[1] == "start":
                create = next(call for call in self.calls if call[1] == "create")
                mount = next(item for item in create if item.startswith("type=bind,source=") and item.endswith(",target=/workspace"))
                workspace = Path(mount.removeprefix("type=bind,source=").removesuffix(",target=/workspace"))
                jar_path = workspace / "target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
                self.make_ci_outputs(workspace, jar_path, b"isolated-build")
            return result
        output = self.root / ".runtime/p5/exported.jar"
        self.execute(["--local", "--export-jar", ".runtime/p5/exported.jar"], docker=build)
        self.assertTrue(output.is_file())
        with zipfile.ZipFile(output) as jar:
            self.assertEqual(jar.read("BOOT-INF/classes/Fixture.class"), b"isolated-build")
        self.assertTrue((output.parent / "ci-source-manifest.json").is_file())
        self.assertTrue((output.parent / "final-jar-evidence.json").is_file())

    def test_export_rejects_missing_or_failed_reports_and_existing_sidecar_without_jar(self):
        workspace = self.root / "isolated-build"
        artifact = workspace / "target/buildcare-p0-api-0.1.0-SNAPSHOT.jar"
        self.make_ci_outputs(workspace, artifact, b"fixture")
        report = workspace / "target/failsafe-reports/TEST-Integration.xml"
        report.write_text('<testsuite tests="3" failures="1" errors="0" skipped="0"/>', encoding="utf-8")
        destination = Path(".runtime/rejected/api-ci.jar")
        with self.assertRaisesRegex(ValueError, "全绿"):
            ci.export_ci_jar(self.root, workspace, artifact, destination)
        self.assertFalse((self.root / destination).exists())
        report.unlink()
        with self.assertRaisesRegex(ValueError, "缺少"):
            ci.export_ci_jar(self.root, workspace, artifact, destination)
        self.assertFalse((self.root / destination).exists())
        self.make_ci_outputs(workspace, artifact, b"fixture")
        prior = self.root / ".runtime/rejected/ci-source-manifest.json"
        prior.parent.mkdir(parents=True)
        prior.write_text("historical fixture", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "不覆盖"):
            ci.export_ci_jar(self.root, workspace, artifact, destination)
        self.assertEqual(prior.read_text(encoding="utf-8"), "historical fixture")
        self.assertFalse((self.root / destination).exists())

    def test_hosted_requires_exact_workspace_and_runs_same_isolation(self):
        environment = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "GITHUB_WORKSPACE": str(self.root)}
        with patch.object(ci.sys, "platform", "linux"), patch.dict(os.environ, environment, clear=True):
            self.execute([])
        self.assertTrue(any(call[1:3] == ["network", "create"] and "--internal" in call for call in self.calls))
        environment["GITHUB_WORKSPACE"] = str(self.root / "elsewhere")
        with patch.object(ci.sys, "platform", "linux"), patch.dict(os.environ, environment, clear=True), patch.object(ci, "run") as command:
            with self.assertRaises(SystemExit):
                ci.main([])
            command.assert_not_called()

    def test_local_empty_database_only_fixture_env_and_temporary_source_mounts(self):
        self.execute()
        mysql = next(call for call in self.calls if call[1] == "run")
        maven = next(call for call in self.calls if call[1] == "create")
        self.assertIn("--skip-log-bin", mysql)
        self.assertIn("--tmpfs", mysql)
        self.assertNotIn("--publish", mysql)
        self.assertNotIn("-p", mysql)
        self.assertFalse(any("--env-file" in call for call in self.calls))
        self.assertTrue(all(".env" not in argument for call in self.calls for argument in call))
        mounts = [maven[index + 1] for index, part in enumerate(maven[:-1]) if part == "--mount"]
        self.assertEqual(len(mounts), 2)
        self.assertTrue(all("buildcare-ci-api-" in mount for mount in mounts))
        self.assertFalse(any(str(self.root) in mount for mount in mounts))
        self.assertEqual((self.root / ".env").read_text(), "DO_NOT_READ=fixture-only")
        deleted = [call[-1] for call in self.calls if call[1:3] == ["rm", "-f"] or call[1:3] == ["network", "rm"]]
        self.assertEqual(set(deleted), {self.identifier, self.identifier + "-mysql", self.identifier + "-maven"})

    def test_failure_still_cleans_only_matching_random_resources(self):
        def fail(arguments, **kwargs):
            result = self.docker(arguments, **kwargs)
            if arguments[1] == "start":
                raise RuntimeError("fixture Maven failed")
            return result
        with self.assertRaises(RuntimeError):
            self.execute(docker=fail)
        self.assertEqual(len([call for call in self.calls if call[1:3] == ["rm", "-f"]]), 2)
        self.assertTrue(any(call[1:3] == ["network", "rm"] for call in self.calls))

    def test_notification_upgrade_database_is_separate_scoped_and_prepared_before_maven(self):
        self.execute()
        preparations = [call for call in self.calls if call[1] == "exec" and "CREATE DATABASE nux_buildcare_notification_upgrade" in call[-1]]
        self.assertEqual(len(preparations), 1)
        provision = preparations[0]
        self.assertEqual(provision[2], self.identifier + "-mysql")
        self.assertIn('MYSQL_PWD="$MYSQL_ROOT_PASSWORD"', provision[5])
        self.assertIn("-uroot", provision[5])
        self.assertIn('"$1"', provision[5])
        self.assertEqual(provision[-1], "CREATE DATABASE nux_buildcare_notification_upgrade CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON nux_buildcare_notification_upgrade.* TO 'buildcare_test'@'%';")
        self.assertNotIn("IF NOT EXISTS", provision[-1])
        self.assertNotIn("nux_buildcare_test", provision[-1])
        self.assertNotIn("WITH GRANT OPTION", provision[-1])
        self.assertNotIn("ON *.*", provision[-1])
        maven = next(call for call in self.calls if call[1] == "create")
        expected = "TEST_NOTIFICATION_UPGRADE_DB_URL=jdbc:mysql://mysql:3306/nux_buildcare_notification_upgrade?useUnicode=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&sslMode=DISABLED"
        self.assertEqual(maven.count(expected), 1)
        self.assertTrue(any(part.startswith("TEST_DB_URL=jdbc:mysql://mysql:3306/nux_buildcare_test?") for part in maven))
        self.assertLess(self.calls.index(provision), self.calls.index(maven))

    def test_notification_upgrade_setup_failure_never_starts_tests_and_still_cleans_fixture(self):
        def fail(arguments, **kwargs):
            result = self.docker(arguments, **kwargs)
            if arguments[1] == "exec" and "CREATE DATABASE nux_buildcare_notification_upgrade" in arguments[-1]:
                raise RuntimeError("fixture upgrade schema failed")
            return result
        with self.assertRaisesRegex(RuntimeError, "upgrade schema"):
            self.execute(docker=fail)
        self.assertFalse(any(call[1] == "create" for call in self.calls))
        self.assertFalse(any(call[1] == "start" for call in self.calls))
        self.assertIn(["docker", "rm", "-f", self.identifier + "-mysql"], self.calls)
        self.assertIn(["docker", "network", "rm", self.identifier], self.calls)

    def test_container_exit_failure_is_not_reported_as_success(self):
        def failed_exit(arguments, **kwargs):
            result = self.docker(arguments, **kwargs)
            return subprocess.CompletedProcess(arguments, 0, b"1\n", b"") if arguments[1] == "inspect" else result
        with self.assertRaisesRegex(RuntimeError, "Maven"):
            self.execute(docker=failed_exit)

    def test_foreign_resource_label_is_never_deleted(self):
        def foreign(arguments, **kwargs):
            result = self.docker(arguments, **kwargs)
            if arguments[1:3] == ["container", "inspect"] and arguments[-1].endswith("-mysql"):
                return subprocess.CompletedProcess(arguments, 0, b"someone-else\n", b"")
            return result
        with self.assertRaisesRegex(RuntimeError, "清理"):
            self.execute(docker=foreign)
        self.assertNotIn(["docker", "rm", "-f", self.identifier + "-mysql"], self.calls)
        self.assertIn(["docker", "rm", "-f", self.identifier + "-maven"], self.calls)

    def test_cleanup_missing_resource_is_ok_but_unavailable_engine_fails(self):
        for error, raises in ((b"Error: No such object: " + self.identifier.encode(), False),
                              (b"Error response from daemon: network " + self.identifier.encode() + b" not found", False),
                              (b"Cannot connect to Docker", True)):
            with self.subTest(error=error), patch.object(ci, "run", return_value=subprocess.CompletedProcess([], 1, b"", error)):
                if raises:
                    with self.assertRaises(RuntimeError):
                        ci.cleanup(self.identifier, ())
                else:
                    ci.cleanup(self.identifier, ())

    def test_staging_ignores_root_credentials_and_build_output(self):
        target = self.root / "services/api/target"
        target.mkdir()
        (target / "stale.jar").write_bytes(b"fixture")
        destination = self.root / "staged"
        ci.stage_sources(destination)
        self.assertEqual({item.name for item in destination.iterdir()}, {"pom.xml", "src"})
        self.assertEqual((destination / "src/main/Fixture.java").read_text(), "class Fixture {}")

    def test_staging_rejects_secret_name_and_hardlink_before_docker(self):
        secret = self.root / "services/api/src/main/.env"
        secret.write_text("fixture-only")
        with patch.object(ci, "run") as command:
            with self.assertRaises(ValueError):
                ci.main(["--local"])
            command.assert_not_called()
        secret.unlink()
        os.link(self.root / "services/api/src/main/Fixture.java", self.root / "services/api/src/main/Linked.java")
        with patch.object(ci, "run") as command:
            with self.assertRaises(ValueError):
                ci.main(["--local"])
            command.assert_not_called()

    def test_optional_cache_is_fixed_project_directory(self):
        self.execute(["--local", "--keep-cache"])
        self.assertTrue((self.root / ".runtime/ci-api/m2").is_dir())
        maven = next(call for call in self.calls if call[1] == "create")
        self.assertIn("type=bind,source=" + str(self.root / ".runtime/ci-api/m2") + ",target=/ci-cache", maven)

    @unittest.skipUnless(os.name == "nt" or shutil.which("pwsh"), "本机没有 PowerShell")
    def test_powershell_entry_uses_runner_for_integration_and_no_config_for_package(self):
        script = Path(__file__).parent / "maven.ps1"
        self.assertNotIn("prepare_env", script.read_text(encoding="utf-8-sig"))
        target = self.root / "tools/dev/maven.ps1"
        target.parent.mkdir(parents=True)
        target.write_bytes(script.read_bytes())
        output = self.root / "arguments.json"
        shell = "powershell.exe" if os.name == "nt" else "pwsh"
        harness = """
$ErrorActionPreference='Stop'
function python { [IO.File]::WriteAllText($env:FIXTURE_OUTPUT,(ConvertTo-Json -InputObject @($args) -Compress)); $global:LASTEXITCODE=0 }
function docker { [IO.File]::WriteAllText($env:FIXTURE_OUTPUT,(ConvertTo-Json -InputObject @($args) -Compress)); $global:LASTEXITCODE=0 }
& $env:FIXTURE_SCRIPT __SWITCHES__
"""
        for switches in ("-Integration", "-Integration -KeepIntegrationCache", ""):
            result = subprocess.run([shell, "-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", harness.replace("__SWITCHES__", switches)], env=dict(os.environ, FIXTURE_OUTPUT=str(output), FIXTURE_SCRIPT=str(target)), capture_output=True, timeout=30)
            self.assertEqual(result.returncode, 0, "PowerShell专用替身入口失败：" + result.stderr.decode("utf-8", errors="replace"))
            arguments = json.loads(output.read_text(encoding="utf-8-sig"))
            if switches:
                self.assertEqual(arguments[:5], ["-X", "utf8", "-B", "tools/dev/ci_api.py", "--local"])
                self.assertEqual("--keep-cache" in arguments, "KeepIntegrationCache" in switches)
            else:
                self.assertEqual(arguments[:4], ["run", "--rm", "--network", "bridge"])
                self.assertNotIn("--env-file", arguments)
                self.assertEqual(arguments[-1], "package")
                self.assertNotIn("test", arguments)


if __name__ == "__main__":
    unittest.main()
