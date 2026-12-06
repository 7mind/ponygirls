"""Tests of the lookup of the tuning queries' clusters (the reviewer's check of the final test's code, finding 8):
it parsed the benchmark's dataset of queries, held-out rows and their text among them, to use the tuning rows."""

import argparse
import contextlib
import io
import os
import tempfile
import unittest
from unittest import mock

import store
import student_data
import student_rule
import student_sessions


class Clusters(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.data, self.student = (os.path.join(self.temporary.name, name) for name in ("data", "student"))
        for directory in (self.data, self.student):
            os.makedirs(directory, mode=0o700)
            os.chmod(directory, 0o700)
        os.makedirs(os.path.join(self.data, "transcripts"))
        os.makedirs(os.path.join(self.data, "runs", "tuning", "queries"))
        os.makedirs(os.path.join(self.student, "scans", "scan-1"))
        store.write_json(os.path.join(self.student, "scans", "scan-1", "record.json"), {"made_up": True})
        # The benchmark's dataset: a tuning row and a held-out row, each with its made-up text.
        self.mixed = os.path.join(self.data, "transcripts", "queries.jsonl")
        store.write_lines(self.mixed, [{"id": "q-tuned", "split": "tuning", "query": "a made-up tuning query", "asked_in": "s1", "asked_in_family": "fam-1"},
                                       {"id": "q-held", "split": "held-out", "query": "a made-up held-out query", "asked_in": "s2", "asked_in_family": "fam-2"}])
        for name, ids in (("R", ["q-tuned"]), ("T", []), ("H", [])):
            store.write_lines(os.path.join(self.data, "runs", "tuning", "queries", name + ".jsonl"), [{"id": key, "text": "a made-up tuning query"} for key in ids])
        # A table of the tuning rows alone, as a rehearsal's lay-out holds one: id, cluster, and columns of its own.
        self.source = os.path.join(self.temporary.name, "meta.jsonl")
        store.write_lines(self.source, [{"id": "q-tuned", "cluster": "fam-1", "cohort": "later", "service": "chronicle"}])

    def make(self, source):
        with contextlib.redirect_stdout(io.StringIO()):
            student_rule.tuning_clusters(argparse.Namespace(data_dir=self.data, student_dir=self.student, scan="scan-1", source=source))

    def looked_up(self):
        """Calls the lookup; returns (its clusters, the files that were opened through store.py)."""
        opened = []

        def recorded(path, *more, **named):
            opened.append(os.path.realpath(path))
            return open(path, *more, **named)

        # The lookup as it was read the scan for the families; without a scan every query keeps the family its row names.
        with mock.patch.object(store, "open", recorded, create=True), mock.patch.object(student_sessions, "read_scan", lambda student, scan: ([], None)), \
                mock.patch.object(student_data, "scanned_sessions", lambda files: {}), mock.patch.object(student_data, "family_components", lambda sessions: {}):
            return student_rule.clusters_of(self.data, self.student, "scan-1"), opened

    def test_the_lookup_does_not_open_the_benchmark_s_dataset_of_queries(self):
        if hasattr(student_rule, "tuning_clusters"):
            self.make(self.source)
        clusters, opened = self.looked_up()
        self.assertNotIn(os.path.realpath(self.mixed), opened, "the benchmark's dataset of queries, held-out rows and their text among them, was parsed")
        self.assertEqual(clusters, {"q-tuned": "fam-1"})
        self.assertEqual(sorted(os.path.basename(path) for path in opened), ["tuning-clusters.json", "tuning-clusters.jsonl"])

    def test_the_table_is_two_columns_of_the_tuning_rows_written_once(self):
        self.make(self.source)
        directory = os.path.join(self.student, "scans", "scan-1")
        self.assertEqual(store.read_lines(os.path.join(directory, "tuning-clusters.jsonl")), [{"id": "q-tuned", "cluster": "fam-1"}])
        record = store.read_json(os.path.join(directory, "tuning-clusters.json"))
        self.assertEqual((record["queries"], record["columns_copied"], record["copied_from"]), (1, ["id", "cluster"], os.path.realpath(self.source)))
        with self.assertRaises(SystemExit) as refused:
            self.make(self.source)
        self.assertIn("is written once", str(refused.exception))

    def test_a_table_that_is_not_of_the_tuning_run_s_queries_alone_is_refused(self):
        for rows in ([{"id": "q-tuned", "cluster": "fam-1"}, {"id": "q-held", "cluster": "fam-2"}], [], [{"id": "q-tuned", "cluster": ""}]):
            store.write_lines(self.source, rows)
            with self.assertRaises(SystemExit) as refused:
                self.make(self.source)
            self.assertIn("does not hold one cluster for each query of the benchmark's tuning run and for no other", str(refused.exception))
        self.assertFalse(os.path.exists(os.path.join(self.student, "scans", "scan-1", "tuning-clusters.jsonl")))

    def test_a_table_with_another_number_of_lines_than_its_record_says_is_refused(self):
        self.make(self.source)
        store.write_lines(os.path.join(self.student, "scans", "scan-1", "tuning-clusters.jsonl"), [])
        with self.assertRaises(SystemExit):
            student_rule.clusters_of(self.data, self.student, "scan-1")


if __name__ == "__main__":
    unittest.main()
