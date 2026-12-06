#!/usr/bin/env python3
"""Measures a run: per slice and arm the measures of the method with the paired bootstrap of each arm's difference
to the baseline, the controls, and what the rule yields. Writes <data-dir>/runs/<run>/results/metrics.json
(aggregates only; also printed) and results/per-query.jsonl (private).

Graded slices (R, T, H; "R+T" is the two together): nDCG@10 and recall@10 over the graded pool
(benchmark_eval.ndcg, .recall). A query with an ungraded pair in any ranking's top list is left out for all arms.
A query whose pool has nothing above grade 0 has no nDCG, one whose pool has nothing of grade 2 or 3 no recall: such
queries are left out of that measure for all arms and counted ("…_with_zero" gives the same figure with them counted
as 0 for every arm). The ideal ranking of a query is its whole pool, the control's pieces included
(benchmark_eval.pool_grades). When more than MAX_UNGRADED_SHARE of the pairs (each counted once) are ungraded,
nothing is reported. A run whose exports are not those the store of grades is bound to is refused.

Slice S: recall@10 of the target group and MRR@10, without labels.

Controls: the random ranking as an arm; the baseline against itself; for R and T how many of the baseline's top
pieces hold the query's text (character for character, and with case and white space folded); the share of the
baseline's top 10 that each arm keeps. DIRECT gives an arm's difference to another arm than the baseline.
"""

import argparse
import json
import os
import sys

import benchmark_eval
import store

GRADED = ("R", "T", "H")
SELF = "baseline against itself"
WIDTH_ORDER = ["eg2-128", "eg2-256", "eg2-512"]
TWO_STAGE_ORDER = ["eg2-128>256", "eg2-128>768", "eg2-256>768"]
EMBEDDING_MODES = ("semantic", "hybrid")
# Arms also compared with another arm than the baseline: a two-stage arm with the arm of its second stage; and, for
# the comparison of two runtimes of the model server, the arms whose queries a second start or another runtime
# embedded with the arm of the first runtime's first start (vectors of embed_server.py, ranked with --arms full).
DIRECT = {"eg2-128>256": "eg2-256", "vllm032-again-full": "vllm032-full", "vllm034q-full": "vllm032-full"}


def rankings_of(run, name):
    """{arm: {query id: top list}} of a slice, from the ranking files that exist."""
    directory = os.path.join(run, "rankings", name)
    arms = {}
    for file_name in sorted(os.listdir(directory)):
        arm = file_name[:-len(".jsonl")].replace("-then-", ">")
        arms[arm] = {line["id"]: line["top"] for line in store.read_lines(os.path.join(directory, file_name))}
    return arms


def compare(values, baseline, queries):
    """The bootstrap comparison of an arm with the baseline over `queries` (ids with a value under both)."""
    return benchmark_eval.paired_bootstrap([values[query] for query in queries], [baseline[query] for query in queries],
                                           benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)


def direct(per_arm, queries):
    """{"arm against other": comparison} for the pairs of DIRECT, over the queries with a value."""
    out = {}
    for arm, other in DIRECT.items():
        if arm in per_arm and other in per_arm:
            chosen = [query for query in queries if per_arm[other][query] is not None]
            if chosen:
                out["%s against %s" % (arm, other)] = compare(per_arm[arm], per_arm[other], chosen)
    return out


def comparisons(per_arm, queries, with_zero):
    """{arm: comparison} of one measure. `per_arm`: {arm: {query: value or None}}. Queries whose value is None (the
    same queries for every arm of a graded measure) are left out, or counted as 0 with `with_zero`."""
    baseline = per_arm[benchmark_eval.BASELINE]
    if with_zero:
        filled = {arm: {query: (values[query] if values[query] is not None else 0.0) for query in queries} for arm, values in per_arm.items()}
        chosen = list(queries)
    else:
        filled = per_arm
        chosen = [query for query in queries if baseline[query] is not None]
    if not chosen:
        return {}
    out = {arm: compare(values, filled[benchmark_eval.BASELINE], chosen) for arm, values in filled.items()}
    out[SELF] = compare(filled[benchmark_eval.BASELINE], filled[benchmark_eval.BASELINE], chosen)
    return out


