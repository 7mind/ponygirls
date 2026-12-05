"""Tests of the evaluation's pure rules. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import math
import unittest

import benchmark_data
import benchmark_eval as rules


def query(asked_at_ms=1000, family="root-a", **arguments):
    return {"asked_at_ms": asked_at_ms, "asked_in_family": family, "other_arguments": arguments}


def session(last_ms=500, families=("root-b",), project="p", started_ms=100):
    return {"last_ms": last_ms, "families": list(families), "project": project, "started_ms": started_ms}


def record(created_ms=500, project="p", status="actual"):
    return {"created_ms": created_ms, "project": project, "status": status}


def comparison(difference, low, high):
    return {"difference": difference, "low": low, "high": high}


class ChronicleCandidates(unittest.TestCase):
    def test_without_filters_the_time_and_family_rule_alone_decides(self):
        asked = query(project="other", after="2030-01-01T00:00:00Z")
        self.assertTrue(rules.chronicle_candidate(asked, session(), False))
        self.assertFalse(rules.chronicle_candidate(asked, session(last_ms=1000), False))
        self.assertFalse(rules.chronicle_candidate(asked, session(families=("root-a",)), False))
        self.assertFalse(rules.chronicle_candidate(asked, session(last_ms=None), False))

    def test_the_project_filter_is_exact(self):
        self.assertTrue(rules.chronicle_candidate(query(project="p"), session(), True))
        for other in ("P", "p ", "p/q", None):
            self.assertFalse(rules.chronicle_candidate(query(project="p"), session(project=other), True))

    def test_after_and_before_bound_the_start_and_include_the_bound(self):
        start = benchmark_data.instant_ms("2026-11-10T00:00:00Z")
        late = query(asked_at_ms=start + 10 ** 9, after="2026-11-10T00:00:00Z")
        self.assertTrue(rules.chronicle_candidate(late, session(started_ms=start, last_ms=start + 5), True))
        self.assertFalse(rules.chronicle_candidate(late, session(started_ms=start - 1, last_ms=start + 5), True))
        early = query(asked_at_ms=start + 10 ** 9, before="2026-11-10T00:00:00Z")
        self.assertTrue(rules.chronicle_candidate(early, session(started_ms=start, last_ms=start + 5), True))
        self.assertFalse(rules.chronicle_candidate(early, session(started_ms=start + 1, last_ms=start + 5), True))

    def test_a_session_without_a_start_fails_a_time_filter_and_no_other(self):
        self.assertFalse(rules.chronicle_candidate(query(after="2026-11-10T00:00:00Z"), session(started_ms=None), True))
        self.assertFalse(rules.chronicle_candidate(query(before="2026-11-10T00:00:00Z"), session(started_ms=None), True))
        self.assertTrue(rules.chronicle_candidate(query(project="p"), session(started_ms=None), True))

    def test_a_filter_never_admits_what_the_time_rule_refuses(self):
        self.assertFalse(rules.chronicle_candidate(query(project="p"), session(last_ms=2000), True))


class HaystackCandidates(unittest.TestCase):
    def test_a_record_is_a_candidate_only_if_created_before_the_call(self):
        self.assertTrue(rules.haystack_candidate(query(), record(created_ms=999)))
        self.assertFalse(rules.haystack_candidate(query(), record(created_ms=1000)))
        self.assertFalse(rules.haystack_candidate(query(), record(created_ms=1001)))

    def test_the_project_filter_is_exact_and_absent_means_every_project(self):
        self.assertTrue(rules.haystack_candidate(query(), record(project="q")))
        self.assertTrue(rules.haystack_candidate(query(project="p"), record()))
        self.assertFalse(rules.haystack_candidate(query(project="p"), record(project="q")))

    def test_an_archived_record_only_when_the_call_asked(self):
        self.assertFalse(rules.haystack_candidate(query(), record(status="archived")))
        self.assertFalse(rules.haystack_candidate(query(include_archived=False), record(status="archived")))
        self.assertTrue(rules.haystack_candidate(query(include_archived=True), record(status="archived")))
        self.assertTrue(rules.haystack_candidate(query(include_archived=True), record(status="open")))


class Writer(unittest.TestCase):
    def test_four_consecutive_words_of_the_passage_are_too_many_and_three_are_not(self):
        passage = "The indexing worker renews its lease every thirty seconds, unless the job is done."
        self.assertFalse(rules.copies_too_much("how often the worker renews its token", passage))
        self.assertTrue(rules.copies_too_much("when the indexing worker renews its lease", passage))
        self.assertTrue(rules.copies_too_much("WORKER RENEWS ITS LEASE interval", passage))
        self.assertTrue(rules.copies_too_much("lease every thirty seconds unless", passage))
        self.assertFalse(rules.copies_too_much("", passage))
        self.assertFalse(rules.copies_too_much("lease renewal", ""))

    def test_the_query_is_the_first_line_that_holds_something(self):
        self.assertEqual(rules.written_query("\n  \"how does the lease renew\"  \nBecause the passage says so."), "how does the lease renew")
        self.assertEqual(rules.written_query("   \n\n"), "")
        self.assertEqual(rules.written_query("''"), "")

    def test_the_prompts_take_their_texts(self):
        self.assertIn("<passage>\nPASSAGE\n</passage>", rules.WRITER_PROMPT.format(passage="PASSAGE"))
        message = rules.judge_message("QUERY", "PASSAGE {with} braces", "")
        self.assertIn("<query>\nQUERY\n</query>", message)
        self.assertIn("<passage>\nPASSAGE {with} braces\n</passage>", message)
        self.assertIn("<summary>\n(none)\n</summary>", message)
        self.assertIn("<summary>\nSUMMARY\n</summary>", rules.judge_message("q", "p", "SUMMARY"))


class Judge(unittest.TestCase):
    def test_the_grade_is_the_digit_of_the_last_grade_line(self):
        self.assertEqual(rules.parse_grade("The passage answers it.\nGRADE: 3"), 3)
        self.assertEqual(rules.parse_grade("GRADE: 1 would be too low.\nGRADE:2"), 2)
        self.assertEqual(rules.parse_grade("GRADE: 0"), 0)

    def test_an_answer_without_a_grade_of_the_scale_has_none(self):
        for answer in ("", "relevant", "GRADE: 4", "GRADE: 12", "grade: 2", "Grade 3", "GRADE: three"):
            self.assertIsNone(rules.parse_grade(answer), answer)

    def test_a_prompt_has_one_id(self):
        self.assertEqual(rules.prompt_id("a"), rules.prompt_id("a"))
        self.assertNotEqual(rules.prompt_id(rules.JUDGE_PROMPT), rules.prompt_id(rules.JUDGE_PROMPT + " "))


class Measures(unittest.TestCase):
    def test_ndcg_is_one_for_the_ideal_order_and_falls_with_a_worse_one(self):
        pool = [3, 2, 0, 1, 0]
        self.assertAlmostEqual(rules.ndcg([3, 2, 1, 0, 0], pool), 1.0)
        expected = (7 / math.log2(3) + 3 / math.log2(2)) / (7 / math.log2(2) + 3 / math.log2(3) + 1 / math.log2(4))
        self.assertAlmostEqual(rules.ndcg([2, 3], pool), expected)
        self.assertLess(rules.ndcg([0, 0, 3], pool), rules.ndcg([3, 0, 0], pool))
        self.assertEqual(rules.ndcg([0, 0], pool), 0.0)
        self.assertEqual(rules.ndcg([], pool), 0.0)

    def test_ndcg_counts_ten_ranks_and_the_ten_best_of_the_pool(self):
        self.assertAlmostEqual(rules.ndcg([0] * 10 + [3], [3] + [0] * 20), 0.0)
        self.assertAlmostEqual(rules.ndcg([3] * 10, [3] * 15), 1.0)

    def test_an_arm_s_own_piece_can_grade_lower_than_the_pool_s_best_for_the_session(self):
        self.assertLess(rules.ndcg([1], [3]), 1.0)

    def test_ndcg_is_undefined_when_the_pool_has_nothing_above_zero(self):
        self.assertIsNone(rules.ndcg([0, 0], [0, 0, 0]))
        self.assertIsNone(rules.ndcg([], []))

    def test_recall_counts_grades_two_and_three_and_at_most_ten_can_be_found(self):
        self.assertEqual(rules.recall([3, 1, 2, 0], [3, 2, 2, 1, 0]), 2 / 3)
        self.assertEqual(rules.recall([1, 0], [2]), 0.0)
        self.assertEqual(rules.recall([2] * 10, [2] * 14), 1.0)
        self.assertEqual(rules.recall([0] * 10 + [3], [3]), 0.0)
        self.assertIsNone(rules.recall([1, 1], [1, 0]))

    def test_the_target_s_rank_is_of_its_first_session_within_ten(self):
        self.assertEqual(rules.target_rank(["a", "t", "t"], "t"), 2)
        self.assertEqual(rules.target_rank(["t"], "t"), 1)
        self.assertIsNone(rules.target_rank(["a"] * 10 + ["t"], "t"))
        self.assertIsNone(rules.target_rank([], "t"))

    def test_the_kept_share_is_of_the_reference_s_top(self):
        self.assertEqual(rules.kept_share([1, 2, 3, 4], [4, 3, 9, 8]), 0.5)
        self.assertEqual(rules.kept_share([1, 2], [1, 2]), 1.0)
        self.assertEqual(rules.kept_share(list(range(10)) + [99], [99]), 0.0)
        self.assertIsNone(rules.kept_share([], [1]))

    def test_literal_holding_ignores_case_and_the_amount_of_white_space(self):
        self.assertTrue(rules.holds_literally("the Copper\n   Bridge fell", "copper bridge"))
        self.assertFalse(rules.holds_literally("copper and bridge", "copper bridge"))


class Bootstrap(unittest.TestCase):
    def test_an_arm_against_itself_differs_by_exactly_zero(self):
        values = [0.1, 0.9, 0.4, 0.0, 1.0]
        out = rules.paired_bootstrap(values, values, 200, 7)
        self.assertEqual((out["difference"], out["low"], out["high"]), (0.0, 0.0, 0.0))

    def test_a_constant_difference_has_an_interval_of_that_one_value(self):
        baseline = [0.5, 0.25, 0.75, 0.0]
        out = rules.paired_bootstrap([value + 0.125 for value in baseline], baseline, 200, 7)
        self.assertEqual((out["difference"], out["low"], out["high"], out["queries"]), (0.125, 0.125, 0.125, 4))
        self.assertEqual((out["mean"], out["baseline"]), (0.5, 0.375))

    def test_the_interval_holds_the_mean_difference_and_is_the_same_on_every_run(self):
        arm = [((index * 37) % 101) / 100 for index in range(60)]
        baseline = [((index * 53) % 97) / 100 for index in range(60)]
        out = rules.paired_bootstrap(arm, baseline, 2000, 7)
        self.assertLess(out["low"], out["difference"])
        self.assertLess(out["difference"], out["high"])
        self.assertEqual(out, rules.paired_bootstrap(arm, baseline, 2000, 7))
        self.assertNotEqual(out["low"], rules.paired_bootstrap(arm, baseline, 2000, 8)["low"])

    def test_the_interval_narrows_with_more_queries(self):
        arm, baseline = [0.0, 1.0, 0.0, 1.0], [1.0, 0.0, 0.0, 1.0]
        few = rules.paired_bootstrap(arm, baseline, 2000, 7)
        many = rules.paired_bootstrap(arm * 50, baseline * 50, 2000, 7)
        self.assertLess(many["high"] - many["low"], few["high"] - few["low"])

    def test_unpaired_or_empty_lists_are_refused(self):
        for arm, baseline in (([], []), ([1.0], [1.0, 0.0])):
            with self.assertRaises(ValueError):
                rules.paired_bootstrap(arm, baseline, 10, 7)

    def test_the_method_s_constants(self):
        self.assertEqual((rules.BOOTSTRAP_RESAMPLES, rules.BOOTSTRAP_SEED, rules.GAINS, rules.TOP, rules.MIN_CANDIDATES, rules.TWO_STAGE_PIECES),
                         (10000, 20261205, (0, 1, 3, 7), 10, 20, 1000))
        self.assertEqual((rules.SYNTHETIC_QUERIES, rules.SYNTHETIC_MIN_BYTES, rules.MAX_COPIED_WORDS, rules.MAX_UNGRADED_SHARE, rules.WIDTHS),
                         (1500, 400, 3, 0.005, (768, 512, 256, 128)))
        self.assertEqual((rules.QUERY_PROMPT, rules.DOCUMENT_PROMPT), ("task: search result | query: ", "title: none | text: "))


class Rule(unittest.TestCase):
    def test_the_bounds_are_one_point_for_the_difference_and_two_for_its_lower_end(self):
        self.assertTrue(rules.within_bounds(comparison(-0.010, -0.020, 0.0)))
        self.assertFalse(rules.within_bounds(comparison(-0.0101, -0.015, 0.0)))
        self.assertFalse(rules.within_bounds(comparison(-0.005, -0.0201, 0.01)))
        self.assertTrue(rules.within_bounds(comparison(0.02, 0.0, 0.04)))

    def test_the_guard_fails_only_when_the_whole_interval_is_below_zero(self):
        self.assertTrue(rules.guard_holds(comparison(-0.03, -0.06, 0.0)))
        self.assertTrue(rules.guard_holds(comparison(-0.03, -0.06, 0.001)))
        self.assertFalse(rules.guard_holds(comparison(-0.03, -0.06, -0.001)))

    def test_the_rule_yields_the_cheapest_arm_for_which_all_three_hold(self):
        good, bad = comparison(-0.004, -0.012, 0.004), comparison(-0.03, -0.05, -0.01)
        out = rules.rule({"a": bad, "b": good, "c": good}, {"a": bad, "b": good, "c": good}, {"a": good, "b": good, "c": good}, ["a", "b", "c"])
        self.assertEqual((out["yields"], out["disagree"]), ("b", []))
        self.assertEqual(out["verdicts"]["a"], {"primary": False, "confirming": False, "guard": True})

    def test_an_arm_that_fails_the_guard_does_not_yield(self):
        good, below = comparison(-0.004, -0.012, 0.004), comparison(-0.03, -0.05, -0.01)
        out = rules.rule({"a": good, "b": good}, {"a": good, "b": good}, {"a": below, "b": good}, ["a", "b"])
        self.assertEqual(out["yields"], "b")

    def test_a_disagreement_of_primary_and_confirming_is_listed_and_that_arm_does_not_yield(self):
        good, bad = comparison(-0.004, -0.012, 0.004), comparison(-0.03, -0.05, -0.01)
        out = rules.rule({"a": good, "b": good}, {"a": bad, "b": good}, {"a": good, "b": good}, ["a", "b"])
        self.assertEqual((out["yields"], out["disagree"]), ("b", ["a"]))
        none = rules.rule({"a": good}, {"a": bad}, {"a": good}, ["a"])
        self.assertEqual((none["yields"], none["disagree"]), (None, ["a"]))


if __name__ == "__main__":
    unittest.main()
