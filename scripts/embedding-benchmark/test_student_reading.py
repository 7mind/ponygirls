"""Tests of the student unit's reading of a judged run when a pair has no grade (A7 as amended, the plan's 12.7), over
two fabricated runs with their rankings, pools and a judge's store. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import benchmark_eval
import local_llm
import store
import student_judge
import student_regrade
import student_rule

PROMPT = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
ARMS = {"eg2-768": 0, "eg2-256": 5, "m-256": 1, "m-128": 2, "random": 7}
SLICES = {"R": ["r1", "r2", "r3"], "T": ["t1", "t2", "t3"], "H": ["h1", "h2"], "S": ["s1", "s2", "s3", "s4"]}
HERE = os.path.dirname(os.path.abspath(__file__))


def grade_of(query, place, shift):
    return (place * 7 + int(query[1:]) * 3 + shift) % 4


def fabricate_run(directory, shift):
    """A run of five arms over twelve sessions and six records. An arm's top list of a query is three units, each
    with its piece; `shift` moves the lists, so that two runs differ. Returns the pooled pairs of the graded
    slices: [(query id, piece id, place)]."""
    for part in ("chronicle", "queries", "pool"):
        os.makedirs(os.path.join(directory, part))
    store.write_json(os.path.join(directory, "prepare.json"), {"exports": {"chronicle": "x", "haystack": "y"}})
    store.write_lines(os.path.join(directory, "chronicle", "sessions.jsonl"), [{"place": place, "group": "g%d" % place} for place in range(12)])
    pairs = []
    for name, queries in SLICES.items():
        units = 6 if name == "H" else 12
        os.makedirs(os.path.join(directory, "rankings", name))
        table, tops = [], {arm: [] for arm in ARMS}
        for index, query in enumerate(queries):
            line = {"id": query, "text": "made up %s" % query, "mode": "hybrid", "mode_named": True, "scored": True, "candidates": list(range(units))}
            if name == "S":
                line.update(target_place=(1 + index + shift) % units, target_group="g%d" % ((1 + index + shift) % units))
            table.append(line)
            for arm, offset in ARMS.items():
                places = [(offset + index + step + shift) % units for step in range(3)]
                tops[arm].append({"id": query, "top": [[place, place, 1.0 - 0.1 * rank] for rank, place in enumerate(places)]})
        store.write_lines(os.path.join(directory, "queries", name + ".jsonl"), table)
        for arm, lines in tops.items():
            store.write_lines(os.path.join(directory, "rankings", name, arm + ".jsonl"), lines)
        if name != "S":
            pooled = sorted({(line["id"], entry[1]) for lines in tops.values() for line in lines for entry in line["top"]})
            prefix = "k" if name == "H" else "c"
            store.write_lines(os.path.join(directory, "pool", name + ".jsonl"), [{"query_id": query, "piece": piece, "piece_id": "%s%d" % (prefix, piece), "query": "made up %s" % query,
                                                                                 "passage": "a made up passage %d" % piece, "summary": ""} for query, piece in pooled])
            pairs.extend((query, "%s%d" % (prefix, piece), piece) for query, piece in pooled)
    return pairs


def stored(query, piece_id, grade, attempt=None):
    line = {"prompt": PROMPT, "query_id": query, "piece_id": piece_id, "grade": grade, "answer": "made up"}
    if attempt is not None:
        line["attempt"] = attempt
    return line


class Judged(unittest.TestCase):
    """A judge's view of two runs, every pooled pair with a grade."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = self.temporary.name
        self.student, self.model = os.path.join(root, "student"), os.path.join(root, "judge")
        os.makedirs(self.model)
        for name in ("config.json", "model.safetensors.index.json"):
            with open(os.path.join(self.model, name), "w") as handle:
                handle.write("{}")
        identity = local_llm.identity(self.model)
        self.key = student_judge.judge_key(identity)
        self.view = os.path.join(self.student, "judges", self.key)
        os.makedirs(os.path.join(self.view, "judge"), mode=0o700)
        os.makedirs(os.path.join(self.student, "chronicle"))
        os.makedirs(os.path.join(self.student, "tmp"))
        for directory in (self.student, self.view):
            os.chmod(directory, 0o700)
        store.write_json(os.path.join(self.view, "identity.json"), identity)
        store.write_json(os.path.join(self.view, "judge", "exports.json"), {"chronicle": "x", "haystack": "y"})
        self.grades = {}
        for run, shift in (("whole", 0), ("reserved", 1)):
            for query, piece_id, place in fabricate_run(os.path.join(self.view, "runs", run), shift):
                self.grades[(query, piece_id)] = grade_of(query, place, 0)
        self.write_store([stored(query, piece_id, grade) for (query, piece_id), grade in sorted(self.grades.items())])
        store.write_json(os.path.join(self.student, "chronicle", "list.json"), {"reserved_families": ["fam-r"], "family_of_corpus_producer": {
            "g%d" % place: ("fam-r" if place < 6 else "fam-t") for place in range(12)}})
        store.write_json(os.path.join(self.student, "chronicle", "kept.json"), {"sessions": {"t": {"family": "fam-t"}}})
        self.clusters = {query: "family-%d" % (index % 2) for queries in SLICES.values() for index, query in enumerate(queries)}
        # A pair of T that stands in the top list of m-256 in both runs.
        self.pair = ("t1", "c2")

    def tearDown(self):
        self.temporary.cleanup()

    def write_store(self, lines):
        store.write_lines(os.path.join(self.view, "judge", "grades.jsonl"), lines)

    def without_a_grade(self, pair, answers):
        """The store with `answers` answers of `pair`, none of them with a grade."""
        lines = [line for line in store.read_lines(os.path.join(self.view, "judge", "grades.jsonl")) if (line["query_id"], line["piece_id"]) != pair]
        self.write_store(lines + [stored(pair[0], pair[1], None, attempt=None if number == 1 else number) for number in range(1, answers + 1)])

    def measure(self):
        for run in ("whole", "reserved"):
            subprocess.run([sys.executable, os.path.join(HERE, "measure.py"), "--data-dir", self.view, "--run", run, "--slices", "R,T,H,S"], stdout=subprocess.DEVNULL, check=True,
                           env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))

    def graded(self, run):
        with contextlib.redirect_stdout(io.StringIO()) as out, self.assertRaises(SystemExit) as ended:
            student_rule.graded(argparse.Namespace(student_dir=self.student, judge=self.key, run=run, slices="R,T,H"))
        return ended.exception.code, json.loads(out.getvalue())

    def read(self):
        with mock.patch.object(student_rule, "clusters_of", lambda data, student, scan: self.clusters), contextlib.redirect_stdout(io.StringIO()):
            student_rule.read(argparse.Namespace(data_dir=self.student, student_dir=self.student, judge=self.key, run="whole", reserved="reserved", scan="scan", models="m"))
        return store.read_json(os.path.join(self.view, "runs", "whole", "results", "student.json"))


