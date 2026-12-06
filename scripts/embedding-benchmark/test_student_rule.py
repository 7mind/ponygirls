"""Tests of the student unit's reading of a measured run. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import tempfile
import unittest

import benchmark_eval
import store
import student_rule as rule


def comparison(difference, low, high):
    return {"queries": 100, "mean": 0.5 + difference, "baseline": 0.5, "difference": difference, "low": low, "high": high}


def seed(primary=0.02, reserved=0.0, holds=(True, True, True)):
    return {"conditions": dict(zip(("primary", "confirming", "guard"), holds)), "primary": primary, "reserved_primary": reserved}


class Conditions(unittest.TestCase):
    def test_the_three_conditions_are_the_benchmark_s(self):
        good, lost, wide = comparison(0.01, -0.005, 0.03), comparison(-0.03, -0.05, -0.012), comparison(-0.005, -0.03, 0.02)
        self.assertEqual(rule.conditions(good, good, good), {"primary": True, "confirming": True, "guard": True})
        self.assertEqual(rule.conditions(wide, lost, lost), {"primary": False, "confirming": False, "guard": False})
        self.assertEqual(rule.conditions(good, good, wide), {"primary": True, "confirming": True, "guard": True})

    def test_the_outcomes_are_worded_apart(self):
        good, lost, wide = comparison(0.01, -0.005, 0.03), comparison(-0.03, -0.05, -0.012), comparison(-0.005, -0.03, 0.02)
        self.assertEqual(rule.outcome(good, good, good), {"primary": rule.HOLDS, "confirming": rule.HOLDS, "guard": rule.HOLDS})
        self.assertEqual(rule.outcome(wide, wide, wide), {"primary": rule.NOT_DECIDED, "confirming": rule.NOT_HELD, "guard": rule.HOLDS})
        self.assertEqual(rule.outcome(lost, lost, lost), {"primary": rule.LOSS_SHOWN, "confirming": rule.NOT_HELD, "guard": rule.NOT_HELD})
        # An interval that ends exactly at the bound still reaches it: not decided, no loss shown.
        self.assertEqual(rule.outcome(comparison(-0.03, -0.05, -0.01), good, good)["primary"], rule.NOT_DECIDED)


class Choice(unittest.TestCase):
    def test_a_recipe_is_eligible_when_both_seeds_hold_everything_and_the_reserved_mean_is_not_below_minus_one(self):
        verdict = rule.recipe_verdict({1: seed(0.03, -0.004), 2: seed(0.01, -0.012)})
        self.assertTrue(verdict["eligible"])
        self.assertAlmostEqual(verdict["mean_primary"], 0.02)
        self.assertAlmostEqual(verdict["mean_reserved_primary"], -0.008)
        self.assertEqual(verdict["why_not"], [])

    def test_a_missing_seed_a_failed_condition_or_a_low_reserved_mean_makes_it_ineligible(self):
        self.assertEqual(rule.recipe_verdict({1: seed(), 2: None})["why_not"], ["seed 2 is not measured in both runs"])
        self.assertFalse(rule.recipe_verdict({1: seed(), 2: None})["eligible"])
        self.assertFalse(rule.recipe_verdict({})["eligible"])
        failed = rule.recipe_verdict({1: seed(), 2: seed(holds=(True, False, True))})
        self.assertEqual((failed["eligible"], failed["why_not"]), (False, ["seed 2: the confirming condition does not hold at 256"]))
        low = rule.recipe_verdict({1: seed(reserved=-0.005), 2: seed(reserved=-0.0151)})
        self.assertEqual((low["eligible"], len(low["why_not"])), (False, 1))
        self.assertTrue(rule.recipe_verdict({1: seed(reserved=-0.005), 2: seed(reserved=-0.015)})["eligible"])

    def test_the_largest_mean_primary_among_the_eligible_is_chosen_and_none_when_none_is(self):
        verdicts = {"K": rule.recipe_verdict({1: seed(0.01), 2: seed(0.02)}), "LK": rule.recipe_verdict({1: seed(0.03), 2: seed(0.04)}),
                    "LK128": rule.recipe_verdict({1: seed(0.09), 2: seed(0.09, holds=(True, True, False))})}
        self.assertEqual(rule.chosen_recipe(verdicts, ["K", "LK", "LK128"]), "LK")
        self.assertEqual(rule.chosen_recipe({"K": verdicts["K"], "LK": verdicts["K"]}, ["LK", "K"]), "LK")
        self.assertIsNone(rule.chosen_recipe({"LK128": verdicts["LK128"]}, ["K", "LK", "LK128"]))
        self.assertEqual((rule.MIN_RESERVED_PRIMARY_POINTS, rule.CHOSEN_SEED, rule.WIDTHS_READ), (-1.0, 1, (256, 128)))


class Shares(unittest.TestCase):
    def test_the_share_is_of_the_relevant_sessions_of_one_kind_that_the_top_ten_holds(self):
        units = [(1, 3), (2, 0), (3, 2), (4, 1), (5, 2)]
        self.assertEqual(rule.share_found(units, {1, 3, 9}), 2 / 3)
        self.assertEqual(rule.share_found(units, {2, 4}), 0.0)
        self.assertIsNone(rule.share_found(units, set()))
        many = [(place, 2) for place in range(30)]
        self.assertEqual(rule.share_found(many, set(range(30))), 1.0)

    def test_both_intervals_hold_the_benchmark_s_comparison_and_the_clustered_ends(self):
        arm = [((index * 37) % 101) / 100 for index in range(40)]
        baseline = [((index * 53) % 97) / 100 for index in range(40)]
        clusters = ["c%d" % (index // 4) for index in range(40)]
        both = rule.both_intervals(arm, baseline, clusters)
        single = benchmark_eval.paired_bootstrap(arm, baseline, benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)
        clustered = benchmark_eval.clustered_bootstrap(arm, baseline, clusters, benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)
        for name, value in single.items():
            self.assertEqual(both[name], value)
        self.assertEqual((both["clusters"], both["clustered_low"], both["clustered_high"]), (10, clustered["low"], clustered["high"]))


class Subsets(unittest.TestCase):
    def test_a_subset_is_compared_over_its_queries_with_a_value(self):
        lines = [{"id": "q%d" % index, "slice": "R" if index < 3 else "T", "ndcg": {"arm": 0.5 + index / 10, "eg2-768": None if index == 5 else 0.5}} for index in range(6)]
        clusters = {"q%d" % index: "c%d" % (index // 2) for index in range(6)}
        whole = rule.subset(lines, "ndcg", "arm", "eg2-768", clusters, lambda line: True)
        self.assertEqual((whole["queries"], whole["clusters"]), (5, 3))
        self.assertAlmostEqual(whole["difference"], 0.2)
        only_t = rule.subset(lines, "ndcg", "arm", "eg2-768", clusters, lambda line: line["slice"] == "T")
        self.assertEqual((only_t["queries"], only_t["clusters"]), (2, 2))
        self.assertAlmostEqual(only_t["difference"], 0.35)
        self.assertIsNone(rule.subset(lines, "ndcg", "arm", "eg2-768", clusters, lambda line: False))


class Audit(unittest.TestCase):
    def test_a_query_s_length_class(self):
        import student_audit
        self.assertEqual([student_audit.bucket_of(words) for words in (0, 1, 2, 3, 4, 5, 6, 9, 10, 40)],
                         ["1", "1", "2", "3", "4 to 5", "4 to 5", "6 to 9", "6 to 9", "10 and more", "10 and more"])

    def test_a_passage_holds_a_query_in_the_folded_form(self):
        import student_audit
        import student_data
        forms = [student_data.folded(text) for text in ("Copper  Bridge", "lease", "not there")]
        counts, holders = student_audit.held(forms, ["the COPPER\nbridge fell", "a lease, a copper bridge", "nothing", "Lease"])
        self.assertEqual(counts, [2, 2, 0])
        self.assertEqual(holders, {0: [0], 1: [0, 1], 3: [1]})
        self.assertEqual(student_audit.held([""], ["anything"]), ([0], {}))

    def test_long_lines_are_compared_without_the_white_space_at_their_ends(self):
        import student_audit
        long_one, other = "x" * 40, "y" * 45
        self.assertEqual(len(student_audit.long_lines("short\n  %s \n%s\n%s" % (long_one, other, "z" * 39))), 2)
        self.assertEqual(student_audit.long_lines("  %s\t" % long_one), student_audit.long_lines(long_one))
        corpus = set(student_audit.long_lines(long_one))
        self.assertEqual(student_audit.shared_lines(["%s\n%s" % (long_one, other), "short", other], corpus), [(2, 1), (0, 0), (1, 0)])


class AuditOnDisk(unittest.TestCase):
    """The audit of A2 over fabricated tables: three training passages (one kept out for a held-out query, one
    left out), two queries."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.student = os.path.join(self.temporary.name, "student")
        for part in ("train/fq", "train/pool", "runs/final/queries"):
            os.makedirs(os.path.join(self.student, part))
        os.chmod(self.student, 0o700)
        store.write_lines(os.path.join(self.student, "train", "pool", "passages.jsonl"), [{"t": "the made up lease note"}, {"t": "kept out"}, {"t": "left out"}, {"t": "another Made  Up text"}])
        store.write_lines(os.path.join(self.student, "train", "fq", "queries.jsonl"), [{"row": 1, "held_out": True}, {"row": 0, "held_out": False}])
        store.write_lines(os.path.join(self.student, "train", "fq", "left_out.jsonl"), [{"row": 2}])
        store.write_json(os.path.join(self.student, "train", "fq", "record.json"), {"passages_in_the_table": 3, "queries_held_out_by_the_builder": 1})
        store.write_lines(os.path.join(self.student, "runs", "final", "queries", "R.jsonl"), [{"id": "a", "text": "made up", "scored": True}])
        store.write_lines(os.path.join(self.student, "runs", "final", "queries", "T.jsonl"), [{"id": "b", "text": "nowhere to be found", "scored": True}])

    def tearDown(self):
        self.temporary.cleanup()

    def audit(self):
        import student_audit
        with contextlib.redirect_stdout(io.StringIO()) as out:
            student_audit.queries(argparse.Namespace(student_dir=self.student, name="train", run="final", slices="R,T", workers=1))
        return json.loads(out.getvalue())

    def test_the_audit_reads_every_passage_the_trainer_draws_from_and_every_table_it_is_asked_for(self):
        out = self.audit()
        self.assertEqual((out["passages_read"], out["query_texts"], out["query_texts_a_passage_holds"], out["passages_that_hold_one_or_more"]), (2, 2, 1, 2))
        self.assertEqual(out["scored_queries_a_passage_holds"], {"R": 1, "T": 0})

    def test_a_table_that_is_not_there_or_passages_that_are_not_the_record_s_are_a_refusal(self):
        # C3: an audit of nothing would say that no query's text is held.
        table = os.path.join(self.student, "runs", "final", "queries", "T.jsonl")
        os.rename(table, table + ".kept")
        with self.assertRaises(SystemExit) as refusal:
            self.audit()
        self.assertIn(table, str(refusal.exception))
        os.rename(table + ".kept", table)
        store.write_json(os.path.join(self.student, "train", "fq", "record.json"), {"passages_in_the_table": 4, "queries_held_out_by_the_builder": 1})
        with self.assertRaises(SystemExit) as refusal:
            self.audit()
        self.assertIn("passages", str(refusal.exception))
        for name in ("left_out.jsonl", "queries.jsonl"):
            path = os.path.join(self.student, "train", "fq", name)
            os.rename(path, path + ".kept")
            with self.assertRaises(SystemExit) as refusal:
                self.audit()
            self.assertIn(path, str(refusal.exception))
            os.rename(path + ".kept", path)


if __name__ == "__main__":
    unittest.main()
