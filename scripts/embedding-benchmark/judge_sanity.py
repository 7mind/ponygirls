#!/usr/bin/env python3
"""A sanity set of public pairs for a judge model, and its grading: a judge can be tried without private text.

It is a check that the pipeline works with a model (it loads, it answers within the protocol's bound of tokens, the
answers parse) and that the model tells two kinds of pairs apart that differ by construction. It is not a measure of
a judge's quality: the pairs are not the benchmark's, a query here is a title and not what a person typed, and
"related" and "unrelated" are what the construction says, not what a person judged.

    build  makes the set from the tracked Markdown files of a repository at a named commit (read through git, not
           from the work tree), by this rule. A document is a file with a title (its first line "# ..." outside a
           code fence). A section is a line "## ..." outside a code fence with the text below it up to the next
           line "# ..." or "## ..."; its passage is the leading whole lines of that text that fit in
           PASSAGE_MAX_CHARS characters (a longer first line is cut there). A section counts when its text has at
           least PASSAGE_MIN_CHARS characters. QUERIES documents are drawn (seed SEED) from the documents with a
           section that counts, in the order of their paths, and of each one such section. A query is the
           document's title and the section's heading, "<title>: <heading>". It makes two pairs: with its own
           section's passage ("related"), and with the passage of the next drawn document that lies in another
           directory ("unrelated"). Writes <out>/pairs.jsonl and <out>/record.json (the commit, the rule's
           numbers, the counts, the SHA-256 of the pairs file).
    grade  grades the pairs with a judge model through the harness's own prompt, sampling and parser
           (benchmark_eval), the model loaded by its loading options (local_llm), and writes and prints the
           figures: the share of answers without a grade, the mean grade and the grades of each kind, how often a
           related pair is graded above its unrelated twin, pairs a second and the model's load time. The pairs a
           second are of the engine's first call after loading. Needs vLLM and the GPUs the options ask for.

The set is public text of this repository; nothing here reads the benchmark's data directory.
"""

import argparse
import hashlib
import json
import os
import random
import subprocess
import time

import benchmark_eval
import local_llm

SEED = 20261205
QUERIES = 100
PASSAGE_MIN_CHARS = 300
PASSAGE_MAX_CHARS = 1200
RELATED, UNRELATED = "related", "unrelated"
_FENCES = ("```", "~~~")


# --- pure -----------------------------------------------------------------------------------------------------------

def document(text):
    """(title, [(heading, text below)]) of a Markdown text; the title is None when there is none. Lines inside a
    code fence are no headings."""
    title, sections, fenced = None, [], False
    for line in text.splitlines():
        if line.lstrip().startswith(_FENCES):
            fenced = not fenced
        heading = None if fenced else next((level for level in ("# ", "## ") if line.startswith(level)), None)
        if heading == "# ":
            if title is None:
                title = line[len(heading):].strip()
            sections.append(None)
        elif heading == "## ":
            sections.append((line[len(heading):].strip(), []))
        elif sections and sections[-1] is not None:
            sections[-1][1].append(line)
    return title, [(section[0], "\n".join(section[1]).strip()) for section in sections if section is not None]


def passage(text):
    """The passage of a section's text: its leading whole lines that fit in PASSAGE_MAX_CHARS characters; a first
    line longer than that is cut there."""
    kept = ""
    for line in text.splitlines():
        longer = kept + ("\n" if kept else "") + line
        if len(longer) > PASSAGE_MAX_CHARS:
            break
        kept = longer
    return kept.rstrip() if kept else text[:PASSAGE_MAX_CHARS]


def eligible(texts):
    """{path: (title, [(heading, passage)])} of the documents with a title and a section that counts.
    `texts`: {path: Markdown text}."""
    out = {}
    for path, text in texts.items():
        title, sections = document(text)
        counted = [(heading, passage(below)) for heading, below in sections if heading and len(below) >= PASSAGE_MIN_CHARS]
        if title and counted:
            out[path] = (title, counted)
    return out


def draw(documents, queries, seed):
    """The pairs of the set: 2 * `queries` of them, a related one and its unrelated twin for each drawn document.
    `documents`: the result of eligible(). Deterministic in its arguments."""
    generator = random.Random(seed)
    drawn = [(path, generator.choice(documents[path][1])) for path in generator.sample(sorted(documents), queries)]
    pairs = []
    for index, (path, (heading, own)) in enumerate(drawn):
        other = next(((drawn[(index + step) % queries]) for step in range(1, queries) if os.path.dirname(drawn[(index + step) % queries][0]) != os.path.dirname(path)), None)
        if other is None:
            raise ValueError("every drawn document lies in one directory: no unrelated twin")
        query = "%s: %s" % (documents[path][0], heading)
        pairs.append({"id": "s%03d-%s" % (index, RELATED), "query_number": index, "kind": RELATED, "query": query, "passage": own, "query_of": path, "passage_of": path})
        pairs.append({"id": "s%03d-%s" % (index, UNRELATED), "query_number": index, "kind": UNRELATED, "query": query, "passage": other[1][1], "query_of": path, "passage_of": other[0]})
    return pairs


