#!/usr/bin/env python3
"""For each question of the second check's three groups: whether its target is on the first page of each arm, and
whether the page of hybrid is the page of semantic. Reads results/second-GROUP.json as run-2.mjs wrote them and
writes the summary to the file named as the one argument. Used for the run after the word leg of hybrid was put
back (semantic-check-2-results.md, section 16), whose traces are not committed."""
import json
import sys
from pathlib import Path

PAGE = 10
GROUPS = ("set-p", "set-r", "first-held-out")
HERE = Path(__file__).resolve().parent


def page(question, arm):
    return [(hit["key"], hit["start"]) for hit in question.get(arm, {}).get("hits", [])[:PAGE]]


def document(question, arm, limit=PAGE):
    return any(hit["key"] == question["key"] for hit in question.get(arm, {}).get("hits", [])[:limit])


def chunk(question, arm, limit=PAGE):
    return any(hit["key"] == question["key"] and hit["start"] == question["start"] for hit in question.get(arm, {}).get("hits", [])[:limit])


def main(target):
    groups = {}
    for group in GROUPS:
        trace = json.loads((HERE / "results" / f"second-{group}.json").read_text())
        rows = [{
            "target": question["target"], "kind": question["kind"],
            "semantic": [document(question, "semantic"), chunk(question, "semantic")],
            "hybrid": [document(question, "hybrid"), chunk(question, "hybrid")],
            "hybridPageIsSemanticPage": page(question, "hybrid") == page(question, "semantic"),
            "wordsTotal": question["words"]["total"],
            "lookupWords": [document(question, "lookupWords"), chunk(question, "lookupWords")],
            "lookupHybrid": [document(question, "lookupHybrid"), chunk(question, "lookupHybrid")],
            "lookupWordsAt1": document(question, "lookupWords", 1), "lookupHybridAt1": document(question, "lookupHybrid", 1),
        } for question in trace["questions"]]
        count = lambda test: sum(1 for row in rows if test(row))
        groups[group] = {"figures": {
            "questions": len(rows), "space": trace.get("space"), "engine": trace.get("engine"), "graphAgreement": trace.get("graphAgreement"),
            "semanticDocument": count(lambda row: row["semantic"][0]), "semanticChunk": count(lambda row: row["semantic"][1]),
            "hybridDocument": count(lambda row: row["hybrid"][0]), "hybridChunk": count(lambda row: row["hybrid"][1]),
            "hybridPageIsSemanticPage": count(lambda row: row["hybridPageIsSemanticPage"]),
            "questionsWhoseEveryWordSearchHasAHit": count(lambda row: row["wordsTotal"] > 0),
            "lookupWordsDocument": count(lambda row: row["lookupWords"][0]), "lookupHybridDocument": count(lambda row: row["lookupHybrid"][0]),
            "lookupWordsDocumentAt1": count(lambda row: row["lookupWordsAt1"]), "lookupHybridDocumentAt1": count(lambda row: row["lookupHybridAt1"]),
            "lookupFoundByWordsAndLostByHybrid": count(lambda row: row["lookupWords"][0] and not row["lookupHybrid"][0]),
            "lookupFoundByHybridAndNotByWords": count(lambda row: row["lookupHybrid"][0] and not row["lookupWords"][0]),
        }, "questions": rows}
    Path(target).write_text(json.dumps({"groups": groups}, indent=1) + "\n")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: summary-of-run.py OUTPUT.json")
    main(sys.argv[1])
