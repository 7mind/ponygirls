#!/usr/bin/env python3
"""Prints, as Markdown and as aggregates only, what several judges make of one run of the benchmark: the first of
--views is the judge whose grades the rule is read by; each further one gives the same figures beside it. A view
may also be a second pass of a judge over the same pairs (a store of another directory): its agreement with the
judge's own grades is then the judge's agreement with itself.

    - for each judge the headline table: each arm's difference to the baseline with its interval, on the primary
      (R+T, nDCG@10), the confirming (S, recall@10 of the target: without grades, so the same under every judge)
      and the guard measure (H, nDCG@10), from the metrics file measure.py wrote in that judge's view of the run,
      and for which arm the rule's three conditions would hold first by that judge's grades; then the primary
      measure's differences of every judge side by side;
    - each judge's grades of the run's pool: pairs, pairs without a grade, pairs by grade, the mean grade;
    - for each pair of judges, over the pairs of the pool both graded: the share with the same grade, the share on
      the same side of the relevance threshold (grade RELEVANT_GRADE or higher), and Cohen's kappa with linear and
      with quadratic weights;
    - for the pairs that the top list of exactly one arm holds (and of the arms of exactly one group of models:
      --groups, each group a name and the models whose arms it holds), by that arm (group): how many they are and
      each judge's mean grade of them, over the pairs every judge graded; a judge that grades what only one arm
      found lower than the other judges do shows here. Given for the whole pool and for each group of slices.

--tables names what is printed, of "headline" (which reads the views' metrics files), "grades", "agreement",
"arms" and "groups".

A view is given as <label>=<directory of the view> (student_judge.py: <student-dir>/judges/<key>); its grades and
its metrics are read from it, the pool and the rankings from the run the views are of. Refused when the views' runs
are not of one run directory, or
when the metrics files are not of the same run, baseline, prompt and arms or differ on slice S. Standard output
holds counts and figures: no query, no piece, no id.
"""

import argparse
import os

import benchmark_eval
import measure
import results_tables
import store

GRADES = tuple(range(len(benchmark_eval.GAINS)))
TABLES = ("headline", "grades", "agreement", "arms", "groups")
LINEAR, QUADRATIC = 1, 2


# --- pure -----------------------------------------------------------------------------------------------------------

def weighted_kappa(pairs, power):
    """Cohen's weighted kappa of two gradings of the same items. `pairs`: [(grade of one, grade of the other)];
    the weight of a disagreement is (the distance of the two grades / the largest distance) ** power: LINEAR or
    QUADRATIC. None when there is no pair or when chance alone leaves no disagreement to expect (one of the two
    gave one grade throughout and so did the other, the same)."""
    if not pairs:
        return None
    span = GRADES[-1] - GRADES[0]
    count = len(pairs)
    first = [sum(1 for one, _ in pairs if one == grade) / count for grade in GRADES]
    second = [sum(1 for _, other in pairs if other == grade) / count for grade in GRADES]
    observed = sum((abs(one - other) / span) ** power for one, other in pairs) / count
    expected = sum(first[one] * second[other] * (abs(one - other) / span) ** power for one in GRADES for other in GRADES)
    return None if expected == 0 else 1 - observed / expected


def agreement(pairs):
    """How two gradings of the same items agree. `pairs`: [(grade of one, grade of the other)], both grades given."""
    count = len(pairs)
    return {"pairs": count,
            "same_grade": sum(1 for one, other in pairs if one == other) / count if count else None,
            "same_side": sum(1 for one, other in pairs if (one >= benchmark_eval.RELEVANT_GRADE) == (other >= benchmark_eval.RELEVANT_GRADE)) / count if count else None,
            "kappa_linear": weighted_kappa(pairs, LINEAR), "kappa_quadratic": weighted_kappa(pairs, QUADRATIC)}


