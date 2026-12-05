#!/usr/bin/env python3
"""Measures the benchmark of `hnsw.ef_search` (unit AO5) from what ef_search_bench.py wrote under
<data-dir>/index/<name>/, writes metrics.json there (aggregates only) and prints the note's tables as Markdown.

Quality per setting, each with its paired difference to production's setting (B1's bootstrap): agreement@10 of
pieces with the exact ten, agreement of the ten sessions with the exact statement's, recall@10 of the target on
slice S, the legs that came back short; the same for the scoped queries, over all and by the scope's share of the
pieces. Time: the rounds after the warm-up, per slot as ratios to production's first slot in the same round, with
the control. Checks: the measure over the index benchmark's saved answers (--earlier) gives its figures; the exact
ten equal the earlier ones; the exact statement's ten are the reference's; a setting asked twice answers the same.
"""

import argparse
import json
import os

import benchmark_eval
import ef_search_rules as rules
import index_rules
import store

SLOT, AGAIN = rules.ANSWER_SLOTS
POINTS = 100.0


def mean(values):
    return sum(values) / len(values)


def compare(values, baseline):
    return benchmark_eval.paired_bootstrap(values, baseline, benchmark_eval.BOOTSTRAP_RESAMPLES, benchmark_eval.BOOTSTRAP_SEED)


def found(sessions, groups, target):
    return 0.0 if benchmark_eval.target_rank([groups[place] for place in sessions], target) is None else 1.0


def pieces_measures(lines, groups, targets):
    """What the index benchmark measured of one answers file: per query the agreement of the pieces with the
    reference, and for slice S whether the target is among the ten sessions."""
    agreement = [index_rules.agreement(line["reference"], line[SLOT]["pieces"]) for line in lines]
    recall = [found(line[SLOT]["sessions"], groups, targets[line["qid"]]) for line in lines if line["qid"] in targets]
    return agreement, recall


def earlier_figures(directory, suffix, groups, targets):
    agreement, recall = pieces_measures(store.read_lines(os.path.join(directory, "answers-%d%s.jsonl" % (index_rules.WINDOW, suffix))), groups, targets)
    return {"agreement": mean(agreement), "queries_with_the_exact_top_10": sum(1 for value in agreement if value == 1.0),
            "queries_without_any_exact_piece": sum(1 for value in agreement if value == 0.0), "recall_of_the_target": mean(recall), "queries": len(agreement)}


def setting_measures(lines, exact, visible, window, groups, targets):
    """Per query of one setting's answers; `exact`: {qid: the exact answer}, `visible`: {qid: pieces the query may see}."""
    return {"agreement": [index_rules.agreement(exact[line["qid"]]["pieces"], line[SLOT]["pieces"]) for line in lines],
            "sessions": [rules.session_agreement(exact[line["qid"]]["sessions"], line[SLOT]["sessions"]) for line in lines],
            "same_sessions": [set(exact[line["qid"]]["sessions"]) == set(line[SLOT]["sessions"]) for line in lines],
            "same_first": [exact[line["qid"]]["sessions"][:1] == line[SLOT]["sessions"][:1] for line in lines],
            "recall": [found(line[SLOT]["sessions"], groups, targets[line["qid"]]) for line in lines if line["qid"] in targets],
            "short": [rules.short(line[SLOT]["candidates"], window, visible[line["qid"]]) for line in lines],
            "candidates": [line[SLOT]["candidates"] for line in lines], "twice": [line[SLOT] == line[AGAIN] for line in lines]}


def summary(measures, base, members):
    """The aggregates of one setting over the queries at `members` (places in the answers' order), with the paired
    differences to `base` (production's setting). `recall` is over the members of slice S, which are all of them
    in a scoped set and counted separately in the unscoped one."""
    def of(name, source):
        return [source[name][index] for index in members]
    out = {"queries": len(members), "agreement": compare(of("agreement", measures), of("agreement", base)),
           "sessions": compare(of("sessions", measures), of("sessions", base)),
           "queries_with_the_exact_top_10": sum(1 for value in of("agreement", measures) if value == 1.0),
           "queries_without_any_exact_piece": sum(1 for value in of("agreement", measures) if value == 0.0),
           "queries_with_the_same_ten_sessions": sum(of("same_sessions", measures)), "queries_with_the_same_first_session": sum(of("same_first", measures)),
           "short_legs": sum(of("short", measures)), "mean_candidates": mean(of("candidates", measures)), "asked_twice_answers_the_same": sum(of("twice", measures))}
    return out


