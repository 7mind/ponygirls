# Haystack unified search (`find`): specification (2026-12-05)

Status: specification of unit HS of the campaign "Search unification". Inputs: the plan
`docs/drafts/20261204-1930-search-unification.md` (approved by the owner, decisions D1 to D10), the coordinator's
contract `.local/search-unification-20261204/campaign/haystack-contract.md` of the main checkout, and the coordinator's
rulings of 2026-12-05 on four questions and seven choices of this unit, with a second ruling of the same day on
the existing operations (R4, R5). No production code and no test was written or
run for it. Base commit `7a5ecf493`.

The implementing units (section 15) follow this document. Normative sentences say "must" and are numbered `R<n>`.
Contract statements are cited as `c5.2`. Labels: **[C file]** read in the code at the base commit, in the file named
(paths without a prefix are under `haystack/server/src/main/scala/haystack/`); **[I]** inferred from what was read, not
run; **[S part]** can only be settled by running, and the named part settles it with a test.

## 1. Summary and scope

- One new, additive HTTP operation for the dashboard, `POST /api/v1/find`. It evaluates one query string that carries
  attribute terms, search text and the mode, and serves the list and the cards (c1.1). A second additive route,
  `POST /api/v1/find-analyze`, analyses that language for the dashboard (R5).
- The language is the Browse language plus one directive, `mode:lexical|semantic|hybrid`.
- The positive text atoms of one `And` node are one *search text*. A record matches it by its words (Browse's rule), by
  being among the 100 records nearest in meaning that satisfy the text's *context*, or by either (hybrid, the default).
- Order is by relevance (exact decimal scores) or by a column; cursors continue either.
- The server chooses the default mode and declares a fallback; an explicit mode is served or refused.
- One answer is read at one state of the store on PostgreSQL and ClickHouse; the in-memory store gives one state of
  the items and of the index's rows and reads an account's indexing preference at each use (R30).
- `search`, `retrieve`, `capabilities`, the CLI and the MCP tools stay as they are (section 12). Nothing in
  `shared/retrieval-*` changes. Records, revisions, the index, its projection and the indexing preferences are not
  changed, and nothing is indexed again (c1.2 to c1.4).

## 2. Language

**What exists.** The grammar and limits are those of `haystack/docs/query.md` §1. A word token runs to the next of
space, tab, line break, `(`, `)`, `"`, `[`, `]`, `,`, `=`, `<`, `>`, `!`; a colon does not end it **[C
`query/Parser.scala`, `Lexer.lex`]**. So `mode:lexical` is one token and `mode:"lexical"` is the token `mode:` followed
by a quoted token. A word token with a colon is an attribute by the text before its first colon, compared without
case; an unknown one fails `unknown attribute '<name>'` with the token's span, and the parser stops at its first diagnostic
**[C `Parser.scala`, `atom`, `fail`]**. That is what `mode:` gets today.

**R1 (c2.1, as ruled on 2026-12-05).** A *directive* is one word token `mode:<value>` whose name is `mode` and whose
value is `lexical`, `semantic` or `hybrid`, both compared without case, the value unquoted and in the same token. It is delimited by white space or the ends of the query on both sides. It
must stand at the top level: the query's top-level expression has no `OR`, and the directive is an operand of that
conjunction, not inside parentheses and not under `NOT` or `-`. A query has at most one.
`(type:fact OR type:decision) deploy mode:lexical` is valid; `type:fact OR mode:lexical deploy` is not.

**R2 (c2.2).** Each violation is one `invalid-query` diagnostic with a half-open UTF-16 span. The lexer's diagnostics are
reported before parsing, all of them, as today **[C `Parser.scala`, `parseQuery`]**; the parser then decides in one
pass from left to right and stops at its first diagnostic.

| | Text | Span | When |
|---|---|---|---|
| D1 | `mode must be lexical, semantic, or hybrid` | the value; the token when nothing follows its colon | at a `mode:` token whose value is none of the three: `mode:fast`, `mode:`, `mode: lexical`, `mode:"lexical"` |
| D2 | `mode directive must be at the top level of the query` | the directive's token | at a directive inside parentheses, under `NOT` or `-`, or after a top-level `OR`; at the first top-level `OR` when a directive was read before it, with the directive's token as the span there too |
| D3 | `mode directive given twice` | the second directive's token | at a second valid, well-placed directive |
| D7 | `mode directive must be separated from other terms by spaces` | the token | at a well-placed directive that touches another token: `mode:semantic(deploy)`, `(a)mode:lexical`, `"x"mode:lexical` |

At one token the checks run in the order D1, D2, D7, D3. `"mode:lexical"` in quotes is a phrase and `mode` without a
colon is a word, by the lexer as it is.

In the unified language a `mode:` word token is never an attribute's value: an attribute token that ends with its
colon and is followed by a `mode:` token has no value and gets the existing diagnostic `missing value for '<token>'`
with that token's span **[C `Parser.scala`, `value`]**. `tag:"mode:lexical"` and `tag:mode:lexical` remain the spellings
of that value. The language of `search` is unchanged: there `tag: mode:lexical` stays the tag's value.

**R3 (c2.3).** The directive is not a predicate and not a node: it does not count towards the 128 nodes, and the
conjunction it stands in is built from its other operands (none: the query browses everything, as the empty query;
one: that operand). The token counts towards the 512 tokens.

**R4 (c2.4, ruled on 2026-12-05, second ruling).** `search` does not change at all, as the plan's §4.3 says of the
existing operations ("stay byte for byte as they are"). It refuses a `mode:` token exactly as today: `unknown attribute
'mode'` with the token's span. `Parser.parseQuery` keeps its behaviour for every input. The unified language has its
own entry point, `Parser.parseUnified`, and D1 to D3 and D7 are raised by it alone.

**R5 (c2.5, ruled on 2026-12-05, second ruling).** `analyze` and `complete` do not change at all: the same answers for
every input. `Search.analyze`, `Search.complete`, `completeChoices` and `Search.Builtins` are not edited (this withdraws
the earlier ruling on the place of `mode:` in `Builtins`). The unified language is analysed by a new, additive route for
the dashboard: `POST /api/v1/find-analyze`, request `QueryRequest`, answer `AnalyzeResult` (the existing types; no new
model type), authenticated and admitted as `analyze` (`authedBodyPure` **[C `http/Http.scala`]**). It answers the
diagnostics of `Parser.parseUnified(query)`, every diagnostic of the language and D1 to D3 and D7, and `valid` when there is
none; `caret` is not used, as in `analyze`. It does not report the bounds of R17, which depend on the mode that
answers; it reads no store and calls no model. Its access-log label is `find-analyze`. The path was chosen for the
label: a route's label is its last path segment when the set of labels holds it **[C `Http.scala`, `routes`]**, so
`/api/v1/find/analyze` would share the label `analyze` unless that logic changed, and a last segment of its own costs
one entry in the set. Completion of the directive is the dashboard's own (R43).

*What this changes for the CLI and the tests.* Nothing. The CLI calls `search`, `retrieve`, `analyze` and `complete`
**[C `haystack/cli/src/protocol.ts`]**, which answer as at the base commit. Existing suites pin that: `query/QueryTest`,
`query/SearchTest`, `query/TimestampSubsetTest`, `storage/ReviewedQueryContract` (`complete` equals `Search.complete`),
`auth/QueryRequestHttpContract`, `tests-current/http.test.mjs`, `haystack/cli/tests/*` **[C those files]**. None of
them holds a query with `mode:`, so case L3 pins that token.

## 3. Search texts

Defined on the parsed expression after the archive default (`Query.applyArchiveDefault` **[C `query/Model.scala`]**:
without an archive selector the expression becomes `And[expression, Not(status:archived)]`).

**R6 (c3.1 to c3.4).** A node is *positive* when it lies under no `Not`. A *text atom* is a `Text` or `Phrase` node.
- The positive text atoms that are direct children of one `And` node, in source order, are one *search text*,
  whatever stands between them. A positive text atom that is the whole expression or a direct child of an `Or` is a
  search text of one atom.
- A text atom under a `Not` is a *negated atom* (also under two).
- Search texts are numbered from 0 in the source order of their first atoms.
- The *embedding text* of a search text is its atoms joined by one space: for a `Text` atom the token as typed
  (`query.substring(span.start, span.end)`), for a `Phrase` atom the decoded string without its quotes.

The rule is on the tree. Parentheses around one operand leave no node **[C `Parser.scala`, `unary`]**, so
`(deploy) failed` is one search text.

| Query | Tree after the archive default | Search texts |
|---|---|---|
| `deploy type:fact failed` | `And[And[Text(deploy), Pred(type:fact), Text(failed)], Not(status:archived)]` | T0 `deploy failed` |
| `(rollback deploy) OR "flake lock"` | `And[Or[And[Text(rollback), Text(deploy)], Phrase(flake lock)], Not(status:archived)]` | T0 `rollback deploy`, T1 `flake lock` |
| `deploy -draft` | `And[And[Text(deploy), Not(Text(draft))], Not(status:archived)]` | T0 `deploy`; `draft` is negated |
| `deploy (failed OR tag:ops) archived:all` | `And[Text(deploy), Or[Text(failed), Pred(tag:ops)], Pred(archived:all)]` | T0 `deploy`, T1 `failed` |
| `rollback of a failed deploy` | `And[And[Text × 5], Not(status:archived)]` | T0, the whole sentence |

## 4. Matching

For a record `r` (its current revision), a search text `T` and the mode that answers (section 7):

**R7 (c4.1).** `lex(T, r)` holds when every atom of `T` matches `r` by Browse's rule: a `Text` atom when all its words
are words of the record, a `Phrase` atom when its words stand side by side in one segment, and neither while the
record's creator or the author of its current revision does not allow indexing **[C `query/Evaluator.scala`;
`storage/postgres/PostgresSearch.scala`, `content`]**.

**R8 (c4.2, c4.3).** `sem(T, r)` holds when `r` is in the nearest set `N(T)` (section 5). A search text matches by
`lex` in lexical mode, by `sem` in semantic mode and by `lex OR sem` in hybrid mode. A negated atom is evaluated by
Browse's rule in every mode.

**R9 (c4.4).** Predicates, `AND`, `OR`, `NOT`, groups and the archive default keep their meaning in every mode.
Consequence, which a test pins: in lexical mode the selected records are those `search` selects for the same query
without the directive.

## 5. Nearest sets

