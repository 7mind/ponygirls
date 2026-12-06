#!/usr/bin/env bash
# The end of stage 2 once every pooled pair of both runs has a grade (A7): the check that it is so, the measures of
# both runs side by side, and the reading of both with the benchmark's stock and October arms as rows beside the six
# models. Without a GPU. A failed step stops it. Status: student/logs/stage2-tail.status. Detached by the caller.
set -uo pipefail
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
KEY=$(ls $S/judges | grep '^Qwen__Qwen3-30B-A3B-Instruct-2507-')
VIEW=$S/judges/$KEY
STATUS=$S/logs/stage2-tail.status
: > $STATUS
step() {  # name command...
  local name=$1; shift
  local start=$(date +%s)
  PYTHONDONTWRITEBYTECODE=1 "$@" > $S/logs/tail-$name.log 2>&1
  local code=$?
  echo "$(date -u +%FT%TZ) $name exit $code seconds $(( $(date +%s) - start ))" >> $STATUS
  return $code
}
cd $S/tmp
for run in tuning tuning-reserved; do
  step graded-$run python3 $W/student_rule.py graded --student-dir $S --judge $KEY --run $run --slices R,T,H || { echo "$(date -u +%FT%TZ) STOPPED at graded-$run" >> $STATUS; exit 1; }
done
step measure-tuning python3 $W/measure.py --data-dir $VIEW --run tuning --slices R,T,H,S &
first=$!
step measure-tuning-reserved python3 $W/measure.py --data-dir $VIEW --run tuning-reserved --slices R,T,H,S &
second=$!
wait $first && wait $second || { echo "$(date -u +%FT%TZ) STOPPED at measure" >> $STATUS; exit 1; }
step read python3 $W/student_rule.py read --data-dir $B --student-dir $S --judge $KEY --run tuning --reserved tuning-reserved --scan scan-1 \
  --models K-s1,K-s2,LK-s1,LK-s2,LK128-s1,LK128-s2,student,eg2 || { echo "$(date -u +%FT%TZ) STOPPED at read" >> $STATUS; exit 1; }
echo "$(date -u +%FT%TZ) finished" >> $STATUS
