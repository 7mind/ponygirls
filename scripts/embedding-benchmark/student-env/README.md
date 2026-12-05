# The launchers of the student unit's runs, as they ran

Copies of the launchers of unit B3 (the student for 256 and 128 dimensions) as they ran on the benchmark's host on
2026-12-05, from the unit's private directory (`student/env/` under the benchmark's data directory; `detached.sh`
from `student/plan/`). They hold this host's paths and no private text. The Python scripts they call are one
directory up; the trainer is the neighbouring embedding repository's, run from a work tree under the private
directory (`student/src/`, its local branch `b3-domain-stage`).

| File | What |
|---|---|
| `paths.sh`, `flags.sh` | the paths of the runs; the trainer's flags by arm (the plan's section 4) |
| `cpu.sh`, `gpu.sh`, `detached.sh` | one script detached, with a log and a status file; `gpu.sh` takes a GPU only when `nvidia-smi` shows no memory in use on it, and never GPU 0 |
| `stage1_data.sh` | stage 1 without a GPU: the written queries merged, the table, the builder, the check of A8, the harness's tables |
| `teacher.sh`, `tokcache.sh` | a shard of the teacher's vectors by the harness's `embed.py`; the token cache with control 7.1 |
| `stage1_gpu7.sh`, `stage1_finish.sh`, `wrong.sh` | the queries' teacher vectors, the anchors and the controls' vectors; the teacher array and the controls A9 (i) to (iv); the deliberately wrong computations of the plan's 12.6 |
| `train.sh` | one training run, the run at learning rate 0 of control (i), or the same with the trainer's agreement report (the start's own figures) |
| `stage2_jobs.py`, `gpu_queue.py` | stage 2 as a list of jobs with what each waits for, and the queue that runs it on a set of GPUs |
| `with_tokenizer_threads.py` | runs the trainer's builder with the tokenizer's own threads on (nothing of the builder changes) |
| `stage2_tail.sh` | the end of stage 2 once every pooled pair has a grade: the check of A7, the measures of both runs, the reading |
| `screen.sh`, `without_cudnn_attention.py` | control 7.4, the general screen of one model directory, run with the cuDNN attention backend off as the harness embeds |
| `after_queue.sh` | the screen and the start's agreement report after the queue's last GPU job (it stopped with the queue on 2026-12-05; the jobs were started by hand) |

With `NAME=trial` the stage 1 launchers run on a trial corpus of 100 sessions: the rehearsal the plan's 12.6 names.
