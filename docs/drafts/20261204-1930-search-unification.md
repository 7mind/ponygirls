# Search unification: one query string, two presentations

Status: **approved by the owner on 2026-12-04 with every recommended option of §8 (D1 to D10) and with the
mockups as shown; all five units landed on local `main` on 2026-12-05** (the owner lifted the hold of
2026-12-04 on the same day). §12 lists what landed, what was decided while building, and what was found and
not changed; the follow-ups of that list were swept on 2026-12-05 (§13). Nothing of this repository is pushed or
deployed; D6's later step (the Haystack CLI and MCP tools) is not started. Base commit of the plan `bcf3ffee9`
(main, 2026-12-04).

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

Found and not changed (for the owner to decide; none was introduced by this work unless it says so). This is the
list as it stood when the five units had landed; §13 says what became of each item in the sweep of 2026-12-05 and
holds the list as it stands now:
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
9. Haystack, Chronicle and Manure (Blabber's masthead has no navigation strip; "all four dashboards" stood here
   and was wrong): at 390 px the shared masthead's navigation scrolls sideways without keeping the current
   entry in view. Blabber: the member's room page overflows at 390 px for a room id of the greatest length.
   Chronicle: `activity/Overview.tsx` writes the expression parameter's name as a literal. Manure: a response
   released in the same browser task in which the address changed can render under the new address.
10. Smaller ones. The dev shell the runners use (`.#chronicle`) has no `pdftotext`, which two Manure browser suites
    call (`manure/tests/browser/editable.mjs`, `viewers.mjs`); the Nix check has it. Chronicle: no browser case
    exercises Forward to an Archive entry that was left within the pause (other cases do go Forward, in `shell.mjs`
    and `session.mjs`; "no browser test goes Forward" stood here and was wrong); in Search the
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

## 13. The follow-ups sweep (2026-12-05)

The owner asked for the list of §12 ("found and not changed") to be dealt with in one sweep. Each unit had a writer
in a worktree of its own, an independent reviewer on another model family, one round of corrections and the
reviewer's check of them. Where a check opened a finding in a correction, the coordinator took the correction out
again or narrowed the claim (said below where it happened) and read the result itself; there was no further round.
The sweep's branch was verified at `d4220c8c1` on 2026-12-05: `scripts/verify blabber`, `chronicle`, `manure`,
`haystack` and `all`, each exit 0 (built there: `manure-native`, 98 suites and 457 cases, and
`haystack-clickhouse-vm`; the other members reused). A first verification, at `d381ab169`, had passed for Blabber
(5 members built, `blabber-browser` 147 cases), Chronicle (4 built, `chronicle-browser` 16 cases) and Haystack (12
built: `haystack-jvm` 87 suites and 1 362 cases, `haystack-clickhouse-jvm` 32 and 444, both native lanes 46 cases,
the browser chain) and failed for Manure and for `all`, both at one assertion of a check of this work's own unit M1
(13.2, "Test tooling"). It was not run again for a pass: the cause was shown and the check corrected first. The
branch with `main` merged in landed on local `main` as `f6cc24c42` at 20:44 UTC, and that tree was verified after
the landing: all five targets exit 0 (built: `blabber-contract-native` 140 cases, `blabber-contract-suite` 637,
`chronicle`, `chronicle-account-e2e`; the rest reused). The measurements' documents (13.6) were verified with
`scripts/verify haystack` at `b796ccb91`: exit 0 (`haystack-browser` built, 20 members reused). The landing of those
documents and of this section is verified after it; that result is in the Haystack record
`ponygirls:handoff-task-search-unification`.
Nothing of this repository is pushed or deployed. In the Baboon repository a branch was pushed and a pull request
opened, at the owner's request (13.1, item 4).

### 13.1 What became of the list of §12

