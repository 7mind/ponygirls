# The unit of Haystack's migration between the stores as the Home Manager module renders it, in the user manager of a
# lingering user, in one owned VM. The server's executable and the stores' readiness units are explicitly synthetic;
# the units, their dependencies and assertions, the user manager and the configuration switch are real.
import itertools, json, shlex, time

SETUP = 'ivm-services-setup.service'
MIGRATE = 'ivm-haystack-migrate.service'
HAYSTACK = 'ivm-haystack.service'
MIGRATION = 'ivm-haystack-migrate-store.service'
# The way back: revert-store, and the same with --target-unreachable.
REVERT = 'ivm-haystack-revert-store.service'
UNREACHABLE = 'ivm-haystack-revert-store-target-unreachable.service'
TRANSFERS = [MIGRATION, REVERT, UNREACHABLE]
# Each unit's mark: a runtime directory of its own, in the user's runtime directory.
MARKS = {MIGRATION: 'ivm-haystack-migrating', REVERT: 'ivm-haystack-reverting', UNREACHABLE: 'ivm-haystack-reverting-target-unreachable'}
STORES = ['graph-store-postgresql.service', 'graph-store-clickhouse.service']
CLICKHOUSE = STORES[1]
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

def ended(unit=MIGRATION):
    return {name: show(unit, name) for name in ('ActiveState', 'Result', 'ExecMainStatus')}

def asked(unit):
    """How often a unit's command was started: the stand-in's first line of each run."""
    return sum(' ends with status ' not in line for line in said(unit))

def refusals(unit):
    """The lines of a unit's question to the manager that refused it."""
    return [line for line in own(unit) if ' refused: ' in line]

def standing():
    """The units of the migration and of the way back whose marks stand."""
    listed = user('sh -c ' + shlex.quote('cd "$XDG_RUNTIME_DIR" && for mark in ' + ' '.join(MARKS.values()) + '; do [ ! -d "$mark" ] || echo "$mark"; done')).split()
    return {unit for unit, mark in MARKS.items() if mark in listed}

def rested(*units):
    """Every unit has ended: neither starting nor stopping."""
    return all(show(unit, 'ActiveState') in ('inactive', 'failed') for unit in units)

def fixture(name, content=None):
    user('rm -f ' + FIXTURES + '/' + name if content is None else 'sh -c ' + shlex.quote('printf %s ' + shlex.quote(content) + ' > ' + FIXTURES + '/' + name))

start_all()
home.wait_for_unit('user@1000.service', timeout=600)
home.wait_for_unit('home-manager-alice.service', timeout=600)
base = home.succeed('readlink -f /run/current-system').strip()
active(SETUP, MIGRATE, HAYSTACK, *STORES)

# Nothing has started the migration's unit or a unit of the way back, and nothing would: no unit or target names one,
# and none has an Install section. Each is ordered after the setup and both stores' readiness units and wants them;
# the unit named for an unreachable target after PostgreSQL's alone, with nothing of the ClickHouse store's.
assert runs() == 0
for transfer in TRANSFERS:
    assert said(transfer) == [] and show(transfer, 'LoadState') == 'loaded' and show(transfer, 'ActiveState') == 'inactive', transfer
    named = {name: show(transfer, name) for name in ('WantedBy', 'RequiredBy', 'BoundBy', 'UpheldBy', 'TriggeredBy')}
    assert named == {'WantedBy': '', 'RequiredBy': '', 'BoundBy': '', 'UpheldBy': '', 'TriggeredBy': ''} and '[Install]' not in ctl('cat ' + transfer), (transfer, named)
    services = lambda name: {unit for unit in show(transfer, name).split() if unit.endswith('.service')}
    waited = {SETUP, STORES[0]} if transfer == UNREACHABLE else {SETUP, *STORES}
    assert services('Wants') == waited and waited <= services('After') and services('Requires') == set() and HAYSTACK not in show(transfer, 'Conflicts').split(), transfer
    assert transfer != UNREACHABLE or CLICKHOUSE not in services('After'), show(transfer, 'After')
    assert show(transfer, 'Type') == 'oneshot' and show(transfer, 'TimeoutStartUSec') == 'infinity', transfer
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
# own condition does. The server is down afterwards, not failed, and nothing tries again. The same for the mark of
# each unit of the way back: the server's condition tests the three.
for mark in MARKS.values():
    user('sh -c ' + shlex.quote('mkdir "$XDG_RUNTIME_DIR/' + mark + '"'))
    since = answers()
    fixture('crash', '')
    until(lambda: show(HAYSTACK, 'ActiveState') in ('inactive', 'failed') or 'ran' in answered(since, 'server'), 'the server was neither left down nor started again', seconds=60)
    fixture('crash')
    skipped = {name: show(HAYSTACK, name) for name in ('ActiveState', 'Result')}
    assert skipped == {'ActiveState': 'inactive', 'Result': 'exec-condition'} and 'ran' not in answered(since, 'server'), (mark, skipped, answered(since, 'server'), said(HAYSTACK)[-2:])
    until(lambda: answered(since, 'server') == ['skipped'], 'the manager wrote no line of the skipped start')
    # With the mark there a start by hand is refused by the server's assertion; without it the server starts.
    ctl('reset-failed ' + HAYSTACK)
    assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive', mark
    user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/' + mark + '"'))
    ctl('reset-failed ' + HAYSTACK)
    ctl('start ' + HAYSTACK)
    active(MIGRATE, HAYSTACK)
    until(lambda: said(HAYSTACK)[-1] == 'serve', 'the server that was started wrote no line', seconds=60)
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

