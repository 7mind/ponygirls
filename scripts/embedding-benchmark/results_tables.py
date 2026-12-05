#!/usr/bin/env python3
"""Prints the tables of the results document from a run's metrics file (aggregates only), as Markdown. Values are
points of the 0 to 100 scale; a difference is to eg2-768 over the same queries, with its 95 % interval."""

import argparse
import os

import benchmark_eval
import measure
import store

ARM_ORDER = ["eg2-768", "eg2-512", "eg2-256", "eg2-128", "eg2-256>768", "eg2-128>768", "eg2-128>256", "student-768", "student-512", "student-256",
             "student-128", "reference-full", benchmark_eval.RANDOM_ARM, measure.SELF]


def value(row):
    return "%.2f" % (row["mean"] * benchmark_eval.POINTS)


def difference(row):
    return "%+.2f (%+.2f to %+.2f)" % tuple(row[key] * benchmark_eval.POINTS for key in ("difference", "low", "high"))


def two_measures(title, first_name, first, second_name, second):
    """One table of two measures over the arms."""
    print("\n**%s**\n" % title)
    print("| Arm | %s | difference (95 %% interval) | %s | difference (95 %% interval) |" % (first_name, second_name))
    print("|---|---:|---:|---:|---:|")
    for arm in ARM_ORDER:
        if arm in first:
            print("| %s | %s | %s | %s | %s |" % (arm, value(first[arm]), difference(first[arm]), value(second[arm]), difference(second[arm])))
    print("\nQueries: %d for %s, %d for %s." % (first[benchmark_eval.BASELINE]["queries"], first_name, second[benchmark_eval.BASELINE]["queries"], second_name))


def differences(title, columns):
    """One table of the differences of one measure over several sets of queries. `columns`: [(heading, comparisons)]."""
    print("\n**%s**\n" % title)
    print("| Arm | " + " | ".join("%s (%d)" % (heading, comparisons[benchmark_eval.BASELINE]["queries"]) for heading, comparisons in columns) + " |")
    print("|---|" + "---:|" * len(columns))
    print("| eg2-768, value | " + " | ".join(value(comparisons[benchmark_eval.BASELINE]) for _, comparisons in columns) + " |")
    for arm in ARM_ORDER[1:]:
        if arm in columns[0][1]:
            print("| %s | " % arm + " | ".join(difference(comparisons[arm]) for _, comparisons in columns) + " |")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--file", required=True, help="the metrics file below the run's results, e.g. metrics.json")
    arguments = parser.parse_args()
    result = store.read_json(os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run, "results", arguments.file))
    slices = result["slices"]
    print("| Slice | Queries of the slice | Left out: fewer than %d candidates | Left out: an ungraded pair | Scored | Without nDCG | Without recall | Places in top lists | Pairs | Ungraded pairs |" % benchmark_eval.MIN_CANDIDATES)
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for name, counts in result["counts"].items():
        part = slices[name]["all"]
        print("| %s | %d | %d | %d | %d | %d | %d | %d | %d | %d |" % (name, counts["queries_in_the_slice"], counts["left_out_for_fewer_than_%d_candidates" % benchmark_eval.MIN_CANDIDATES],
                                                                      counts["left_out_for_an_ungraded_pair"], part["queries"], part["ndcg_queries_without_a_value"],
                                                                      part["recall_queries_without_a_value"], counts["places_in_top_lists"], counts["pairs"], counts["pairs_ungraded"]))
    if "R+T" in slices:
        both = slices["R+T"]["all"]
        two_measures("Primary: slices R and T together, graded", "nDCG@10", both["ndcg"], "recall@10", both["recall"])
    if "S" in slices:
        two_measures("Confirming: slice S, without labels (%d queries)" % slices["S"]["queries"], "recall@10 of the target", slices["S"]["recall"], "MRR@10", slices["S"]["mrr"])
    if "H" in slices:
        two_measures("Guard: slice H, graded", "nDCG@10", slices["H"]["all"]["ndcg"], "recall@10", slices["H"]["all"]["recall"])
    if "R+T" in slices:
        differences("nDCG@10 by slice and by the mode of the call: difference to eg2-768 (number of queries in the heading)",
                    [("R", slices["R"]["all"]["ndcg"]), ("T", slices["T"]["all"]["ndcg"]),
                     ("R+T, call semantic or hybrid", slices["R+T"]["call semantic or hybrid"]["ndcg"]),
                     ("R+T, mode named semantic or hybrid", slices["R+T"]["call named semantic or hybrid"]["ndcg"])])
        differences("recall@10 by slice and by the mode of the call: difference to eg2-768 (number of queries in the heading)",
                    [("R", slices["R"]["all"]["recall"]), ("T", slices["T"]["all"]["recall"]),
                     ("R+T, call semantic or hybrid", slices["R+T"]["call semantic or hybrid"]["recall"]),
                     ("R+T, mode named semantic or hybrid", slices["R+T"]["call named semantic or hybrid"]["recall"])])
        print("\n**An arm against another arm than eg2-768: difference (95 % interval), queries**\n")
        print("| Comparison | R+T nDCG@10 | R+T recall@10 | S recall@10 of the target | S MRR@10 |\n|---|---:|---:|---:|---:|")
        for name in both["ndcg_direct"]:
            cells = [both["ndcg_direct"][name], both["recall_direct"][name], slices["S"]["recall_direct"][name], slices["S"]["mrr_direct"][name]]
            print("| %s | " % name + " | ".join("%s, %d" % (difference(cell), cell["queries"]) for cell in cells) + " |")
        differences("The same primary measure with the queries without a value counted as 0 for every arm",
                    [("R+T nDCG@10", both["ndcg_with_zero"]), ("R+T recall@10", both["recall_with_zero"]), ("H nDCG@10", slices["H"]["all"]["ndcg_with_zero"])])
    print("\n**Share of the eg2-768 top 10 that an arm keeps**\n")
    names = [name for name in ("R", "T", "S", "H") if name in slices]
    print("| Arm | " + " | ".join(names) + " |\n|---|" + "---:|" * len(names))
    kept = {name: (slices[name] if name == "S" else slices[name]["all"])["kept_share_of_the_baseline_top"] for name in names}
    for arm in ARM_ORDER[1:-1]:
        if arm in kept[names[0]]:
            print("| %s | " % arm + " | ".join("%.3f" % kept[name][arm] for name in names) + " |")
    print("\n**eg2-768 top pieces that hold the query's text**\n")
    for name in ("R", "T"):
        if name in slices:
            for kind, literal in slices[name]["all"]["baseline_top_pieces_that_hold_the_query"].items():
                print("- %s, %s: %d pieces, in the lists of %d of %d queries." % (name, kind, literal["pieces"], literal["queries_with_one_or_more"], slices[name]["all"]["queries"]))
    if "rule" in result:
        print("\n**The rule**\n")
        print("| Arm (cheapest first) | Primary (R+T nDCG@10) | Confirming (S recall@10) | Guard (H nDCG@10) |\n|---|---|---|---|")
        for family in ("widths", "two_stage"):
            for arm, verdict in result["rule"][family]["verdicts"].items():
                print("| %s | %s | %s | %s |" % (arm, *("holds" if verdict[key] else "fails" for key in ("primary", "confirming", "guard"))))
        for family, label in (("widths", "widths"), ("two_stage", "two-stage arms")):
            outcome = result["rule"][family]
            print("\nAmong the %s the rule yields: %s. Primary and confirming disagree for: %s." % (label, outcome["yields"] or "nothing", ", ".join(outcome["disagree"]) or "no arm"))


if __name__ == "__main__":
    main()
