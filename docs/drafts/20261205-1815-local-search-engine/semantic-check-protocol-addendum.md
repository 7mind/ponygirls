# Semantic check, again (unit S5a2): the addendum to the protocol

This addendum fixes what `unit-s5a2-semantic-check-again.md` leaves to the unit. It was written and committed with
the 200 targets before any question of the second check was written, and before the engine it measures existed in
this worktree. Whatever it does not name is as `semantic-check-protocol.md` has it: the corpus, the chunk that may
be a target, the word rule and its function words, the lookup queries, the bootstrap, the trace without text.
Section 9 lists where the brief left the method open.

## 1. What is asked now

The first check was undecided (46 of 100) and found that `hybrid` was `semantic` for every question, because the
word leg of `hybrid` needed every word of a question in one chunk. Unit E1 gives the engine a ranking by any word
of a query (`anyWords`) and makes it the word leg of `hybrid`. The owner decided to build the experiment's second
stage in any case, so this run gates nothing. It says **what the corrected `hybrid` is worth as a ranking**, on
questions nobody has ranked, of two kinds: questions in other words than the passage's (as in the first check), and
questions as a model asks them when it remembers what a result was about.

## 2. Corpus and engine

- **The corpus** is the first check's: the 832 commands of `commands.json` run in a clean checkout of commit
  `7e2ccf62c1309dbcf981b4e9d1fcc34819b4a64f`, with the digests of `corpus-digests.json`; 4,852 chunks.
- **The engine** is `@ponygirls/pi-search` as built from this worktree after the merge of unit E1. The results name
  that merge commit. The targets were drawn, and the questions are checked, with the engine built at the commit of
  this addendum: E1 changes neither the chunk rule nor the word rule, and the runner fails where a target is no
  chunk of the corpus as the measured engine cuts it.
- **The service** is the first check's; the results name the manifest id that the engine adopted in the run.

## 3. Targets

`sample-2.mjs` wrote `targets-2.json`, committed with this addendum: **200 targets, drawn by the seed 20261206**.

