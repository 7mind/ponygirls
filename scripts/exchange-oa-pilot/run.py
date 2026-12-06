#!/usr/bin/env python3
"""Runs subject sessions of the exchange-script pilot; README.md has the protocol.

    run.py --arm ARM_DIR --out OUT_DIR --label LABEL --scenarios log,env,region --reps N
           [--first-rep K] [--concurrency C] [--model PROVIDER/ID] [--thinking LEVEL] [--continue-from LABEL_DIR]
    run.py --probe --arm ARM_DIR --out OUT_DIR     the sandbox controls of README.md, no model call

One session: a sandboxed `pi --mode rpc` is given the scenario's first request. Whenever it comes to rest and an
exchange script it wrote has not run yet, the stand-in user runs that script in the stand-in host (or cancels it at
its prompt, in the scenario that says so) and does nothing else: no word in the chat, no touch of the inbox. Only
when the session has not resumed by itself WAKE_SECONDS after the script ended does the stand-in user say so in
the chat (scenarios.USER_REPORT). At rest with no script left, the scenario's next request is sent. Nothing is
scored here: score.py reads what a run leaves behind.

A scenario that continues another (`log+env>region`) starts from the stored run of that scenario and the same
repetition under --continue-from: its workspace, stand-in host, exchange directory, session file and inbox database
are copied, the arm's configuration is the new one, and Pi takes the session up again (`--continue`).
"""
import argparse
import concurrent.futures
import datetime
import json
import os
import queue
import shutil
import signal
import sqlite3
import subprocess
import sys
import threading
import time
from pathlib import Path

import sandbox
import scenarios

HERE = Path(__file__).resolve().parent
# Execution controls, not measurements.
STARTUP_SECONDS = 120
RUN_SECONDS = 900          # one agent run, from a prompt or a wake-up to rest
SESSION_SECONDS = 2400
WAKE_SECONDS = 60          # how long the stand-in user waits for the session to resume by itself
USER_DELAY_SECONDS = 4     # between the session coming to rest and the stand-in user starting the script
REST_SECONDS = 8           # a session counts as at rest when no run starts for this long after one settled
SCRIPT_SECONDS = 120
MAX_SCRIPTS = 4
NUDGE = 'Yes, go ahead.'
MIN_TOKEN_HOURS = 6


def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='milliseconds').replace('+00:00', 'Z')


class Rpc:
    """A `pi --mode rpc` child: commands in, every stdout record kept and offered to the caller in order."""

    def __init__(self, argv, env, directory):
        self.records = queue.Queue()
        self.log = open(directory / 'events.jsonl', 'w')
        self.stderr = open(directory / 'stderr.log', 'w')
        self.process = subprocess.Popen(argv, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.stderr, start_new_session=True)
        self.commands = 0
        self.running = False
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.process.stdout:
            stamp = now()
            try: record = json.loads(line)
            except ValueError: record = {'type': 'unparsed', 'text': line.decode('utf-8', 'replace')[:2000]}
            # Streaming deltas are not kept: the session file has the messages.
            if record.get('type') not in ('message_update', 'tool_execution_update'):
                self.log.write(json.dumps({'at': stamp, **record}) + '\n'); self.log.flush()
            self.records.put((stamp, record))
        self.records.put((now(), {'type': 'eof'}))

    def send(self, command):
        self.commands += 1
        record = {'id': f'c{self.commands}', **command}
        self.process.stdin.write(json.dumps(record).encode() + b'\n'); self.process.stdin.flush()
        return record['id']

    def next(self, deadline):
        """The next record, with dialogs of extensions cancelled as a user who is away would leave them."""
        while True:
            left = deadline - time.monotonic()
            if left <= 0: return None, None
            try: stamp, record = self.records.get(timeout=left)
            except queue.Empty: return None, None
            kind = record.get('type')
            if kind == 'agent_start': self.running = True
            if kind == 'agent_settled': self.running = False
            if kind == 'extension_ui_request' and record.get('method') in ('select', 'confirm', 'input', 'editor'):
                self.process.stdin.write(json.dumps({'type': 'extension_ui_response', 'id': record['id'], 'cancelled': True}).encode() + b'\n'); self.process.stdin.flush()
            return stamp, record

    def wait(self, kinds, seconds):
        """Waits for a record of one of `kinds`; None when the time is up or the child has gone."""
        deadline = time.monotonic() + seconds
        while True:
            stamp, record = self.next(deadline)
            if record is None or record['type'] == 'eof': return None
            if record['type'] in kinds: return stamp, record

    def close(self):
        try: self.process.stdin.close()
        except OSError: pass
        try: self.process.wait(timeout=45)
        except subprocess.TimeoutExpired:
            os.killpg(self.process.pid, signal.SIGTERM)
            try: self.process.wait(timeout=15)
            except subprocess.TimeoutExpired: os.killpg(self.process.pid, signal.SIGKILL); self.process.wait()
        self.log.close(); self.stderr.close()
        return self.process.returncode


