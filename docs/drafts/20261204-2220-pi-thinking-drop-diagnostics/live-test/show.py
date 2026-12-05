#!/usr/bin/env python3
"""Per answer of a live-test session: turn, thinking blocks (signed), entries of the API's drop report, usage, where edits fell. Numbers only."""
import json, sys
rows = []; turn = 0; pending_edits = 0; pending_compactions = 0
for line in open(sys.argv[1], encoding="utf-8"):
    if not line.strip(): continue
    e = json.loads(line); t = e.get("type"); m = e.get("message") or {}
    if t == "context_edit": pending_edits += 1
    elif t == "compaction": pending_compactions += 1
    elif t == "message" and m.get("role") == "user": turn += 1
    elif t == "message" and m.get("role") == "assistant":
        c = m.get("content") if isinstance(m.get("content"), list) else []
        u = m.get("usage") or {}
        paths = [x.get("path") for d in (m.get("diagnostics") or []) if d.get("type") == "anthropic_input_transformations" for x in ((d.get("details") or {}).get("transformations") or []) if isinstance(x, dict)]
        where = sorted({int(p.split(".")[1]) for p in paths if isinstance(p, str) and p.split(".")[0] == "messages" and p.split(".")[1].isdigit()})
        dropped = sum(sum(1 for x in ((d.get("details") or {}).get("transformations") or []) if isinstance(x, dict) and x.get("type") == "thinking_dropped") for d in (m.get("diagnostics") or []) if d.get("type") == "anthropic_input_transformations")
        total = (u.get("input") or 0) + (u.get("cacheRead") or 0) + (u.get("cacheWrite") or 0)
        rows.append({"turn": turn, "thinking": sum(1 for x in c if x.get("type") == "thinking" and x.get("thinkingSignature")), "tool": sum(1 for x in c if x.get("type") == "toolCall"),
                     "dropped": dropped, "in": total, "read": u.get("cacheRead") or 0, "write": u.get("cacheWrite") or 0, "fresh": u.get("input") or 0, "out": u.get("output") or 0,
                     "stop": m.get("stopReason"), "edits": pending_edits, "compactions": pending_compactions, "where": where, "other": [d.get("type") for d in (m.get("diagnostics") or []) if d.get("type") != "anthropic_input_transformations"]})
        pending_edits = 0; pending_compactions = 0
if len(sys.argv) > 2 and sys.argv[2] == "table":
    print("turn req | thinking tool | dropped | input total  cached%  written | out | edits before | stop")
    seen = {}
    for r in rows:
        seen[r["turn"]] = seen.get(r["turn"], 0) + 1
        print(f"{r['turn']:4d} {seen[r['turn']]:3d} | {r['thinking']:8d} {r['tool']:4d} | {r['dropped']:7d} | {r['in']:11d} {100 * r['read'] / r['in'] if r['in'] else 0:7.1f}% {r['write']:8d} | {r['out']:4d} | {r['edits']:3d}{' +compaction' if r['compactions'] else ''} | {r['stop']}{' ' + str(r['other']) if r['other'] else ''}{' | request message indices of the dropped blocks: ' + (str(r['where']) if len(r['where']) <= 6 else str(r['where'][:3])[:-1] + ', ... ' + str(r['where'][-2:])[1:]) if r['where'] else ''}")
n = len(rows)
if n:
    tot = sum(r["in"] for r in rows)
    print(f"answers {n}; turns {turn}; with a thinking block {sum(1 for r in rows if r['thinking'])}; with a drop report {sum(1 for r in rows if r['dropped'])}; report entries {sum(r['dropped'] for r in rows)}; "
          f"input {tot}, of it cache read {100 * sum(r['read'] for r in rows) / tot:.1f}%, cache write {100 * sum(r['write'] for r in rows) / tot:.1f}%, fresh {100 * sum(r['fresh'] for r in rows) / tot:.2f}%; output {sum(r['out'] for r in rows)}; "
          f"not stop/toolUse {sum(1 for r in rows if r['stop'] not in ('stop', 'toolUse'))}; batches of edits {sum(1 for r in rows if r['edits'])}")
