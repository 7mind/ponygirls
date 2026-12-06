#!/usr/bin/env python3
"""Unit U7c: the summaries of measure.sh. Usage: summary.py BASE OUT"""
import re, sys
base, out = sys.argv[1:3]
def units(path): return [(int(a), b, int(c), int(d), int(e), int(f), float(g)) for a, b, c, d, e, f, g in (l.split() for l in open(path) if l.strip())]
# W 1
blocks, label = {}, None
for line in open(f"{out}/w1-plans.txt"):
    if line.startswith("## "): label = tuple(x.strip() for x in line[3:].split("|")); blocks[label] = {"nodes": [], "plan": None, "exec": None, "buffers": None}; continue
    if label is None: continue
    b = blocks[label]
    m = re.match(r"\s*(?:->\s*)?([A-Z][A-Za-z ]+?)(?: using \S+)?(?: on \S+(?: \S+)?)?\s+\(cost=", line)
    if m: b["nodes"].append(m.group(1).strip())
    if b["buffers"] is None and "Buffers:" in line: b["buffers"] = line.strip()[9:]
    m = re.match(r"Planning Time: ([\d.]+)", line); b["plan"] = float(m.group(1)) if m else b["plan"]
    m = re.match(r"Execution Time: ([\d.]+)", line); b["exec"] = float(m.group(1)) if m else b["exec"]
with open(f"{out}/w1-summary.tsv", "w") as f:
    f.write("session\tsettings\tstatement\tplanning_ms\texecution_ms\tbuffers\tnodes\n")
    for (s, setting, name), b in blocks.items():
        f.write(f"{s}\t{setting}\t{name}\t{b['plan']}\t{b['exec']}\t{b['buffers']}\t{' > '.join(b['nodes'])}\n")
print("W 1: session | statement | planning ms | execution ms (default settings)")
for (s, setting, name), b in blocks.items():
    if setting == "default": print(f"  {s} | {name} | {b['plan']} | {b['exec']}")
print("W 3, plans: statements whose plan differs with the two settings held")
for (s, setting, name), b in blocks.items():
    if setting == "held":
        d = blocks[(s, "default", name)]
        if d["nodes"] != b["nodes"]:
            print(f"  {s} | {name} | default {d['exec']} ms [{' > '.join(d['nodes'])}] | held {b['exec']} ms [{' > '.join(b['nodes'])}]")
# W 2
u = units(f"{base}/w2-units.tsv"); total = sum(x[6] for x in u)
print(f"W 2: units {len(u)} seconds {total:.1f} sessions a minute {len(u) / total * 60:.0f} windows {sum(x[2] for x in u)} reads {sum(x[5] for x in u)}")
for kind in "ELBN":
    k = [x for x in u if x[1] == kind]
    if k: print(f"  kind {kind}: units {len(k)} seconds {sum(x[6] for x in k):.1f} windows {sum(x[2] for x in k)} median unit {sorted(x[6] for x in k)[len(k) // 2]:.4f}")
print("  longest units (i kind windows chain messages reads seconds):")
longest = sorted(u, key=lambda x: -x[6])[:8]
for x in longest: print("   ", *x)
print("  units above 1 s:", sum(x[6] > 1 for x in u), "above 10 s:", sum(x[6] > 10 for x in u), "above 60 s:", sum(x[6] > 60 for x in u))
with open(f"{out}/w2-longest-units.tsv", "w") as f:
    f.write("i\tkind\twindows\tchain\tmessages\treads\tseconds\n")
    for x in sorted(u, key=lambda x: -x[6])[:40]: f.write("\t".join(str(v) for v in x) + "\n")
# W 3
r = {}
for mode in ("reads-savepoint", "reads-held", "held", "savepoint"):
    try: r[mode] = units(f"{base}/w3-{mode}.tsv")
    except OSError: continue
    print(f"W 3 {mode}: units {len(r[mode])} reads {sum(x[5] for x in r[mode])} seconds {sum(x[6] for x in r[mode]):.2f}")
if "reads-savepoint" in r and "reads-held" in r:
    n = sum(x[5] for x in r["reads-savepoint"]); d = sum(x[6] for x in r["reads-savepoint"]) - sum(x[6] for x in r["reads-held"])
    print(f"  the savepoint, the reads alone: {d * 1000 / n:.3f} ms a read over {n} reads")
if "savepoint" in r and "held" in r:
    n = sum(x[5] for x in r["savepoint"]); d = sum(x[6] for x in r["savepoint"]) - sum(x[6] for x in r["held"])
    print(f"  the savepoint, whole units against the settings held: {d:.2f} s over {n} reads and {sum(x[2] for x in r['savepoint'])} windows")
