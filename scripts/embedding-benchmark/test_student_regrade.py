"""Tests of the student unit's handling of a judge's answer without a grade (A7). Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import unittest

import student_regrade


def line(query, piece, grade, prompt="p"):
    return {"prompt": prompt, "query_id": query, "piece_id": piece, "grade": grade, "answer": "…"}


class WithoutGrade(unittest.TestCase):
    def test_a_pair_is_without_a_grade_when_its_last_answer_holds_none(self):
        lines = [line("q1", "a", 2), line("q1", "b", None), line("q2", "a", None), line("q2", "a", 3), line("q3", "c", 1), line("q3", "c", None)]
        self.assertEqual(student_regrade.without_grade(lines, "p"), [("q1", "b"), ("q3", "c")])

    def test_an_answer_under_another_prompt_does_not_count(self):
        self.assertEqual(student_regrade.without_grade([line("q1", "a", None, prompt="other"), line("q1", "b", None)], "p"), [("q1", "b")])


class Answers(unittest.TestCase):
    def test_a_pair_s_answers_are_counted_over_every_call_under_the_prompt(self):
        lines = [line("q1", "a", None), line("q1", "a", None), line("q1", "b", 2), line("q1", "a", None, prompt="other")]
        self.assertEqual(student_regrade.answers_of(lines, "p"), {("q1", "a"): 2, ("q1", "b"): 1})


class SameUnderEveryGrade(unittest.TestCase):
    def metrics(self, value, other):
        return {"slices": {"R+T": {"all": {"ndcg": {"arm-256": {"difference": 0.5, "low": 0.1}, "arm-768": {"difference": value, "low": other}}}}, "S": {"recall": {"arm-256": {"difference": 0.25}}}}}

    def test_the_values_that_differ_are_named_and_the_others_counted(self):
        values, differing = student_regrade.same_under_every_grade({"0": self.metrics(0.5, 0.25), "1": self.metrics(0.5, 0.25), "2": self.metrics(0.75, 0.25), "3": self.metrics(0.5, 0.25)})
        self.assertEqual((values, differing), (5, [("R+T", "all", "ndcg", "arm-768", "difference")]))
        self.assertEqual(student_regrade.same_under_every_grade({"0": self.metrics(0.5, 0.25), "3": self.metrics(0.5, 0.25)}), (5, []))

    def test_measures_of_another_shape_are_refused(self):
        other = self.metrics(0.5, 0.25)
        del other["slices"]["S"]
        with self.assertRaises(SystemExit):
            student_regrade.same_under_every_grade({"0": self.metrics(0.5, 0.25), "1": other})


if __name__ == "__main__":
    unittest.main()
