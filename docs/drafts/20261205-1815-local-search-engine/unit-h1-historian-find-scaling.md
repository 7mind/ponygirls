# Unit H1: `historian_recall find` at the size of a journal of thousands of episodes

**For:** one agent, as one task. **Rules:** `campaign.md` in this directory binds this unit; the reviewers' common
rules are `../20261206-1215-session-index-and-recall-proxy/review-rules.md`.

## Why

On 6 December 2026 the largest journal of the owner's host went from 18 episodes to more than 1,700 in fifteen
hours and gains 140 to 285 an hour. The tool `historian_recall` (unit S3, `ponygirls-historian/src/journal-search.ts`)
was measured on it (`journal-replay-results.md`, the section of 6 December 17:06 UTC; reproduction
`scripts/experiments/local-search/journal-find-scaling.mjs`):

1. **`namedByWords`** reads every hit of a word query through the engine's ranked pages of 100, each page a count
   and a sorted statement under a scope of thousands of keys. Its cost grows with the square of the journal: a
   common word took 0.72 s at 1,700 episodes and 2.5 s at 3,400 (synthetic), 0.84 to 1.7 s on the real journal.
2. **`bringUpToDate`** asks the index for the digest of every text of every latest revision, one question each,
   before it reaches a revision the index does not hold, inside a budget of 100 ms. Above about 3,650 episodes the
   budget ends first and the oldest unindexed revisions are never indexed.
3. The digests are asked twice in one `find` (66 ms at 1,700 episodes).

The tool runs in the session's process, and `recall` calls it under a bound of 5 s that cannot interrupt a call
that does not yield. At the journal's pace the widest word passes that bound within hours.

## The outcome

**A `find` by words or by literal costs time in proportion to what it returns and to the journal's size, not to
their product, and the index of a journal of any size is completed.** Answers do not change: every answer of
`list`, `read` and `find` in the modes `words` and `literal` is what it is on the base, in count, order, identity
and content.

## What is fixed

1. **Where the responsibility lies.** Which documents hold the words of a query is the engine's knowledge; in
   what order a journal shows them is the Historian's. So the engine (`ponygirls-pi-search`, `SearchIndex`) gains
   what is missing, and the Historian stops paging a ranking it does not use:
   - `wordKeys(query, scope)`: the keys of the documents in scope of which some chunk holds every run of word
     characters of the query: exactly the keys that the pages of `words(query, scope, …)` name, all pages
     together; unranked, in one statement; the query refused as `words` refuses it.
   - `digests()`: the digest the index holds under each key, all of them, in one statement.
   Both read only; both are calls like the others (one read transaction; inside `read(body)` of that read's
   state). Nothing else of the engine changes: no schema, no version, no other method's answer.
2. **The Historian** asks `digests()` once in a `find` and decides from it which revisions are held, in
   `bringUpToDate` and for the answer alike; it asks `wordKeys` once for a word query. The rule of which
   revisions are held, the order of the journal, the excerpts, the offsets, `unindexed` and the refusals stay.
3. **Completing the index**: a call reaches the revisions the index does not hold however many it holds. The
   budget of time and the bound of episodes a call stay as they are and are spent on putting, not on asking.
4. **The mode `hybrid`** (`journal-hybrid.ts`): read whether it has either cost (a question for each text; a
   paging of all hits). If it has, repair it the same way; if not, say so with the place in the code.
5. **Measure** with `journal-find-scaling.mjs` (extend it), on synthetic journals of 1,700, 3,400 and 17,000
   episodes with the real ones' shape (texts an episode, characters a text), base against this unit: a `find`
   for the widest word (first page, and a page in the middle), for a rare word, for a literal; the first call on
   an empty index and the number of calls until nothing is unindexed. Required at 17,000 episodes: the widest
   word's `find` under 500 ms; the index complete after a number of calls that is the episodes divided by the
   bound a call, plus one. And the real journals, numbers only, with the repaired `journal-replay.mjs`: every
   indexed answer equal to the scanned one; the five calls of the probe before and after, in a table.

## Tests (each fails without what it guards)

- **Engine**: `wordKeys` equals the keys of all pages of `words`, for seeded corpora with documents of many
  chunks, under each kind of scope (all, keys, groups) and for queries that `words` refuses (the same refusal);
  `digests` equals `digestOf` for every key, after puts, replacements and removals; both inside `read` and
  outside; neither takes the write lock.
- **Historian**: the landed tests of `find`, `list` and `read` pass unchanged (list every line of an existing
  test that changes, with the reason; none of an answer is expected). A journal with 2,000 held episodes and one
  not held, the oldest: one `find` indexes it (a controlled clock shows the budget is not spent on asking). The
  number of statements a `find` makes does not grow with the number of hits (count the engine's calls through
  the injected ports: `words` is not called by `find` in the mode `words`; `digests` once; `digestOf` only for
  what is put).
- The `recall` extension's suite, which runs the real `historian_recall`, passes unchanged.

## Paths

- `nix/pkg/pi-extensions/ponygirls-pi-search/` (the two methods, their tests, the README: the interface, and a
  sentence on the cost of each).
- `nix/pkg/pi-extensions/ponygirls-historian/` (`src/journal-search.ts`, `src/journal-hybrid.ts` if point 4
  applies, tests, the README's paragraph on what a `find` costs).
- `scripts/experiments/local-search/journal-find-scaling.mjs`, `journal-replay.mjs`, and a dated section in
  `journal-replay-results.md` and one here in `campaign.md` under what landed.
- Not yours: any other extension; the engine beyond the two methods.

## Rules

- The journals are the owner's private data: numbers only, read-only, never through `JournalStore`'s
  constructor, indices in a directory made with `mkdtemp` under `$XDG_RUNTIME_DIR`, removed at the end, also on
  failure. Every run under `timeout -k 5`. At most 4 processes at a time, at a lowered priority.
- Edit over rewrite; the code's style; no new dependency; no option or setting; no cache that outlives a call.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-historian`, `ponygirls-pi-search`, `ponygirls-context-archive`, `ponygirls-recall`,
  `pi-providers-hm-eval`, `pi-search-hm-eval`.
- Commit a checkpoint at least every fifteen minutes; do not push.

## Report (at most 400 words)

The head commit; the two methods as they are declared; what changed in the Historian, by function; the table of
the measurement (base against the unit, three sizes) and of the real journals (before, after; the replay's
count of equal answers); the hybrid mode's finding; the existing test lines changed; the checks with exit codes
and case counts; what you did not verify.
