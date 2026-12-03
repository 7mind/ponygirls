# The cut-over of a module-managed Haystack from PostgreSQL to ClickHouse under real systemd, and the way back, in one
# owned VM: the native server, both real stores and the providers' scripts are real; every secret is generated in the
# guest.
import json, os, re, shlex, time, urllib.parse

SETUP = 'haystack-setup.service'
HAYSTACK = 'haystack.service'
MIGRATION = 'haystack-migrate-store.service'
# The way back: revert-store, and the same with --target-unreachable.
REVERT = 'haystack-revert-store.service'
UNREACHABLE = 'haystack-revert-store-target-unreachable.service'
# Each unit's mark: a runtime directory of its own.
MARKS = {MIGRATION: 'haystack-migrating', REVERT: 'haystack-reverting', UNREACHABLE: 'haystack-reverting-target-unreachable'}
POSTGRESQL = ['postgresql.service', 'ponygirls-database-haystack.service']
CLICKHOUSE = ['ponygirls-clickhouse.service', 'ponygirls-clickhouse-database-haystack.service']
TOKEN, ISSUED, COOKIE, ALICE = (SECRETS + '/' + name for name in ('token', 'issued-token', 'cookie', 'alice-password'))
REFUSED = 'Assertion failed on job for '
MARKER = 'haystack failure stage=migrate code=config error=Fault message="the store is in the middle of a migration: run migrate-store again to finish it, or empty the store"'
COMPLETE = 'haystack failure stage=target code=target-complete error=StoreMigrationRefused message="the target holds a completed migration: nothing was done"'
REVERTED = ['haystack revert-store source retired', 'haystack revert-store target retired',
    'haystack revert-store source restored: it starts again as it was when it was migrated, nothing written to the target since is carried back, and the target is to be emptied before a new migration']
# A start on the ClickHouse store that was left for the PostgreSQL store it was migrated from, which the line names.
LEFT = re.compile(r'haystack failure stage=migrate code=config error=Fault message="the store was left for the store it was migrated from, postgresql/[A-Za-z0-9._:/-]+, which is served again: empty this store before a new migration"')
def milestone(name):
    print('HAYSTACK_MIGRATE_STORE_VM_MILESTONE ' + name, flush=True)

def observed(name, **what):
    print('HAYSTACK_MIGRATE_STORE_VM_OBSERVED ' + name + ' ' + json.dumps(what, sort_keys=True), flush=True)

def snapshot(units):
    return json.loads(host.succeed('/etc/haystack-e2e/snapshot ' + ' '.join(units)))

def client(*arguments):
    return json.loads(host.succeed('/etc/haystack-e2e/client ' + ' '.join(shlex.quote(str(a)) for a in arguments)))

def until(predicate, description, seconds=300):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(1)
    raise AssertionError(description)

def show(unit, name):
    return host.succeed('systemctl show -P ' + name + ' ' + unit).strip()

def serving(units):
    """Every unit is active, no job is queued or running, and the health route answers."""
    def now():
        state = snapshot(units)
        if all(state[u]['ActiveState'] == 'active' for u in units) and host.succeed('systemctl list-jobs --no-legend').strip() == '' and client('health') == {'ok': True, 'status': 200}:
            return state
    return until(now, 'the service did not come up: ' + json.dumps({u: s['ActiveState'] for u, s in snapshot(units).items()}))

def loaded(unit):
    """The names of the credentials a unit loads."""
    return sorted(line.split('=', 1)[1].split(':', 1)[0] for line in host.succeed('systemctl cat ' + unit).splitlines() if line.startswith('LoadCredential='))

def configuration():
    return json.loads(host.succeed('cat "$(systemctl cat ' + HAYSTACK + " | grep -o '/nix/store/[^ ]*-haystack-server.json' | head -1)\""))

def request_id():
    """A UUID of version 7, as the service's clients make them."""
    raw = bytearray(os.urandom(16))
    raw[0:6] = int(time.time() * 1000).to_bytes(6, 'big')
    raw[6] = (raw[6] & 0x0F) | 0x70
    raw[8] = (raw[8] & 0x3F) | 0x80
    text = raw.hex()
    return '-'.join((text[0:8], text[8:12], text[12:16], text[16:20], text[20:32]))

def answers():
    """What the service answers of the items, their history and the three credentials: the same on both stores."""
    return {
        'first': client('get', TOKEN, 'cutover:first'), 'first-revision-1': client('get', TOKEN, 'cutover:first', 1), 'second': client('get', TOKEN, 'cutover:second'),
        'third': client('get', ISSUED, 'cutover:third'), 'absent': client('get', TOKEN, 'cutover:absent'),
        'history-first': client('history', TOKEN, 'cutover:first'), 'history-third': client('history', ISSUED, 'cutover:third'),
        'configured-token': client('whoami', TOKEN), 'issued-token': client('whoami', ISSUED), 'session': client('account', COOKIE),
    }

def lines(unit=MIGRATION):
    """The command's lines in the journal of the migration's unit (or of another), of every run so far."""
    return [line for line in host.succeed('journalctl -b --no-pager -o cat _SYSTEMD_UNIT=' + unit).splitlines() if line.startswith('haystack ')]

def failures(unit):
    """The executable's failure lines in a unit's journal, of every run so far."""
    return [line for line in lines(unit) if line.startswith('haystack failure')]

def manager(text, unit=MIGRATION):
    """How often systemd wrote a line with this text about the migration's unit (or about another)."""
    return sum(text in line for line in host.succeed('journalctl -b --no-pager -o cat UNIT=' + unit).splitlines())

