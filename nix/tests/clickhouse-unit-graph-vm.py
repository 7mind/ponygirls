# The managed ClickHouse provider's actual NixOS units under real systemd, in one owned VM. The consumers are explicitly
# synthetic; the server, the provider's script, the loaded credential and switch-to-configuration are real.
import json, shlex, time

SERVER = 'ponygirls-clickhouse.service'
DATABASES = ['ponygirls-clickhouse-database-haystack.service', 'ponygirls-clickhouse-database-manure.service']
CONSUMERS = ['graph-consumer-haystack.service', 'graph-consumer-manure.service']
ADDED = ['ponygirls-clickhouse-database-blabber.service', 'graph-consumer-blabber.service']
UNITS = [SERVER] + DATABASES + CONSUMERS
URL = 'http://127.0.0.1:18123'
STATE = '/var/lib/ponygirls-clickhouse'
FIXTURES = '/etc/clickhouse-graph'
CREATED = '/var/lib/clickhouse-graph/manure-password'
STABLE = ['MainPID', 'ExecMainStartTimestampMonotonic', 'InvocationID', 'startCount']

def milestone(name):
    print('CLICKHOUSE_UNIT_GRAPH_MILESTONE ' + name, flush=True)

def snapshot(units=UNITS):
    return json.loads(server.succeed(FIXTURES + '/snapshot ' + ' '.join(units)))

def wait(predicate, description, units=UNITS, seconds=120):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        state = snapshot(units)
        if predicate(state):
            return state
        time.sleep(0.5)
    raise AssertionError(description + ': ' + json.dumps(snapshot(units), sort_keys=True))

def ready(consumers=CONSUMERS, databases=DATABASES, units=UNITS):
    """The server, the databases and the consumers are active, each consumer by a start of its current invocation."""
    required = [SERVER] + databases + consumers
    return wait(lambda s: all(s[u]['ActiveState'] == 'active' for u in required) and all(s[u]['InvocationID'] in s[u]['adapterStartedInvocations'] for u in consumers),
        'the provider chain did not become ready', units)

def probes(consumers=CONSUMERS, units=UNITS):
    """A fresh statement of each consumer's running invocation, as its key's restricted user, succeeded."""
    before = snapshot(units)
    intended = {u: before[u]['InvocationID'] for u in consumers}
    assert all(before[u]['ActiveState'] == 'active' and intended[u] for u in consumers)
    server.succeed('systemctl kill --kill-whom=main --signal=USR1 ' + ' '.join(consumers))
    return wait(lambda s: all(s[u]['InvocationID'] == intended[u] and s[u]['probeSuccessByInvocation'].get(intended[u], 0) > before[u]['probeSuccessByInvocation'].get(intended[u], 0)
        for u in consumers), 'no fresh statement of the running consumers succeeded', units)

def stable(before, after, units):
    for unit in units:
        for field in STABLE:
            assert before[unit][field] == after[unit][field], (unit, field, before[unit][field], after[unit][field])

def asked(user, password_file, database, statement):
    """The HTTP status and the server's exception code for one statement; the password reaches curl in its configuration on standard input."""
    key = "printf 'header = \"X-ClickHouse-Key: %%s\"\\n' \"$(cat %s)\" | " % shlex.quote(password_file) if password_file else 'true | '
    named = ('-H ' + shlex.quote('X-ClickHouse-User: ' + user) + ' ') if user else ''
    return server.succeed(key + 'curl -sS -K - -o /dev/null -w ' + shlex.quote('%{http_code} %header{x-clickhouse-exception-code}') + ' ' + named +
        '--data-binary ' + shlex.quote(statement) + ' ' + shlex.quote(URL + '/?database=' + database)).strip()

def journal_has(unit, text):
    return server.execute('journalctl -b --no-pager -u ' + unit + ' | grep -F -q -- ' + shlex.quote(text))[0] == 0

start_all()
server.wait_for_unit('multi-user.target', timeout=600)
base = server.succeed('readlink -f /run/current-system').strip()
initial = ready()
probes()
milestone('boot-server-two-keys-and-their-consumers-ready')