**R10 (c5.1).** The *context* of a search text `T` is every subtree that is conjoined with `T` and holds no positive
text atom: of `T`'s own `And` node and of every `And` node above it, each child that is not on the path to `T` and
holds no positive text atom. It may hold negated atoms. Children of an `Or` are never taken. In the table of section 3:
T0 of row 1 has `{type:fact, NOT status:archived}`; both texts of row 2 `{NOT status:archived}`; T0 of row 3
`{NOT draft, NOT status:archived}`; both texts of row 4 `{archived:all}` (the `Or` and `deploy` hold positive atoms). A search
text can have no context (`deploy OR archived:all`): an empty context is satisfied by every record.

**R11 (c5.2).** `N(T)` is defined by this reading, which every store must follow (`bounds` is `FindBounds`, 11.1;
production: 100 nearest, pages of 100):

```text
offset = 0; kept = []; seen = {}
repeat
  page  = index.search(RetrievalQuery(Principals.one("authenticated"), embeddingText(T), Semantic, filters(T),
            includeArchived, offset, bounds.nearestPage, EpochSeconds.fromInstant(now)), Some(vector(T)))
  fresh = the hits of page whose record was not seen, in the page's order;  seen += fresh
  kept ++= those of fresh whose current revision satisfies every subtree of context(T)
  offset += page.hits.size
until kept.size >= bounds.nearestPerText or page.hits.size < bounds.nearestPage or offset >= page.total
N(T) = the first bounds.nearestPerText of kept; rank(r) = position in N(T), from 1; pending(T) = pending of the first page
```

`now` is given as `EpochSeconds`, as `HaystackRetrieval.search` builds it **[C `HaystackRetrieval.scala`]**. The index
orders a semantic page by the distance of a record's nearest chunk and then by its order of ids, finds a
record once, and counts in `total` the records among its candidates **[C `shared/retrieval-core/…/RetrievalUnit.scala`,
`RetrievalReads.search`, "Order"]**. A hit's id is the record's qualified key and its version is
`<revision>/<policy id>` **[C `retrieval/HaystackRetrieval.scala`, `ProjectionPolicy.project`]**. A hit whose id is no
qualified key, whose version is not `<revision>/<policy id>` with a revision from 1 to 2147483647, or whose revision
the store does not hold (its key names no current item, or the item's current revision is below the hit's: revisions
are contiguous, so no history is read) must fail the answer as `Fault("unavailable", "invalid published
projection identity")`, the text `Wire.retrieved` has **[C `http/Wire.scala`]**, on every store: an item and
its projection are committed together and nothing is removed, so a hit without its revision is a violated invariant,
and it is never dropped (the revision's check: ruled on 2026-12-05 after the review of H1a). The context is evaluated on the
record's current revision although the hit can be of an earlier, published one; negated atoms by Browse's rule.

**R12 (c5.4, confirmed with two additions).** `filters(T)` are the equality filters of the context members that are
themselves a `project:`, `type:`, `status:`, `importance:` or `human-attention:` predicate (the five attributes the
projection holds **[C `HaystackRetrieval.scala`]**), each once, in source order, at most `RetrievalUnit.MaxFilters`
(64); the index refuses more as `invalid` **[C `RetrievalUnit.scala`]**, and the context check covers the rest.
`includeArchived` is `Query.hasArchiveSelector` of the query. A record met twice is ignored the second time, whatever that later hit holds (the checks of R11 are made of a record's
first hit: the index finds a record once, so a later hit of it is no statement about the store; made exact on
2026-12-05 after the check of H1a's corrections): within
one state an exact scan cannot repeat one, an approximate one may (open point O3). A query whose context the filters
and the archive flag express fully costs one page a search text; any other at most `max(1, ceil(total / nearestPage))` pages for a total that does not change, 10 in
production.

**R13 (c5.3).** At most the index's semantic window, `CandidatePolicy.rankingLimit(Semantic)` = 1000 records, is
considered for one search text **[C `shared/retrieval-core/…/Retrieval.scala`]**: `total` never exceeds it, so the
reading never asks beyond it. Where more indexed records are in the filters' scope, `N(T)` is chosen among the 1000
nearest and can hold fewer than 100 although more would qualify. On PostgreSQL the window is exact while at most
20 000 published chunks are in the query's scope and approximate above (`SemanticScan.Adaptive`, **[C
`storage/postgres/PostgresStorage.scala`; `shared/retrieval-postgres/README.md`]**). `query.md` must say both; the
answer has no member for it.

**R14 (c5.5).** `pending` of the answer is the largest `pending(T)` of the query's search texts, and 0 when no nearest
set was read.

**R15.** One query vector is computed for each distinct embedding text, in the source order of first occurrence, one
call of `EmbeddingClient.query` after the other, through `QueryVector(embedding, Semantic, text)` **[C
`shared/model-http/…/QueryVector.scala`, `ModelHttp.scala`: one text a call, an admission queue that refuses when
full]**, before the unit of work opens.

**R16 (weight and cost of a page, c5.4).** A page carries each hit's chunk text, at most `retrieval.maxChunkBytes`
bytes a hit (8 192 by the modules' default **[C `nix/nixos/haystack.nix`]**). PostgreSQL and the in-memory index
bound nothing here. On ClickHouse one answer of the engine is bounded at 64 MiB and a control character travels as
six bytes **[C `shared/retrieval-clickhouse/README.md` "One answer is bounded"; `blabber/README.md` "a page of a
search"]**: a page of 100 hits fits whatever the text while `maxChunkBytes` is at most about 111 000 (64 MiB over 100
hits of six bytes a byte, less the other columns), and with the default of 8 192 is at most about 4.7 MiB **[I]**
(open point O4). A semantic statement of the ClickHouse index over 1 050 published records took about 100 ms **[C
that README, its measurements]**; a find on ClickHouse also reads every current item, as `search` does **[C
`haystack/server/README.md` "The exact search"]**. The cost of a find on PostgreSQL and on ClickHouse is to be
measured **[S H1b, H1c]**.

**R17 (c5.6).** When the mode that answers is semantic or hybrid, a query must have at most `MaxSemanticTexts` = 8
search texts and each embedding text at most `RetrievalUnit.MaxQueryLength` = 2048 UTF-16 units. Beyond either the
answer is `invalid-query`, decided before a model is called:

| | Text | Span |
|---|---|---|
| D5 | `a semantic or hybrid query has at most 8 search texts; use mode:lexical for more` | the first atom of the ninth search text |
| D6 | `a search text of a semantic or hybrid query has at most 2048 characters; use mode:lexical for a longer one` | from the first atom of that search text to its last |

One diagnostic is reported, as the parser reports one: D5 when the query has more than 8 search texts, else D6 for
the first search text, by number, that is too long (ruled on 2026-12-05 on a question of H1a).

In lexical mode, and for a query that falls back to lexical mode because the server offers no hybrid, neither applies.
A query text holds no U+0000 and no unpaired surrogate: the envelope decoder refuses both **[C `http/Wire.scala`,
`shared/lossless-json/…/LosslessJson.scala`]**, so the index's refusal of such a text cannot be reached.

## 6. Order, score, total, cursors

**R18 (c6.1).** The request carries a column order (`sort`: field and direction, validated as `search`'s by
`Search.validateSort`) and `preferRelevance`. The answer is in relevance order exactly when `preferRelevance` is set
and the query has at least one search text; otherwise in the column order. `relevanceOrdered` says which.

**R19 (c6.2, c6.3).** A contribution is `1 / (CandidatePolicy.reciprocalRankConstant + rank)` rounded half-even to
`Score.Scale` = 30 fractional digits, computed by the application as a decimal. `lex(T, r)` contributes the value of
rank 1 (1/61) in lexical and hybrid mode; membership in `N(T)` contributes the value of `rank(r)` in semantic and hybrid
mode. The score of a record is the exact sum over all search texts of the query. PostgreSQL receives the contributions
as bound `numeric` values and only adds them. Pinned values: rank 1 `0.016393442622950819672131147541`, rank 2
`0.016129032258064516129032258065`, rank 100 `0.006250000000000000000000000000`; words and rank 2 of one text
`0.032522474881015335801163405606`.

**R20 (c9.4).** In a relevance-ordered answer every record carries its score as text: the plain decimal with exactly 30
fractional digits (`0.000000000000000000000000000000` for a record that matched no search text). In a column-ordered
answer no record carries one.

**R21 (c6.4).** Relevance order: score descending; then modification time, newest first; then key ascending, project
and then item, each by its UTF-8 bytes (`Search.compareSearchText`).

**R22 (c6.5).** `total` is present exactly in a relevance-ordered answer: the number of records the query selects, at
the answer's state, whatever the page. A relevance page that begins after the last record is empty and carries it.

**R23 (c6.7).** Column order selects by section 4 and orders and pages as `search` does: the same sort fields, the
same tie-break by key **[C `query/Search.scala`, `compareSearchPositions`]**.

**R24 (c6.6, exact format).** A cursor is the unpadded base64url form of the UTF-8 bytes of a JSON array of strings:

```text
column     ["haystack-find-v1", fingerprint, mode, reason, "column",    project, item, value]
relevance  ["haystack-find-v1", fingerprint, mode, reason, "relevance", project, item, score, modifiedAt]
```

- `mode`: `lexical`, `semantic`, `hybrid`, or the empty string for a query without search text.
- `reason`: empty, or `not-configured` or `embedding-failed` (`UnavailableReason.id`) when the page was a defaulted
  lexical answer (R27).
- `project`, `item`: the key of the page's last record. `value`: its primary sort value as `Search.searchPosition`
  gives it. `score`: the text of R20. `modifiedAt`: `Instant.toString`.
- `fingerprint`: lower-case hexadecimal SHA-256 of the UTF-8 bytes of the JSON array
  `["haystack-find-v1", query, limit, sort.field, sort.direction, preferRelevance, kind, mode, reason]`, `limit` a
  number, `preferRelevance` `true` or `false`, strings quoted as `Search.fingerprint` quotes them.

**R25.** A cursor is `invalid-cursor` unless: it is non-empty, at most `Search.CursorMaxChars`, of the base64url
alphabet and canonical; it decodes to an array of that kind's length, of strings; the version is equal; `kind` is the
order the request gets by R18; `mode` and `reason` are possible for the query (R28); the fingerprint is equal; `project`
and `item` are valid key components; `value` passes the checks `Search.decodeCursor` makes for the sort field; `score`
matches `(0|[1-9][0-9]*)\.[0-9]{30}` (a score is not below 1 by construction: in lexical mode 62 search texts joined by
`OR` give a matching record 62 contributions of rank 1, `1.016393442622950819672131147542`: the sum of the rounded
contributions of R19, not 62/61 rounded once); `modifiedAt` is an instant as `Search.decodeCursor` accepts for `modified-at` (years 0001 to 9999; a record whose
time lies outside them cannot be continued past, in either order, as in `search`: its cursor is refused. The server's
clock sets these times; recorded after the review of H1a as an inherited limit, not changed). Every store keeps and
issues these times at the microsecond; a hand-made cursor whose time has further digits is compared as the store
compares times, on PostgreSQL after rounding to the microsecond, as in `search` (recorded after the review of H1b: R26
is a statement about cursors the server issued). So a cursor binds
the exact query text, the limit, the column order, the preference, the kind of order, the mode that answered and the
reason. `evidence` is not bound. A cursor of `search` is refused, and `search` refuses these. The cursor is checked
before a model is called or the store is read.

**R26.** A relevance page holds the records after the cursor's position in the order of R21; a column page those after
it in the column order. Pages are live views, as today: between two pages records and nearest sets can change, so a
record can be missed or met twice. The answer has a cursor exactly when records follow the page at its state (it is refused in the case R25 names).

## 7. Mode: default, fallback, refusal

Applies when the query has at least one search text. Without one no mode is used, no model is called, the answer's
`mode` is absent, `defaulted` is false, and a directive changes nothing (c7 preamble).

**R27 (c7.1, c7.2, c7.4).**

| Request | Server | Answer |
|---|---|---|
| directive `lexical` | | lexical; `defaulted` false |
| directive `semantic` or `hybrid` | offers it (`HaystackRetrieval.modes` **[C]**) and the vectors arrive | that mode; `defaulted` false |
| the same | does not offer it | 503 `unavailable`, `semantic retrieval is not configured; lexical-only capability` |
| the same | a query embedding fails | 503 `unavailable`, `query embedding failed` |
| no directive, no cursor | offers hybrid and the vectors arrive | hybrid; `defaulted` true |
| the same | does not offer hybrid | lexical; `defaulted` true; `fallbackReason` the not-configured message |
| the same | a query embedding fails | lexical; `defaulted` true; `fallbackReason` `query embedding failed` |

The two messages are `UnavailableReason.text` **[C `shared/retrieval-core/…/Retrieval.scala`]**; a refusal is raised as
`RetrievalError.unavailable(reason)`, which the routes answer as they answer `retrieve`'s **[C `http/Http.scala`,
`failure`]**. Never provider text. An explicit mode is never replaced. The three clients that apply the default rule
for `retrieve` keep doing it there.

