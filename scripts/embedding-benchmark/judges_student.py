#!/usr/bin/env python3
"""The student unit's tuning figures as each of several judges' grades give them (unit J2, second part): the same
reading as student_rule.py's `read`, made by its functions on a judge's view of the unit's two frozen tuning runs
(the whole-corpus run and the reserved run), so that every judge is read by one code over the same files. The
choice of the unit is recorded and is not read or written here: what a further judge's grades "would have" chosen
is stated as that and nothing else.

    read    the figures of one judge's view: for each model at 256 and 128 the three measures in both runs with
            both intervals and the rule's conditions, the primary measure without the queries whose text a training
            passage holds (A2), and each recipe's eligibility and means by these grades. Every pooled pair must
            have an answer in the judge's store. A pair whose last answer has no grade (after it was asked again:
            student_regrade.py, the plan's 12.7) is handled as 12.7 says: a figure is computed under every grade
            such a pair could have and one that differs is kept as its least and most value; a condition or an
            eligibility counts as held only if it holds under every grade. How, for any number of such pairs:
            `envelope` below. Writes <view>/runs/<run>/results/judges-student.json.
    check   reads a view that has no pair without a grade by the code that handles such pairs, and counts the
            figures that differ from what `read` wrote (none may).
    tables  prints the tables of several judges side by side, as Markdown, from what `read` wrote (--views
            <label>=<view>, the first being the judge whose grades the unit's choice was made by).

Standard output holds aggregates and names of arms: no query, no piece, no id.
"""

import argparse
import itertools
import json
import multiprocessing
import os
import subprocess
import sys

import benchmark_eval
import measure
import store
import student_judge
import student_regrade
import student_rule

GRADED = ("R", "T", "H")
WIDTHS = ("256", "128")
RUNS = (("whole_corpus", "whole corpus"), ("reserved", "reserved run"))
# Queries that have a value of the measure under one grade of a missing pair and none under another are taken in
# every combination; more of them than this in one measure is refused.
MOST_QUERIES_THAT_COME_AND_GO = 3
WORKERS = 32
# Two computations of one figure in another order of the same sums count as the same within this.
SAME_FIGURE = 1e-12
POINTS = benchmark_eval.POINTS
WITHOUT = "primary_without_the_queries_a_training_passage_holds"
ONLY = "primary_of_the_queries_a_training_passage_holds"


# --- pure -----------------------------------------------------------------------------------------------------------

def fold(values):
    """One value for the same figure under several assignments of the missing grades: the value when it is the
    same under all; of numbers that differ {"least", "most"}; of conditions that differ {"under_every_grade":
    False} (a condition counts as held only if it holds under every grade); of dictionaries the fold of each
    key; of anything else that differs {"differs": the distinct values}."""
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
    """Whether a folded condition counts as held: under every grade the pair could have."""
    return value["under_every_grade"] if isinstance(value, dict) else value


def recipes_of(models, recipes, seeds):
    """{recipe: student_rule.recipe_verdict} by one judge's figures (the unit's rule of eligibility, read at 256),
    and the recipe these grades would put first. `models`: {model: {width: figures}} of one assignment."""
    verdicts = {}
    for recipe in recipes:
        per_seed = {}
        for seed in seeds:
            figures = models.get("%s-s%d" % (recipe, seed), {}).get("256")
            per_seed[seed] = None if not figures or figures["whole_corpus"] is None or figures["reserved"] is None else {
                "conditions": figures["whole_corpus"]["conditions"], "primary": figures["whole_corpus"]["primary"]["difference"], "reserved_primary": figures["reserved"]["primary"]["difference"]}
        verdicts[recipe] = student_rule.recipe_verdict(per_seed)
    return {"recipes": verdicts, "first_by_these_grades": student_rule.chosen_recipe(verdicts, recipes)}