def grades_summary(grades):
    """Counts of one judge's grades of a set of pairs. `grades`: one value per pair; None: no grade."""
    given = [grade for grade in grades if grade is not None]
    return {"pairs": len(grades), "without_a_grade": len(grades) - len(given), "by_grade": [sum(1 for grade in given if grade == value) for value in GRADES],
            "mean": sum(given) / len(given) if given else None}


def model_of(arm):
    """The model of an arm: what its name holds before the width or the stages ("eg2-128>768": "eg2")."""
    return arm.split("-")[0]


def groups_of(text):
    """{model: group} of "<group>=<model>+<model>,...": the group of models each model's arms count with."""
    out = {}
    for entry in text.split(","):
        group, _, models = entry.partition("=")
        for model in models.split("+"):
            if not group or not model or model in out:
                raise SystemExit("refused: --groups is <group>=<model>+<model>,... with every model once")
            out[model] = group
    return out


def sole_holders(holders, group_of):
    """({arm: [pairs only that arm's top list holds]}, {group: [pairs only the arms of that group's models hold]}).
    `holders`: {pair: set of the arms whose top list holds it}; `group_of`: {model: group}, every arm's model in it."""
    by_arm, by_group = {}, {}
    for pair, arms in holders.items():
        if len(arms) == 1:
            by_arm.setdefault(next(iter(arms)), []).append(pair)
        groups = {group_of[model_of(arm)] for arm in arms}
        if len(groups) == 1:
            by_group.setdefault(next(iter(groups)), []).append(pair)
    return by_arm, by_group


def mean_grades(pairs, grades_by_judge):
    """(how many of `pairs` every judge graded, each judge's mean grade over those; None for none).
    `grades_by_judge`: [{pair: grade or None}] in the judges' order."""
    graded = [pair for pair in pairs if all(grades.get(pair) is not None for grades in grades_by_judge)]
    return len(graded), [sum(grades[pair] for pair in graded) / len(graded) if graded else None for grades in grades_by_judge]


# --- reading --------------------------------------------------------------------------------------------------------

def pool_of(run, slices):
    """({slice: {(query id, piece): (query id, piece id)}}) of a run's pool: the keys only, no text is kept."""
    return {name: {(pair["query_id"], pair["piece"]): (pair["query_id"], pair["piece_id"]) for pair in store.read_lines(os.path.join(run, "pool", name + ".jsonl"))}
            for name in slices}


def holders_of(run, slices, pool):
    """{pair of the pool: set of the arms whose top list holds it}, over the scored queries' lists of every arm."""
    holders = {}
    for name in slices:
        for arm, tops in measure.rankings_of(run, name).items():
            for query_id, top in tops.items():
                for _, piece, _ in top:
                    holders.setdefault(pool[name][(query_id, piece)], set()).add(arm)
    return holders


def checked_metrics(metrics):
    """Refused unless the metrics files are of one run, baseline, prompt, bootstrap and set of arms, and agree on
    slice S, which has no grades."""
    first = metrics[0]
    for other in metrics[1:]:
        for key in ("run", "baseline", "judge_prompt", "bootstrap"):
            if other[key] != first[key]:
                raise SystemExit("refused: the metrics files differ in %s" % key)
        if other["slices"]["S"] != first["slices"]["S"]:
            raise SystemExit("refused: the metrics files differ on slice S, which no judge grades")
        for name in ("R+T", "H"):
            if sorted(other["slices"][name]["all"]["ndcg"]) != sorted(first["slices"][name]["all"]["ndcg"]):
                raise SystemExit("refused: the metrics files are not of the same arms")


# --- printing -------------------------------------------------------------------------------------------------------

def number(value, form):
    return "–" if value is None else form % value


