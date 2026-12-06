#!/usr/bin/env python3
"""The student unit's reading of a measured run: whether every pair is graded, the benchmark's three conditions for a
trained arm with both intervals, which recipes are eligible and which is chosen (the plan's section 5 and the
amendments A5, A7, A11 and A12 of its section 12).

    graded  A7 (as amended, the plan's 12.7): what the judge's store holds of every pair of every arm's top lists
            in the graded slices of a run. Ends 0 when every pair has a grade, and when the pairs without one have
            had their further requests (student_regrade.py) and are at most MOST_PAIRS_WITHOUT_GRADE: the reading
            is then made under each grade they could have. Ends 1 when a pair is not in the pool or not in the
            store, when a pair without a grade can still be asked, or when there are more such pairs than that.
            The record (graded.json) says which; it says `holds` only when every pair has a grade.
    read    the figures of a measured run and its reserved run for the unit's models at 256 and 128: per measure
            the benchmark's comparison (measure.py's, over single queries), the interval that resamples clusters
            beside it, the figure that counts a query without a value as zero, and the number of such queries;
            the three conditions; and from the whole-corpus run the share of a query's relevant sessions that an
            arm's top ten holds, for sessions of the reserved corpus and for the others apart (A5).
            A tuning query's cluster is read from the table of the tuning rows alone (clusters_of; the command
            `clusters` wrote it), not from the benchmark's dataset of queries, which holds the held-out rows too.
    choose  the choice, from what `read` wrote: a recipe is eligible when both of its seeds are measured in both
            runs, the 256 arm of each seed holds the benchmark's three conditions, and the mean over its seeds of
            the primary difference at 256 on the reserved run is at least -1.0 point; among eligible recipes the
            largest mean primary difference at 256 on the whole corpus; its seed-1 run is the chosen checkpoint.
            Writes <student-dir>/choice.json once, with the identity of the chosen run's delivered directory.
    final   the final test's one scoring (A4, A11; the owner's decision on the judges, the plan's 12.8). It reads
            the manifest (final_prepare.py manifest) and nothing else for what to score: it computes every member
            again and refuses on a difference or an absence, naming it; each slice of both runs must hold a
            ranking of exactly the manifest's lists; each of the manifest's three judges must have its view, of
            its model and with its checked-in loading options, and a store whose own log accounts for every
            answer of a pooled pair (accounted); it scores exactly the manifest's arms, by each judge's grades
            alone; it refuses when the result (<student-dir>/final/final.json) exists. Per judge
            and arm: the three measures with both intervals, the rule's conditions and the outcome's words read
            on the interval that resamples clusters (a real query's cluster is the family of the session that
            asked it, a written query's the session its passage is of), the interval over single queries beside;
            the primary measure apart for Chronicle's and Haystack's queries, for the held-out and the later
            cohort, and without the queries whose text a training passage holds (A2); the guard apart for the two
            cohorts. The outcome of the rule is named for each judge and for each width (256, 128) of the chosen
            checkpoint on the whole corpus: the conditions hold; or a loss is shown (on the primary measure); or
            neither is shown ("not shown either way": the arm's figures say which condition does not hold, and
            how); or the judge's reading is withheld (more pairs without a grade than
            MOST_PAIRS_WITHOUT_GRADE). The verdict of a width is "proposed" only if the conditions hold by the
            first judge's grades and by those of the judge of another family; the third judge's outcome stands
            beside and decides nothing.

A reading (read, final) measures its runs itself, with measure.py: in the judge's view when every pair has a grade.
Where pairs stay without a grade after their requests, it measures scratch copies of the view under each assignment
of the grades 0 to 3 to those pairs and computes every figure under each: a figure that is the same under all is
given as it is, one that is not as {"least", "most"}; a condition, an eligibility, the choice and an outcome of the
rule count as held only if they hold under every assignment ({"under_every_grade": false} otherwise). The figures
under each assignment stand in the output (`under`), with the number of such pairs and the arms whose top lists
hold them. This is made for at most MOST_PAIRS_WITHOUT_GRADE such pairs of a judge (four to the power of their
number assignments, each a measure of both runs).

The benchmark's rule decides the choice (its interval over single queries); the clustered interval is reported
beside. graded, read and choose name the judge whose grades they read (--judge, the key of the judge's own store:
student_judge.py); the choice is by the grades of the judge it names, and records which. final takes its three
judges from the manifest. Nothing here needs a GPU.
Standard output holds aggregates only.
"""

import argparse
import hashlib
import itertools
import json
import multiprocessing
import os
import shutil
import subprocess
import sys
import time

import benchmark_eval
import measure
import store
import student_data
import student_deliver
import student_judge
import student_regrade
import student_runs

GRADED = ("R", "T", "H")
WIDTHS_READ = (256, 128)
MIN_RESERVED_PRIMARY_POINTS = -1.0
CHOSEN_SEED = 1

HOLDS = "holds"
NOT_DECIDED = "not decided at this number of queries"
LOSS_SHOWN = "a loss is shown"
NOT_HELD = "not held"
NO_VALUE = "no query has a value"

# The reading under each grade is made for at most this many pairs of a judge without a grade after their further
# requests: every assignment of four grades to them is measured in both runs (four to the power of their number,
# times two, measures: 128 for three pairs). With more, that judge's reading is withheld, as the first A7 withheld
# it; in the final test the outcome by that judge's grades is then "withheld", an outcome of its own kind, and a
# width is not proposed by it (the plan's 12.7 and 12.8, declared before the run).
MOST_PAIRS_WITHOUT_GRADE = 3
MEASURES_AT_ONCE = 4

EVERY_PAIR = "every pair has a grade"
EXHAUSTED = "pairs without a grade after their further requests: the reading is made under each grade they could have"
CAN_BE_ASKED = "a pair without a grade can still be asked again: run student_regrade.py again first"
NOT_THERE = "a pair of a top list is not in the pool or not in the store"
TOO_MANY = "withheld: more pairs without a grade than the reading under each grade is made for"

# The outcome of the rule for one width by one judge's grades (the plan's section 6 and A11), and the verdict.
THE_CONDITIONS_HOLD = "the conditions hold"
NOT_SHOWN = "not shown either way"
PROPOSED, NOT_PROPOSED = "proposed", "not proposed"
FINAL_WIDTHS = ("256", "128")


def utc_now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


# --- pure -----------------------------------------------------------------------------------------------------------

def has_values(comparison):
    """Whether a comparison is over one query or more. A measure of which no query has a value has no comparison;
    its place is taken by no_values()."""
    return comparison["queries"] > 0


def no_values(scored):
    return {"queries": 0, "no_query_has_a_value": True, "scored_queries": scored, "scored_queries_without_a_value": scored}


def conditions(primary, confirming, guard):
    """The benchmark's three conditions for one arm, each a comparison of paired_bootstrap or clustered_bootstrap.
    A condition over a measure of which no query has a value does not hold: nothing shows it."""
    return {"primary": has_values(primary) and benchmark_eval.within_bounds(primary), "confirming": has_values(confirming) and benchmark_eval.within_bounds(confirming),
            "guard": has_values(guard) and benchmark_eval.guard_holds(guard)}


