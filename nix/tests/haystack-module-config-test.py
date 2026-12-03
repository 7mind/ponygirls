"""Haystack's rendered configurations and the native server's check-config.

Usage: haystack-module-config-test.py SERVER SPEC
SPEC (JSON): `nixos` and `hm`, a name to {configuration: path of the rendered file, credentials: the unit's
LoadCredential entries (NixOS only)}; `values`, a member of the ClickHouse section to the values the server admits
(`admitted`, `serverOnly`) and refuses (`refused`); `migrations`, for each family a name to the migration unit's
{configuration, command: its ExecStart, credentials (NixOS only)}; `heap`, megabytes of a heap bound by who takes them
(`admitted`, `executableRefuses`, `moduleOnly`). Every file a configuration names is synthetic."""
import base64
import copy
import hashlib
import json
import os
import pathlib
import subprocess
import sys

server, spec = sys.argv[1], json.loads(pathlib.Path(sys.argv[2]).read_text())
root = pathlib.Path(os.environ['TMPDIR']) / 'haystack-module-config'
root.mkdir()
PLACE = '$CREDENTIALS_DIRECTORY/'
ENVIRONMENT = {'PATH': os.environ['PATH']}


def password_hash(password):
    salt = hashlib.sha256(password.encode()).digest()[:16]
    key = hashlib.pbkdf2_hmac('sha256', password.encode(), salt, 600000, dklen=32)
    return '$'.join(('pbkdf2-sha256', '600000', base64.b64encode(salt).decode(), base64.b64encode(key).decode()))


def provide(path, member, index):
    """A synthetic file for a member that names one. A store's password is a FIFO: check-config reaches no store, and
    a reader of one would hang until the run's timeout instead of passing."""
    if member == 'passwordFile':
        os.mkfifo(path, 0o600)
        return
    content = {
        'hashFile': hashlib.sha256(f'synthetic token {index}'.encode()).hexdigest() + '\n',
        'passwordHashFile': password_hash(f'synthetic password {index}') + '\n',
        'keyFile': base64.urlsafe_b64encode(hashlib.sha256(b'synthetic key').digest()).decode().rstrip('=') + '\n',
        'credentialFile': 'synthetic-embedding-key\n',
    }[member]
    path.write_text(content)
    path.chmod(0o600)


def files(value, found):
    """Every (holder, member) of a configuration whose value names a file."""
    if isinstance(value, dict):
        for member, item in value.items():
            if member.endswith('File') and item is not None:
                assert isinstance(item, str), member
                found.append((value, member))
            else:
                files(item, found)
    elif isinstance(value, list):
        for item in value:
            files(item, found)
    return found


def check(path, environment):
    return subprocess.run([server, 'check-config', str(path)], capture_output=True, text=True, timeout=60, env=environment)


def accepted(name, path, environment):
    result = check(path, environment)
    if result.returncode != 0:
        sys.exit(f'check-config refused the rendered configuration {name}: {result.returncode} {result.stdout}{result.stderr}')
    print(f'check-config accepted the rendered configuration {name}')


exercised = set()
# NixOS: the file as it is rendered, and in $CREDENTIALS_DIRECTORY exactly the credentials the unit loads. A
# credential the configuration names and the unit does not load, or the reverse, fails here, with one exception that
# is required: the password of a section whose store is not selected is named by the file and loaded by no unit that
# sets up or serves, and it is absent from the directory when check-config accepts the file.
UNSELECTED = {'postgresql': 'clickhouse', 'clickhouse': 'database'}
directories = {}
for name, case in sorted(spec['nixos'].items()):
    configuration = json.loads(pathlib.Path(case['configuration']).read_text())
    loaded = [entry.split(':', 1)[0] for entry in case['credentials']]
    assert len(set(loaded)) == len(loaded), (name, loaded)
    named = {}
    for holder, member in files(configuration, []):
        assert holder[member].startswith(PLACE), (name, member)
        named[holder[member][len(PLACE):]] = member
    other = configuration.get(UNSELECTED[configuration.get('storage', 'postgresql')], {}).get('passwordFile')
    absent = {other[len(PLACE):]} if other else set()
    if set(named) - absent != set(loaded):
        sys.exit(f'nixos {name}: the configuration names {sorted(named)}, the unit loads {sorted(loaded)}, and the store that is not selected has {sorted(absent)}')
    directory = root / f'nixos-{name}'
    directory.mkdir()
    for index, (credential, member) in enumerate(sorted(named.items())):
        if credential not in absent:
            provide(directory / credential, member, index)
            exercised.add(member)
    if absent:
        print(f'nixos {name}: the store that is not selected has no credential in the directory ({", ".join(sorted(absent))})')
    directories[name] = {**ENVIRONMENT, 'CREDENTIALS_DIRECTORY': str(directory)}
    accepted(f'nixos {name}', case['configuration'], directories[name])
