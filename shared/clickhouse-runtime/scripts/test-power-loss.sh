#!/usr/bin/env bash
# On demand, not part of verify: the engine's guarantees when the power goes (shared/clickhouse-runtime/README.md, "Power loss").
#   nix develop .#backend --command shared/clickhouse-runtime/scripts/test-power-loss.sh [EVIDENCE_DIRECTORY [SEED]]
#   nix develop .#backend --command shared/clickhouse-runtime/scripts/test-power-loss.sh EVIDENCE_DIRECTORY SEED NAME ARGUMENT...
# The first form runs every scenario below, each on a server and a disk of its own (nix/tests/with-power-loss-clickhouse.py),
# and fails if one fails; the second runs one scenario with the arguments of PowerLossAcceptance (to reproduce a cut:
# the seed, `cuts=<point>:<write>-<write>`). The host needs /dev/fuse and a setuid fusermount3; the disk is 16 GiB,
# sparse, in memory (/dev/shm) when that exists. Each scenario writes <name>-seed<seed>.txt and mechanism.txt to
# EVIDENCE_DIRECTORY/<name>, with the server's logs and a listing of the disk for a cycle that found something.
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend)}" "${PONYGIRLS_POWER_LOSS_TOOLS:?use the pinned shell (nix develop .#backend)}"
evidence=${1:-$(mktemp -d "${TMPDIR:-/tmp}/ponygirls-power-loss.XXXXXX")}
seed=${2:-1}
mkdir -p "$evidence"
evidence=$(cd "$evidence" && pwd)
status=0
scenario() {
  local name=$1
  shift
  echo "power-loss: scenario $name: $*"
  python3 nix/tests/with-power-loss-clickhouse.py --child-timeout-seconds=14400 "--evidence=$evidence/$name" \
    bash scripts/backend-sbt.sh "clickhouseRuntime/Test/runMain ponygirls.clickhouse.PowerLossAcceptance scenario=$name seed=$seed $*" 2>&1 |
    tee "$evidence/$name.log" | grep --line-buffered -E '^(power-loss|mechanism)|error|rror\]' || true
  if [[ ${PIPESTATUS[0]} != 0 ]]; then status=1; echo "power-loss: scenario $name FAILED (log: $evidence/$name.log)"; fi
}
if (( $# > 2 )); then
  shift 2
  scenario "$@"
  exit "$status"
fi
# The existing guarantee, so that a failure below is the loss's: the same workload, the server killed, nothing lost.
scenario kill power=kill cuts=random:20,acked:5,readback:5,merged:5
# Negative controls: with the tables' sync settings forced off by the harness, a cut loses acknowledged units.
scenario control-no-sync fsync=none expect=loss cuts=random:5,acked:5
scenario control-files-only fsync=files submitters=1 expect=loss cuts=acked:10
scenario control-directories-only fsync=directories expect=loss cuts=random:5,acked:5
# The engine's tables as it makes them: cuts a few seconds apart, at every point.
scenario power renew=40 cuts=random:30,acked:30,insert:1-60,readback:20,staged:1-40,race:1-50,merge-control:15,merge-staged:10,merged:15,mutation:8,mutated:8,start:15
# The same after a minute of units: every part a merge wrote in the kernel's last half minute is then on the disk without its data.
scenario long submitters=2 cuts=long:900-900,long:900-900
# What a merged part's durability rests on. A test arrangement: the parts a merge replaced are removed after 1 s
# (production: old_parts_lifetime = 480 s), and the server is let to start whatever it finds broken (what its refusal
# of the scenario above tells an operator to do). Expected to lose acknowledged units until merged parts are synced;
# with the two settings that sync them, the same cuts lose nothing and no part is broken at a start.
scenario merged-parts-removed old-parts=1 broken-parts=100000 expect=loss cuts=removed:6,mutated:4
scenario merged-parts-synced old-parts=1 merges=synced cuts=removed:6,mutated:4,long:900-900
scenario merge-cost cost=6
echo "power-loss: evidence in $evidence"
exit "$status"