def outcome(primary, confirming, guard):
    """The three outcomes worded apart (A11). The primary measure holds, or is not decided at this number of queries
    (it does not hold and its interval reaches -1.0 point), or shows a loss (its interval lies below -1.0); the
    confirming measure and the guard hold or do not. A guard that holds says that no loss was detected: an interval
    that reaches zero is not parity."""
    bound = -benchmark_eval.MAX_LOSS_POINTS / benchmark_eval.POINTS
    first = NO_VALUE if not has_values(primary) else HOLDS if benchmark_eval.within_bounds(primary) else NOT_DECIDED if primary["high"] >= bound else LOSS_SHOWN
    return {"primary": first, "confirming": NO_VALUE if not has_values(confirming) else HOLDS if benchmark_eval.within_bounds(confirming) else NOT_HELD,
            "guard": NO_VALUE if not has_values(guard) else HOLDS if benchmark_eval.guard_holds(guard) else NOT_HELD}


def fold(values):
    """One value for the same figure under several assignments of the missing grades: the value when it is the
    same under all; of numbers that differ {"least", "most"}; of conditions that differ {"under_every_grade":
    False} (a condition counts as held only if it holds under every assignment); of dictionaries with the same
    keys the fold of each key; of anything else that differs {"differs": the distinct values}."""
    first = values[0]
    if all(value == first for value in values):
        return first
    if all(isinstance(value, dict) for value in values) and all(set(value) == set(first) for value in values):
        return {key: fold([value[key] for value in values]) for key in first}
    if all(isinstance(value, bool) for value in values):
        return {"under_every_grade": all(values)}
    if all(isinstance(value, (int, float)) and not isinstance(value, bool) for value in values):
        return {"least": min(values), "most": max(values)}
    return {"differs": sorted({json.dumps(value, sort_keys=True) for value in values})}


def held(value):
    """Whether a condition of a folded reading counts as held: under every assignment of the missing grades."""
    return value["under_every_grade"] if isinstance(value, dict) else value


def recipes_under(assignments, recipes, seeds):
    """The recipes' verdicts and the chosen recipe from the figures under each assignment of the missing grades
    (one assignment when no grade is missing). `assignments`: {label: {model: {width: figures}}}. A recipe is
    eligible only if it is under every assignment; among those the recipe with the largest mean primary
    difference at 256 is chosen only if it is the same recipe under every assignment (of equal ones the earlier in
    `recipes`). Returns ({recipe: verdict with the means folded}, {recipe: {seed: what its verdict read, folded}},
    the chosen recipe or None)."""
    per_seed, verdicts = {}, {}
    for label, models in assignments.items():
        per_seed[label], verdicts[label] = {}, {}
        for recipe in recipes:
            per_seed[label][recipe] = {}
            for seed in seeds:
                figures = models.get("%s-s%d" % (recipe, seed), {}).get("256")
                per_seed[label][recipe][seed] = None if not figures or figures["whole_corpus"] is None or figures["reserved"] is None else {
                    "conditions": figures["whole_corpus"]["conditions"], "primary": figures["whole_corpus"]["primary"]["difference"], "reserved_primary": figures["reserved"]["primary"]["difference"]}
            verdicts[label][recipe] = recipe_verdict(per_seed[label][recipe])
    labels = list(assignments)
    out = {}
    for recipe in recipes:
        each = [verdicts[label][recipe] for label in labels]
        out[recipe] = {"eligible": all(verdict["eligible"] for verdict in each), "why_not": sorted({reason for verdict in each for reason in verdict["why_not"]}),
                       "mean_primary": fold([verdict["mean_primary"] for verdict in each]), "mean_reserved_primary": fold([verdict["mean_reserved_primary"] for verdict in each])}
    eligible = [recipe for recipe in recipes if out[recipe]["eligible"]]
    first = {chosen_recipe({recipe: verdicts[label][recipe] for recipe in eligible}, eligible) for label in labels}
    chosen = first.pop() if len(first) == 1 else None
    seeds_read = {recipe: {str(seed): fold([per_seed[label][recipe][seed] for label in labels]) for seed in seeds} for recipe in recipes}
    return out, seeds_read, chosen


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
    return {(line["query_id"], line["piece_id"]): line["grade"] for line in store.required_lines(os.path.join(view, "judge", "grades.jsonl")) if line["prompt"] == prompt}


def judge_view(student, key):
    """The data directory of a judge's own store and results; refused when the unit has no such judge."""
    view = student_judge.view_of(student, key)
    if not os.path.exists(os.path.join(view, "identity.json")):
        raise SystemExit("refused: no store of a judge %s" % key)
    return store.require_data_dir(view)


def grading_state(view, runs, slices):
    """What a judge's store holds of every pair of every arm's top lists in the graded slices of the runs (names
    of runs of the view). Returns {"state": one of EVERY_PAIR, EXHAUSTED, CAN_BE_ASKED, NOT_THERE, TOO_MANY;
    "runs": {run: {slice: counts}}; "pairs_without_a_grade": the pairs (query id, piece id) whose last answer
    holds no grade, sorted; "of_them_after_their_further_requests": how many of those have had every request the
    rule allows; "arms": {run: the arms whose top lists hold such a pair, sorted}}. A pair of two runs is one pair."""
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    lines = store.required_lines(os.path.join(view, "judge", "grades.jsonl"))
    grades = {(line["query_id"], line["piece_id"]): line["grade"] for line in lines if line["prompt"] == prompt}
    answers = student_regrade.answers_of(lines, prompt)
    out = {"runs": {}, "arms": {}}
    missing, absent = set(), 0
    for run_name in runs:
        run = os.path.join(view, "runs", run_name)
        out["runs"][run_name], touched = {}, set()
        for name in slices:
            pool = {(pair["query_id"], pair["piece"]): pair["piece_id"] for pair in store.required_lines(os.path.join(run, "pool", name + ".jsonl"))}
            pairs, not_pooled, not_stored, without_grade = set(), set(), set(), set()
            arms = measure.rankings_of(run, name)
            for arm, tops in arms.items():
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
                            missing.add((query_id, pool[key]))
                            touched.add(arm)
            absent += len(not_pooled) + len(not_stored)
            out["runs"][run_name][name] = {"arms": len(arms), "pairs": len(pairs), "pairs_not_in_the_pool": len(not_pooled), "pairs_not_in_the_store": len(not_stored),
                                           "pairs_stored_without_a_grade": len(without_grade)}
        out["arms"][run_name] = sorted(touched)
    exhausted = sum(1 for pair in missing if answers[pair] > student_regrade.FURTHER_REQUESTS)
    out["pairs_without_a_grade"] = sorted(missing)
    out["of_them_after_their_further_requests"] = exhausted
    if absent:
        out["state"] = NOT_THERE
    elif not missing:
        out["state"] = EVERY_PAIR
    elif exhausted < len(missing):
        out["state"] = CAN_BE_ASKED
    elif len(missing) > MOST_PAIRS_WITHOUT_GRADE:
        out["state"] = TOO_MANY
    else:
        out["state"] = EXHAUSTED
    return out