def headline(label, result):
    slices = result["slices"]
    results_tables.differences("%s: difference to %s (95 %% interval); number of queries in the heading" % (label, result["baseline"]),
                               [("R+T nDCG@10", slices["R+T"]["all"]["ndcg"]), ("S recall@10 of the target", slices["S"]["recall"]), ("H nDCG@10", slices["H"]["all"]["ndcg"])])
    counts = result["counts"]
    print("\nPairs %d, without a grade %d; queries left out for an ungraded pair %d; without nDCG: R+T %d, H %d." % (
        sum(part["pairs"] for part in counts.values()), sum(part["pairs_ungraded"] for part in counts.values()), sum(part["left_out_for_an_ungraded_pair"] for part in counts.values()),
        slices["R+T"]["all"]["ndcg_queries_without_a_value"], slices["H"]["all"]["ndcg_queries_without_a_value"]))
    for family, name in (("widths", "widths"), ("two_stage", "two-stage arms")):
        outcome = result["rule"][family]
        print("By these grades, among the %s the three conditions hold first for: %s; primary and confirming disagree for: %s." % (
            name, outcome["yields"] or "no arm", ", ".join(outcome["disagree"]) or "no arm"))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--run", required=True)
    parser.add_argument("--slices", required=True, help="the graded slices, comma-separated, of R,T,H")
    parser.add_argument("--views", required=True, help="<label>=<view directory>, comma-separated; the first is the judge the rule is read by")
    parser.add_argument("--groups", required=True, help="<group>=<model>+<model>,...: the groups of models for the pairs that only one group's arms hold")
    parser.add_argument("--tables", required=True, help="comma-separated, of headline,grades,agreement,arms,groups")
    arguments = parser.parse_args()
    wanted, group_of = arguments.tables.split(","), groups_of(arguments.groups)
    if any(name not in TABLES for name in wanted):
        raise SystemExit("refused: --tables names one of %s" % ", ".join(TABLES))
    labels, views = zip(*(entry.split("=", 1) for entry in arguments.views.split(",")))
    if len(set(labels)) != len(labels):
        raise SystemExit("refused: two views have one label")
    views = [store.require_data_dir(view) for view in views]
    slices = arguments.slices.split(",")
    runs = [os.path.join(view, "runs", arguments.run) for view in views]
    if len({os.path.realpath(os.path.join(run, name)) for run in runs for name in ("pool", "rankings")}) != 2:
        raise SystemExit("refused: the judges' views of %s are not of one run directory" % arguments.run)
    prompt = benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT)
    run = runs[0]
    pool = pool_of(run, slices)
    holders = holders_of(run, slices, pool)
    unknown = sorted({model_of(arm) for arms in holders.values() for arm in arms} - set(group_of))
    if unknown:
        raise SystemExit("refused: no group holds the arms of %s" % ", ".join(unknown))
    grades = [{(line["query_id"], line["piece_id"]): line["grade"] for line in store.read_lines(os.path.join(view, "judge", "grades.jsonl")) if line["prompt"] == prompt}
              for view in views]
    groups = [("all", slices)] + ([("R+T", ["R", "T"])] if "R" in slices and "T" in slices else []) + [(name, [name]) for name in slices]
    pairs_of = {label: sorted({pair for name in members for pair in pool[name].values()}) for label, members in groups}

    print("Run %s, slices %s. Views, the first being the judge the rule is read by:\n" % (arguments.run, ", ".join(slices)))
    for label, view in zip(labels, views):
        print("- %s: `%s`" % (label, os.path.join(os.path.basename(os.path.dirname(os.path.dirname(view))), os.path.basename(os.path.dirname(view)), os.path.basename(view))))
    if "headline" in wanted:
        metrics = [store.read_json(os.path.join(run, "results", "metrics.json")) for run in runs]
        checked_metrics(metrics)
        for label, result in zip(labels, metrics):
            headline(label, result)
        results_tables.differences("Primary measure, R+T nDCG@10, by judge: difference to %s (95 %% interval); number of queries in the heading" % metrics[0]["baseline"],
                                   [(label, result["slices"]["R+T"]["all"]["ndcg"]) for label, result in zip(labels, metrics)])
        results_tables.differences("Guard measure, H nDCG@10, by judge: difference to %s (95 %% interval); number of queries in the heading" % metrics[0]["baseline"],
                                   [(label, result["slices"]["H"]["all"]["ndcg"]) for label, result in zip(labels, metrics)])
    if "grades" in wanted:
        grades_table(labels, grades, pairs_of)
    if "agreement" in wanted:
        agreement_table(labels, grades, groups, pairs_of)
    if "arms" in wanted or "groups" in wanted:
        holders_tables(labels, grades, groups, pairs_of, holders, group_of, wanted)