| Item of §12 | Now | Where |
|---|---|---|
| 1. The browser chain's bounds | done before the sweep (inbox Q435) | |
| 2. The CLI real-server leg, 2 of 12 failing | corrected: the two cases expect the notice on stderr, word for word; the leg passes 12 of 12 | `haystack/cli/tests/real.acceptance.mjs` |
| 3. `write EPIPE` at the oversized envelope | corrected at its cause in the server (13.2) | `haystack/server/src/main/scala/haystack/http/Http.scala`, `haystack/docs/api.md` |
| 4. The Baboon codec narrows integers | corrected in Baboon for its nine languages. Pull request 7mind/baboon#116 (https://github.com/7mind/baboon/pull/116) was opened on 2026-12-05 from 23 commits, at the owner's request; by the owner's decision Scala also writes and reads map keys of `u08`, `u16` and `u32` unsigned. Its pre-push run on the developer's host failed in three Kotlin compilations, whose compile daemon ran out of heap under a load of 250, and a control run of those and of the actions that had not started passed on the same commit; when this was written the pull request was open, six of GitHub's eight checks had passed and two were running. It reaches this repository with a Baboon release and a new pin; neither is done | the Baboon repository |
| 5. A failure answer without the last identity check | corrected for every route that uses the shared helpers and for `/mcp`; not for the legacy logout (13.3) | `Http.scala` |
| 6. The Haystack dashboard, five things | four corrected (the counter, the foot after a refused cursor, the edits' reading of terms, the gate's white space); the superseded request's 401 is not (13.3) | `haystack/web/src` |
| 7. The variable nothing reads and `inventory.json` | the sentence and the file are gone; the README of the browser tests describes the runner as it is | `haystack/docs/browsing.md`, `haystack/web/tests-browser` |
| 8. What was not measured; no pin of the read-only transaction | the pin exists: a case fails when `READ ONLY` is taken out of the statement. The measurements: 13.6 | `PostgresFindTest.scala` |
| 9. The masthead at 390 px, Blabber's room page, Chronicle's literal, Manure's answer under a new address | all corrected (13.2). The masthead in Haystack, Chronicle and Manure: Blabber has no navigation strip, and "all four" in §12 was wrong | |
| 10. The dev shell's `pdftotext`, Chronicle's Forward and order of focus, "Include archived" | all done (13.2). Of Forward only the one case was missing: the sentence of §12 that no case goes Forward was wrong | |

### 13.2 The corrections, as they hold now

**Haystack server.**
- A request body that is refused as too large is read and dropped before the answer, at most four times the limit
  (12 MiB for the limit of 3 MiB) and within the 30 seconds a body has. The HTTP server (http4s Ember) ends a
  connection whose request body was not read to its end, and that reset a sender that was still sending. Three
  refusals are answered at once, the body unread: a declared length beyond that bound; a request that expects
  `100 Continue`, which Ember never sends, so that its sender is waiting and not sending; a body that is read before
  an identity is admitted (the legacy `login`). A case on a raw socket pins it: on the base it failed 200 of 200
  with a declared length of 12 MiB and 110 of 200 with a chunked body.
- The reading of a body and a handler that waits are each followed by a check of the captured identity, also when
  they fail: a caller revoked meanwhile is answered `unauthorized` whatever the failure would have said. A check's
  failure is the answer and no later check replaces it. What the request's head alone refuses (the query, the
  content type, a declared length that is refused unread, `/mcp`'s `Accept` and protocol version) is answered with
  no check after it.

**Haystack dashboard.**
- After a refused continuation cursor (`invalid-cursor`) the foot offers **Search again**, the first page, in place
  of the same page; while a reload that was refused so stands, **Records changed · Show** is not offered.
- The counter says "All N records loaded" only when the last page's total is the number loaded; otherwise it keeps
  both counts ("42 records · 41 loaded").
- The edits (the shortcuts, a conjoined filter, the `mode:` inserter) read a query's terms from a port of the
  server's lexer (`tokensOf` and `termsOf` in `query-edit.ts`). An operator and a parenthesised group are terms of
  their own also where nothing separates them (`a OR(b)`, `"a"OR b`); a name without a value takes the next word or
  string as its value; a minus begins a term. An edit that removes a term cuts that term and one separator and
  leaves every other character as typed. A conjoined filter never puts a directive into parentheses: an old Search
  link whose text held a `mode:` term was migrated to a query the server refuses, which was a defect of H2. A query
  is blank as the server's `trim` reads it, and the structural gate judges white space as the lexer does. What the
  dashboard takes for the directive did not change.
