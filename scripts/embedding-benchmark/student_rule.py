#!/usr/bin/env python3
"""The student unit's reading of a measured run: whether every pair is graded, the benchmark's three conditions for a
trained arm with both intervals, which recipes are eligible and which is chosen (the plan's section 5 and the
amendments A5, A7, A11 and A12 of its section 12).

    graded  A7: every pair of every arm's top lists in the graded slices of a run has a grade in the store. Ends 1
            when a pair is not in the pool, not in the store, or stored without a grade: no figure is read then.
    read    the figures of a measured run and its reserved run for the unit's models at 256 and 128: per measure
            the benchmark's comparison (measure.py's, over single queries), the interval that resamples clusters
            beside it, the figure that counts a query without a value as zero, and the number of such queries;
            the three conditions; and from the whole-corpus run the share of a query's relevant sessions that an
            arm's top ten holds, for sessions of the reserved corpus and for the others apart (A5).
    choose  the choice, from what `read` wrote: a recipe is eligible when both of its seeds are measured in both
            runs, the 256 arm of each seed holds the benchmark's three conditions, and the mean over its seeds of
            the primary difference at 256 on the reserved run is at least -1.0 point; among eligible recipes the
            largest mean primary difference at 256 on the whole corpus; its seed-1 run is the chosen checkpoint.
            Writes <student-dir>/choice.json once, with the identity of the chosen run's delivered directory.
    final   the final test's figures for the arms it names, from a measured final run and its reserved run (A11):
            the three measures with both intervals, the rule's conditions and the outcome's words read on the
            interval that resamples clusters (a real query's cluster is the family of the session that asked it,
            a written query's the session its passage is of), the interval over single queries beside; the
            primary measure apart for Chronicle's and Haystack's queries, for the held-out and the later cohort,
            and without the queries whose text a training passage holds (A2); the guard apart for the two cohorts.

The benchmark's rule decides the choice (its interval over single queries); the clustered interval is reported
beside. Every command names the judge whose grades it reads (--judge, the key of the judge's own store:
student_judge.py); the choice is by the grades of the judge it names, and records which. Nothing here needs a GPU.
Standard output holds aggregates only.
"""

import argparse
import json
import os
import sys
import time

import benchmark_eval
import measure
import store
import student_data
import student_deliver
import student_judge
import student_runs

GRADED = ("R", "T", "H")
WIDTHS_READ = (256, 128)
MIN_RESERVED_PRIMARY_POINTS = -1.0
CHOSEN_SEED = 1

HOLDS = "holds"
NOT_DECIDED = "not decided at this number of queries"
LOSS_SHOWN = "a loss is shown"
NOT_HELD = "not held"


def utc_now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


# --- pure -----------------------------------------------------------------------------------------------------------

def conditions(primary, confirming, guard):
    """The benchmark's three conditions for one arm, each a comparison of paired_bootstrap or clustered_bootstrap."""
    return {"primary": benchmark_eval.within_bounds(primary), "confirming": benchmark_eval.within_bounds(confirming), "guard": benchmark_eval.guard_holds(guard)}


def outcome(primary, confirming, guard):
    """The three outcomes worded apart (A11). The primary measure holds, or is not decided at this number of queries
    (it does not hold and its interval reaches -1.0 point), or shows a loss (its interval lies below -1.0); the
    confirming measure and the guard hold or do not. A guard that holds says that no loss was detected: an interval
    that reaches zero is not parity."""
    bound = -benchmark_eval.MAX_LOSS_POINTS / benchmark_eval.POINTS
    first = HOLDS if benchmark_eval.within_bounds(primary) else NOT_DECIDED if primary["high"] >= bound else LOSS_SHOWN
    return {"primary": first, "confirming": HOLDS if benchmark_eval.within_bounds(confirming) else NOT_HELD,
            "guard": HOLDS if benchmark_eval.guard_holds(guard) else NOT_HELD}


