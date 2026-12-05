#!/usr/bin/env python3
"""The student unit's training text, from the kept export to what the trainer's builder reads, and the check of what
the builder made of it (the plan's sections 3.3 to 3.5 and amendment A8). Everything is under
<student-dir>/<name>/ (`train` for the run; a trial takes another name and fewer sessions) and is private.

    pool    the passages: every piece of the kept sessions (chronicle/kept.json) that the rules leave, in the order
            of the sessions' ids and of their pieces, with its families and its group; and the sources that queries
            are written from, each with its kind. Writes pool/passages.jsonl, pool/sources.jsonl, pool/record.json.
    table   after the writer (student_queries.py): drops written queries by the plan's rules, names the queries
            the builder will hold out, attaches every passage to a training query of its own family, and writes the
            builder's input, fq/part-*.parquet (query_id, query_text, results[rank, url, content]), with
            fq/queries.jsonl and fq/record.json.
    check   after the builder: prints and asserts that the corpus file is the table (A8). Ends 1 when an assertion
            fails; check.json holds every figure.
    tables  the corpus file's query and passage rows as tables of the benchmark's harness, in id order
            (<student-dir>/runs/<name>/train/Q.jsonl and D.jsonl), for embed.py.
    shards  the harness's vectors of those tables as the shard files the builder's teacher-merge reads.

`pool`, `table`, `check` and `tables` need pyarrow and transformers (the trainer's environment); none needs a GPU.
Standard output holds counts only.
"""

import argparse
import collections
import hashlib
import json
import os
import random
import sys
import time

import benchmark_data
import benchmark_eval
import store
import student_data

TOKENIZE_BATCH = 4096
PART_QUERIES = 50000
PLACEHOLDER_IDS = ("image_token_id", "video_token_id", "audio_token_id")
TUNING_SLICES = ("R", "T", "H", "S")


def utc_now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def write_stream(path, lines):
    """Writes JSON lines one at a time under a temporary name and returns how many; the benchmark's store writes a
    file whole, and these files are gigabytes."""
    temporary, count = "%s.tmp-%d" % (path, os.getpid()), 0
    with open(temporary, "w", encoding="ascii") as handle:
        for line in lines:
            handle.write(json.dumps(line) + "\n")
            count += 1
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, path)
    return count


def read_stream(path):
    with open(path, "rb") as handle:
        for raw in handle:
            if raw.strip():
                yield json.loads(raw)


def model_strings(model_dir):
    """(the tokenizer, the document prompt, the strings of the multimodal placeholder tokens) of a checkpoint. The
    document prompt must be the harness's: student and harness then read the same text."""
    # The tokenizer's own threads: the environment's launcher turns them off, and a pool is over a million texts.
    os.environ["TOKENIZERS_PARALLELISM"] = "true"
    os.environ.setdefault("RAYON_NUM_THREADS", "16")
    from transformers import AutoTokenizer
    tokenizer = AutoTokenizer.from_pretrained(model_dir, local_files_only=True)
    prompts = store.read_json(os.path.join(model_dir, "config_sentence_transformers.json"))["prompts"]
    if prompts["Retrieval-document"] != benchmark_eval.DOCUMENT_PROMPT or prompts["Retrieval-query"] != benchmark_eval.QUERY_PROMPT:
        raise SystemExit("refused: the checkpoint's retrieval prompts are not the harness's")
    config = store.read_json(os.path.join(model_dir, "config.json"))
    return tokenizer, benchmark_eval.DOCUMENT_PROMPT, tuple(tokenizer.convert_ids_to_tokens(config[name]) for name in PLACEHOLDER_IDS)


def kept_pieces(student, sessions):
    """(session id, entry of kept.json, index of the piece, its text) for every piece A1 keeps, in the pool's order."""
    for session_id in sorted(sessions):
        entry = sessions[session_id]
        left_out = set(entry["pieces_left_out"])
        exported = store.read_json(os.path.join(student, "chronicle", "sessions", session_id + ".json"))
        if len(exported["pieces"]) != entry["pieces"]:
            raise SystemExit("refused: an export does not have the pieces kept.json counted")
        for index, piece in enumerate(exported["pieces"]):
            if index not in left_out:
                yield session_id, entry, index, piece["text"]


