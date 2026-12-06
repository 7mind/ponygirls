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

    def test_folded_holding_ignores_case_and_the_amount_of_white_space_and_exact_holding_nothing(self):
        self.assertTrue(rules.holds_folded("the Copper\n   Bridge fell", "copper bridge"))
        self.assertFalse(rules.holds_folded("copper and bridge", "copper bridge"))
        self.assertFalse(rules.holds_exactly("the Copper\n   Bridge fell", "copper bridge"))
        self.assertFalse(rules.holds_exactly("the copper  bridge fell", "copper bridge"))
        self.assertTrue(rules.holds_exactly("the copper bridge fell", "copper bridge"))


class Pool(unittest.TestCase):
    def test_a_unit_has_the_highest_grade_any_ranking_s_piece_of_it_got(self):
        graded = {"a": [(1, 1), (2, 0)], "b": [(1, 3), (3, 2)], rules.RANDOM_ARM: [(2, 1), (9, 0)]}
        self.assertEqual(sorted(rules.pool_grades(graded)), [0, 1, 2, 3])

    def test_a_hit_of_the_control_alone_counts_in_the_ideal_and_in_the_control_s_score(self):
        graded = {"a": [(1, 0), (2, 0)], rules.RANDOM_ARM: [(7, 3), (8, 0)]}
        pool = rules.pool_grades(graded)
        self.assertEqual(sorted(pool), [0, 0, 0, 3])
        self.assertEqual(rules.ndcg([grade for _, grade in graded[rules.RANDOM_ARM]], pool), 1.0)
        self.assertEqual(rules.recall([grade for _, grade in graded[rules.RANDOM_ARM]], pool), 1.0)
        self.assertEqual(rules.ndcg([grade for _, grade in graded["a"]], pool), 0.0)
        self.assertEqual(rules.recall([grade for _, grade in graded["a"]], pool), 0.0)

    def test_no_ranking_the_control_included_scores_above_one(self):
        cases = [{"a": [(1, 1)], rules.RANDOM_ARM: [(2, 3), (3, 3), (1, 0)]},
                 {"a": [(1, 3), (2, 2), (3, 1)], "b": [(3, 3), (1, 0)], rules.RANDOM_ARM: [(4, 2), (5, 3)]},
                 {"a": [(unit, 2) for unit in range(10)], rules.RANDOM_ARM: [(unit, 3) for unit in range(10, 20)]}]
        for graded in cases:
            pool = rules.pool_grades(graded)
            for units in graded.values():
                self.assertLessEqual(rules.ndcg([grade for _, grade in units], pool), 1.0)
                self.assertLessEqual(rules.recall([grade for _, grade in units], pool), 1.0)


class Gate(unittest.TestCase):
    def test_a_pair_counts_once_however_many_rankings_hold_it(self):
        slots = [(("q", 1), 2)] * 5 + [(("q", 2), None)] * 3 + [(("r", 1), 0)]
        self.assertEqual(rules.pair_counts(slots), (3, 1))
        self.assertEqual(rules.pair_counts([]), (0, 0))

    def test_the_gate_divides_by_pairs_not_by_the_places_they_hold(self):
        # 100 pairs: 99 graded ones in five rankings each, one ungraded in one ranking. Of the 496 places 0.2 % are
        # ungraded, below the bound; of the pairs 1 %, above it.
        slots = [((query, 0), 1) for query in range(99) for _ in range(5)] + [((99, 0), None)]
        pairs, ungraded = rules.pair_counts(slots)
        self.assertEqual((len(slots), pairs, ungraded), (496, 100, 1))
        self.assertLess(ungraded / len(slots), rules.MAX_UNGRADED_SHARE)
        self.assertTrue(rules.too_many_ungraded(pairs, ungraded))

    def test_the_bound_is_half_a_percent_of_the_pairs_and_is_itself_allowed(self):
        self.assertFalse(rules.too_many_ungraded(18903, 94))
        self.assertTrue(rules.too_many_ungraded(18903, 95))
        self.assertFalse(rules.too_many_ungraded(200, 1))
        self.assertTrue(rules.too_many_ungraded(199, 1))
        self.assertFalse(rules.too_many_ungraded(0, 0))