class Again(Judged):
    """C4, the first half: a pair without a grade has two further requests, ever."""

    # The loading options of the judge's view (unit J2's): the model is loaded by them, as for its grading.
    OPTIONS = dict(local_llm.PLAIN_OPTIONS, max_concurrent_sequences=1)

    class NoGrade:
        version = "stub"
        loaded, asked, options = 0, [], []

        def __init__(self, model_dir, options):
            Again.NoGrade.loaded += 1
            Again.NoGrade.options.append(options)

        def answers(self, prompts, sampling):
            Again.NoGrade.asked.append(len(prompts))
            return ["no grade is given here"] * len(prompts)

    def setUp(self):
        super().setUp()
        Again.NoGrade.loaded, Again.NoGrade.asked, Again.NoGrade.options = 0, [], []
        store.write_json(student_judge.options_path(self.view), Again.OPTIONS)

    def again(self, run):
        with mock.patch.object(local_llm, "LocalModel", Again.NoGrade), contextlib.redirect_stdout(io.StringIO()) as out:
            student_regrade.again(argparse.Namespace(student_dir=self.student, run=run, slices="R,T,H", model_dir=self.model, attempts=2))
        return json.loads(out.getvalue())

    def test_the_model_is_loaded_by_the_view_s_options_and_refused_without_them(self):
        self.without_a_grade(self.pair, 1)
        self.assertEqual(self.again("whole")["requests"], 2)
        self.assertEqual(Again.NoGrade.options, [Again.OPTIONS])
        os.remove(student_judge.options_path(self.view))
        with self.assertRaises(SystemExit) as refusal:
            self.again("whole")
        self.assertIn("no loading options", str(refusal.exception))

    def answers_of_the_pair(self):
        return [line for line in store.read_lines(os.path.join(self.view, "judge", "grades.jsonl")) if (line["query_id"], line["piece_id"]) == self.pair]

    def test_two_invocations_and_the_other_run_ask_a_pair_twice_in_all(self):
        # The reviewer's case: two invocations made four further requests.
        self.without_a_grade(self.pair, 1)
        first = self.again("whole")
        self.assertEqual((first["requests"], first["pairs_still_without_grade"]), (2, 1))
        self.assertEqual([line.get("attempt") for line in self.answers_of_the_pair()], [None, 2, 3])
        second, other = self.again("whole"), self.again("reserved")
        self.assertEqual((second["requests"], other["requests"]), (0, 0))
        self.assertEqual((len(self.answers_of_the_pair()), sum(Again.NoGrade.asked), Again.NoGrade.loaded), (3, 2, 1))

    def test_a_pair_that_was_asked_once_more_before_has_one_request_left_and_a_pair_with_a_grade_none(self):
        self.without_a_grade(self.pair, 2)
        out = self.again("reserved")
        self.assertEqual((out["requests"], len(self.answers_of_the_pair())), (1, 3))
        self.write_store([stored(query, piece_id, grade) for (query, piece_id), grade in sorted(self.grades.items())])
        self.assertEqual(self.again("whole")["requests"], 0)