def graded_slice(run, name, grades):
    """Per-query values of a graded slice: {"queries": [...], "left_out": {...}, "ndcg": {arm: {q: v}}, "recall": …,
    "kept": …, "literal": …}."""
    table = store.read_lines(os.path.join(run, "queries", name + ".jsonl"))
    scored = [query for query in table if query["scored"]]
    arms = rankings_of(run, name)
    pool = {}
    for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl")):
        pool[(pair["query_id"], pair["piece"])] = pair
    slots = []
    usable, ungraded_queries = [], 0
    ndcg, recall, kept = ({arm: {} for arm in arms} for _ in range(3))
    literal = {}
    for query in scored:
        query_id = query["id"]
        graded, complete = {}, True
        for arm, tops in arms.items():
            graded[arm] = []
            for place, piece, _ in tops[query_id]:
                grade = grades.get((query_id, pool[(query_id, piece)]["piece_id"]))
                slots.append(((query_id, piece), grade))
                if grade is None:
                    complete = False
                graded[arm].append((place, grade))
        if not complete:
            ungraded_queries += 1
            continue
        usable.append(query)
        pool_grades = benchmark_eval.pool_grades(graded)
        reference = [place for place, _, _ in arms[benchmark_eval.BASELINE][query_id]]
        for arm, units in graded.items():
            ndcg[arm][query_id] = benchmark_eval.ndcg([grade for _, grade in units], pool_grades)
            recall[arm][query_id] = benchmark_eval.recall([grade for _, grade in units], pool_grades)
            kept[arm][query_id] = benchmark_eval.kept_share(reference, [place for place, _ in units])
        passages = [pool[(query_id, piece)]["passage"] for _, piece, _ in arms[benchmark_eval.BASELINE][query_id]]
        literal[query_id] = (sum(1 for passage in passages if benchmark_eval.holds_exactly(passage, query["text"])),
                             sum(1 for passage in passages if benchmark_eval.holds_folded(passage, query["text"])))
    pairs, ungraded_pairs = benchmark_eval.pair_counts(slots)
    return {"table": table, "usable": usable, "ndcg": ndcg, "recall": recall, "kept": kept, "literal": literal,
            "counts": {"queries_in_the_slice": len(table), "left_out_for_fewer_than_%d_candidates" % benchmark_eval.MIN_CANDIDATES: len(table) - len(scored),
                       "left_out_for_an_ungraded_pair": ungraded_queries, "places_in_top_lists": len(slots), "pairs": pairs, "pairs_ungraded": ungraded_pairs}}


def report_graded(parts, selection):
    """The aggregates of one or more graded slices together, over the queries `selection` admits."""
    queries = [query["id"] for part in parts for query in part["usable"] if selection(query)]
    out = {"queries": len(queries)}
    if not queries:
        return out
    for measure in ("ndcg", "recall"):
        per_arm = {}
        for part in parts:
            for arm, values in part[measure].items():
                per_arm.setdefault(arm, {}).update(values)
        out[measure] = comparisons(per_arm, queries, False)
        out[measure + "_with_zero"] = comparisons(per_arm, queries, True)
        out[measure + "_direct"] = direct(per_arm, queries)
        out[measure + "_queries_without_a_value"] = sum(1 for query in queries if per_arm[benchmark_eval.BASELINE][query] is None)
    kept = {}
    for part in parts:
        for arm, values in part["kept"].items():
            kept.setdefault(arm, {}).update(values)
    out["kept_share_of_the_baseline_top"] = {arm: sum(values[query] for query in queries if values[query] is not None) / max(1, sum(1 for query in queries if values[query] is not None))
                                              for arm, values in kept.items()}
    literal = {}
    for part in parts:
        literal.update(part["literal"])
    out["baseline_top_pieces_that_hold_the_query"] = {
        kind: {"pieces": sum(literal[query][index] for query in queries), "queries_with_one_or_more": sum(1 for query in queries if literal[query][index] > 0)}
        for index, kind in enumerate(("character for character", "case and white space folded"))}
    return out


