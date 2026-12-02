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

def own(unit):
    """What a unit's own processes wrote to its journal."""
    return user('journalctl --user -b --no-pager -o cat _SYSTEMD_USER_UNIT=' + unit).splitlines()

def manager(unit, text):
    """How often the manager wrote a line with this text about a unit."""
    return sum(text in line for line in user('journalctl --user -b --no-pager -o cat USER_UNIT=' + unit).splitlines())

def serves():
    return sum(line.endswith('serve') for line in said(HAYSTACK))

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

# What the manager did with the starts asked since `since` (the counts of `answers` then): for each unit, whether its
# command ran, its assertion refused it, its own condition skipped it or its question to the manager refused it. Read
# from the journal, where each of these leaves its line: a start that has no answer yet has none.
def answers():
    return {'server-ran': serves(), 'server-asserted': manager(HAYSTACK, 'asserts failed'), 'server-skipped': manager(HAYSTACK, 'exec-condition'),
        'migration-ran': runs(), 'migration-asserted': manager(MIGRATION, 'asserts failed'), 'migration-refused': sum('refused' in line for line in own(MIGRATION))}

def answered(since, unit):
    now = answers()
    return sorted(name[len(unit) + 1:] for name in now if name.startswith(unit + '-') and now[name] > since[name])

# The server ends with a failure again and again and waits five seconds for each automatic restart, as one that runs
# out of memory does: the migration's unit is refused in such a wait as while the server runs. The request is made in
# the guest between two reads of the server's state, at the beginning of a wait: both must show the same wait, or the
# case says that it read too late. Then the server, no longer made to fail, comes back alone.
fixture('hold', '')
since = answers()
state = 'systemctl --user show -P SubState -P NRestarts ' + HAYSTACK + ' | tr "\\n" " "'
around = user('sh -c ' + shlex.quote('touch ' + FIXTURES + '/crash; until [ "$(systemctl --user show -P SubState ' + HAYSTACK + ')" = auto-restart ]; do sleep 0.1; done; '
    + 'before="$(' + state + ')"; systemctl --user start --no-block ' + MIGRATION + '; echo "$before|$(' + state + ')"')).split('|')
around = [' '.join(read.split()) for read in around]
until(lambda: answered(since, 'migration'), 'the manager did not answer the start of the migration')
verdict = answered(since, 'migration')
print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_OBSERVED a-start-of-the-migration-while-the-server-waits-for-its-automatic-restart '
    + json.dumps({'server-before-and-after-the-request': around, 'migration': verdict}, sort_keys=True), flush=True)
assert around[0] == around[1] and 'auto-restart' in around[0].split(), 'read too late: the request was not made within one wait of the server: ' + json.dumps(around)
assert verdict == ['asserted'] and show(MIGRATION, 'ActiveState') == 'inactive', verdict
fixture('crash')
until(lambda: show(HAYSTACK, 'SubState') == 'running', 'the server did not come back', seconds=60)
# The line of the start that stays, before the next case counts the server's lines: a start of the loop of failures
# ends with another line ('serve ends with status 1').
until(lambda: said(HAYSTACK)[-1] == 'serve', 'the server that came back wrote no line', seconds=60)
assert answered(since, 'migration') == ['asserted'] and runs() == 0
# systemd counts every start of the server, also the automatic and the skipped ones, against the unit's start limit
# (five in ten seconds by default): the count is cleared between the cases, where no later read is of what that
# clears (the restart counter and the result of the last run), so that a fast host does not meet the limit.
ctl('reset-failed ' + HAYSTACK)
# The automatic restart itself does not start the server while the migration's mark is there (put there by hand, before
# the server fails, since no run can be started beside it): systemd tests no assertion at such a restart, the unit's
# own condition does. The server is down afterwards, not failed, and nothing tries again.
user('sh -c ' + shlex.quote('mkdir "$XDG_RUNTIME_DIR/ivm-haystack-migrating"'))
since = answers()
fixture('crash', '')
until(lambda: show(HAYSTACK, 'ActiveState') in ('inactive', 'failed') or 'ran' in answered(since, 'server'), 'the server was neither left down nor started again', seconds=60)
fixture('crash')
skipped = {name: show(HAYSTACK, name) for name in ('ActiveState', 'Result')}
assert skipped == {'ActiveState': 'inactive', 'Result': 'exec-condition'} and 'ran' not in answered(since, 'server'), (skipped, answered(since, 'server'), said(HAYSTACK)[-2:])
until(lambda: answered(since, 'server') == ['skipped'], 'the manager wrote no line of the skipped start')
ctl('reset-failed ' + HAYSTACK)
user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/ivm-haystack-migrating"'))
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
# A server that runs without its mark (as one that an activation did not restart): the migration's unit asks the
# manager for the server's state before its command, and is refused.
user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/ivm-haystack-serving"'))
server = show(HAYSTACK, 'MainPID')
assert 'failed' in refused('start ' + MIGRATION) and runs() == 0 and (show(HAYSTACK, 'MainPID'), show(HAYSTACK, 'ActiveState')) == (server, 'active')
until(lambda: [line for line in own(MIGRATION) if 'refused' in line] == ["migrate-store refused: " + HAYSTACK + " is active, and the migration runs only while the server's unit is stopped (inactive or failed)"],
    'the unit did not write its refusal')
