"""Tests of the transcript scan's outputs over fabricated transcripts. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import contextlib
import io
import json
import os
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


if __name__ == "__main__":
    unittest.main()