**R28 (c7.3).** A request with a cursor is answered in the cursor's mode, or refused as an explicit mode is; never
substituted. For a query with search text the answer's `defaulted` is "the query has no directive", and its
`fallbackReason` is the fixed message of the cursor's reason, absent when the reason is empty.
For a query without search text the cursor's mode and reason must be empty, and a directive is not compared. For a
query with search text the cursor is `invalid-cursor` when its mode is empty; when the query has a directive of
another mode; when the query has no directive and the mode is `semantic`; when the reason is not empty although the
mode is not `lexical` or the query has a directive; or when the reason is empty although the mode is `lexical` and
the query has no directive.

**R29.** Order of the decisions: the envelope (limit, sort); the parse; the cursor (R25, R28). Then the mode is
resolved: a directive gives its mode; a cursor gives its mode; without either it is hybrid when the server offers it,
else lexical with the not-configured reason. Then the bounds of R17 when the resolved mode is semantic or hybrid. Then,
for a mode that came from a directive or a cursor, whether the server offers it. Then the vectors: a failure falls
back to lexical only for a defaulted hybrid without a cursor. Then the store. So nine search texts without a directive
on a lexical-only server are answered lexically with the reason.

## 8. One state, preferences

**R30 (c8.1).** On PostgreSQL and ClickHouse, nearest sets, selection, order, `total`, `pending` and evidence of one
answer must come from one state of the store: one unit of work that only reads, which holds the index's read view of
the same store. The in-memory store must give one state of the items and of the index's rows; an account's indexing
preference is read there at each use, so a preference that changes during a call can decide one part of the answer and
not another, as the in-memory index says of itself **[C `MemoryRetrieval.scala`]**. No lock is added across the index
and the accounts; that store is for tests only.

| Store | How | Read |
|---|---|---|
| In memory | `MemoryRetrieval.read(view => …)`, the item rows read inside it: commits run inside `index.unit` and both take the index rows' lock, so no commit is in progress | **[C `storage/ItemRepository.scala` `MemoryItemRepository.unit`; `shared/retrieval-core/…/MemoryRetrieval.scala` `read`, `Rows.exclusive`]** |
| PostgreSQL | one `database.transaction` whose first statement is `SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY`; the index through `PostgresRetrieval.reads(c)` on the same connection | the helper sets no isolation and, under its configured bounds, runs no statement inside the transaction before the callback **[C `shared/service-runtime/…/JdbcTransactionEngine.scala`, `run`, `limit`]**; `PostgresExport.open` does the same today **[C `storage/postgres/PostgresExport.scala`]**; the index's `search` takes no lock and its read-committed check is only in calls that write or hold a claim **[C `PostgresRetrieval.scala`, `lockedPreferenceEpoch`]** |
| ClickHouse | one `engine.read`; the index through `ClickHouseRetrieval.reads(view)`; the preferences through the same view | every read of a unit is of the state at the head it opened at **[C `storage/clickhouse/ClickHouseStorage.scala`, `ClickHouseItemRepository.scala` `search`; `shared/retrieval-clickhouse/…/ClickHouseRetrieval.scala` `reads`]** |

Nothing is checked again at delivery (ruled on 2026-12-05; it supersedes the plan's sentence in §4.3). `retrieve` asks
the index about each hit once more in a second unit of work **[C `HaystackRetrieval.scala`, `search`]**. Here that
would be a later state than the answer's, and on ClickHouse it costs about 27 ms a hit **[C `haystack/server/README.md`
"Measured through the routes"]**. The index applies scope and preferences in the statement that ranks, at the answer's
state.

**R31 (c8.2, as ruled on 2026-12-05).** By words, the record's creator and the author of its current revision decide
(R7). By meaning, the index's rule decides, unchanged: a record is found through its publication while the creator and
the author of the revision that publication was built from allow indexing, as `retrieve` today **[C
`RetrievalUnit.scala` "Account-controlled indexing"; `docs/indexing-preferences.md`]**. So a record whose current
author disallows can still be in a nearest set through an earlier revision, and its `Meaning` entry shows that
revision. Attribute terms are never bound to a preference. No new mechanism.

## 9. Evidence

Requested by the request's `evidence`; computed for the records of the page only. Without it `evidence` is empty and
`description` absent.

**R32 (c9.1, as ruled on 2026-12-05: as written).** A record has at most two entries, in this order:
- `Words`, when the mode is lexical or hybrid and `lex(T, r)` holds for some search text: for the first such `T` in
  source order.
- `Meaning`, when the mode is semantic or hybrid and `r` is in some `N(T)`: for the first such `T`.

**R33 (`Words`).** The record's *segments* are, in this order: the title, the description, each tag, each string value
of `fields` in the order of the stored text **[C `query/Text.scala`, `corpusSegments`; `DocumentCodec.decodeStored`]**.
The entry is for the segment whose words (`Text.extractWords`) include the most distinct words of `T`'s atoms, the
first such in that order. It names `field` and `pointer` as the projection names a chunk: `title` `/title`,
`description` `/description`, `tags` `/tags/<index>`, `fields` with the RFC 6901 pointer under `fields` (empty when
`fields` itself is the string) **[C `HaystackRetrieval.scala`]**. `revision` is the current revision. One tag is one
segment: an entry for tags shows the one tag.

**R34 (excerpt and marks, c9.2).** A *run* is a longest run of letters, digits and marks (`[\p{L}\p{N}\p{M}]+`) of the
segment's string as stored. A run is *marked* when `Text.extractWords(run)` includes a word of `T`'s atoms. Let `m` be
the start of the first marked run, 0 when none is marked (a word can match through a compatibility symbol that is no
run). The excerpt starts at `max(0, m - Evidence.Lead)` with `Lead` = 60, one unit later when that splits a surrogate
pair, and has at most `Evidence.Chars` = 240 UTF-16 units, one fewer when its end would split a pair. `cutBefore` says
that the string begins before the excerpt, `cutAfter` that it goes on after it. `marks` are the parts of the marked
runs inside the excerpt, as half-open UTF-16 ranges of the excerpt, ascending.

**R35 (`Meaning`).** The entry is the chunk of the hit that put `r` into `N(T)`: `field` and `pointer` of the chunk's
provenance (the empty string for a missing pointer), `revision` the revision in the hit's version, `excerpt` the first
240 units of the chunk's text cut as in R34, `cutBefore` whether the chunk begins after its string's start (provenance
`start` above 0), `cutAfter` whether the chunk's text goes on after the excerpt, no marks.

**R36 (c9.3).** With `evidence` every record carries `description`: the first 240 units of its description, cut as in
R34, and `cut`, whether the description goes on.

## 10. Wire model

**R37.** The model stays `haystack.api` 1.0.0, changed in place. This text is added to
`haystack/models/current.baboon` after `RetrievalCapabilities`; no existing line changes, so no existing type's bytes
change (c10):

```text
// Unified search of the dashboard (POST /api/v1/find). Mark offsets are UTF-16 code units of `excerpt`.
data FindMark { start: i32 end: i32 }
enum FindEvidenceKind { Words Meaning }
data FindEvidence { kind: FindEvidenceKind field: str pointer: str revision: i32 excerpt: str cutBefore: bit cutAfter: bit marks: lst[FindMark] }
data FindDescription { text: str cut: bit }
// `score`: decimal text, present in a relevance-ordered answer. `description`: present when evidence was requested.
data FindRecord { summary: Summary score: opt[str] description: opt[FindDescription] evidence: lst[FindEvidence] }
root data FindRequest { query: str limit: i32 cursor: opt[str] sort: SearchSort preferRelevance: bit evidence: bit }
// `mode`: absent for a query without search text. `fallbackReason`: the fixed message of a defaulted lexical answer.
// `total`: present in a relevance-ordered answer. `nearestPerText`: present when nearest sets were read.
root data FindResult { records: lst[FindRecord] cursor: opt[str] mode: opt[RetrievalMode] defaulted: bit fallbackReason: opt[str] relevanceOrdered: bit total: opt[i64] nearestPerText: opt[i32] pending: i64 }
```

