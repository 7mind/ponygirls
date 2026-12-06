#!/usr/bin/env python3
"""Writes the job list of stage 2 for env/gpu_queue.py: the six training runs, each run's check and delivered
directory, the scoring of each delivered directory on the unit's copy of the tuning run (corpus in six shards, the
small tables, the rankings at the four widths), the pool, the judge, the check that every pair is graded, the
measures; the reserved run with every arm of the whole run; the reading of both and the audit of A2. The choice is
not a job: it is recorded by hand after the figures are read.

Usage: stage2_jobs.py <out.json>"""
import json
import subprocess
import sys

S = "/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student"
B = "/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark"


def shell(text):
    return subprocess.run(["bash", "-c", "source %s/env/paths.sh; T=$S/train; source $S/env/flags.sh; %s" % (S, text)], capture_output=True, text=True, check=True).stdout.split()


W, SRC, START, STOCK, REFERENCE, WRITER = (shell("echo $%s" % name)[0] for name in ("W", "SRC", "START", "STOCK", "REFERENCE", "WRITER"))
sys.path.insert(0, W)
import local_llm  # noqa: E402
import student_judge  # noqa: E402

# The judge is the benchmark's (the model that wrote the queries); its grades are in a store of its own.
JUDGE_DIR = WRITER
JUDGE_OPTIONS = "Qwen__Qwen3-30B-A3B-Instruct-2507.json"
JUDGE = student_judge.judge_key(local_llm.identity(JUDGE_DIR))
VIEW = "%s/judges/%s" % (S, JUDGE)
RECIPES, SEEDS = ("K", "LK", "LK128"), (1, 2)
RUN, RESERVED = "tuning", "tuning-reserved"
SMALL = "queries/R:query,queries/T:query,queries/H:query,queries/S:query,haystack/texts:document"
jobs = []


def job(name, gpu, venv, argv, after=(), cwd=None):
    entry = {"name": name, "gpu": gpu, "venv": venv, "argv": argv, "after": list(after)}
    if cwd:
        entry["cwd"] = cwd
    jobs.append(entry)
    return name


def rank(run, label, model, arms, after):
    out = [job("%s-rank-%s-chronicle" % (run, label), True, "quality", [W + "/rank.py", "--data-dir", S, "--run", run, "--corpus", "chronicle", "--slices", "R,T,S", "--model", model, "--arms", arms], after),
           job("%s-rank-%s-haystack" % (run, label), True, "quality", [W + "/rank.py", "--data-dir", S, "--run", run, "--corpus", "haystack", "--slices", "H", "--model", model, "--arms", arms], after)]
    return out


def tail(run, after):
    pool = job("%s-pool" % run, False, "plain", [W + "/pool.py", "--data-dir", S, "--run", run, "--slices", "R,T,H"], after)
    view = job("%s-judge-view" % run, False, "plain", [W + "/student_judge.py", "view", "--data-dir", B, "--student-dir", S, "--run", run, "--from", "%s/runs/%s" % (S, run), "--model-dir", JUDGE_DIR], [pool])
    # A view takes no grade without the judge's loading options: the first judge's are the checked-in plain ones.
    options = job("%s-judge-options" % run, False, "plain", [W + "/student_judge.py", "options", "--student-dir", S, "--model-dir", JUDGE_DIR, "--file", W + "/judge-options/" + JUDGE_OPTIONS], [view])
    judge = job("%s-judge" % run, True, "vllm", [W + "/student_judge.py", "grade", "--student-dir", S, "--run", run, "--slices", "R,T,H", "--model-dir", JUDGE_DIR], [options])
    graded = job("%s-graded" % run, False, "plain", [W + "/student_rule.py", "graded", "--student-dir", S, "--judge", JUDGE, "--run", run, "--slices", "R,T,H"], [judge])
    return job("%s-measure" % run, False, "plain", [W + "/measure.py", "--data-dir", VIEW, "--run", run, "--slices", "R,T,H,S"], [graded])


