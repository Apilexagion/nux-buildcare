"""备份/恢复边界：专用临时仓库、虚构凭证与 Docker/数据库替身；不读真实环境。"""
from __future__ import annotations

from contextlib import ExitStack, redirect_stdout, redirect_stderr
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import backup
import backup_safety as safety
import verify_backup as verify


def fixture_dump(*, p1=False, p2=False, p3=False, p4=False, p5_archive=False, p5_v11=False, p5=False, wrapped=False):
    tables = verify.P5_TABLES if p5 else verify.P5_V11_TABLES if p5_v11 else verify.P5_ARCHIVE_TABLES if p5_archive else verify.P4_TABLES if p4 else verify.P3_TABLES if p3 else verify.P2_TABLES if p2 else verify.P1_TABLES if p1 else verify.P0_TABLES
    body = "/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;\n/*!40101 SET NAMES utf8mb4 */;\n"
    for name in sorted(tables):
        body += f"DROP TABLE IF EXISTS `{name}`;\nCREATE TABLE `{name}` (`id` int NOT NULL, `value` varchar(500)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n"
        body += f"LOCK TABLES `{name}` WRITE;\n/*!40000 ALTER TABLE `{name}` DISABLE KEYS */;\nINSERT INTO `{name}` VALUES (1,'fixture; USE mysql;'),(-2,NULL);\n/*!40000 ALTER TABLE `{name}` ENABLE KEYS */;\nUNLOCK TABLES;\n"
    if p1 or p2 or p3 or p4 or p5_archive or p5_v11 or p5:
        for name in sorted(verify.SCHEMA_TRIGGERS[tables]):
            ddl = verify.TRIGGERS[name]
            if wrapped:
                body += "/*!50003 SET @saved_cs_client=@@character_set_client */;\n/*!50003 SET character_set_client=utf8mb4 */;\nDELIMITER ;;\n"
                body += "/*!50003 CREATE*/ /*!50017 DEFINER=`fixture-user`@`%`*/ /*!50003 " + ddl[len("CREATE "):] + " */;;\nDELIMITER ;\n"
                body += "/*!50003 SET character_set_client=@saved_cs_client */;\n"
            else:
                body += ddl + ";\n"
    return body


class BackupTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="buildcare-backup-test-")
        self.root = Path(self.temp.name).absolute()
        (self.root / "infra").mkdir()
        (self.root / "infra/compose.p0.yml").write_text("fixture: not-a-deployment\n", encoding="utf-8")
        (self.root / ".env").write_text("MYSQL_PASSWORD=fixture-only-never-real\n", encoding="utf-8")
        (self.root / "backups").mkdir()
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.stack.enter_context(patch.object(verify, "ROOT", self.root))

    def tearDown(self):
        self.assertTrue(self.root.name.startswith("buildcare-backup-test-"))
        self.temp.cleanup()

    def stored(self, *, p1=False):
        path = self.root / "backups/20261207T000000Z"
        path.mkdir()
        data = fixture_dump(p1=p1, wrapped=p1).encode("utf-8")
        config = b"MYSQL_PASSWORD=fixture-only-never-real\n"
        (path / "database.sql").write_bytes(data)
        (path / "configuration.env").write_bytes(config)
        manifest = {"createdAt": path.name, "database": "nux_buildcare", "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "configurationSha256": hashlib.sha256(config).hexdigest()}
        (path / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        return path

    def test_p0_and_p1_dump_plan_preserves_data_and_only_rebuilds_reviewed_triggers(self):
        for p1 in (False, True):
            plan = verify.normalize_dump(fixture_dump(p1=p1, wrapped=p1))
            self.assertEqual(set(plan.rows), verify.P1_TABLES if p1 else verify.P0_TABLES)
            self.assertEqual(set(plan.rows.values()), {2})
            self.assertIn(b"'fixture; USE mysql;'", plan.table_sql)
            self.assertNotIn(b"CREATE TRIGGER", plan.table_sql)
            self.assertNotIn(b"DEFINER", plan.trigger_sql)
            self.assertNotIn(b"DELIMITER", plan.trigger_sql)
            self.assertEqual(set(plan.trigger_names), set(verify.P1_TRIGGER_NAMES) if p1 else set())

    def test_trigger_whitelist_matches_current_reviewed_migration(self):
        source = Path(__file__).absolute().parents[2] / "services/api/src/main/resources/db/migration/V3__personnel_rbac_and_immutable_audit.sql"
        names = []
        for statement in verify.dump_statements(source.read_text(encoding="utf-8")):
            tokens = list(verify.tokenize(statement))
            if len(tokens) > 1 and [x[1].upper() for x in tokens[:2]] == ["CREATE", "TRIGGER"]:
                names.append(verify.checked_trigger(tokens))
        self.assertEqual(set(names), set(verify.P1_TRIGGER_NAMES))

    def test_p2_dump_accepts_eleven_tables_and_eight_exact_triggers_without_weakening_p1(self):
        plan = verify.normalize_dump(fixture_dump(p2=True, wrapped=True))
        self.assertEqual(set(plan.rows), verify.P2_TABLES)
        self.assertEqual(len(plan.rows), 11)
        self.assertEqual(set(plan.trigger_names), set(verify.P2_TRIGGER_NAMES))
        self.assertEqual(len(plan.trigger_names), 8)
        self.assertNotIn(b"DEFINER", plan.trigger_sql)
        self.assertEqual(set(verify.normalize_dump(fixture_dump(p1=True)).trigger_names), verify.P1_TRIGGER_NAMES)
        for incomplete in (fixture_dump(p1=True) + verify.TRIGGERS["projects_versions"] + ";",
                           fixture_dump(p2=True).replace(verify.TRIGGERS["project_audit_no_delete"] + ";\n", ""),
                           fixture_dump(p2=True).replace("`project_audit_events`", "`other_audit_events`")):
            with self.assertRaises(verify.VerificationError):
                verify.normalize_dump(incomplete)

    def test_p2_trigger_whitelist_matches_reviewed_project_migration(self):
        folder = Path(__file__).absolute().parents[2] / "services/api/src/main/resources/db/migration"
        sources = sorted(folder.glob("V[34]__*.sql"))
        self.assertEqual(len(sources), 2)
        names = []
        for source in sources:
            for statement in verify.dump_statements(source.read_text(encoding="utf-8")):
                tokens = list(verify.tokenize(statement))
                if len(tokens) > 1 and [x[1].upper() for x in tokens[:2]] == ["CREATE", "TRIGGER"]:
                    names.append(verify.checked_trigger(tokens))
        self.assertEqual(set(names), set(verify.P2_TRIGGER_NAMES))

    def test_p3_complete_schema_and_immutable_trigger_whitelist_matches_migrations(self):
        plan = verify.normalize_dump(fixture_dump(p3=True, wrapped=True))
        self.assertEqual(set(plan.rows), verify.P3_TABLES)
        self.assertEqual(len(plan.rows), 28)
        self.assertEqual(len(plan.trigger_names), 24)
        self.assertEqual(set(plan.trigger_names), set(verify.P3_TRIGGER_NAMES))
        source = Path(__file__).absolute().parents[2] / "services/api/src/main/resources/db/migration"
        names = []
        for version in range(3, 8):
            files = list(source.glob(f"V{version}__*.sql"))
            self.assertEqual(len(files), 1)
            for statement in verify.dump_statements(files[0].read_text(encoding="utf-8")):
                tokens = list(verify.tokenize(statement))
                if len(tokens) > 1 and [x[1].upper() for x in tokens[:2]] == ["CREATE", "TRIGGER"]:
                    names.append(verify.checked_trigger(tokens))
        self.assertEqual(set(names), set(plan.trigger_names))
        with self.assertRaises(verify.VerificationError):
            verify.normalize_dump(fixture_dump(p2=True) + verify.TRIGGERS["file_events_no_delete"] + ";")

    def test_p4_complete_schema_and_exact_trigger_whitelist_match_all_reviewed_migrations(self):
        plan = verify.normalize_dump(fixture_dump(p4=True, wrapped=True))
        self.assertEqual(set(plan.rows), verify.P4_TABLES)
        self.assertEqual(len(plan.rows), 33)
        self.assertEqual(set(plan.trigger_names), verify.P4_TRIGGER_NAMES)
        self.assertEqual(len(plan.trigger_names), 33)
        folder = Path(__file__).absolute().parents[2] / "services/api/src/main/resources/db/migration"
        names, tables = [], set()
        import re
        for version in range(1, 10):
            sources = list(folder.glob(f"V{version}__*.sql"))
            self.assertEqual(len(sources), 1)
            source = sources[0].read_text(encoding="utf-8")
            tables.update(re.findall(r"CREATE TABLE\s+([a-z_0-9]+)", source, re.I))
            for statement in verify.dump_statements(source):
                tokens = list(verify.tokenize(statement))
                if len(tokens) > 1 and [x[1].upper() for x in tokens[:2]] == ["CREATE", "TRIGGER"]:
                    names.append(verify.checked_trigger(tokens))
        self.assertEqual(tables | {"flyway_schema_history"}, verify.P4_TABLES)
        self.assertEqual(set(names), set(plan.trigger_names))
        self.assertEqual(len(names), len(plan.trigger_names))
        self.assertNotIn(b"DEFINER", plan.trigger_sql)

    def test_p4_rejects_partial_or_mixed_stage_objects_and_mutated_immutable_history(self):
        p4, p3 = fixture_dump(p4=True), fixture_dump(p3=True)
        extra = verify.TRIGGERS["super_deleted_records_no_delete"]
        cases = [p3 + extra + ";", p4.replace(extra + ";\n", ""), p4 + extra + ";",
                 p4.replace("`super_deleted_records`", "`other_deleted_records`"),
                 p4.replace(verify.TRIGGERS["aftersales_versions"], verify.TRIGGERS["aftersales_versions"].replace("+1", "+2")),
                 p4.replace("BEFORE UPDATE ON super_data_revisions", "BEFORE DELETE ON super_data_revisions")]
        for source in cases:
            with self.subTest(case=cases.index(source)), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(source)
        # 相同新表+P3触发器，或仅V8的中间结构，都不能冒充已审阅P4完整备份。
        for table in verify.P4_TABLES - verify.P3_TABLES:
            incomplete = p4.replace(f"CREATE TABLE `{table}`", f"CREATE TABLE `unknown_{table}`")
            with self.subTest(table=table), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(incomplete)
        for older, expected in ((fixture_dump(), 0), (fixture_dump(p1=True), 5), (fixture_dump(p2=True), 8), (p3, 24)):
            self.assertEqual(len(verify.normalize_dump(older).trigger_names), expected)

    def test_p5_archive_and_notification_stages_match_all_forward_migrations(self):
        folder = Path(__file__).absolute().parents[2] / "services/api/src/main/resources/db/migration"
        import re
        for version, options, expected_tables, expected_triggers in (
                (10, {"p5_archive": True}, verify.P5_ARCHIVE_TABLES, verify.P5_ARCHIVE_TRIGGER_NAMES),
                (11, {"p5_v11": True}, verify.P5_V11_TABLES, verify.P5_V11_TRIGGER_NAMES),
                (12, {"p5": True}, verify.P5_TABLES, verify.P5_TRIGGER_NAMES)):
            plan = verify.normalize_dump(fixture_dump(**options, wrapped=True))
            self.assertEqual(set(plan.rows), expected_tables)
            self.assertEqual(set(plan.trigger_names), expected_triggers)
            self.assertEqual((len(plan.rows), len(plan.trigger_names)), {10: (37, 37), 11: (40, 43), 12: (41, 45)}[version])
            names, tables = [], set()
            for migration in range(1, version + 1):
                sources = list(folder.glob(f"V{migration}__*.sql"))
                self.assertEqual(len(sources), 1)
                source = sources[0].read_text(encoding="utf-8")
                tables.update(re.findall(r"CREATE TABLE\s+([a-z_0-9]+)", source, re.I))
                for statement in verify.dump_statements(source):
                    tokens = list(verify.tokenize(statement))
                    if len(tokens) > 1 and [x[1].upper() for x in tokens[:2]] == ["CREATE", "TRIGGER"]:
                        names.append(verify.checked_trigger(tokens))
            self.assertEqual(tables | {"flyway_schema_history"}, expected_tables)
            self.assertEqual(set(names), expected_triggers)
            self.assertEqual(len(names), len(expected_triggers))

    def test_p5_rejects_partial_mixed_mutated_or_duplicate_archive_and_notification_history(self):
        p4, archive, v11, complete = fixture_dump(p4=True), fixture_dump(p5_archive=True), fixture_dump(p5_v11=True), fixture_dump(p5=True)
        receipt = verify.TRIGGERS["file_archive_receipts_no_update"]
        notification = verify.TRIGGERS["notification_attempts_no_delete"]
        cases = [p4 + receipt + ";", archive + notification + ";",
                 complete.replace(receipt + ";\n", ""), complete + notification + ";",
                 complete.replace(notification, notification.replace("BEFORE DELETE", "AFTER DELETE")),
                 complete.replace("`notification_daily_items`", "`unknown_daily_items`"),
                 complete.replace("`file_archive_receipts`", "`unknown_receipts`")]
        for source in cases:
            with self.subTest(case=cases.index(source)), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(source)
        # V10独立归档中间阶段仍可恢复，但不能混入V11的部分表或trigger。
        self.assertEqual(len(verify.normalize_dump(archive).trigger_names), 37)
        self.assertEqual(len(verify.normalize_dump(v11).trigger_names), 43)
        self.assertEqual(len(verify.normalize_dump(complete).trigger_names), 45)
        self.assertEqual(len(verify.normalize_dump(p4).trigger_names), 33)

    def test_trigger_keyword_case_and_comments_normalize_but_string_content_is_exact(self):
        ddl = verify.TRIGGERS["personnel_audit_no_update"]
        variant = ddl.replace("CREATE TRIGGER", "create /* fixture */ trigger").replace(" BEFORE UPDATE ON ", " before update on ")
        self.assertEqual(verify.checked_trigger(list(verify.tokenize(variant))), "personnel_audit_no_update")
        with self.assertRaises(verify.VerificationError):
            verify.checked_trigger(list(verify.tokenize(ddl.replace("Audit events", "audit events"))))

    def test_trigger_changes_unknown_names_pasted_statements_and_version_comments_fail(self):
        ddl = verify.TRIGGERS["personnel_audit_no_update"]
        bad = [ddl.replace("personnel_audit_no_update", "evil_trigger"), ddl.replace("BEFORE", "AFTER"), ddl.replace("personnel_audit_events", "p0_users"), ddl.replace("45000", "45001"), ddl + " CALL evil()", ddl.replace("SIGNAL", "/*!50003 SIGNAL */ /*!50003 CALL evil() */"), ddl.replace("Audit events are immutable", "Audit events are immutable; DROP DATABASE mysql"), ddl.replace("SIGNAL SQLSTATE", "BEGIN SIGNAL SQLSTATE") + "; END"]
        for modified in bad:
            with self.subTest(case=bad.index(modified)), self.assertRaises(verify.VerificationError):
                verify.checked_trigger(list(verify.tokenize(modified)))

    def test_missing_duplicate_or_extra_triggers_are_rejected(self):
        ddl = verify.TRIGGERS["p0_users_versions"]
        complete = fixture_dump(p1=True)
        for invalid in [complete.replace(ddl + ";\n", ""), complete + ddl + ";", fixture_dump() + ddl + ";"]:
            with self.assertRaises(verify.VerificationError):
                verify.normalize_dump(invalid)

    def test_rejects_client_global_file_charset_mode_and_query_execution(self):
        invalid = ["USE mysql;", "CREATE DATABASE evil;", "DROP DATABASE nux_buildcare;", "SOURCE /tmp/evil;", "\\! echo evil\n", "/*!999999 USE mysql */;", "SET GLOBAL log_bin_trust_function_creators=1;", "SET @@SESSION.sql_log_bin=0;", "SET @evil=1;", "SET NAMES latin1;", "SET SQL_MODE='NO_BACKSLASH_ESCAPES';", "SET SQL_MODE='ANSI_QUOTES';", "SELECT 1 INTO OUTFILE '/tmp/x';", "DELIMITER $$\nSELECT 1$$\nDELIMITER ;\n"]
        for sql in invalid:
            with self.subTest(case=invalid.index(sql)), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(fixture_dump() + sql)

    def test_drops_known_dump_environment_wrappers_instead_of_executing_them(self):
        wrapper = "/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */; SET TIME_ZONE='+00:00'; SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO'; SET @saved_sql_mode=@@sql_mode; SET sql_mode='STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION'; SET sql_mode=@saved_sql_mode; SET SQL_MODE=@OLD_SQL_MODE;"
        plan = verify.normalize_dump(wrapper + fixture_dump())
        self.assertNotIn(b"@OLD", plan.table_sql)
        self.assertNotIn(b"@saved", plan.table_sql)
        self.assertTrue(plan.table_sql.startswith(b"SET NAMES utf8mb4;\nSET SESSION SQL_MODE='NO_AUTO_VALUE_ON_ZERO';"))

    def test_rejects_arbitrary_table_storage_cross_schema_and_insert_expressions(self):
        source = fixture_dump()
        for bad in [source.replace("`p0_users`", "`unknown_table`"), source.replace("ENGINE=InnoDB", "ENGINE=FEDERATED"), source + "ALTER TABLE p0_users ADD COLUMN evil int;", source.replace("VALUES (1,", "VALUES (SLEEP(1),"), source.replace("VALUES (1,", "VALUES ((SELECT 1),"), source.replace("VALUES (1,", "VALUES (LOAD_FILE('/tmp/x'),"), source.replace("INSERT INTO `p0_users`", "INSERT INTO `mysql`.`p0_users`"), source.replace("ENGINE=InnoDB", "ENGINE=InnoDB DATA DIRECTORY='/tmp/x'")]:
            with self.subTest(case=bad[:20]), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(bad)

    def test_read_backup_checks_configuration_hash_without_restoring_configuration(self):
        directory = self.stored(p1=True)
        target, manifest, plan, rows = verify.read_backup(directory.name)
        self.assertEqual(target, directory)
        self.assertEqual(len(rows), 10)
        self.assertNotIn(b"fixture-only-never-real", plan.table_sql + plan.trigger_sql)
        (directory / "configuration.env").write_bytes(b"changed-fixture-only")
        with self.assertRaises(verify.VerificationError):
            verify.read_backup(directory.name)

    def test_missing_configuration_hash_or_drifting_manifest_metadata_cannot_pass(self):
        directory = self.stored()
        manifest_path = directory / "manifest.json"
        original = json.loads(manifest_path.read_text(encoding="utf-8"))
        for invalid in ({name:value for name,value in original.items() if name != "configurationSha256"}, dict(original, expectedTableRowCounts={"p0_users": 999}), dict(original, expectedTriggerNames=["unexpected_trigger"])):
            manifest_path.write_text(json.dumps(invalid), encoding="utf-8")
            with self.assertRaises(verify.VerificationError):
                verify.read_backup(directory.name)

    def test_arbitrary_generated_or_default_function_is_rejected(self):
        for expression in ("DEFAULT (unknown_function())", "GENERATED ALWAYS AS (load_file('/fixture-only'))", "DEFAULT (SLEEP(1))"):
            source = fixture_dump().replace("`id` int NOT NULL", "`id` int " + expression)
            with self.subTest(expression=expression), self.assertRaises(verify.VerificationError):
                verify.normalize_dump(source)

    def test_hardlinked_inputs_are_rejected_before_read(self):
        directory = self.stored()
        for filename in ("database.sql", "manifest.json", "configuration.env"):
            original = directory / filename
            other = self.root / ("hardlink-" + filename)
            os.link(original, other)
            try:
                with self.assertRaises(safety.BackupPathError):
                    verify.read_backup(directory.name)
            finally:
                other.unlink()

    def test_parent_escape_network_paths_and_metadata_reparse_are_rejected(self):
        directory = self.stored()
        for value in ["backups/../backups/" + directory.name, r"\\fixture.invalid\share\20261207T000000Z"]:
            with self.assertRaises((safety.BackupPathError, verify.VerificationError)):
                verify.read_backup(value)
        from types import SimpleNamespace
        original = Path.lstat
        def marked(path):
            info = original(path)
            return SimpleNamespace(st_mode=info.st_mode, st_nlink=info.st_nlink, st_file_attributes=0x400) if path == directory.parent else info
        with patch.object(Path, "lstat", marked), self.assertRaises(safety.BackupPathError):
            verify.read_backup(directory.name)

    def test_real_junction_or_symlink_ancestor_is_rejected_without_touching_target(self):
        target = self.root / "link-target"
        target.mkdir()
        link = self.root / "link-alias"
        if os.name == "nt":
            subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-Command", "New-Item -ItemType Junction -Path $env:BUILDCARE_TEST_LINK -Target $env:BUILDCARE_TEST_TARGET | Out-Null"], env=dict(os.environ, BUILDCARE_TEST_LINK=str(link), BUILDCARE_TEST_TARGET=str(target)), check=True, capture_output=True)
        else:
            link.symlink_to(target, target_is_directory=True)
        try:
            with self.assertRaises(safety.BackupPathError):
                safety.checked_path(link / "configuration.env", missing=True)
            self.assertEqual(list(target.iterdir()), [])
        finally:
            link.rmdir() if os.name == "nt" else link.unlink()

    def test_backup_keeps_raw_dump_and_writes_success_manifest_last_without_config_output(self):
        raw = fixture_dump(p1=True, wrapped=True).encode()
        with patch.object(verify, "verify_container") as ownership, patch.object(backup, "create_private_directory", side_effect=lambda path: path.mkdir(mode=0o700)), patch.object(backup.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, raw, b"")) as process:
            destination = backup.create_backup(self.root, "20261207T010000Z")
        ownership.assert_called_once_with(self.root)
        self.assertEqual((destination / "database.sql").read_bytes(), raw)
        manifest = json.loads((destination / "manifest.json").read_text())
        self.assertFalse(manifest["restoreVerified"])
        self.assertTrue(manifest["containsSecrets"])
        self.assertEqual(len(manifest["expectedTriggerNames"]), 5)
        arguments = process.call_args[0][0]
        self.assertIn("--project-name", arguments)
        self.assertIn("--set-gtid-purged=OFF", arguments[-1])
        self.assertNotIn("fixture-only-never-real", " ".join(arguments))

    def test_bad_dump_preserves_raw_sample_without_creating_success_manifest(self):
        raw = b"USE mysql;"
        with patch.object(verify, "verify_container"), patch.object(backup, "create_private_directory", side_effect=lambda path: path.mkdir()), patch.object(backup.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, raw, b"")):
            with self.assertRaises(verify.VerificationError):
                backup.create_backup(self.root, "20261207T020000Z")
        path = self.root / "backups/20261207T020000Z"
        self.assertEqual((path / "database.sql").read_bytes(), raw)
        self.assertFalse((path / "manifest.json").exists())
        self.assertFalse((path / "configuration.env").exists())

    def test_restore_imports_data_as_app_and_only_static_trigger_ddl_as_root(self):
        directory = self.stored(p1=True)
        calls = []
        def database(schema, sql, root=False):
            calls.append((schema, sql, root))
            # 模拟与 Python 排序不同的数据库排序；集合相同应成功，仍逐项校验数量和名称。
            return ("\n".join(sorted(verify.P1_TRIGGER_NAMES, reverse=True)) + "\n").encode() if sql.startswith(b"SELECT TRIGGER_NAME") else b""
        snapshot = {"tableRowCounts": {name: 2 for name in verify.P1_TABLES}, "migrationHistory": {"present": True}}
        stream = io.StringIO()
        with patch.object(sys, "argv", ["verify_backup.py", directory.name]), patch.object(verify, "verify_container"), patch.object(verify, "database", side_effect=database), patch.object(verify, "snapshot", return_value=snapshot), redirect_stdout(stream):
            result = verify.main()
        self.assertEqual(result, 0)
        imports = [(sql, root) for schema, sql, root in calls if b"CREATE TABLE" in sql or b"CREATE TRIGGER" in sql]
        self.assertEqual(len(imports), 2)
        self.assertFalse(imports[0][1])
        self.assertTrue(imports[1][1])
        self.assertNotIn(b"DEFINER", imports[1][0])
        self.assertNotIn("fixture-only-never-real", stream.getvalue())
        self.assertTrue(all(schema is None or schema.startswith("nux_buildcare_restore_") for schema, sql, root in calls))

    def test_trigger_failure_never_claims_restore_success_and_keeps_new_db(self):
        directory = self.stored(p1=True)
        def database(schema, sql, root=False):
            if b"CREATE TRIGGER" in sql:
                raise verify.VerificationError("触发器创建失败。")
            return b""
        stream = io.StringIO()
        with patch.object(sys, "argv", ["verify_backup.py", directory.name]), patch.object(verify, "verify_container"), patch.object(verify, "database", side_effect=database), patch.object(verify, "snapshot") as snapshot, redirect_stdout(stream), redirect_stderr(stream):
            result = verify.main()
        self.assertEqual(result, 1)
        snapshot.assert_not_called()
        evidence = json.loads(next((self.root / ".private").glob("restore-verification-*.json")).read_text(encoding="utf-8"))
        self.assertEqual(evidence["outcome"], "FAILED")
        self.assertTrue(evidence["restoreDatabaseRetained"])
        self.assertEqual(evidence["stage"], "CREATE_REVIEWED_TRIGGERS_IN_NEW_DATABASE")

    def test_output_files_are_exclusive_and_evidence_identifiers_cannot_escape(self):
        target = self.root / "exclusive"
        safety.write_exclusive(target, b"first")
        with self.assertRaises(FileExistsError):
            safety.write_exclusive(target, b"second")
        self.assertEqual(target.read_bytes(), b"first")
        with self.assertRaises(verify.VerificationError):
            verify.write_evidence({}, "../../outside")


if __name__ == "__main__":
    unittest.main()
