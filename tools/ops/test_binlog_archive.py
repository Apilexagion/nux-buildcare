"""本地边界测试；不连接任何MySQL或读取部署配置。"""
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid
import zlib

import binlog_archive as b


IDENTITY = {"mysqlVersion": "8.4.9", "sourceUuid": "f2fa718b-d28c-4d2f-aebd-4be1039c7df4",
            "sourceServerId": 7, "schema": "nux_buildcare", "binlogFormat": "ROW", "binlogChecksum": "CRC32", "gtidMode": "OFF"}


def event(kind, body, position):
    size = 19 + len(body) + 4
    header = struct.pack("<IBIIIH", 1, kind, 7, size, position + size, 0)
    data = header + body
    return data + struct.pack("<I", zlib.crc32(data) & 0xFFFFFFFF)


def raw(name="buildcare-bin.000001", *, closed=True):
    data = b"\xfebin"
    data += event(15, b"format", len(data))
    data += event(16, struct.pack("<Q", 123), len(data))
    if closed:
        data += event(4, struct.pack("<Q", 4) + b.successor(name).encode(), len(data))
    return data


class Fake:
    data = {"connectionServerId": 17}
    tools = {"mysqlbinlog": Path("mysqlbinlog")}

    def source(self):
        return IDENTITY

    def logs(self):
        return {"buildcare-bin.000001": len(raw()), "buildcare-bin.000002": 4}

    def connection(self, tool):
        return [tool, "--ssl-mode=VERIFY_IDENTITY"]

    def run(self, command, *, output=None, **kwargs):
        if output is not None and hasattr(output, "write"):
            output.write(b"-- explicit isolated replay fixture\n")
        if "--raw" in command:
            destination = Path(next(value.split("=", 1)[1] for value in command if value.startswith("--result-file=")))
            (destination / command[-1]).write_bytes(raw(command[-1]))
        return b""


