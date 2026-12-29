# Evidence-first 4B experiment

For the later opt-in torch-free serving functions, long-session training and sequential replay, see [Dense output blocks](BLOCKS.md).

This research pilot separates selecting source evidence from writing summaries. One Qwen3.5-4B text model loads two LoRA adapters. The first scores three class tokens at line ends in a causal pass. The second sees only selected work for the current task and, on continuation, the prior goal. Code supplies half-open Unicode coordinates, groups runs and serializes the result. Nothing here changes Chronicle’s production indexing policy.

The gate is on a frozen synthetic exam: at least 95% structurally exact, at least 90% of all work-bearing windows exact and accepted by **both** independent summary reviewers, and no whole task silently omitted. Reviewers must pass the calibration requirements below. Check the original 280 development windows for regressions as well. This is not a production or speed qualification. In particular, the tagger can split at line and fragment boundaries, not at arbitrary positions inside a line. Each example has fixed earlier state, not the output of an earlier model call.

## Data and scope

Use the environment, model directory, credentials and earlier result directories described in [the pilot instructions](README.md). `first` holds the original Astra training outputs. `third` holds the 32 Sol metadata records from the contrast experiment. `model` is the pinned Qwen3.5-4B directory. Use a new private `root`. Only use controlled, synthetic inputs. The teacher and review commands are live; model fitting, local inference and scoring run offline. Never submit private archives or model weights. A missing or malformed input must be investigated, not skipped or retried for a different score.

```bash
set -eu
umask 077
root=$(mktemp -d "$HOME/annotation-evidence.XXXXXXXX")
timeout 1800 node teachers.mjs sol "$root" scenes
timeout 1200 node teachers.mjs astra "$root" exam
python3 scenes.py --cases "$root" > "$root/locked.jsonl"
python3 evidence_data.py "$root" "$first/train-astra" "$third/contrast-sol"
```

Sol writes 128 synthetic event records. Combine them with the previous 800 training windows. Repeated identical all-idle training messages count only once. The synopsis task deduplicates identical input/target pairs. Astra independently writes 32 other records, in English, Chinese and Russian. The exam has five layouts per topic: background, measurement, desired change interleaved with notices, task and outcome, and switching or returning to work. Additional UI snapshots distinguish repeated notices. The slots determine the intended categories, not an annotator’s prediction. The generated inputs and oracle must remain identical to `locked.jsonl`; freeze a digest before fitting. Check topic, whole-window text and input disjointness. Do not treat the five layouts of a topic as independent samples.

## Training and development

```bash
export HF_HUB_OFFLINE=1 HF_HUB_DISABLE_PROGRESS_BARS=1
for mode in causal preview summary; do
  timeout 3400 python3 fit.py "$model" "$root/fit.jsonl" "$root/$mode" "$mode"
done
for mode in causal preview; do
  for epoch in 1 2; do
    python3 annotate.py "$model" "$root/$mode/epoch-$epoch" "$root/check-$mode-$epoch"
  done
done
```

The first pass exposed errors on structured tool results and returning to earlier topics. A separate refinement starts from each first epoch with a fresh optimizer and lower learning rate, adding 1,168 new classification examples and replaying 512 from the training set. It uses no new exam examples or test labels.

```bash
python3 transitions.py "$root" > "$root/transitions.jsonl"
for mode in causal preview; do
  python3 fit.py "$model" "$root/transitions.jsonl" "$root/refine-$mode" "$mode" --refine "$root/$mode/epoch-1"
  python3 annotate.py "$model" "$root/refine-$mode/epoch-1" "$root/check-refine-$mode"
done
```

Select using development only, prioritizing retention of entire tasks, then exact structure. The optional preview is a bounded copy of the input, never a label. The three vocabulary rows are fixed; only LoRA weights are learned. A continuation is impossible before a task opens. Background cannot close an open task. The synopsis adapter uses next-token loss on the answer and EOS only. It receives the selected text and roles since the most recent new task, with head and tail retained on long tasks; this bound is not applied to source coverage. It returns a synopsis and semicolon-separated tags. A length stop or rejected metadata makes the whole window a miss. No model supplies source offsets.