def pool(arguments):
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, arguments.name, "pool")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    if os.path.exists(os.path.join(directory, "record.json")):
        raise SystemExit("refused: this pool exists")
    started = time.monotonic()
    kept = store.read_json(os.path.join(student, "chronicle", "kept.json"))
    sessions = kept["sessions"]
    if arguments.sessions:
        chosen = benchmark_data.draw_sample(sessions, arguments.sessions, student_data.TRAINING_SEED)
        sessions = {session_id: sessions[session_id] for session_id in chosen}
    tokenizer, prompt, placeholders = model_strings(arguments.model_dir)
    corpus_keys = set()
    with open(os.path.join(data, "runs", "tuning", "chronicle", "texts.jsonl"), "rb") as handle:
        for raw in handle:
            corpus_keys.add(student_data.text_key(json.loads(raw)["t"]))
    # First pass: the families every text occurs in, over all pieces A1 keeps.
    families_of = {}
    pieces = 0
    for _, entry, _, text in kept_pieces(student, sessions):
        pieces += 1
        key = student_data.text_key(text)
        held = families_of.get(key)
        if held is None:
            families_of[key] = entry["family"]
        elif isinstance(held, str):
            if held != entry["family"]:
                families_of[key] = {held, entry["family"]}
        else:
            held.add(entry["family"])
    # Second pass: what each piece becomes; then the tokens of those that may be passages.
    classes = collections.OrderedDict((name, 0) for name in (student_data.EMPTY, student_data.EQUAL_TO_CORPUS, student_data.REPEAT, student_data.PLACEHOLDER,
                                                             student_data.TOO_LONG, student_data.PASSAGE))
    earlier, candidates = set(), []
    for session_id, _, index, text in kept_pieces(student, sessions):
        key = student_data.text_key(text)
        what = student_data.piece_class(text, key, corpus_keys, earlier, placeholders)
        if what == student_data.PASSAGE:
            earlier.add(key)
            held = families_of[key]
            candidates.append((session_id, index, [held] if isinstance(held, str) else sorted(held), key, text))
        else:
            classes[what] += 1
    del corpus_keys, earlier
    tokens = []
    for start in range(0, len(candidates), TOKENIZE_BATCH):
        batch = [prompt + candidate[4] for candidate in candidates[start:start + TOKENIZE_BATCH]]
        tokens.extend(len(ids) for ids in tokenizer(batch, add_special_tokens=True, return_attention_mask=False)["input_ids"])
    passages, sources, eligible = [], [], collections.OrderedDict()
    several = ends_in_white_space = 0
    for (session_id, index, families, key, text), count in zip(candidates, tokens):
        if count > student_data.DOCUMENT_TOKEN_LIMIT:
            classes[student_data.TOO_LONG] += 1
            continue
        classes[student_data.PASSAGE] += 1
        several += 1 if len(families) > 1 else 0
        ends_in_white_space += 1 if text != text.rstrip() else 0
        if student_data.may_be_source(text, families):
            eligible.setdefault(session_id, {})[index] = len(passages)
        passages.append({"session": session_id, "piece": index, "families": families, "group": student_data.group_of(families, key),
                         "bytes": len(text.encode("utf-8", "surrogatepass")), "tokens": count, "t": text})
    possible = 0
    for session_id, rows in eligible.items():
        possible += len(rows)
        for index in student_data.draw_sources(session_id, rows, student_data.TRAINING_SEED, student_data.SOURCES_PER_SESSION):
            sources.append({"row": rows[index], "session": session_id, "piece": index, "kind": student_data.kind_of(session_id, index, student_data.TRAINING_SEED)})
    sources.sort(key=lambda source: source["row"])
    write_stream(os.path.join(directory, "passages.jsonl"), passages)
    write_stream(os.path.join(directory, "sources.jsonl"), sources)
    record = {"written_at": utc_now(), "kept_sessions": len(kept["sessions"]), "sessions": len(sessions), "a_trial_of_fewer_sessions": bool(arguments.sessions),
              "pieces": pieces, "pieces_by_what_they_become": classes, "passages": len(passages),
              "passages_of_several_families": several, "passages_that_end_in_white_space": ends_in_white_space,
              "families_with_a_passage": len({family for passage in passages for family in passage["families"]}),
              "groups": len({passage["group"] for passage in passages}),
              "tokens": benchmark_data.distribution([passage["tokens"] for passage in passages]),
              "bytes": benchmark_data.distribution([passage["bytes"] for passage in passages]),
              "possible_sources": possible, "sessions_with_a_source": len(eligible), "sources": len(sources),
              "sources_by_kind": dict(sorted(collections.Counter(source["kind"] for source in sources).items())),
              "seed": student_data.TRAINING_SEED, "sources_per_session_at_most": student_data.SOURCES_PER_SESSION,
              "document_prompt": prompt, "placeholders": list(placeholders), "model_dir": arguments.model_dir, "seconds": round(time.monotonic() - started, 1)}
    if sum(classes.values()) != pieces:
        raise SystemExit("refused: the classes do not add up to the pieces")
    store.write_json(os.path.join(directory, "record.json"), record)
    print(json.dumps(record, indent=1))


