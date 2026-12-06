"""Tests of the student unit's figures by several judges. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import itertools
import unittest

import benchmark_eval
import judges_student
import student_rule

BASE = benchmark_eval.BASELINE
NUMBERS = ("difference", "low", "high", "clustered_low", "clustered_high", "mean", "baseline")


def values(arm, baseline):
    return {"arm": arm, BASE: baseline}


def arm_of(of_arms):
    return of_arms["arm"]


class Fold(unittest.TestCase):
    def test_a_figure_that_is_the_same_under_every_assignment_stays_and_one_that_differs_gets_its_least_and_most(self):
        self.assertEqual(judges_student.fold([{"difference": 0.5, "queries": 10}, {"difference": 0.5, "queries": 10}]), {"difference": 0.5, "queries": 10})
        self.assertEqual(judges_student.fold([{"difference": 0.5, "queries": 10}, {"difference": 0.25, "queries": 11}, {"difference": 0.75, "queries": 10}]),
                         {"difference": {"least": 0.25, "most": 0.75}, "queries": {"least": 10, "most": 11}})

    def test_a_condition_holds_only_if_it_holds_under_every_assignment(self):
        folded = judges_student.fold([{"primary": True, "guard": True}, {"primary": False, "guard": True}])
        self.assertEqual((judges_student.held(folded["primary"]), judges_student.held(folded["guard"])), (False, True))


class Envelope(unittest.TestCase):
    def setUp(self):
        self.order = ["q%d" % number for number in range(8)]
        self.clusters = {query: "c%d" % (number // 2) for number, query in enumerate(self.order)}
        self.fixed = {"q0": values(0.5, 0.25), "q1": values(0.25, 0.5), "q2": values(1.0, 0.75), "q3": values(0.0, 0.0), "q5": values(0.5, 0.5), "q7": values(None, None)}

    def by_every_assignment(self, variants):
        """The comparisons under every combination of the variants, made one by one."""
        out = []
        for combination in itertools.product(*(variants[query] for query in sorted(variants))):
            chosen = dict(self.fixed, **dict(zip(sorted(variants), combination)))
            rows = [(chosen[query]["arm"], chosen[query][BASE], self.clusters[query]) for query in self.order if chosen[query][BASE] is not None]
            out.append(student_rule.both_intervals([row[0] for row in rows], [row[1] for row in rows], [row[2] for row in rows]))
        return out

    def check(self, variants):
        folded, worst = judges_student.envelope(self.order, self.fixed, variants, self.clusters, arm_of)
        every = self.by_every_assignment(variants)
        for name in NUMBERS:
            least, most = min(comparison[name] for comparison in every), max(comparison[name] for comparison in every)
            got = folded[name]
            self.assertAlmostEqual(got["least"] if isinstance(got, dict) else got, least, msg=name)
            self.assertAlmostEqual(got["most"] if isinstance(got, dict) else got, most, msg=name)
        # A condition holds under every grade exactly when it holds under the grades that are worst for the arm.
        self.assertEqual(all(benchmark_eval.within_bounds(comparison) for comparison in every), all(benchmark_eval.within_bounds(comparison) for comparison in worst))
        self.assertEqual(all(benchmark_eval.guard_holds(comparison) for comparison in every), all(benchmark_eval.guard_holds(comparison) for comparison in worst))
        return folded

    def test_without_a_missing_pair_it_is_the_unit_s_comparison(self):
        fixed = dict(self.fixed, q4=values(0.75, 0.25), q6=values(0.25, 0.25))
        folded, worst = judges_student.envelope(self.order, fixed, {}, self.clusters, arm_of)
        rows = [(fixed[query]["arm"], fixed[query][BASE], self.clusters[query]) for query in self.order if fixed[query][BASE] is not None]
        expected = student_rule.both_intervals([row[0] for row in rows], [row[1] for row in rows], [row[2] for row in rows])
        self.assertEqual({name: folded[name] for name in expected}, expected)
        self.assertEqual((folded["scored_queries"], folded["scored_queries_without_a_value"], len(worst)), (8, 1, 1))

    def test_the_least_and_the_most_are_those_of_every_combination_of_the_missing_grades(self):
        variants = {"q4": [values(0.75, 0.25), values(0.5, 0.5), values(0.25, 0.75), values(1.0, 0.0)],
                    "q6": [values(0.25, 0.25), values(0.0, 1.0), values(0.5, 0.25), values(0.25, 0.5)]}
        folded = self.check(variants)
        self.assertLess(folded["difference"]["least"], folded["difference"]["most"])

    def test_a_query_that_has_a_value_under_some_grades_only_is_taken_in_every_combination(self):
        variants = {"q4": [values(None, None), values(1.0, 1.0), values(0.5, 1.0), values(0.75, 0.25)],
                    "q6": [values(0.25, 0.25), values(0.0, 1.0), values(0.5, 0.25), values(0.25, 0.5)]}
        folded = self.check(variants)
        self.assertEqual(folded["queries"], {"least": 6, "most": 7})

    def test_a_grade_that_moves_nothing_of_the_arm_leaves_one_value(self):
        variants = {"q4": [values(0.75, 0.25)] * 4}
        folded, _ = judges_student.envelope(self.order, dict(self.fixed, q6=values(0.25, 0.25)), variants, self.clusters, arm_of)
        self.assertIsInstance(folded["difference"], float)

    def test_no_query_with_a_value_gives_no_figure(self):
        self.assertEqual(judges_student.envelope(["q7"], self.fixed, {}, self.clusters, arm_of), (None, []))


class SameFigures(unittest.TestCase):
    def test_figures_both_trees_hold_are_compared_and_the_others_not_counted(self):
        one = {"a": {"difference": 0.5, "queries": 3}, "b": True}
        self.assertEqual(judges_student.same_figures(one, {"a": {"difference": 0.5 + 1e-15, "queries": 3, "more": 1}, "b": True}), (3, []))
        self.assertEqual(judges_student.same_figures(one, {"a": {"difference": 0.25, "queries": 3}, "b": False}), (3, [("a", "difference"), ("b",)]))


if __name__ == "__main__":
    unittest.main()