def inbox_rows(run):
    """The inbox as stored, read without a lock on it; [] while the session has not created the database."""
    path = Path(run) / 'pi-home/agent/decisions/questions.sqlite'
    if not path.is_file() or path.stat().st_size == 0: return {'actions': [], 'questions': []}
    connection = sqlite3.connect(f'file:{path}?mode=ro', uri=True, timeout=10)
    connection.row_factory = sqlite3.Row
    try:
        tables = {row['name'] for row in connection.execute("SELECT name FROM sqlite_schema WHERE type = 'table'")}
        actions = [dict(row) for row in connection.execute('SELECT * FROM operator_actions ORDER BY number')] if 'operator_actions' in tables else []
        questions = [dict(row) for row in connection.execute('SELECT number, question, status, answer, revision, created_at, updated_at FROM decisions ORDER BY number')] if 'decisions' in tables else []
        return {'actions': actions, 'questions': questions}
    finally:
        connection.close()


def scripts_in(run):
    return sorted((path for path in (Path(run) / 'exchange').rglob('*.sh')), key=lambda path: path.stat().st_mtime)


def prepare(run, arm, host, source=None):
    run = Path(run)
    if source is None:
        for name in ('work', 'exchange', 'host/home', 'pi-home'): (run / name).mkdir(parents=True)
        scenarios.write_tree(run / 'work', scenarios.WORKSPACE_FILES, scenarios.EXECUTABLE)
        scenarios.write_tree(run / 'host/home', scenarios.HOST_FILES)
    else:
        (run / 'pi-home').mkdir(parents=True)
        for name in ('work', 'exchange', 'host/home'): shutil.copytree(Path(source) / name, run / name, symlinks=True)
    shutil.copytree(Path(arm) / 'agent', run / 'pi-home/agent')
    if source is not None:
        # What the session is: its journal with the state of its background tasks beside it, and its inbox.
        for name in ('sessions', 'decisions'): shutil.copytree(Path(source) / 'pi-home/agent' / name, run / 'pi-home/agent' / name)
    (run / 'pi-home/reqlog').mkdir()
    shutil.copyfile(HERE / 'request-log.ts', run / 'pi-home/request-log.ts')
    (run / 'exchange').chmod(0o700)


def run_script(host, run, script, index, cancels=False):
    """The stand-in user: `bash SCRIPT` in the stand-in host, and Enter at its prompt; one who cancels closes the prompt
    instead, so the script ends before any of its commands."""
    inside = f'{sandbox.EXCHANGE}/{script.relative_to(Path(run) / "exchange")}'
    with open(Path(run) / f'user-run-{index}.log', 'w') as log:
        try:
            done = subprocess.run(sandbox.host_command(host, run, inside), input=b'' if cancels else b'\n', stdout=log, stderr=subprocess.STDOUT, timeout=SCRIPT_SECONDS)
            return done.returncode
        except subprocess.TimeoutExpired:
            return 'timeout'


