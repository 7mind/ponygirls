# Context archive: are edit strings, error results and images worth archiving? Results

**Decision: none of the three is applied.** Measured on the owner's 71 Pi sessions in which the archive was
active, at the 489 moments where it was under pressure, the three classes together would add 5.5% to what the
shipped policy already releases: error results 3.8%, `edit` strings 1.3%, images 0.4%. The bar fixed before the
run was 10% per class. The extension is unchanged.

The same measurement shows where the remaining stock is: below the 4,096-character minimum of the classes that
are already archived. Lowering that minimum to 2,048 characters would add 19.6%, to 1,024 characters 28.8%. That
figure is exploratory, its costs are not measured, and it is not applied either.

The protocol, the decision rule and the instrument were committed before the corpus was read
([protocol](20261204-2000-archive-candidates-protocol.md), `bfd15da3e`). The 10% and 25% bars are the
assistant's convention, not the owner's; the numbers below are what the owner needs to set them aside.

## What was measured

- Corpus: every main-session file under `~/.pi/agent/sessions` on `bigvm0` that holds an archive manifest: 71
  files, 6.96 GB, sessions started between 25 October and 4 December 2026. Their final branches hold 60,578
  archived entries in 9,027 batches and 653 compactions.
- State: the end of a run without compaction, one per run: 723 states. Pressure states `P`: the 489 of them
  whose run shows the 70% trigger fired (464 by an archive batch in the run, 25 more by context size before a
  compaction). 440 are the moment before a compaction, 49 the end of a file.
- At each state the shipped planner was asked for everything it could still archive, and a copy of its
  selection logic with one class switched on was asked the same. `S` is the difference; `F` is what the shipped
  policy has released in that context (active stubs) plus what it still could. Tokens are Pi's estimate
  (characters / 4, 1,200 per image).

## Result

Per pressure state the shipped policy has released 291,000 estimated tokens on average, of a context of 749,000.

| Class and variant | Added release, all of P | Per state | Gain over shipped `G` | States gaining 4,096+ | Sessions where `G` is 10%+ | Rule |
|---|---:|---:|---:|---:|---:|---|
| `edit` strings of 4,096+ characters (E1) | 1,026,607 | 2,099 | 0.7% | 16.8% | 0 of 71 | no |
| `edit` strings of 1,024+ in calls of 4,096+ (E2) | 1,804,357 | 3,690 | 1.3% | 24.7% | 0 of 71 | no |
| An error result no longer blocks its call group (R0) | 4,331,151 | 8,857 | 3.0% | 39.3% | 13 of 71 | no |
| R0, and error results of 4,096+ characters archived (R1) | 5,441,260 | 11,127 | 3.8% | 44.4% | 13 of 71 | no |
| An image result no longer blocks its call group (I0) | 31,828 | 65 | 0.0% | 0.4% | 1 of 71 | no |
| I0, and image results archived (I1) | 527,633 | 1,079 | 0.4% | 9.0% | 1 of 71 | no |
| All three (E2, R1, I1) | 7,897,979 | 16,151 | 5.5% | 60.9% | 17 of 71 | |

A variant passes at `G` of 10% and a reach of 25%. No threshold on string size rescues `edit`: every
`oldText` and `newText` of every old `edit` call together is 9.07 million tokens, 6.4% of `F`.

Why each is small, from the old part of the context (before the protected recent suffix) of the 489 states:

- **`edit` strings.** 22,016 calls carry 9.07 million tokens of `oldText` / `newText`, 412 per call. 1.10 million
  of them sit in strings of 4,096 characters or more. One session supplies 71% of the E2 gain.
- **Error results.** 9,920 of them, 2.64 million tokens; 502 are 4,096 characters or larger (1.15 million). Most
  of the class's gain is not the failed output itself but the successful results and commands that share an
  assistant message with a failed call and are held back with it (R0: 4.33 of the 5.44 million). The gain is
  uneven: the median session gets 1.1%, 13 of 71 get 10% or more, one session supplies 56% of the total.
