#!/usr/bin/env bash
# After the last GPU job of stage 2's queue (the reserved run's judge) has ended: control 7.4, the general screen of
# the start and of the three seed-1 checkpoints (the chosen one is one of them; the screen is no part of the choice)
# on GPUs 1, 3, 4 and 5, and the start's own agreement report (control 7.3's baseline) on GPU 6. Each through
# gpu.sh, which takes a GPU only when nvidia-smi shows no memory in use on it. Detached by the caller.
set -uo pipefail
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
STATUS=$S/logs/after-queue.status
echo "$(date -u +%FT%TZ) waiting for the reserved run's judge" > $STATUS
until grep -q "^exit 0" $S/logs/tuning-reserved-judge.status 2>/dev/null; do
  if grep -q "queue ended" $S/logs/stage2-queue.status && ! grep -q "^exit 0" $S/logs/tuning-reserved-judge.status 2>/dev/null; then
    echo "$(date -u +%FT%TZ) STOPPED: the queue ended without the reserved run's judge" >> $STATUS; exit 1
  fi
  sleep 10
done
# The judge's GPU is released a moment after its status line: wait until none of the five holds memory.
for attempt in $(seq 1 60); do
  busy=$(nvidia-smi --query-gpu=index,memory.used --format=csv,noheader,nounits | awk -F', ' '$1 ~ /^[13456]$/ && $2 != 0' | wc -l)
  [[ $busy == 0 ]] && break
  sleep 5
done
echo "$(date -u +%FT%TZ) started (GPUs of the five with memory in use: $busy)" >> $STATUS
cd $S/tmp
bash $S/env/screen.sh start $START 1 &
bash $S/env/screen.sh K-s1 $S/train/K-s1/delivered 3 &
bash $S/env/screen.sh LK-s1 $S/train/LK-s1/delivered 4 &
bash $S/env/screen.sh LK128-s1 $S/train/LK128-s1/delivered 5 &
bash $S/env/train.sh start-agreement 1 6 &
wait
for name in screen-start screen-K-s1 screen-LK-s1 screen-LK128-s1 train-run-start-agreement; do echo "$(date -u +%FT%TZ) $name $(tail -1 $S/logs/$name.status)" >> $STATUS; done
echo "$(date -u +%FT%TZ) finished" >> $STATUS