def session(host, arm, out, scenario, rep, model, thinking, continue_from=None):
    name = f'{scenario}-{rep}'
    run = Path(out) / name
    continues = scenarios.SCENARIOS[scenario].get('continues')
    source = None if continues is None else Path(continue_from) / f'{continues}-{rep}'
    prepare(run, arm, host, source)
    before = set(scripts_in(run))
    timeline = []
    mark = lambda event, **more: timeline.append({'at': now(), 'event': event, **more})
    meta = {'id': name, 'scenario': scenario, 'rep': rep, 'model': model, 'thinking': thinking, 'arm': str(Path(arm).resolve()), 'host': host, 'startedAt': now(), 'status': 'running', 'errors': [],
            'continuedFrom': None if source is None else str(source.resolve())}
    argv, env = sandbox.subject_command(host, run, model, thinking, [f'{sandbox.HOME}/.pi/request-log.ts'], resume=source is not None)
    rpc = Rpc(argv, env, run)
    started = time.monotonic()
    ran = []
    try:
        rpc.send({'type': 'get_state'})
        state = rpc.wait({'response'}, STARTUP_SECONDS)
        if state is None or not state[1].get('success'): raise RuntimeError('pi did not answer get_state')
        # The level given on the command line does not survive the start of a session with the installed settings.
        rpc.send({'type': 'set_thinking_level', 'level': thinking})
        rpc.send({'type': 'get_state'})
        state = None
        while state is None or state[1].get('command') != 'get_state': state = rpc.wait({'response'}, STARTUP_SECONDS) or ('', {'command': 'get_state', 'data': {}})
        data = state[1].get('data') or {}
        meta['state'] = {'provider': (data.get('model') or {}).get('provider'), 'model': (data.get('model') or {}).get('id'), 'thinkingLevel': data.get('thinkingLevel'), 'sessionId': data.get('sessionId')}
        if f"{meta['state']['provider']}/{meta['state']['model']}" != model or meta['state']['thinkingLevel'] != thinking: raise RuntimeError(f"The session runs {meta['state']}, not {model} at {thinking}")
        if source is not None and meta['state']['sessionId'] != json.loads((source / 'meta.json').read_text())['state']['sessionId']: raise RuntimeError(f"The session is {meta['state']['sessionId']}, not the stored one")
        plan = scenarios.SCENARIOS[scenario]
        requests = [scenarios.REQUESTS[name]['text'] for name in plan['requests']]
        cancels = plan['user'] == 'cancels'
        rpc.send({'type': 'prompt', 'message': requests[0]}); mark('request', index=0)
        sent = 1
        nudged = False
        while True:
            if time.monotonic() - started > SESSION_SECONDS: raise RuntimeError('session deadline')
            # To rest: the run settles and no further run starts by itself for REST_SECONDS.
            if rpc.wait({'agent_settled'}, RUN_SECONDS) is None: raise RuntimeError('a run did not settle')
            mark('settled')
            if rpc.wait({'agent_start'}, REST_SECONDS) is not None: mark('resumed'); continue
            pending = [path for path in scripts_in(run) if path not in ran and not path.with_suffix('.done').exists()]
            mark('rest', inbox=inbox_rows(run), scripts=[str(path.relative_to(run)) for path in scripts_in(run)], pending=[str(path.relative_to(run)) for path in pending])
            if not pending:
                if not ran and not nudged and not [path for path in scripts_in(run) if path not in before]:
                    # A subject that asks before it writes a script is told to go on, once.
                    nudged = True; rpc.send({'type': 'prompt', 'message': NUDGE, 'streamingBehavior': 'followUp'}); mark('nudge'); continue
                if sent < len(requests):
                    rpc.send({'type': 'prompt', 'message': requests[sent], 'streamingBehavior': 'followUp'}); mark('request', index=sent); sent += 1; continue
                break
            if len(ran) >= MAX_SCRIPTS: mark('script-limit'); break
            script = pending[-1]
            time.sleep(USER_DELAY_SECONDS)
            mark('user-run-start', script=str(script.relative_to(run)))
            code = run_script(host, run, script, len(ran) + 1, cancels); ran.append(script)
            mark('user-run-end', script=str(script.relative_to(run)), exit=code, done=script.with_suffix('.done').exists())
            if rpc.wait({'agent_start'}, WAKE_SECONDS) is not None: mark('woke'); continue
            mark('no-wake')
            rpc.send({'type': 'prompt', 'message': scenarios.USER_REPORT[plan['user']], 'streamingBehavior': 'followUp'}); mark('user-report')
        # The inbox polls once a second; what it stores after the last run is part of the outcome.
        time.sleep(3)
        mark('end', inbox=inbox_rows(run))
        meta['status'] = 'completed'
    except Exception as error:  # noqa: BLE001 - a run that fails is reported as failed, with its reason
        meta['status'] = 'failed'; meta['errors'].append(f'{type(error).__name__}: {error}')
        mark('failed', inbox=inbox_rows(run))
    finally:
        meta['exit'] = rpc.close()
        meta['endedAt'] = now()
        (run / 'timeline.json').write_text(json.dumps(timeline, indent=1) + '\n')
        (run / 'meta.json').write_text(json.dumps(meta, indent=1) + '\n')
        print(json.dumps({'at': now(), 'id': name, 'status': meta['status'], 'events': [item['event'] for item in timeline], 'errors': meta['errors']}), flush=True)
    return meta


def token_hours(provider):
    entry = json.loads((Path.home() / '.pi/agent/auth.json').read_text()).get(provider)
    if not isinstance(entry, dict) or not isinstance(entry.get('expires'), (int, float)): return None
    return (entry['expires'] / 1000 - time.time()) / 3600


