# What follows an end of the provider's server process, by the unit's declared policy, under real systemd. The server's
# process is a stand-in that reports readiness and then stays, dies or ends cleanly as the test's flags say.
import json, time

SERVER = 'ponygirls-clickhouse.service'
KEY = 'ponygirls-clickhouse-database-probe.service'
CONSUMER = 'restart-policy-consumer.service'
UNITS = [SERVER, KEY, CONSUMER]

def milestone(name):
    print('CLICKHOUSE_RESTART_POLICY_MILESTONE ' + name, flush=True)

def observed(name, **what):
    print('CLICKHOUSE_RESTART_POLICY_OBSERVED ' + name + ' ' + json.dumps(what, sort_keys=True), flush=True)

def snapshot():
    return json.loads(server.succeed('/etc/restart-policy/snapshot ' + ' '.join(UNITS)))

def until(predicate, description, seconds=180):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(0.5)
    raise AssertionError(description + ': ' + json.dumps(snapshot(), sort_keys=True))

def up():
    def now():
        state = snapshot()
        if all(state[u]['ActiveState'] == 'active' for u in UNITS) and server.succeed('systemctl list-jobs --no-legend').strip() == '':
            return state
    return until(now, 'the chain did not come up')

def uptime():
    return float(server.succeed('cut -d" " -f1 /proc/uptime'))

def flag(name, present):
    server.succeed(('touch ' if present else 'rm -f ') + FLAGS + '/' + name)

def ended(signal):
    """The server's process is ended by a signal; the seconds until its unit has a new main process, and the state then."""
    before, at = snapshot(), uptime()
    server.succeed('systemctl kill --kill-whom=main --signal=' + signal + ' ' + SERVER)
    after = until(lambda: (lambda s: s if s[SERVER]['MainPID'] not in (0, before[SERVER]['MainPID']) else None)(snapshot()), 'the server was not started again after ' + signal)
    return after[SERVER]['ExecMainStartTimestampMonotonic'] / 1e6 - at, before

start_all()
server.wait_for_unit('multi-user.target', timeout=600)
up()
limit = {name: server.succeed('systemctl show -P ' + name + ' ' + SERVER).strip() for name in ('StartLimitIntervalUSec', 'StartLimitBurst', 'RestartUSec', 'Restart')}
assert limit == {'StartLimitIntervalUSec': '1min', 'StartLimitBurst': '20', 'RestartUSec': '5s', 'Restart': 'on-failure'}, limit
assert server.succeed('systemctl show -P StartLimitIntervalUSec ' + KEY).strip() == '0'
milestone('boot')

# With the key's unit up, an end of the process is followed by a start whatever the end was: a kill, and an end that
# systemd counts as clean (SIGTERM), after which Restart=on-failure alone starts nothing. The key and its consumer
# are restarted with the server. No pause of RestartSec: the key's restart holds a start job for the server.
for signal in ('KILL', 'TERM'):
    seconds, before = ended(signal)
    after = up()
    assert all(after[u]['startCount'] == before[u]['startCount'] + 1 for u in UNITS), (signal, {u: after[u]['startCount'] - before[u]['startCount'] for u in UNITS})
    observed('process-ended-with-the-key-up', signal=signal, secondsUntilTheNextStart=round(seconds, 2))
milestone('with-a-key-up-any-end-of-the-process-is-followed-by-a-start-at-once')

# With no key's unit up, only Restart=on-failure acts: a kill is followed by a start after RestartSec and the key stays
# down; a clean end is followed by nothing.
server.succeed('systemctl stop ' + KEY)
state = snapshot()
assert state[SERVER]['ActiveState'] == 'active' and state[KEY]['ActiveState'] == 'inactive' and state[CONSUMER]['ActiveState'] == 'inactive', state
seconds, before = ended('KILL')
observed('process-killed-with-no-key-up', secondsUntilTheNextStart=round(seconds, 2))
assert seconds >= 5, seconds
until(lambda: snapshot()[SERVER]['ActiveState'] == 'active', 'the server did not become active')
state = snapshot()
assert state[KEY]['ActiveState'] == 'inactive' and state[CONSUMER]['ActiveState'] == 'inactive', state
server.succeed('systemctl kill --kill-whom=main --signal=TERM ' + SERVER)
until(lambda: snapshot()[SERVER]['ActiveState'] == 'inactive', 'the server did not end')
time.sleep(12)
state = snapshot()
assert all(state[u]['ActiveState'] == 'inactive' for u in UNITS) and server.succeed('systemctl list-jobs --no-legend').strip() == '', state
server.succeed('systemctl start ' + CONSUMER)
up()
milestone('with-no-key-up-a-kill-is-followed-by-a-start-after-the-pause-and-a-clean-end-by-none')

