"""Assemble an offline, provenance-bound supervised set from synthetic training banks only."""

import argparse
import json
from pathlib import Path

from contrast import augment
from corpus import compact, examples, holdout, paired, pilot
from mixed import labeled, training_pairs
from scenes import TRAIN, bank, exam_cases
from score import require


def training_rows(cards):
    for i, a in enumerate(cards):
        b = cards[(i + 19) % len(cards)]
        task, trace, result, question = (a[k] for k in ('request', 'trace', 'conclusion', 'followup'))
        fact, change, popup, panel = (a[k] for k in ('finding', 'fix', 'notice', 'panel'))
        second = b['request']
        role = 'adstu'[i % 5]
        tags = [a['tag']]
        first = (task, tags)
        status = (task + ' ' + trace, tags)
        complete = (a['brief'], tags)
        further = (a['brief'] + ' ' + question, tags)
        other = (second, [b['tag']])
        yield f'{role}-{popup}|.-{panel}|s-{b["notice"]}', []
        yield f'p{task}|s-{panel}|d-{popup}', []
        yield f'{role}+{fact}', [(fact, tags)]
        yield f's-{popup}|{role}+{change}|.-{panel}', [(change, tags)]
        yield f'{role}-{panel}|.+{fact}|.-{popup}', [(fact, tags)]
        yield f'd-{popup}|.+{change}|s-{panel}', [(change, tags)]
        yield f'u+{task}|t={trace}|a={result}', [complete]
        yield f'u+{task}|d-{panel}|t={trace}|s-{popup}|a={result}', [first, status, complete]
        yield f'p{task}|s-{popup}|t={trace}|a={result}|u={question}', [further]
        yield f'p{task}|u={question}|.-{panel}', [(task + ' ' + question, tags)]
        yield f'p{second}|{role}+{task}|t={trace}|a={result}', [complete]
        yield f'd+{task}|t={trace}|a={result}|u={question}|d+{second}', [further, other]
        yield f'u+{task}|s-{popup}|u+{second}|d-{panel}|u+{change}', [first, other, (change, tags)]
        yield f'u+{task}|a-{panel}|.={trace}|.={result}|.-{popup}', [first, complete]
        yield f'd+{task}|t={trace}|.-{panel}|a={result}|u={question}', [status, further]
        yield f'u+{task}|t={trace}|a={result}|s-{popup}|u+{second}|t={b["trace"]}|a={b["conclusion"]}', [
            complete, (b['brief'], [b['tag']])]


def body(case):
    return ''.join(f['text'].replace('\n', '') for f in json.loads(case['payload'])['fragments'])


def development():
    return {'pilot': list(examples(pilot())), 'fresh': list(examples(holdout())), 'paired': list(examples(paired()))}


def assemble(root, labels, positives):
    _, base = training_pairs(labels, 'mixed')
    _, prior = augment(base, positives, True)
    rows = []
    seen_idle = set()
    for spec, metadata in training_rows(bank(root / 'scenes-sol', TRAIN)):
        if not metadata:
            if spec in seen_idle:
                continue
            seen_idle.add(spec)
        rows.append((spec, metadata))
    generated = examples(('scene', spec) for spec, _ in rows)
    for case, (_, metadata) in zip(generated, rows, strict=True):
        prior.append(labeled(case, metadata, 'scene'))
    keys = {c['key'] for c, _, _ in prior}
    require(len(keys) == len(prior), 'duplicate training window')
    texts = {body(c) for c, _, _ in prior}
    sets = development()
    sets['exam'] = exam_cases(root)
    for name, cases in sets.items():
        require(texts.isdisjoint(map(body, cases)), f'training overlap: {name}')
    require({body(c) for c in sets['exam']}.isdisjoint(body(c) for k, cases in sets.items() if k != 'exam' for c in cases),
            'exam overlaps development')
    return prior


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('root', type=Path)
    parser.add_argument('labels', type=Path)
    parser.add_argument('positives', type=Path)
    args = parser.parse_args()
    pairs = assemble(args.root, args.labels, args.positives)
    with (args.root / 'fit.jsonl').open('x') as out:
        for case, target, origin in pairs:
            print(compact(dict(case=case, target=json.loads(target), origin=origin)), file=out)
