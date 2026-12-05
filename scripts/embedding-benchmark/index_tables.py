#!/usr/bin/env python3
"""Prints the tables of the index benchmark's document from <data-dir>/index/<name>/metrics.json (aggregates only),
as Markdown. Values are points of the 0 to 100 scale; times are given as ratios, never in milliseconds."""

import argparse
import os

import index_rules
import store

ARMS = list(index_rules.ARMS)
BASE = "%s/a" % index_rules.BASELINE
CONTROL = "%s/b" % index_rules.BASELINE


def value(row):
    return "%.2f" % (100 * row["mean"])


def difference(row):
    return "%+.2f (%+.2f to %+.2f)" % tuple(100 * row[key] for key in ("difference", "low", "high"))


def quality(title, part):
    print("\n**%s**\n" % title)
    print("| Arm | agreement@10 with exact | difference to ann768 (95 % interval) | queries with the exact top 10 | queries with none of it | "
          "S: recall@10 of the target | difference to ann768 (95 % interval) |\n|---|---:|---:|---:|---:|---:|---:|")
    for arm in ARMS:
        print("| %s | %s | %s | %d | %d | %s | %s |" % (arm, value(part["agreement"][arm]), difference(part["agreement"][arm]), part["queries_with_the_exact_top_10"][arm],
                                                       part["queries_without_any_exact_piece"][arm], value(part["recall_of_the_target"][arm]),
                                                       difference(part["recall_of_the_target"][arm])))
    print("\nQueries: %d for agreement, %d for the recall of slice S. The baseline asked twice gave the same answer for %d of %d."
          % (part["queries"], part["synthetic_queries"], part["baseline_asked_twice_answers_the_same"], part["queries"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--name", required=True)
    arguments = parser.parse_args()
    result = store.read_json(os.path.join(store.require_data_dir(arguments.data_dir), "index", arguments.name, "metrics.json"))
    production = result["production"]
    quality("Production's settings: window %d" % result["window"], production)
    print("\n**agreement@10 by slice (mean, points)**\n\n| Slice | Queries | " + " | ".join(ARMS) + " |\n|---|---:|" + "---:|" * len(ARMS))
    for name, part in production["agreement_by_slice"].items():
        print("| %s | %d | " % (name, part["queries"]) + " | ".join("%.2f" % (100 * part[arm]) for arm in ARMS) + " |")
    print("\n**The indexes**\n\n| Arm | Size | Ratio to ann768 | Build time, ratio to ann768 |\n|---|---:|---:|---:|")
    for arm in ARMS:
        one = result["indexes"][arm]
        print("| %s | %.2f GiB | %.3f | %.3f |" % (arm, one["bytes"] / 2 ** 30, one["size_ratio"], one["build_time_ratio"]))
    print("\nThe table with its out-of-line vectors: %.2f GiB." % (result["build"]["table_bytes"] / 2 ** 30))
    rounds = result["rounds"]
    timing, blocks = rounds["timing"], rounds["buffers"]
    print("\n**Cost of a query at production's settings**\n")
    print("| Slot | Blocks of the candidate statement | Blocks of the whole statement | Time per round, ratio to ann768: median (lowest to highest of %d rounds) | "
          "Median over queries, ratio | 95th percentile over queries, ratio |\n|---|---:|---:|---:|---:|---:|" % rounds["timed"])
    for slot in (BASE, "ann256/a", "ann128/a", CONTROL):
        label = slot[:-2] if slot != CONTROL else "ann768 again (control)"
        print("| %s | %.0f | %.0f | %.3f (%.3f to %.3f) | %.3f | %.3f |" % (
            label, blocks[slot]["candidate_statement_blocks"], blocks[slot]["whole_statement_blocks"], timing[slot]["ratio_median"], timing[slot]["ratio_low"],
            timing[slot]["ratio_high"], timing[slot]["median_ms"] / timing[BASE]["median_ms"], timing[slot]["p95_ms"] / timing[BASE]["p95_ms"]))
    statements = sum(one["statements"] for one in blocks.values())
    print("\nOf %d timed statements, %d read a block from outside shared buffers and %d ran without an index scan. Load average of the host at the rounds' ends: %s."
          % (statements, sum(one["statements_that_read_a_block"] for one in blocks.values()), sum(one["statements_without_an_index_scan"] for one in blocks.values()),
             ", ".join("%.0f" % after for _, after in rounds["load_averages"])))
    for window, part in result["other_windows"].items():
        quality("Sensitivity: window %s" % window, part)
        print("\nBlocks of the candidate statement and of the whole statement: " +
              "; ".join("%s %.0f and %.0f" % (arm, part["buffers"]["%s/a" % arm]["candidate_statement_blocks"], part["buffers"]["%s/a" % arm]["whole_statement_blocks"]) for arm in ARMS) + ".")
    for setting, part in result["diagnostic_ef_search"].items():
        quality("Outside the method: hnsw.ef_search = %s, window %d" % (setting, result["window"]), part)
    if "rule" in result:
        print("\n**The rule**\n\n| Arm | agreement@10 within the bounds | S recall@10 within the bounds |\n|---|---|---|")
        for arm, verdict in result["rule"]["verdicts"].items():
            print("| %s | %s | %s |" % (arm, "holds" if verdict["agreement"] else "fails", "holds" if verdict["recall"] else "fails"))
        print("\nThe rule yields: %s." % (result["rule"]["yields"] or "nothing"))
    if "stored_forms" in result:
        print("\n**The stored forms, one column, all pieces**\n\n| Form | Rows | Total size | Table | Out-of-line store with its index | Storage mode |\n|---|---:|---:|---:|---:|---|")
        modes = {"p": "plain", "e": "external", "x": "extended", "m": "main"}
        for form, one in result["stored_forms"].items():
            print("| %s | %d | %.2f GiB | %.2f GiB | %.2f GiB | %s |" % (form, one["rows"], one["total_bytes"] / 2 ** 30, one["heap_bytes"] / 2 ** 30,
                                                                       one["toast_bytes_with_its_index"] / 2 ** 30, modes[one["attstorage"]]))


if __name__ == "__main__":
    main()
