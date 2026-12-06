#!/usr/bin/env bash
# Unit SV0, measurement M1: runs m1-short-scan.sql N times at each given hnsw.ef_search, each run a session and so a
# build of its own of both forms (pgvector draws each element's level at random), and prints for each run the rows
# that each form's scan returned of the 4,000 asked (today's; the form `text` with every piece of one owner; the form
# `text` with each piece of the shared text of an owner of its own). Inside `nix develop .#chronicle`, the cluster started:
#   SV0_DIR=... m1-repeat.sh N DATABASE EF [EF ...]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
n=$1; db=$2; shift 2
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) m1-short-scan.sql, $n runs at each of hnsw.ef_search $*; load $(cut -d' ' -f1-3 /proc/loadavg)"
counts() { awk -v from="$1" -v to="$2" 'index($0,from){f=1;next} to!="" && index($0,to){f=0} f && /\|/ && !/kind/ {gsub(/ /,""); split($0,a,"|"); s+=a[2]; k=k a[1] "=" a[2] " "} END{print s+0 " (" k ")"}'; }
nodes() { awk -v from="$1" -v to="$2" 'index($0,from){f=1;next} index($0,to){f=0} f {printf "%s%s", sep, $0; sep=" > "} END{print ""}'; }
for ef in "$@"; do
  for i in $(seq 1 "$n"); do
    out=$("$here/cluster.sh" psql -d "$db" -v ON_ERROR_STOP=1 -v ef="$ef" -f "$here/m1-short-scan.sql" 2>&1)
    today=$(printf '%s\n' "$out" | counts "today's form, asked for 4000" "plan, the form text")
    text=$(printf '%s\n' "$out" | counts "the form text, asked for 4000" "the form text with the shared text of 330 owners")
    owners=$(printf '%s\n' "$out" | counts "the form text with the shared text of 330 owners" "")
    plan=$(printf '%s\n' "$out" | nodes "plan, the form text" "the form text, asked for 4000")
    echo "ef_search $ef run $i: today's form $today; the form text, one owner $text; the form text, the shared text of 330 owners $owners; the plan of one owner's: $plan"
  done
done
echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) done; load $(cut -d' ' -f1-3 /proc/loadavg)"
