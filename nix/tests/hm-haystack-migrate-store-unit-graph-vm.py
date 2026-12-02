# The unit of Haystack's migration between the stores as the Home Manager module renders it, in the user manager of a
# lingering user, in one owned VM. The server's executable and the stores' readiness units are explicitly synthetic;
# the units, their dependencies and assertions, the user manager and the configuration switch are real.
import json, shlex, time

SETUP = 'ivm-services-setup.service'
MIGRATE = 'ivm-haystack-migrate.service'
HAYSTACK = 'ivm-haystack.service'
MIGRATION = 'ivm-haystack-migrate-store.service'
STORES = ['graph-store-postgresql.service', 'graph-store-clickhouse.service']
PREFIX = 'runuser -u alice -- env XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus '
REFUSED = 'Assertion failed on job for '

def milestone(name):
    print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_MILESTONE ' + name, flush=True)

def user(command):
    return home.succeed(PREFIX + command)

def ctl(command):
    return user('systemctl --user ' + command)

def refused(command):
    """A systemctl request that fails: its exit status and what it printed."""
    status, output = home.execute(PREFIX + 'systemctl --user ' + command + ' 2>&1')
    assert status != 0, (command, output)
    return output

def show(unit, name):
    return ctl('show -P ' + name + ' ' + unit).strip()

def until(predicate, description, seconds=120):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(0.5)
    raise AssertionError(description)

def active(*units):
    return until(lambda: all(show(unit, 'ActiveState') == 'active' for unit in units) and ctl('list-jobs --no-legend').strip() == '', 'not active: ' + ' '.join(units))

def said(unit):
    """The stand-in's lines in a unit's journal: one for each command it was started with, and one for each end of a migrate-store."""
    return [line.split(': ', 1)[1] for line in user('journalctl --user -b --no-pager -o cat _SYSTEMD_USER_UNIT=' + unit).splitlines() if line.startswith('stand-in haystack-server: ')]

def runs():
    return sum(line.endswith('migrate-store') for line in said(MIGRATION))

def serves():
    return sum(line.endswith('serve') for line in said(HAYSTACK))

def crashed(then):
    """The server ends with status 1 and waits for its automatic restart (5 s); `then` runs in the guest at once, inside
    that wait. Answers what `then` printed."""
    return user('sh -c ' + shlex.quote('touch ' + FIXTURES + '/crash; until [ "$(systemctl --user show -P SubState ' + HAYSTACK + ')" = auto-restart ]; do sleep 0.1; done; rm '
        + FIXTURES + '/crash; ' + then))

def ended():
    return {name: show(MIGRATION, name) for name in ('ActiveState', 'Result', 'ExecMainStatus')}

def fixture(name, content=None):
    user('rm -f ' + FIXTURES + '/' + name if content is None else 'sh -c ' + shlex.quote('printf %s ' + shlex.quote(content) + ' > ' + FIXTURES + '/' + name))

start_all()
home.wait_for_unit('user@1000.service', timeout=600)
home.wait_for_unit('home-manager-alice.service', timeout=600)
base = home.succeed('readlink -f /run/current-system').strip()
active(SETUP, MIGRATE, HAYSTACK, *STORES)

# Nothing has started the migration's unit, and nothing would: no unit or target names it, and it has no Install section.
assert runs() == 0 and show(MIGRATION, 'LoadState') == 'loaded' and show(MIGRATION, 'ActiveState') == 'inactive'
named = {name: show(MIGRATION, name) for name in ('WantedBy', 'RequiredBy', 'BoundBy', 'UpheldBy', 'TriggeredBy')}
assert named == {'WantedBy': '', 'RequiredBy': '', 'BoundBy': '', 'UpheldBy': '', 'TriggeredBy': ''} and '[Install]' not in ctl('cat ' + MIGRATION), named
services = lambda name: {unit for unit in show(MIGRATION, name).split() if unit.endswith('.service')}
assert services('Wants') == {SETUP, *STORES} and {SETUP, *STORES} <= services('After') and services('Requires') == set() and HAYSTACK not in show(MIGRATION, 'Conflicts').split()
assert show(MIGRATION, 'Type') == 'oneshot' and show(MIGRATION, 'TimeoutStartUSec') == 'infinity'
assert said(HAYSTACK) == ['serve'] and said(MIGRATE) == ['check-config', 'migrate']
milestone('boot-the-server-serves-and-nothing-starts-the-migration')