def ended(unit=MIGRATION):
    return {name: show(unit, name) for name in ('ActiveState', 'Result', 'ExecMainStatus')}

def down():
    """Set-up and the server after a start that the store refused: set-up failed with the executable's exit status, the
    server not started and not started again, no job left, and nothing listens."""
    return {'set-up': ended(SETUP), 'server': {name: show(HAYSTACK, name) for name in ('ActiveState', 'NRestarts')},
        'jobs': host.succeed('systemctl list-jobs --no-legend').strip(), 'health': client('health')}

DOWN = {'set-up': {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}, 'server': {'ActiveState': 'inactive', 'NRestarts': '0'}, 'jobs': '', 'health': {'ok': None, 'status': 0}}

def begun(unit):
    """How often systemd began a start of a unit of the migration or of the way back (a refused start is none)."""
    return manager('Starting Haystack ', unit)

def rest(units, description):
    """Every unit has ended and no job is left."""
    until(lambda: all(show(unit, 'ActiveState') in ('inactive', 'failed') for unit in units) and host.succeed('systemctl list-jobs --no-legend').strip() == '', description)

def in_clickhouse(statement):
    """A statement in the key's database as the key's restricted user (the password reaches curl in its configuration on standard input)."""
    return host.succeed("printf 'header = \"X-ClickHouse-Key: %s\"\\n' \"$(cat " + shlex.quote(PASSWORD) + ")\" | curl -sS -f -K - -H 'X-ClickHouse-User: haystack' "
        + '--data-binary ' + shlex.quote(statement) + " 'http://127.0.0.1:18123/?database=haystack'").strip()

host.start()
host.wait_for_unit('multi-user.target', timeout=900)
base = host.succeed('readlink -f /run/current-system').strip()
serving(POSTGRESQL + [SETUP, HAYSTACK])
assert host.execute('systemctl cat ' + MIGRATION)[0] != 0 and host.execute('systemctl cat ' + CLICKHOUSE[0])[0] != 0
assert '-Xmx' not in show(HAYSTACK, 'ExecStart') and show(HAYSTACK, 'RuntimeDirectory') == ''

# Through the service on PostgreSQL: items of several revisions by two authors, a write that is refused, a person's
# sign-in, and a token that the session issues and that then writes an item.
ids = {name: request_id() for name in ('first', 'revised', 'second', 'stale', 'third')}
assert client('put', TOKEN, 'cutover:first', 'the first item', 0, ids['first']) == {'code': None, 'replayed': False, 'revision': 1, 'status': 200}
assert client('put', TOKEN, 'cutover:first', 'the first item, revised', 1, ids['revised'])['revision'] == 2
assert client('put', TOKEN, 'cutover:second', 'the second item', 0, ids['second'])['revision'] == 1
stale = client('put', TOKEN, 'cutover:first', 'a stale write', 0, ids['stale'])
assert stale['status'] == 409 and stale['code'] == 'conflict', stale
assert client('login', 'alice', ALICE, COOKIE) == {'code': None, 'status': 200}
assert client('issue', COOKIE, 'agent', ISSUED) == {'code': None, 'name': 'agent', 'status': 200}
assert client('put', ISSUED, 'cutover:third', 'written with the issued token', 0, ids['third'])['revision'] == 1
before = answers()
assert before['first']['title'] == 'the first item, revised' and before['first']['revision'] == 2 and before['first-revision-1']['title'] == 'the first item', before['first']
assert [revision['revision'] for revision in before['history-first']['revisions']] in ([1, 2], [2, 1]), before['history-first']
assert before['third']['createdBy'] == 'alice' and before['absent']['status'] == 404
assert before['configured-token'] == {'code': None, 'status': 200, 'tokenId': 'vm', 'userId': 'e2e', 'userType': 'agent'}
assert before['issued-token']['status'] == 200 and before['issued-token']['userId'] == 'alice'
assert before['session'] == {'code': None, 'login': 'alice', 'status': 200, 'tokens': ['agent'], 'user': 'alice'}
milestone('items-a-session-and-an-issued-token-written-through-the-service-on-postgresql')