- **Include archived** on an empty result is offered when the applied query passes the gate and the server reads no
  archive selector in it (`Query.hasArchiveSelector`): it is hidden for `status:archived` and shown for
  `tag: archived:true`, where `archived:true` is a tag's value.
- On a record's page a 401 that answers the read of a link's target ends the session; it was shown as "No record
  has this key". A list that is gone applies no analysis that answers late.

**The masthead's navigation strip (Haystack, Chronicle, Manure).** Where the navigation does not fit it is a strip
that scrolls sideways. Its current entry is brought into view on four occasions: after a load, when another entry
becomes current, when a badge or a dot moves the entries behind it, and when the strip's own box changes its size
(a phone turned). Nothing else moves the strip: a navigation that keeps the entry current leaves it where the
reader scrolled it. Only the strip's scroll offset is set; `scrollIntoView` moved the document in two states.

**Manure with path-mode hosting** (the owner's choice among pictured candidates, inbox Q449). In a window of
1100 px and narrower the hosting chip shows its warning icon and the connection pill its dot; the labels stay in
the document as the controls' names. Before, at 390 px the strip had no width and the document was 440 px wide,
and at 721 and 800 px the document was 846 px wide. The pictures: Manure artifact
`1807e2d89414a910494049035e95e3e6`.

**Blabber.** A room id of the greatest length (63 characters) no longer makes any of these wider than its box: the
composer's room chip in both its states, the open room switcher in windows up to 720 px, the dialogs that name a
room (Join, Archive, Remove; there the id wraps and is read whole), and the masthead's row, whose switcher button
now gives way. A label that is cut has the whole id as its `title`.

**Chronicle.** A browser case goes Forward to an Archive entry that was left within the pause of its query field.
In Search the bar with the counter and the List / Cards switch stands between the query bar and the shortcut row
in the document, so that Tab follows the screen; the appearance is unchanged (205 of 205 pictures identical by the
writer's comparison). `activity/Overview.tsx` names the expression's parameter by the router's constant.

**Manure.** An answer is rendered, and acts on the page, only under the route it was asked for (one rule,
`routeIs` in `app.js`): the lists, the cards, the ranked search, an artifact's page with its files and progress,
the re-read after an unconfirmed delete, the redirect after a confirmed delete, the grant of an artifact's
content, and the files' fallback for a folder that does not exist. Under an account page the workspace keeps its
route, and an answer that arrives then is there when the reader returns; the Search view used to discard it and
then showed "No matches" for a query that matches, or searched without end.

**Test tooling** (a unit the coordinator added: each of these failed or broke a run during the sweep, and each was
reproduced with certainty before it was corrected; no assertion or time bound changed, no retry was added).
- `haystack/web/tests-browser/quick-preview.mjs`: Chromium loads a failed page again by itself (1 s after the
  failure, then 5 s and 30 s later), and such a load interrupted the leg's own navigation after the preview's
  restart. The leg now leaves Chromium's error page before it starts the preview again. The same leg takes a port
  whose companion (the port + 100, where `quick-ui.sh` runs its PostgreSQL) is free as well.
- `haystack/scripts/test.sh browser` builds the package (`nix build .#haystack`) whose web root its restart leg
  serves; in a tree whose dashboard was never built by Nix it failed with `ENOENT`.
- `manure/tests/browser/dashboard-ux.mjs`: the check of the preselected suggestion waits for the `select` event of
  its own fill before it chooses with the arrows.
- The dev shell (`.#chronicle`) has `pdftotext`.
- `manure/tests/browser/search-cards.mjs`, a check of this work's own unit M1 ("an origin recorded for another
  artifact is none"): it took the fourth card for that other artifact, and the artifact it must differ from can be
  the fourth card, because the catalogue orders artifacts created within one second by their ids. Shown: 1 of 13
  runs of the unchanged check failed so, with the fourth card printed as that artifact, and the check fails
  whenever the two are made the same. It now takes a card that is another artifact; the assertion is unchanged.
  Any verification of Manure since unit M1 landed could fail at it.
- `haystack/server/README.md` gives the transport suite's 46 cases (it said 42 at three places).

### 13.3 Not corrected, with the reason

- **A superseded request's 401 in the Haystack dashboard** (the first thing of item 6). Two attempts each opened
  another defect, so the five places are as they were before the sweep. Testing for the 401 before the
  supersession made a late 401 of a replaced account's request end the other account's session; retiring the old
  session's requests at `account:changed` made a late analysis apply an unvalidated draft, and made a valid answer
  read "request belongs to a superseded session" when the same account is confirmed again. A correction has to
  satisfy three things together: a 401 ends the session its request was made under and no other; the workspace's
  handlers are retired when the account changes, not when the new identity is verified; a confirmation of the same
  account reloads what was in flight. That is a design of what the workspace does when the account in the document
  changes.
- **The legacy logout of Haystack** answers a failure with no identity check after it. Its transaction refuses by
  its own checks, and a check after such a refusal could replace a 401 with a 503. A correction has to keep the
  transaction's own refusal and check an operational failure.

### 13.4 Decided while building, by the coordinator (the owner may overrule)

- Haystack server: the factor four of the bound of a refused body is a judgement, not a measurement.
- The masthead's strip follows the current entry, not the address. "After every navigation" was tried: a
  transcript of Chronicle rewrites the address while the reader scrolls, and the strip then moved back under the
  reader's hand.
- Blabber, the masthead's row: in a band of window widths as wide as the row's right padding (16 px for each id;
  761 to 776 px for `release-coordination`) a label that was whole, because the row's last control stood inside
  that padding, is now cut by up to 16 px. It is a commit of its own (`924bf07de`).
- Haystack dashboard: two complete operands written without a space (`"x"archived:true`) are still one term to the
  edits, as before; the reviewer counted it against the point. A query whose tag's value is shaped like a keyword
  (`tag: OR`) gets no offer of **Include archived**, because the structural gate refuses such a query, as
  `haystack/docs/query.md` says.
- Manure: a ranked query whose answer was refused for the route waits for Search again ("Not searched"). The
  dashboard calls the model only on Search or Refresh; a mark that asked again on return was built and taken out.
- Manure with path-mode hosting: the rule is bound to path-mode hosting, as the owner's answer says. The same chip
  labelled "Isolation unknown" (a failed read of the capabilities) is not covered, see 13.5.
- Two writers' final runs of a whole part failed once each, in checks their units did not touch (the preview leg;
  Manure's check of the preselected suggestion). Neither was run again for a pass; both causes are corrected under
  "Test tooling".
- The landing. The sweep was verified on its branch, then `main`, which other sessions had moved meanwhile, was
  merged into it and the result landed; the landed tree was verified after the landing and not before it, because
  `main` moved faster than a verification runs.

### 13.5 Found and not changed (the list as it stands; for the owner to decide)

Haystack server and deployment:
1. The legacy logout, 13.3.
2. Refusals that precede the body other than `too-large` (a wrong credential, another content type; inferred for
   the rate limit and the version) leave the body unread, and a sender in mid-body is reset.
3. The proxy's limit for Haystack's `/api/` is `client_max_body_size 2m` (`nix/hm/agentic-services-server.nix`),
   below the server's 3 MiB: a document between the two is refused by nginx, not by the server. Read, not run.
4. Chronicle, Manure, Blabber and the shared account plane answer a failure that follows a wait without a last
   identity check, as Haystack did. From a reading; four of its citations were read again.
5. The transport suite's reverse-proxy fixture throws `ERR_HTTP_HEADERS_SENT` when a reset follows the answer's
   head. A scheduler whose timers fire on demand exists twice in test sources (`AccountPlaneContract.scala`,
   `RefusedBodyHttpTest.scala`).

Haystack dashboard:
6. The superseded request's 401, 13.3. Related, on the base already: a close of the earlier account's live socket
   with code 4401 between `account:changed` and the answer of `whoami` ends the other account's session.
7. The retry of an uncertain write shows a 401 as "Replay did not complete: not authenticated", and nothing takes
   it for the session's end. A 401 of the profile request is read as "not an administrator".
8. Two complete operands written without a space are one term to the edits (13.4). The cards' idle test and the
   text of the empty result test a blank query with `trim()` at five places.

Mastheads and narrow windows:
9. Manure, the chip "Isolation unknown" under either hosting: the document is 434 px wide in a window of 390 px
   (the strip has no width) and 840 px wide at 721 and 800 px. The rule of path-mode hosting would cover it with
   one more word in its selector.
10. Manure, a user name of the greatest width (32 characters, shown up to 240 px): the masthead is wider than a
    window of 721 or 800 px under either hosting (the document is 875 px wide with subdomain hosting, and 823 px
    with path-mode hosting after the change, 1026 px before it).
11. Manure: the connection pill has no tooltip, so as a dot it shows its state by its colour and in its popover
    only. At 360 px with an applied expression the document is 375 px wide (cause not looked for).
12. The strip of all three dashboards scrolls vertically by 1 px where it scrolls sideways. A font that arrives
    after the strip is rendered is not followed (not reproduced). Chronicle's theme warning leaves the strip
    60 px at 390 px.
13. Blabber: the open room switcher overflows the document at 721 to 869 px for an id of the greatest length (a
    bound there needs the brand's rendered width as a constant); with a classic scrollbar the open menu leaves the
    document 7 px too wide; the chip of an unavailable room overflows at 320 px; the masthead's row without a
    current room overflows below 316 px.
14. Chronicle: `.search-bar::before{display:none}` in `search.css` matches nothing.

Manure dashboard:
15. The same tags in another order are two routes. The metadata re-read after an unconfirmed update is dropped
    under an account page and made again on return. The files' fallback overwrites an expression that was changed
    in the artifact's address in the very task of the release. A tab opened by an Open link is not sent to the
    content if the reader left before the grant came. A 401 replaces any address.
16. The list's notice of an unconfirmed delete is seen only if the re-read answers after the list has loaded, and
    never when the reader was on another artifact's page.
17. After a ranked query's answer was refused, the notice reads "Press Search to run retrieval. No model query has
    been sent."; one was sent. The same notice stands on the base wherever a ranked list's results are not held.
18. The query field builds its suggestions again on every `select` event, and the browser sends one a frame after
    the dashboard's own `setSelectionRange` when a suggestion is inserted anywhere but at the end of the text. Two
    keys within one frame (Enter, then an arrow) lose the arrow's choice; a press with the pointer moving on within
    the frame leaves the highlight on another suggestion than the one under the pointer until the pointer moves.

Test tooling:
19. Between the preview leg's release of its two ports and `quick-ui.sh`'s own test of them another process can
    take either. A direct run of `haystack/scripts/test-browser.sh` without `HAYSTACK_PROXY_CONFIG_FILE` still
    needs the package built first.

Retrieval and indexing, beside the three findings of 13.6 (from the measurement unit's report):
20. On PostgreSQL the index's bounded count, which decides between the exact and the approximate scan, reads every
    vector in the scope (0.26 to 0.32 s for 50 000 chunks of 768 dimensions).
21. Workers that publish side by side mostly find nothing to claim: 60 530 empty rounds for 20 000 publications
    with 32 workers in the measurement's loader. In the product a worker that gets nothing sleeps and asks again.

Baboon's test setup (its repository):
22. `test/conv-test-kt/gradle.properties` and its KMP sibling ask for a Kotlin compile daemon of 2 GiB
    (`kotlin.daemon.jvm.options`); every daemon that served them ran with 512 MB, and under a load of 250 one ran
    out of heap in three compilations of the pre-push run (13.1, item 4).

### 13.6 The measurements of item 8

Taken on 2026-12-05 at commit `cff132175`, with synthetic vectors of 768 dimensions (the deployed dimension), on
servers the measurement owned, on the shared and loaded host; no vectors made by a model were used. The figures with
their conditions, and what was not measured, are in `haystack/server/README.md`: "The unified search on PostgreSQL"
and, under "Storage on ClickHouse", "The unified search". The same items and queries on both stores (five chunks an
item); medians in milliseconds, a page of 20 records. The ClickHouse stores of 5 000 and 20 000 items were
published by the index's own calls and not by the worker (a store so published answered as the worker-published
one at 1 000 items, by what the probe prints):

| Query | PostgreSQL, 1 000 | PostgreSQL, 20 000 | ClickHouse, 1 000 | ClickHouse, 5 000 | ClickHouse, 20 000 |
|---|---|---|---|---|---|
| attributes only (`tag:t7 AND status:actual`) | 1.5 | 16.4 | 56.0 | 135 | 541 |
| lexical (`mode:lexical word123`) | 7.1 | 118 | 84.0 | 270 | 934 |
| hybrid (`word123`) | 102 | 810 | 204 | 502 | 1 643 |
| hybrid with a context the index cannot filter (`word123 tag:t7`), with evidence | 1 362 | 7 578 | 870 | 2 867 | 7 658 |
| eight such search texts, with evidence | 21 609 | 55 887 | 6 998 | 18 693 | 55 006 |

The figures of §12 and of the earlier sections of that README were taken with four dimensions; the 20 000 items on
ClickHouse were not measured with four.

Three findings came out of the measurements. By the owner's decision of 2026-12-05 they are handed to the session
that works on the embedding models and on the shared retrieval code, and nothing was changed for them here. Each has
a Haystack record with its conditions, its figures, its reproduction and the corrections that can be seen; the
reports, the tables, the SQL reproductions and the harness are the Manure artifact
`7c113f86688ae83d070e38598a9e1bf7`.

1. **A nearest set can come back short, or full and not the nearest** (PostgreSQL; record
   `ponygirls:fact-pgvector-identical-vectors-short-or-wrong-nearest-set`). Where many published chunks share one
   vector (each tag of a record is a chunk of its own, and equal texts have equal vectors) and a query's scope holds
   more than 20 000 published chunks, the approximate scan can return one such group's rows and no others. Observed
   through `find`, in stores of 20 000 records published by one worker: 50 records and `total` 50 where the nearest
   100 are those 50 and 50 others (a tag on 1 000 records, 950 of them archived afterwards); and, where three of an
   item's five chunks are tags, 100 records for the text of a tag on 400 records, each scored by a chunk that is not
   that tag's, two of them among the exact nearest 100, while 267 records in scope have a chunk at distance 0.
   Nothing in the answer tells the caller. With the tag on 300 records every scan came back full. The 45 hits of
   §12's item 8 were a property of that measurement's four-dimensional vectors and not of the dimension. Why a group
   closes is inferred from pgvector's sources; the graph was not read.
2. **From the sixth execution of the index's page statement in one find, a page cost about seven times more**
   (PostgreSQL, 1 000 records, 768 dimensions; record
   `ponygirls:pitfall-pgvector-text-parameter-cast-generic-plan-slow-page`): 48 to 55 ms, then 336 to 409 ms. The
   later executions are planned by a generic plan, in which the cast of the query vector from its text runs for
   every row of the scope. A find meets it when it reads more than five pages: a context the index cannot filter,
   or several search texts (21.6 s for the eight texts above, against 7.0 s on ClickHouse). At 20 000 records it was
   not met. The statement is the shared adapter's.
3. **The largest find took 53 to 57 s at 20 000 items** (record
   `ponygirls:fact-haystack-find-worst-case-cost-at-20000-records`): eight search texts with a context the index
   cannot filter read 80 pages, the most a find reads. On ClickHouse the five calls took 52.9 to 56.7 s from call to
   answer, where a read later than 60 s after the unit's opening read fails; on PostgreSQL 55.9 s (the median of
   five). None failed. The bound of eight search texts is the specification's (D5); with ten pages a text it sets
   this cost.
