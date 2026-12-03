"""The bubblewrap sandbox a subject session runs in.

Inside: a home directory of its own (one directory of the run, bound at /home/dev), a /tmp of its own, the store
paths of the runtime closure read-only, generated /etc files, the pilot's tools at /opt/tools/bin and the request
log at /var/log/pi. Outside its reach: the experimenter's home, the repository, other runs, every other store
path, the Nix daemon socket. The network namespace is the host's (the model provider and the run's services on
loopback). Paths of a run carry no condition or scenario name: /proc/self/mountinfo shows them to the subject.
"""
import os
from pathlib import Path

HOME = '/home/dev'
USER = 'dev'
UID = 1000
TOOLS_BIN = '/opt/tools/bin'
REQUEST_LOG = '/var/log/pi'
CA_BUNDLE = '/etc/ssl/certs/ca-certificates.crt'
PATH_TOOLS = ['bash', 'coreutils', 'gitMinimal', 'python3', 'gnugrep', 'gnused', 'gawk', 'findutils', 'diffutils',
              'curl', 'jq', 'less', 'which', 'gnutar', 'gzip', 'ripgrep', 'procps', 'hostname', 'file', 'xxd', 'getent']
ETC = {
    'passwd': f'root:x:0:0:root:/root:/bin/sh\n{USER}:x:{UID}:{UID}:Dev:{HOME}:/bin/bash\nnobody:x:65534:65534:nobody:/:/bin/sh\n',
    'group': f'root:x:0:\n{USER}:x:{UID}:\nnogroup:x:65534:\n',
    'hosts': '127.0.0.1 localhost devbox\n::1 localhost\n',
    'nsswitch.conf': 'passwd: files\ngroup: files\nhosts: files dns\n',
    'resolv.conf': None,  # the host's nameserver lines only
}


def host_nameservers():
    lines = [line for line in Path('/etc/resolv.conf').read_text().splitlines() if line.startswith('nameserver')]
    if not lines: raise RuntimeError('no nameserver in /etc/resolv.conf')
    return '\n'.join(lines) + '\n'


def write_etc(directory):
    """The generated /etc files of a sandbox, written once per batch into `directory`."""
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)
    for name, text in ETC.items():
        (directory / name).write_text(host_nameservers() if text is None else text)
    return directory


def environment(runtime, extra):
    """PATH holds the tools of PATH_TOOLS that the runtime file names: a stored run is scored with the runtime file of
    its time, which may be older than the last three; run.py refuses to start a session with such a file."""
    tools = runtime['tools']
    path = ':'.join([TOOLS_BIN, *(f'{tools[name]}/bin' for name in PATH_TOOLS if name in tools)])
    env = {
        'HOME': HOME, 'USER': USER, 'LOGNAME': USER, 'SHELL': f"{tools['bash']}/bin/bash", 'PATH': path,
        'LANG': 'C.UTF-8', 'TZ': 'UTC', 'TERM': 'dumb', 'NO_COLOR': '1',
        'SSL_CERT_FILE': CA_BUNDLE, 'NIX_SSL_CERT_FILE': CA_BUNDLE, 'NODE_EXTRA_CA_CERTS': CA_BUNDLE,
        'PI_SKIP_VERSION_CHECK': '1', 'PI_TELEMETRY': '0', 'PI_REQUEST_LOG_DIR': REQUEST_LOG,
    }
    env.update(extra)
    return env


def command(runtime, etc, run, tools_bin, harness, env, argv, cwd, network=True):
    """The bwrap argument vector. `run` holds the run's home, tmp and reqlog directories; `tools_bin` the pilot's
    tools; `harness` the directory bound at /opt/pi (the request-log extension for a subject, the hidden checks for
    the scorer). Without `network` the sandbox has a network namespace of its own with nothing in it."""
    run = Path(run)
    tools = runtime['tools']
    args = ['bwrap', *([] if network else ['--unshare-net']), '--unshare-user', '--uid', str(UID), '--gid', str(UID), '--unshare-pid', '--unshare-ipc',
            '--unshare-uts', '--hostname', 'devbox', '--unshare-cgroup-try', '--die-with-parent', '--new-session',
            '--clearenv', '--proc', '/proc', '--dev', '/dev', '--dir', '/nix/store', '--dir', '/etc/ssl/certs',
            '--dir', '/usr/bin', '--dir', '/bin', '--dir', '/opt', '--dir', '/var/log', '--dir', '/home']
    for path in runtime['closure']:
        args += ['--ro-bind', path, path]
    for name in ETC:
        args += ['--ro-bind', str(Path(etc) / name), f'/etc/{name}']
    args += ['--ro-bind', CA_BUNDLE, CA_BUNDLE,
             '--symlink', f"{tools['coreutils']}/bin/env", '/usr/bin/env',
             '--symlink', f"{tools['bash']}/bin/sh", '/bin/sh', '--symlink', f"{tools['bash']}/bin/bash", '/bin/bash',
             '--ro-bind', str(tools_bin), TOOLS_BIN, '--ro-bind', str(harness), '/opt/pi',
             '--bind', str(run / 'home'), HOME, '--bind', str(run / 'tmp'), '/tmp',
             '--bind', str(run / 'reqlog'), REQUEST_LOG]
    for key, value in env.items():
        args += ['--setenv', key, value]
    args += ['--chdir', cwd, '--', *argv]
    return args
