"""The pure parts of the embedding benchmark's evaluation: which sessions and records a query may find once its
call's filters hold, the prompts and how their answers are read, the measures, the paired bootstrap and the rule the
result is read by. Nothing here reads a file, a clock, a model or a service.

The method is the unit's brief (part B) and docs/drafts/20261205-0030-embedding-models/benchmark-results-tuning.md;
every definition below was fixed before a score existed. A change of a result of one of these functions changes the
method.
"""

import hashlib
import json
import math
import random
import re

import benchmark_data

# --- arms -------------------------------------------------------------------------------------------------------

WIDTHS = (768, 512, 256, 128)
BASELINE = "eg2-768"
# Two-stage arms: (name, width of the prefix that selects, width that ranks again).
TWO_STAGE = (("eg2-256>768", 256, 768), ("eg2-128>768", 128, 768), ("eg2-128>256", 128, 256))
TWO_STAGE_PIECES = 1000
TOP = 10
RANDOM_ARM = "random"


def arm_file(arm):
    """The file name of an arm's ranking."""
    return arm.replace(">", "-then-") + ".jsonl"


# Production's prompts for EmbeddingGemma 2 (and the student, which is the same model family).
QUERY_PROMPT = "task: search result | query: "
DOCUMENT_PROMPT = "title: none | text: "
# The reference model takes an instruction on the query side only.
REFERENCE_INSTRUCTION = "Given a search query, retrieve passages of engineering work sessions (conversations, code and tool output) that are relevant to the query"
REFERENCE_QUERY_PROMPT = "Instruct: " + REFERENCE_INSTRUCTION + "\nQuery: "

# --- candidates -------------------------------------------------------------------------------------------------

MIN_CANDIDATES = 20


def chronicle_candidate(query, session, apply_filters):
    """Whether a Chronicle session may be found by a query: the time and family rule (benchmark_data.is_candidate)
    and, with `apply_filters`, the filters of the query's call as chronicle/server Search.filter applies them:
    `project` equal to the session's recorded project, the session's start not before `after` and not after
    `before`. A session without a recorded start fails a time filter, as a NULL does in the service's statement.

    `query`: asked_at_ms, asked_in_family, other_arguments. `session`: last_ms, families, project, started_ms."""
    if not benchmark_data.is_candidate(query["asked_at_ms"], query["asked_in_family"], session["last_ms"], session["families"]):
        return False
    if not apply_filters:
        return True
    arguments = query["other_arguments"]
    if "project" in arguments and session["project"] != arguments["project"]:
        return False
    for name, holds in (("after", lambda start, bound: start >= bound), ("before", lambda start, bound: start <= bound)):
        if name in arguments:
            if session["started_ms"] is None or not holds(session["started_ms"], benchmark_data.instant_ms(arguments[name])):
                return False
    return True


def haystack_candidate(query, record):
    """Whether a Haystack record may be found by a query: it was created before the call; its project is the call's
    `project` when the call named one; and an archived record only when the call asked for archived records
    (`include_archived` true).

    `record`: created_ms, project, status."""
    arguments = query["other_arguments"]
    if record["created_ms"] >= query["asked_at_ms"]:
        return False
    if "project" in arguments and record["project"] != arguments["project"]:
        return False
    return record["status"] != "archived" or arguments.get("include_archived") is True


# --- the query writer (slice S) ---------------------------------------------------------------------------------

SYNTHETIC_QUERIES = 1500
SYNTHETIC_SEED = 20261205
SYNTHETIC_MIN_BYTES = 400
MAX_COPIED_WORDS = 3
WRITER_PROMPT = """Below is a passage from the archived transcript of an engineering work session (a conversation between a person and a coding agent, with code and tool output).

Write the one search query that an engineer or a coding agent would type to find the session this passage is from.

Rules:
- 6 to 14 words.
- In the language of the passage.
- Do not copy more than three consecutive words of the passage.
- Output the query only: no quotes, no explanation.

Passage:
<passage>
{passage}
</passage>"""
# Sampling of the writer: the first attempt is greedy; the one further attempt samples, so that it can differ.
WRITER_FIRST = {"temperature": 0.0, "max_tokens": 64}
WRITER_SECOND = {"temperature": 0.7, "top_p": 0.9, "seed": 20261205, "max_tokens": 64}

_WORD = re.compile(r"\w+")


def words(text):
    return [word.casefold() for word in _WORD.findall(text)]


def copies_too_much(query, passage):
    """Whether the query holds more than MAX_COPIED_WORDS consecutive words of the passage (words are runs of letters,
    digits and underscores, compared without case)."""
    run = MAX_COPIED_WORDS + 1
    of_passage = words(passage)
    seen = {tuple(of_passage[index:index + run]) for index in range(len(of_passage) - run + 1)}
    of_query = words(query)
    return any(tuple(of_query[index:index + run]) in seen for index in range(len(of_query) - run + 1))


def written_query(answer):
    """The query in the writer's answer: its first non-empty line without surrounding quotes and spaces; "" when
    there is none."""
    for line in answer.splitlines():
        line = line.strip().strip("\"'`\u201c\u201d").strip()
        if line:
            return line
    return ""


