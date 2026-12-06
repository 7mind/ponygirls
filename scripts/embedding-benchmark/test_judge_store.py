"""Tests of what a store of grades takes: the grades of one judge, loaded one way, whoever writes; and of a run's
name. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import os
import sys
import tempfile
import unittest

import benchmark_eval
import judge
import judge_parts
import judges_student
import local_llm
import measure
import store
import student_judge
import student_regrade

PROMPT = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
ONE_AT_A_TIME = dict(local_llm.PLAIN_OPTIONS, max_concurrent_sequences=1)
EXPORTS = {"chronicle": "c", "haystack": "h"}


class Store(unittest.TestCase):
    """A directory with a store that holds one pair's grade and a run whose pool holds that pair and a new one."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.data = os.path.join(root, "store")
        self.run = os.path.join(self.data, "runs", "tuning")
        os.makedirs(os.path.join(self.run, "pool"))
        os.makedirs(os.path.join(self.data, "judge"))
        os.chmod(self.data, 0o700)
        store.write_json(os.path.join(self.run, "prepare.json"), {"exports": EXPORTS})
        store.write_json(os.path.join(self.data, "judge", "exports.json"), EXPORTS)
        self.pool = [{"query_id": "q", "query": "a query", "piece": number, "piece_id": "p%d" % number, "passage": "a passage", "summary": None} for number in range(2)]
        store.write_lines(os.path.join(self.run, "pool", "T.jsonl"), self.pool)
        store.write_lines(self.grades, [{"prompt": PROMPT, "query_id": "q", "piece_id": "p0", "grade": 2, "answer": "GRADE: 2"}])
        self.models = {}
        for name in ("first", "second"):
            directory = os.path.join(root, name)
            os.makedirs(directory)
            for file_name in ("config.json", "model.safetensors.index.json"):
                with open(os.path.join(directory, file_name), "w") as handle:
                    handle.write(name + file_name)
            self.models[name] = directory
        self.files = {}
        for name, options in (("plain", local_llm.PLAIN_OPTIONS), ("one", ONE_AT_A_TIME)):
            self.files[name] = os.path.join(root, name + ".json")
            store.write_json(self.files[name], options)

    def tearDown(self):
        self.temporary.cleanup()

    @property
    def grades(self):
        return os.path.join(self.data, "judge", "grades.jsonl")

    def as_view_of(self, model, options):
        store.write_json(os.path.join(self.data, "identity.json"), local_llm.identity(self.models[model]))
        store.write_json(os.path.join(self.data, "options.json"), options)

    def logged(self, model, options):
        record = {"run": "smoke", "model": local_llm.identity(self.models[model])}
        store.append_line(os.path.join(self.data, "judge", "runs.jsonl"), record if options is None else dict(record, options=options))

    def grading(self, model, options):
        """judge.py's own grading of the run's new pair; the refusal's words, None when it went on to load a model."""
        argv = sys.argv
        sys.argv = ["judge.py", "--data-dir", self.data, "--run", "tuning", "--slices", "T", "--model-dir", self.models[model], "--options", self.files[options]]
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                judge.main()
        except SystemExit as refused:
            return None if "CUDA_VISIBLE_DEVICES" in str(refused) else str(refused)
        finally:
            sys.argv = argv
        raise AssertionError("a model was loaded in a test")

    def assert_nothing_appended(self):
        self.assertEqual(len(store.read_lines(self.grades)), 1)
        self.assertFalse(os.path.exists(os.path.join(self.data, "judge", "parts")))


