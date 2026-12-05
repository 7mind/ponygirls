# Context archive: a lower size minimum and a higher batch cap, replayed on the 71 sessions. Results

**Decision: no behaviour pilot of a lower size minimum now.** No cell of the grid passes the rule fixed before
the run, and the extension is unchanged.

- **At the shipped cap of 16 a lower minimum is clearly worse.** A minimum of 2,048 characters saves 17% of the
  compactions and pays for it with 38% more batches and 36% more re-reading; 1,024 characters: 23% fewer
  compactions, 66% more batches, 77% more re-reading.
- **The cap is the expensive setting, and raising it needs no pilot.** At the shipped minimum, a cap of 64
  makes 14% fewer batches and 34% less re-reading, with as good as the same compactions (437 against 440) and 2%
  more content behind pointers. What the model sees does not change in kind. This is a change to the extension and waits for the
  owner.
- **With the cap raised, a minimum of 2,048 characters would save 17% of the compactions**, at 3 to 5% more
  batches than today and 34 to 40% less re-reading (1,024 characters: 24%, at 8 to 15% more batches). It fails
  the rule on those 3 to 5%, and on counts that turn out to be chance. It also puts 1.8 times as many pointers
  before the model. Whether a model works as well with them is what a pilot would have to show; the replay
  cannot.
- **A batch costs the model its recent reasoning.** On Claude Fable 5.2 a batch takes three quarters of the
  reasoning produced since the previous batch out of what the provider counts, on GPT-6.2 Sol more than half.
  This comes from the sessions' own usage figures, not from the replay.

The rule is the assistant's convention ([protocol](20261204-2255-archive-replay-protocol.md)); what its verdict
turns on is set out under "The rule", so that the owner can overrule it.

## What was run

The 71 session files of the [census](20261204-2030-archive-candidates-results.md), cut to the sizes recorded
then: 248,696 requests with a usage figure, 9,027 archive batches, 653 compactions. Each session's stream was
replayed under twelve policies: a size minimum of 4,096, 2,048 or 1,024 characters by a cap of 16, 32, 64 or
256 entries per batch. 4,096 / 16 is the shipped policy; everything is compared with its replay. The
extension's planner and Pi's own context, estimate and compaction code run unchanged; what a provider would
have counted for a request under another policy is modelled from the session's real figures.

## Batches, release per batch, compactions

Compactions are those in stretches with a context window of 500,000 tokens or more (240,715 requests). With a
272,000 window the archive never fires, and the 213 compactions there are the same in every cell.

| Minimum / cap | Batches | vs shipped | Entries per batch | Released per batch, mean | median | Batches at the cap | Compactions | vs shipped | Requests per compaction | Re-read | Reasoning since the last batch, per request |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 4,096 / 16 (shipped) | 9,009 | | 6.7 | 15,061 | 7,010 | 26% | 440 | | 547 | 975 million | 15,631 |
| 4,096 / 32 | 7,901 | -12.3% | 7.7 | 17,311 | 6,376 | 11% | 439 | -0.2% | 548 | -25.6% | 17,037 |
| 4,096 / 64 | 7,747 | -14.0% | 8.0 | 17,853 | 6,277 | 2% | 437 | -0.7% | 551 | -34.2% | 18,346 |
| 4,096 / 256 | 7,705 | -14.5% | 8.0 | 17,970 | 6,282 | 0% | 437 | -0.7% | 551 | -34.8% | 18,490 |
| 2,048 / 16 | 12,441 | +38.1% | 8.6 | 13,253 | 8,094 | 36% | 367 | -16.6% | 656 | +36.4% | 11,983 |
| 2,048 / 32 | 10,357 | +15.0% | 10.5 | 16,115 | 6,621 | 19% | 366 | -16.8% | 658 | -11.3% | 13,569 |
| 2,048 / 64 | 9,422 | +4.6% | 11.7 | 17,903 | 6,149 | 7% | 365 | -17.0% | 659 | -33.6% | 15,873 |
| 2,048 / 256 | 9,243 | +2.6% | 12.0 | 18,408 | 6,074 | 0% | 365 | -17.0% | 659 | -39.6% | 17,499 |
| 1,024 / 16 | 14,991 | +66.4% | 10.2 | 11,765 | 8,889 | 44% | 339 | -23.0% | 710 | +76.5% | 10,529 |
| 1,024 / 32 | 11,853 | +31.6% | 13.1 | 15,088 | 6,905 | 26% | 334 | -24.1% | 721 | +7.3% | 11,895 |
| 1,024 / 64 | 10,322 | +14.6% | 15.2 | 17,492 | 6,199 | 12% | 334 | -24.1% | 721 | -26.7% | 14,245 |
| 1,024 / 256 | 9,739 | +8.1% | 16.4 | 18,841 | 6,019 | 0% | 334 | -24.1% | 721 | -41.8% | 17,742 |

