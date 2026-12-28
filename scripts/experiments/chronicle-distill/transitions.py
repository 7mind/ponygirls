"""Additional classification-only contrasts, generated from the training scenes."""

import argparse
import json
from pathlib import Path
import random

from corpus import compact, examples
from evidence_data import body, development
from scenes import TRAIN, bank, exam_cases
from score import require


REPLAY = 512


def contrasts(cards):
    for i, a in enumerate(cards):
        b = cards[(i+37) % len(cards)]
        c = cards[(i+59) % len(cards)]
        name = f'client-{100+i}'
        role = 'tsda'[i % 4]
        code = 400 + i % 23
        if i % 3 == 0:
            idle = f'<pane service="{name}" state="attached" width="{code}"/>'
            record = f'<inspection service="{name}" status="rejected" code="{code}" reason="missing column"/>'
        elif i % 3 == 1:
            idle = compact(dict(terminal=name, focused=False, width=code))
            record = compact(dict(deployment=name, committed=False, http=code, changes=0))
        else:
            idle = f'[console] channel={name} width={code} focus=lost'
            record = f'[quality check] channel={name} elapsed={code}ms limit=300ms verdict=FAIL'
        yield f'{role}-{idle}'
        yield f'{role}+{record}'
        yield f'u+Is {name} safe to start?|s-{a["notice"]}|t={record}|a=Start is blocked.'
        yield f'd+{a["request"]}|t={a["trace"]}|s-{idle}|a={a["conclusion"]}|u={a["followup"]}'
        yield f'p{a["request"]}|u+{b["request"]}|t={b["trace"]}|s-{c["notice"]}|u+{a["followup"]}'
        yield f'u+{a["request"]}|a={a["conclusion"]}|d+{c["request"]}|u+{a["fix"]}'
        yield f'u+{a["request"]}|t={a["trace"]}|s-{idle}|u=Getting back to {a["tag"]}: {a["followup"]}'
        yield f'u+{a["request"]}|u+{c["request"]}|s-{idle}|u+Getting back to {a["tag"]}: {a["followup"]}'
        yield f's-{idle}|.+{a["finding"]}|.-{b["notice"]}|d={a["fix"]}'
        if i % 8 == 0:
            length = (12, 31, 44, 64)[(i // 8) % 4]
            ticks = [f's-Display refresh {i}.{k} — no console input.' for k in range(length)]
            ticks[(i+5) % length] = f't+{record}'
            yield '|'.join(ticks)


def extension(root, seed):
    items = list(examples(('transitions', s) for s in contrasts(bank(root / 'scenes-sol', TRAIN))))
    train = [json.loads(line)['case'] for line in (root / 'fit.jsonl').read_text().splitlines()]
    seen = {body(x) for x in train}
    for cases in [*development().values(), exam_cases(root)]:
        seen.update(map(body, cases))
    require(seen.isdisjoint(map(body, items)), 'overlapping contrast')
    return items + random.Random(seed).sample(train, REPLAY)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('root', type=Path)
    args = parser.parse_args()
    for case in extension(args.root, 275):
        print(compact(dict(case=case)))
