"""Train a per-unit evidence tagger or the work-only synopsis adapter on the same frozen base."""

import argparse
import json
from pathlib import Path
import random
import time

import peft
import torch
import torch.nn.functional as F
import transformers

from context import tokens
from corpus import compact
from evidence import KINDS, SUMMARY_PROMPT, labels, tag_input, training_jobs, units
from score import require
from student import SEED, SMALL, TEXT_PARAMETERS, batch, checksum, save


EPOCHS = 2
RATE = 1e-4
RANK = 8
TRAIN_LIMIT = 4096


def base(directory):
    require(directory.name == SMALL, 'expected a local Qwen3.5-4B directory')
    tokenizer = transformers.AutoTokenizer.from_pretrained(directory, local_files_only=True)
    model, info = transformers.AutoModelForCausalLM.from_pretrained(
        directory, dtype=torch.bfloat16, device_map={'': 'cuda:0'}, attn_implementation='sdpa',
        local_files_only=True, use_kernels=False, output_loading_info=True)
    require(not any(info.values()) and model.num_parameters() == TEXT_PARAMETERS[SMALL], 'text checkpoint mismatch')
    return tokenizer, model


def verbalizers(tokenizer, model):
    ids = [tokenizer.encode(' ' + kind, add_special_tokens=False) for kind in KINDS]
    require(all(len(row) == 1 for row in ids) and len({row[0] for row in ids}) == len(ids), 'class token mismatch')
    return model.get_output_embeddings().weight.detach()[[row[0] for row in ids]].float()


def tag_scores(model, sequences, positions, classifier, pad):
    # Causal states at the markers cannot see padding to their right. Never compute full vocabulary logits here.
    inputs = torch.nn.utils.rnn.pad_sequence([torch.tensor(seq) for seq in sequences], batch_first=True,
                                             padding_value=pad).to('cuda')
    encoded = model.model(input_ids=inputs, use_cache=False).last_hidden_state
    markers = torch.cat([states[indices] for states, indices in zip(encoded, positions, strict=True)])
    return F.linear(markers.float(), classifier)


def summary_loss(model, rows, pad):
    inputs = batch([prefix + suffix for prefix, suffix in rows], pad)
    mask = batch([[1] * (len(prefix) + len(suffix)) for prefix, suffix in rows], 0)
    labels = batch([suffix for _, suffix in rows], -100)
    logits = model(input_ids=inputs, attention_mask=mask, use_cache=False,
                   logits_to_keep=labels.shape[1] + 1).logits[:, :-1]
    return F.cross_entropy(logits.reshape(-1, logits.shape[-1]).float(), labels.flatten())


def samples(data, tokenizer, mode):
    if mode == 'summary':
        unique = dict.fromkeys(pair for example in data for pair in training_jobs(example['case'], example['target']))
        for text, answer in unique:
            prefix = tokens(tokenizer, SUMMARY_PROMPT, text)
            suffix = tokenizer.encode(answer, add_special_tokens=False) + [tokenizer.eos_token_id]
            require(len(prefix) + len(suffix) <= TRAIN_LIMIT, 'overlong synopsis input')
            yield prefix, suffix
    else:
        for row in data:
            case = row['case']
            source = json.loads(case['payload'])
            items = units(source)
            ids, positions = tag_input(tokenizer, source, items, mode == 'preview')
            require(len(ids) <= TRAIN_LIMIT, 'overlong tagging input')
            yield ids, positions, labels(items, case['gold'])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('model', type=Path)
    parser.add_argument('data', type=Path)
    parser.add_argument('out', type=Path)
    parser.add_argument('mode', choices=('causal', 'preview', 'summary'))
    parser.add_argument('--refine', type=Path, help='start a classification-only pass from this checkpoint')
    args = parser.parse_args()
    if args.refine and args.mode == 'summary':
        parser.error('transitions apply only to the tagger')
    args.out.mkdir(mode=0o700)
    torch.manual_seed(SEED)
    rng = random.Random(SEED)
    tok, model = base(args.model)
    data = [json.loads(line) for line in args.data.read_text().splitlines()]
    rows = list(samples(data, tok, args.mode))
    require(rows, 'no examples')
    size = 8 if args.mode == 'summary' else 16
    settings = dict(mode=args.mode, base=SMALL, input=checksum(args.data), count=len(rows), seed=SEED,
                    batch=size, epochs=EPOCHS, rank=RANK, rate=RATE)
    if args.refine:
        start_info = json.loads((args.refine / 'trained.json').read_text())
        require(start_info['adapter'] == checksum(args.refine / 'adapter_model.safetensors') and
                start_info['mode'] == args.mode and start_info['base'] == SMALL, 'wrong starting tagger')
        settings.update(refinement=settings['input'], input=start_info['input'], parent=start_info['adapter'],
                        epochs=1, rate=3e-5)
        tuned = peft.PeftModel.from_pretrained(model, args.refine, is_trainable=True, local_files_only=True,
                                             strict_adapter_check='error')
    else:
        config = peft.LoraConfig(task_type='CAUSAL_LM', r=RANK, lora_alpha=2 * RANK, lora_dropout=0,
                                 target_modules=['q_proj', 'v_proj', 'in_proj_qkv', 'out_proj'])
        tuned = peft.get_peft_model(model, config)
    save(args.out / 'run.json', settings)
    tuned.gradient_checkpointing_enable(gradient_checkpointing_kwargs={'use_reentrant': False})
    tuned.train()
    classifier = verbalizers(tok, model)
    params = [p for p in tuned.parameters() if p.requires_grad]
    optimizer = torch.optim.AdamW(params, lr=settings['rate'], weight_decay=0.01)
    start = time.monotonic()
    for epoch in range(settings['epochs']):
        rng.shuffle(rows)
        # Bucket within shuffled blocks, not across the whole corpus.
        for i in range(0, len(rows), size * 8):
            block = sorted(rows[i:i+size*8], key=lambda r: len(r[0]))
            for j in range(0, len(block), size):
                group = block[j:j+size]
                if args.mode == 'summary':
                    loss = summary_loss(tuned, group, tok.pad_token_id)
                else:
                    seqs, positions, targets = zip(*group, strict=True)
                    scores = tag_scores(model, seqs, positions, classifier, tok.pad_token_id)
                    target = torch.tensor([label for seq in targets for label in seq], device='cuda')
                    loss = F.cross_entropy(scores, target)
                loss.backward()
                torch.nn.utils.clip_grad_norm_(params, 1.0, error_if_nonfinite=True)
                optimizer.step()
                optimizer.zero_grad(set_to_none=True)
                print(compact(dict(epoch=epoch+1, seen=i+j+len(group), loss=loss.item(),
                                   elapsed=round(time.monotonic()-start, 2))), flush=True)
        dest = args.out / f'epoch-{epoch+1}'
        tuned.save_pretrained(dest, safe_serialization=True, save_embedding_layers=False)
        save(dest / 'trained.json', dict(**settings, epoch=epoch+1, adapter=checksum(dest / 'adapter_model.safetensors')))


if __name__ == '__main__':
    main()
