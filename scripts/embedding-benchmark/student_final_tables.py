#!/usr/bin/env python3
"""Prints the tables of a scoring of the student unit's final test as Markdown, from the result student_rule.py
final wrote, or from a rehearsal's (--result: the file; its first line says which of the two it is of). Aggregates
only. Values are points of the 0 to 100 scale; a difference is to eg2-768 over the same queries, with its 95 %
interval over single queries and, beside it, the interval that resamples clusters, on which the rule is read.

The verdict of a width names the outcome of the rule by each of the two judges whose grades decide (the first
judge, and the judge of another family): the student is proposed only if the conditions hold by both. The third
judge's outcome stands beside. Each judge's figures follow, read by its own grades alone. Where pairs of a judge
stayed without a grade after their further requests, its figures were read under each grade they could have: a
figure that differs is printed with its least and most value (an end of an interval that differs, in brackets),
and a condition is "yes" only if it holds under every grade. A judge with more such pairs than that reading is
made for has no figures: its outcome is "withheld"."""

import argparse
import json

import store
import student_tables

MEASURES = (("primary", "R+T nDCG@10"), ("confirming", "S recall@10"), ("guard", "H nDCG@10"))
RUNS = (("whole_corpus", "whole corpus"), ("reserved", "reserved run"))


def word(value):
    """An outcome's word; one that differs with the grade of a pair without one, as its words."""
    if isinstance(value, dict):
        return "differs with the grade: " + " / ".join(json.loads(one) for one in value["differs"])
    return value


def cell(row):
    return "no query" if row is None else student_tables.difference(row)


def over(name, row):
    """What a measure's figures are over: its queries with a value and their clusters, the scored queries without
    one, the baseline's value."""
    if student_tables.only_under_some(row):
        return "%s: %s" % (name, student_tables.ONLY_UNDER_SOME)
    if row.get("no_query_has_a_value"):
        return "%s: %s" % (name, student_tables.NO_VALUE)
    return "%s: %s queries with a value in %s clusters, %s scored queries without one, baseline %s" % (
        name, student_tables.count(row["queries"]), student_tables.count(row["clusters"]), student_tables.count(row["scored_queries_without_a_value"]),
        student_tables.level(row["baseline"]))


def over_apart(name, row):
    if row is None:
        return "%s: no query with a value" % name
    if student_tables.only_under_some(row):
        return "%s: %s" % (name, student_tables.ONLY_UNDER_SOME)
    return "%s: %s queries in %s clusters" % (name, student_tables.count(row["queries"]), student_tables.count(row["clusters"]))