# (a) The generation with both sections and the migration's unit, PostgreSQL still selected. The activation restarts
# Haystack's units, whose configuration changed; the server serves from PostgreSQL as before. The migration's unit
# exists and nothing has started it: no unit or target names it, and it loads both stores' passwords, the server
# PostgreSQL's alone. Both run the executable under the heap bound.
host.succeed(base + '/specialisation/both-sections/bin/switch-to-configuration test')
serving(POSTGRESQL + CLICKHOUSE + [SETUP, HAYSTACK])
rendered = configuration()
assert rendered['storage'] == 'postgresql' and 'database' in rendered and rendered['clickhouse']['passwordFile'] == '$CREDENTIALS_DIRECTORY/clickhouse-password', sorted(rendered)
assert loaded(HAYSTACK) == ['database-password', 'haystack-hash-e2e-vm', 'haystack-password-alice'] == loaded(SETUP), loaded(HAYSTACK)
assert loaded(MIGRATION) == ['clickhouse-password', 'database-password', 'haystack-hash-e2e-vm', 'haystack-password-alice'], loaded(MIGRATION)
assert ' -Xmx256m serve ' in show(HAYSTACK, 'ExecStart') and ' -Xmx256m migrate-store ' in show(MIGRATION, 'ExecStart') and '-Xmx' not in show(SETUP, 'ExecStart')
assert show(MIGRATION, 'User') == 'haystack' == show(HAYSTACK, 'User') and show(MIGRATION, 'Type') == 'oneshot' and show(MIGRATION, 'TimeoutStartUSec') == 'infinity'
never = {name: show(MIGRATION, name) for name in ('ActiveState', 'ExecMainStartTimestampMonotonic', 'WantedBy', 'RequiredBy', 'BoundBy', 'UpheldBy', 'TriggeredBy', 'Conflicts')}
assert never == {'ActiveState': 'inactive', 'ExecMainStartTimestampMonotonic': '0', 'WantedBy': '', 'RequiredBy': '', 'BoundBy': '', 'UpheldBy': '', 'TriggeredBy': '', 'Conflicts': 'shutdown.target'}, never
stores = set(POSTGRESQL[1:] + CLICKHOUSE[1:])
services = lambda name: {unit for unit in show(MIGRATION, name).split() if unit.endswith('.service')}
assert stores <= services('After') and services('Wants') == stores and services('Requires') == set() and manager('Start') == 0, {name: show(MIGRATION, name) for name in ('After', 'Wants', 'Requires')}
# The two units of the way back are the migration's unit with another command: the same user and credentials, the heap
# bound, and nothing has started them or names them. The one that is named for an unreachable target has the word
# after the file, and is ordered after PostgreSQL's readiness unit alone: nothing of it names a unit of ClickHouse.
for unit in (REVERT, UNREACHABLE):
    assert loaded(unit) == loaded(MIGRATION) and ' -Xmx256m revert-store ' in show(unit, 'ExecStart') and (' --target-unreachable ' in show(unit, 'ExecStart')) == (unit == UNREACHABLE), show(unit, 'ExecStart')
    assert show(unit, 'User') == 'haystack' and show(unit, 'Type') == 'oneshot' and show(unit, 'TimeoutStartUSec') == 'infinity'
    assert {name: show(unit, name) for name in never} == never and manager('Start', unit) == 0, unit
    waited = stores if unit == REVERT else set(POSTGRESQL[1:])
    named = lambda name: {other for other in show(unit, name).split() if other.endswith('.service')}
    assert waited <= named('After') and named('Wants') == waited and named('Requires') == set() and (unit == REVERT or not set(CLICKHOUSE) & (named('After') | named('Wants'))), (unit, show(unit, 'After'))
# Each of the three has a mark of its own and asserts the server's and the three absent; the server's unit asserts the
# three absent and tests them in its own condition.
for unit, mark in MARKS.items():
    asserts = [line.split('=', 1)[1] for line in host.succeed('systemctl cat ' + unit).splitlines() if line.startswith('AssertPathExists=')]
    assert show(unit, 'RuntimeDirectory') == mark and asserts == ['!/run/haystack-serving'] + ['!/run/' + other for other in MARKS.values()], (unit, asserts)
assert [line.split('=', 1)[1] for line in host.succeed('systemctl cat ' + HAYSTACK).splitlines() if line.startswith('AssertPathExists=')] == ['!/run/' + mark for mark in MARKS.values()]
assert ' ' + ' -a '.join('! -e /run/' + mark for mark in MARKS.values()) + ' ;' in show(HAYSTACK, 'ExecCondition'), show(HAYSTACK, 'ExecCondition')
# The unit named for an unreachable target, and it alone, has a default in the place of the ClickHouse password.
defaults = {unit: [line for line in host.succeed('systemctl cat ' + unit).splitlines() if line.startswith('SetCredential=')] for unit in list(MARKS) + [HAYSTACK, SETUP]}
assert [unit for unit, lines_ in defaults.items() if lines_] == [UNREACHABLE] and defaults[UNREACHABLE][0].startswith('SetCredential=clickhouse-password:absent\\n'), defaults
assert answers() == before
milestone('the-generation-with-both-sections-serves-on-postgresql-and-nothing-starts-the-migration')

# Started while the server runs, the migration's unit is refused by systemd: its command does not run, the server is
# not touched, and nothing is in the ClickHouse database.
server = snapshot([HAYSTACK])[HAYSTACK]
status, output = host.execute('systemctl start ' + MIGRATION + ' 2>&1')
assert status != 0 and REFUSED + MIGRATION in output, (status, output)
assert show(MIGRATION, 'ExecMainStartTimestampMonotonic') == '0' and show(MIGRATION, 'ActiveState') == 'inactive' and lines() == []
assert manager('Starting requested but asserts failed') == 1 and manager('Starting ') == 1
after = snapshot([HAYSTACK])[HAYSTACK]
assert (after['MainPID'], after['InvocationID'], after['ActiveState']) == (server['MainPID'], server['InvocationID'], 'active') and client('health') == {'ok': True, 'status': 200}
assert in_clickhouse('EXISTS TABLE control') == '0'
# A server that runs without its mark (as one that no activation restarted): the unit asks systemd for the server's
# state before its command, as the service's user, and is refused by that.
# (The mark of a unit with a dynamic user that keeps its directory over restarts is a link into /run/private.)
assert host.succeed('readlink /run/haystack-serving').strip() == 'private/haystack-serving'
host.succeed('rm /run/haystack-serving')
status, output = host.execute('systemctl start ' + MIGRATION + ' 2>&1')
asked = [line for line in host.succeed('journalctl -b --no-pager -o cat _SYSTEMD_UNIT=' + MIGRATION).splitlines() if 'refused' in line]
assert status != 0 and asked == ["migrate-store refused: haystack.service is active, and the migration runs only while the server's unit is stopped (inactive or failed)"], (status, output, asked)
assert lines() == [] and ended()['ActiveState'] == 'failed' and snapshot([HAYSTACK])[HAYSTACK]['MainPID'] == server['MainPID'] and in_clickhouse('EXISTS TABLE control') == '0'
# The mark is brought back as systemd makes it: the server is restarted.
host.succeed('systemctl restart ' + HAYSTACK)
serving(POSTGRESQL + CLICKHOUSE + [SETUP, HAYSTACK])
milestone('the-migration-is-refused-while-the-server-runs')

