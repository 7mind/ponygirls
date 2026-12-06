#!/usr/bin/env bash
# Stage 1, the data chain without a GPU: the written queries merged, the builder's table, the trainer's builder (its
# work tree, white space kept), the check of A8, and the harness's tables for the teacher. Every step's exit status
# goes to logs/stage1-data.status; a failed step stops the chain. Usage: stage1_data.sh <first step number>
set -uo pipefail
FIRST=${1:-1}
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
PY="bash $B/env/python.sh quality -B"
T=$S/train
STATUS=$S/logs/stage1-data.status
number=0
step() { # step <name> <command...>
  local name=$1; shift
  number=$((number + 1))
  (( number >= FIRST )) || return 0
  local start=$(date +%s)
  ( "$@" ) > "$S/logs/stage1-$number-$name.log" 2>&1
  local status=$?
  echo "$(date -u +%FT%TZ) step $number $name exit $status seconds $(( $(date +%s) - start ))" >> "$STATUS"
  (( status == 0 )) || { echo "STOPPED at $name" >> "$STATUS"; exit 1; }
}
cd "$S/tmp"
export CUDA_VISIBLE_DEVICES=
step merge env PYTHONDONTWRITEBYTECODE=1 python3 $W/student_queries.py merge --student-dir $S --name train --shards 7
step table $PY $W/student_corpus.py table --data-dir $B --student-dir $S --name train --max-results 1024 --workers 32
anchors() { python3 -c "import json; steps = json.load(open('$T/fq/record.json'))['training_queries'] // 256; print('S=%d,C=%d,K=%d' % (steps * 256, steps * 128, steps * 128))"; }
step build bash -c "$PY $S/env/with_tokenizer_threads.py $SRC/distill/build_fq_corpus.py build --fq $T/fq --m3-corpus $M3C --tokenizer-model $START --max-len 2048 --heldout-queries 2000 --anchor-rows \$(python3 -c \"import json; steps = json.load(open('$T/fq/record.json'))['training_queries'] // 256; print('S=%d,C=%d,K=%d' % (steps * 256, steps * 128, steps * 128))\") --anchor-heldout-rows 20000 --seed 20261206 --out $T/corpus --keep-trailing-whitespace"
step check $PY $W/student_corpus.py check --student-dir $S --name train
step tables $PY $W/student_corpus.py tables --student-dir $S --name train
echo "$(date -u +%FT%TZ) finished" >> "$STATUS"
