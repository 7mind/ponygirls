#!/usr/bin/env bash
# Runs a Python script of the unit detached on one GPU or on several, in the trainer's environment (quality) or
# vLLM's, with a log and a status file under student/logs: gpu.sh <name> <gpus: 3 or 3,4> <quality|vllm> <script>
# [arguments...]. A GPU is taken only when nvidia-smi shows no memory in use on it; GPU 0 is never taken.
set -uo pipefail
NAME=$1 GPU=$2 VENV=$3; shift 3
S=/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student
[[ $GPU =~ ^[1-7](,[1-7])*$ ]] || { echo 'GPUs: of 1 to 7, comma-separated' >&2; exit 2; }
: > "$S/logs/$NAME.status"
for one in ${GPU//,/ }; do
  used=$(nvidia-smi --query-gpu=memory.used --format=csv,noheader,nounits -i "$one" | tr -d ' ')
  if [[ $used != 0 ]]; then
    echo "refused: GPU $one has $used MiB in use" > "$S/logs/$NAME.log"
    echo "exit 75 seconds 0 ended $(date -u +%FT%TZ)" >> "$S/logs/$NAME.status"
    exit 75
  fi
done
cd "${GPU_CWD:-$S/tmp}"
start=$(date +%s)
CUDA_VISIBLE_DEVICES=$GPU bash "$S/../env/python.sh" "$VENV" -B "$@" > "$S/logs/$NAME.log" 2>&1
echo "exit $? seconds $(( $(date +%s) - start )) ended $(date -u +%FT%TZ)" >> "$S/logs/$NAME.status"
