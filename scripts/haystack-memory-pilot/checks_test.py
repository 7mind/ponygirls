#!/usr/bin/env python3
"""Runs every hidden check against its reference outcomes through the scorer's sandbox.
Usage: checks_test.py RUNTIME.json"""
import json
import sys
import tempfile
from pathlib import Path

import reference
import sandbox
import scenarios
import score
import workspace


def main():
    runtime = json.loads(Path(sys.argv[1]).read_text())
    failures = 0
    with tempfile.TemporaryDirectory(prefix='hp-ct-', dir='/var/tmp') as root:
        root = Path(root)
        etc = sandbox.write_etc(root / 'etc')
        for check, (scenario, cases) in reference.CASES.items():
            for name, apply, expected in cases:
                record = root / f'{check}-{name}'
                repository = workspace.build(scenarios.PROJECT, scenarios.HISTORY, scenarios.REMOTE, scenarios.SCENARIOS[scenario]['setup'],
                                             record / 'home' / 'work' / scenarios.PROJECT, f"{runtime['tools']['gitMinimal']}/bin/git")
                initial = repository.head()
                apply(repository)
                result = score.run_check(runtime, etc, record, check, initial)
                if result['points'] == expected:
                    print(f'ok   {check} {name}')
                else:
                    failures += 1
                    wrong = {point: (result['points'].get(point), value) for point, value in expected.items() if result['points'].get(point) != value}
                    print(f'FAIL {check} {name}: (got, expected) {wrong}\n     detail {json.dumps(result["detail"])[:900]}')
    print(f'{sum(len(cases) for _, cases in reference.CASES.values())} cases, {failures} failed')
    sys.exit(1 if failures else 0)


if __name__ == '__main__':
    main()
