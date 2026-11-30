#!/usr/bin/env python3
"""Question: what does it cost to make a staged table as durable as `control` (fsync_after_insert, fsync_part_directory)?

The design's section 5.1 gave staged tables only a deduplication window. A durable `control` row must not name staged
rows that a power loss could take, so the implementation gives them the two settings (design, "Corrections from the
implementation"). This measures one staged INSERT, each under a token of its own, with and without them: two tables of
each shape that differ in nothing else, the statements alternating between them so that the host's load falls on both.

Shapes: the 3 chunks of a Haystack item (experiment 16), 1 chunk, and an `accept` batch of 64 vectors of 1024 dimensions,
each with one thread per statement (as experiment 16 sent every statement, design 2.7) and with the threads the server
derives from its cores.
Unlike experiments 01 to 18 it takes its server from the fixture of the implementation, which owns one either way:
  python3 nix/tests/with-owned-clickhouse.py python3 docs/drafts/20261130-1730-clickhouse-storage-design/19_staged_fsync.py
  python3 nix/tests/with-owned-clickhouse.py --docker python3 docs/drafts/20261130-1730-clickhouse-storage-design/19_staged_fsync.py
"""
import http.client, json, os, random, statistics, time, urllib.parse

url = urllib.parse.urlparse(os.environ["CLICKHOUSE_TEST_URL"])
headers = {"X-ClickHouse-User": os.environ["CLICKHOUSE_TEST_USER"]}
if os.environ.get("CLICKHOUSE_TEST_PASSWORD_FILE"):
    headers["X-ClickHouse-Key"] = open(os.environ["CLICKHOUSE_TEST_PASSWORD_FILE"]).read().strip()   # the fixture's throwaway password
connection = http.client.HTTPConnection(url.hostname, url.port, timeout=120)

def request(sql, data=None, **settings):
    params = {key: str(value) for key, value in settings.items()}
    body = sql.encode() if data is None else data.encode()
    if data is not None: params["query"] = sql
    connection.request("POST", "/?" + urllib.parse.urlencode(params), body=body, headers=headers)
    answer = connection.getresponse()
    text = answer.read().decode()
    if answer.status != 200: raise RuntimeError(f"HTTP {answer.status}: {text[:300]}")
    return text

DURABLE = ", fsync_after_insert = 1, fsync_part_directory = 1"
CHUNKS = """CREATE TABLE {name}(namespace String, source String, stage String, ordinal UInt32, chunk_id String, body String, provenance String,
  INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body)))
  ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) SETTINGS non_replicated_deduplication_window = 10000{durable}"""
VECTORS = """CREATE TABLE {name}(namespace String, source String, stage String, ordinal UInt32, digest String, embedding Array(Float32),
  CONSTRAINT dimension CHECK length(embedding) = 1024)
  ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) SETTINGS non_replicated_deduplication_window = 10000{durable}"""
rnd = random.Random(19)
WORDS = [f"word{n}" for n in range(2000)]
def chunks(count, stage):
    return "".join(json.dumps(dict(namespace="ns", source="s", stage=stage, ordinal=n, chunk_id=f"c{n}", body=" ".join(rnd.choices(WORDS, k=120)), provenance="p")) + "\n" for n in range(count))
def vectors(count, stage):
    return "".join(json.dumps(dict(namespace="ns", source="s", stage=stage, ordinal=n, digest=f"d{n}", embedding=[round(rnd.uniform(-1, 1), 6) for _ in range(1024)])) + "\n" for n in range(count))

ONE = dict(max_threads=1, max_insert_threads=1)     # what experiment 16 sent with every statement (design 2.7)
def measure(label, ddl, rows, statements, threads):
    suffix = "one" if threads else "derived"
    names = {"as section 5.1 had it": f"{label}_plain_{suffix}", "durable as control": f"{label}_durable_{suffix}"}
    for kind, name in names.items():
        request(ddl.format(name=name, durable=DURABLE if "durable" in kind else ""))
    taken = {kind: [] for kind in names}
    size = 0
    for n in range(statements):
        body = rows(f"stage-{n}")
        size = len(body)
        for kind, name in names.items():          # the same rows to both, one right after the other
            started = time.perf_counter()
            request(f"INSERT INTO {name} FORMAT JSONEachRow", body, async_insert=0, insert_deduplicate=1, insert_deduplication_token=f"stage-{n}/1", **threads)
            taken[kind].append((time.perf_counter() - started) * 1000)
    print(f"{label}, {'one thread per statement' if threads else 'threads derived from the cores'}: {statements} INSERTs of {size // 1024} KiB each into either table")
    for kind, times in taken.items():
        ordered = sorted(times)
        print(f"  {kind:22} ms mean / p50 / p95 / p99: {statistics.mean(times):6.1f} / {statistics.median(times):6.1f} / {ordered[int(len(ordered) * .95)]:6.1f} / {ordered[int(len(ordered) * .99)]:6.1f}")
    plain, durable = (statistics.median(taken[kind]) for kind in names)
    print(f"  the two settings cost {durable - plain:.1f} ms per INSERT at the median")
    for name in names.values():
        parts = json.loads(request(f"SELECT count() AS parts, sum(rows) AS rows FROM system.parts WHERE database = currentDatabase() AND table = '{name}' AND active FORMAT JSONEachRow"))
        assert int(parts["rows"]) > 0, name

print("19 staged INSERTs with and without fsync; server", request("SELECT version()").strip(), "; load average", os.getloadavg()[0])
request("CREATE DATABASE IF NOT EXISTS staged_fsync")
connection.close()
connection = http.client.HTTPConnection(url.hostname, url.port, timeout=120)
_request = request
def request(sql, data=None, **settings): return _request(sql, data, database="staged_fsync", **settings)
for threads in (ONE, {}):
    measure("chunks_3", CHUNKS, lambda stage: chunks(3, stage), 300, threads)
    measure("chunks_1", CHUNKS, lambda stage: chunks(1, stage), 300, threads)
    measure("vectors_64x1024", VECTORS, lambda stage: vectors(64, stage), 100, threads)
