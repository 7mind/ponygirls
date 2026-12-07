#!/usr/bin/env python3
"""Writes the job list of stage 3 for env/gpu_queue.py: the final test, or a rehearsal of it. The two lists are one
list: a rehearsal's differs in its directories (scratch copies, made by student_rehearsal.py scratch), in its runs'
names, and in the five steps that are bound to a setting (the queries, the draw, the written slices, the manifest,
the scoring), which a rehearsal takes from student_rehearsal.py and the final test from final_prepare.py and
student_rule.py. Each of those refuses the other's directories, so a list started on the wrong ones stops.

Usage: stage3_jobs.py final <instances of the judge of another family>
       stage3_jobs.py rehearsal <the rehearsal's directory> <instances of the judge of another family>

The list is written once, to one place a run: <student>/final.jobs.json, or <the rehearsal's directory>/jobs.json.
A list that is there is not written again (it is removed by hand, when no queue runs it, to make another), and
gpu_queue.py claims a list while it runs it: one list and one queue a run.

The steps, in the order the jobs' dependencies fix:

 1. the scan of the transcripts with the window's end as its limit (final_prepare.py scan: it takes no limit and,
    while the host's clock is before 2026-12-06T21:58:09Z, lists and opens nothing; the list of the final test is
    started after that instant and by the coordinator's word); a rehearsal makes up its transcripts in its own
    directory and its driver scans those, and no others;
 2. the queries of the whole run; the draw of the two written slices; the slice S2; the reserved run (R, T and H
    by the reserve's restriction); the slice S2r, a table of its own; the audit of A2;
 3. the manifest, before anything is embedded, ranked or graded. No commit is made in the repository between the
    manifest and the scoring: the scoring refuses another commit of the scripts;
 4. per model (the stock model, the chosen checkpoint's delivered directory, the October student, the teacher):
    the query tables of the whole run embedded; the reserved run given the corpora's vectors and those of R, T
    and H by links; the reserved run's S embedded on its own;
 5. the rankings of both runs (every width the harness writes of a model; the random control), then each run's
    pool;
 6. per judge (the first, the judge of another family one sequence at a time, the judge beside), and for a judge
    one run after the other: the run in the judge's view; the judge's checked-in loading options (a view takes no
    grade without them); the pooled pairs the store lacks graded into part files (one part for a judge that is
    asked in batches, as many as there are instances for the judge of another family) and appended to the store
    whole, with one record, so that no answer reaches a store without a record of its log; then, after both runs'
    gradings, the pairs without a grade asked again, the whole run's first and the reserved run's after it: the
    passes of one store never run side by side. Each of the three goes through final_writers.py, which calls
    unit J2's judge_parts.py and student_regrade.py as they are and records, in the final run's own record, the
    bytes each appended to the store under that judge: the scoring admits a store only by those records;
 7. the scoring (student_rule.py final: it reads the manifest and writes final/final.json once) and its tables.

The judges' stores are different files, so different judges grade side by side.
"""
import json
import subprocess
import sys

S = "/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student"
B = "/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark"


def shell(text):
    return subprocess.run(["bash", "-c", "source %s/env/paths.sh; %s" % (S, text)], capture_output=True, text=True, check=True).stdout.split()


W, START, STOCK, REFERENCE, WRITER, JUDGE_OTHER_FAMILY, JUDGE_BESIDE = (shell("echo $%s" % name)[0] for name in ("W", "START", "STOCK", "REFERENCE", "WRITER", "JUDGE_OTHER_FAMILY", "JUDGE_BESIDE"))
sys.path.insert(0, W)
import final_prepare  # noqa: E402
import local_llm  # noqa: E402
import student_judge  # noqa: E402

if len(sys.argv) == 3 and sys.argv[1] == "final":
    REHEARSAL, INSTANCES = None, int(sys.argv[2])
    STUDENT, DATA, SETTING, PREFIX = S, B, final_prepare.FINAL, "final"
elif len(sys.argv) == 4 and sys.argv[1] == "rehearsal":
    sys.path.insert(0, W)
    import student_rehearsal  # noqa: E402
    REHEARSAL, INSTANCES = sys.argv[2], int(sys.argv[3])
    here = student_rehearsal.places(REHEARSAL)
    STUDENT, DATA, SETTING, PREFIX = here["student"], here["data"], here["setting"], "rehearsal-%s" % here["setting"].rehearsal
else:
    sys.exit(__doc__)