def tuning_texts(data):
    """{folded text: the slices of the tuning run that hold a query of that text}. Only the tuning run's own tables
    are read: no held-out query is in them."""
    found = {}
    for name in TUNING_SLICES:
        for query in store.read_lines(os.path.join(data, "runs", "tuning", "queries", name + ".jsonl")):
            found.setdefault(student_data.folded(query["text"]), set()).add(name)
    return found


_COMMON = {}


def _common_start(sample):
    _COMMON["sample"] = sample


def _common_strings(items):
    """Of (row, string, family) items, the rows whose string is too common in the sample (student_data.too_common)."""
    return [row for row, text, family in items if student_data.too_common(text, _COMMON["sample"], family, student_data.COMMON_STRING_MAX)]


def common_strings(strings, sample, workers):
    """The rows of the string queries that occur in too many sampled passages of other families; in processes, for
    a hundred thousand strings are each looked for in twenty thousand passages."""
    import multiprocessing
    chunks = [strings[start:start + 500] for start in range(0, len(strings), 500)]
    if not chunks:
        return set()
    with multiprocessing.Pool(workers, initializer=_common_start, initargs=(sample,)) as pool:
        return {row for rows in pool.imap_unordered(_common_strings, chunks) for row in rows}


def table(arguments):
    import pyarrow
    import pyarrow.parquet
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    base = os.path.join(student, arguments.name)
    directory = os.path.join(base, "fq")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    if os.path.exists(os.path.join(directory, "record.json")):
        raise SystemExit("refused: this table exists")
    started = time.monotonic()
    pool_record = store.read_json(os.path.join(base, "pool", "record.json"))
    passages = list(read_stream(os.path.join(base, "pool", "passages.jsonl")))
    families = [passage["families"] for passage in passages]
    kinds = {source["row"]: source["kind"] for source in read_stream(os.path.join(base, "pool", "sources.jsonl"))}
    written = sorted(read_stream(os.path.join(base, "queries", "written.jsonl")), key=lambda query: query["row"])
    if len({query["row"] for query in written}) != len(written) or any(kinds.get(query["row"]) != query["kind"] for query in written):
        raise SystemExit("refused: the written queries are not one a source, of the source's kind")
    tuning = tuning_texts(data)
    single = [row for row, names in enumerate(families) if len(names) == 1]
    sample = [(families[row][0], passages[row]["t"]) for row in
              random.Random(student_data.TRAINING_SEED).sample(single, min(len(single), student_data.COMMON_STRING_SAMPLE))]
    dropped = collections.OrderedDict((name, 0) for name in ("holds a multimodal placeholder", "equal to a query of the tuning split (R, T, H)",
                                                             "equal to a query of slice S", "a string in more than %d of %d passages of other families" % (student_data.COMMON_STRING_MAX, len(sample)),
                                                             "equal to an earlier written query"))
    names = list(dropped)
    common = common_strings([(query["row"], query["text"], families[query["row"]][0]) for query in written if query["kind"] == "string"], sample, arguments.workers)
    seen, queries = set(), []
    for query in written:
        row, text = query["row"], query["text"]
        form = student_data.folded(text)
        if any(placeholder in text for placeholder in pool_record["placeholders"]):
            dropped[names[0]] += 1
        elif form in tuning:
            dropped[names[2] if tuning[form] == {"S"} else names[1]] += 1
        elif query["kind"] == "string" and row in common:
            dropped[names[3]] += 1
        elif form in seen:
            dropped[names[4]] += 1
        else:
            seen.add(form)
            queries.append({"id": student_data.query_id(query["kind"], passages[row]["session"], passages[row]["piece"], text), "row": row, "kind": query["kind"], "text": text})
    if len({query["id"] for query in queries}) != len(queries):
        raise SystemExit("refused: two written queries have one id")
    held_out = student_data.builder_held_out([query["id"] for query in queries], student_data.HELD_OUT_QUERIES)
    source_of = {query["id"]: query["row"] for query in queries}
    carried, nothing = student_data.attachments(families, source_of, held_out)
    longest = max([1 + len(rows) for rows in carried.values()], default=0)
    if longest > arguments.max_results:
        raise SystemExit("refused: a query would carry %d results, more than --max-results %d" % (longest, arguments.max_results))
    schema = pyarrow.schema([("query_id", pyarrow.string()), ("query_text", pyarrow.string()),
                             ("results", pyarrow.list_(pyarrow.struct([("rank", pyarrow.int64()), ("url", pyarrow.string()), ("content", pyarrow.large_string())])))])
    in_table = 0
    for part, start in enumerate(range(0, len(queries), PART_QUERIES)):
        rows = {"query_id": [], "query_text": [], "results": []}
        for query in queries[start:start + PART_QUERIES]:
            results = [query["row"]] + carried.get(query["id"], [])
            in_table += len(results)
            rows["query_id"].append(query["id"])
            rows["query_text"].append(query["text"])
            rows["results"].append([{"rank": rank, "url": passages[row]["group"], "content": passages[row]["t"]} for rank, row in enumerate(results, start=1)])
        pyarrow.parquet.write_table(pyarrow.table(rows, schema=schema), os.path.join(directory, "part-%04d.parquet.tmp" % part))
        os.replace(os.path.join(directory, "part-%04d.parquet.tmp" % part), os.path.join(directory, "part-%04d.parquet" % part))
    without = set(nothing)
    store.write_lines(os.path.join(directory, "queries.jsonl"), [dict(query, held_out=query["id"] in held_out) for query in queries])
    store.write_lines(os.path.join(directory, "left_out.jsonl"), [{"row": row} for row in nothing])
    in_pool = [row for row in range(len(passages)) if row not in without]
    record = {"written_at": utc_now(), "name": arguments.name, "written_queries": len(written), "written_queries_dropped": dropped, "queries": len(queries),
              "queries_by_kind": dict(sorted(collections.Counter(query["kind"] for query in queries).items())),
              "queries_held_out_by_the_builder": len(held_out), "training_queries": len(queries) - len(held_out),
              "passages_of_the_pool": len(passages), "passages_no_training_query_of_their_family_carries": len(nothing), "passages_in_the_table": len(in_pool),
              "results_in_the_table": in_table, "passages_in_the_table_that_end_in_white_space": sum(1 for row in in_pool if passages[row]["t"] != passages[row]["t"].rstrip()),
              "groups_in_the_table": len({passages[row]["group"] for row in in_pool}),
              "groups_that_are_families": len({passages[row]["group"] for row in in_pool if len(families[row]) == 1}),
              "passages_of_several_families_in_the_table": sum(1 for row in in_pool if len(families[row]) > 1),
              "families_with_a_training_query": len({families[query["row"]][0] for query in queries if query["id"] not in held_out}),
              "results_of_a_query": benchmark_data.distribution([1 + len(carried.get(query["id"], [])) for query in queries]),
              "common_string_sample": len(sample), "seed": student_data.TRAINING_SEED, "parts": part + 1 if queries else 0, "seconds": round(time.monotonic() - started, 1)}
    if in_table != len(in_pool):
        raise SystemExit("refused: the table's results are not its passages, each once")
    store.write_json(os.path.join(directory, "record.json"), record)
    print(json.dumps(record, indent=1))


