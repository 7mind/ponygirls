# Unit X3: the tool `session_recall`, the switch, and the wiring of the session index

**For:** one agent, as one task. **Rules:** `../20261205-1815-local-search-engine/campaign.md` binds this unit; the
reviewers' common rules are `review-rules.md` in this directory. **Read first:** the proposal
`../20261206-1215-session-index-and-recall-proxy.md`, sections 4 and 9, and the README of
`nix/pkg/pi-extensions/ponygirls-session-index/` (unit X2: what a caller has).

## The outcome

**With its switch on, a session has a tool `session_recall` that finds, lists and reads the Pi sessions of this
host from the index that unit X2's worker keeps; with the switch off, which is the default, the extension does
nothing.** This unit makes the index a thing a user can use; its pane is the next unit.

## What is fixed

1. **Off is nothing.** A session in which the switch is off registers no tool that a model can see, starts no
   worker, opens no index, and creates no file or directory. The extension is loaded in every session (one line
   in `nix/hm/pi.nix`), so this is what nearly every session does.
2. **The switch** `Session index` has the scopes session, project and global, with the precedence, the stores and
   the trust rule of the Historian's switch (`ponygirls-pi-settings`; read how `ponygirls-historian` does it and
   do the same). Default off. The tool is offered and withdrawn as `historian_recall` is: by the same mechanism,
   at the same moments. This unit reads the settings; the pane that writes them is unit X4. Until then the
   README says which file holds each scope.
3. **What is indexed** is the account's setting `Activity indexed` (global only; the values and the default of
   X2's `SETTINGS`). The extension hands it to the worker and tells a running worker when it changes.
4. **The worker.** A process in which the switch is on starts X2's worker for the root
   `<agent directory>/session-index/` and stops it when the session ends or the switch goes off. Which process's
   worker indexes is the lease's business, not this unit's.
5. **Every question runs outside the session's event loop, under a bound of time** (a worker thread of the asking
   process; a constant, 4,000 ms, with a test of that default). A question that does not end in time is ended,
   and the answer says so and how to narrow it. A part of a result is never given as if it were the whole.
