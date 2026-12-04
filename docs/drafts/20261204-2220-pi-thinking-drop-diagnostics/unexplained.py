#!/usr/bin/env python3
"""Rises and falls of the dropped-block count that have no context edit or compaction before them: what else
lies between the two responses? Counts and identifier-like names only."""
import json, sys, collections, datetime
def ts(e):
    t = e.get("timestamp")
    try: return datetime.datetime.fromisoformat(t.replace("Z", "+00:00")).timestamp() if isinstance(t, str) else None
    except Exception: return None
prev = None; seen = collections.Counter(); out = {"rise": collections.Counter(), "fall": collections.Counter(), "same": collections.Counter()}
sizes = {"rise": [], "fall": []}
for line in open(sys.argv[1], encoding="utf-8"):
    if not line.strip(): continue
    e = json.loads(line); t = e.get("type")
    if t == "message" and (e.get("message") or {}).get("role") == "assistant":
        m = e["message"]
        n = sum(len((d.get("details") or {}).get("transformations") or []) for d in (m.get("diagnostics") or []) if isinstance(d.get("details"), dict))
        cur = {"n": n, "provider": m.get("provider"), "model": m.get("model"), "fallback": any(d.get("type") == "anthropic_thread_fallback" for d in (m.get("diagnostics") or [])),
               "t": ts(e), "has_list": any(d.get("type") == "anthropic_input_transformations" for d in (m.get("diagnostics") or [])), "stop": m.get("stopReason")}
        if prev is not None and not seen["context_edit"] and not seen["compaction"]:
            kind = "rise" if n > prev["n"] else "fall" if n < prev["n"] else "same"
            tags = []
            if cur["fallback"]: tags.append("thread fallback on this answer")
            if prev["fallback"]: tags.append("thread fallback on the previous answer")
            if cur["provider"] != prev["provider"]: tags.append("provider changed")
            if cur["model"] != prev["model"]: tags.append("model changed")
            if not cur["has_list"]: tags.append("this answer has no list at all")
            if not prev["has_list"]: tags.append("the previous answer had no list")
            if prev["stop"] in ("error", "aborted"): tags.append("previous answer ended in error or abort")
            if cur["stop"] in ("error", "aborted"): tags.append("this answer ended in error or abort")
            if seen["user"]: tags.append("a user message in between")
            if cur["t"] and prev["t"] and cur["t"] - prev["t"] > 3600: tags.append("more than an hour apart")
            if not tags: tags.append("none of these")
            for tag in tags: out[kind][tag] += 1
            out[kind]["(all)"] += 1
            if kind in sizes: sizes[kind].append(abs(n - prev["n"]))
        prev = cur; seen = collections.Counter()
    elif t == "message" and (e.get("message") or {}).get("role") == "user": seen["user"] += 1
    else: seen[t] += 1
for kind in ("rise", "fall", "same"):
    print(kind, dict(out[kind].most_common(12)))
import statistics
for kind in ("rise", "fall"):
    s = sizes[kind]
    if s: print(f"size of a {kind} with no edit before it: median {statistics.median(s)}, max {max(s)}, of exactly 1: {sum(1 for x in s if x == 1)}, of 2 to 5: {sum(1 for x in s if 2 <= x <= 5)}")
