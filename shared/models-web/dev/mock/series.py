#!/usr/bin/env python3
"""Prints, as JSON, the synthetic series of the mockups' generator and the figures its pages derive from them.

    python3 series.py /path/to/mockups/build.py

The mockups of the "Models" view are not kept in the repository; `export.mjs` runs this with the path of their
generator and writes the answers and the expectations beside itself. Nothing here is product code.
"""
import importlib.util
import json
import sys
from datetime import timedelta

def load(path):
    spec = importlib.util.spec_from_file_location("mock_build", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

def iso(when):
    return when.strftime("%Y-%m-%dT%H:%M:%SZ")

def facts(build, data, minutes, start):
    calls, failed, median, high = build.totals(data)
    index, when = build.busiest(data, minutes, start)
    return {"calls": calls, "failed": failed, "median": median, "high": high, "busiestIndex": index, "busiestFrom": iso(when),
            "start": iso(start), "stepSeconds": minutes * 60}

def series(data):
    return {key: data[key] for key in ("thr", "calls", "p50", "p95", "p99", "fail", "back")}

def main(path):
    build = load(path)
    now = build.NOW
    pages = {}
    for name, change in (("chronicle-models", False), ("chronicle-models-change", True)):
        data = build.chronicle_series(change)
        start = now - timedelta(hours=24)
        found = facts(build, data, 5, start)
        # build_chronicle: the tile's texts, its busiest minute and that minute's time.
        found["texts"] = round(sum(data["thr"]) * 300)
        found["busiestCalls"] = round(data["calls"][found["busiestIndex"]] / 5 * 1.3)
        found["busiestFrom"] = iso(build.busiest(data, 5, start)[1] + timedelta(minutes=2))
        pages[name] = {"series": series(data), "facts": found}
    data = build.haystack_series()
    start = now - timedelta(hours=1)
    found = facts(build, data, 1, start)
    found["texts"] = found["calls"]
    found["busiestCalls"] = data["calls"][found["busiestIndex"]]
    pages["haystack-models"] = {"series": series(data), "facts": found}
    data = build.held_series()
    pages["haystack-models-held"] = {"series": series(data), "facts": {"calls": 0, "failed": 0, "start": iso(start), "stepSeconds": 60}}
    data = build.manure_series()
    start = data["start"]
    found = facts(build, data, 60, start)
    found["texts"] = round(sum(data["thr"]) * 3600)
    pages["manure-models"] = {"series": series(data), "facts": found}
    # build_chronicle_annotation: the calls to the annotation model, with the tokens of each point.
    data = build.annotation_series()
    start = now - timedelta(hours=24)
    found = facts(build, data, 5, start)
    found["busiestCalls"] = round(data["calls"][found["busiestIndex"]] / 5 * 1.3)
    found["busiestFrom"] = iso(build.busiest(data, 5, start)[1] + timedelta(minutes=2))
    pages["chronicle-models-annotation"] = {"series": {**series(data), "tokensIn": data["tokens_in"], "tokensOut": data["tokens_out"]}, "facts": found}
    json.dump({"now": iso(now), "kinds": [key for key, _ in build.KINDS], "pages": pages}, sys.stdout)

if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: series.py /path/to/mockups/build.py")
    main(sys.argv[1])
