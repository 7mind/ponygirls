"""Qwen3.5-4B and 9B BF16 LoRA diagnostics, each on one CUDA device."""

import argparse
import hashlib
import json
import random
import time
from pathlib import Path

import peft
import torch
import transformers
from torch.nn.utils.rnn import pad_sequence

from context import tokens
from contrast import augment
from corpus import compact, digest, evaluation_options, examples, pilot
from mixed import training_pairs
from score import require


SEED = 275
BATCH = 8
EPOCHS = 2
RATE = 1e-4
OUTPUT_LIMIT = 512
SMALL = 'Qwen3.5-4B'
TEXT_PARAMETERS = {SMALL: 4_205_751_296, 'Qwen3.5-9B': 8_953_803_264}


def save(path, obj):
    with path.open('x') as out:
        print(compact(obj), file=out)


def checksum(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def prompts(tok, cases):
    return [tokens(tok, x['system'], x['payload']) for x in cases]


def batch(ids, fill):
    return pad_sequence([torch.tensor(seq, dtype=torch.long) for seq in ids], batch_first=True,
                        padding_side='left', padding_value=fill).to('cuda')


def train(model, tok, args):
    teacher, pairs = training_pairs(args.labels, 'mixed' if args.positives else args.recipe)
    supplement = None
    if args.positives:
        supplement, pairs = augment(pairs, args.positives, args.recipe == 'paired')
    selected, manifest = [], []
    for case, target, origin in pairs:
        prefix = tokens(tok, case['system'], case['payload'])
        suffix = tok.encode(target, add_special_tokens=False) + [tok.eos_token_id]
        require(len(prefix) + len(suffix) <= 4096, 'overlong training pair')
        selected.append((case['key'], prefix, suffix))
        manifest.append(dict(key=case['key'], target=digest(compact(suffix)), origin=origin))
    config = peft.LoraConfig(task_type='CAUSAL_LM', r=8, lora_alpha=16, lora_dropout=0,
                             target_modules=['q_proj', 'v_proj', 'in_proj_qkv', 'out_proj'])
    model = peft.get_peft_model(model, config)
    if args.model.name != SMALL or args.recipe != 'original':
        model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={'use_reentrant': False})
    model.train()
    model.print_trainable_parameters()
    params = [p for p in model.parameters() if p.requires_grad]
    optimizer = torch.optim.AdamW(params, lr=RATE, weight_decay=0.01)
    rng = random.Random(SEED)
    save(args.out / 'pairs.json', dict(count=len(selected), teacher=teacher, supplement=supplement,
                                      recipe=args.recipe, used=manifest))
    start = time.monotonic()
    for epoch in range(EPOCHS):
        rng.shuffle(selected)
        for i in range(0, len(selected), BATCH):
            rows = selected[i:i+BATCH]
            seq = batch([x + y for _, x, y in rows], tok.pad_token_id)
            mask = batch([[1] * (len(x) + len(y)) for _, x, y in rows], 0)
            labels = batch([y for _, _, y in rows], -100)
            # All completions end at the right edge. The logit before each target predicts that token.
            width = labels.shape[1]
            logits = model(input_ids=seq, attention_mask=mask, use_cache=False,
                           logits_to_keep=width + 1).logits[:, :-1]
            loss = torch.nn.functional.cross_entropy(logits.reshape(-1, logits.shape[-1]).float(), labels.flatten())
            loss.backward()
            torch.nn.utils.clip_grad_norm_(params, 1.0, error_if_nonfinite=True)
            optimizer.step()
            optimizer.zero_grad(set_to_none=True)
            print(compact(dict(epoch=epoch + 1, examples=i + len(rows), loss=loss.item(),
                               seconds=round(time.monotonic() - start, 2))), flush=True)
    model.save_pretrained(args.out, safe_serialization=True, save_embedding_layers=False)
    save(args.out / 'trained.json', dict(epochs=EPOCHS, rate=RATE, batch=BATCH, seed=SEED,
         adapter=checksum(args.out / 'adapter_model.safetensors')))


