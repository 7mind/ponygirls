#!/usr/bin/env bash
# Stage 1 after the teacher's shards: the merges, the teacher array in the corpus's id order, then the controls
# A9 (i) to (iv). Usage: stage1_finish.sh <gpu a> <gpu b> <shards of the passage table> <first step number>
set -uo pipefail
GPUA=$1 GPUB=$2 SHARDS=$3 FIRST=${4:-1}
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
T=$S/$NAME
PY="bash $B/env/python.sh quality -B"
STATUS=$S/logs/$NAME-stage1-finish.status
number=0
step() { # step <name> <gpu or none> <command...>
  local name=$1 gpu=$2; shift 2
  number=$((number + 1))
  (( number >= FIRST )) || return 0
  if [[ $gpu != none ]]; then
    local used=$(nvidia-smi --query-gpu=memory.used --format=csv,noheader,nounits -i "$gpu" | tr -d ' ')
    [[ $used == 0 ]] || { echo "$(date -u +%FT%TZ) step $number $name refused: GPU $gpu has $used MiB in use" >> "$STATUS"; exit 75; }
  else
    gpu=
  fi
  local start=$(date +%s)
  ( CUDA_VISIBLE_DEVICES=$gpu "$@" ) > "$S/logs/$NAME-stage1-finish-$number-$name.log" 2>&1
  local status=$?
  echo "$(date -u +%FT%TZ) step $number $name exit $status seconds $(( $(date +%s) - start ))" >> "$STATUS"
  (( status == 0 )) || { echo "STOPPED at $name" >> "$STATUS"; exit 1; }
}
cd "$S/tmp"
step teacher-D-merge none $PY $W/embed.py --data-dir $S --run $NAME --model reference --model-path $REFERENCE --family reference --table train/D --kind document --shards $SHARDS --shard -1 --store f16 --merge
step shards none $PY $W/student_corpus.py shards --student-dir $S --name $NAME --model reference
step teacher-merge none $PY $SRC/distill/build_fq_corpus.py teacher-merge --corpus $T/corpus/corpus.parquet --parts $T/teacher_parts --m3-teacher $M3T --dim 4096 --out $T/teacher.f16.npy
step zero-run "$GPUA" env NAME=$NAME bash -c "bash $S/env/train.sh zero 1 $GPUA; grep -q '^exit 0 ' $S/logs/$NAME-run-zero.status"
step zero-control none $PY $W/student_controls.py zero --student-dir $S --run $NAME/zero --start-dir $START
step zero-deliver none env PYTHONDONTWRITEBYTECODE=1 python3 $W/student_deliver.py make --student-dir $S --run $NAME/zero --stock-dir $STOCK
step vectors-zero "$GPUA" $PY $W/student_controls.py vectors --student-dir $S --name $NAME --model zero --model-path $T/zero/delivered --family gemma --tables iv_D:document
step vectors-reference "$GPUB" $PY $W/student_controls.py vectors --student-dir $S --name $NAME --model reference --model-path $REFERENCE --family reference --tables iii_Q:query,iii_D:document
step faults none $PY $W/student_controls.py faults --student-dir $S --name $NAME
step report none $PY $W/student_controls.py report --data-dir $B --student-dir $S --name $NAME
echo "$(date -u +%FT%TZ) finished" >> "$STATUS"
