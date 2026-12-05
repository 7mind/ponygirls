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


if __name__ == "__main__":
    unittest.main()