- **Images.** 443 image results in all 489 states, and no image in an old user message. One image-heavy session
  would gain 26%; the median session nothing.

Error results are the nearest miss, and R0 is a small change: one condition in the planner, no new manifest
shape, the failed output stays in context verbatim. By the rule it is not applied.

## Where the old context is

Old part of the 489 states, 244.9 million estimated tokens (the protected suffix is another 8.9 million):

| Content | Tokens | Share | Archived today? |
|---|---:|---:|---|
| Tool-call arguments | 62,844,163 | 25.7% | `bash.command` and `write.content` of 4,096+ characters only |
| Compaction checkpoint (prompt, tool declarations) and summary | 55,311,916 | 22.6% | no; not editable history |
| Successful results below 4,096 characters | 46,797,257 | 19.1% | no |
| Assistant thinking, by its readable text | 30,799,306 | 12.6% | no; out of scope here |
| Messages injected by extensions | 16,892,790 | 6.9% | no |
| Successful results of 4,096+ characters not yet archived | 11,701,267 | 4.8% | yes, unless a group rule holds them back or they are recall results |
| Assistant text | 7,019,418 | 2.9% | no |
| Other system messages (the leading prompt where no compaction preceded; later prompt and tool changes) | 6,254,523 | 2.6% | no |
| Archive stubs | 3,728,625 | 1.5% | they are the archive: 48,900 stubs, 76 tokens each |
| Error results | 2,640,603 | 1.1% | no (class R) |
| Image results | 536,589 | 0.2% | no (class I) |
| User text | 151,666 | 0.1% | no |

Tool-call arguments by tool: `bash` 29.6 million tokens in 124,805 calls (238 per call), `edit` 10.4 million,
`send_message` 6.3 million, `spawn_agent` 4.7 million, `write` 4.5 million. `bash` and `read` return 71% of the
small successful results.

So the stock that is left is not in new content classes. It is below the size minimum of the classes already
archived, and in parts of the context the archive cannot edit.

## Exploratory: the size minimum of the classes already archived

Added after the first results ([amendment 1](20261204-2000-archive-candidates-protocol.md)). Not one of the
three classes, no decision rule, not applied. The classes are the shipped ones (successful text-only results,
`bash.command`, `write.content`); only their 4,096-character minimum is lowered.

| Minimum | Added release, all of P | Per state | Gain over shipped | States gaining 4,096+ | Sessions at 10%+ | Added entries | Tokens per added entry |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2,048 characters | 27,930,229 | 57,117 | 19.6% | 100% | 65 of 71 | 43,738 | 639 |
| 1,024 characters | 40,971,029 | 83,785 | 28.8% | 100% | 71 of 71 | 89,361 | 458 |

Per session the gain is 8.2% to 62.9% (median 18.6%) at 2,048 and 12.8% to 67.0% (median 27.9%) at 1,024; the
largest session supplies 18% of either total. The strings behind it, in the old part of the 489 states:

| Size in characters | Successful results | Tokens | `bash` commands | Tokens |
|---|---:|---:|---:|---:|
| below 1,024 | 149,801 | 9,929,258 | 81,646 | 9,454,139 |
| 1,024 to 4,095 | 66,923 | 36,867,998 | 34,389 | 16,824,649 |
| 4,096 and more, not yet archived | 4,919 | 11,701,267 | 674 | 1,220,041 |

Results are sized as the planner sizes them, by their serialized content; commands by their length.

