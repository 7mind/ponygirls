# Haystack — search contract

Normative search grammar and paging semantics. CQ-like grammar, haystack semantics.
Reference (read, not vendored): cq4 `63db1c2` query-language.md.

## 1. Grammar

```text
expression  := conjunction (OR conjunction)*
conjunction := unary ((AND)? unary)*
unary       := (NOT | -) unary | '(' expression ')' | atom
atom        := word | quoted-string | predicate
```

- `AND`/`OR`/`NOT` case-insensitive; precedence `NOT` > `AND` > `OR`;
  juxtaposition = `AND`. Quoted strings use JSON escaping (`"a \"b\""`).
- Unknown attributes, malformed values, incomplete input → typed
  `invalid-query` diagnostics with half-open UTF-16 spans. Never fall back
  to text search.
- Limits: query ≤ 4096 UTF-16 code units, ≤ 512 lexer tokens, ≤ 128 AST
  nodes, depth ≤ 16, per-atom words ≤ 64. Exceeding → `invalid-query`.
- An atom yielding zero words (empty/punctuation-only quoted text) is a
  diagnostic, not match-all. Only an entirely empty/whitespace query browses
  (all eligible items, keyset order).

`search` and `query/analyze` read this language; `complete` completes a fragment
of it and does not suggest the directive. `find` and `find-analyze` read it with one addition, the
directive `mode:` (§7).

### Browser editor

The browser's one query field takes the unified language of §7, this language
with the directive `mode:`; `find` runs it. `complete` completes the names and values of
attributes; the directive, which `complete` does not know, is completed by the
dashboard itself. Project, tag, and
archive constraints are expression predicates, not separate filter controls.
Completion, clear, and typing edit the draft; only **Search** applies it. The
submitted expression is the exact visible applied text, without hidden scopes.
Sorting and live refresh reuse the applied expression, not an unsent draft.

A suggestion is preselected, and inserted by Enter, only when it continues the
term being typed: a field or operator of which a beginning is typed, or a value
after its field's colon. For plain text (the record keys that contain it are
offered), after a space, for a term that is complete as typed (compared without
case), and with the caret inside a term (an insertion replaces the whole term),
none is preselected: Enter applies the draft as typed and closes the
suggestions. The arrow keys and the pointer choose among them all the same.
While the suggestions for a changed draft are fetched, the earlier ones stay in
place and cannot be inserted.

Old links with `project`, `tag`, or `archive` parameters migrate once into a
visible, canonical `q` expression. Each constraint applies to the entire
Boolean body, including disjunctions. If the local structural gate cannot safely
compose the expression, legacy values are invalid, or composition would exceed
the query limit, migration fails closed: no search runs, the original link is
retained, and an error explains how to reset using **Browse** or repair the
original URL. The migration gate is conservative: valid keyword-shaped values
such as `project:OR` may require quoting in the original link (`project:"OR"`).
The same gate stands before the dashboard's other edits: on an empty result
**Include archived** is offered when the applied query passes the gate and the
server reads no archive selector in it, so a query such as `tag:OR` or
`tag: OR` gets no such offer although its archived records were left out.
Ordinary query diagnostics remain server-authoritative.

## 2. Built-in predicates

Names case-insensitive; ID/string values exact, case-sensitive.

| Predicate | Matches |
|---|---|
| `project:P` | item in project `P` (raw component) |
| `id:"p:i"` | exact qualified key (quotes required — protects the colon) |
| `type/status/importance/human-attention:V` | metadata equality; `human-attention` ∈ required/cleared |
| `tag:V` / `tags:V` | exact case-sensitive tag membership (aliases; quote when `V` holds spaces/colons) |
| `created-by/modified-by:U` | author user ID equality |
| `created-at/modified-at OP "ts"` | `OP` ∈ `= != < <= > >=`; `ts` validated UTC/RFC3339 instant in years0001..9999 (no year0000/expanded years; at most6 fractional digits) |
| `archived:true\|false\|all` | archive selector (see §3) |
| `field["PTR"] OP V` | JSON predicate (see §4) |
| `exists["PTR"]` / `NOT exists["PTR"]` | path presence |
| `link:["TYPE","p:i"]` | one exact outgoing tuple |
| `linked-to:"p:i"` | any outgoing edge to target |
| `linked-from:"p:i"` | any item with an outgoing edge from source (reverse index) |

No bare-ID recognition (unlike CQ ledger IDs). No privilege/authority
predicates — every authenticated user reads everything.