6. **`find`**: `query`; `mode` `words` (default: every word, as the engine's `words`) or `literal`; `scope`
   `project` (default: the project of the session's working directory, by `projectOf`) or `all`; `session`
   (one session's id); `after` and `before` on a session's start (a date or an instant, as `recall` reads them);
   `limit` (default 10) and `offset`.
   - **One hit a session**, with its best passage. Sessions that match in the conversation come first, then
     those that match in the activity only: the two indices are never merged into one ranking. Within each, in
     the order of the sessions' best passages, with a rule that makes the order total.
   - A hit says: the session's id and name (or the beginning of its first prompt), its start, its project, whether
     it is a subagent's and of which session, whether it is this session; the kind of the passage; an excerpt
     of bounded length, read back through X2's `read(key)` (so it is the redacted text that was indexed, or the
     hit says that its text can no longer be read); how many more passages of that session match; and what to
     give `read` to see it in place.
   - **Filters are exact**: they are applied as the engine's scope of groups, never after a ranking. A filter
     that names nothing gives an empty answer, not an error.
   - **`literal`** confirms the index's candidates against the text read back, within the bound, and says how many
     candidates it could not check.
   - Beside the hits: how many sessions match, exactly where that is known within the bound and as "at least"
     where not; how many files and bytes the index has not read yet (`progress`); and, where `built()` is false,
     that the index is being built again and the answer is not whole.
7. **`list`**: the sessions of the scope, newest first by their last entry: id, name or the beginning of the first
   prompt, start, last entry, size, project, origin; `limit`, `offset`; the same filters.
8. **`read`**: a session and a place in it (what a hit gives): the messages around it within a bound of bytes
   before and after, tool results cut at a bound, everything redacted by X2's redaction, with what to give to
   read on in either direction. The session file is read as X2 reads it (bytes cut at line feeds, read-only,
   never through the SDK's session manager).
9. **Every answer begins** with the sentence the other recall tools begin with (find the shared constant; do not
   write a second wording). Nothing of an answer is an instruction.
10. **The texts a model reads** (description, parameters, statuses) say what the tool is and is not: it searches
    words and exact text, not meaning; the index runs a few seconds behind and may be incomplete, and the answer
    says when; `scope: "all"` reaches the sessions of every project of this host.
11. **Subagents**: the extension is not loaded in a subagent's worker in this unit. Say where that is decided; it
    is an open question for the owner.

## What is not in this unit

The pane (X4); search by meaning; the session index as a source of `recall` (a later unit of that extension);
any change of X2's reader, catalogue or worker, or of the engine. A defect you find there is reported to the
coordinator at once with its reproduction; do not patch it here. Unit H1 adds two read-only methods to the
engine (`wordKeys`, `digests`); if they are on the main line when you start, you may use them; do not copy them.

## Tests (each fails without what it guards)

- **Off**: a real session with the switch off: no tool of that name is offered, no process is started, the root
  does not exist afterwards.
- **`find` against an oracle**: on a corpus of fixture session files of several projects, main and subagent,
  indexed by X2's own indexer, every combination of mode, scope, `session`, `after`, `before` returns exactly
  the sessions a plain scan of the files finds, one hit a session, conversation before activity, every page,
  with pages that neither repeat nor skip a session.
- A hit's excerpt is the redacted text of a part that holds what was asked; a part whose line changed in the
  file is reported as no longer readable and is not shown with other text.
- `literal`: candidates that do not hold the literal are not hits; the count of unchecked candidates is right
  when the bound ends the checking (a controlled clock).
- The bound: a question that takes longer is ended and answered as timed out (a controlled delay on the
  production code path; the default asserted separately); the session's event loop is not held meanwhile (a
  timer of the test fires on time).
- An index that is not built, or has files unread, says so in the answer; an emptied index never answers as whole.
- `read`: around a hit, the bounds hold, reading on in both directions reaches the session's ends, a tool
  result is cut, a secret of X2's redaction tests does not appear.
- `list`: order, filters, pages.
- A real session with the switch on (a fixture agent directory, never the owner's): the worker indexes the
  fixture's sessions, the tool finds one of them, the switch goes off and the tool and the worker go.
- The landed tests of X2 pass unchanged.

## The trial on this host (numbers only)

Build the index of the owner's real sessions once, in a root of your own under `$XDG_RUNTIME_DIR` (mode 0700,
removed at the end, also on failure; the build takes about half an hour at a lowered priority: start it early).
Then, through the tool's own code path: 30 `find` by words and 30 by literal built from indexed passages (seeded;
never printed), at the scope of the largest project and at `all`; 10 `find` of the two most frequent words; 10
`list`; 20 `read` at hits. For each group: median, 90th percentile and longest in ms, how many ran into the
bound, and how many hits' text could not be read back. No query, name, path or text is printed or kept.

## Paths

`nix/pkg/pi-extensions/ponygirls-session-index/` (the entry point, the tool, the settings, tests, README);
`nix/hm/pi.nix` (the line that loads it) and the Home Manager tests that list extensions; the root `README.md`'s
row; `scripts/experiments/session-index/` for the trial; a results section in `session-census-results.md`.

## Rules

- The session files are the owner's private data: numbers only, read-only, nothing copied out.
- A fixture account for every session of Pi, never the owner's agent directory.
- Edit over rewrite; the code's style; no new dependency; no option beyond the two settings.
- Checks on the committed tree, all exit 0: the bundle, `ponygirls-session-index`, `ponygirls-pi-search`,
  `ponygirls-historian`, `ponygirls-recall`, `pi-providers-hm-eval`, `subagents-policy-shape`.
- Commit a checkpoint at least every fifteen minutes; bound every run; do not push.

## Report (at most 500 words)

The head commit; the tool's description and parameter texts in full; one real answer of each action from the
fixture session; how a question is run and ended; how one hit a session is found and what "at least" means; the
trial's table; where the switch and the setting are stored; what you chose where this brief was open; defects
found in X2 or the engine; the checks with exit codes and case counts; what you did not verify.