def digest(text):
    return hashlib.blake2b(text.encode("utf-8", "surrogatepass"), digest_size=16).digest()


def check(arguments):
    import pyarrow.parquet
    student = store.require_data_dir(arguments.student_dir)
    base = os.path.join(student, arguments.name)
    pool_record = store.read_json(os.path.join(base, "pool", "record.json"))
    table_record = store.read_json(os.path.join(base, "fq", "record.json"))
    manifest = store.read_json(os.path.join(base, "corpus", "manifest.json"))
    built = manifest["fq"]
    passages = list(read_stream(os.path.join(base, "pool", "passages.jsonl")))
    queries = store.read_lines(os.path.join(base, "fq", "queries.jsonl"))
    without = {line["row"] for line in store.read_lines(os.path.join(base, "fq", "left_out.jsonl"))}
    group_of_text = {digest(passage["t"]): passage["group"] for row, passage in enumerate(passages) if row not in without}
    held_out_sources = {digest(passages[query["row"]]["t"]) for query in queries if query["held_out"]}
    source_text = {query["id"]: digest(passages[query["row"]]["t"]) for query in queries}
    del passages
    corpus = pyarrow.parquet.read_table(os.path.join(base, "corpus", "corpus.parquet"), columns=["id", "mode", "text", "split", "query_id", "results", "dup_group"])
    modes = corpus.column("mode").to_pylist()
    texts = corpus.column("text").to_pylist()
    splits = corpus.column("split").to_pylist()
    query_ids = corpus.column("query_id").to_pylist()
    groups = corpus.column("dup_group").to_pylist()
    results = corpus.column("results").to_pylist()
    q_rows = [row for row, mode in enumerate(modes) if mode == "Q"]
    d_rows = [row for row, mode in enumerate(modes) if mode == "D"]
    d_digest = {row: digest(texts[row]) for row in d_rows}
    urls_of_group, groups_of_url = collections.defaultdict(set), collections.defaultdict(set)
    for row in d_rows:
        url = group_of_text.get(d_digest[row])
        urls_of_group[groups[row]].add(url)
        groups_of_url[url].add(groups[row])
    by_id = {query["id"]: query for query in queries}
    cap = {key: value for key, value in built["passage_cap"].items() if key != "seconds"}
    figures = collections.OrderedDict([
        ("pool_pieces_by_what_they_become", pool_record["pieces_by_what_they_become"]),
        ("pool_passages_no_training_query_of_their_family_carries", table_record["passages_no_training_query_of_their_family_carries"]),
        ("written_queries_dropped", table_record["written_queries_dropped"]),
        ("builder_arguments", {key: manifest["code"]["args"].get(key) for key in ("max_len", "heldout_queries", "keep_trailing_whitespace")}),
        ("builder_commit", manifest["code"]["git_head"]), ("builder_passage_cap", cap),
        ("builder_dropped", {key: built[key] for key in sorted(built) if key.startswith("dropped_") or key in ("merged_same_passage_within_query", "results_without_url", "queries_over_max_len")}),
        ("query_rows", len(q_rows)), ("passage_rows", len(d_rows)), ("table_queries", len(queries)), ("table_passages", table_record["passages_in_the_table"]),
        ("passage_rows_that_end_in_white_space", sum(1 for row in d_rows if texts[row] != texts[row].rstrip())),
        ("table_passages_that_end_in_white_space", table_record["passages_in_the_table_that_end_in_white_space"]),
        ("builder_groups", len(urls_of_group)), ("table_groups", table_record["groups_in_the_table"]), ("groups_that_are_families", table_record["groups_that_are_families"]),
        ("held_out_query_rows", sum(1 for row in q_rows if splits[row] == "heldout")), ("held_out_passage_rows", sum(1 for row in d_rows if splits[row] == "heldout")),
        ("longest_list_of_results", max((len(results[row]) for row in q_rows), default=0)),
        ("passage_rows_at_the_token_limit", built["passages_at_max_len"]), ("builder_split", manifest["split"]),
    ])
    expected_held_out = min(student_data.HELD_OUT_QUERIES, len(queries))
    asserted = collections.OrderedDict([
        ("the pool's classes add up to its pieces", sum(pool_record["pieces_by_what_they_become"].values()) == pool_record["pieces"]),
        ("the builder ran with the unit's limit, hold-out and white space kept",
         figures["builder_arguments"] == {"max_len": str(student_data.DOCUMENT_TOKEN_LIMIT), "heldout_queries": str(student_data.HELD_OUT_QUERIES), "keep_trailing_whitespace": "True"}),
        ("the builder cut no passage", set(cap) == {"fits"} and cap["fits"] == table_record["results_in_the_table"]),
        ("the builder dropped no query and no result", all(value == 0 for value in figures["builder_dropped"].values())),
        ("the query rows are the table's queries, text for text", len(q_rows) == len(queries) and all(
            query_ids[row] in by_id and by_id[query_ids[row]]["text"] == texts[row] for row in q_rows)),
        ("the passage rows are the table's passages, text for text", len(d_rows) == table_record["passages_in_the_table"] and len(set(d_digest.values())) == len(d_rows)
         and set(d_digest.values()) == set(group_of_text)),
        ("as many passage rows end in white space as passages of the table", figures["passage_rows_that_end_in_white_space"] == figures["table_passages_that_end_in_white_space"]),
        ("every group is one family or one text of several families, and each of those one group",
         all(len(urls) == 1 and None not in urls for urls in urls_of_group.values()) and all(len(found) == 1 for found in groups_of_url.values())
         and len(urls_of_group) == table_record["groups_in_the_table"]),
        ("the held-out queries are those the table named", {query_ids[row] for row in q_rows if splits[row] == "heldout"} == {query["id"] for query in queries if query["held_out"]}
         and figures["held_out_query_rows"] == expected_held_out),
        ("the held-out passages are the held-out queries' sources and no other", {d_digest[row] for row in d_rows if splits[row] == "heldout"} == held_out_sources
         and figures["held_out_passage_rows"] == expected_held_out),
        ("every query's first result is its source", all(d_digest[results[row][0]] == source_text[query_ids[row]] for row in q_rows)),
    ])
    out = {"written_at": utc_now(), "name": arguments.name, "figures": figures, "asserted": asserted, "holds": all(asserted.values())}
    store.write_json(os.path.join(base, "check.json"), out)
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def tables(arguments):
    import pyarrow.parquet
    student = store.require_data_dir(arguments.student_dir)
    corpus = pyarrow.parquet.read_table(os.path.join(student, arguments.name, "corpus", "corpus.parquet"), columns=["id", "mode", "text"])
    ids, modes, texts = corpus.column("id").to_pylist(), corpus.column("mode").to_pylist(), corpus.column("text").to_pylist()
    queries = [row for row, mode in enumerate(modes) if mode == "Q"]
    documents = [row for row, mode in enumerate(modes) if mode == "D"]
    if ids != list(range(len(ids))) or queries != list(range(len(queries))) or documents != list(range(len(queries), len(queries) + len(documents))):
        raise SystemExit("refused: the corpus's ids are not its rows, queries first and passages next")
    directory = os.path.join(student, "runs", arguments.name, "train")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    write_stream(os.path.join(directory, "Q.jsonl"), ({"text": texts[row]} for row in queries))
    write_stream(os.path.join(directory, "D.jsonl"), ({"t": texts[row]} for row in documents))
    print(json.dumps({"rows": len(ids), "Q": len(queries), "D": len(documents), "other": len(ids) - len(queries) - len(documents)}))


