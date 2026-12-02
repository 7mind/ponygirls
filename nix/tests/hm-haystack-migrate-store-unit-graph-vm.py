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

# With the server stopped, a start of the migration's unit brings up both stores' readiness units before its command
# runs. While it runs, a start of the server is refused. It ends with its command's exit status, its lines in the journal.
ctl('stop ' + HAYSTACK)
ctl('stop ' + ' '.join(STORES))
assert all(show(unit, 'ActiveState') == 'inactive' for unit in STORES + [HAYSTACK])
fixture('hold', '')
fixture('exit-status', '3')
ctl('start --no-block ' + MIGRATION)
until(lambda: runs() == 1, 'the migration did not start')
assert show(MIGRATION, 'ActiveState') == 'activating' and all(show(unit, 'ActiveState') == 'active' for unit in STORES)
began = int(show(MIGRATION, 'ExecMainStartTimestampMonotonic'))
assert all(0 < int(show(unit, 'ActiveEnterTimestampMonotonic')) <= began for unit in STORES), began
assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive'
fixture('hold')
until(lambda: show(MIGRATION, 'ActiveState') == 'failed', 'the migration did not end')
assert ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '3'}, ended()
assert said(MIGRATION) == ['migrate-store', 'migrate-store ends with status 3'], said(MIGRATION)
milestone('a-start-brings-up-both-stores-the-server-is-refused-meanwhile-and-the-unit-ends-with-the-commands-status')

# Started again after a failure, with nothing reset, it runs again; a run that succeeds leaves the unit inactive.
fixture('exit-status', '0')
ctl('start ' + MIGRATION)
assert runs() == 2 and said(MIGRATION)[-1] == 'migrate-store ends with status 0' and show(MIGRATION, 'ActiveState') == 'inactive'
# A restart of a store's readiness unit starts no run, and neither does a start of the server.
ctl('restart ' + ' '.join(STORES))
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK, *STORES)
assert runs() == 2 and show(MIGRATION, 'ActiveState') == 'inactive'
milestone('started-again-after-a-failure-it-runs-and-nothing-else-starts-it')

# A switch to a generation in which the unit's file differs (the heap bound) does not start a unit whose last run
# failed. The server, whose file differs too, is restarted by the switch and runs under the bound.
ctl('stop ' + HAYSTACK)
fixture('exit-status', '1')
assert 'failed' in refused('start ' + MIGRATION) and runs() == 3 and ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
home.succeed(base + '/specialisation/heap-bound/bin/switch-to-configuration test')
until(lambda: said(HAYSTACK)[-1] == '-Xmx64m serve' and show(HAYSTACK, 'ActiveState') == 'active', 'the server did not start under the heap bound: ' + json.dumps(said(HAYSTACK)))
assert ' -Xmx64m serve ' in show(HAYSTACK, 'ExecStart') and ' -Xmx64m migrate-store ' in show(MIGRATION, 'ExecStart') and '-Xmx' not in show(MIGRATE, 'ExecStart')
assert runs() == 3, said(MIGRATION)
# Under the bound the command line of a run holds it before the command.
ctl('stop ' + HAYSTACK)
fixture('exit-status', '0')
fixture('hold', '')
ctl('start --no-block ' + MIGRATION)
until(lambda: runs() == 4, 'the migration did not start under the heap bound')
assert said(MIGRATION)[-1] == '-Xmx64m migrate-store'
# A switch back, which changes the unit's file again, leaves the running unit as it is: the same process, not stopped
# and not started anew. It does not start the server, which the operator stopped, either: its start is refused.
running = show(MIGRATION, 'MainPID')
home.succeed(base + '/bin/switch-to-configuration test')
until(lambda: ' -Xmx' not in show(MIGRATION, 'ExecStart'), 'the switch back did not load the unit files')
assert (show(MIGRATION, 'MainPID'), show(MIGRATION, 'ActiveState')) == (running, 'activating') and runs() == 4, said(MIGRATION)
assert show(HAYSTACK, 'ActiveState') != 'active' and said(HAYSTACK)[-1] == '-Xmx64m serve', (show(HAYSTACK, 'ActiveState'), said(HAYSTACK))
fixture('hold')
until(lambda: show(MIGRATION, 'ActiveState') == 'inactive', 'the migration did not end')
assert said(MIGRATION)[-1] == 'migrate-store ends with status 0' and runs() == 4
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
assert said(HAYSTACK)[-1] == 'serve'
milestone('a-switch-neither-starts-a-failed-migration-nor-touches-a-running-one')
