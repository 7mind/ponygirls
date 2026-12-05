# Unit S5a: can search by meaning find tool output at all? A retrieval check on a public corpus

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); section 8 of the
proposal `docs/drafts/20261205-1815-local-search-engine.md`; the README of
`nix/pkg/pi-extensions/ponygirls-pi-search/`, sections "Semantic and hybrid search", "The embedding client" and
"The graph" (you use the engine as it is); `docs/drafts/20261121-0052-context-archive-find.md` (the earlier study of
`find`, for what a comparison at the level of an agent looked like); and the section "Search-quality experiments"
of the repository's `AGENTS.md`, quoted below.

**Base:** the commit your worktree starts from; it is also the commit the corpus is made from. Work only in that
worktree; commit there; do not push.

## Why

The owner decided (inbox answer Q459, 2026-12-05) that the tool output which the context archive removes from a
model's context is embedded "after an experiment: embed archived output only if hybrid search answers questions
that literal and word search miss, without losing any that literal search answers".

That comparison is one of agents: a model with literal search, a model with word search, a model with hybrid
search, and whether each answers. It needs the archive to offer a hybrid mode, which is a change of an extension
that runs in every session. Before that is built, this unit checks the necessary condition. A model often remembers
what a result was about and not a string in it. **When a question is asked in other words than the passage's, does
the engine's ranking by meaning put the passage that answers it on the first page?** If it does not, a hybrid mode
cannot help a model, and nothing more is built. Nothing measured so far says how the embedding model ranks logs,
listings and code.

## Rules of the method (`AGENTS.md`, "Search-quality experiments")

> Use isolated real server instances and controlled, versioned content for reproducible experiments. Do not mutate
> production or send private indexed content to external models without explicit authorization. [...] Keep explicit
> runtime deadlines, response-size bounds and runaway-loop safeguards [...]. Keep the evaluator's ground truth
> separate from the search agent's task, preserve tool traces and exact source citations, and compare
> baseline/candidate runs on the same corpus, configuration and declared metrics. Distinguish indexing coverage,
> retrieval ranking, tool use and answer synthesis failures. Scripted providers establish workflow behavior, not
> real semantic relevance. Do not tune solely to the cases used to develop the correction; retain held-out cases and
> report regressions.

## The protocol, fixed before the first run

Write it out as `docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol.md` and commit it **before
any question is ranked**. The commit order is the evidence that the rule came first. What it must fix:

**Corpus: real tool output, and public.** The output of a fixed, committed list of commands run in a clean checkout
of this repository at the base commit: files read in full, searches (`rg` with a sorted output), `git log`,
`git show --stat` and `git diff --stat` over fixed ranges, directory listings, and other commands of the kind an
agent runs, as long as two runs give the same bytes. One output is one document. At least 300 documents and 3,000
chunks (the engine's chunk rule). Two generations of the corpus have the same digests, and the script checks that.
Nothing else enters the corpus: no session file, no journal, nothing from outside the checkout.

**Targets and the split.** A seeded sample of 150 chunks of at least 400 characters with running text or code in
them (state the rule that excludes chunks of bare numbers or hashes). 50 are development targets and 100 are held
out; the split is by the seed and is written down before any question is written.

**Questions.** For each target two questions, written by you; the record names the model that wrote them.

- A *paraphrase question*: a question, as a developer would ask it, that the passage answers, in other words than
  the passage's. Mechanically checked with the engine's word rule: no word of the question occurs in the target
  chunk, apart from a fixed list of English function words that the protocol gives. A question that fails is
  written again, at most twice; then the target is dropped, and the count of dropped targets is reported.
- A *lookup query* for the control: one to three words that do occur in the target chunk.

Held-out questions are written without having seen any ranking, and are not changed after the first run. The
development questions are for making the harness work.

**The run.** The corpus is put into an index of its own (in a private directory that the script makes with
`mkdtemp` under `$XDG_RUNTIME_DIR`, removed at the end) and embedded through `openSemanticSearch` with the real
client against the embedding service that the task message names, by steps until a page reports `pending` 0. A
ranking made while `pending` is above 0 is not counted. For each question: `semantic` and `hybrid`, the first page
of ten, the whole corpus as scope.

**Measures.** The share of questions whose target is on the first page (recall at 10), also at 1 and at 5; at the
level of the document (any chunk of the target's document; an archive is read by document) and of the chunk. For
each with a 95 % interval by bootstrap over the questions (10,000 resamples, a fixed seed).

**Controls.**
- Negative: every held-out paraphrase question against the target of another question, drawn by the seed. Its
  recall at 10 says what chance gives in this corpus.
- Positive: the lookup queries through `words`. Their recall at 10 says that the harness finds what is there.
- The graph: `agreement` at 10 over the held-out questions' vectors, so that what the graph loses against the exact
  ranking is known and is not taken for a weakness of the model.

**The rule** (a convention of the coordinator, open to being struck by the owner; state it as such):

- *Proceed* to the comparison of agents if, on the held-out paraphrase questions and at the level of the document,
  recall at 10 of `hybrid` or of `semantic` is at least 50 % with the lower end of its interval above 40 %, the
  negative control is at most 5 %, and the positive control at least 90 %.
- *Stop* if the upper end of the interval of both is below 50 %.
- *Undecided* otherwise; say so, with the figures.
- A control outside its bound makes the run invalid, whatever the main figure is: find the cause and say it.

## What to deliver

- `scripts/experiments/local-search/semantic-check/`: the corpus builder with its command list, the sampler, the
  questions as JSON (they are made from public text, so they are committed), the checker of the word rule, the
  runner, the measurer. One command reproduces the figures from the base commit and a running embedding service.
- The protocol document, committed first; then a results document
  `docs/drafts/20261205-1815-local-search-engine/semantic-check-results.md`: what the rule yields, first; the
  figures with their intervals; the controls; how long the embedding took and at what rate; the median time of a
  query; what the figures do and do not show; what you did not do.
- No change of the engine or of any extension. If the engine does not do what its README says, that is a finding
  for the report, not something to patch here.

## Privacy and safety

- Only this repository's own content at the base commit is embedded or read. Never a session file, a journal or
  anything else under the user's home directory.
- The embedding service is local to this host. Its key is in a file whose path the task message gives: pass the
  path to the client, never open, print, copy or log the content, and do not commit the path.
- Every loop has a bound and every request a deadline; a run that does not finish in an hour is stopped and
  reported.

## Report (at most 500 words)

The commits, in order (the protocol's before the first ranking); what the rule yields; the main figures with their
intervals and the three controls; the counts (documents, chunks, targets dropped); the time and rate of embedding;
every place where this brief left the method open, with what you chose and why; what the figures do not show.
