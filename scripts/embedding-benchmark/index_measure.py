#!/usr/bin/env python3
"""Measures the index benchmark (unit B2) from what index_bench.py wrote under <data-dir>/index/<name>/ and writes
metrics.json there (aggregates only; also printed).

1. agreement@10 with the exact ranking, per arm, and its paired difference to ann768 (B1's bootstrap);
2. slice S: recall@10 of the target group through each arm, and its paired difference to ann768;
3. the indexes' sizes and build times as ratios to ann768's;
4. per arm the buffers of the candidate statement and of the whole statement, and the timing of the rounds after
   the warm-up, with the control (ann768's second slot against its first);
5. agreement and buffers at the other candidate windows;
and what the rule yields. Checks: ann768 asked twice answers the same; where an answers file with index scans off
exists, its answer is the reference's.
"""

import argparse
import json
import os

import benchmark_eval
import index_rules
import store

SLOT_A = {arm: "%s/a" % arm for arm in index_rules.ARMS}
CONTROL = "%s/b" % index_rules.BASELINE


def mean(values):
    return sum(values) / len(values)


def compare(per_arm):
    """{arm: comparison with the baseline} over the same queries; each value list is in the queries' order."""
    return {arm: benchmark_eval.paired_bootstrap(values, per_arm[index_rules.BASELINE], benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)
            for arm, values in per_arm.items()}


def window_answers(directory, window, groups, targets, slices, suffix=""):
    """The label-free measures of one candidate window. `slices`: {qid: slice}. `suffix` names an answers file of
    the window asked under other settings (the diagnostic)."""
    lines = store.read_lines(os.path.join(directory, "answers-%d%s.jsonl" % (window, suffix)))
    agreement = {arm: [index_rules.agreement(line["reference"], line[SLOT_A[arm]]["pieces"]) for line in lines] for arm in index_rules.ARMS}
    synthetic = [line for line in lines if line["qid"] in targets]
    found = {arm: [0.0 if benchmark_eval.target_rank([groups[place] for place in line[SLOT_A[arm]]["sessions"]], targets[line["qid"]]) is None else 1.0
                   for line in synthetic] for arm in index_rules.ARMS}
    by_slice = {}
    for name in sorted(set(slices.values())):
        members = [index for index, line in enumerate(lines) if slices[line["qid"]] == name]
        by_slice[name] = dict({arm: mean([values[index] for index in members]) for arm, values in agreement.items()}, queries=len(members))
    out = {"queries": len(lines), "agreement": compare(agreement), "agreement_by_slice": by_slice,
           "queries_without_any_exact_piece": {arm: sum(1 for value in values if value == 0.0) for arm, values in agreement.items()},
           "queries_with_the_exact_top_10": {arm: sum(1 for value in values if value == 1.0) for arm, values in agreement.items()},
           "queries_with_fewer_candidates_than_the_window": {arm: sum(1 for line in lines if line[SLOT_A[arm]]["candidates"] < window) for arm in index_rules.ARMS},
           "baseline_asked_twice_answers_the_same": sum(1 for line in lines if line[SLOT_A[index_rules.BASELINE]] == line[CONTROL]),
           "sessions_in_a_top_10": {arm: mean([len(line[SLOT_A[arm]]["sessions"]) for line in lines]) for arm in index_rules.ARMS}}
    if synthetic:
        out["synthetic_queries"] = len(synthetic)
        out["recall_of_the_target"] = compare(found)
    return out