class OneJudge(Store):
    def setUp(self):
        super().setUp()
        self.visible = os.environ.pop("CUDA_VISIBLE_DEVICES", None)

    def tearDown(self):
        if self.visible is not None:
            os.environ["CUDA_VISIBLE_DEVICES"] = self.visible
        super().tearDown()

    def test_the_first_judge_s_view_takes_no_grade_of_a_second_model(self):
        self.as_view_of("first", local_llm.PLAIN_OPTIONS)
        refused = self.grading("second", "plain")
        self.assertIsNotNone(refused)
        self.assertIn("another model", refused)
        self.assertIn(self.data, refused)
        self.assert_nothing_appended()
        self.assertIsNone(self.grading("first", "plain"))

    def test_a_batched_store_takes_no_grade_of_the_same_model_asked_one_sequence_at_a_time(self):
        self.as_view_of("first", local_llm.PLAIN_OPTIONS)
        self.logged("first", local_llm.PLAIN_OPTIONS)
        refused = self.grading("first", "one")
        self.assertIsNotNone(refused)
        self.assertIn("other loading options", refused)
        self.assert_nothing_appended()

    def test_a_store_that_is_no_view_is_bound_by_the_records_of_its_own_log(self):
        self.logged("first", None)
        refused = self.grading("second", "plain")
        self.assertIsNotNone(refused)
        self.assertIn("another model", refused)
        # A record without options is of the plain loading: the harness loaded no other way before a judge had options.
        refused = self.grading("first", "one")
        self.assertIsNotNone(refused)
        self.assertIn("other loading options", refused)
        self.assert_nothing_appended()
        self.assertIsNone(self.grading("first", "plain"))

    def test_a_record_of_before_an_option_existed_holds_it_as_not_stated(self):
        earlier = {name: value for name, value in ONE_AT_A_TIME.items() if name != "moe_backend"}
        self.logged("first", earlier)
        self.assertIsNone(self.grading("first", "one"))
        self.assertIsNotNone(self.grading("first", "plain"))

    def test_an_empty_store_that_is_no_view_takes_its_first_grading(self):
        os.remove(self.grades)
        self.assertIsNone(self.grading("second", "one"))

    def test_parts_graded_by_another_judge_than_the_store_s_are_not_merged(self):
        self.as_view_of("first", local_llm.PLAIN_OPTIONS)
        _, todo = judge.lacking(self.run, ["T"], store.read_lines(self.grades))
        path = os.path.join(self.temporary.name, "tuning.1-of-1.jsonl")
        store.write_lines(path, [{"prompt": PROMPT, "query_id": pair["query_id"], "piece_id": pair["piece_id"], "grade": 0, "answer": "GRADE: 0"} for pair in todo])
        store.write_json(path + ".json", {"run": "tuning", "slices": "T", "prompt": PROMPT, "sampling": benchmark_eval.JUDGE_SAMPLING, "model": local_llm.identity(self.models["second"]),
                                          "options": local_llm.PLAIN_OPTIONS, "part": 1, "of": 1, "list": judge_parts.digest_of(judge_parts.keys_of(todo)), "pairs_sent": 1,
                                          "answers_without_grade": 0, "gpus": "1", "vllm": "0", "load_seconds": 1.0, "grade_seconds": 1.0})
        with self.assertRaises(SystemExit) as refused:
            with contextlib.redirect_stdout(io.StringIO()):
                judge_parts.merge(argparse.Namespace(data_dir=self.data, run="tuning", slices="T", parts=path))
        self.assertIn("another model", str(refused.exception))
        self.assert_nothing_appended()

    def test_a_part_is_not_graded_for_a_store_of_another_judge(self):
        self.as_view_of("first", local_llm.PLAIN_OPTIONS)
        with self.assertRaises(SystemExit) as refused:
            judge_parts.grade(argparse.Namespace(data_dir=self.data, run="tuning", slices="T", model_dir=self.models["first"], options=self.files["one"], part=1, of=1,
                                                 out=os.path.join(self.data, "judge", "parts", "tuning.1-of-1.jsonl")))
        self.assertIn("other loading options", str(refused.exception))
        self.assert_nothing_appended()

    def test_a_pair_is_not_asked_again_with_other_options_than_the_store_s_log_names(self):
        student = os.path.join(self.temporary.name, "student")
        view = os.path.join(student, "judges", student_judge.judge_key(local_llm.identity(self.models["first"])))
        os.makedirs(os.path.dirname(view))
        os.chmod(student, 0o700)
        os.rename(self.data, view)
        self.data = view
        store.write_lines(self.grades, [{"prompt": PROMPT, "query_id": "q", "piece_id": "p0", "grade": None, "answer": "no grade"}])
        self.as_view_of("first", ONE_AT_A_TIME)
        self.logged("first", local_llm.PLAIN_OPTIONS)
        with self.assertRaises(SystemExit) as refused:
            student_regrade.again(argparse.Namespace(student_dir=student, run="tuning", slices="T", model_dir=self.models["first"], attempts=2))
        self.assertIn("other loading options", str(refused.exception))
        self.assert_nothing_appended()


class RunName(Store):
    def test_a_run_s_name_is_one_path_component(self):
        self.assertEqual(store.run_name("tuning-37arms"), "tuning-37arms")
        for name in ("", ".", "..", "/abs/run", "../run", "a/b", "run/"):
            with self.assertRaises(SystemExit, msg=name):
                store.run_name(name)

    def outside(self):
        """A run directory outside the store, as an absolute path and as a path that climbs out of the store's runs."""
        other = os.path.join(self.temporary.name, "live", "tuning")
        os.makedirs(other)
        return other, [other, os.path.join("..", "..", "live", "tuning")]

    def test_measure_writes_no_run_that_is_located_instead_of_named(self):
        other, names = self.outside()
        for name in names:
            argv = sys.argv
            sys.argv = ["measure.py", "--data-dir", self.data, "--run", name, "--slices", "T"]
            try:
                with self.assertRaises(SystemExit) as refused:
                    measure.main()
            finally:
                sys.argv = argv
            self.assertIn("a run's name", str(refused.exception))
            self.assertEqual(os.listdir(other), [])

    def test_the_reading_of_a_judge_s_view_takes_no_run_that_is_located_instead_of_named(self):
        other, names = self.outside()
        for name in names:
            for run, reserved in ((name, "tuning"), ("tuning", name)):
                arguments = argparse.Namespace(data_dir=self.data, student_dir=self.data, view=self.data, run=run, reserved=reserved, scan="scan", audit="audit", models="m", recipes="r", seeds="1")
                for command in (judges_student.read, judges_student.check):
                    with self.assertRaises(SystemExit) as refused:
                        command(arguments)
                    self.assertIn("a run's name", str(refused.exception))
            self.assertEqual(os.listdir(other), [])
        with self.assertRaises(SystemExit) as refused:
            judges_student.tables(argparse.Namespace(views="J1=%s" % self.data, run=names[0], models="m", apart="m"))
        self.assertIn("a run's name", str(refused.exception))


if __name__ == "__main__":
    unittest.main()
