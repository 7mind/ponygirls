# Unit X6: the fact `Meaning` of the pane `/session-index`

The session index has a search by meaning since unit X5: where the account's search settings name an embedding
service, the worker embeds the conversation and `session_recall` has the mode `hybrid`. The status pane says
nothing of it yet. This unit adds one fact.

The owner confirmed the mockup (inbox Q502, 7 December 2026) in these words: "Confirmed with the assistant's
defaults: label Meaning; the worker's last count with its age; a change of model has no words of its own."
The mockup and its note: `docs/drafts/20261207-0030-session-index-meaning-facts.md`, with its sources in
`docs/drafts/20261206-1300-recall-and-session-index-panes/` (Manure `d8bd6f9fd509d94412e51f30c1e46613`).

## What is built

1. **One fact, `Meaning`, after `Waiting`**, in the status pane and in the command's text outside the terminal
   interface. No new key, tab or row; the settings pane does not change; the tool's declaration and answers
   are the same bytes.
2. **Its words**, as the mockup has them, with the confirmed choices:
   - no embedding service: `off · no embedding service in the search settings`; where the settings cannot be
     read, the function's reason in the fact's place;
   - a service and nothing to rank with (no model adopted, or no graph saved): the count as below and
     `mode hybrid has nothing to rank with yet`;
   - embedding: the count, `model <name>, <dimensions> wide`, and on the continuation line
     `graph of N vectors saved T ago · M not in it yet`;
   - complete: `N passages embedded · model … · graph of N vectors saved T ago`; where the worker's record
     says complete and holds a count above zero, those passages cannot be embedded: say how many;
   - a failure of embedding that stands (`recorded.failure`): an `Error` fact in the form the pane has,
     `embedding failed T ago: <reason>`, and the title `attention`; the fact `Meaning` as it otherwise is;
   - another model than before: no words of its own; the fact reads as embedding under the adopted model.
3. **The count is the worker's, with its age, and nothing is counted when the pane opens.** The worker
   records how many passages had no vector when it last counted, and when (`EmbeddingState.unembedded`,
   `countedAt`), and whether the embedding is complete. The fact says that count as what it is, for example
   `127,604 of 339,004 passages not embedded yet, counted 40s ago`: the number of passages is of now (it is
   cheap), the count is of then, and the fact never states more embedded than the record supports (the
   mockup's `211,400 of 339,004 passages embedded` would, by the passages put since the count). Where the
   worker has not counted yet: `not counted yet`. Settle the exact words, keep them to the mockup's length,
   and list in the report every word that differs from the mockup with its reason.
4. **The reading is cheap.** `meaningState` of `src/meaning-state.ts` counts the passages with a vector now
   (`reader.unembedded({ kind: 'all' })`, a join of 0.7 s at this host's size): take that count out of it
   (the member `withVector` goes; nothing else reads the function). What remains reads the search settings,
   the catalogue's record, the engine reader's `status()` and nothing else. It runs where the pane's reading
   runs (a process of its own under the pane's bound, with the bound's clock passed by the caller); give the
   figure of what the pane's reading costs with it, on a fixture.
5. **`saved T ago`**: from the modification time of the saved graph's file, where the file that the reader
   mapped can be named without a change of the engine; otherwise the age is left out and the report says so.
   Do not change the engine for it.
6. **The Worker fact** shows the worker's `doing` word `embedding` as it shows `indexing`.
7. **Off reads nothing**, as unit X4 has it: with the switch off for the session, or before any catalogue
   exists, the pane opens nothing and makes nothing, and shows no fact `Meaning`. Note for the README: the
   engine's opening of the conversation index may add its own tables to an index that lacks them, as a
   question's does; the pane opens it only where the status pane reads the index at all.

## Tests

- The rendered rows at 100 and 60 columns for each state of point 2, from fixture catalogues and indices,
  with the facts of the landed pane around them unchanged.
- The count: complete; not complete with a count and its age; not counted yet; complete with passages that
  cannot be embedded. A test that fails if the pane's reading calls the count of the engine.
- Off: the test of unit X4 that compares the agent directory before and after still holds with the fact.
- The text outside the terminal interface says what the pane says.
- One real session of the test support with a scripted embedding service: the fact while the worker embeds,
  and when it is complete.
- No test waits on the wall clock and then asserts what another process has done.

## Evidence

The real pane driven in a fixture account, at 100 and 60 columns: no service; embedding in progress (a
scripted service that is held); complete; a failing service. The page on Manure with public access (fixture
content only); the artifact's id in the note and in the report.

## Constraints

- Yours: `nix/pkg/pi-extensions/ponygirls-session-index/` (the pane's files, `src/meaning-state.ts`, its
  thread, tests, README) and the evidence scripts under `docs/drafts/20261206-1300-recall-and-session-index-panes/`.
  Not yours: the engine, the worker, the tool.
- No session of Pi in the owner's `~/.pi/agent`, and nothing of the owner's index is opened: the coordinator
  measures the reading on the owner's real index before the unit lands.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push.

## Report (at most 250 words)

The head commit; the fact's words in each state as built, and every difference from the mockup with its
reason; what the reading reads and what it costs; whether `saved T ago` is shown and from what; the tests and
how you know two of them fail without their code; the evidence's address; the checks with exit codes and the
case count; what was not verified.
