#!/usr/bin/env python3
"""Prints the tables of a comparison of model-server arms from a measured run (aggregates only), as Markdown: each
arm of --arms against the arm --reference, by the comparisons measure.py made of them (its table DIRECT: the paired
bootstrap and seed of every other comparison) and the rule's conditions (benchmark_eval.within_bounds, guard_holds).
Nothing is measured here but two label-free counts that the report of a runtime comparison gives beside the rule:

- per slice, for how many scored queries an arm's top list holds the same units as the reference arm's (the same
  set; the same order), and the mean share of the reference's list it keeps (benchmark_eval.kept_share);
- with --vectors (needs numpy), for the query tables embedded by two servers, the cosine of each query's two vectors
  (4-byte floats as the servers returned them, computed in double precision): the smallest, the first percentile
  (numpy's, linear between the two nearest) and the median.

--beside names a run whose value of the baseline arm is printed beside this run's, to show what a larger pool moved.
"""

import argparse
import os

import benchmark_eval
import measure
import store

POINTS = benchmark_eval.POINTS
SLICES = ("R", "T", "S", "H")
QUERY_TABLES = ("R", "T", "H", "S")


def value(row):
    return "%.2f" % (row["mean"] * POINTS)


def difference(row):
    return "%+.2f (%+.2f to %+.2f)" % tuple(row[key] * POINTS for key in ("difference", "low", "high"))


def holds(flag):
    return "holds" if flag else "fails"


def overlap(run, name, reference, arm):
    """(scored queries, with the same set, with the same order, mean kept share) of an arm's top lists against the
    reference arm's, for one slice."""
    tops = measure.rankings_of(run, name)
    same_set = same_order = 0
    shares = []
    for query, first in tops[reference].items():
        first_units, second_units = [place for place, _, _ in first], [place for place, _, _ in tops[arm][query]]
        same_set += set(first_units) == set(second_units)
        same_order += first_units == second_units
        share = benchmark_eval.kept_share(first_units, second_units)
        if share is not None:
            shares.append(share)
    return len(tops[reference]), same_set, same_order, sum(shares) / len(shares)