def recipe_verdict(seeds):
    """Whether a recipe is eligible, why not, and the two means the choice reads. `seeds`: {seed: None when the
    seed is not measured in both runs, else {"conditions": the three conditions of its 256 arm on the whole
    corpus, "primary": its primary difference at 256 there, "reserved_primary": the same on the reserved run}},
    with every seed of the recipe as a key (A12: a recipe short of a seed or of the reserved run is not eligible)."""
    missing = sorted(seed for seed, figures in seeds.items() if figures is None)
    if missing or not seeds:
        return {"eligible": False, "why_not": ["seed %s is not measured in both runs" % seed for seed in missing] or ["no seed"], "mean_primary": None, "mean_reserved_primary": None}
    why = []
    for seed in sorted(seeds):
        for name in ("primary", "confirming", "guard"):
            if not seeds[seed]["conditions"][name]:
                why.append("seed %s: the %s condition does not hold at 256" % (seed, name))
    mean_primary = sum(figures["primary"] for figures in seeds.values()) / len(seeds)
    mean_reserved = sum(figures["reserved_primary"] for figures in seeds.values()) / len(seeds)
    if mean_reserved * benchmark_eval.POINTS < MIN_RESERVED_PRIMARY_POINTS:
        why.append("the mean primary difference at 256 on the reserved run is below %.1f" % MIN_RESERVED_PRIMARY_POINTS)
    return {"eligible": not why, "why_not": why, "mean_primary": mean_primary, "mean_reserved_primary": mean_reserved}


def chosen_recipe(verdicts, order):
    """The recipe that is chosen: among the eligible ones the largest mean primary difference at 256 on the whole
    corpus; of equal ones the earlier in `order`; None when none is eligible. `verdicts`: {recipe: recipe_verdict}."""
    best = None
    for recipe in order:
        verdict = verdicts.get(recipe)
        if verdict and verdict["eligible"] and (best is None or verdict["mean_primary"] > verdicts[best]["mean_primary"]):
            best = recipe
    return best


def share_found(arm_units, relevant):
    """Of a query's relevant sessions of one kind, the share an arm's top list holds with a relevant grade for its own
    best piece; None when the pool holds no relevant session of the kind. `arm_units`: [(place, grade)] of the
    arm's top list; `relevant`: the places of the pool's relevant sessions of the kind (at most TOP can be found)."""
    if not relevant:
        return None
    found = sum(1 for place, grade in arm_units[:benchmark_eval.TOP] if grade >= benchmark_eval.RELEVANT_GRADE and place in relevant)
    return found / min(len(relevant), benchmark_eval.TOP)


def subset(lines, key, arm, baseline, clusters, keep):
    """The comparison of an arm with the baseline, with both intervals, over the per-query lines that `keep` admits
    and that have a value; None when there is none. `lines`: lines of per-query.jsonl; `key`: the measure."""
    chosen = [line for line in lines if line[key][baseline] is not None and keep(line)]
    if not chosen:
        return None
    return both_intervals([line[key][arm] for line in chosen], [line[key][baseline] for line in chosen], [clusters[line["id"]] for line in chosen])


def both_intervals(arm, baseline, clusters):
    """The benchmark's comparison of an arm with the baseline over the same queries, and the interval that resamples
    clusters beside it (`clusters`: the cluster of each query, in the lists' order)."""
    single = benchmark_eval.paired_bootstrap(arm, baseline, benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)
    clustered = benchmark_eval.clustered_bootstrap(arm, baseline, clusters, benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)
    return dict(single, clusters=clustered["clusters"], clustered_low=clustered["low"], clustered_high=clustered["high"])


# --- files ----------------------------------------------------------------------------------------------------------

def grades_of(view):
    """The grades of one judge's store ({(query id, piece id): grade}); `view`: the judge's data directory."""
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    return {(line["query_id"], line["piece_id"]): line["grade"] for line in store.read_lines(os.path.join(view, "judge", "grades.jsonl")) if line["prompt"] == prompt}


def judge_view(student, key):
    """The data directory of a judge's own store and results; refused when the unit has no such judge."""
    view = student_judge.view_of(student, key)
    if not os.path.exists(os.path.join(view, "identity.json")):
        raise SystemExit("refused: no store of a judge %s" % key)
    return store.require_data_dir(view)