def grades_table(labels, grades, pairs_of):
    print("\n**Each judge's grades of the pool**\n")
    print("| Judge | Pairs | Without a grade | Grade 0 | Grade 1 | Grade 2 | Grade 3 | Mean grade | Grade %d or higher |" % benchmark_eval.RELEVANT_GRADE)
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
    for label, of_judge in zip(labels, grades):
        summary = grades_summary([of_judge.get(pair) for pair in pairs_of["all"]])
        graded = summary["pairs"] - summary["without_a_grade"]
        print("| %s | %d | %d | %s | %s | %s |" % (label, summary["pairs"], summary["without_a_grade"], " | ".join("%d" % count for count in summary["by_grade"]), number(summary["mean"], "%.3f"),
                                                number(sum(summary["by_grade"][benchmark_eval.RELEVANT_GRADE:]) / graded if graded else None, "%.3f")))



def agreement_table(labels, grades, groups, pairs_of):
    print("\n**Agreement of each pair of judges, over the pairs both graded**\n")
    print("| Judges | Pairs of | Pairs | Same grade | Same side of grade %d | Kappa, linear weights | Kappa, quadratic weights |" % benchmark_eval.RELEVANT_GRADE)
    print("|---|---|---:|---:|---:|---:|---:|")
    for one in range(len(labels)):
        for other in range(one + 1, len(labels)):
            for label, _ in groups:
                both = [(grades[one].get(pair), grades[other].get(pair)) for pair in pairs_of[label]]
                figures = agreement([(first, second) for first, second in both if first is not None and second is not None])
                print("| %s, %s | %s | %d | %s | %s | %s | %s |" % (labels[one], labels[other], label, figures["pairs"], number(figures["same_grade"], "%.3f"), number(figures["same_side"], "%.3f"),
                                                                 number(figures["kappa_linear"], "%.3f"), number(figures["kappa_quadratic"], "%.3f")))



def holders_tables(labels, grades, groups, pairs_of, holders, group_of, wanted):
    heading = " | ".join("%s mean grade" % label for label in labels)
    for label, _ in groups:
        of_group = set(pairs_of[label])
        by_arm, by_group = sole_holders({pair: arms for pair, arms in holders.items() if pair in of_group}, group_of)
        for name, title, table, order in (("arms", "Pairs that the top list of exactly one arm holds, by that arm", by_arm,
                                           [arm for arm in results_tables.ARM_ORDER if arm in by_arm] + sorted(arm for arm in by_arm if arm not in results_tables.ARM_ORDER)),
                                          ("groups", "Pairs that only the arms of one group of models hold, by that group", by_group, sorted(by_group))):
            if name not in wanted:
                continue
            print("\n**%s; pairs of %s: each judge's mean grade**\n" % (title, label))
            print("| Holder | Pairs | Graded by every judge | %s |" % heading)
            print("|---|---:|---:|" + "---:|" * len(labels))
            sole = {pair for pairs in table.values() for pair in pairs}
            rows = [(name, table[name]) for name in order] + [("held by more than one", sorted(of_group - sole)), ("every pair", sorted(of_group))]
            for name, pairs in rows:
                graded, means = mean_grades(pairs, grades)
                print("| %s | %d | %d | %s |" % (name, len(pairs), graded, " | ".join(number(mean, "%.3f") for mean in means)))


if __name__ == "__main__":
    main()
