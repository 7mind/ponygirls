#!/usr/bin/env python3
"""Drives the scratch PostgreSQL of the index benchmark (unit B2): one command a step.

    start      creates the cluster <data-dir>/pg/ if there is none and starts the server: socket under
               /run/user/<uid>/, no TCP, fsync off (the cluster is rebuilt from files), no autovacuum, and no
               checkpoint within a run (the data directory's file system writes a block in about 2 ms; a checkpoint
               of the whole cluster would write for an hour beside the timed queries)
    load       creates the database of a prepared set (<data-dir>/index/<name>/), loads pieces, queries and
               reference from the COPY files, and checks the row count and two sums against checks.json
    build      builds the three HNSW indexes with production's statement form, one after the other; records the
               wall time and the size of each
    prewarm    reads every relation of the database into shared buffers
    answers    asks every query through every slot (and the exact reference) with a candidate window; writes
               answers-<window>.jsonl; --indexes-off asks the baseline's statement with index scans disabled;
               --ef-search N asks with another hnsw.ef_search than production's (a diagnostic, its own file)
    rounds     runs rounds of EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) of every query through every slot, the slots'
               order rotated by round, one client; writes rounds-<label>.jsonl with times, buffers and load averages
    sizes      builds the three one-column tables of the stored forms and records their sizes and storage modes
    stop       stops the server at once, without a checkpoint: the cluster is not started again, only removed
    destroy    removes <data-dir>/pg/ (the server must be stopped)

Nothing but vectors, row numbers and session places enters the database. Nothing may walk <data-dir>/pg/ while the
server runs (the file system can return a fresh file empty under a concurrent walk); this script never lists it.
"""

import argparse
import json
import os
import shutil
import subprocess
import sys
import time

import index_rules
import store

SHARED_BUFFERS = "24GB"
MAINTENANCE_MEMORY = "16GB"
# Workers of an index build beside its leader. The table says so itself (parallel_workers): the planner counts the
# table's own pages, and the vectors are stored out of line, so it would give a table of this size none or few.
BUILD_WORKERS = 4
SETTINGS = """
listen_addresses = ''
unix_socket_directories = '%(socket)s'
shared_buffers = %(shared_buffers)s
huge_pages = off
fsync = off
synchronous_commit = off
full_page_writes = off
wal_level = minimal
max_wal_senders = 0
max_wal_size = 256GB
checkpoint_timeout = 1d
autovacuum = off
maintenance_work_mem = %(maintenance_memory)s
max_parallel_maintenance_workers = %(build_workers)d
"""
OPERAND = ":'v'::vector"
RELATIVE_TOLERANCE = 1e-9


class Server:
    def __init__(self, data, postgres_home):
        self.data = data
        self.cluster = os.path.join(data, "pg")
        self.bin = os.path.join(postgres_home, "bin")
        self.socket = "/run/user/%d/pg-bench" % os.getuid()
        self.log = os.path.join(data, "logs", "index-postgres.log")

    def run(self, program, *arguments):
        return subprocess.run([os.path.join(self.bin, program), *arguments], stdin=subprocess.DEVNULL, capture_output=True, text=True)

    def psql(self, database, script):
        """The output of a psql script (unaligned, tuples only); any error of a statement ends the run."""
        done = subprocess.run([os.path.join(self.bin, "psql"), "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1", "-h", self.socket, "-U", "bench", "-d", database, "-f", "-"],
                              input=script, capture_output=True, text=True)
        if done.returncode != 0:
            raise SystemExit("psql failed: %s" % done.stderr.strip()[-600:])
        return done.stdout

    def value(self, database, statement):
        return self.psql(database, statement + ";\n").strip()