`Summary`, `SearchSort` and `RetrievalMode` are the existing types. Generated code is refreshed by
`nix develop .#chronicle --command haystack/scripts/generate.sh`: the shell sets `BABOON` to the pinned 0.0.200
executable and the script checks its hash **[C `haystack/scripts/generate.sh`, `flake.nix`]**. Both trees
(`haystack/generated/scala`, `haystack/generated/typescript`) are committed as the compiler emits them, with
`haystack/models/lock.json`, whose `sigId` of 1.0.0 changes with the model, as in commit `f518229f7`. Whether the
compiler rewrites the lock's entry or refuses until it is removed was not established by reading **[S H1a]**.

**R38 (route).** `POST /api/v1/find`, `FindRequest` to `FindResult`, authenticated and admitted as `search` (bearer or
session cookie, the identity checked again before delivery, `authed` **[C `http/Http.scala`]**). The access log's
`route` label is `find`, the analysis route's (R5) `find-analyze`: both are added to the set of labels in
`Http.routes`, without which a row says `unknown`.

| Status | `code` | When |
|---|---|---|
| 200 | | `FindResult` |
| 400 | `invalid-query` | D1 to D3, D5 to D7 and every diagnostic of the language, with spans |
| 400 | `invalid-cursor` | R25, R28 |
| 400 | `bad-envelope` | a body that is no `FindRequest`; `limit` outside 1 to 100; an invalid `sort`; a query parameter; another content type |
| 400, 401, 403, 429, 413 | as every route | `version-mismatch`; credentials; origin; rate limit; a body beyond the envelope |
| as for `search` | the store's code | a typed failure of the store, answered by the routes' shared mapping exactly as for `search` (`Http.failure`, `Http.storeFailure` **[C `http/Http.scala`]**; for example a read the store refuses as too large is 413 `too-large`); never the store's text |
| 503 | `unavailable` | the two fixed messages of R27; a failure without a class and every other failure, message `unavailable` |