class Tests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.snapshot = self.root / "baseline"
        self.snapshot.mkdir()
        (self.snapshot / "database.sql").write_bytes(b"CREATE DATABASE nux_buildcare;\n")
        (self.snapshot / "source-anchor").mkdir()
        anchor = self.snapshot / "source-anchor" / "buildcare-bin.000001"
        anchor.write_bytes(raw())
        baseline_position = 4 + len(event(15, b"format", 4))
        manifest = {"format": b.FORMAT, "kind": "consistent-snapshot", "createdAt": b.now(), "source": IDENTITY,
                    "sourceLogFile": "buildcare-bin.000001", "sourceLogPosition": baseline_position,
                    "sourceLogPrefix": b.prefix_digest(anchor, baseline_position),
                    "ddlFreezeAcknowledged": True, "database": b.digest(self.snapshot / "database.sql")}
        (self.snapshot / "snapshot.json").write_bytes(b.encode(manifest))
        self.archive = self.root / "archive"
        self.archive.mkdir()
        for directory in ("closed", "journal", "sessions"):
            (self.archive / directory).mkdir()
        (self.archive / "archive.lock").write_bytes(b"0")
        metadata = {"format": b.FORMAT, "kind": "binlog-archive", "source": IDENTITY,
                    "firstLog": "buildcare-bin.000001",
                    "baseLogPosition": baseline_position, "baseLogPrefix": manifest["sourceLogPrefix"],
                    "snapshotManifestSha256": b.digest(self.snapshot / "snapshot.json")["sha256"]}
        (self.archive / "archive.json").write_bytes(b.encode(metadata))

    def tearDown(self):
        self.temp.cleanup()

    def seal(self, name="buildcare-bin.000001", number=1):
        content = raw(name)
        (self.archive / "closed" / name).write_bytes(content)
        record = {"number": number, "log": name, "sourceUuid": IDENTITY["sourceUuid"], "closedAt": b.now(),
                  "file": b.digest(self.archive / "closed" / name),
                  "previousSha256": b.digest(self.archive / "journal" / f"{number-1:09d}.json")["sha256"] if number > 1 else None}
        (self.archive / "journal" / f"{number:09d}.json").write_bytes(b.encode(record))

    def test_crc_validates_each_event_and_boundaries(self):
        file = self.root / "log"
        file.write_bytes(raw())
        result = b.events(file)
        self.assertEqual(result["lastType"], 4)
        self.assertIn(file.stat().st_size, result["boundaries"])

    def test_crc_corruption_rejected(self):
        file = self.root / "log"
        value = bytearray(raw())
        value[25] ^= 1
        file.write_bytes(value)
        with self.assertRaisesRegex(b.ArchiveError, "CHECKSUM"):
            b.events(file)

    def test_partial_active_event_rejected(self):
        file = self.root / "log"
        file.write_bytes(raw()[:-3])
        with self.assertRaisesRegex(b.ArchiveError, "INCOMPLETE"):
            b.events(file)

    def test_unsafe_log_names_rejected(self):
        for name in ("../bin.000001", "bin.1", "bin.000001:stream", "bin.000001\\x", "bin.000001\n"):
            with self.subTest(name=name), self.assertRaises(b.ArchiveError):
                b.log_parts(name)

    def test_sequence_overflow_fails_closed(self):
        with self.assertRaisesRegex(b.ArchiveError, "EXHAUSTED"):
            b.successor("bin.999999")

    def test_snapshot_hash_drift_rejected(self):
        (self.snapshot / "database.sql").write_bytes(b"changed")
        with self.assertRaisesRegex(b.ArchiveError, "HASH"):
            b.read_snapshot(self.snapshot)

    def test_unfrozen_snapshot_rejected(self):
        file = self.snapshot / "snapshot.json"
        value = json.loads(file.read_bytes())
        value["ddlFreezeAcknowledged"] = False
        file.write_bytes(b.encode(value))
        with self.assertRaisesRegex(b.ArchiveError, "SNAPSHOT_REJECTED"):
            b.read_snapshot(self.snapshot)

    def test_closed_hash_drift_rejected(self):
        self.seal()
        (self.archive / "closed" / "buildcare-bin.000001").write_bytes(raw() + b"x")
        with self.assertRaisesRegex(b.ArchiveError, "HASH"):
            b.verify(self.archive)

    def test_journal_gap_rejected(self):
        self.seal()
        (self.archive / "journal" / "000000001.json").rename(self.archive / "journal" / "000000002.json")
        with self.assertRaisesRegex(b.ArchiveError, "JOURNAL_GAP"):
            b.verify(self.archive)

    def test_log_gap_rejected(self):
        self.seal()
        self.seal("buildcare-bin.000003", 2)
        with self.assertRaisesRegex(b.ArchiveError, "JOURNAL_REJECTED"):
            b.verify(self.archive)

    def test_hash_chain_rejected(self):
        self.seal()
        self.seal("buildcare-bin.000002", 2)
        file = self.archive / "journal" / "000000002.json"
        value = json.loads(file.read_bytes())
        value["previousSha256"] = "0" * 64
        file.write_bytes(b.encode(value))
        with self.assertRaisesRegex(b.ArchiveError, "JOURNAL_REJECTED"):
            b.verify(self.archive)

    def test_partial_stream_is_retained_but_not_complete(self):
        session = self.archive / "sessions" / uuid.uuid4().hex
        session.mkdir()
        (session / "session.json").write_bytes(b.encode({"sourceUuid": IDENTITY["sourceUuid"]}))
        (session / "buildcare-bin.000001").write_bytes(b"\xfebi")
        self.assertEqual(b.verify(self.archive)[1], [])

    def test_orphan_closed_file_fails_without_silent_skipping(self):
        (self.archive / "closed" / "buildcare-bin.000001").write_bytes(raw())
        with self.assertRaisesRegex(b.ArchiveError, "UNJOURNALED"):
            b.verify(self.archive)

    def test_nonrotated_file_cannot_be_closed(self):
        self.seal()
        name = self.archive / "closed" / "buildcare-bin.000001"
        name.write_bytes(raw(closed=False))
        journal = self.archive / "journal" / "000000001.json"
        record = json.loads(journal.read_bytes())
        record["file"] = b.digest(name)
        journal.write_bytes(b.encode(record))
        with self.assertRaisesRegex(b.ArchiveError, "ROTATION"):
            b.verify(self.archive)

    def test_hardlink_and_link_ancestor_rejected(self):
        source = self.root / "origin"
        source.write_bytes(b"notsecret")
        linked = self.root / "linked"
        os.link(source, linked)
        with self.assertRaisesRegex(b.ArchiveError, "PATH_REJECTED"):
            b.digest(linked)
        with self.assertRaisesRegex(b.ArchiveError, "PATH_REJECTED"):
            b.digest(source)

    def test_ntfs_junction_rejected(self):
        if os.name != "nt":
            self.skipTest("仅Windows目录链接")
        junction = self.root / "junction"
        result = subprocess.run(["cmd", "/c", "mklink", "/J", str(junction), str(self.snapshot)],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.assertEqual(result.returncode, 0)
        try:
            with self.assertRaisesRegex(b.ArchiveError, "PATH_REJECTED"):
                b.read_snapshot(junction)
        finally:
            junction.rmdir()

    def test_output_never_overwrites(self):
        target = self.root / "target"
        target.write_bytes(b"existing")
        with self.assertRaises(b.ArchiveError):
            b.write(target, b"replacement")
        self.assertEqual(target.read_bytes(), b"existing")

    def test_plan_requires_sealed_recovery_point(self):
        with self.assertRaisesRegex(b.ArchiveError, "NOT_SEALED"):
            b.export_plan(Fake(), self.archive, self.snapshot, self.root / "plan", through_file="buildcare-bin.000001")
        self.assertFalse((self.root / "plan").exists())

    def test_plan_checks_exact_baseline_pair(self):
        self.seal()
        file = self.snapshot / "snapshot.json"
        data = json.loads(file.read_bytes())
        data["createdAt"] = "another-backup"
        file.write_bytes(b.encode(data))
        with self.assertRaisesRegex(b.ArchiveError, "PAIR_MISMATCH"):
            b.export_plan(Fake(), self.archive, self.snapshot, self.root / "plan", through_file="buildcare-bin.000001")

    def test_plan_is_bounded_and_does_not_connect_any_target(self):
        self.seal()
        self.seal("buildcare-bin.000002", 2)
        result = b.export_plan(Fake(), self.archive, self.snapshot, self.root / "plan", through_file="buildcare-bin.000001")
        self.assertFalse(result["executed"])
        self.assertEqual(len(result["sourceLogs"]), 1)
        self.assertEqual(result["requiredTarget"]["differentSourceUuid"], True)

    def test_plan_rejects_mid_event_and_non_commit_position(self):
        self.seal()
        for position in (5, 4 + len(event(15, b"format", 4))):
            with self.subTest(position=position), self.assertRaisesRegex(b.ArchiveError, "NOT_COMMITTED"):
                b.export_plan(Fake(), self.archive, self.snapshot, self.root / "plan", through_file="buildcare-bin.000001",
                              through_position=position)

    def test_plan_accepts_complete_xid_boundary(self):
        self.seal()
        position = next(iter(b.events(self.archive / "closed" / "buildcare-bin.000001")["transactionBoundaries"]))
        result = b.export_plan(Fake(), self.archive, self.snapshot, self.root / "plan", through_file="buildcare-bin.000001",
                               through_position=position)
        self.assertEqual(result["stop"]["position"], position)
        self.assertEqual(result["stop"]["boundary"], "complete-transaction-position")

    def test_pending_partial_closed_and_journal_recovered_without_discard(self):
        original = b"\\xfebin-partially-copied"
        (self.archive / "closed" / "buildcare-bin.000001").write_bytes(original)
        (self.archive / "journal" / "000000001.json").write_bytes(b'{"number":')
        fake = Fake()
        def run(command, **kwargs):
            destination = Path(next(value.split("=", 1)[1] for value in command if value.startswith("--result-file=")))
            (destination / command[-1]).write_bytes(raw(command[-1]))
        fake.run = run
        record = b.recover_pending(fake, self.archive)
        self.assertTrue(record["recoveredAfterInterruptedWrite"])
        self.assertEqual(len(b.verify(self.archive)[1]), 1)
        recovered = next(directory for directory in (self.archive / "sessions").iterdir()
                         if (directory / "interrupted-journal.bin").exists())
        self.assertEqual((recovered / "interrupted-journal.bin").read_bytes(), b'{"number":')
        self.assertEqual((recovered / "interrupted-closed.bin").read_bytes(), original)

    def test_recovery_rejects_incomplete_or_wrong_remote_log(self):
        (self.archive / "closed" / "buildcare-bin.000001").write_bytes(raw())
        fake = Fake()
        def run(command, **kwargs):
            destination = Path(next(value.split("=", 1)[1] for value in command if value.startswith("--result-file=")))
            # 首次为世代锚点，第二次为待恢复日志。
            generation = json.loads((destination / "session.json").read_bytes()).get("kind") == "generation-anchor"
            (destination / command[-1]).write_bytes(raw() if generation else raw()[:-1])
        fake.run = run
        with self.assertRaisesRegex(b.ArchiveError, "SOURCE_HASH_MISMATCH"):
            b.recover_pending(fake, self.archive)
        self.assertFalse((self.archive / "journal" / "000000001.json").exists())

    def test_same_archive_cannot_have_two_writers(self):
        with b.lock(self.archive):
            with self.assertRaisesRegex(b.ArchiveError, "ARCHIVE_BUSY"):
                with b.lock(self.archive):
                    self.fail("不应获得第二个写锁")

    def test_purged_required_log_does_not_create_new_session(self):
        fake = Fake()
        fake.logs = lambda: {"buildcare-bin.000002": 4}
        with self.assertRaisesRegex(b.ArchiveError, "PURGED"):
            b.capture(fake, self.archive, seconds=.01)
        self.assertEqual(list((self.archive / "sessions").iterdir()), [])

    def test_source_switch_rejected_before_stream(self):
        fake = Fake()
        fake.source = lambda: dict(IDENTITY, sourceUuid=str(uuid.uuid4()))
        with self.assertRaisesRegex(b.ArchiveError, "IDENTITY_CHANGED"):
            b.capture(fake, self.archive, seconds=.01)

    def test_stream_closes_rotated_only_and_resumes_after_last_closed(self):
        commands = []
        original_popen = subprocess.Popen
        class Process:
            def __init__(inner, command, **kwargs):
                commands.append(command)
                active = Path(next(x.split("=", 1)[1] for x in command if x.startswith("--result-file=")))
                first = command[-1]
                (active / first).write_bytes(raw(first, closed=first.endswith("000001")))
                if first.endswith("000001"):
                    (active / b.successor(first)).write_bytes(b"\xfebin")
            def poll(inner): return None
            def terminate(inner): pass
            def wait(inner, **kwargs): return 0
        def dispatch(command, **kwargs):
            return Process(command, **kwargs) if command[0] == "mysqlbinlog" else original_popen(command, **kwargs)
        with patch.object(b.subprocess, "Popen", dispatch):
            b.capture(Fake(), self.archive, seconds=.001, poll_seconds=.05)
            b.capture(Fake(), self.archive, seconds=.001, poll_seconds=.05)
        self.assertEqual(commands[0][-1], "buildcare-bin.000001")
        self.assertEqual(commands[1][-1], "buildcare-bin.000002")
        self.assertEqual(len(b.verify(self.archive)[1]), 1)
        self.assertEqual(len(list((self.archive / "sessions").iterdir())), 4)

    def test_same_uuid_same_log_name_but_changed_generation_rejected(self):
        fake = Fake()
        def run(command, **kwargs):
            destination = Path(next(value.split("=", 1)[1] for value in command if value.startswith("--result-file=")))
            changed = bytearray(raw(command[-1]))
            changed[23] ^= 1
            (destination / command[-1]).write_bytes(changed)
        fake.run = run
        with self.assertRaisesRegex(b.ArchiveError, "GENERATION_CHANGED"):
            b.capture(fake, self.archive, seconds=.01)
        self.assertEqual(b.verify(self.archive)[1], [])

    def test_fde_in_use_flag_change_is_not_a_new_generation(self):
        file = self.snapshot / "source-anchor" / "buildcare-bin.000001"
        before = b.prefix_digest(file, file.stat().st_size)
        data = bytearray(file.read_bytes())
        data[4 + 17] ^= 1
        file.write_bytes(data)
        self.assertEqual(b.prefix_digest(file, file.stat().st_size), before)

    def test_stream_disconnect_leaves_no_false_complete_record(self):
        original_popen = subprocess.Popen
        class Process:
            def __init__(inner, *args, **kwargs): pass
            def poll(inner): return 1
        def dispatch(command, **kwargs):
            return Process(command, **kwargs) if command[0] == "mysqlbinlog" else original_popen(command, **kwargs)
        with patch.object(b.subprocess, "Popen", dispatch):
            with self.assertRaisesRegex(b.ArchiveError, "DISCONNECTED"):
                b.capture(Fake(), self.archive, seconds=.001)
        self.assertEqual(b.verify(self.archive)[1], [])

    def test_cli_does_not_disclose_exception_details(self):
        result = subprocess.run([sys.executable, str(Path(b.__file__)), "verify", "--archive", str(self.root / "missing")],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(result.returncode, 2)
        self.assertNotIn(str(self.root).encode(), result.stderr)
        self.assertNotIn(b"Traceback", result.stderr)


if __name__ == "__main__":
    import sys
    unittest.main()
