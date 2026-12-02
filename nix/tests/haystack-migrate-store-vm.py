# The cut-over of a module-managed Haystack from PostgreSQL to ClickHouse under real systemd, in one owned VM: the native
# server, both real stores and the providers' scripts are real; every secret is generated in the guest.
import json, os, shlex, time

SETUP = 'haystack-setup.service'
HAYSTACK = 'haystack.service'
MIGRATION = 'haystack-migrate-store.service'
POSTGRESQL = ['postgresql.service', 'ponygirls-database-haystack.service']
CLICKHOUSE = ['ponygirls-clickhouse.service', 'ponygirls-clickhouse-database-haystack.service']
TOKEN, ISSUED, COOKIE, ALICE = (SECRETS + '/' + name for name in ('token', 'issued-token', 'cookie', 'alice-password'))
REFUSED = 'Assertion failed on job for '
MARKER = 'haystack failure stage=migrate code=config error=Fault message="the store is in the middle of a migration: run migrate-store again to finish it, or empty the store"'
COMPLETE = 'haystack failure stage=target code=target-complete error=StoreMigrationRefused message="the target holds a completed migration: nothing was done"'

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

def lines():
    """The command's lines in the journal of the migration's unit, of every run so far."""
    return [line for line in host.succeed('journalctl -b --no-pager -o cat _SYSTEMD_UNIT=' + MIGRATION).splitlines() if line.startswith('haystack ')]

def manager(text):
    """How often systemd wrote a line with this text about the migration's unit."""
    return sum(text in line for line in host.succeed('journalctl -b --no-pager -o cat UNIT=' + MIGRATION).splitlines())

def ended():
    return {name: show(MIGRATION, name) for name in ('ActiveState', 'Result', 'ExecMainStatus')}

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
assert interrupted[-1] in ['haystack failure stage=' + stage + ' code=interrupted error=StoreMigrationRefused message="interrupted: run the command again to go on"' for stage in ('copy', 'verify', 'complete')], interrupted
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
assert completed[-4].startswith('haystack migrate-store verify content revisions=4 writes=5 ') and completed[-3:] == ['haystack migrate-store verify answers items=3 revisions=4',
    'haystack migrate-store verify source unchanged', 'haystack migrate-store complete pieces=8'], completed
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

# No secret reached the journal: neither token, neither store's password, the person's password, the session's cookie.
for secret in (TOKEN, ISSUED, ALICE, COOKIE, PASSWORD, SECRETS + '/postgres-password'):
    assert host.execute('journalctl --no-pager | grep -F -q -f ' + secret)[0] != 0, secret
milestone('no-secret-in-the-journal')