# Without the unit's credential directory the same file is refused: its paths are places in that directory.
result = check(spec['nixos']['clickhouse']['configuration'], ENVIRONMENT)
if result.returncode != 1 or 'stage=config' not in result.stderr:
    sys.exit(f'a NixOS configuration was accepted without its credential directory: {result.returncode} {result.stderr}')

# Home Manager: the paths are runtime paths of the user's account; each is replaced by a fixture file.
for name, case in sorted(spec['hm'].items()):
    configuration = json.loads(pathlib.Path(case['configuration']).read_text())
    other = configuration.get(UNSELECTED[configuration.get('storage', 'postgresql')])
    for index, (holder, member) in enumerate(files(configuration, [])):
        assert holder[member].startswith('/'), (name, member)
        path = root / f'hm-{name}-{index}'
        if holder is other and member == 'passwordFile':
            # The password file of the store that is not selected: a path at which nothing exists.
            print(f'hm {name}: the store that is not selected names a password file that does not exist')
        else:
            provide(path, member, index)
            exercised.add(member)
        holder[member] = str(path)
    path = root / f'hm-{name}.json'
    path.write_text(json.dumps(configuration))
    accepted(f'hm {name}', path, ENVIRONMENT)
for member in ('hashFile', 'passwordHashFile', 'keyFile', 'credentialFile', 'passwordFile'):
    if member not in exercised:
        sys.exit(f'no rendered configuration names a {member}')

# What the server refuses. A case is the rendered ClickHouse configuration (or the one named) with one change; its
# verdict is check-config's: exit 0, or exit 1 with the configuration stage's line.
cases = 0


def verdict(what, change, base='clickhouse'):
    global cases
    cases += 1
    configuration = json.loads(pathlib.Path(spec['nixos'][base]['configuration']).read_text())
    change(configuration)
    path = root / f'case-{cases}.json'
    path.write_text(json.dumps(configuration))
    result = check(path, directories[base])
    if result.returncode == 0:
        return True
    if result.returncode == 1 and 'haystack failure stage=config ' in result.stderr:
        return False
    sys.exit(f'{what}: neither accepted nor refused as a configuration fault: {result.returncode} {result.stdout}{result.stderr}')


def expect(admitted, what, change, base='clickhouse'):
    if verdict(what, change, base) != admitted:
        sys.exit(f'check-config {"refused" if admitted else "accepted"} {what}')


def member(name, value):
    return lambda configuration: configuration['clickhouse'].__setitem__(name, value)


def without(*path):
    def change(configuration):
        holder = configuration
        for name in path[:-1]:
            holder = holder[name]
        del holder[path[-1]]
    return change


# The table the modules' rules are evaluated on: both sides must judge each value alike.
for name, table in sorted(spec['values'].items()):
    for value in table['admitted'] + table.get('serverOnly', []):
        expect(True, f'the {name} {value!r}, which the table lists as admitted', member(name, value))
    for value in table['refused']:
        expect(False, f'the {name} {value!r}, which the table lists as refused', member(name, value))
    print(f'check-config agrees with the table on {len(table["admitted"]) + len(table.get("serverOnly", []))} admitted and {len(table["refused"])} refused values of {name}')

# What the assertions keep out: ClickHouse selected without its section, PostgreSQL without `database`.
expect(False, 'ClickHouse selected without its section', without('clickhouse'))
expect(False, 'no store selected and no database section', without('storage'))
expect(False, 'PostgreSQL selected without its section', without('database'), 'postgresql')
expect(False, 'an unknown store', lambda configuration: configuration.__setitem__('storage', 'sqlite'))
expect(True, 'PostgreSQL named as the store', lambda configuration: configuration.__setitem__('storage', 'postgresql'), 'postgresql')
# What the rendering leaves out because the server would refuse it: the options' readinessUnit, a null password
# file or start wait (rendered only when set), a member the section does not have.
expect(False, 'a readinessUnit in the section', member('readinessUnit', 'ponygirls-clickhouse-database-haystack.service'))
expect(False, 'a null passwordFile', member('passwordFile', None))
expect(False, 'a null startWaitMs', member('startWaitMs', None))
expect(False, 'a startWaitMs that is no number', member('startWaitMs', '30000'))
expect(False, 'a relative passwordFile', member('passwordFile', 'relative/password'))
for name in ('url', 'database', 'user'):
    expect(False, f'a section without its {name}', without('clickhouse', name))
expect(True, 'a section without a passwordFile', without('clickhouse', 'passwordFile'))
# A section that is given is validated whichever store is selected.
expect(False, 'a refused URL in the section of the store that is not selected', member('url', 'http://host:8123/path'), 'postgresqlWithClickhouse')
expect(False, 'a database section without its limits beside the selected ClickHouse', without('database', 'limits'), 'clickhouseWithDatabase')
print(f'check-config judged {cases} changed configurations as expected')

