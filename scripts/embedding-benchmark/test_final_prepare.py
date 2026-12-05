"""Tests of the final test's gate and of the delivered directory. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import tempfile
import unittest
from unittest import mock

import benchmark_data
import final_prepare
import store
import student_data
import student_deliver


def choice(identity="i", recipe="LK", seed=1, run="train/LK-s1", recorded_at="2026-12-06T00:00:00Z"):
    return {"recorded_at": recorded_at, "chosen": {"recipe": recipe, "seed": seed, "run": run, "delivered_identity": identity}}


class Identity(unittest.TestCase):
    def test_a_directory_s_identity_is_over_every_file_and_not_over_their_order(self):
        files = {"model.safetensors": "a", "tokenizer_config.json": "b", "1_Pooling/config.json": "c"}
        self.assertEqual(student_data.files_identity(files), student_data.files_identity(dict(reversed(list(files.items())))))
        for changed in ({**files, "tokenizer_config.json": "x"}, {**files, "1_Pooling/config.json": "x"}, {**files, "extra": "d"},
                        {name: digest for name, digest in files.items() if name != "1_Pooling/config.json"}):
            self.assertNotEqual(student_data.files_identity(files), student_data.files_identity(changed))

    def test_differences_name_what_is_missing_added_or_changed(self):
        recorded = {"a": "1", "b": "2", "c": "3"}
        self.assertEqual(student_data.files_differences(recorded, dict(recorded)), [])
        self.assertEqual(student_data.files_differences(recorded, {"a": "1", "b": "9", "d": "4"}),
                         [("b", "other content"), ("c", "missing"), ("d", "not in the record")])


class Manifest(unittest.TestCase):
    DELIVERED = {"model.safetensors": "w", "tokenizer_config.json": "t", "1_Pooling/config.json": "p"}
    INPUTS = {"scan": "s", "queries/R": "r", "corpus": "c"}

    def test_the_manifest_names_the_choice_every_delivered_file_and_every_input(self):
        made = final_prepare.manifest_of(choice(), self.DELIVERED, self.INPUTS)
        self.assertEqual(made["choice"], {"recipe": "LK", "seed": 1, "run": "train/LK-s1", "recorded_at": "2026-12-06T00:00:00Z"})
        self.assertEqual(made["delivered"]["files"], self.DELIVERED)
        self.assertEqual(made["delivered"]["identity"], student_data.files_identity(self.DELIVERED))
        self.assertEqual(made["inputs"], self.INPUTS)

    def test_only_an_identical_manifest_is_a_resumed_run(self):
        first = final_prepare.manifest_of(choice(), self.DELIVERED, self.INPUTS)
        self.assertEqual(final_prepare.manifest_differences(first, final_prepare.manifest_of(choice(), dict(self.DELIVERED), dict(self.INPUTS))), [])
        cases = [(choice(recipe="K"), self.DELIVERED, self.INPUTS, ["choice: recipe"]),
                 (choice(seed=2, run="train/LK-s2"), self.DELIVERED, self.INPUTS, ["choice: run", "choice: seed"]),
                 (choice(recorded_at="2026-12-07T00:00:00Z"), self.DELIVERED, self.INPUTS, ["choice: recorded_at"]),
                 (choice(), {**self.DELIVERED, "tokenizer_config.json": "x"}, self.INPUTS, ["delivered: tokenizer_config.json: other content"]),
                 (choice(), {**self.DELIVERED, "1_Pooling/config.json": "x"}, self.INPUTS, ["delivered: 1_Pooling/config.json: other content"]),
                 (choice(), self.DELIVERED, {**self.INPUTS, "queries/R": "x"}, ["input: queries/R: other content"]),
                 (choice(), self.DELIVERED, {**self.INPUTS, "queries/S": "n"}, ["input: queries/S: not in the record"])]
        for chosen, delivered, inputs, expected in cases:
            self.assertEqual(final_prepare.manifest_differences(first, final_prepare.manifest_of(chosen, delivered, inputs)), expected)


def call(service, text, at, asked_in):
    return {"service": service, "query": text, "mode": "hybrid", "asked_at_ms": at, "asked_in": asked_in, "other_arguments": {}}


class FinalQueries(unittest.TestCase):
    BEFORE, IN = final_prepare.LIMIT_MS - 1000, final_prepare.LIMIT_MS + 1000

    def run_rule(self, calls, held_out=(), tuning=(), tuning_texts=(), synthetic=(), training=(), campaign=("camp",)):
        ids = lambda items: {benchmark_data.query_id(service, text) for service, text in items}
        fold = lambda texts: {student_data.folded(text) for text in texts}
        return final_prepare.final_queries(calls, set(campaign), ids(held_out), ids(tuning), fold(tuning_texts), fold(synthetic), fold(training))

    def test_the_window_is_the_ruling_s(self):
        self.assertEqual((final_prepare.LIMIT, final_prepare.WINDOW_END), ("2026-12-05T01:00:00Z", "2026-12-08T01:00:00Z"))
        self.assertEqual(final_prepare.WINDOW_END_MS - final_prepare.LIMIT_MS, 72 * 3600 * 1000)
        self.assertEqual((final_prepare.SYNTHETIC_FINAL, final_prepare.S2_SEED, final_prepare.S2R_SEED), (3000, 20261207, 20261208))

    def test_a_query_is_held_out_or_later_by_the_time_of_its_first_counted_call(self):
        calls = [call("haystack", "old held", self.BEFORE, "s1"), call("haystack", "old tuning", self.BEFORE - 5, "s1"), call("chronicle", "new one", self.IN, "s2"),
                 call("chronicle", "new one", self.IN + 5, "s3"), call("haystack", "unknown old", self.BEFORE, "s1")]
        queries, counts = self.run_rule(calls, held_out=[("haystack", "old held")], tuning=[("haystack", "old tuning")])
        self.assertEqual([(query["query"], query["cohort"], query["calls"]) for query in queries], [("new one", "later", 2), ("old held", "held-out", 1)])
        self.assertEqual(counts["queries"], {"held-out": {"chronicle": 0, "haystack": 1}, "later": {"chronicle": 1, "haystack": 0}})
        self.assertEqual(counts["left_out"], {"held-out: " + final_prepare.NOT_IN_THE_DATASET: 1})

    def test_the_campaign_s_calls_leave_before_equal_texts_are_made_one(self):
        calls = [call("haystack", "both asked", self.BEFORE, "camp"), call("haystack", "both asked", self.IN, "s2"), call("haystack", "camp only", self.BEFORE, "camp"),
                 call("chronicle", "camp later", self.IN, "camp"), call("chronicle", "others", self.IN, "s3")]
        queries, counts = self.run_rule(calls, held_out=[("haystack", "both asked"), ("haystack", "camp only")])
        # The text the campaign asked first and another session later counts by the other session's call: later.
        self.assertEqual(sorted((query["query"], query["cohort"], query["asked_in"]) for query in queries), [("both asked", "later", "s2"), ("others", "later", "s3")])
        self.assertEqual(counts["calls_of_the_campaign_removed"], 3)
        self.assertEqual(counts["queries_asked_in_the_campaign_s_sessions_alone"], {"held out by the benchmark": 1, "first asked in the window": 1, "other": 0})
        self.assertEqual((counts["held_out_queries_of_the_benchmark"], counts["held_out_queries_of_the_benchmark_not_in_the_test"]), (2, 1))

    def test_a_text_equal_to_a_tuning_a_synthetic_or_a_training_query_is_dropped_whatever_the_service(self):
        calls = [call("chronicle", "Copper  Bridge", self.IN, "s1"), call("haystack", "lease RENEWAL", self.IN, "s1"), call("haystack", "written one", self.BEFORE, "s1"),
                 call("chronicle", "fresh", self.IN, "s1")]
        queries, counts = self.run_rule(calls, held_out=[("haystack", "written one")], tuning_texts=["copper bridge"], synthetic=["Lease renewal"], training=["Written  one"])
        self.assertEqual([query["query"] for query in queries], ["fresh"])
        self.assertEqual(counts["left_out"], {"held-out: " + final_prepare.EQUALS_TRAINING: 1, "later: " + final_prepare.EQUALS_S: 1, "later: " + final_prepare.EQUALS_TUNING: 1})

    def test_a_tuning_query_asked_again_is_no_test_query(self):
        calls = [call("haystack", "tuned", self.BEFORE - 9, "s1"), call("haystack", "tuned", self.IN, "s2")]
        queries, counts = self.run_rule(calls, tuning=[("haystack", "tuned")], tuning_texts=["tuned"])
        self.assertEqual((queries, counts["left_out"]), ([], {}))


class Synthetic(unittest.TestCase):
    def test_a_new_slice_draws_none_of_the_excluded_pieces_and_the_same_on_every_run(self):
        drawn = final_prepare.draw_synthetic(range(1000), range(0, 1000, 2), 100, 7)
        self.assertEqual((len(drawn), len(set(drawn)), drawn), (100, 100, sorted(drawn)))
        self.assertTrue(all(piece % 2 == 1 for piece in drawn))
        self.assertEqual(drawn, final_prepare.draw_synthetic(reversed(range(1000)), set(range(0, 1000, 2)), 100, 7))
        self.assertNotEqual(drawn, final_prepare.draw_synthetic(range(1000), range(0, 1000, 2), 100, 8))
        second = final_prepare.draw_synthetic(range(1000), set(range(0, 1000, 2)) | set(drawn), 100, 7)
        self.assertFalse(set(second) & set(drawn))
        with self.assertRaises(ValueError):
            final_prepare.draw_synthetic(range(10), range(5), 6, 7)

    def test_a_written_query_is_dropped_for_the_first_set_that_holds_its_folded_text(self):
        sets = [("S", {"copper bridge"}), ("tuning", {"copper bridge", "lease"}), ("training", {"written"})]
        self.assertEqual(final_prepare.synthetic_drop("Copper  BRIDGE", sets), "S")
        self.assertEqual(final_prepare.synthetic_drop(" lease ", sets), "tuning")
        self.assertEqual(final_prepare.synthetic_drop("Written", sets), "training")
        self.assertIsNone(final_prepare.synthetic_drop("fresh", sets))


class OnDisk(unittest.TestCase):
    """The delivered directory and the gate on files, in a temporary private directory."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.student = os.path.join(self.temporary.name, "student")
        os.makedirs(os.path.join(self.student, "train", "LK-s1", "model", "1_Pooling"), mode=0o700)
        os.chmod(self.student, 0o700)
        self.run = os.path.join(self.student, "train", "LK-s1")
        self.stock = os.path.join(self.temporary.name, "stock")
        os.makedirs(self.stock)
        self.write(os.path.join(self.stock, "tokenizer_config.json"), json.dumps({"model_max_length": 10 ** 30, "pad_token": "<pad>"}))
        self.write(os.path.join(self.run, "model", "tokenizer_config.json"), json.dumps({"model_max_length": 2048, "pad_token": "<pad>"}))
        self.write(os.path.join(self.run, "model", "model.safetensors"), "weights")
        self.write(os.path.join(self.run, "model", "1_Pooling", "config.json"), "{}")
        self.query_table = os.path.join(self.temporary.name, "R.jsonl")
        self.write(self.query_table, "{}\n")

    def tearDown(self):
        self.temporary.cleanup()

    @staticmethod
    def write(path, text):
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text)

    def quiet(self, function, arguments):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            function(arguments)
        return out.getvalue()

    def deliver(self):
        self.quiet(student_deliver.make, argparse.Namespace(student_dir=self.student, run="train/LK-s1", stock_dir=self.stock))
        return store.read_json(os.path.join(self.run, "delivered.json"))

    def gate(self):
        return self.quiet(final_prepare.manifest, argparse.Namespace(student_dir=self.student, input=["queries/R=" + self.query_table]))

    def record_choice(self, identity):
        store.write_json(os.path.join(self.student, "choice.json"), choice(identity=identity))

    def test_the_delivered_directory_is_the_model_with_the_stock_limit_and_every_file_recorded(self):
        record = self.deliver()
        self.assertEqual(sorted(record["files"]), ["1_Pooling/config.json", "model.safetensors", "tokenizer_config.json"])
        self.assertEqual(record["changed"], {"tokenizer_config.json": {"model_max_length": [2048, 10 ** 30]}})
        delivered = store.read_json(os.path.join(self.run, "delivered", "tokenizer_config.json"))
        self.assertEqual(delivered, {"model_max_length": 10 ** 30, "pad_token": "<pad>"})
        self.assertEqual(store.read_json(os.path.join(self.run, "model", "tokenizer_config.json"))["model_max_length"], 2048)
        self.assertEqual(student_deliver.delivered_record(self.run)[1], [])
        with self.assertRaises(SystemExit):
            self.deliver()

    def test_a_changed_tokenizer_file_is_found_though_no_weight_changed(self):
        self.deliver()
        self.write(os.path.join(self.run, "delivered", "1_Pooling", "config.json"), '{"pooling_mode": "other"}')
        self.assertEqual(student_deliver.delivered_record(self.run)[1], [("1_Pooling/config.json", "other content")])

    def test_the_gate_refuses_without_a_choice_and_when_none_was_chosen(self):
        self.deliver()
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertEqual(str(refusal.exception), final_prepare.NO_CHOICE)
        store.write_json(os.path.join(self.student, "choice.json"), {"recorded_at": "t", "chosen": None})
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertEqual(str(refusal.exception), final_prepare.NO_CHOICE)

    def test_the_gate_writes_a_manifest_once_and_goes_on_only_with_the_identical_run(self):
        record = self.deliver()
        self.record_choice(record["identity"])
        self.assertFalse(json.loads(self.gate())["resumed"])
        written = store.read_json(os.path.join(self.student, "final", "manifest.json"))["manifest"]
        self.assertEqual(sorted(written["delivered"]["files"]), sorted(record["files"]))
        self.assertTrue(json.loads(self.gate())["resumed"])
        self.write(self.query_table, "{}\n{}\n")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("input: queries/R: other content", str(refusal.exception))

    def test_the_gate_refuses_a_delivered_directory_that_changed_or_that_the_choice_did_not_record(self):
        record = self.deliver()
        self.record_choice("another identity")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("not the one the choice recorded", str(refusal.exception))
        self.record_choice(record["identity"])
        self.write(os.path.join(self.run, "delivered", "tokenizer_config.json"), "{}")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("not as it was recorded", str(refusal.exception))