def figures(pairs, grades):
    """The figures of a grading of the set. `grades`: the grade of each pair in the pairs' order; None is an answer
    without a grade. A twin comparison is over the queries whose two pairs both have a grade."""
    out = {"pairs": len(pairs), "answers_without_a_grade": sum(1 for grade in grades if grade is None)}
    out["share_of_answers_without_a_grade"] = out["answers_without_a_grade"] / len(pairs)
    by_query = {}
    for kind in (RELATED, UNRELATED):
        of_kind = [grade for pair, grade in zip(pairs, grades) if pair["kind"] == kind and grade is not None]
        out[kind] = {"graded": len(of_kind), "mean_grade": sum(of_kind) / len(of_kind) if of_kind else None,
                     "pairs_by_grade": [sum(1 for grade in of_kind if grade == value) for value in range(len(benchmark_eval.GAINS))]}
    for pair, grade in zip(pairs, grades):
        by_query.setdefault(pair["query_number"], {})[pair["kind"]] = grade
    twins = [(both[RELATED], both[UNRELATED]) for both in by_query.values() if both[RELATED] is not None and both[UNRELATED] is not None]
    out["twins_compared"] = len(twins)
    for name, holds in (("related_above_its_twin", lambda own, other: own > other), ("related_equal_to_its_twin", lambda own, other: own == other),
                        ("related_below_its_twin", lambda own, other: own < other)):
        out[name] = sum(1 for own, other in twins if holds(own, other))
    out["share_related_above_its_twin"] = out["related_above_its_twin"] / len(twins) if twins else None
    return out


# --- commands -------------------------------------------------------------------------------------------------------

def git(repository, *arguments):
    return subprocess.run(["git", "-C", repository] + list(arguments), check=True, capture_output=True).stdout


def sha256_of(path):
    with open(path, "rb") as handle:
        return hashlib.sha256(handle.read()).hexdigest()


def build(arguments):
    commit = git(arguments.repository, "rev-parse", "--verify", arguments.commit + "^{commit}").decode("ascii").strip()
    if commit != arguments.commit:
        raise SystemExit("refused: name the commit by its full id (%s)" % commit)
    paths = [path for path in git(arguments.repository, "ls-tree", "-r", "--name-only", "-z", commit).decode("utf-8").split("\0") if path.endswith(".md")]
    texts = {path: git(arguments.repository, "show", "%s:%s" % (commit, path)).decode("utf-8") for path in paths}
    documents = eligible(texts)
    pairs = draw(documents, QUERIES, SEED)
    os.makedirs(arguments.out, exist_ok=True)
    pairs_path = os.path.join(arguments.out, "pairs.jsonl")
    with open(pairs_path, "w", encoding="ascii") as handle:
        handle.write("".join(json.dumps(pair) + "\n" for pair in pairs))
    record = {"commit": commit, "seed": SEED, "queries": QUERIES, "passage_min_chars": PASSAGE_MIN_CHARS, "passage_max_chars": PASSAGE_MAX_CHARS,
              "markdown_files": len(paths), "documents_with_a_title_and_a_section_that_counts": len(documents),
              "sections_that_count": sum(len(sections) for _, sections in documents.values()), "pairs": len(pairs),
              "unrelated_twins_of_another_directory": sum(1 for pair in pairs if pair["kind"] == UNRELATED and os.path.dirname(pair["passage_of"]) != os.path.dirname(pair["query_of"])),
              "longest_passage_chars": max(len(pair["passage"]) for pair in pairs), "pairs.jsonl.sha256": sha256_of(pairs_path)}
    with open(os.path.join(arguments.out, "record.json"), "w", encoding="ascii") as handle:
        handle.write(json.dumps(record, indent=1) + "\n")
    print(json.dumps(record))


def grade(arguments):
    with open(arguments.pairs, "rb") as handle:
        pairs = [json.loads(line) for line in handle if line.strip()]
    options = local_llm.read_options(arguments.options)
    started = time.monotonic()
    model = local_llm.LocalModel(arguments.model_dir, options)
    loaded = time.monotonic()
    answers = model.answers([benchmark_eval.judge_message(pair["query"], pair["passage"], None) for pair in pairs], benchmark_eval.JUDGE_SAMPLING)
    graded = time.monotonic()
    grades = [benchmark_eval.parse_grade(answer) for answer in answers]
    record = {"pairs.jsonl.sha256": sha256_of(arguments.pairs), "prompt": benchmark_eval.prompt_id(benchmark_eval.JUDGE_PROMPT), "sampling": benchmark_eval.JUDGE_SAMPLING,
              "model": local_llm.identity(arguments.model_dir), "options": options, "vllm": model.version, "load_seconds": round(loaded - started, 1),
              "grade_seconds": round(graded - loaded, 1), "pairs_a_second": round(len(pairs) / (graded - loaded), 2), "figures": figures(pairs, grades)}
    with open(arguments.out, "w", encoding="ascii") as handle:
        handle.write(json.dumps(dict(record, answers=[{"id": pair["id"], "grade": value, "answer": answer} for pair, value, answer in zip(pairs, grades, answers)]), indent=1) + "\n")
    print(json.dumps(record))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("build")
    one.add_argument("--repository", required=True)
    one.add_argument("--commit", required=True, help="the full id of the commit whose Markdown files are read")
    one.add_argument("--out", required=True, help="the directory of pairs.jsonl and record.json")
    two = commands.add_parser("grade")
    two.add_argument("--pairs", required=True)
    two.add_argument("--model-dir", required=True)
    two.add_argument("--options", required=True, help="the file of the judge model's loading options")
    two.add_argument("--out", required=True, help="the file of the figures and the answers")
    arguments = parser.parse_args()
    {"build": build, "grade": grade}[arguments.command](arguments)


if __name__ == "__main__":
    main()
