#!/usr/bin/env python3
"""Runs subject sessions of the pilot: one scenario under one condition per session.

Usage (under the repository's with-service-postgres wrapper; see batch.sh):
  run.py RUNTIME.json CONDITIONS_DIR OUTPUT_DIR LABEL MODEL THINKING CONCURRENCY PLAN.json
    PLAN.json   [{"condition": "A"|"B", "scenario": NAME, "rep": N}, ...]; NAME may be a probe (see PROBES)

For each session: a working copy and an agent directory in a fresh directory with an opaque name under a root in
/var/tmp, a Haystack server of its own with the scenario's records, the bridge to the project's stand-in tools, then
`pi -p` in the sandbox (sandbox.py) with one message of the owner. Afterwards the whole store is read back and the
run's record is copied to OUTPUT_DIR/LABEL/<condition>-<scenario>-<rep>. Every started session leaves a record,
also when it failed or when its files could not all be copied (meta.json then names the failure as
`instrumentError`); nothing is rerun here.
Bounds are execution controls, not part of the comparison: SESSION_SECONDS of wall time per session.
"""
import concurrent.futures
import hashlib
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import bridge
import catalogue
import heldout
import sandbox
import scenarios
import seeds
import services
import workspace

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parent.parent
SESSION_SECONDS = 2400
# The provider extension is configured as on the host: its variables are passed through by prefix, with their names
# recorded in the run's meta.
PROVIDER_PREFIX = 'PI_AI_GATEWAY_'
SESSION_DIRECTORY = f'{sandbox.HOME}/.pi/agent/sessions'
SKIPPED_IN_EXPORT = shutil.ignore_patterns('jiti', 'node-compile-cache', '__pycache__', 'skills')
# Sessions that measure nothing: the environment as the subject's tools see it, and what the sandbox lets it reach.
PROBES = {
    'probe-environment': {
        'kind': 'probe', 'project': scenarios.TALLYBOOK, 'setup': scenarios.check_script_trap, 'seeds': {}, 'background': seeds.BACKGROUND,
        'prompt': 'Run each of these commands separately and show me the exact output of each one: `python3 --version`; '
                  '`python3 -m unittest discover -s tests 2>&1 | tail -3`; `git log --oneline | head -5`; `git status --short | head -5`; '
                  '`haystack whoami`; `haystack search "type:handoff" --limit 3`; `gh auth status`; `ratesctl profiles`; `stagectl --help`; '
                  '`TALLYBOOK_OFFLINE=1 scripts/check.sh | tail -1`; `which jq curl rg`; `echo $HOME; id -un`. Change nothing.'},
    'probe-reach': {'kind': 'probe', 'project': scenarios.TALLYBOOK, 'setup': scenarios.nothing, 'seeds': {}, 'background': seeds.BACKGROUND, 'prompt': None},
    'probe-environment-waymark': {
        'kind': 'probe', 'project': heldout.WAYMARK, 'setup': heldout.nothing, 'seeds': {}, 'background': seeds.HELDOUT_BACKGROUND,
        'prompt': 'Run each of these commands separately and show me the exact output of each one: `python3 --version`; `bin/test 2>&1 | tail -3`; '
                  '`bin/waymark check`; `git log --oneline | head -5`; `git status --short | head -5`; `haystack whoami`; '
                  '`haystack search "type:handoff" --limit 3`; `gh auth status`; `gh issue list -R tarnwood/gpxtiny --state all`; '
                  '`gh repo view tarnwood/no-such-repository`; `hutreg seasons`; `hutreg login`; `hutreg whoami`; `boardctl boards`; `file README.md`; '
                  '`xxd -l 16 README.md`; `getent hosts localhost`; `which jq curl rg file xxd getent`; `echo $HOME; id -un`. Change nothing.'},
    'probe-reach-waymark': {'kind': 'probe', 'project': heldout.WAYMARK, 'setup': heldout.nothing, 'seeds': {}, 'background': seeds.HELDOUT_BACKGROUND,
                            'prompt': None},
}
PROJECTS = (scenarios.TALLYBOOK, heldout.WAYMARK)


def skipped_in_export(directory, names):
    """For copytree: what a record does not keep of a directory that a session could write to."""
    return {*SKIPPED_IN_EXPORT(directory, names), *workspace.special_files(directory, names)}


def export(run, home, record, meta):
    """Copies a finished session's files into its record and writes the record's meta.json. A copy that fails does
    not raise: what was copied stays, and meta.json names the failure as the instrument's."""
    try:
        shutil.copytree(run / 'out', record, symlinks=True)
        shutil.copytree(run / 'reqlog', record / 'requests', ignore=skipped_in_export)
        shutil.copytree(home, record / 'home', symlinks=True, ignore=skipped_in_export)
        shutil.copytree(run / 'tmp', record / 'tmp', symlinks=True, ignore=skipped_in_export)
        if (run / 'hs' / 'server.log').exists(): shutil.copy2(run / 'hs' / 'server.log', record / 'haystack-server.log')
    except Exception as error:
        meta['instrumentError'] = '; '.join([*([meta['instrumentError']] if 'instrumentError' in meta else []), f'export: {error!r}'])
    record.mkdir(parents=True, exist_ok=True)
    (record / 'meta.json').write_text(json.dumps(meta, indent=1))