def graded(arguments):
    student = store.require_data_dir(arguments.student_dir)
    view = judge_view(student, arguments.judge)
    run = os.path.join(view, "runs", arguments.run)
    grades = grades_of(view)
    out = {"run": arguments.run, "judge": arguments.judge, "slices": {}}
    for name in arguments.slices.split(","):
        pool = {(pair["query_id"], pair["piece"]): pair["piece_id"] for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl"))}
        pairs, not_pooled, not_stored, without_grade = set(), set(), set(), set()
        arms = measure.rankings_of(run, name)
        for tops in arms.values():
            for query_id, top in tops.items():
                for _, piece, _ in top:
                    key = (query_id, piece)
                    pairs.add(key)
                    if key not in pool:
                        not_pooled.add(key)
                    elif (query_id, pool[key]) not in grades:
                        not_stored.add(key)
                    elif grades[(query_id, pool[key])] is None:
                        without_grade.add(key)
        out["slices"][name] = {"arms": len(arms), "pairs": len(pairs), "pairs_not_in_the_pool": len(not_pooled), "pairs_not_in_the_store": len(not_stored),
                               "pairs_stored_without_a_grade": len(without_grade)}
    out["holds"] = all(counts["pairs_not_in_the_pool"] + counts["pairs_not_in_the_store"] + counts["pairs_stored_without_a_grade"] == 0 for counts in out["slices"].values())
    store.write_json(os.path.join(run, "graded.json"), dict(out, written_at=utc_now()))
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def clusters_of(data, student, scan):
    """{query id: cluster}: for a real query of the benchmark's dataset the family (a component of the scan, A5) of
    the session that asked it. Only the tuning queries' lines are used."""
    import student_sessions
    family_of = student_data.family_components(student_data.scanned_sessions(student_sessions.read_scan(student, scan)[0]))
    out = {}
    for query in store.read_lines(os.path.join(data, "transcripts", "queries.jsonl")):
        if query["split"] == "tuning":
            out[query["id"]] = family_of.get(query["asked_in"], query["asked_in_family"])
    return out


def queries_held_by_a_passage(student, run):
    """The ids of the run's queries whose folded text a training passage holds (student_audit.py queries, A2); None
    when the audit was not made."""
    path = os.path.join(student, "runs", run, "results", "audit-queries.jsonl")
    return {line["id"] for line in store.read_lines(path) if line["passages"]} if os.path.exists(path) else None


def per_query_of(run):
    """{slice: {query id: line of results/per-query.jsonl}} of a measured run."""
    out = {}
    for line in store.read_lines(os.path.join(run, "results", "per-query.jsonl")):
        out.setdefault(line["slice"], {})[line["id"]] = line
    return out


def measured(run, arm, clusters, synthetic_clusters):
    """The three measures of one arm in one measured run, each with both intervals, the zero-inclusive figure and
    the number of scored queries without a value; None when the run holds no ranking of the arm."""
    metrics = store.read_json(os.path.join(run, "results", "metrics.json"))
    counts = metrics["counts"]
    if any(counts[name]["left_out_for_an_ungraded_pair"] or counts[name]["pairs_ungraded"] for name in counts):
        raise SystemExit("withheld: the run was measured over an ungraded pair (A7)")
    per_query = per_query_of(run)
    baseline = benchmark_eval.BASELINE
    if arm not in metrics["slices"]["R+T"]["all"]["ndcg"]:
        return None
    out = {}
    for label, slices, key in (("primary", ("R", "T"), "ndcg"), ("guard", ("H",), "ndcg")):
        lines = [line for name in slices for line in per_query.get(name, {}).values()]
        valued = [line for line in lines if line[key][baseline] is not None]
        comparison = both_intervals([line[key][arm] for line in valued], [line[key][baseline] for line in valued], [clusters[line["id"]] for line in valued])
        slice_name = "R+T" if label == "primary" else "H"
        theirs = metrics["slices"][slice_name]["all"][key][arm]
        if (theirs["queries"], theirs["difference"], theirs["low"], theirs["high"]) != (comparison["queries"], comparison["difference"], comparison["low"], comparison["high"]):
            raise SystemExit("refused: the comparison made here is not measure.py's")
        comparison["scored_queries"] = len(lines)
        comparison["scored_queries_without_a_value"] = len(lines) - len(valued)
        comparison["difference_with_those_as_zero"] = metrics["slices"][slice_name]["all"][key + "_with_zero"][arm]["difference"]
        out[label] = comparison
    lines = list(per_query.get("S", {}).values())
    comparison = both_intervals([line["found"][arm] for line in lines], [line["found"][baseline] for line in lines], [synthetic_clusters[line["id"]] for line in lines])
    theirs = metrics["slices"]["S"]["recall"][arm]
    if (theirs["queries"], theirs["difference"], theirs["low"], theirs["high"]) != (comparison["queries"], comparison["difference"], comparison["low"], comparison["high"]):
        raise SystemExit("refused: the comparison made here is not measure.py's")
    comparison.update({"scored_queries": len(lines), "scored_queries_without_a_value": 0})
    out["confirming"] = comparison
    out["conditions"] = conditions(out["primary"], out["confirming"], out["guard"])
    out["outcome"] = outcome(out["primary"], out["confirming"], out["guard"])
    clustered = [dict(out[name], low=out[name]["clustered_low"], high=out[name]["clustered_high"]) for name in ("primary", "confirming", "guard")]
    out["conditions_on_the_clustered_interval"] = conditions(*clustered)
    out["outcome_on_the_clustered_interval"] = outcome(*clustered)
    return out


def shares(run, student, view, arms, clusters):
    """A5's added figure, from the whole-corpus run: for the relevant sessions of the reserved corpus and for the
    others apart, the share an arm's top ten holds, each arm against the baseline over the queries of R and T that
    have such a session, with both intervals."""
    places, _ = student_runs.reserved_places(student, store.read_lines(os.path.join(run, "chronicle", "sessions.jsonl")))
    grades = grades_of(view)
    values = {kind: {arm: {} for arm in arms + [benchmark_eval.BASELINE]} for kind in ("of the reserved corpus", "of the other sessions")}
    for name in ("R", "T"):
        pool = {(pair["query_id"], pair["piece"]): pair["piece_id"] for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl"))}
        rankings = measure.rankings_of(run, name)
        for query in store.read_lines(os.path.join(run, "queries", name + ".jsonl")):
            if not query["scored"]:
                continue
            query_id = query["id"]
            units = {arm: [(place, grades[(query_id, pool[(query_id, piece)])]) for place, piece, _ in tops[query_id]] for arm, tops in rankings.items()}
            best = {}
            for listed in units.values():
                for place, grade in listed:
                    best[place] = max(best.get(place, 0), grade)
            relevant = {place for place, grade in best.items() if grade >= benchmark_eval.RELEVANT_GRADE}
            for kind, of_kind in (("of the reserved corpus", {place for place in relevant if place in places}), ("of the other sessions", {place for place in relevant if place not in places})):
                for arm in values[kind]:
                    values[kind][arm][query_id] = share_found(units[arm], of_kind)
    out = {}
    for kind, per_arm in values.items():
        base = per_arm[benchmark_eval.BASELINE]
        chosen = sorted(query for query, value in base.items() if value is not None)
        out[kind] = {"queries_with_such_a_session": len(chosen)}
        if chosen:
            for arm in arms:
                out[kind][arm] = both_intervals([per_arm[arm][query] for query in chosen], [base[query] for query in chosen], [clusters[query] for query in chosen])
    return out


def read(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    view = judge_view(student, arguments.judge)
    whole, reserved_run = os.path.join(view, "runs", arguments.run), os.path.join(view, "runs", arguments.reserved)
    for run in (arguments.run, arguments.reserved):
        graded_record = os.path.join(view, "runs", run, "graded.json")
        if not os.path.exists(graded_record) or not store.read_json(graded_record)["holds"]:
            raise SystemExit("withheld: run %s has no record that every pair is graded (A7)" % run)
    clusters = clusters_of(data, student, arguments.scan)
    held_by_a_passage = queries_held_by_a_passage(student, arguments.run)
    primary_lines = [line for name in ("R", "T") for line in per_query_of(whole).get(name, {}).values()]
    out = {"written_at": utc_now(), "run": arguments.run, "reserved_run": arguments.reserved, "judge": arguments.judge,
           "judge_model": store.read_json(os.path.join(view, "identity.json")), "baseline": benchmark_eval.BASELINE, "models": {},
           "bootstrap": {"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED},
           "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": None if held_by_a_passage is None else sum(1 for line in primary_lines if line["id"] in held_by_a_passage)}
    arms = []
    for model in arguments.models.split(","):
        out["models"][model] = {}
        for width in WIDTHS_READ:
            arm = "%s-%d" % (model, width)
            figures = {}
            for label, run in (("whole_corpus", whole), ("reserved", reserved_run)):
                synthetic = {query["id"]: query["target_group"] for query in store.read_lines(os.path.join(run, "queries", "S.jsonl"))}
                figures[label] = measured(run, arm, clusters, synthetic)
            if figures["whole_corpus"] is not None and held_by_a_passage is not None:
                # A2, beside the rule's figure and never in its place: the primary measure without the queries whose
                # folded text a training passage holds.
                figures["primary_without_the_queries_a_training_passage_holds"] = subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] not in held_by_a_passage)
                figures["primary_of_the_queries_a_training_passage_holds"] = subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] in held_by_a_passage)
            out["models"][model][str(width)] = figures
            if figures["whole_corpus"] is not None:
                arms.append(arm)
    out["share_of_relevant_sessions_found"] = shares(whole, student, view, arms, clusters)
    store.write_json(os.path.join(whole, "results", "student.json"), out)
    print(json.dumps(out, indent=1))