# What runs is the provider's own unit and user on the written configuration: one listener, a private marked root.
assert server.succeed('systemctl show -P User ' + SERVER).strip() == 'ponygirls-clickhouse' and server.succeed('systemctl show -P Type ' + SERVER).strip() == 'notify'
listening = [line.split()[3] for line in server.succeed('ss -H -ltnp').splitlines() if 'clickhouse' in line]
assert listening == ['127.0.0.1:18123'], listening
assert server.succeed('stat -c "%U %a" ' + STATE).strip() == 'ponygirls-clickhouse 700'
assert server.succeed('cat ' + STATE + '/ponygirls-provider-v1') == 'clickhouse-26.10\n'
assert server.succeed('stat -c "%U %a" ' + CREATED).strip() == 'ponygirls-clickhouse 600'
assert server.execute('test -e /etc/clickhouse-server')[0] != 0 and server.execute('systemctl cat clickhouse.service')[0] != 0
# The production reader of the loaded credential ran in the actual unit, before the provisioning itself.
assert journal_has(DATABASES[0], 'UNIT_GRAPH_CREDENTIAL_CONTRACT')
assert asked(None, None, 'haystack', 'SELECT 1') == '401 194' and asked('default', None, 'haystack', 'SELECT 1') == '401 194'
assert asked('haystack', None, 'haystack', 'SELECT 1') == '403 516'
assert asked('haystack', FIXTURES + '/haystack-password', 'haystack', 'SELECT count() FROM graph_probe') == '200'
assert asked('haystack', FIXTURES + '/haystack-password', 'haystack', 'SELECT count() FROM manure_store.graph_probe') == '403 497'
assert asked('manure_service', CREATED, 'manure_store', 'SELECT count() FROM haystack.graph_probe') == '403 497'
milestone('own-unit-one-listener-no-default-user-keys-apart')

# A consumer's own restart leaves the provider and the other key alone.
server.succeed('systemctl restart ' + CONSUMERS[0])
after = ready(); probes()
stable(initial, after, [SERVER] + DATABASES + [CONSUMERS[1]])
assert after[CONSUMERS[0]]['InvocationID'] != initial[CONSUMERS[0]]['InvocationID']
milestone('consumer-restart-leaves-provider-and-other-key-stable')

# An explicit restart of the server: every key is provisioned again and its consumer started again, on the same store.
before = snapshot()
server.succeed('systemctl restart ' + SERVER)
after = ready(); probes()
assert after[SERVER]['MainPID'] != before[SERVER]['MainPID']
assert all(after[u]['startCount'] > before[u]['startCount'] for u in DATABASES + CONSUMERS)
milestone('explicit-server-restart-recovers-the-complete-chain')

