# Unit S4: the context archive's `find` through the index, and a word mode

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); sections 3.1, 3.4 and
7.1 of `docs/drafts/20261205-1815-local-search-engine.md` (the proposal); the README of
`nix/pkg/pi-extensions/ponygirls-pi-search/` (the engine's contract as built); and the README of
`nix/pkg/pi-extensions/ponygirls-context-archive/` in full.

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.

## Purpose

`context_recall` is the tool by which a model recovers tool output that the context archive removed from its
context. Its action `find` walks every archive of the branch at each call, serialises and hashes every original and
searches it: 1.4 s for the largest session of this host, 98 % of it serialising and hashing originals that hold no
occurrence (proposal 3.4). This unit puts the engine's text index under `find`, so that a call reads only the
originals that can hold the literal, and adds a second way to search: ranked by words.

The extension is on by default and runs in every Pi session of its users. An error here is a model that silently
misses archived evidence, or a session that breaks. Nobody will read this code line by line.

## The contract

### `find`, mode `literal` (the default, and what a request without `mode` means)

For every branch and every request, the answer is what today's scan gives: the same matches in the same order, the
same excerpts, `readOffset`, `readLimit` and `nextOffset`, and the same errors, with one stated exception below.
Today's scan stays in the code, as the reference of this equality and as the path for archives the index does not
hold.

- `archivesOnBranch` runs as today, with the same verifier, before anything else: the catalogue of the branch and
  its checks do not change.
- An archive is **skipped** (not serialised, not hashed, not searched) only if all of these hold: the index holds
  every selected text of that archive under the archive's own `sha256`; the engine's `literalCandidates` for the
  query, scoped to the branch's documents, answers `narrowed`; and none of the archive's documents is a candidate.
  Every other archive is processed exactly as today. An answer therefore never depends on how much is indexed.
- **The stated exception:** an error that today's scan raises while serialising or hashing an original (`Context
  archive original changed`) is not raised for an original that is skipped, because it is not read. What stays
  true without exception: whatever hands an original's content out hashes it at that moment.
- One document per selected text of an archive (`selectedText` yields them); its digest is the archive's `sha256`;
  its text is taken from the verified payload, never from an unverified object.
- A call must not issue one database statement per archive of the branch.

### `find`, mode `words` (new)

- The request is `find` with `mode: "words"`; `query`, `limit` and `offset` as today. The tool's parameters stay one
  flat object; `mode` is an optional string checked in `execute` like the other fields.
- The answer ranks chunks of archived text by the engine's `words` search, scoped to the branch. A hit carries
  `entryId`, `sha256`, `score`, a bounded `excerpt` and the `readOffset` and `readLimit` of that excerpt in the
  original's JSON, with the meaning they have for a literal match (a `read` with them returns the excerpt). The
  excerpt is the part of the chunk around the first occurrence of a query word, bounded as a literal excerpt is.
- Every original that contributes a hit is serialised and hashed at that moment; a hit whose original fails is an
  error of the call, as in `read`.
- Words can only rank what is indexed. While archives of the branch are not indexed yet, the answer says how many
  (`unindexed`), so that a partial answer is never taken for a complete one.
- The engine's refusals (a query without a word character, and the others) reach the model as the tool's errors,
  with their reason.

### The index

- Where: a directory beside the session file, `<session file>.search/` (as `ponygirls-bg-tasks` keeps
  `<session file>.bg-tasks/`). The engine creates it with mode 0700 and refuses one that is not private; that
  refusal is a failure of the index like any other (below). A session without a file keeps its index in memory.
- When it is filled: at the boundary that archives a batch, with that batch's originals; and, for archives the
  index does not hold (a session from before this unit, a fork, a lost index), in slices at later boundaries. A
  slice stops at a named time budget; the clock is a dependency, so that a test controls it.
- The `context` and `context_with_system` handlers, which run before every model request, gain no work: no
  database call, no hash, no serialisation. The existing event-cost tests keep holding, unchanged.
- **A failure of the index never reaches the session.** If it cannot be opened, read or written (no space, no
  permission, a damaged file, a missing table), archiving, `list`, `read` and literal `find` work as they do today
  (literal `find` by the scan); mode `words` is refused with the reason; the status shows the reason. Nothing is
  retried in a loop. A damaged index is derived data: it is replaced by an empty one once, and filled again.
- The index holds no text, but its tokens are the text's words: it is as private as the session file.

### Texts

- The tool's description and parameter texts say, in a few plain sentences, what the two modes do and when to use
  which. They stay short: every word of them is sent with every request.
- The extension's README replaces "no secondary index" by what is true now, and states the exception above, the
  location of the index, what happens when it fails, and what `unindexed` means. "No extra inference request" stays
  true and stays said.

## What the tests must show

1. **Equality with the scan.** Over generated branches (several archives, several selected texts each, duplicates,
   forks, texts with the characters JSON escapes, code points above U+FFFF, unpaired surrogates) and generated
   queries (present, absent, shorter than three characters, spanning a JSON escape): the indexed `find` returns a
   deeply equal answer to the scan's, page by page to exhaustion, with the index empty, half filled and full.
   Show once that this test can fail (for example by skipping one candidate), restore, and say so in the report.
2. **The work saved**, counted with the suite's own counter (`tests/work-count.mjs`): with the branch fully
   indexed, a literal that occurs nowhere serialises and hashes no original in `find`; a literal in one archive of
   many reads that one. Counted, never timed.
3. **The existing suites pass unchanged.** If an existing assertion has to change, list it in the report with the
   requirement that changed it; do not edit one to obtain a pass.
4. **Mode `words`**: ranked hits whose `read` coordinates return the excerpt; `unindexed` while filling; a changed
   original is an error; the refusals.
5. **Filling**: a batch is indexed at its boundary; an old session is filled in slices under a controlled clock, a
   slice ending at its budget; a fork starts empty and fills.
6. **Failure isolation**: with an index that fails to open and one that fails in the middle of a call, archiving,
   `list`, `read` and literal `find` give today's answers; `words` is refused; the status names the reason.
7. **The handlers before a model request** do no index work (the event-cost tests, and a case with an index
   present).
8. **With the real SDK** (the suite's host tests): a session archives, the directory appears beside the session
   file, and a `find` in both modes answers from it after the session is opened again.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-context-archive/`; `nix/pkg/pi-extensions/package.nix` (link
  `@ponygirls/pi-search` for the extensions, as `@ponygirls/pi-settings` is linked); in `flake.nix` the argument of
  `ponygirls-pi-extensions` and the link in the check `ponygirls-context-archive`.
- Not yours: the package `ponygirls-pi-search` (a defect or a gap you find in it is reported to the coordinator
  with a reproduction, not patched), every other extension, the proposal.

## Out of scope

Vectors, embedding, the modes `semantic` and `hybrid`; a pane or command for the index beyond the one status line;
other extensions.

## Acceptance (from the worktree's root; everything committed; new files staged or committed)

```bash
nix build '.#ponygirls-pi-extensions' --no-link
nix build '.#checks.x86_64-linux.ponygirls-context-archive' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
```

All exit 0.

## Report

At most 700 words: what was built, the commits, the count of tests run, the result of each acceptance command, the
counted work of `find` before and after on one fixture, every existing assertion you changed and why, every place
where this brief left behaviour open (with the options and the one you took), every gap you found in the engine,
and what you did not verify.
