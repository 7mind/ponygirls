"""Score work loss and joint factual/structural acceptance on the frozen synthetic exam."""

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path

from corpus import compact
from score import assess, decode, load_run, partition, report, require


def structure(case, parts):
    expected, starts = partition(case['payload'], case['gold'])
    actual, predicted = partition(case['payload'], parts)
    task = 0
    found = {}
    missed = noise = 0
    for i, (work, retained) in enumerate(zip(expected, actual, strict=True)):
        if i in starts:
            task += 1
        if work:
            found[task] = found.get(task, False) or bool(retained)
            missed += not retained
        else:
            noise += retained
    return dict(exact=actual == expected and starts == predicted, tasks=len(found),
                whole=sum(not present for present in found.values()), lost=missed > 0, noise=noise > 0,
                missedStarts=len(starts - predicted), extraStarts=len(predicted - starts))


def screen(cases, skeletons):
    counts = Counter(windows=0, exact=0, whole=0, lost=0, noise=0)
    errors = []
    for i, (case, parts) in enumerate(zip(cases, skeletons, strict=True), 1):
        metrics = structure(case, parts)
        counts.update(windows=1, **metrics)
        if not metrics['exact']:
            errors.append(i)
    return dict(**counts, errors=errors)


def audit(cases, rows, judgments):
    require(len(cases) == len(rows) == len(judgments), 'incomplete outcome set')
    counts = Counter(work=0, jointWork=0, whole=0, unavailable=0, bothOK=0, ungraded=0)
    flags = defaultdict(list)
    groups = defaultdict(Counter)
    for number, (case, response, votes) in enumerate(zip(cases, rows, judgments, strict=True), 1):
        score = assess(case, response)
        work = any(p[0] != 'context' for p in case['gold'])
        counts['work'] += work
        groups[case['group']].update(windows=1, exact=score.get('exact', False))
        if 'error' in score:
            flags['invalid'].append(number)
            counts['unavailable'] += work
            continue
        value = structure(case, decode(case['payload'], response['text']))
        counts['whole'] += value['whole']
        counts['unavailable'] += value['lost']
        if value['whole']:
            flags['silentDrop'].append(number)
        if votes is None:
            flags['ungraded'].append(number)
            counts['ungraded'] += 1
        elif all(vote == 'OK' for vote in votes):
            counts['bothOK'] += 1
            counts['jointWork'] += work and value['exact']
        else:
            flags['disagree' if 'OK' in votes else 'bothFlag'].append(number)
    return dict(**report(cases, rows), **counts, flags=flags, groups=groups)


def grade(root):
    from evidence_data import development
    from scenes import frozen
    import judge
    panel = judge.EXAM
    cases = frozen(root)
    joint = judge.evaluate(root, root, panel)
    verdicts = []
    for name in judge.JUDGES:
        packets = list(judge.packets(root, name, panel))
        rows = load_run(root / f'{panel.output}-{name}', packets)
        verdicts.append([judge.verdicts(req, row) for req, row in zip(packets, rows, strict=True)][:len(cases)])
    results = {}
    for arm in panel.arms:
        votes = [None if not a or not b else (a[arm], b[arm]) for a, b in zip(*verdicts, strict=True)]
        results[arm] = audit(cases, load_run(root / f'{panel.source}-{arm}', cases), votes)
    profile = json.loads((root / 'exam-candidate' / 'profile.json').read_text())
    require(profile == json.loads((root / 'development' / 'profile.json').read_text()), 'changed candidate')
    identity = ':'.join([profile['tagger']['base'], profile['tagger']['adapter'], profile['summary']['adapter']])
    if 'renderer' in profile:
        identity += ':' + profile['renderer']
    require(json.loads((root / 'exam-candidate' / 'run.json').read_text())['id'] == identity, 'exam identity')
    prior = {}
    for name, earlier in development().items():
        outputs = load_run(root / 'development' / name, earlier)
        require(outputs[0]['model'] == identity, 'development identity')
        prior[name] = report(earlier, outputs)
    current = results['candidate']
    require(current['total'] == 160 and current['work'] == 128, 'wrong exam composition')
    passed = (joint['calibrated'] and current['whole'] == 0 and current.get('exact', 0) * 100 >= current['total'] * 95
              and current['jointWork'] * 100 >= current['work'] * 90)
    prior_exact = sum(row.get('exact', 0) for row in prior.values())
    return dict(meetsThreshold=passed and prior_exact >= 250, examPass=passed, results=results,
                judges=joint, development=prior, developmentExact=prior_exact)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('root', type=Path)
    args = parser.parse_args()
    print(compact(grade(args.root)))
