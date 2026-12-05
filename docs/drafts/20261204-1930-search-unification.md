# Search unification: one query string, two presentations

Status: **approved by the owner on 2026-12-04 with every recommended option of §8 (D1 to D10) and with the
mockups as shown; all five units landed on local `main` on 2026-12-05** (the owner lifted the hold of
2026-12-04 on the same day). §12 lists what landed, what was decided while building, and what was found and
not changed. Nothing is pushed or deployed; D6's later step (the Haystack CLI and MCP tools) is not started. Base commit of the plan `bcf3ffee9` (main, 2026-12-04).

Mockups of every interface change (twelve static pages, synthetic data, light theme): Manure artifact
`651c4cf2992fe9107c58935210bc108a` ("Search unification mockups: Haystack, Manure, Blabber, Chronicle"); a
copy is in `.local/search-unification-20261204/mockups/` of the main checkout. The pages are not kept in the
repository, as the reference mockups of the dashboard redesign were not.

The request: Browse and Search behave differently (attribute terms work only in Browse, semantic search only
in Search); unify them so that attribute terms, lexical text and semantic search work everywhere; make the
search mode a pseudo-attribute of the query string (`mode:semantic`); hybrid by default everywhere; give every
service both presentations, the filtered list and the cards; check Blabber.

## 1. Answer

Yes. What it takes differs a lot by service:

| Service | Can the query string carry attributes, text and `mode:` in both presentations? | What it takes |
|---|---|---|
| Chronicle | It already does (dashboard). | Nothing required. Optional: the List / Cards switch (§7). |
| Haystack | Yes. | The main work. Browse and Search are two server engines with different text rules; one of them has no attributes, the other no ranking. They must become one (§4). No change to the shared retrieval library is needed. |
| Manure | The string already carries `mode:` and attributes. | A Search tab with cards, built on the existing API: dashboard only (§5). Removing the remaining differences between its two engines is a separate, optional step. |
| Blabber | Yes, for its existing filters. | Dashboard only: mode, kind, sender, archived and room become query terms compiled to the unchanged request (§6). Attribute-only search and a list presentation are not possible without a server change and a ruling on the frozen contract. |

## 2. What exists today

Observed in the sources and documents named in §11; the dashboards were not run for this plan.

| | Chronicle | Haystack | Manure | Blabber |
|---|---|---|---|---|
| List view | Archive (table) | Browse and four presets (table) | Artifacts (table) | none (rooms and timelines) |
| Cards view | Search | Search | none | Search |
| Query language | One, parsed by the server: fields, AND/OR/NOT, groups, `mode:` | Browse: fields, AND/OR/NOT, groups, JSON pointers, links. Search: plain text in web-search syntax | One string compiled **in the client**: fields joined by AND, `mode:` incl. `catalogue`; no OR/NOT | none: a text field plus controls |
| Where the mode is chosen | `mode:` in the string | Search: four buttons. Browse: no mode | `mode:` in the string | buttons (Automatic, Lexical, Semantic, Hybrid) |
| Other controls outside the string | none | Search: "Project (exact)" field, "Include archived" checkbox | none (the access scope buttons edit the string) | scope, kind, sender, archived rooms |
| Engines behind it | One kernel for Archive and Search | Two: `search` (exact Boolean, no ranking) and `retrieve` (ranked, filter by project and archived only) | Two: catalogue list and ranked retrieval; some fields work only in one | One: ranked retrieval, text required |
| Default mode with text | hybrid | Search: hybrid. Browse: exact words | hybrid | hybrid ("Automatic") |
| Hybrid unavailable, mode not chosen | error, no fallback | lexical with a notice | lexical with a notice | lexical with a notice |

Three facts that shape the plan:

1. **Haystack's two engines mean different things by "text".** Browse matches exact normalised words and
   quoted phrases in title, description, tags and every string value of `fields`, as a Boolean predicate
   (`haystack/docs/query.md` §5). Search ranks title, description and tags only; its lexical part is
   PostgreSQL English full-text search on a PostgreSQL store (stemming, stop words) and plain folded words on a
   ClickHouse store; the ranked engine filters by five equality attributes at most (`project`, `type`,
   `status`, `importance`, `human-attention`), of which the dashboard uses `project`. Tags, dates, authors,
   links, JSON pointers, OR and NOT do not exist there.
