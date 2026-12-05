#!/usr/bin/env python3
"""Statistics on the `diagnostics` of assistant messages in one session journal. Prints counts, sizes and
identifier-like strings only (diagnostic types, transformation types and reasons, path shapes with numbers
replaced); never message content."""
import json, re, sys, collections, statistics
path = sys.argv[1]
ident = re.compile(r"^[A-Za-z0-9_.:-]{1,48}$")
def safe(value):
    if value is None: return "<none>"
    if isinstance(value, str) and ident.match(value): return value
    return "<other>"
def shape(value):
    if not isinstance(value, str): return "<none>" if value is None else "<non-string>"
    s = re.sub(r"\d+", "N", value)
    return s if len(s) <= 60 and re.match(r"^[A-Za-z0-9_.\[\]N/$-]*$", s) else "<other>"
def objects(v):
    if isinstance(v, dict): return 1 + sum(objects(x) for x in v.values())
    if isinstance(v, list): return 1 + sum(objects(x) for x in v)
    return 0
total_bytes = entries = 0
by_type = collections.Counter()
assistant = with_diag = 0
diag_bytes = diag_objects = 0
diag_types = collections.Counter(); t_types = collections.Counter(); t_reasons = collections.Counter(); t_shapes = collections.Counter()
lengths = []; apis = collections.Counter(); apis_with = collections.Counter()
per_index = []  # (assistant ordinal, n transformations, diag bytes, entry bytes)
keys_seen = collections.Counter()
for line in open(path, encoding="utf-8"):
    total_bytes += len(line.encode("utf-8"))
    if not line.strip(): continue
    e = json.loads(line); entries += 1
    by_type[e.get("type")] += 1
    if e.get("type") != "message": continue
    m = e.get("message") or {}
    if m.get("role") != "assistant": continue
    assistant += 1
    api = f"{safe(m.get('api'))} / {safe(m.get('provider'))}"
    apis[api] += 1
    d = m.get("diagnostics")
    if not d:
        per_index.append((assistant, 0, 0, len(line))); continue
    with_diag += 1; apis_with[api] += 1
    b = len(json.dumps(d, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
    diag_bytes += b; diag_objects += objects(d)
    n = 0
    for item in d:
        diag_types[safe(item.get("type"))] += 1
        for k in item.keys(): keys_seen["diagnostic." + safe(k)] += 1
        ts = ((item.get("details") or {}).get("transformations")) if isinstance(item.get("details"), dict) else None
        if isinstance(ts, list):
            n += len(ts)
            for t in ts:
                if isinstance(t, dict):
                    for k in t.keys(): keys_seen["transformation." + safe(k)] += 1
                    t_types[safe(t.get("type"))] += 1; t_reasons[safe(t.get("reason"))] += 1; t_shapes[shape(t.get("path"))] += 1
    lengths.append(n); per_index.append((assistant, n, b, len(line)))
print(f"journal: {total_bytes/1e6:.1f} MB, {entries} entries; by type: {dict(by_type.most_common(8))}")
print(f"assistant messages: {assistant}; with diagnostics: {with_diag} ({100*with_diag/max(assistant,1):.1f}%)")
print(f"diagnostics: {diag_bytes/1e6:.1f} MB as compact JSON = {100*diag_bytes/total_bytes:.1f}% of the journal; objects and arrays in them: {diag_objects}")
print("assistant messages by api / provider:", dict(apis.most_common(6)))
print("  of which with diagnostics:", dict(apis_with.most_common(6)))
print("diagnostic types:", dict(diag_types.most_common(8)))
print("keys:", dict(keys_seen.most_common(12)))
print("transformation types:", dict(t_types.most_common(8)))
print("transformation reasons:", dict(t_reasons.most_common(8)))
print("path shapes:", dict(t_shapes.most_common(8)))
if lengths:
    q = statistics.quantiles(lengths, n=10)
    print(f"transformations per assistant message that has them: min {min(lengths)}, deciles {[round(x) for x in q]}, max {max(lengths)}, mean {statistics.mean(lengths):.1f}, total {sum(lengths)}")
# growth over the session: mean list length in ten equal slices of the assistant messages
n = len(per_index); step = max(n // 10, 1)
print("mean transformations per assistant message, in ten slices of the session:", [round(statistics.mean(x[1] for x in per_index[i:i+step])) for i in range(0, step*10, step)])
print("mean diagnostics bytes per assistant message, same slices:", [round(statistics.mean(x[2] for x in per_index[i:i+step])) for i in range(0, step*10, step)])
print("mean bytes of an assistant entry without its diagnostics, same slices:", [round(statistics.mean(x[3]-x[2] for x in per_index[i:i+step])) for i in range(0, step*10, step)])
# does the list grow from one response to the next (the same input reported again)?
up = down = same = 0
for a, b in zip(per_index, per_index[1:]):
    if b[1] > a[1]: up += 1
    elif b[1] < a[1]: down += 1
    else: same += 1
print(f"from one assistant message to the next the count rises {up} times, falls {down} times, stays {same} times")
big = [x for x in per_index if x[1] < 0.5 * max(1, per_index[max(0, x[0]-2)][1]) and per_index[max(0, x[0]-2)][1] > 20]
print(f"drops to less than half of the previous count (resets): {len(big)}")