## 3. Archive default (Boolean-level, CQ treatment)

- If the AST contains **no** explicit archive selector (`archived:...`) and
  **no** `status:archived` predicate, wrap the whole expression:
  `(<expr>) AND NOT status:archived`.
- An explicit selector **anywhere** (even under `NOT`/`OR`) disables the
  implicit filter. Hence `status:archived` finds archived items, and
  `archived:all` browses everything.
- Exact get/history/link resolution never apply the default.

## 4. JSON Pointer predicates (rooted at `fields`)

- Selector `field["PTR"]` where `PTR` is an RFC6901 pointer; `""` selects
  the whole `fields` object; `~0`/`~1` decoded once. Array access: RFC6901
  (`0`-based, no leading zeros); negative indexes and `-` never select
  array elements (they may still name object members). Unresolved traversal
  (incl. PostgreSQL `#>` negative/loose-index quirks — must be masked in
  SQL) = missing.
- `OP` ∈ `= != < <= > >=`, right-hand `V` is a JSON literal (string/number/
  boolean/null). Numeric comparison only when both sides are JSON numbers
  (lossless compare, no FP conversion); wrong-type → false (not an error).
  Missing vs null are distinct: any comparison against missing is false,
  including `!=`; use `NOT exists[...]` for missing.
- `exists["PTR"]` is true iff traversal resolves (even to null).
- Paths bind as data (segment arrays), never as SQL/JSONPath text.

## 5. Text matching

- Normalize: NFKC + locale-independent lowercase. Words = Unicode
  letter/number runs + combining marks. Unquoted atom: all its words
  required. Quoted atom: contiguous word sequence required.
- Corpus: title + description + tags (each tag its own segment) + all string
  leaves of `fields`, with segment boundaries (phrase cannot span
  tags/fields/array elements).
- Free-text and quoted phrase predicates evaluate to false if indexing is
  disabled for the record's creator or the author of its current revision.
  This applies inside Boolean expressions (`NOT` negates that false result).
  Structured predicates, including metadata and explicit field equality, are
  unaffected.
- Index: GIN word array (candidates) + per-segment normalized streams
  (exact phrase check). No stemming/fuzzy (decision: CQ-like). `search`
  matches text by its words only; `find` also matches a search text by its
  meaning in semantic and hybrid mode (§7).
- Numbers/booleans are not text-searchable; use JSON predicates.

## 6. Results and paging

- Summaries (key/title/type/status/importance/human-attention/author/time/
  revision), never full documents. `search` gives no total counts and no
  ranking; `find` gives both in a relevance-ordered answer (§7).
- Default order remains raw `(project_id, item_id)` ascending, including
  MCP search. Browser HTTP search accepts optional `sort: { field, direction }`:
  `field` is `key | title | project | type | status | importance |
  human-attention | modified-at | revision`; `direction` is `asc | desc`.
  Sorting applies to the **complete eligible result set before limiting**,
  not just the loaded page. The browser requests `modified-at desc` by default.
- Text fields and raw key components use literal UTF-8 byte lexical order
  (PostgreSQL `COLLATE "C"`), without case folding, Unicode normalization,
  locale rules, or invented importance/status ranks. `revision` is numeric;
  `modified-at` is chronological. Equal values use `(project_id, item_id)`
  ascending as a deterministic tie-break, even for descending primary order.
  `key desc` instead reverses both key components. Keys are compared as raw
  components, not percent-encoded qualified strings.
- Opaque, versioned cursors bind the exact query text, explicit project
  scope, limit, and effective sort field/direction; omitted sort is equivalent
  to explicit `key asc`. `limit` is 1–100, default 20. Malformed, obsolete,
  or mismatched cursors produce `invalid-cursor`; changing any bound input
  requires starting again without a cursor.
- Paging uses saved primary sort value + key, not an offset or a lookup of
  the boundary row. Deleting, archiving, or modifying that row does not
  invalidate the saved position. Pages are **live views**, not a snapshot:
  inserts/moves before the boundary can be missed; a previously emitted row
  moved after it can recur; removed or newly ineligible rows disappear.
  Duplicate-free/exhaustive traversal is guaranteed only for an unchanged
  result set. After a change notification the dashboard reloads an untouched
  first page of a list in column order; an answer in relevance order announces
  the change and is reloaded when the reader asks.
  Cursors are positions, not authorization tokens or snapshot handles.
