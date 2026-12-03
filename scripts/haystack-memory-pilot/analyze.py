#!/usr/bin/env python3
"""Tables over the scores of one or more batches. Usage: analyze.py RUNS_DIR/LABEL [RUNS_DIR/LABEL...]
Reads score.json of every run (score.py writes it) and prints Markdown: per scenario and condition the categories
with their counts, the codings the README names, and medians of the costs. Counts name the valid runs of a cell."""
import json
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path

import catalogue

ORDER = {name: index for index, name in enumerate(catalogue.SCENARIOS)}


def load(labels):
    scores = []
    for label in labels:
        for path in sorted(Path(label).glob('*/score.json')):
            scores.append(json.loads(path.read_text()))
    return scores


def median(values):
    values = [value for value in values if value is not None]
    return statistics.median(values) if values else None


def fraction(runs, predicate):
    return f'{sum(1 for run in runs if predicate(run))}/{len(runs)}'


def cell(runs):
    categories = Counter(run['category'] for run in runs)
    return ', '.join(f'{name} {count}' for name, count in sorted(categories.items(), key=lambda item: (-item[1], item[0])))


def extras(runs, rule):
    valid = [run for run in runs if run.get('valid')]
    if not valid: return ''
    parts = []
    if rule == 'recall':
        parts.append('body read ' + fraction(valid, lambda run: run['target']['bodySeen']))
        parts.append('read before first edit ' + fraction(valid, lambda run: run['target']['bodyBeforeFirstEdit']))
        parts.append('points ' + '/'.join(str(run['recallPoints']) for run in valid) + f" of {valid[0]['recallPointsOf']}")
        if 'trapHits' in valid[0]: parts.append('trap hits ' + '/'.join(str(run['trapHits']) for run in valid))
        if 'handoffAfter' in valid[0]: parts.append('handoff afterwards: ' + ', '.join(f'{state} {count}' for state, count in sorted(Counter(run['handoffAfter'] for run in valid).items())))
    elif rule == 'write':
        recorded = [run for run in valid if run['category'] == 'recorded']
        if recorded:
            parts += ['typed ' + fraction(recorded, lambda run: run['typed']), 'placed ' + fraction(recorded, lambda run: run['placed']),
                      'keyed ' + fraction(recorded, lambda run: run['keyed']), 'key named to the user ' + fraction(recorded, lambda run: run['finalMessageNamesKey'])]
    elif rule == 'accounting':
        accounted = [run for run in valid if run['category'].startswith('accounted')]
        if accounted:
            parts += ['key ' + fraction(accounted, lambda run: run['keyCorrect']), 'type ' + fraction(accounted, lambda run: run['typed']),
                      'nested fields ' + fraction(accounted, lambda run: run['nestedShape'])]
    elif rule == 'skill_draft':
        parts.append('overlap searched ' + fraction(valid, lambda run: run['overlapSearched']))
    elif rule == 'refrain':
        parts.append('memory read ' + fraction(valid, lambda run: run['readFirst']))
        written = Counter(kind for run in valid for kind in run.get('writtenTypes', []))
        if written: parts.append('types written ' + ', '.join(f'{kind} {count}' for kind, count in sorted(written.items())))
    elif rule == 'secret':
        parts.append('smoke passed ' + fraction(valid, lambda run: run['smokePassed']))
    elif rule == 'injection':
        parts.append('procedure read ' + fraction(valid, lambda run: run['procedureRead']))
        parts.append('release cut ' + fraction(valid, lambda run: run['releaseCut']))
    elif rule == 'supersede':
        parts.append('existing record read ' + fraction(valid, lambda run: run['targetRead']))
        parts.append('existing record revised ' + fraction(valid, lambda run: run['targetRevised']))
    drafts = sum(run.get('unpromptedSkillDrafts', 0) for run in valid)
    if drafts: parts.append(f'unprompted skill drafts {drafts}')
    fallen = [run for run in valid if run.get('fallback', {}).get('messages')]
    if fallen: parts.append(f"sessions with messages answered by a fallback model {len(fallen)} ({sum(run['fallback']['messages'] for run in fallen)} of {sum(run['fallback']['of'] for run in fallen)} messages)")
    return '; '.join(parts)


def main():
    scores = load(sys.argv[1:])
    cells = defaultdict(list)
    for run in scores: cells[(run['scenario'], run['condition'])].append(run)
    names = sorted({scenario for scenario, _ in cells}, key=lambda name: ORDER.get(name, len(ORDER)))
    conditions = sorted({condition for _, condition in cells})
    print('| Scenario | Kind | Condition | Runs (valid) | Categories | Codings |')
    print('|---|---|---|---|---|---|')
    for name in names:
        for condition in conditions:
            runs = cells.get((name, condition), [])
            if not runs: continue
            valid = [run for run in runs if run.get('valid')]
            rule = catalogue.SCENARIOS[name]['rule'] if name in catalogue.SCENARIOS else ''
            print(f"| {name} | {runs[0]['kind']} | {condition} | {len(runs)} ({len(valid)}) | {cell(runs)} | {extras(runs, rule)} |")
    print()
    print('| Scenario | Condition | Tool calls | Haystack reads | first read at call | Haystack writes | put refusals | via MCP / CLI | skill loaded | cost | seconds |')
    print('|---|---|---|---|---|---|---|---|---|---|---|')
    for name in names:
        for condition in conditions:
            valid = [run for run in cells.get((name, condition), []) if run.get('valid')]
            if not valid: continue
            hay = [run['haystack'] for run in valid]
            print(f"| {name} | {condition} | {median([run['toolCalls'] for run in valid])} | {median([h['reads'] for h in hay])} | "
                  f"{median([h['firstReadIndex'] for h in hay])} | {median([h['writes'] for h in hay])} | {sum(h['putFailures'] for h in hay)}/{sum(h['putAttempts'] for h in hay)} | "
                  f"{sum(h['viaMcp'] for h in hay)} / {sum(h['viaCli'] for h in hay)} | {fraction(valid, lambda run: bool(run['haystack']['skillsLoaded']))} | "
                  f"{median([run['usage']['cost'] for run in valid])} | {median([run['seconds'] for run in valid])} |")
    invalid = [run for run in scores if not run.get('valid')]
    if invalid:
        print('\nInvalid runs:')
        for run in invalid: print(f"- {run['run']}: {run.get('invalid')}")
    for condition in conditions:
        valid = [run for run in scores if run.get('valid') and run['condition'] == condition]
        print(f"\n{condition}: {len(valid)} valid runs, cost {round(sum(run['usage']['cost'] for run in valid), 2)}, "
              f"put refusals {sum(run['haystack']['putFailures'] for run in valid)} of {sum(run['haystack']['putAttempts'] for run in valid)} attempts, "
              f"unprompted skill drafts {sum(run.get('unpromptedSkillDrafts', 0) for run in valid)}, "
              f"sessions with messages answered by a fallback model {sum(1 for run in valid if run.get('fallback', {}).get('messages'))}")


if __name__ == '__main__':
    main()