def shards(arguments):
    import numpy
    student = store.require_data_dir(arguments.student_dir)
    vectors = os.path.join(student, "runs", arguments.name, "vectors", arguments.model, "train")
    parts = os.path.join(student, arguments.name, "teacher_parts")
    os.makedirs(parts, mode=0o700, exist_ok=True)
    start, width = 0, None
    for number, name in enumerate(("Q", "D")):
        source = os.path.join(vectors, name + ".f16.npy")
        array = numpy.load(source, mmap_mode="r")
        if array.dtype != numpy.float16 or array.ndim != 2 or (width is not None and array.shape[1] != width):
            raise SystemExit("refused: %s is not a table of 2-byte floats of the other's width" % source)
        rows, width = array.shape
        numpy.save(os.path.join(parts, "shard%d.ids.npy" % number), numpy.arange(start, start + rows, dtype=numpy.int64))
        link = os.path.join(parts, "shard%d.emb.npy" % number)
        if os.path.lexists(link):
            os.remove(link)
        os.symlink(source, link)
        store.write_json(os.path.join(parts, "shard%d.progress.json" % number), {"selection_sha": "the harness's embed.py, table train/%s" % name, "n": rows, "dim": width, "done": rows})
        start += rows
    print(json.dumps({"rows": start, "dim": width}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("pool")
    one.add_argument("--data-dir", required=True, help="the benchmark's data directory")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--name", required=True)
    one.add_argument("--model-dir", required=True, help="the start checkpoint: its tokenizer, prompts and placeholder tokens")
    one.add_argument("--sessions", required=True, type=int, help="0: every kept session; N: a seeded draw of N, for a trial")
    two = commands.add_parser("table")
    two.add_argument("--data-dir", required=True)
    two.add_argument("--student-dir", required=True)
    two.add_argument("--name", required=True)
    two.add_argument("--max-results", required=True, type=int, help="the most results a query may carry; a longer list is refused, never cut")
    two.add_argument("--workers", required=True, type=int, help="processes that look for the common strings")
    three = commands.add_parser("check")
    three.add_argument("--student-dir", required=True)
    three.add_argument("--name", required=True)
    four = commands.add_parser("tables")
    four.add_argument("--student-dir", required=True)
    four.add_argument("--name", required=True)
    five = commands.add_parser("shards")
    five.add_argument("--student-dir", required=True)
    five.add_argument("--name", required=True)
    five.add_argument("--model", required=True, help="the name the harness keeps the teacher's vectors under")
    arguments = parser.parse_args()
    {"pool": pool, "table": table, "check": check, "tables": tables, "shards": shards}[arguments.command](arguments)


if __name__ == "__main__":
    main()