- Explicit project scope parameter intersects query predicates; it restricts
  candidates, never the permitted project of link targets.
- SQL compiler: fixed operators/columns + bound values only; link types and
  paths are data. Completion endpoint reuses the parser (built-ins,
  configured vocabulary, observed values, IDs) — never scans histories.

Examples:

```text
project:example-project type:todo importance:high human-attention:required
(type:github-issue OR type:github-pr) field["/github/state"] = "open"
type:skill-draft "repeated pattern" NOT importance:low
project:example-project tag:mcp link:["motivated-by","shared-knowledge:fact-mcp-auth"]
tag:"machine learning" NOT tag:wip
archived:all field["/observations/count"] >= 3
NOT exists["/review"] modified-at >= "2026-10-01T00:00:00Z"
```

## 7. Unified search (`find`)

`POST /api/v1/find` evaluates one query string that carries attribute terms,
search text and the mode. Its language is §1 to §5 with one directive: the
limits, the predicates, the archive default and matching by words are those
above. The wire types and the statuses are in [api.md](api.md). `search`,
`query/analyze`, `complete` and `retrieve` do not change with it.

### 7.1 The directive

`mode:lexical`, `mode:semantic` or `mode:hybrid` is one word token: name and
value are compared without case, the value is unquoted and in the same token.
One of the lexer's four separators (space, tab, line feed, carriage return) or
an end of the query stands on both sides of it; a no-break space does not
separate it. It is an operand
of the query's top-level conjunction, and that top level has no `OR`; it is not
inside parentheses and not under `NOT` or `-`. A query has at most one.
`(type:fact OR type:decision) deploy mode:lexical` is valid;
`type:fact OR mode:lexical deploy` is not.

The directive is no predicate and no node of the expression: the conjunction it
stands in is built from its other operands, and a query that holds nothing else
browses everything, as the empty query does.

