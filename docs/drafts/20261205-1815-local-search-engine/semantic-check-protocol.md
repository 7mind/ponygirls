# Semantic check (unit S5a): the protocol

This is the protocol of the retrieval check that `unit-s5a-semantic-check.md` asks for. It was written and
committed before any question was ranked, and before any question was written: the order of the commits is the
evidence. The scripts and data it names are in `scripts/experiments/local-search/semantic-check/`. Where the brief
left the method open, section 10 lists the place with what was chosen and why.

## 1. The question

When a question is asked in other words than a passage's own, does the engine's ranking by meaning put the passage
that answers it on the first page of ten? The engine is `@ponygirls/pi-search` as built from the base commit; the
embedding service is the one of this host, reached through the engine's client.

This is a necessary condition for a hybrid mode of the context archive, and no more. It says nothing about whether
a model with such a mode answers more questions: that is the comparison of agents (S5b), which is built only if
this check says proceed.

## 2. The corpus

**Base commit:** `7e2ccf62c1309dbcf981b4e9d1fcc34819b4a64f`.

**What it is.** The output of each command of `commands.json` (832 commands), run by `bash -c` in a clean checkout
of the base commit. One output is one document; its key is the command's id, its digest the SHA-256 of the bytes
the command printed. Nothing else enters the corpus.

**The checkout** is a clone that the script makes in a scratch directory (`git clone --shared --no-checkout`, then
a detached checkout of the base commit) and removes. It shares the repository's objects and writes nothing to the
repository. The commands run with the host's `PATH` and otherwise an environment of their own: `LC_ALL=C`,
`TZ=UTC`, an empty home directory, no Git configuration of the user or the system, no pager.

**The commands**, by the kind of output:

| Kind | Commands | What |
|---|---:|---|
| `prose` | 175 | `cat` of 90 files of `docs/drafts` and 60 other `.md` and `.txt` files; `sed -n 'A,Bp'` of 25 larger ones |
| `code` | 370 | `cat` of 90 Scala, 90 TypeScript, 40 Python, 35 JavaScript, 40 Nix, 15 shell, 15 SQL and 20 JSON, TOML or YAML files; `sed -n 'A,Bp'` of 25 larger source files |
| `history` | 122 | `git log` of 30 ranges of 8 first-parent commits; `git log --oneline` of 15 ranges of 60 commits; `git log` of 17 paths; `git show --stat` of 40 commits; `git diff --stat` of 20 ranges |
| `patch` | 50 | `git show` of 40 commits with their patch; `git diff` of 10 ranges, each for one path |
| `search` | 70 | `rg` with a sorted output: identifiers and expressions, with and without context lines, in the tree or a part of it |
| `listing` | 45 | `git ls-files`, `find … \| sort`, `ls -1R`, `wc -l` over the files of a directory |

**How the list was made.** `make-commands.mjs` drew it once by the seed (section 8) from the tree and the history
of the base commit: files of each class with 1,500 to 48,000 bytes for a read in full, larger ones (to 1,000,000
bytes) for an excerpt of 120 to 240 lines, commits and ranges of the first-parent history, directories with 12 to
300 tracked files. Generated sources (`*/generated/*`), lock files and minified scripts are not read. The search
expressions and the paths of `git log` were written by hand, from identifiers of the tree. A candidate became a
command when its output was well-formed UTF-8 without U+0000 of 600 to 65,536 bytes, with status 0 and nothing on
the error stream. The list is committed, and the corpus builder reads the list, never the generator.

**Two generations.** `corpus.mjs` makes the corpus twice, each in a checkout of its own, and fails where a digest
differs. It also fails where a digest differs from `corpus-digests.json`, the digests of the corpus the targets
were drawn from: another version of Git, ripgrep or the core utilities may print other bytes, and then the targets
would name other text. The versions here: git 2.56.1, ripgrep 16.0.0, GNU coreutils 9.4, findutils 4.9.0, sed 4.9,
bash 5.3.20, Node 24.22.3.

**Size.** 832 documents and 4,852 chunks by the engine's chunk rule (at most 2,048 bytes of UTF-8, cut at line
ends): prose 1,368 chunks, code 2,165, history 478, patch 448, search 306, listing 87.

**What it is not.** It has no build log, no test output, no stack trace, no answer of a network service and no
output of a failed command: none of those is the same twice, or they are not of this repository.

## 3. Targets and the split

**Which chunk may be a target** (`targets.mjs`, `mayBeTarget`): it has at least 400 UTF-16 units; and, of its words
by the engine's word rule, the *plain* ones (letters only, 3 to 24 letters) number at least 30 different words and
hold at least half of the word characters of the chunk. A number, a hash and an identifier with a digit are no
plain words, so a chunk that is mostly numbers or hashes is no target. 4,537 of the 4,852 chunks may be one.