def synthetic_slice(run):
    table = store.read_lines(os.path.join(run, "queries", "S.jsonl"))
    group = [session["group"] for session in store.read_lines(os.path.join(run, "chronicle", "sessions.jsonl"))]
    arms = rankings_of(run, "S")
    found, reciprocal, kept = ({arm: {} for arm in arms} for _ in range(3))
    for query in table:
        reference = [place for place, _, _ in arms[benchmark_eval.BASELINE][query["id"]]]
        for arm, tops in arms.items():
            places = [place for place, _, _ in tops[query["id"]]]
            rank = benchmark_eval.target_rank([group[place] for place in places], query["target_group"])
            found[arm][query["id"]] = 0.0 if rank is None else 1.0
            reciprocal[arm][query["id"]] = 0.0 if rank is None else 1.0 / rank
            kept[arm][query["id"]] = benchmark_eval.kept_share(reference, places)
    queries = [query["id"] for query in table]
    return {"queries": len(queries), "recall": comparisons(found, queries, False), "mrr": comparisons(reciprocal, queries, False),
            "recall_direct": direct(found, queries), "mrr_direct": direct(reciprocal, queries),
            "kept_share_of_the_baseline_top": {arm: sum(values.values()) / len(values) if values else None for arm, values in kept.items()}}, found, reciprocal


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--slices", required=True, help="comma-separated, of R,T,H,S")
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    run = os.path.join(data, "runs", store.run_name(arguments.run))
    slices = arguments.slices.split(",")
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    if store.read_json(os.path.join(run, "prepare.json"))["exports"] != store.read_json(os.path.join(data, "judge", "exports.json")):
        sys.exit("refused: the store of grades was made on other exports than this run's")
    grades = {(line["query_id"], line["piece_id"]): line["grade"] for line in store.read_lines(os.path.join(data, "judge", "grades.jsonl")) if line["prompt"] == prompt}
    result = {"run": arguments.run, "baseline": benchmark_eval.BASELINE, "judge_prompt": prompt, "bootstrap": {"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED},
              "slices": {}, "counts": {}}
    parts, per_query = {}, []
    for name in slices:
        if name in GRADED:
            parts[name] = graded_slice(run, name, grades)
            result["counts"][name] = parts[name]["counts"]
    pairs = sum(part["counts"]["pairs"] for part in parts.values())
    ungraded = sum(part["counts"]["pairs_ungraded"] for part in parts.values())
    result["ungraded_share_of_pairs"] = ungraded / pairs if pairs else 0.0
    if benchmark_eval.too_many_ungraded(pairs, ungraded):
        sys.exit("nothing is reported: %d of %d pairs have no grade, above the bound" % (ungraded, pairs))
    selections = {"all": lambda query: True, "call semantic or hybrid": lambda query: query["mode"] in EMBEDDING_MODES,
                  "call named semantic or hybrid": lambda query: query["mode"] in EMBEDDING_MODES and query["mode_named"]}
    groups = {name: [parts[name]] for name in parts}
    if "R" in parts and "T" in parts:
        groups["R+T"] = [parts["R"], parts["T"]]
    for name, members in groups.items():
        result["slices"][name] = {label: report_graded(members, selection) for label, selection in selections.items()}
    for name, part in parts.items():
        for query in part["usable"]:
            per_query.append({"slice": name, "id": query["id"], "ndcg": {arm: values[query["id"]] for arm, values in part["ndcg"].items()},
                              "recall": {arm: values[query["id"]] for arm, values in part["recall"].items()}})
    if "S" in slices:
        result["slices"]["S"], found, reciprocal = synthetic_slice(run)
        for query in found[benchmark_eval.BASELINE]:
            per_query.append({"slice": "S", "id": query, "found": {arm: values[query] for arm, values in found.items()},
                              "reciprocal_rank": {arm: values[query] for arm, values in reciprocal.items()}})
    if all(name in result["slices"] for name in ("R+T", "S", "H")):
        # A measure of which no query has a value (nothing relevant in any pool of the slice, or no scored query) has
        # no comparison of any arm: the rule then yields nothing, it does not end the measure.
        primary, confirming, guard = result["slices"]["R+T"]["all"].get("ndcg", {}), result["slices"]["S"]["recall"], result["slices"]["H"]["all"].get("ndcg", {})

        def compared(order):
            return [arm for arm in order if arm in primary and arm in confirming and arm in guard]

        result["rule"] = {"widths": benchmark_eval.rule(primary, confirming, guard, compared(WIDTH_ORDER)),
                          "two_stage": benchmark_eval.rule(primary, confirming, guard, compared(TWO_STAGE_ORDER))}
    os.makedirs(os.path.join(run, "results"), mode=0o700, exist_ok=True)
    store.write_json(os.path.join(run, "results", "metrics.json"), result)
    store.write_lines(os.path.join(run, "results", "per-query.jsonl"), per_query)
    print(json.dumps(result, indent=1))


if __name__ == "__main__":
    main()