models, ranks, vector_jobs = [], [], {}
for recipe in RECIPES:
    for seed in SEEDS:
        model = "%s-s%d" % (recipe, seed)
        models.append(model)
        flags = shell("echo $(common_flags) $(target_flags) $(arm_flags %s)" % recipe) + ["--lr", "1e-5", "--epochs", "1", "--agree-items", "20000", "--seed", str(seed),
                                                                                        "--ckpt-every", "500", "--resume", "--out", "%s/train/%s" % (S, model)]
        train = job("train-run-%s" % model, True, "quality", [SRC + "/distill/train_fast.py"] + flags, cwd=SRC)
        check = job("train-check-%s" % model, False, "quality", [W + "/student_controls.py", "run", "--student-dir", S, "--run", "train/" + model], [train])
        deliver = job("train-deliver-%s" % model, False, "plain", [W + "/student_deliver.py", "make", "--student-dir", S, "--run", "train/" + model, "--stock-dir", STOCK], [check])
        path = "%s/train/%s/delivered" % (S, model)
        common = ["--data-dir", S, "--run", RUN, "--model", model, "--model-path", path, "--family", "gemma"]
        shards = [job("%s-embed-%s-corpus-%d" % (RUN, model, shard), True, "quality", [W + "/embed.py"] + common + ["--table", "chronicle/texts", "--kind", "document", "--shards", "6",
                                                                                                                 "--shard", str(shard), "--store", "f16"], [deliver]) for shard in range(6)]
        merged = job("%s-embed-%s-corpus-merge" % (RUN, model), False, "quality", [W + "/embed.py"] + common + ["--table", "chronicle/texts", "--kind", "document", "--shards", "6", "--shard", "-1",
                                                                                                             "--store", "f16", "--merge"], shards)
        small = job("%s-embed-%s-small" % (RUN, model), True, "quality", [W + "/student_embed.py"] + common + ["--tables", SMALL], [deliver])
        vector_jobs[model] = [merged, small]
        ranks += rank(RUN, model, model, "widths", [merged, small])
measured = tail(RUN, ranks)
reserved = job("%s-make" % RESERVED, False, "plain", [W + "/student_runs.py", "reserved", "--student-dir", S, "--run", RUN, "--to", RESERVED, "--slices", "R,T,H,S"])
reserved_ranks = [job("%s-rank-random-chronicle" % RESERVED, False, "plain", [W + "/rank.py", "--data-dir", S, "--run", RESERVED, "--corpus", "chronicle", "--slices", "R,T,S", "--model", "none", "--arms", "random"], [reserved]),
                  job("%s-rank-random-haystack" % RESERVED, False, "plain", [W + "/rank.py", "--data-dir", S, "--run", RESERVED, "--corpus", "haystack", "--slices", "H", "--model", "none", "--arms", "random"], [reserved])]
for model, arms in [("eg2", "widths+two-stage"), ("student", "widths"), ("reference", "full")] + [(model, "widths") for model in models]:
    linked = job("%s-vectors-%s" % (RESERVED, model), False, "quality", [W + "/student_runs.py", "vectors", "--student-dir", S, "--run", RUN, "--to", RESERVED, "--model", model, "--slices", "R,T,H,S"],
                 [reserved] + vector_jobs.get(model, []))
    reserved_ranks += rank(RESERVED, model, model, arms, [linked])
reserved_measured = tail(RESERVED, reserved_ranks + [measured])
job("%s-read" % RUN, False, "plain", [W + "/student_rule.py", "read", "--data-dir", B, "--student-dir", S, "--judge", JUDGE, "--run", RUN, "--reserved", RESERVED, "--scan", "scan-1",
                                     "--models", ",".join(models)], [measured, reserved_measured])
job("%s-audit" % RUN, False, "plain", [W + "/student_audit.py", "queries", "--student-dir", S, "--name", "train", "--run", RUN, "--slices", "R,T,H", "--workers", "32"])
# The training runs come first in the list: the queue starts jobs in the list's order, and with fewer GPUs than runs
# the run that waits must start on the first GPU that is freed, before any scoring (its recipe is the last, LK128,
# the one the plan allows to cut).
jobs.sort(key=lambda entry: 0 if entry["name"].startswith("train-run-") else 1)
json.dump(jobs, open(sys.argv[1], "w"), indent=1)
print(json.dumps({"jobs": len(jobs), "gpu_jobs": sum(1 for entry in jobs if entry["gpu"]), "models": models, "judge": JUDGE}))