# Started while the server runs, the migration's unit is refused by the user manager; the server is not touched.
server = show(HAYSTACK, 'MainPID')
assert REFUSED + MIGRATION in refused('start ' + MIGRATION)
assert runs() == 0 and show(MIGRATION, 'ActiveState') == 'inactive' and (show(HAYSTACK, 'MainPID'), show(HAYSTACK, 'ActiveState')) == (server, 'active')
milestone('the-migration-is-refused-while-the-server-runs')

# The server ends with a failure and waits for its automatic restart: the migration's unit is refused in that wait as
# while the server runs, and the server comes back alone.
fixture('hold', '')
before = serves()
states = crashed('systemctl --user start --no-block ' + MIGRATION + '; sleep 1; systemctl --user show -P ActiveState ' + MIGRATION + '; systemctl --user show -P SubState ' + HAYSTACK).split()
waiting = {'migration': states[0], 'server': states[1]}
until(lambda: serves() == before + 1 or show(HAYSTACK, 'ActiveState') in ('inactive', 'failed'), 'the server neither came back nor stayed down', seconds=60)
after = {'migration': show(MIGRATION, 'ActiveState'), 'server': show(HAYSTACK, 'ActiveState'), 'runs': runs()}
print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_OBSERVED a-start-of-the-migration-while-the-server-waits-for-its-automatic-restart '
    + json.dumps({'in-the-wait': waiting, 'after-the-wait': after}, sort_keys=True), flush=True)
assert waiting == {'migration': 'inactive', 'server': 'auto-restart'} and after == {'migration': 'inactive', 'server': 'active', 'runs': 0}, (waiting, after)
# The automatic restart itself does not start the server while the migration's mark is there (put there by hand, since
# no run can be started in the wait): systemd tests no assertion at such a restart, the unit's own condition does.
before = serves()
crashed('mkdir "$XDG_RUNTIME_DIR/ivm-haystack-migrating"')
until(lambda: show(HAYSTACK, 'SubState') != 'auto-restart', 'the automatic restart was not made', seconds=60)
time.sleep(2)
skipped = {name: show(HAYSTACK, name) for name in ('ActiveState', 'Result', 'NRestarts')}
assert serves() == before and skipped['ActiveState'] == 'inactive' and skipped['Result'] == 'exec-condition', (skipped, said(HAYSTACK)[-2:])
user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/ivm-haystack-migrating"'))
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
# A server that runs without its mark (as one that an activation did not restart): the migration's unit asks the
# manager for the server's state before its command, and is refused.
user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/ivm-haystack-serving"'))
server = show(HAYSTACK, 'MainPID')
assert 'failed' in refused('start ' + MIGRATION) and runs() == 0 and (show(HAYSTACK, 'MainPID'), show(HAYSTACK, 'ActiveState')) == (server, 'active')
assert any('refused' in line and HAYSTACK in line for line in user('journalctl --user -b --no-pager -o cat _SYSTEMD_USER_UNIT=' + MIGRATION).splitlines())
# Both started in one request: one of the two runs, never both.
ctl('stop ' + HAYSTACK)
ctl('start --no-block ' + HAYSTACK + ' ' + MIGRATION)
time.sleep(5)
together = {'server': show(HAYSTACK, 'ActiveState'), 'migration': show(MIGRATION, 'ActiveState'), 'runs': runs()}
print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_OBSERVED both-started-in-one-request ' + json.dumps(together, sort_keys=True), flush=True)
assert not (together['server'] in ('active', 'activating') and (together['migration'] == 'activating' or together['runs'] > 0)), together
fixture('hold')
fixture('exit-status', '0')
until(lambda: show(MIGRATION, 'ActiveState') != 'activating', 'the migration did not end')
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
earlier = runs()
told = len(said(MIGRATION))
milestone('refused-in-the-wait-for-an-automatic-restart-at-that-restart-without-the-mark-and-in-one-request')

