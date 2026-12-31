"""The values of an artifact against the real service: the Python client, the CLI and the MCP server beside a reader
who writes through the artifact's content address.

Uses the actual configured replacement executable and its owned PostgreSQL, as test_client_realserver does.
"""
from __future__ import annotations

import http.client
import json
import os
import subprocess
import sys
import tempfile
import unittest
import urllib.parse
from pathlib import Path
from uuid import uuid4

from manure import current_protocol as cp
from manure.client import JsonText, ManureClient, ManureError
from test_client_realserver import _LocalhostResolver, _make_server

WORKTREE = str(Path(__file__).resolve().parents[2])
PROJECT = str(Path(__file__).resolve().parents[1])
BIG = 12345678901234567890
# JSON numbers that Python's own parser cannot hold, which the server keeps as they were sent.
HUGE = '9' * 5000
BEYOND = '1e400'
PRECISE = '0.1234567890123456789012345'


def decoded(texts):
    return {key: text.value() for key, text in texts.items()}


def reader_command(content_url: str, command: cp.ContentCommand, *, origin: str | None) -> tuple[int, cp.Result]:
    """One content command as a browser on the artifact's page sends it: no credential, and the page's origin."""
    parsed = urllib.parse.urlparse(content_url)
    payload = cp.encode_ueba(cp.ContentEnvelope(uuid4(), cp.API_VERSION, command))
    headers = {"Accept": cp.UEBA_MEDIA_TYPE, "Content-Type": cp.UEBA_MEDIA_TYPE, "Content-Length": str(len(payload))}
    if origin is not None:
        headers["Origin"] = origin
    with _LocalhostResolver():
        connection = http.client.HTTPConnection(parsed.hostname, parsed.port, timeout=30)
        try:
            connection.request("POST", parsed.path.rstrip("/") + "/__manure/current", body=payload, headers=headers)
            response = connection.getresponse()
            assert response.getheader('Content-Type') == cp.UEBA_MEDIA_TYPE
            return response.status, cp.decode_ueba(cp.ServerEnvelope, response.read()).result
        finally:
            connection.close()


class TargetValuesTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.server, self.token = _make_server(self.tmp.name)
        self.addCleanup(self.server.close)
        self.base = self.server.effective_api_origin
        self.client = ManureClient(self.base, token=self.token, cache_dir=self.root / "cache")
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("MANURE_")}
        self.env.update({"MANURE_URL": self.base, "MANURE_TOKEN": self.token, "MANURE_CACHE_DIR": str(self.root / "cli-cache"),
                         "PYTHONPATH": PROJECT})

    def form(self, name="form.md"):
        source = self.root / name
        source.write_bytes(b"- [ ] task\n\n<input type=\"text\" name=\"reviewer\">\n")
        return source

    def cli(self, *args):
        return subprocess.run([sys.executable, "-m", "manure.cli", *args], capture_output=True, text=True, cwd=WORKTREE,
                              env=self.env, timeout=60)

    def test_an_agent_publishes_an_editable_artifact_a_reader_fills_it_in_and_the_agent_reads_and_closes_it(self):
        uploaded = self.client.upload_path(self.form(), access="public", fresh=True, editable=True)
        artifact, content = uploaded["artifact_id"], uploaded["content_url"]
        origin = "{0.scheme}://{0.netloc}".format(urllib.parse.urlparse(content))
        self.assertIs(uploaded["editable"], True)
        self.assertEqual(self.client.get_values(artifact), {"artifact_id": artifact, "editable": True, "revision": 0, "updated_at": None, "values": {}})

        # A reader, with no credential, from the artifact's own page.
        answers = cp.ValueChange([cp.ValueEntry("reviewer", '"Ann"'), cp.ValueEntry("task-1", "true"),
                                  cp.ValueEntry("board", '{"n":12345678901234567890,"t":"é𐐀"}')], [])
        status, result = reader_command(content, cp.ContentCommand_PutValues(answers), origin=origin)
        self.assertEqual((status, type(result)), (200, cp.Result_ValuesInfo))
        self.assertEqual(result.values.revision, 1)
        # The same request from another page, or from no page, is refused and writes nothing.
        for foreign in (self.base if origin != self.base else "http://attacker.localhost", "null", None):
            with self.subTest(origin=foreign):
                status, result = reader_command(content, cp.ContentCommand_PutValues(answers), origin=foreign)
                self.assertEqual((status, result.failure.code), (403, cp.ErrorCode.Forbidden))
        status, result = reader_command(content, cp.ContentCommand_GetValues(), origin=None)
        self.assertEqual((status, [entry.key for entry in result.values.entries]), (200, ["board", "reviewer", "task-1"]))

        read = self.client.get_values(artifact)
        self.assertEqual((read["revision"], decoded(read["values"])), (1, {"reviewer": "Ann", "task-1": True, "board": {"n": BIG, "t": "é𐐀"}}))
        # A value is the text that was sent, not a rewriting of it.
        self.assertEqual(read["values"]["board"], JsonText('{"n":12345678901234567890,"t":"é𐐀"}'))
        # The agent answers in the same store; the later edit of a key holds and every edit is kept.
        written = self.client.set_values(artifact, {"reviewer": "Bea", "verdict": {"ok": True}}, remove=["task-1"])
        self.assertEqual((written["revision"], decoded(written["values"])), (2, {"reviewer": "Bea", "verdict": {"ok": True}, "board": {"n": BIG, "t": "é𐐀"}}))
        history = self.client.list_edits(artifact)
        self.assertEqual([(edit["revision"], edit["author"], decoded(edit["set"]), edit["remove"]) for edit in history["edits"]],
                         [(2, "u-agent", {"reviewer": "Bea", "verdict": {"ok": True}}, ["task-1"]),
                          (1, None, {"reviewer": "Ann", "task-1": True, "board": {"n": BIG, "t": "é𐐀"}}, [])])
        self.assertIsNone(history["next_before"])
        self.assertEqual(self.client.list_edits(artifact, limit=1)["next_before"], 2)

        closed = self.client.set_editable(artifact, False)
        self.assertEqual((closed["editable"], closed["revision"], closed["values"]), (False, 2, written["values"]))
        status, result = reader_command(content, cp.ContentCommand_PutValues(answers), origin=origin)
        self.assertEqual((status, result.failure.code), (409, cp.ErrorCode.NotEditable))
        with self.assertRaises(ManureError) as refused:
            self.client.set_values(artifact, {"reviewer": "Cy"})
        self.assertEqual(refused.exception.code, "not-editable")
        self.assertEqual(self.client.get_values(artifact)["values"], written["values"])

        # Nothing of it is in the artifact itself: its files, manifest and metadata are as they were uploaded.
        fetched = self.client.fetch_to_dest(artifact, self.root / "out")
        self.assertEqual((fetched["file_count"], (self.root / "out" / "form.md").read_bytes()), (1, self.form().read_bytes()))
        self.assertEqual([entry["path"] for entry in self.client.get_manifest(artifact)["files"]], ["form.md"])
        self.client.delete(artifact)
        with self.assertRaises(ManureError) as gone:
            self.client.get_values(artifact)
        self.assertEqual(gone.exception.code, "not-found")

    def test_numbers_that_python_cannot_hold_are_stored_by_a_reader_and_read_by_every_client_as_they_were_sent(self):
        uploaded = self.client.upload_path(self.form(), access="public", fresh=True, editable=True)
        artifact, content = uploaded["artifact_id"], uploaded["content_url"]
        origin = "{0.scheme}://{0.netloc}".format(urllib.parse.urlparse(content))
        texts = {"huge": HUGE, "beyond": BEYOND, "precise": PRECISE}
        status, _ = reader_command(content, cp.ContentCommand_PutValues(cp.ValueChange(
            [cp.ValueEntry(key, text) for key, text in texts.items()], [])), origin=origin)
        self.assertEqual(status, 200)
        self.assertEqual(self.client.get_values(artifact)["values"], {key: JsonText(text) for key, text in texts.items()})
        self.assertEqual(self.client.list_edits(artifact)["edits"][0]["set"], {key: JsonText(text) for key, text in texts.items()})
        # Opening and closing answer the values too.
        self.assertEqual(self.client.set_editable(artifact, False)["values"]["huge"], JsonText(HUGE))
        human = self.cli("values", artifact)
        self.assertEqual(human.returncode, 0, human.stderr)
        self.assertIn(f"  beyond: {BEYOND}\n  huge: {HUGE}\n  precise: {PRECISE}\n", human.stdout)
        machine = self.cli("values", artifact, "--json")
        self.assertEqual(machine.returncode, 0, machine.stderr)
        self.assertIn(f'"beyond": {BEYOND},\n    "huge": {HUGE},\n    "precise": {PRECISE}\n', machine.stdout)
        self.assertNotIn("Infinity", machine.stdout)
        # The CLI stores an operand as it is written, and refuses one in which a name occurs twice.
        self.assertEqual(self.cli("editable", artifact, "on").returncode, 0)
        self.assertEqual(self.cli("set-values", artifact, "again=" + PRECISE, "wide=" + HUGE).returncode, 0)
        stored = self.client.get_values(artifact)["values"]
        self.assertEqual((stored["again"], stored["wide"]), (JsonText(PRECISE), JsonText(HUGE)))
        twice = self.cli("set-values", artifact, 'k={"x":1,"x":2}')
        self.assertEqual((twice.returncode, twice.stdout), (2, ""))
        self.assertNotIn("k", self.client.get_values(artifact)["values"])

    def test_an_upload_without_the_flag_is_closed_and_the_same_file_uploaded_with_it_is_another_artifact_that_is_open(self):
        plain = self.client.upload_path(self.form("plain.md"), access="internal", fresh=True)
        self.assertNotIn("editable", plain)
        self.assertIs(self.client.get_values(plain["artifact_id"])["editable"], False)
        with self.assertRaises(ManureError) as refused:
            self.client.set_values(plain["artifact_id"], {"k": 1})
        self.assertEqual(refused.exception.code, "not-editable")
        again = self.client.upload_path(self.form("plain.md"), access="internal", editable=True)
        self.assertNotEqual(again["artifact_id"], plain["artifact_id"])
        self.assertIs(self.client.get_values(again["artifact_id"])["editable"], True)

    def test_the_cli_opens_writes_reads_lists_and_closes(self):
        up = self.cli("upload", str(self.form()), "--access", "public", "--editable", "--json")
        self.assertEqual(up.returncode, 0, up.stderr)
        artifact = json.loads(up.stdout)["artifact_id"]
        self.assertIs(json.loads(up.stdout)["editable"], True)
        saved = self.cli("set-values", artifact, f"count={BIG}", 'board={"columns":["todo"]}', "--text", "note=ship it", "--json")
        self.assertEqual(saved.returncode, 0, saved.stderr)
        self.assertEqual(json.loads(saved.stdout)["values"], {"count": BIG, "board": {"columns": ["todo"]}, "note": "ship it"})
        self.assertEqual(self.cli("set-values", artifact, "--remove", "count").returncode, 0)
        shown = self.cli("values", artifact)
        self.assertEqual(shown.returncode, 0, shown.stderr)
        self.assertIn(f"Artifact: {artifact}\nEditable: yes\nRevision: 2\n", shown.stdout)
        self.assertIn('Values:\n  board: {"columns":["todo"]}\n  note: "ship it"\n', shown.stdout)
        edits = self.cli("edits", artifact, "--limit", "1")
        self.assertEqual(edits.returncode, 0, edits.stderr)
        self.assertRegex(edits.stdout, r"^Revision 2: \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ by u-agent\n  removed count\n\nOlder edits: pass --before 2\n$")
        older = json.loads(self.cli("edits", artifact, "--before", "2", "--json").stdout)
        self.assertEqual([(edit["revision"], edit["remove"]) for edit in older["edits"]], [(1, [])])
        self.assertIn(f"Closed artifact {artifact} for editing\n", self.cli("editable", artifact, "off").stdout)
        refused = self.cli("set-values", artifact, "k=1")
        self.assertEqual((refused.returncode, refused.stdout, refused.stderr), (1, "", "not-editable: not-editable\n"))
        self.assertIn(f"Opened artifact {artifact} for editing\n", self.cli("editable", artifact, "on").stdout)
        self.assertEqual(self.cli("set-values", artifact, "k=1").returncode, 0)

    def test_the_mcp_tools_over_stdio_open_write_and_read(self):
        def exchange(*calls):
            frames = [{"jsonrpc": "2.0", "id": 1, "method": "initialize",
                       "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "t", "version": "0"}}},
                      {"jsonrpc": "2.0", "method": "notifications/initialized"}]
            frames += [{"jsonrpc": "2.0", "id": 10 + index, "method": "tools/call", "params": {"name": name, "arguments": arguments}}
                       for index, (name, arguments) in enumerate(calls)]
            done = subprocess.run([sys.executable, "-m", "manure.mcp"], input="".join(json.dumps(frame) + "\n" for frame in frames),
                                  capture_output=True, text=True, cwd=WORKTREE, env=self.env, timeout=60)
            answers = {answer.get("id"): answer for answer in (json.loads(line) for line in done.stdout.splitlines() if line.strip())}
            return [answers[10 + index] for index in range(len(calls))]

        def text(answer):
            return json.loads(answer["result"]["content"][0]["text"])

        (uploaded,) = exchange(("upload_artifact", {"local_path": str(self.form()), "access": "public", "editable": True}))
        self.assertNotIn("isError", uploaded["result"], uploaded)
        artifact = text(uploaded)["artifact_id"]
        self.assertIs(text(uploaded)["editable"], True)
        saved, removed, read, closed, refused, invalid = exchange(
            ("set_values", {"artifact_id": artifact, "set": {"decision": "approve", "count": BIG}}),
            ("set_values", {"artifact_id": artifact, "remove": ["count"]}),
            ("get_values", {"artifact_id": artifact, "edits": 5}),
            ("set_editable", {"artifact_id": artifact, "editable": False}),
            ("set_values", {"artifact_id": artifact, "set": {"decision": "reject"}}),
            ("set_values", {"artifact_id": artifact, "set": "decision=reject"}))
        self.assertEqual((text(saved)["revision"], text(removed)["values"]), (1, {"decision": "approve"}))
        self.assertEqual((text(read)["editable"], text(read)["revision"], text(read)["values"]), (True, 2, {"decision": "approve"}))
        self.assertEqual([(edit["revision"], edit["author"], edit["set"], edit["remove"]) for edit in text(read)["edits"]],
                         [(2, "u-agent", {}, ["count"]), (1, "u-agent", {"decision": "approve", "count": BIG}, [])])
        self.assertIs(text(closed)["editable"], False)
        self.assertTrue(refused["result"]["isError"])
        self.assertEqual(text(refused)["code"], "not-editable")
        self.assertEqual(invalid["error"]["code"], -32602)
        self.assertEqual(decoded(self.client.get_values(artifact)["values"]), {"decision": "approve"})


if __name__ == "__main__":
    unittest.main()
