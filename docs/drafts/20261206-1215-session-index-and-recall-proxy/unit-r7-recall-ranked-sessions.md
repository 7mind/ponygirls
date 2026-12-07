# Unit R7: `recall` passes the session index's search by meaning through, and the Historian's is tried

Brief of 7 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

The session index gains a third mode of `find`: `hybrid`, a ranking of the conversation by meaning and by
words together (unit X5, brief `unit-x5-search-by-meaning.md`). `recall`'s source for the session index
(unit R3) maps `recall`'s modes to that tool's and reads its answer's `details` as data; it knows two modes
and one form of answer. And one thing was never tried: the Historian has had a mode `hybrid` since unit S3b,
and nobody has asked for it through `recall`.

## What is fixed

1. **The mode's mapping, source `sessions`.** `recall` with `mode: "hybrid"` calls `session_recall` with
   `mode: "hybrid"`; `lexical` and `literal` stay as they are; without a mode the source's own default
   stays `words`. `semantic` is what the adapter contract makes of a mode a source does not have (the
   session index has no ranking by meaning alone): say what that is and test it.
2. **The answer of that mode is another form** (`details.kind === "ranked"`; the shapes are in your task
   message and in the session index's `src/question.ts`). It is read as data, strictly: a member of a form
   the adapter does not expect gives `unreadable`, a member it does not know is tolerated.
   - A hit is a hit as before: the session with its marks, the excerpt, the read line for `session_recall`
     with the hit's `session` and `place`. It also says how many of the ranked passages are of that session.
   - The group never presents the answer as a count of matches: its heading says what the tool says, the
     best so many passages of so many sessions, and how many are on this page.
   - The group's note carries, in this order and each only where it applies: the index is not built or
     still reads (as for the other modes); the embedding of the conversation is not complete, with the
     worker's last count and its age; so many passages in scope that have a vector were not ranked; the
     asking session is among the sessions. The first two must survive the note's cut, as unit R3's ruling
     had it for the other modes.
3. **Where the mode is not answered** (the tool throws: no embedding service, nothing embedded yet, no
   graph saved, a failing or late service, another model), the source is among those that could not be
   searched, with the tool's own reason as one bounded line, and no hit is shown: the mode is never
   answered in another mode by `recall` either. A page beyond the ranking is the tool's refusal, passed on
   the same way.
4. **The Historian through `recall`.** A test with the real `historian_recall` and a scripted embedding
   service: `recall` with `mode: "hybrid"`, and with `mode: "semantic"`, reaches the Historian's search by
   meaning and shows its hits with read lines that the Historian accepts; without a service, the
   Historian's refusal is the source's reason. If it does not work, repair the adapter and say what was
   wrong; if the Historian's own tool is wrong, stop and tell the coordinator.
5. **`recall`'s description and parameters are the same bytes.** If a sentence of them is untrue with the
   new mode, say which and ask before changing it.
6. **Fixtures of the ranked form are recorded from the real tool**, by the recording script of unit R3
   extended by a scripted embedding service (the session index's tests have one): an answer with hits, one
   with an embedding that is not complete, one with passages not ranked, and each refusal of point 3.

## Tests

- The adapter against the recorded fixtures: every hit of the tool's answer, in its order, with a read line
  that the real tool accepts and that returns that hit's passage (executed against the real tool); the
  heading and the note in each state; `unreadable` for each member of a wrong form.
- The refusals of point 3, each through the real tool where the suite can produce it.
- The layout against whatever a session holds (a name, a project path, an excerpt with line ends, the
  layout's own marks): as unit R3 tested it for the other form.
- The Historian's test of point 4.
- Each test fails without what it guards; for three of them say how you know.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-recall/` and its check's wiring in `flake.nix`. Not yours: the
  session index, the Historian, the engine.
- The base of the unit and the session index's commit to build against are named in your task message.
- No guard for tool results (`review-rules.md`, "Decided by the owner").
- A checkpoint commit before any long run and at least every fifteen minutes; every run bounded; no push.
  No session of Pi in the owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-recall`, `ponygirls-session-index`, `ponygirls-historian`, `pi-providers-hm-eval`,
  `subagents-policy-shape`.

## Report (at most 300 words)

The head commit; what `semantic` does for the source `sessions`; one real example of the group of a ranked
answer and of a refusal's line; what the Historian's test found; the checks with exit codes and the case
count; which of your tests need the session index's final commit; what you did not verify.
