# Dense output blocks for the 4B tagger

This opt-in experiment does not change `annotate.py`, existing prompts, saved profiles or the server. Try the **compact view with the original preview tagger** before converting another checkpoint. Supply only the tagger; this path never calls a synopsis model. It prioritizes throughput and structural evidence retention, not free-form summarization. Do not mix indexes produced by different profiles.

## Serving bridge (no PyTorch)

Import `blocks` from this directory. The only required local modules are `blocks.py`, `evidence.py`, `extract.py`, `score.py` and `corpus.py`. Take the parsed source object (`fragments`, `previous`) from the user message, not the outer OpenAI envelope. On a later window, use the actual previous object. It need not contain the next message and is not new source. Do not prepend carry as extra fragments.

```python
from blocks import prepare, response

items, ids, positions = prepare(tokenizer, source, usable_tag_slot_tokens)
# The host supplies this call: one raw logit triple per requested position, in order.
rows = score_at_positions(ids, positions)
content = response(source, items, rows, margin=1.0)
```

`tokenizer.encode(text, add_special_tokens=False)` must use the pinned Qwen tokenizer, without applying another chat template or prepending BOS. Keep the existing preview prompt and the three original token IDs, ordered **context, new, continue** (leading spaces in the verbalizers). Use raw logits, not probabilities. Positions are zero-based in the concatenated token stream; each row at the final colon predicts its next token. If prefill is chunked, retain every marked row across chunks. Do not decode any summary tokens. The result is a `parts` object with canonical half-open Unicode coordinates. JSON-encode it for `choices[0].message.content`; the HTTP envelope, authentication and errors remain with the host.

`prepare` checks the actual token count **before** dispatch, against the usable per-sequence capacity, not the aggregate capacity across slots. A `ValueError` is a rejected input or invalid bridge result, not a valid empty annotation. Report the stage and counts without exposing the transcript. Do not silently truncate the source. If a valid request exceeds the slot, the bridge must explicitly reject it or use a separately tested splitting policy. No guarantee that every 128 KiB source fits a 64K tagger slot: dense human turns and large system catalogs remain possible.

### Semantics and limitations

* `--lines` is the line-decision control. Default `long_eval.py` groups dense output **per fragment** without shortening its text. `--compact` instead groups dense output **per message inside the window**. A long unbroken record is treated as one output as well. Coalescing never crosses a role, position or message ID. User, developer, system and short mixed messages retain all previous boundaries.
* Output roles are `tool`, `toolResult`, `bashExecution`, `reasoning` and `assistant`. Preserve the collector's spelling in prompts, source identity and notes. Only the first three count as tool evidence when retaining a measurement before a short conclusion. Exclude case-folded output role names from keywords, including in carried notes.
* For a dense output message (at least eight line/fragment units), the tagger sees a head/tail excerpt of at most 384 Unicode scalars. The original source is used for all ranges. A mixed or multi-task block can still be mislabeled: facts in the middle are not necessarily visible to the classifier, and a dense message gets only one decision. This is not arbitrary inline splitting.
* Subtract the margin from NEW only within the same open output message, including a match on the last carried source excerpt. This is a soft preference, not a hard continuation rule. Blank output never opens a task. On a continuation, the note uses the original goal rather than recursively quoting the most recent rendered note. Short notices advance the source cursor without closing the task.
* Notes are bounded attributed excerpts. Up to four deterministic keywords are selected from the note and checked against evidence. A tag list can be empty. Unlike `extract-v1`, this profile has no summary slot, generation allowance or character-to-token budget approximation. Note and keyword usefulness in search needs separate evaluation.

## Reproduction on a CUDA research host

Use the previously pinned [base and environment](README.md) and [evidence experiment](EVIDENCE.md) with one free H100 per process. `old` is the original preview tagger directory, `replay` the first evidence experiment's `transitions.jsonl`, `first` and `second` the two frozen bank directories. Use `flash-linear-attention==0.6.2`, `fla-core==0.6.2` and `einops==0.8.2` in a training-only path `flash`. The plain inference environment omits them. Run offline. The normal trainer's 4K limit is unchanged.

```bash
set -eu
umask 077
export HF_HUB_OFFLINE=1 HF_HUB_DISABLE_PROGRESS_BARS=1
python3 -B -m unittest -v test_blocks
PYTHONPATH="$flash" python3 fit_long.py "$model" "$old" "$replay" "$run/long-tagger"
PYTHONPATH="$flash" python3 fit_long.py "$model" "$run/long-tagger" "$replay" "$run/compact-tagger" --compact
python3 long_eval.py "$model" "$old" "$run/calibrate-blocks" calibrate --margin 0
python3 long_eval.py "$model" "$old" "$run/test-margin" test --margin 1
python3 long_eval.py "$model" "$old" "$run/probe-lines" probe --lines --margin 0
python3 long_eval.py "$model" "$old" "$run/probe-compact" probe --compact --margin 1
python3 long_eval.py "$model" "$run/compact-tagger" "$run/probe-compact-refined" probe --compact --margin 1
python3 long_eval.py "$model" "$run/compact-tagger" "$run/short-compact-refined" short --compact --margin 1 --banks "$first" "$second"
```

Each output directory must be new. `test` was used for development after the first held-out pass; `probe` introduces different formats and more turns. Every model carries only its own previous accepted parts; `long_windows.roll` is a local reconstruction, not an HTTP test. The model sees source and prior summaries only. `extraStarts` and `missedStarts` are differences of start positions, not the difference in counts. `workParts` is the number of work intervals, including continuations after context; `calls` counts summary-model requests, not tagger prefills. All layouts in this harness use the same deterministic renderer. It runs the whole corpus at the base model's native capacity and marks `overSlot` separately for the 65,536-token deployment comparison. Require the complete `end.json`, inspect all per-window records and account for oversized or failed cases; never omit them from the denominator.
