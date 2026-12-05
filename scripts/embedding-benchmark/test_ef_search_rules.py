"""Tests of the pure rules of the benchmark of hnsw.ef_search. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import unittest

import ef_search_rules as rules
import index_rules


class Slots(unittest.TestCase):
    def test_a_round_asks_the_three_settings_and_production_s_a_second_time(self):
        self.assertEqual(rules.SLOTS, ("200/a", "400/a", "1000/a", "200/b"))
        self.assertEqual([rules.slot_setting(slot) for slot in rules.SLOTS], [200, 400, 1000, 200])
        self.assertEqual((rules.BASE, rules.CONTROL), ("200/a", "200/b"))

    def test_every_slot_runs_in_every_position_over_four_rounds(self):
        orders = [rules.slot_order(number) for number in range(4)]
        for position in range(4):
            self.assertEqual(sorted(order[position] for order in orders), sorted(rules.SLOTS))
        self.assertEqual(rules.slot_order(5), rules.slot_order(1))

    def test_only_ef_search_differs_from_production_s_settings(self):
        self.assertEqual(rules.settings(200), index_rules.SETTINGS)
        self.assertEqual(rules.settings(1000), ("SET hnsw.iterative_scan = strict_order", "SET hnsw.ef_search = 1000", "SET hnsw.max_scan_tuples = 200000",
                                                "SET hnsw.scan_mem_multiplier = 4"))


class Statements(unittest.TestCase):
    def test_the_scope_stands_inside_the_candidate_statement_before_its_limit(self):
        statement = rules.scoped_statement("$1::vector", 1000, "7")
        self.assertIn("FROM pieces WHERE (SELECT true FROM sessions s WHERE s.place = pieces.session AND s.project = 7 OFFSET 0) "
                      "ORDER BY l2_normalize(embedding)::halfvec(768) <=> l2_normalize($1::vector)::halfvec(768) LIMIT 1000)", statement)
        self.assertEqual(statement.replace(" WHERE (SELECT true FROM sessions s WHERE s.place = pieces.session AND s.project = 7 OFFSET 0)", ""),
                         index_rules.statement("ann768", "$1::vector", 1000))

    def test_the_exact_scoped_statement_ranks_the_scope_s_pieces_by_the_stored_vector_and_answers_alike(self):
        statement = rules.scoped_exact_statement("$1::vector", 1000, "7")
        self.assertTrue(statement.startswith("WITH ann AS MATERIALIZED (SELECT p.id, p.session, p.embedding FROM sessions s JOIN pieces p ON p.session = s.place "
                                             "WHERE s.project = 7 ORDER BY p.embedding <=> $1::vector, p.session, p.id LIMIT 1000), ranked AS MATERIALIZED"))
        whole = index_rules.statement("ann768", "$1::vector", 1000)
        self.assertTrue(statement.endswith(whole[whole.index("), ranked AS MATERIALIZED"):]))

    def test_a_plan_uses_the_index_only_through_an_index_scan_of_that_name(self):
        scan = {"Node Type": "Index Scan", "Index Name": "pieces_ann768"}
        other = {"Node Type": "Index Scan", "Index Name": "sessions_pkey"}
        self.assertTrue(rules.uses_index([{"Plan": {"Node Type": "Result", "Plans": [{"Node Type": "Limit", "Plans": [scan]}]}}], "pieces_ann768"))
        self.assertFalse(rules.uses_index([{"Plan": {"Node Type": "Result", "Plans": [other, {"Node Type": "Seq Scan"}]}}], "pieces_ann768"))


class Measures(unittest.TestCase):
    def test_session_agreement_is_the_share_of_the_exact_sessions_found(self):
        self.assertEqual(rules.session_agreement([1, 2, 3, 4], [4, 9, 1]), 0.5)
        self.assertIsNone(rules.session_agreement([], [1]))

    def test_a_leg_is_short_below_the_smaller_of_the_window_and_the_visible_set(self):
        self.assertTrue(rules.short(999, 1000, 5000))
        self.assertFalse(rules.short(1000, 1000, 5000))
        self.assertFalse(rules.short(350, 1000, 350))
        self.assertTrue(rules.short(349, 1000, 350))

    def test_the_bands_of_a_scope_s_share(self):
        self.assertEqual([rules.share_band(share) for share in (0.001, 0.01, 0.011, 0.10, 0.11, 1.0)],
                         ["up to 1 %", "up to 1 %", "1 to 10 %", "1 to 10 %", "above 10 %", "above 10 %"])

    def test_timing_gives_each_round_s_ratios_to_production_s_first_slot(self):
        rounds = [{"200/a": [10.0, 20.0, 30.0], "400/a": [12.0, 24.0, 36.0], "1000/a": [20.0, 40.0, 90.0], "200/b": [10.0, 20.0, 30.0]},
                  {"200/a": [20.0, 40.0, 60.0], "400/a": [22.0, 44.0, 66.0], "1000/a": [30.0, 60.0, 90.0], "200/b": [21.0, 42.0, 63.0]}]
        timing = rules.timing(rounds)
        self.assertEqual(timing["1000/a"]["ratio_of_medians"]["values"], [2.0, 1.5])
        self.assertEqual(timing["1000/a"]["ratio_of_p95"]["values"], [3.0, 1.5])
        self.assertEqual((timing["400/a"]["ratio_of_medians"]["low"], timing["400/a"]["ratio_of_medians"]["high"]), (1.1, 1.2))
        self.assertEqual(timing["200/b"]["ratio_of_totals"]["values"], [1.0, 1.05])
        self.assertEqual(timing["200/a"]["median_ms"]["values"], [20.0, 40.0])
        self.assertEqual(timing["1000/a"]["median_ms_of_query_medians"], 50.0)
        self.assertTrue(rules.outside(timing["1000/a"]["ratio_of_medians"], timing["200/b"]["ratio_of_medians"]))
        self.assertTrue(rules.outside(timing["400/a"]["ratio_of_medians"], timing["200/b"]["ratio_of_medians"]))
        self.assertFalse(rules.outside({"low": 1.04, "high": 1.2}, timing["200/b"]["ratio_of_medians"]))


if __name__ == "__main__":
    unittest.main()
