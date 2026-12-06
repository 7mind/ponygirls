#!/usr/bin/env python3
"""Prints the tables of the student unit's tuning report as Markdown, from what student_rule.py read and chose and
from the audit of A2 (aggregates only). Values are points of the 0 to 100 scale; a difference is to eg2-768 over the
same queries, with its 95 % interval over single queries (the benchmark's, which the rule reads on the tuning split)
and, beside it, the interval that resamples clusters of queries.

The first judge (--judge) is the rule's: the conditions and the choice are read from its grades. Every further
judge (--also NAME=KEY, repeated; KEY empty while the judge has no store) gives the same figures beside it, from its
own view; a judge whose grading is not there yet shows as "not graded yet". The confirming measure (the target of a
written query) uses no grade and is the same for every judge.

Where pairs stayed without a grade after their further requests (A7 as amended, the plan's 12.7), the reading was
made under each grade they could have: a figure that differs is printed with its least and most value ("+1.20 to
+1.31"), a condition is "yes" only if it holds under every grade, and the number of such pairs and the arms whose
top lists hold them are printed first. A measure of which no query has a value is printed as that."""

import argparse
import os

import benchmark_eval
import store

MEASURES = (("primary", "R+T nDCG@10"), ("confirming", "S recall@10"), ("guard", "H nDCG@10"))
RUNS = (("whole_corpus", "whole corpus"), ("reserved", "reserved run"))
POINTS = benchmark_eval.POINTS


NO_VALUE = "no query has a value"
ONLY_UNDER_SOME = "a value under some grades of a pair without one, none under others"


def only_under_some(row):
    """Whether a folded figure has a value under some assignments of the grades of the pairs without one and none
    under others: student_rule.fold gives {"differs": ...} for a figure that is a comparison under some assignments
    and none under others."""
    return isinstance(row, dict) and set(row) == {"differs"}


def points(value):
    """A figure in points; one that differs with the grade of a pair without one as its least and most value."""
    if isinstance(value, dict):
        return "%+.2f to %+.2f" % (value["least"] * POINTS, value["most"] * POINTS)
    return "%+.2f" % (value * POINTS)


def level(value):
    """A value in points that is no difference (a baseline's mean), without a sign; one that differs with the grade
    of a pair without one as its least and most value."""
    if isinstance(value, dict):
        return "%.2f to %.2f" % (value["least"] * POINTS, value["most"] * POINTS)
    return "%.2f" % (value * POINTS)


def count(value):
    return "%d to %d" % (value["least"], value["most"]) if isinstance(value, dict) else "%d" % value


def held(value):
    return value["under_every_grade"] if isinstance(value, dict) else value


def end(value):
    """An end of an interval in points; one that differs with the grade of a pair without one in brackets, with its
    least and most value, so that the interval's two ends stay apart."""
    return "[%s]" % points(value) if isinstance(value, dict) else points(value)


def difference(row):
    if only_under_some(row):
        return ONLY_UNDER_SOME
    if row.get("no_query_has_a_value"):
        return NO_VALUE
    return "%s (%s to %s; clustered %s to %s)" % ((points(row["difference"]),) + tuple(end(row[key]) for key in ("low", "high", "clustered_low", "clustered_high")))


def marks(conditions):
    return " ".join("%s %s" % (name[0].upper(), "yes" if held(conditions[name]) else "no") for name in ("primary", "confirming", "guard"))


NOT_GRADED = "not graded yet"


def short(row):
    if only_under_some(row):
        return ONLY_UNDER_SOME
    if row.get("no_query_has_a_value"):
        return NO_VALUE
    return "%s (%s to %s)" % (points(row["difference"]), end(row["low"]), end(row["high"]))


def judge_cells(figures, model, width, label):
    """The cells of one judge for one model at one width in one run: the two graded measures and the conditions; of
    a judge without figures, three cells that say so."""
    row = None if figures is None else figures["models"].get(model, {}).get(width, {}).get(label)
    if row is None:
        return [NOT_GRADED] * 3 if figures is None else ["not measured"] * 3
    return [short(row["primary"]), short(row["guard"]), marks(row["conditions"])]