**The sample** (`sample.mjs`, written to `targets.json`): 150 targets, by kind, and at most one in a document. For
each kind the documents that hold a chunk that may be a target are put in an order drawn by the seed; the first
ones are taken, and in each one chunk is drawn among those that may be a target. The first of a kind are
development targets and the others are held out:

| Kind | Development | Held out |
|---|---:|---:|
| `prose` | 12 | 24 |
| `code` | 12 | 24 |
| `search` | 8 | 16 |
| `history` | 8 | 16 |
| `patch` | 6 | 12 |
| `listing` | 4 | 8 |
| | 50 | 100 |

`targets.json` is committed with this protocol, before any question is written.

## 4. Questions

Every question is written by the unit's agent, a language model: `claude-fable-5-2` (Anthropic), as the harness
that runs the unit names it. It writes them into `questions/development.json` and `questions/held-out.json`, in
batches, from the text of the target chunk and the command of its document, which `show-targets.mjs` prints. It
sees nothing else of the corpus while it writes, and no ranking: **both files are written and committed before the
first ranking of anything**, the development questions included.

For each target:

- A **paraphrase question**: a question as a developer would ask it, which the chunk answers, in other words than
  the chunk's. The check is mechanical (`questions.mjs`, `sharedWords`) and decides: of the words that the engine's
  word index would hold for the question (its words, and the words of its spaced form, so `openIndex` counts as
  `openindex`, `open` and `index`), none is among those it holds for the chunk, apart from the function words
  below. The engine does not stem, so `restarts` and `restart` are different words; the agent avoids such pairs
  where it sees them, and section 6 reports how many remain.
- A **lookup query**: one to three words that the word search finds in the chunk, chosen as a developer who
  remembers the passage would choose them. Checked mechanically (`lookupFault`).

**Function words** (`settings.mjs`, `FUNCTION_WORDS`), as the word rule folds them: a an the; i me my we us our you
your he him his she her it its they them their; this that these those there here; who whom whose what which when
where why how; am is are was were be been being; do does did done doing has have had having; can could will would
shall should may might must; not no nor and or but if then else than as so because while whether; of to in on at
by for from with without into onto upon over under between among through during before after about against within
across per via; out up down off; any some all each every both either neither more most less least much many few
such same other another only also too very just once again; s t.

**A question that fails the word rule** is written again, at most twice; each failed wording stays in the file
(`failed`), and the checker verifies that it does fail. A target whose third wording fails is dropped (`dropped`),
and so is a target for which the agent can write no question that the chunk answers (with that reason). Dropped
targets are not replaced; their number is reported. No tool tells the agent beforehand whether a wording passes:
it runs the checker on a batch it has written.

**After the first ranking** no held-out question, lookup query or target is changed. The development questions are
for making the harness work.

## 5. The run

`run.mjs` does all of it and is the one command that reproduces the figures.

1. The corpus is made twice and compared (section 2), and the committed questions are checked (section 4). A fault
   stops the run.
2. The corpus is put into an index of its own, in a directory that the script makes with `mkdtemp` under
   `$XDG_RUNTIME_DIR` and removes at the end, on a failure and an interrupt too.
