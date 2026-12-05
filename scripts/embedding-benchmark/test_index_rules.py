"""Tests of the index benchmark's pure rules. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import json
import unittest

import index_rules as rules


def comparison(difference, low):
    return {"difference": difference, "low": low, "high": 0.0}


class Statements(unittest.TestCase):
    def test_the_baseline_s_index_and_distance_are_production_s(self):
        # chronicle/server PostgresLifecycle: hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops);
        # shared/retrieval-core CandidateSql.annDistance: l2_normalize(column)::halfvec(d) <=> l2_normalize(?::vector)::halfvec(d).
        self.assertEqual(rules.index_statement("ann768"), "CREATE INDEX pieces_ann768 ON pieces USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops)")
        self.assertIn("ORDER BY l2_normalize(embedding)::halfvec(768) <=> l2_normalize($1::vector)::halfvec(768) LIMIT 1000", rules.statement("ann768", "$1::vector", 1000))

    def test_a_prefix_arm_takes_the_same_prefix_of_the_stored_vector_and_of_the_query(self):
        self.assertEqual(rules.index_statement("ann256"), "CREATE INDEX pieces_ann256 ON pieces USING hnsw ((l2_normalize(subvector(embedding,1,256))::halfvec(256)) halfvec_cosine_ops)")
        self.assertIn("ORDER BY l2_normalize(subvector(embedding,1,128))::halfvec(128) <=> l2_normalize(subvector($1::vector,1,128))::halfvec(128) LIMIT 500",
                      rules.statement("ann128", "$1::vector", 500))

    def test_every_arm_ranks_again_by_the_stored_vector(self):
        for arm in rules.ARMS:
            self.assertIn("SELECT id, session, embedding <=> $1::vector AS distance FROM ann", rules.statement(arm, "$1::vector", 1000))

    def test_production_s_settings(self):
        self.assertEqual(rules.SETTINGS, ("SET hnsw.iterative_scan = strict_order", "SET hnsw.ef_search = 200", "SET hnsw.max_scan_tuples = 200000",
                                          "SET hnsw.scan_mem_multiplier = 4"))
        self.assertEqual((rules.WINDOW, rules.TOP, rules.STORED_WIDTH), (1000, 10, 768))


class Rounds(unittest.TestCase):
    def test_every_slot_runs_in_every_position_over_four_rounds_and_the_baseline_twice_a_round(self):
        orders = [rules.slot_order(number) for number in range(4)]
        for position in range(4):
            self.assertEqual(sorted(order[position] for order in orders), sorted(rules.SLOTS))
        for order in orders:
            self.assertEqual(sorted(order), sorted(rules.SLOTS))
            self.assertEqual([arm for arm, _ in order].count(rules.BASELINE), 2)
        self.assertEqual(rules.slot_order(4), rules.slot_order(0))
        self.assertNotEqual(rules.slot_order(1), rules.slot_order(0))

    def test_timing_gives_per_query_medians_and_per_round_ratios_to_the_baseline_s_first_slot(self):
        rounds = [{"ann768/a": [10.0, 20.0], "ann768/b": [11.0, 22.0], "ann256/a": [5.0, 10.0]},
                  {"ann768/a": [12.0, 20.0], "ann768/b": [12.0, 20.0], "ann256/a": [6.0, 12.0]},
                  {"ann768/a": [50.0, 40.0], "ann768/b": [45.0, 36.0], "ann256/a": [30.0, 15.0]}]
        out = rules.timing_summary(rounds)
        self.assertEqual((out["ann768/a"]["median_ms"], out["ann768/a"]["ratio_median"], out["ann768/a"]["ratio_low"], out["ann768/a"]["ratio_high"]), (16.0, 1.0, 1.0, 1.0))
        self.assertEqual(out["ann256/a"]["ratios"], [0.5, 18.0 / 32.0, 0.5])
        self.assertEqual((out["ann256/a"]["median_ms"], out["ann256/a"]["p95_ms"]), (9.0, 12.0))
        self.assertEqual((out["ann768/b"]["ratio_low"], out["ann768/b"]["ratio_median"], out["ann768/b"]["ratio_high"]), (0.9, 1.0, 1.1))

    def test_median_and_percentile(self):
        self.assertEqual((rules.median([3, 1, 2]), rules.median([4, 1, 2, 3]), rules.median([7])), (2, 2.5, 7))
        self.assertEqual((rules.percentile(list(range(1, 101)), 95), rules.percentile([5], 95), rules.percentile([1, 2], 95)), (95, 5, 2))


class Answers(unittest.TestCase):
    def test_an_array_as_psql_prints_it(self):
        self.assertEqual(rules.parse_array("{3,1,2}"), [3, 1, 2])
        self.assertEqual(rules.parse_array("{}"), [])
        self.assertEqual(rules.parse_array(""), [])
        with self.assertRaises(ValueError):
            rules.parse_array("3,1,2")

    def test_agreement_is_the_share_of_the_exact_pieces_whatever_their_order(self):
        self.assertEqual(rules.agreement([1, 2, 3, 4], [4, 3, 9, 8]), 0.5)
        self.assertEqual(rules.agreement([1, 2], [2, 1, 5]), 1.0)
        self.assertEqual(rules.agreement([1, 2], []), 0.0)
        with self.assertRaises(ValueError):
            rules.agreement([], [1])

    def test_a_plan_gives_time_and_buffers_of_the_whole_and_of_the_candidate_statement(self):
        index_scan = {"Node Type": "Index Scan", "Shared Hit Blocks": 700, "Shared Read Blocks": 0}
        plan = [{"Execution Time": 12.5, "Plan": {"Node Type": "Result", "Shared Hit Blocks": 4000, "Shared Read Blocks": 3, "Plans": [
            {"Node Type": "Limit", "Subplan Name": "CTE ann", "Shared Hit Blocks": 700, "Shared Read Blocks": 1, "Plans": [index_scan]},
            {"Node Type": "CTE Scan", "Subplan Name": "CTE ranked", "Shared Hit Blocks": 3300, "Shared Read Blocks": 2}]}}]
        self.assertEqual(rules.plan_figures(json.dumps(plan)), {"ms": 12.5, "hit": 4000, "read": 3, "candidate_hit": 700, "candidate_read": 1, "index_scan": True})
        plan[0]["Plan"]["Plans"][0]["Plans"] = [{"Node Type": "Sort", "Plans": [{"Node Type": "Seq Scan"}]}]
        self.assertFalse(rules.plan_figures(json.dumps(plan))["index_scan"])
        with self.assertRaises(ValueError):
            rules.plan_figures(json.dumps([{"Execution Time": 1.0, "Plan": {"Node Type": "Result", "Shared Hit Blocks": 1, "Shared Read Blocks": 0}}]))


class Rule(unittest.TestCase):
    def test_the_smallest_prefix_whose_two_measures_are_within_the_bounds(self):
        good, bad = comparison(-0.004, -0.012), comparison(-0.03, -0.05)
        self.assertEqual(rules.rule({"ann128": good, "ann256": good}, {"ann128": good, "ann256": good})["yields"], "ann128")
        self.assertEqual(rules.rule({"ann128": good, "ann256": good}, {"ann128": bad, "ann256": good})["yields"], "ann256")
        self.assertEqual(rules.rule({"ann128": bad, "ann256": good}, {"ann128": good, "ann256": good})["yields"], "ann256")
        out = rules.rule({"ann128": bad, "ann256": good}, {"ann128": good, "ann256": bad})
        self.assertIsNone(out["yields"])
        self.assertEqual(out["verdicts"], {"ann128": {"agreement": False, "recall": True}, "ann256": {"agreement": True, "recall": False}})

    def test_the_bounds_are_one_point_and_two_for_the_lower_end(self):
        self.assertEqual(rules.rule({"ann128": comparison(-0.010, -0.020), "ann256": comparison(0.0, 0.0)}, {"ann128": comparison(0.0, 0.0), "ann256": comparison(0.0, 0.0)})["yields"], "ann128")
        self.assertEqual(rules.rule({"ann128": comparison(-0.0101, -0.015), "ann256": comparison(0.0, 0.0)}, {"ann128": comparison(0.0, 0.0), "ann256": comparison(0.0, 0.0)})["yields"], "ann256")
        self.assertEqual(rules.rule({"ann128": comparison(-0.005, -0.0201), "ann256": comparison(0.0, 0.0)}, {"ann128": comparison(0.0, 0.0), "ann256": comparison(0.0, 0.0)})["yields"], "ann256")


if __name__ == "__main__":
    unittest.main()