def quality(per_setting, members, recall_members):
    base = per_setting[rules.PRODUCTION]
    out = {}
    for setting, measures in per_setting.items():
        out[str(setting)] = summary(measures, base, members)
        if recall_members:
            out[str(setting)]["recall_of_the_target"] = compare([measures["recall"][index] for index in recall_members], [base["recall"][index] for index in recall_members])
    return out


def rounds_summary(path):
    timed = store.read_lines(path)
    if len(timed) < 2:
        return None
    after_warm_up = timed[1:]
    out = {"timed": len(after_warm_up), "queries": len(timed[0]["queries"]), "orders": [one["order"] for one in after_warm_up],
           "load_averages": [[one["load_average_before"], one["load_average_after"]] for one in after_warm_up], "seconds": [one["seconds"] for one in after_warm_up],
           "timing": rules.timing([{slot: [figure["ms"] for figure in figures] for slot, figures in one["slots"].items()} for one in after_warm_up]), "slots": {}}
    for slot in rules.SLOTS:
        everything = [figure for one in after_warm_up for figure in one["slots"][slot]]
        out["slots"][slot] = {"candidate_statement_blocks": mean([figure["candidate_hit"] + figure["candidate_read"] for figure in everything]),
                              "whole_statement_blocks": mean([figure["hit"] + figure["read"] for figure in everything]), "statements": len(everything),
                              "statements_that_read_a_block": sum(1 for figure in everything if figure["read"] > 0),
                              "statements_without_the_index_scan": sum(1 for figure in everything if not figure["index_scan"]),
                              "slowest_ms": max(figure["ms"] for figure in everything)}
    control = out["timing"][rules.CONTROL]
    out["control_within_0.90_to_1.10"] = 0.90 <= control["ratio_of_medians"]["low"] and control["ratio_of_medians"]["high"] <= 1.10
    out["read_as_a_difference"] = {slot: {name: rules.outside(out["timing"][slot][name], control[name]) for name in ("ratio_of_medians", "ratio_of_p95", "ratio_of_totals")}
                                   for slot in rules.SLOTS if slot not in (rules.BASE, rules.CONTROL)}
    return out


def rounds_by_band(path, bands):
    """Of the timed rounds, per band of the scope's share ({band: [qid]}) and slot: the queries timed, the median
    and the 95th percentile over them of the query's median over the rounds, and the mean blocks of the candidate
    statement."""
    after_warm_up = store.read_lines(path)[1:]
    if not after_warm_up:
        return None
    place = {qid: index for index, qid in enumerate(after_warm_up[0]["queries"])}
    out = {}
    for name, members in bands.items():
        places = [place[qid] for qid in members if qid in place]
        if places:
            out[name] = {"queries": len(places), "slots": {}}
            for slot in rules.SLOTS:
                per_query = [index_rules.median([one["slots"][slot][index]["ms"] for one in after_warm_up]) for index in places]
                out[name]["slots"][slot] = {"median_ms": index_rules.median(per_query), "p95_ms": index_rules.percentile(per_query, 95),
                                            "candidate_statement_blocks": mean([one["slots"][slot][index]["candidate_hit"] + one["slots"][slot][index]["candidate_read"]
                                                                                for one in after_warm_up for index in places])}
    return out


def points(row):
    return "%.2f" % (POINTS * row["mean"])


def difference(row):
    return "%+.2f (%+.2f to %+.2f)" % tuple(POINTS * row[key] for key in ("difference", "low", "high"))


def quality_table(title, part, with_recall):
    print("\n**%s**\n" % title)
    print("| ef_search | Queries | agreement@10 of pieces with exact | difference to 200 (95 % interval) | queries with the exact ten | with none of it | "
          "agreement of the ten sessions | difference to 200 (95 % interval) | queries with the same ten sessions | with the same first session | short legs | "
          "mean candidates |" + (" S: recall@10 of the target | difference to 200 (95 % interval) |" if with_recall else ""))
    print("|---|" + "---:|" * (13 if with_recall else 11))
    for setting, one in part.items():
        print("| %s | %d | %s | %s | %d | %d | %s | %s | %d | %d | %d | %.1f |" % (
            setting, one["queries"], points(one["agreement"]), difference(one["agreement"]), one["queries_with_the_exact_top_10"], one["queries_without_any_exact_piece"],
            points(one["sessions"]), difference(one["sessions"]), one["queries_with_the_same_ten_sessions"], one["queries_with_the_same_first_session"], one["short_legs"],
            one["mean_candidates"]) + (" %s | %s |" % (points(one["recall_of_the_target"]), difference(one["recall_of_the_target"])) if with_recall else ""))


