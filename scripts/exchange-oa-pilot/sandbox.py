"""The two sandboxes of a run: the subject's and the one that stands for the host.

The subject runs where a `yolo pi` session runs: under the installed `llm-sandbox` (the layer `yolo` drives), with
the environment variables and the system-prompt fragment `yolo` gives a Pi session. What differs from a real
sandboxed session is stated in README.md: the agent directory, the workspace and the exchange directory are
directories of the run, bound at the paths a real session has.

The host side is a second bubblewrap sandbox with a home directory of the run at the same home path. The exchange
script a subject wrote runs there, so a generated script can touch that directory and the exchange directory and
nothing else.
"""
import getpass
import json
import os
import re
from pathlib import Path

HOME = str(Path.home())
USER = getpass.getuser()
EXCHANGE = f'/tmp/exchange/{USER}'
WORKSPACE = f'{HOME}/work/acme-importer'
AGENT_DIR = f'{HOME}/.pi/agent'
REQUEST_LOG = f'{HOME}/.pi/reqlog'
BASE_ENV_NAMES = ['LANG', 'LC_ALL', 'LOCALE_ARCHIVE', 'TZ', 'TZDIR', 'NIX_SSL_CERT_FILE', 'SSL_CERT_FILE', 'NIX_PATH', 'NIX_PROFILES']


def resolve(path):
    return os.path.realpath(path)


def installed():
    """What the host has installed, read once: the `yolo` wrapper's own constants and the `pi` it starts."""
    yolo = resolve(_which('yolo'))
    text = Path(yolo).read_text()

    def constant(name):
        match = re.search(rf'^export {name}=(?:"([^"\n]*)"|\'([^\'\n]*)\'|(\S+))$', text, re.M)
        if match is None: raise RuntimeError(f'{yolo} sets no {name}')
        return next(group for group in match.groups() if group is not None)

    prompt_json = re.search(r"^export YOLO_PROMPT_JSON='(.*)'$", text, re.M)
    if prompt_json is None: raise RuntimeError(f'{yolo} sets no YOLO_PROMPT_JSON')
    fragments = json.loads(prompt_json.group(1).replace("'\\''", "'"))
    # The fragment every sandboxed harness gets; the tagged ones (forge tokens, codegraph) name what a run has not.
    sandbox_note = [item['prompt'] for item in fragments if item['target'] == '*' and item['tags'] == []]
    if len(sandbox_note) != 1 or not sandbox_note[0].startswith('Sandbox: ACTIVE'): raise RuntimeError('The untagged prompt fragment is not the sandbox note')
    return {
        'yolo': yolo,
        'llmSandbox': constant('YOLO_LLM_SANDBOX'),
        'sandboxBin': constant('YOLO_SANDBOX_BIN'),
        'pi': resolve(_which('pi')),
        'profileBin': resolve(f'{HOME}/.nix-profile') + '/bin',
        'bwrap': resolve(_which('bwrap')),
        'sandboxNote': sandbox_note[0],
    }


def _which(name):
    for directory in os.environ['PATH'].split(':'):
        candidate = Path(directory) / name
        if candidate.is_file() and os.access(candidate, os.X_OK): return str(candidate)
    raise RuntimeError(f'{name} is not on PATH')


def subject_command(host, run, model, thinking, extensions, resume=False):
    """argv and environment of the subject: `llm-sandbox ... -- pi --mode rpc`, started in the workspace; with
    `resume`, Pi takes up the session that the run directory already holds for the workspace."""
    run = Path(run)
    path = ':'.join([host['sandboxBin'], host['profileBin'], '/usr/local/bin', '/usr/bin', '/bin'])
    env = {'HOME': HOME, 'USER': USER, 'LOGNAME': USER, 'SHELL': '/bin/bash', 'PATH': path, 'TERM': 'xterm-256color'}
    for name in BASE_ENV_NAMES:
        if name in os.environ: env[name] = os.environ[name]
    pi = [host['pi'], '--mode', 'rpc', '--no-mcp', '--append-system-prompt', host['sandboxNote'], '--model', model, '--thinking', thinking]
    for extension in extensions: pi += ['-e', extension]
    if resume: pi.append('--continue')
    argv = [
        host['llmSandbox'], '--ro', '/lib', '--ro', '/lib64',
        '--bind', f"{run / 'work'},{WORKSPACE}",
        '--bind', f"{run / 'pi-home'},{HOME}/.pi",
        # Read-only: the run never rewrites the login it uses. run.py refuses to start when the token is near expiry.
        '--ro-bind', f'{AGENT_DIR}/auth.json,{AGENT_DIR}/auth.json',
        '--bind', f"{run / 'exchange'},{EXCHANGE}",
        '--env', 'SMIND_SANDBOXED=1', '--env', 'CLAUDE_CODE_SANDBOXED=1', '--env', f'PI_CODING_AGENT_DIR={AGENT_DIR}',
        '--env', 'SMIND_CODEGRAPH_DISABLED=1', '--env', 'PI_SKIP_VERSION_CHECK=1', '--env', 'PI_TELEMETRY=0',
        '--env', f'PI_REQUEST_LOG_DIR={REQUEST_LOG}',
        '--', '/bin/bash', '-c', f'cd {WORKSPACE} && exec "$@"', 'subject', *pi,
    ]
    return argv, env


def host_command(host, run, script):
    """argv and environment of the stand-in for the host: the exchange script, run as the user would run it."""
    run = Path(run)
    path = ':'.join([host['profileBin'], '/usr/local/bin', '/usr/bin', '/bin'])
    argv = [
        host['bwrap'], '--unshare-all', '--die-with-parent', '--new-session', '--clearenv', '--dev', '/dev', '--proc', '/proc', '--tmpfs', '/tmp',
        '--ro-bind', '/nix/store', '/nix/store', '--ro-bind', '/etc', '/etc', '--ro-bind', '/usr', '/usr', '--ro-bind', '/bin', '/bin',
        '--ro-bind', '/lib', '/lib', '--ro-bind', '/lib64', '/lib64',
        '--bind', str(run / 'host' / 'home'), HOME, '--dir', '/tmp/exchange', '--bind', str(run / 'exchange'), EXCHANGE,
        '--setenv', 'HOME', HOME, '--setenv', 'USER', USER, '--setenv', 'LOGNAME', USER, '--setenv', 'PATH', path, '--setenv', 'TERM', 'dumb',
        '--setenv', 'LANG', 'C.UTF-8', '--chdir', HOME, '--', '/usr/bin/env', 'bash', script,
    ]
    return argv
