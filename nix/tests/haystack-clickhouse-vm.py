# Haystack's NixOS units on the managed ClickHouse provider under real systemd, in one owned VM: the native server, the
# real ClickHouse server and the provider's script are real; the token and the password are generated in the guest.
import json, shlex, time

SERVER = 'ponygirls-clickhouse.service'
KEY = 'ponygirls-clickhouse-database-haystack.service'
SETUP = 'haystack-setup.service'
HAYSTACK = 'haystack.service'
UNITS = [SERVER, KEY, SETUP, HAYSTACK]
TOKEN = SECRETS + '/token'
STABLE = ['MainPID', 'ExecMainStartTimestampMonotonic', 'InvocationID', 'startCount', 'NRestarts']

def milestone(name):
    print('HAYSTACK_CLICKHOUSE_VM_MILESTONE ' + name, flush=True)

def observed(name, **what):
    print('HAYSTACK_CLICKHOUSE_VM_OBSERVED ' + name + ' ' + json.dumps(what, sort_keys=True), flush=True)

def snapshot():
    return json.loads(server.succeed('/etc/haystack-e2e/snapshot ' + ' '.join(UNITS)))

def client(*arguments):
    return json.loads(server.succeed('/etc/haystack-e2e/client ' + ' '.join(shlex.quote(a) for a in arguments)))

def until(predicate, description, seconds=300, state=None):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(1)
    raise AssertionError(description + ': ' + json.dumps((state or snapshot)(), sort_keys=True))

def credentials(unit, machine=None):
    return sorted(line.split('=', 1)[1] for line in (machine or server).succeed('systemctl cat ' + unit).splitlines() if line.startswith('LoadCredential='))

def settled():
    """Every unit of the chain is active, no job is queued or running, and the health route answers."""
    def now():
        state = snapshot()
        if all(state[u]['ActiveState'] == 'active' for u in UNITS) and server.succeed('systemctl list-jobs --no-legend').strip() == '' and client('health') == {'ok': True, 'status': 200}:
            return state
    return until(now, 'the chain did not come up')

def stamp(unit, name):
    return int(server.succeed('systemctl show -P ' + name + ' ' + unit).strip())

def in_order():
    """The server answers before the key is provisioned; set-up starts after that, check-config before migrate; serve after set-up."""
    answered = stamp(SERVER, 'ActiveEnterTimestampMonotonic')
    provisioning, provisioned = stamp(KEY, 'InactiveExitTimestampMonotonic'), stamp(KEY, 'ActiveEnterTimestampMonotonic')
    checking, migrating, migrated = stamp(SETUP, 'InactiveExitTimestampMonotonic'), stamp(SETUP, 'ExecMainStartTimestampMonotonic'), stamp(SETUP, 'ActiveEnterTimestampMonotonic')
    serving = stamp(HAYSTACK, 'InactiveExitTimestampMonotonic')
    order = [answered, provisioning, provisioned, checking, migrating, migrated, serving]
    assert 0 < answered <= provisioning < provisioned <= checking < migrating < migrated <= serving, order
    before, migrate = server.succeed('systemctl show -P ExecStartPre ' + SETUP), server.succeed('systemctl show -P ExecStart ' + SETUP)
    assert ' check-config ' in before and 'status=0' in before and ' migrate ' in migrate and 'status=0' in migrate, (before, migrate)

def written(key, title):
    assert client('put', TOKEN, key, title) == {'code': None, 'replayed': False, 'revision': 1, 'status': 200}, key

def read(key, title):
    answer = client('get', TOKEN, key)
    assert answer == {'code': None, 'revision': 1, 'status': 200, 'title': title}, (key, answer)

def restarted(before, after, units):
    return {u: {'starts': after[u]['startCount'] - before[u]['startCount'], 'pidChanged': after[u]['MainPID'] != before[u]['MainPID']} for u in units}

