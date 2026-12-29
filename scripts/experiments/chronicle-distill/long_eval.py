"""Sequential long-window evaluation. Never feed an oracle or an earlier arm’s carry to a model."""

import argparse
import json
from pathlib import Path
import time

import peft
import torch

from annotate import adapter, minibatches
from blocks import block_units, compact_input, decode_blocks, grounded_parts, message_units
from conversations import probes
from corpus import compact, digest
from evidence import NEW, tag_input, units
from evidence_data import development
from fit import base, tag_scores, verbalizers
from long_windows import FAMILIES, roll, session, split
from quality import structure
from scenes import frozen
from score import decode, require
from student import SMALL, save


SLOT = 65536


def sessions(name):
    if name == 'probe':
        yield from probes()
        return
    for i in range(len(FAMILIES[name])):
        role = 'tool' if i % 4 in (0, 3) else 'assistant'
        size = 123000 if i < 4 else 79000
        messages = list(session(name, i, size, i % 2 == 0, role))
        windows = list(split(messages))
        require(''.join(f['text'] for w in windows for f in w.fragments) == ''.join(m.text for m in messages),
                'fragment loss')
        yield i, windows


def analyze(source, gold, items, ids, logits, margin):
    labels = decode_blocks(source, items, logits, margin)
    parts = grounded_parts(source, items, labels)
    payload = compact(source)
    accepted = decode(payload, compact(dict(parts=parts)))
    metrics = structure(dict(payload=payload, gold=gold), accepted)
    return dict(input=digest(payload), sourceBytes=len(payload.encode()), blocks=len(items),
                lines=len(units(source)), tokens=len(ids), starts=labels.count(NEW),
                workParts=sum(part[0] != 'context' for part in parts), calls=0,
                parts=parts, labels=labels, **metrics)


@torch.inference_mode()
def infer(model, tok, sources, layout):
    inputs, class_positions, atoms = [], [], []
    classifier = verbalizers(tok, model)
    for src in sources:
        items = layout(src)
        if layout is message_units:
            ids, positions = compact_input(tok, src, items)
        else:
            ids, positions = tag_input(tok, src, items, True)
        require(len(ids) <= model.config.max_position_embeddings, 'overlong model input')
        atoms.append(items)
        inputs.append(ids)
        class_positions.append(positions)
    outputs = [None] * len(sources)
    for batch in minibatches(inputs):
        positions = [class_positions[i] for i in batch]
        scores = tag_scores(model, [inputs[i] for i in batch], positions, classifier, tok.pad_token_id)
        for i, logits in zip(batch, scores.split(list(map(len, positions))), strict=True):
            outputs[i] = atoms[i], inputs[i], logits.tolist()
    return outputs


def sequential(model, tok, name, layout, margin):
    for index, windows in sessions(name):
        previous = None
        for ordinal, window in enumerate(windows):
            src = dict(fragments=window.fragments, previous=previous)
            items, ids, logits = infer(model, tok, [src], layout)[0]
            row = analyze(src, window.gold, items, ids, logits, margin)
            previous = roll(src, row['parts'])
            yield dict(session=index, window=ordinal, sourceHash=digest(compact(window.fragments)),
                       prior=digest(compact(src['previous'])), carry=digest(compact(previous)),
                       overSlot=len(ids) > SLOT, logits=logits, **row)


def short(model, tok, banks, layout, margin):
    groups = development()
    for i, bank in enumerate(banks):
        groups[f'exam{i}'] = frozen(bank)
    for group, cases in groups.items():
        sources = [json.loads(c['payload']) for c in cases]
        scores = infer(model, tok, sources, layout)
        for i, (src, case, result) in enumerate(zip(sources, cases, scores, strict=True)):
            row = analyze(src, case['gold'], *result, margin)
            yield dict(session=group, window=i, overSlot=row['tokens'] > SLOT, **row)


def main():
    parser = argparse.ArgumentParser()
    for key in ('model', 'tagger', 'out'):
        parser.add_argument(key, type=Path)
    parser.add_argument('split', choices=('calibrate', 'test', 'short', 'probe'))
    layouts = parser.add_mutually_exclusive_group()
    layouts.add_argument('--lines', dest='layout', action='store_const', const=units)
    layouts.add_argument('--compact', dest='layout', action='store_const', const=message_units)
    parser.set_defaults(layout=block_units)
    parser.add_argument('--margin', type=float, required=True)
    parser.add_argument('--banks', nargs=2, type=Path)
    args = parser.parse_args()
    require(bool(args.banks) == (args.split == 'short'), 'supply both evaluation banks for short only')
    args.out.mkdir(mode=0o700)
    meta = adapter(args.tagger)
    require(meta['base'] == SMALL and meta['mode'] == 'preview', 'expected preview adapter')
    tok, model = base(args.model)
    tuned = peft.PeftModel.from_pretrained(model, args.tagger, adapter_name='spans', local_files_only=True,
                                         strict_adapter_check='error')
    tuned.eval()
    save(args.out/'run.json', dict(model=meta['adapter'], split=args.split, layout=args.layout.__name__, margin=args.margin))
    if args.split == 'short':
        stream = short(model, tok, args.banks, args.layout, args.margin)
    else:
        stream = sequential(model, tok, args.split, args.layout, args.margin)
    start = time.monotonic()
    count = exact = 0
    for row in stream:
        count += 1
        exact += row['exact']
        save(args.out / f'{count:04}.json', row)
        if count % 50 == 0 or args.split != 'short':
            print(compact({k: row[k] for k in ('session', 'window', 'tokens', 'starts', 'extraStarts',
                                                'missedStarts', 'whole', 'lost', 'noise', 'exact')}), flush=True)
    require(count, 'empty run')
    save(args.out/'end.json', dict(count=count, exact=exact, elapsed=round(time.monotonic()-start, 2)))


if __name__ == '__main__':
    main()
