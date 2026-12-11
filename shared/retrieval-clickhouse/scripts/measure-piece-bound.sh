#!/usr/bin/env bash
# Off-lane measurement; an owned ClickHouse is created and destroyed for each invocation.
set -euo pipefail
cd "$(dirname "$0")/../../.."
case "${1:-all}" in all|sample|threshold|million) ;; *) echo 'Usage: measure-piece-bound.sh [all|sample|threshold|million]' >&2; exit 2 ;; esac
if (( $# > 1 )); then exit 2; fi
: "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle)}"
# The fixture binds a Unix socket below TMPDIR; long worktree paths exceed sockaddr_un.
mkdir -p .local
export TMPDIR="/proc/$$/cwd/.local"
classfile=$(mktemp "$TMPDIR/piece-bound-classpath.XXXXXX")
trap 'rm -f -- "$classfile"' EXIT
# Resolve physical paths with sbt's converter, then release sbt before the long owned-server run.
bash scripts/backend-sbt.sh \
  "set retrievalClickhouse / Test / testChildClasspath := Def.uncached { val converter = fileConverter.value; val cp = (retrievalClickhouse / Test / fullClasspath).value.map(entry => converter.toPath(entry.data).toString).mkString(java.io.File.pathSeparator); IO.write(file(\"$classfile\"), cp); cp }" \
  'retrievalClickhouse/Test/testChildClasspath'
classpath=$(cat "$classfile")
: "${classpath:?sbt did not write the measurement classpath}"
python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=43200 \
  java -cp "$classpath" ponygirls.retrieval.clickhouse.MeasurePieceBound "${1:-all}"