def envelope(order, fixed, variants, clusters, value):
    """The least and the most of a comparison of an arm with the baseline over every grade the missing pairs could
    have, and the comparisons under the grades that are worst for the arm (a condition holds under every grade
    exactly when it holds there: the difference and both ends of both intervals do not fall when a query's
    difference rises, the resamples being the same).

    `order`: the queries of the measure in the order the comparison takes them; `fixed`: {query: {arm: nDCG}} of
    the queries no missing pair touches; `variants`: {query: [{arm: nDCG} under each combination of grades of the
    missing pairs of that query]}; `value`: the arm's figure of a query from such a dictionary. A query whose
    baseline has no value (its pool holds nothing above grade 0) is left out, as measure.py leaves it out; the
    queries that are left out under some grades only are taken in every combination.
    Returns (None, []) when no query has a value under any grade; else ({name: value or {"least", "most"}}, the
    comparisons under the worst grades)."""
    baseline = benchmark_eval.BASELINE

    def difference(values):
        return value(values) - values[baseline]

    come_and_go = [query for query in order if query in variants and len({values[baseline] is None for values in variants[query]}) > 1]
    if len(come_and_go) > MOST_QUERIES_THAT_COME_AND_GO:
        raise SystemExit("refused: %d queries have a value under some grades of a missing pair only" % len(come_and_go))
    worst, every = [], []
    for combination in itertools.product(*(variants[query] for query in come_and_go)):
        chosen = dict(zip(come_and_go, combination))
        for pick in (min, max):
            rows = []
            for query in order:
                if query in chosen:
                    values = chosen[query]
                elif query in variants:
                    values = variants[query][0] if variants[query][0][baseline] is None else pick(variants[query], key=difference)
                else:
                    values = fixed[query]
                if values[baseline] is not None:
                    rows.append((value(values), values[baseline], clusters[query]))
            if rows:
                comparison = student_rule.both_intervals([row[0] for row in rows], [row[1] for row in rows], [row[2] for row in rows])
                comparison["scored_queries"] = len(order)
                comparison["scored_queries_without_a_value"] = len(order) - len(rows)
                every.append(comparison)
                if pick is min:
                    worst.append(comparison)
            if not any(query in variants for query in order if query not in chosen):
                break
    if not every:
        return None, []
    return fold(every), worst


# --- reading --------------------------------------------------------------------------------------------------------

def figures_of(job):
    """The figures of one data directory (a judge's view, or a scratch copy of it under one assignment)."""
    directory, run, reserved, models, clusters, held_by_a_passage, recipes, seeds = job
    whole, reserved_run = os.path.join(directory, "runs", run), os.path.join(directory, "runs", reserved)
    primary_lines = [line for name in ("R", "T") for line in student_rule.per_query_of(whole).get(name, {}).values()]
    synthetic = {label: {query["id"]: query["target_group"] for query in store.read_lines(os.path.join(path, "queries", "S.jsonl"))} for label, path in (("whole_corpus", whole), ("reserved", reserved_run))}
    out = {}
    for model in models:
        out[model] = {}
        for width in WIDTHS:
            arm = "%s-%s" % (model, width)
            figures = {label: student_rule.measured(path, arm, clusters, synthetic[label]) for label, path in (("whole_corpus", whole), ("reserved", reserved_run))}
            if figures["whole_corpus"] is not None:
                figures[WITHOUT] = student_rule.subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] not in held_by_a_passage)
                figures[ONLY] = student_rule.subset(primary_lines, "ndcg", arm, benchmark_eval.BASELINE, clusters, lambda line: line["id"] in held_by_a_passage)
            out[model][width] = figures
    return {"models": out, "by_these_grades": recipes_of(out, recipes, seeds),
            "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": sum(1 for line in primary_lines if line["id"] in held_by_a_passage)}


def measure_in(directory, runs):
    """Measures the runs of a data directory, side by side."""
    script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "measure.py")
    return [subprocess.Popen([sys.executable, script, "--data-dir", directory, "--run", run, "--slices", "R,T,H,S"], stdout=subprocess.DEVNULL) for run in runs]