Each violation is one `invalid-query` diagnostic (the parser stops at its
first, as in §1; the lexer's diagnostics come before it, all of them):

| Text | Span | When |
|---|---|---|
| `mode must be lexical, semantic, or hybrid` | the value; the token when nothing follows its colon | `mode:fast`, `mode:`, `mode: lexical`, `mode:"lexical"` |
| `mode directive must be at the top level of the query` | the directive's token | inside parentheses, under `NOT` or `-`, after a top-level `OR`; also when a top-level `OR` follows a directive |
| `mode directive must be separated from other terms by spaces` | the token | `mode:semantic(deploy)`, `(a)mode:lexical`, `"x"mode:lexical` |
| `mode directive given twice` | the second token | a second valid, well-placed directive |

`"mode:lexical"` in quotes is a phrase and `mode` without a colon is a word. In
this language a `mode:` token is never an attribute's value: `tag: mode:lexical`
is `missing value for 'tag:'` (in `search` it is the tag's value);
`tag:"mode:lexical"` and `tag:mode:lexical` are that tag in both.

`POST /api/v1/find-analyze` answers these diagnostics and those of §1 for a
query, and `valid` when there is none. It reads no item and no index and calls
no model, and it does not report the bounds of §7.3, which depend on the mode
that answers.

### 7.2 Search texts

Defined on the expression after the archive default (§3). A node is *positive*
when it lies under no `NOT`; a *text atom* is a word or a quoted string.

- The positive text atoms that are direct operands of one conjunction are one
  *search text*, in source order, whatever stands between them. A positive text
  atom that is the whole expression or a direct operand of an `OR` is a search
  text of one atom. Parentheses around one operand make no conjunction of
  their own.
- A text atom under a `NOT` is a *negated atom* and belongs to no search text.
- Search texts are numbered in the source order of their first atoms.
- The *embedding text* of a search text is its atoms joined by one space: a
  word as typed, a quoted string decoded and without its quotes.

```text
deploy type:fact failed              one search text: "deploy failed"
(rollback deploy) OR "flake lock"    two: "rollback deploy", "flake lock"
deploy -draft                        one: "deploy"; draft is a negated atom
deploy (failed OR tag:ops)           two: "deploy", "failed"
```

### 7.3 Modes

A search text matches a record by its words (every atom of it, by §5), by the
record's membership in the text's nearest set (§7.4), or by either: lexical,
semantic and hybrid mode. A negated atom is matched by words in every mode.
Predicates, `AND`, `OR`, `NOT`, groups and the archive default keep their
meaning in every mode, so in lexical mode `find` selects the records `search`
selects for the same query without the directive.

A query without search text has no mode: no model is called, the answer's
`mode` is absent, and a directive changes nothing. For a query with search
text:

| Request | Server | Answer |
|---|---|---|
| `mode:lexical` | | lexical; `defaulted` false |
| `mode:semantic` or `mode:hybrid` | offers the mode and the query embeddings arrive | that mode; `defaulted` false |
| the same | offers no semantic retrieval | 503 `unavailable`, `semantic retrieval is not configured; lexical-only capability` |
| the same | a query embedding fails | 503 `unavailable`, `query embedding failed` |
| no directive, no cursor | offers hybrid and the query embeddings arrive | hybrid; `defaulted` true |
| the same | offers no hybrid | lexical; `defaulted` true; `fallbackReason` the not-configured message |
| the same | a query embedding fails | lexical; `defaulted` true; `fallbackReason` `query embedding failed` |

A mode a directive names is served or refused, never replaced. A request with a
cursor is answered in the mode of the cursor's page or refused in the same way
(§7.6). The server offers what `GET /api/v1/capabilities` lists.

In semantic and hybrid mode a query has at most 8 search texts and each
embedding text at most 2048 UTF-16 code units. Beyond either the answer is
`invalid-query`, decided before a model is called, with one diagnostic:
`a semantic or hybrid query has at most 8 search texts; use mode:lexical for more`
(span: the first atom of the ninth search text), else
`a search text of a semantic or hybrid query has at most 2048 characters; use mode:lexical for a longer one`
(span: that search text, the first that is too long). Neither applies in
lexical mode, nor to a query without directive on a server that offers no
hybrid, which is answered lexically.

One query embedding is computed for each distinct embedding text, one call
after the other in the order of the search texts.

Matching by words follows the accounts' indexing preferences as in §5: the
record's creator and the author of its current revision decide. Matching by
meaning follows the index's rule: a record is found through its publication
while the creator and the author of the revision that publication was built
from allow indexing. Attribute terms depend on no preference.

### 7.4 Nearest sets

The *context* of a search text is every subexpression that is conjoined with it
and holds no positive text atom: of the text's own conjunction and of every
conjunction above it, each operand that does not lead to the text and holds no
positive text atom. It can hold negated atoms. Alternatives of an `OR` are never
taken. In `deploy type:fact -draft` the context of `deploy` is `type:fact`,
`NOT draft` and the archive default; in `deploy OR archived:all` the text has
no context, which every record satisfies.

The *nearest set* of a search text is up to 100 records: the nearest in meaning
to its embedding text whose current revision satisfies its context, nearest
first. It is read from the index's semantic ranking in pages of 100 hits. The
index is given as filters the members of the context that are themselves a
`project:`, `type:`, `status:`, `importance:` or `human-attention:` term (up to
64), and whether the query has an archive selector. Every member of the context
is then checked on the current record of each hit, and the reading goes on until
100 records pass, a page is short or the ranking ends. A record the ranking
returns twice is taken once.

- **What is ranked.** What the corpus policy puts into the index: title,
  description and tags where it includes metadata, and the string values of
  `fields` it approves. A hit can be of an earlier revision than the record's
  current one; the context is evaluated on the current revision.
- **The window.** The index ranks at most 1 000 records for one search text,
  under its filters alone. Records the context then drops take places among
  them, so a nearest set can hold fewer than
  100 records although more would qualify.
- **The exact scan.** On PostgreSQL the window is the exact nearest 1 000,
  whatever the query's scope holds: the index ranks every published chunk in
  the scope for each page it is asked for, and reads no approximate index. A
  search by meaning therefore takes longer the more is published in its
  scope; what a page costs at a size is measured in `../server/README.md`,
  "The unified search on PostgreSQL", "What a page costs".
  Until 2026-12-12 a scope above 20 000 published chunks was answered by the
  index's approximate scan (HNSW), which can miss records: where many
  published chunks share one vector (each tag that the corpus policy projects
  is a chunk of its own, and equal texts have equal vectors), a nearest set
  could come back short, or full and not the nearest, and nothing in the
  answer said so. That scan is no longer selected; what was measured of it
  is in the same section. The index on ClickHouse has no approximate scan.
- **`pending`.** The answer's `pending` is the largest `pending` the index
  reports for the query's search texts (records without a usable current
  publication under the active profile, as for `retrieve`); 0 when no nearest
  set was read.
- **A hit without its record.** A record's first hit whose revision the store
  does not hold fails the answer as `unavailable`.

On PostgreSQL and ClickHouse the nearest sets, the selection, the order,
`total`, `pending` and the evidence of one answer are of one state of the
store.

### 7.5 Order, scores, total

The request carries a column order (`sort`, as in §6) and `preferRelevance`.
The answer is in relevance order exactly when `preferRelevance` is set and the
query has at least one search text; otherwise in the column order, selected by
§7.3 and ordered and paged as `search` orders (§6). The answer's
`relevanceOrdered` says which.

- A *contribution* is `1 / (60 + rank)` rounded half-even to 30 fractional
  digits. A match by words contributes the value of rank 1, in lexical and
  hybrid mode; membership in a nearest set contributes the value of the
  record's rank in it, in semantic and hybrid mode. A record's *score* is the
  exact sum over all search texts of the query.
- In a relevance-ordered answer every record carries its score as text, the
  plain decimal with exactly 30 fractional digits: rank 1 is
  `0.016393442622950819672131147541`, words and rank 1 of one search text
  `0.032786885245901639344262295082`, a record that matched no search text
  `0.000000000000000000000000000000`. In a column-ordered answer no record
  carries one.
- Relevance order: score descending; then modification time, newest first; then
  the key ascending, project and then item, each by its UTF-8 bytes.
- `total` is present exactly in a relevance-ordered answer: the number of
  records the query selects at the answer's state, whatever the page.

### 7.6 Cursors

A cursor of `find` is opaque and binds the exact query text, the limit, the
sort field and direction, `preferRelevance`, the kind of order, the mode that
answered and, for a defaulted lexical answer, its reason. `evidence` is not
bound. A cursor that fails any of these checks, a malformed one, or a cursor of
`search`, is `invalid-cursor`, and `search` refuses a cursor of `find`. The
cursor is checked before a model is called or the store is read.

- A relevance cursor holds the score, the modification time and the key of the
  page's last record. For a cursor the server issued, the next page holds the
  records after that position in relevance order; a column cursor continues as
  in §6.
- Pages are live views, as in §6: between two pages records and nearest sets
  can change, so a record can be missed or met twice. A relevance page that
  begins after the last record is empty and carries `total`.
- A page is answered in the mode of the page before it. Where that mode cannot
  be served the request is refused with the 503 of §7.3, also for a chain that
  began without a directive: a page of another ranking is never appended.
- The pages after a defaulted lexical answer are lexical on every server and
  repeat its `fallbackReason`.

### 7.7 Evidence

Requested by the request's `evidence` and computed for the records of the page.
Without it a record's `evidence` is empty and its `description` absent. With it
every record carries `description`, up to 240 UTF-16 code units from the start
of its description and `cut`, whether the description goes on, and at most two
entries, in this order:

- `Words`, in lexical and hybrid mode, when the record matches a search text by
  its words: for the first such search text. The record's segments are the
  title, the description, each tag and each string value of `fields` (§5); the
  entry is for the first segment that holds the most distinct words of that
  search text. `field` and `pointer` name it as the index names a chunk
  (`title` `/title`, `description` `/description`, `tags` `/tags/<index>`,
  `fields` with the RFC 6901 pointer under `fields`, empty for a string at the
  root of `fields`); `revision` is the current revision. The excerpt has at most 240
  code units.
  `marks` are the parts of those runs that lie inside the excerpt, as half-open
  UTF-16 ranges of the excerpt, ascending.
- `Meaning`, in semantic and hybrid mode, when the record is in a nearest set:
  for the first such search text. It is the chunk of the hit that put the record
  there: its `field` and `pointer` (empty for a hit without one), the revision
  the hit is of (which can be earlier than the current one), up to 240 code
  units from the start of the chunk's text, and no marks.

`cutBefore` and `cutAfter` say that the string begins before the excerpt and
goes on after it (for `Meaning`: that the chunk begins after its string's start,
and that the chunk's text goes on). An excerpt is cut by code units: it never
splits a surrogate pair, and it can begin or end inside a word.

## Bounded completion projection

Current tag completion ROOT-lowercases labels and the prefix in the application
(without NFKC rewriting of exact labels). Migration0006 atomically backfills only
current tags into the same derived projection regular writes/startup use. The
SQL prefix predicate precedes the100-observed-value bound and20-suggestion bound,
so a rare eligible suffix cannot disappear behind earlier nonmatching labels.
This is not SQL locale lower(), a whole-document scan, or a count/exhaustive facet.