class Exports(unittest.TestCase):
    def test_the_identity_changes_with_a_revision_a_piece_count_or_a_record(self):
        sessions, records = [["s1", 3, "g1", 10], ["s2", 1, "g2", 0]], [["p:a", 4], ["p:b", 1]]
        identity = rules.exports_identity(sessions, records)
        self.assertEqual(identity, rules.exports_identity([list(row) for row in sessions], [list(row) for row in records]))
        self.assertNotEqual(identity["chronicle"], rules.exports_identity([["s1", 4, "g1", 10], ["s2", 1, "g2", 0]], records)["chronicle"])
        self.assertNotEqual(identity["chronicle"], rules.exports_identity([["s1", 3, "g1", 11], ["s2", 1, "g2", 0]], records)["chronicle"])
        self.assertNotEqual(identity["haystack"], rules.exports_identity(sessions, [["p:a", 5], ["p:b", 1]])["haystack"])
        self.assertNotEqual(identity["haystack"], rules.exports_identity(sessions, [["p:a", 4]])["haystack"])
        self.assertEqual(identity["chronicle"], rules.exports_identity(sessions, [["p:a", 4]])["chronicle"])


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

    def test_with_every_query_a_cluster_of_its_own_the_clustered_interval_is_the_paired_one(self):
        arm = [((index * 37) % 101) / 100 for index in range(60)]
        baseline = [((index * 53) % 97) / 100 for index in range(60)]
        paired = rules.paired_bootstrap(arm, baseline, 2000, 7)
        clustered = rules.clustered_bootstrap(arm, baseline, ["q%d" % index for index in range(60)], 2000, 7)
        self.assertEqual(clustered.pop("clusters"), 60)
        for name in ("queries", "mean", "baseline", "difference"):
            self.assertEqual(clustered[name], paired[name])
        self.assertAlmostEqual(clustered["low"], paired["low"], places=12)
        self.assertAlmostEqual(clustered["high"], paired["high"], places=12)

    def test_queries_that_move_together_widen_the_clustered_interval(self):
        arm = [1.0] * 30 + [0.0] * 30 + [0.5] * 30
        baseline = [0.5] * 90
        paired = rules.paired_bootstrap(arm, baseline, 2000, 7)
        clustered = rules.clustered_bootstrap(arm, baseline, ["a"] * 30 + ["b"] * 30 + ["c"] * 30, 2000, 7)
        self.assertEqual((clustered["queries"], clustered["clusters"], clustered["difference"]), (90, 3, paired["difference"]))
        self.assertGreater(clustered["high"] - clustered["low"], 2 * (paired["high"] - paired["low"]))
        self.assertEqual(clustered, rules.clustered_bootstrap(arm, baseline, ["a"] * 30 + ["b"] * 30 + ["c"] * 30, 2000, 7))

    def test_every_query_weighs_one_whatever_the_size_of_its_cluster(self):
        # One cluster of three queries that gain 0.3 and three clusters of one query that lose 0.1. Four clusters are
        # drawn: none of them the big one in 32 % of the resamples (the low end, -0.1); the big one three times or
        # more in 5 %, so the high end is the value of three big ones and a single one, a mean over its ten queries:
        # (9 * 0.3 - 0.1) / 10 = 0.26. A mean over its four clusters would be 0.2.
        arm, baseline = [0.8, 0.8, 0.8, 0.4, 0.4, 0.4], [0.5] * 6
        out = rules.clustered_bootstrap(arm, baseline, ["big", "big", "big", "x", "y", "z"], 4000, 7)
        self.assertAlmostEqual(out["difference"], 0.1, places=12)
        self.assertAlmostEqual(out["low"], -0.1, places=12)
        self.assertAlmostEqual(out["high"], 0.26, places=12)

    def test_a_constant_difference_has_a_clustered_interval_of_that_one_value(self):
        baseline = [0.5, 0.25, 0.75, 0.0]
        out = rules.clustered_bootstrap([value + 0.125 for value in baseline], baseline, ["a", "a", "b", "c"], 200, 7)
        self.assertEqual((out["queries"], out["clusters"]), (4, 3))
        for name in ("difference", "low", "high"):
            self.assertAlmostEqual(out[name], 0.125, places=12)

    def test_the_clustered_bootstrap_refuses_lists_of_other_lengths(self):
        for arm, baseline, clusters in (([], [], []), ([1.0], [1.0, 0.0], ["a"]), ([1.0, 0.0], [1.0, 0.0], ["a"])):
            with self.assertRaises(ValueError):
                rules.clustered_bootstrap(arm, baseline, clusters, 10, 7)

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