# The migration's unit. Its command line is the unit's own, with check-config in the place of migrate-store (which
# needs both stores): the executable takes what stands before the command, a heap bound among it, and judges the file
# the unit names. NixOS: the directory holds exactly what the unit loads, and that is everything the file names, both
# stores' passwords among it: migrate-store reads both sections.
def unit_command(name, command, configuration):
    """The executable under test with what the unit's command line holds before its command (the fixtures' package is
    not the server)."""
    words = command.split(' ')
    assert words[0].endswith('/bin/haystack-server') and words[-2:] == ['migrate-store', configuration], (name, words)
    assert all(word.startswith('-Xmx') for word in words[1:-2]), (name, words)
    return [server] + words[1:-2]


bounds = set()
for name, case in sorted(spec['migrations']['nixos'].items()):
    configuration = json.loads(pathlib.Path(case['configuration']).read_text())
    loaded = [entry.split(':', 1)[0] for entry in case['credentials']]
    named = {holder[member][len(PLACE):]: member for holder, member in files(configuration, [])}
    passwords = sorted(credential for credential, member in named.items() if member == 'passwordFile')
    if set(named) != set(loaded) or len(set(loaded)) != len(loaded) or passwords != ['clickhouse-password', 'database-password']:
        sys.exit(f'nixos migration {name}: the configuration names {sorted(named)} and the unit loads {sorted(loaded)}')
    directory = root / f'nixos-migration-{name}'
    directory.mkdir()
    for index, (credential, member) in enumerate(sorted(named.items())):
        provide(directory / credential, member, index)
    before = unit_command(name, case['command'], case['configuration'])
    bounds.update(before[1:])
    result = subprocess.run(before + ['check-config', case['configuration']], capture_output=True, text=True, timeout=60, env={**ENVIRONMENT, 'CREDENTIALS_DIRECTORY': str(directory)})
    if result.returncode != 0:
        sys.exit(f'nixos migration {name}: {" ".join(before[1:])} check-config refused the file of the unit: {result.returncode} {result.stdout}{result.stderr}')
    print(f'nixos migration {name}: the unit loads both stores\' passwords, and {" ".join(before[1:] + ["check-config"])} accepted its file')
for name, case in sorted(spec['migrations']['hm'].items()):
    configuration = json.loads(pathlib.Path(case['configuration']).read_text())
    assert 'passwordFile' in configuration['database'] and 'passwordFile' in configuration['clickhouse'], name
    for index, (holder, member) in enumerate(files(configuration, [])):
        assert holder[member].startswith('/'), (name, member)
        path = root / f'hm-migration-{name}-{index}'
        provide(path, member, index)
        holder[member] = str(path)
    path = root / f'hm-migration-{name}.json'
    path.write_text(json.dumps(configuration))
    before = unit_command(name, case['command'], case['configuration'])
    bounds.update(before[1:])
    result = subprocess.run(before + ['check-config', str(path)], capture_output=True, text=True, timeout=60, env=ENVIRONMENT)
    if result.returncode != 0:
        sys.exit(f'hm migration {name}: {" ".join(before[1:])} check-config refused the file of the unit: {result.returncode} {result.stdout}{result.stderr}')
    print(f'hm migration {name}: {" ".join(before[1:] + ["check-config"])} accepted its file')
if bounds != {'-Xmx256m'}:
    sys.exit(f'the migration units\' command lines hold the heap bounds {sorted(bounds)}')

# The heap bound's values: the executable takes every value the option admits, refuses the ones the option refuses for
# its sake, and takes the ones the option refuses on its own account.
accepted_file = spec['nixos']['postgresql']['configuration']
for megabytes, taken in [(value, True) for value in spec['heap']['admitted'] + spec['heap']['moduleOnly']] + [(value, False) for value in spec['heap']['executableRefuses']]:
    result = subprocess.run([server, f'-Xmx{megabytes}m', 'check-config', accepted_file], capture_output=True, text=True, timeout=60, env=directories['postgresql'])
    if taken and result.returncode != 0:
        sys.exit(f'the executable refused -Xmx{megabytes}m: {result.returncode} {result.stderr}')
    if not taken and (result.returncode != 1 or 'maximum heap size' not in result.stderr or 'haystack failure' in result.stderr):
        sys.exit(f'the executable did not refuse -Xmx{megabytes}m as a heap it cannot have: {result.returncode} {result.stderr}')
print(f'the executable takes -Xmx<n>m for {spec["heap"]["admitted"] + spec["heap"]["moduleOnly"]} and refuses it for {spec["heap"]["executableRefuses"]}')