def values_under(job):
    """{slice: [(query id, {arm: nDCG})] in the slice's order} of one run with the grades of one assignment."""
    run, grades, arms = job
    out = {}
    for name in GRADED:
        part = measure.graded_slice(run, name, grades)
        if part["counts"]["pairs_ungraded"]:
            raise SystemExit("refused: a pair of %s has no grade under an assignment" % name)
        out[name] = [(query["id"], {arm: part["ndcg"][arm][query["id"]] for arm in arms}) for query in part["usable"]]
    return out


def compared(job):
    return envelope(*job[:4], value=job[4])


class Mean:
    """The figure of a recipe: the mean of its seeds' arms (the difference of the means is the mean of the
    differences the unit's rule reads)."""

    def __init__(self, arms):
        self.arms = arms

    def __call__(self, values):
        return sum(values[arm] for arm in self.arms) / len(self.arms)


class One:
    def __init__(self, arm):
        self.arm = arm

    def __call__(self, values):
        return values[self.arm]


def confirming_of(run, arm, synthetic):
    """The confirming measure of one arm in one measured run, as student_rule.measured gives it: it reads no grade."""
    lines = list(student_rule.per_query_of(run).get("S", {}).values())
    baseline = benchmark_eval.BASELINE
    comparison = student_rule.both_intervals([line["found"][arm] for line in lines], [line["found"][baseline] for line in lines], [synthetic[line["id"]] for line in lines])
    theirs = store.read_json(os.path.join(run, "results", "metrics.json"))["slices"]["S"]["recall"][arm]
    if (theirs["queries"], theirs["difference"], theirs["low"], theirs["high"]) != (comparison["queries"], comparison["difference"], comparison["low"], comparison["high"]):
        raise SystemExit("refused: the comparison made here is not measure.py's")
    comparison.update({"scored_queries": len(lines), "scored_queries_without_a_value": 0})
    return comparison


