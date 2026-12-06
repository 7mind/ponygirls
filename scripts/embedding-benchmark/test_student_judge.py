"""Tests of the stores of grades by judge. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import tempfile
import unittest

import local_llm
import store
import student_judge


class Key(unittest.TestCase):
    def test_the_key_is_the_directory_s_name_and_a_digest_of_the_identity(self):
        one = {"directory_name": "judge-a", "config.json.sha256": "1", "model.safetensors.index.json.sha256": "2"}
        key = student_judge.judge_key(one)
        self.assertTrue(key.startswith("judge-a-") and len(key) == len("judge-a-") + 12)
        self.assertEqual(key, student_judge.judge_key(dict(reversed(list(one.items())))))
        self.assertNotEqual(key, student_judge.judge_key(dict(one, **{"config.json.sha256": "9"})))
        self.assertNotEqual(key, student_judge.judge_key(dict(one, directory_name="judge-b")))


class Same(unittest.TestCase):
    def test_grades_of_two_stores_are_compared_over_the_pairs_in_both_and_over_those_each_graded_for_itself(self):
        def line(query, piece, grade):
            return {"prompt": "p", "query_id": query, "piece_id": piece, "grade": grade, "answer": ""}
        copied = [line("q1", "a", 2), line("q1", "b", 0)]
        ours = copied + [line("q2", "a", 3), line("q2", "b", 1), line("q3", "a", 0)]
        theirs = copied + [line("q2", "a", 3), line("q2", "b", 2), line("q9", "z", 1)]
        self.assertEqual(student_judge.same_grades(ours, theirs, 2), {
            "pairs_in_our_store": 5, "pairs_in_the_benchmark_s_store": 5, "pairs_in_both": 4, "of_them_with_the_same_grade": 3,
            "pairs_each_store_graded_for_itself": 2, "of_those_with_the_same_grade": 1})


class Views(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.data, self.student = os.path.join(root, "data"), os.path.join(root, "student")
        for directory in (self.data, self.student):
            os.makedirs(os.path.join(directory, "judge"), mode=0o700)
            os.chmod(directory, 0o700)
        self.models = {}
        for name in ("first", "second"):
            path = os.path.join(root, name)
            os.makedirs(path)
            for file_name in ("config.json", "model.safetensors.index.json"):
                with open(os.path.join(path, file_name), "w") as handle:
                    handle.write(name + file_name)
            self.models[name] = path
        store.write_lines(os.path.join(self.data, "judge", "runs.jsonl"), [{"run": "tuning", "model": local_llm.identity(self.models["first"])}])
        store.write_lines(os.path.join(self.student, "judge", "grades.jsonl"), [{"prompt": "p", "query_id": "q", "piece_id": "x", "grade": 2, "answer": "GRADE: 2"}])
        store.write_json(os.path.join(self.student, "judge", "exports.json"), {"chronicle": "c", "haystack": "h"})
        self.run_directory = os.path.join(self.student, "runs", "tuning")
        for name in ("chronicle", "haystack", "queries", "vectors", "rankings/T", "pool"):
            os.makedirs(os.path.join(self.run_directory, name))
        store.write_json(os.path.join(self.run_directory, "prepare.json"), {"exports": {"chronicle": "c", "haystack": "h"}})
        store.write_lines(os.path.join(self.run_directory, "rankings", "T", "eg2-768.jsonl"), [{"id": "q", "top": [[0, 0, 0.5]]}])
        store.write_lines(os.path.join(self.run_directory, "pool", "T.jsonl"), [{"query_id": "q", "piece": 0, "piece_id": "x"}])

    def tearDown(self):
        self.temporary.cleanup()

    def make(self, model, run="tuning", base=None):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            student_judge.view(argparse.Namespace(data_dir=self.data, student_dir=self.student, run=run, base=base or self.run_directory, model_dir=self.models[model]))
        return json.loads(out.getvalue())

    def freeze(self, to):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            student_judge.freeze(argparse.Namespace(student_dir=self.student, base=self.run_directory, to=to))
        return json.loads(out.getvalue())

    def test_the_judge_that_made_the_benchmark_s_grades_starts_from_them_and_another_judge_from_none(self):
        first, second = self.make("first"), self.make("second")
        self.assertNotEqual(first["judge"], second["judge"])
        self.assertEqual((first["grades_the_store_started_from"], first["grades_in_the_store"]), (1, 1))
        self.assertEqual((second["grades_the_store_started_from"], second["grades_in_the_store"]), (None, 0))
        for made in (first, second):
            view = student_judge.view_of(self.student, made["judge"])
            self.assertEqual(os.readlink(os.path.join(view, "runs", "tuning", "rankings")), os.path.join(self.student, "runs", "tuning", "rankings"))
            self.assertEqual(store.require_data_dir(view), os.path.realpath(view))
        # A grade appended to one judge's store is in no other store.
        store.append_line(os.path.join(student_judge.view_of(self.student, second["judge"]), "judge", "grades.jsonl"), {"prompt": "p", "query_id": "q", "piece_id": "x", "grade": 0, "answer": ""})
        self.assertEqual(len(store.read_lines(os.path.join(student_judge.view_of(self.student, first["judge"]), "judge", "grades.jsonl"))), 1)
        self.assertEqual(len(store.read_lines(os.path.join(self.student, "judge", "grades.jsonl"))), 1)
        # Making the view again changes nothing of a store.
        self.assertEqual(self.make("second")["grades_in_the_store"], 1)

    def test_a_view_is_of_one_model_and_of_a_run_that_exists(self):
        made = self.make("first")
        self.assertEqual(student_judge.checked_view(self.student, self.models["first"]), student_judge.view_of(self.student, made["judge"]))
        with self.assertRaises(SystemExit):
            student_judge.checked_view(self.student, self.models["second"])
        with self.assertRaises(SystemExit):
            self.make("first", run="other", base=os.path.join(self.student, "runs", "no-such-run"))
        # A run of a view stays the run it was made of.
        frozen = os.path.join(self.student, "judges", student_judge.FROZEN_RUNS, "kept")
        self.freeze("kept")
        with self.assertRaises(SystemExit):
            self.make("first", run="tuning", base=frozen)

    def test_a_frozen_run_keeps_its_rankings_and_its_pool_when_the_run_it_is_of_gets_another_arm(self):
        record = self.freeze("tuning-kept")
        frozen = os.path.join(self.student, "judges", student_judge.FROZEN_RUNS, "tuning-kept")
        self.assertEqual((record["ranking_files"], record["pool_pairs"], record["copied_files"], record["of"]), ({"T": 1}, {"T": 1}, 2, self.run_directory))
        listed = store.read_json(os.path.join(frozen, student_judge.FROZEN_LIST))["copied"]
        self.assertEqual(sorted(listed), ["pool/T.jsonl", "rankings/T/eg2-768.jsonl"])
        self.assertEqual(listed["pool/T.jsonl"], student_judge.sha256_of(os.path.join(self.run_directory, "pool", "T.jsonl")))
        for name in ("chronicle", "haystack", "queries", "vectors", "prepare.json"):
            self.assertEqual(os.readlink(os.path.join(frozen, name)), os.path.join(self.run_directory, name))
        for name in student_judge.COPIED:
            self.assertFalse(os.path.islink(os.path.join(frozen, name)))
        # The unit's run gets another arm and its pool another pair: the frozen run has neither.
        store.write_lines(os.path.join(self.run_directory, "rankings", "T", "later-256.jsonl"), [{"id": "q", "top": [[1, 1, 0.4]]}])
        store.write_lines(os.path.join(self.run_directory, "pool", "T.jsonl"), [{"query_id": "q", "piece": 0, "piece_id": "x"}, {"query_id": "q", "piece": 1, "piece_id": "y"}])
        self.assertEqual(os.listdir(os.path.join(frozen, "rankings", "T")), ["eg2-768.jsonl"])
        self.assertEqual(len(store.read_lines(os.path.join(frozen, "pool", "T.jsonl"))), 1)
        made = self.make("second", run="tuning-kept", base=frozen)
        view = student_judge.view_of(self.student, made["judge"])
        self.assertEqual(os.readlink(os.path.join(view, "runs", "tuning-kept", "pool")), os.path.join(frozen, "pool"))
        with self.assertRaises(SystemExit):
            self.freeze("tuning-kept")

    def test_a_frozen_run_whose_files_are_not_those_of_its_list_is_refused(self):
        self.freeze("tuning-kept")
        frozen = os.path.join(self.student, "judges", student_judge.FROZEN_RUNS, "tuning-kept")
        student_judge.checked_frozen(frozen)
        store.write_lines(os.path.join(frozen, "rankings", "T", "later-256.jsonl"), [])
        with self.assertRaises(SystemExit):
            self.make("second", run="tuning-kept", base=frozen)
        os.remove(os.path.join(frozen, "rankings", "T", "later-256.jsonl"))
        self.make("second", run="tuning-kept", base=frozen)
        store.write_lines(os.path.join(frozen, "pool", "T.jsonl"), [{"query_id": "q", "piece": 0, "piece_id": "changed"}])
        with self.assertRaises(SystemExit):
            student_judge.checked_frozen(frozen)


if __name__ == "__main__":
    unittest.main()