def can_be_read(state):
    """Whether a reading goes on: every pair has a grade, or the pairs without one have had their requests and are
    few enough for the reading under each grade."""
    return state["state"] in (EVERY_PAIR, EXHAUSTED)


def graded(arguments):
    student = store.require_data_dir(arguments.student_dir)
    view = judge_view(student, arguments.judge)
    state = grading_state(view, (arguments.run,), arguments.slices.split(","))
    out = {"run": arguments.run, "judge": arguments.judge, "slices": state["runs"][arguments.run], "holds": state["state"] == EVERY_PAIR, "state": state["state"],
           "pairs_without_a_grade": len(state["pairs_without_a_grade"]), "of_them_after_their_further_requests": state["of_them_after_their_further_requests"],
           "most_pairs_the_reading_under_each_grade_is_made_for": MOST_PAIRS_WITHOUT_GRADE, "arms_they_touch": state["arms"][arguments.run]}
    store.write_json(os.path.join(view, "runs", arguments.run, "graded.json"), dict(out, written_at=utc_now()))
    print(json.dumps(out, indent=1))
    sys.exit(0 if can_be_read(state) else 1)


def scratch_copy(view, runs, directory, lines, given):
    """A scratch copy of a judge's view under one assignment of grades: its store with every answer without a
    grade of a pair of `given` ({pair: grade}) set to that grade, the runs by links, results of their own."""
    os.makedirs(os.path.join(directory, "judge"), mode=0o700)
    os.chmod(directory, 0o700)
    shutil.copyfile(os.path.join(view, "judge", "exports.json"), os.path.join(directory, "judge", "exports.json"))
    store.write_lines(os.path.join(directory, "judge", "grades.jsonl"), [dict(line, grade=given[(line["query_id"], line["piece_id"])])
                                                                        if line["grade"] is None and (line["query_id"], line["piece_id"]) in given else line for line in lines])
    for run in runs:
        os.makedirs(os.path.join(directory, "runs", run, "results"), mode=0o700)
        for name in student_judge.SHARED:
            os.symlink(os.path.realpath(os.path.join(view, "runs", run, name)), os.path.join(directory, "runs", run, name))


def measure_all(jobs):
    """Runs measure.py for every (data directory, run), MEASURES_AT_ONCE at a time; a measure that fails is a
    refusal: no figure is read of a run that was not measured."""
    script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "measure.py")
    waiting = list(jobs)
    running = []
    while waiting or running:
        while waiting and len(running) < MEASURES_AT_ONCE:
            directory, run = waiting.pop(0)
            running.append((directory, run, subprocess.Popen([sys.executable, script, "--data-dir", directory, "--run", run, "--slices", "R,T,H,S"], stdout=subprocess.DEVNULL)))
        directory, run, process = running.pop(0)
        if process.wait() != 0:
            for _, _, other in running:
                other.kill()
            raise SystemExit("refused: the measure of run %s in %s failed" % (run, directory))


def assignments_of(student, view, runs, missing, name):
    """The data directories a reading measures and reads, as [(label, directory)], and the scratch directory that
    holds them or None. Without a pair without a grade: the view itself, its label None. With such pairs
    (`missing`, sorted): a scratch copy of the view for each assignment of the grades 0 to 3 to them, under
    <student>/tmp/under-each-grade-<process>-<name>; an assignment's label is its grades in the pairs' order."""
    if not missing:
        return None, [(None, view)]
    os.makedirs(os.path.join(student, "tmp"), mode=0o700, exist_ok=True)
    root = os.path.join(student, "tmp", "under-each-grade-%d-%s" % (os.getpid(), name))
    os.makedirs(root, mode=0o700)
    lines = store.required_lines(os.path.join(view, "judge", "grades.jsonl"))
    copies = []
    for assignment in itertools.product(student_regrade.GRADES, repeat=len(missing)):
        label = "".join(str(grade) for grade in assignment)
        scratch_copy(view, runs, os.path.join(root, label), lines, dict(zip(missing, assignment)))
        copies.append((label, os.path.join(root, label)))
    return root, copies


def figures_of(copies, compute, job):
    """The figures of measured directories (assignments_of's): (the folded figures, {label: figures} or None when
    no grade is missing, the number of assignments). `compute((data directory,) + job)` gives the figures of one
    measured data directory and must be a function of a module (it runs in worker processes)."""
    if copies[0][0] is None:
        return compute((copies[0][1],) + job), None, 1
    with multiprocessing.Pool(min(len(copies), MEASURES_AT_ONCE)) as workers:
        every = workers.map(compute, [(directory,) + job for _, directory in copies])
    return fold(every), {label: figures for (label, _), figures in zip(copies, every)}, len(copies)


def under_each_assignment(student, view, runs, missing, compute, job):
    """The figures of a reading of one judge's view, under each assignment of grades to the pairs that stay
    without one: the runs are measured in the view, or in a scratch copy of it for each assignment, and read.
    Returns (the folded figures, {label: figures} or None, the number of assignments)."""
    root, copies = assignments_of(student, view, runs, missing, "one-judge")
    measure_all([(directory, run) for _, directory in copies for run in runs])
    out = figures_of(copies, compute, job)
    if root is not None:
        shutil.rmtree(root)
    return out


def read_state(view, runs):
    """The state of the judge's store over the runs' top lists; a refusal that says why when no reading can be made."""
    state = grading_state(view, runs, GRADED)
    if not can_be_read(state):
        raise SystemExit("%s%s (runs %s: %d pairs without a grade, %d of them after their further requests)" % (
            "" if state["state"] == TOO_MANY else "refused: ", state["state"], ", ".join(runs), len(state["pairs_without_a_grade"]), state["of_them_after_their_further_requests"]))
    return state


TUNING_CLUSTERS = "tuning-clusters"


def clusters_of(data, student, scan):
    """{query id: cluster} of the benchmark's tuning queries: for each the family (a component of the scan, A5) of
    the session that asked it. Read from the table of the tuning rows alone, <student>/scans/<scan>/
    tuning-clusters.jsonl (a query's id and its cluster on each line, and no text), which must hold the number of
    lines its record says.

    The benchmark's dataset of queries (<data>/transcripts/queries.jsonl) is not opened, and `data` is not read:
    that file holds the held-out rows, with their text, beside the tuning rows. Until 2026-12-06 this lookup
    parsed that file and used its tuning rows (the reviewer's check of the final test's code, finding 8); the
    table was made from what it computed then (the command `clusters`)."""
    directory = os.path.join(student, "scans", scan)
    record_path = os.path.join(directory, TUNING_CLUSTERS + ".json")
    lines = store.counted_lines(os.path.join(directory, TUNING_CLUSTERS + ".jsonl"), store.required_json(record_path)["queries"], record_path)
    return {line["id"]: line["cluster"] for line in lines}


