#!/usr/bin/env python3
"""Live check of the stale-thinking change: compares the answers of one session before and after a moment in time
(the activation of the change, or the first request after a restart). Prints numbers only, never content.

usage: live-check.py <session.jsonl> <ISO time of the activation, e.g. 2026-12-05T09:00:00Z>

What to read in the output:
- "with a report" and "entries per answer" should fall to near nothing after the moment (short reports remain
  while a turn is in progress after an archive pass, and one report follows an event of another cause).
- "with a thinking block" should not fall: a fall would mean that the API switched thinking off for requests
  whose earlier answers lack their thinking blocks.
- "cached share of input" should not fall beyond the first requests after the moment (leaving blocks out
  changes the request once).
- "ended in error" should not rise.
"""
import json, sys, datetime, statistics

def when(value):
    if isinstance(value, (int, float)): return value / 1000.0
    if isinstance(value, str):
        try: return datetime.datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
        except ValueError: return None
    return None

def main():
    path, moment_text = sys.argv[1], sys.argv[2]
    moment = when(moment_text)
    if moment is None: sys.exit("the second argument is not an ISO time")
    groups = {"before": [], "after": []}
    for line in open(path, encoding="utf-8"):
        if not line.strip(): continue
        entry = json.loads(line)
        message = entry.get("message") if entry.get("type") == "message" else None
        if not isinstance(message, dict) or message.get("role") != "assistant" or message.get("api") != "anthropic-messages": continue
        at = when(message.get("timestamp"))
        if at is None: at = when(entry.get("timestamp"))
        if at is None: continue
        dropped = 0; reported = False
        for diagnostic in message.get("diagnostics") or []:
            if not isinstance(diagnostic, dict) or diagnostic.get("type") != "anthropic_input_transformations": continue
            details = diagnostic.get("details")
            items = details.get("transformations") if isinstance(details, dict) else None
            if isinstance(items, list):
                count = sum(1 for item in items if isinstance(item, dict) and item.get("type") == "thinking_dropped")
                dropped += count; reported = reported or count > 0
        content = message.get("content")
        thinking = isinstance(content, list) and any(isinstance(c, dict) and c.get("type") == "thinking" for c in content)
        usage = message.get("usage") if isinstance(message.get("usage"), dict) else {}
        number = lambda key: usage.get(key) if isinstance(usage.get(key), (int, float)) else 0
        groups["before" if at < moment else "after"].append({
            "reported": reported, "dropped": dropped, "thinking": thinking, "error": message.get("stopReason") == "error",
            "aborted": message.get("stopReason") == "aborted",
            "input": number("input"), "cacheRead": number("cacheRead"), "cacheWrite": number("cacheWrite"),
            "fallback": any(isinstance(d, dict) and d.get("type") == "anthropic_thread_fallback" for d in message.get("diagnostics") or []),
        })
    for name in ("before", "after"):
        rows = groups[name]
        if not rows:
            print(f"{name}: no answers"); continue
        n = len(rows)
        share = lambda key: f"{100 * sum(1 for r in rows if r[key]) / n:.1f}%"
        dropped = [r["dropped"] for r in rows]
        total_input = sum(r["input"] + r["cacheRead"] + r["cacheWrite"] for r in rows)
        cached = sum(r["cacheRead"] for r in rows)
        written = sum(r["cacheWrite"] for r in rows)
        ordered = sorted(dropped)
        print(f"{name}: answers {n}; with a report {share('reported')}; entries per answer mean {statistics.mean(dropped):.1f}, "
              f"median {ordered[n // 2]}, 90% {ordered[min(n - 1, int(0.9 * n))]}, max {ordered[-1]}, total {sum(dropped)}; "
              f"with a thinking block {share('thinking')}; ended in error {share('error')}, aborted {share('aborted')}; thread resends {share('fallback')}; "
              f"cached share of input {100 * cached / total_input if total_input else 0:.1f}%, written to cache {100 * written / total_input if total_input else 0:.1f}%")
    after = groups["after"]
    if after:
        print("after, in order, entries per answer for the first 40 answers:", [r["dropped"] for r in after[:40]])
        print("after, in order, cached share of input in percent for the first 40 answers:",
              [round(100 * r["cacheRead"] / (r["input"] + r["cacheRead"] + r["cacheWrite"])) if (r["input"] + r["cacheRead"] + r["cacheWrite"]) else None for r in after[:40]])

main()