# --- the judge --------------------------------------------------------------------------------------------------

JUDGE_PROMPT = """You grade one search result for one query. The query was typed into the search of an archive of engineering work sessions and notes (conversations between people and coding agents, code, tool output, records of facts and decisions). The result is a passage of that archive, with a short summary of it when there is one.

Grades:
0 = unrelated to the query.
1 = same subject as the query, but of no use to the person who asked.
2 = useful for the query.
3 = what the query was looking for.

Judge only what the passage and its summary say. The query may be a few keywords.

Query:
<query>
{query}
</query>

Passage:
<passage>
{passage}
</passage>

Summary of the passage:
<summary>
{summary}
</summary>

Answer in two lines. Line 1: the reason, at most 25 words. Line 2: "GRADE: " and one digit from 0 to 3."""
NO_SUMMARY = "(none)"
JUDGE_SAMPLING = {"temperature": 0.0, "max_tokens": 96}
_GRADE = re.compile(r"GRADE:\s*([0-3])\b")
GAINS = (0, 1, 3, 7)
RELEVANT_GRADE = 2
MAX_UNGRADED_SHARE = 0.005


def pair_counts(slots):
    """(pairs, ungraded pairs) of the places of all top lists: `slots` yields (pair, grade) once for each place a
    pair holds in a ranking; a pair is counted once however many rankings hold it. grade None: ungraded."""
    grades = {}
    for pair, grade in slots:
        grades[pair] = grade
    return len(grades), sum(1 for grade in grades.values() if grade is None)


def too_many_ungraded(pairs, ungraded):
    """The gate of the method: more than MAX_UNGRADED_SHARE of the pairs (not of the places they hold) have no
    grade, and nothing is reported."""
    return ungraded > MAX_UNGRADED_SHARE * pairs


def exports_identity(chronicle_sessions, haystack_records):
    """The identity of the exports a store of grades was made on. A grade is found again by the key of its piece,
    and a Haystack chunk's key holds nothing of its content, so grades are valid for one export only.
    `chronicle_sessions`: [session id, revision and generation of the published view, number of pieces] of every
    sampled session, in the sample's order; `haystack_records`: [key, revision] of every listed record, by key."""
    return {"chronicle": hashlib.sha256(json.dumps(chronicle_sessions).encode("ascii")).hexdigest(),
            "haystack": hashlib.sha256(json.dumps(haystack_records).encode("ascii")).hexdigest()}


def prompt_id(prompt):
    """The identity of a prompt in the records of grades and written queries."""
    return hashlib.sha256(prompt.encode("utf-8")).hexdigest()[:16]


def judge_message(query, passage, summary):
    return JUDGE_PROMPT.format(query=query, passage=passage, summary=summary if summary else NO_SUMMARY)


def parse_grade(answer):
    """The grade of a judge's answer: the digit of its last "GRADE: d"; None when there is none (the pair is then
    ungraded)."""
    found = _GRADE.findall(answer)
    return int(found[-1]) if found else None


# --- measures ---------------------------------------------------------------------------------------------------

def pool_grades(graded):
    """The grades of a query's pool, one per unit: the highest grade any of the unit's graded pieces got, whichever
    ranking retrieved it, the control's included. `graded`: {ranking: [(unit, grade), ...]} over every ranking whose
    top list is in the pool. One ideal ranking for every arm: no arm can then score above 1, and a unit that only
    the control found counts in the ideal as it counts in the control's score."""
    best = {}
    for units in graded.values():
        for unit, grade in units:
            best[unit] = max(best.get(unit, 0), grade)
    return list(best.values())


def dcg(grades):
    return sum(GAINS[grade] / math.log2(rank + 2) for rank, grade in enumerate(grades[:TOP]))


def ndcg(arm_grades, pool_grades):
    """nDCG@10 of one query under one arm. `arm_grades`: the grades of the arm's top sessions in rank order (a
    session's grade under an arm is the grade of the arm's best piece of it). `pool_grades`: the result of
    pool_grades() for the query; the ideal ranking is the pool sorted by it.
    None when nothing in the pool has a grade above 0 (the measure is then undefined for the query)."""
    ideal = dcg(sorted(pool_grades, reverse=True))
    if ideal == 0:
        return None
    return dcg(arm_grades) / ideal


def recall(arm_grades, pool_grades):
    """Recall@10 of one query under one arm: of the pool's sessions graded RELEVANT_GRADE or higher (at most TOP of
    them can be found), the share the arm's top TOP holds with such a grade for its own best piece. None when the
    pool holds no such session."""
    relevant = sum(1 for grade in pool_grades if grade >= RELEVANT_GRADE)
    if relevant == 0:
        return None
    return sum(1 for grade in arm_grades[:TOP] if grade >= RELEVANT_GRADE) / min(relevant, TOP)


