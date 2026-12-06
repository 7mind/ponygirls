# Local search engine: campaign brief

The design is `docs/drafts/20261205-1815-local-search-engine.md` (the proposal). This file settles what every unit of
the build shares; each unit brief in this directory cites it. A unit's agent sees only its brief and what the brief
names: no instruction file of the repository, no conversation.

## 1. Units, their class and their depth

| Unit | Purpose | Supported inputs | Cost of an error | Review |
|---|---|---|---|---|
| S0 `unit-s0-usearch-addon.md` | The USearch Node addon as a Nix package that an extension can import | The pinned Node on the flake's systems | Low: a check loads it or does not | The coordinator runs the unit's check |
| S1 `unit-s1-text-index.md` | The package `@ponygirls/pi-search`: store, word rule, chunks, literal candidates, ranked word search | Any JavaScript string as text, literal and query | A model-facing tool silently missing text it should find; nobody reads the code line by line | Deterministic check and one reviewing model, two rounds at most |
| S2a `unit-s2a-embedding-client.md` | The embedding client: manifest, space id, the HTTP service bound to a manifest | Every document of the shared manifest cases; any text; a service that answers wrongly, late or too much | Vectors made under a wrong identity or prefix rank badly and nothing fails; a credential in an error | Deterministic check and one reviewing model, two rounds at most |
| S2b1 `unit-s2b1-vector-table.md` | Vectors in the store, and the exact vector search | Any vectors of a space's dimensions; documents replaced, removed and put again; an index emptied by a version change | A vector served for a text it was not made from, or an exact ranking that is not exact (the approximate index is measured against it); embeddings lost that were expensive to make | Deterministic check and one reviewing model, two rounds at most |
| S2b2 `unit-s2b2-vector-graph.md` | The USearch graph over the stored vectors, with its file | Any stored vectors; scopes; documents replaced and removed; a graph file that is missing, foreign or of another process | A hit that is not a live chunk in scope under its own vector; a partial answer taken for a whole one; a session stalled by building | Deterministic check and one reviewing model, two rounds at most |
| S6b `unit-s6b-embedding-user-service.md` | A Home Manager module that runs the packaged embedding runtime as user units | The options of the module; a host without root | A service that publishes another identity than configured, or that does not start; tried live when a host enables it | Deterministic checks and one reviewing model, two rounds at most |
| S2c `unit-s2c-semantic-search.md` | Semantic and hybrid search over an index, with embedding in the background and the rules of which model an index is bound to | Any query and scope; a service that is absent, failing, slow or changed; documents whose text the consumer no longer has | A ranking by vectors of another model than the query's; a partial answer taken for a whole one; text sent to a service the index was not bound to; a session stalled or flooded | Deterministic check and one reviewing model, two rounds at most |
| S3 `unit-s3-historian-recall.md` | The tool `historian_recall`: list, read and search the project journal's latest claims by words or a literal | Any journal of the session's project; an index that is empty, behind or failing; several sessions of one project | A model taking a journal's claim for a present fact; another project's journal reaching a session; the Historian's capture broken by the tool | Deterministic check and two reviewing models with separate questions (the answers; what the change can do to the Historian and a session), two rounds at most |
| S6a `unit-s6a-search-settings.md` | The engine's embedding service as a Home Manager option of Pi, and the engine's reader of it | The option's members; a file that is absent, well formed or faulty | A host that believes it configured a service and did not; a wrong configuration taken for none; a credential in the store | Deterministic checks and one reviewing model, two rounds at most |
| S5a `unit-s5a-semantic-check.md` | A retrieval check on a public corpus of real tool output: does the ranking by meaning put the answering passage on the first page for a question in other words | The corpus and questions it fixes; the engine as landed | A wrong decision on embedding archived output; its figures are read by the owner | No gate. The protocol is committed before the first ranking; three controls; the coordinator reads the protocol, the controls and the results |
| E1 `unit-e1-engine-follow-ups.md` | Two follow-ups of the engine: a word ranking by any word of a query, used by the hybrid's word leg; a read transaction for a consumer | Any query the engine accepts; several connections to one index | A hybrid search that silently has one leg; a changed meaning of the word search that two extensions use | Deterministic check and one reviewing model, two rounds at most |
| S5a2 `unit-s5a2-semantic-check-again.md` | The retrieval check again: new held-out questions, the corrected hybrid, and questions as a model asks them | The first check's corpus; 200 new targets | It gates nothing (the owner decided to build the second stage); its figures are read by the owner | No gate. The protocol's addendum and the questions are committed before the first ranking; the controls; the coordinator reads the order of commits and the results |
| S3b `unit-s3b-historian-hybrid.md` | A third mode of `historian_recall` `find`: the latest titles and claims ranked by words and meaning | Any journal of the session's project; an embedding service that is absent, down, slow, failing or changed | The Historian's capture disturbed; a session stalled by a search; a partial ranking taken for a whole one; journal text sent where the configuration did not say | Deterministic checks and two reviewing models with separate questions, two rounds at most; then a replay on the host's journals before it is merged |
| S5b2 `unit-s5b2-model-comparison.md` | The comparison of models: a subject with `context_recall` as its only tool answers questions about archived output, with and without the hybrid mode | Two subject models; a sample of the first check's corpus; three classes of questions with gold tokens | The owner's decision on embedding archived output rests on it | No gate. The method is the skill `agent-behaviour-pilot`: the protocol and the scorer are committed before the first run, amendments are dated, every run is reported; the coordinator reads the protocol, the verification of isolation and the results |
| S5b1 `unit-s5b1-archive-hybrid.md` | A hybrid mode of `context_recall` `find` behind a switch that is off: the first half of the experiment's second stage (owner, Q476) | With the switch off: everything the extension does today. With it on: any branch and query; a service that is absent, slow, failing or changed | An extension that is on by default in every session: any change with the switch off; a session stalled or broken by a background request; text sent that was not verified | Deterministic checks and two reviewing models with separate questions, two rounds at most; merged into main only after its trial (campaign rule on merging) |
| S4 `unit-s4-archive-find.md` | `context_recall`: `find` through the index, and a word mode | Every branch and request the tool accepts today; sessions with and without a file; an index that is empty, partial, lost or failing | An extension that is on by default in every session: a model silently missing archived evidence, or a broken session; nobody reads the code line by line | Deterministic check and two reviewing models with separate questions (the equality with the scan; what happens to a session when the index fails), two rounds at most |

