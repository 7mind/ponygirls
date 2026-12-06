#!/usr/bin/env bash
# Unit U7c, measurements W 1 to W 3 on the cluster of cluster.sh with the rows of load.sh.
# Usage: measure.sh BASE HERE OUT. Each timed set starts only below a 1-minute load of 50 (it waits at most ninety
# minutes) and is run once; sets.txt has the load before and after each.
set -uo pipefail
base=$1; here=$2; out=$3; mkdir -p "$out" "$base/scripts"
PG=${POSTGRES_HOME:-/nix/store/avwvm1l7jya4dlzcwi3b17wxl6yqv4aq-postgresql-and-plugins-18.7}/bin
export PGPASSWORD=scratch-u7c
p() { "$PG/psql" -h "$base" -U postgres -d chronicle -qAt "$@"; }
gate() { local n=0 l
  while :; do l=$(cut -d' ' -f1 /proc/loadavg)
    if awk -v l="$l" 'BEGIN{exit !(l<50)}'; then echo "$l"; return 0; fi
    n=$((n+1)); [ "$n" -gt 540 ] && return 1; sleep 10; done; }
timed() { local name=$1 script=$2 result=$3 before after s e started status
  before=$(gate) || { printf '%s\tno start within ninety minutes\n' "$name" >> "$out/sets.txt"; return 1; }
  started=$(date -u +%H:%M:%S); s=$(date +%s.%N)
  p -f "$script" > "$result" 2> "$result.err"; status=$?
  e=$(date +%s.%N); after=$(cut -d' ' -f1 /proc/loadavg)
  printf '%s\tstarted=%s UTC\tload_before=%s\tload_after=%s\tseconds=%s\tstatus=%s\n' "$name" "$started" "$before" "$after" \
    "$(awk -v s="$s" -v e="$e" 'BEGIN{printf "%.1f", e-s}')" "$status" >> "$out/sets.txt"; }
t="$base/sessions.tsv"; w="$here/walk.py"
medianE=$(awk '$2=="E" && $3==5 && $5==1 {print $1; exit}' "$t"); medianL=$(awk '$2=="L" && $3==4 {print $1; exit}' "$t")
largestL=$(awk '$2=="L" {print $1; exit}' "$t")
{ echo '\echo ## the list | default | the list of reading c7'; grep -v '^--' "$here/../u7c-readings/c7-list-plan.sql"
  python3 "$w" "$t" plans "only:$medianE,1,$medianL,$largestL"; } > "$base/scripts/plans.sql"
python3 "$w" "$t" savepoint all > "$base/scripts/walk.sql"
for mode in reads-savepoint reads-held held savepoint; do python3 "$w" "$t" "$mode" every:10 > "$base/scripts/sample-$mode.sql"; done
: > "$out/sets.txt"
timed "W1 plans" "$base/scripts/plans.sql" "$out/w1-plans.txt"
timed "W2 walk" "$base/scripts/walk.sql" "$base/w2-units.tsv"
for mode in reads-savepoint reads-held held savepoint; do timed "W3 $mode" "$base/scripts/sample-$mode.sql" "$base/w3-$mode.tsv"; done
python3 "$here/summary.py" "$base" "$out" > "$out/summary.txt" 2>&1
echo done >> "$out/sets.txt"