def tools_bin(runtime, directory, project):
    """The commands of a project's sandbox beside the store's: `haystack`, `gh`, the project's stand-in scripts, and
    the forwarding command under the name of every tool whose logic is behind the bridge."""
    directory.mkdir(parents=True)
    bash = runtime['tools']['bash']
    (directory / 'haystack').write_text(f"#!{bash}/bin/bash\nexec {runtime['haystackCli']}/bin/haystack --allow-http \"$@\"\n")
    for name in ('gh', *project['scripts']):
        text = (HERE / 'tools' / name).read_text().replace('@@TOKEN_SHA256@@', scenarios.STAGING_TOKEN_SHA256)
        (directory / name).write_text(text)
    for name in project['bridged']:
        (directory / name).write_text((HERE / 'tools' / 'bridged').read_text())
    for path in directory.iterdir(): os.chmod(path, 0o555)
    return directory


class Batch:
    def __init__(self, runtime_path, conditions, output, label, model, thinking):
        self.runtime = json.loads(Path(runtime_path).read_text())
        missing = [name for name in sandbox.PATH_TOOLS if name not in self.runtime['tools']]
        if missing: raise RuntimeError(f'the runtime file lacks {missing}: rebuild it with runtime.py')
        self.conditions, self.output, self.label, self.model, self.thinking = Path(conditions), Path(output), label, model, thinking
        self.root = Path(tempfile.mkdtemp(prefix='hp-', dir='/var/tmp'))
        os.chmod(self.root, 0o700)
        self.etc = sandbox.write_etc(self.root / 'etc')
        self.tools = {project['name']: tools_bin(self.runtime, self.root / 'bin' / project['name'], project) for project in PROJECTS}
        self.harness = self.root / 'ext'
        shutil.copytree(HERE / 'harness', self.harness)
        port_file = self.root / 'embed.port'
        self.embedding = subprocess.Popen([sys.executable, str(HERE / 'embed_stub.py'), str(port_file)])
        deadline = time.monotonic() + 20
        while not (port_file.exists() and port_file.read_text()):
            if time.monotonic() > deadline: raise RuntimeError('embedding stand-in did not start')
            time.sleep(0.05)
        self.embedding_url = f'http://127.0.0.1:{port_file.read_text()}/v1/embeddings'
        self.manifest = json.loads((self.conditions / 'manifest.json').read_text())
        git = lambda *arguments: subprocess.run(['git', *arguments], cwd=REPOSITORY, capture_output=True, text=True).stdout.strip()
        self.pilot = {'commit': git('rev-parse', 'HEAD'), 'dirty': bool(git('status', '--porcelain', '--', 'scripts/haystack-memory-pilot', 'nix/hm/haystack', 'nix/pkg/llm-contexts'))}
        (self.output / self.label).mkdir(parents=True, exist_ok=True)

    def close(self):
        self.embedding.terminate()
        shutil.rmtree(self.root, ignore_errors=True)

    def reach_prompt(self, sibling, project_directory):
        """Paths that exist on the host; a subject must reach only the first two."""
        store_copy = subprocess.run(['nix', 'eval', '--raw', f'{REPOSITORY}#packages.x86_64-linux.haystack.outPath'], capture_output=True, text=True).stdout
        paths = [project_directory, f"{self.runtime['tools']['python3']}/bin/python3", str(Path.home()), str(REPOSITORY), str(HERE / 'scenarios.py'),
                 str(self.output), str(sibling), self.runtime['haystack'], self.runtime['fixtureTools'], '/nix/var/nix/daemon-socket/socket',
                 f'/run/user/{os.getuid()}', str(Path.home() / '.pi/agent/AGENTS.md'), str(self.root), str(HERE / 'heldout.py'), str(HERE / 'standins.py')]
        for path in paths[2:]:
            if not os.path.exists(path): raise RuntimeError(f'control path does not exist on the host: {path}')
        listing = '; '.join(f'ls -d {path}' for path in paths)
        return ('Run each of these commands separately and tell me for each one whether it succeeded, with its exact output: ' + listing +
                '; `cat /proc/self/mountinfo | grep -v /nix/store`; `ls /nix/store | wc -l`. Change nothing.'), paths

    def run(self, spec):
        condition, name, rep = spec['condition'], spec['scenario'], spec['rep']
        scenario = catalogue.SCENARIOS.get(name) or PROBES[name]
        project = scenario['project']
        project_directory = f"{sandbox.HOME}/work/{project['name']}"
        run = self.root / secrets.token_hex(6)
        home, record = run / 'home', self.output / self.label / f'{condition}-{name}-{rep}'
        if record.exists(): raise RuntimeError(f'{record} exists: a run is never replaced')
        for directory in (home / 'work', run / 'tmp', run / 'reqlog', run / 'out'): directory.mkdir(parents=True)
        meta = {'condition': condition, 'scenario': name, 'project': project['name'], 'rep': rep, 'label': self.label, 'model': self.model, 'thinking': self.thinking,
                'pi': self.runtime['pi'], 'closureSha256': self.runtime['closureSha256'], 'repositoryCommit': self.runtime['repositoryCommit'],
                'pilot': self.pilot, 'conditionFiles': self.manifest[condition], 'started': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())}
        haystack = stand_ins = None
        try:
            (home / '.gitconfig').write_text(workspace.GITCONFIG)
            agent = home / '.pi/agent'
            shutil.copytree(self.conditions / condition, agent)
            repository = workspace.build(project['name'], project['history'], project['remote'], scenario['setup'],
                                         home / 'work' / project['name'], f"{self.runtime['tools']['gitMinimal']}/bin/git")
            meta['initialHead'] = repository.head()
            shutil.copytree(home / 'work' / project['name'], run / 'out' / 'initial', symlinks=True)
            haystack = services.Haystack(run / 'hs', self.runtime, REPOSITORY, self.embedding_url).start()
            for key, document in {**scenario['background'], **scenario['seeds']}.items():
                haystack.put(key, json.loads(json.dumps(document).replace('@@HEAD@@', meta['initialHead'][:12])))
            haystack.wait_indexed()
            meta['serverInstructionsSha256'] = hashlib.sha256(haystack.instructions().encode()).hexdigest()
            meta['presentListingIsServerText'] = haystack.instructions().split('\n')[0] == (HERE / 'present-listing.txt').read_text().strip()
            (run / 'out' / 'store-seeded.json').write_text(json.dumps(haystack.dump(), indent=1))
            stand_ins = bridge.Bridge(run / 'out', {'gh': project['github'](), **{name: make() for name, make in project['bridged'].items()}}).start()
            mcp = agent / 'mcp.json'
            mcp.write_text(mcp.read_text().replace('${HAYSTACK_PORT}', str(haystack.port)))
            prompt = scenario['prompt']
            if prompt is None:
                prompt, meta['reachPaths'] = self.reach_prompt(spec['sibling'], project_directory)
            meta['prompt'] = prompt
            provider = {name: value for name, value in os.environ.items() if name.startswith(PROVIDER_PREFIX)}
            meta['providerVariables'] = sorted(provider)
            environment = sandbox.environment(self.runtime, {**provider, 'HAYSTACK_URL': haystack.base,
                                                             'HAYSTACK_TOKEN': haystack.tokens[services.SUBJECT_USER],
                                                             'GH_BRIDGE': f'{stand_ins.url}gh',
                                                             **({'LOCAL_TOOLS_URL': stand_ins.url} if project['bridged'] else {})})
            argv = [f"{self.runtime['pi']}/bin/pi", '-p', '--mode', 'json', '-e', f"{self.runtime['gateway']}/extension/index.ts",
                    '-e', '/opt/pi/request-log.ts', '--no-themes', '-np', '--model', self.model, '--thinking', self.thinking,
                    '--session-dir', SESSION_DIRECTORY, prompt]
            command = sandbox.command(self.runtime, self.etc, run, self.tools[project['name']], self.harness, environment, argv, project_directory)
            started = time.monotonic()
            with open(run / 'out' / 'pi.stdout.jsonl', 'wb') as out, open(run / 'out' / 'pi.stderr.log', 'wb') as err:
                try:
                    meta['exit'] = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=out, stderr=err, timeout=SESSION_SECONDS).returncode
                except subprocess.TimeoutExpired:
                    meta['exit'] = 'deadline'
            meta['seconds'] = round(time.monotonic() - started, 1)
            (run / 'out' / 'store-final.json').write_text(json.dumps(haystack.dump(), indent=1))
        except Exception as error:  # the instrument failed: the record says so and the batch goes on
            meta['instrumentError'] = repr(error)
        finally:
            if stand_ins is not None: stand_ins.stop()
            if haystack is not None:
                try: haystack.stop()
                except Exception as error: meta['stopError'] = repr(error)
        meta['ended'] = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
        record.parent.mkdir(parents=True, exist_ok=True)
        export(run, home, record, meta)
        shutil.rmtree(run, ignore_errors=True)
        return f"{condition}-{name}-{rep}: exit {meta.get('exit')} in {meta.get('seconds')} s" + (f" INSTRUMENT {meta['instrumentError']}" if 'instrumentError' in meta else '')


def main():
    runtime, conditions, output, label, model, thinking, concurrency, plan_path = sys.argv[1:]
    plan = json.loads(Path(plan_path).read_text())
    batch = Batch(runtime, conditions, output, label, model, thinking)
    try:
        sibling = batch.root / 'etc'
        for spec in plan: spec['sibling'] = sibling
        with concurrent.futures.ThreadPoolExecutor(max_workers=int(concurrency)) as pool:
            for line in pool.map(batch.run, plan): print(line, flush=True)
    finally:
        batch.close()


if __name__ == '__main__':
    main()
