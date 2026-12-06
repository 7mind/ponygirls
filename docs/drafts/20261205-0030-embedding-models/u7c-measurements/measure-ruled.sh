#!/usr/bin/env bash
# Unit U7c: W 2 again with the reads in the order of CC.R21 (the chain and the values of its jobs once a unit), on
# the same rows (cluster.sh, load.sh). Usage: measure-ruled.sh BASE HERE OUT. One timed set, started only below a
# 1-minute load of 50 (it waits at most ninety minutes), run once.
set -uo pipefail
base=$1; here=$2; out=$3; mkdir -p "$out" "$base/scripts"
PG=${POSTGRES_HOME:-/nix/store/avwvm1l7jya4dlzcwi3b17wxl6yqv4aq-postgresql-and-plugins-18.7}/bin
export PGPASSWORD=scratch-u7c
python3 "$here/walk.py" "$base/sessions.tsv" ruled all > "$base/scripts/walk-ruled.sql"
n=0; while :; do before=$(cut -d' ' -f1 /proc/loadavg); awk -v l="$before" 'BEGIN{exit !(l<50)}' && break
  n=$((n+1)); [ "$n" -gt 540 ] && { echo "W2 ruled: no start within ninety minutes" > "$out/sets-ruled.txt"; exit 1; }; sleep 10; done
started=$(date -u +%H:%M:%S); s=$(date +%s.%N)
"$PG/psql" -h "$base" -U postgres -d chronicle -qAt -f "$base/scripts/walk-ruled.sql" > "$base/w2-ruled-units.tsv" 2> "$base/w2-ruled.err"; status=$?
e=$(date +%s.%N); after=$(cut -d' ' -f1 /proc/loadavg)
printf 'W2 walk, ruled order\tstarted=%s UTC\tload_before=%s\tload_after=%s\tseconds=%s\tstatus=%s\tstatements=%s\n' "$started" "$before" "$after" \
  "$(awk -v s="$s" -v e="$e" 'BEGIN{printf "%.1f", e-s}')" "$status" "$(grep -c ';$' "$base/scripts/walk-ruled.sql")" > "$out/sets-ruled.txt"
python3 - "$base/w2-ruled-units.tsv" "$out" > "$out/summary-ruled.txt" <<'PY'
import sys
u = [(int(a), b, int(c), int(d), int(e), int(f), float(g)) for a, b, c, d, e, f, g in (l.split() for l in open(sys.argv[1]) if l.strip())]
total = sum(x[6] for x in u)
print(f"W 2, ruled order: units {len(u)} seconds {total:.1f} sessions a minute {len(u) / total * 60:.0f} windows {sum(x[2] for x in u)} reads {sum(x[5] for x in u)}")
for kind in "ELBN":
    k = [x for x in u if x[1] == kind]
    print(f"  kind {kind}: units {len(k)} seconds {sum(x[6] for x in k):.1f} windows {sum(x[2] for x in k)} median unit {sorted(x[6] for x in k)[len(k) // 2]:.4f}")
print("  longest units (i kind windows chain messages reads seconds):")
for x in sorted(u, key=lambda x: -x[6])[:8]: print("   ", *x)
print("  units above 1 s:", sum(x[6] > 1 for x in u), "above 10 s:", sum(x[6] > 10 for x in u), "above 60 s:", sum(x[6] > 60 for x in u))
with open(sys.argv[2] + "/w2-ruled-longest-units.tsv", "w") as f:
    f.write("i\tkind\twindows\tchain\tmessages\treads\tseconds\n")
    for x in sorted(u, key=lambda x: -x[6])[:40]: f.write("\t".join(str(v) for v in x) + "\n")
PY
