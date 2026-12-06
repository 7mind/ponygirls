"""Tests of the printer of the final test's tables (student_final_tables.py), over a made-up result that holds every
kind of figure a reading can give: one that is the same under every grade of a pair without one, one that differs
with it, a measure of which no query has a value, a figure that has a value under some of those grades only, and a
judge whose reading is withheld."""

import contextlib
import io
import os
import sys
import tempfile
import unittest
from unittest import mock

import store
import student_final_tables
import student_rule
import student_tables

FIRST, OTHER, BESIDE = "the first judge", "the judge of another family", "the judge beside"
PLAIN = {"queries": 60, "mean": 0.5, "baseline": 0.4, "difference": 0.1095, "low": 0.0763, "high": 0.1438, "clusters": 12, "clustered_low": 0.0724, "clustered_high": 0.1543,
         "scored_queries": 60, "scored_queries_without_a_value": 0, "difference_with_those_as_zero": 0.1}
RANGED = dict(PLAIN, baseline={"least": 0.4, "most": 0.41}, difference={"least": 0.0219, "most": 0.0223}, low={"least": -0.0047, "most": -0.0042},
              difference_with_those_as_zero={"least": 0.02, "most": 0.03}, scored_queries_without_a_value={"least": 0, "most": 1})
NO_VALUE = {"queries": 0, "no_query_has_a_value": True, "scored_queries": 32, "scored_queries_without_a_value": 32}
ONLY_UNDER_SOME = {"differs": ["{\"no_query_has_a_value\": true}", "{\"queries\": 1}"]}
APART = {key: PLAIN[key] for key in ("queries", "mean", "baseline", "difference", "low", "high", "clusters", "clustered_low", "clustered_high")}


def side(primary, confirming, guard):
    conditions = {"primary": True, "confirming": {"under_every_grade": False}, "guard": False}
    words = {"primary": student_rule.HOLDS, "confirming": {"differs": ["\"holds\"", "\"not held\""]}, "guard": student_rule.NO_VALUE}
    return {"primary": primary, "confirming": confirming, "guard": guard, "conditions": conditions, "outcome": words, "conditions_on_the_clustered_interval": conditions,
            "outcome_on_the_clustered_interval": words}


def arm(primary, guard):
    return {"whole_corpus": side(primary, PLAIN, guard), "reserved": side(PLAIN, PLAIN, NO_VALUE),
            "primary_apart": {"Chronicle's queries": APART, "Haystack's queries": None, "the cohort later": ONLY_UNDER_SOME}, "guard_apart": {"the cohort held-out": None, "the cohort later": APART}}


def judge(role, decides, arms, pairs, log):
    return {"role": role, "judge": role.replace(" ", "-"), "decides": decides, "the_log_accounts_for": log, "pairs_without_a_grade": pairs, "assignments_measured": 4 ** pairs if arms else 0,
            "withheld": arms is None, "most_pairs_the_reading_under_each_grade_is_made_for": 3, "arms": arms, "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": {"least": 2, "most": 3}}


def result():
    verdict = {"verdict": student_rule.NOT_PROPOSED, "by": {FIRST: student_rule.THE_CONDITIONS_HOLD, OTHER: "not shown either way"}, "beside": {BESIDE: student_rule.TOO_MANY}}
    return {"of": "the rehearsal made-up", "run": "rehearsal", "reserved_run": "rehearsal-reserved", "manifest_commit": "0" * 40, "manifest_sha256": "1" * 64, "delivered_identity": "2" * 64,
            "the_rule_is_read_on": "the interval that resamples clusters", "the_stores_are_admitted_by_their_logs": True, "chosen_model": "LK-s1", "widths": ["256", "128"],
            "verdict": {"256": verdict, "128": verdict},
            "judges": [judge(FIRST, True, {"LK-s1-256": arm(PLAIN, PLAIN), "LK-s1-128": arm(RANGED, NO_VALUE)}, 0, {"pooled_pairs": 95, "gradings": 2, "further_answers": 0}),
                       judge(OTHER, True, {"LK-s1-256": arm(RANGED, ONLY_UNDER_SOME), "LK-s1-128": arm(ONLY_UNDER_SOME, NO_VALUE)}, 1, None),
                       judge(BESIDE, False, None, 4, None)]}


class Printed(unittest.TestCase):
    def printed(self):
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "rehearsal.json")
            store.write_json(path, result())
            out = io.StringIO()
            with mock.patch.object(sys, "argv", ["student_final_tables.py", "--result", path]), contextlib.redirect_stdout(out):
                student_final_tables.main()
        return out.getvalue()

    def test_every_kind_of_figure_is_printed_and_the_verdict_names_each_judge_s_outcome(self):
        text = self.printed()
        self.assertIn("| 256 | not proposed | the conditions hold | not shown either way | %s |" % student_rule.TOO_MANY, text)
        self.assertIn("| the first judge: the-first-judge | yes | 95; 2; 0 | 0 | 1 |", text)
        self.assertIn("| the judge of another family: the-judge-of-another-family | yes | not checked | 1 | 4 |", text)
        self.assertIn("**the judge beside: no figures** (4 pairs without a grade after their further requests; the reading under each grade is made for at most 3).", text)
        # A figure that is the same under every grade; one that differs, an end of its interval in brackets.
        self.assertIn("| LK-s1-256 | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) |", text)
        self.assertIn("| LK-s1-128 | +2.19 to +2.23 ([-0.47 to -0.42] to +14.38; clustered +7.24 to +15.43) |", text)
        # A measure without a value, and a figure that has one under some grades only, say so and end nothing.
        self.assertIn(student_tables.NO_VALUE, text)
        self.assertIn("H nDCG@10: %s" % student_tables.ONLY_UNDER_SOME, text)
        self.assertIn("the cohort later: %s" % student_tables.ONLY_UNDER_SOME, text)
        self.assertIn("| LK-s1-128 | %s | %s |" % (student_tables.ONLY_UNDER_SOME, student_tables.NO_VALUE), text)
        self.assertIn("P yes C no G no | holds; differs with the grade: holds / not held; no query has a value |", text)
        self.assertIn("baseline 40.00 to 41.00", text)
        self.assertIn("Scored queries of R and T whose text a training passage holds (A2): 2 to 3.", text)


if __name__ == "__main__":
    unittest.main()