3. It is embedded through `openSemanticSearch` with the engine's client against the embedding service that the
   arguments name (operation URL, manifest URL, the path of the key's file; none is in the repository), by
   `step` after `step` until the status counts every chunk as embedded and held by the graph and a step reports
   nothing more to do. An unavailable document, or a service that fails five steps in a row, stops the run.
4. For each question: `semantic` and `hybrid` with the paraphrase question, the first page of ten, scope `all`.
   **A page that reports `pending` above 0 stops the run**: no such ranking is counted. A question that the engine
   refuses counts as not found, and the refusals are counted.
5. For the controls and the secondary figures: `words` with the lookup query and with the paraphrase question, and
   `Vectors.exact` with the question's vector, which the bound client makes as `semantic` makes it.
6. The whole run has a deadline of one hour; every request has the client's deadline; every loop has a bound.

The trace of a run (for each question the ten hits of each ranking, by key, start, length and score) is written to
`results/` and committed. It holds no text.

## 6. Measures

**Recall at 10**: the share of the questions whose target is among the ten hits of the first page; also at 1 and
at 5. At two levels: the **document** (a hit is any chunk of the target's document; an archive is read by
document) and the **chunk** (the hit is the target chunk itself). For `semantic` and for `hybrid`.

**Intervals**: 95 %, by bootstrap over the questions: 10,000 resamples of the questions with replacement, drawn by
the seed, the same resamples for every measure; the ends are the 2.5th and the 97.5th percentile.

**The main figure** is recall at 10 at the level of the document over the held-out paraphrase questions.

**Secondary figures**, reported and no part of the rule:

- the main figure by kind of output (16 to 24 questions a kind, 8 for listings: wide intervals);
- recall of the exact ranking (`Vectors.exact`), which is the model's ranking without the graph;
- how many paraphrase questions the word search finds the target for (expected: none, by construction, since
  every word of a query is required and the content words of a question are not in its chunk);
- **near words**: how many held-out questions have a word of at least five letters that shares its first five
  letters with a word of the target chunk (`restarts` and `restart`), and the main figure over the questions that
  have none. This says how far the questions are from the chunks' words where the word rule cannot see it.

## 7. Controls

- **Negative.** Every held-out paraphrase question against the target of another held-out question: the questions
  are put in an order drawn by the seed, and each is given the target of the next one in that order (the last one
  that of the first). No two targets are in one document, so the other target is always in another document. The
  control's figure is its recall at 10 at the level of the document, the larger of `semantic` and `hybrid`. It says
  what chance gives in this corpus.
- **Positive.** The held-out lookup queries through `words`, first page of ten, scope `all`: recall at 10 at the
  level of the document. It says that the harness finds what is there.
- **The graph.** `VectorGraph.agreement` at 10 over the vectors of the held-out paraphrase questions, on a graph
  built over the same stored vectors; and, beside it, the share of the ten nearest by `Vectors.exact` that the
  page of `semantic` holds. It has no bound: it says what the graph loses against the exact ranking, so that this
  is not taken for a weakness of the model.

## 8. The seed

One seed, 20261205, for everything drawn: the command list, the targets and their split, the pairing of the
negative control, the bootstrap. Each use has a stream of its own, named in the code (`random.mjs`, `seedFor`).

## 9. The rule

The rule is a convention of the campaign's coordinator, stated in the unit's brief. It is open to being struck by
the owner; it is not a decision of the owner.

- **Proceed** to the comparison of agents if, on the held-out paraphrase questions and at the level of the
  document, recall at 10 of `hybrid` or of `semantic` is at least 50 % with the lower end of its interval above
  40 %, the negative control is at most 5 %, and the positive control is at least 90 %.
- **Stop** if the upper end of the interval of both is below 50 %.
- **Undecided** otherwise, said so, with the figures.
- **A control outside its bound makes the run invalid**, whatever the main figure is. The cause is looked for and
  reported.

## 10. Where the brief left the method open

1. **The size of the corpus**: 832 documents and 4,852 chunks, above the brief's 300 and 3,000. A larger corpus is
   a harder test, and nearer to a long session's archive; the embedding service is fast enough.
2. **The mix of kinds** is the choice of this protocol, not a measurement of what an archive holds: no session
   file may be read here, so the true mix is not known. The main figure is an average over this mix.
3. **Targets by kind, with quotas, and one in a document**, instead of a plain sample of chunks. A plain sample
   would be seven tenths reads of files, and would say little about search output, history and listings, which the
   brief asks about ("how the embedding model ranks logs, listings and code"). One target in a document keeps the
   negative control clean. The cost: the main figure weighs the kinds by the quotas, not by their share of chunks.
4. **Listings are targets** where a chunk of one passes the content rule (45 of 87 do; 8 held out). A listing of
   paths is neither running text nor code in a strict reading of the brief; the brief also asks how listings rank.
5. **The rule against bare numbers and hashes** is the one of section 3; its three numbers are this protocol's.
6. **The word-rule check counts the parts** of words of mixed case on both sides, as the word index does.
7. **The function words** are the list of section 4.
8. **A dropped target is not replaced**, and a target may be dropped because no question can be asked of it.
9. **All questions are written before any ranking**, the development ones too; the brief requires it of the
   held-out ones.
10. **The negative control** is measured on both modes and its figure is the larger one; the pairing is a cycle.
11. **A refused question counts as not found.**
12. **The host's tools** are used by `PATH`, not built from the flake's pin; the committed digests catch a tool
    that prints other bytes.
13. **The commands run through `bash -c`**, so that a pipeline (`find … | sort`) is one command, as an agent
    writes it.
14. **The trace of each run is committed**, without text: the method's rules ask for traces and exact citations.
15. **The secondary figures** of section 6 are this protocol's additions.

## 11. What will not be done

No tuning of anything: the engine is used as built, with its settings; the questions are not changed after the
first ranking. No comparison of agents, no change of the engine or of an extension, no second embedding model, no
corpus from a session.