def with_zero(row):
    """A measure's difference with a query without a value counted as zero for every arm."""
    if student_tables.only_under_some(row):
        return student_tables.ONLY_UNDER_SOME
    return student_tables.NO_VALUE if row.get("no_query_has_a_value") else student_tables.points(row["difference_with_those_as_zero"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--result", required=True, help="the result of a scoring: <student-dir>/final/final.json, or a rehearsal's rehearsal.json")
    arguments = parser.parse_args()
    result = store.required_json(arguments.result)
    chosen, widths = result["chosen_model"], result["widths"]
    print("Of: %s. Runs: %s (whole corpus) and %s (reserved run); the scripts' commit %s; the manifest %s; the delivered directory %s." % (
        result["of"], result["run"], result["reserved_run"], result["manifest_commit"][:12], result["manifest_sha256"][:16], result["delivered_identity"][:16]))
    print("The rule is read on %s." % result["the_rule_is_read_on"])
    print("The judges' stores are admitted by their logs: %s." % ("yes" if result["the_stores_are_admitted_by_their_logs"] else "no (a rehearsal on stores that were seeded)"))
    roles = [judge["role"] for judge in result["judges"]]
    print("\n**The verdict: %s at each width**\n" % chosen)
    print("| Width | Verdict | " + " | ".join("By %s" % role if judge["decides"] else "Beside: %s" % role for role, judge in zip(roles, result["judges"])) + " |")
    print("|---|---|" + "---|" * len(roles))
    for width in widths:
        verdict = result["verdict"][width]
        print("| %s | %s | " % (width, verdict["verdict"]) + " | ".join(dict(verdict["by"], **verdict["beside"])[role] for role in roles) + " |")
    print("\n**The judges**\n")
    print("| Judge | Its grades decide | Pooled pairs its log accounts for; gradings; further answers | Pairs without a grade after their further requests | Assignments of their grades measured |")
    print("|---|---|---|---:|---:|")
    for judge in result["judges"]:
        log = judge["the_log_accounts_for"]
        print("| %s: %s | %s | %s | %d | %d |" % (judge["role"], judge["judge"], "yes" if judge["decides"] else "no",
                                                 "not checked" if log is None else "%d; %d; %d" % (log["pooled_pairs"], log["gradings"], log["further_answers"]),
                                                 judge["pairs_without_a_grade"], judge["assignments_measured"]))
    for judge in result["judges"]:
        if judge["withheld"]:
            print("\n**%s: no figures** (%d pairs without a grade after their further requests; the reading under each grade is made for at most %d).\n" % (
                judge["role"], judge["pairs_without_a_grade"], judge["most_pairs_the_reading_under_each_grade_is_made_for"]))
            continue
        arms = judge["arms"]
        for label, title in RUNS:
            print("\n**%s, %s: difference to eg2-768 (95 %% interval; clustered interval)**\n" % (judge["role"], title))
            print("| Arm | " + " | ".join(name for _, name in MEASURES) + " | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |")
            print("|---|---|---|---|---|---|")
            for arm, figures in arms.items():
                row = figures[label]
                print("| %s | " % arm + " | ".join(student_tables.difference(row[key]) for key, _ in MEASURES) + " | %s | %s |" % (
                    student_tables.marks(row["conditions_on_the_clustered_interval"]), "; ".join(word(row["outcome_on_the_clustered_interval"][key]) for key, _ in MEASURES)))
            first = next(iter(arms.values()))[label]
            print("\n" + "; ".join(over(name, first[key]) for key, name in MEASURES) + ".")
        apart = list(next(iter(arms.values()))["primary_apart"])
        print("\n**%s, whole corpus: R+T nDCG@10 apart: difference to eg2-768 (95 %% interval; clustered interval)**\n" % judge["role"])
        print("| Arm | " + " | ".join(apart) + " |")
        print("|---|" + "---|" * len(apart))
        for arm, figures in arms.items():
            print("| %s | " % arm + " | ".join(cell(figures["primary_apart"][name]) for name in apart) + " |")
        some = next(iter(arms.values()))["primary_apart"]
        print("\n" + "; ".join(over_apart(name, some[name]) for name in apart) + ".")
        cohorts = list(next(iter(arms.values()))["guard_apart"])
        print("\n**%s, whole corpus: H nDCG@10 by cohort**\n" % judge["role"])
        print("| Arm | " + " | ".join(cohorts) + " |")
        print("|---|" + "---|" * len(cohorts))
        for arm, figures in arms.items():
            print("| %s | " % arm + " | ".join(cell(figures["guard_apart"][name]) for name in cohorts) + " |")
        print("\n**%s: the same differences with a query without a value counted as zero for every arm**\n" % judge["role"])
        print("| Arm | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run | H nDCG@10, reserved run |")
        print("|---|---:|---:|---:|---:|")
        for arm, figures in arms.items():
            print("| %s | " % arm + " | ".join(with_zero(row) for row in (figures["whole_corpus"]["primary"], figures["whole_corpus"]["guard"], figures["reserved"]["primary"], figures["reserved"]["guard"])) + " |")
        print("\nScored queries of R and T whose text a training passage holds (A2): %s." % student_tables.count(judge["scored_queries_of_R_and_T_whose_text_a_training_passage_holds"]))


if __name__ == "__main__":
    main()