# From here on the server's start limit is cleared at the head of each section, as between the cases above, so that at
# no speed the starts of a section add to those before it. Nothing below reads what that clears of the server's unit
# (its restart counter, the result of its last run, a failed state); the units whose failed state is read below are
# the migration's and the two of the way back, which are not reset.
ctl('reset-failed ' + HAYSTACK)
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

# Started again after a failure, with nothing of it reset, it runs again; a run that succeeds leaves the unit inactive.
ctl('reset-failed ' + HAYSTACK)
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
ctl('reset-failed ' + HAYSTACK)
ctl('stop ' + HAYSTACK)
fixture('exit-status', '1')
assert 'failed' in refused('start ' + MIGRATION) and runs() == earlier + 3 and ended() == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}
# The two units of the way back, which nothing has started so far, fail the same way: each ends with its command's
# exit status, and the stand-in's lines say what each asked it: revert-store, and in the unit that is named for it
# --target-unreachable after the file.
for transfer, line in ((REVERT, 'revert-store'), (UNREACHABLE, 'revert-store --target-unreachable')):
    assert said(transfer) == [], (transfer, said(transfer))
    assert 'failed' in refused('start ' + transfer) and ended(transfer) == {'ActiveState': 'failed', 'Result': 'exit-code', 'ExecMainStatus': '1'}, ended(transfer)
    until(lambda: said(transfer) == [line, 'revert-store ends with status 1'], 'the unit did not write its lines: ' + json.dumps(said(transfer)))
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK)
home.succeed(base + '/specialisation/heap-bound/bin/switch-to-configuration test')
until(lambda: said(HAYSTACK)[-1] == '-Xmx64m serve' and show(HAYSTACK, 'ActiveState') == 'active', 'the server did not start under the heap bound: ' + json.dumps(said(HAYSTACK)))
assert ' -Xmx64m serve ' in show(HAYSTACK, 'ExecStart') and ' -Xmx64m migrate-store ' in show(MIGRATION, 'ExecStart') and '-Xmx' not in show(MIGRATE, 'ExecStart')
assert ' -Xmx64m revert-store ' in show(REVERT, 'ExecStart') and '--target-unreachable' not in show(REVERT, 'ExecStart'), show(REVERT, 'ExecStart')
assert ' -Xmx64m revert-store ' in show(UNREACHABLE, 'ExecStart') and ' --target-unreachable ' in show(UNREACHABLE, 'ExecStart'), show(UNREACHABLE, 'ExecStart')
assert runs() == earlier + 3, said(MIGRATION)
assert asked(REVERT) == 1 and asked(UNREACHABLE) == 1, (said(REVERT), said(UNREACHABLE))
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