def final(arguments):
    student = store.require_data_dir(arguments.student_dir)
    view = judge_view(student, arguments.judge)
    whole, reserved_run = os.path.join(view, "runs", arguments.run), os.path.join(view, "runs", arguments.reserved)
    for run in (arguments.run, arguments.reserved):
        graded_record = os.path.join(view, "runs", run, "graded.json")
        if not os.path.exists(graded_record) or not store.read_json(graded_record)["holds"]:
            raise SystemExit("withheld: run %s has no record that every pair is graded (A7)" % run)
    meta = {line["id"]: line for line in store.read_lines(arguments.meta or os.path.join(whole, "queries", "meta.jsonl"))}
    clusters = {query_id: line["cluster"] for query_id, line in meta.items()}
    held_by_a_passage = queries_held_by_a_passage(student, arguments.run)
    lines = [line for name in ("R", "T") for line in per_query_of(whole).get(name, {}).values()]
    guard_lines = list(per_query_of(whole).get("H", {}).values())
    by_cohort = [("the cohort %s" % cohort, lambda line, cohort=cohort: meta[line["id"]]["cohort"] == cohort) for cohort in sorted({line["cohort"] for line in meta.values()})]
    apart = [("Chronicle's queries", lambda line: line["slice"] == "R"), ("Haystack's queries", lambda line: line["slice"] == "T")] + by_cohort
    if held_by_a_passage is not None:
        apart.append(("without the queries whose text a training passage holds", lambda line: line["id"] not in held_by_a_passage))
    out = {"written_at": utc_now(), "run": arguments.run, "reserved_run": arguments.reserved, "judge": arguments.judge,
           "judge_model": store.read_json(os.path.join(view, "identity.json")), "baseline": benchmark_eval.BASELINE,
           "the_rule_is_read_on": "the interval that resamples clusters (conditions_on_the_clustered_interval, outcome_on_the_clustered_interval)",
           "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": None if held_by_a_passage is None else sum(1 for line in lines if line["id"] in held_by_a_passage),
           "arms": {}}
    for arm in arguments.arms.split(","):
        figures = {}
        for label, run in (("whole_corpus", whole), ("reserved", reserved_run)):
            synthetic = {query["id"]: query["target_group"] for query in store.read_lines(os.path.join(run, "queries", "S.jsonl"))}
            figures[label] = measured(run, arm, clusters, synthetic)
        figures["primary_apart"] = {name: subset(lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, keep) for name, keep in apart}
        figures["guard_apart"] = {name: subset(guard_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, keep) for name, keep in by_cohort}
        out["arms"][arm] = figures
    store.write_json(os.path.join(whole, "results", "final.json"), out)
    print(json.dumps(out, indent=1))


