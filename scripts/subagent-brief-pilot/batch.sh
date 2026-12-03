#!/usr/bin/env bash
# Runs REPS sessions per scenario under each arm, CONCURRENCY at a time (default 6), one process per session.
# Usage: source env.sh; batch.sh ARMS_DIR OUTPUT_DIR LABEL "ARM ARM..." FIRST_REP REPS MODEL THINKING [SCENARIO...]
#   ARMS_DIR is what arms.sh built; the runs of arm a get the label LABEL-a. Without SCENARIO: every scenario.
set -euo pipefail
arms=${1:?ARMS_DIR}; out=${2:?OUTPUT_DIR}; label=${3:?LABEL}; names=${4:?ARMS}; first=${5:?FIRST_REP}; reps=${6:?REPS}; model=${7:?MODEL}; thinking=${8:?THINKING}
shift 8
here=$(cd "$(dirname "$0")" && pwd)
if [ $# -eq 0 ]; then mapfile -t scenarios < <(node -e "import('$here/scenarios.mjs').then(m => console.log(m.SCENARIOS.map(s => s.id).join('\n')))"); else scenarios=("$@"); fi
mkdir -p "$out"
plan=()
for rep in $(seq "$first" $(( first + reps - 1 ))); do for scenario in "${scenarios[@]}"; do for arm in $names; do plan+=("$arm $scenario $rep"); done; done; done
export PILOT_HERE=$here PILOT_ARMS=$arms PILOT_OUT=$out PILOT_LABEL=$label PILOT_MODEL=$model PILOT_THINKING=$thinking
printf '%s\n' "${plan[@]}" | xargs -P "${CONCURRENCY:-6}" -L 1 bash -c '
  timeout 1800 node "$PILOT_HERE/pilot.mjs" "$PILOT_LABEL-$1" "$PILOT_ARMS/$1/ponygirls-subagents" "$PILOT_ARMS/files" "$PILOT_OUT" "$2" "$3" "$PILOT_MODEL" "$PILOT_THINKING" 2>>"$PILOT_OUT/$PILOT_LABEL.stderr.log" | tail -1 || true
' _