2. **All three Haystack stores can answer one query from both sides in one unit of work.** The item
   repositories (in-memory, PostgreSQL, ClickHouse) already hold the retrieval index of their store, for the
   projection a commit writes, and both index adapters offer a read view on the repository's own connection
   or view. So one search can evaluate attribute predicates on the items and ask the index for the nearest
   records without a second transaction and without a change in `shared/retrieval-*`.
3. **The collections are small next to the ranking windows.** The corporate Haystack holds 572 records
   (read today with `haystack search 'archived:all' --all`); the shared index ranks up to 1000 records for a
   semantic query. A semantic or hybrid query therefore selects *every* indexed record in scope and only
   orders them. That is what the Search tab does today. It decides three of the choices in §4.2.

## 3. Target

For every service, in every list and search view:

1. **The query string is the whole query**: attribute terms (`type:decision`), search text, and the mode as a
   term (`mode:lexical`, `mode:semantic`, `mode:hybrid`). No control beside the field holds a part of the
   query. Buttons that remain (presets, field inserters, "This room") only edit the string.
2. **Hybrid is the default** whenever the query has search text. A query without search text ranks nothing
   and calls no model.
3. **A mode that was not chosen may fall back, visibly; a chosen one never does.** Without `mode:`, a server
   that cannot serve hybrid answers lexically with the notice the three services already use; with `mode:`,
   it refuses and says why.
4. **Two presentations of one query**: the list (table, sortable, relevance order when there is text) and the
   cards (each result with the text that matched). A two-state switch **List | Cards** in the view bar moves
   between them and carries the applied query.

Each service keeps its own dialect (fields, operators, quoting): the request is about capabilities and
controls, and merging three grammars would change established syntax for no stated gain (§10).

## 4. Haystack

### 4.1 Language

The Browse language stays as it is (`haystack/docs/query.md`) and gains one directive:

- `mode:lexical | mode:semantic | mode:hybrid`, case-insensitive, at most once, only at the top level of the
  query (not inside parentheses, under `OR` or under `NOT`): `(type:fact OR type:decision) deploy mode:lexical`
  is valid, `type:fact OR mode:lexical deploy` is an error with a span, like every other diagnostic.
  Today `mode:` is refused as an unknown attribute, so no valid query changes its meaning.
- Completion offers `mode:` and its three values like any other field.

### 4.2 What search text means

**Search text.** The words and quoted phrases written side by side in one group (the top level, or one pair
of parentheses) form one search text. `OR`, `NOT` / `-` and parentheses separate search texts.
`type:fact rollback of a failed deploy` has one search text; `(rollback deploy) OR "flake lock"` has two.

**A record matches a search text**

| Mode | Rule |
|---|---|
| lexical | It contains every word and every quoted phrase of the text: today's Browse rule, unchanged. |
| semantic | It is one of the 100 records nearest in meaning to the whole text, among the records that satisfy the attribute terms required together with that text. Meaning is taken from title, description and tags of the indexed revision, as today. |
| hybrid (default) | Either of the two. |
| under `NOT`, in every mode | The lexical rule. `deploy -draft` excludes records that contain the word "draft". |

Attribute terms, `OR`, `NOT` and groups keep their exact meaning in every mode: `type:decision` never
returns anything but decisions.

