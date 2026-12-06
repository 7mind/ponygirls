"""Tests of the transcript scan's outputs over fabricated transcripts. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import benchmark_data
import scan_transcripts
import store


def transcript(path, session_id, records):
    """A fabricated Pi transcript: a session header and assistant records with search calls.
    `records`: [(ISO instant, service, query text)]."""
    tools = {service: name for name, service in benchmark_data.SEARCH_TOOLS.items()}
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(json.dumps({"type": "session", "id": session_id, "timestamp": records[0][0] if records else "2026-12-01T00:00:00Z"}) + "\n")
        for instant, service, text in records:
            handle.write(json.dumps({"type": "message", "timestamp": instant, "message": {"role": "assistant", "content": [
                {"type": "toolCall", "name": tools[service], "arguments": {"query": text, "mode": "hybrid"}}]}}) + "\n")


class Scan(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.data, self.main, self.subagents = (os.path.join(root, name) for name in ("data", "sessions", "subagents"))
        os.makedirs(self.data, mode=0o700)
        os.chmod(self.data, 0o700)
        os.makedirs(self.subagents)
        transcript(os.path.join(self.main, "project", "root.jsonl"), "root", [("2026-12-02T00:00:00Z", "chronicle", "made up one")])
        self.sub = os.path.join(self.subagents, "root", "sessions", "agent", "sub.jsonl")
        transcript(self.sub, "sub", [("2026-12-02T00:00:01Z", "haystack", "made up two")])

    def tearDown(self):
        self.temporary.cleanup()

    def scan(self):
        argv = ["scan_transcripts.py", "--data-dir", self.data, "--main-root", self.main, "--subagents-root", self.subagents, "--until", "2026-12-03T00:00:00Z",
                "--workers", "1", "--max-files", "10", "--max-line-bytes", "100000", "--deadline-seconds", "60"]
        with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()), self.assertRaises(SystemExit) as ended:
            scan_transcripts.main()
        self.assertEqual(ended.exception.code, 0)
        directory = os.path.join(self.data, "transcripts")
        return store.read_json(os.path.join(directory, "record.json")), store.read_lines(os.path.join(directory, "scanned-files.jsonl")), directory

    def test_the_files_the_outputs_were_made_from_are_an_output_and_the_record_says_when_the_scan_began(self):
        record, scanned, directory = self.scan()
        self.assertEqual(sorted((line["session_id"], line["kind"], line["family_directory"]) for line in scanned), [("root", "main", None), ("sub", "subagent", "root")])
        self.assertTrue(all("calls" not in line and line["format"] == scan_transcripts.STATE_FORMAT for line in scanned))
        self.assertEqual((record["files_in_outputs"], record["calls"], record["complete"]), (2, 2, True))
        self.assertLessEqual(benchmark_data.instant_ms(record["began_at"]), benchmark_data.instant_ms(record["written_at"]))
        # A later scan after a transcript was removed: the removed file is in the state the scan keeps, and in no output.
        os.remove(self.sub)
        record, scanned, directory = self.scan()
        self.assertEqual([line["session_id"] for line in scanned], ["root"])
        self.assertEqual((record["files_in_outputs"], record["calls"]), (1, 1))
        self.assertEqual(len(store.read_lines(os.path.join(directory, "files.jsonl"))), 2)
        self.assertEqual([call["asked_in"] for call in store.read_lines(os.path.join(directory, "calls.jsonl"))], ["root"])


class Gate(Scan):
    """A scan is made after its limit, and the final test's scan takes no limit of its own (the reviewer's check of
    the final test's code, finding 5): started before the window's end, the scan read calls that nothing may read
    yet, and only its output was refused afterwards."""

    LIMIT = "2026-12-03T00:00:00Z"

    def started(self, now, call):
        """Calls a scan with the host's clock at `now`; returns (how it ended, whether it listed the transcripts)."""
        listed, discover = [], scan_transcripts.discover

        def recorded(*roots):
            listed.append(roots)
            return discover(*roots)

        with mock.patch.object(scan_transcripts, "clock", lambda: benchmark_data.instant_ms(now) / 1000, create=True), mock.patch.object(scan_transcripts, "discover", recorded), \
                contextlib.redirect_stdout(io.StringIO()), self.assertRaises(SystemExit) as ended:
            call()
        return ended.exception.code, bool(listed)

    def by_the_command(self):
        argv = ["scan_transcripts.py", "--data-dir", self.data, "--main-root", self.main, "--subagents-root", self.subagents, "--until", self.LIMIT,
                "--workers", "1", "--max-files", "10", "--max-line-bytes", "100000", "--deadline-seconds", "60"]
        with mock.patch.object(sys, "argv", argv):
            scan_transcripts.main()

    def test_a_scan_whose_limit_is_still_to_come_lists_and_opens_nothing(self):
        ended, listed = self.started("2026-12-02T23:59:59Z", self.by_the_command)
        self.assertFalse(listed)
        self.assertIn("is still to come", str(ended))
        self.assertFalse(os.path.exists(os.path.join(self.data, "transcripts")))

    def test_a_scan_at_or_after_its_limit_is_made(self):
        self.assertEqual(self.started(self.LIMIT, self.by_the_command), (0, True))

    def test_the_final_test_s_scan_takes_no_limit_and_lists_nothing_before_the_window_s_end(self):
        import argparse
        import final_prepare
        student = os.path.join(self.temporary.name, "student")
        os.makedirs(student, mode=0o700)
        os.chmod(student, 0o700)
        arguments = argparse.Namespace(student_dir=student, workers=1, max_files=10, max_line_bytes=100000, deadline_seconds=60)
        with mock.patch.object(final_prepare, "TRANSCRIPT_ROOTS", (self.main, self.subagents), create=True):
            ended, listed = self.started("2026-12-08T00:59:59Z", lambda: final_prepare.scan(arguments))
            self.assertFalse(listed)
            self.assertIn("2026-12-08T01:00:00Z", str(ended))
            self.assertFalse(os.path.exists(os.path.join(student, "scans")))
            self.assertEqual(self.started("2026-12-08T01:00:00Z", lambda: final_prepare.scan(arguments)), (0, True))
        self.assertEqual(store.read_json(os.path.join(student, "scans", "final", "transcripts", "record.json"))["until"], final_prepare.WINDOW_END)
        # Neither the limit nor the tree is an argument of the command.
        for more in (["--until", "2026-12-07T00:00:00Z"], ["--main-root", self.main]):
            argv = ["final_prepare.py", "scan", "--student-dir", student, "--workers", "1", "--max-files", "10", "--max-line-bytes", "100000", "--deadline-seconds", "60"] + more
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as refused:
                final_prepare.main()
            self.assertEqual(refused.exception.code, 2)
        self.assertEqual(final_prepare.TRANSCRIPT_ROOTS, ("~/.pi/agent/sessions", "~/.pi/agent/subagents"))

    def test_a_rehearsal_s_scan_reads_the_tree_of_its_own_directory_and_no_link(self):
        import student_rehearsal
        here = {"to": self.temporary.name, "tree": os.path.join(self.temporary.name, "tree")}
        os.makedirs(os.path.join(here["tree"], "sessions"))
        self.assertEqual(student_rehearsal.made_up_tree(here), here["tree"])
        os.symlink(self.sub, os.path.join(here["tree"], "sessions", "sub.jsonl"))
        with self.assertRaises(SystemExit) as refused:
            student_rehearsal.made_up_tree(here)
        self.assertIn("is a link", str(refused.exception))
        os.remove(os.path.join(here["tree"], "sessions", "sub.jsonl"))
        os.rmdir(os.path.join(here["tree"], "sessions"))
        os.rmdir(here["tree"])
        os.symlink(self.main, here["tree"])
        with self.assertRaises(SystemExit) as refused:
            student_rehearsal.made_up_tree(here)
        self.assertIn("is not the tree of the rehearsal's own directory", str(refused.exception))