# The server is killed: systemd starts it again by itself, and the consumers' next statements pass.
before = snapshot()
reference = json.loads(server.succeed(FIXTURES + '/restart-evidence capture --scope system'))
server.succeed('systemctl kill --kill-whom=main --signal=KILL ' + SERVER)
wait(lambda s: s[SERVER]['ActiveState'] == 'active' and s[SERVER]['MainPID'] not in (0, before[SERVER]['MainPID']), 'the server was not started again')
after = ready(); probes()
evidence = json.loads(server.succeed(FIXTURES + '/restart-evidence after --scope system --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))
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
reference = json.loads(server.succeed(FIXTURES + '/restart-evidence capture --scope system'))
server.succeed('systemd-run --unit=clickhouse-graph-port-holder ' + FIXTURES + '/hold-port')
server.succeed('systemctl kill --kill-whom=main --signal=KILL ' + SERVER)
deadline = time.monotonic() + 120
while json.loads(server.succeed(FIXTURES + '/restart-evidence after --scope system --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))['count'] < 2:
    assert time.monotonic() < deadline, 'the death of the server and a failed start attempt after it were not both followed by a scheduled restart'
    time.sleep(1)
away = snapshot()
assert all(away[u]['ActiveState'] != 'active' for u in UNITS), {u: away[u]['ActiveState'] for u in UNITS}
server.succeed('systemctl stop clickhouse-graph-port-holder')
after = ready(); probes()
assert all(after[u]['startCount'] > before[u]['startCount'] and after[u]['InvocationID'] != before[u]['InvocationID'] for u in UNITS), after
started = lambda unit: after[unit]['ExecMainStartTimestampMonotonic']
assert all(started(SERVER) < started(key) < started(consumer) for key, consumer in zip(DATABASES, CONSUMERS)), {u: started(u) for u in UNITS}
milestone('server-death-then-a-failed-attempt-then-a-later-one-restarts-keys-and-consumers-in-order')

# A start attempt of the server fails while the start jobs of the keys and of their consumers wait for it: another
# process holds its port. The server is tried again by itself, and once an attempt succeeds everything that waited is
# started: every key's readiness unit and every consumer is active, and nothing was started by hand in between.
server.succeed('systemctl stop ' + SERVER)
wait(lambda s: all(s[u]['ActiveState'] == 'inactive' for u in UNITS), 'a manual stop did not stop the chain')
server.succeed('systemd-run --unit=clickhouse-graph-port-holder ' + FIXTURES + '/hold-port')
server.wait_until_succeeds("ss -H -ltn 'sport = :18123' | grep -q 127.0.0.1", timeout=60)
before = snapshot()
reference = json.loads(server.succeed(FIXTURES + '/restart-evidence capture --scope system'))
server.succeed('systemctl start --no-block ' + ' '.join(CONSUMERS))
deadline = time.monotonic() + 120
while json.loads(server.succeed(FIXTURES + '/restart-evidence after --scope system --unit ' + SERVER + ' --cursor ' + shlex.quote(reference['cursor']) + ' --boot ' + shlex.quote(reference['bootId'])))['count'] < 1:
    assert time.monotonic() < deadline, 'no start attempt of the server failed and was scheduled again while its port was held'
    time.sleep(1)
assert snapshot([SERVER])[SERVER]['ActiveState'] != 'active'
server.succeed('systemctl stop clickhouse-graph-port-holder')
after = ready(); probes()
assert all(after[u]['startCount'] > before[u]['startCount'] for u in UNITS)
milestone('failed-start-attempt-of-the-server-then-a-later-one-brings-keys-and-consumers-up-unaided')

# A manual stop stops what requires the server; starting the server alone brings no key back; a consumer started by
# hand brings its own key's unit, and the other key's chain stays down.
server.succeed('systemctl stop ' + SERVER)
wait(lambda s: all(s[u]['ActiveState'] == 'inactive' for u in UNITS), 'a manual stop did not stop the chain')
server.succeed('systemctl start ' + SERVER)
state = wait(lambda s: s[SERVER]['ActiveState'] == 'active', 'the server did not start')
assert all(state[u]['ActiveState'] == 'inactive' for u in DATABASES + CONSUMERS)
server.succeed('systemctl start ' + CONSUMERS[0])
state = ready([CONSUMERS[0]], [DATABASES[0]]); probes([CONSUMERS[0]])
assert state[DATABASES[1]]['ActiveState'] == 'inactive' and state[CONSUMERS[1]]['ActiveState'] == 'inactive'
server.succeed('systemctl start ' + CONSUMERS[1])
ready(); probes()
milestone('manual-stop-start-policy')

# A password file that no longer matches fails the key's unit and rotates nothing; the original works again.
server.succeed('systemctl stop ' + CONSUMERS[1] + ' ' + DATABASES[1])
server.succeed('cp -p ' + CREATED + ' /root/manure-password.kept && printf "%s\\n" synthetic-replacement-not-authorized > ' + CREATED)
server.fail('systemctl start ' + DATABASES[1])
assert server.succeed('systemctl is-failed ' + DATABASES[1] + ' || true').strip() == 'failed'
assert journal_has(DATABASES[1], 'runtime authentication failed; existing user password was NOT rotated')
assert asked('manure_service', CREATED, 'manure_store', 'SELECT 1') == '403 516' and asked('manure_service', '/root/manure-password.kept', 'manure_store', 'SELECT 1') == '200'
server.succeed('cp -p /root/manure-password.kept ' + CREATED + ' && systemctl start ' + CONSUMERS[1])
ready(); probes()
milestone('replaced-password-fails-the-key-and-rotates-nothing')

# A key added by a configuration switch: its unit provisions it, while the server and the other keys' units are not
# restarted. Taken out again, its units go and its database and user stay.
before = snapshot()
server.succeed(base + '/specialisation/added-key/bin/switch-to-configuration test')
after = ready(CONSUMERS + [ADDED[1]], DATABASES + [ADDED[0]], UNITS + ADDED); probes(CONSUMERS + [ADDED[1]], UNITS + ADDED)
stable(before, after, UNITS)
assert asked('blabber', FIXTURES + '/blabber-password', 'blabber', 'SELECT count() FROM haystack.graph_probe') == '403 497'
server.succeed(base + '/bin/switch-to-configuration test')
after = ready(); probes()
stable(before, after, UNITS)
assert server.execute('systemctl cat ' + ADDED[0])[0] != 0
assert asked('blabber', FIXTURES + '/blabber-password', 'blabber', 'SELECT count() FROM graph_probe') == '200'
milestone('key-added-by-a-switch-restarts-nothing-else-and-is-kept-when-taken-out')

# A state root that lost its marker is refused: the unit fails and is not started again by itself.
server.succeed('systemctl stop ' + SERVER + ' && mv ' + STATE + '/ponygirls-provider-v1 /root/marker.kept')
server.fail('systemctl start ' + SERVER)
time.sleep(8)
state = snapshot([SERVER])[SERVER]
assert state['ActiveState'] == 'failed' and state['NRestarts'] == 0, state
assert journal_has(SERVER, 'refusing adoption of an unmarked state root')
server.succeed('mv /root/marker.kept ' + STATE + '/ponygirls-provider-v1 && systemctl start ' + ' '.join(CONSUMERS))
ready(); probes()
milestone('unmarked-state-root-fails-the-unit-for-good')

# No password reached the journal: neither a given one, nor the created one, nor the one that was refused.
for file in (FIXTURES + '/haystack-password', FIXTURES + '/blabber-password', CREATED):
    assert server.execute('journalctl -b --no-pager | grep -F -q -f ' + file)[0] != 0, file
assert server.execute('journalctl -b --no-pager | grep -F -q synthetic-replacement-not-authorized')[0] != 0
milestone('no-password-in-the-journal')