WHOLE, RESERVED = SETTING.whole, SETTING.reserved
CHOSEN = final_prepare.recorded_choice(STUDENT)["chosen"]["run"]
MODEL = CHOSEN.split("/")[-1]
# (the name the vectors are kept under, the model's directory, the harness's family, the arms rank.py writes)
MODELS = (("eg2", STOCK, "gemma", "widths+two-stage"), (MODEL, "%s/%s/delivered" % (STUDENT, CHOSEN), "gemma", "widths"), ("student", START, "gemma", "widths"),
          ("reference", REFERENCE, "reference", "full"))
JUDGE_DIRS = {final_prepare.FIRST_JUDGE: WRITER, final_prepare.OTHER_FAMILY_JUDGE: JUDGE_OTHER_FAMILY, final_prepare.JUDGE_BESIDE: JUDGE_BESIDE}
QUERY_TABLES = "queries/R:query,queries/T:query,queries/H:query,queries/S:query"
jobs = []


def job(name, gpus, venv, argv, after):
    entry = {"name": "%s-%s" % (PREFIX, name), "gpu": gpus > 0, "venv": venv, "argv": argv, "after": list(after)}
    if gpus > 1:
        entry["gpus"] = gpus
    jobs.append(entry)
    return entry["name"]


def bound(step, arguments_of_the_final_test, arguments_of_a_rehearsal):
    """The command of a step that is bound to a setting: the final test's own, or the rehearsal's."""
    if REHEARSAL is None:
        return arguments_of_the_final_test
    return [W + "/student_rehearsal.py", step, "--to", REHEARSAL] + arguments_of_a_rehearsal


# 1. The scan.
if REHEARSAL is None:
    campaign = open("%s/env/campaign_root.txt" % S).read().split()[0]
    # The final test's scan takes no limit and no tree: the limit is the window's end, before which the scan lists
    # and opens nothing, and the tree is the host's. The bounds are those of the benchmark's own scan.
    scanned = job("scan", 0, "plain", [W + "/final_prepare.py", "scan", "--student-dir", S, "--workers", "8", "--max-files", "50000", "--max-line-bytes", "268435456", "--deadline-seconds", "3600"], [])
else:
    fabricated = job("fabricate", 0, "plain", [W + "/student_rehearsal.py", "fabricate", "--to", REHEARSAL], [])
    scanned = job("scan", 0, "plain", [W + "/student_rehearsal.py", "scan", "--to", REHEARSAL, "--workers", "8"], [fabricated])
# 2. The queries, the written slices, the reserved run, the audit.
queries = job("queries", 0, "plain", bound("queries", [W + "/final_prepare.py", "queries", "--data-dir", B, "--student-dir", S, "--scan-dir", "%s/scans/final" % S, "--campaign-session",
                                                       "" if REHEARSAL else campaign, "--train", "train"], []), [scanned])
drawn = job("draw", 0, "plain", bound("draw", [W + "/final_prepare.py", "draw", "--data-dir", B, "--student-dir", S], []), [queries])


def written(name, after):
    return job("write-%s" % name, 1, "vllm", bound("write", [W + "/final_prepare.py", "write", "--data-dir", B, "--student-dir", S, "--train", "train", "--slice", name, "--model-dir", WRITER],
                                                   ["--slice", name, "--model-dir", WRITER]), after)


whole_slice = written("S2", [drawn])
reserved = job("reserved", 0, "plain", bound("reserved", [W + "/student_runs.py", "reserved", "--student-dir", S, "--run", WHOLE, "--to", RESERVED, "--slices", "R,T,H"], []), [queries])
reserved_slice = written("S2r", [whole_slice, reserved])
audit = job("audit", 0, "plain", bound("audit", [W + "/student_audit.py", "queries", "--student-dir", S, "--name", "train", "--run", WHOLE, "--slices", "R,T,H", "--workers", "4"],
                                       ["--workers", "4"]), [queries])
# 3. The manifest.
manifest = job("manifest", 0, "plain", bound("manifest", [W + "/final_prepare.py", "manifest", "--student-dir", S, "--first-judge-dir", WRITER, "--other-family-judge-dir", JUDGE_OTHER_FAMILY,
                                                          "--judge-beside-dir", JUDGE_BESIDE],
                                             ["--first-judge-dir", WRITER, "--other-family-judge-dir", JUDGE_OTHER_FAMILY, "--judge-beside-dir", JUDGE_BESIDE, "--lists", "final"]),
               [reserved_slice, audit])
# 4. and 5. The vectors of the queries, the rankings, the pools.
ranked = {WHOLE: [], RESERVED: []}


def rank(run, label, model, arms, venv, after):
    for corpus, slices in (("chronicle", "R,T,S"), ("haystack", "H")):
        ranked[run].append(job("rank-%s-%s-%s" % (run, label, corpus), 0 if arms == "random" else 1, venv,
                               [W + "/rank.py", "--data-dir", STUDENT, "--run", run, "--corpus", corpus, "--slices", slices, "--model", model, "--arms", arms], after))


