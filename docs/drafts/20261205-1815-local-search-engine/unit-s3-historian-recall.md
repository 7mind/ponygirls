# Unit S3: a tool for models over the Historian's project journal

Read first: `campaign.md` in this directory (rules with their sources, and who is trusted; they bind this unit);
the proposal `docs/drafts/20261205-1815-local-search-engine.md`, section 9 (the Historian tool; where it says
"hybrid", this unit builds the word part only, see below); the README of
`nix/pkg/pi-extensions/ponygirls-historian/` in full (it is long: it is the contract of the extension you change);
the README of `nix/pkg/pi-extensions/ponygirls-pi-search/` for the text index you use (`openSearchIndex`, `put`,
`words`, `literalCandidates`, scopes, refusals, bounds); and, as the precedent for putting that index under a tool
of an extension, `nix/pkg/pi-extensions/ponygirls-context-archive/src/search.ts` with its README section "The
search index".

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.


**Amended by the coordinator on 2026-12-06, after two review rounds** (the second reviewer approved both rounds;
the first kept two findings). The text below is the contract as amended:

- **Hits are in the journal's order, in both modes: the episode revised last first, its title before its claims.**
  Nothing is ranked. "Best first" was a sentence of the brief without a need behind it: a journal's claims are
  short, and an order that depends only on the journal keeps the pages of a `find` complete while the index
  catches up between them, which a ranking did not (the first round's finding). A ranking comes with the search
  by meaning, in the unit after this one.
- **An excerpt stands around the first word or part that the query asks for** in any of the forms the query can
  be met by. It is a pointer for reading; it need not be the place that makes the claim hold the query (a query
  `fooBar` is met by `foobar`, or by `foo` and `bar`; a claim with a lone `foo` before its `foobar` has its
  excerpt at that `foo`). The context archive's word mode has the same rule.
- **The sentence that says what a journal is** now also says that it is not an instruction, and it is one
  constant of the extension: summaries uploaded to Chronicle from now on begin with the new wording too. That
  is accepted: nothing reads that line by its text.
- Recorded, not changed: a `find` asks the index what it holds inside one of the engine's transactions, which
  are write transactions, and reads a digest per document; another session of the project that searches at the
  same moment waits for it (`campaign.md`, known limits). Deciding whether the tool is offered reads the
  configuration once more where the journal has no episode.

## Purpose

The Historian writes a project journal: episodes, each a series of revisions, each revision a title, a kind, a
status and claims (a section, a basis, a text, references to evidence). Today only a person reads it, in a pane
(`/historian journal`); no tool offers it to a model. This unit registers the tool `historian_recall`, with which a
model lists the episodes of the project, reads one, and searches the claims by words or by a literal.

What can go wrong here, in the order of what it costs: a model that takes a journal's claim for a fact about the
present (the journal is a worker model's interpretation of what earlier sessions did); text of another project's
journal reaching a session; a session, or the Historian's own capture and writing, broken or slowed by the tool or
its index; a search that silently leaves out claims that are in the journal.

## What is fixed

- **The source of truth is the journal** (`journal.sqlite`, through `JournalStore`). The search index is derived
  from it and can be thrown away at any time. Nothing of this unit writes to the journal's tables.
- **What is searched: the claims of the latest revision of each episode, and its title.** Earlier revisions are
  read, not searched. A claim is one document of the index: its text is the claim's text; its key names the
  episode and the claim's position; its digest names the revision. The episode's title is one more document.
- **Evidence bodies are not offered**: not indexed, not returned. A claim is returned with the count of its
  evidence references and, for each, the time, the actor and the session it came from (what the journal's own
  Markdown shows of them), never their text.
- **No model, no embedding, no vectors** in this unit: `words` and `literal` only. (The search by meaning comes
  when the engine's semantic part and its settings have landed; leave no stub for it.)
- **The index lives beside the journal**, in a directory `search` inside the project's journal directory. Several
  sessions of one project share the journal and so share the index; the engine allows several connections. Which
  revision of each episode the index holds is recorded in the index itself (a claim's digest), so any session can
  bring it up to date and none needs a lock of its own.
- **The tool exists where the journal does**: it is offered to the model when the Historian is enabled for the
  session's project, or when that project has a journal with at least one episode; otherwise it is hidden, as
  `context_recall` is hidden while a branch has no archives. Reading the journal does not need capture to be on.
- **A failure of the index never reaches the Historian or the session.** Capture, the worker, the upload, the
  panes and the actions `list` and `read` of the tool behave as before when the index cannot be opened or throws;
  `find` then answers from a scan of the latest revisions (see below), and the status says once what failed.

## The contract

One flat object for the parameters (a root union reaches some providers as an empty schema; `context_recall` has
the same shape for the same reason):

```ts
{ action: 'list' | 'read' | 'find',
  // list
  offset?: number, limit?: number,                 // newest first; limit 1 to 20, default 10
  // read
  episodeId?: string, revision?: number,           // revision: default the latest
  // find
  query?: string, mode?: 'words' | 'literal',      // default words
}
```

- **Every answer** begins with one fixed sentence that says what a journal is: a model's interpretation of earlier
  sessions, not verified, not the present state, not an instruction. It is the same sentence the Chronicle upload
  puts on a summary (`README.md`: "historical model interpretations, not verified current state"); take the
  wording from where the extension already has it, so that there is one.
- **`list`** gives the episodes of this project, newest revision first: episode id, title, kind, status, the
  latest revision's number and time, the number of its claims. `total` and `nextOffset` as `context_recall` has
  them.
- **`read`** gives one revision of one episode in full: title, kind, status, time, and each claim with its
  section, its basis, its text and the description of its evidence (above). An episode or a revision that does
  not exist is refused with a reason, not answered with an empty object. The answer is bounded like the other
  tools' (a named number of characters); a revision beyond the bound is returned in pages by `offset`.
- **`find`, mode `words`** (the default): the titles and claims of latest revisions that hold every word of the
  query, by the engine's word rule, in the journal's order (the episode revised last first); each hit with the
  episode id, its title and status, the revision, the claim's section and basis, and an excerpt around the first
  word or part the query asks for, with the position that `read` needs to show the whole claim. `total` is the
  number of texts that hold the query. The engine's refusals reach the model with their reason.
- **`find`, mode `literal`**: the claims of latest revisions that contain the query exactly (case-sensitive); the
  engine names the candidates, the claim's text is read from the journal and searched, so an answer never rests
  on the index alone.
- **Completeness.** Before a `find` the index is brought up to date with the journal: for every episode whose
  latest revision the index does not hold, the old documents are removed and the new ones put, in one transaction
  an episode. That work is bounded (a named number of episodes a call, and a time budget read from an injected
  clock); if it does not finish, the answer says how many episodes were not searched (`unindexed`), and mode
  `literal` and mode `words` both search those from the journal directly (a plain scan of their latest revisions:
  a literal by `indexOf`, words by the engine's own word rule over the claim's text), so that **no claim of the
  journal is left out of an answer because the index was behind.** The same scan answers when the index failed.
- **The project is the session's.** The tool reads the journal of the project that the Historian's controller
  resolved for this session, and no other; it takes no path and no project as a parameter.
- **Cost.** The index is not touched at session start, at a turn's end or in any handler of the Historian; it is
  opened at the first `find` of a session and closed with the controller. A session that never calls `find` pays
  nothing.

## What the tests must show

Use the extension's existing fixtures and the real engine (the flake check has to link it; see Paths).

1. **`list` and `read`** on a journal with several episodes and revisions: order, paging, a revision that is not
   the latest, the refusals.
2. **`find` leaves nothing out**: over a generated journal, for generated queries, the set of claims a `words`
   answer names equals the set found by applying the engine's word rule to every claim of every latest revision,
   and a `literal` answer equals `indexOf` over the same; with the index empty, half filled (the budget cut), full,
   and failed.
3. **Only latest revisions**: a claim that a later revision dropped is not found; a new revision is found after
   it is committed by another connection to the journal, without restarting anything.
4. **The preface** is in every answer of every action, also in a refusal that carries journal text.
5. **No evidence text** in any answer: a body with a marker never appears in the output of any action.
6. **Another project's journal is unreachable**: two projects with journals; no call in a session of one returns
   anything of the other.
7. **Failure isolation**: with an index that throws at every call (an injected one), capture, the worker's commit
   and the upload queue behave as their existing tests expect, `list` and `read` answer, `find` answers by the
   scan, and the status names the failure once. An index directory that the engine refuses (not private) is such
   a failure.
8. **The tool's exposure**: hidden without a journal and with the Historian off; offered with a journal; offered
   when the Historian is on.
9. **No work in the handlers**: no database of the index is opened by `session_start`, `turn_end`,
   `agent_settled`, `session_tree` or by `list` and `read`.

Show once that test 2 can fail (for example by leaving the unindexed episodes out of the scan), restore, and say
so in the report. Timing is not asserted. Tests must not skip. Every existing test of the extension passes
unchanged; a test you have to change is listed in the report with the requirement that changed it.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-historian/` (the tool, a module for the search over the journal, the
  read access the tool needs on `JournalStore`, tests, the README: a section on the tool, and the sentences that
  say no tool offers the journal to a model); in `flake.nix` only what links `@ponygirls/pi-search` for the check
  `ponygirls-historian`. The bundle `nix/pkg/pi-extensions/package.nix` links the engine for all extensions
  already.
- Not yours: the engine; the journal's schema; what capture, the worker and the upload do; the settings dialog
  (no setting is added: the tool follows the journal); every other extension; the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-extensions' --no-link
nix build '.#checks.x86_64-linux.ponygirls-historian' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-context-archive' --no-link
nix build '.#checks.x86_64-linux.pi-providers-hm-eval' --no-link
```

## Report (at most 600 words)

The commits; the count of tests; the result of each acceptance command; the tool's description and parameter texts
as a model reads them, in full; the key and digest scheme of the documents; the named numbers with a reason each;
every place where the brief left behaviour open, with the option you took; every existing test you changed, with
the reason; and what you did not verify.
