# Why every answer carries a long `diagnostics` list, and what it costs

Status: 2026-12-04, a finding (decision Q418). No patch to pi or to an extension follows from it without a
further decision. The session it was measured on is private: this file gives counts, sizes, timings and field
names only. The scripts that produced every figure are beside it in
`20261204-2220-pi-thinking-drop-diagnostics/`; each takes a session file as its argument and prints numbers only.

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

- The rule of option A is checked against one request. The API also removes "the rest of that turn's
  consecutive thinking blocks"; the session's final state did not distinguish that from the rule.
- Whether stripping stale blocks on the client changes the API's cache behaviour. The documentation says that
  removed blocks count no input tokens; it does not say how they enter a cache key.
- 19 rises of the count with no batch of edits, compaction, thread resend or list-less answer before them.
- The cost of the lists inside the handlers themselves (hashing, serialising) was not measured, only the copy.
- Everything was measured on one session; the shares depend on how often context-archive runs and on how much
  the model thinks.