def by_judge(first, others):
    """One table per width and run with every judge side by side. `others`: [(name, figures or None)]."""
    judges = [("%s (the rule's)" % first["judge"], first)] + others
    for width in ("256", "128"):
        for label, title in RUNS:
            print("\n**%s dimensions, %s, by judge: R+T nDCG@10 and H nDCG@10 (difference to eg2-768, 95 %% interval), and the conditions**\n" % (width, title))
            print("| Model | " + " | ".join("%s: R+T | %s: H | %s: P, C, G" % (name, name, name) for name, _ in judges) + " |")
            print("|---|" + "---|---|---|" * len(judges))
            for model in first["models"]:
                print("| %s | " % model + " | ".join(cell for _, figures in judges for cell in judge_cells(figures, model, width, label)) + " |")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--student-dir", required=True)
    parser.add_argument("--judge", required=True, help="the key of the judge whose grades the figures are of")
    parser.add_argument("--also", action="append", default=[], help="a further judge, NAME=KEY (KEY empty while it has no store); repeated")
    parser.add_argument("--run", required=True)
    arguments = parser.parse_args()
    student = store.require_data_dir(arguments.student_dir)
    figures = store.read_json(os.path.join(student, "judges", arguments.judge, "runs", arguments.run, "results", "student.json"))
    results = os.path.join(student, "runs", arguments.run, "results")
    print("Judge: %s." % figures["judge"])
    missing = figures.get("pairs_without_a_grade", 0)
    print("Pairs without a grade after their further requests: %d%s." % (missing, "" if not missing else " (the figures are given under %d assignments of the grades they could have; arms whose top lists hold them: %s)" % (
        figures["assignments_measured"], "; ".join("%s: %s" % (run, ", ".join(arms)) for run, arms in figures["arms_the_pairs_touch"].items()))))
    others = []
    for item in arguments.also:
        name, _, key = item.partition("=")
        path = os.path.join(student, "judges", key, "runs", arguments.run, "results", "student.json") if key else None
        others.append((name, store.read_json(path) if path and os.path.exists(path) else None))
    if others:
        by_judge(figures, others)
    for width in ("256", "128"):
        for label, title in RUNS:
            print("\n**%s dimensions, %s: difference to eg2-768 (95 %% interval; clustered interval)**\n" % (width, title))
            print("| Model | " + " | ".join(name for _, name in MEASURES) + " | Conditions (P, C, G) | On the clustered interval |")
            print("|---|---|---|---|---|---|")
            for model, by_width in figures["models"].items():
                row = by_width[width][label]
                if row is None:
                    print("| %s | not measured | | | | |" % model)
                    continue
                print("| %s | " % model + " | ".join(difference(row[key]) for key, _ in MEASURES) + " | %s | %s |" % (marks(row["conditions"]), marks(row["conditions_on_the_clustered_interval"])))
            first = next((by_width[width][label] for by_width in figures["models"].values() if by_width[width][label] is not None), None)
            if first is not None:
                print("\n" + "; ".join("%s: %s" % (name, NO_VALUE) if first[key].get("no_query_has_a_value") else "%s: %s queries with a value in %s clusters, %s scored queries without one, baseline %s" % (
                    name, count(first[key]["queries"]), count(first[key]["clusters"]), count(first[key]["scored_queries_without_a_value"]), level(first[key]["baseline"])) for key, name in MEASURES) + ".")
    print("\n**The same differences with a query without a value counted as zero for every arm (256 dimensions)**\n")
    print("| Model | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run |")
    print("|---|---:|---:|---:|")
    for model, by_width in figures["models"].items():
        whole, reserved = by_width["256"]["whole_corpus"], by_width["256"]["reserved"]
        if whole is not None and reserved is not None:
            print("| %s | %s | %s | %s |" % tuple([model] + [NO_VALUE if row.get("no_query_has_a_value") else points(row["difference_with_those_as_zero"])
                                                               for row in (whole["primary"], whole["guard"], reserved["primary"])]))
    without = "primary_without_the_queries_a_training_passage_holds"
    if any(without in by_width[width] for by_width in figures["models"].values() for width in by_width):
        print("\n**R+T nDCG@10 on the whole corpus without the %d scored queries whose text a training passage holds (A2): difference to eg2-768**\n" % figures["scored_queries_of_R_and_T_whose_text_a_training_passage_holds"])
        only = "primary_of_the_queries_a_training_passage_holds"
        print("| Model | 256: all scored queries (the rule's figure) | 256: without them | 256: those alone | 128: all scored queries | 128: without them | 128: those alone |")
        print("|---|---|---|---|---|---|---|")
        for model, by_width in figures["models"].items():
            if all(by_width[width].get(without) for width in ("256", "128")):
                print("| %s | " % model + " | ".join("" if row is None else difference(row) for width in ("256", "128")
                                                    for row in (by_width[width]["whole_corpus"]["primary"], by_width[width][without], by_width[width].get(only))) + " |")
        some = next(by_width["256"] for by_width in figures["models"].values() if by_width["256"].get(without))
        print("\nWithout them: %s queries with a value in %s clusters%s." % (count(some[without]["queries"]), count(some[without]["clusters"]),
                                                                         "" if not some.get(only) else "; those alone: %s in %s" % (count(some[only]["queries"]), count(some[only]["clusters"]))))
    shares = figures["share_of_relevant_sessions_found"]
    print("\n**Share of a query's relevant sessions that the top ten holds (whole-corpus run, R and T): difference to eg2-768**\n")
    kinds = list(shares)
    print("| Arm | " + " | ".join("%s (%d queries)" % (kind, shares[kind]["queries_with_such_a_session"]) for kind in kinds) + " |")
    print("|---|" + "---|" * len(kinds))
    arms = [arm for arm in shares[kinds[0]] if arm != "queries_with_such_a_session"]
    for arm in arms:
        print("| %s | " % arm + " | ".join(difference(shares[kind][arm]) if arm in shares[kind] else "" for kind in kinds) + " |")
    choice_path = os.path.join(student, "choice.json")
    if os.path.exists(choice_path):
        choice = store.read_json(choice_path)
        print("\n**The recipes**\n")
        print("| Recipe | Eligible | Mean primary difference at 256, whole corpus | The same on the reserved run | Why not |")
        print("|---|---|---:|---:|---|")
        for recipe, verdict in choice["recipes"].items():
            numbers = tuple("" if verdict[key] is None else points(verdict[key]) for key in ("mean_primary", "mean_reserved_primary"))
            print("| %s | %s | %s | %s | %s |" % ((recipe, "yes" if verdict["eligible"] else "no") + numbers + ("; ".join(verdict["why_not"]),)))
        chosen = choice["chosen"]
        print("\nChosen: %s (recorded %s)." % ("none" if chosen is None else "%s, seed %d, delivered directory %s" % (chosen["recipe"], chosen["seed"], chosen["delivered_identity"]), choice["recorded_at"]))
    audit_path = os.path.join(results, "audit-queries.json")
    if os.path.exists(audit_path):
        audit = store.read_json(audit_path)
        print("\n**Training passages that hold the text of a query (A2)**\n")
        print("| Words of the query | Query texts | Texts that a training passage holds | Passages that hold one |")
        print("|---|---:|---:|---:|")
        for name, row in audit["by_words_of_the_query"].items():
            print("| %s | %d | %d | %d |" % (name, row["queries"], row["queries_a_passage_holds"], row["passages_that_hold_one"]))
        print("| all | %d | %d | %d |" % (audit["query_texts"], audit["query_texts_a_passage_holds"], audit["passages_that_hold_one_or_more"]))
        print("\nScored queries whose text a training passage holds: " + ", ".join("%s %d of %d" % (name, audit["scored_queries_a_passage_holds"][name], audit["scored_queries"][name])
                                                                                  for name in audit["scored_queries"]) + ".")


if __name__ == "__main__":
    main()