class Fabricated(unittest.TestCase):
    """Fabricated tables for the final run: a benchmark of two tuning and two held-out queries, a corpus of 25
    sessions, and a scan after the window's end with calls of three families."""

    BEFORE, IN = final_prepare.LIMIT_MS - 5000, final_prepare.LIMIT_MS + 5000

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.data, self.student, self.scan = (os.path.join(root, name) for name in ("data", "student", "scan"))
        for directory in (self.data, self.student, self.scan):
            os.makedirs(directory, mode=0o700)
            os.chmod(directory, 0o700)
        tuning = os.path.join(self.data, "runs", "tuning")
        for part in ("chronicle", "haystack", "queries", "vectors/eg2/chronicle", "vectors/eg2/haystack"):
            os.makedirs(os.path.join(tuning, part))
        os.makedirs(os.path.join(self.data, "transcripts"))
        os.makedirs(os.path.join(self.scan, "transcripts"))
        os.makedirs(os.path.join(self.student, "train", "fq"))
        sessions = [{"place": place, "id": "c%d" % place, "group": "p%d" % place, "project": "proj", "started_ms": 100, "last_ms": 1000, "families": ["old-root"],
                     "first_piece": place, "pieces": 1} for place in range(25)]
        store.write_lines(os.path.join(tuning, "chronicle", "sessions.jsonl"), sessions)
        store.write_lines(os.path.join(tuning, "chronicle", "texts.jsonl"), [{"t": "piece %d" % place, "s": "", "id": "c%d/x" % place} for place in range(25)])
        store.write_lines(os.path.join(tuning, "haystack", "records.jsonl"), [{"place": place, "key": "k%d" % place, "project": "proj", "status": "actual", "created_ms": 1000,
                                                                              "first_piece": place, "pieces": 1} for place in range(25)])
        store.write_lines(os.path.join(tuning, "haystack", "texts.jsonl"), [{"t": "chunk", "s": "", "id": "k"}])
        store.write_json(os.path.join(tuning, "prepare.json"), {"run": "tuning", "sessions": 25, "pieces": 25, "records": 25, "chunks": 1, "exports": {"chronicle": "x", "haystack": "y"},
                                                                "slices": {name: {"queries": 1} for name in ("R", "T", "H")}})
        for name, texts in (("R", ["tuned chronicle"]), ("T", ["tuned haystack"]), ("H", ["tuned haystack"]), ("S", ["a synthetic one"])):
            store.write_lines(os.path.join(tuning, "queries", name + ".jsonl"), [{"id": "t", "text": text, "piece": 24} for text in texts])
        store.write_json(os.path.join(tuning, "queries", "S.record.json"), {"written": 1, "eligible_pieces": 0, "drawn": 0, "seed": 0})
        dataset = [("chronicle", "tuned chronicle", "tuning"), ("haystack", "tuned haystack", "tuning"), ("haystack", "held one", "held-out"), ("chronicle", "held by the campaign", "held-out")]
        store.write_lines(os.path.join(self.data, "transcripts", "queries.jsonl"), [{"id": benchmark_data.query_id(service, text), "service": service, "query": text, "split": split}
                                                                                    for service, text, split in dataset])
        store.write_lines(os.path.join(self.student, "train", "fq", "queries.jsonl"), [{"id": "w", "text": "A written training query"}])
        store.write_json(os.path.join(self.student, "train", "fq", "record.json"), {"queries": 1})
        store.write_json(os.path.join(self.data, "transcripts", "record.json"), {"queries": 4})
        # The unit's tuning run: the benchmark's model by a link, a model of its own by a directory.
        os.makedirs(os.path.join(self.student, "runs", "tuning", "vectors", "LK-s1", "chronicle"))
        os.symlink(os.path.join(tuning, "vectors", "eg2"), os.path.join(self.student, "runs", "tuning", "vectors", "eg2"))
        store.write_json(os.path.join(self.student, "choice.json"), choice())
        # The scan: the campaign's root with a sub-agent, and two other roots. Sessions of the corpus end before every call.
        files = []
        for session_id, kind, family in (("camp-root", "main", None), ("camp-sub", "subagent", "camp-root"), ("root-a", "main", None), ("root-b", "main", None)):
            path = os.path.join(root, session_id + ".jsonl")
            with open(path, "w") as handle:
                handle.write("{}\n")
            files.append({"format": 2, "path": path, "size": 3, "mtime_ns": 1, "kind": kind, "family_directory": family, "session_id": session_id, "parent_session": None,
                          "last_ms": self.IN, "changed_while_read": False})
        store.write_lines(os.path.join(self.scan, "transcripts", "scanned-files.jsonl"), files)
        self.transcript_of = {line["session_id"]: line["path"] for line in files}
        store.write_lines(os.path.join(self.scan, "transcripts", "sessions.jsonl"), [{"id": "p%d" % place, "last_ms": 2000 + place, "families": ["old-root"]} for place in range(24)])
        calls = [("haystack", "held one", self.BEFORE, "root-a", "root-a"), ("chronicle", "held by the campaign", self.BEFORE, "camp-sub", "camp-root"),
                 ("chronicle", "a later one", self.IN, "root-b", "root-b"), ("haystack", "a later one", self.IN + 1, "root-a", "root-a"),
                 ("haystack", "the campaign asks", self.IN, "camp-root", "camp-root"), ("haystack", "a WRITTEN  training query", self.IN, "root-a", "root-a"),
                 ("chronicle", "tuned chronicle", self.BEFORE - 9, "root-a", "root-a")]
        store.write_lines(os.path.join(self.scan, "transcripts", "calls.jsonl"), [
            {"service": service, "query": text, "mode": "hybrid", "asked_at_ms": at, "asked_in": asked_in, "asked_in_family": family, "other_arguments": {}}
            for service, text, at, asked_in, family in calls])
        self.record = {"complete": True, "until": final_prepare.WINDOW_END, "began_at": "2026-12-08T01:05:00Z", "written_at": "2026-12-08T01:10:00Z", "files_in_outputs": 4,
                       "calls": 7, "sessions": 24}
        store.write_json(os.path.join(self.scan, "transcripts", "record.json"), self.record)

    def tearDown(self):
        self.temporary.cleanup()

    def lay_out(self, campaign_session="camp-sub", train="train"):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            final_prepare.queries(argparse.Namespace(data_dir=self.data, student_dir=self.student, scan_dir=self.scan, campaign_session=campaign_session, train=train, run="final"))
        return json.loads(out.getvalue())


