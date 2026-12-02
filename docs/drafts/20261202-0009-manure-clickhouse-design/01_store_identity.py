"""Experiment 01 of docs/drafts/20261202-0009-manure-clickhouse-design.md (not production code).

What a ClickHouse store can say about itself and about other clients, for Manure's root ports (the engine design's P6):
A. the name and the number a database has for itself, as the service's restricted user reads them;
B. whether that number stays through a restart of the server and differs for a database created apart under the same name;
C. what the restricted user can see of other clients (running statements, the writers' registrations);
D. a store epoch as a fourth CHECK of a control-shaped table (the engine design's P6 names it "not tried");
E. the binding as a row that every unit reads: a writer that read it before a change is refused by its slot (I6), one that
   opens after it reads the new one.

Run from the repository root inside `nix develop .#chronicle`:
  python3 nix/tests/with-owned-clickhouse.py --child-timeout-seconds=600 \
    python3 docs/drafts/20261202-0009-manure-clickhouse-design/01_store_identity.py
The helpers are those of the Chronicle design's experiments (lab.py), reused as they are.
"""
import os
import sys
import uuid

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '20261201-1717-chronicle-clickhouse-design'))
import lab  # noqa: E402

admin = lab.Conn()
version = admin.ok('default', 'SELECT version() AS v FORMAT JSONEachRow').one()['v']
print(f'server {version} load {lab.load()}')


def told(answer):
    return 'passes: ' + answer.text().strip()[:300] if answer.acknowledged() else f'refused {answer.told()} {answer.text().strip()[:120]}'


# -- A: identity -----------------------------------------------------------------------------------------------------
print('\nA. the name and number of a database, as the restricted user reads them')
db = lab.fresh_database(admin, 'ponygirls_md_a_')
other = lab.fresh_database(admin, 'ponygirls_md_o_')
lab.create_engine_tables(admin, db)
user = 'md_' + uuid.uuid4().hex[:10]
created = admin.run('default', f"CREATE USER {user} IDENTIFIED WITH no_password HOST LOCAL")
restricted = created.acknowledged()
if not restricted:
    print(f'  the administrator of this server may not create users ({created.told()}): parts A and C as the administrator only')
else:
    admin.ok('default', f"GRANT CREATE TABLE ON {db}.*, INSERT ON {db}.*, SELECT ON {db}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO {user} WITH REPLACE OPTION")
who = user if restricted else None
print('  as the administrator:', told(admin.run(db, f"SELECT name, engine, toString(uuid) AS uuid FROM system.databases WHERE name IN ('{db}', '{other}') ORDER BY name FORMAT JSONEachRow")))
for label, text in [
        ('system.databases, its own row', "SELECT name, engine, toString(uuid) AS uuid FROM system.databases WHERE name = currentDatabase() FORMAT JSONEachRow"),
        ('system.databases, every row it is shown', "SELECT groupArray(name) AS names FROM system.databases FORMAT JSONEachRow"),
        ('the uuid of control in system.tables', "SELECT name, toString(uuid) AS uuid FROM system.tables WHERE database = currentDatabase() AND name = 'control' FORMAT JSONEachRow"),
        ('serverUUID()', "SELECT toString(serverUUID()) AS server FORMAT JSONEachRow"),
]:
    print(f'  as the restricted user, {label}:', told(lab.Conn().run(db, text, user=who)))
first = admin.ok(db, "SELECT toString(uuid) AS uuid FROM system.databases WHERE name = currentDatabase() FORMAT JSONEachRow").one()['uuid']

# -- B: stability ----------------------------------------------------------------------------------------------------
print('\nB. the number through a restart, and of a database created apart under the same name')
lab.restart()
admin = lab.Conn()
after = admin.ok(db, "SELECT toString(uuid) AS uuid FROM system.databases WHERE name = currentDatabase() FORMAT JSONEachRow").one()['uuid']
print(f'  before the kill {first}, after the start {after}: {"the same" if first == after else "ANOTHER"}')
admin.ok('default', f'DROP DATABASE {db} SYNC')
admin.ok('default', f'CREATE DATABASE {db}')
again = admin.ok(db, "SELECT toString(uuid) AS uuid FROM system.databases WHERE name = currentDatabase() FORMAT JSONEachRow").one()['uuid']
print(f'  dropped and created under the same name: {again}: {"another" if again != first else "THE SAME"}')
lab.create_engine_tables(admin, db)

# -- C: other clients ------------------------------------------------------------------------------------------------
print('\nC. what the restricted user sees of other clients')
session = lab.register(admin, db)
for label, text in [
        ('system.processes', "SELECT count() AS statements FROM system.processes FORMAT JSONEachRow"),
        ('system.query_log', "SELECT count() AS statements FROM system.query_log FORMAT JSONEachRow"),
        ('system.session_log', "SELECT count() AS sessions FROM system.session_log FORMAT JSONEachRow"),
        ('the registrations of writers (incarnation), which are those since the server started', "SELECT count() AS registered FROM incarnation FORMAT JSONEachRow"),
        ('whether one writer is registered (joinGet)', f"SELECT joinGet('{db}.incarnation', 'ok', '{session}') AS ok FORMAT JSONEachRow"),
]:
    print(f'  {label}:', told(lab.Conn().run(db, text, user=who)))

