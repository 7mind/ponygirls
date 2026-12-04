#!/usr/bin/env python3
"""Does the number of thinking blocks reported as dropped rise when the context was edited since the previous
response? Counts only; no content."""
import json, sys, collections
prev = None; between = collections.Counter(); table = collections.Counter(); jumps = []
edit_kinds = collections.Counter(); custom_types = collections.Counter()
thinking_in_msg = 0; assistant_with_thinking = 0; assistants = 0
for line in open(sys.argv[1], encoding="utf-8"):
    if not line.strip(): continue
    e = json.loads(line); t = e.get("type")
    if t == "context_edit":
        between["context_edit"] += 1
        edit_kinds[str(sorted(k for k in e.keys() if k not in ("id", "parentId", "timestamp", "type")))] += 1
    elif t == "compaction": between["compaction"] += 1
    elif t == "custom": custom_types[str(e.get("customType"))[:40]] += 1
    elif t == "message" and (e.get("message") or {}).get("role") == "assistant":
        m = e["message"]; assistants += 1
        has_thinking = any(isinstance(c, dict) and c.get("type") in ("thinking", "redacted_thinking") for c in (m.get("content") or []))
        assistant_with_thinking += has_thinking
        n = sum(len((d.get("details") or {}).get("transformations") or []) for d in (m.get("diagnostics") or []) if isinstance(d.get("details"), dict))
        if prev is not None:
            kind = "rise" if n > prev else "fall" if n < prev else "same"
            cond = "compaction" if between["compaction"] else "edit" if between["context_edit"] else "neither"
            table[(cond, kind)] += 1
            if kind == "rise": jumps.append(n - prev)
        prev = n; between = collections.Counter()
print(f"assistant messages {assistants}, with a thinking block {assistant_with_thinking}")
for cond in ("edit", "compaction", "neither"):
    row = {k: table[(cond, k)] for k in ("rise", "same", "fall")}
    print(f"since the previous response: {cond:10s} -> {row}")
import statistics
if jumps: print(f"size of a rise: median {statistics.median(jumps)}, mean {statistics.mean(jumps):.1f}, max {max(jumps)}; rises of exactly 1: {sum(1 for j in jumps if j == 1)}")
print("fields of context_edit entries:", dict(edit_kinds.most_common(4)))
print("custom entry types:", dict(custom_types.most_common(8)))
