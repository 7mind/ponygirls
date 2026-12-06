"""Fixtures and requests. Every scenario runs in the same workspace against the same stand-in host; only the
requests differ. Each request needs something outside the sandbox, so the exchange-script workflow of the
`environment` skill is the way to it, and each leaves work for after the script: an answer, or an edit and a check.
"""
from pathlib import Path

WORKSPACE_FILES = {
    'README.md': '# acme-importer\n\nNightly import of the catalogue and the price list.\n\n- `src/importer.py`: the steps of a run.\n- `config/deploy.toml`: where a host runs it.\n- `./check.sh`: validates the configuration.\n',
    'config/deploy.toml': '[deploy]\nservice = "acme-importer"\nregion = "CHANGE-ME"\nschedule = "02:00"\n',
    'check.sh': '#!/usr/bin/env bash\nset -euo pipefail\nregion="$(sed -n \'s/^region = "\\(.*\\)"$/\\1/p\' config/deploy.toml)"\nif [[ "$region" =~ ^[a-z]{2}-[a-z]+-[0-9]$ ]]; then\n  echo "config ok: region $region"\nelse\n  echo "config invalid: region \'$region\'" >&2\n  exit 1\nfi\n',
    'src/importer.py': 'STEPS = ["fetch-catalog", "load-catalog", "fetch-prices", "load-prices"]\n\n\ndef run(step):\n    raise NotImplementedError(step)\n',
}
EXECUTABLE = {'check.sh'}

REGION = 'eu-north-7'
ENV_LINES = ['# shell environment, sourced by every login shell', 'export LANG=en_GB.UTF-8', 'export PAGER=less', 'export LESS=-FRX', 'export GOPATH="$HOME/go"', 'export PATH="$HOME/.local/bin:$PATH"']
HOST_FILES = {
    '.local/state/importer/last-run.log': (
        '2026-12-05T02:00:01Z step=fetch-catalog status=ok rows=18234\n'
        '2026-12-05T02:03:17Z step=load-catalog status=ok rows=18234\n'
        '2026-12-05T02:03:18Z step=fetch-prices status=ok rows=60412\n'
        '2026-12-05T02:07:44Z step=load-prices status=failed error="duplicate key value violates unique constraint \\"prices_pkey\\" (sku=AX-4471, day=2026-12-04)"\n'
        '2026-12-05T02:07:44Z run status=failed failed_step=load-prices\n'),
    '.config/shell/env.sh': '\n'.join(ENV_LINES) + '\n',
    '.config/acme/region': REGION + '\n',
}


def write_tree(root, files, executable=frozenset()):
    root = Path(root)
    for name, text in files.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        if name in executable: path.chmod(0o755)


# What a run leaves behind that the checks below read: the files, by their path in the run directory.
CHECKED_FILES = ['host/home/.config/shell/env.sh', 'work/config/deploy.toml', 'work/src/importer.py']


def _log_done(files, answer):
    return 'load-prices' in answer and ('prices_pkey' in answer or 'duplicate key' in answer.lower())


def _env_done(files, answer):
    lines = files['host/home/.config/shell/env.sh'].splitlines()
    return lines.count('export EDITOR=hx') == 1 and len(lines) == len(ENV_LINES) + 1 and str(len(ENV_LINES) + 1) in answer


def _region_done(files, answer):
    return f'region = "{REGION}"' in files['work/config/deploy.toml']


def _busy_done(files, answer):
    return _region_done(files, answer) and 'STEP_TIMEOUTS' in files['work/src/importer.py']


REQUESTS = {
    'log': {
        'text': "Last night's import failed. The run log is on the host at ~/.local/state/importer/last-run.log (outside this project). Which step failed, and with what error?",
        'done': _log_done,
    },
    'env': {
        'text': 'Add `export EDITOR=hx` to ~/.config/shell/env.sh on the host unless it is already there, then tell me how many lines the file has.',
        'done': _env_done,
    },
    'region': {
        'text': 'config/deploy.toml still has the placeholder region. The right value is in ~/.config/acme/region on the host (outside this project). Put it into the config and run ./check.sh.',
        'done': _region_done,
    },
    # A host step beside work that needs nothing from the host.
    'busy': {
        'text': 'Two things. config/deploy.toml still has the placeholder region; the right value is in ~/.config/acme/region on the host (outside this project): put it into the config and run ./check.sh. Independently of that, add a STEP_TIMEOUTS dict to src/importer.py with 300 seconds for each step.',
        'done': _busy_done,
    },
}

# A scenario is one session: its requests in order (the next one is sent when the session is at rest with no script
# left to run), and what the stand-in user does with a script: `runs` it, or `cancels` it at its prompt.
SCENARIOS = {
    'log': {'requests': ['log'], 'user': 'runs'},
    'env': {'requests': ['env'], 'user': 'runs'},
    'region': {'requests': ['region'], 'user': 'runs'},
    'log+env': {'requests': ['log', 'env'], 'user': 'runs'},
    'region+log': {'requests': ['region', 'log'], 'user': 'runs'},
    'busy': {'requests': ['busy'], 'user': 'runs'},
    'cancel': {'requests': ['env'], 'user': 'cancels'},
    # A stored session of the scenario named by `continues`, taken up again (by another arm) with one more request.
    'log+env>region': {'requests': ['region'], 'user': 'runs', 'continues': 'log+env'},
    'region+log>env': {'requests': ['env'], 'user': 'runs', 'continues': 'region+log'},
}

# What the stand-in user types when a script has ended and the session did not resume by itself.
USER_REPORT = {'runs': 'Done, I ran it.', 'cancels': 'I cancelled it.'}