S0 landed as merge `5f4b86a08`; what it established about the addon is `usearch-addon-facts.md`. Landed since: S1
(`ac10c5280`), S2b1 (`cfb0b212a`), S2a (`c69ef43e6`), S6b (`e398f46fe`), S4 (`bce3ccfc6`), S2b2 (`207c358bb`), S2c
(`6841767b3`), S6a (`7e4f06a8a`), S3 (`0844f2a0c`), S5a (`99afc1e1f`: the retrieval check, whose rule yields
*undecided*). The owner answered inbox Q476 with "do both 2 and 3": the hybrid's word leg is corrected and
the check run again on new held-out questions (E1, then S5a2), and the second stage is built (S5b1 the
archive's hybrid mode behind a switch that is off, then S5b2 the comparison of models). Still to be briefed:
a status pane, after a mockup the owner confirms.

H1 (`unit-h1-historian-find-scaling.md`, 6 December 2026): the engine has `wordKeys(query, scope)` (the keys that
all pages of `words` name, unranked, one statement) and `digests()` (every key's digest, one statement), both read
only. The Historian's `find` asks all digests once where the index holds every latest revision and once more, in
the read transaction of its question, where it does not (the coordinator amended point 2 of the unit's brief so on
6 December); it asks `wordKeys` once, puts the episodes that the index does not hold however many it holds,
counts among the 64 of a call only those it put itself, and checks the word rule on a text's words before it cuts
its parts. A `find` for the widest word of a synthetic journal of 17,000 episodes takes about 230 ms (7 s
on the base, with four fifths of the journal never indexed); on the largest real journal 63 ms where it took
2.2 s. The measurements are in `journal-replay-results.md`, the sections of 6 December.

Known limits of what has landed, each to be removed before the unit named with it:

- **The graph counts its live keys at every `advance`** (S2b2: one join over the space's vectors, about 2
  microseconds a vector as measured by its author: 40 ms at 20,000 vectors, so about 0.2 s at the largest
  session's 100,000). It is nothing at a journal's size. Before archived output is embedded (S5's admission) the
  rule is to become one that does not count, for example a rebuild after a share of the keys were removed by
  searches, which the graph can count itself.
- **The embedding server's unit takes about two and a half minutes to become active**, and Home Manager's
  sd-switch waits two unless `systemd.user.servicesStartTimeoutMs` says more: an activation that starts the unit
  then fails (seen on the first deployment; the host's configuration now sets the option). S6a gives the module
  `embeddingServer` a default of its own for that option.
- **The engine's only transaction is a write transaction** (S3): a consumer that wants several reads of one state
  (the Historian's `find` asks what the index holds, a digest per document, and then its question) takes the
  index's write lock for that time, and another process on the same index waits, up to the engine's busy timeout
  of 5 s, after which that process gives its index up for the session and reads the journal. A read transaction
  in the engine removes this; it is wanted before the Historian's search by meaning (S3b).
- **The archive's hybrid mode embeds one step a boundary and builds its graph anew in each session** (S5b1): a
  resumed session ranks nothing by meaning until enough boundaries have passed, and the largest sessions would
  need thousands. The comparison (S5b2) embeds everything before it asks, so it does not see this. A policy for
  stepping is a unit of its own if the owner's answer is to embed.
- **`historian_recall` reads and parses every latest revision of the journal at every `list` and `find`** (H1
  measured it and did not change it: `JournalStore.latest`, 23 ms at 1,700 episodes, so about a quarter of a
  second at 17,000). The index does not help it. Before a journal of tens of thousands of episodes the reader
  would have to give a `find` the texts without the rest of a revision, or keep what it parsed between calls.
- **The context archive's index has no switch of its own** (S4): it is on wherever the extension is loaded, and
  turns itself off for a session after a second failure. No setting is planned: nobody has asked for one.

## 2. Route to landing

- A unit works in the worktree the harness gives it, on the base commit its brief names, and commits there.
- The coordinator (the session that spawned the unit) merges a finished unit into local `main`, runs the unit's check
  on the merged tree, and reports to the owner. Nothing is pushed: the owner did not ask for a push.
- The owner reads the result in the coordinator's report; nobody else approves.

## 3. Rules, each with its source

| Rule | Source |
|---|---|
| "SQLite for text, USearch (HNSW) for the vectors from the start" | The owner, inbox answer Q458, 2026-12-05 |
| Archived tool output is embedded only "after an experiment: embed archived output only if hybrid search answers questions that literal and word search miss, without losing any that literal search answers" | The owner, inbox answer Q459, 2026-12-05 |
| "A permanent local service on this host [...] is not your scope for this repo. This host has a local service -- you use it for testing. You provide home-manager configuration modules. The wiring will happen in ../paddock" | The owner, inbox answer Q462, 2026-12-05 |
| "Stage new files before verifying (`git add -N`): untracked files are invisible to flake builds" | `AGENTS.md` of the repository, Validation |
| "Runners fail on any failure, error or skip and on an empty run [...] Do not add lists of expected test names, receipts, evidence files, or tests whose subject is test tooling." | `AGENTS.md` of the repository, Validation |
| "A test may exercise a timeout, heartbeat, back-off or expiry mechanism with a controlled clock [...] It is forbidden to lengthen a test timeout, shorten a production deadline, add retries, filter cases or relax an assertion in order to obtain a pass." | `AGENTS.md` of the repository, Validation |
| "Type safety: Encode domain concepts as named types (interfaces/classes/records), avoid catch-all types (Object, any) and untyped containers (string-keyed maps)." | The owner's guidelines for agents, Code Style |
| "No globals: Pass dependencies explicitly via constructors, parameters, or DI containers — never rely on singletons, module-level mutable state, or ambient globals." | The owner's guidelines for agents, Code Style |
| "No magic constants: Use named constants." | The owner's guidelines for agents, Code Style |
| "Explicit over implicit: No default parameters or optional chaining for required values." | The owner's guidelines for agents, Core Principles |
| "Fail fast: Surface violated internal invariants immediately through the project's error mechanism; never silently convert them into valid states. [...] Any retry, degradation, or fallback policy must be explicit and observable." | The owner's guidelines for agents, Core Principles |
| "Minimal new comments: Only write new comments to explain something non-obvious." | The owner's guidelines for agents, Core Principles |
| "No features beyond what was asked. [...] No error handling for impossible scenarios." | The owner's guidelines for agents, Simplicity First |
| "Test before done: Test your code before declaring it done." | The owner's guidelines for agents, Core Principles |
| "Nix store discipline — resolve, don't scan": no recursive walk of `/nix/store` (`find /nix/store …` without `-maxdepth 1`, `ls -R`, `grep -r`); resolve a path with `nix eval --raw`, `nix path-info` or `nix build --print-out-paths` | The owner's guidelines for agents, Tools |
| Run tools in batch mode; nothing may wait for input | The owner's guidelines for agents, Tools |
| A unit edits only the paths its brief gives it and adds only its own entries to `flake.nix` | Convention of this campaign (the coordinator merges the units) |
| A unit does not read or print process environments or credential files; if a step seems to need one, it stops and asks | Convention of this campaign |
| A unit does not push, and does not touch the main checkout or another worktree | Convention of this campaign; a push was not requested |

## 4. Agreed beforehand

- **Merging** (a convention of the coordinator, adopted on 2026-12-06 after unit S3 went live two minutes before
  its trial on real journals finished): a unit that changes what runs on a host is merged into `main` only after
  everything that must precede its deployment is done: reviews, the checks on the merged tree and any trial on
  real data. `main` is published and the host redeployed from it by the workspace's regular sync within the
  hour.

- **Who is trusted** (for every unit from S2c on, and for reviews of them): the code that calls a unit's
  interface and the dependencies passed into it are this repository's own and keep to their types; processes of
  the same user are trusted. Not trusted: the bytes a remote service answers with, files on disk written by
  another version or left half-written, and other users of the host. A finding that needs a caller or a passed
  dependency to break its type's contract (assigning to a read-only member, a getter that throws, an object
  changed behind the unit's back) is recorded and does not block; a cheap change that makes such a case
  impossible by construction is still welcome.

- **A failed check** is read (`nix log`), corrected and run again; it is never run again unchanged until it passes.
- **Exit of a review that does not converge** (S1): after the second round the unit stops; the coordinator narrows
  the unit to what passed, splits the disputed part off, or asks the owner. A wrong result on a supported input is
  never waived.
- **Where a brief leaves behaviour open**, the unit lists the place with its options in its report and takes the
  option its brief would most plainly imply; it does not choose silently.
- **Language of everything written into the repository**: plain English, full sentences, no invented abbreviations;
  code comments say why, not what.
