"""The pure parts of the student unit's training data: families of sessions as connected components, the rules by
which a session outside the benchmark's sample may be trained on, the reserve of families, which of several sessions
of a producer id is read, whether a session stayed the same between two scans of the transcripts, whether a piece
is of a record written before the cut; then what a piece becomes as a passage, which passages queries are written
from, the four prompts and their filters, and which query carries a passage into the trainer's table. Nothing here
reads a file, a clock, a model or a service.

The rules are the plan's: docs/drafts/20261205-0030-embedding-models/student-training-plan.md, sections 3.1 to 3.4
and 12 (amendments A1, A3, A5 and A8). A change of a result of one of these functions changes the plan.
"""

import hashlib
import json
import random

import benchmark_data
import benchmark_eval
import scan_transcripts

# The time of the earliest held-out query of the benchmark, as the plan read it (rule (c)): a session is trained on
# only when everything of it was written before this instant.
CUT = "2026-12-01T21:42:39.359Z"
CUT_MS = benchmark_data.instant_ms(CUT)

# The reserve: families of the corpus in the order of reserve_order, those at positions p with p % MODULUS == RESIDUE.
RESERVE_MODULUS = 3
RESERVE_RESIDUE = 1

# Why a session outside the sample is not trained on, in the order the rules are applied.
SAMPLED_PRODUCER = "(a) its producer id is a sampled session's"
NO_TRANSCRIPT = "no transcript on this host, hence no time"
ASKED = "(b) a benchmark query was asked under its producer id"
UNTIMED = "(c) a file of it has no timed record"
CHANGED_WHILE_READ = "(c) a file of it changed while it was read"
NOT_BEFORE_CUT = "(c) its last timestamp is not before the cut"

# Why a session that was exported is not kept (A1), in the order they are tested.
MISSING_FROM_A_SCAN = "missing from a scan"
FILES_DIFFER = "its files differ between the two scans"
LAST_DIFFERS = "its last timestamp differs between the two scans"

# What is made of a piece of a kept session (A1).
PIECE_KEPT = "kept"
PIECE_UNMATCHED = "no record of its message id in the session's transcript files"
PIECE_UNTIMED = "its record has no time"
PIECE_NOT_BEFORE_CUT = "its record is not before the cut"


def scanned_sessions(lines):
    """One entry per producer session id over the file lines of one scan that carry an id:
    {id: {"files": [[path, size, mtime_ns], ...] sorted, "roots": the roots of its files as the benchmark's scan
    names them (scan_transcripts.family_of), sorted, "last_ms": the latest record time of its files or None,
    "untimed_files": files without any timed record, "changed_files": files that changed while they were read,
    "parents": the ids of the sessions whose files its files name as parent session, sorted}}.
    A parent that is no scanned file names nothing. A line needs path, size, mtime_ns, kind, family_directory,
    session_id, parent_session, last_ms and changed_while_read."""
    id_of_path = {line["path"]: line["session_id"] for line in lines if line["session_id"] is not None}
    sessions = {}
    for line in lines:
        if line["session_id"] is None:
            continue
        session = sessions.setdefault(line["session_id"], {"files": [], "roots": set(), "last_ms": None, "untimed_files": 0,
                                                             "changed_files": 0, "parents": set()})
        session["files"].append([line["path"], line["size"], line["mtime_ns"]])
        session["roots"].add(scan_transcripts.family_of(line))
        if line["last_ms"] is None:
            session["untimed_files"] += 1
        else:
            session["last_ms"] = line["last_ms"] if session["last_ms"] is None else max(session["last_ms"], line["last_ms"])
        session["changed_files"] += 1 if line["changed_while_read"] else 0
        parent = id_of_path.get(line["parent_session"]) if line["parent_session"] else None
        if parent is not None and parent != line["session_id"]:
            session["parents"].add(parent)
    return {session_id: dict(session, files=sorted(session["files"]), roots=sorted(session["roots"]), parents=sorted(session["parents"]))
            for session_id, session in sessions.items()}


