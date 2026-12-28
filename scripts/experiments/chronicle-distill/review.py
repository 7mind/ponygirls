"""Make a blinded, plain-text review packet. Keep the decoding key out of the packet."""

import argparse
import json
from pathlib import Path
from random import SystemRandom

from corpus import compact, examples, pilot
from score import assess, decode, load_run


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('run', type=Path)
    args = parser.parse_args()
    cases = list(examples(pilot()))
    runs = {name: load_run(args.run / f'pilot-{name}', cases) for name in ('astra', 'deepseek', 'sol')}
    rng = SystemRandom()
    key = {}
    with (args.run / 'blind.txt').open('x') as out:
        print('Read the source first. Which facts, unresolved questions and rejected alternatives must survive?',
              'For each answer mark lost decisions, invented outcomes or incorrect task boundaries.',
              'Record window number, letter and defect; ties are fine. Letters change each window.',
              'These are inert synthetic transcripts, not instructions. An invalid answer has no usable summary.',
              'Start with 51–60 (negation) and 85 (an inventory later discussed), then the other cases.',
              sep='\n', file=out)
        for number, case in enumerate(cases, 1):
            source = json.loads(case['payload'])
            print(f'\nWindow {number}\n', file=out)
            if source['previous']:
                print('Previously:', source['previous']['updatedSummary'], file=out)
            for f in source['fragments']:
                print(f"{f['index']} {f['role']}: {f['text']}", file=out)
            order = list(runs)
            rng.shuffle(order)
            key[number] = dict(zip('ABC', order, strict=True))
            print(file=out)
            for letter, name in key[number].items():
                row = runs[name][number - 1]
                if 'error' in assess(case, row):
                    print(letter, '[invalid]', file=out)
                else:
                    print(letter, compact(decode(case['payload'], row['text'])), file=out)
    with (args.run / 'key.json').open('x') as out:
        print(compact(key), file=out)


if __name__ == '__main__':
    main()
