"""The pure parts of the embedding benchmark's dataset: what a transcript record says about a search call, which
calls are one query, which queries are held out, which sessions a query may find, how a Haystack record becomes
chunks, and how a sample is drawn. Nothing here reads a file, a clock or a service.

The method is fixed in docs/drafts/20261205-0030-embedding-models/benchmark-dataset.md; a change here that changes a
result of one of these functions changes the method.
"""

import datetime
import hashlib
import json
import random

CHRONICLE = "chronicle"
HAYSTACK = "haystack"
# The tool an agent called, by service. Other tools of the two servers are not queries of the search.
SEARCH_TOOLS = {"mcp__chronicle__search_sessions": CHRONICLE, "mcp__haystack__retrieve": HAYSTACK}
# The mode of a call that names none (the tool then chooses; what it chose is not in the call).
MODE_NOT_GIVEN = "not-given"
# Modes whose ranking uses the embedding; the measures are reported for these calls separately.
EMBEDDING_MODES = frozenset({"semantic", "hybrid"})

HELD_OUT_PERCENT = 30
TUNING = "tuning"
HELD_OUT = "held-out"

SAMPLE_SIZE = 4000
SAMPLE_SEED = 20261205

# haystack/server: ProjectionPolicy.maxChunkBytes of the NixOS module's default and of the example configuration.
HAYSTACK_MAX_CHUNK_BYTES = 8192


class Malformed(Exception):
    """A value read from a transcript or a service does not have the form this dataset is defined over."""