def under_every_grade(view, runs, lines, missing, models, clusters, held_by_a_passage, recipes, seeds):
    """The figures of a view some of whose pooled pairs have no grade (`missing`; none is allowed too): each
    figure over every grade those pairs could have. The same tree as figures_of's, without the figures that count
    a query without a value as zero."""
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    grades = {(line["query_id"], line["piece_id"]): line["grade"] for line in lines if line["prompt"] == prompt}
    arms = [benchmark_eval.BASELINE] + ["%s-%s" % (model, width) for model in models for width in WIDTHS]
    labels = dict(zip(("whole_corpus", "reserved"), runs))
    touched, jobs = {}, []
    for label, run in labels.items():
        directory = os.path.join(view, "runs", run)
        of_query = {}
        for name in GRADED:
            for pair in store.read_lines(os.path.join(directory, "pool", name + ".jsonl")):
                if (pair["query_id"], pair["piece_id"]) in missing:
                    of_query.setdefault((name, pair["query_id"]), []).append((pair["query_id"], pair["piece_id"]))
        touched[label] = of_query
        combinations = max([len(student_regrade.GRADES) ** len(pairs) for pairs in of_query.values()] + [1])
        for number in range(combinations):
            assigned = dict(grades)
            assigned.update({pair: 0 for pair in missing})
            for pairs in of_query.values():
                every = list(itertools.product(student_regrade.GRADES, repeat=len(pairs)))
                assigned.update(zip(pairs, every[number % len(every)]))
            jobs.append((label, number, (directory, assigned, arms)))
    with multiprocessing.Pool(min(WORKERS, len(jobs))) as workers:
        results = workers.map(values_under, [job for _, _, job in jobs])
    values = {}
    for (label, number, _), result in zip(jobs, results):
        values.setdefault(label, {})[number] = result
    tasks, names = [], []
    for label, run in labels.items():
        first = values[label][0]
        for measure_name, slices in (("primary", ("R", "T")), ("guard", ("H",))):
            order = [(name, query) for name in slices for query, _ in first[name]]
            fixed = {(name, query): of_arms for name in slices for query, of_arms in first[name] if (name, query) not in touched[label]}
            variants = {}
            for (name, query), pairs in touched[label].items():
                if name in slices:
                    variants[(name, query)] = [dict(values[label][number][name])[query] for number in range(len(student_regrade.GRADES) ** len(pairs))]
            of_cluster = {(name, query): clusters[query] for name, query in order}
            subsets = [("", order)]
            if label == "whole_corpus" and measure_name == "primary":
                subsets += [(WITHOUT, [key for key in order if key[1] not in held_by_a_passage]), (ONLY, [key for key in order if key[1] in held_by_a_passage])]
            for subset_name, chosen in subsets:
                for model in models:
                    for width in WIDTHS:
                        names.append((label, measure_name, subset_name, model, width))
                        tasks.append((chosen, fixed, variants, of_cluster, One("%s-%s" % (model, width))))
                if not subset_name and measure_name == "primary":
                    for recipe in recipes:
                        names.append((label, "recipe", "", recipe, "256"))
                        tasks.append((chosen, fixed, variants, of_cluster, Mean(["%s-s%d-256" % (recipe, seed) for seed in seeds])))
    with multiprocessing.Pool(min(WORKERS, len(tasks))) as workers:
        compared_all = dict(zip(names, workers.map(compared, tasks)))
    synthetic = {label: {query["id"]: query["target_group"] for query in store.read_lines(os.path.join(view, "runs", run, "queries", "S.jsonl"))} for label, run in labels.items()}
    out = {}
    for model in models:
        out[model] = {}
        for width in WIDTHS:
            arm, figures = "%s-%s" % (model, width), {}
            for label, run in labels.items():
                confirming = confirming_of(os.path.join(view, "runs", run), arm, synthetic[label])
                row = {"confirming": confirming}
                at_worst = {}
                for measure_name in ("primary", "guard"):
                    row[measure_name], at_worst[measure_name] = compared_all[(label, measure_name, "", model, width)]
                row["conditions"] = {"primary": all(benchmark_eval.within_bounds(comparison) for comparison in at_worst["primary"]),
                                     "confirming": benchmark_eval.within_bounds(confirming),
                                     "guard": all(benchmark_eval.guard_holds(comparison) for comparison in at_worst["guard"])}
                clustered = [[dict(comparison, low=comparison["clustered_low"], high=comparison["clustered_high"]) for comparison in at_worst[name]] for name in ("primary", "guard")]
                row["conditions_on_the_clustered_interval"] = {
                    "primary": all(benchmark_eval.within_bounds(comparison) for comparison in clustered[0]),
                    "confirming": benchmark_eval.within_bounds(dict(confirming, low=confirming["clustered_low"], high=confirming["clustered_high"])),
                    "guard": all(benchmark_eval.guard_holds(comparison) for comparison in clustered[1])}
                figures[label] = row
            figures[WITHOUT] = compared_all[("whole_corpus", "primary", WITHOUT, model, width)][0]
            figures[ONLY] = compared_all[("whole_corpus", "primary", ONLY, model, width)][0]
            out[model][width] = figures
    verdicts = {}
    for recipe in recipes:
        why = []
        for seed in seeds:
            for name in ("primary", "confirming", "guard"):
                if not out["%s-s%d" % (recipe, seed)]["256"]["whole_corpus"]["conditions"][name]:
                    why.append("seed %s: the %s condition does not hold at 256" % (seed, name))
        mean_primary, _ = compared_all[("whole_corpus", "recipe", "", recipe, "256")]
        mean_reserved, reserved_at_worst = compared_all[("reserved", "recipe", "", recipe, "256")]
        if any(comparison["difference"] * POINTS < student_rule.MIN_RESERVED_PRIMARY_POINTS for comparison in reserved_at_worst):
            why.append("the mean primary difference at 256 on the reserved run is below %.1f" % student_rule.MIN_RESERVED_PRIMARY_POINTS)
        verdicts[recipe] = {"eligible": not why, "why_not": why, "mean_primary": mean_primary["difference"], "mean_reserved_primary": mean_reserved["difference"]}

    def least(number):
        return number["least"] if isinstance(number, dict) else number

    def most(number):
        return number["most"] if isinstance(number, dict) else number
    eligible = [recipe for recipe in recipes if verdicts[recipe]["eligible"]]
    # A recipe is first by these grades when its least mean is not below any other eligible recipe's most; the
    # earlier in the order of equal ones, as the unit's rule has it. Otherwise the grades do not say which.
    ahead = [recipe for recipe in eligible if all(least(verdicts[recipe]["mean_primary"]) >= most(verdicts[other]["mean_primary"]) for other in eligible if other != recipe)]
    first = None if not eligible else ahead[0] if ahead else {"differs": "with the grades of the pairs without one"}
    primary_order = [(name, query) for name in ("R", "T") for query, _ in values["whole_corpus"][0][name]]
    return {"models": out, "by_these_grades": {"recipes": verdicts, "first_by_these_grades": first},
            "scored_queries_of_R_and_T_whose_text_a_training_passage_holds": sum(1 for _, query in primary_order if query in held_by_a_passage)}


