#!/usr/bin/env bash
# The provisioned lane: the storage engine and Haystack's storage as the restricted user of a database that the managed
# ClickHouse provider made (nix/clickhouse), on a server started from the provider's written configuration by the
# provider's script. Every other ClickHouse suite runs as the server's administrator in databases it creates itself;
# this one is where a missing privilege shows. Run from anywhere in the pinned shell (nix develop .#backend or
# .#chronicle), which names the server binary's manifest (PONYGIRLS_CLICKHOUSE_MANIFEST).
#   --withhold=PRIVILEGE   development only: the fixture revokes one of the provider's privileges from the key's user
#                          (SELECT, INSERT, CREATE TABLE, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree) before the
#                          suites run, to see which statement needs it
# JUnit XML lands in haystack/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or
# skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: haystack/scripts/test-clickhouse-provisioned.sh [--withhold=PRIVILEGE]'
fixture=(--key=haystack)
if (( $# == 1 )) && [[ $1 == --withhold=?* ]]; then fixture+=("$1"); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
: "${PONYGIRLS_CLICKHOUSE_MANIFEST:?use the pinned shell (nix develop .#backend)}"
mkdir -p haystack/target/validation-runs
report=$(mktemp -d "$PWD/haystack/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=haystack/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Haystack on provisioned ClickHouse test report: $report"
status=0
python3 nix/tests/with-provisioned-clickhouse.py "${fixture[@]}" bash scripts/backend-sbt.sh 'haystackServer/ProvisionedSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