class UnderEachGrade(Judged):
    """C4, the second half: a pair that stays without a grade gives the reading under each grade it could have."""

    def test_the_reading_of_a_run_with_an_exhausted_pair_is_made_under_each_grade(self):
        self.measure()
        self.assertEqual([self.graded(run)[0] for run in ("whole", "reserved")], [0, 0])
        complete = self.read()
        real = self.grades[self.pair]
        self.without_a_grade(self.pair, 3)
        states = [self.graded(run) for run in ("whole", "reserved")]
        # Finding 6: the reading of such a run was refused on the grading record.
        out = self.read()
        self.assertEqual(complete["pairs_without_a_grade"], 0)
        code, state = states[0]
        self.assertEqual((code, state["holds"], state["pairs_without_a_grade"]), (0, False, 1))
        self.assertIn("m-256", state["arms_they_touch"])
        self.assertEqual((out["pairs_without_a_grade"], out["assignments_measured"], sorted(out["under"])), (1, 4, ["0", "1", "2", "3"]))
        self.assertIn("m-256", out["arms_the_pairs_touch"]["whole"])
        # Under the grade the pair really has, the figures are those of the complete store, to the last digit.
        self.assertEqual(out["under"][str(real)]["models"], complete["models"])
        self.assertEqual(out["under"][str(real)]["share_of_relevant_sessions_found"], complete["share_of_relevant_sessions_found"])
        # A figure that differs is given with its least and most value, and those hold the complete store's.
        moved = out["models"]["m"]["256"]["whole_corpus"]["primary"]["difference"]
        self.assertEqual(sorted(moved), ["least", "most"])
        self.assertLess(moved["least"], moved["most"])
        self.assertLessEqual(moved["least"], complete["models"]["m"]["256"]["whole_corpus"]["primary"]["difference"])
        self.assertGreaterEqual(moved["most"], complete["models"]["m"]["256"]["whole_corpus"]["primary"]["difference"])
        # The written slice uses no grade: the same under every grade, and given as it is.
        self.assertEqual(out["models"]["m"]["256"]["whole_corpus"]["confirming"], complete["models"]["m"]["256"]["whole_corpus"]["confirming"])

    def test_a_pair_that_can_still_be_asked_stops_the_reading_and_more_pairs_than_the_bound_withhold_it(self):
        self.measure()
        self.without_a_grade(self.pair, 2)
        code, state = self.graded("whole")
        self.assertEqual((code, state["holds"]), (1, False))
        with self.assertRaises(SystemExit) as refusal:
            self.read()
        self.assertIn("student_regrade.py again", str(refusal.exception))
        # One pair more than the reading under each grade is made for, each in a top list of the whole run.
        pooled = store.read_lines(os.path.join(self.view, "runs", "whole", "pool", "T.jsonl"))
        for pair in sorted({(pair["query_id"], pair["piece_id"]) for pair in pooled})[:student_rule.MOST_PAIRS_WITHOUT_GRADE + 1]:
            self.without_a_grade(pair, 3)
        self.assertEqual(self.graded("whole")[0], 1)
        with self.assertRaises(SystemExit) as refusal:
            self.read()
        self.assertIn("withheld", str(refusal.exception))


