# The managed ClickHouse provider's actual Home Manager units in the user manager of a lingering user, in one owned VM.
# The consumers are explicitly synthetic; the server, the provider's script and the configuration switch are real.
import json, shlex, time

SERVER = 'ponygirls-clickhouse.service'
DATABASES = ['ponygirls-clickhouse-database-haystack.service', 'ponygirls-clickhouse-database-manure.service']
CONSUMERS = ['graph-consumer-haystack.service', 'graph-consumer-manure.service']
ADDED = ['ponygirls-clickhouse-database-blabber.service', 'graph-consumer-blabber.service']
UNITS = [SERVER] + DATABASES + CONSUMERS
URL = 'http://127.0.0.1:18123'
PREFIX = 'runuser -u alice -- env XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus '
STABLE = ['MainPID', 'ExecMainStartTimestampMonotonic', 'InvocationID', 'startCount']

def milestone(name):
    print('HM_CLICKHOUSE_UNIT_GRAPH_MILESTONE ' + name, flush=True)

def user(command):
    return home.succeed(PREFIX + command)

def ctl(command):
    return user('systemctl --user ' + command)

def snapshot(units=UNITS):
    return json.loads(user('/etc/clickhouse-graph-user/snapshot ' + ' '.join(units)))

def wait(predicate, description, units=UNITS, seconds=120):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        state = snapshot(units)
        if predicate(state):
            return state
        time.sleep(0.5)
    raise AssertionError(description + ': ' + json.dumps(snapshot(units), sort_keys=True))

def ready(consumers=CONSUMERS, databases=DATABASES, units=UNITS):
    required = [SERVER] + databases + consumers
    return wait(lambda s: all(s[u]['ActiveState'] == 'active' for u in required) and all(s[u]['InvocationID'] in s[u]['adapterStartedInvocations'] for u in consumers),
        'the provider chain did not become ready', units)

def probes(consumers=CONSUMERS, units=UNITS):
    before = snapshot(units)
    intended = {u: before[u]['InvocationID'] for u in consumers}
    assert all(before[u]['ActiveState'] == 'active' and intended[u] for u in consumers)
    ctl('kill --kill-whom=main --signal=USR1 ' + ' '.join(consumers))
    return wait(lambda s: all(s[u]['InvocationID'] == intended[u] and s[u]['probeSuccessByInvocation'].get(intended[u], 0) > before[u]['probeSuccessByInvocation'].get(intended[u], 0)
        for u in consumers), 'no fresh statement of the running consumers succeeded', units)

def stable(before, after, units):
    for unit in units:
        for field in STABLE:
            assert before[unit][field] == after[unit][field], (unit, field, before[unit][field], after[unit][field])

def asked(account, password_file, database, statement):
    key = "printf 'header = \"X-ClickHouse-Key: %%s\"\\n' \"$(cat %s)\" | " % shlex.quote(password_file) if password_file else 'true | '
    named = ('-H ' + shlex.quote('X-ClickHouse-User: ' + account) + ' ') if account else ''
    return home.succeed(key + 'curl -sS -K - -o /dev/null -w ' + shlex.quote('%{http_code} %header{x-clickhouse-exception-code}') + ' ' + named +
        '--data-binary ' + shlex.quote(statement) + ' ' + shlex.quote(URL + '/?database=' + database)).strip()

def journal_has(unit, text):
    return home.execute(PREFIX + 'journalctl --user -b --no-pager -u ' + unit + ' | grep -F -q -- ' + shlex.quote(text))[0] == 0

start_all()
home.wait_for_unit('user@1000.service', timeout=600)
home.wait_for_unit('home-manager-alice.service', timeout=600)
base = home.succeed('readlink -f /run/current-system').strip()
assert home.execute('systemctl cat ponygirls-clickhouse.service')[0] != 0 and home.execute('systemctl is-active --quiet clickhouse.service')[0] != 0
initial = ready()
probes()
milestone('boot-user-server-two-keys-and-their-consumers-ready')

