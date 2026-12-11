#!/usr/bin/env bash
# Off-lane, on a fresh owned server for one corpus size, through the pinned shell.
set -euo pipefail
cd "$(dirname "$0")/../../.."
case "$#:${5:-}" in
  4:) child_seconds=900 ;;
  5:--broad-vector-rank) child_seconds=2400 ;;
  *) echo 'Usage: measure-read-limits.sh PIECES SESSIONS TEXT_BYTES VALUE_BYTES [--broad-vector-rank]' >&2; exit 2 ;;
esac
: "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle)}"
mkdir -p .local shared/retrieval-clickhouse/target/validation-runs
report=$(mktemp -d "$PWD/shared/retrieval-clickhouse/target/validation-runs/read-limits.XXXXXX")
echo "Read limits measurement: $report"
# Short socket path for ClickHouse. Resolve the physical classpath before starting the server.
export TMPDIR="/proc/$$/cwd/.local"
classfile=$(mktemp "$TMPDIR/read-limits-classpath.XXXXXX")
trap 'rm -f -- "$classfile"' EXIT
bash scripts/backend-sbt.sh \
  "set retrievalClickhouse / Test / testChildClasspath := Def.uncached { val converter = fileConverter.value; val cp = (retrievalClickhouse / Test / fullClasspath).value.map(entry => converter.toPath(entry.data).toString).mkString(java.io.File.pathSeparator); IO.write(file(\"$classfile\"), cp); cp }" \
  'retrievalClickhouse/Test/testChildClasspath' 2>&1 | tee "$report/classpath.log"
classpath=$(cat "$classfile")
: "${classpath:?sbt did not write the measurement classpath}"
while read -r load _ </proc/loadavg && (( ${load%.*} >= 90 )) && [[ $load != 90.00 ]]; do sleep 5; done
python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds="$child_seconds" \
  java -cp "$classpath" ponygirls.retrieval.clickhouse.MeasureReadLimits "$@" 2>&1 | tee "$report/run.log"