# The same for the two units of the way back, one at a time (no two of the three run together): each runs through a
# switch that changes its file, the same process, neither stopped nor started anew, and the switch starts none of the
# other two, whose last runs have ended. The first under the generation without the bound, into the one with it; the
# second back.
for transfer, generation, line in ((REVERT, base + '/specialisation/heap-bound', 'revert-store'), (UNREACHABLE, base, '-Xmx64m revert-store --target-unreachable')):
    ctl('reset-failed ' + HAYSTACK)
    ctl('stop ' + HAYSTACK)
    fixture('exit-status', '0')
    fixture('hold', '')
    before = {unit: asked(unit) for unit in TRANSFERS}
    ctl('start --no-block ' + transfer)
    until(lambda: asked(transfer) == before[transfer] + 1, 'the unit did not start: ' + transfer)
    assert said(transfer)[-1] == line and show(transfer, 'ActiveState') == 'activating', said(transfer)
    running = show(transfer, 'MainPID')
    home.succeed(generation + '/bin/switch-to-configuration test')
    until(lambda: (' -Xmx' in show(transfer, 'ExecStart')) == (generation != base), 'the switch did not load the unit files')
    assert (show(transfer, 'MainPID'), show(transfer, 'ActiveState')) == (running, 'activating'), ended(transfer)
    assert {unit: asked(unit) for unit in TRANSFERS} == {**before, transfer: before[transfer] + 1}, {unit: said(unit) for unit in TRANSFERS}
    assert show(HAYSTACK, 'ActiveState') != 'active' and standing() == {transfer}
    fixture('hold')
    until(lambda: show(transfer, 'ActiveState') == 'inactive', 'the unit did not end: ' + transfer)
    until(lambda: said(transfer)[-1] == 'revert-store ends with status 0', 'the unit did not write its last line: ' + json.dumps(said(transfer)))
    ctl('start ' + HAYSTACK)
    active(MIGRATE, HAYSTACK)
assert said(HAYSTACK)[-1] == 'serve' and ' -Xmx' not in show(HAYSTACK, 'ExecStart')
milestone('a-switch-touches-neither-unit-of-the-way-back-running-or-ended')

# The two units of the way back in the interlock. While the server runs each is refused by the user manager, and the
# server is not touched.
ctl('reset-failed ' + HAYSTACK)
server = show(HAYSTACK, 'MainPID')
before = {unit: asked(unit) for unit in TRANSFERS}
for transfer in (REVERT, UNREACHABLE):
    assert REFUSED + transfer in refused('start ' + transfer) and show(transfer, 'ActiveState') == 'inactive', transfer
assert (show(HAYSTACK, 'MainPID'), show(HAYSTACK, 'ActiveState')) == (server, 'active')
# A server that runs without its mark: each asks the manager for the server's state before its command, and is refused.
user('sh -c ' + shlex.quote('rmdir "$XDG_RUNTIME_DIR/ivm-haystack-serving"'))
for transfer in (REVERT, UNREACHABLE):
    told = len(refusals(transfer))
    assert 'failed' in refused('start ' + transfer), transfer
    until(lambda: refusals(transfer)[told:] == ["revert-store refused: " + HAYSTACK + " is active, and going back runs only while the server's unit is stopped (inactive or failed)"],
        'the unit did not write its refusal: ' + json.dumps(refusals(transfer)))
# A unit that was refused so has ended when its mark is gone again.
until(lambda: rested(REVERT, UNREACHABLE), 'a refused unit did not end')
assert {unit: asked(unit) for unit in TRANSFERS} == before and (show(HAYSTACK, 'MainPID'), show(HAYSTACK, 'ActiveState')) == (server, 'active') and standing() == set()
ctl('stop ' + HAYSTACK)
milestone('the-units-of-the-way-back-are-refused-while-the-server-runs')