class NoValue(Judged):
    """A slice in which no query has a value: nothing relevant in any pool of H."""

    def test_a_measure_of_which_no_query_has_a_value_has_no_comparison_and_its_condition_does_not_hold(self):
        self.write_store([stored(query, piece_id, 0 if query.startswith("h") else grade) for (query, piece_id), grade in sorted(self.grades.items())])
        out = self.read()
        figures = out["models"]["m"]["256"]["whole_corpus"]
        self.assertEqual(figures["guard"], {"queries": 0, "no_query_has_a_value": True, "scored_queries": 2, "scored_queries_without_a_value": 2})
        self.assertEqual((figures["conditions"]["guard"], figures["outcome"]["guard"], figures["conditions_on_the_clustered_interval"]["guard"]), (False, student_rule.NO_VALUE, False))
        self.assertGreater(figures["primary"]["queries"], 0)
        self.assertIsInstance(figures["conditions"]["primary"], bool)

    def test_a_written_slice_without_a_query_has_no_comparison_either(self):
        store.write_lines(os.path.join(self.view, "runs", "reserved", "queries", "S.jsonl"), [])
        for arm in ARMS:
            store.write_lines(os.path.join(self.view, "runs", "reserved", "rankings", "S", arm + ".jsonl"), [])
        figures = self.read()["models"]["m"]["256"]
        self.assertEqual(figures["reserved"]["confirming"], {"queries": 0, "no_query_has_a_value": True, "scored_queries": 0, "scored_queries_without_a_value": 0})
        self.assertEqual((figures["reserved"]["conditions"]["confirming"], figures["reserved"]["outcome"]["confirming"]), (False, student_rule.NO_VALUE))
        self.assertGreater(figures["whole_corpus"]["confirming"]["queries"], 0)


class Recipes(unittest.TestCase):
    """Eligibility and the choice where a pair stays without a grade: under every assignment of its grade."""

    @staticmethod
    def models(primary, reserved=0.0, holds=True):
        out = {}
        for recipe, value in primary.items():
            for seed in (1, 2):
                out["%s-s%d" % (recipe, seed)] = {"256": {"whole_corpus": {"conditions": {"primary": holds, "confirming": True, "guard": True}, "primary": {"difference": value}},
                                                         "reserved": {"primary": {"difference": reserved}}}}
        return out

    def test_without_a_missing_grade_the_choice_is_the_rule_s(self):
        verdicts, seeds, chosen = student_rule.recipes_under({"": self.models({"K": 0.02, "LK": 0.05})}, ["K", "LK"], [1, 2])
        self.assertEqual((chosen, verdicts["LK"]["eligible"], verdicts["LK"]["mean_primary"], seeds["K"]["1"]["primary"]), ("LK", True, 0.05, 0.02))

    def test_a_recipe_is_eligible_only_if_it_is_under_every_assignment(self):
        verdicts, _, chosen = student_rule.recipes_under({"0": self.models({"K": 0.02, "LK": 0.05}), "3": dict(self.models({"K": 0.02}), **self.models({"LK": 0.05}, holds=False))}, ["K", "LK"], [1, 2])
        self.assertEqual((verdicts["K"]["eligible"], verdicts["LK"]["eligible"], chosen), (True, False, "K"))
        self.assertIn("seed 1: the primary condition does not hold at 256", verdicts["LK"]["why_not"])

    def test_a_recipe_is_chosen_only_if_it_is_the_same_under_every_assignment(self):
        verdicts, _, chosen = student_rule.recipes_under({"0": self.models({"K": 0.06, "LK": 0.05}), "3": self.models({"K": 0.04, "LK": 0.05})}, ["K", "LK"], [1, 2])
        self.assertEqual((verdicts["K"]["eligible"], verdicts["LK"]["eligible"], chosen), (True, True, None))
        self.assertEqual(verdicts["K"]["mean_primary"], {"least": 0.04, "most": 0.06})
        _, _, same = student_rule.recipes_under({"0": self.models({"K": 0.06, "LK": 0.07}), "3": self.models({"K": 0.04, "LK": 0.07})}, ["K", "LK"], [1, 2])
        self.assertEqual(same, "LK")


class Fold(unittest.TestCase):
    def test_a_figure_that_is_the_same_under_every_grade_is_given_as_it_is_and_one_that_differs_with_its_range(self):
        folded = student_rule.fold([{"difference": 0.5, "queries": 3, "holds": True, "word": "holds", "none": None},
                                    {"difference": 0.25, "queries": 3, "holds": False, "word": "not held", "none": None}])
        self.assertEqual(folded, {"difference": {"least": 0.25, "most": 0.5}, "queries": 3, "holds": {"under_every_grade": False}, "word": {"differs": ['"holds"', '"not held"']}, "none": None})
        self.assertEqual(student_rule.fold([{"holds": True}, {"holds": True}]), {"holds": True})

    def test_a_condition_counts_as_held_only_if_it_holds_under_every_grade(self):
        self.assertTrue(student_rule.held(True))
        self.assertFalse(student_rule.held(False))
        self.assertFalse(student_rule.held({"under_every_grade": False}))


if __name__ == "__main__":
    unittest.main()
