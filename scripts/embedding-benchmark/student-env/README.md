# The launchers of the student unit's runs, as they ran

Copies of the launchers of unit B3 (the student for 256 and 128 dimensions) as they ran on the benchmark's host on
2026-12-05, from the unit's private directory (`student/env/` under the benchmark's data directory; `detached.sh`
from `student/plan/`). They hold this host's paths and no private text. The Python scripts they call are one
directory up; the trainer is the neighbouring embedding repository's, run from a work tree under the private
directory (`student/src/`, its local branch `b3-domain-stage`).

| File | What |
|---|---|
| `paths.sh`, `flags.sh` | the paths of the runs; the trainer's flags by arm (the plan's section 4) |
| `cpu.sh`, `gpu.sh`, `detached.sh` | one script detached, with a log and a status file; `gpu.sh` takes a GPU (or several, for a model loaded on two) only when `nvidia-smi` shows no memory in use on it, and never GPU 0 |
| `stage1_data.sh` | stage 1 without a GPU: the written queries merged, the table, the builder, the check of A8, the harness's tables |
| `teacher.sh`, `tokcache.sh` | a shard of the teacher's vectors by the harness's `embed.py`; the token cache with control 7.1 |
| `stage1_gpu7.sh`, `stage1_finish.sh`, `wrong.sh` | the queries' teacher vectors, the anchors and the controls' vectors; the teacher array and the controls A9 (i) to (iv); the deliberately wrong computations of the plan's 12.6 |
| `train.sh` | one training run, the run at learning rate 0 of control (i), or the same with the trainer's agreement report (the start's own figures) |
| `stage2_jobs.py`, `gpu_queue.py` | stage 2 as a list of jobs with what each waits for, and the queue that runs it on a set of GPUs |
| `with_tokenizer_threads.py` | runs the trainer's builder with the tokenizer's own threads on (nothing of the builder changes) |
| `stage2_tail.sh` | the end of stage 2 once every pooled pair has a grade: the check of A7, the measures of both runs, the reading |
| `screen.sh`, `without_cudnn_attention.py` | control 7.4, the general screen of one model directory, run with the cuDNN attention backend off as the harness embeds |
| `after_queue.sh` | the screen and the start's agreement report after the queue's last GPU job (it stopped with the queue on 2026-12-05; the jobs were started by hand) |
| `stage3_jobs.py` | stage 3, the final test, as a list of jobs for `gpu_queue.py`; the same list for a rehearsal of it on scratch copies (`student_rehearsal.py`) |
| `mistralai__Mistral-Small-4-119B-2603.one-sequence.json` | the loading options the final test gives the judge of another family: unit J2's checked-in options of that model (`judge-options/`) with one sequence at a time, which is what that judge's view holds (`final_prepare.JUDGES` names it) |
| `serving_check.sh` | the serving check of the chosen checkpoint (the plan's A10; `student_serving.py`): the texts, the launcher's weights directory, the harness's vectors, a start of the model server for each of 768, 256 and 128, the comparison |

With `NAME=trial` the stage 1 launchers run on a trial corpus of 100 sessions: the rehearsal the plan's 12.6 names.

## Stage 3: the final test, once

By the coordinator's word, after the reviewer's check of the change that ends the window at 2026-12-06T21:58:09Z
(the owner's decision; the plan's 12.10), on the GPUs the coordinator names (never GPU 0).
The plan's 12.8 and 12.9 say which command holds which sentence; this is what the operator does.

1. The scripts' directory has no uncommitted change, and stays so: no commit is made between the manifest and the
   scoring (the scoring refuses another commit of the scripts).
2. The job list, with the number of instances of the judge of another family (each takes two GPUs; three on six
   GPUs), and the queue:

       python3 stage3_jobs.py final 3
       nohup setsid python3 $S/env/gpu_queue.py $S/final.jobs.json 1,2,3,4,5,6 $S/logs/stage3-queue.status 4 &

   The list is written once, to `$S/final.jobs.json`; a list that is there is not written again. The queue claims
   the list (`$S/final.jobs.json.claim`) and a second queue on it is refused. The first job is the final test's
   scan (`final_prepare.py scan`): it takes neither a limit nor a tree, and before the window's end it lists and
   opens nothing. The campaign's own sessions are those of the family of the session named in
   `$S/env/campaign_root.txt`. Every job has `$S/logs/final-<name>.log` and `.status`; the queue's lines are in
   its status file.
3. A failed job stops the queue; a queue started again goes on after the jobs that ended 0. Nothing is deleted to
   make a job pass, with two exceptions. A part of a judge's grading that stopped half-way leaves its part file
   (`<view>/judge/parts/…`), which holds no line of the store and is removed before the part is graded again. A
   claim that a killed job left (the queue's `<list>.claim`, a store's `<view>/judge/writing.claim`, the
   scoring's `$S/final/final.claim`) is a refusal that names it: check that its process is gone and that what it
   protects is whole (for a store: that its last line is whole and that the final run's record,
   `$S/final/appended/<judge>.jsonl`, ends where the store's file does), then remove the claim's directory. A
   store that holds bytes behind its last record is reported to the coordinator before anything else is done.
4. Every grading, merge and re-asking goes through `final_writers.py`, which records what it appended to a
   judge's store; the scoring admits a store only by those records. Nothing else writes to a judge's store
   between the manifest and the scoring.
5. The last jobs are the scoring (`student_rule.py final`: `$S/final/final.json`, written once) and its tables
   (`final-tables.log`). A scoring that refuses is reported to the coordinator with its message; the result of a
   scoring is never removed.

A rehearsal runs the same list on scratch copies (`stage3_jobs.py rehearsal <directory> <instances>` after
`student_rehearsal.py scratch`; the list is `<directory>/jobs.json`); its five steps that are bound to a setting are the rehearsal's own, its runs are
`rehearsal` and `rehearsal-reserved`, and its result is `rehearsal.json` in its own directory.