Released and re-read are in Pi's estimate (characters / 4). Re-read is what a provider's prefix cache cannot
serve: the context from the first entry a batch changed to its end, over all batches, plus what each compaction
summarized and what it left. The last column is in provider tokens: the reasoning produced since the last
batch that the next batch would take, averaged over the requests.

- **Compactions deferred.** The minimum decides them and the cap does not. A compaction comes every 547
  requests under the shipped policy, every 659 at 2,048 characters and every 721 at 1,024. At 2,048 / 64, 30 of
  the 71 sessions have fewer compactions and none has more. By window, for the shipped policy, 2,048 / 64 and
  1,024 / 64: 1,000,000 (nearly all Claude) 178, 141 and 122 compactions; 872,000 (GPT) 187, 159 and 152;
  500,000 (GPT) 75, 65 and 60.
- **Batches.** A lower minimum finds more to archive at every turn, and under a cap of 16 that becomes more
  batches: 36% of them fill the cap at 2,048 and 44% at 1,024, against 26% today. A batch that fills the cap
  leaves old entries behind, and the next batch starts again from them.
- **Release per batch.** Mean and median hardly move with the minimum once the cap is out of the way (about
  18,000 and 6,100 estimated tokens); a batch then holds 12 or 16 smaller entries instead of 8. Over the six
  weeks 110,000 entries would become pointers at 2,048 / 64 and 160,000 at 1,024 / 256, against 60,600.

## What a batch costs

**Re-reading.** A batch under the shipped policy is followed by 70,100 estimated tokens that the provider reads
again uncached; at a cap of 64 by 38,700. Most batches change only entries that have just left the protected
recent part, so little follows them. The expensive ones are those that go back to entries a full cap left
behind.

**Reasoning.** The provider's count of a request grows by what arrived since the previous one. Regressing that
change on what arrived (by kind), on what a batch released and on the reasoning produced since the previous
batch or compaction gives, from 247,697 pairs of requests:

| Model | Pairs | Batches | Tokens per estimated token: large results arriving | the same, released by a batch | Share of the reasoning since the last batch that leaves at a batch |
|---|---:|---:|---:|---:|---:|
| Claude Fable 5.2, gateway | 111,656 | 4,095 | 1.68 | 1.69 | 0.76 |
| Claude Fable 5.2, direct | 4,187 | 133 | 1.76 | 1.87 | 0.55 |
| Claude Opus 5.5 | 7,759 | 54 | 1.82 | 1.89 | 0.10 |
| GPT-6.2 Sol | 47,721 | 2,903 | 0.96 | 0.96 | 0.58 |
| GPT-6.1 Sol | 45,115 | 1,142 | 0.99 | 1.03 | 0.00 |
| GPT-6 Astra | 29,576 | 646 | 1.01 | 1.05 | 0.00 |

