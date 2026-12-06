# Unit X1: a document of the engine can name a group

Read first: the proposal `docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, sections 2.5, 3.4, 4.1
and 4.6; the engine's README (`nix/pkg/pi-extensions/ponygirls-pi-search/README.md`), above all "Versions" and
the limits; `docs/drafts/20261205-1815-local-search-engine/campaign.md`, whose rules bind this unit as they bound
the engine's units.

## Why

The session index (proposal, section 4) puts one document for each part of each entry of every session of a
host into one index, and must narrow a search exactly: to one session, to the sessions of a project, to the
sessions that began in a span of time. The engine can narrow a search only to a list of keys. The trial
measured that (`session-census-results.md`): for the largest project, 338,000 keys in an index of 2 GB of text,
a `words` search took 644 ms at the median against 20 ms without the list. Narrowing after the ranking is no
way out: the best hundred of everything may hold nothing of the group, and the answer would be empty although
matches exist.

## What is fixed

- **`put` takes an optional `group`**: a string within the bound of a key, or none. A document has at most
  one. A `put` of a key with the digest the index holds and another group changes the group and nothing else:
  no chunk is cut again and no vector is lost. With the same group too it writes nothing, as today.
- **`Scope` gains `{ kind: 'groups', groups }`**, a set of group names, for `literalCandidates`, `words` and
  `anyWords`. **It is exact**: the answer is the answer of the same call without the scope, with the documents
  of other groups and of no group left out, in the same order and with the same scores, and a `limit` counts
  what is left. The statistics of the ranking stay those of the whole index. An empty set and a set of unknown
  names give the empty answer and no refusal.
- **`removeGroup(group)`** removes the group's documents with their chunks and vectors, as `remove` does for
  one document. A group of a large session has 100,000 documents: say in the README how long a write lock is
  held, and bound it (for example by removing a part and saying that more is left) if it would hold other
  writers beyond the 5 s they wait.
- **The semantic half does not gain it in this unit.** `semantic` and `hybrid` given a scope of groups refuse
  with a reason that says so; they never ignore the narrowing. Vectors by group belong to a later unit.
- **An index that the landed engine wrote opens and loses nothing**, as "An index made before the store had
  vectors gains their tables when it is opened and loses nothing" (README, "Versions"): its documents have no
  group. The index directories of the context archive and of the Historian on real hosts are such ones, and
  one of them is 157 MB. Say in the README, and show in a test with the landed package built from `3ff457ff8`,
  what a process of the landed version does with an index that this version has opened: it works, or it fails
  as the README's rules on versions say. It must not answer wrongly.
- **Cost**, part of acceptance and measured, not asserted in a unit test: the trial's script
  (`scripts/experiments/session-index/index-trial.mjs`) gains a variant in which a document's group is its
  session file and a search is narrowed to the groups of one project. At 2 GB of text of all kinds on this
  host, numbers only, under the rules that script already keeps: a `words` search and `literalCandidates`
  narrowed to the largest project cost, at the median, no more than three times the same calls without a scope
  plus 10 ms; narrowed to one session of median size, no more than without a scope. If the mechanism you
  choose cannot reach that, report the numbers and stop before the review.
- Nothing else of the engine changes: no ranking, no chunk rule, no word rule, no version that empties an index.

## What the tests must show

Each property with a test that fails without what it guards; say for 1, 3 and 4 how you know.

1. **Exactness**, over generated corpora with groups, for the three searches and every page: a search narrowed
   to a set of groups equals the search without a scope with the other documents left out. Cases: one group,
   several, all, none, an unknown name, documents without a group, a group whose documents all lie beyond the
   first hundred of the unnarrowed ranking.
2. A `put` that changes only the group; one that changes nothing writes nothing.
3. `removeGroup` removes exactly the group's documents, chunks and vectors; a reader open on another connection
   sees the state before or after, never between; what is left when a bound ends a call is said.
4. An index of the landed engine opens, keeps its documents and vectors, and answers as before; the case of
   the landed version on an index this version has opened.
5. `semantic` and `hybrid` refuse a scope of groups with the reason.
6. The landed tests pass unchanged; list each line of an existing test that changed, with its reason.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/` (sources, tests, README); the trial script named above and
  a section "The index by group" at the end of
  `docs/drafts/20261206-1215-session-index-and-recall-proxy/session-census-results.md` with the numbers.
- Not yours: the consumers (the context archive, the Historian), which go on calling `put` without a group; the
  Home Manager modules; the flake, unless the engine's check needs the landed package for test 4.

## Rules

- The rules of the campaign file named above: work in your worktree only; never walk `/nix/store`
  recursively; stage new files before `nix build`; batch mode; every loop bounded; do not read or print process
  environments or credential files.
- The session files that the trial reads are the owner's private data: numbers only, nothing copied, the index
  in a directory made with `mkdtemp` under `$XDG_RUNTIME_DIR`, mode 0700, removed at the end, also on failure.
- Commit a checkpoint early and at least every fifteen minutes ("WIP checkpoint: ..."): a restart of the
  harness can come at any moment and loses what is not committed. Bound every test run. Do not push.
- Where this brief leaves something open, choose the smaller thing and list the place. Corrections after a
  review subtract: repair the defect or delete the claim.

## Checks (all exit 0 on the committed tree)

`nix build '.#ponygirls-pi-extensions' --no-link`, and the checks `ponygirls-pi-search`,
`ponygirls-context-archive`, `ponygirls-historian`, `pi-search-hm-eval`, `usearch-node`.

## Report (at most 450 words)

The head commit; the mechanism chosen and the one rejected, in two sentences; the README's new sentences on
groups, on the lock of `removeGroup` and on versions; for each of the six properties its test and, for 1, 3 and
4, how you know it fails without what it guards; the existing test lines changed; the measured costs as a table
beside the trial's earlier figures; the places left open; the checks with exit codes and the case count; what
you did not verify.
