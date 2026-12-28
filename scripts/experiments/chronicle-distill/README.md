# Chronicle annotation distillation pilot

For the later 4B experiment with separate evidence selection and synopsis adapters, see [Evidence-first training](EVIDENCE.md).

This standalone experiment asks whether a small instruction model can learn to separate work from runtime noise, find task changes, and produce compact annotations. It uses **only synthetic conversations**. It does not read Chronicle, change the indexer, or measure retrieval or Arc throughput. Independent models can flag factual discrepancies; they do not establish ground truth. Keep labels and adapters internal. Use a fresh private output directory outside the repository. Never point a model at private transcripts by substituting them for the fixtures.

## What counts

`pilot.txt` contains 90 cases; `corpus.py` adds ten stress cases. The unit is a single window with a fixed previous state, not an autoregressive replay of a session. Roles `s d u a t` are system, developer, user, assistant, tool. `p` supplies an earlier task. A `|` starts a message; `|.` starts a new line in the same one. `+`, `=`, `-` mark new work, continuation and context in the oracle only. A newline belongs to the preceding section. The model sees only the system prompt and the fragment payload. Neither the oracle nor group names are sent. The prompt/payload digest binds answers to cases.

The pilot asks for **exclusive ends only**, without the production JSON schema constraint. `score.py` rejects malformed answers, incomplete coverage, bad metadata and impossible continuations, without repairing them. `valid` counts structurally accepted windows. `coverage` requires the right kind for every Unicode scalar. `exact` additionally requires exactly the expected new-task starts; adjacent continuations of a task are equivalent to one span. All three are out of **all** windows. `lost` and `noise` count *valid* windows with one or more misclassified work or context scalars; invalid answers are reported separately. An empty or oversized final response is `response-size`. Never treat an exact partition as a factuality score. Keep the fixture verdicts fixed even where a human disagrees. Review summaries blind before selecting a teacher.

## Teacher screen

From this directory use Python 3.12+, Node 24, Pi 1.11.0 with its configured Codex authentication, and the configured Token Factory Pi package 0.3.0 with its normal environment credentials. `PI_SUBAGENTS_SDK_ROOT` names the installed Pi package, `PI_TOKEN_FACTORY_PACKAGE` the installed provider package. No interactive sign-in, model substitution or fallback. The provider calls are live. Each arm has four workers, one call per case, a 180-second request limit, 8192 requested completion tokens, 256 KiB of stream deltas and 64 KiB of final text. Four failed calls stop further scheduling. The outer timeout bounds the process. Numeric usage is provider-reported; effort is requested, not proof of provider behavior.

```bash
set -eu
umask 077
out=$(mktemp -d "$HOME/chronicle-pilot.XXXXXXXX")
for arm in astra sol deepseek reference; do
  if ! timeout 1800 node teachers.mjs "$arm" "$out" pilot; then
    echo "Failure in $arm; checking whether every window has an outcome" >&2
    python3 score.py "$out/pilot-$arm"
  fi
done
python3 score.py "$out"/pilot-{astra,sol,deepseek,reference}
python3 review.py "$out"
```

A failed call produces a nonzero exit. Inspect failures, never repeat them to obtain a better result. A completed run can include failures. Missing end records or unanswered windows stop the comparison. `review.py` exports anonymous answers for inspection; the decoding key is separate. The reference is hosted Qwen3.8-27B with reasoning requested off, not a local quantization.

### Independent summary checks

Use `first` for the original synthetic results and `second` for a fresh private directory. Only use the known teacher runs produced above. These two **live** runs submit synthetic sources and candidate summaries, never tags, scores, model names or answer keys. The candidates change position between judges. Neither judge is a candidate. They grade summaries collectively per window for lost facts or unsupported claims. A valid context-only answer has no summaries; an invalid candidate is unavailable, not an empty answer.

```bash
for judge in kimi glm; do
  timeout 1800 node teachers.mjs "$judge" "$second" judge "$first"
done
python3 judge.py "$first" --results "$second"
```