def asked(user, with_password):
    """The HTTP status and the server's exception code for `SELECT 1` in the key's database, as nobody, as a named user without a secret, or with the key's password file."""
    key = "printf 'header = \"X-ClickHouse-Key: %s\"\\n' \"$(cat " + shlex.quote(PASSWORD) + ")\" | " if with_password else 'true | '
    named = ('-H ' + shlex.quote('X-ClickHouse-User: ' + user) + ' ') if user else ''
    return server.succeed(key + 'curl -sS -K - -o /dev/null -w ' + shlex.quote('%{http_code} %header{x-clickhouse-exception-code}') + ' ' + named
        + "--data-binary 'SELECT 1' 'http://127.0.0.1:18123/?database=haystack'").strip()

def stored():
    """Rows of the engine's log in the key's database, counted as the key's restricted user (the password reaches curl in its configuration on standard input)."""
    return int(server.succeed("printf 'header = \"X-ClickHouse-Key: %s\"\\n' \"$(cat " + shlex.quote(PASSWORD) + ")\" | curl -sS -f -K - -H 'X-ClickHouse-User: haystack' "
        + "--data-binary 'SELECT count() FROM control' 'http://127.0.0.1:18123/?database=haystack'").strip())

# A host that serves on PostgreSQL is given, in one activation, the ClickHouse provider (which creates the key's
# password seconds later) and Haystack's `clickhouse` section, PostgreSQL staying selected. The activation restarts
# Haystack's units, whose configuration changed: they need nothing of the store that is not selected, so the service
# is serving afterwards without a start by hand, and reads what was written before.
POSTGRESQL = ['postgresql.service', 'ponygirls-database-haystack.service', SETUP, HAYSTACK]
def state_of(units):
    return json.loads(switching.succeed('/etc/haystack-e2e/snapshot ' + ' '.join(units)))
def api(*arguments):
    return json.loads(switching.succeed('/etc/haystack-e2e/client ' + ' '.join(shlex.quote(a) for a in arguments)))
def serving(units):
    def now():
        state = state_of(units)
        if all(state[u]['ActiveState'] == 'active' for u in units) and switching.succeed('systemctl list-jobs --no-legend').strip() == '' and api('health') == {'ok': True, 'status': 200}:
            return state
    return until(now, 'the service did not come up', state=lambda: state_of(units))
switching.start()
switching.wait_for_unit('multi-user.target', timeout=900)
before = serving(POSTGRESQL)
assert api('put', TOKEN, 'e2e:on-postgresql', 'written on PostgreSQL') == {'code': None, 'replayed': False, 'revision': 1, 'status': 200}
assert switching.execute('test -e ' + PASSWORD)[0] != 0 and switching.execute('systemctl cat ' + SERVER)[0] != 0
switching.succeed('/run/current-system/specialisation/clickhouse-section/bin/switch-to-configuration test')
after = serving(POSTGRESQL + [SERVER, KEY])
observed('switch-that-adds-the-clickhouse-section', starts={u: after[u]['startCount'] - before[u]['startCount'] for u in POSTGRESQL})
assert api('get', TOKEN, 'e2e:on-postgresql') == {'code': None, 'revision': 1, 'status': 200, 'title': 'written on PostgreSQL'}
assert api('put', TOKEN, 'e2e:after-the-switch', 'written after the switch') == {'code': None, 'replayed': False, 'revision': 1, 'status': 200}
# The configuration in use names both stores; its units hold PostgreSQL's password and not ClickHouse's, which the
# key's unit has created by now.
configuration = json.loads(switching.succeed('cat "$(systemctl cat ' + HAYSTACK + " | grep -o '/nix/store/[^ ]*-haystack-server.json' | head -1)\""))
assert configuration['storage'] == 'postgresql' and configuration['clickhouse']['passwordFile'] == '$CREDENTIALS_DIRECTORY/clickhouse-password' and 'database' in configuration, sorted(configuration)
for unit in (SETUP, HAYSTACK):
    assert [entry.split(':', 1)[0] for entry in credentials(unit, switching)] == ['database-password', 'haystack-hash-e2e-vm'], (unit, credentials(unit, switching))
assert switching.succeed('ls /run/credentials/' + HAYSTACK).split() == ['database-password', 'haystack-hash-e2e-vm']
assert switching.execute('test -e ' + PASSWORD)[0] == 0
switching.shutdown()
milestone('serving-on-postgresql-survives-the-activation-that-adds-the-clickhouse-section')