class QueriesOnDisk(Fabricated):
    """The lay-out of the final run's queries."""

    def test_a_campaign_transcript_removed_after_the_scan_changes_nothing(self):
        # The reviewer's sequence (C2): the scan saw the campaign's sub-agent; its transcript is gone when the queries
        # are laid out. Its call, the only one of a held-out query, must still leave with the campaign.
        os.remove(self.transcript_of["camp-sub"])
        out = self.lay_out(campaign_session="camp-root")
        self.assertEqual(out["sessions_of_the_campaign"], 2)
        self.assertEqual(out["counts"]["calls_of_the_campaign_removed"], 2)
        self.assertEqual(out["counts"]["queries"]["held-out"], {"chronicle": 0, "haystack": 1})
        self.assertEqual([query["text"] for query in store.read_lines(os.path.join(self.student, "runs", "final", "queries", "R.jsonl"))], ["a later one"])

    def refused(self, **arguments):
        with self.assertRaises(SystemExit) as refusal:
            self.lay_out(**arguments)
        return str(refusal.exception)

    def test_an_exclusion_table_that_is_not_there_is_a_refusal_that_names_it(self):
        # C3. The reviewer's case is the last: without the written training queries a known training query was scored.
        tuning = os.path.join(self.data, "runs", "tuning", "queries")
        for path in [os.path.join(tuning, name + ".jsonl") for name in ("R", "T", "H", "S")] + [os.path.join(self.student, "train", "fq", "queries.jsonl")]:
            kept = path + ".kept"
            os.rename(path, kept)
            self.assertIn(path, self.refused())
            os.rename(kept, path)
        self.assertIn(os.path.join(self.student, "nowhere", "fq"), self.refused(train="nowhere"))
        self.assertFalse(os.path.exists(os.path.join(self.student, "runs", "final", "queries", "record.json")))

    def test_an_empty_exclusion_table_is_refused_unless_its_record_says_that_none_was_written(self):
        path = os.path.join(self.student, "train", "fq", "queries.jsonl")
        store.write_lines(path, [])
        message = self.refused()
        self.assertIn(path, message)
        self.assertIn("0", message)
        store.write_json(os.path.join(self.student, "train", "fq", "record.json"), {"queries": 0})
        out = self.lay_out()
        # No written training query is known then: the call that equals one is a query of the later cohort.
        self.assertEqual(out["counts"]["queries"]["later"], {"chronicle": 1, "haystack": 2})

    def test_a_table_of_the_scan_or_of_the_export_that_is_not_there_is_a_refusal_that_names_it(self):
        scan, tuning = os.path.join(self.scan, "transcripts"), os.path.join(self.data, "runs", "tuning")
        for path in (os.path.join(scan, "calls.jsonl"), os.path.join(scan, "sessions.jsonl"), os.path.join(self.data, "transcripts", "queries.jsonl"),
                     os.path.join(tuning, "chronicle", "sessions.jsonl"), os.path.join(tuning, "haystack", "records.jsonl")):
            kept = path + ".kept"
            os.rename(path, kept)
            self.assertIn(path, self.refused())
            os.rename(kept, path)
        # A table that holds another number of lines than its record says is not the table that was written.
        store.write_json(os.path.join(scan, "record.json"), dict(self.record, calls=8))
        self.assertIn("calls.jsonl", self.refused())

    def test_a_scan_begun_before_the_window_s_end_is_refused_though_it_ended_after(self):
        # A file read before the end can lack calls made before the end (C2).
        store.write_json(os.path.join(self.scan, "transcripts", "record.json"), dict(self.record, began_at="2026-12-08T00:59:59Z"))
        with self.assertRaises(SystemExit) as refusal:
            self.lay_out()
        self.assertIn("began", str(refusal.exception))

    def test_a_scan_without_the_files_its_outputs_were_made_from_is_refused(self):
        os.remove(os.path.join(self.scan, "transcripts", "scanned-files.jsonl"))
        with self.assertRaises(SystemExit) as refusal:
            self.lay_out()
        self.assertIn("scanned-files.jsonl", str(refusal.exception))

    def test_the_queries_are_laid_out_by_cohort_without_the_campaign_s_and_without_known_texts(self):
        out = self.lay_out()
        run = os.path.join(self.student, "runs", "final")
        self.assertEqual(out["sessions_of_the_campaign"], 2)
        self.assertEqual(out["counts"]["calls_of_the_campaign_removed"], 2)
        self.assertEqual(out["counts"]["queries_asked_in_the_campaign_s_sessions_alone"], {"held out by the benchmark": 1, "first asked in the window": 1, "other": 0})
        self.assertEqual(out["counts"]["queries"], {"held-out": {"chronicle": 0, "haystack": 1}, "later": {"chronicle": 1, "haystack": 1}})
        self.assertEqual(out["counts"]["left_out"], {"later: " + final_prepare.EQUALS_TRAINING: 1})
        tables = {name: store.read_lines(os.path.join(run, "queries", name + ".jsonl")) for name in ("R", "T", "H")}
        self.assertEqual([query["text"] for query in tables["R"]], ["a later one"])
        self.assertEqual(sorted(query["text"] for query in tables["T"]), ["a later one", "held one"])
        self.assertEqual(sorted(query["text"] for query in tables["H"]), ["a later one", "held one"])
        # 24 sessions of the corpus are in the scan and end before every call; the 25th has no time and is no candidate.
        self.assertTrue(all(len(query["candidates"]) == 24 and query["scored"] for query in tables["R"] + tables["T"]))
        self.assertEqual(out["corpus_sessions_whose_last_timestamp_changed"], 25)
        meta = {line["id"]: line for line in store.read_lines(os.path.join(run, "queries", "meta.jsonl"))}
        self.assertEqual(sorted((line["service"], line["cohort"], line["cluster"]) for line in meta.values()),
                         [("chronicle", "later", "root-b"), ("haystack", "held-out", "root-a"), ("haystack", "later", "root-a")])
        self.assertEqual(out["slices"]["T"], {"held-out": {"queries": 1, "scored": 1}, "later": {"queries": 1, "scored": 1}})
        self.assertTrue(os.path.islink(os.path.join(run, "chronicle", "texts.jsonl")))
        self.assertEqual(os.readlink(os.path.join(run, "vectors", "eg2", "chronicle")), os.path.realpath(os.path.join(self.data, "runs", "tuning", "vectors", "eg2", "chronicle")))
        self.assertEqual(os.readlink(os.path.join(run, "vectors", "LK-s1", "chronicle")), os.path.realpath(os.path.join(self.student, "runs", "tuning", "vectors", "LK-s1", "chronicle")))
        self.assertFalse(os.path.lexists(os.path.join(run, "vectors", "LK-s1", "haystack")))
        self.assertEqual(store.read_json(os.path.join(run, "prepare.json"))["exports"], {"chronicle": "x", "haystack": "y"})
        with self.assertRaises(SystemExit):
            self.lay_out()

    def test_it_refuses_without_a_choice_and_a_scan_that_is_early_incomplete_or_of_another_limit(self):
        for change in ({"written_at": "2026-12-08T00:59:59Z"}, {"complete": False}, {"until": "2026-12-09T01:00:00Z"}):
            store.write_json(os.path.join(self.scan, "transcripts", "record.json"), dict(self.record, **change))
            with self.assertRaises(SystemExit) as refusal:
                self.lay_out()
            self.assertIn("the scan must be complete", str(refusal.exception))
        store.write_json(os.path.join(self.scan, "transcripts", "record.json"), dict(self.record, files_in_outputs=5))
        with self.assertRaises(SystemExit) as refusal:
            self.lay_out()
        self.assertIn("list of files", str(refusal.exception))
        store.write_json(os.path.join(self.scan, "transcripts", "record.json"), self.record)
        os.remove(os.path.join(self.student, "choice.json"))
        with self.assertRaises(SystemExit) as refusal:
            self.lay_out()
        self.assertEqual(str(refusal.exception), final_prepare.NO_CHOICE)