@torch.inference_mode()
def evaluate(model, tok, args):
    identity = args.model.name
    if args.adapter:
        saved = json.loads((args.adapter / 'adapter_config.json').read_text())
        require(Path(saved['base_model_name_or_path']).name == identity, 'wrong adapter base')
        sha = checksum(args.adapter / 'adapter_model.safetensors')
        require(json.loads((args.adapter / 'trained.json').read_text())['adapter'] == sha, 'adapter mismatch')
        model = peft.PeftModel.from_pretrained(model, args.adapter, local_files_only=True).merge_and_unload(safe_merge=True)
        identity += ':' + sha
    model.eval()
    if args.exam:
        from scenes import frozen
        cases = frozen(args.exam)
    else:
        cases = list(examples(args.evaluation()))
    inputs = prompts(tok, cases)
    raw = ''.join(compact({k: x[k] for k in ('key', 'system', 'payload')}) + '\n' for x in cases)
    save(args.out / 'run.json', dict(input=digest(raw), id=identity, count=len(cases), maxNew=OUTPUT_LIMIT,
                                   dtype=str(model.dtype), gpu=torch.cuda.get_device_name(), batch=BATCH))
    start = time.monotonic()
    order = sorted(range(len(inputs)), key=lambda n: len(inputs[n]))
    done, errors = 0, 0
    while done < len(inputs):
        indices = order[done:done+BATCH]
        if len(inputs[indices[-1]]) > 8192:
            indices = indices[:1]
        ids = batch([inputs[i] for i in indices], tok.pad_token_id)
        mask = batch([[1] * len(inputs[i]) for i in indices], 0)
        out = model.generate(input_ids=ids, attention_mask=mask, do_sample=False, use_cache=True,
                             eos_token_id=tok.eos_token_id, pad_token_id=tok.pad_token_id,
                             max_new_tokens=OUTPUT_LIMIT)
        for idx, generated in zip(indices, out[:, ids.size(1):].tolist(), strict=True):
            key = cases[idx]['key']
            row = dict(key=key, model=identity, promptTokens=len(inputs[idx]))
            if tok.eos_token_id not in generated:
                row['error'] = 'length'
                errors += 1
            else:
                end = generated.index(tok.eos_token_id)
                row.update(text=tok.decode(generated[:end], skip_special_tokens=False), generatedTokens=end + 1)
            save(args.out / f'{key}.json', row)
        done += len(indices)
        print(compact(dict(completed=done, errors=errors, width=ids.size(1), elapsed=round(time.monotonic()-start, 2))), flush=True)
    save(args.out / 'end.json', dict(completed=done, errors=errors, peakDeviceBytes=torch.cuda.max_memory_allocated(),
                                     elapsedMs=round((time.monotonic()-start) * 1000)))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('model', type=Path)
    parser.add_argument('out', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--labels', type=Path, help='train instead of generating')
    mode.add_argument('--adapter', type=Path, help='evaluate a saved adapter')
    parser.add_argument('--recipe', choices=('original', 'separate', 'mixed', 'ordinary', 'paired'), default='original')
    parser.add_argument('--positives', type=Path, help='teacher metadata for the contrast pairs')
    evaluation_options(parser)
    parser.add_argument('--exam', type=Path, help='evaluate the frozen synthetic exam')
    args = parser.parse_args()
    if args.exam and args.evaluation is not pilot:
        parser.error('choose only one evaluation set')
    if (args.exam or args.evaluation is not pilot) and args.labels:
        parser.error('evaluation windows cannot be used for training')
    if (args.recipe in ('ordinary', 'paired')) != bool(args.positives):
        parser.error('--positives is required only for ordinary and paired training')
    if not args.labels and args.recipe != 'original':
        parser.error('a training recipe needs --labels')
    require(args.model.name in TEXT_PARAMETERS, 'unknown model directory')
    args.out.mkdir(mode=0o700)
    torch.manual_seed(SEED)
    tok = transformers.AutoTokenizer.from_pretrained(args.model, local_files_only=True)
    model, info = transformers.AutoModelForCausalLM.from_pretrained(
        args.model, dtype=torch.bfloat16, device_map={'': 'cuda:0'}, attn_implementation='sdpa',
        local_files_only=True, use_kernels=False, output_loading_info=True)
    require(not any(info.values()) and model.num_parameters() == TEXT_PARAMETERS[args.model.name],
            'unexpected text checkpoint')
    if args.labels:
        train(model, tok, args)
    else:
        evaluate(model, tok, args)


if __name__ == '__main__':
    main()