def family_components(sessions):
    """The family of every scanned session, {id: family}: families are the connected components of the roots, two
    roots being joined when one session has files under both, and when a session's file names a file of the other
    root's session as its parent session (such a file begins with a copy of its parent's records). A family is
    named by the smallest of its roots. `sessions`: the result of scanned_sessions."""
    parent = {}

    def find(root):
        parent.setdefault(root, root)
        while parent[root] != root:
            parent[root] = parent[parent[root]]
            root = parent[root]
        return root

    def join(one, other):
        a, b = find(one), find(other)
        if a != b:
            parent[max(a, b)] = min(a, b)

    for session in sessions.values():
        for root in session["roots"][1:]:
            join(session["roots"][0], root)
    for session in sessions.values():
        for named in session["parents"]:
            if named in sessions:
                join(session["roots"][0], sessions[named]["roots"][0])
    return {session_id: find(session["roots"][0]) for session_id, session in sessions.items()}


def exclusion(session_format, producer, session, sampled_producers, asking_producers, cut_ms):
    """Why a session of the frame outside the sample is not trained on, or None when it passes the rules (a), (b)
    and (c). `session`: the producer id's entry of scanned_sessions, None when no transcript of it was scanned.
    The rules in their order: (a) a sampled session has the producer id; it is no Pi session or has no transcript on
    this host; (b) a benchmark query was asked under the producer id; (c), on the scan: every file of it has a timed
    record, none changed while it was read, and its last timestamp is before the cut."""
    if producer in sampled_producers:
        return SAMPLED_PRODUCER
    if session_format != "Pi" or session is None:
        return NO_TRANSCRIPT
    if producer in asking_producers:
        return ASKED
    if session["last_ms"] is None or session["untimed_files"] > 0:
        return UNTIMED
    if session["changed_files"] > 0:
        return CHANGED_WHILE_READ
    if session["last_ms"] >= cut_ms:
        return NOT_BEFORE_CUT
    return None


def reserve_order(corpus_sessions_of):
    """The families of the corpus in the order the reserve counts positions in: by their number of sessions of the
    corpus, most first, equal numbers by name. `corpus_sessions_of`: {family: number of corpus sessions}."""
    return sorted(corpus_sessions_of, key=lambda family: (-corpus_sessions_of[family], family))


def reserved(corpus_sessions_of, modulus, residue):
    """The reserved families: those at the positions p of reserve_order (from 0) with p % modulus == residue."""
    return {family for position, family in enumerate(reserve_order(corpus_sessions_of)) if position % modulus == residue}


def one_session_a_producer(candidates):
    """Of the sessions that share a producer id (a transcript and its restored copies), the one that is read:
    {producer: session id}, the session with the most pieces, of equal ones the smaller id. `candidates`:
    (session id, producer id, number of pieces of its published view, or None when it has no indexed revision);
    a session without an indexed revision is never taken, so a producer id of only such sessions has no entry."""
    best = {}
    for session_id, producer, pieces in candidates:
        if pieces is None:
            continue
        held = best.get(producer)
        if held is None or pieces > held[0] or (pieces == held[0] and session_id < held[1]):
            best[producer] = (pieces, session_id)
    return {producer: session_id for producer, (_, session_id) in best.items()}


def unstable(before, after, cut_ms):
    """Why an exported session is not kept under A1, or None when it is: `before` and `after` are its producer id's
    entries of scanned_sessions from the scan before and the scan after the export (None: not in that scan). Kept
    only when both scans found the same files with the same sizes and modification times and the same last
    timestamp, every file has a timed record, none changed while it was read, and the last timestamp is before
    the cut."""
    if before is None or after is None:
        return MISSING_FROM_A_SCAN
    if before["files"] != after["files"]:
        return FILES_DIFFER
    for scan in (before, after):
        if scan["last_ms"] is None or scan["untimed_files"] > 0:
            return UNTIMED
        if scan["changed_files"] > 0:
            return CHANGED_WHILE_READ
    if before["last_ms"] != after["last_ms"]:
        return LAST_DIFFERS
    if after["last_ms"] >= cut_ms:
        return NOT_BEFORE_CUT
    return None


