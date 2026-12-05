# Context archive: at most 64 targets per batch. What is compared on live sessions, and the figures before

**State on 5 December 2026, 15:45 UTC.** The bound is 64 in `main` (merge `977007474`) and in use on this host
for every Pi process started since 13:40:56 UTC that day. No session had run under it when the figures below
were taken. The comparison the owner asked for (Q429: "afterwards compare batches and re-read per batch on live
sessions with the same tools") needs several days of use; this document fixes beforehand what will be compared,
how it will be read, and what the sessions looked like before.

- **One command makes the comparison**:
  `scripts/experiments/archive-candidates/live-comparison.sh WORK_DIR 2026-12-05T13:40:56Z`.
- **What the replay expects of 64**: 14% fewer batches, 45% less re-read per batch on average, 53% less re-read
  after batches per request, nearly the same compactions (448 against 451).
- **When to read it**: with at least 500 batches from that instant on and at least three sessions that show the
  new bound. The last two weeks made about 400 batches a day, but twelve of the thirteen Pi processes running at
  14:01 UTC were started before the change and keep the old bound until they are restarted.
- **A first reading**, 86 minutes after the instant, is preliminary: 27 batches, none of them made under the
  new bound ("Readings" below).

## What changed

`DEFAULT_POLICY.maxTargets` in `nix/pkg/pi-extensions/ponygirls-context-archive/src/archive.ts` is 64 instead
of 16 (commit `1ab711e8c`). Nothing else of the policy changed: the 70% trigger, the 50% release level, the
minimum of 4,096 characters per entry and of 4,096 estimated tokens per batch. Two tests hold the value: the
planner under the default policy takes the 64 oldest of 70 eligible results, and 65 when allowed 65; a real Pi
session with 160 old results writes one batch of 64 at a turn's end and sends their stubs with the next request.
Both failed before the change (batches of 16) and fail with 63, 65 and 256. The extension's check
(`nix build .#checks.x86_64-linux.ponygirls-context-archive`) passes with 152 tests.

Where it runs, as observed on the host (the dates of the home-manager generations and what each links):

| Generation, activated (UTC) | Pi | Stale thinking left out | Bound |
|---|---|---|---:|
| 168, 4 December 22:14:24 | 1.7.0 | no | 16 |
| 169, 5 December 12:20:31 | 1.8.0 | yes | 16 |
| 170, 5 December 13:40:56 | 1.8.0 | yes | 64 |
| 171, 5 December 14:08:53 | 1.8.0 | yes, by a corrected rule (`dfc903250`) | 64 |

A running Pi keeps the extension it loaded. At 14:01 UTC thirteen Pi processes were running: twelve started
before generation 170, which go on with 16 until they are restarted or reloaded, and one started ten seconds
after it. A session file does not record which bound its batches were made under.

## What is compared

Over the stretches in which the archive can fire (a context window whose 70% trigger lies below Pi's compaction
level; with the 272,000 window it never does):

1. **Batches per 1,000 requests.**
2. **Re-read per batch**, mean and median: the context from the first entry a batch changed to its end, in Pi's
   estimate (characters / 4). This is what a provider's prefix cache cannot serve after the batch. And the same
   summed per 1,000 requests.
3. Beside them: entries per batch; the share of batches with exactly 16, with more than 16 and with exactly 64
   entries; released per batch; requests per compaction; requests the provider counted above 95% of the window,
   and how many of those lie outside stretches in which Pi was holding compaction back (the session ran more
   than 6,000 tokens above its compaction level there without compacting).

Two comparisons, the first of which carries the conclusion:

- **The sessions against their own replay under 16.** For the period from the instant on, the batches the
  sessions made are set beside what the same turns give when the planner is allowed 16 targets. Requests, content
  and models are the same on both sides; the bound is what differs. On sessions that ran under 16 this replay is
  the session: see the control column below.
- **Before against after.** The period before the instant beside the period from it on. The work, the models
  and Pi itself differ between the two, so this one is context, not evidence.

A third table says, for every batch, which bound explains it: the planner is run on the session's own state at
that turn with 16 and with 64 targets. A batch that only 64 explains was made under the new bound (with one
exception, a batch written in two parts: see "What can mislead"); one that only 16 explains under the old one;
most batches are explained by either, because fewer than 16 entries were waiting.
A fourth lists the sessions from the instant on, each beside its replay.

A session still on the old bound adds equal figures to both sides of the first comparison, unless its replay
leaves it, as it did for 1 of the 75 sessions before (18 of that session's 759 batches). Apart from that it
thins a difference and cannot make one; rule 2 below looks for the exception.

## The figures before

75 session files that hold an archive manifest, copied on 5 December 2026 at 12:37:55 UTC, an hour before the
new bound went into use: 7,230,474,769 bytes, responses dated 25 October to 5 December, 9,207 batches on 32
days. One session holds 35% of the batches and three hold 56%.

| | The sessions | Their replay under 16 | Their replay under 64 |
|---|---:|---:|---:|
| Sessions with a batch | 75 | 75 | 75 |
| Requests with a usage figure | 249,593 | 249,593 | 249,593 |
| Batches | 9,207 | 9,189 | 7,870 |
| Batches per 1,000 requests | 36.9 | 36.8 | 31.5 |
| Entries per batch | 6.8 | 6.8 | 8.1 |
| Batches of exactly 16 entries | 26.4% | 26.5% | 0.4% |
| Batches of more than 16 entries | 0.0% | 0.0% | 12.8% |
| Batches of exactly 64 entries | 0.0% | 0.0% | 1.6% |
| Largest batch, entries | 16 | 16 | 64 |
| Released per batch, mean | 15,204 | 15,233 | 18,122 |
| Released per batch, median | 7,056 | 7,085 | 6,281 |
| Released in all | 139,984,781 | 139,975,153 | 142,623,913 |
| Re-read per batch, mean | 71,622 | 71,797 | 39,254 |
| Re-read per batch, median | 25,719 | 25,708 | 23,585 |
| Re-read after batches per 1,000 requests | 2,641,997 | 2,643,264 | 1,237,721 |
| Compactions | 451 | 451 | 448 |
| Requests per compaction | 553 | 553 | 557 |
| Requests counted above 95% of the window | 23 | 23 | 35 |
| of them where Pi was not holding compaction back | 0 | 0 | 0 |

- **The control holds.** The replay under 16 makes 9,189 batches where the sessions made 9,207, and agrees in
  every other row to within half a percent. In 74 of the 75 sessions it is the session batch for batch: turn,
  entries, release and re-read. In the one known exception it plans a batch of two entries at a turn where the
  session made none and goes its own way from there (741 batches where the session has 759).
- **The forecast for 64** is the last column: 7,870 batches (-14.4% against the replay under 16), 8.1 entries
  per batch, one batch in eight with more than 16 entries, re-read per batch 39,254 on average (-45%) with the
  median nearly unchanged (23,585, -8%), re-read after batches per 1,000 requests 1.24 million (-53%), 448
  compactions against 451. It is the forecast of the earlier replay
  ([results](20261205-0110-archive-replay-results.md)), made again on today's sessions. Those results give "a
  third less re-reading" for 64: that figure also counts what a provider reads again at a compaction, which the
  bound leaves as it is. After batches alone it was 53% less there too.
- **Requests above 95% of the window**: 23 in the sessions, all in one session's stretches in which Pi was
  holding compaction back; the replay under 64 has 35 there. Outside such stretches there is none in any column.
- **Which bound explains the batches**: either 6,810; only 16: 2,397 (26.0% of the batches were held to 16 with
  more waiting); only 64: 0; neither: 0.

The sessions by model (stretches in which the archive can fire):

| Model | Requests | Batches | per 1,000 requests | Entries per batch | Released per batch | Re-read per batch |
|---|---:|---:|---:|---:|---:|---:|
| ai-gateway-anthropic/claude-fable-5-2 | 120,772 | 4,285 | 35.5 | 7.2 | 14,826 | 86,524 |
| openai-codex/gpt-6.2-sol | 47,852 | 2,907 | 60.7 | 5.2 | 13,190 | 45,466 |
| openai-codex/gpt-6.1-sol | 45,248 | 1,145 | 25.3 | 8.5 | 20,096 | 75,302 |
| openai-codex/gpt-6-astra | 22,040 | 647 | 29.4 | 7.8 | 17,688 | 74,665 |
| anthropic/claude-opus-5-5 | 7,788 | 54 | 6.9 | 7.0 | 15,568 | 101,289 |
| anthropic/claude-fable-5-2 | 4,201 | 133 | 31.7 | 6.3 | 13,829 | 77,007 |
| anthropic/claude-fable-5-1 | 1,265 | 25 | 19.8 | 9.2 | 23,130 | 125,557 |
| openai-codex/gpt-6.2-astra | 425 | 11 | 25.9 | 15.3 | 36,525 | 283,836 |
| Kimi-K3.1-Pro, through a third provider | 2 | 0 | 0.0 |  |  |  |

## How it will be read

The thresholds are the assistant's and the owner can replace them. They were written at 14:02 UTC on 5 December
and changed at 14:12, at 15:05 after an independent reading of this document, and at 15:27 after that reader's
check of the corrections. One Pi process had been running under the new bound since 13:41. No figure of a batch
made under 64 had been read by then: a look into the session files at 14:15 found 17 batches since the instant,
none of more than 16 entries and none in that process's session; the first run of the command on the host's
sessions was started at 15:07, and its report was not read before this text was committed.

Everything is read over the stretches in which the archive can fire, from two pairs of columns of the report:

- **All**: "from the instant: sessions" beside "from the instant: replay under 16".
- **Shown**: the same two for the sessions that show the new bound, those with at least one batch from the
  instant on that only 64 explains.

"Lower by 7%" means the sessions' figure against the replay's in the same pair. The rules judge sums over the
same requests only: batches, re-read after batches, compactions, requests near the window. A session still
under 16 adds the same to both sides of such a sum (rule 2 checks it), and so does the part of a session in
Shown that ran before its process was restarted. A difference in All or in Shown is therefore at least as
large, in proportion, among the batches made under 64, and it keeps its sign. The reverse does not hold: a
small difference can be a real one thinned by sessions and stretches under 16. So there is no verdict of "no
effect".

1. **Enough to read.** At least 500 batches in the sessions' column of All, in at least 8 sessions; and at
   least 3 sessions in Shown. Otherwise the report is preliminary: the figures are given, no rule below is
   applied, and the condition that is not met is named. The instant stays 2026-12-05T13:40:56Z at every
   reading.
2. **The check holds.** In the table by session, a session without a batch that only 64 explains has the four
   figures of its replay (batches, re-read after batches, compactions, and requests above 95% of the window
   where Pi was not holding compaction back), and no batch is explained by neither bound. Session 2026-11-10T18-19-34 fails whenever it has a row: its replay
   left it before the instant. A session that fails is named with its figures, and rules 3 to 5 are given
   twice: with it, and with its row taken out of both columns (the re-read of a column is its figure per 1,000
   requests times its requests).
3. **Batches** (the row "Batches").
   - As forecast: All is at least 7% lower (about half of the forecast).
   - Against the forecast: All or Shown is more than 3% higher.
   - Otherwise no verdict: the figures of All and of Shown are given with the counts of the third table, the
     batches from the instant on that only 16 and that only 64 explains, which say how much of the period
     still ran under the old bound.
4. **Re-read** (the row "Re-read after batches per 1,000 requests"; forecast -53%), read like rule 3.
   - As forecast: All is at least 25% lower.
   - Against the forecast: All or Shown is more than 10% higher.
   - "Re-read per batch", mean and median, is given for All and for Shown beside the replay's and carries no
     verdict. It is a mean over batches: sessions with equal figures on both sides weigh more in the sessions'
     column wherever the others make fewer batches, so it can move either way without any batch changing.
5. **Harm**, in All or in Shown, whichever shows it. Each is reported to the owner with the sessions it lies
   in, from the table by session; the fallback named in the replay results is a bound of 32.
   - "Requests per compaction" more than 10% lower than the replay's, where the replay's column has at least
     20 compactions; with fewer, the two counts are given without a verdict.
   - More requests above 95% of the window where Pi was not holding compaction back (the last row) than in the
     replay.
6. **Sizes** are reported and not judged. For sessions under 64 alone the forecast is one batch in eight with
   more than 16 entries and 0.4% with exactly 16; All mixes in the sessions still under 16.

## What can mislead

- **A replay is a model on one side.** The planner in it is the extension's own; what the provider would have
  counted under 16 is carried forward from the session's real figures. For a change of the bound alone the count
  does not depend on the growth density (scripted check below), but it does depend on the share of reasoning
  that leaves at a batch. In the earlier sensitivity runs the difference in batches between 64 and 16 was 14.0%
  as calibrated, 13.2% with that share at 1.3 times its value and 18.9% with none leaving; the re-read after
  batches was 52.6%, 52.3% and 52.8% less, and the re-read per batch 44.8%, 45.1% and 41.9% less. The thresholds
  of rules 3 and 4 lie 7 and 28 points below the forecast, more than that spread.
- **Pi 1.8.0 and the handling of stale thinking** came into use 80 minutes before the new bound, with
  generation 169, and the rule for stale thinking was corrected 28 minutes after it, with generation 171. Both
  change what a provider counts and so how often the archive fires. They affect "before against after"
  directly. They reach the first comparison through the replay: the share of reasoning that
  leaves at a batch is fitted over all sessions, nearly all of them from before that change, and is applied to
  sessions that run with it. The sizes are those of the point above.
- **A batch written in two parts.** At the end of a run the extension is asked twice, at the turn's end and
  before Pi settles. Where the context is still above the trigger after the first batch it writes a second, and
  the tools read the two as one batch: under 16 one of up to 32 entries, which could pass for a batch that only
  64 explains. None of the 9,207 batches before is one (the largest has 16 entries). Rule 1 asks for three
  sessions in Shown for this reason among others.
- **Windows and the trigger.** The tools know the context windows of 272,000, 500,000, 872,000 and 1,000,000
  for models that are not Claude's and 1,000,000 for Claude's, and read every session with the trigger at 70%.
  A batch below the trigger of every window known for its stretch stops the run with the session named; the
  model with most requests between two compactions decides which windows are tried, so a stretch in which the
  model changes can be stopped this way. A session with another window or another trigger whose batches fit one
  of these is misread. None of the 75 sessions sets thresholds of its own and the global settings file sets
  none; the one model that is neither Claude's nor OpenAI's has 2 requests and no batch.
- **Old processes.** A session begun under 16 and restarted under 64 holds both kinds of batches; its first
  batches under 64 can be large, because they take the entries that batches of 16 left waiting.
- **Few sessions carry most batches.** One long session can decide a total; the table by session shows which.
- The figures are Pi's estimate (characters / 4), not provider tokens. Whether the provider's cache behaved as
  the re-read figure assumes is not measured.

## Checks on the tools

- **Scripted sessions.** A session emulated under 64, and one whose bound changes from 16 to 64 at a turn, are
  replayed under 16: usage at every request, every batch and every compaction equal an emulation under 16. For
  each batch the check names the bound that explains it: under 64 never the old one alone, and in the session
  that changes never the new one alone before the change or the old one alone after it.
- **Planted defects.** 54 single defects in the code added for this comparison; each fails a case.
- **The instrument as it was.** With the calibration of the earlier grid, the instrument of today under Pi
  1.8.0 gives every figure of that grid (Pi 1.7.0) for 45 of 45 unchanged sessions under both bounds.
- **The real stream, teacher-forced**, on the 75 sessions: 9,207 of 9,207 batches entry for entry; Pi's estimate
  and the cut of the compaction at 664 of 664 compactions; one planned batch the session did not make.
- **The command itself** was run on 20 sessions under the old bound (9,584 requests, 113 batches): its report
  shows the replay under 16 equal to the sessions in every row. A session file that ends inside a line is cut at
  its last line feed; a session without an archive is left out. Started under a umask that lets others read, it
  leaves nothing that others can read. The copies of the sessions are gone after a normal end, after a step
  that failed, after SIGTERM and after an interrupt of its process group. It refuses a directory that exists, a
  SINCE that is no instant and a root with a file it cannot read.
- **The command on the host's sessions**, started at 15:07 UTC: 75 sessions, done in 30 minutes. It left a
  directory that only the caller can enter, with no copies of sessions. Its check on the real stream: 9,260 of
  9,260 batches entry for entry, 669 of 669 compactions, one planned batch the session did not make; the replay
  under 16 is the session batch for batch in 74 of the 75, the exception being the known one.
- **A defect found on the way.** One session of 4 December could not be read: `node:readline` ends a line at
  U+2028 and U+2029 as well, which JSON leaves unescaped inside a string, and that session holds one U+2028 in
  a tool result (the only one of the 492 session files on this host with such a character). Both tools now
  split at line feeds only, as Pi does; the 74 other traces are byte for byte what they were.
- **A limit found on the way**, on a claim of the earlier results: with the growth density a quarter off, the
  replay's counts stayed within 0.5% of the window of an emulation's in nine runs. On the scripted session whose
  bound changes, the cell 1,024 / 256 is 2.5% of the window off at the typical request (batches and compactions
  still equal). The cell this comparison uses, the shipped minimum under 16, is exact there, and the one under
  64 within 0.1% of the window at the typical request.

## Readings

Each reading is added here with the time of its sessions and what the rules give.

**1. Sessions as they were at 15:07 UTC on 5 December 2026, 86 minutes after the instant. Preliminary by rule
1**: 27 batches where 500 are asked for, and no session that shows the new bound where 3 are asked for. No
rule is applied.

| From the instant on, where the archive can fire | The sessions | Their replay under 16 |
|---|---:|---:|
| Requests with a usage figure | 1,029 | 1,029 |
| Batches | 27 | 27 |
| Batches per 1,000 requests | 26.2 | 26.2 |
| Entries per batch | 9.3 | 9.3 |
| Largest batch, entries | 16 | 16 |
| Re-read per batch, mean | 96,944 | 96,944 |
| Re-read after batches per 1,000 requests | 2,543,725 | 2,543,725 |
| Compactions | 4 | 4 |
| Requests counted above 95% of the window | 0 | 0 |

- Eleven sessions have requests in the period and eight of them a batch. Each has the four figures of its
  replay.
- Of the 27 batches, 11 are explained by 16 alone, 16 by either bound, none by 64 alone and none by neither:
  no batch of the period was made under the new bound. The 11 lie in six sessions, which therefore ran under
  the old bound; the session of the one process started after the instant had no batch and no archive entry.
- The period is too short to say anything of the bound. It shows the command working on the host's sessions
  and the two sides agreeing where the bound is the same.

## Make the comparison

```
cd <main checkout of ponygirls>
scripts/experiments/archive-candidates/live-comparison.sh ~/archive-live-$(date -u +%Y%m%d) 2026-12-05T13:40:56Z
```

The directory must not exist; the command makes it, readable by the caller only. It copies into it every
session file with an archive manifest from `~/.pi/agent/sessions` (about 7 GB today; private conversations) and
removes the copies when it ends: at a normal end, after a failed step, on SIGTERM and on an interrupt, as
tested. A kill that cannot be caught leaves them in `snapshot`, readable by the caller only, and that directory
then has to be deleted by hand. Pi's bash tool ends a command in that way on a timeout and on an abort: start
the command as a background task, or without a timeout.

It traces the sessions, runs the teacher-forced check and the replay under 16 with the Pi SDK the flake builds,
and prints the report (`report.md` in the directory). It stops with the sessions named if any step fails for
any of them. To leave a session out, give as third argument a root that holds the others, and say so with the
report. Make that root in a directory that only the caller can enter, as hard links (`cp -al`) or copies, and
take a session out of it by removing its file there: a hard link is the session file itself, and a change to
it is a change to the session. The run took 30 minutes for 75 sessions on this host; it starts up to 32
processes at once, and the one for the longest session took 6 GB of memory. What stays in the directory (100
MB) holds numbers, entry ids and model names; the log of a failed step can quote a line of a session.

The same report without an instant, beside a replay under another cell (how the tables above were made):

```
node scripts/experiments/archive-candidates/replay.mjs batches TRACE_DIR CALIBRATION.json - SIM_DIR VERIFY_DIR 4096/64
```