# (b) The server is stopped and the migration's unit started. While it runs, a start of the server is refused. The run
# is stopped in the middle (every statement to a store is slowed for it): the command is told, ends before its next
# unit with exit status 1, and the unit is failed, its lines in the journal.
# The stop is made over the mark as systemd keeps it for a dynamic user: a link to a directory under /run/private. It
# takes the directory away and leaves the link, which leads nowhere: the migration's assertion finds nothing there,
# and the server's later start makes the directory under the same link again.
assert host.succeed('readlink /run/haystack-serving').strip() == 'private/haystack-serving' and host.execute('test -d /run/private/haystack-serving')[0] == 0
host.succeed('systemctl stop ' + HAYSTACK)
left = {name: host.execute(test)[0] == 0 for name, test in (('directory', 'test -e /run/private/haystack-serving'), ('link', 'test -L /run/haystack-serving'), ('resolves', 'test -e /run/haystack-serving'))}
observed('what-a-stop-leaves-of-the-servers-mark', **left)
assert left == {'directory': False, 'link': True, 'resolves': False}, left
host.succeed('tc qdisc add dev lo root netem delay ' + DELAY)
host.succeed('systemctl start --no-block ' + MIGRATION)
until(lambda: show(MIGRATION, 'ActiveState') == 'activating', 'the migration did not start')
status, output = host.execute('systemctl start ' + HAYSTACK + ' 2>&1')
assert status != 0 and REFUSED + HAYSTACK in output and show(HAYSTACK, 'ActiveState') == 'inactive', (status, output)
until(lambda: any(line.startswith('haystack migrate-store copy kind=revisions piece=1 ') for line in lines()), 'the run did not copy its first piece: ' + json.dumps(lines()))
# Step 3 made too early: the generation with storage = "clickhouse" is activated while the run is under way and the
# target holds pieces. The activation leaves the running unit as it is, though its file changed; the set-up unit fails
# on the target's marker; the server is not started, and nothing tries again.
host.succeed('tc qdisc change dev lo root netem delay ' + SLOWER)
running, starts = show(MIGRATION, 'MainPID'), manager('Starting Haystack store migration')
started = time.monotonic()
status, output = host.execute(base + '/specialisation/on-clickhouse/bin/switch-to-configuration test 2>&1')
observed('the-activation-made-too-early', seconds=round(time.monotonic() - started), status=status)
assert status == 4 and 'warning: the following units failed: ' + SETUP + '\n' in output, (status, output)
assert (show(MIGRATION, 'MainPID'), show(MIGRATION, 'ActiveState'), manager('Starting Haystack store migration')) == (running, 'activating', starts), ended()
assert configuration()['storage'] == 'clickhouse' and show(SETUP, 'ActiveState') == 'failed'
assert [line for line in host.succeed('journalctl -b --no-pager -o cat _SYSTEMD_UNIT=' + SETUP).splitlines() if line.startswith('haystack failure')] == [MARKER]
jobs = host.succeed('systemctl list-jobs --no-legend')
assert {name: show(HAYSTACK, name) for name in ('ActiveState', 'NRestarts')} == {'ActiveState': 'inactive', 'NRestarts': '0'} and MIGRATION in jobs and HAYSTACK not in jobs and SETUP not in jobs, jobs
host.succeed('systemctl stop ' + MIGRATION)
host.succeed('tc qdisc del dev lo root')
interrupted = lines()
assert ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}, ended()
assert 'haystack migrate-store target begun' in interrupted and 'haystack migrate-store stopping after the unit in progress' in interrupted, interrupted
assert interrupted[-1] in ['haystack failure stage=' + stage + ' code=interrupted error=StoreMigrationRefused message="interrupted: run the command again to go on"' for stage in ('copy', 'verify', 'retire', 'complete')], interrupted
assert not any(line.startswith('haystack migrate-store complete ') for line in interrupted)
copied = sum(line.startswith('haystack migrate-store copy ') for line in interrupted)
observed('a-run-stopped-in-the-middle', lines=len(interrupted), pieces=copied, last=interrupted[-1].split(' message=')[0])
milestone('a-run-stopped-in-the-middle-ends-with-exit-status-1-and-its-lines-in-the-journal')

# Started again, with nothing reset, the unit goes on where the run stopped and ends with exit status 0.
started = time.monotonic()
host.succeed('systemctl start ' + MIGRATION, timeout=900)
seconds = round(time.monotonic() - started)
completed = lines()[len(interrupted):]
assert ended() == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'} and manager('Finished ') == 1 and manager('Deactivated successfully') == 1, ended()
assert completed[0].startswith('haystack migrate-store source revisions=4 writes=5 ') and ' sessions=1 tokens=1 ' in completed[0], completed
assert completed[1] == 'haystack migrate-store target resumed after piece=' + str(copied) and copied >= 1, completed
assert sum(line.startswith('haystack migrate-store copy ') for line in completed) == 8 - copied, completed
# Its last steps: the verification, then the one write to PostgreSQL, the row that retires it, then the target's last unit.
assert completed[-5].startswith('haystack migrate-store verify content revisions=4 writes=5 ') and completed[-4:] == ['haystack migrate-store verify answers items=3 revisions=4',
    'haystack migrate-store verify source unchanged', 'haystack migrate-store retire source', 'haystack migrate-store complete pieces=8'], completed
