"""One long-context refinement pass, mixing short replay into every optimizer step."""

import argparse
import json
from pathlib import Path
import random
import time

import peft
import torch
import torch.nn.functional as F

from annotate import adapter
from blocks import block_units, compact_input, grounded_parts, message_units
from conversations import training_sessions
from corpus import compact, digest
from evidence import labels, tag_input
from fit import base, tag_scores, verbalizers
from long_windows import FAMILIES, roll, session, split
from score import require
from student import SEED, SMALL, checksum, save


SIZES = (9000, 14000, 23000, 33500)
LONG_LIMIT = 32768
REPLAY_BATCH = 12
RATE = 2e-5


def training_windows():
    for i in range(32):
        n = len(FAMILIES['fit'])
        size = SIZES[(i // n + i) % len(SIZES)]
        role = 'tool' if (i // 2 + i // n) % 2 else 'assistant'
        messages = list(session('fit', i, size, (i + i // n) % 2, role))
        # Half of the sessions begin in a task opened before this window.
        previous = None
        if i % 4 >= 2:
            goal = messages[0].text
            previous = dict(initialSummary=goal, updatedSummary=goal, tags=[], sourceBytes=len(goal.encode()),
                            omittedPrefixBytes=0, sourceTail=[dict(messageId='m0', messagePosition=0, role='user', text=goal)])
        windows = list(split(messages))
        require(len(windows) == 1, 'training example must fit exactly one window')
        fragments, gold = windows[0].fragments, windows[0].gold
        if previous:
            fragments = [dict(f, index=f['index']-1) for f in fragments[1:]]
            gold = [[kind, i-1, j] for kind, i, j in gold]
            gold[0][0] = 'continue'
        yield dict(fragments=fragments, previous=previous), gold


def compact_windows():
    for messages in training_sessions():
        previous = None
        for w in split(messages):
            source = dict(fragments=w.fragments, previous=previous)
            yield source, w.gold
            items = message_units(source)
            previous = roll(source, grounded_parts(source, items, labels(items, w.gold)))


def sample(tokenizer, source, gold, packed):
    items = message_units(source) if packed else block_units(source)
    if packed:
        ids, positions = compact_input(tokenizer, source, items)
    else:
        ids, positions = tag_input(tokenizer, source, items, True)
    require(len(ids) <= LONG_LIMIT, 'overlong training input')
    return ids, positions, labels(items, gold)


def train(args):
    args.out.mkdir(mode=0o700)
    torch.manual_seed(SEED)
    rng = random.Random(SEED)
    info = adapter(args.tagger)
    require(info['mode'] == 'preview' and info['base'] == SMALL, 'expected preview adapter')
    tok, model = base(args.model)
    windows = list(compact_windows() if args.compact else training_windows())
    rng.shuffle(windows)
    rows = [sample(tok, src, gold, args.compact) for src, gold in windows]
    if not args.compact:
        require(min(len(row[0]) for row in rows) >= 8192, 'expected long examples')
    lengths = [len(row[0]) for row in rows]
    train_digest = digest(compact(windows))
    replay_digest = info['replay'] if args.compact else info['refinement']
    require(checksum(args.replay) == replay_digest, 'wrong short replay corpus')
    replay = [json.loads(row)['case'] for row in args.replay.read_text().splitlines()]
    short = [sample(tok, json.loads(x['payload']), x['gold'], args.compact)
             for x in rng.sample(replay, len(rows)*REPLAY_BATCH)]
    meta = dict(parent=info['adapter'], mode='preview', base=SMALL, count=len(rows), seed=SEED,
                rate=RATE, replay=replay_digest, refinement=train_digest, input=info['input'],
                layout='compact' if args.compact else 'blocks',
                replayBatch=REPLAY_BATCH, lengths=lengths, rank=info['rank'])
    save(args.out / 'run.json', meta)
    tuned = peft.PeftModel.from_pretrained(model, args.tagger, is_trainable=True, local_files_only=True,
                                         strict_adapter_check='error')
    tuned.gradient_checkpointing_enable(gradient_checkpointing_kwargs={'use_reentrant': False})
    tuned.train()
    classifier = verbalizers(tok, model)
    params = [p for p in tuned.parameters() if p.requires_grad]
    optimizer = torch.optim.AdamW(params, lr=RATE, weight_decay=0.01)
    start = time.monotonic()
    for i, row in enumerate(rows):
        losses = []
        for group in ([row], short[i*REPLAY_BATCH:(i+1)*REPLAY_BATCH]):
            seqs, positions, targets = zip(*group, strict=True)
            scores = tag_scores(model, seqs, positions, classifier, tok.pad_token_id)
            target = torch.tensor([label for seq in targets for label in seq], device='cuda')
            loss = F.cross_entropy(scores, target)
            (loss / 2).backward()
            losses.append(loss.item())
        norm = torch.nn.utils.clip_grad_norm_(params, 1.0, error_if_nonfinite=True)
        optimizer.step()
        optimizer.zero_grad(set_to_none=True)
        print(compact(dict(step=i+1, tokens=lengths[i], losses=losses, norm=norm.item(),
                           peak=torch.cuda.max_memory_allocated(), elapsed=round(time.monotonic()-start, 2))), flush=True)
    tuned.save_pretrained(args.out, safe_serialization=True, save_embedding_layers=False)
    save(args.out / 'trained.json', dict(**meta, adapter=checksum(args.out/'adapter_model.safetensors')))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for name in ('model', 'tagger', 'replay', 'out'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--compact', action='store_true', help='refine the long checkpoint on multi-turn compact views')
    train(parser.parse_args())
