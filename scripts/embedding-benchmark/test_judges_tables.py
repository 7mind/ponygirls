"""Tests of the figures that compare several judges. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import unittest

import judges_tables


class Kappa(unittest.TestCase):
    def test_gradings_that_agree_everywhere_have_kappa_one(self):
        pairs = [(0, 0), (1, 1), (2, 2), (3, 3), (0, 0)]
        self.assertEqual(judges_tables.weighted_kappa(pairs, judges_tables.LINEAR), 1.0)
        self.assertEqual(judges_tables.weighted_kappa(pairs, judges_tables.QUADRATIC), 1.0)

    def test_a_grading_that_is_independent_of_the_other_has_kappa_zero(self):
        pairs = [(one, other) for one in (0, 3) for other in (0, 1, 2, 3)]
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.LINEAR), 0.0)
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.QUADRATIC), 0.0)

    def test_the_weights_are_of_the_distance_of_the_grades(self):
        # One: 0, 0, 3, 3. The other: 0, 1, 3, 2. Linear: observed (0 + 1/3 + 0 + 1/3) / 4 = 1/6, by chance 1/2.
        # Quadratic: observed (0 + 1/9 + 0 + 1/9) / 4 = 1/18, by chance (0 + 1 + 4 + 9) / 9 / 4 = 7/18.
        pairs = [(0, 0), (0, 1), (3, 3), (3, 2)]
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.LINEAR), 2 / 3)
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.QUADRATIC), 6 / 7)

    def test_gradings_at_the_two_ends_of_the_scale(self):
        # One: 0, 0, 0, 3. The other: 0, 0, 3, 3. Observed 1/4; by chance 3/4 * 1/2 + 1/4 * 1/2 = 1/2.
        pairs = [(0, 0), (0, 0), (0, 3), (3, 3)]
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.LINEAR), 0.5)
        self.assertAlmostEqual(judges_tables.weighted_kappa(pairs, judges_tables.QUADRATIC), 0.5)

    def test_there_is_no_kappa_without_pairs_or_when_both_gave_one_same_grade_throughout(self):
        self.assertIsNone(judges_tables.weighted_kappa([], judges_tables.LINEAR))
        self.assertIsNone(judges_tables.weighted_kappa([(2, 2), (2, 2)], judges_tables.QUADRATIC))


class Agreement(unittest.TestCase):
    def test_the_shares_of_the_same_grade_and_of_the_same_side_of_the_threshold(self):
        #        same grade; same side (both relevant); same side (both not); other side
        pairs = [(3, 3), (2, 3), (0, 1), (1, 2)]
        figures = judges_tables.agreement(pairs)
        self.assertEqual((figures["pairs"], figures["same_grade"], figures["same_side"]), (4, 0.25, 0.75))
        self.assertEqual(figures["kappa_linear"], judges_tables.weighted_kappa(pairs, judges_tables.LINEAR))
        self.assertEqual(figures["kappa_quadratic"], judges_tables.weighted_kappa(pairs, judges_tables.QUADRATIC))

    def test_no_pairs_give_no_figure(self):
        self.assertEqual(judges_tables.agreement([]), {"pairs": 0, "same_grade": None, "same_side": None, "kappa_linear": None, "kappa_quadratic": None})


class Grades(unittest.TestCase):
    def test_the_counts_of_a_judge_s_grades(self):
        self.assertEqual(judges_tables.grades_summary([0, 0, 3, None, 1]), {"pairs": 5, "without_a_grade": 1, "by_grade": [2, 1, 0, 1], "mean": 1.0})
        self.assertEqual(judges_tables.grades_summary([None]), {"pairs": 1, "without_a_grade": 1, "by_grade": [0, 0, 0, 0], "mean": None})


class SoleHolders(unittest.TestCase):
    def test_the_pairs_of_exactly_one_arm_and_of_the_arms_of_exactly_one_group_of_models(self):
        holders = {"a": {"eg2-768"}, "b": {"eg2-768", "eg2-128>768"}, "c": {"student-256"}, "d": {"eg2-256", "student-256"}, "e": {"random"}, "f": {"reference-full"},
                   "g": {"LK-s1-256", "K-s2-128"}, "h": {"LK-s1-256", "student-256"}}
        groups = judges_tables.groups_of("stock=eg2,start=student,reference=reference,random=random,trained=K+LK+LK128")
        by_arm, by_group = judges_tables.sole_holders(holders, groups)
        self.assertEqual(by_arm, {"eg2-768": ["a"], "student-256": ["c"], "random": ["e"], "reference-full": ["f"]})
        self.assertEqual(by_group, {"stock": ["a", "b"], "start": ["c"], "random": ["e"], "reference": ["f"], "trained": ["g"]})

    def test_groups_name_every_model_once(self):
        self.assertEqual(judges_tables.groups_of("trained=K+LK,stock=eg2"), {"K": "trained", "LK": "trained", "eg2": "stock"})
        for wrong in ("trained=K+K", "trained=K,other=K", "=K", "trained="):
            with self.assertRaises(SystemExit, msg=wrong):
                judges_tables.groups_of(wrong)

    def test_the_model_of_an_arm(self):
        self.assertEqual([judges_tables.model_of(arm) for arm in ("eg2-768", "eg2-128>256", "student-128", "reference-full", "random", "LK128-s2-256")],
                         ["eg2", "eg2", "student", "reference", "random", "LK128"])

    def test_mean_grades_are_over_the_pairs_every_judge_graded(self):
        first, second = {"a": 3, "b": 1, "c": 2}, {"a": 1, "b": None, "c": 0}
        self.assertEqual(judges_tables.mean_grades(["a", "b", "c", "d"], [first, second]), (2, [2.5, 0.5]))
        self.assertEqual(judges_tables.mean_grades(["b"], [first, second]), (0, [None, None]))


class Metrics(unittest.TestCase):
    def metrics(self):
        arms = {"eg2-768": {}, "eg2-256": {}}
        return {"run": "tuning", "baseline": "eg2-768", "judge_prompt": "p", "bootstrap": {"resamples": 10, "seed": 1},
                "slices": {"S": {"recall": {"eg2-256": {"difference": -0.04}}}, "R+T": {"all": {"ndcg": dict(arms)}}, "H": {"all": {"ndcg": dict(arms)}}}}

    def test_metrics_of_one_run_and_the_same_arms_are_taken(self):
        judges_tables.checked_metrics([self.metrics(), self.metrics(), self.metrics()])

    def test_metrics_of_other_arms_another_run_or_another_slice_s_are_refused(self):
        other_arms, other_run, other_s = self.metrics(), self.metrics(), self.metrics()
        other_arms["slices"]["H"]["all"]["ndcg"]["later-256"] = {}
        other_run["run"] = "smoke"
        other_s["slices"]["S"]["recall"]["eg2-256"]["difference"] = -0.05
        for other in (other_arms, other_run, other_s):
            with self.assertRaises(SystemExit):
                judges_tables.checked_metrics([self.metrics(), other])


if __name__ == "__main__":
    unittest.main()