def buffers(rounds):
    """Per slot the mean buffers of a query, from the first round given (buffers do not depend on the round), and
    how many statements read a block from outside shared buffers or did not use an index scan, over all rounds."""
    out = {}
    for slot, figures in rounds[0]["slots"].items():
        everything = [figure for one in rounds for figure in one["slots"][slot]]
        out[slot] = {"candidate_statement_blocks": mean([figure["candidate_hit"] + figure["candidate_read"] for figure in figures]),
                     "whole_statement_blocks": mean([figure["hit"] + figure["read"] for figure in figures]),
                     "statements": len(everything), "statements_that_read_a_block": sum(1 for figure in everything if figure["read"] > 0),
                     "statements_without_an_index_scan": sum(1 for figure in everything if not figure["index_scan"])}
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True, help="the run whose sessions and queries the set was prepared from")
    parser.add_argument("--name", required=True)
    parser.add_argument("--rounds-label", required=True, help="the label of the timed rounds")
    parser.add_argument("--other-windows", required=True, help="comma-separated candidate windows of the sensitivity, or none")
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    directory = os.path.join(data, "index", arguments.name)
    groups = [session["group"] for session in store.read_lines(os.path.join(data, "runs", arguments.run, "chronicle", "sessions.jsonl"))]
    queries = store.read_lines(os.path.join(directory, "queries.jsonl"))
    targets = {query["qid"]: query["target_group"] for query in queries if query["slice"] == "S"}
    slices = {query["qid"]: query["slice"] for query in queries}
    result = {"name": arguments.name, "window": index_rules.WINDOW, "settings": list(index_rules.SETTINGS), "loaded": store.read_json(os.path.join(directory, "loaded.json")),
              "production": window_answers(directory, index_rules.WINDOW, groups, targets, slices)}
    off = os.path.join(directory, "answers-%d-indexes-off.jsonl" % index_rules.WINDOW)
    if os.path.exists(off):
        lines = store.read_lines(off)
        result["with_index_scans_off_the_answer_is_the_reference"] = {"queries": len(lines), "equal": sum(1 for line in lines if line[SLOT_A[index_rules.BASELINE]]["pieces"] == line["reference"])}

    build = store.read_json(os.path.join(directory, "build.json"))
    base = build["indexes"][index_rules.BASELINE]
    result["indexes"] = {arm: {"bytes": one["bytes"], "size_ratio": one["bytes"] / base["bytes"], "build_time_ratio": one["build_seconds"] / base["build_seconds"],
                               "build_seconds": one["build_seconds"], "load_average_at_its_end": one["load_average"]} for arm, one in build["indexes"].items()}
    result["build"] = {"workers": build["workers"], "table_bytes": build["table_bytes"]}

    timed = store.read_lines(os.path.join(directory, "rounds-%s.jsonl" % arguments.rounds_label))
    after_warm_up = timed[1:]
    result["rounds"] = {"timed": len(after_warm_up), "load_averages": [[one["load_average_before"], one["load_average_after"]] for one in timed],
                        "seconds": [one["seconds"] for one in timed], "buffers": buffers(timed)}
    if after_warm_up:
        result["rounds"]["timing"] = index_rules.timing_summary([{slot: [figure["ms"] for figure in figures] for slot, figures in one["slots"].items()} for one in after_warm_up])
    result["other_windows"] = {}
    if arguments.other_windows != "none":
        for window in (int(text) for text in arguments.other_windows.split(",")):
            result["other_windows"][str(window)] = dict(window_answers(directory, window, groups, targets, slices),
                                                        buffers=buffers(store.read_lines(os.path.join(directory, "rounds-window-%d.jsonl" % window))))
    # Outside the method: the same window asked with other values of hnsw.ef_search, where such answers exist.
    result["diagnostic_ef_search"] = {}
    for file_name in sorted(os.listdir(directory)):
        prefix = "answers-%d-ef-search-" % index_rules.WINDOW
        if file_name.startswith(prefix):
            value = file_name[len(prefix):-len(".jsonl")]
            result["diagnostic_ef_search"][value] = window_answers(directory, index_rules.WINDOW, groups, targets, slices, "-ef-search-" + value)
    if "recall_of_the_target" in result["production"]:
        result["rule"] = index_rules.rule(result["production"]["agreement"], result["production"]["recall_of_the_target"])
    sizes = os.path.join(directory, "sizes.json")
    if os.path.exists(sizes):
        result["stored_forms"] = store.read_json(sizes)
    store.write_json(os.path.join(directory, "metrics.json"), result)
    print(json.dumps(result, indent=1))


if __name__ == "__main__":
    main()