for model, path, family, arms in MODELS:
    common = ["--data-dir", STUDENT, "--model", model, "--model-path", path, "--family", family]
    embedded = job("embed-%s" % model, 1, "quality", [W + "/student_embed.py"] + common + ["--run", WHOLE, "--tables", QUERY_TABLES], [manifest])
    linked = job("vectors-%s" % model, 0, "quality", [W + "/student_runs.py", "vectors", "--student-dir", STUDENT, "--run", WHOLE, "--to", RESERVED, "--model", model, "--slices", "R,T,H"], [embedded])
    embedded_reserved = job("embed-reserved-%s" % model, 1, "quality", [W + "/student_embed.py"] + common + ["--run", RESERVED, "--tables", "queries/S:query"], [linked])
    rank(WHOLE, model, model, arms, "quality", [embedded])
    rank(RESERVED, model, model, arms, "quality", [embedded_reserved])
for run in (WHOLE, RESERVED):
    rank(run, "random", "none", "random", "plain", [manifest])
pools = {run: job("pool-%s" % run, 0, "plain", [W + "/pool.py", "--data-dir", STUDENT, "--run", run, "--slices", "R,T,H"], ranked[run]) for run in (WHOLE, RESERVED)}
# 6. The judges.
read = []
for number, (role, name, _, options_file) in enumerate(final_prepare.JUDGES, start=1):
    directory = JUDGE_DIRS[role]
    options = "%s/%s" % (W, options_file)
    gpus = local_llm.read_options(options)["gpus"]
    parts = INSTANCES if role == final_prepare.OTHER_FAMILY_JUDGE else 1
    view = "%s/judges/%s" % (STUDENT, student_judge.judge_key(local_llm.identity(directory)))
    label = "judge-%d" % number
    merged = None
    for run in (WHOLE, RESERVED):
        in_view = job("%s-view-%s" % (label, run), 0, "plain", [W + "/student_judge.py", "view", "--data-dir", DATA, "--student-dir", STUDENT, "--run", run, "--from",
                                                                "%s/runs/%s" % (STUDENT, run), "--model-dir", directory], [pools[run]] + ([merged] if merged else []))
        given = job("%s-options-%s" % (label, run), 0, "plain", [W + "/student_judge.py", "options", "--student-dir", STUDENT, "--model-dir", directory, "--file", options], [in_view])
        files = ["%s/judge/parts/%s.%d-of-%d.jsonl" % (view, run, part, parts) for part in range(1, parts + 1)]
        of_the_judge = ["--student-dir", STUDENT, "--model-dir", directory, "--run", run, "--slices", "R,T,H"]
        graded = [job("%s-part-%d-%s" % (label, part, run), gpus, "vllm", [W + "/final_writers.py", "grade"] + of_the_judge + ["--options", options, "--part", str(part), "--of", str(parts),
                                                                          "--out", files[part - 1]], [given])
                  for part in range(1, parts + 1)]
        merged = job("%s-merge-%s" % (label, run), 0, "plain", [W + "/final_writers.py", "merge"] + of_the_judge + ["--parts", ",".join(files)], graded)
    asked = merged
    for run in (WHOLE, RESERVED):
        asked = job("%s-again-%s" % (label, run), gpus, "vllm", [W + "/final_writers.py", "again", "--student-dir", STUDENT, "--model-dir", directory, "--run", run, "--slices", "R,T,H"], [asked])
    read.append(asked)
# 7. The scoring and its tables.
scored = job("score", 0, "plain", bound("score", [W + "/student_rule.py", "final", "--student-dir", S], []), read)
job("tables", 0, "plain", [W + "/student_final_tables.py", "--result", "%s/final/%s" % (STUDENT, SETTING.result)], [scored])
LIST = "%s/final.jobs.json" % S if REHEARSAL is None else "%s/jobs.json" % REHEARSAL
try:
    with open(LIST, "x") as handle:
        json.dump(jobs, handle, indent=1)
except FileExistsError:
    sys.exit("refused: %s is there; a run has one list of jobs. To make another, remove it by hand when no queue runs it" % LIST)
print(json.dumps({"list": LIST, "of": final_prepare.kind_of(SETTING), "jobs": len(jobs), "gpu_jobs": sum(1 for entry in jobs if entry["gpu"]), "most_gpus_of_a_job": max(entry.get("gpus", 1) for entry in jobs if entry["gpu"]),
                  "models": [model for model, _, _, _ in MODELS], "judges": [name for _, name, _, _ in final_prepare.JUDGES], "instances_of_the_judge_of_another_family": INSTANCES}))