def opened(arguments):
    store.run_name(arguments.run)
    store.run_name(arguments.reserved)
    data, student, view = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir), store.require_data_dir(arguments.view)
    runs = (arguments.run, arguments.reserved)
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    lines = store.read_lines(os.path.join(view, "judge", "grades.jsonl"))
    answered = {(line["query_id"], line["piece_id"]) for line in lines if line["prompt"] == prompt}
    pool = {}
    for run in runs:
        pool.update(student_regrade.pooled(os.path.join(view, "runs", run), GRADED))
    if any(key not in answered for key in pool):
        raise SystemExit("refused: %d pooled pairs have no answer in this judge's store" % sum(1 for key in pool if key not in answered))
    missing = [key for key in student_regrade.without_grade(lines, prompt) if key in pool]
    clusters = student_rule.clusters_of(data, student, arguments.scan)
    held_by_a_passage = {line["id"] for line in store.read_lines(arguments.audit) if line["passages"]}
    recipes, seeds = arguments.recipes.split(","), [int(seed) for seed in arguments.seeds.split(",")]
    return view, runs, lines, pool, missing, arguments.models.split(","), clusters, held_by_a_passage, recipes, seeds


def read(arguments):
    view, runs, lines, pool, missing, models, clusters, held_by_a_passage, recipes, seeds = opened(arguments)
    # measure.py on the view in either case: with every pair graded its figures are the ones read; with a pair
    # without a grade only its confirming measure is read (it leaves that pair's query out, which 12.7 does not).
    if any(process.wait() != 0 for process in measure_in(view, runs)):
        raise SystemExit("refused: a measure failed")
    if not missing:
        figures = figures_of((view, arguments.run, arguments.reserved, models, clusters, held_by_a_passage, recipes, seeds))
    else:
        figures = under_every_grade(view, runs, lines, set(missing), models, clusters, held_by_a_passage, recipes, seeds)
    out = dict(figures, written_at=student_rule.utc_now(), view=os.path.basename(view), run=arguments.run, reserved_run=arguments.reserved, baseline=benchmark_eval.BASELINE,
               judge_model=store.read_json(os.path.join(view, "identity.json")), options=store.read_json(student_judge.options_path(view)), pooled_pairs=len(pool),
               pooled_pairs_without_a_grade=len(missing),
               pairs_without_a_grade_by_run={run: sum(1 for key in missing if key in student_regrade.pooled(os.path.join(view, "runs", run), GRADED)) for run in runs},
               bootstrap={"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED})
    store.write_json(os.path.join(view, "runs", arguments.run, "results", "judges-student.json"), out)
    print(json.dumps({key: value for key, value in out.items() if key != "models"}, indent=1))


def same_figures(one, other, path=()):
    """(how many figures two trees both hold, the paths of those that differ); a figure only one holds is not
    counted."""
    if isinstance(one, dict) and isinstance(other, dict):
        counted, differing = 0, []
        for key in one:
            if key in other:
                more, paths = same_figures(one[key], other[key], path + (key,))
                counted, differing = counted + more, differing + paths
        return counted, differing
    if isinstance(one, float) and isinstance(other, float):
        return 1, ([] if abs(one - other) <= SAME_FIGURE else [path])
    return 1, ([] if one == other else [path])


def check(arguments):
    view, runs, lines, _, missing, models, clusters, held_by_a_passage, recipes, seeds = opened(arguments)
    if missing:
        raise SystemExit("refused: the check is of a view whose every pair has a grade")
    written = store.read_json(os.path.join(view, "runs", arguments.run, "results", "judges-student.json"))
    again = under_every_grade(view, runs, lines, set(), models, clusters, held_by_a_passage, recipes, seeds)
    counted, differing = same_figures({"models": again["models"], "by_these_grades": again["by_these_grades"]}, {"models": written["models"], "by_these_grades": written["by_these_grades"]})
    print(json.dumps({"view": os.path.basename(view), "figures_compared": counted, "figures_that_differ": len(differing), "the_first_of_them": ["/".join(str(part) for part in path) for path in differing[:5]]}))
    sys.exit(0 if not differing else 1)


# --- printing -------------------------------------------------------------------------------------------------------

def points(value):
    """A figure in points; one that a missing grade moves as [its least, its most] where the two differ as printed."""
    if isinstance(value, dict):
        least, most = "%+.2f" % (value["least"] * POINTS), "%+.2f" % (value["most"] * POINTS)
        return least if least == most else "[%s, %s]" % (least, most)
    return "%+.2f" % (value * POINTS)


def count(value):
    return "[%d, %d]" % (value["least"], value["most"]) if isinstance(value, dict) else "%d" % value


def difference(row, clustered):
    text = "%s (%s to %s" % (points(row["difference"]), points(row["low"]), points(row["high"]))
    return text + ("; clustered %s to %s)" % (points(row["clustered_low"]), points(row["clustered_high"])) if clustered else ")")


def marks(conditions):
    return " ".join("%s %s" % (name[0].upper(), "yes" if held(conditions[name]) else "no") for name in ("primary", "confirming", "guard"))


def tables(arguments):
    store.run_name(arguments.run)
    labels, views = zip(*(entry.split("=", 1) for entry in arguments.views.split(",")))
    figures = [store.read_json(os.path.join(store.require_data_dir(view), "runs", arguments.run, "results", "judges-student.json")) for view in views]
    models = arguments.models.split(",")
    print("Runs %s and %s. Views, the first being the judge whose grades the unit's choice was made by:\n" % (arguments.run, figures[0]["reserved_run"]))
    for label, view, of_judge in zip(labels, views, figures):
        print("- %s: `%s`; pooled pairs %d, without a grade %d%s" % (label, os.path.basename(view), of_judge["pooled_pairs"], of_judge["pooled_pairs_without_a_grade"],
              "" if not of_judge["pooled_pairs_without_a_grade"] else " (%s by run): a figure that such a pair's grade moves is given as [its least, its most] where the two differ as printed, and a condition holds only if it holds under every grade" % ", ".join(
                  "%d" % number for number in of_judge["pairs_without_a_grade_by_run"].values())))
    for width in WIDTHS:
        for run, title in RUNS:
            print("\n**%s dimensions, %s: difference to eg2-768 (95 %% interval over single queries; clustered interval), and the rule's conditions by each judge's grades**\n" % (width, title))
            print("| Model | " + " | ".join("%s: R+T nDCG@10 | %s: H nDCG@10 | %s: P, C, G" % (label, label, label) for label in labels) + " |")
            print("|---|" + "---|---|---|" * len(labels))
            for model in models:
                cells = []
                for of_judge in figures:
                    row = of_judge["models"][model][width][run]
                    cells += [difference(row["primary"], True), difference(row["guard"], False), marks(row["conditions"])]
                print("| %s | " % model + " | ".join(cells) + " |")
            some = [of_judge["models"][models[0]][width][run] for of_judge in figures]
            print("\nQueries with a value (scored queries without one): " + "; ".join("%s R+T %s (%s), H %s (%s)" % (
                label, count(row["primary"]["queries"]), count(row["primary"]["scored_queries_without_a_value"]), count(row["guard"]["queries"]), count(row["guard"]["scored_queries_without_a_value"]))
                for label, row in zip(labels, some)) + ".")
    print("\n**The confirming measure, S recall@10 of the target: difference to eg2-768 (95 % interval; clustered interval); it uses no grade and is the same for every judge**\n")
    print("| Model | 256, whole corpus | 256, reserved run | 128, whole corpus | 128, reserved run |\n|---|---|---|---|---|")
    for model in models:
        print("| %s | " % model + " | ".join(difference(figures[0]["models"][model][width][run]["confirming"], True) for width in WIDTHS for run, _ in RUNS) + " |")
    print("\n**The recipes by each judge's grades: eligibility by the unit's rule and the mean primary difference at 256 (whole corpus; reserved run)**\n")
    print("| Recipe | " + " | ".join("%s: eligible | %s: mean at 256 | %s: on the reserved run" % (label, label, label) for label in labels) + " |")
    print("|---|" + "---|---:|---:|" * len(labels))
    for recipe in figures[0]["by_these_grades"]["recipes"]:
        cells = []
        for of_judge in figures:
            verdict = of_judge["by_these_grades"]["recipes"][recipe]
            why = verdict["why_not"] if isinstance(verdict["why_not"], list) else ["not under every grade the missing pairs could have"]
            cells += ["yes" if held(verdict["eligible"]) else "no: " + "; ".join(why), points(verdict["mean_primary"]), points(verdict["mean_reserved_primary"])]
        print("| %s | " % recipe + " | ".join(cells) + " |")
    print("\nThe recipe with the largest mean among the eligible ones, by each judge's grades: " + "; ".join(
        "%s %s" % (label, json.dumps(of_judge["by_these_grades"]["first_by_these_grades"])) for label, of_judge in zip(labels, figures)) + ". The unit's recorded choice is the first judge's and stays.")
    print("\n**R+T nDCG@10 on the whole corpus without the %s scored queries whose text a training passage holds (A2), by judge: difference to eg2-768**\n" % count(
        figures[0]["scored_queries_of_R_and_T_whose_text_a_training_passage_holds"]))
    print("| Model, width | " + " | ".join("%s: all scored queries | %s: without them | %s: those alone" % (label, label, label) for label in labels) + " |")
    print("|---|" + "---|---|---|" * len(labels))
    for model in arguments.apart.split(","):
        for width in WIDTHS:
            cells = []
            for of_judge in figures:
                by = of_judge["models"][model][width]
                cells += [difference(by["whole_corpus"]["primary"], True), difference(by[WITHOUT], True), "" if by[ONLY] is None else difference(by[ONLY], True)]
            print("| %s, %s | " % (model, width) + " | ".join(cells) + " |")
    print("\nQueries with a value, without them and those alone: " + "; ".join("%s %s and %s" % (
        label, count(of_judge["models"][models[0]]["256"][WITHOUT]["queries"]), count(of_judge["models"][models[0]]["256"][ONLY]["queries"])) for label, of_judge in zip(labels, figures)) + ".")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("read")
    one.add_argument("--data-dir", required=True, help="the benchmark's data directory (the tuning queries' asking sessions)")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--view", required=True, help="the judge's view")
    one.add_argument("--run", required=True)
    one.add_argument("--reserved", required=True)
    one.add_argument("--scan", required=True, help="the scan whose components are the families")
    one.add_argument("--audit", required=True, help="the unit's audit of A2 of the run's queries (audit-queries.jsonl)")
    one.add_argument("--models", required=True)
    one.add_argument("--recipes", required=True)
    one.add_argument("--seeds", required=True)
    three = commands.add_parser("check")
    for name in ("--data-dir", "--student-dir", "--view", "--run", "--reserved", "--scan", "--audit", "--models", "--recipes", "--seeds"):
        three.add_argument(name, required=True)
    two = commands.add_parser("tables")
    two.add_argument("--views", required=True, help="<label>=<view directory>, comma-separated")
    two.add_argument("--run", required=True)
    two.add_argument("--models", required=True)
    two.add_argument("--apart", required=True, help="the models whose primary measure is given without the queries a training passage holds")
    arguments = parser.parse_args()
    {"read": read, "tables": tables, "check": check}[arguments.command](arguments)


if __name__ == "__main__":
    main()
