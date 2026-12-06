"""Tests of the grading of a judge's lacking pairs in parts. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import tempfile
import unittest

import benchmark_eval
import judge
import judge_parts
import local_llm
import store

PROMPT = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)


class Parts(unittest.TestCase):
    def test_the_parts_of_a_list_are_disjoint_and_together_the_list_in_its_order(self):
        todo = list(range(11))
        parts = [judge_parts.part_of(todo, part, 3) for part in (1, 2, 3)]
        self.assertEqual(parts, [[0, 3, 6, 9], [1, 4, 7, 10], [2, 5, 8]])
        self.assertEqual(judge_parts.interleaved(parts), todo)
        self.assertEqual(judge_parts.part_of(todo, 1, 1), todo)
        for part in (0, 4):
            with self.assertRaises(SystemExit):
                judge_parts.part_of(todo, part, 3)

    def test_two_files_of_answers_are_compared_pair_by_pair(self):
        def line(piece, grade, answer):
            return {"query_id": "q", "piece_id": piece, "grade": grade, "answer": answer}
        one = [line("a", 2, "x GRADE: 2"), line("b", 0, "y GRADE: 0"), line("c", None, "z")]
        other = [line("a", 2, "x GRADE: 2"), line("b", 0, "other words GRADE: 0"), line("c", 1, "GRADE: 1")]
        self.assertEqual(judge_parts.same_counts(one, other), {"pairs": 3, "same_grade": 2, "same_answer": 1, "answers_without_grade": [1, 0]})
        with self.assertRaises(SystemExit):
            judge_parts.same_counts(one, other[:2])


class Merge(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.data = os.path.join(self.temporary.name, "view")
        run = os.path.join(self.data, "runs", "tuning")
        os.makedirs(os.path.join(run, "pool"))
        os.makedirs(os.path.join(self.data, "judge"))
        os.chmod(self.data, 0o700)
        store.write_json(os.path.join(run, "prepare.json"), {"exports": {"chronicle": "c", "haystack": "h"}})
        store.write_json(os.path.join(self.data, "judge", "exports.json"), {"chronicle": "c", "haystack": "h"})
        self.pool = [{"query_id": "q%d" % (number % 3), "query": "a query", "piece": number, "piece_id": "p%d" % number, "passage": "a passage", "summary": None} for number in range(8)]
        store.write_lines(os.path.join(run, "pool", "T.jsonl"), self.pool)
        # The store holds the first pair already: seven are lacking.
        store.write_lines(os.path.join(self.data, "judge", "grades.jsonl"), [self.answer(self.pool[0])])
        self.arguments = argparse.Namespace(data_dir=self.data, run="tuning", slices="T")
        _, self.todo = judge.lacking(run, ["T"], store.read_lines(os.path.join(self.data, "judge", "grades.jsonl")))

    def tearDown(self):
        self.temporary.cleanup()

    def answer(self, pair):
        grade = pair["piece"] % 4
        return {"prompt": PROMPT, "query_id": pair["query_id"], "piece_id": pair["piece_id"], "grade": grade, "answer": "GRADE: %d" % grade}

    def write_parts(self, of, change=None):
        files = []
        for part in range(1, of + 1):
            path = os.path.join(self.data, "judge", "parts", "tuning.%d-of-%d.jsonl" % (part, of))
            os.makedirs(os.path.dirname(path), exist_ok=True)
            pairs = judge_parts.part_of(self.todo, part, of)
            lines = [self.answer(pair) for pair in pairs]
            record = {"run": "tuning", "slices": "T", "prompt": PROMPT, "sampling": benchmark_eval.JUDGE_SAMPLING, "model": {"directory_name": "judge"}, "options": local_llm.PLAIN_OPTIONS,
                      "part": part, "of": of, "list": judge_parts.digest_of(judge_parts.keys_of(self.todo)), "pairs_sent": len(pairs), "answers_without_grade": 0, "gpus": str(part),
                      "vllm": "0", "load_seconds": 1.0 * part, "grade_seconds": 2.0 * part}
            if change is not None:
                lines, record = change(part, lines, record)
            store.write_lines(path, lines)
            store.write_json(path + ".json", record)
            files.append(path)
        return files

    def merge(self, files):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            judge_parts.merge(argparse.Namespace(parts=",".join(files), **vars(self.arguments)))
        return json.loads(out.getvalue())

    def stored(self):
        return store.read_lines(os.path.join(self.data, "judge", "grades.jsonl"))

    def test_the_merged_store_holds_what_one_grading_would_have_written_in_the_pool_s_order(self):
        record = self.merge(self.write_parts(3))
        self.assertEqual(self.stored(), [self.answer(pair) for pair in self.pool])
        self.assertEqual((record["pairs_already_graded"], record["pairs_sent"], record["answers_without_grade"], len(record["graded_in_parts"])), (1, 7, 0, 3))
        self.assertEqual(store.read_lines(os.path.join(self.data, "judge", "runs.jsonl")), [record])
        self.assertEqual(record["options"], local_llm.PLAIN_OPTIONS)

    def test_parts_are_merged_once(self):
        files = self.write_parts(2)
        self.merge(files)
        with self.assertRaises(SystemExit):
            self.merge(files)
        self.assertEqual(len(self.stored()), 8)

    def test_parts_that_are_not_every_part_of_the_list_in_order_are_refused(self):
        files = self.write_parts(3)
        for wrong in (files[:2], [files[1], files[0], files[2]]):
            with self.assertRaises(SystemExit):
                self.merge(wrong)
        self.assertEqual(len(self.stored()), 1)

    def test_a_part_that_is_not_whole_or_of_other_options_is_refused(self):
        def short(part, lines, record):
            return (lines[:-1], record) if part == 2 else (lines, record)

        def other_options(part, lines, record):
            return (lines, dict(record, options=dict(local_llm.PLAIN_OPTIONS, max_concurrent_sequences=1))) if part == 2 else (lines, record)
        for change in (short, other_options):
            with self.assertRaises(SystemExit):
                self.merge(self.write_parts(3, change))
            self.assertEqual(len(self.stored()), 1)

    def test_parts_of_a_list_that_the_store_has_moved_on_from_are_refused(self):
        files = self.write_parts(3)
        store.append_line(os.path.join(self.data, "judge", "grades.jsonl"), self.answer(self.pool[1]))
        with self.assertRaises(SystemExit):
            self.merge(files)
        self.assertEqual(len(self.stored()), 2)


if __name__ == "__main__":
    unittest.main()
