"""Tests of how a table prints a figure of the student unit: a figure that differs with the grade of a pair without
one is printed with its least and most value, and an interval's end that differs is bracketed, so that the two ends
of the interval stay apart."""

import unittest

import student_tables

PLAIN = {"difference": 0.1095, "low": 0.0763, "high": 0.1438, "clustered_low": 0.0724, "clustered_high": 0.1543}
RANGED = {"difference": {"least": 0.0219, "most": 0.0223}, "low": {"least": -0.0047, "most": -0.0042}, "high": {"least": 0.0508, "most": 0.0511},
          "clustered_low": -0.0016, "clustered_high": {"least": 0.0510, "most": 0.0511}}


class Difference(unittest.TestCase):
    def test_a_figure_that_is_the_same_under_every_grade_is_printed_as_it_is(self):
        self.assertEqual(student_tables.difference(PLAIN), "+10.95 (+7.63 to +14.38; clustered +7.24 to +15.43)")
        self.assertEqual(student_tables.short(PLAIN), "+10.95 (+7.63 to +14.38)")

    def test_an_end_of_an_interval_that_differs_with_the_grade_is_bracketed(self):
        self.assertEqual(student_tables.difference(RANGED), "+2.19 to +2.23 ([-0.47 to -0.42] to [+5.08 to +5.11]; clustered -0.16 to [+5.10 to +5.11])")
        self.assertEqual(student_tables.short(RANGED), "+2.19 to +2.23 ([-0.47 to -0.42] to [+5.08 to +5.11])")

    def test_a_measure_of_which_no_query_has_a_value_says_so(self):
        self.assertEqual(student_tables.difference({"no_query_has_a_value": True}), student_tables.NO_VALUE)
        self.assertEqual(student_tables.short({"no_query_has_a_value": True}), student_tables.NO_VALUE)


if __name__ == "__main__":
    unittest.main()