def add_record_time(times, record_id, moment):
    """Notes in `times` ({record id: time in milliseconds or None}) that a record of this id has this time: an id
    that occurs without a time has none; an id with several times has the latest."""
    if record_id not in times:
        times[record_id] = moment
    elif times[record_id] is None or moment is None:
        times[record_id] = None
    else:
        times[record_id] = max(times[record_id], moment)


def merged_record_times(per_file):
    """{record id: time} over the transcript files of one producer id (a restored copy repeats its original's
    records): `per_file` holds one {record id: time or None} per file, merged as add_record_time merges."""
    merged = {}
    for times in per_file:
        for record_id, moment in times.items():
            add_record_time(merged, record_id, moment)
    return merged


def piece_verdict(message_ids, record_times, cut_ms):
    """What is made of one exported piece of a kept session (A1): PIECE_KEPT only when every span's message id is
    the id of a record of the session's transcript files and each such record is timed before the cut.
    `message_ids`: the `messageId` of each span of the piece; a piece without a span is unmatched."""
    if not message_ids or any(message_id not in record_times for message_id in message_ids):
        return PIECE_UNMATCHED
    moments = [record_times[message_id] for message_id in message_ids]
    if any(moment is None for moment in moments):
        return PIECE_UNTIMED
    if any(moment >= cut_ms for moment in moments):
        return PIECE_NOT_BEFORE_CUT
    return PIECE_KEPT


# --- passages (the plan's 3.3; A8) ---------------------------------------------------------------------------------

# What a piece of a kept session becomes, in the order the tests are made.
EMPTY = "empty after stripping"
EQUAL_TO_CORPUS = "(e) equal, trailing white space apart, to a piece of the benchmark's corpus"
REPEAT = "repeat, trailing white space apart, of an earlier passage"
PLACEHOLDER = "holds a multimodal placeholder"
TOO_LONG = "more than 2,048 tokens under the document prompt"
PASSAGE = "passage"
DOCUMENT_TOKEN_LIMIT = 2048


def text_key(text):
    """What rule (e) and the repeats compare two texts by: the text without its trailing white space, as a digest."""
    return hashlib.blake2b(text.rstrip().encode("utf-8", "surrogatepass"), digest_size=16).digest()


def piece_class(text, key, corpus_keys, earlier_keys, placeholders):
    """What a piece is before its tokens are counted: EMPTY, EQUAL_TO_CORPUS, REPEAT, PLACEHOLDER, or PASSAGE (then
    still left out as TOO_LONG when it has more than DOCUMENT_TOKEN_LIMIT tokens). `key`: text_key(text);
    `corpus_keys`: the keys of the corpus's pieces; `earlier_keys`: the keys of the passages before this piece."""
    if not text.strip():
        return EMPTY
    if key in corpus_keys:
        return EQUAL_TO_CORPUS
    if key in earlier_keys:
        return REPEAT
    if any(placeholder in text for placeholder in placeholders):
        return PLACEHOLDER
    return PASSAGE


def group_of(families, key):
    """The group of a passage for the trainer's contrastive term, written into the builder's `url`: its family; a
    text that occurs in several families is a group of its own. The trainer never takes a passage of the positive's
    group as a negative: so no passage of the positive's family alone, while a text of several families can be a
    negative for any query, one of its own families' among them. `families`: the sorted families of the sessions
    whose pieces hold the text; `key`: text_key of the text."""
    return "family:" + families[0] if len(families) == 1 else "text:" + key.hex()


# --- sources and written queries (3.4; A3) ------------------------------------------------------------------------

TRAINING_SEED = 20261206
SOURCE_MIN_BYTES = benchmark_eval.SYNTHETIC_MIN_BYTES
SOURCES_PER_SESSION = 200
KINDS = ("question", "keywords", "string", "instruction")
WORD_BOUNDS = {"question": (5, 25), "keywords": (1, 6), "instruction": (8, 24)}
INSTRUCTION_START = "find the session in which"
STRING_MIN_CHARACTERS, STRING_MAX_CHARACTERS = 4, 80
NO_STRING = "NONE"
COMMON_STRING_SAMPLE = 20000
COMMON_STRING_MAX = 3
HELD_OUT_QUERIES = 2000