Each judge also gets eight anonymous controls, each containing a faithful summary, a material omission and a false claim. Require at least six triples separated correctly (clean vs defective) and valid main verdicts on at least 95% of windows per judge for `calibrated`. An incomplete run cannot be scored. A missing or malformed verdict counts as unknown for the whole window. `both-flag` means both found some defect, not necessarily the same one. Report the two votes separately even when both pass calibration.

## Students

Use local Hugging Face model directories with the exact last component of each model ID. Download the tokenizer, template and configuration for all three and the safetensors shards and index for the Qwens. Check the shard sizes and SHA-256 against the pinned revisions. No remote model code is required.

| Model | Revision |
|---|---|
| [Qwen/Qwen3.5-4B](https://huggingface.co/Qwen/Qwen3.5-4B/tree/851bf6e806efd8d0a36b00ddf55e13ccb7b8cd0a) | `851bf6e806efd8d0a36b00ddf55e13ccb7b8cd0a` |
| [Qwen/Qwen3.5-9B](https://huggingface.co/Qwen/Qwen3.5-9B/tree/c202236235762e1c871ad0ccb60c8ee5ba337b9a) | `c202236235762e1c871ad0ccb60c8ee5ba337b9a` |
| [google/gemma-4-E4B-it](https://huggingface.co/google/gemma-4-E4B-it/tree/4ecc2ba63bcac23ba4a767fc87025b1450f84c9c) | `4ecc2ba63bcac23ba4a767fc87025b1450f84c9c` |

The pilot used Python 3.12, torch 2.14.1+cu130, transformers 5.27.1, tokenizers 0.23.3, accelerate 1.16.0 and peft 0.22.0. Select one free 80 GiB-class CUDA device via `CUDA_VISIBLE_DEVICES`. Set `models` to the parent of the model directories. `context.py` needs only the tokenizers, templates and configurations. It also checks a separate token-dense input near the source limit, reserving 8192 tokens for an answer. This is a stress case, not a bound for all inputs.

```bash
set -eu
export HF_HUB_OFFLINE=1 HF_HUB_DISABLE_PROGRESS_BARS=1
python3 context.py "$models"/{Qwen3.5-4B,Qwen3.5-9B,gemma-4-E4B-it}
# Separate, live labeling call for the diagnostic, not a bulk teacher choice.
timeout 1800 node teachers.mjs astra "$out" train
for size in 4 9; do
  model="$models/Qwen3.5-${size}B"
  timeout 1800 python3 student.py "$model" "$out/base-$size"
  timeout 1800 python3 student.py "$model" "$out/adapter-$size" --labels "$out/train-astra"
  timeout 1800 python3 student.py "$model" "$out/tuned-$size" --adapter "$out/adapter-$size"
  python3 score.py "$out/base-$size" "$out/tuned-$size"
done
```

`training.py` supplies 16 domains × 10 templates, disjoint by input from the pilot. The original recipe trains only on exact teacher partitions; fewer than 90% stops the run. Inspect rejected cases for whole patterns disappearing. Accepted summaries are still unverified. Both students use the same order, batch size, two epochs and rank-8 LoRA. The 9B recomputes activations to fit. Only answer tokens and the end marker contribute to loss. Generation uses BF16 text weights, local PyTorch kernels, non-thinking chat templates, greedy decoding and at most 512 new tokens. A length stop is a miss. Pass the pinned local base explicitly to reload the adapter; PEFT records the original training path in its metadata. Neither these models nor the teacher screen runs Chronicle’s production parser.

## Matched 4B follow-up

Freeze `corpus.py --holdout` before training. Its 80 new windows are independent of the 100 diagnostic windows used to identify the failure pattern. The first 24 mix runtime and work within messages. Compare exactness across all windows, then the mixed subset, invalid answers, omissions, noise and individual regressions. Use the same prompt, scorer, base, template, seed, batch size, learning rate, epochs and generation settings. No new teacher calls are needed.

`mixed.py` keeps exact teacher labels and supplies authored targets only for the known mixed pattern that the filter rejected. It never rewrites an evaluation answer. An unresolved label or teacher acceptance below 90% stops training. Both recipes add 320 authored examples spanning 16 more domains. For 128 of these, `separate` puts the same sections into separate messages with their original roles instead of newline-delimited sections. The two arms have matching section text, intended tasks and summaries; packing changes input length and target coordinates. Both use activation checkpointing. Differences from the first adapter also include more optimizer updates; the matched pair, not the original adapter, isolates layout.

```bash
set -eu
model="$models/Qwen3.5-4B"
timeout 1200 python3 student.py "$model" "$second/fresh-first" --adapter "$first/adapter-4" --holdout
for recipe in separate mixed; do
  a="$second/adapter-$recipe"
  timeout 1800 python3 student.py "$model" "$a" --labels "$first/train-astra" --recipe "$recipe"
  timeout 1200 python3 student.py "$model" "$second/fresh-$recipe" --adapter "$a" --holdout
  timeout 1800 python3 student.py "$model" "$second/pilot-$recipe" --adapter "$a"
done
python3 score.py --holdout "$second"/fresh-{first,separate,mixed}
python3 score.py "$first/tuned-4" "$second"/pilot-{separate,mixed}
```

Use the actual first adapter and evaluation directory names if different. `pairs.json` records which answers came from the teacher, the corrections and the authored additions. Treat the synthetic cases as development data for any later tuning.

For the same independent review of the three student runs, use `timeout 1800 node teachers.mjs "$judge" "$second" judge-students "$second"` with each of `kimi` and `glm`, then `python3 judge.py "$second" --students --results "$second"`. These are additional live judgments, not training labels. Compare only valid, commonly graded windows when attributing differences to summary quality rather than partition validity.

## Contrast pairs: similar words, different jobs

This experiment changes **supervision**, not the loss or decoder. Use `first` and `second` as above and `third` for a new private directory. Freeze `corpus.py --paired` before training. `paired.txt` has 40 consecutive (background, task) pairs with the same role sequences, then 20 independent `Transfer` windows. Primary measure: **both** halves structurally exact, including task starts. Also report each half, transfer, all invalid answers, lost work and both earlier sets. Do not select solely on the number of background messages rejected.

`contrast.py` requests Sol metadata once per synthetic work seed, never once per layout. Each seed is used in five layouts. The generator assigns the boundaries. A structurally incorrect teacher answer gets the authored work text and topic as metadata, marked `positive-authored` in `pairs.json`; transport errors stop the experiment. Both new recipes start from the same pretrained weights, reuse the mixed recipe’s 480 training examples, then add identical work and either ordinary idle messages or hard lookalikes. The shuffle sees the same example order. Neither evaluation answers nor new reviewer votes enter training.

```bash
set -eu
umask 077
model="$models/Qwen3.5-4B"
# Live: synthetic work records only.
timeout 720 node teachers.mjs sol "$third" contrast
timeout 1200 python3 student.py "$model" "$third/paired-mixed" --adapter "$second/adapter-mixed" --paired
for arm in ordinary paired; do
  a="$third/adapter-$arm"
  timeout 1800 python3 student.py "$model" "$a" --labels "$first/train-astra" --recipe "$arm" --positives "$third/contrast-sol"
  timeout 1200 python3 student.py "$model" "$third/paired-$arm" --adapter "$a" --paired
  timeout 1200 python3 student.py "$model" "$third/fresh-$arm" --adapter "$a" --holdout
  timeout 1800 python3 student.py "$model" "$third/pilot-$arm" --adapter "$a"
done
# Separate live diagnostic: hosted 27B, same paired inputs, not the local quantized model.
timeout 1800 node teachers.mjs reference "$third" paired
python3 score.py --paired "$third"/paired-{mixed,ordinary,paired,reference}
python3 score.py --holdout "$second/fresh-mixed" "$third"/fresh-{ordinary,paired}
python3 score.py "$second/pilot-mixed" "$third"/pilot-{ordinary,paired}
# Live: anonymous summary checks with controls.
for judge in kimi glm; do
  timeout 1800 node teachers.mjs "$judge" "$third" judge-paired "$third"
done
python3 judge.py "$third" --paired --results "$third"
```

The 20 transfer cases measure behavior outside the paired task, not end-to-end search. Comparing either expanded recipe to the old mixed adapter also changes the optimizer step count. Only the matched ordinary/paired comparison holds the amount of supervision fixed.
