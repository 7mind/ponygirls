#!/usr/bin/env bash
# Runs a Python script of the unit detached without a GPU, in the trainer's environment (quality) or vLLM's, with a
# log and a status file under student/logs: cpu.sh <name> <quality|vllm> <script> [arguments...]
set -uo pipefail
NAME=$1 VENV=$2; shift 2
S=/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student
cd "$S/tmp"
: > "$S/logs/$NAME.status"
start=$(date +%s)
CUDA_VISIBLE_DEVICES= bash "$S/../env/python.sh" "$VENV" -B "$@" > "$S/logs/$NAME.log" 2>&1
echo "exit $? seconds $(( $(date +%s) - start )) ended $(date -u +%FT%TZ)" >> "$S/logs/$NAME.status"