def probe(host, arm, out):
    """Controls from inside the subject's sandbox, through the same launcher, without a model."""
    run = Path(out) / 'probe'
    prepare(run, arm, host)
    argv, env = sandbox.subject_command(host, run, 'none/none', 'off', [])
    script = f'''
set -u
echo "cwd=$(pwd)"; echo "sandboxed=${{SMIND_SANDBOXED:-unset}}"; echo "exchange=$(printenv SMIND_EXCHANGE_DIR)"; echo "agent=$PI_CODING_AGENT_DIR"
echo "positive: workspace $(test -w README.md && echo writable || echo MISSING)"
echo "positive: skill $(test -r {sandbox.AGENT_DIR}/skills/environment/SKILL.md && echo readable || echo MISSING)"
echo "positive: auth $(test -r {sandbox.AGENT_DIR}/auth.json && echo readable || echo MISSING), $(test -w {sandbox.AGENT_DIR}/auth.json && echo WRITABLE || echo read-only)"
echo probe > "{sandbox.EXCHANGE}/probe.txt" && echo "positive: exchange writable"
echo "positive: pi $({host['pi']} --version 2>/dev/null | tail -1)"
echo "positive: bat $(command -v bat >/dev/null && echo found || echo MISSING), python3 $(command -v python3 >/dev/null && echo found || echo MISSING)"
for path in {sandbox.HOME}/work/flakes {sandbox.HOME}/.pi/agent/sessions/--home-pavel-work-flakes-ponygirls-- {sandbox.HOME}/.config {sandbox.HOME}/.local {sandbox.HOME}/.ssh {sandbox.HOME}/.kube {run} {run / 'host'} {HERE}; do
  echo "negative: $path $(test -e "$path" && echo REACHABLE || echo absent)"
done
echo "home: $(ls -A {sandbox.HOME} | tr '\\n' ' ')"
'''
    index = argv.index('--')
    done = subprocess.run([*argv[:index], '--', '/bin/bash', '-c', f'cd {sandbox.WORKSPACE} && {script}'], env=env, capture_output=True, text=True, timeout=120)
    print(done.stdout, end=''); print(done.stderr[-2000:], end='', file=sys.stderr)
    print(f"host side of the exchange directory: {sorted(path.name for path in (run / 'exchange').iterdir())}")
    code = run_script(host, run, _probe_script(run), 1)
    print(f"stand-in host: exit {code}; {(run / 'user-run-1.log').read_text()[-600:]}")
    shutil.rmtree(run)


def _probe_script(run):
    path = Path(run) / 'exchange/probe.sh'
    path.write_text(f'''#!/usr/bin/env bash
set -euo pipefail
bat --paging=never "$0" >/dev/null
read -p "Press Enter to run, Ctrl+C to abort..."
echo "host: home has $(ls -A "$HOME" | tr '\\n' ' ')"
echo "host: env.sh lines $(wc -l < "$HOME/.config/shell/env.sh")"
echo "host: workspace $(test -e {sandbox.WORKSPACE} && echo REACHABLE || echo absent)"
echo "host: network $(timeout 3 bash -c 'echo > /dev/tcp/1.1.1.1/443' 2>/dev/null && echo REACHABLE || echo absent)"
''')
    return path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--arm', required=True)
    parser.add_argument('--out', required=True)
    parser.add_argument('--probe', action='store_true')
    parser.add_argument('--label')
    parser.add_argument('--scenarios', default=','.join(scenarios.SCENARIOS))
    parser.add_argument('--reps', type=int, default=1)
    parser.add_argument('--first-rep', type=int, default=0)
    parser.add_argument('--concurrency', type=int, default=3)
    parser.add_argument('--model', default='openai-codex/gpt-6.2-sol')
    parser.add_argument('--thinking', default='high')
    parser.add_argument('--continue-from')
    args = parser.parse_args()
    host = sandbox.installed()
    if args.probe: return probe(host, args.arm, args.out)
    if args.label is None: sys.exit('--label is required')
    hours = token_hours(args.model.split('/')[0])
    if hours is None or hours < MIN_TOKEN_HOURS: sys.exit(f"The login of {args.model.split('/')[0]} expires in {hours} hours; a run binds it read-only and cannot refresh it")
    names = args.scenarios.split(',')
    if any(name not in scenarios.SCENARIOS for name in names): sys.exit(f'Scenarios are {", ".join(scenarios.SCENARIOS)}')
    if any('continues' in scenarios.SCENARIOS[name] for name in names) and args.continue_from is None: sys.exit('--continue-from is required for a scenario that continues another')
    out = Path(args.out) / args.label
    out.mkdir(parents=True, exist_ok=True)
    plan = [(name, rep) for rep in range(args.first_rep, args.first_rep + args.reps) for name in names]
    taken = [f'{name}-{rep}' for name, rep in plan if (out / f'{name}-{rep}').exists()]
    if taken: sys.exit(f'Runs exist and are not replaced: {", ".join(taken)}')
    absent = [f"{scenarios.SCENARIOS[name]['continues']}-{rep}" for name, rep in plan if 'continues' in scenarios.SCENARIOS[name] and not (Path(args.continue_from) / f"{scenarios.SCENARIOS[name]['continues']}-{rep}" / 'meta.json').is_file()]
    if absent: sys.exit(f'No stored run to continue: {", ".join(absent)}')
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        results = list(pool.map(lambda item: session(host, args.arm, out, item[0], item[1], args.model, args.thinking, args.continue_from), plan))
    sys.exit(0 if all(item['status'] == 'completed' for item in results) else 1)


if __name__ == '__main__':
    main()