listening = [line.split()[3] for line in home.succeed('ss -H -ltnp').splitlines() if 'clickhouse' in line]
assert listening == ['127.0.0.1:18123'], listening
assert home.succeed('stat -c "%U %a" ' + STATE).strip() == 'alice 700' and home.succeed('cat ' + STATE + '/ponygirls-provider-v1') == 'clickhouse-26.10\n'
assert home.succeed('stat -c "%U %a" ' + CREATED).strip() == 'alice 600'
assert asked(None, None, 'haystack', 'SELECT 1') == '401 194' and asked('default', None, 'haystack', 'SELECT 1') == '401 194'
assert asked('haystack', FIXTURES + '/haystack-password', 'haystack', 'SELECT count() FROM manure_store.graph_probe') == '403 497'
assert asked('manure_service', CREATED, 'manure_store', 'SELECT count() FROM haystack.graph_probe') == '403 497'
milestone('user-unit-one-listener-no-default-user-keys-apart')

ctl('restart ' + CONSUMERS[0])
after = ready(); probes()
stable(initial, after, [SERVER] + DATABASES + [CONSUMERS[1]])
milestone('consumer-restart-leaves-provider-and-other-key-stable')

before = snapshot()
ctl('restart ' + SERVER)
after = ready(); probes()
assert after[SERVER]['MainPID'] != before[SERVER]['MainPID'] and all(after[u]['startCount'] > before[u]['startCount'] for u in DATABASES + CONSUMERS)
milestone('explicit-server-restart-recovers-the-complete-chain')

