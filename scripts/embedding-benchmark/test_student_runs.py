"""Tests of the student unit's runs of the harness. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import importlib.util
import io
import json
import os
import tempfile
import unittest

import store
import student_runs


class Reserved(unittest.TestCase):
    """A corpus of 30 sessions: 22 of a reserved family, 3 of a family without a training session, 4 of a family
    with one, 1 without a family."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.student = os.path.join(self.temporary.name, "student")
        run = os.path.join(self.student, "runs", "tuning")
        for part in ("chronicle", "haystack", "queries", "vectors"):
            os.makedirs(os.path.join(run, part), mode=0o700)
        os.makedirs(os.path.join(self.student, "chronicle"))
        os.chmod(self.student, 0o700)
        families = ["reserved"] * 22 + ["untrained"] * 3 + ["trained"] * 4 + [None]
        sessions = [{"place": place, "id": "c%d" % place, "group": "p%d" % place, "first_piece": 2 * place, "pieces": 2} for place in range(30)]
        store.write_lines(os.path.join(run, "chronicle", "sessions.jsonl"), sessions)
        store.write_json(os.path.join(run, "prepare.json"), {"exports": {}})
        store.write_json(os.path.join(self.student, "chronicle", "list.json"), {"reserved_families": ["reserved"],
                                                                                "family_of_corpus_producer": {"p%d" % place: family for place, family in enumerate(families)}})
        store.write_json(os.path.join(self.student, "chronicle", "kept.json"), {"sessions": {"t1": {"family": "trained"}, "t2": {"family": "other"}}})
        everything = list(range(30))
        store.write_lines(os.path.join(run, "queries", "R.jsonl"), [{"id": "r1", "candidates": everything, "scored": True}, {"id": "r2", "candidates": list(range(15, 30)), "scored": True},
                                                                    {"id": "r3", "candidates": [0, 1], "scored": False}])
        store.write_lines(os.path.join(run, "queries", "H.jsonl"), [{"id": "h1", "candidates": [5, 6], "scored": False}])
        store.write_lines(os.path.join(run, "queries", "S.jsonl"), [{"id": "s%d" % place, "target_place": place, "candidates": everything, "scored": True} for place in (0, 23, 26, 29, 21)])

    def tearDown(self):
        self.temporary.cleanup()

    def make(self):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            student_runs.reserved(argparse.Namespace(student_dir=self.student, run="tuning", to="tuning-reserved", slices="R,H,S"))
        return json.loads(out.getvalue())

    def test_the_reserved_corpus_is_the_sessions_of_families_none_of_whose_sessions_was_trained_on(self):
        sessions = store.read_lines(os.path.join(self.student, "runs", "tuning", "chronicle", "sessions.jsonl"))
        places, without_family = student_runs.reserved_places(self.student, sessions)
        self.assertEqual((sorted(places), without_family), (list(range(25)), 1))
        self.assertEqual({places[0], places[24]}, {"reserved family", "other family without a training session"})

    def test_a_reserved_family_with_a_training_session_is_refused(self):
        store.write_json(os.path.join(self.student, "chronicle", "kept.json"), {"sessions": {"t1": {"family": "reserved"}}})
        with self.assertRaises(SystemExit):
            self.make()

    def test_the_reserved_run_restricts_candidates_and_keeps_the_synthetic_queries_of_reserved_targets(self):
        record = self.make()
        self.assertEqual(record["reserved_corpus"], {"reserved family": {"sessions": 22, "pieces": 44}, "other family without a training session": {"sessions": 3, "pieces": 6}})
        run = os.path.join(self.student, "runs", "tuning-reserved")
        r = store.read_lines(os.path.join(run, "queries", "R.jsonl"))
        self.assertEqual([(query["id"], len(query["candidates"]), query["scored"]) for query in r], [("r1", 25, True), ("r2", 10, False), ("r3", 2, False)])
        self.assertEqual(store.read_lines(os.path.join(run, "queries", "H.jsonl")), store.read_lines(os.path.join(self.student, "runs", "tuning", "queries", "H.jsonl")))
        s = store.read_lines(os.path.join(run, "queries", "S.jsonl"))
        self.assertEqual([query["id"] for query in s], ["s0", "s23", "s21"])
        self.assertTrue(all(query["candidates"] == list(range(25)) for query in s))
        self.assertEqual(store.read_json(os.path.join(run, "queries", "S.rows.json")), [0, 1, 4])
        self.assertEqual(record["slices"]["S"], {"queries": 3, "scored": 3, "queries_of_the_whole_run": 5, "scored_in_the_whole_run": 5})
        self.assertEqual(os.readlink(os.path.join(run, "chronicle")), os.path.join(self.student, "runs", "tuning", "chronicle"))
        with self.assertRaises(SystemExit):
            self.make()

    def test_a_slice_whose_table_is_not_there_is_a_refusal_that_names_it(self):
        # C3: a table of the whole run that is not there is not a slice without queries.
        path = os.path.join(self.student, "runs", "tuning", "queries", "H.jsonl")
        os.remove(path)
        with self.assertRaises(SystemExit) as refusal:
            self.make()
        self.assertIn(path, str(refusal.exception))
        self.assertFalse(os.path.exists(os.path.join(self.student, "runs", "tuning-reserved", "reserve.json")))

    @unittest.skipUnless(importlib.util.find_spec("numpy"), "needs numpy (the harness's environment)")
    def test_the_reserved_run_s_synthetic_vectors_are_the_rows_its_table_kept(self):
        import numpy
        self.make()
        vectors = os.path.join(self.student, "runs", "tuning", "vectors", "m")
        os.makedirs(os.path.join(vectors, "queries"))
        os.makedirs(os.path.join(vectors, "chronicle"))
        numpy.save(os.path.join(vectors, "queries", "S.f16.npy"), numpy.arange(10, dtype=numpy.float16).reshape(5, 2))
        numpy.save(os.path.join(vectors, "queries", "R.f16.npy"), numpy.zeros((3, 2), dtype=numpy.float16))
        with contextlib.redirect_stdout(io.StringIO()):
            student_runs.vectors(argparse.Namespace(student_dir=self.student, run="tuning", to="tuning-reserved", model="m", slices="R,S"))
        target = os.path.join(self.student, "runs", "tuning-reserved", "vectors", "m")
        self.assertEqual(numpy.load(os.path.join(target, "queries", "S.f16.npy")).tolist(), [[0.0, 1.0], [2.0, 3.0], [8.0, 9.0]])
        self.assertTrue(os.path.islink(os.path.join(target, "queries", "R.f16.npy")) and os.path.islink(os.path.join(target, "chronicle")))


if __name__ == "__main__":
    unittest.main()
