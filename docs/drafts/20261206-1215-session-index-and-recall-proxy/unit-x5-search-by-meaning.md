# Unit X5: the session index searches the conversation by meaning

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

The second stage of the session index (the proposal `../20261206-1215-session-index-and-recall-proxy.md`,
sections 3.3, 4.5 and 4.7, accepted by the owner, who asked on 6 December that it be built in this session
against the model that is served now): the conversation of every session is embedded, and `session_recall`
gains the mode `hybrid`. Unit E2 gives the engine what this needs: a vector graph that one process writes to
a file and the others map (`openSemanticWriter`, `openSemanticReader` of `@ponygirls/pi-search`), and a
search by meaning that accepts a scope of groups. Its brief is `unit-e2-graph-as-a-file.md`; its interface
is quoted in your task message and described in the engine's README once E2 has landed.

## What is fixed

1. **Only the conversation is embedded** (the kinds `user`, `assistant`, `summary`): the conversation index
   gets a semantic writer in the worker, with its graph's directory under the index's root. The activity
   index is never embedded.
2. **It follows the account's search settings and has no switch of its own** (proposal 4.7): with an
   embedding service configured in the agent directory's search settings (`readSearchSettings`), the worker
   embeds and the tool offers `hybrid`; without one, nothing is embedded, no request is made, no graph
   directory is made, and the tool says that the mode is not available and why. The worker reads the
   settings itself, as it reads the setting of what is indexed; a change is followed at its next pass.
3. **The worker embeds only while it holds the lease**, in steps between which it hears a stop and renews
   the lease as it does between batches (`doing` gains the word `embedding`). It indexes first: what was
   appended to session files is put before a step is spent on vectors. A worker that finds the lease gone
   stops stepping at once. Text for a chunk is what `read(key)` gives, redacted as indexed; a part that can
   no longer be read back is not embedded. The engine's writer saves by its own policy (its production
   values); the worker asks for a save when it is told to stop. Say what two workers of two versions do to
   one another here, as the README does for the indices.
4. **A change of what a part's text is** (the rules' identity, a file retired, a setting that removes
   documents) removes documents as today, and their vectors go with them in the engine. A change of the
   embedding model is the engine's adoption of another manifest: everything is embedded again, and until
   then the tool says what has no vector. Test both.
5. **`session_recall find` gains `mode: "hybrid"`**: the engine's `hybrid` over the conversation index,
   under a scope of the groups of the sessions that the filters leave (project or all, `session`, `after`,
   `before`), from a reader that maps the graph; one hit a session, the session's best passage, in the
   ranking's order. The question's process makes one request, the query's, inside the question's bound.
   - It is never answered in another mode: no service, a service that fails or does not answer in time, and
     a graph that is not there are each said as what they are, with no hit.
   - What the answer claims: a ranking, not a count of matches. It says how many sessions are ranked on
     this page and that the ranking is of the conversation only; what the ranking was made without, in the
     two figures of the amendment below; the index's state as the other modes say it.
   - Pages follow the engine's window (its first 100 passages): a page beyond it is refused with that
     reason.
   - The modes `words` and `literal` are the same bytes as before, in every answer.
6. **The tool's texts** gain the mode in few words that promise no more than was measured (a question in a
   sentence is ranked by meaning; a few exact words behave much as `words`; only the conversation; needs an
   embedding service). The declaration is sent with every request: report its size before and after.
7. **What a pane will need**, as data and without a pane: one function that gives, for a root, whether a
   service is configured, the model adopted, the chunks of the conversation, how many have a vector, what
   the saved graph holds and what it lacks, and the last failure of embedding, read without making anything
   and without a request. The panes are another unit, after the owner has confirmed their mockup.
8. **Costs, measured on this host's own sessions** (the campaign's rule for the owner's files: numbers only,
   nothing copied, the index in a private `mkdtemp` directory under `$XDG_RUNTIME_DIR`, removed afterwards,
   the worker at its lowest priority; start it early, the embedding takes about forty minutes): chunks and
   time to embed, the rate, the vectors' and the graph's size on disk, the worker's resident memory while
   it embeds and at rest, a question in `hybrid` at the median and the longest of 50 under scope project
   and all, and what a session that hosts the worker pays.