def span(row, form="%.3f"):
    return (form + " (" + form + " to " + form + ")") % (row["median"], row["low"], row["high"])


def timing_tables(title, rounds):
    timing = rounds["timing"]
    print("\n**%s: %d timed rounds over %d queries**\n" % (title, rounds["timed"], rounds["queries"]))
    print("| Slot | Ratio of medians to 200: median (lowest to highest round) | Ratio of 95th percentiles | Ratio of round totals | Median, ms: median (lowest to highest round) | "
          "95th percentile, ms | Slowest statement, ms | Blocks of the candidate statement | Blocks of the whole statement |\n|---|---:|---:|---:|---:|---:|---:|---:|---:|")
    for slot in rules.SLOTS:
        label = "200 again (control)" if slot == rules.CONTROL else str(rules.slot_setting(slot))
        one, blocks = timing[slot], rounds["slots"][slot]
        print("| %s | %s | %s | %s | %s | %s | %.0f | %.0f | %.0f |" % (label, span(one["ratio_of_medians"]), span(one["ratio_of_p95"]), span(one["ratio_of_totals"]),
                                                                    span(one["median_ms"], "%.1f"), span(one["p95_ms"], "%.1f"), blocks["slowest_ms"],
                                                                    blocks["candidate_statement_blocks"], blocks["whole_statement_blocks"]))
    print("\n| Round | Order of the slots | Load before (1, 5, 15 min) | Load after | Seconds | Medians 400/200 | 1,000/200 | control | 95th percentiles 400/200 | 1,000/200 | control |"
          "\n|---:|---|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for number in range(rounds["timed"]):
        before, after = rounds["load_averages"][number]
        print("| %d | %s | %s | %s | %.0f | %s |" % (
            number + 1, " ".join(slot.replace("/a", "").replace("/b", "c") for slot in rounds["orders"][number]), " ".join("%.0f" % value for value in before),
            " ".join("%.0f" % value for value in after), rounds["seconds"][number],
            " | ".join("%.3f" % timing[slot][name]["values"][number] for name in ("ratio_of_medians", "ratio_of_p95") for slot in ("400/a", "1000/a", rules.CONTROL))))
    statements = sum(one["statements"] for one in rounds["slots"].values())
    print("\nOf %d timed statements, %d read a block from outside shared buffers and %d ran without the scan of the vector index. The control's ratio of medians %s "
          "0.90 to 1.10. Read as a difference (the range over rounds outside the control's): %s."
          % (statements, sum(one["statements_that_read_a_block"] for one in rounds["slots"].values()), sum(one["statements_without_the_index_scan"] for one in rounds["slots"].values()),
             "stays within" if rounds["control_within_0.90_to_1.10"] else "LEAVES",
             "; ".join("%s: medians %s, 95th percentiles %s, totals %s" % (rules.slot_setting(slot), *("yes" if one[name] else "no" for name in ("ratio_of_medians", "ratio_of_p95", "ratio_of_totals")))
                       for slot, one in rounds["read_as_a_difference"].items())))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True, help="the run whose sessions and queries the set was prepared from")
    parser.add_argument("--name", required=True)
    parser.add_argument("--earlier", required=True, help="the index benchmark's set whose saved answers and figures are checked against")
    parser.add_argument("--rounds-label", required=True)
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    directory, earlier, window = os.path.join(data, "index", arguments.name), os.path.join(data, "index", arguments.earlier), index_rules.WINDOW
    groups = [session["group"] for session in store.read_lines(os.path.join(data, "runs", arguments.run, "chronicle", "sessions.jsonl"))]
    queries = store.read_lines(os.path.join(directory, "queries.jsonl"))
    targets = {query["qid"]: query["target_group"] for query in queries if query["slice"] == "S"}
    result = {"name": arguments.name, "window": window, "loaded": store.read_json(os.path.join(directory, "loaded.json")), "build": store.read_json(os.path.join(directory, "build.json"))}

    # The measure over the index benchmark's saved answers must give that benchmark's figures.
    result["earlier"] = {"200": earlier_figures(earlier, "", groups, targets), "1000": earlier_figures(earlier, "-ef-search-1000", groups, targets),
                         "loaded": store.read_json(os.path.join(earlier, "loaded.json"))}
    earlier_reference = {line["qid"]: line["reference"] for line in store.read_lines(os.path.join(earlier, "answers-%d.jsonl" % window))}

    answers = {setting: store.read_lines(os.path.join(directory, "answers-%d-ef-search-%d.jsonl" % (window, setting))) for setting in rules.SETTINGS}
    lines = answers[rules.PRODUCTION]
    off = {line["qid"]: line for line in store.read_lines(os.path.join(directory, "answers-%d-indexes-off.jsonl" % window))}
    result["checks"] = {"queries": len(lines), "exact_ten_equal_to_the_earlier": sum(1 for line in lines if line["reference"] == earlier_reference[line["qid"]]),
                        "exact_statement_s_ten_are_the_reference": sum(1 for line in lines if off[line["qid"]][SLOT]["pieces"] == line["reference"]),
                        "exact_statement_with_ten_sessions": sum(1 for line in lines if len(off[line["qid"]][SLOT]["sessions"]) == index_rules.TOP),
                        "exact_statement_with_the_full_window": sum(1 for line in lines if off[line["qid"]][SLOT]["candidates"] == window)}
    exact = {line["qid"]: {"pieces": line["reference"], "sessions": off[line["qid"]][SLOT]["sessions"]} for line in lines}
    everything = {line["qid"]: result["loaded"]["pieces"] for line in lines}
    per_setting = {setting: setting_measures(answers[setting], exact, everything, window, groups, targets) for setting in rules.SETTINGS}
    synthetic = list(range(len(targets)))
    result["quality"] = quality(per_setting, list(range(len(lines))), synthetic)
    slices = {query["qid"]: query["slice"] for query in queries}
    result["quality_by_slice"] = {name: quality(per_setting, [index for index, line in enumerate(lines) if slices[line["qid"]] == name], [])
                                  for name in sorted(set(slices.values()))}
    result["exact_recall_of_the_target"] = mean([found(off[qid][SLOT]["sessions"], groups, target) for qid, target in targets.items()])
    again = result["quality"][str(rules.PRODUCTION)]
    result["again"] = {"agreement_difference_points": POINTS * (again["agreement"]["mean"] - result["earlier"]["200"]["agreement"]),
                       "recall_difference_points": POINTS * (again["recall_of_the_target"]["mean"] - result["earlier"]["200"]["recall_of_the_target"])}
    result["rounds"] = rounds_summary(os.path.join(directory, "rounds-%s.jsonl" % arguments.rounds_label))

    scoped_exact = store.read_lines(os.path.join(directory, "scoped-exact.jsonl"))
    if scoped_exact:
        scopes = store.read_json(os.path.join(directory, "scopes.json"))
        exact = {line["qid"]: line["exact"] for line in scoped_exact}
        visible = {line["qid"]: line["visible"] for line in scoped_exact}
        scoped = {setting: store.read_lines(os.path.join(directory, "scoped-answers-ef-search-%d.jsonl" % setting)) for setting in rules.SETTINGS}
        per_setting = {setting: setting_measures(scoped[setting], exact, visible, window, groups, targets) for setting in rules.SETTINGS}
        order = [line["qid"] for line in scoped[rules.PRODUCTION]]
        bands = {}
        for index, qid in enumerate(order):
            bands.setdefault(rules.share_band(visible[qid] / scopes["pieces"]), []).append(index)
        result["scoped"] = {"scopes": {key: value for key, value in scopes.items() if key != "queries"}, "projects_of_the_queries": len({line["project"] for line in scoped_exact}),
                            "exact_recall_of_the_target": mean([found(exact[qid]["sessions"], groups, targets[qid]) for qid in order]),
                            "exact_legs_with_fewer_rows_than_the_window": sum(1 for qid in order if exact[qid]["candidates"] < window),
                            "quality": quality(per_setting, list(range(len(order))), list(range(len(order)))),
                            "quality_by_share": {name: dict(quality=quality(per_setting, members, members), scope_pieces=[min(visible[order[index]] for index in members),
                                                                                                                          max(visible[order[index]] for index in members)])
                                                 for _, name in rules.SHARE_BANDS for members in [bands.get(name, [])] if members},
                            "rounds": rounds_summary(os.path.join(directory, "scoped-rounds-%s.jsonl" % arguments.rounds_label)),
                            "rounds_by_share": rounds_by_band(os.path.join(directory, "scoped-rounds-%s.jsonl" % arguments.rounds_label),
                                                              {name: [order[index] for index in members] for name, members in bands.items()})}
    store.write_json(os.path.join(directory, "metrics.json"), result)

    print("**Checks.** The measure over the earlier saved answers: at 200 agreement@10 %.2f, %d with the exact ten, %d with none, S recall@10 %.2f; at 1,000: %.2f, %d, %d, %.2f. "
          "Loaded: %d pieces, %d sessions, %d queries (the earlier set: %d, %d, %d). The exact ten equal the earlier ones for %d of %d queries; the exact statement's ten are the "
          "reference's for %d; it has ten sessions for %d and the full window for %d. At 200 the new index differs from the earlier one by %+.2f points of agreement@10 and "
          "%+.2f of S recall@10. The exact statement's S recall@10: %.2f."
          % (POINTS * result["earlier"]["200"]["agreement"], result["earlier"]["200"]["queries_with_the_exact_top_10"], result["earlier"]["200"]["queries_without_any_exact_piece"],
             POINTS * result["earlier"]["200"]["recall_of_the_target"], POINTS * result["earlier"]["1000"]["agreement"], result["earlier"]["1000"]["queries_with_the_exact_top_10"],
             result["earlier"]["1000"]["queries_without_any_exact_piece"], POINTS * result["earlier"]["1000"]["recall_of_the_target"],
             result["loaded"]["pieces"], result["loaded"]["sessions"], result["loaded"]["queries"], result["earlier"]["loaded"]["pieces"], result["earlier"]["loaded"]["sessions"],
             result["earlier"]["loaded"]["queries"], result["checks"]["exact_ten_equal_to_the_earlier"], result["checks"]["queries"],
             result["checks"]["exact_statement_s_ten_are_the_reference"], result["checks"]["exact_statement_with_ten_sessions"], result["checks"]["exact_statement_with_the_full_window"],
             result["again"]["agreement_difference_points"], result["again"]["recall_difference_points"], POINTS * result["exact_recall_of_the_target"]))
    quality_table("Unscoped, all queries (recall over the %d of slice S)" % len(targets), result["quality"], True)
    for name, part in result["quality_by_slice"].items():
        quality_table("Unscoped, slice %s" % name, part, False)
    print("\nA setting asked twice gave the same answer for %s of %d queries (200, 400, 1,000)."
          % (", ".join(str(result["quality"][str(setting)]["asked_twice_answers_the_same"]) for setting in rules.SETTINGS), len(lines)))
    if result["rounds"]:
        timing_tables("Time, unscoped", result["rounds"])
    if "scoped" in result:
        part = result["scoped"]
        print("\n**Scopes.** %s. The queries' scopes are %d projects. Exact within the scope: S recall@10 %.2f; %d exact legs have fewer rows than the window."
              % (json.dumps(part["scopes"]), part["projects_of_the_queries"], POINTS * part["exact_recall_of_the_target"], part["exact_legs_with_fewer_rows_than_the_window"]))
        quality_table("Scoped, all", part["quality"], True)
        for name, band in part["quality_by_share"].items():
            quality_table("Scoped, the scope holds %s of the pieces (%d to %d pieces)" % (name, *band["scope_pieces"]), band["quality"], True)
        print("\nA setting asked twice gave the same answer for %s of %d scoped queries."
              % (", ".join(str(part["quality"][str(setting)]["asked_twice_answers_the_same"]) for setting in rules.SETTINGS), part["quality"][str(rules.PRODUCTION)]["queries"]))
        if part["rounds"]:
            timing_tables("Time, scoped", part["rounds"])
            print("\n| Scope's share of the pieces | Queries timed | " + " | ".join("%s: median ms, 95th percentile ms, blocks of the candidate statement"
                                                                                % ("200 again" if slot == rules.CONTROL else rules.slot_setting(slot)) for slot in rules.SLOTS) + " |")
            print("|---|---:|" + "---:|" * len(rules.SLOTS))
            for _, name in rules.SHARE_BANDS:
                if name in part["rounds_by_share"]:
                    band = part["rounds_by_share"][name]
                    print("| %s | %d | %s |" % (name, band["queries"], " | ".join("%.1f, %.1f, %.0f" % (one["median_ms"], one["p95_ms"], one["candidate_statement_blocks"])
                                                                               for one in (band["slots"][slot] for slot in rules.SLOTS))))


if __name__ == "__main__":
    main()
