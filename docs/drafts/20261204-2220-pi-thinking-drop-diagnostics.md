# Why every answer carries a long `diagnostics` list, and what it costs

Status: 2026-12-05. Sections 1 to 7 are the finding of 2026-12-04 (decision Q418). The owner then chose option A
of section 6 (decision Q419); section 8 says what was built first and on what evidence. Section 9 is the live
test after the deployment and the correction that followed it: the rule lost its third clause. Where sections 8
and 9 differ, section 9 holds. No patch to pi follows from the finding without a further decision. The session it was measured on is
private: this file gives counts, sizes, timings and field names only. The scripts that produced every figure
are beside it in `20261204-2220-pi-thinking-drop-diagnostics/`; each takes a session file as its argument and
prints numbers only.

## Short answer

- **Why every answer carries them.** pi asks the Anthropic API to drop a thinking block whose earlier
  conversation has changed instead of failing the request, and it stores the API's report, one entry per dropped
  block, on the answer. The API reports a stale block again at every request that replays it. In this
  installation context-archive replaces the content of earlier messages whenever the context passes its high
  watermark, which makes every thinking block after the first replaced message stale. So nearly every thinking
  block in the context is dropped, and listed, at every request.
- **Whether they must be in the context.** No. Nothing reads the per-block lists there: pi's notice needs the
  count and the reasons of the new answer and of the one before; its bug report copies them; no extension of
  this repository reads them; no provider sends them. The copy pi makes for `context` handlers pays for them.
- **What a change would take.** Section 6: five options, from an extension change that removes the cause here to
  a storage change in pi.

## 1. The mechanism

- Request: `packages/ai/src/api/anthropic-messages.ts:1436` (pinned 1.7.0, unchanged on upstream `main`
  41ceb4da7) sends `thinking.block_binding = { prefix_mismatch_behavior: "drop_block" }` with the beta
  `thinking-binding-controls-2026-08-01`. The comment there: "so prefix mismatches can be dropped instead of
  surfacing as persistent 400 responses". The Bedrock provider does the same.