assert not any(line.startswith('haystack failure') for line in completed)
observed('the-run-that-completes', seconds=seconds, lines=len(completed),
    consumed=[line.split(': ', 1)[1] for line in host.succeed('journalctl -b --no-pager -o cat UNIT=' + MIGRATION).splitlines() if 'memory peak' in line])
milestone('started-again-the-migration-goes-on-where-the-run-stopped-and-completes')

# A further start on the completed target does nothing: the command's refusal, exit status 1.
status, output = host.execute('systemctl start ' + MIGRATION + ' 2>&1')
assert status != 0 and ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}, (status, output, ended())
assert lines()[len(interrupted) + len(completed):] == [COMPLETE], lines()
assert show(HAYSTACK, 'ActiveState') == 'inactive'
milestone('a-start-on-the-completed-target-ends-target-complete')

# (c) The generation with storage = "clickhouse" is the one in use since the activation that came too early, and the
# migration has ended since: the server is started, which runs set-up on ClickHouse first.
started = time.monotonic()
host.succeed('systemctl start ' + HAYSTACK)
serving(CLICKHOUSE + [SETUP, HAYSTACK])
observed('the-start-of-the-server-on-clickhouse', seconds=round(time.monotonic() - started))
assert ' -Xmx256m migrate-store ' in show(MIGRATION, 'ExecStart')
assert host.succeed('readlink /run/haystack-serving').strip() == 'private/haystack-serving' and host.execute('test -d /run/private/haystack-serving')[0] == 0
rendered = configuration()
assert rendered['storage'] == 'clickhouse' and 'database' in rendered, sorted(rendered)
assert loaded(HAYSTACK) == ['clickhouse-password', 'haystack-hash-e2e-vm', 'haystack-password-alice'] == loaded(SETUP), loaded(HAYSTACK)
assert ' -Xmx256m serve ' in show(HAYSTACK, 'ExecStart') and CLICKHOUSE[1] in show(SETUP, 'Requires').split() and POSTGRESQL[1] not in show(SETUP, 'Requires').split()
# The same items, history and credentials, from ClickHouse: the person is still signed in, and both tokens are valid.
assert answers() == before, (answers(), before)
assert int(in_clickhouse('SELECT count() FROM control')) > 0
# A write that is sent again under its id answers its recorded outcome, and new writes go on from the carried revisions.
assert client('put', TOKEN, 'cutover:first', 'the first item', 0, ids['first']) == {'code': None, 'replayed': True, 'revision': 1, 'status': 200}
assert client('put', ISSUED, 'cutover:third', 'written with the issued token', 0, ids['third']) == {'code': None, 'replayed': True, 'revision': 1, 'status': 200}
assert client('put', TOKEN, 'cutover:first', 'a stale write', 0, ids['stale']) == stale
assert client('put', TOKEN, 'cutover:first', 'written on ClickHouse', 2, request_id()) == {'code': None, 'replayed': False, 'revision': 3, 'status': 200}
assert client('get', ISSUED, 'cutover:first')['title'] == 'written on ClickHouse'
# After the cut-over a mistaken start of the migration's unit is refused as before, and the server serves on.
server = snapshot([HAYSTACK])[HAYSTACK]
status, output = host.execute('systemctl start ' + MIGRATION + ' 2>&1')
assert status != 0 and REFUSED + MIGRATION in output and snapshot([HAYSTACK])[HAYSTACK]['MainPID'] == server['MainPID'], (status, output)
milestone('the-server-answers-the-same-items-history-and-credentials-from-clickhouse')

# What the server on ClickHouse answers from here on: the write made there among it.
served = answers()
assert served['first']['title'] == 'written on ClickHouse' and served['first']['revision'] == 3 and served != before, served['first']

# The roll-back by habit: the generation with storage = "postgresql" is activated again. The run retired that store by
# a row of its ledger, and the first command on it, the set-up unit's `migrate`, ends with the line that names the
# ClickHouse store and the way back. Set-up is failed with that exit status; the server, which requires it, is not
# started, so nothing of its restart policy comes into play; no job is left and nothing listens. Each attempt is one
# line: the activation, then a start of the server by hand, which runs set-up again.
endpoint = urllib.parse.urlsplit(rendered['clickhouse']['url'])
NAME = endpoint.scheme + '://' + endpoint.hostname + (':' + str(endpoint.port) if endpoint.port else '') + '/' + rendered['clickhouse']['database']
RETIRED = re.compile(r'haystack failure stage=migrate code=config error=Fault message="the store was migrated to ' + re.escape(NAME)
    + r' at \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ and retired: start the server on that store, or go back with revert-store"')
assert failures(SETUP) == [MARKER], failures(SETUP)
quiet = failures(HAYSTACK)
runs = {unit: begun(unit) for unit in (MIGRATION, REVERT, UNREACHABLE)}
began = time.monotonic()
status, output = host.execute(base + '/specialisation/both-sections/bin/switch-to-configuration test 2>&1')
observed('the-roll-back-by-habit', seconds=round(time.monotonic() - began), status=status)
assert status == 4 and 'warning: the following units failed: ' + SETUP + '\n' in output, (status, output)
assert configuration()['storage'] == 'postgresql'
until(lambda: down() == DOWN, 'set-up and the server are not as a refused start leaves them: ' + json.dumps(down()))
until(lambda: len(failures(SETUP)) == 2, 'set-up did not write its line: ' + json.dumps(failures(SETUP)))
retired = failures(SETUP)[1]
assert RETIRED.fullmatch(retired), retired
status, output = host.execute('systemctl start ' + HAYSTACK + ' 2>&1')
assert status != 0, (status, output)
until(lambda: down() == DOWN, 'set-up and the server are not as a refused start leaves them: ' + json.dumps(down()))
until(lambda: len(failures(SETUP)) == 3, 'set-up did not write its line again: ' + json.dumps(failures(SETUP)))
assert failures(SETUP)[1:] == [retired, retired] and failures(HAYSTACK) == quiet, (failures(SETUP), failures(HAYSTACK))
observed('a-start-on-the-retired-postgresql-store', line=retired, attempts=2, **DOWN)
milestone('a-generation-on-the-retired-postgresql-store-is-refused-with-one-line-for-each-attempt-and-nothing-starts-the-server-again')

