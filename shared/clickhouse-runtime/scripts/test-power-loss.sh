#!/usr/bin/env bash
# On demand, not part of verify: the engine's guarantees when the power goes (shared/clickhouse-runtime/README.md, "Power loss").
#   nix develop .#backend --command shared/clickhouse-runtime/scripts/test-power-loss.sh [EVIDENCE_DIRECTORY [SEED]]
#   nix develop .#backend --command shared/clickhouse-runtime/scripts/test-power-loss.sh EVIDENCE_DIRECTORY SEED NAME ARGUMENT...
# The first form runs every scenario below, each on a server and a disk of its own (nix/tests/with-power-loss-clickhouse.py),
# and exits 1 if one fails, naming it (`power-loss: FAILED: <names>`; `power-loss: every scenario passed` otherwise); the second runs one scenario with the arguments of PowerLossAcceptance (to reproduce a cut:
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
failed=()
# A scenario is not started while the host's 1-minute load is at the ceiling or above it (POWER_LOSS_MAX_LOAD, 64
# when not given): at a load of 124 a mount of the disk took 151 s in place of 0.15 s and no unit was acknowledged
# within the test's 60 s, which fails a scenario for the host's reasons. After half an hour of waiting it counts
# as failed, unrun.
ceiling=${POWER_LOSS_MAX_LOAD:-64}
calm() {
  local waited=0 load
  while load=$(cut -d' ' -f1 /proc/loadavg); (( ${load%.*} >= ceiling )); do
    if (( waited >= 1800 )); then return 1; fi
    if (( waited == 0 )); then echo "power-loss: waiting: the host's 1-minute load is $load, the ceiling $ceiling"; fi
    sleep 20
    waited=$((waited + 20))
  done
}
scenario() {
  local name=$1
  shift
  echo "power-loss: scenario $name: $*"
  if ! calm; then
    status=1
    failed+=("$name")
    echo "power-loss: scenario $name FAILED: not run, the host's load stayed at $ceiling or above for half an hour"
    return 0
  fi
  # The status is the fixture's, which is its command's: tee and the filter of what is shown end 0.
  if ! python3 nix/tests/with-power-loss-clickhouse.py --child-timeout-seconds=14400 "--evidence=$evidence/$name" \
    bash scripts/backend-sbt.sh "clickhouseRuntime/Test/runMain ponygirls.clickhouse.PowerLossAcceptance scenario=$name seed=$seed $*" 2>&1 |
    tee "$evidence/$name.log" | { grep --line-buffered -E '^(power-loss|mechanism)|error|rror\]' || true; }; then
    status=1
    failed+=("$name")
    echo "power-loss: scenario $name FAILED (log: $evidence/$name.log)"
  fi
}
verdict() {
  echo "power-loss: evidence in $evidence"
  if (( status == 0 )); then echo "power-loss: every scenario passed"; else echo "power-loss: FAILED: ${failed[*]}"; fi
  exit "$status"
}
if (( $# > 2 )); then
  shift 2
  scenario "$@"
  verdict
fi
# What the sweeps below are sized by: the writes of the disk that one INSERT and one start of the server make
# (measured 2026-12-02: a commit's INSERT 84 to 96, a staged one 86 to 103, a start 3 or 4 in 0.45 s).
scenario measure measure=30
# The existing guarantee, so that a failure below is the loss's: the same workload, the server killed, nothing lost.
scenario kill power=kill cuts=random:20,acked:5,readback:5,merged:5,rekill:5
# The audit's own negative control: a row with another text, a staged row with another text and a row removed, each
# by a mutation of the harness after two cycles without loss, are each said by the audit that follows.
scenario audit-control power=kill tamper=1 cuts=random:2
# Negative controls: with the tables' sync settings forced off by the harness, a cut loses acknowledged units.
scenario control-no-sync fsync=none expect=loss cuts=random:5,acked:5
scenario control-files-only fsync=files submitters=1 expect=loss cuts=acked:10
scenario control-directories-only fsync=directories expect=loss cuts=random:5,acked:5
# The engine's tables as it makes them: four submitters on two engines, cuts a few seconds apart, at every point.
scenario power renew=40 start-writes=4 start-millis=450 cuts=random:30,acked:30,insert:1-60,readback:20,staged:1-40,race:1-50,merge-control:15,merge-staged:10,merged:15,mutation:8,mutated:8,start:30,rekill:10
# One submitter: nothing else writes while its INSERT runs, so the sweep reaches every write of an INSERT, its last
# ones (the part's rename and the sync of its directory) included, and a cut right after an acknowledgement finds no
# later sync of another unit.
scenario power-single submitters=1 renew=40 cuts=acked:20,insert:1-100,staged:1-105
# The same after a minute of units: every part a merge wrote in the kernel's last half minute is then on the disk without its data.
scenario long submitters=2 cuts=long:900-900,long:900-900
# What a merged part's durability rests on. A test arrangement: the parts a merge replaced are removed after 1 s
# (production: old_parts_lifetime = 480 s), merged parts are not synced whatever the engine's tables say (today
# they say nothing, which is the same), and the server is let to start whatever it finds broken. A negative
# control: it loses acknowledged units. With the two settings that sync merged parts, the same cuts lose nothing
# and no part is broken at a start.
scenario merged-parts-removed old-parts=1 broken-parts=100000 merges=unsynced expect=loss cuts=removed:6,mutated:4
scenario merged-parts-synced old-parts=1 merges=synced cuts=removed:6,mutated:4,long:900-900
scenario merge-cost cost=6
verdict
