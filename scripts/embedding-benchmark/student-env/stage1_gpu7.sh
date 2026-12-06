#!/usr/bin/env bash
# Stage 1 on one GPU while the teacher's passage shards run on the others: the teacher's vectors of the queries,
# then (once the token cache is built) the anchors' vectors of the start, the controls' sample, the harness's
# vectors of the start for controls (ii) and (iv), and the packed encoder's for (ii).
# Usage: stage1_gpu7.sh <gpu> <first step number>
set -uo pipefail
GPU=$1 FIRST=${2:-1}
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
T=$S/$NAME
source $S/env/flags.sh
PY="bash $B/env/python.sh quality -B"
STATUS=$S/logs/$NAME-stage1-gpu.status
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
  ( CUDA_VISIBLE_DEVICES=$gpu "$@" ) > "$S/logs/$NAME-stage1-gpu-$number-$name.log" 2>&1
  local status=$?
  echo "$(date -u +%FT%TZ) step $number $name exit $status seconds $(( $(date +%s) - start ))" >> "$STATUS"
  (( status == 0 )) || { echo "STOPPED at $name" >> "$STATUS"; exit 1; }
}
cd "$S/tmp"
step teacher-Q "$GPU" $PY $W/embed.py --data-dir $S --run $NAME --model reference --model-path $REFERENCE --family reference --table train/Q --kind query --shards 1 --shard 0 --store f16
step teacher-Q-merge none $PY $W/embed.py --data-dir $S --run $NAME --model reference --model-path $REFERENCE --family reference --table train/Q --kind query --shards 1 --shard -1 --store f16 --merge
while [[ ! -s $S/logs/$NAME-tokcache.status ]]; do sleep 20; done
grep -q "exit 0" $S/logs/$NAME-tokcache.status || { echo "the token cache failed" >> "$STATUS"; exit 1; }
cd "$SRC"
step anchors "$GPU" $PY $SRC/distill/fast/embed_rows.py --modes S,C,K --anchor-out $T/anchors.f16.npy -- $(common_flags) --dim-weights 1,1,2,2 --lr 1e-5 --epochs 0 --agree-items 0 --seed 1 --ckpt-every 0 --out $T/embed-out
cd "$S/tmp"
if [[ -e $S/runs/$NAME/control/sample.json ]]; then number=$((number + 1)); else
step sample none $PY $W/student_controls.py sample --data-dir $B --student-dir $S --name $NAME --model-dir $START
fi
step vectors-start "$GPU" $PY $W/student_controls.py vectors --student-dir $S --name $NAME --model start --model-path $START --family gemma --tables ii_Q:query,ii_D:document,iv_D:document
python3 -c "import json, sys; json.dump(sys.argv[1:], open('$T/packed-flags.json', 'w'))" $(common_flags) --dim-weights 1,1,2,2 --lr 1e-5 --epochs 0 --agree-items 0 --seed 1 --ckpt-every 0 --out $T/embed-out
cd "$SRC"
step packed "$GPU" $PY $W/student_controls.py packed --student-dir $S --name $NAME --trainer-dir $SRC --flags $T/packed-flags.json
echo "$(date -u +%FT%TZ) finished" >> "$STATUS"