# The ClickHouse store was not touched: its generation, activated again, serves what it served, the write among it.
host.succeed(base + '/specialisation/on-clickhouse/bin/switch-to-configuration test')
serving(CLICKHOUSE + [SETUP, HAYSTACK])
assert configuration()['storage'] == 'clickhouse' and answers() == served, (answers(), served)
milestone('after-the-refused-roll-back-the-clickhouse-generation-serves-what-it-served')

# The way back, asked for while the server runs: each of its two units is refused by systemd as the migration's is,
# its command does not run, it makes no mark, and the server serves on.
server = snapshot([HAYSTACK])[HAYSTACK]
for unit in (REVERT, UNREACHABLE):
    status, output = host.execute('systemctl start ' + unit + ' 2>&1')
    assert status != 0 and REFUSED + unit in output, (status, output)
    assert show(unit, 'ExecMainStartTimestampMonotonic') == '0' and show(unit, 'ActiveState') == 'inactive' and lines(unit) == [] and manager('Starting requested but asserts failed', unit) == 1, unit
assert not any(host.execute('test -e /run/' + mark)[0] == 0 for mark in MARKS.values())
after = snapshot([HAYSTACK])[HAYSTACK]
assert (after['MainPID'], after['InvocationID'], after['ActiveState']) == (server['MainPID'], server['InvocationID'], 'active') and client('health') == {'ok': True, 'status': 200}
milestone('the-way-back-is-refused-while-the-server-runs')

# Going back as an operator of the module does it: the server is stopped and the unit started, which returns when the
# command has ended. Its three lines: the ledger's row is there, the ClickHouse store is left, PostgreSQL is taken back.
host.succeed('systemctl stop ' + HAYSTACK)
began = time.monotonic()
host.succeed('systemctl start ' + REVERT, timeout=900)
observed('going-back', seconds=round(time.monotonic() - began))
until(lambda: len(lines(REVERT)) >= 3, 'the unit did not write its lines: ' + json.dumps(lines(REVERT)))
assert lines(REVERT) == REVERTED and ended(REVERT) == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'} and begun(REVERT) == 1, (lines(REVERT), ended(REVERT))
milestone('with-the-server-stopped-the-unit-of-the-way-back-leaves-clickhouse-and-takes-postgresql-back')

# Between the two steps of going back the generation in use is still the one on ClickHouse, and its set-up unit is
# still up from before. A start of the server by hand is then refused by the executable itself, on the store that was
# left, not by a mark: the server ends with the line that names the PostgreSQL store, and its unit's restart policy
# starts it again, one line for each start, until systemd's start limit ends that or, as here where five starts
# again were not ended by it, the unit is stopped. It never listens.
quiet = failures(HAYSTACK)
began = time.monotonic()
host.succeed('systemctl start ' + HAYSTACK)
until(lambda: show(HAYSTACK, 'ActiveState') == 'failed' or int(show(HAYSTACK, 'NRestarts')) >= 5, 'the server neither gave up nor was started again five times: ' + json.dumps(failures(HAYSTACK)[len(quiet):]))
gave_up = {name: show(HAYSTACK, name) for name in ('ActiveState', 'Result', 'NRestarts')}
seconds = round(time.monotonic() - began)
host.succeed('systemctl stop ' + HAYSTACK)
rest([HAYSTACK], 'the server did not come to rest')
told = failures(HAYSTACK)[len(quiet):]
observed('a-start-of-the-server-on-the-clickhouse-store-that-was-left', seconds=seconds, lines=len(told), **gave_up)
assert told and all(LEFT.fullmatch(line) for line in told) and len(set(told)) == 1, told
assert client('health') == {'ok': None, 'status': 0} and show(SETUP, 'ActiveState') == 'active'
host.succeed('systemctl reset-failed ' + HAYSTACK)
milestone('between-the-two-steps-a-start-on-the-store-that-was-left-is-refused-by-the-executable')

# The generation with storage = "postgresql" is activated: the server answers what it answered before the migration.
# The write made on ClickHouse is not there, and writes go on from the revisions PostgreSQL held. No activation since
# the run started a unit of the migration or of the way back.
host.succeed(base + '/specialisation/both-sections/bin/switch-to-configuration test')
serving(POSTGRESQL + CLICKHOUSE + [SETUP, HAYSTACK])
assert configuration()['storage'] == 'postgresql' and answers() == before, (answers(), before)
assert client('get', ISSUED, 'cutover:first')['title'] == 'the first item, revised'
assert client('put', TOKEN, 'cutover:first', 'the first item', 0, ids['first']) == {'code': None, 'replayed': True, 'revision': 1, 'status': 200}
assert client('put', TOKEN, 'cutover:first', 'written on PostgreSQL after going back', 2, request_id()) == {'code': None, 'replayed': False, 'revision': 3, 'status': 200}
assert {unit: begun(unit) for unit in runs} == {**runs, REVERT: 1}, ({unit: begun(unit) for unit in runs}, runs)
# What the server on PostgreSQL answers from here on.
returned = answers()
assert returned['first']['title'] == 'written on PostgreSQL after going back' and returned['first']['revision'] == 3, returned['first']
milestone('after-going-back-the-postgresql-generation-serves-what-it-held-before-the-migration')

