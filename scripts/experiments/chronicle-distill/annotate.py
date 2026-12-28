"""One 4B base, a line tagger, and an independent synopsis adapter. No archive access."""

import argparse
import json
from pathlib import Path
import time

import peft
import torch

from context import tokens
from corpus import compact, digest
from evidence import SUMMARY_PROMPT, TAG_PROMPT, decisions, plan, tag_input, units
from evidence_data import development
from extract import MAX_NOTE, grounded
from fit import base, tag_scores, verbalizers
from quality import screen
from scenes import frozen
from score import decode, require
from student import batch, checksum, save


BATCH = 16
MAX_SUMMARY_TOKENS = 320


def adapter(directory):
    info = json.loads((directory / 'trained.json').read_text())
    require(checksum(directory / 'adapter_model.safetensors') == info['adapter'], 'adapter checksum')
    return info


def minibatches(sequences):
    order = sorted(range(len(sequences)), key=lambda i: len(sequences[i]))
    offset = 0
    while offset < len(order):
        indices = order[offset:offset+BATCH]
        if len(sequences[indices[-1]]) > 4096:
            indices = indices[:1]
        yield indices
        offset += len(indices)


@torch.inference_mode()
def classify(model, tok, sources, preview):
    classifier = verbalizers(tok, model)
    encoded, positions, units_by_case = [], [], []
    for source in sources:
        atoms = units(source)
        seq, indices = tag_input(tok, source, atoms, preview)
        require(len(seq) <= model.config.max_position_embeddings, 'overlong input')
        units_by_case.append(atoms)
        encoded.append(seq)
        positions.append(indices)
    results = [None] * len(sources)
    for ids in minibatches(encoded):
        offsets = [positions[i] for i in ids]
        logits = tag_scores(model, [encoded[i] for i in ids], offsets, classifier, tok.pad_token_id)
        require(torch.isfinite(logits).all().item(), 'nonfinite class scores')
        for i, scores in zip(ids, logits.split([len(o) for o in offsets]), strict=True):
            predictions = decisions(scores.tolist(), sources[i]['previous'] is not None)
            parts, jobs = plan(sources[i], units_by_case[i], predictions)
            results[i] = dict(parts=parts, jobs=jobs, promptTokens=len(encoded[i]), labels=predictions)
    return results


@torch.inference_mode()
def summarize(model, tok, results):
    jobs = [(i, slot, text) for i, row in enumerate(results) for slot, text in row['jobs']]
    prompts = [tokens(tok, SUMMARY_PROMPT, text) for _, _, text in jobs]
    for group in minibatches(prompts):
        ids = batch([prompts[i] for i in group], tok.pad_token_id)
        mask = batch([[1] * len(prompts[i]) for i in group], 0)
        out = model.generate(input_ids=ids, attention_mask=mask, do_sample=False, use_cache=True,
                             eos_token_id=tok.eos_token_id, pad_token_id=tok.pad_token_id,
                             max_new_tokens=MAX_SUMMARY_TOKENS)
        for idx, generated in zip(group, out[:, ids.size(1):].tolist(), strict=True):
            i, slot, _ = jobs[idx]
            row = results[i]
            if tok.eos_token_id not in generated:
                row['error'] = 'length'
                continue
            end = generated.index(tok.eos_token_id)
            summary, _, tags = tok.decode(generated[:end], skip_special_tokens=False).partition('\n')
            row['parts'][slot].extend([summary.strip(), [t.strip() for t in tags.split(';')] if tags.strip() else []])
            row['outputTokens'] = row.get('outputTokens', 0) + end + 1
    return len(jobs)


def publish(directory, cases, results, identity, meta, start):
    raw = ''.join(compact({k: x[k] for k in ('key', 'system', 'payload')}) + '\n' for x in cases)
    save(directory / 'run.json', dict(input=digest(raw), id=identity, count=len(cases), **meta))
    errors = 0
    for case, result in zip(cases, results, strict=True):
        record = dict(key=case['key'], model=identity, promptTokens=result['promptTokens'],
                      outputTokens=result.get('outputTokens', 0), labels=result['labels'])
        if 'error' in result:
            record['error'] = result['error']
        else:
            text = compact(dict(parts=result['parts']))
            try:
                decode(case['payload'], text)
            except ValueError as exc:
                record['error'] = str(exc)
            else:
                record['text'] = text
        errors += 'error' in record
        save(directory / (record['key'] + '.json'), record)
    save(directory / 'end.json', dict(completed=len(cases), errors=errors,
         elapsedMs=round((time.monotonic() - start) * 1000), peakDeviceBytes=torch.cuda.max_memory_allocated()))
    print(compact(dict(done=len(cases), errors=errors, identity=identity)), flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('model', type=Path)
    parser.add_argument('tagger', type=Path)
    parser.add_argument('out', type=Path)
    parser.add_argument('--summary', type=Path, help='omit for structural development screening only')
    parser.add_argument('--exam', type=Path, help='frozen evaluation root')
    parser.add_argument('--grounded', action='store_true', help='use attributed excerpts and source-supported tags')
    args = parser.parse_args()
    if (args.exam or args.grounded) and not args.summary:
        parser.error('complete annotations require the synopsis adapter')
    sets = {'exam': frozen(args.exam)} if args.exam else development()
    args.out.mkdir(mode=0o700)
    tok, model = base(args.model)
    tagger = adapter(args.tagger)
    require(tagger['mode'] in ('causal', 'preview'), 'wrong tagging adapter')
    tuned = peft.PeftModel.from_pretrained(model, args.tagger, adapter_name='spans', local_files_only=True,
                                          strict_adapter_check='error')
    meta = dict(tagger=tagger, tagPrompt=digest(TAG_PROMPT), gpu=torch.cuda.get_device_name(), batch=BATCH)
    if args.summary:
        summary = adapter(args.summary)
        require(summary['mode'] == 'summary' and summary['input'] == tagger['input'], 'incompatible synopsis adapter')
        tuned.load_adapter(args.summary, adapter_name='synopsis', local_files_only=True, strict_adapter_check='error')
        meta.update(summary=summary, summaryPrompt=digest(SUMMARY_PROMPT), limit=MAX_SUMMARY_TOKENS)
        if args.grounded:
            meta.update(noteLimit=MAX_NOTE, renderer='extract-v1')
    save(args.out / 'profile.json', meta)
    for split, cases in sets.items():
        dest = args.out if args.exam else args.out / split
        if dest != args.out:
            dest.mkdir()
        start = time.monotonic()
        tuned.set_adapter('spans', inference_mode=True)
        tuned.eval()
        sources = [json.loads(c['payload']) for c in cases]
        results = classify(model, tok, sources, tagger['mode'] == 'preview')
        if args.summary:
            tuned.set_adapter('synopsis', inference_mode=True)
            tuned.eval()
            jobs = summarize(tuned, tok, results)
            identity = ':'.join([args.model.name, tagger['adapter'], summary['adapter']])
            if args.grounded:
                identity += ':' + meta['renderer']
                for source, row in zip(sources, results, strict=True):
                    if 'error' not in row:
                        grounded(source, units(source), row['labels'], row['parts'])
            publish(dest, cases, results, identity, dict(**meta, jobs=jobs), start)
        else:
            metrics = screen(cases, [r['parts'] for r in results])
            save(dest / 'screen.json', metrics)
            save(dest / 'labels.json', {c['key']: row['labels'] for c, row in zip(cases, results, strict=True)})
            print(split, compact(metrics), flush=True)


if __name__ == '__main__':
    main()