Use the chosen paths as `tagger` and `summary`. Generate complete development answers and use `score.py` for the three directories (`pilot`, `fresh` with `--holdout`, `paired` with `--paired`). Keep both the gains and the regressions. Confirm that at least 250 of 280 are exact, the total of the prior paired adapter. Record the candidate identities before seeing any exam outputs.

```bash
python3 annotate.py "$model" "$tagger" "$root/development" --summary "$summary"
```

## First locked assessment

```bash
python3 annotate.py "$model" "$tagger" "$root/exam-candidate" --summary "$summary" --exam "$root"
python3 student.py "$model" "$root/exam-prior" --adapter "$third/adapter-paired" --exam "$root"
timeout 1800 node teachers.mjs reference "$root" exam
for judge in kimi glm; do
  timeout 1800 node teachers.mjs "$judge" "$root" judge-exam "$root"
done
python3 quality.py "$root"
```

The input digest identifies the canonical case, not identical inference prompts. The paired adapter and hosted reference use the compact generative protocol; the new adapter uses the separate tag and synopsis prompts. Compare complete outcomes, not weight size or decode cost in isolation. Kimi and GLM see the synthetic source and reordered summary sets only. Each must return readable verdicts on at least 95% of windows and distinguish a faithful answer from two defective ones in at least six of eight calibration triples. Disagreement and unreadable verdicts do not count as joint successes. The judges are not ground truth and do not assess tags. A silent omission means that no scalar from a gold task, including its continuations, was selected in an otherwise valid response. Invalid windows are failures separately; `unavailable` also counts work-bearing windows with any loss. A failed exam stays in the record and is not fresh evidence for further model selection.

## Independent follow-up: attributed excerpts

The first assessment passed the segmentation target but failed the joint target. In particular a generated summary confused how many files were processed with how many failed. `--grounded` leaves both adapters fixed. It replaces free paraphrase with up to 480 Unicode scalars of extractive notes: the opening goal, the latest selected statement and, on follow-up or a terse conclusion, the latest relevant response or tool result. Role prefixes distinguish a request from an outcome; ellipses indicate omitted text. On continuation, the original task’s evidence is included without interleaved runtime notices. A new task clears that history. The synopsis adapter still generates metadata. Only tags whose normalized terms are present in the selected material survive. Some spans have no tags. No repair is attempted on a length stop.

Use a new private `next` directory and the same pinned `model`, `tagger`, `summary` and previous `root`. Freeze the second bank before inference. It has 32 different topics with the same five kinds of windows, a different client snapshot rotation and different subject pairings. Check whole-input separation from the earlier sets. Compare the same adapters without and with the new renderer and the hosted reference. Apply the same gate to all 160 windows without dropping cases or rerunning a judgment.

```bash
timeout 1200 node teachers.mjs astra "$next" grounded
python3 scenes.py --cases "$next" > "$next/locked.jsonl"
python3 annotate.py "$model" "$tagger" "$next/development" --summary "$summary" --grounded
python3 annotate.py "$model" "$tagger" "$next/exam-prior" --summary "$summary" --exam "$next"
python3 annotate.py "$model" "$tagger" "$next/exam-candidate" --summary "$summary" --exam "$next" --grounded
timeout 1800 node teachers.mjs reference "$next" exam
for judge in kimi glm; do
  timeout 1800 node teachers.mjs "$judge" "$next" judge-exam "$next"
done
python3 quality.py "$next"
```

The extractive notes do not adjudicate contradictory statements or compress a single short message. Measure note length and missed evidence alongside factuality. First and last excerpts can omit important details from the middle. Neither this run nor the first is acceptance for real transcripts.