# The file of the ClickHouse password, gone as with a server that is lost. The plain unit of the way back, which needs
# the target, loads that password and is not started without it: neither its question to the manager nor its command
# runs, and its mark, made before the credentials are asked for, is gone again. The unit that is named for an
# unreachable target has a default in that credential's place and starts: here PostgreSQL is not retired any more,
# and the executable, given the word after the file, answers so before it asks for the target, exit status 1.
host.succeed('systemctl stop ' + HAYSTACK)
host.succeed('mv ' + shlex.quote(PASSWORD) + ' ' + shlex.quote(PASSWORD + '.away'))
earlier = len(lines(REVERT))
status, output = host.execute('systemctl start ' + REVERT + ' 2>&1')
written = host.succeed('journalctl -b --no-pager -o cat _SYSTEMD_UNIT=' + REVERT).splitlines()
observed('the-plain-unit-without-the-file-of-the-clickhouse-password', status=status, credentials=manager('CREDENTIALS', REVERT), **ended(REVERT))
assert status != 0 and ended(REVERT)['ActiveState'] == 'failed' and len(lines(REVERT)) == earlier and not any(' refused: ' in line for line in written), (status, output, written)
assert manager('status=243/CREDENTIALS', REVERT) == 1 and not any(host.execute('test -e /run/' + mark)[0] == 0 for mark in MARKS.values())
status, output = host.execute('systemctl start ' + UNREACHABLE + ' 2>&1')
until(lambda: lines(UNREACHABLE), 'the unit wrote no line: ' + output)
assert status != 0 and ended(UNREACHABLE) == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}, (status, output, ended(UNREACHABLE))
assert len(lines(UNREACHABLE)) == 1 and lines(UNREACHABLE)[0].startswith('haystack failure stage=source code=source-not-retired ') and manager('CREDENTIALS', UNREACHABLE) == 0, lines(UNREACHABLE)
host.succeed('mv ' + shlex.quote(PASSWORD + '.away') + ' ' + shlex.quote(PASSWORD))
milestone('without-the-password-file-the-plain-unit-is-not-started-and-the-unit-named-for-an-unreachable-target-runs')

# A start of the ClickHouse generation after going back: its set-up unit ends with the line of a store that was left,
# and the server is not started. That activation starts no unit of the migration or of the way back, of which one had
# failed and two had ended.
refusals = failures(SETUP)
runs = {unit: begun(unit) for unit in (MIGRATION, REVERT, UNREACHABLE)}
began = time.monotonic()
status, output = host.execute(base + '/specialisation/on-clickhouse/bin/switch-to-configuration test 2>&1')
observed('the-clickhouse-generation-after-going-back', seconds=round(time.monotonic() - began), status=status)
assert status == 4 and 'warning: the following units failed: ' + SETUP + '\n' in output, (status, output)
assert configuration()['storage'] == 'clickhouse'
until(lambda: down() == DOWN, 'set-up and the server are not as a refused start leaves them: ' + json.dumps(down()))
until(lambda: len(failures(SETUP)) == len(refusals) + 1, 'set-up did not write its line: ' + json.dumps(failures(SETUP)))
assert LEFT.fullmatch(failures(SETUP)[-1]) and failures(SETUP)[:-1] == refusals and failures(SETUP)[-1] == told[0], failures(SETUP)
assert {unit: begun(unit) for unit in runs} == runs and all(show(unit, 'ActiveState') == 'inactive' for unit in runs), {unit: ended(unit) for unit in runs}
milestone('after-going-back-a-start-of-the-clickhouse-generation-is-refused-as-a-store-that-was-left')

# A second migration, for the unit named for an unreachable target where it is for: a retired store whose ClickHouse
# server is away, and the file of its password gone. The target that was left is emptied as the README says for the
# managed provider: its administrator drops the database, and the key's unit makes it again, empty.
host.succeed("printf 'header = \"X-ClickHouse-Key: %s\"\\n' \"$(cat " + shlex.quote(ADMIN) + ")\" | curl -sS -f -K - -H 'X-ClickHouse-User: ponygirls_provider' "
    + "--data-binary 'DROP DATABASE haystack SYNC' 'http://127.0.0.1:18123/'")