before = snapshot()
reference = json.loads(user('/etc/clickhouse-graph-user/restart-evidence capture --scope user'))
ctl('kill --kill-whom=main --signal=KILL ' + SERVER)
wait(lambda s: s[SERVER]['ActiveState'] == 'active' and s[SERVER]['MainPID'] not in (0, before[SERVER]['MainPID']), 'the server was not started again')
after = ready(); probes()
evidence = json.loads(user('/etc/clickhouse-graph-user/restart-evidence after --scope user --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))
assert evidence['count'] > 0 and after[SERVER]['InvocationID'] != before[SERVER]['InvocationID']
# What requires the server was restarted with it, as by an explicit restart: every key's unit provisioned again after
# the server started, every consumer started again after its key.
assert all(after[u]['startCount'] > before[u]['startCount'] and after[u]['InvocationID'] != before[u]['InvocationID'] for u in DATABASES + CONSUMERS), after
started = lambda unit: after[unit]['ExecMainStartTimestampMonotonic']
assert all(started(SERVER) < started(key) < started(consumer) for key, consumer in zip(DATABASES, CONSUMERS)), {u: started(u) for u in UNITS}
milestone('server-kill-automatic-restart-and-statements-pass')

# The server dies and its next start attempt fails: another process takes its port the moment it is free. While the
# server is away no key's unit is active and no consumer runs. Once the port is free an attempt succeeds, and every
# key's unit and every consumer is started again in order, nothing having been started by hand.
before = snapshot()
reference = json.loads(user('/etc/clickhouse-graph-user/restart-evidence capture --scope user'))
home.succeed('systemd-run --unit=clickhouse-graph-port-holder /etc/clickhouse-graph-user/hold-port')
ctl('kill --kill-whom=main --signal=KILL ' + SERVER)
deadline = time.monotonic() + 120
while json.loads(user('/etc/clickhouse-graph-user/restart-evidence after --scope user --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))['count'] < 2:
    assert time.monotonic() < deadline, 'the death of the server and a failed start attempt after it were not both followed by a scheduled restart'
    time.sleep(1)
away = snapshot()
assert all(away[u]['ActiveState'] != 'active' for u in UNITS), {u: away[u]['ActiveState'] for u in UNITS}
home.succeed('systemctl stop clickhouse-graph-port-holder')
after = ready(); probes()
assert all(after[u]['startCount'] > before[u]['startCount'] and after[u]['InvocationID'] != before[u]['InvocationID'] for u in UNITS), after
started = lambda unit: after[unit]['ExecMainStartTimestampMonotonic']
assert all(started(SERVER) < started(key) < started(consumer) for key, consumer in zip(DATABASES, CONSUMERS)), {u: started(u) for u in UNITS}
milestone('server-death-then-a-failed-attempt-then-a-later-one-restarts-keys-and-consumers-in-order')

# A start attempt of the server fails while the start jobs of the keys and of their consumers wait for it: another
# process holds its port. The server is tried again by itself, and once an attempt succeeds everything that waited is
# started: every key's readiness unit and every consumer is active, and nothing was started by hand in between.
ctl('stop ' + SERVER)
wait(lambda s: all(s[u]['ActiveState'] == 'inactive' for u in UNITS), 'a manual stop did not stop the chain')
home.succeed('systemd-run --unit=clickhouse-graph-port-holder /etc/clickhouse-graph-user/hold-port')
home.wait_until_succeeds("ss -H -ltn 'sport = :18123' | grep -q 127.0.0.1", timeout=60)
before = snapshot()
reference = json.loads(user('/etc/clickhouse-graph-user/restart-evidence capture --scope user'))
ctl('start --no-block ' + ' '.join(CONSUMERS))
deadline = time.monotonic() + 120
while json.loads(user('/etc/clickhouse-graph-user/restart-evidence after --scope user --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))['count'] < 1:
    assert time.monotonic() < deadline, 'no start attempt of the server failed and was scheduled again while its port was held'
    time.sleep(1)
assert snapshot([SERVER])[SERVER]['ActiveState'] != 'active'
home.succeed('systemctl stop clickhouse-graph-port-holder')
after = ready(); probes()
assert all(after[u]['startCount'] > before[u]['startCount'] for u in UNITS)
milestone('failed-start-attempt-of-the-server-then-a-later-one-brings-keys-and-consumers-up-unaided')

ctl('stop ' + SERVER)
wait(lambda s: all(s[u]['ActiveState'] == 'inactive' for u in UNITS), 'a manual stop did not stop the chain')
ctl('start ' + SERVER)
state = wait(lambda s: s[SERVER]['ActiveState'] == 'active', 'the server did not start')
assert all(state[u]['ActiveState'] == 'inactive' for u in DATABASES + CONSUMERS)
ctl('start ' + CONSUMERS[0])
state = ready([CONSUMERS[0]], [DATABASES[0]]); probes([CONSUMERS[0]])
assert state[DATABASES[1]]['ActiveState'] == 'inactive' and state[CONSUMERS[1]]['ActiveState'] == 'inactive'
ctl('start ' + CONSUMERS[1])
ready(); probes()
milestone('manual-stop-start-policy')

# A key added by a configuration switch: Home Manager starts its units, and the server and the other keys' units are
# not restarted. Taken out again, its units go and its database and user stay.
before = snapshot()
home.succeed(base + '/specialisation/added-key/bin/switch-to-configuration test')
after = ready(CONSUMERS + [ADDED[1]], DATABASES + [ADDED[0]], UNITS + ADDED); probes(CONSUMERS + [ADDED[1]], UNITS + ADDED)
stable(before, after, UNITS)
home.succeed(base + '/bin/switch-to-configuration test')
wait(lambda s: s[ADDED[0]]['LoadState'] == 'not-found' and s[ADDED[1]]['LoadState'] == 'not-found', 'the units of the key taken out are still there', ADDED)
after = ready(); probes()
stable(before, after, UNITS)
assert asked('blabber', FIXTURES + '/blabber-password', 'blabber', 'SELECT count() FROM graph_probe') == '200'
milestone('key-added-by-a-switch-restarts-nothing-else-and-is-kept-when-taken-out')

# A state root that lost its marker is refused: the unit fails and is not started again by itself.
ctl('stop ' + SERVER)
user('mv ' + STATE + '/ponygirls-provider-v1 ' + STATE + '.marker-kept')
assert home.execute(PREFIX + 'systemctl --user start ' + SERVER)[0] != 0
time.sleep(8)
state = snapshot([SERVER])[SERVER]
assert state['ActiveState'] == 'failed' and state['NRestarts'] == 0, state
assert journal_has(SERVER, 'refusing adoption of an unmarked state root')
user('mv ' + STATE + '.marker-kept ' + STATE + '/ponygirls-provider-v1')
ctl('start ' + ' '.join(CONSUMERS))
ready(); probes()
milestone('unmarked-state-root-fails-the-unit-for-good')

for file in (FIXTURES + '/haystack-password', FIXTURES + '/blabber-password', CREATED):
    assert home.execute('journalctl -b --no-pager | grep -F -q -f ' + file)[0] != 0, file
milestone('no-password-in-the-journal')