# Both started in one request: never both. Each start is waited for until the manager has answered it.
ctl('stop ' + HAYSTACK)
ctl('reset-failed ' + HAYSTACK)
since = answers()
ctl('start --no-block ' + HAYSTACK + ' ' + MIGRATION)
until(lambda: answered(since, 'server') and answered(since, 'migration') and show(HAYSTACK, 'ActiveState') != 'activating', 'the manager did not answer both starts')
together = {'server': answered(since, 'server'), 'migration': answered(since, 'migration')}
print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_OBSERVED both-started-in-one-request ' + json.dumps(together, sort_keys=True), flush=True)
assert not ('ran' in together['server'] and 'ran' in together['migration']), together
fixture('hold')
fixture('exit-status', '0')
until(lambda: show(MIGRATION, 'ActiveState') != 'activating', 'the migration did not end')
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
# A restart of the server whose start does not come (its migrate unit fails meanwhile): the stop of a restart keeps the
# server's directory, and it stays behind. The migration's unit is then refused by its assertion though the server is
# down; a start and a stop of the server take the directory away.
ctl('reset-failed ' + HAYSTACK)
fixture('fail-migrate', '')
refused('restart ' + MIGRATE + ' ' + HAYSTACK)
until(lambda: show(HAYSTACK, 'ActiveState') in ('inactive', 'failed') and ctl('list-jobs --no-legend').strip() == '', 'the restart did not end')
left = home.execute(PREFIX + 'sh -c ' + shlex.quote('test -d "$XDG_RUNTIME_DIR/ivm-haystack-serving"'))[0] == 0
before = runs()
assert left and show(HAYSTACK, 'ActiveState') == 'inactive' and REFUSED + MIGRATION in refused('start ' + MIGRATION) and runs() == before, (left, show(HAYSTACK, 'ActiveState'))
fixture('fail-migrate')
ctl('reset-failed ' + HAYSTACK)
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
ctl('stop ' + HAYSTACK)
assert home.execute(PREFIX + 'sh -c ' + shlex.quote('test -e "$XDG_RUNTIME_DIR/ivm-haystack-serving"'))[0] != 0
ctl('start ' + MIGRATION)
assert runs() == before + 1 and show(MIGRATION, 'ActiveState') == 'inactive'
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
earlier = runs()
told = len(said(MIGRATION))
milestone('refused-in-the-wait-for-an-automatic-restart-at-that-restart-without-the-mark-and-in-one-request-and-a-mark-left-behind')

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
# At no speed did the server's starts meet its start limit.
assert manager(HAYSTACK, 'Start request repeated too quickly') == 0
