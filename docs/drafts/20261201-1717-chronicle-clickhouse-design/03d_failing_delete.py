#!/usr/bin/env python3
"""Experiment 03d: a delete of the collector that fails, seen and ended by the service's own user (the design's 3.3).

The user holds the engine's five privileges and ALTER DELETE (experiment 03 F). A delete whose condition throws on
the rows of one slot stands for one that the server cannot finish (memory for a set, disk for a rewrite).
  1  what the user's own statement is told, waited for and not waited for;
  2  whether a later delete of the user ends while the failed one is queued;
  3  whether the user can read system.mutations, and end the failed delete (KILL MUTATION);
  4  the same with SELECT ON system.mutations granted, and what else that grant shows the user.
"""
import sys, time, uuid
import lab

sys.stdout.reconfigure(line_buffering=True)
admin = lab.Conn(timeout=120)
print(f'server {admin.ok("default", "SELECT version()").text().strip()} load {lab.load()}')
db = lab.fresh_database(admin, 'ponygirls_cd_m_')
other = lab.fresh_database(admin, 'ponygirls_cd_o_')
for name in (db, other): lab.create_engine_tables(admin, name)
for name in (db, other):
    writer, stamp = lab.register(admin, name), lab.now(admin, name)
    for slot in range(1, 11):
        lab.bulk(admin, name, writer, slot, slot - 1, stamp, [dict(kind='row', key=f'k{slot}-{n}', body='b') for n in range(5)])
user = 'cd_' + uuid.uuid4().hex[:10]
created = admin.run('default', f"CREATE USER {user} IDENTIFIED WITH no_password HOST LOCAL")
assert created.acknowledged(), created.text()[:300]
GRANTS = f"CREATE TABLE ON {db}.*, INSERT ON {db}.*, SELECT ON {db}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree, ALTER DELETE ON {db}.*"
admin.ok('default', f"GRANT {GRANTS} TO {user} WITH REPLACE OPTION")


def as_user(text, settings=(), seconds=20):
    try:
        answer = lab.Conn(timeout=seconds + 5).run(db, text, settings=list(settings), user=user, seconds=seconds)
    except lab.Lost as lost:
        return f'no answer within {seconds + 5} s ({lost})'
    return answer.told() + ('' if answer.acknowledged() else ': ' + ' '.join(answer.text().split())[:260]) + (' ' + answer.text().strip()[:200] if answer.acknowledged() and answer.text().strip() else '')
def mutations(database):
    return admin.ok('default', f"SELECT mutation_id, is_done, is_killed, substring(latest_fail_reason, 1, 90) AS reason FROM system.mutations WHERE database = '{database}' ORDER BY mutation_id FORMAT JSONEachRow").rows()
def rows(slot): return int(admin.ok(db, f"SELECT count() AS n FROM control WHERE seq = {slot} FORMAT JSONEachRow").one()['n'])

FAILS = "ALTER TABLE control DELETE WHERE seq = 3 AND throwIf(key = 'k3-0', 'this delete cannot be finished') = 0"
print('\n1. the user\'s delete that cannot be finished')
print(f'  waited for (mutations_sync = 2): {as_user(FAILS, [("mutations_sync", "2")])}')
print(f'  the server\'s list (read by the administrator): {mutations(db)}; rows of slot 3: {rows(3)}')
print('\n2. a later delete of the user, of another slot')
print(f'  waited for, 20 s at the most: {as_user("ALTER TABLE control DELETE WHERE seq = 5", [("mutations_sync", "2")], seconds=20)}')
print(f'  rows of slot 5: {rows(5)} (6 before); the server\'s list: {mutations(db)}')
print('\n3. what the user can see and do with ALTER DELETE alone')
print(f'  SELECT from system.mutations: {as_user(f"SELECT count() FROM system.mutations WHERE database = {chr(39)}{db}{chr(39)} FORMAT JSONEachRow")}')
print(f'  KILL MUTATION of its table: {as_user(f"KILL MUTATION WHERE database = {chr(39)}{db}{chr(39)} AND table = {chr(39)}control{chr(39)} AND NOT is_done")}')
time.sleep(2)
print(f'  afterwards: the server\'s list {mutations(db)}; rows of slot 3: {rows(3)}, of slot 5: {rows(5)}')
print('\n4. with SELECT ON system.mutations granted as well')
admin.ok(other, "ALTER TABLE control DELETE WHERE seq = 2 AND throwIf(key = 'k2-0', 'another service, another delete') = 0", settings=[('mutations_sync', '0')])
admin.ok(db, FAILS, settings=[('mutations_sync', '0')])
time.sleep(2)
admin.ok('default', f"GRANT {GRANTS}, SELECT ON system.mutations TO {user} WITH REPLACE OPTION")
print(f'  the user reads system.mutations: {as_user("SELECT database = currentDatabase() AS own, count() AS mutations, countIf(NOT is_done) AS unfinished FROM system.mutations GROUP BY own ORDER BY own FORMAT JSONEachRow")}')
print(f'  (the administrator sees, of the other database: {mutations(other)})')
print(f'  KILL MUTATION of its table: {as_user(f"KILL MUTATION WHERE database = {chr(39)}{db}{chr(39)} AND table = {chr(39)}control{chr(39)} AND NOT is_done")}')
print(f'  KILL MUTATION of the other database\'s table: {as_user(f"KILL MUTATION WHERE database = {chr(39)}{other}{chr(39)} AND table = {chr(39)}control{chr(39)} AND NOT is_done")}')
time.sleep(2)
print(f'  afterwards: its own list {mutations(db)}; the other database\'s {mutations(other)}')
print(f'  a delete of the user after that, waited for: {as_user("ALTER TABLE control DELETE WHERE seq = 6", [("mutations_sync", "2")])}; rows of slot 6: {rows(6)}')
admin.run('default', f'DROP USER IF EXISTS {user}')
for name in (db, other): lab.drop_database(admin, name)
print(f'load at the end {lab.load()}')
