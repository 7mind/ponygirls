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
            student_regrade.py, the plan's 12.7) is handled as 12.7 says: both runs are measured in scratch copies
            of the view under each of the four grades it could have, and a figure that differs is kept as its
            least and most value; a condition or an eligibility counts as held only if it holds under every grade.
            At most MOST_PAIRS such pairs. Writes <view>/runs/<run>/results/judges-student.json.
    tables  prints the tables of several judges side by side, as Markdown, from what `read` wrote (--views
            <label>=<view>, the first being the judge whose grades the unit's choice was made by).

Standard output holds aggregates and names of arms: no query, no piece, no id.
"""

import argparse
import itertools
import json
import multiprocessing
import os
import shutil
import subprocess
import sys

import benchmark_eval
import store
import student_judge
import student_regrade
import student_rule

GRADED = ("R", "T", "H")
WIDTHS = ("256", "128")
RUNS = (("whole_corpus", "whole corpus"), ("reserved", "reserved run"))
MOST_PAIRS = 2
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


def read(arguments):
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
    if len(missing) > MOST_PAIRS:
        raise SystemExit("refused: %d pooled pairs are without a grade (at most %d are handled)" % (len(missing), MOST_PAIRS))
    clusters = student_rule.clusters_of(data, student, arguments.scan)
    held_by_a_passage = {line["id"] for line in store.read_lines(arguments.audit) if line["passages"]}
    recipes, seeds = arguments.recipes.split(","), [int(seed) for seed in arguments.seeds.split(",")]
    common = (arguments.run, arguments.reserved, arguments.models.split(","), clusters, held_by_a_passage, recipes, seeds)
    if not missing:
        waiting = measure_in(view, runs)
        if any(process.wait() != 0 for process in waiting):
            raise SystemExit("refused: a measure failed")
        folded, assignments = figures_of((view,) + common), 1
    else:
        root = os.path.join(view, "scratch", "missing-grades-%d" % os.getpid())
        os.makedirs(root, mode=0o700)
        copies, waiting = [], []
        for assignment in itertools.product(student_regrade.GRADES, repeat=len(missing)):
            scratch = os.path.join(root, "".join(str(grade) for grade in assignment))
            os.makedirs(os.path.join(scratch, "judge"), mode=0o700)
            os.chmod(scratch, 0o700)
            shutil.copyfile(os.path.join(view, "judge", "exports.json"), os.path.join(scratch, "judge", "exports.json"))
            given = dict(zip(missing, assignment))
            store.write_lines(os.path.join(scratch, "judge", "grades.jsonl"), [dict(line, grade=given[(line["query_id"], line["piece_id"])])
                                                                              if line["grade"] is None and (line["query_id"], line["piece_id"]) in given else line for line in lines])
            for run in runs:
                os.makedirs(os.path.join(scratch, "runs", run, "results"), mode=0o700)
                for name in student_judge.SHARED:
                    os.symlink(os.path.realpath(os.path.join(view, "runs", run, name)), os.path.join(scratch, "runs", run, name))
            copies.append(scratch)
            waiting.extend(measure_in(scratch, runs))
        if any(process.wait() != 0 for process in waiting):
            raise SystemExit("refused: a measure under an assignment of the missing grades failed")
        with multiprocessing.Pool(len(copies)) as workers:
            every = workers.map(figures_of, [(scratch,) + common for scratch in copies])
        folded, assignments = fold(every), len(copies)
        shutil.rmtree(root)
    out = dict(folded, written_at=student_rule.utc_now(), view=os.path.basename(view), run=arguments.run, reserved_run=arguments.reserved, baseline=benchmark_eval.BASELINE,
               judge_model=store.read_json(os.path.join(view, "identity.json")), options=store.read_json(student_judge.options_path(view)), pooled_pairs=len(pool),
               pooled_pairs_without_a_grade=len(missing), assignments_of_the_missing_grades_measured=assignments,
               bootstrap={"resamples": benchmark_eval.BOOTSTRAP_RESAMPLES, "seed": benchmark_eval.BOOTSTRAP_SEED})
    store.write_json(os.path.join(view, "runs", arguments.run, "results", "judges-student.json"), out)
    print(json.dumps({key: value for key, value in out.items() if key != "models"}, indent=1))


# --- printing -------------------------------------------------------------------------------------------------------

def points(value):
    """A figure in points; one that differs with a missing grade as its least and most value."""
    if isinstance(value, dict):
        return "%+.2f to %+.2f" % (value["least"] * POINTS, value["most"] * POINTS)
    return "%+.2f" % (value * POINTS)


def count(value):
    return "%d to %d" % (value["least"], value["most"]) if isinstance(value, dict) else "%d" % value


def difference(row, clustered):
    text = "%s (%s to %s" % (points(row["difference"]), points(row["low"]), points(row["high"]))
    return text + ("; clustered %s to %s)" % (points(row["clustered_low"]), points(row["clustered_high"])) if clustered else ")")


def marks(conditions):
    return " ".join("%s %s" % (name[0].upper(), "yes" if held(conditions[name]) else "no") for name in ("primary", "confirming", "guard"))


def tables(arguments):
    labels, views = zip(*(entry.split("=", 1) for entry in arguments.views.split(",")))
    figures = [store.read_json(os.path.join(store.require_data_dir(view), "runs", arguments.run, "results", "judges-student.json")) for view in views]
    models = arguments.models.split(",")
    print("Runs %s and %s. Views, the first being the judge whose grades the unit's choice was made by:\n" % (arguments.run, figures[0]["reserved_run"]))
    for label, view, of_judge in zip(labels, views, figures):
        print("- %s: `%s`; pooled pairs %d, without a grade %d (measured under %d assignments of the missing grades)" % (
            label, os.path.basename(view), of_judge["pooled_pairs"], of_judge["pooled_pairs_without_a_grade"], of_judge["assignments_of_the_missing_grades_measured"]))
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
    two = commands.add_parser("tables")
    two.add_argument("--views", required=True, help="<label>=<view directory>, comma-separated")
    two.add_argument("--run", required=True)
    two.add_argument("--models", required=True)
    two.add_argument("--apart", required=True, help="the models whose primary measure is given without the queries a training passage holds")
    arguments = parser.parse_args()
    {"read": read, "tables": tables}[arguments.command](arguments)


if __name__ == "__main__":
    main()