Without the last term a batch seems to free 2.74 tokens per estimated token on Claude Fable 5.2, far more than
the same content cost when it arrived; with it, release equals arrival, and the error of the fit at batches
falls from 21,100 tokens to 10,900 (GPT-6.2 Sol: 4,600 to 1,900). Anthropic documents the mechanism: a thinking
block is bound to everything before it, and a change to an earlier message makes the thinking after it invalid
([prefix checks](https://platform.claude.com/docs/en/build-with-claude/preserved-thinking/prefix-checks)); with
adaptive thinking Pi 1.7.0 sends `prefix_mismatch_behavior: drop_block`, which has the API drop such blocks
instead of refusing the request.
OpenAI documents the same for GPT-6.2
([keep the prefix unchanged](https://developers.openai.com/api/docs/guides/keep-prefix-unchanged)). The two
older GPT models show none of it.

In the sessions, on Claude Fable 5.2 through the gateway, a batch freed 23,700 tokens of content on average and
took 18,400 tokens of reasoning with it; in 32% of its 4,105 batches more reasoning left than content was
freed. On GPT-6.2 Sol: 12,800 and 2,600. Over all sessions the 9,027 batches took out 85 million of the 177
million tokens of reasoning produced. That total is the same in every cell of the grid, because nearly all
reasoning meets a batch sooner or later; what a policy changes is how long reasoning lasts. The last column of
the grid table shows it: the reasoning a request carries that the next batch will take is 15,600 tokens today,
18,300 at a cap of 64, 12,000 at 2,048 / 16.

**Pi does not see the context right after a batch.** An edit that is later than the last usage figure makes Pi
fall back to its character estimate until the next response. At the 9,025 requests that followed a batch, that
estimate was 0.71 of the provider's count on Claude (median), 0.56 on GPT-6.1 Sol and GPT-6 Astra, 0.97 on
GPT-6.2 Sol. The compaction check before such a request works from it. In the sessions 453 requests went out
above the compaction level (of 240,715); 33 of them after such a check.

## The rule

A cell qualifies for a pilot when, against the replayed shipped cell, it makes 10% fewer compactions, no more
re-reading, no more batches, and no more overflow compactions or requests above 95% of the window.

| Minimum / cap | Compactions | Re-read | Batches | Overflow, requests above 95% | Verdict |
|---|---|---|---|---|---|
| 4,096 / 32, 64, 256 | -0.2 to -0.7%: fails | passes | passes | 0 to 1 against 0; 23 to 35 against 23 | no |
| 2,048 / 16 | passes | +36.4%: fails | +38.1%: fails | 0; 1 | no |
| 2,048 / 32 | passes | passes | +15.0%: fails | 0; 82 | no |
| 2,048 / 64 | passes | passes | +4.6%: fails | 1; 89 | no |
| 2,048 / 256 | passes | passes | +2.6%: fails | 1; 87 | no |
| 1,024 / 16 | passes | +76.5%: fails | +66.4%: fails | 0; 2 | no |
| 1,024 / 32 | passes | +7.3%: fails | +31.6%: fails | 0; 105 | no |
| 1,024 / 64 | passes | passes | +14.6%: fails | 0; 95 | no |
| 1,024 / 256 | passes | passes | +8.1%: fails | 0; 81 | no |

The nearest miss is 2,048 / 256. Two things decide against it, and neither is strong:

- **Batches, by 2.6%** (4.6% at a cap of 64). The count of batches was put into the rule as a stand-in for what
  a batch costs. The grid measures those costs directly, and for this cell they are lower than today's:
  re-reading -39.6%, and reasoning lasts longer (17,500 tokens per request against 15,600).
- **Overflow and requests above 95% of the window.** Every one of these counts comes from stretches in which
  the session itself ran far above its compaction level because Pi was not compacting (it pauses automatic
  compaction after a failed attempt): the one overflow compaction, in a stretch where the session reached
  922,990 of 1,000,000 tokens, and all 87 requests, which lie in another session that in reality ran up to
  998,454 of its 1,000,000 before Pi compacted. There a cell is allowed to run as high as the session did, and
  how many of its requests end above 95% is chance: the same cell gives 87, 52, 1, 0 and 36 under the five
  settings of the table below. Outside such stretches no cell
  has an overflow compaction, and none has more than one request above 95%.

Sensitivity of the cells nearest to passing, against the shipped cell replayed under the same factors (it is the
same under every setting in 70 of the 71 sessions). The last setting was added after the grid.

| Factors | Minimum / cap | Compactions | Batches | Re-read | Overflow | Requests above 95% | By the rule |
|---|---|---:|---:|---:|---:|---:|---|
| as calibrated | 4,096 / 256 | -0.7% | -14.5% | -34.8% | 1 | 34 / 23 | no: compactions, overflow or requests above 95% |
| as calibrated | 2,048 / 64 | -17.0% | +4.6% | -33.6% | 1 | 89 / 23 | no: batches, overflow or requests above 95% |
| as calibrated | 2,048 / 256 | -17.0% | +2.6% | -39.6% | 1 | 87 / 23 | no: batches, overflow or requests above 95% |
| as calibrated | 1,024 / 256 | -24.1% | +8.1% | -41.8% | 0 | 81 / 23 | no: batches, overflow or requests above 95% |
| results below 4,096 characters at 0.75 of their density | 4,096 / 256 | -0.7% | -14.5% | -34.8% | 1 | 34 / 23 | no: compactions, overflow or requests above 95% |
| results below 4,096 characters at 0.75 of their density | 2,048 / 64 | -14.1% | +6.2% | -32.7% | 1 | 51 / 23 | no: batches, overflow or requests above 95% |
| results below 4,096 characters at 0.75 of their density | 2,048 / 256 | -14.1% | +3.7% | -38.8% | 0 | 52 / 23 | no: batches, overflow or requests above 95% |
| results below 4,096 characters at 0.75 of their density | 1,024 / 256 | -20.2% | +9.5% | -41.0% | 0 | 0 / 23 | no: batches |
| the same at 1.25 | 4,096 / 256 | -0.7% | -14.5% | -34.8% | 1 | 34 / 23 | no: compactions, overflow or requests above 95% |
| the same at 1.25 | 2,048 / 64 | -19.8% | +4.9% | -34.0% | 0 | 1 / 23 | no: batches |
| the same at 1.25 | 2,048 / 256 | -19.8% | +3.2% | -39.8% | 0 | 1 / 23 | no: batches |
| the same at 1.25 | 1,024 / 256 | -27.3% | +8.0% | -42.1% | 0 | 0 / 23 | no: batches |
| no reasoning leaves at a batch | 4,096 / 256 | -0.7% | -19.3% | -35.4% | 1 | 18 / 23 | no: compactions, overflow or requests above 95% |
| no reasoning leaves at a batch | 2,048 / 64 | -16.1% | +1.4% | -31.4% | 0 | 0 / 23 | no: batches |
| no reasoning leaves at a batch | 2,048 / 256 | -16.4% | -2.0% | -39.8% | 0 | 0 / 23 | candidate |
| no reasoning leaves at a batch | 1,024 / 256 | -23.6% | +4.9% | -41.8% | 1 | 0 / 23 | no: batches, overflow or requests above 95% |
| the share of reasoning that leaves at 1.3 of its value | 4,096 / 256 | -0.7% | -13.4% | -34.6% | 0 | 23 / 23 | no: compactions |
| the share of reasoning that leaves at 1.3 of its value | 2,048 / 64 | -17.0% | +4.6% | -34.0% | 2 | 36 / 23 | no: batches, overflow or requests above 95% |
| the share of reasoning that leaves at 1.3 of its value | 2,048 / 256 | -17.0% | +3.0% | -39.5% | 2 | 36 / 23 | no: batches, overflow or requests above 95% |
| the share of reasoning that leaves at 1.3 of its value | 1,024 / 256 | -24.1% | +8.9% | -41.6% | 0 | 49 / 23 | no: batches, overflow or requests above 95% |

Across the five settings 2,048 / 256 saves 14 to 20% of the compactions, with between 2% fewer and 4% more
batches than the shipped cell; 1,024 / 256 saves 20 to 27%, with 5 to 10% more batches. Re-reading moves by a
point. The rule's verdict on 2,048 / 256 changes once: it is a candidate if no reasoning leaves at a batch.

## Recommendation

1. **No pilot of a lower minimum at the shipped cap.** The grid settles that without one.
2. **Raise the cap to 64**, if the owner agrees to a change of the extension. It removes 14% of the batches and
   a third of the re-reading, and lets reasoning last longer, without putting anything new before the model;
   only 2% of batches would still fill it. Nothing in the replay speaks against it. Its effect can be checked
   on live sessions afterwards with the same tools (batches and re-read per batch).
3. **A lower minimum is a second step, and its pilot is the owner's call.** By the rule it does not qualify.
   If one in six compactions is worth finding out what 1.8 times as many pointers do to a model's work, the arm
   to pilot is 2,048 / 64 against 4,096 / 64, with recalls per task and task success as outcomes. 1,024 saves
   more compactions (24%) with 2.6 times the pointers and 15% more batches at a cap of 64; it is the weaker
   candidate.

Not asked for, and not acted on: small batches are a poor trade on models that drop reasoning. Half of the
batches release fewer than 7,000 estimated tokens, and on Claude Fable 5.2 32% of the batches take more
reasoning than they free content. The policy's minimum batch is 4,096 estimated tokens; a larger one would be
the next thing to replay.

## Checks on the instrument

- **Scripted sessions.** An emulation of Pi with the extension, through Pi's session manager over the whole
  branch, plays a scripted stream under a policy against a provider whose count is linear in what the context
  holds. The replay, given only the session produced under one policy, gives for every other policy what the
  emulation gives: the usage of every request, every batch with its release and re-read, every compaction (22
  policy runs over three sessions). With the replay's density a quarter off, its counts stay near the
  emulation's (9 runs: median within 0.5% of the window, compactions within one).
- **Planted defects.** 56 single defects in the replay; 55 fail a case. The one that does not: treating the
  usage as known right after a compaction, where the estimate is far below the trigger either way.
- **The real stream, teacher-forced.** At 219,786 of 219,787 completed turns the shipped planner with the
  inferred window does what the session did; all 9,027 batches are reproduced entry for entry. At all 653
  compactions Pi's estimate equals the recorded `tokensBefore`, and Pi's preparation cuts where the session
  cut.
- **The shipped cell, free-running.** Equal to the sessions in 70 of 71: every batch, every compaction, every
  cut. In one session the planner plans a batch of two entries at a turn where the session made none (the next
  request failed); from there that branch goes its own way, with 741 batches against 759 and as many
  compactions, 37, of which 35 at other requests. In all: 9,009 batches against 9,027, 653 compactions against
  653.
- **The sums** of the grid were recomputed from the per-session outputs by a separate script and agree.
- No run failed, and no compaction of the replay was refused by Pi's preparation. The instrument as merged
  differs from the one grid 3 ran with (`a79f28cab`) in its report and in what follows such a refusal; on 30
  sessions by 3 cells it gives grid 3's outputs byte for byte.

## Three grid runs

The first two are kept and are not the source of any figure above.

1. Grid 1 (instrument `43d7f8bee`). The shipped cell did not equal the sessions; amendment 1 blamed a floor
   under the modelled count.
2. Grid 2 (`82fdb5c3d`), floor corrected: the same figures. The blame was wrong; the cause is the one batch
   described above.
3. Looking at the overflow compactions of grid 2 showed a defect of the method. The count of a request was
   derived each time from the session's figure plus a density times the difference between the two contexts.
   When the session had just compacted and the branch had not, that difference was the whole context, and the
   count moved by a tenth of the window and more from one request to the next: 22 of the 24 overflow
   compactions of the three cells examined are that. Grids 1 and 2 gave 4 to 11 overflow compactions per cell
   and 12 to 13% and 20 to 21% fewer compactions at 2,048 and 1,024.
4. Grid 3 (`a79f28cab`): the count is carried forward from the branch's own previous request by the session's
   real changes; a density only bridges one interval, or the difference between two contexts just compacted.
   The rule was applied to grid 3.

The three grids agree on what the cap does and on the order of the cells. In the batch counts of the cells
with a lower minimum they differ by up to six points, and for the nearest miss across zero: 2,048 / 256 made
1.7% fewer batches than the shipped cell in grid 2 and makes 2.6% more in grid 3.

## Limits

- A replay is a counterfactual. What the models would have done with other contexts is unknown: the turns
  after a point where a policy diverges are still the session's. A model that has to recall more would make
  more requests; none of that is in these figures.
- The provider's count for a branch other than the session's is modelled. The model is exact while both have
  compacted at the same points, and the sensitivity table shows what its densities move.
- The share of reasoning that leaves at a batch is an average per model. By the providers' documentation it is
  the reasoning after the first changed entry that goes, so policies that change where a batch starts would
  differ in ways this average does not show. Setting the share to zero moves the compactions by less than a
  point.
- Windows and compaction levels are not recorded in a session and were read from it. Before a session's first
  batch the extension is taken to be off. The length of a summary in a compaction the session never made is
  borrowed from the nearest real one.
- Estimated tokens are characters / 4 as Pi counts them.
- One owner, one host, six weeks. One session of 1.5 GB holds a third of the batches.

## Reproduce

```
export PI_SDK_ROOT=<pi-coding-agent>/lib/node_modules/pi-monorepo      # Pi 1.7.0
A=nix/pkg/pi-extensions/ponygirls-context-archive/src/archive.ts
R=scripts/experiments/archive-candidates/replay.mjs
node $R selftest $A
node $R trace $A SESSION.jsonl TRACE/NAME.json                    # per session
node $R calibrate TRACE CALIBRATION.json
node $R verify $A SESSION.jsonl TRACE/NAME.json CALIBRATION.json VERIFY/NAME.json
node $R sim $A SESSION.jsonl TRACE/NAME.json CALIBRATION.json GRID/4096-16/NAME.json 4096/16 [small=0.75]
node $R report GRID VERIFY CALIBRATION.json TRACE
node $R sensitivity GRID "label=OTHER_GRID" ...
```

A run reads one session file and writes numbers, entry ids and model names; no message text. The largest
session needs about 3 GB of memory and 10 to 25 minutes per cell, depending on what else runs.