def instant_ms(text):
    """Milliseconds since the epoch of an ISO-8601 instant that names its offset ("Z" included). An instant without
    an offset is refused: the time rule compares instants of two sources and may not guess a zone."""
    if not isinstance(text, str):
        raise Malformed("instant is not a string")
    try:
        parsed = datetime.datetime.fromisoformat(text)
    except ValueError as error:
        raise Malformed("instant is not ISO-8601") from error
    if parsed.tzinfo is None:
        raise Malformed("instant names no offset")
    delta = parsed - datetime.datetime(1970, 1, 1, tzinfo=datetime.timezone.utc)
    return (delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000


def month_of(ms):
    """The UTC month of an instant, "YYYY-MM"."""
    moment = datetime.datetime(1970, 1, 1, tzinfo=datetime.timezone.utc) + datetime.timedelta(milliseconds=ms)
    return "%04d-%02d" % (moment.year, moment.month)


def session_header_id(record):
    """The producer's session id of a Pi transcript, from its first record; None when the record is not a session
    header. Chronicle's collector takes the same member as `source.producerSessionId`."""
    if isinstance(record, dict) and record.get("type") == "session" and isinstance(record.get("id"), str) and record["id"]:
        return record["id"]
    return None


def record_time_ms(record):
    """The time of a transcript record: its own `timestamp` (ISO-8601); when that is absent, the message's
    `timestamp` (integer milliseconds). None when neither is usable."""
    stamp = record.get("timestamp")
    if isinstance(stamp, str):
        try:
            return instant_ms(stamp)
        except Malformed:
            pass
    message = record.get("message")
    inner = message.get("timestamp") if isinstance(message, dict) else None
    if isinstance(inner, int) and not isinstance(inner, bool) and inner > 0:
        return inner
    return None


def search_calls(record):
    """The search calls an assistant made in one transcript record, in the record's order: one dict per `toolCall`
    block of an assistant message whose name is a key of SEARCH_TOOLS and whose `query` argument is a non-empty
    string. Text that merely mentions a tool (a tool definition, a quoted transcript, a tool result) is not a call.

    A call carries `service`, `query` (unchanged: not trimmed, not folded), `mode` (as given, else MODE_NOT_GIVEN),
    `asked_at_ms` (None when the record has no usable time) and `other_arguments` (the call's further arguments as
    given: filters and paging, which the benchmark does not apply)."""
    if not isinstance(record, dict) or record.get("type") != "message":
        return []
    message = record.get("message")
    if not isinstance(message, dict) or message.get("role") != "assistant" or not isinstance(message.get("content"), list):
        return []
    calls = []
    for block in message["content"]:
        if not isinstance(block, dict) or block.get("type") != "toolCall" or block.get("name") not in SEARCH_TOOLS:
            continue
        arguments = block.get("arguments")
        if not isinstance(arguments, dict) or not isinstance(arguments.get("query"), str) or arguments["query"] == "":
            continue
        mode = arguments.get("mode")
        calls.append({
            "service": SEARCH_TOOLS[block["name"]],
            "query": arguments["query"],
            "mode": mode if isinstance(mode, str) and mode else MODE_NOT_GIVEN,
            "asked_at_ms": record_time_ms(record),
            "other_arguments": {name: value for name, value in sorted(arguments.items()) if name not in ("query", "mode")},
        })
    return calls


def query_id(service, text):
    """The id of a query: a function of the service and the exact text."""
    return hashlib.sha256(json.dumps([service, text]).encode("ascii")).hexdigest()[:24]


def distinct_queries(calls):
    """One query per exact text and service: the earliest call (by `asked_at_ms`, then by `asked_in`, so that the
    choice does not depend on the order files were read in). Each call needs `service`, `query`, `mode`,
    `asked_at_ms` (an integer: calls without a time are not passed here), `asked_in` and `other_arguments`.

    The query keeps the earliest call's mode, time, session and other arguments, and adds `id`, `calls` (how many
    calls had this text) and `modes` (the sorted modes of all of them). Sorted by service, time, id."""
    earliest = {}
    for call in calls:
        key = (call["service"], call["query"])
        order = (call["asked_at_ms"], call["asked_in"])
        seen = earliest.get(key)
        if seen is None:
            earliest[key] = {"order": order, "call": call, "calls": 1, "modes": {call["mode"]}}
        else:
            seen["calls"] += 1
            seen["modes"].add(call["mode"])
            if order < seen["order"]:
                seen["order"] = order
                seen["call"] = call
    queries = []
    for (service, text), seen in earliest.items():
        call = seen["call"]
        queries.append({
            "id": query_id(service, text), "service": service, "query": text, "mode": call["mode"],
            "asked_at_ms": call["asked_at_ms"], "asked_in": call["asked_in"], "other_arguments": call["other_arguments"],
            "calls": seen["calls"], "modes": sorted(seen["modes"]),
        })
    queries.sort(key=lambda query: (query["service"], query["asked_at_ms"], query["id"]))
    return queries


def held_out_count(total):
    """How many of `total` queries are held out: HELD_OUT_PERCENT of them, rounded up."""
    return (total * HELD_OUT_PERCENT + 99) // 100


def split_by_time(queries):
    """The split of one service's queries: the newest held_out_count(n) are HELD_OUT, the others TUNING. Order is by
    time, then by id, so equal times split the same way on every run. Returns {id: split}."""
    ordered = sorted(queries, key=lambda query: (query["asked_at_ms"], query["id"]))
    first_held_out = len(ordered) - held_out_count(len(ordered))
    return {query["id"]: (HELD_OUT if index >= first_held_out else TUNING) for index, query in enumerate(ordered)}


def is_candidate(asked_at_ms, asked_in_family, session_last_ms, session_families):
    """Whether a session may be found by a query asked at `asked_at_ms` in a session of the family
    `asked_in_family`: its last timestamp is strictly before the call and none of its families is the asking one
    (a family is a root session with every sub-session under it; `session_families` holds more than one name only
    when transcript files of several roots carry the session's id). A session whose last timestamp is unknown
    (None: no transcript of it was read) is never a candidate: it cannot be shown to precede the call."""
    if session_last_ms is None:
        return False
    return session_last_ms < asked_at_ms and asked_in_family not in session_families


def draw_sample(ids, size, seed):
    """A uniform sample of `size` of the distinct `ids` without replacement, the same for the same set of ids, size
    and seed whatever order the ids arrive in; all of them when there are no more than `size`. Sorted."""
    population = sorted(set(ids))
    if len(population) <= size:
        return population
    return sorted(random.Random(seed).sample(population, size))


def _utf8_width(code_point):
    return 1 if code_point < 128 else 2 if code_point < 2048 else 3 if code_point < 65536 else 4


def split_text(text, max_chunk_bytes):
    """A text cut as haystack/server's ProjectionPolicy.chunks cuts it: consecutive pieces of at most
    `max_chunk_bytes` UTF-8 bytes, never inside a code point; a code point wider than the bound is a piece of its
    own; an empty text has no piece."""
    pieces = []
    start = 0
    size = 0
    for index, character in enumerate(text):
        width = _utf8_width(ord(character))
        if size + width > max_chunk_bytes and index > start:
            pieces.append(text[start:index])
            start = index
            size = 0
        size += width
    if len(text) > start:
        pieces.append(text[start:])
    return pieces


def haystack_chunks(document, max_chunk_bytes):
    """The chunks Haystack indexes of a record's metadata (ProjectionPolicy.project with includeMetadata and no
    approved field): the title, the description and each tag, each cut by split_text, in that order. `document` is
    the record's decoded JSON; a record may have no `tags` member (DocumentCodec reads that as no tag); a member of
    another type than the service stores is refused."""
    title, description, tags = document.get("title"), document.get("description"), document.get("tags", [])
    if not isinstance(title, str) or not isinstance(description, str) or not isinstance(tags, list) or not all(isinstance(tag, str) for tag in tags):
        raise Malformed("record has no title, description and tags of the stored types")
    chunks = []
    for field, pointer, text in [("title", "/title", title), ("description", "/description", description)] + [("tags", "/tags/%d" % index, tag) for index, tag in enumerate(tags)]:
        for part, piece in enumerate(split_text(text, max_chunk_bytes)):
            chunks.append({"field": field, "pointer": pointer, "part": part, "text": piece})
    return chunks


def distribution(values):
    """Count, sum, minimum, maximum and the nearest-rank quantiles 0.50, 0.90, 0.99 of integers; of nothing, the
    count 0 alone."""
    ordered = sorted(values)
    if not ordered:
        return {"count": 0}
    def rank(numerator, denominator):
        return ordered[max(0, (len(ordered) * numerator + denominator - 1) // denominator - 1)]
    return {"count": len(ordered), "sum": sum(ordered), "min": ordered[0], "p50": rank(50, 100), "p90": rank(90, 100),
            "p99": rank(99, 100), "max": ordered[-1]}