class StubWriter:
    """In the place of the writer model: for the passage "piece N" the query of number N, and for piece 13 the
    query of piece 1, so that one piece of each new slice gets the same query; no answer at the first attempt for
    N = 14."""

    version = "stub"
    asked = []

    def __init__(self, model_dir, *options):
        pass

    def answers(self, prompts, sampling):
        out = []
        for prompt in prompts:
            number = int(prompt.split("<passage>\npiece ")[1].split("\n")[0])
            StubWriter.asked.append((number, sampling["temperature"]))
            out.append("" if number == 14 and sampling["temperature"] == 0.0 else "which made up session holds the note of number %d" % (1 if number == 13 else number))
        return out


class Stopped(Exception):
    pass


class WrittenSlices(Fabricated):
    """The two new written slices with a stub in the place of the writer: S2 from pieces 12 to 15 of the corpus, S2r
    from pieces 0 to 2 of the reserved corpus (sessions 0 to 11)."""

    def setUp(self):
        super().setUp()
        import student_runs
        self.lay_out()
        os.makedirs(os.path.join(self.student, "chronicle"))
        store.write_json(os.path.join(self.student, "chronicle", "list.json"), {"reserved_families": ["fam-r"], "family_of_corpus_producer": {
            "p%d" % place: ("fam-r" if place < 12 else "fam-t") for place in range(25)}})
        store.write_json(os.path.join(self.student, "chronicle", "kept.json"), {"sessions": {"t": {"family": "fam-t"}}})
        with contextlib.redirect_stdout(io.StringIO()):
            student_runs.reserved(argparse.Namespace(student_dir=self.student, run="final", to="final-reserved", slices="R,T,H"))
        os.makedirs(os.path.join(self.student, "final"), exist_ok=True)
        store.write_json(os.path.join(self.student, "final", "synthetic-draw.json"), {"S2": [12, 13, 14, 15], "S2r": [0, 1, 2], "seeds": {}})
        self.model = os.path.join(self.temporary.name, "writer")
        os.makedirs(self.model)
        for name in ("config.json", "model.safetensors.index.json"):
            with open(os.path.join(self.model, name), "w") as handle:
                handle.write("{}")
        StubWriter.asked = []

    def write(self, name):
        import local_llm
        run = "final" if name == "S2" else "final-reserved"
        with mock.patch.object(local_llm, "LocalModel", StubWriter), contextlib.redirect_stdout(io.StringIO()) as out:
            final_prepare.write(argparse.Namespace(data_dir=self.data, student_dir=self.student, train="train", run=run, slice=name, model_dir=self.model))
        return json.loads(out.getvalue())

    def table(self, run):
        return store.read_lines(os.path.join(self.student, "runs", run, "queries", "S.jsonl"))

    def test_the_slice_of_the_reserved_run_is_written_after_the_other_and_repeats_none_of_its_queries(self):
        # C3: the texts the reserved run's slice may not repeat are the other slice's own table, and that table must
        # be there, whole. Before, a file of texts that was not there was read as "no texts".
        with self.assertRaises(SystemExit) as refusal:
            self.write("S2r")
        self.assertIn(os.path.join(self.student, "runs", "final", "queries", "S.record.json"), str(refusal.exception))
        first = self.write("S2")
        self.assertEqual((first["queries"], first["counts"]["first_empty"], first["counts"]["second_attempts"]), (4, 1, 1))
        second = self.write("S2r")
        self.assertEqual((second["queries"], second["dropped"]["equal to a query of the other new slice"]), (2, 1))
        whole, reserved = self.table("final"), self.table("final-reserved")
        self.assertEqual([query["piece"] for query in whole], [12, 13, 14, 15])
        self.assertEqual([query["piece"] for query in reserved], [0, 2])
        self.assertFalse({student_data.folded(query["text"]) for query in whole} & {student_data.folded(query["text"]) for query in reserved})
        self.assertTrue(all(query["candidates"] == list(range(12)) and query["target_place"] == query["piece"] for query in reserved))
        for name in ("S2", "S2r"):
            with self.assertRaises(SystemExit):
                self.write(name)

    def test_a_slice_stopped_between_its_table_and_its_record_is_written_again_and_is_the_same(self):
        # The stop of rehearsal (b): the process ends right after the slice's table is on the disk.
        whole_table = os.path.join(self.student, "runs", "final", "queries", "S.jsonl")
        original = store.write_lines

        def stops_after_the_table(path, lines):
            original(path, lines)
            if path == whole_table:
                raise Stopped()

        with mock.patch.object(store, "write_lines", stops_after_the_table), self.assertRaises(Stopped):
            self.write("S2")
        stopped = self.table("final")
        self.assertEqual(len(stopped), 4)
        with self.assertRaises(SystemExit) as refusal:
            self.write("S2r")
        self.assertIn("S.record.json", str(refusal.exception))
        self.assertFalse(os.path.exists(os.path.join(self.student, "runs", "final-reserved", "queries", "S.jsonl")))
        again = self.write("S2")
        self.assertEqual(self.table("final"), stopped)
        self.assertEqual(again["queries"], 4)
        self.assertEqual(self.write("S2r")["dropped"]["equal to a query of the other new slice"], 1)
        self.assertEqual([query["piece"] for query in self.table("final-reserved")], [0, 2])


if __name__ == "__main__":
    unittest.main()