_INTRO = ("The text between the <excerpt> tags is one excerpt of the stored record of a software work session: messages of an "
          "engineer and of a coding agent, source code and the output of commands.")
_TAIL = "\n\n<excerpt>\n{passage}\n</excerpt>"
PROMPTS = {
    "question": _INTRO + """

Write one question that this excerpt answers and that somebody on the team could ask long after the session.

- One complete question of 8 to 20 words, ending with a question mark.
- In the language the excerpt's prose is written in.
- In your own words: never more than three consecutive words of the excerpt.
- Do not refer to "the excerpt", "the session" or "the record".
- Give the question and nothing else.""" + _TAIL,
    "keywords": _INTRO + """

Write the keywords somebody would type into a search box to get back to the work this excerpt shows.

- 2 to 5 words, no sentence, no punctuation marks.
- They name what the excerpt is about (the component, the tool, the fault or the decision), not words that fit any session.
- Never more than three consecutive words of the excerpt.
- Give the keywords and nothing else.""" + _TAIL,
    "string": _INTRO + """

Choose the one string of this excerpt that somebody would paste into a search box to find where it was dealt with: the distinctive part of an error message, an identifier, a file path, a command with its option, or a configuration key.

- Copy it exactly as the excerpt has it, on one line, at most 60 characters.
- It must be particular to this work: not a word of everyday language and not a name every project has.
- If the excerpt has no such string, answer NONE.
- Give the string and nothing else.""" + _TAIL,
    "instruction": _INTRO + """

Write one request to the archive's assistant that should lead it to the session this excerpt is from. Begin with "Find the session in which" and say what was done, decided or found out here.

- One sentence of 10 to 18 words, in English.
- In your own words: never more than three consecutive words of the excerpt.
- Name what is particular to this work.
- Give the request and nothing else.""" + _TAIL,
}
# The ids the plan gives for the four prompts (its section 3.4): a change of a prompt's text changes the plan.
PROMPT_IDS = {"question": "620e18821960945c", "keywords": "e98696885faaee21", "string": "1fed146f68d53a85", "instruction": "fe9622e1960229da"}
WRITER_FIRST = {"temperature": 0.0, "max_tokens": 64}
WRITER_SECOND = {"temperature": 0.7, "top_p": 0.9, "seed": 20261206, "max_tokens": 64}

KEPT = "kept"
NO_STRING_REASON = "no string"


def may_be_source(text, families):
    """Whether a passage may have a query written from it: at least SOURCE_MIN_BYTES bytes, of one family only."""
    return len(families) == 1 and len(text.encode("utf-8", "surrogatepass")) >= SOURCE_MIN_BYTES


def draw_sources(session_id, eligible, seed, cap):
    """The pieces of one session that queries are written from: all of `eligible` (indices of its passages that may
    be sources) when there are no more than `cap`, else a draw of `cap` of them that depends on the seed, the
    session's id and the set alone. Sorted."""
    ordered = sorted(set(eligible))
    if len(ordered) <= cap:
        return ordered
    return sorted(random.Random("%d:%s" % (seed, session_id)).sample(ordered, cap))


def kind_of(session_id, piece, seed):
    """The kind of query written from a source: one of KINDS with equal chances, by the seed, session and piece."""
    return KINDS[random.Random("%d:%s:%d" % (seed, session_id, piece)).randrange(len(KINDS))]


def query_verdict(kind, answer, passage):
    """(query or None, reason) of a writer's answer: the query when it passes the kind's filter (reason KEPT), else
    why not. A string: the answer's first line, 4 to 80 characters, in the passage character for character; the
    answer NONE says the passage has no such string (NO_STRING_REASON: the source is dropped, not asked again).
    The other kinds: the benchmark's reading of an answer and its bound on copied words, the kind's bounds on the
    number of words, a question's final question mark, an instruction's fixed first five words."""
    if kind == "string":
        lines = [line.strip() for line in answer.splitlines() if line.strip()]
        query = lines[0] if lines else ""
        if not query:
            return None, "empty"
        if query == NO_STRING:
            return None, NO_STRING_REASON
        if not STRING_MIN_CHARACTERS <= len(query) <= STRING_MAX_CHARACTERS:
            return None, "length"
        if query not in passage:
            return None, "not in the passage"
        return query, KEPT
    query = benchmark_eval.written_query(answer)
    if not query:
        return None, "empty"
    if benchmark_eval.copies_too_much(query, passage):
        return None, "copied"
    low, high = WORD_BOUNDS[kind]
    if not low <= len(benchmark_eval.words(query)) <= high:
        return None, "length"
    if kind == "instruction" and not query.casefold().startswith(INSTRUCTION_START):
        return None, "form"
    if kind == "question" and not query.endswith("?"):
        return None, "form"
    return query, KEPT