def start(server):
    os.makedirs(server.socket, mode=0o700, exist_ok=True)
    if not os.path.exists(os.path.join(server.cluster, "PG_VERSION")):
        done = server.run("initdb", "-D", server.cluster, "--auth=trust", "--encoding=UTF8", "--locale=C", "--username=bench")
        if done.returncode != 0:
            raise SystemExit("initdb failed: %s" % done.stderr[-600:])
        with open(os.path.join(server.cluster, "postgresql.conf"), "a", encoding="ascii") as handle:
            handle.write(SETTINGS % {"socket": server.socket, "shared_buffers": SHARED_BUFFERS, "maintenance_memory": MAINTENANCE_MEMORY, "build_workers": BUILD_WORKERS})
    done = subprocess.run([os.path.join(server.bin, "pg_ctl"), "-D", server.cluster, "-l", server.log, "-w", "-t", "600", "start"],
                          stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
    if done.returncode != 0:
        raise SystemExit("the server did not start: %s" % done.stderr[-600:])
    print(json.dumps({"server": server.value("postgres", "SHOW server_version"), "shared_buffers": server.value("postgres", "SHOW shared_buffers"),
                      "listen_addresses": server.value("postgres", "SHOW listen_addresses")}))


def stop(server):
    done = server.run("pg_ctl", "-D", server.cluster, "-w", "-t", "600", "-m", "immediate", "stop")
    if done.returncode != 0:
        raise SystemExit("the server did not stop: %s" % done.stderr[-600:])
    print("stopped")


def destroy(server):
    if server.run("pg_ctl", "-D", server.cluster, "status").returncode == 0:
        raise SystemExit("refused: the server runs")
    shutil.rmtree(server.cluster)
    shutil.rmtree(server.socket, ignore_errors=True)
    print("removed")


def load(server, directory, database):
    checks = store.read_json(os.path.join(directory, "checks.json"))
    server.psql("postgres", "CREATE DATABASE %s;\n" % database)
    server.psql(database, """
CREATE EXTENSION vector;
CREATE EXTENSION pg_prewarm;
CREATE TABLE pieces(id bigint, session integer, embedding vector(%(width)d)) WITH (parallel_workers = %(workers)d);
CREATE TABLE queries(qid integer, embedding vector(%(width)d));
CREATE TABLE reference(qid integer, id bigint);
COPY pieces FROM '%(directory)s/pieces.copy' (FORMAT binary);
COPY queries FROM '%(directory)s/queries.copy' (FORMAT binary);
COPY reference FROM '%(directory)s/reference.copy' (FORMAT binary);
CREATE UNIQUE INDEX pieces_id ON pieces(id);
CREATE UNIQUE INDEX queries_qid ON queries(qid);
CREATE INDEX reference_qid ON reference(qid);
VACUUM (FREEZE, ANALYZE);
""" % {"width": index_rules.STORED_WIDTH, "directory": directory, "workers": BUILD_WORKERS})
    rows, norms, firsts, sessions = server.value(database, "SELECT count(*), sum(vector_norm(embedding)), sum(vector_norm(subvector(embedding,1,1))), "
                                                           "count(DISTINCT session) FROM pieces").split("|")
    loaded = {"pieces": int(rows), "sum_of_norms": float(norms), "sum_of_absolute_first_components": float(firsts), "sessions": int(sessions),
              "queries": int(server.value(database, "SELECT count(*) FROM queries")), "reference_rows": int(server.value(database, "SELECT count(*) FROM reference")),
              "version": server.value(database, "SELECT extversion FROM pg_extension WHERE extname = 'vector'")}
    for name in ("pieces", "queries", "reference_rows", "sessions"):
        if loaded[name] != checks[name]:
            raise SystemExit("the database holds %s %d, the file %d" % (name, loaded[name], checks[name]))
    for name in ("sum_of_norms", "sum_of_absolute_first_components"):
        if abs(loaded[name] - checks[name]) > RELATIVE_TOLERANCE * abs(checks[name]):
            raise SystemExit("the database's %s is %r, the file's %r" % (name, loaded[name], checks[name]))
    store.write_json(os.path.join(directory, "loaded.json"), loaded)
    print(json.dumps(loaded))


def build(server, directory, database):
    record = {"workers": BUILD_WORKERS, "maintenance_work_mem": MAINTENANCE_MEMORY, "indexes": {}}
    for arm in index_rules.ARMS:
        started = time.monotonic()
        server.psql(database, index_rules.index_statement(arm) + ";\n")
        seconds = time.monotonic() - started
        record["indexes"][arm] = {"statement": index_rules.index_statement(arm), "build_seconds": round(seconds, 1), "load_average": os.getloadavg()[0],
                                  "bytes": int(server.value(database, "SELECT pg_relation_size('pieces_%s')" % arm))}
        print(json.dumps({arm: record["indexes"][arm]}), flush=True)
    server.psql(database, "VACUUM (ANALYZE) pieces;\n")
    record["table_bytes"] = int(server.value(database, "SELECT pg_total_relation_size('pieces') - pg_indexes_size('pieces')"))
    store.write_json(os.path.join(directory, "build.json"), record)


def prewarm(server, database):
    out = server.psql(database, "SELECT c.relname, pg_prewarm(c.oid::regclass) FROM pg_class c WHERE c.relkind IN ('r','i','t') AND "
                                "(c.relname IN ('pieces','queries','reference') OR c.relname LIKE 'pieces\\_%' OR c.relname IN ('queries_qid','reference_qid') OR "
                                "c.oid IN (SELECT reltoastrelid FROM pg_class WHERE relname = 'pieces') OR "
                                "c.oid IN (SELECT indexrelid FROM pg_index WHERE indrelid IN (SELECT reltoastrelid FROM pg_class WHERE relname = 'pieces')));\n")
    blocks = {line.split("|")[0]: int(line.split("|")[1]) for line in out.splitlines()}
    print(json.dumps({"relations": len(blocks), "blocks": sum(blocks.values())}))


def marked(output):
    """The parts of a psql output between `@@ key` marker lines: [(key words, text)]."""
    parts = []
    for line in output.splitlines():
        if line.startswith("@@ "):
            parts.append((line.split()[1:], []))
        elif parts:
            parts[-1][1].append(line)
    return [(key, "\n".join(lines)) for key, lines in parts]


def session_settings(indexes_off, ef_search):
    """Production's settings; `ef_search` (not None) replaces production's value, for the diagnostic outside the method."""
    settings = index_rules.SETTINGS + (("SET enable_indexscan = off", "SET enable_bitmapscan = off") if indexes_off else ())
    return "".join(setting + ";\n" for setting in settings) + ("SET hnsw.ef_search = %d;\n" % ef_search if ef_search is not None else "")


def answers(server, directory, database, window, indexes_off, ef_search):
    queries = int(server.value(database, "SELECT count(*) FROM queries"))
    slots = [(index_rules.BASELINE, "a")] if indexes_off else list(index_rules.SLOTS)
    script = [session_settings(indexes_off, ef_search)]
    for qid in range(queries):
        script.append("SELECT embedding::text AS v FROM queries WHERE qid = %d \\gset\n\\set qid %d\n\\echo @@ %d reference\n%s;\n"
                      % (qid, qid, qid, index_rules.reference_statement(OPERAND)))
        for arm, slot in slots:
            script.append("\\echo @@ %d %s/%s\n%s;\n" % (qid, arm, slot, index_rules.statement(arm, OPERAND, window)))
    lines = {}
    for (qid, name), text in marked(server.psql(database, "".join(script))):
        line = lines.setdefault(int(qid), {"qid": int(qid)})
        if name == "reference":
            line["reference"] = index_rules.parse_array(text)
        else:
            count, pieces, sessions = text.split("|")
            line[name] = {"candidates": int(count), "pieces": index_rules.parse_array(pieces), "sessions": index_rules.parse_array(sessions)}
    path = os.path.join(directory, "answers-%d%s%s.jsonl" % (window, "-indexes-off" if indexes_off else "", "-ef-search-%d" % ef_search if ef_search is not None else ""))
    store.write_lines(path, [lines[qid] for qid in sorted(lines)])
    print(json.dumps({"queries": len(lines), "window": window, "indexes_off": indexes_off}))


def rounds(server, directory, database, window, count, label):
    """`count` rounds; the first is the warm-up when the label's rounds are timed (the measure leaves round 0 out)."""
    queries = int(server.value(database, "SELECT count(*) FROM queries"))
    path = os.path.join(directory, "rounds-%s.jsonl" % label)
    earlier, state = store.open_appended(path)
    with state:
        for number in range(len(earlier), count):
            order = index_rules.slot_order(number)
            script = [session_settings(False, None)]
            for qid in range(queries):
                script.append("SELECT embedding::text AS v FROM queries WHERE qid = %d \\gset\n" % qid)
                for arm, slot in order:
                    script.append("\\echo @@ %d %s/%s\nEXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON) %s;\n" % (qid, arm, slot, index_rules.statement(arm, OPERAND, window)))
            load_before, started = os.getloadavg()[0], time.monotonic()
            figures = {}
            for (qid, name), text in marked(server.psql(database, "".join(script))):
                figures.setdefault(name, {})[int(qid)] = index_rules.plan_figures(text)
            line = {"round": number, "window": window, "order": ["%s/%s" % slot for slot in order], "load_average_before": load_before,
                    "load_average_after": os.getloadavg()[0], "seconds": round(time.monotonic() - started, 1),
                    "slots": {name: [of_slot[qid] for qid in range(queries)] for name, of_slot in figures.items()}}
            state.write(json.dumps(line) + "\n")
            state.flush()
            os.fsync(state.fileno())
            print(json.dumps({key: line[key] for key in ("round", "order", "load_average_before", "load_average_after", "seconds")}), flush=True)


def sizes(server, directory, database):
    forms = {"vector(768)": "embedding", "halfvec(768)": "embedding::halfvec(768)", "halfvec(256)": "subvector(embedding,1,256)::halfvec(256)"}
    record = {}
    for number, (form, expression) in enumerate(forms.items()):
        table = "form_%d" % number
        server.psql(database, "CREATE TABLE %s AS SELECT %s AS embedding FROM pieces;\nVACUUM (FREEZE, ANALYZE) %s;\n" % (table, expression, table))
        total, heap, toast, storage, rows = server.value(database, "SELECT pg_total_relation_size('%s'), pg_relation_size('%s'), "
                                                                   "CASE WHEN c.reltoastrelid = 0 THEN 0 ELSE pg_total_relation_size(c.reltoastrelid) END, a.attstorage, "
                                                                   "(SELECT count(*) FROM %s) FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'embedding' "
                                                                   "WHERE c.relname = '%s'" % (table, table, table, table)).split("|")
        record[form] = {"rows": int(rows), "total_bytes": int(total), "heap_bytes": int(heap), "toast_bytes_with_its_index": int(toast), "attstorage": storage}
        server.psql(database, "DROP TABLE %s;\n" % table)
        print(json.dumps({form: record[form]}), flush=True)
    store.write_json(os.path.join(directory, "sizes.json"), record)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("command", choices=["start", "load", "build", "prewarm", "answers", "rounds", "sizes", "stop", "destroy"])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--postgres-home", required=True, help="POSTGRES_HOME of the repository's dev shell (PostgreSQL with pgvector)")
    parser.add_argument("--name", help="the prepared set under <data-dir>/index/")
    parser.add_argument("--window", type=int, help="the candidate window (production: %d)" % index_rules.WINDOW)
    parser.add_argument("--rounds", type=int)
    parser.add_argument("--label")
    parser.add_argument("--indexes-off", action="store_true")
    parser.add_argument("--ef-search", type=int, help="answers only: another hnsw.ef_search than production's (a diagnostic outside the method)")
    arguments = parser.parse_args()
    data = store.require_data_dir(arguments.data_dir)
    server = Server(data, arguments.postgres_home)
    if arguments.command in ("start", "stop", "destroy"):
        {"start": start, "stop": stop, "destroy": destroy}[arguments.command](server)
        return
    if not arguments.name or not arguments.name.isalnum():
        sys.exit("--name: the prepared set")
    directory, database = os.path.join(data, "index", arguments.name), "bench_" + arguments.name
    if arguments.command == "load":
        load(server, directory, database)
    elif arguments.command == "build":
        build(server, directory, database)
    elif arguments.command == "prewarm":
        prewarm(server, database)
    elif arguments.command == "sizes":
        sizes(server, directory, database)
    elif arguments.command == "answers":
        if arguments.window is None:
            sys.exit("--window is required")
        answers(server, directory, database, arguments.window, arguments.indexes_off, arguments.ef_search)
    else:
        if arguments.window is None or arguments.rounds is None or not arguments.label:
            sys.exit("--window, --rounds and --label are required")
        rounds(server, directory, database, arguments.window, arguments.rounds, arguments.label)


if __name__ == "__main__":
    main()