# No two of the three run together. One started while another runs is refused by the manager before anything of it
# runs: neither its question to the manager nor its command writes a line. The refused start takes nothing away and
# makes nothing: the first's mark stands and no other, the first runs on, and the server is still held off, until
# the first has ended. Each of the three in turn, against each of the other two.
for first in TRANSFERS:
    ctl('reset-failed ' + HAYSTACK)
    fixture('hold', '')
    before = {unit: asked(unit) for unit in TRANSFERS}
    ctl('start --no-block ' + first)
    until(lambda: asked(first) == before[first] + 1, 'the unit did not start: ' + first)
    running = show(first, 'MainPID')
    assert show(first, 'ActiveState') == 'activating' and standing() == {first}, (ended(first), standing())
    for second in TRANSFERS:
        if second == first:
            continue
        asserted, written = manager(second, 'asserts failed'), len(own(second))
        assert REFUSED + second in refused('start ' + second), (first, second)
        until(lambda: manager(second, 'asserts failed') == asserted + 1, 'the manager wrote no line of the refused start: ' + second)
        assert len(own(second)) == written and rested(second), (first, second, own(second)[written:])
        assert standing() == {first} and (show(first, 'MainPID'), show(first, 'ActiveState')) == (running, 'activating'), (first, second, ended(first), standing())
        assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive', (first, second)
    fixture('hold')
    until(lambda: rested(first), 'the unit did not end: ' + first)
    assert standing() == set() and {unit: asked(unit) for unit in TRANSFERS} == {**before, first: before[first] + 1}, (first, {unit: said(unit) for unit in TRANSFERS})
    # With the first ended and the mark gone, the server starts.
    ctl('start ' + HAYSTACK)
    active(MIGRATE, HAYSTACK)
    ctl('stop ' + HAYSTACK)
milestone('one-of-the-three-started-while-another-runs-is-refused-and-takes-nothing-away')

# Two of the three started in one request, in either order, and all three: each start has one answer (its command
# ran, its assertion refused it, or its question to the manager refused it), at most one command runs, and a command
# that runs has its unit's mark, which holds the server off: read when every unit that did not run has ended and
# taken its own mark with it. No mark is left when all have ended.
def counted():
    return {unit: {'ran': asked(unit), 'asserted': manager(unit, 'asserts failed'), 'refused': len(refusals(unit))} for unit in TRANSFERS}

def answer(since, units):
    now = counted()
    return {unit: sorted(name for name in now[unit] if now[unit][name] > since[unit][name]) for unit in units}

for together in list(itertools.permutations(TRANSFERS, 2)) + [tuple(TRANSFERS)]:
    ctl('reset-failed ' + HAYSTACK)
    fixture('hold', '')
    since = counted()
    ctl('start --no-block ' + ' '.join(together))
    until(lambda: all(answer(since, together).values()), 'the manager did not answer every start: ' + json.dumps(answer(since, together)))
    ran = [unit for unit in together if 'ran' in answer(since, together)[unit]]
    until(lambda: rested(*(unit for unit in together if unit not in ran)), 'a unit that did not run did not end')
    outcome = answer(since, together)
    print('HM_HAYSTACK_MIGRATE_STORE_UNIT_GRAPH_OBSERVED started-in-one-request ' + json.dumps({'order': together, 'answers': outcome, 'marks': sorted(standing())}, sort_keys=True), flush=True)
    assert all(len(found) == 1 for found in outcome.values()) and [unit for unit in together if 'ran' in outcome[unit]] == ran and len(ran) <= 1, outcome
    if ran:
        assert standing() == {ran[0]} and show(ran[0], 'ActiveState') == 'activating', (outcome, ended(ran[0]), standing())
        assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive', outcome
    fixture('hold')
    until(lambda: rested(*together), 'the units did not end')
    assert standing() == set() and answer(since, together) == outcome, (outcome, answer(since, together), standing())
milestone('of-the-three-started-in-one-request-at-most-one-runs-and-never-without-the-mark')