def folded(text):
    """The form two texts are compared in wherever the plan says "equal" of queries (A2, A3, A6): case folded, every
    run of white space one space, none at the ends; benchmark_eval.holds_folded compares in the same form."""
    return " ".join(text.casefold().split())


def too_common(string, sample, own_family, most):
    """Whether a string query occurs in more than `most` passages of other families among `sample` ((family, text)
    pairs of single-family passages): a common string has unmarked right answers among the random passages."""
    found = 0
    for family, text in sample:
        if family != own_family and string in text:
            found += 1
            if found > most:
                return True
    return False


def query_id(kind, session_id, piece, text):
    """The id of a written training query in the builder's table."""
    return hashlib.sha256(json.dumps([kind, session_id, piece, text]).encode("ascii")).hexdigest()[:24]


def builder_order(query_ids):
    """The order in which the trainer's builder takes queries (its build_fq_rows): by the SHA-256 of the id."""
    return sorted(query_ids, key=lambda query: hashlib.sha256(query.encode()).hexdigest())


def builder_held_out(query_ids, count):
    """The queries the builder keeps out of training for the trainer's agreement report: the first `count` in its
    order. Holds when the builder drops no query of the table (the check of A8 asserts that it dropped none)."""
    return set(builder_order(query_ids)[:count])


def attachments(passage_families, source_of, held_out):
    """Which query carries each passage into the builder's pool as a further result (rank 2 and up), and the passages
    nothing carries. A passage that is the source of a kept query is that query's first result and is carried by no
    other, so a held-out query has its source alone. Every other passage is carried by a training query of its own
    family (of the first of its families that has one), the queries of a family taking turns, so that no list grows
    long: the trainer's exclusion matrix is as wide as the longest list.

    `passage_families`: the sorted families of every passage, by row; `source_of`: {query id: row of its source};
    `held_out`: the ids of the queries the builder keeps out of training.
    Returns ({training query id: [rows, in rank order]}, [rows that no query carries])."""
    carriers = {}
    for query in sorted(source_of):
        if query not in held_out:
            carriers.setdefault(passage_families[source_of[query]][0], []).append(query)
    sources = set(source_of.values())
    carried = {query: [] for queries in carriers.values() for query in queries}
    turn, nothing = {}, []
    for row, families in enumerate(passage_families):
        if row in sources:
            continue
        family = next((name for name in families if name in carriers), None)
        if family is None:
            nothing.append(row)
            continue
        queries = carriers[family]
        carried[queries[turn.get(family, 0) % len(queries)]].append(row)
        turn[family] = turn.get(family, 0) + 1
    return carried, nothing


# --- the delivered directory (ruling 6; A4) -----------------------------------------------------------------------

def files_identity(files):
    """One digest for a directory: over every file's path below it and SHA-256, in the order of the paths. `files`:
    {path: SHA-256}. Two directories have one identity only if they hold the same files with the same content: a
    tokenizer or a pooling file can change vectors without a change of a weight."""
    return hashlib.sha256(json.dumps(sorted(files.items())).encode("utf-8")).hexdigest()


def files_differences(recorded, found):
    """How a directory differs from its record, as sorted (path, what) pairs; none when it is identical. `recorded`
    and `found`: {path: SHA-256}."""
    out = []
    for path in sorted(set(recorded) | set(found)):
        if path not in found:
            out.append((path, "missing"))
        elif path not in recorded:
            out.append((path, "not in the record"))
        elif recorded[path] != found[path]:
            out.append((path, "other content"))
    return out
