#!/usr/bin/env bash
# One training run of the student unit, detached by the caller: train.sh <K|LK|LK128|zero|start-agreement> <seed> <gpu 1..7>
# `zero` is control A9 (i): the LK recipe for 20 steps at learning rate 0, without an agreement report;
# `start-agreement` is the same with the report: the start's figures beside the runs' (control 7.3).
set -uo pipefail
ARM=$1 SEED=$2 GPU=$3
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
T=$S/$NAME
source $S/env/flags.sh
if [[ $ARM == zero ]]; then
  EPOCHS=$(python3 -c "import json; print(20.5 / (json.load(open('$T/fq/record.json'))['training_queries'] // 256))")
  FLAGS="$(common_flags) $(target_flags) $(arm_flags LK) --lr 0 --epochs $EPOCHS --agree-items 0 --seed $SEED --ckpt-every 0 --out $T/zero"
  LOG=$NAME-run-zero
elif [[ $ARM == start-agreement ]]; then
  # The start's own figures of the trainer's agreement report (control 7.3's baseline): the same 20 steps at
  # learning rate 0, which leave the weights as they are (control (i)), with the report on the held-out rows.
  EPOCHS=$(python3 -c "import json; print(20.5 / (json.load(open('$T/fq/record.json'))['training_queries'] // 256))")
  FLAGS="$(common_flags) $(target_flags) $(arm_flags LK) --lr 0 --epochs $EPOCHS --agree-items 20000 --seed $SEED --ckpt-every 0 --out $T/start-agreement"
  LOG=$NAME-run-start-agreement
else
  FLAGS="$(common_flags) $(target_flags) $(arm_flags $ARM) --lr 1e-5 --epochs 1 --agree-items 20000 --seed $SEED --ckpt-every 500 --resume --out $T/$ARM-s$SEED"
  LOG=$NAME-run-$ARM-s$SEED
fi
git -C $SRC rev-parse HEAD > $S/logs/$LOG.commit
GPU_CWD=$SRC exec bash $S/env/gpu.sh $LOG $GPU quality $SRC/distill/train_fast.py $FLAGS