# The interleaving that one mark shared by the three left open: two started together, one of them refused, and the
# refused one started again while the other runs. Here one request starts the plain unit of the way back and the unit
# named for an unreachable target while the ClickHouse store's readiness unit is being started: the plain unit waits
# for that start, so the other is taken up first and runs, every time. When the plain unit's start is taken up, and
# when it is asked for again, it finds the runner's mark and is refused by its assertion: it makes no mark and has no
# end, the runner's mark stands, the runner runs on, and the server is refused.
ctl('reset-failed ' + HAYSTACK)
ctl('stop ' + CLICKHOUSE)
fixture('clickhouse-readiness-hangs', '')
fixture('hold', '')
before = {unit: asked(unit) for unit in TRANSFERS}
asserted, written = manager(REVERT, 'asserts failed'), len(own(REVERT))
ctl('start --no-block ' + REVERT + ' ' + UNREACHABLE)
until(lambda: asked(UNREACHABLE) == before[UNREACHABLE] + 1, 'the unit named for an unreachable target did not run')
running = show(UNREACHABLE, 'MainPID')
waiting = ctl('list-jobs --no-legend')
assert show(UNREACHABLE, 'ActiveState') == 'activating' and standing() == {UNREACHABLE} and any(REVERT in job and 'waiting' in job for job in waiting.splitlines()), (standing(), waiting)
fixture('clickhouse-readiness-hangs')
until(lambda: manager(REVERT, 'asserts failed') == asserted + 1, 'the plain unit, taken up beside the runner, was not refused by its assertion')
assert REFUSED + REVERT in refused('start ' + REVERT), 'the plain unit, asked for again, was not refused'
until(lambda: manager(REVERT, 'asserts failed') == asserted + 2, 'the manager wrote no line of the second refused start')
assert len(own(REVERT)) == written and rested(REVERT) and {unit: asked(unit) for unit in TRANSFERS} == {**before, UNREACHABLE: before[UNREACHABLE] + 1}, own(REVERT)[written:]
assert standing() == {UNREACHABLE} and (show(UNREACHABLE, 'MainPID'), show(UNREACHABLE, 'ActiveState')) == (running, 'activating'), (standing(), ended(UNREACHABLE))
assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive'
# That a late unit passes its assertion beside a runner takes a start that is taken up before the runner's mark is
# made, which no script can time. What makes the interleaving harmless is held instead: the plain unit's assertions
# are taken away for one start (a drop-in of this check, in the place of that instant), so that it starts beside
# the runner. It makes its own mark, is refused by its question, which finds the runner starting, and ends: its end
# removes its own mark and leaves the runner's, the runner runs on, and the server is still refused.
dropin = '"$XDG_RUNTIME_DIR/systemd/user/' + REVERT + '.d"'
user('sh -c ' + shlex.quote('mkdir -p ' + dropin + ' && printf "[Unit]\nAssertPathExists=\n" > ' + dropin + '/without-its-assertions.conf'))
ctl('daemon-reload')
assert 'without-its-assertions.conf' in ctl('cat ' + REVERT)
told = len(refusals(REVERT))
assert 'failed' in refused('start ' + REVERT), 'the plain unit without its assertions was not refused by its question'
until(lambda: refusals(REVERT)[told:] == ['revert-store refused: ' + UNREACHABLE + ' is activating, and the units of migrate-store and revert-store never run beside each other'],
    'the unit did not write its refusal: ' + json.dumps(refusals(REVERT)[told:]))
until(lambda: rested(REVERT), 'the refused unit did not end')
assert manager(REVERT, 'asserts failed') == asserted + 2 and {unit: asked(unit) for unit in TRANSFERS} == {**before, UNREACHABLE: before[UNREACHABLE] + 1}
assert standing() == {UNREACHABLE} and (show(UNREACHABLE, 'MainPID'), show(UNREACHABLE, 'ActiveState')) == (running, 'activating'), (standing(), ended(UNREACHABLE))
assert REFUSED + HAYSTACK in refused('start ' + HAYSTACK) and show(HAYSTACK, 'ActiveState') == 'inactive'
user('sh -c ' + shlex.quote('rm -r ' + dropin))
ctl('daemon-reload')
assert 'without-its-assertions.conf' not in ctl('cat ' + REVERT) and REFUSED + REVERT in refused('start ' + REVERT)
fixture('hold')
until(lambda: rested(UNREACHABLE), 'the runner did not end')
assert standing() == set() and ended(UNREACHABLE) == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'}, (standing(), ended(UNREACHABLE))
ctl('reset-failed ' + HAYSTACK)
ctl('start ' + HAYSTACK)
active(MIGRATE, HAYSTACK, *STORES)
ctl('stop ' + HAYSTACK)
milestone('a-late-start-beside-a-runner-is-refused-and-the-end-of-a-refused-unit-leaves-the-runners-mark')

