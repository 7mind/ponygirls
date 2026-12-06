#!/usr/bin/env bash
# One shard of the teacher's vectors of a table of the training corpus, by the harness's unchanged embed.py:
# teacher.sh <table Q|D> <shards> <shard> <gpu 1..7>; teacher.sh <table> <shards> merge
set -uo pipefail
TABLE=$1 SHARDS=$2 SHARD=$3
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
KIND=document; [[ $TABLE == Q ]] && KIND=query
COMMON="--data-dir $S --run $NAME --model reference --model-path $REFERENCE --family reference --table train/$TABLE --kind $KIND --shards $SHARDS --store f16"
if [[ $SHARD == merge ]]; then
  exec bash $S/env/cpu.sh $NAME-teacher-$TABLE-merge quality $W/embed.py $COMMON --shard -1 --merge
fi
exec bash $S/env/gpu.sh $NAME-teacher-$TABLE-$SHARD $4 quality $W/embed.py $COMMON --shard $SHARD