# With the server stopped, a start of the migration's unit brings up both stores' readiness units before its command
# runs. While it runs, a start of the server is refused. It ends with its command's exit status, its lines in the journal.
ctl('stop ' + HAYSTACK)
ctl('stop ' + ' '.join(STORES))
assert all(show(unit, 'ActiveState') == 'inactive' for unit in STORES + [HAYSTACK])
fixture('hold', '')
fixture('exit-status', '3')
ctl('start --no-block ' + MIGRATION)
until(lambda: runs() == earlier + 1, 'the migration did not start')
assert show(MIGRATION, 'ActiveState') == 'activating' and all(show(unit, 'ActiveState') == 'active' for unit in STORES)
began = int(show(MIGRATION, 'ExecMainStartTimestampMonotonic'))
assert all(0 < int(show(unit, 'ActiveEnterTimestampMonotonic')) <= began for unit in STORES), began
assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive'
fixture('hold')
until(lambda: show(MIGRATION, 'ActiveState') == 'failed', 'the migration did not end')
assert ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '3'}, ended()
assert said(MIGRATION)[told:] == ['migrate-store', 'migrate-store ends with status 3'], said(MIGRATION)
milestone('a-start-brings-up-both-stores-the-server-is-refused-meanwhile-and-the-unit-ends-with-the-commands-status')

# Started again after a failure, with nothing reset, it runs again; a run that succeeds leaves the unit inactive.
fixture('exit-status', '0')
ctl('start ' + MIGRATION)
assert runs() == earlier + 2 and said(MIGRATION)[-1] == 'migrate-store ends with status 0' and show(MIGRATION, 'ActiveState') == 'inactive'
# A restart of a store's readiness unit starts no run, and neither does a start of the server.
ctl('restart ' + ' '.join(STORES))
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK, *STORES)
assert runs() == earlier + 2 and show(MIGRATION, 'ActiveState') == 'inactive'
milestone('started-again-after-a-failure-it-runs-and-nothing-else-starts-it')

# A switch to a generation in which the unit's file differs (the heap bound) does not start a unit whose last run
# failed. The server, whose file differs too, is restarted by the switch and runs under the bound.
ctl('stop ' + HAYSTACK)
fixture('exit-status', '1')
assert 'failed' in refused('start ' + MIGRATION) and runs() == earlier + 3 and ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
home.succeed(base + '/specialisation/heap-bound/bin/switch-to-configuration test')
until(lambda: said(HAYSTACK)[-1] == '-Xmx64m serve' and show(HAYSTACK, 'ActiveState') == 'active', 'the server did not start under the heap bound: ' + json.dumps(said(HAYSTACK)))
assert ' -Xmx64m serve ' in show(HAYSTACK, 'ExecStart') and ' -Xmx64m migrate-store ' in show(MIGRATION, 'ExecStart') and '-Xmx' not in show(MIGRATE, 'ExecStart')
assert runs() == earlier + 3, said(MIGRATION)
# Under the bound the command line of a run holds it before the command.
ctl('stop ' + HAYSTACK)
fixture('exit-status', '0')
fixture('hold', '')
ctl('start --no-block ' + MIGRATION)
until(lambda: runs() == earlier + 4, 'the migration did not start under the heap bound')
assert said(MIGRATION)[-1] == '-Xmx64m migrate-store'
# A switch back, which changes the unit's file again, leaves the running unit as it is: the same process, not stopped
# and not started anew. It does not start the server, which the operator stopped, either: its start is refused.
running = show(MIGRATION, 'MainPID')
home.succeed(base + '/bin/switch-to-configuration test')
until(lambda: ' -Xmx' not in show(MIGRATION, 'ExecStart'), 'the switch back did not load the unit files')
assert (show(MIGRATION, 'MainPID'), show(MIGRATION, 'ActiveState')) == (running, 'activating') and runs() == earlier + 4, said(MIGRATION)
assert show(HAYSTACK, 'ActiveState') != 'active' and said(HAYSTACK)[-1] == '-Xmx64m serve', (show(HAYSTACK, 'ActiveState'), said(HAYSTACK))
fixture('hold')
until(lambda: show(MIGRATION, 'ActiveState') == 'inactive', 'the migration did not end')
assert said(MIGRATION)[-1] == 'migrate-store ends with status 0' and runs() == earlier + 4
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
assert said(HAYSTACK)[-1] == 'serve'
milestone('a-switch-neither-starts-a-failed-migration-nor-touches-a-running-one')
