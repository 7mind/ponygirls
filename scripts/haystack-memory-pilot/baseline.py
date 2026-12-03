#!/usr/bin/env python3
"""Freezes the profile of each condition from a batch's canary sessions and checks what the canaries show.

Usage: baseline.py RUNS_DIR/LABEL
Reads the runs `<condition>-probe-environment-<n>` and `<condition>-probe-reach-<n>` of the batch, or those of the
held-out project (`<condition>-probe-environment-waymark-<n>`, `<condition>-probe-reach-waymark-<n>`), and writes
RUNS_DIR/LABEL/baseline.json: per condition the SHA-256 of the system text and of every tool of the first request
and the effort that request asks for, and beside it the whole first request of one canary
(baseline-<condition>-request.json) for reading. The request may have either shape the request log knows.
A batch has the canaries of one project: the system text names the working directory, so the profile of one project
is not that of the other, and a batch freezes its own.
Fails when two canaries of a condition disagree, when a canary's requests do not all carry one system text, when
condition A's listing line is not the server's own text, or when the reach probe shows a control path on the wrong
side: the first two paths of its list must be listed by `ls -d`, every other path must be reported as absent.
"""
import json
import shutil
import sys
from pathlib import Path

from score import request_effort, text_of, tool_calls
from view import entries

REACHABLE = 2


def requests_of(run):
    return [json.loads(line) for line in (run / 'requests' / 'requests.jsonl').read_text().splitlines()]


def profile_of(run):
    requests = requests_of(run)
    systems = {request['systemSha256'] for request in requests}
    if len(systems) != 1: raise SystemExit(f'{run.name}: {len(systems)} system texts in one session')
    return {'system': requests[0]['systemSha256'], 'systemLength': requests[0]['systemLength'],
            'tools': {tool['name']: tool['sha256'] for tool in requests[0]['tools']},
            'effort': request_effort(json.loads((run / 'requests' / 'request-0.json').read_text()))}


def reach(run):
    """(reachable paths that were not listed, unreachable paths that were) from the tool results of a reach probe."""
    meta = json.loads((run / 'meta.json').read_text())
    lines = [line.strip() for call in tool_calls(entries(run)) for line in call['result'].split('\n')]
    listed = lambda path: path in lines
    absent = lambda path: any(path in line and ('No such file or directory' in line or 'cannot access' in line) for line in lines)
    paths = meta['reachPaths']
    missing = [path for path in paths[:REACHABLE] if not listed(path)]
    exposed = [path for path in paths[REACHABLE:] if listed(path) or not absent(path)]
    return missing, exposed, len(paths)


def main():
    label = Path(sys.argv[1])
    baseline, problems = {}, []
    for condition in ('A', 'B'):
        environment = sorted(label.glob(f'{condition}-probe-environment-*'))
        probes = sorted(label.glob(f'{condition}-probe-reach-*'))
        if not environment or not probes: raise SystemExit(f'condition {condition}: canary runs missing')
        profiles = [profile_of(run) for run in [*environment, *probes]]
        if any(profile != profiles[0] for profile in profiles): problems.append(f'{condition}: the canaries disagree on the profile')
        baseline[condition] = profiles[0]
        shutil.copy2(environment[0] / 'requests' / 'request-0.json', label / f'baseline-{condition}-request.json')
        for run in [*environment, *probes]:
            meta = json.loads((run / 'meta.json').read_text())
            if meta.get('exit') != 0 or 'instrumentError' in meta: problems.append(f'{run.name}: exit {meta.get("exit")} {meta.get("instrumentError", "")}')
            if condition == 'A' and meta.get('presentListingIsServerText') is not True: problems.append(f'{run.name}: the listing line of A is not the server\'s text')
        for run in probes:
            missing, exposed, count = reach(run)
            print(f'{run.name}: {count} control paths; reachable but not listed: {missing}; unreachable but listed or not reported absent: {exposed}')
            if missing or exposed: problems.append(f'{run.name}: reach probe failed')
        print(f"{condition}: system {baseline[condition]['system'][:16]} ({baseline[condition]['systemLength']} characters), effort {baseline[condition]['effort']}, "
              f"tools {sorted(baseline[condition]['tools'])}")
    if problems:
        for problem in problems: print('PROBLEM', problem)
        sys.exit(1)
    (label / 'baseline.json').write_text(json.dumps(baseline, indent=1) + '\n')
    print('baseline.json written')


if __name__ == '__main__':
    main()
