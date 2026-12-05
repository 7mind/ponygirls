"""Tests of a judge's loading options in its view and in the record of its runs. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest

import benchmark_eval
import local_llm
import store
import student_judge

SECOND = dict(local_llm.PLAIN_OPTIONS, chat_template_arguments={"enable_thinking": False})
THIRD = dict(local_llm.PLAIN_OPTIONS, gpus=2)


class ViewOptions(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.data, self.student, self.model = os.path.join(root, "data"), os.path.join(root, "student"), os.path.join(root, "second")
        for directory in (self.data, self.student):
            os.makedirs(os.path.join(directory, "judge"), mode=0o700)
            os.chmod(directory, 0o700)
        os.makedirs(self.model)
        for file_name in ("config.json", "model.safetensors.index.json"):
            with open(os.path.join(self.model, file_name), "w") as handle:
                handle.write(file_name)
        self.exports = {"chronicle": "c", "haystack": "h"}
        run = os.path.join(self.student, "runs", "tuning")
        for name in ("chronicle", "haystack", "queries", "vectors", "rankings", "pool"):
            os.makedirs(os.path.join(run, name))
        store.write_json(os.path.join(run, "prepare.json"), {"exports": self.exports})
        self.pairs = [{"query_id": "q", "query": "a query", "piece": 0, "piece_id": "x", "passage": "a passage", "summary": None}]
        store.write_lines(os.path.join(run, "pool", "T.jsonl"), self.pairs)
        with contextlib.redirect_stdout(io.StringIO()):
            student_judge.view(argparse.Namespace(data_dir=self.data, student_dir=self.student, run="tuning", base=run, model_dir=self.model))
        self.view = student_judge.checked_view(self.student, self.model)
        self.files = {}
        for name, options in (("second", SECOND), ("third", THIRD)):
            self.files[name] = os.path.join(root, name + ".json")
            store.write_json(self.files[name], options)

    def tearDown(self):
        self.temporary.cleanup()

    def give(self, name):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            student_judge.options(argparse.Namespace(student_dir=self.student, model_dir=self.model, file=self.files[name]))
        return json.loads(out.getvalue())

    def grade(self):
        with contextlib.redirect_stdout(io.StringIO()):
            student_judge.grade(argparse.Namespace(student_dir=self.student, model_dir=self.model, run="tuning", slices="T"))

    def stored(self):
        return store.read_json(student_judge.options_path(self.view))

    def test_a_view_without_options_grades_nothing(self):
        with self.assertRaises(SystemExit) as refused:
            self.grade()
        self.assertIn("no loading options", str(refused.exception))

    def test_options_are_replaced_only_while_the_store_holds_no_grade(self):
        self.assertEqual(self.give("second"), {"judge": os.path.basename(self.view), "options": SECOND, "the_view_had_options": False, "grades_in_the_store": 0})
        self.assertEqual(self.stored(), SECOND)
        self.give("third")
        self.assertEqual(self.stored(), THIRD)
        store.append_line(os.path.join(self.view, "judge", "grades.jsonl"), {"prompt": "p", "query_id": "q", "piece_id": "x", "grade": 2, "answer": "GRADE: 2"})
        self.assertEqual(self.give("third")["grades_in_the_store"], 1)
        with self.assertRaises(SystemExit):
            self.give("second")
        self.assertEqual(self.stored(), THIRD)

    def test_options_that_are_not_valid_are_not_written(self):
        store.write_json(self.files["second"], dict(SECOND, max_tokens=4096))
        with self.assertRaises(SystemExit):
            self.give("second")
        self.assertFalse(os.path.exists(student_judge.options_path(self.view)))

    def test_a_frozen_run_whose_files_changed_is_not_graded(self):
        self.give("second")
        with contextlib.redirect_stdout(io.StringIO()):
            student_judge.freeze(argparse.Namespace(student_dir=self.student, base=os.path.join(self.student, "runs", "tuning"), to="kept"))
            frozen = os.path.join(self.student, "judges", student_judge.FROZEN_RUNS, "kept")
            student_judge.view(argparse.Namespace(data_dir=self.data, student_dir=self.student, run="kept", base=frozen, model_dir=self.model))
        store.write_lines(os.path.join(frozen, "pool", "T.jsonl"), self.pairs + self.pairs)
        with self.assertRaises(SystemExit) as refused:
            with contextlib.redirect_stdout(io.StringIO()):
                student_judge.grade(argparse.Namespace(student_dir=self.student, model_dir=self.model, run="kept", slices="T"))
        self.assertIn("frozen run", str(refused.exception))

    def test_the_record_of_a_judge_s_run_holds_the_view_s_options(self):
        self.give("second")
        # Every pair of the pool has a grade in the store: the run sends nothing and loads no model.
        prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
        store.write_json(os.path.join(self.view, "judge", "exports.json"), self.exports)
        store.append_line(os.path.join(self.view, "judge", "grades.jsonl"), {"prompt": prompt, "query_id": "q", "piece_id": "x", "grade": 2, "answer": "GRADE: 2"})
        argv = sys.argv
        try:
            self.grade()
        finally:
            sys.argv = argv
        records = store.read_lines(os.path.join(self.view, "judge", "runs.jsonl"))
        self.assertEqual(len(records), 1)
        self.assertEqual(records[0]["options"], SECOND)
        self.assertEqual(records[0]["sampling"], benchmark_eval.JUDGE_SAMPLING)
        self.assertEqual((records[0]["pairs_already_graded"], records[0]["pairs_sent"]), (1, 0))


if __name__ == "__main__":
    unittest.main()
