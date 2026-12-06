#!/usr/bin/env bash
# The deliberately wrong computations of the plan's 12.6 on one GPU, blocking: wrong.sh <gpu> (NAME: train or trial)
set -uo pipefail
GPU=$1
source /mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/env/paths.sh
NAME=${NAME:-train}
bash $S/env/gpu.sh $NAME-wrong-start $GPU quality $W/student_controls.py wrong --student-dir $S --name $NAME --model start --model-path $START --family gemma --control ii
bash $S/env/gpu.sh $NAME-wrong-reference $GPU quality $W/student_controls.py wrong --student-dir $S --name $NAME --model reference --model-path $REFERENCE --family reference --control iii