def cosine_lines(run, pairs):
    import numpy
    print("\n**The queries' vectors: cosine of one query's two vectors**\n")
    print("| Compared | Queries | Smallest | First percentile | Median | Identical vectors |\n|---|---:|---:|---:|---:|---:|")
    for first, second in pairs:
        cosines, identical = [], 0
        for table in QUERY_TABLES:
            left, right = (numpy.load(os.path.join(run, "vectors", model, "queries", table + ".f32.npy")).astype(numpy.float64) for model in (first, second))
            if left.shape != right.shape:
                raise SystemExit("refused: the two tables of %s have other shapes" % table)
            cosines.append((left * right).sum(axis=1) / (numpy.linalg.norm(left, axis=1) * numpy.linalg.norm(right, axis=1)))
            identical += int((left == right).all(axis=1).sum())
        cosines = numpy.concatenate(cosines)
        print("| %s against %s | %d | %s | %s | %s | %d |" % (first, second, len(cosines), *("1 - %.1e" % (1 - figure) for figure in (
            cosines.min(), numpy.percentile(cosines, 1), numpy.median(cosines))), identical))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--file", required=True, help="the metrics file below the run's results, e.g. metrics.json")
    parser.add_argument("--reference", required=True, help="the arm the others are compared with, e.g. vllm032-full")
    parser.add_argument("--arms", required=True, help="comma-separated arms, each in measure.DIRECT with --reference")
    parser.add_argument("--beside", required=True, help="a run whose value of the baseline arm is printed beside this run's")
    parser.add_argument("--vectors", required=True, help="comma-separated pairs a:b of names the vectors are kept under, or `none`")
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", arguments.run)
    result = store.read_json(os.path.join(run, "results", arguments.file))
    slices = result["slices"]
    arms = arguments.arms.split(",")
    measures = [("Primary: R+T nDCG@10", slices["R+T"]["all"], "ndcg", benchmark_eval.within_bounds),
                ("Confirming: S recall@10 of the target", slices["S"], "recall", benchmark_eval.within_bounds),
                ("Guard: H nDCG@10", slices["H"]["all"], "ndcg", benchmark_eval.guard_holds)]
    beside = [("R+T recall@10", slices["R+T"]["all"], "recall"), ("S MRR@10", slices["S"], "mrr"), ("H recall@10", slices["H"]["all"], "recall")]
    print("**Counts**\n")
    print("| Slice | Queries of the slice | Scored | Left out: an ungraded pair | Places in top lists | Pairs | Ungraded pairs |\n|---|---:|---:|---:|---:|---:|---:|")
    for name, counts in result["counts"].items():
        print("| %s | %d | %d | %d | %d | %d | %d |" % (name, counts["queries_in_the_slice"], slices[name]["all"]["queries"], counts["left_out_for_an_ungraded_pair"],
                                                    counts["places_in_top_lists"], counts["pairs"], counts["pairs_ungraded"]))
    print("\n**Each arm against %s (difference with its 95 %% interval; the rule's condition)**\n" % arguments.reference)
    print("| Arm | " + " | ".join(title for title, _, _, _ in measures) + " | The rule |\n|---|" + "---|" * (len(measures) + 1))
    for arm in arms:
        name = "%s against %s" % (arm, arguments.reference)
        rows = [part[measure_name + "_direct"][name] for _, part, measure_name, _ in measures]
        verdicts = [condition(row) for row, (_, _, _, condition) in zip(rows, measures)]
        print("| %s | " % arm + " | ".join("%s, %d queries: %s" % (difference(row), row["queries"], holds(flag)) for row, flag in zip(rows, verdicts))
              + " | %s |" % ("the comparison holds" if all(verdicts) else "the comparison does not hold"))
    print("\n**The same arms on the measures the rule does not read**\n")
    print("| Arm | " + " | ".join(title for title, _, _ in beside) + " |\n|---|" + "---|" * len(beside))
    for arm in arms:
        name = "%s against %s" % (arm, arguments.reference)
        print("| %s | " % arm + " | ".join("%s, %d queries" % (difference(part[measure_name + "_direct"][name]), part[measure_name + "_direct"][name]["queries"]) for _, part, measure_name in beside) + " |")
    print("\n**Values, and %s against %s**\n" % (arguments.reference, benchmark_eval.BASELINE))
    other = store.read_json(os.path.join(data, "runs", arguments.beside, "results", "metrics.json"))["slices"]
    other_measures = [other["R+T"]["all"]["ndcg"], other["S"]["recall"], other["H"]["all"]["ndcg"]]
    print("| Arm | " + " | ".join(title for title, _, _, _ in measures) + " |\n|---|" + "---|" * len(measures))
    print("| %s in the run %s | " % (benchmark_eval.BASELINE, arguments.beside) + " | ".join(value(part[benchmark_eval.BASELINE]) for part in other_measures) + " |")
    print("| %s in this run | " % benchmark_eval.BASELINE + " | ".join(value(part[measure_name][benchmark_eval.BASELINE]) for _, part, measure_name, _ in measures) + " |")
    for arm in [arguments.reference] + arms:
        print("| %s | " % arm + " | ".join(value(part[measure_name][arm]) for _, part, measure_name, _ in measures) + " |")
    print("| %s against %s | " % (arguments.reference, benchmark_eval.BASELINE)
          + " | ".join("%s, %d queries" % (difference(part[measure_name][arguments.reference]), part[measure_name][arguments.reference]["queries"]) for _, part, measure_name, _ in measures) + " |")
    print("\n**Top lists against those of %s: queries with the same ten units, with the same order, and the mean share kept**\n" % arguments.reference)
    print("| Arm | " + " | ".join(SLICES) + " |\n|---|" + "---|" * len(SLICES))
    for arm in arms + [benchmark_eval.BASELINE]:
        cells = []
        for name in SLICES:
            queries, same_set, same_order, share = overlap(run, name, arguments.reference, arm)
            cells.append("%d and %d of %d; %.4f" % (same_set, same_order, queries, share))
        print("| %s | " % arm + " | ".join(cells) + " |")
    if arguments.vectors != "none":
        cosine_lines(run, [pair.split(":") for pair in arguments.vectors.split(",")])


if __name__ == "__main__":
    main()