def tuning_clusters(arguments):
    """The command `clusters`: writes the table that clusters_of reads, once, from a table of the tuning rows alone
    that holds each tuning query's id and cluster (--from): those two columns are copied and no other. The ids
    must be exactly those of the benchmark's tuning run (its tables R, T and H). The benchmark's dataset of
    queries is not opened."""
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, "scans", arguments.scan)
    target, record_path = os.path.join(directory, TUNING_CLUSTERS + ".jsonl"), os.path.join(directory, TUNING_CLUSTERS + ".json")
    if os.path.exists(target) or os.path.exists(record_path):
        raise SystemExit("refused: %s is written once" % target)
    if not os.path.isfile(os.path.join(directory, "record.json")):
        raise SystemExit("refused: %s is not a scan of the unit" % directory)
    source = os.path.realpath(arguments.source)
    rows = store.required_lines(source)
    clusters = {row["id"]: row["cluster"] for row in rows}
    tuned = {query["id"] for name in GRADED for query in store.required_lines(os.path.join(data, "runs", "tuning", "queries", name + ".jsonl"))}
    if len(clusters) != len(rows) or set(clusters) != tuned or not all(isinstance(cluster, str) and cluster for cluster in clusters.values()):
        raise SystemExit("refused: %s does not hold one cluster for each query of the benchmark's tuning run and for no other" % source)
    store.write_lines(target, [{"id": key, "cluster": clusters[key]} for key in sorted(clusters)])
    record = {"queries": len(clusters), "clusters": len(set(clusters.values())), "of": "the queries of the benchmark's tuning run (its tables R, T and H)", "scan": arguments.scan,
              "columns_copied": ["id", "cluster"], "copied_from": source, "sha256_of_the_source": student_deliver.sha256_of(source), "sha256": student_deliver.sha256_of(target),
              "written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    store.write_json(record_path, record)
    print(json.dumps(record, indent=1))


def queries_held_by_a_passage(student, run):
    """The ids of the run's queries whose folded text a training passage holds (student_audit.py queries, A2); None
    when the audit was not made."""
    path = os.path.join(student, "runs", run, "results", "audit-queries.jsonl")
    return {line["id"] for line in store.read_lines(path) if line["passages"]} if os.path.exists(path) else None


def per_query_of(run):
    """{slice: {query id: line of results/per-query.jsonl}} of a measured run."""
    out = {}
    for line in store.required_lines(os.path.join(run, "results", "per-query.jsonl")):
        out.setdefault(line["slice"], {})[line["id"]] = line
    return out


def ranked_arms(run):
    """The arms a run holds a ranking file of in every one of its slices (measure.rankings_of's names)."""
    directory = os.path.join(run, "rankings")
    return set.intersection(*({file_name[:-len(".jsonl")].replace("-then-", ">") for file_name in os.listdir(os.path.join(directory, name))} for name in os.listdir(directory)))


def measured(run, arm, clusters, synthetic_clusters):
    """The three measures of one arm in one measured run, each with both intervals, the zero-inclusive figure and
    the number of scored queries without a value; None when the run holds no ranking of the arm. A measure of
    which no query has a value (nothing relevant in any pool, or no scored query) has no comparison: no_values()
    stands in its place and its condition does not hold."""
    metrics = store.required_json(os.path.join(run, "results", "metrics.json"))
    counts = metrics["counts"]
    if any(counts[name]["left_out_for_an_ungraded_pair"] or counts[name]["pairs_ungraded"] for name in counts):
        raise SystemExit("withheld: the run was measured over an ungraded pair (A7)")
    if arm not in ranked_arms(run):
        return None
    per_query = per_query_of(run)
    baseline = benchmark_eval.BASELINE
    out = {}
    for label, slices, key in (("primary", ("R", "T"), "ndcg"), ("guard", ("H",), "ndcg")):
        slice_name = "R+T" if label == "primary" else "H"
        scored = sum(metrics["counts"][name]["queries_in_the_slice"] - metrics["counts"][name]["left_out_for_fewer_than_%d_candidates" % benchmark_eval.MIN_CANDIDATES] for name in slices)
        lines = [line for name in slices for line in per_query.get(name, {}).values()]
        valued = [line for line in lines if line[key][baseline] is not None]
        if not valued:
            out[label] = no_values(scored)
            continue
        comparison = both_intervals([line[key][arm] for line in valued], [line[key][baseline] for line in valued], [clusters[line["id"]] for line in valued])
        theirs = metrics["slices"][slice_name]["all"][key][arm]
        if (theirs["queries"], theirs["difference"], theirs["low"], theirs["high"]) != (comparison["queries"], comparison["difference"], comparison["low"], comparison["high"]):
            raise SystemExit("refused: the comparison made here is not measure.py's")
        if len(lines) != scored:
            raise SystemExit("refused: the measure of %s holds %d scored queries and the tables %d" % (slice_name, len(lines), scored))
        comparison["scored_queries"] = len(lines)
        comparison["scored_queries_without_a_value"] = len(lines) - len(valued)
        comparison["difference_with_those_as_zero"] = metrics["slices"][slice_name]["all"][key + "_with_zero"][arm]["difference"]
        out[label] = comparison
    lines = list(per_query.get("S", {}).values())
    if len(lines) != len(synthetic_clusters):
        raise SystemExit("refused: the measure of S holds %d queries and its table %d" % (len(lines), len(synthetic_clusters)))
    if not lines:
        out["confirming"] = no_values(0)
    else:
        comparison = both_intervals([line["found"][arm] for line in lines], [line["found"][baseline] for line in lines], [synthetic_clusters[line["id"]] for line in lines])
        theirs = metrics["slices"]["S"]["recall"][arm]
        if (theirs["queries"], theirs["difference"], theirs["low"], theirs["high"]) != (comparison["queries"], comparison["difference"], comparison["low"], comparison["high"]):
            raise SystemExit("refused: the comparison made here is not measure.py's")
        comparison.update({"scored_queries": len(lines), "scored_queries_without_a_value": 0})
        out["confirming"] = comparison
    out["conditions"] = conditions(out["primary"], out["confirming"], out["guard"])
    out["outcome"] = outcome(out["primary"], out["confirming"], out["guard"])
    clustered = [dict(out[name], low=out[name]["clustered_low"], high=out[name]["clustered_high"]) if has_values(out[name]) else out[name] for name in ("primary", "confirming", "guard")]
    out["conditions_on_the_clustered_interval"] = conditions(*clustered)
    out["outcome_on_the_clustered_interval"] = outcome(*clustered)
    return out


def synthetic_clusters_of(run):
    """{query id: the session its passage is of} of a run's written slice; its table must be there."""
    return {query["id"]: query["target_group"] for query in store.required_lines(os.path.join(run, "queries", "S.jsonl"))}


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


def tuning_figures(job):
    """The figures of the tuning reading from one measured data directory (a judge's view, or a scratch copy of it
    under one assignment of the missing grades). `job`: (data directory, student directory, run, reserved run,
    models, {query id: cluster}, the ids of the queries a training passage holds or None)."""
    directory, student, run, reserved, models, clusters, held_by_a_passage = job
    whole, reserved_run = os.path.join(directory, "runs", run), os.path.join(directory, "runs", reserved)
    primary_lines = [line for name in ("R", "T") for line in per_query_of(whole).get(name, {}).values()]
    synthetic = {"whole_corpus": synthetic_clusters_of(whole), "reserved": synthetic_clusters_of(reserved_run)}
    out = {"models": {}, "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": None if held_by_a_passage is None else sum(1 for line in primary_lines if line["id"] in held_by_a_passage)}
    arms = []
    for model in models:
        out["models"][model] = {}
        for width in WIDTHS_READ:
            arm = "%s-%d" % (model, width)
            figures = {label: measured(path, arm, clusters, synthetic[label]) for label, path in (("whole_corpus", whole), ("reserved", reserved_run))}
            if figures["whole_corpus"] is not None and held_by_a_passage is not None:
                # A2, beside the rule's figure and never in its place: the primary measure without the queries whose
                # folded text a training passage holds.
                figures["primary_without_the_queries_a_training_passage_holds"] = subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] not in held_by_a_passage)
                figures["primary_of_the_queries_a_training_passage_holds"] = subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] in held_by_a_passage)
            out["models"][model][str(width)] = figures
            if figures["whole_corpus"] is not None:
                arms.append(arm)
    out["share_of_relevant_sessions_found"] = shares(whole, student, directory, arms, clusters)
    return out


