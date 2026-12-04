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

### Browser editor

The browser uses this same language in one query field. Project, tag, and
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
  (exact phrase check). No stemming/fuzzy/vector (decision: CQ-like).
- Numbers/booleans are not text-searchable; use JSON predicates.

## 6. Results and paging

- Summaries (key/title/type/status/importance/human-attention/author/time/
  revision), never full documents; no total counts; no ranking.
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
  result set. The UI restarts browsing after writes/change notifications.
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

## Bounded completion projection

Current tag completion ROOT-lowercases labels and the prefix in the application
(without NFKC rewriting of exact labels). Migration0006 atomically backfills only
current tags into the same derived projection regular writes/startup use. The
SQL prefix predicate precedes the100-observed-value bound and20-suggestion bound,
so a rare eligible suffix cannot disappear behind earlier nonmatching labels.
This is not SQL locale lower(), a whole-document scan, or a count/exhaustive facet.