host.succeed('systemctl restart ' + CLICKHOUSE[1])
assert in_clickhouse('EXISTS TABLE control') == '0'
# The generation on PostgreSQL is activated, the fifth activation since the first run: it serves what it served, and
# starts no unit of the three either. Its server is stopped for the run, which leaves its set-up unit up: a start of
# the server from here on is judged by the server's unit alone.
standing = lambda: sorted(mark for mark in MARKS.values() if host.execute('test -d /run/' + mark)[0] == 0)
runs = {unit: begun(unit) for unit in MARKS}
host.succeed(base + '/specialisation/both-sections/bin/switch-to-configuration test')
serving(POSTGRESQL + CLICKHOUSE + [SETUP, HAYSTACK])
assert configuration()['storage'] == 'postgresql' and answers() == returned, (answers(), returned)
assert {unit: begun(unit) for unit in runs} == runs and standing() == [], {unit: begun(unit) for unit in runs}
host.succeed('systemctl stop ' + HAYSTACK)
assert show(SETUP, 'ActiveState') == 'active' and show(HAYSTACK, 'ActiveState') == 'inactive'
# The migration's unit runs from the beginning and retires PostgreSQL once more.
earlier = len(lines())
began = time.monotonic()
host.succeed('systemctl start ' + MIGRATION, timeout=900)
observed('the-second-migration', seconds=round(time.monotonic() - began))
until(lambda: any(line.startswith('haystack migrate-store complete ') for line in lines()[earlier:]), 'the second run did not write its last line: ' + json.dumps(lines()[earlier:]))
second = lines()[earlier:]
assert ended() == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'} and second[1] == 'haystack migrate-store target begun', (ended(), second)
assert second[-2:] == ['haystack migrate-store retire source', 'haystack migrate-store complete pieces=8'] and not any(line.startswith('haystack failure') for line in second), second
# The ClickHouse server is away: its unit is stopped, and the key's unit with it. The unit named for an unreachable
# target is started: it brings nothing of that side up, its command finds the row of the retirement and waits for the
# server, as long as a start would. While it waits, the unit's mark stands and no other; a start of the server is
# refused by the server's assertion; the unit asked for again is the same run; nothing of ClickHouse was started.
host.succeed('systemctl stop ' + CLICKHOUSE[0])
assert all(show(unit, 'ActiveState') == 'inactive' for unit in CLICKHOUSE), {unit: show(unit, 'ActiveState') for unit in CLICKHOUSE}
earlier, runs = len(lines(UNREACHABLE)), begun(UNREACHABLE)
host.succeed('systemctl start --no-block ' + UNREACHABLE)
until(lambda: REVERTED[0] in lines(UNREACHABLE)[earlier:], 'the command did not find the retirement: ' + json.dumps(lines(UNREACHABLE)[earlier:]))
running = show(UNREACHABLE, 'MainPID')
assert show(UNREACHABLE, 'ActiveState') == 'activating' and standing() == [MARKS[UNREACHABLE]], (ended(UNREACHABLE), standing())
status, output = host.execute('systemctl start ' + HAYSTACK + ' 2>&1')
assert status != 0 and REFUSED + HAYSTACK in output and show(HAYSTACK, 'ActiveState') == 'inactive', (status, output)
host.succeed('systemctl start --no-block ' + UNREACHABLE)
assert standing() == [MARKS[UNREACHABLE]] and (show(UNREACHABLE, 'MainPID'), show(UNREACHABLE, 'ActiveState')) == (running, 'activating') and begun(UNREACHABLE) == runs + 1, (standing(), ended(UNREACHABLE))
assert all(show(unit, 'ActiveState') == 'inactive' for unit in CLICKHOUSE) and not any(line.startswith('haystack revert-store target') for line in lines(UNREACHABLE)[earlier:]), lines(UNREACHABLE)[earlier:]
# The wait is not sat out here: the unit is stopped in it. Nothing was changed, the mark is gone with the unit, and
# PostgreSQL is still retired, as the next run finds.
host.succeed('systemctl stop ' + UNREACHABLE)
until(lambda: show(UNREACHABLE, 'ActiveState') in ('inactive', 'failed'), 'the stopped unit did not end')
observed('the-unit-named-for-an-unreachable-target-stopped-in-its-wait-for-the-server', lines=lines(UNREACHABLE)[earlier:], **ended(UNREACHABLE))
assert standing() == [] and not any(line.startswith('haystack revert-store target') or line.startswith('haystack revert-store source restored') for line in lines(UNREACHABLE)[earlier:])
# The same unit with the password's file gone too: it starts (the default stands in the credential's place); the
# command finds the row of the retirement, finds no password it can use and takes that at once as a target that was
# not reached, says that the target is not retired, and takes PostgreSQL back: exit status 0.
host.succeed('mv ' + shlex.quote(PASSWORD) + ' ' + shlex.quote(PASSWORD + '.away'))
earlier = len(lines(UNREACHABLE))
began = time.monotonic()
host.succeed('systemctl start ' + UNREACHABLE, timeout=900)
observed('the-unit-named-for-an-unreachable-target-on-a-retired-store-without-the-password-file', seconds=round(time.monotonic() - began), **ended(UNREACHABLE))
until(lambda: len(lines(UNREACHABLE)[earlier:]) >= 4, 'the unit did not write its lines: ' + json.dumps(lines(UNREACHABLE)[earlier:]))
went = lines(UNREACHABLE)[earlier:]
assert ended(UNREACHABLE) == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'}, ended(UNREACHABLE)
assert went[:2] == [REVERTED[0], 'haystack revert-store target not reached code=credential-file'] and went[2].startswith('haystack revert-store target not retired') and went[3:] == [REVERTED[2]], went
assert standing() == [] and manager('CREDENTIALS', UNREACHABLE) == 0 and all(show(unit, 'ActiveState') == 'inactive' for unit in CLICKHOUSE)
host.succeed('mv ' + shlex.quote(PASSWORD + '.away') + ' ' + shlex.quote(PASSWORD))
# PostgreSQL is taken back: the server of the generation in use starts on it and answers what it answered.
host.succeed('systemctl start ' + CLICKHOUSE[1])
host.succeed('systemctl start ' + HAYSTACK)
serving(POSTGRESQL + CLICKHOUSE + [SETUP, HAYSTACK])
assert configuration()['storage'] == 'postgresql' and answers() == returned, (answers(), returned)
milestone('on-a-retired-store-the-unit-named-for-an-unreachable-target-holds-its-mark-while-it-waits-and-without-the-password-file-takes-postgresql-back')

# No secret reached the journal: neither token, neither store's password, the person's password, the session's cookie.
for secret in (TOKEN, ISSUED, ALICE, COOKIE, PASSWORD, SECRETS + '/postgres-password'):
    assert host.execute('journalctl --no-pager | grep -F -q -f ' + secret)[0] != 0, secret
milestone('no-secret-in-the-journal')
