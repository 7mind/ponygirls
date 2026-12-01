#!/usr/bin/env python3
"""Experiment 03b: the server killed (SIGKILL) while a collector's ALTER DELETE runs, several times at other moments;
and, should a start fail, why (the lines of the server's own log that say so).

Each round: the log of experiment 03 (1 000 000 versions, floor 30), the first delete of the rule (the superseded
versions, lab.collection_rules) sent without waiting, a kill after a delay, a start. Then: the state at every head
from the floor on is what it was; the mutation ends by itself or is sent again; then the second delete (the tombstones
left alone); rows that are left are those the rule leaves.

Usage: 03b_kill_during_delete.py [rounds, default 5]
"""
import glob, os, random, re, sys, time
import lab

sys.stdout.reconfigure(line_buffering=True)
ROUNDS = int(sys.argv[1]) if len(sys.argv) > 1 else 5
random.seed(33)
admin = lab.Conn(timeout=600)
print(f'server {admin.ok("default", "SELECT version()").text().strip()} load {lab.load()}')
KEYS, SLOTS, FLOOR = 100000, 40, 30
ROOT = os.environ['PONYGIRLS_OWNED_CLICKHOUSE_ROOT']


def one(db, text, **kw): return admin.ok(db, text + ' FORMAT JSONEachRow', **kw).one()
STATE = ("SELECT count() AS keys, sum(cityHash64(kind, key, newest.1)) AS hash FROM (SELECT kind, key, argMax((body, deleted), seq) AS newest FROM control "
         "WHERE kind != 'commit' AND seq <= {head:UInt64} GROUP BY kind, key) WHERE newest.2 = 0")
SURVIVORS = f"SELECT kind, key, max(seq) FROM control WHERE kind != 'commit' AND seq <= {FLOOR} GROUP BY kind, key HAVING argMax(deleted, seq) = 0"
GARBAGE = f"kind != 'commit' AND seq <= {FLOOR} AND (kind, key, seq) NOT IN ({SURVIVORS})"   # for counting only
SUPERSEDED, LONE = lab.collection_rules(FLOOR)
def states(db): return {head: tuple(one(db, STATE, parameters=[('head', str(head))]).values()) for head in list(range(FLOOR, SLOTS + 1, 2))}
def visible(db): return int(one(db, 'SELECT count() AS n FROM control')['n'])


def why_not_started():
    """The server's own words: its error log's lines of the last start that are errors, without stack frames."""
    lines = []
    for path in glob.glob(os.path.join(ROOT, '**', 'server.err.log'), recursive=True) + glob.glob(os.path.join(ROOT, '**', 'server.log'), recursive=True):
        with open(path, errors='replace') as log: text = log.read()[-200000:]
        lines += [line[:700] for line in text.splitlines() if re.search(r'<(Error|Fatal|Critical)>', line)][-12:]
    return lines


for round_ in range(1, ROUNDS + 1):
    db = lab.fresh_database(admin, f'ponygirls_cd_k{round_}_')
    lab.create_engine_tables(admin, db)
    writer, stamp = lab.register(admin, db), lab.now(admin, db)
    for slot in range(1, SLOTS + 1):
        chosen = random.sample(range(KEYS), KEYS // 4)
        lab.bulk(admin, db, writer, slot, slot - 1, stamp, [dict(kind='row', key=f'k{key:06d}', body=f'v{slot}-' + 'b' * 120, n1=slot, deleted=(1 if random.random() < 0.05 else 0)) for key in chosen])
    before, total = states(db), visible(db)
    garbage = int(one(db, "SELECT count() AS n FROM control WHERE " + GARBAGE)['n'])
    superseded = int(one(db, "SELECT count() AS n FROM control WHERE " + SUPERSEDED)['n'])
    admin.ok(db, "ALTER TABLE control DELETE WHERE " + SUPERSEDED, settings=[('mutations_sync', '0')])
    delay = random.uniform(0.0, 0.6); time.sleep(delay)
    lab.restart()
    admin.close()
    left, middle = visible(db), states(db)
    same = all(before[h] == middle[h] for h in before)
    deadline = time.time() + 60
    while time.time() < deadline and visible(db) != total - superseded: time.sleep(0.5)
    ended_alone = visible(db) == total - superseded
    if not ended_alone: admin.ok(db, "ALTER TABLE control DELETE WHERE " + SUPERSEDED, settings=[('mutations_sync', '2')], seconds=300)
    admin.ok(db, "ALTER TABLE control DELETE WHERE " + LONE, settings=[('mutations_sync', '2')], seconds=300)
    final = states(db)
    print(f'round {round_}: kill {delay * 1000:.0f} ms after the first delete was sent; after the restart {left} of {total} rows visible (superseded {superseded}, garbage {garbage}), '
          f'states from the floor on as before: {same}; the delete {"ended by itself" if ended_alone else "was sent again"}; after the second delete {visible(db)} rows, states as before: {all(before[h] == final[h] for h in before)}')
    assert same and all(before[h] == final[h] for h in before) and visible(db) == total - garbage
    lab.drop_database(admin, db)
print(f'load at the end {lab.load()}')