# A stop of the unit stops the key and its consumer first, and no start follows.
server.succeed('systemctl stop ' + SERVER)
time.sleep(12)
state = snapshot()
assert all(state[u]['ActiveState'] == 'inactive' for u in UNITS) and server.succeed('systemctl list-jobs --no-legend').strip() == '', state
milestone('a-stop-of-the-unit-is-followed-by-no-start')

# Start attempts that fail are tried again every RestartSec for as long as the cause lasts, here for more than the
# start limit's interval and more attempts than its burst would hold at a faster pace: the limit does not end them,
# and the attempt after the cause has passed brings the key and the consumer up, nothing started by hand.
flag('fail-to-start', True)
before = snapshot()
server.succeed('systemctl start --no-block ' + CONSUMER)
began = uptime()
until(lambda: uptime() - began >= 75, 'waiting', seconds=200)
state = snapshot()
attempts = state[SERVER]['restartScheduledCount'] - before[SERVER]['restartScheduledCount']
observed('failing-start-attempts', seconds=round(uptime() - began, 1), restartsScheduled=attempts, state=state[SERVER]['ActiveState'], sub=state[SERVER]['SubState'])
assert state[SERVER]['ActiveState'] == 'activating' and 10 <= attempts <= 16, (attempts, state[SERVER])
assert state[KEY]['ActiveState'] == 'inactive' and state[CONSUMER]['ActiveState'] == 'inactive', state
flag('fail-to-start', False)
up()
milestone('failing-start-attempts-are-not-ended-by-the-start-limit')

# A server that dies whenever its key is being provisioned, round after round: each round is a start at once, which
# costs two start requests (the key's restart asks for the start while the unit waits for its own restart, and the
# hurried restart asks again), and a restart of the key. The start limit's twenty requests are ten rounds: the next
# request is refused, the unit is failed for good, and the waiting jobs of the key and the consumer end with it.
time.sleep(65)
before, began = snapshot(), uptime()
flag('die-when-ready', True)
server.succeed('systemctl kill --kill-whom=main --signal=KILL ' + SERVER)
state = until(lambda: (lambda s: s if s[SERVER]['ActiveState'] == 'failed' else None)(snapshot()), 'the start limit did not end the loop', seconds=400)
lasted = uptime() - began
rounds = state[SERVER]['startCount'] - before[SERVER]['startCount']
result = server.succeed('systemctl show -P Result ' + SERVER).strip()
observed('server-dying-when-ready', rounds=rounds, seconds=round(lasted, 1), result=result, keyStarts=state[KEY]['startCount'] - before[KEY]['startCount'])
assert result == 'start-limit-hit', result
assert rounds == 10 and lasted < 60, (rounds, lasted)
time.sleep(12)
state = snapshot()
assert state[SERVER]['ActiveState'] == 'failed' and state[KEY]['ActiveState'] != 'active' and state[CONSUMER]['ActiveState'] != 'active', state
assert server.succeed('systemctl list-jobs --no-legend').strip() == ''
assert server.execute('journalctl -b --no-pager -u ' + SERVER + ' | grep -F -q "Start request repeated too quickly"')[0] == 0
for unit in (KEY, CONSUMER):
    assert server.execute('journalctl -b --no-pager | grep -F -q "' + unit + ': Job ' + unit + '/start failed with result \'dependency\'"')[0] == 0, unit
milestone('a-server-dying-when-ready-is-ended-by-the-start-limit')

# What an operator does: the cause removed, the counter cleared, and what was running started again.
flag('die-when-ready', False)
server.fail('systemctl start ' + CONSUMER)
server.succeed('systemctl reset-failed ' + SERVER)
server.succeed('systemctl start ' + CONSUMER)
up()
milestone('after-reset-failed-a-start-of-the-consumer-brings-the-chain-up')