def reading(student, view, judge, runs, compute, job):
    """A reading of two runs of a judge's view: the head of its record and the figures `compute` gives, under each
    assignment of the grades that pairs without one could have (under_each_assignment)."""
    state = read_state(view, runs)
    folded, under, assignments = under_each_assignment(student, view, runs, state["pairs_without_a_grade"], compute, job)
    return dict({"written_at": utc_now(), "run": runs[0], "reserved_run": runs[1], "judge": judge, "judge_model": store.required_json(os.path.join(view, "identity.json")),
                 "baseline": benchmark_eval.BASELINE, "bootstrap": {"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED},
                 "pairs_without_a_grade": len(state["pairs_without_a_grade"]), "arms_the_pairs_touch": state["arms"], "assignments_measured": assignments,
                 "under": under}, **folded)


def read(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    view = judge_view(student, arguments.judge)
    runs = (arguments.run, arguments.reserved)
    clusters = clusters_of(data, student, arguments.scan)
    out = reading(student, view, arguments.judge, runs, tuning_figures, (student, arguments.run, arguments.reserved, arguments.models.split(","), clusters, queries_held_by_a_passage(student, arguments.run)))
    store.write_json(os.path.join(view, "runs", arguments.run, "results", "student.json"), out)
    print(json.dumps({key: value for key, value in out.items() if key != "under"}, indent=1))


def final_figures(job):
    """The figures of the final reading from one measured data directory. `job`: (data directory, run, reserved
    run, arms, {query id: its line of meta.jsonl}, the ids of the queries a training passage holds or None)."""
    directory, run, reserved, arms, meta, held_by_a_passage = job
    whole, reserved_run = os.path.join(directory, "runs", run), os.path.join(directory, "runs", reserved)
    clusters = {query_id: line["cluster"] for query_id, line in meta.items()}
    lines = [line for name in ("R", "T") for line in per_query_of(whole).get(name, {}).values()]
    guard_lines = list(per_query_of(whole).get("H", {}).values())
    by_cohort = [("the cohort %s" % cohort, lambda line, cohort=cohort: meta[line["id"]]["cohort"] == cohort) for cohort in sorted({line["cohort"] for line in meta.values()})]
    apart = [("Chronicle's queries", lambda line: line["slice"] == "R"), ("Haystack's queries", lambda line: line["slice"] == "T")] + by_cohort
    if held_by_a_passage is not None:
        apart.append(("without the queries whose text a training passage holds", lambda line: line["id"] not in held_by_a_passage))
    synthetic = {"whole_corpus": synthetic_clusters_of(whole), "reserved": synthetic_clusters_of(reserved_run)}
    out = {"scored_queries_of_R_and_T_whose_text_a_training_passage_holds": None if held_by_a_passage is None else sum(1 for line in lines if line["id"] in held_by_a_passage), "arms": {}}
    for arm in arms:
        figures = {label: measured(path, arm, clusters, synthetic[label]) for label, path in (("whole_corpus", whole), ("reserved", reserved_run))}
        figures["primary_apart"] = {name: subset(lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, keep) for name, keep in apart}
        figures["guard_apart"] = {name: subset(guard_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, keep) for name, keep in by_cohort}
        out["arms"][arm] = figures
    return out


def what_is_read(student, views, runs):
    """What a scoring reads beside the manifest's members, by SHA-256: every ranking file and every pool of both
    runs, and each judge's store with its log and with the final run's record of what its jobs appended to it.
    `views`: {key: the judge's view}."""
    out = {}
    for run in runs:
        for name in GRADED + ("S",):
            directory = os.path.join(student, "runs", run, "rankings", name)
            for file_name in sorted(os.listdir(directory)):
                out["%s/rankings/%s/%s" % (run, name, file_name)] = student_deliver.sha256_of(os.path.join(directory, file_name))
        for name in GRADED:
            path = os.path.join(student, "runs", run, "pool", name + ".jsonl")
            if not os.path.isfile(path):
                raise SystemExit("refused: %s is not there" % path)
            out["%s/pool/%s.jsonl" % (run, name)] = student_deliver.sha256_of(path)
    import final_writers
    for key, view in sorted(views.items()):
        for name, path in [("judges/%s/judge/%s" % (key, name), os.path.join(view, "judge", name)) for name in ("grades.jsonl", "runs.jsonl")] + [
                ("final/appended/%s.jsonl" % key, final_writers.record_path(student, key))]:
            if os.path.isfile(path):
                out[name] = student_deliver.sha256_of(path)
    return out


def embedded_from(student, setting, models, chosen, directory):
    """Refuses unless every table of vectors that a run of the setting ranks with says it was embedded from one
    model directory for each model of `models` (embed.py's record of a table names the directory): the queries'
    tables, which are embedded after the manifest, from the directory the corpus's tables, which the manifest
    holds, were embedded from; and for the model `chosen` that directory is `directory`, the chosen run's delivered
    directory. The reserved run's R, T and H are the whole run's by links, and so must its corpora's vectors be."""
    tables = {setting.whole: ("chronicle/texts", "haystack/texts", "queries/R", "queries/T", "queries/H", "queries/S"), setting.reserved: ("queries/S",)}
    for model in models:
        of_the_corpus = None
        for run, names in tables.items():
            for name in names:
                path = os.path.join(student, "runs", run, "vectors", model, name + ".json")
                said = os.path.realpath(store.required_json(path)["model_path"])
                if model == chosen and said != os.path.realpath(directory):
                    raise SystemExit("refused: %s does not say that it was embedded from the chosen run's delivered directory" % path)
                of_the_corpus = said if of_the_corpus is None else of_the_corpus
                if said != of_the_corpus:
                    raise SystemExit("refused: %s does not say that it was embedded from the directory the corpus's vectors of %s were embedded from" % (path, model))
        for corpus in ("chronicle", "haystack"):
            if os.path.realpath(os.path.join(student, "runs", setting.reserved, "vectors", model, corpus)) != os.path.realpath(os.path.join(student, "runs", setting.whole, "vectors", model, corpus)):
                raise SystemExit("refused: the reserved run's vectors of %s for model %s are not the whole run's" % (corpus, model))


def accounted(view, judge, runs):
    """Admits a judge's store only if the store's own log (judge/runs.jsonl) accounts for every answer of a pooled
    pair of the runs: a grade that reached the store without a record (a seeded or a copied one) is bound to no
    model and no options. `judge`: the manifest's entry. Refused, with the judge and the count, unless

    - every record of the log for these runs names the judge's model and its checked-in loading options;
    - the first grading of these runs sent every pooled pair of its run (none had an answer before), and each
      later grading sent exactly the pooled pairs of its run that no earlier one of them sent (a record's
      `pairs_sent`: the pooled pairs the store lacked);
    - from that first grading on, the store held at each grading what it held at the one before and what that one
      sent (`pairs_already_graded`: the pairs the whole store held, of any run): no pair entered between them
      without a record;
    - the gradings sent every pooled pair; every pooled pair has an answer in the store; the further answers of
      pooled pairs are as many as the requests of the log's records of asking again for these runs; no pooled
      pair has more than its first answer and the further ones the rule allows.

    Returns the counts."""
    def refuse(what):
        raise SystemExit("refused: %s (%s): %s; its store is not admitted" % (judge["role"], judge["key"], what))
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    pools = {run: set(student_regrade.pooled(os.path.join(view, "runs", run), GRADED)) for run in runs}
    union = set().union(*pools.values())
    log = store.required_lines(os.path.join(view, "judge", "runs.jsonl"))
    of_the_runs = [record for record in log if record["run"] in runs]
    if not of_the_runs:
        refuse("the store's log has no record of the runs %s" % ", ".join(runs))
    other = sum(1 for record in of_the_runs if record["model"] != judge["identity"] or record.get("options") != judge["options"])
    if other:
        refuse("%d records of the store's log for these runs are of another model or of other loading options" % other)
    sent, held_before, gradings, pairs_sent = set(), None, 0, 0
    for record in log[log.index(of_the_runs[0]):]:
        if record.get("asked_again"):
            continue
        if held_before is not None and record["pairs_already_graded"] != held_before:
            refuse("%d pairs entered the store between two gradings without a record of the log" % (record["pairs_already_graded"] - held_before))
        held_before = record["pairs_already_graded"] + record["pairs_sent"]
        if record["run"] in runs:
            lacked = len(pools[record["run"]] - sent)
            if record["pairs_sent"] != lacked:
                refuse("%d pooled pairs of run %s had an answer that no record of the log accounts for when it was graded" % (lacked - record["pairs_sent"], record["run"]))
            sent |= pools[record["run"]]
            gradings += 1
            pairs_sent += record["pairs_sent"]
    if sent != union:
        refuse("%d pooled pairs were sent by no grading of the log" % len(union - sent))
    answers = student_regrade.answers_of(store.required_lines(os.path.join(view, "judge", "grades.jsonl")), prompt)
    if any(pair not in answers for pair in union):
        refuse("%d pooled pairs have no answer in the store" % sum(1 for pair in union if pair not in answers))
    further = sum(answers[pair] - 1 for pair in union)
    again = [record for record in of_the_runs if record.get("asked_again")]
    requests = sum(record["requests"] for record in again)
    if further != requests:
        refuse("%d further answers of pooled pairs in the store and %d requests in the log's records of asking again: %d answers are of no record" % (further, requests, abs(further - requests)))
    # No pooled pair (every query of R, T and H has too few candidates): nothing to account for, and no exception.
    most = max((answers[pair] for pair in union), default=0)
    if most > 1 + student_regrade.FURTHER_REQUESTS:
        refuse("a pooled pair has %d answers, more than its first and %d further ones" % (most, student_regrade.FURTHER_REQUESTS))
    return {"pooled_pairs": len(union), "gradings": gradings, "pairs_sent": pairs_sent, "records_of_asking_again": len(again), "further_answers": further}


def bound(student, view, judge, runs):
    """Admits a judge's store only if its answers of pooled pairs are those that the final run's own jobs appended
    to it under this judge (final_writers.py: each merge of a grading and each re-asking records the bytes it
    appended to the store's file, their place and their SHA-256, with the judge's model and loading options). The
    store's log counts answers and does not say which they are: another judge's answers to the same pairs pass
    every count. Refused, with the judge and the count, unless

    - every record of the final run for this store names this judge, its model and its checked-in options;
    - the bytes each record names are in the store's file, at that place, with that SHA-256;
    - every answer of a pooled pair lies in such bytes: the pair's first in those of a grading, each further one in
      those of a re-asking that names the pair and the number of the request;
    - every answer before a pair's last holds no grade: a pair with a grade is never asked again.

    Returns the counts."""
    import final_writers

    def refuse(what):
        raise SystemExit("refused: %s (%s): %s; its store is not admitted" % (judge["role"], judge["key"], what))
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    union = set().union(*(set(student_regrade.pooled(os.path.join(view, "runs", run), GRADED)) for run in runs))
    records = store.required_lines(final_writers.record_path(student, judge["key"]))
    other = sum(1 for record in records if (record["judge"], record["model"], record["options"]) != (judge["key"], judge["identity"], judge["options"]))
    if other:
        refuse("%d records of the final run's jobs for this store are of another judge, model or loading options" % other)
    with open(final_writers.store_path(view), "rb") as handle:
        data = handle.read()
    end = 0
    for record in records:
        if not end <= record["start"] <= record["end"] <= len(data) or hashlib.sha256(data[record["start"]:record["end"]]).hexdigest() != record["sha256"]:
            refuse("the bytes %d to %d of its store are not those that the final run's record of a %s of run %s says it appended" % (record["start"], record["end"], record["kind"], record["run"]))
        end = record["end"]
    answers, place, unrecorded, offset = {}, 0, 0, 0
    for raw in data.splitlines(keepends=True):
        line = json.loads(raw)
        key = (line["query_id"], line["piece_id"])
        if line["prompt"] == prompt and key in union:
            while place < len(records) and records[place]["end"] <= offset:
                place += 1
            record = records[place] if place < len(records) and records[place]["start"] <= offset else None
            unrecorded += record is None
            answers.setdefault(key, []).append((line, record))
        offset += len(raw)
    if unrecorded:
        refuse("%d answers of pooled pairs were appended by no recorded job of the final run" % unrecorded)
    misplaced = sum(1 for key, each in answers.items() if each[0][1]["kind"] != final_writers.GRADING
                    or any(record["kind"] != final_writers.AGAIN or [key[0], key[1], line.get("attempt")] not in record["requests"] for line, record in each[1:]))
    if misplaced:
        refuse("%d pooled pairs have a first answer that is of no recorded grading, or a further one that is of no recorded request" % misplaced)
    replaced = sum(1 for each in answers.values() if any(line["grade"] is not None for line, _ in each[:-1]))
    if replaced:
        refuse("%d pooled pairs were asked again though an earlier answer of theirs had a grade" % replaced)
    return {"records_of_the_final_run_s_jobs": len(records), "answers_of_pooled_pairs_bound_to_them": sum(len(each) for each in answers.values())}


def admitted_view(student, setting, manifest, judge, runs):
    """A judge's view for the final reading, after the checks that it is that judge's and of these runs: its model
    is the manifest's; it was given the manifest's loading options; its store was made on the manifest's exports
    of the corpora; its runs are the unit's; and, where the setting says so (always in the final test), its log
    accounts for every answer of a pooled pair (accounted) and those answers are the bytes that the final run's
    own jobs appended under this judge (bound). Returns (the view, what the log accounts for or None)."""
    who = "%s (%s)" % (judge["role"], judge["key"])
    view = judge_view(student, judge["key"])
    if store.required_json(os.path.join(view, "identity.json")) != judge["identity"]:
        raise SystemExit("refused: the view of %s is not of its model" % who)
    if store.required_json(student_judge.options_path(view)) != judge["options"]:
        raise SystemExit("refused: the view of %s does not have the judge's checked-in loading options (%s)" % (who, judge["options_file"]))
    if store.required_json(os.path.join(view, "judge", "exports.json")) != manifest["corpus_exports"]:
        raise SystemExit("refused: the store of %s was made on other exports of the corpora than the manifest's" % who)
    for run in runs:
        for name in student_judge.SHARED:
            if os.path.realpath(os.path.join(view, "runs", run, name)) != os.path.realpath(os.path.join(student, "runs", run, name)):
                raise SystemExit("refused: the view of %s of run %s is not of the unit's run (%s)" % (who, run, name))
    return view, dict(accounted(view, judge, runs), **bound(student, view, judge, runs)) if setting.accounted else None


def rule_outcome(figures):
    """The outcome of the rule for one arm by one judge's grades, from the arm's folded figures on the whole
    corpus (the plan's section 6 and A11): the conditions hold (all three, on the interval that resamples
    clusters, under every grade a pair without one could have); or a loss is shown (the primary measure's
    interval lies below -1.0 point, under every such grade); or neither is shown, NOT_SHOWN: a condition does not
    hold under some grade and no loss on the primary measure is shown under every grade. That covers a primary
    measure that is not decided at this number of queries, and also a confirming measure or a guard that is not
    held, or a measure of which no query has a value: the arm's figures say which (`outcome`, A11's words for
    each measure), and the report names it."""
    if all(held(value) for value in figures["conditions_on_the_clustered_interval"].values()):
        return THE_CONDITIONS_HOLD
    if figures["outcome_on_the_clustered_interval"]["primary"] == LOSS_SHOWN:
        return LOSS_SHOWN
    return NOT_SHOWN


def verdict_of(outcomes):
    """The verdict for one width (the owner's decision, the plan's 12.8): the student is proposed only if the
    conditions hold by the grades of each judge that decides. `outcomes`: {role: (whether the judge decides, its
    outcome)}. Nothing is averaged or pooled across judges; the outcome of a judge that does not decide stands
    beside."""
    deciding = {role: outcome for role, (decides, outcome) in outcomes.items() if decides}
    return {"verdict": PROPOSED if deciding and all(outcome == THE_CONDITIONS_HOLD for outcome in deciding.values()) else NOT_PROPOSED,
            "by": deciding, "beside": {role: outcome for role, (decides, outcome) in outcomes.items() if not decides}}


def scoring(setting, student_dir):
    """The one scoring of a setting's two runs (final_prepare.FINAL for the final test). It reads the manifest and
    nothing else for what to score: every member is computed again (final_prepare.verified_manifest); each slice
    of each run must hold a ranking of exactly the manifest's lists; every model's vectors must say that they are of
    one directory, the corpus's (which the manifest holds) and the queries', and the chosen model's of the delivered
    directory; each of the manifest's three judges must have its view, of its model, with
    its checked-in loading options, of these runs, and a store that its own log accounts for (accounted) and whose
    answers are those the final run's own jobs appended under that judge (bound); a judge
    with a pooled pair that has no answer, or one that can still be asked again, is a part that is missing, and
    a refusal. It scores the manifest's arms by each judge's grades, by one code (the reading under each grade a
    pair without one could have, for each judge by itself: no judge's grade fills another's pair). A judge with
    more pairs without a grade than that reading is made for has no figures: its outcome is TOO_MANY, of its own
    kind. The outcome of the rule is named for each judge and width, and the verdict for each width: proposed
    only if the conditions hold by the grades of both judges that decide. The result is written once: where it
    exists, nothing is scored.

    Before anything is measured, what is read beside the manifest's members (rankings, pools, each judge's store
    and its log) is recorded by SHA-256 in <result>.started.json. A stop between that and the result leaves that
    record and no result; a later call then goes on only if every one of those files is as the record says. The
    reading is a function of the manifest's members and of those files (the measures and the resamplings are
    seeded), so that call computes the figures the first would have written: it completes the first scoring and
    is no second one. If a file differs, it refuses and names it; what is done then is the coordinator's to say.
    Returns the result."""
    import final_prepare
    student = final_prepare.unit_dir(student_dir, setting)
    result = os.path.join(student, "final", setting.result)
    if os.path.exists(result):
        raise SystemExit("refused: %s exists; a run is scored once" % result)
    manifest = final_prepare.verified_manifest(setting, student)
    arms, runs = manifest["arms"], (setting.whole, setting.reserved)
    for run in runs:
        for name in GRADED + ("S",):
            ranked, wanted = final_prepare.ranking_arms(os.path.join(student, "runs", run), name), set(manifest["rankings"])
            if ranked != wanted:
                raise SystemExit("refused: run %s, slice %s: the rankings are not the manifest's (without a ranking: %s; not in the manifest: %s)" % (
                    run, name, ", ".join(sorted(wanted - ranked)) or "none", ", ".join(sorted(ranked - wanted)) or "none"))
    chosen_run = manifest["choice"]["run"]
    embedded_from(student, setting, final_prepare.corpus_models(chosen_run), os.path.basename(chosen_run), os.path.join(student, chosen_run, "delivered"))
    views, logs, states = {}, {}, {}
    for judge in manifest["judges"]:
        key = judge["key"]
        views[key], logs[key] = admitted_view(student, setting, manifest, judge, runs)
        states[key] = grading_state(views[key], runs, GRADED)
        # A pooled pair without an answer, or one that can still be asked again, is a part that is missing.
        if states[key]["state"] in (NOT_THERE, CAN_BE_ASKED):
            raise SystemExit("refused: %s (%s): %s (%d pairs without a grade, %d of them after their further requests)" % (
                judge["role"], key, states[key]["state"], len(states[key]["pairs_without_a_grade"]), states[key]["of_them_after_their_further_requests"]))
    reads = what_is_read(student, views, runs)
    started_path = result[:-len(".json")] + ".started.json"
    if os.path.exists(started_path):
        earlier = store.read_json(started_path)
        differs = final_prepare.manifest_differences(earlier["reads"], reads, "")
        if differs:
            raise SystemExit("refused: a scoring began at %s and what it read is not what is there now: %s" % (earlier["started_at"], json.dumps(differs)))
    else:
        store.write_json(started_path, {"started_at": utc_now(), "of": manifest["of"], "reads": reads})
    whole = os.path.join(student, "runs", setting.whole)
    meta = {line["id"]: line for line in store.required_lines(os.path.join(whole, "queries", "meta.jsonl"))}
    held_by_a_passage = {line["id"] for line in store.required_lines(os.path.join(whole, "results", "audit-queries.jsonl")) if line["passages"]}
    job = (setting.whole, setting.reserved, [arm for arm in arms if arm != benchmark_eval.BASELINE], meta, held_by_a_passage)
    # Every judge's measures side by side; then each judge's figures.
    prepared = {key: None if states[key]["state"] == TOO_MANY else assignments_of(student, views[key], runs, states[key]["pairs_without_a_grade"], key) for key in views}
    measure_all([(directory, run) for copies in prepared.values() if copies is not None for _, directory in copies[1] for run in runs])
    chosen = os.path.basename(chosen_run)
    judges, outcomes = [], {width: {} for width in FINAL_WIDTHS}
    for judge in manifest["judges"]:
        key, state = judge["key"], states[judge["key"]]
        entry = {"role": judge["role"], "judge": key, "decides": judge["decides"], "judge_model": judge["identity"], "options_file": judge["options_file"],
                 "the_log_accounts_for": logs[key], "state": state["state"], "pairs_without_a_grade": len(state["pairs_without_a_grade"]),
                 "most_pairs_the_reading_under_each_grade_is_made_for": MOST_PAIRS_WITHOUT_GRADE, "arms_the_pairs_touch": state["arms"]}
        if prepared[key] is None:
            entry.update({"withheld": True, "assignments_measured": 0, "under": None, "arms": None})
        else:
            root, copies = prepared[key]
            folded, under, assignments = figures_of(copies, final_figures, job)
            if root is not None:
                shutil.rmtree(root)
            entry.update(dict({"withheld": False, "assignments_measured": assignments, "under": under}, **folded))
        entry["outcomes"] = {width: TOO_MANY if entry["withheld"] else rule_outcome(entry["arms"]["%s-%s" % (chosen, width)]["whole_corpus"]) for width in FINAL_WIDTHS}
        for width in FINAL_WIDTHS:
            outcomes[width][judge["role"]] = (judge["decides"], entry["outcomes"][width])
        judges.append(entry)
    out = {"written_at": utc_now(), "of": manifest["of"], "run": setting.whole, "reserved_run": setting.reserved, "baseline": benchmark_eval.BASELINE,
           "bootstrap": {"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED},
           "manifest_sha256": student_deliver.sha256_of(os.path.join(student, "final", "manifest.json")), "manifest_arms": arms, "manifest_commit": manifest["scripts"]["commit"],
           "delivered_identity": manifest["delivered"]["identity"], "chosen_model": chosen, "widths": list(FINAL_WIDTHS),
           "the_rule_is_read_on": "the interval that resamples clusters (conditions_on_the_clustered_interval, outcome_on_the_clustered_interval), on the whole corpus, for the chosen model at each width",
           "the_stores_are_admitted_by_their_logs": setting.accounted,
           "verdict": {width: verdict_of(outcomes[width]) for width in FINAL_WIDTHS}, "judges": judges}
    if os.path.exists(result):
        raise SystemExit("refused: %s exists; a run is scored once" % result)
    store.write_json(result, out)
    return out


def final_reading(setting, student_dir):
    """scoring(), under an exclusive claim of the scoring (store.claim: <student-dir>/final/<the result's name>.claim),
    made before anything the scoring reads is read: of two calls started together one scores and the other is
    refused, whatever the record of a scoring that began says. The claim ends with the call, also when it refuses;
    a claim that a killed process left is a refusal that names it. Returns the result."""
    import final_prepare
    directory = os.path.join(final_prepare.unit_dir(student_dir, setting), "final")
    if not os.path.isdir(directory):
        raise SystemExit("refused: %s is not there; nothing is scored without the manifest" % os.path.join(directory, "manifest.json"))
    claim = os.path.join(directory, setting.result[:-len(".json")] + ".claim")
    store.claim(claim, "the scoring of %s" % final_prepare.kind_of(setting))
    try:
        return scoring(setting, student_dir)
    finally:
        store.release(claim)


def final(arguments):
    import final_prepare
    out = final_reading(final_prepare.FINAL, arguments.student_dir)
    print(json.dumps(dict(out, judges=[{name: value for name, value in judge.items() if name not in ("under", "arms")} for judge in out["judges"]]), indent=1))


def choose(arguments):
    student = store.require_data_dir(arguments.student_dir)
    path = os.path.join(student, "choice.json")
    if os.path.exists(path):
        raise SystemExit("refused: a choice is recorded; it is recorded once")
    view = judge_view(student, arguments.judge)
    figures = store.required_json(os.path.join(view, "runs", arguments.run, "results", "student.json"))
    if figures["judge"] != arguments.judge:
        raise SystemExit("refused: the figures were read from another judge's grades")
    recipes, seeds = arguments.recipes.split(","), [int(seed) for seed in arguments.seeds.split(",")]
    # Under each assignment of the grades that pairs without one could have; one assignment when there is none.
    assignments = {label: under["models"] for label, under in figures["under"].items()} if figures.get("under") else {"": figures["models"]}
    verdicts, per_seed, recipe = recipes_under(assignments, recipes, seeds)
    chosen = None
    if recipe is not None:
        run = "%s/%s-s%d" % (arguments.train, recipe, CHOSEN_SEED)
        record, differences = student_deliver.delivered_record(os.path.join(student, run))
        if differences:
            raise SystemExit("refused: the chosen run's delivered directory is not as it was recorded before it was scored: %s" % json.dumps(differences))
        chosen = {"recipe": recipe, "seed": CHOSEN_SEED, "run": run, "delivered_identity": record["identity"],
                  "delivered_files": {name: entry["sha256"] for name, entry in record["files"].items()}}
    out = {"recorded_at": utc_now(), "chosen": chosen, "judge": arguments.judge, "judge_model": figures["judge_model"], "recipes": verdicts, "seeds": per_seed,
           "pairs_without_a_grade": figures.get("pairs_without_a_grade", 0), "assignments_of_their_grades": len(assignments),
           "rule": "the benchmark's three conditions at 256 for each seed (its interval over single queries); the mean over seeds of the primary difference at 256 on the reserved run at least %.1f; "
                   "among eligible recipes the largest mean primary difference at 256; the checkpoint of seed %d; where pairs stay without a grade, each of these under every grade they could have" % (
                       MIN_RESERVED_PRIMARY_POINTS, CHOSEN_SEED),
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
    two.add_argument("--data-dir", required=True, help="the benchmark's data directory (its dataset of queries is not opened: clusters_of)")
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
    five = commands.add_parser("clusters")
    five.add_argument("--data-dir", required=True, help="the benchmark's data directory (its tuning run's tables give the ids)")
    five.add_argument("--student-dir", required=True)
    five.add_argument("--scan", required=True, help="the scan whose components are the families")
    five.add_argument("--from", dest="source", required=True, help="a table of the tuning rows alone: a query's id and its cluster on each line")
    four = commands.add_parser("final")
    four.add_argument("--student-dir", required=True)
    arguments = parser.parse_args()
    {"graded": graded, "read": read, "choose": choose, "final": final, "clusters": tuning_clusters}[arguments.command](arguments)


if __name__ == "__main__":
    main()