def choose(arguments):
    student = store.require_data_dir(arguments.student_dir)
    path = os.path.join(student, "choice.json")
    if os.path.exists(path):
        raise SystemExit("refused: a choice is recorded; it is recorded once")
    view = judge_view(student, arguments.judge)
    figures = store.read_json(os.path.join(view, "runs", arguments.run, "results", "student.json"))
    if figures["judge"] != arguments.judge:
        raise SystemExit("refused: the figures were read from another judge's grades")
    recipes, seeds = arguments.recipes.split(","), [int(seed) for seed in arguments.seeds.split(",")]
    verdicts, per_seed = {}, {}
    for recipe in recipes:
        per_seed[recipe] = {}
        for seed in seeds:
            read_figures = figures["models"].get("%s-s%d" % (recipe, seed), {}).get("256")
            if not read_figures or read_figures["whole_corpus"] is None or read_figures["reserved"] is None:
                per_seed[recipe][seed] = None
            else:
                per_seed[recipe][seed] = {"conditions": read_figures["whole_corpus"]["conditions"], "primary": read_figures["whole_corpus"]["primary"]["difference"],
                                          "reserved_primary": read_figures["reserved"]["primary"]["difference"]}
        verdicts[recipe] = recipe_verdict(per_seed[recipe])
    recipe = chosen_recipe(verdicts, recipes)
    chosen = None
    if recipe is not None:
        run = "%s/%s-s%d" % (arguments.train, recipe, CHOSEN_SEED)
        record, differences = student_deliver.delivered_record(os.path.join(student, run))
        if differences:
            raise SystemExit("refused: the chosen run's delivered directory is not as it was recorded before it was scored: %s" % json.dumps(differences))
        chosen = {"recipe": recipe, "seed": CHOSEN_SEED, "run": run, "delivered_identity": record["identity"],
                  "delivered_files": {name: entry["sha256"] for name, entry in record["files"].items()}}
    out = {"recorded_at": utc_now(), "chosen": chosen, "judge": arguments.judge, "judge_model": figures["judge_model"], "recipes": verdicts, "seeds": {recipe: {str(seed): value for seed, value in values.items()} for recipe, values in per_seed.items()},
           "rule": "the benchmark's three conditions at 256 for each seed (its interval over single queries); the mean over seeds of the primary difference at 256 on the reserved run at least %.1f; "
                   "among eligible recipes the largest mean primary difference at 256; the checkpoint of seed %d" % (MIN_RESERVED_PRIMARY_POINTS, CHOSEN_SEED),
           "figures_read_from": os.path.join("judges", arguments.judge, "runs", arguments.run, "results", "student.json")}
    store.write_json(path, out)
    print(json.dumps(out, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("graded")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--judge", required=True, help="the key of the judge's store (student_judge.py key)")
    one.add_argument("--run", required=True)
    one.add_argument("--slices", required=True, help="comma-separated, of R,T,H")
    two = commands.add_parser("read")
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory (the tuning queries' asking sessions)")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--judge", required=True)
    two.add_argument("--run", required=True)
    two.add_argument("--reserved", required=True)
    two.add_argument("--scan", required=True, help="the scan whose components are the families")
    two.add_argument("--models", required=True, help="comma-separated names the unit's models are kept under")
    three = commands.add_parser("choose")
    three.add_argument("--student-dir", required=True)
    three.add_argument("--judge", required=True)
    three.add_argument("--run", required=True)
    three.add_argument("--train", required=True, help="the directory of the trained runs below the student directory")
    three.add_argument("--recipes", required=True, help="comma-separated, in the order that decides between equal ones")
    three.add_argument("--seeds", required=True)
    four = commands.add_parser("final")
    four.add_argument("--student-dir", required=True)
    four.add_argument("--judge", required=True)
    four.add_argument("--run", required=True)
    four.add_argument("--reserved", required=True)
    four.add_argument("--arms", required=True, help="comma-separated arms, e.g. LK-s1-256,LK-s1-128,LK-s1-768,student-256,eg2-256")
    four.add_argument("--meta", default=None, help="the queries' cohorts and clusters; by default the run's queries/meta.jsonl")
    arguments = parser.parse_args()
    {"graded": graded, "read": read, "choose": choose, "final": final}[arguments.command](arguments)


if __name__ == "__main__":
    main()