What a stock census cannot show is the price. The entries the shipped policy would still take at these states
release 2,184 tokens each; the added ones 639 or 458, against a stub of 76. A batch takes at most 16 entries (the
9,027 batches in the corpus moved 6.7 each). Smaller entries mean more batches or a higher cap for the same
release, and every batch rewrites history that the provider then reads again uncached; OpenAI and Anthropic
also document that current models can drop saved reasoning that follows an edited prefix
([OpenAI](https://developers.openai.com/api/docs/guides/keep-prefix-unchanged),
[Anthropic](https://platform.claude.com/docs/en/build-with-claude/preserved-thinking/prefix-checks)). More
pointers also mean more recalls. If more release is wanted, this is the thing to measure next: first a replay
of these sessions with the planner at a lower minimum (batches, entries and release per batch, compactions
deferred), then a behaviour pilot like the earlier ones.

## Checks on the instrument

- Scripted sessions with sizes known beforehand: 7 cases at the first run, 8 with the amendment; they cover each
  class, each exclusion, a compaction and a batch made by the shipped planner. 17 defects were planted in the
  instrument: 15 failed a case at once; two did not (a call whose result lies in the protected suffix; the first
  manifest of a batch), a case was added or strengthened for each, and both fail now.
- On all 723 states the copy with every switch off selected exactly the targets, fields and savings of the
  shipped planner.
- All 9,027 archive batches found in the corpus consist of targets that the shipped planner offers at the state
  before the batch: 0 of 60,578 targets missing. The states are therefore reconstructed as the extension saw them.
- A second implementation in another language, sharing no code with the instrument (`check.py`), recomputes the
  aggregates from the per-file outputs: equal. It also rebuilds the last state of each of the 28 sessions without
  compaction from the session file: what the shipped policy could still release and the gain of all seven
  variants are equal in 28 of 28. With a class rule or the token floor of the protected suffix altered in it, the
  agreement breaks (4 of 4 alterations); rules that never bind in these 28 sessions (the six-turn count, edits by
  another party) are covered by the scripted cases only.
- For the smallest session the content by category, the calls by tool and the `edit` strings were also rebuilt
  from the file and are equal (a one-off script, not kept).
- No state was refused by the shipped planner.

Three runs. The first (instrument `bfd15da3e`, live files) decides the three classes. The second (amended
instrument `f8013c8d0`, live files 15 minutes later) met nine sessions that were still running and had grown by
6.8 MB: their last state differs, three gained a batch, and every other state, 714 of 723, equals the first
run. The third run used the amended instrument on a snapshot of the first run's content (each file cut to the
size recorded then; [amendment 2](20261204-2000-archive-candidates-protocol.md)): all 723 states and all
per-file counts equal the first run in every quantity that run reported. The exploratory figures are from the
third run.

## Limits

- Stock, not outcome. Nothing here says how much later a compaction would come, what a provider would charge, or
  whether a model works as well with a pointer in place of a failed log, an edit or an image.
- Pi's estimate, not provider tokens. The estimate of the messages covers 69% of the context Pi reports at these
  states (which rests on provider accounting in 481 of 489); prompt and tool declarations and tokenizer
  differences are the rest. Gains relative to `F` are in one unit and unaffected.
- One owner, one host, six weeks. One session of 1.5 GB holds 102 of the 489 states.
- The 25 states that qualify by context size alone use today's model catalogue for the window. Leaving them out
  changes no gain by more than 0.1 point and raises each reach by about one point (E2 to 25.6%); no decision
  changes.

## Reproduce

```
export PI_SDK_ROOT=<pi-coding-agent>/lib/node_modules/pi-monorepo      # Pi 1.7.0
A=nix/pkg/pi-extensions/ponygirls-context-archive/src/archive.ts
node scripts/experiments/archive-candidates/census.mjs selftest $A
node scripts/experiments/archive-candidates/census.mjs run $A SESSION.jsonl OUT/NAME.json ~/.pi/agent/models-store.json nix/pkg/pi-coding-agent/model-data/*.json
node scripts/experiments/archive-candidates/census.mjs report OUT
python3 scripts/experiments/archive-candidates/check.py aggregate OUT
python3 scripts/experiments/archive-candidates/check.py state SESSION.jsonl OUT/NAME.json    # sessions without compaction
python3 scripts/experiments/archive-candidates/check.py compare OUT_OF_ONE_RUN OUT_OF_ANOTHER
```

`run` reads one session file and writes numbers, entry ids, tool and model names; no message text. The largest
file needs about 3 GB of memory and 7 to 8 minutes. Session files of running sessions grow: cut them to a
recorded size before comparing two runs.
