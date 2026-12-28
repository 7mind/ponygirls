# Chronicle annotation distillation pilot

This standalone experiment asks whether a small instruction model can learn to separate work from runtime noise, find task changes, and produce compact annotations. It uses **only synthetic conversations**. It does not read Chronicle, change the indexer, grade summary truth automatically, or measure retrieval or Arc throughput. Keep labels and adapters internal. Use a fresh private output directory outside the repository. Never point a model at private transcripts by substituting them for the fixtures.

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

A failed call produces a nonzero exit. Inspect failures, never repeat them to obtain a better result. A completed run can include failures. Missing end records or unanswered windows stop the comparison. For a human review give the reader `blind.txt`, not `key.json`. The three candidates are shuffled separately per case. The reference is hosted Qwen3.8-27B with reasoning requested off, not a local quantization.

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

`training.py` supplies 16 domains × 10 templates, disjoint by input from the pilot. Only exact teacher partitions enter training; fewer than 90% stops the run. Inspect rejected cases for whole patterns disappearing. Accepted summaries are still unverified. Both students use the same order, batch size, two epochs and rank-8 LoRA. The 9B recomputes activations to fit. Only answer tokens and the end marker contribute to loss. Generation uses BF16 text weights, local PyTorch kernels, non-thinking chat templates, greedy decoding and at most 512 new tokens. A length stop is a miss. Pass the pinned local base explicitly to reload the adapter; PEFT records the original training path in its metadata. Neither these models nor the teacher screen runs Chronicle’s production parser.