- A target is a chunk that may be one by the first check's rule (`mayBeTarget`), in a document that held **no
  target of the first check** (so no chunk and no document of the first check's 150 targets is among them), at
  most one in a document.
- For each kind, the documents that qualify are put in an order drawn by the seed; in each of the first ones a
  chunk is drawn among those that may be a target. The first of a kind are **set P**, the next are **set R**:

| Kind | Set P | Set R | Documents that qualify |
|---|---:|---:|---:|
| `prose` | 24 | 24 | 139 |
| `code` | 24 | 24 | 333 |
| `search` | 16 | 16 | 43 |
| `history` | 16 | 16 | 97 |
| `patch` | 12 | 12 | 32 |
| `listing` | 8 | 8 | 17 |
| | 100 | 100 | |

These are the held-out quotas of the first check, for each set. The listings are nearly exhausted: 16 of the 17
documents that qualify are targets.

## 4. Questions

All 200 questions and their lookup queries are written by the unit's agent, the language model `claude-fable-5-2`
(Anthropic) as the harness names it, from the text of the target chunk and the command of its document, which
`show-targets-2.mjs` prints; it sees nothing else of the corpus while it writes. They are committed to
`questions/set-p.json` and `questions/set-r.json` **before any ranking of the second check**. The same model wrote
the first check's questions and has seen that check's figures and none of its pages.

**Set P (paraphrase), 100 questions.** As the first check's paraphrase questions: a question as a developer would
ask it, which the chunk answers, in other words than the chunk's; no word that the engine's word index would hold
for the question is among those it holds for the chunk, apart from the function words (`sharedWords`, the list of
`settings.mjs`). A question that fails is written again at most twice and its failed wordings are kept; then the
target is dropped. No tool tells beforehand whether a wording passes.

**Set R (recall), 100 questions.** The instruction, as the agent words it for itself:

> You are a coding agent in a long session. Some time ago a tool printed the passage below. It has since been
> taken out of your context: you remember what it was about, not how it was worded. Now you need it again. Write
> the question you would put to a search over the removed results to get it back.
>
> - One sentence that ends with a question mark, as it comes.
> - Ask from what the passage is about and what you would want from it; name things as you would remember them.
> - Do not hold the question against the passage's wording, neither to take words from it nor to keep away from
>   them. Write it once, and do not revise it for its words.

The check of a question of set R is of its form only: one sentence that ends with its one question mark, at most
300 UTF-16 units (`questions-2.mjs`). There is no word rule in either direction, no rewriting, and no drop for
words. A question is corrected only where it misstates what its passage is about, and only before its batch is
checked. The passage is before the writer while it writes; section 10 says what that does to the claim.

**Shared words of set R.** For each question the record holds the words of five UTF-16 units or more, beyond the
function words, that the engine's word index would hold both for the question and for its target chunk
(`sharedLongWords`: words, and parts of words of mixed case, as the word index has them). The results give the
distribution: how many questions share 0, 1, 2, ... such words. The same count is given for set P as it stands
under its rule (0 for every question, by the rule).

**Lookup queries** (the quoting questions of the control): for every target of both sets, one to three words that
the word search finds in the chunk, chosen as a developer who remembers the passage would choose them; checked
mechanically (`lookupFault`).

**After the first ranking** nothing of this addendum, of `targets-2.json` and of the two files of questions
changes. What the unit would do differently goes into the results as an observation.

## 5. The run

`run-2.mjs` does all of it in one run: the corpus made twice and compared with the committed digests; the
committed questions checked; the corpus put into an index of its own in a directory made with `mkdtemp` under
`$XDG_RUNTIME_DIR` and removed at the end; embedded through `openSemanticSearch` by steps until every chunk has a
vector that the graph holds; then every question ranked. A page of `semantic` or `hybrid` that reports `pending`
above 0 stops the run. **A failed request stops the run** and is reported; nothing is tried again. The run has a
deadline of one hour, every request the client's deadline, every loop a bound.

**Three groups of questions are ranked**: set P, set R, and the 100 held-out paraphrase questions of the first
check (`questions/held-out.json`, unchanged), as the repeat.

**The arms**, for every question, first page of ten, scope `all`:

| Arm | What is asked |
|---|---|
| `words` | `SearchIndex.words(question)`: the chunks that hold every word of the question |
| `anyWords` | `SearchIndex.anyWords(question)`: the chunks that hold any word of the question, by BM25 |
| `semantic` | `SemanticSearch.semantic(question)` |
| `hybrid` | `SemanticSearch.hybrid(question)`, whose word leg is `anyWords` after unit E1 |

Beside them, for the controls: `Vectors.exact` with the question's vector, and the lookup query through `words`,
`anyWords` and `hybrid`. A question that the engine refuses in an arm counts as not found in that arm, and the
refusals are counted.

**Making the harness work.** Before the run, the runner may be tried on the 50 development questions of the first
check, which were ranked before and are no part of any figure here. No question of set P, of set R or of the first
check's held-out set is ranked before the one run that is reported.

## 6. Measures

For each of set P and set R, and for each arm: **recall at 1, 5 and 10**, at the level of the document (any chunk
of the target's document among the hits) and of the chunk (the target chunk itself), each with a 95 % interval by
bootstrap over the questions of the set: 10,000 resamples with replacement, drawn by the seed 20261206, the same
resamples for every measure of a set; the ends are the 2.5th and the 97.5th percentile.

**Paired figures**, for each set, at 10, at the level of the document and of the chunk:

- `hybrid` against `semantic`: the number of questions whose target is on the page of `hybrid` and not on the page
  of `semantic`; the number the other way round; and the difference of their recall with its interval over the
  same resamples (a difference whose interval excludes 0 is called a difference, any other is not).
- The same for `hybrid` against `anyWords`.

**The repeat.** The four arms on the 100 held-out questions of the first check, at the same levels and depths,
beside the first check's figure for `hybrid` (46.0 % at 10 at the level of the document; 27.0 % of the chunk),
with the same paired figures. These questions are no longer unseen as a set (the first check's aggregate figures
were the reason for the change of the engine), but no question, page or miss of them was looked at to make it.

**Secondary figures**, reported and no part of any verdict:

- recall at 10 at the level of the document by kind of output, for `anyWords`, `semantic` and `hybrid`, per set;
- for set R, the same three arms over the questions that share at most the median number of long words with their
  chunk and over those that share more;
- for set P, the near words of the first check (a word of five letters or more that shares its first five letters
  with a word of the chunk) and the three arms over the questions without one;
- the lookup queries through `anyWords` and through `hybrid`, recall at 1 and at 10 at the level of the document:
  what the join does to a query that quotes its passage;
- the median time of a query in each arm.

## 7. Controls

For each of set P and set R:

- **Chance.** Every question against the target of another question of its set: the questions are put in an order
  drawn by the seed and each is given the target of the next one, the last one that of the first. No two targets
  are in one document. Measured at 10 at the level of the document for `anyWords`, `semantic` and `hybrid`; the
  control's figure is the largest of the three. **Bound: at most 5 %.**
- **Quoting questions.** The lookup queries through `words`, at 10 at the level of the document. **Bound: at
  least 90 %.**
- **The graph.** `VectorGraph.agreement` at 10 over the vectors of the set's questions on a graph built over the
  same stored vectors, and the share of the ten nearest by `Vectors.exact` that the page of `semantic` holds. No
  bound; it tells a loss of the graph from a weakness of the model.

A control outside its bound makes the figures of its set invalid; the cause is looked for and reported.

## 8. The rule of the first check, for comparison

The first check's rule is applied to **set P** and its verdict reported: *proceed* if recall at 10 at the level of
the document of `hybrid` or of `semantic` is at least 50 % with the lower end of its interval above 40 %, with the
chance control at most 5 % and the quoting control at least 90 %; *stop* if the upper end of both intervals is
below 50 %; *undecided* otherwise. **It decides nothing now**: the owner has decided what follows. No rule is
applied to set R: no threshold was agreed for it, and none is invented here.

## 9. Where the brief left the method open

1. **The addendum is a document of its own**, `semantic-check-protocol-addendum.md`, so that the first protocol
   stays as it was committed.
2. **The seed** is 20261206; each use has a stream of its own, as in the first check.
3. **"None of them a chunk or a document that was a target of the first check"** is read as: no target in a
   document that held a target of the first check, development targets included.
4. **The split** is by the order drawn for each kind: the first are set P, the next set R, each with the first
   check's held-out quotas. No target serves both sets, so the two sets are not paired with each other.
5. **The instruction for set R** is the one of section 4. "One sentence" is checked as one question mark at the
   end and at most 300 units.
6. **A question of set R is never written again for its words**, and only for a misstatement before its check.
7. **Shared words** are counted as the word index sees them (parts of words of mixed case included), from five
   units, beyond the function words.
8. **The chance control** takes the largest of three arms, `anyWords` included, where the first check had two.
9. **The quoting control** stays the lookup queries through `words`, as before; the same queries through
   `anyWords` and `hybrid` are secondary figures.
10. **The paired figures** are given at both levels and with the difference's interval, where the brief asks for
    the two counts.
11. **The repeat** ranks all four arms on the first check's held-out questions, where the brief asks for `hybrid`.
12. **The rule** is applied to set P only.
13. **The harness is tried on the first check's development questions**, which are ranked already.
14. **The engine that drew the targets** is the one before unit E1 (section 2).

## 10. What this design cannot show, known before the run

- **Set R is written with the passage in view.** A model that asks from memory has forgotten the wording; the
  writer here reads the passage and writes at once. Its questions will share more words with their passages, and
  be more exact about them, than questions from memory would. The distribution of shared words says how much; no
  figure says how far that is from a real session.
- **One writer**, the same model as in the first check, which now knows that check's result.
- **Sets P and R have different targets**, so a difference between the sets is a difference of questions and of
  targets together.
- Everything the first check's results list under "what the figures do not show" about the corpus, its mix of
  kinds, its size and the designated target holds here unchanged.