- What the API then does, by the documentation in the Anthropic SDK that pi ships (0.129.0,
  `resources/beta/messages/messages.d.ts`): a `thinking` block is bound to the conversation before it. When that
  conversation "differs from the conversation it was created in", the block fails the check and is "removed from
  the prompt instead of being shown to the model"; "the rest of that turn's consecutive thinking blocks are
  removed with it". Each removal is reported in `input_transformations` as `{type: "thinking_dropped", path:
  "messages.{i}.content.{j}", reason: "prefix_binding_mismatch"}`. "Removed blocks contribute nothing to
  `usage.input_tokens`."
- Storage: lines 1039 to 1051 of the same file append one diagnostic `anthropic_input_transformations` to the
  answer, with the whole list (`type`, `path`, `reason` per block). The OpenAI provider does the like for
  removed reasoning items (`openai_input_transformations`).
- pi does not stop sending a block that was reported; `interactive-mode.ts` says so: "Providers report a
  withheld block again on every later request that replays it, so only a count above the previous response's
  means new losses."

## 2. What was measured

One session of this installation: 29,921 journal entries, 182.2 MB, 7,794 assistant messages
(`diag-stats.py`, `context-cost.mjs`).

| | |
|---|---|
| assistant messages with a diagnostics list | 7,051 of 7,794 (90.5%) |
| entries in those lists | 1,054,566; all `thinking_dropped` with `prefix_binding_mismatch` |
| entries per list | mean 150, deciles 7 to 314, maximum 463 |
| the lists in the journal | 101.1 MB of 182.2 MB (55.5%) |
| the context at the end | 1,703 messages, 17.85 MB as JSON, of which lists 12.80 MB |
| objects and arrays in that context | 147,359, of which 136,555 in lists (92.7%) |
| `structuredClone` of that context (what `emitContext` does before every request) | 136 ms |
| the same with the lists left out | 10 ms |
| the same with each list replaced by counts per type and reason | 12 ms |
| thinking blocks in that context | 359 (2.22 MB as JSON) |
| of them reported as dropped at the last request | 358 |

So one turn of six requests spends about 0.75 s copying lists, more than half of the journal is lists, and every
request uploads 2.2 MB of thinking blocks that the API removes before the model sees them.

## 3. Why nearly every thinking block is stale here

- context-archive proposes `context_edit` entries at a session boundary when the context passes its high
  watermark (70% by default) and replaces the content of earlier messages until the low watermark (50%) is
  reached (`ponygirls-context-archive/src/archive.ts`). The session holds 1,695 such entries, appended in 258
  batches (a batch: the edits between two consecutive answers).
- A replaced message changes the conversation before every later thinking block. By the API's rule all of them
  fail the check from then on.
- `rises.py`: the number of reported blocks rose at all 258 answers that followed such a batch, and never fell
  or stayed there.
- `stale-rule.mjs`: the rule "a thinking block is stale when, after its message was written, a context edit
  replaced a message that stands before it in the context, or a compaction happened" marks 358 of the 359
  thinking blocks of the final context, all by a context edit; the API reported 358 for the last request.
- The other changes of the count have another origin (`unexplained.py`): 743 answers carry no list at all (739
  of them came through the direct Anthropic provider, 4 through the gateway), which shows as 106 falls
  to zero, and 95 of the 121 rises without a batch before them are the return from such an answer (80 carry
  `anthropic_thread_fallback`, pi's diagnostic for a full resend after a message thread was not usable). 19
  rises have none of the looked-for causes; their origin is not established.
- Compaction alone explains none of the final context's stale blocks, although it would in a session without
  context edits (upstream issue #9391 was that case; it is closed as completed, and the `drop_block` setting is
  what handles it today).

A consequence that is not a cost: after every archive pass the model no longer sees any of its earlier
reasoning, only its visible text and tool calls. That follows from editing earlier context at all, with or
without the lists.

## 4. Who reads the lists

- `interactive-mode.ts` (`getDroppedReasoning`, `maybeShowThinkingDropNotice`): when `notices.reasoningDrops` is
  on, it counts the entries of the new answer and of the previous one and shows "Anthropic dropped N thinking
  blocks: <reasons> (details in session)" when the count rose. It uses the count and the set of reasons, not
  the paths.
- `core/bug-report.ts`: copies an answer's diagnostics into the bug report.
- Extensions of this repository: none reads `diagnostics` of a message (search of `nix/pkg/pi-extensions` for
  `.diagnostics`, `input_transformations`, `thinking_dropped`, `reasoningDrops`). Four register a `context`
  handler (context-archive, Cuckoo, inbox, blabber) and receive the copies.
- Providers build their payloads field by field; `diagnostics` is not sent.

## 5. Upstream

The storing code is identical in the pinned 1.7.0 and on `main` (41ceb4da7, 2026-12-04). Related issues: #9391
(stale blocks replayed after compaction; closed as completed), #12098 (drops after a thread resend; not planned),
#12415 (the OpenAI counterpart after a model switch; duplicate). None is about the size of the stored lists or
about context edits made by an extension.

## 6. What a change would take

| | Change | Where | Effect here | Open risk |
|---|---|---|---|---|
| A | Strip stale thinking blocks from the request: in its `context` handler, context-archive removes the thinking blocks that the rule of section 3 marks | this repository's extension | no new lists, so the copy and the journal stop growing with them; 2.2 MB less per request; lists already stored leave the context at the next compaction | the rule matched the API on one request of one session (358 of 358); it needs a live session to confirm that new answers carry no list and that the share of cached input does not fall |
| B | Store counts per type and reason instead of one entry per block (or the list only when it differs from the previous answer's), and let the notice read that | pi, `packages/ai` and `interactive-mode.ts`: a local patch, and a candidate for upstream | copy 136 ms to 12 ms per request at this size; lists no longer grow the journal; stale blocks are still uploaded | a 25th local patch to carry; the per-block paths are lost from the session ("details in session") |
| C | Leave `diagnostics` out of the copy handed to `context` handlers | pi, `runner.ts`: a local patch | copy 136 ms to 10 ms; the journal and the upload stay as they are | handlers of other people's extensions would stop seeing diagnostics, so upstream is unlikely to take it as it is |
| D | pi itself stops replaying a block the API reported as dropped | pi, provider and stored messages: an upstream-size design change | removes lists, upload and copy cost for every cause and every user | large; needs the maintainers |
| E | Nothing | | about 0.8 to 1.0 s per turn at this session's size, growing with the stale blocks in context; the journal more than twice the size it would have | |

A and B do not exclude each other: A removes the cause in this installation without touching pi; B fixes how
the report is stored for every cause (compaction tails, model switches, thread resends). C is the smallest
change and the only one that leaves both the journal and the upload as they are.

## 7. Not established

- The rule of option A was checked against one request when this was written; section 8.1 holds the check
  against every recorded request. The API also removes "the rest of that turn's consecutive thinking blocks";
  the recorded reports do not distinguish that from the rule.
- Whether stripping stale blocks on the client changes the API's cache behaviour. The documentation says that
  removed blocks count no input tokens; it does not say how they enter a cache key. Whether the API binds a
  block to the conversation as it was sent or as it was shown to the model is not said either. (Both were
  settled by the live test: section 9.2.)
- 19 rises of the count with no batch of edits, compaction, thread resend or list-less answer before them
  (section 8.1 groups what the rule misses into 35 events and says what stood before them; their mechanism is
  still not established).
- The cost of the lists inside the handlers themselves (hashing, serialising) was not measured, only the copy.
- Everything was measured on one session; the shares depend on how often context-archive runs and on how much
  the model thinks.

## 8. What was built (decision Q419, option A)

*Corrected by section 9. This section describes the rule as first built and deployed, with three clauses. The
live test refuted the assumption behind the third clause (section 9.2, fact 3) and showed its cost (fact 2);
the rule now has the first two clauses only (section 9.4). The figures of this section's table are those of the
three-clause rule under the first model of the API; section 9.3 gives both rules under the corrected model.*

The owner chose option A. `ponygirls-context-archive` now leaves stale thinking blocks out of the requests while
the archive is ON: `src/stale-thinking.ts`, called from a handler of pi's `context_with_system` event with the
branch that the extension's `context` handler of the same request read (the README of the extension describes
it). The request gets copies of the answers concerned; nothing of the session and no message object of the
request is written to.

The rule, as built:

- An answer's thinking blocks are stale when, on the branch from the first kept entry of the latest compaction
  on, (1) a context edit after the answer replaced a message entry before it, (2) a compaction came after it, or
  (3) the answer itself or a later answer carries the API's report of a dropped thinking block.
- Never touched: whatever follows the last message that is no answer, tool result or system message (the turn in
  progress), and the last answer; answers of another API than `anthropic-messages`; an answer that would be left
  with neither a tool call nor text; a thinking item that is neither signed nor redacted; an answer that
  another handler has made something other than plain data.

### 8.1 Why this rule: the replay

`replay.mjs`, `replay2.mjs` and `replay3.mjs` (beside this file; numbers only) run through the recorded session
answer by answer, with the context of each request as pi projects it. A thinking block is counted as pi sends
one: a redacted item or one with a signature.

- **Clauses 1 and 2 against the recorded reports** (7,050 answers with a report; nothing was stripped when they
  were recorded): the rule gives exactly the reported number at 85.0% of the answers (89.5% of the 6,683
  through the gateway provider, 8 of the 367 through the direct one) and is above it at 24, by one. "An edit of the
  answer's own entry also counts" is above the report at 242 answers, so it does not count.
- **What the two clauses miss**: 5.0% of the recorded entries, in 42 runs of answers (20 through the gateway,
  22 through the direct provider) that begin at 35 events. Before 29 of the runs stands a mid-conversation
  system message, before 33 a state entry of Cuckoo, before 17 a custom message, before 12 an answer without a
  report (an answer inside a message thread of the direct provider); a run can have several of these. "A
  system message makes every earlier block stale" closes most of the gap (0.4% left) but is above the report at
  336 answers, so it is no rule either. Clause 3 covers all of these, one request late.
- **The turn in progress** (`replay.mjs`, the blocks left in a request judged by clauses 1 and 2 alone): with
  "everything after the last user message" 29.5% of the entries would remain, because a turn in that sense is
  long here (median 7 answers, 99th percentile 465, longest 988). With "after the last message that is neither
  an answer nor a tool result" 0.3% remain.
- **Clause 3 against "only a block whose own answer carries a report"** (`replay2.mjs`, judged by the model
  described below the table): 3.8% of the entries remain with the narrower clause and 0.4% with clause 3, and
  clause 3 shows the model more blocks (23.5 against 21.7 per request on average). With the narrower clause a
  stale block that clauses 1 and 2 do not know stays in the requests, so every later answer carries a report
  and loses its own block when its turn ends.

The function as built, run over the session as if it had been active from the start (each answer's report
replaced by the report the replay predicts):

| | recorded | with the change |
|---|---|---|
| report entries stored | 1,054,566 | 4,923 (0.47%) |
| answers without any entry, of the 7,050 | 0 | 5,659 (80.3%) |
| entries per answer: median, 90th, 99th percentile, most | 156, 314, 423, 463 | 0, 1, 12, 99 |
| thinking blocks uploaded per request, median | 171 | 9 |
| thinking blocks the model is shown per request: mean, median | 27.2, 12 | 23.4, 8 |
| one call of the function: median, 90th percentile (three runs, loaded host) | | 0.24 to 0.56 ms, 0.6 to 1.2 ms |

The replay judges the blocks left in a request by a model of the API: a block is dropped when the rule's first
two clauses say so, when it stood before one of the 35 events, or when the conversation as sent before it is
no longer the one it was created in (the stricter of the two readings named in section 7). Without stripping,
that model gives the recorded number at 97.3% of the answers. The function decides as the simulation of
`replay2.mjs` at every request but those after a compaction: there the kept tail stands after the summary
message, is the turn in progress, and keeps its blocks (429 of the answer-requests).

### 8.2 Other causes of stale blocks met on the way (nothing was changed for them)

Read from the code named; they fit the 35 events of section 8.1 (33 of the 42 runs begin after a state entry of
Cuckoo, 29 after a mid-conversation system message), but none was measured by itself.

- pi, `ExtensionRunner.emitContext` (`restoreSystemMessages`): when a `context` handler returns a list that does
  not hold the very same message objects, pi replaces every mid-conversation system message by one leading
  system message. A request in which some handler changes a message for the first time, or for the first time
  no longer does, therefore differs from the one before it from its start.
- Extensions of this repository whose `context` handlers return such a list:
  - Cuckoo replaces the text of an inquiry message once its checkpoint is closed;
  - the inbox leaves out a notice once a later notice of the same item exists or the item was read, and index
    messages that do not belong to the session;
  - blabber withholds search results of another membership and leaves out notices and other accounts' batches.
- The direct Anthropic provider with message threads: an answer inside a thread carries no report, and a full
  resend carries one for every block (upstream #12098).

### 8.3 The live check

*A controlled live test was run on 5 December 2026: section 9. A check on real sessions is still to come; what
it should show with the corrected rule is in section 9.5.*

As planned before the deployment, after the change is active in real sessions: `live-check.py <session.jsonl> <ISO time of the
activation>` prints, for the answers before and after that moment, the share with a report and the entries per
answer (both should fall to near nothing), the share with a thinking block (should not fall: a fall would mean
that the API switches thinking off for requests whose earlier answers lack their blocks), the cached share of
the input (should not fall beyond the first requests) and the share that ended in an error. On the recorded
session, all of it "before": 90.5% of the answers with a report, 135 entries per answer on average, a thinking
block on 57.7% of the answers, 90.2% of the input read from the cache.

`/context-archive off` switches the stripping off with the archive.

### 8.4 How it was checked, and what is left

- Tests of the extension (150 in all): the function against a plain scan of the whole branch on generated
  sessions, on frozen input; the handlers through pi's own runner and a scripted provider.
- A review by a second model family reproduced five defects of the first version through pi's runner and the
  Anthropic payload, and four further differences after the first corrections; the last four were corrected and
  then checked with the reviewer's own script, not in a further review round.
- Left, stated in the README or here: a stripped answer is copied by its enumerable own properties, read once;
  a branch handed over by the `context` handler and not taken (pi skipped the second handler) is used by the
  next request if pi skips that request's `context` handler too, which needs another extension's message object
  with a throwing accessor in both requests.
- The replay is one session and a model of the API. Section 8.3 is what turns it into an observation.

## 9. The live test, and the correction that followed (5 December 2026)

### 9.1 The test

Three sessions of the same 22 scripted prompts, each prompt answered in three requests with a thinking block
(66 requests per session), through the deployed Pi 1.8.0 and an Anthropic model on the gateway route, thinking
level high. The files the prompts work on are generated (invented words and numbers); the project's thresholds
were set to 12% and 2%, so that an archive pass happens at about 120,000 tokens: two passes per session. Only
the gateway provider and one build of the extension were loaded: the build before the change, the build as
deployed (section 8, three clauses), a variant of it whose rule does not read the API's reports, and afterwards
the build of the corrected tree (section 9.4). The scripts are in `live-test/` beside this file (`drive.sh`,
`gen.py`, `show.py` for the per-request tables, which are there as `arm-*-table.txt`, and `live-trace.mjs` for
what a function leaves out at each request of a session).

| | before the change | as deployed | variant without the third clause | corrected build |
|---|---|---|---|---|
| answers with a report of dropped blocks, of 66 | 34 | 3 | 3 | 3 |
| report entries stored | 1,307 | 4 | 4 | 4 |
| input tokens | 4,564,997 | 4,553,401 | 4,567,896 | 4,570,284 |
| of them written to the provider's prompt cache | 309,515 (6.8%) | 394,809 (8.7%) | 311,434 (6.8%) | 311,573 (6.8%) |
| answers with a thinking block | 66 | 66 | 66 | 66 |
| requests that failed | 0 | 0 | 0 | 0 |
| size of the journal | 829 KB | 705 KB | 706 KB | 707 KB |

The reports go away with either form of the rule, the API goes on thinking, and nothing fails. As deployed, the
session wrote 27.6% more tokens to the prompt cache than without the change; without the third clause, 0.6%.

### 9.2 What the test showed about the API

Each at a few requests of one model on one route. Answers are named turn.request.

1. **A block that the API drops is not part of the cached prompt.** As deployed, request 20.1 left out the block
   of answer 19.1, which had been sent and dropped at the two requests before; it read 48,237 tokens from the
   cache, the whole request that had ended behind that answer. In the variant, request 12.1 left out the two
   dropped blocks of turn 11 and read 98.8% of its input from the cache. Leaving such a block out costs nothing.
2. **Leaving out a block that the API still accepts makes the provider write its cache anew from that block
   on.** As deployed, request 12.1 also left out the block of answer 1.1, which stands before every replaced
   message and was accepted until then: 11.5% of the input came from the cache and 37,996 tokens were written,
   the whole conversation. Request 12.2 left out the block of answer 11.3, the answer that carried the report:
   10.3% from the cache, 42,929 written. After the second pass the same two steps wrote 5,544 and 10,536 tokens
   where the variant wrote 461 and 5,161: a cache entry from before the block was in reach there.
3. **The API's check of a block does not depend on the thinking blocks before it.** At four requests a block
   was accepted after an accepted block before it had been left out (11.3 after 1.1, 12.1 after 11.3, 19.3
   after 19.2, 20.1 after 19.3). Of the two readings left open in section 7, the stricter one is refuted.

### 9.3 What that means for section 8

The third clause ("the answer or a later one carries the API's report") was chosen on a model in which a block
left in the request after one before it was taken out is dropped by the API (section 8.1, the comparison of the
narrow and the wide form, and the model under the table). Fact 3 refutes that model, and fact 2 shows what the
clause costs: it is the clause that takes blocks the API still accepts.

The replay of the recorded session, with the model corrected (`replay4-cache.mjs`; a kept block is dropped when
clauses 1 and 2 say so or when it stood before one of the 35 events of section 8.1, and for nothing else):

| | recorded | three clauses | two clauses |
|---|---|---|---|
| report entries stored | 1,054,566 | 4,573 (0.43%) | 63,229 (6.0%) |
| answers without any entry, of the 7,050 | 0 | 6,050 | 5,136 |
| thinking blocks uploaded per request, median | 171 | 11 | 15 |
| thinking blocks the model is shown per request, mean | 27.2 | 25.3 | 27.2 |
| requests that leave out a block the API accepts | | 169 (2.4%) | 0 |
| tokens written to the cache, more than recorded | | 0.4% to 3.2% | none |

The range in the last row: the lower figure lets every such request write only what follows the block; the
higher one takes a cache entry to be in reach only within about 20 content blocks before the end of a request
(the provider's documentation) and not at all in the request after a full rewrite, which makes 33 of the 169
requests write the whole conversation. Neither is measured on real sessions.

So the third clause bought the last 5.6% of the entries with extra cache writes and with 7% of the thinking
blocks the model would otherwise still see.

### 9.4 The correction

The rule has two clauses. An answer's thinking blocks are stale when, on the branch from the first kept entry
of the latest compaction on, a context edit after the answer replaced a message entry before it, or a
compaction came after it. The API's reports are not read. What section 8 says of the turn in progress, the last
answer, the kinds of items and answers that are never touched, and of copies in place of changes, holds as
before.

A block that is stale for another cause (section 8.2) therefore stays in the request, and the API goes on
dropping and reporting it until an archive pass or a compaction comes after it: on the recorded session that is
the 6% of the entries in the table.

How the correction was checked:

- The committed function decides as the variant that ran live at every request of the three live sessions, and
  on the recorded session it gives the figures of the "two clauses" column (`live-trace.mjs`,
  `replay4-cache.mjs`).
- A reviewer of a second model family compared it with the three-clause function on 20,000 generated inputs: it
  equals that function on a branch without reports, and an independent scan of the two clauses; the old
  function alone stripped 1,388 further answer positions. Its one finding was a gap in the tests (no test would
  have noticed the rule ignoring an edit whose replacement is a string); a test closes it.
- 32 single mutations of the function and the handlers, the two that bring a report clause back among them,
  each fail a test of the extension (153 tests).
- The fourth live session of section 9.1 ran the extension as built from the corrected tree, driven by
  `live-test/drive.sh` as it is in this directory: the same four report entries as the variant, and 311,573
  tokens written to the cache (the variant 311,434, the build before the change 309,515).

The rule is not the API's own check. On the recorded session it named one block more than the API reported at
24 of the 7,050 requests (section 8.1); in such a request the block left out is one the API accepts, and fact 2
applies to it.

### 9.5 Still not established

- Nothing is measured on real sessions yet: no session had been started under the deployed build when this was
  written. `live-check.py` (section 8.3) is the instrument, and with the corrected rule its expectations are:
  reports on few answers and short, except in stretches after one of the other causes of section 8.2; the share
  of the input read from the cache as before.
- One model on one route, two passes per session. The direct Anthropic provider with message threads, and
  OpenAI reasoning items, were not tested.
- The estimate of the cache cost on the recorded session rests on a model of the provider's cache.
- Why the blocks behind the 35 events are stale. By fact 3 it is not the thinking blocks before them.
- Edits that restore originals (the archive switched OFF): the rule counts them like any other edit. By the
  API's documentation a block written before the original was replaced should be accepted again once the
  original is back; the rule would then leave such blocks out after the archive is switched ON again, with one
  more rewrite of the cache. Not tested.