server.start()
server.wait_for_unit('multi-user.target', timeout=900)
initial = settled()
in_order()
milestone('boot-units-in-order-and-health-answers')

# What runs: Haystack's own dynamic user with the store's password as a loaded credential; nothing of PostgreSQL.
assert server.succeed('systemctl show -P User ' + HAYSTACK).strip() == 'haystack'
loaded = credentials(HAYSTACK)
assert loaded == sorted(['clickhouse-password:' + PASSWORD, 'haystack-hash-e2e-vm:' + TOKEN + '.sha256']) and loaded == credentials(SETUP), loaded
# In the running unit's credential directory: the names, never the contents.
assert server.succeed('ls /run/credentials/' + HAYSTACK).split() == ['clickhouse-password', 'haystack-hash-e2e-vm']
for absent in ('postgresql.service', 'haystack-backup.service', 'haystack-backup.timer'):
    assert server.execute('systemctl cat ' + absent)[0] != 0, absent
assert server.succeed('stat -c "%U %a" ' + PASSWORD).strip() == 'ponygirls-clickhouse 600'

# The API with the configured token: an item is written and read back, and it is in the ClickHouse database.
empty = stored()
assert client('put-without-token', 'e2e:anonymous') == {'code': 'unauthorized', 'status': 401}
assert client('get', TOKEN, 'e2e:boot') == {'code': 'not-found', 'revision': None, 'status': 404, 'title': None}
written('e2e:boot', 'written at the first boot')
read('e2e:boot', 'written at the first boot')
assert stored() > empty, (empty, stored())
milestone('item-written-and-read-through-the-api-with-a-configured-token')

# The native server made that write and that read signed in as the key's restricted user with the loaded password
# file: its configuration names that user and that file and no other store, and the ClickHouse server answers no
# statement without a secret (it has no account without one), nor the key's user without its password.
configuration = json.loads(server.succeed('cat "$(systemctl cat ' + HAYSTACK + " | grep -o '/nix/store/[^ ]*-haystack-server.json' | head -1)\""))
# (The PostgreSQL section beside it names a database and a password file that do not exist: nothing needed them.)
assert configuration['storage'] == 'clickhouse' and configuration['database']['passwordFile'] == '$CREDENTIALS_DIRECTORY/database-password', sorted(configuration)
assert server.execute('test -e ' + SECRETS + '/absent-postgres-password')[0] != 0
assert configuration['clickhouse'] == {'url': 'http://127.0.0.1:18123', 'database': 'haystack', 'user': 'haystack', 'passwordFile': '$CREDENTIALS_DIRECTORY/clickhouse-password'}, configuration['clickhouse']
assert asked(None, False) == '401 194' and asked('default', False) == '401 194' and asked('haystack', False) == '403 516', (asked(None, False), asked('default', False), asked('haystack', False))
assert asked('haystack', True) == '200'
milestone('the-native-server-signs-in-as-the-restricted-user-with-its-password-file')

# How systemd supervises a start: set-up is a oneshot without a start timeout; the server's unit sets no Type and has
# no readiness protocol (systemd's default: exec here, simple on older versions), so it is started for systemd once
# its process runs, and nothing times out a start that takes long before it listens.
supervision = {unit: {name: server.succeed('systemctl show -P ' + name + ' ' + unit).strip() for name in ('Type', 'TimeoutStartUSec')} for unit in (SETUP, HAYSTACK)}
observed('supervision-of-a-start', **supervision)
assert supervision[SETUP] == {'Type': 'oneshot', 'TimeoutStartUSec': 'infinity'} and supervision[HAYSTACK]['Type'] in ('exec', 'simple'), supervision

# A ClickHouse server that does not answer for a while (its process stopped by a signal, its unit untouched): the
# same Haystack process keeps running, answers 503 for what needs the store, and answers again once the server does.
before = snapshot()
server.succeed('systemctl kill --kill-whom=main --signal=STOP ' + SERVER)
assert client('health') == {'ok': True, 'status': 200}
until(lambda: client('get', TOKEN, 'e2e:boot')['status'] == 503, 'a read was not answered 503 while the ClickHouse server did not answer')
assert client('health') == {'ok': True, 'status': 200}
server.succeed('systemctl kill --kill-whom=main --signal=CONT ' + SERVER)
until(lambda: client('get', TOKEN, 'e2e:boot')['status'] == 200, 'reads did not come back once the ClickHouse server answered again')
read('e2e:boot', 'written at the first boot')
after = snapshot()
for unit in UNITS:
    for field in STABLE:
        assert before[unit][field] == after[unit][field], (unit, field, before[unit][field], after[unit][field])
