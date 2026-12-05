#!/usr/bin/env bash
# The context archive's batches in real Pi sessions, before and from an instant, beside a replay of the same turns under
# the old bound of 16 targets per batch. Protocol: docs/drafts/20261205-1400-archive-cap-live-comparison.md.
#
#   scripts/experiments/archive-candidates/live-comparison.sh WORK_DIR SINCE [SESSIONS_ROOT]
#
# WORK_DIR       a new or empty directory. It receives a copy of every session file that holds an archive manifest (private
#                conversations: delete WORK_DIR/snapshot afterwards) and the outputs, which hold numbers, entry ids and
#                model names, no message text.
# SINCE          the instant the new bound went into use, as an ISO date and time, e.g. 2026-12-06T09:00:00Z.
# SESSIONS_ROOT  where Pi keeps its sessions; default ~/.pi/agent/sessions.
#
# Run from the repository's main checkout, on the host whose sessions are measured. Needs nix, node 24.22 or later and
# python3. The largest session takes about 3 GB of memory and 10 to 25 minutes in the two long steps.
set -euo pipefail

if [ $# -lt 2 ] || [ $# -gt 3 ]; then echo "Usage: $0 WORK_DIR SINCE [SESSIONS_ROOT]" >&2; exit 2; fi
work=$1; since=$2; root=${3:-$HOME/.pi/agent/sessions}
repo=$(cd "$(dirname "$0")/../../.." && pwd)
replay=$repo/scripts/experiments/archive-candidates/replay.mjs
archive=$repo/nix/pkg/pi-extensions/ponygirls-context-archive/src/archive.ts
manifest='"customType":"ponygirls.context-archive"'

mkdir -p "$work"
if [ -n "$(ls -A "$work")" ]; then echo "$work is not empty" >&2; exit 2; fi
work=$(cd "$work" && pwd)
PI_SDK_ROOT=$(nix build "$repo#pi-coding-agent" --no-link --print-out-paths)/lib/node_modules/pi-monorepo
export PI_SDK_ROOT
jobs=$(nproc); if [ "$jobs" -gt 32 ]; then jobs=32; fi
export WORK=$work REPLAY=$replay ARCHIVE=$archive RUN='node --max-old-space-size=200000 --disable-warning=ExperimentalWarning'

# A session file is copied up to its last line feed: a running session may be in the middle of a line, and every later
# step must read the same bytes.
mkdir "$work/snapshot" "$work/trace" "$work/verify" "$work/replay-16" "$work/log"
grep -rlF --include='*.jsonl' -e "$manifest" "$root" | sort > "$work/sessions.list" || true
if [ ! -s "$work/sessions.list" ]; then echo "no session with an archive manifest under $root" >&2; exit 1; fi
python3 - "$work" <<'PY'
import os, sys
work = sys.argv[1]
names = set()
for source in open(os.path.join(work, 'sessions.list')).read().splitlines():
    name = os.path.basename(source)
    if name in names: raise SystemExit(f'two session files are named {name}')
    names.add(name)
    with open(source, 'rb') as session: data = session.read()
    end = data.rfind(b'\n') + 1
    if end == 0: raise SystemExit(f'{source} holds no complete line')
    with open(os.path.join(work, 'snapshot', name), 'wb') as copy: copy.write(data[:end])
PY
ls "$work/snapshot" | sed 's/\.jsonl$//' > "$work/names.list"
echo "$(wc -l < "$work/names.list") sessions; Pi SDK $PI_SDK_ROOT" >&2

# One process per session and step; a step that fails for any session fails the run. A step's command names the
# session as $1.
step() {
  local name=$1 command=$2
  if ! xargs -a "$work/names.list" -d '\n' -P "$jobs" -I{} bash -c "$command"' 2> "$WORK/log/'"$name"'-$1.err" || { echo "$1"; exit 1; }' _ {} > "$work/log/$name.failed"; then
    echo "$name failed for: $(tr '\n' ' ' < "$work/log/$name.failed")(see $work/log)" >&2; exit 1
  fi
  echo "$name done" >&2
}
step trace '$RUN "$REPLAY" trace "$ARCHIVE" "$WORK/snapshot/$1.jsonl" "$WORK/trace/$1.json"'
$RUN "$replay" calibrate "$work/trace" "$work/calibration.json"
step verify '$RUN "$REPLAY" verify "$ARCHIVE" "$WORK/snapshot/$1.jsonl" "$WORK/trace/$1.json" "$WORK/calibration.json" "$WORK/verify/$1.json"'
mkdir "$work/replay-16/4096-16"
step replay '$RUN "$REPLAY" sim "$ARCHIVE" "$WORK/snapshot/$1.jsonl" "$WORK/trace/$1.json" "$WORK/calibration.json" "$WORK/replay-16/4096-16/$1.json" 4096/16 ""'
$RUN "$replay" batches "$work/trace" "$work/calibration.json" "$since" "$work/replay-16" "$work/verify" > "$work/report.md"
cat "$work/report.md"
echo "report: $work/report.md; delete $work/snapshot when done" >&2