class Own(Scan):
    """A scan writes inside its own directory only (the reviewer's second check, Y3): scan_transcripts.py resolves
    the directory it is given, so with a symbolic link in the place of a scan's directory the scan replaced the
    outputs of the scan the link led to, and opened its cache."""

    def another_scan(self):
        """The directory of another scan, with its outputs and its cache. Returns (the directory, its files)."""
        other = os.path.join(self.temporary.name, "another-scan")
        os.makedirs(os.path.join(other, "transcripts"), mode=0o700)
        os.chmod(other, 0o700)
        store.write_json(os.path.join(other, "transcripts", "record.json"), {"of": "another scan", "complete": True, "calls": 7})
        for name in ("files.jsonl", "calls.jsonl", "queries.jsonl", "sessions.jsonl", "scanned-files.jsonl"):
            store.write_lines(os.path.join(other, "transcripts", name), [{"format": 0, "path": "of another scan", "in": name}])
        return other, self.files_of(other)

    def files_of(self, directory):
        """{a file's path below the directory: (its bytes, when it was last written)}."""
        out = {}
        for parent, _, files in os.walk(directory):
            for name in files:
                path = os.path.join(parent, name)
                with open(path, "rb") as handle:
                    out[os.path.relpath(path, directory)] = (handle.read(), os.stat(path).st_mtime_ns)
        return out

    def changed(self, directory, before):
        """The files below a directory that are not as `before` has them (files_of), by their paths."""
        now = self.files_of(directory)
        return sorted(name for name in set(before) | set(now) if before.get(name) != now.get(name))

    def rehearsal(self):
        """A rehearsal's own directory with an intact, empty made-up tree and no directory for its scan yet."""
        import student_rehearsal
        to = os.path.join(self.temporary.name, "rehearsal")
        os.makedirs(to, mode=0o700)
        os.chmod(to, 0o700)
        for name in ("sessions", "subagents"):
            os.makedirs(os.path.join(to, "tree", name))
        store.write_json(os.path.join(to, "rehearsal.json"), {"name": "made-up", "limit": student_rehearsal.LIMIT, "end": student_rehearsal.END, "accounted": True,
                                                             "of": {"student": "nowhere", "data": "nowhere"}})
        store.write_json(os.path.join(to, "fabricated.json"), {"files_in_the_scan": 0, "sessions_in_the_scan": 0, "calls": 0})
        return to

    def rehearsed(self, to):
        """Calls a rehearsal's scan; returns (its refusal or None, the commands it started)."""
        import student_rehearsal
        started, run, refusal = [], subprocess.run, None

        def recorded(command, **named):
            started.append(command)
            return run(command, **named)

        with mock.patch.object(subprocess, "run", recorded), contextlib.redirect_stdout(io.StringIO()):
            try:
                student_rehearsal.scan(argparse.Namespace(to=to, workers=1))
            except SystemExit as refused:
                refusal = str(refused)
        return refusal, started

    def test_a_rehearsal_s_scan_whose_directory_is_a_link_to_another_scan_s_is_refused(self):
        # The reviewer's reproduction: an intact made-up tree, and `scan` a symbolic link to another scan's
        # directory: the rehearsal's scan succeeded and replaced that directory's transcripts/record.json.
        to = self.rehearsal()
        other, before = self.another_scan()
        os.symlink(other, os.path.join(to, "scan"))
        refusal, started = self.rehearsed(to)
        self.assertEqual(self.changed(other, before), [], "a rehearsal's scan wrote into the directory of another scan, which its own was a link to")
        self.assertEqual(started, [])
        self.assertIn("refused: %s is a symbolic link" % os.path.join(os.path.realpath(to), "scan"), refusal)

    def test_a_rehearsal_s_scan_with_a_link_in_its_own_directory_is_refused_and_one_without_is_made(self):
        to = self.rehearsal()
        other, before = self.another_scan()
        own = os.path.join(to, "scan")
        os.makedirs(own, mode=0o700)
        os.chmod(own, 0o700)
        for link, target in ((os.path.join(own, "transcripts"), os.path.join(other, "transcripts")), (os.path.join(own, "transcripts", "files.jsonl"), os.path.join(other, "transcripts", "files.jsonl"))):
            os.makedirs(os.path.dirname(link), exist_ok=True)
            os.symlink(target, link)
            refusal, started = self.rehearsed(to)
            self.assertEqual((self.changed(other, before), started), ([], []), "a rehearsal's scan followed %s out of its own directory" % link)
            self.assertIn("refused: %s is a symbolic link" % os.path.join(os.path.realpath(to), os.path.relpath(link, to)), refusal)
            os.remove(link)
        refusal, started = self.rehearsed(to)
        self.assertEqual((refusal, len(started)), (None, 1))
        self.assertEqual(store.read_json(os.path.join(own, "transcripts", "record.json"))["calls"], 0)
        self.assertEqual(self.changed(other, before), [])

    def final_scan(self, student):
        """Calls the final test's scan after the window's end, over the fabricated transcripts; returns (how it
        ended, whether it listed the transcripts, the caches it opened)."""
        import final_prepare
        listed, opened, discover, open_appended = [], [], scan_transcripts.discover, store.open_appended

        def recorded(*roots):
            listed.append(roots)
            return discover(*roots)

        def recorded_cache(path):
            opened.append(path)
            return open_appended(path)

        arguments = argparse.Namespace(student_dir=student, workers=1, max_files=10, max_line_bytes=100000, deadline_seconds=60)
        with mock.patch.object(final_prepare, "TRANSCRIPT_ROOTS", (self.main, self.subagents)), mock.patch.object(scan_transcripts, "clock", lambda: final_prepare.WINDOW_END_MS / 1000), \
                mock.patch.object(scan_transcripts, "discover", recorded), mock.patch.object(store, "open_appended", recorded_cache), \
                contextlib.redirect_stdout(io.StringIO()), self.assertRaises(SystemExit) as ended:
            final_prepare.scan(arguments)
        return ended.exception.code, bool(listed), opened

    def unit(self):
        student = os.path.join(self.temporary.name, "student")
        os.makedirs(student, mode=0o700)
        os.chmod(student, 0o700)
        return os.path.realpath(student)

    def test_the_final_test_s_scan_whose_directory_is_a_link_to_another_scan_s_is_refused(self):
        # The same opening at the final test's own scan: its directory is <student-dir>/scans/final, and a link
        # there (or at scans) was followed.
        student = self.unit()
        other, before = self.another_scan()
        os.makedirs(os.path.join(student, "scans"))
        os.symlink(other, os.path.join(student, "scans", "final"))
        ended, listed, opened = self.final_scan(student)
        self.assertEqual(self.changed(other, before), [], "the final test's scan wrote into the directory of another scan, which its own was a link to")
        self.assertEqual((listed, opened), (False, []))
        self.assertIn("refused: %s is a symbolic link" % os.path.join(student, "scans", "final"), ended)
        # A link on the way.
        os.remove(os.path.join(student, "scans", "final"))
        os.rmdir(os.path.join(student, "scans"))
        os.makedirs(os.path.join(self.temporary.name, "elsewhere", "final"), mode=0o700)
        os.symlink(os.path.join(self.temporary.name, "elsewhere"), os.path.join(student, "scans"))
        ended, listed, opened = self.final_scan(student)
        self.assertEqual((listed, opened, os.listdir(os.path.join(self.temporary.name, "elsewhere", "final"))), (False, [], []))
        self.assertIn("refused: %s is a symbolic link" % os.path.join(student, "scans"), ended)

    def test_the_final_test_s_scan_writes_into_the_unit_s_own_directory_and_again_into_it(self):
        student = self.unit()
        other, before = self.another_scan()
        own = os.path.join(student, "scans", "final")
        for _ in range(2):
            ended, listed, opened = self.final_scan(student)
            self.assertEqual((ended, listed, opened), (0, True, [os.path.join(own, "transcripts", "files.jsonl")]))
        # A link in the scan's own directory is not followed either.
        os.remove(os.path.join(own, "transcripts", "files.jsonl"))
        os.symlink(os.path.join(other, "transcripts", "files.jsonl"), os.path.join(own, "transcripts", "files.jsonl"))
        ended, listed, opened = self.final_scan(student)
        self.assertEqual((listed, opened, self.changed(other, before)), (False, [], []), "the final test's scan followed a link in its own directory")
        self.assertIn("refused: %s is a symbolic link" % os.path.join(own, "transcripts", "files.jsonl"), ended)


if __name__ == "__main__":
    unittest.main()