written('e2e:after-silence', 'written after the server was silent')
observed('clickhouse-silent-then-answering', haystackPid=after[HAYSTACK]['MainPID'] == before[HAYSTACK]['MainPID'], haystackRestarts=after[HAYSTACK]['NRestarts'])
milestone('clickhouse-silent-same-haystack-process-answers-503-then-again')

# A restart of the ClickHouse server's unit. Haystack's units require the key's readiness unit, which requires the
# server: systemd restarts the key's unit, set-up (check-config and migrate again) and the server process with it.
before = snapshot()
server.succeed('systemctl restart ' + SERVER)
after = settled()
in_order()
observed('clickhouse-unit-restart', **restarted(before, after, UNITS))
assert all(after[u]['startCount'] > before[u]['startCount'] for u in UNITS), restarted(before, after, UNITS)
assert after[SERVER]['MainPID'] != before[SERVER]['MainPID'] and after[HAYSTACK]['MainPID'] != before[HAYSTACK]['MainPID']
assert after[HAYSTACK]['NRestarts'] == before[HAYSTACK]['NRestarts']
read('e2e:boot', 'written at the first boot')
read('e2e:after-silence', 'written after the server was silent')
written('e2e:after-restart', 'written after the restart')
read('e2e:after-restart', 'written after the restart')
milestone('clickhouse-unit-restart-restarts-the-chain-and-the-items-are-there')

# The ClickHouse server's process is killed: systemd starts it again by itself, and what requires it with it.
before = snapshot()
server.succeed('systemctl kill --kill-whom=main --signal=KILL ' + SERVER)
until(lambda: snapshot()[SERVER]['MainPID'] not in (0, before[SERVER]['MainPID']), 'the ClickHouse server was not started again')
after = settled()
in_order()
observed('clickhouse-server-killed', **restarted(before, after, UNITS))
assert all(after[u]['startCount'] > before[u]['startCount'] for u in UNITS), restarted(before, after, UNITS)
read('e2e:after-restart', 'written after the restart')
written('e2e:after-kill', 'written after the kill')
milestone('clickhouse-server-killed-automatic-restart-brings-the-chain-back')

# A boot whose first start attempt of the ClickHouse server fails: the server is tried again by itself, and the boot
# ends with the key provisioned, set-up done and Haystack serving what was written before, nothing started by hand.
server.succeed('touch ' + ARMED + ' && sync')
server.shutdown()
server.start()
server.wait_for_unit(HAYSTACK, timeout=900)
after = settled()
in_order()
assert server.succeed('test -e ' + FAILED + ' && echo failed').strip() == 'failed'
assert after[SERVER]['restartScheduledCount'] >= 1 and after[SERVER]['NRestarts'] >= 1, after[SERVER]
assert all(after[u]['startCount'] == 1 for u in (KEY, SETUP, HAYSTACK)), {u: after[u]['startCount'] for u in UNITS}
observed('boot-with-a-failed-first-start-attempt', serverRestarts=after[SERVER]['NRestarts'], starts={u: after[u]['startCount'] for u in UNITS})
for key, title in (('e2e:boot', 'written at the first boot'), ('e2e:after-restart', 'written after the restart'), ('e2e:after-kill', 'written after the kill')):
    read(key, title)
written('e2e:second-boot', 'written at the second boot')
read('e2e:second-boot', 'written at the second boot')
milestone('boot-with-a-failed-first-start-attempt-ends-with-haystack-serving')

# Neither secret reached the journal of either boot.
for secret in (TOKEN, PASSWORD):
    assert server.execute('journalctl --no-pager | grep -F -q -f ' + secret)[0] != 0, secret
milestone('no-secret-in-the-journal')
