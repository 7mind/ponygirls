#!/usr/bin/env bash
# The trainer's token cache of the training corpus, its own verify (7.1) and the cache against the harness's
# tokenization (7.1), without a GPU. Status: logs/tokcache.status (one line when all three are done or one failed).
set -uo pipefail
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
T=$S/$NAME
PY="bash $B/env/python.sh quality -B"
cd "$S/tmp"
export CUDA_VISIBLE_DEVICES=
start=$(date +%s)
: > $S/logs/$NAME-tokcache.status
{ $PY $SRC/distill/tokcache.py build --student eg2 --init $START --corpus $T/corpus/corpus.parquet --max-len 2048 --root $T/tokcache --workers 48 \
  && $PY $SRC/distill/tokcache.py verify --student eg2 --init $START --corpus $T/corpus/corpus.parquet --max-len 2048 --root $T/tokcache --samples 20000 --longest 500 --report $T/tokcache_verify.json \
  && $PY $W/student_controls.py tokens --student-dir $S --name $NAME --model-dir $START; } > $S/logs/$NAME-tokcache.log 2>&1
echo "exit $? seconds $(( $(date +%s) - start )) ended $(date -u +%FT%TZ)" >> $S/logs/$NAME-tokcache.status