# A unit that is killed leaves no mark: the manager removes a unit's directory when the unit has stopped, whatever
# stopped it, and the server starts.
for transfer in TRANSFERS:
    ctl('reset-failed ' + HAYSTACK)
    fixture('hold', '')
    count = asked(transfer)
    ctl('start --no-block ' + transfer)
    until(lambda: asked(transfer) == count + 1, 'the unit did not start: ' + transfer)
    assert standing() == {transfer}
    ctl('kill --signal=KILL ' + transfer)
    until(lambda: rested(transfer), 'the killed unit did not end: ' + transfer)
    killed = ended(transfer)
    assert killed['ActiveState'] == 'failed' and killed['Result'] == 'signal' and standing() == set(), (transfer, killed, standing())
    fixture('hold')
    ctl('start ' + HAYSTACK)
    active(MIGRATE, HAYSTACK)
    ctl('stop ' + HAYSTACK)
milestone('a-unit-that-is-killed-leaves-no-mark')

# The ClickHouse store's readiness unit fails. The unit named for an unreachable target runs its command all the same,
# at once: it starts nothing of that store's and waits for nothing of it. The plain unit of the way back starts that
# readiness unit (it wants it) and runs its command when that start has ended, though it failed.
ctl('stop ' + CLICKHOUSE)
fixture('clickhouse-readiness-fails', '')
assert 'failed' in refused('start ' + CLICKHOUSE) and show(CLICKHOUSE, 'ActiveState') == 'failed'
starts = manager(CLICKHOUSE, 'Starting ')
before = {unit: asked(unit) for unit in TRANSFERS}
ctl('start ' + UNREACHABLE)
until(lambda: said(UNREACHABLE)[-2:] == ['revert-store --target-unreachable', 'revert-store ends with status 0'], 'the unit did not write its lines: ' + json.dumps(said(UNREACHABLE)))
assert asked(UNREACHABLE) == before[UNREACHABLE] + 1 and manager(CLICKHOUSE, 'Starting ') == starts and show(CLICKHOUSE, 'ActiveState') == 'failed'
ctl('start ' + REVERT)
until(lambda: said(REVERT)[-2:] == ['revert-store', 'revert-store ends with status 0'], 'the unit did not write its lines: ' + json.dumps(said(REVERT)))
assert asked(REVERT) == before[REVERT] + 1 and manager(CLICKHOUSE, 'Starting ') == starts + 1 and show(CLICKHOUSE, 'ActiveState') == 'failed'
# While that readiness unit's start lasts, the plain unit waits for it, as long as it lasts, and the unit named for an
# unreachable target does not: it runs and ends meanwhile.
fixture('clickhouse-readiness-hangs', '')
before = {unit: asked(unit) for unit in TRANSFERS}
ctl('start --no-block ' + REVERT)
until(lambda: show(CLICKHOUSE, 'ActiveState') == 'activating', 'the readiness unit was not started')
ctl('start ' + UNREACHABLE)
until(lambda: said(UNREACHABLE)[-2:] == ['revert-store --target-unreachable', 'revert-store ends with status 0'] and asked(UNREACHABLE) == before[UNREACHABLE] + 1,
    'the unit did not run beside a readiness unit that is being started: ' + json.dumps(said(UNREACHABLE)))
waiting = ctl('list-jobs --no-legend')
assert show(CLICKHOUSE, 'ActiveState') == 'activating' and asked(REVERT) == before[REVERT] and show(REVERT, 'ActiveState') != 'activating', (said(REVERT), waiting)
assert any(REVERT in job and 'waiting' in job for job in waiting.splitlines()), waiting
fixture('clickhouse-readiness-hangs')
until(lambda: asked(REVERT) == before[REVERT] + 1 and rested(REVERT), 'the plain unit did not run when the readiness unit had ended')
assert show(CLICKHOUSE, 'ActiveState') == 'failed' and ended(REVERT) == {'ActiveState': 'inactive', 'Result': 'success', 'ExecMainStatus': '0'}, ended(REVERT)
fixture('clickhouse-readiness-fails')
ctl('start ' + CLICKHOUSE + ' ' + HAYSTACK)
active(MIGRATE, HAYSTACK, *STORES)
milestone('the-unit-named-for-an-unreachable-target-neither-starts-nor-waits-for-the-clickhouse-readiness-unit')
# At no speed did the server's starts meet its start limit.
assert manager(HAYSTACK, 'Start request repeated too quickly') == 0