9. **A measurement against `words`**, on that private index, with ground truth that needs no reading of the
   owner's text by a person or a model outside the host:
   - *names*: for each session that has a name (`session_info`), the query is the name and the target is
     that session; a name is not indexed, so this is a question in other words than the passage. At least
     200 such sessions if the host has them, a fixed random half held out.
   - *quotes*: for 200 random conversation passages, eight consecutive words as the query and the passage's
     session as the target.
   For each task and each of `words` and `hybrid`: the share of targets among the first 3 and the first 10
   sessions, with a 95% interval, scope all and scope project. The reading, fixed here: "hybrid finds what
   words misses" if on names its share among the first 10 is higher with an interval of the difference
   above zero, and on quotes it is lower by at most 2 points. Report the figures whatever they are: the
   mode ships with what was measured said in its README, not with a claim.

## Amendment of 6 December 2026, 23:38 UTC: what a ranking was made without

The engine's agent measured, at this host's size (339,000 vectors of 768 dimensions), that counting the
chunks of a scope that have no vector costs 0.7 s under scope all: a join over every vector. A question
does not pay that. The engine's reader therefore gives two things apart (its commit `aed09f1bd`): a page's
`pending`, which is the stored vectors in scope that the ranking lacked (exact, and cheap), and a method
`unembedded(scope)` at the price of the join. This replaces "where chunks in scope had no vector or were not
in the graph, how many" of point 5:

- **The graph's part**, for every question: the page's `pending`, said where it is above zero as so many
  passages in scope that have a vector and were not ranked.
- **The embedding's part**, from the catalogue and not counted for the question: whether the embedding of
  the conversation is complete is a state that the worker records under its lease. It is set to "not
  complete" in the transaction that puts or removes text of the conversation, and to "complete" only by a
  step that found nothing left to embed. While it is not complete, the worker also records, when it saves
  the graph, how many chunks of the conversation had no vector and when it counted. An answer says either
  nothing (complete), or that the embedding is not complete, with that last count and its age, said as a
  count of the whole conversation at that time and not of this question's scope.
- An answer never says or implies that every passage in scope was ranked when one was not. Test the order
  of the two writes with a fault between them: text put, the worker ended before a step; a question then
  must say that the embedding is not complete.
- `unembedded(scope)` is for the function of point 7 (what a pane will read), which may pay it.

## Tests

- The worker: embeds only with a service and only under the lease; indexes before it embeds; hears a stop
  between steps; a lost lease ends the stepping; a restart resumes from the saved graph and embeds nothing
  twice; the model's change and a retired file as in 4. A scripted embedding service (deterministic
  vectors from the text) stands for the real one, through the engine's own client.
- `hybrid` against an oracle that ranks by the same scripted vectors and words over a plain scan of the
  session files: the sessions, their order, one hit a session, the filters, the scopes, the pages, the
  claims of 5 in each state (no service, a failing service, no graph yet, chunks without a vector).
- The answers of `words` and `literal` of the landed tests: unchanged.
- A real session of Pi with the scripted service: the tool is offered with the mode, a `find` in `hybrid`
  answers, and a session without a service refuses the mode with its reason.
- Each test fails without what it guards; for three of them say how you know. Bring every bound by a
  clock: no test waits on the wall clock and then asserts what another process has done.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-session-index/`, its check's wiring in `flake.nix`, your trial's
  script under `scripts/experiments/session-index/` and its results in this directory. Not yours: the
  engine (ask its agent through the coordinator if something is missing), the panes, `ponygirls-recall`.
- The base of the unit and the engine's commit to build against are named in your task message.
- The embedding service of the trial is the host's local one, named by the account's search settings; its
  key file's path and its address appear in no committed file and in no report.
- A checkpoint commit before any long run and at least every fifteen minutes; every run bounded; no push.
  No session of Pi in the owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-session-index`, `ponygirls-pi-search`, `ponygirls-recall`, `ponygirls-historian`,
  `ponygirls-context-archive`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 450 words)

The head commit; what the worker does in a pass now, in five lines; the tool's new words in full and the
declaration's size before and after; what an answer in `hybrid` looks like (one real example from a fixture)
and each refusal's words; the figures of 8 and 9 in two tables with the reading of 9; the function of 7;
the checks with exit codes and the case count; what you did not verify.