Two statements made exact on 2026-12-05 after the review of H1a's routes. The store's failures are answered as
`search` answers them (c10), not all as 503. And `limit` is judged as the request's codec reads it: the pinned
generator's codec narrows a JSON integer beyond 32 bits in an `i32` member before the service sees it
(`BaboonJsonCodec.decodeInt` **[C `shared/baboon-runtime/src/main/scala/BaboonCodecs.scala`]**, whose bytes a check
pins to the generator's **[C `shared/baboon-runtime/README.md`]**), so `"limit":4294967297` is read as 1, as in
`search` and `retrieve`. An inherited limit of the codec, not changed here.

**R39 (members).** `records` in the answer's order, at most `limit`. `mode`, `defaulted`, `fallbackReason` by section 7.
`nearestPerText` is `FindBounds.nearestPerText` exactly when the mode is semantic or hybrid. `pending` by R14, `total` by
R22, `score` by R20, `description` and `evidence` by section 9. Baboon's JSON has `i64` as a decimal string, an absent
optional as `null`, an enum as its name **[C `haystack/generated/scala/haystack/api/RetrieveResult.scala`,
`RetrievalMode.scala`]**; for `opt[i64]` a string or `null` **[I]**.

A hybrid answer with evidence (`type:fact rollback of a failed deploy`; words and rank 1):

```json
{"records":[{"summary":{"key":"ponygirls:fact-staging-deploy-rollback","project":"ponygirls","item":"fact-staging-deploy-rollback","revision":4,"title":"Staging deploys: how to roll back","docType":"fact","status":"actual","importance":"high","humanAttention":"cleared","tags":["deploy","runbook","staging"],"modifiedAt":"2026-12-02T15:48:31Z","modifiedBy":"pavel-agent"},"score":"0.032786885245901639344262295082","description":{"text":"Steps for the rollback of a failed deploy on the staging host.","cut":false},"evidence":[{"kind":"Words","field":"description","pointer":"/description","revision":4,"excerpt":"Steps for the rollback of a failed deploy on the staging host.","cutBefore":false,"cutAfter":false,"marks":[{"start":14,"end":22},{"start":23,"end":25},{"start":26,"end":27},{"start":28,"end":34},{"start":35,"end":41}]},{"kind":"Meaning","field":"title","pointer":"/title","revision":4,"excerpt":"Staging deploys: how to roll back","cutBefore":false,"cutAfter":false,"marks":[]}]}],"cursor":null,"mode":"Hybrid","defaulted":true,"fallbackReason":null,"relevanceOrdered":true,"total":"1","nearestPerText":100,"pending":"0"}
```

A refusal (`mode:semantic rollback` on a server without an embedding endpoint), HTTP 503:

```json
{"code":"unavailable","message":"semantic retrieval is not configured; lexical-only capability","spans":[],"currentRevision":null}
```

## 11. Server design

### 11.1 The pure kernel, package `haystack.query`

New files beside the existing ones. `Parser.scala` gains the unified entry point (R1 to R3) and keeps `parseQuery`'s
behaviour for every input (R4); `Search.analyze`, `complete`, `completeChoices` and `Builtins` are not edited (R5). Members of
`Search` and `PostgresSearch` that the kernel reuses (`Search.summary`, `quote`, the position checks of
`decodeCursor`; `PostgresSearch.node`, `Context`, `primary`) are widened from `private` or extracted without a change
of behaviour; `PostgresSearch.compile` keeps its signature and its statement, which `PostgresQueryResourceTest` pins
**[C]**. `RetrievalMode`, `RetrievalReads`, `RetrievalHit`, `AttributeFilter` are those of `ponygirls.retrieval`.

```scala
final case class ModeDirective(mode: RetrievalMode, span: Span)
final case class ParsedQuery(expression: Option[AstNode], directive: Option[ModeDirective])
// Parser.parseUnified(query: String): ParsedQuery     the unified language (R1 to R3)
// Parser.parseQuery(query: String): Option[AstNode]   the language of search, unchanged for every input (R4)

sealed trait FindNode   // And(children: Vector[FindNode]) | Or(children: Vector[FindNode]) | Pred(pred: Predicate)
                        // | Not(child: AstNode): Browse's meaning in every mode | Matches(text: Int): a search text's number
final case class SearchText(number: Int, atoms: Vector[AstNode], embeddingText: String, context: Vector[AstNode], span: Span)
final case class FindPlan(tree: FindNode, texts: Vector[SearchText], includeArchived: Boolean)
object FindPlan {
  def of(query: String, parsed: ParsedQuery): FindPlan          // archive default, R6, R10
  def filters(text: SearchText): Vector[AttributeFilter]        // R12
  def requireSemanticBounds(plan: FindPlan): Unit               // R17: InvalidQuery with D5 or D6
}
final case class FindBounds(nearestPerText: Int, nearestPage: Int)
object FindBounds { val Production: FindBounds = FindBounds(100, 100); val MaxSemanticTexts = 8 }
object Score {
  val Scale = 30; val LexicalRank = 1
  def contribution(rank: Int): BigDecimal; def text(score: BigDecimal): String   // R19, R20
}
sealed trait FindOrder                       // Relevance | Column(sort: SearchSort)
sealed trait FindPosition                    // Column(position: SearchPosition) | Relevance(score, modifiedAt, project, item)
final case class NearestMember(key: ItemKey, rank: Int, revision: Long, hit: RetrievalHit)
final case class NearestSet(members: Vector[NearestMember], pending: Long)
object Nearest {
  val Audience = "authenticated"
  def read(index: RetrievalReads, text: SearchText, vector: List[Double], includeArchived: Boolean, now: Instant,
    bounds: FindBounds, verdicts: Vector[PublishedRevision] => Vector[ContextVerdict]): NearestSet      // R11 to R13
  // final case class PublishedRevision(key: ItemKey, revision: Long): the record and the revision a hit was built from.
  // enum ContextVerdict { Passes, Fails, Absent }: one verdict for each entry, in the entries' order. Absent: the store
  // holds no current item of that key whose current revision is at least that revision; `read` fails the answer on the
  // first one as on a malformed identity (R11). Passes, Fails: the context on the item's current revision.
  // A callback that answers another number of verdicts than entries is refused with IllegalArgumentException.
}
final case class FindInput(plan: FindPlan, mode: Option[RetrievalMode], vectors: Map[Int, List[Double]], order: FindOrder,
  after: Option[FindPosition], limit: Int, evidence: Boolean, now: Instant, bounds: FindBounds)
// EvidenceKind, Mark, Evidence, DescriptionStart: the members of FindEvidenceKind, FindMark, FindEvidence and
// FindDescription of R37, with `revision: Long`
object Evidence {
  val Chars = 240; val Lead = 60
  def words(document: ItemDocument, revision: Long, text: SearchText): Evidence               // R33, R34
  def meaning(member: NearestMember): Evidence                                               // R35
  def description(description: String): DescriptionStart                                     // R36
}
final case class FindRow(summary: SearchSummary, score: Option[BigDecimal], description: Option[DescriptionStart],
  evidence: Vector[Evidence])
final case class FindPage(rows: Vector[FindRow], more: Boolean, total: Option[Long], pending: Long)
object FindCursor {
  val Version = "haystack-find-v1"                                                           // R24, R25
  def encode(…): String; def decode(…): …   // inputs: query, limit, sort, preferRelevance, kind, mode, reason, position
}
object FindKernel {   // one answer over all current items of one state: memory and ClickHouse
  def answer(items: Vector[StoredItem], input: FindInput, index: Option[RetrievalReads], indexable: StoredItem => Boolean): FindPage
}
```

`FindPlan.of` builds the tree of section 3: in each `And` the positive text atoms become one `Matches` at the place
of the first; everything under a `Not` stays an `AstNode` for `Evaluator.evaluate`. `FindKernel.answer` reads the
nearest sets (`Nearest.read`, `verdicts` by `Evaluator.evaluate` over the context: for each key, in order, `Absent` when no
current item has it, else `Passes` or `Fails` by its current revision; an `Absent` fails the answer, R11), selects by section 4, orders by
section 6, cuts `limit` rows after `after` with one row of lookahead for `more`, and builds scores and evidence. Exact
names of the cursor codec's arguments are H1a's; the format is R24.

**R40 (invariants of an input).** `limit` is 1 to 100; `mode` is present exactly when the plan has search texts;
`vectors` holds a vector for every search text exactly when the mode is semantic or hybrid; `after` is of the kind of
`order`; a relevance order needs a search text. The kernel refuses anything else with `IllegalArgumentException`
(a broken invariant of the service; the routes answer it 503), never by answering something.

### 11.2 The port

`ItemRepository` gains one abstract member. The three test implementations of the port (`FailingItems`, the counted
storage of `TestSupport`, the delayed repository of `auth/HttpAuthorityLifetimeTest`) gain a delegating member each; no existing case changes.

```scala
  /** One page of the unified search (`docs/drafts/20261204-2350-haystack-find-spec.md`), read in one unit of work that
    * only reads: the nearest sets of the input's search texts from the index of this store, the selection, the order,
    * `total`, `pending` and the evidence are all of one state between two commits (the in-memory repository: of one
    * state of the items and of the index's rows; an account's indexing preference is read at each use, and the
    * free-text atoms ask each account once a call). `input` is the service's plan of a
    * valid request; one that breaks its invariants is refused, never answered. A search text matches by its words,
    * which follow the accounts' indexing preferences as `search`'s free-text atoms do, by membership in its nearest
    * set, which follows the index's own rule for a publication, or by either, as `input.mode` says; no other
    * predicate depends on a preference. Rows are in relevance order (score, then newest, then key by UTF-8 bytes) or
    * in the column order of `search`; `more` says whether rows follow the page at that state. An input with vectors on
    * a repository that projects into no index, or whose index has no profile, fails
    * `RetrievalError.unavailable(NotConfigured)`. Every other failure is the store's own, as for `search`. */
  def find(input: haystack.query.FindInput): IO[haystack.query.FindPage]
```

### 11.3 The adapters

**In memory** (`MemoryItemRepository`, `storage/ItemRepository.scala`). With a projection:
`IO.blocking(index.read(view => FindKernel.answer(latest(rows.state), input, Some(view), indexable)))`, `indexable` as
its `search` builds it (each account asked once a call). Without one: the kernel with no index.

**ClickHouse** (`ClickHouseItemRepository`). `engine.read { view => FindKernel.answer(everything(view), input,
projection.map(_.index.reads(view)), indexable) }`, `indexable` from `ClickHouseAccounts.preference(view, …)` as its
`search` **[C]**. Its cost is `search`'s plus one statement of the index for each page of each search text.

**PostgreSQL** (`PostgresItemRepository.find`; new object `PostgresFind` beside `PostgresSearch`). One transaction as
R30; `PostgresFind` must refuse a connection that is not in a repeatable-read transaction, as
`chronicle/…/ReindexCohort.scala` does **[C]** (that the driver reports a level set by a statement is for H1b to
see, **[S H1b]**). Its statements, all with bound values only:

1. For each search text, when the mode needs nearest sets: `Nearest.read` over `index.reads(c)`. `verdicts` is one
   statement a page:
   `SELECT h.ord, (i.project_id IS NOT NULL AND <the item's current revision> >= h.revision) AS present, <context> AS
   passes FROM unnest(?::text[], ?::text[], ?::bigint[]) WITH ORDINALITY AS h(project_id, item_id, revision, ord)
   LEFT JOIN items i ON i.project_id = h.project_id AND i.item_id =
   h.item_id LEFT JOIN item_search s ON s.project_id = i.project_id AND s.item_id = i.item_id ORDER BY h.ord`.
   It keeps every hit: one that is not `present` fails the answer (R11), and `passes` is read of a present one only.
   `<context>` is compiled by `PostgresSearch.node` from `And(context)` and is `TRUE` for an empty context: `node`
   gives `()` for an empty `And` **[C `PostgresSearch.scala`]** and is not changed.
2. The page. Each search text `k` gives a term `lex_k` (its atoms compiled by `PostgresSearch.node`, joined by `AND`)
   and, with nearest sets, a join
   `LEFT JOIN unnest(?::text[], ?::text[], ?::text[]) AS n_k(project_id, item_id, contribution) ON n_k.project_id =
   i.project_id AND n_k.item_id = i.item_id` over `N(T_k)`. `Matches(k)` compiles to `lex_k`, to
   `n_k.project_id IS NOT NULL`, or to their `OR`; every other node as `PostgresSearch.node` compiles it.

```sql
-- relevance order
WITH selected AS MATERIALIZED (
  SELECT i.project_id, i.item_id, i.modified_at, <lex_k AS lex_k …>, <n_k.project_id IS NOT NULL AS near_k …>,
         <(CASE WHEN lex_k THEN ?::numeric ELSE 0::numeric END) + COALESCE(n_k.contribution::numeric, 0) + …> AS score
  FROM items i LEFT JOIN item_search s USING (project_id, item_id) <joins n_k> WHERE <tree>)
SELECT counted.total, page.*, <summary columns of i>, <left(i.document->>'description', 241) when evidence>
FROM (SELECT count(*) AS total FROM selected) counted
LEFT JOIN LATERAL (SELECT * FROM selected WHERE <after> ORDER BY score DESC, modified_at DESC,
    project_id COLLATE "C", item_id COLLATE "C" LIMIT ?) page ON true
LEFT JOIN items i ON i.project_id = page.project_id AND i.item_id = page.item_id
ORDER BY page.score DESC, page.modified_at DESC, page.project_id COLLATE "C", page.item_id COLLATE "C"
-- <after>, for a cursor (score s, time t, key p, i):
--   score < s OR (score = s AND modified_at < t)
--   OR (score = s AND modified_at = t AND (project_id COLLATE "C", item_id COLLATE "C") > (p, i))
```

   The limit is `limit + 1`. `total` is read from the first row, which exists also for an empty page; the records are the rows whose page key
   (`page.project_id`) is not null. A relevance page that begins after the last record is empty and carries the total. The score is
   read as a decimal and written by `Score.text`, not taken as PostgreSQL's text. In the template `lex_k` and `near_k`
   stand for their expressions where a select list cannot name its own columns. In lexical mode there are no joins
   and no `near_k`; in semantic mode no `lex_k`. The column order is `PostgresSearch`'s statement with `<tree>` for its
   filter, the joins, the `lex_k` and `near_k` columns and the description column; it has no `selected` and no total.
3. With evidence, for the page's records that get a `Words` entry: one statement that reads `document_text` of those
   keys; the entry is computed by `Evidence.words` from `DocumentCodec.decodeStored`. A page without such a record
   reads no document, as `search` reads none. `Meaning` entries come from the hits kept in step 1.

The shape, the plans and the cost are to be confirmed against PostgreSQL 18 **[S H1b]**; the rules of sections 4 to 9
bind, the statement text does not.

### 11.4 The service and the route

`haystack.application.FindService(find: FindInput => IO[FindPage], modes: List[RetrievalMode], embedding:
Option[EmbeddingClient], bounds: FindBounds, clock: IO[Instant])` with one method that takes the request's members and
returns the answer's (the mode, `defaulted`, the reason, `relevanceOrdered`, the page, the next cursor). It makes the
decisions of R29 in that order, embeds by R15, calls `find`, and encodes the cursor from the page's last row when
`more`. `ItemService` gains `def find(input: FindInput): IO[FindPage] = repo.find(input)`. `Http` keeps its constructor
(the suites that build it stay as they are) and composes the service from its `service` and `retrieval` with
`FindBounds.Production` and `IO.realTimeInstant`; `Wire` gains the mapping to `api.FindResult`. The analysis route of R5
answers the diagnostics of `Parser.parseUnified` as `AnalyzeResult`, by `authedBodyPure`. `Mcp` does not change.

Named constants: `FindBounds.Production`, `FindBounds.MaxSemanticTexts`, `Score.Scale`, `Score.LexicalRank`,
`Evidence.Chars`, `Evidence.Lead`, `FindCursor.Version`, `Nearest.Audience`, the texts D1 to D3 and D7 (in `Parser`), D5 and D6 (in
`FindPlan`), `FindService.MaxLimit` = 100; from the shared library `RetrievalUnit.MaxQueryLength`,
`RetrievalUnit.MaxFilters`, `CandidatePolicy.reciprocalRankConstant`; from `Search` `CursorMaxChars`.

## 12. What does not change

| Unchanged | Pinned by (existing, not edited) |
|---|---|
| `search`: grammar, results, order, cursors, on three stores | `query/QueryTest`, `query/SearchTest`, `query/TimestampSubsetTest`, `storage/SearchRepositoryContractTest`, `storage/ReviewedQueryContract`, `storage/PostgresSemanticsTest`, `storage/PostgresQueryResourceTest`, `storage/ClickHouseItemsTest` |
| `retrieve`, `capabilities`, the 503 reasons, the MCP tools and their default rule | `http/RetrievalSurfaceContract`, `storage/RetrievalCorpusContract`, `storage/IndexingPreferencesContract` |
| The routes through the executable, the four MCP tools | `server/tests-current/http.test.mjs`, `mcp-live.test.mjs`, `runtime-model.test.mjs` |
| `analyze` and `complete`: every answer | `auth/QueryRequestHttpContract`, `query/SearchTest`, `storage/ReviewedQueryContract`; for `mode:` the new case L3 |
| The CLI | `haystack/cli/tests/*` |
| The index, its port and its adapters | the suites of `shared/retrieval-*`, `shared/model-http` |

Nothing of the existing operations changes (second ruling of 2026-12-05). New and visible are the two routes, `find`
and `find-analyze`. The existing wire types keep their bytes; a client built before this change does not know the new types and
needs none of them.

## 13. Documents to change

| Document | What becomes false or is missing | Part |
|---|---|---|
| `haystack/docs/query.md` | §1 has no directive. "Completion, clear, and typing edit the draft" stays true. §5 "No stemming/fuzzy/vector" and §6 "no total counts; no ranking" hold for `search` only. Missing: search texts, modes, nearest sets with the window and the approximate scan, scores, relevance cursors, evidence | H1d |
| `haystack/docs/api.md` | the route table lacks `find` and `find-analyze`; "Content retrieval is distinct from exact browse" needs the third operation; the list of handlers checked again before delivery lacks `find`; "Client default rule (MCP `retrieve`, CLI `retrieve`, dashboard)": the dashboard no longer applies it once H2 lands | H1d; that last sentence H2 |
| `haystack/docs/decisions.md` | #10 "Exact Boolean metadata browsing remains provider-free": true for `search` and for a query without search text; a text query of the dashboard calls the model by default | H1d |
| `haystack/server/README.md` | "Retrieval policy": two operations become three; the ports table (`items`); the list of contract suites; "Storage on ClickHouse": the cost of a find | H1d; "Storage on ClickHouse" H1c |
| `haystack/docs/browsing.md` | all of "Search (ranked retrieval)": the engine, "the Browse query language does not apply", the route `#/search?q=&mode=&project=&archived=`, the three controls, the client's default rule, counts by candidate window; "Select a column heading to sort" lacks relevance order; "Live notifications reload the current search" (R42) | H2 |
| `haystack/web/tests-browser/README.md` | the description of `retrieve.mjs` | H2 |

`haystack/cli/README.md`, `nix/hm/haystack/context.md` and the `haystack` skills do not change: the CLI and MCP do not.

## 14. The dashboard (H2)

H2 uses `find` for Browse, the four presets and Search, and `find-analyze` (R5) before it applies a changed query, with
the generated TypeScript codecs. It needs
nothing of the server beyond sections 2, 6, 7, 9 and 10.

**R41 (what it sends).** Every request: `query` the applied text exactly, `limit` as today (20 a page; a reload of a
loaded chain in pages of up to 100; a cursor binds the limit of its chain), `sort` the route's column
(default `modified-at` `desc`), `preferRelevance`, `evidence` true, `cursor` null or the last answer's. A changed query is first sent to `find-analyze`
where it is sent to `analyze` today, so that an invalid one is not applied **[C `haystack/web/src/Browse.tsx`]**.

| Interaction | Request | What the answer gives |
|---|---|---|
| Apply a query (list or cards) | a changed query first to `find-analyze`, and only a valid one is applied; then the first page; list: the route's `sort` and `preferRelevance` (default true); cards: `preferRelevance` true, `sort` `modified-at` `desc` | `mode` absent: no mode line, no order control ("No search text: ordered by Modified, newest first" in cards). Else the mode line from `mode`, `defaulted`, `nearestPerText`; the notice from `fallbackReason` (`Hybrid search is not available on this server: <reason>; showing lexical results`); the pending notice when `pending` is above 0; the counter from `total` and the loaded rows when `relevanceOrdered`, else from the loaded rows and whether a cursor came |
| Next page | the same request with `cursor` | appended; duplicates by key are merged, as today |
| "Result order": Relevance | first page, `preferRelevance` true | shown only when `mode` is present |
| "Result order": Modified | first page, `preferRelevance` false, `sort` `modified-at` `desc` | |
| A column heading | first page, `preferRelevance` false, `sort` that column (again: the other direction) | |
| List or Cards | the other route with the applied query: its first page, or the answer that view still holds for exactly that query (as after Back) | the same query, the same operation |
| 503 with one of the two fixed messages, the query has a directive | nothing is sent | the refusal names the directive's mode and the message; loaded rows stay. "Search lexically instead" applies the query with the directive's value replaced by `lexical` |
| The same on a next page of a query without directive | nothing is sent | the refusal is shown under the loaded rows with its message and "Search again", which asks for the first page without a cursor (the server then answers lexically with the reason, or in hybrid mode again). A page of another ranking is never appended, and nothing restarts by itself (ruled on 2026-12-05 in place of an automatic restart, which could repeat for as long as an embedding endpoint fails intermittently) |
| Any other 503, 502, 504 | | an outage, as today |
| `invalid-query` | | the spans as diagnostics on the applied text; nothing is shown as its result |

**R42 (ruled on 2026-12-05).** A relevance-ordered answer, list or cards, is not reloaded automatically on a live
change: the change is announced and the reader applies it. A column-ordered list behaves as today **[C
`haystack/web/src/Browse.tsx`: an untouched first page reloads in place]**. An automatic reload of a hybrid query would
call the embedding endpoint at every change of any record and reorder the list under the reader.
What is announced (ruled on 2026-12-05 on a question of H2; the rule as H2 built it): a change of a record; and a
resynchronisation of the live connection when the connection was not live at some time since the previous
resynchronisation, because changes can then have been missed (also for an answer that was read while the connection
was down). The first resynchronisation after the page's load announces nothing, as for the lists today; a
replacement of a connection that stayed live announces nothing (in Chromium one follows a change of the network
estimate, in a headless run about 0.7 s after every load); a search that failed announces nothing. A view that holds no
answer because its request failed asks again on a change of a record and on a resynchronisation, as the lists do
today, whatever its query; a retained answer compares the count of the events that qualify, not of all
resynchronisations; an announcement raised while a first page was pending goes when that page fails.

**R43 (editing the query).** In every query the unified language accepts, the directive is exactly the one top-level
term that matches `mode:(lexical|semantic|hybrid)` without case, and no such term is anything else. Terms are
separated by white space outside strings, parentheses and brackets, as `topLevelTerms` reads them **[C
`haystack/web/src/query-edit.ts`]**. (Amended by the sweep of 2026-12-05, plan §13: the edits now read a query's
terms from a port of the server's lexer, `tokensOf` and `termsOf` in the same file, so an operator and a
parenthesised group are terms of their own also where no white space separates them, a name without a value
takes the next word or string, and a minus begins a term. What is taken for the directive is as this rule says.)
R1 (white space on both sides, D7) and R2 (never an attribute's value) make it
so, and the dashboard needs no second parser. One qualification from the code: `topLevelTerms` separates at every
character of ECMAScript's `\s`, the lexer at space, tab, line feed and carriage return only **[C `Parser.scala`,
`Lexer.lex`]**, so the scan for the directive must separate at those four, or `tag:x<U+00A0>mode:lexical`, one tag
value to the server, would read as a directive. The table below pins the equivalence on both sides: case L5 of the
server's language suite and case J1 of the dashboard's Node suite each hold a copy of it and say so, because no file
is in the sources of both checks **[C `nix/pkg/haystack/web.nix`]**. An edit never moves or removes the directive and never changes other text of the
query for its sake (ruled on 2026-12-05 after the review of H2, in place of an earlier rule that moved it outside
parentheses): a query the language accepts that holds a directive has no top-level `OR` (R1), so an edit that conjoins
a term to a query in which the scan finds a directive appends the term after the query, separated by one space, and
puts nothing into parentheses. A draft that holds a directive and a top-level `OR` is refused with D2 before and after
such an edit. For a query without a directive the edits are as they were. The `mode:` inserter, when the draft holds a
directive, inserts nothing and selects that directive's value. "Search lexically instead" replaces the value of the
directive's term in place. Completion of the
directive is the dashboard's own (second ruling of 2026-12-05), since `complete` does not know it: for a token being
completed that is a non-empty beginning of `mode:`, without case, the dashboard adds `mode:` to the server's
suggestions; for a token that begins with `mode:` it offers `mode:hybrid`, `mode:lexical` and `mode:semantic` with its
own descriptions (mockup 3) and does not ask the server. The inserter row offers `mode:` for an empty token.

| Query | Unified language | The directive's term |
|---|---|---|
| `mode:lexical deploy`; `deploy MODE:Hybrid`; `(type:fact OR type:decision) deploy mode:semantic` | valid: lexical; hybrid; semantic | `mode:lexical`; `MODE:Hybrid`; `mode:semantic` |
| `deploy mode:fast`; `mode: lexical deploy`; `mode:"lexical" deploy` | D1 | not accepted |
| `(deploy mode:lexical)`; `NOT mode:lexical deploy`; `-mode:lexical deploy`; `type:fact OR mode:lexical deploy`; `mode:lexical a OR b` | D2, span the `mode:` token | not accepted |
| `mode:semantic(deploy)`; `(a)mode:lexical`; `"x"mode:lexical` | D7 | not accepted |
| `mode:lexical deploy mode:hybrid` | D3, span the second | not accepted |
| `"mode:lexical" deploy`; `mode deploy` | valid: text, no directive | none |
| `tag:"mode:lexical"`; `tag:mode:lexical`; `tag:x<U+00A0>mode:lexical` | valid: a tag's value, no directive | none |
| `tag: mode:lexical` | `missing value for 'tag:'`; in `search` the tag's value | not accepted |
| `field["/x"] = mode:lexical` | `expected a JSON scalar literal` | not accepted |

**R44 (routes).** A list route holds the query, the column and direction, and the relevance preference; the Search
route holds the query. Reload and Back restore them. Old links `#/search?q=&mode=&project=&archived=` migrate once into
a visible query: `mode=<m>` becomes the term `mode:<m>`, `project=<p>` the term `project:<p>` (quoted as `filterTerm`
quotes), `archived=true` the term `archived:all`, conjoined with the whole old text in parentheses and the directive
outside. A link that the local structural gate cannot compose runs nothing and says so, as old Browse links do. The old
text was web-search syntax: a text the unified language reads otherwise or refuses is shown as migrated and gets the
server's diagnostics; it is never run in another meaning silently (open point O8): a migrated link whose old text was
not empty shows a notice that the link was made for the earlier Search and that its text is now read as a query.

**R45 (drawing evidence, ruled on 2026-12-05).** A row draws the first entry of `evidence`; a card draws one line for
each entry and, when there is none, `description`. So the mockups' cards with two `Words` lines and the line that joins
all tags (page 2 row 4; page 6 cards 2 and 4) are not built: a tag entry is the one tag. `cutBefore`, `cutAfter` and
`cut` draw the ellipsis; `marks` are ranges of `excerpt`. A `Meaning` entry whose `revision` differs from the summary's
says so ("revision 3 · the current revision is 4"). The score is drawn from the text of R20, shortened.

## 15. Unit plan

| Part | Content | Owns | Starts from | Hands on |
|---|---|---|---|---|
| H1a | The model and generated code; the kernel (11.1) with its pure suites; the port member with its Scaladoc and the three test implementations of the port; the in-memory adapter; the abstract store suite and the HTTP suite with their Memory legs; the service, the two routes (`find`, `find-analyze`), their labels; in the PostgreSQL and ClickHouse adapters a `find` that fails `Fault("unavailable", "find is not built on this store")` | `haystack/models/`, `haystack/generated/`, `haystack/server/src/main/scala/haystack/{query,application,http}/`, `storage/ItemRepository.scala`, one member in each of the two other adapters, the new test files, `FailingStorage.scala`, `TestSupport.scala`, one line of `auth/HttpAuthorityLifetimeTest.scala` | this document | the interface commit |
| H1b | `PostgresFind`, `PostgresItemRepository.find`; the Postgres legs; case X1; the measured cost | `storage/postgres/`, the Postgres leg classes | H1a's interface commit | the adapter |
| H1c | `ClickHouseItemRepository.find`; the ClickHouse legs; case X2; the measured cost and the README's section | `storage/clickhouse/`, the ClickHouse leg classes, `haystack/server/README.md` "Storage on ClickHouse" | H1a's interface commit | the adapter |
| H1d | The transport case T1; the documents of section 13; a check that no adapter holds the refusal of H1a | `haystack/server/tests-current/`, `haystack/docs/{query,api,decisions}.md` (of `api.md` all but the sentence on the dashboard's default rule), `haystack/server/README.md` except "Storage on ClickHouse" | H1a, H1b, H1c merged | the server, complete |
| H2 | The dashboard (section 14), `browsing.md` | `haystack/web/`, `haystack/docs/browsing.md`, the sentence of `api.md` on the dashboard's default rule | the interface commit for the types; H1b for the browser suite, which runs the executable on PostgreSQL | |

**The interface commit** of H1a holds, compiling and with its suites green on memory: the model text of R37 with both
generated trees and the lock; all of 11.1 implemented, with the pure suites; the port member of 11.2 and the three test implementations;
the in-memory adapter; the refusing member in the two other adapters; `FindContract` with `MemoryFindTest`. H1b and H1c
build on it in parallel and touch disjoint paths; each adds its leg classes of both abstract suites (H1a's later commits
add `FindHttpContract`, onto which they rebase). H1b and H1c do not edit the kernel: a defect of it goes back to H1a.

The Haystack server lands on the campaign's line as a whole: H1a to H1d are integrated on a branch of their own and
merged into the line only when no adapter refuses `find`; H2 is merged after them.

**Acceptance commands** (inner loop, inside `nix develop .#chronicle`, after `npm ci` in `haystack` and `haystack/cli`;
new files staged with `git add -N`). They are evidence for the part's report; the verification of record is the
coordinator's `scripts/verify haystack` on the merged commit.

| Part | Command |
|---|---|
| H1a | `haystack/scripts/test.sh jvm` (memory and PostgreSQL legs of everything existing; the new pure suites and Memory legs) and `haystack/scripts/test.sh web cli` (the generated TypeScript compiles for both) |
| H1b | `haystack/scripts/test.sh jvm` |
| H1c | `haystack/scripts/test.sh clickhouse` |
| H1d | `haystack/scripts/test.sh native clickhouse-native` |
| H2 | `haystack/scripts/test.sh web browser` |

The store cases are one abstract suite, `FindContract(adapter: StorageAdapter)` in
`haystack/server/src/test/scala/haystack/storage/FindContractTest.scala`, run by `MemoryFindTest`, `PostgresFindTest`
and `ClickHouseFindTest`; a class whose name holds `ClickHouse` runs in the `clickhouse` part **[C `build.sbt`]**. It
opens storages by `StoreUnderTest.open` **[C `storage/TestSupport.scala`]**, commits records through the port and
publishes them with the production worker (`HaystackRetrieval.worker(…).once`) over an `EmbeddingClient` that answers
scripted vectors by text, as `RetrievalCorpusContract` does **[C]**. Vectors are scripted so that the distances to a
query vector differ by at least 0.001: the stores compute in different precisions and order nearly equal distances
differently **[C `storage/MemoryStorage.scala`]**. Cases pass small bounds in `FindInput.bounds` (3 nearest, pages of
2): a commit takes about 84 ms on ClickHouse and the worker's four units of a publication about 220 ms **[C
`haystack/server/README.md`, `shared/retrieval-clickhouse/README.md`]**, and a case has
60 s **[C `TestSupport.scala`, `ContractSuite`]**. One store is built once for the cases that only read. The HTTP
cases are `FindHttpContract(adapter)` in `http/FindHttpTest.scala`, over three servers on one store (lexical-only,
configured, failing embedding), as `RetrievalSurfaceContract` **[C]**.

| Case | Suite | Asserts | Part |
|---|---|---|---|
| L1 | `query/FindLanguageTest` | a directive at the top level is read, in any case and at any place among the conjuncts; alone it browses | H1a |
| L2 | | D1, D2, D7, D3: each spelling of R2 with its text and span; D2 at a later `OR` has the directive's span; the lexer's diagnostics come first, all of them; a `mode:` token after an attribute's colon is a missing value | H1a |
| L3 | | quoted `"mode:lexical"` and `mode` are text in both languages; `search`, `analyze` and `complete` answer a query or fragment with `mode:` exactly as at the base commit (`unknown attribute 'mode'`, the token's span; no `mode:` among the suggestions) | H1a |
| L5 | | the table of R43, copied: each query's answer and the directive's term | H1a |
| L4 | `http/FindHttpContract` | `find-analyze`: a valid directive is valid; D1 to D3, D7 and the language's diagnostics with spans; the bounds of R17 are not reported; no embedding call; 401 without credentials | legs |
| P1 | `query/FindPlanTest` | the trees and search texts of section 3; a negated atom is no search text | H1a |
| P2 | | embedding texts; contexts of R10; filters, at most 64; the archive flag | H1a |
| P3 | | nine search texts give D5, a search text of 2049 units D6; a query that breaks both gives exactly D5; of two texts that are too long, D6 names the first; nothing in lexical mode | H1a |
| S1 | `query/FindScoreTest` | the pinned decimals of R19; a sum is exact; `FindBounds.Production` is 100 and 100, `MaxSemanticTexts` 8, `Chars` 240, `Lead` 60 | H1a |
| S2 | | the order of R21 with equal scores and equal times | H1a |
| C1 | `query/FindCursorTest` | both kinds round-trip; a change of each bound input, a `search` cursor, each malformed member and each impossible mode or reason is `invalid-cursor`; a score above 1 round-trips; a query with a directive and no search text accepts its cursor, whose mode and reason are empty | H1a |
| N1 | `query/NearestTest` | over a scripted `RetrievalReads`: pages until the bound, until a short page, until `total`; a repeated record ignored; `pending` of the first page; a nearest set shorter than a page; an empty context; a hit whose key no item has fails the answer, and so does one whose revision is above the item's current one, 0, or 2147483648; the full window: 1 000 hits whose only passing record is on page ten, and no request at offset 1 000; the query sent (audience, filters, flag, `EpochSeconds`) | H1a |
| E1 | `query/FindEvidenceTest` | `Words`: the segment by distinct words, field and pointer of title, description, tag, nested field; window, both flags, marks, a surrogate pair at each edge, a match without a run | H1a |
| E2 | | `Meaning` from a hit, with an earlier revision and a later chunk; the description beginning | H1a |
| K1 | `storage/FindContract` | `type:decision`: the rows and pages of `search`, no nearest set read (the request passes on a storage whose index fails when searched), `pending` 0, no total; `limit` 1 and 100 | legs |
| K2 | | `mode:lexical tag:nix "flake lock"`: the rows of `search` for `tag:nix "flake lock"` | legs |
| K3 | | `mode:semantic how do we roll back`: exactly the nearest set, in its order | legs |
| K4 | | `type:decision deploy rollback`, hybrid: decisions with both words and decisions of the nearest set; no other type | legs |
| K5 | | `deploy -draft`: no record with the word `draft`; a nearer record with `draft` takes no place in the nearest set | legs |
| K6 | | `(rollback deploy) OR "flake lock"`: two nearest sets; a record of both scores higher | legs |
| K7 | | the bound: the nearest 3 that pass the context, read over several pages of 2; the others only by words | legs |
| K8 | | context members the index cannot filter (tag, date, author, link, field, an `OR` of predicates) narrow the nearest set | legs |
| K9 | | relevance order, the scores' texts, `total`; a traversal with limit 1 meets every record once; a lexical query of 62 alternatives, whose record scores `1.016393442622950819672131147542` (62 rounded contributions of rank 1), is traversed with limit 1; records of equal score and equal time, whose keys order differently by UTF-8 bytes and by UTF-16 units, come in the order of R21 and are traversed with limit 1 | legs |
| K10 | | a text query in column order: `search`'s order, no score, no total | legs |
| K11 | | preferences: an account that disallows is found by `type:` and by key, not by words; a record whose creator alone disallows (its current author allows) is not found by words; by meaning as R31, with an earlier revision | legs |
| K12 | | the archive default and each selector, in every mode | legs |
| K13 | | `pending` is the largest of two search texts with different filters | legs |
| K14 | | the entries and descriptions of a page, equal to the kernel's for the same records; descriptions of exactly `Evidence.Chars` units, of one more, and with a surrogate pair that ends at that boundary and one across it: the text shown and whether it is marked as cut | legs |
| K15 | | vectors on a storage without a profile: `unavailable`, not-configured | legs |
| K16 | | `deploy OR archived:all`, hybrid: a search text without context; its nearest set is taken among all records; the records that match no search text (score zero) are traversed with limit 1, each once | legs |
| K17 | | a cursor whose record changed or left the selection: the page continues after its position; a relevance page that begins after the last record is empty and carries the total | legs |
| K18 | | a source put into the storage's index store without an item and published: `find` fails `unavailable`; so does a source of an existing item published for a revision above its current one | legs |
| X1 | `PostgresFindTest` | `PostgresFind` refuses a read-committed transaction; `find` through the port passes; a commit on another connection after the index's first statement, which changes the context and the shown text of a record already among the hits and adds a record, changes nothing of the answer (nearest sets of more than one index page, verdicts, page, evidence), and a later find sees it | H1b |
| X2 | `ClickHouseFindTest` | one find opens one unit of the engine, and it only reads | H1c |
| X3 | `MemoryFindTest` | 150 records nearest to `nix` under production bounds: 100 by meaning, the others only by the word | H1a |
| W1 | `http/FindHttpContract` | no directive: hybrid when offered; lexical with each reason when not offered or when the embedding fails; nine search texts without a directive on a lexical-only server are answered lexically with the reason | legs |
| W2 | | a directive is served or refused 503 with the fixed message; the provider's text never appears | legs |
| W3 | | no search text: no mode, no embedding call, with and without a directive | legs |
| W4 | | `rollback of a failed deploy`: one call; `(rollback deploy) OR "flake lock"`: two, in order; equal texts: one | legs |
| W5 | | a cursor is answered in its mode or refused 503; one that contradicts the directive is `invalid-cursor`; the reason is repeated | legs |
| W6 | | `invalid-query` with spans (D7 among them, with the token's span), `invalid-cursor`, `bad-envelope` (limit 0 and 101, sort), 401 | legs |
| W7 | | every member of R39 through the generated codec, with and without evidence | legs |
| T1 | `server/tests-current/http.test.mjs` | `find` and `find-analyze` through the executable with the TypeScript codecs; the log rows' routes are `find` and `find-analyze` | H1d |
| J1 | `haystack/web/tests` | route state; the migration of R44; the directive kept outside parentheses and rewritten, `mode:` and its three values completed by the dashboard (R43); the table of R43, copied | H2 |
| J2 | `haystack/web/tests-browser` | Chromium: attributes in Search; text and `mode:` in the list; both order controls; List and Cards; the fallback notice; the refusal and "Search lexically instead"; a refused next page; a live change announced (R42); an old link; screenshots beside the mockups | H2 |

"legs": H1a writes the case and its Memory leg, H1b and H1c run it on their store. Each case is written first and seen
to fail for the stated reason before its code exists (campaign rule). No case lists expected test names.

## 16. Open points and choices

Ruled by the coordinator on 2026-12-05 and written in above: c8.2 replaced (R31); c9.1 as written against the mockups
(R32, R45); the directive is one token (R1); no check at delivery (R30); no automatic reload of a relevance-ordered
answer (R42). By the second ruling of the same day, which replaces c2.4 and c2.5: `search`, `analyze` and `complete` do
not change (R4, R5); the unified language has its own analysis route (R5); the directive's completion is the
dashboard's (R43).

Open, with a recommendation:

- **O1. The model lock.** How the pinned compiler treats a changed model under a lock entry was not read. H1a runs
  the script; if it refuses, the entry of 1.0.0 is replaced as commit `f518229f7` replaced it.
- **O2. The PostgreSQL statement** was not run. H1b confirms the shape or replaces it within the rules; it measures a
  find at 1 000 and 20 000 records beside `search` and reports it.
- **O3. The approximate scan.** Above 20 000 published chunks PostgreSQL's semantic leg can miss records, and two pages
  of one text may not be cut from one order. (a) Accept and document (R13); the corporate store holds 572 records.
  (b) Open Haystack's index with `SemanticScan.Exact`: exact at any size, cost linear in the chunks, and it changes
  `retrieve` too. Recommended: (a).
- **O4. A page on ClickHouse** beyond the engine's answer bound when `maxChunkBytes` is above 111 848 and the text is
  control characters. (a) Document it in the README's limits; (b) refuse such a configuration with ClickHouse;
  (c) smaller pages. Recommended: (a); `retrieve` has the same limit at any `limit` it is asked for.
- **O5. An excerpt can begin or end inside a word** (R34 cuts by units). (a) Leave it; (b) move the start to the next
  space within the lead. Recommended: (a) until the cards are seen with real records.
- **O6. Sequential embedding calls** (R15): a query of 8 search texts can wait 8 deadlines. Parallel calls would be
  refused by an admission queue of zero (`maxQueued`). Recommended: sequential.
- **O7. `haystack/web/tests-browser/inventory.json`** lists case names and its README says it is checked exactly; no
  code that reads it was found under `haystack/web`, `haystack/scripts` or `nix/pkg/haystack`. H2 establishes whether
  it is dead before adding cases; the repository forbids new lists of expected test names. (Resolved by the sweep of
  2026-12-05: nothing read the file, and it is deleted.)
- **O8. Old Search links** (R44) held web-search text, which the unified language reads differently where it holds a
  colon, brackets or comparison signs. (a) Migrate as R44 and show the server's diagnostics; (b) quote the whole old
  text as one phrase (changes its meaning to a phrase); (c) refuse every old link with text. Recommended: (a).

Choices of this unit, each with the alternative not taken:

| Choice | Alternative |
|---|---|
| `find` is abstract in the port; three test implementations gain a member | a default in the trait, which a wrapper would inherit without reaching the store it wraps |
| The bounds travel in `FindInput.bounds` | constants: the three-store suite would need more than 100 published records a case |
| The cursor carries the fallback reason (R24) | later pages of a defaulted lexical answer without the reason |
| `limit` out of range is `bad-envelope` | `search`'s `invalid-query` with the span [0, 0) |
| D5 and D6 come from `find` only | `find-analyze` would need the server's capability and still not know a failing embedding |
| `fallbackReason` is the fixed message, as the 503 has it | an enum, and the dashboard maps it to the same two texts |
| `FindEvidence` is one flat type with a kind | an `adt`; its JSON form in this generator was not read |
| Scores are text with 30 digits | `f64`: the stores could order equal sums differently, which c6.3 excludes |
| `Meaning`: `cutBefore` from the chunk's start offset, `cutAfter` from the chunk's own length | both from the string, which the hit does not carry |
| A repeated hit is ignored (R12) | failing the answer on an index that may repeat one |
| The analysis route is `/api/v1/find-analyze`, label `find-analyze` | `/api/v1/find/analyze`: its last segment shares the label `analyze` unless the label logic changes |
| The service is composed inside `Http` | a new constructor argument, which edits four suites that build `Http` |

## 17. Not covered

- The CLI and the MCP tools on the unified search (decision D6); stemming or another word rule (D5).
- Relevance quality with the real embedding model; behaviour on the deployed instances; any deployment.
- What is indexed: `fields` are not embedded under production's policy, so a `Meaning` entry names title, description
  or a tag there.
- The cost of `find` on PostgreSQL and ClickHouse: named above, to be measured by H1b and H1c.
- The dashboard's layout and texts beyond the members it reads: the mockups are its specification.

## 18. Mapping of the contract

"ruled" marks a contract statement as ruled on 2026-12-05. Every statement is adopted; none is left open. R1 to R5
are in section 2, R6 in 3, R7 to R9 in 4, R10 to R17 in 5, R18 to R26 in 6, R27 to R29 in 7, R30 and R31 in 8, R32 to
R36 in 9, R37 to R39 in 10, R40 in 11, R41 to R45 in 14.

| Contract | Held by | Cases |
|---|---|---|
| c1.1 new additive operation, both presentations | §1, R38, R41 | W7, T1, J2 |
| c1.2 `search`, `retrieve`, `capabilities`, CLI, MCP unchanged | §12, R4, R5 | L3, the suites of §12 |
| c1.3 no change in `shared/retrieval-*`; one unit of work a store | §1, R30 | X1, X2, K1 to K15 |
| c1.4 records, index, preferences, archive default, limits unchanged | §1, R3, R9 | K11, K12 |
| c2.1 the directive (ruled: one token; delimited by white space, corrections item 9) | R1 | L1, L2, L5 |
| c2.2 diagnostics and spans; quoted and colon-less forms (D7, D2's span, the lexer first: corrections items 9 and 10) | R2 | L2, L3, L5 |
| c2.3 not a predicate | R3 | L1 |
| c2.4 (ruled on 2026-12-05, second ruling: `search` does not change; D4 is removed) | R4 | L3 |
| c2.5 (ruled on 2026-12-05, second ruling: `analyze` and `complete` do not change; a new route analyses the unified language; the directive's completion is the dashboard's) | R5, R43 | L3, L4, T1, J1 |
| c3.1 positive, text atom | R6 | P1 |
| c3.2 search texts | R6 | P1 |
| c3.3 negated atoms | R6, R8 | P1, K5 |
| c3.4 embedding text | R6 | P2, W4 |
| c4.1 `lex` | R7 | K2, K11 |
| c4.2 `sem` | R8 | K3 |
| c4.3 the mode decides; negated atoms lexical | R8 | K3, K4, K5 |
| c4.4 everything else keeps its meaning | R9 | K2, K4, K8, K12 |
| c5.1 context (an empty one passes every record: corrections item 5) | R10 | P2, K5, K8, K16 |
| c5.2 `N(T)` (a hit without its item fails the answer: corrections item 8) | R11 | N1, K3, K7, K18 |
| c5.3 the window | R13 | N1 |
| c5.4 [design] filters, pages, weight: confirmed, with the cap of 64 and the repeated hit | R12, R16 | N1, P2, K7, K8 |
| c5.5 `pending` | R14 | K13, N1 |
| c5.6 bounds of a semantic query (after the mode is resolved: corrections item 3) | R17, R29 | P3, W1, W6 |
| c6.1 column order and preference | R18 | K9, K10 |
| c6.2 score | R19 | S1, K6, K9 |
| c6.3 exact decimals | R19, R20 | S1, K9 |
| c6.4 relevance order | R21 | S2, K9 |
| c6.5 `total` (also on an empty page: corrections item 6) | R22 | K9, K10, K17 |
| c6.6 cursors (a score can exceed 1; a query without search text: corrections items 1 and 2) | R24 to R26, R28 | C1, K9, K17, W5 |
| c6.7 column order pages as `search` | R23 | K1, K10 |
| c7 preamble: no search text, no mode | §7 | W3, K1 |
| c7.1 explicit mode served or refused | R27 | W2 |
| c7.2 default and fallback | R27 | W1 |
| c7.3 a cursor's mode | R28 | W5, C1 |
| c7.4 the answer names mode, default, reason | R27, R39 | W1, W7 |
| c8.1 one state; [design] repeatable read: confirmed (binding on PostgreSQL and ClickHouse, narrowed in memory: corrections item 4) | R30 | X1, X2 |
| c8.2 preferences (ruled: by words the current revision's accounts, by meaning the index's rule) | R31 | K11 |
| c9.1 at most two entries (ruled: as written) | R32, R45 | K14, E1, E2 |
| c9.2 excerpt and marks | R34 | E1 |
| c9.3 description beginning | R36 | E2, K14 |
| c9.4 score as decimal text | R20 | S1, K9, W7 |
| c10 [design] request, answer, failures; model in place: confirmed with the members of R37 | R37 to R39 | W6, W7, T1 |
| c11 what H2 needs | §14 | J1, J2 |
| c12 the ten examples, in the contract's order | §15, the cases | K1; K4; K2; K3; K5; W4; K6 with W4; X3 with K7; W1 with W2; K11 |