# -- D: a store epoch as a CHECK -------------------------------------------------------------------------------------
print('\nD. a store epoch as a fourth CHECK (a persistent Join table that a later row replaces)')
admin.ok(db, "CREATE TABLE epoch(one UInt8, value UInt64) ENGINE = Join(ANY, LEFT, one) SETTINGS join_any_take_last_row = 1")
admin.ok(db, f"""CREATE TABLE fenced(seq UInt64, kind String, key String, epoch UInt64,
  CONSTRAINT current CHECK joinGet('{db}.epoch', 'value', toUInt8(1)) = epoch) ENGINE = MergeTree ORDER BY (kind, key, seq)""")
insert = 'INSERT INTO fenced FORMAT JSONEachRow'
print('  before any epoch row, a block that names epoch 0:', told(admin.run(db, insert, rows=lab.lines([{'seq': 1, 'kind': 'k', 'key': 'a', 'epoch': 0}]))))
admin.ok(db, 'INSERT INTO epoch FORMAT JSONEachRow', rows=lab.lines([{'one': 1, 'value': 1}]))
print('  epoch 1 stored; a block that names 1:', told(admin.run(db, insert, rows=lab.lines([{'seq': 2, 'kind': 'k', 'key': 'a', 'epoch': 1}]))))
admin.ok(db, 'INSERT INTO epoch FORMAT JSONEachRow', rows=lab.lines([{'one': 1, 'value': 2}]))
print('  epoch raised to 2; a block that names 1:', told(admin.run(db, insert, rows=lab.lines([{'seq': 3, 'kind': 'k', 'key': 'a', 'epoch': 1}]))))
print('  a block that names 2:', told(admin.run(db, insert, rows=lab.lines([{'seq': 4, 'kind': 'k', 'key': 'a', 'epoch': 2}]))))
if restricted:
    admin.ok('default', f"GRANT CREATE TABLE ON {db}.*, INSERT ON {db}.*, SELECT ON {db}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO {user} WITH REPLACE OPTION")
    print('  the same as the restricted user, a block that names 1:', told(lab.Conn().run(db, insert, rows=lab.lines([{'seq': 5, 'kind': 'k', 'key': 'a', 'epoch': 1}]), user=user)))
    print('  the same as the restricted user, a block that names 2:', told(lab.Conn().run(db, insert, rows=lab.lines([{'seq': 6, 'kind': 'k', 'key': 'a', 'epoch': 2}]), user=user)))
    print('  the restricted user raises the epoch itself (it holds INSERT):', told(lab.Conn().run(db, 'INSERT INTO epoch FORMAT JSONEachRow', rows=lab.lines([{'one': 1, 'value': 3}]), user=user)))
lab.restart()
admin = lab.Conn()
print('  after a kill and a start, the epoch read by joinGet:', told(admin.run(db, f"SELECT joinGet('{db}.epoch', 'value', toUInt8(1)) AS value FORMAT JSONEachRow")))
print('  rows that landed:', told(admin.run(db, "SELECT groupArray(seq) AS seqs FROM (SELECT seq FROM fenced ORDER BY seq) FORMAT JSONEachRow")))

# -- E: the binding as a row every unit reads ------------------------------------------------------------------------
print('\nE. the binding as a row: a writer that read it before its change, and one that opens after it')
writer_a, writer_b = lab.register(admin, db), lab.register(admin, db)
stamp = lab.now(admin, db)
lab.bulk(admin, db, writer_a, 1, 0, stamp, [dict(kind='manure.root', key='binding', body='legacy')])
head = int(admin.ok(db, lab.HEAD_AND_STAMP, settings=lab.POINT).one()['head'])
point = lambda at: admin.ok(db, lab.POINT_READ, settings=lab.POINT, parameters=[('kind', 'manure.root'), ('key', 'binding'), ('head', str(at)), ('deadline', str(lab.now(admin, db) + 60000))]).one()['body']
read_by_b = point(head)
# the migration's unit commits slot head + 1 with the new binding
lab.bulk(admin, db, writer_a, head + 1, head, lab.now(admin, db), [dict(kind='manure.root', key='binding', body='portable')])
# the stale writer sends its block for the same slot: the token drops it, and the read-back shows the other commit
mine = uuid.uuid4().hex
answer = admin.run(db, lab.COMMIT, lab.commit_settings(head + 1), rows=lab.block(head + 1, head, mine, writer_b, lab.now(admin, db), lab.FOREVER, [dict(kind='manure.artifact', key='x', body='written under the old binding')]))
holders = admin.ok(db, lab.SLOT, settings=lab.POINT, parameters=[('key', lab.slot_key(head + 1))]).one()['holders']
print(f'  writer B read the binding "{read_by_b}" at head {head}; its block for slot {head + 1} was answered {answer.told()}; the slot holds {len(holders)} commit, B\'s: {mine in holders}')
print('  rows of B that exist:', told(admin.run(db, "SELECT count() AS n FROM control WHERE kind = 'manure.artifact' FORMAT JSONEachRow")))
print(f'  a unit that opens now reads the binding "{point(head + 1)}" at head {head + 1}')

lab.drop_database(admin, db)
lab.drop_database(admin, other)
if restricted: admin.run('default', f'DROP USER IF EXISTS {user}')
print(f'\nload at the end {lab.load()}')