**Order.** With at least one search text that is not negated, results are ordered by relevance: each search
text adds 1/61 when its words match and 1/(60 + r) when the record is the r-th nearest in meaning (the
reciprocal-rank rule Chronicle's Archive and the shared library use); equal scores by Modified, newest first,
then by key. Without search text, or when the reader picks a column, the order is the column's, as today.

**Declared with every answer:** the mode that answered and whether it was chosen or defaulted; a fallback's
reason; whether the order is relevance; whether nearest-in-meaning sets were used and their bound; how many
records in scope are not yet indexed for meaning ("N records are not yet indexed for semantic search; results
may be incomplete", as today); the number of results when relevance-ordered.

**Why these rules and not Chronicle's rules copied.** Chronicle's Archive treats every bare word as a search
text of its own, lets `NOT text` exclude everything the text retrieved, and takes the 1000 nearest. On an
archive of hundreds of thousands of passages that works. On 572 records it does not:

| Query (default hybrid) | Chronicle's rules on the corporate Haystack | Rules above |
|---|---|---|
| `deploy -draft` | **empty, or nearly**: every indexed record is among the 1000 nearest to "draft" and is excluded | records matching "deploy" by words or meaning that do not contain "draft" |
| `rollback of a failed deploy` | five embedding calls; every record matches every word's set; order by a sum of five single-word ranks | one embedding call for the sentence, as the Search tab does today |
| `nix`, list sorted by Modified | every indexed record in scope, in date order: the text changes nothing visible | records containing "nix" and the 100 nearest |

The first is a wrong result, the second a cost and quality loss, the third makes the list useless as a
filter. Each rule above removes one of them. The bound of 100 is a judgement, not a measurement (§8, D4).

**What changes for a reader of today's dashboard**

| Typed in Browse or Search | Today | After |
|---|---|---|
| `type:decision` | Browse: the decisions. Search: the word "type:decision" | the decisions, in both; cards without evidence |
| `type:decision deploy rollback` | Browse: decisions containing both words. Search: no way to say "decisions" | decisions containing both words, and the decisions nearest in meaning; relevance order; both views |
| `mode:lexical tag:nix "flake lock"` | Browse: error (unknown attribute `mode`) | exact phrase and exact tag, both views; what Browse does today without `mode:` |
| `mode:semantic how do we roll back a deploy` | only in Search, via the Semantic button | both views |
| `project:ponygirls archived:all` | Browse: yes. Search: a field and a checkbox | the string, in both |

Two things are lost and should be accepted knowingly:

- **Stemming in the Search tab's lexical mode.** Today, on PostgreSQL, "deploy" finds "deployed" there.
  After, lexical means exact words everywhere (one rule on all three stores; Browse has always had it, and
  the recorded decision in `query.md` §5 is "no stemming"). Hybrid, the default, still finds "deployed" by
  meaning.
- **Results beyond the 100 nearest** of a semantic search. Today the Search tab pages through up to 1000.

### 4.3 Server

- **One kernel**, in the item repositories: the Boolean evaluation that Browse has, extended so that a search
  text can also be satisfied by membership in a nearest-in-meaning set, with relevance order and its cursors.
  In-memory and ClickHouse evaluate in the process, as their `search` does today; PostgreSQL in SQL, as today
  (the technique for relevance cursors exists in Chronicle's `PostgresArchiveIndex`).
- The nearest sets come from the store's retrieval index through its existing `search` call (semantic mode),
  pre-filtered by the attribute terms the index holds and completed by the item filter. Exact while at most
  1000 indexed records satisfy those terms; beyond, the 100 are chosen among the 1000 nearest (declared).
- The query's text is embedded before the unit of work, as `retrieve` does; the default and fallback rule
  moves from three clients into the server, which declares what it did.
- **A new, additive HTTP operation** for the dashboard (working name `POST /api/v1/find`): expression, order
  (relevance or a column), limit, cursor, whether evidence is wanted; it answers summaries with optional
  evidence and the declarations of §4.2. `search`, `retrieve`, `capabilities`, the CLI and the MCP tools stay
  byte for byte as they are: a CLI installed before the change keeps working, and agents see no change (§4.5).
- Evidence for cards, per result on the page: where the words matched (field or JSON pointer, excerpt of the
  current revision) and/or the indexed passage nearest in meaning with its revision, checked for visibility
  at delivery as hits are today.
- Unchanged: records, revisions, the retrieval index and its projection (no reindexing), indexing
  preferences (text of an account that disallows indexing is not found, by words or meaning), archive
  default, limits of the language.

### 4.4 Dashboard

Mockups: pages 1 to 7 (`haystack-*.html`).

- Browse, its four presets and Search use one query editor (the Browse editor: completion, field inserters,
  diagnostics) and the new operation.
- Search loses the mode buttons, "Project (exact)" and "Include archived". Old links
  `#/search?q=&mode=&project=&archived=` migrate once into a visible query, as old Browse links already do;
  a link that cannot be migrated safely runs nothing and says so.
- With search text: a line "Mode **hybrid** (default) · records containing every word, and the 100 nearest
  in meaning"; the fallback and not-yet-indexed notices; in the list, "Result order: Relevance | Modified"
  and a one-line "why it matched" under each row; in Search, cards with evidence lines.
- List | Cards switch in the view bar of every list and of Search.
- An unavailable chosen mode: the refusal with "Search lexically instead", which rewrites the `mode:` term.

### 4.5 Not in the first step: CLI and MCP

`haystack search` / `retrieve` and the MCP tools `search` / `retrieve` have the same split as the two tabs,
and agents meet it daily (`retrieve` cannot say `type:decision`). They are left out of the first step on
purpose: their contracts are read by every agent session and by the instruction texts this repository
installs (`nix/hm/haystack/context.md`, the `haystack` skills), and a changed default would alter what
existing habits return. Once the kernel exists, moving them is small. It is decision D6.

## 5. Manure

Mockups: pages 8 to 10 (`manure-*.html`).

**Step 1, dashboard only.** A **Search** tab (`#/search?query=…`) beside Artifacts, with the same query
editor and the same expression language, rendering cards: name, kind, access, size and file count, creator,
creation and expiry, every tag, hostname and project path, and one line per matched field ("Matched ·
Manifest path: …"). List | Cards switch. A query without search text is shown as cards too (the catalogue,
paged as the list is). Ranked results stay one page, because the search API has no further pages; the list
asks for 25 hits today, the Search tab asks for the server's maximum (200 by default). No change to the
backend, the wire, the Python client, the CLI or the MCP tool.

**Step 2, optional, not planned here.** The string is one, the engines are two, and it shows: `state`,
`expired`, `sort`, `direction` work only in the catalogue, `kind` and `owner` only in ranked modes, a query
with `state:ready report` lists instead of ranking (documented, but easy to miss), ranked results do not
page, and there is no OR/NOT. Removing that means one engine on the server and a new contract for the Python client, CLI, MCP and
the shared fixtures. Manure's backend is also being ported to a second store by other sessions right now
(branches `agent/manure-clickhouse-skeleton`, `agent/manure-editable-artifacts`), which is a second reason
to wait.

## 6. Blabber

Mockup: page 11 (`blabber-search-results.html`).

**Dashboard only.** The search field takes terms in Manure's flat dialect: `mode:lexical|semantic|hybrid`
(none: Automatic), `room:<id>` (none: all my rooms), `kind:room|direct`, `sender:<account>`,
`archived:true`; everything else is the search text. The mode, kind, sender and archived controls go; "This
room" and "All my rooms" remain as buttons that edit the `room:` term; field inserters and a syntax popover
are added. The compiled request is the `SearchRequest` of today, so the wire contract (frozen, 0.2.0) is not
touched and the server's rules and rulings stay as they are. The search page's confirmed mockup (views 9a to
9m) changes; the new mockup is what is to be confirmed in its place.

What stays impossible without a server change and a ruling: a query of attributes alone (`sender:alice`
with no text: the server refuses a blank text, R37), OR/NOT, and a sortable list of matching messages.
I do not propose them now; D7 asks.

## 7. Chronicle

Nothing is required. Proposed for consistency: the List | Cards switch between Archive and Search, carrying
the applied expression (mockup page 12, `chronicle-archive-switch.html`). Chronicle's differences from the target
(no lexical fallback for a defaulted hybrid; every bare word its own search text; `NOT` excluding the
retrieved set) are left as they are; D8 asks whether to align them later.

Added on 2026-12-04, after the approval. Another session ("chronicle-perf") is changing how Chronicle matches
text. By its own reports the owner chose there, on the same day, whole-word matching by a word rule for
technical text (cut at every character that is neither a letter nor a digit and at case changes, then stem)
in place of the substring rule, and its specification was being written. What §2 and §4.2 say about
Chronicle's text matching is the state at the base commit. That work changes none of this plan's units. It
is why the units wait (the owner's hold), and unit C1 edits the same dashboard. Whether Haystack should
follow that word rule is not decided by this plan: D5 stands as approved (exact words and phrases).

## 8. Decisions

Recommended options first. Saying "go" takes the recommendations.

**Outcome: on 2026-12-04 the owner approved the recommended option of every decision.**

| | Decision | Recommended | Alternative and its cost |
|---|---|---|---|
| D1 | Haystack: one kernel, or keep two engines behind one parser | **One kernel** (§4.3): every attribute works with every mode | Dispatch to the two engines: about half the server work, but ranked queries accept only AND of five equality attributes and no OR/NOT, so the same term works or fails depending on whether text is present |
| D2 | What is one search text | **The text of a group** (§4.2) | Chronicle's rule, every word its own: one embedding call per word, weaker order |
| D3 | `NOT text` in semantic and hybrid | **Always lexical** | Chronicle's rule: empties results on small collections (§4.2) |
| D4 | How many nearest records a semantic text selects | **100** | 1000, the library's window: text then orders but never narrows on today's collections |
| D5 | Lexical rule in Haystack | **Exact words and phrases** (Browse's, all stores) | Keep full-text search for ranked lexical: two meanings of "lexical", stemming only on PostgreSQL |
| D6 | Haystack CLI and MCP | **After the dashboards**, as its own step with its own review of the agent-facing texts | Now: larger first step, agents' results change with it. Never: agents keep the split |
| D7 | Blabber | **Query terms only** (§6) | Also attribute-only search and a message list: server work and a contract ruling |
| D8 | Chronicle | **Switch only** | Align D2, D3 and the fallback rule: a change of its kernel and contract |
| D9 | Manure | **Search tab only** (step 1) | Step 2 as well: one engine, new client contract, during the store port |
| D10 | List / Cards switch in the view bars | **Yes** | Navigation entries only: switching presentation loses the query |

## 9. Work, order, checks

| Unit | Content | Depends on | Size |
|---|---|---|---|
| H1 | Haystack server: `mode:` in the parser, analysis and completion; kernel on the three stores; the new operation; `query.md`, `api.md` | D1 to D5 | large |
| H2 | Haystack dashboard: one editor for Browse, presets and Search; cards with evidence; order toggle; notices; link migration; switch; `browsing.md` | H1's wire model, mockup confirmed | medium |
| M1 | Manure: Search tab with cards; switch | mockup confirmed | medium |
| B1 | Blabber: query terms on the search page and in the masthead field | mockup confirmed | small to medium |
| C1 | Chronicle: switch | mockup confirmed | small |

H1, M1, B1 and C1 are independent and can run in parallel in worktrees of their own; H2 starts when H1's
model is fixed. I would run it as a campaign of delegated units with one integration line (branch
`task/search-unification`), one reviewed merge into `main` per unit.

Checks, per unit:

- A failing test first for each stated rule, then the change. For H1: parser cases for `mode:` (placement,
  duplicates, spans); one contract suite for the kernel run against all three stores with a scripted
  embedding endpoint (membership per mode, negation, groups, the bound of 100, attribute terms with every
  mode, relevance order and cursors, fallback and refusal, indexing preferences, archive default); the three
  rows of the table in §4.2 as cases; codec and HTTP cases for the new operation; `search` and `retrieve`
  unchanged, shown by their existing suites passing untouched.
- Dashboards: state and query-edit cases; Chromium journeys (attributes in Search, text and `mode:` in the
  list, switch, fallback, refusal, link migration); screenshots of the implemented states beside the mockups.
- The repository's gate: `scripts/verify haystack | manure | blabber | chronicle` for what a unit touches;
  nothing in `shared/` is planned to change.
- An independent review of each unit; for H1 a deeper one (production-facing, no human reads it line by line).

What the checks do not establish: relevance quality with the real embedding model (scripted vectors show the
mechanism), and behaviour on the deployed instances. No deployment, push or instance change is part of this
plan.

Size: H1 is several days of agent work with its reviews and the three stores; the others about a day each.
I will state after H1's first reviewed slice how that estimate holds.

Risks:

- **Concurrent work.** Other sessions are changing `haystack/server` (161 commits in seven days),
  `manure/backend`, `shared/retrieval-*` and the Blabber and Chronicle stores today. This plan keeps out of
  `shared/` and of every backend but Haystack's, and makes Haystack's change additive; H1 still edits the
  three item repositories and will need rebasing.
- **The PostgreSQL relevance query** (scores, cursors) is the intricate part of H1.
- **The bound of 100** may need another value once used on real records; it is one named constant.
- The Chromium suites fail intermittently under host load (known).

## 10. Not proposed

- One grammar or one shared query-bar component for all services. The three editors are separate
  implementations (React twice, plain JavaScript once) and the dialects differ in quoting, negation and
  operators; merging them changes syntax people and agents use.
- Stemming or fuzzy matching for the lexical rule.
- Changes to what is indexed (Haystack `fields`, Manure file contents).
- Deployment.

## 11. Sources

Haystack: `haystack/docs/query.md`, `browsing.md`, `api.md`; `server/src/main/scala/haystack/query/*`,
`retrieval/HaystackRetrieval.scala`, `storage/ItemRepository.scala`, `storage/postgres/PostgresSearch.scala`,
`storage/clickhouse/ClickHouseItemRepository.scala`, `http/Http.scala`, `http/Mcp.scala`;
`web/src/Browse.tsx`, `Retrieve.tsx`, `QueryInput.tsx`, `retrieve-state.ts`, `browse-state.ts`.
Shared index: `shared/retrieval-core/README.md`, `Retrieval.scala`, `RetrievalUnit.scala`; the filter and read
views in `retrieval-postgres/…/PostgresRetrieval.scala` and `retrieval-clickhouse/…/ClickHouseRetrieval.scala`.
Chronicle: `chronicle/CONTRACT.md` ("Archive and Activity", "Relevance preference"), `web/README.md`,
`docs/drafts/20261031-shared-search-expressions.md`; `server/…/ArchiveExpression.scala`,
`ExpressionSyntax.scala`, `ArchiveIndex.scala`.
Manure: `manure/docs/query.md`, `CONTRACT.md` (CLI search amendment); `backend/…/Search.scala`,
`Catalogue.scala`, `models/*.baboon`; `web/dashboard/app.js`, `current-protocol.js`.
Blabber: `blabber/README.md` ("Search"), `web/README.md` (U18), `models/current.baboon` (`SearchRequest`),
`web/src/SearchPage.tsx`.
Earlier work this builds on: `docs/drafts/20261107-1250-unified-search-validation.md` (one expression field
in Haystack and Manure), `docs/drafts/20261117-2130-dashboard-redesign-spec.md` (view bar, lists, cards).

## 12. Progress

What has landed on local `main`, each unit after an independent review and `scripts/verify` of its service on the
commit that landed. Nothing is pushed or deployed.

| Unit | State | Landed as | Verification of record |
|---|---|---|---|
| B1 Blabber: mode, kind, sender, archived rooms and the room as query terms | landed 2026-12-05 | merge `7e7525d7e` | `scripts/verify blabber` at `7e7525d7e`, exit 0: 5 member checks built (`blabber`, `blabber-browser` 137 cases, `blabber-contract-native` 140 cases, `blabber-hm-server`, `blabber-native` 8 cases; no failure, error or skip), 11 reused |
| C1 Chronicle: List / Cards switch | landed 2026-12-05 | merge `30e163a00` | `scripts/verify chronicle` at `30e163a00`, exit 0: 4 member checks built (`chronicle`, `chronicle-web`, `chronicle-browser` 15 cases, `chronicle-account-e2e` 1 case; no failure, error or skip), 11 reused |
| M1 Manure: Search view with cards | landed 2026-12-05 | merge `441cafb9d` | `scripts/verify manure` at `441cafb9d`, exit 0: 4 member checks built (`manure`, `manure-client`, `manure-backend` 53 suites with 928 cases, `manure-native` 96 suites with 452 cases; no failure, error or skip), 7 reused |
| H1 Haystack server and H2 Haystack dashboard, together | landed 2026-12-05 | merge `6cb8ea641` and commit `7a29e85a1` | `scripts/verify haystack` at `7a29e85a1`, exit 0: 7 member checks built (`haystack-jvm` 84 suites with 1280 cases, `haystack-clickhouse-jvm` 30 suites with 406 cases, `haystack-both-stores-jvm` 27 cases, `haystack-native` 44 cases, `haystack-clickhouse-native` 44 cases, `haystack-browser`, `haystack-migrate-store-vm`; no failure, error or skip), 14 reused |

Details of H1 and H2 beyond §4. The specification is `docs/drafts/20261204-2350-haystack-find-spec.md` (every
ruling is written into it); the reader's documents are `haystack/docs/query.md` §7, `haystack/docs/api.md`
("Unified search"), `haystack/docs/browsing.md` and `haystack/server/README.md` (the measured cost on PostgreSQL
and on ClickHouse). Decided while building, by the coordinator:
- The server gained two routes, `POST /api/v1/find` and `POST /api/v1/find-analyze`. `search`, `retrieve`,
  `query/analyze`, `complete`, `capabilities`, the CLI and the MCP tools are unchanged.
- The directive is one unquoted token `mode:lexical|semantic|hybrid`, separated by the lexer's white space (space,
  tab, LF, CR), at the top level, at most one. In the unified language a `mode:` token is never an attribute's
  value: `tag: mode:lexical` is refused there; `tag:"mode:lexical"` is the tag.
- A hit of the index must name a record and a revision the store holds; otherwise the answer fails. By words the
  creator's and the current author's indexing preferences decide; by meaning the index's own rule decides.
- One answer is read at one state: one repeatable-read transaction on PostgreSQL, one unit on ClickHouse.
- A card or row shows at most one `Words` and one `Meaning` entry, one line each (different from two cards of the
  mockups).
- Dashboard: a list route holds either no column (relevance when the query has search text) or an explicit sort;
  an answer in relevance order announces a change and is reloaded when the reader asks; a refused next page of a
  query without a mode sends nothing and offers "Search again"; an edit never moves the directive; the edits
  separate terms as the server's lexer does, and a query the server reads as blank has no terms; an old Search
  link is migrated and says so; at phone widths the List / Cards switch stands in the shortcut row.

On-demand check (not part of verify), run once on the landed commit: the Haystack CLI real-server leg
(`npm run test:real` in `haystack/cli`) fails 2 of its 12 cases, and fails the same two with the same message on
`main` before this work (`9569e70ee`): `retrieve` without a mode on a lexical-only server prints its notice on
stderr, where `tests/real.acceptance.mjs:51` and `:65` expect an empty stderr.

Found and not changed (for the owner to decide; none was introduced by this work unless it says so):
1. The Haystack browser chain grew with H2: the Nix check `haystack-browser` took 290 s before and 352 s after,
   against its 460 s deadline; the dev-shell runner about 360 s of its 420 s bound. Changed afterwards, by the
   owner's decision of 2026-12-05 (inbox Q435): both bounds are sized again by the files' own rule, the check's
   deadline at 700 s and the runner's bound at 660 s, with their comments on the new measurements.
2. The CLI real-server leg above.
3. `haystack/server/tests-current/http.test.mjs`, the existing case of the oversized envelope: `write EPIPE`
   once in 13 native runs; the server answers 413 on the declared length and closes while the client writes.
4. The pinned Baboon runtime's JSON codec narrows an integer beyond 32 bits in an `i32` member (`"limit":
   4294967297` is read as 1 by `find`, `search` and `retrieve`).
5. Haystack routes deliver a failure answer without the identity check that a success gets before delivery.
6. The Haystack dashboard drops a superseded request's 401 before it is recognised as the session's end; shows
   "All N records loaded" when the last page of a relevance-ordered chain reports a larger total after an insert
   behind the cursor; offers a retry of the same cursor after `invalid-cursor`; takes an operator written without
   a space before a parenthesis (`a OR(b)`) for one term in its edits; and its structural gate holds
   `tag:<U+00A0>` incomplete although the server accepts it.
7. `haystack/docs/browsing.md` names an environment variable `HAYSTACK_BROWSER_CHECK` that nothing reads, and
   nothing reads `haystack/web/tests-browser/inventory.json`.
8. Not measured: a hybrid find at 20 000 published records on ClickHouse; vectors of a real model's dimensions
   (the PostgreSQL figures use four dimensions). On PostgreSQL at 20 000 records without a filter the index's
   approximate scan returned 45 hits, so a nearest set held at most 45 records. No test pins that the PostgreSQL
   transaction of a find is read-only.
9. All four dashboards: at 390 px the shared masthead's navigation scrolls sideways without keeping the current
   entry in view. Blabber: the member's room page overflows at 390 px for a room id of the greatest length.
   Chronicle: `activity/Overview.tsx` writes the expression parameter's name as a literal. Manure: a response
   released in the same browser task in which the address changed can render under the new address.
10. Smaller ones. The dev shell the runners use (`.#chronicle`) has no `pdftotext`, which two Manure browser suites
    call (`manure/tests/browser/editable.mjs`, `viewers.mjs`); the Nix check has it. Chronicle: no browser test
    goes Forward, so Forward to an Archive entry that was left within the pause is not exercised; in Search the
    Tab key reaches the List / Cards switch only after the shortcut row. Haystack dashboard, on the base commit
    already: "Include archived" on an empty result is hidden whenever the applied query contains the text
    `archived:`, also inside a quoted text or another term's value.

Details of M1 beyond §5 (`manure/README.md`, `manure/docs/query.md`), decided while building, by the coordinator:
- One section, one query bar, one parser and one request path serve Artifacts and Search; `#/search` changes what
  is rendered and the limit of a ranked query (the server's maximum in place of the list's 25).
- A ranked query that arrives by an address waits for Search, as before. The switch carries a submission: an
  expression that was run in the view left is run in the view entered. A submission is known by the compiled
  query and the presentation, as the list knew it by the compiled query; not by history entry.
- In Search an expression that is not blank and only repeats the defaults (`sort:created_at`) lists the catalogue
  as cards and is held as `mode:catalogue`; the empty expression shows the idle state. Artifacts is unchanged.
- The switch carries the expression in its serialised spelling, which is what the query bar of the view left
  shows after applying (`tag:x access:public` becomes `access:public tag:x`, as on the base commit).
- The origin of an artifact page (Search or Artifacts) is recorded with its history entry, for that artifact: it
  decides the current navigation entry, the back control and to which view the expression in the artifact's
  address belongs. A reload keeps it; an address opened afresh has none (Artifacts).
- Different from the mockup: a card shows one "Matched" line, because the server reports one matched field a hit.
- A defect of the base commit was corrected in code both views share: an expression with `sort:kind` or
  `sort:state` threw in the query bar and could not be applied.
- Found and not changed: a response released in the same browser task in which the address changed can render
  under the new address until `hashchange` is handled (on the base commit already); at 390 px the shared masthead's
  navigation scrolls sideways without keeping the current entry in view, and with path-mode hosting it can have no
  width (on the base commit already; Search stays reachable there through the switch).

Details of C1 beyond §7 (`chronicle/web/README.md`, "Interface"), decided while building, by the coordinator:
- "Cards" in Archive carries the text of Archive's query field when Archive itself would apply it after its pause
  (a complete expression, no composition in progress), else the applied expression. "List" in Search carries the
  submitted expression, never a draft, and leaves Archive its own column order and relevance preference.
- An address that differs from Archive's state when Archive is shown again is an arrival and is applied (an
  explicit argument of the route-sync hook; Search and Activity keep their rule). Consequence, accepted: Back to
  an Archive entry that was left within the pause shows that entry's expression, and the text typed in that last
  moment is not applied. The session page's link to its list follows the list's retained route, as the masthead's.
- Different from the mockup: at phone widths the counter of Archive and of Search has a row of its own, and the
  switch stands on the next row.
- With no applied expression "Cards" leads to Search without one: a retained search with an expression is dropped
  and the intro shows; a retained blank submission stays.

Details of B1 beyond §6: the dialect, the compiled request, the shortcut row and the checks before sending are in
`blabber/web/README.md` ("Search"). Decided while building, by the coordinator: an inserter pressed while the draft
holds a term of that name selects the term's value; the two scope buttons always stay and the administrator's chip
follows them; the row is disabled while the field is; the search page's excerpt, marks and semantic-match note use
the decoded text of quoted tokens while the raw spelling is sent; room ids of the greatest length do not overflow
the search page at 390 px. Found and not changed: the member's room page overflows at 390 px through the
composer's room chip for such an id.