def target_rank(ranked_groups, target):
    """The 1-based rank of the first session of the target group among an arm's top TOP (slice S); None when the
    group is not there. `ranked_groups`: the group of each ranked session, in rank order."""
    for rank, group in enumerate(ranked_groups[:TOP], start=1):
        if group == target:
            return rank
    return None


def kept_share(reference_top, other_top):
    """The share of the reference arm's top TOP sessions that another arm's top TOP holds; None for a query whose
    reference list is empty."""
    reference = reference_top[:TOP]
    if not reference:
        return None
    return len(set(reference) & set(other_top[:TOP])) / len(reference)


def _squeezed(text):
    return " ".join(text.casefold().split())


def holds_folded(passage, query):
    """Whether the passage holds the query's text once case is folded and every run of white space is one space."""
    return _squeezed(query) in _squeezed(passage)


def holds_exactly(passage, query):
    """Whether the passage holds the query's text character for character."""
    return query in passage


BOOTSTRAP_RESAMPLES = 10000
BOOTSTRAP_SEED = 20261205


def paired_bootstrap(arm, baseline, resamples, seed):
    """The mean of an arm, of the baseline and of their paired difference over the same queries, with the 95 %
    percentile interval of the difference under `resamples` resamplings of the queries with replacement.
    `arm` and `baseline`: one value per query, in the same order. Deterministic in its arguments."""
    if len(arm) != len(baseline) or not arm:
        raise ValueError("paired bootstrap needs the same non-empty list of queries for both arms")
    count = len(arm)
    differences = [value - base for value, base in zip(arm, baseline)]
    generator = random.Random(seed)
    means = sorted(sum(differences[index] for index in generator.choices(range(count), k=count)) / count for _ in range(resamples))
    return {"queries": count, "mean": sum(arm) / count, "baseline": sum(baseline) / count, "difference": sum(differences) / count,
            "low": means[int(0.025 * resamples)], "high": means[min(resamples - 1, int(0.975 * resamples))]}


def clustered_bootstrap(arm, baseline, clusters, resamples, seed):
    """As paired_bootstrap, with the interval under resamplings of clusters of queries instead of single queries:
    queries of one cluster are not independent (asked in one family of sessions, or written from one session).
    `clusters`: the cluster of each query, in the order of `arm` and `baseline`. A resample draws as many clusters
    as there are, with replacement, and holds every query of a cluster each time the cluster is drawn; its value
    is the mean difference over the queries it holds, so every query weighs one. The means and the difference are
    paired_bootstrap's; with every query a cluster of its own, so is the interval. Deterministic in its arguments."""
    if len(arm) != len(baseline) or len(arm) != len(clusters) or not arm:
        raise ValueError("clustered bootstrap needs the same non-empty list of queries for both arms and their clusters")
    count = len(arm)
    differences = [value - base for value, base in zip(arm, baseline)]
    position, sums, sizes = {}, [], []
    for difference, cluster in zip(differences, clusters):
        if cluster not in position:
            position[cluster] = len(sums)
            sums.append(0.0)
            sizes.append(0)
        sums[position[cluster]] += difference
        sizes[position[cluster]] += 1
    generator = random.Random(seed)
    means = []
    for _ in range(resamples):
        drawn = generator.choices(range(len(sums)), k=len(sums))
        means.append(sum(sums[index] for index in drawn) / sum(sizes[index] for index in drawn))
    means.sort()
    return {"queries": count, "clusters": len(sums), "mean": sum(arm) / count, "baseline": sum(baseline) / count, "difference": sum(differences) / count,
            "low": means[int(0.025 * resamples)], "high": means[min(resamples - 1, int(0.975 * resamples))]}


# --- the rule ---------------------------------------------------------------------------------------------------

MAX_LOSS_POINTS = 1.0
MAX_LOSS_LOW_POINTS = 2.0
POINTS = 100.0


def within_bounds(comparison):
    """The primary and the confirming condition: the difference to the baseline is at least -1.0 point and the lower
    end of its interval at least -2.0 points (of the 0 to 100 scale)."""
    return comparison["difference"] * POINTS >= -MAX_LOSS_POINTS and comparison["low"] * POINTS >= -MAX_LOSS_LOW_POINTS


def guard_holds(comparison):
    """The guard: the interval of the difference does not lie entirely below zero."""
    return comparison["high"] >= 0


def rule(primary, confirming, guard, order):
    """What the rule yields among the arms of `order` (cheapest first): the first arm for which the primary, the
    confirming and the guard condition all hold; None when there is none. Where the primary and the confirming
    condition disagree for an arm, that arm yields nothing, and it is listed in `disagree`.
    `primary`, `confirming`, `guard`: {arm: comparison of paired_bootstrap}."""
    verdicts, disagree, yielded = {}, [], None
    for arm in order:
        first, second, third = within_bounds(primary[arm]), within_bounds(confirming[arm]), guard_holds(guard[arm])
        verdicts[arm] = {"primary": first, "confirming": second, "guard": third}
        if first != second:
            disagree.append(arm)
        if yielded is None and first and second and third:
            yielded = arm
    return {"yields": yielded, "verdicts": verdicts, "disagree": disagree}

