# Browsing records

Browse, Attention inbox, Archive, Upstream activity, and Skill candidates use
one scrollable table. Workspace navigation is in a wrapping toolbar, not a
sidebar. The header keeps account identity, Settings, Sign out, and live
connection details together; the activity namespace stays visible on mobile.
Columns show the record title and item id, project, type, status, priority,
attention, tags, modification details, and revision. On narrow screens each row
reflows into labeled metadata, keeping every field and sort control available
without horizontal scrolling or clipped values.

Sign in with your account username and password. Settings manages account API
tokens through the shared account dialog; API tokens are not browser sessions.

A query with search text (words or phrases beside its attribute terms) is
answered in **relevance order** while no column is in force. A query without
search text is ordered by the column in force, or by Modified, newest first,
while none is. Select a column heading to
sort the **complete search result** by that column, then select it again to
reverse direction. A column order is never relevance. Modified time defaults to
newest first; revision is numeric. Other metadata is literal, case-sensitive
UTF-8 order (priority labels are arbitrary strings, not a fixed severity
scale). Tags are displayed but are not a sort key. Project and item break ties
deterministically.

While the answer names a search mode, **Result order** beside the shortcuts
says which order is in force: **Relevance**, or the column with its direction.
With no column in force its second option reads **Modified** and gives
Modified, newest first. Under a relevance-ordered answer no column heading is
marked.

Results load in batches of 20 as the bottom of the table approaches. The header
stays visible while scrolling. There are no page numbers or Next/Back controls.
In relevance order the counter names all the records the query selects and how
many are loaded ("41 records · 20 loaded"); in column order it says what is
loaded and whether more follow ("20 loaded · more available"); at the end, "All
N records loaded". At the end of a relevance-ordered list whose last batch
names another number of records than are loaded, the counter keeps both counts
("42 records · 41 loaded", "40 records · 41 loaded"): a record entered the
result behind the consumed cursor, or a loaded one left the result, and the
list shows that only when it is searched again.

Changing the query or the order restarts the list. The query, the column and
its direction live in the URL fragment (`#/<list>?q=&sort=&direction=`; without
`sort` no column is in force), including for the inbox, so reload and browser
navigation restore them. Unsubmitted search drafts are not applied by sorting.
This is a live view, not a snapshot, and a live notification never resets a
list. In column order an untouched first page reloads in place, and a list the
reader has scrolled or extended shows **Records changed · Show**, which reloads
the loaded rows in place. An answer in relevance order is never reloaded by
itself: that would ask the embedding model at every change of any record and
reorder the rows under the reader. It shows **Records changed · Show** when
records may have changed since it was read: a record changed, or the live
connection came back after it was not live for a time. The replacement of a
connection that stayed live, and the first connection after the page loads,
announce nothing. A view that shows no answer because its search failed asks
again at every live notification, whatever its query. If records move across an
already-consumed cursor because of concurrent changes, a record can be missed
or met twice until the list is searched again. Duplicate record keys are merged
rather than displayed twice.

A failed next-batch request preserves the loaded rows, and automatic loading
stops: no failure triggers a request by itself. What goes on from it depends on
the failure. After an outage, and after the refusal of a mode the query names,
**Retry loading records** asks for the same batch again with the kept
continuation cursor. After the refusal of a batch of a query that names no mode,
and after the refusal of a continuation cursor itself (`invalid-cursor`, also
in a reload of the loaded rows), the same batch is not offered again: **Search
again** asks for the query from its first result (see "Search text, modes and
the cards"). While such a failure of a reload stands, **Records changed ·
Show**, which would repeat the reload, is not offered either. Responses from
superseded searches or sort orders cannot replace or append to the active
result set.

## Search text, modes and the cards

Browse, its four presets and **Search** have one query editor and one server
operation (`POST /api/v1/find`, [`api.md`](api.md)). The language is the one of
[`query.md`](query.md): attribute terms, search text and the search mode in one
expression. Search has no control beside the field: a project is `project:`,
archived records are `archived:all`, the mode is `mode:`.

Search text is searched by its words and by meaning (**hybrid**) unless the
query says otherwise with one top-level term: `mode:lexical` (every word must
occur), `mode:semantic` (the nearest in meaning) or `mode:hybrid`. The shortcut
row inserts `mode:` (in a query that already has the term it selects its value
instead), and the editor completes `mode:` and its three values. A filter
shortcut never moves the term: in a query that has it, the shortcut's term is
appended after the query. Above
the results a line names the mode that answered, whether the query named it,
and what it selects: "Mode hybrid (default) · records containing every word,
and the 100 nearest in meaning", or "(chosen)" for a mode the query names. A
query without search text has no mode, and its `mode:` term changes nothing.

The server chooses the default. Without a `mode:` term it answers in hybrid
mode when it offers that, otherwise lexically, and the dashboard then shows
"Hybrid search is not available on this server: <reason>; showing lexical
results" under the mode line; the same when the query's embedding fails. A
mode the query names is never replaced: when the server refuses it, the view
shows the mode, the server's reason and **Search lexically instead**, which
rewrites the term to `mode:lexical` in the visible query and applies it. When a
later batch is refused, a query that names its mode keeps the loaded results
under the same refusal, which also offers to load that batch again; a query
that names none keeps them under the server's reason and **Search again**,
which asks for the query from its first result and replaces the results with
that answer's. The refusal itself sends nothing, and a batch of another ranking
is never appended. While
records are not yet indexed, "N records are not yet indexed for semantic
search; results may be incomplete" is shown.

A record is found by its words only while its creator and the author of its
current revision allow indexing. By meaning it is found through the revision
that is indexed, while the creator and that revision's author allow it: a later
edit by an account that disallows does not hide the indexed revision, and the
result says which revision matched. Attribute terms, the ordinary listing,
direct record access and revision history do not depend on the indexing
preference. Disabling indexing deletes nothing from the index.

**List** and **Cards**, in the view bar (in the shortcut row on a phone), are
two presentations of the applied query. Cards opens Search with the query of
the list (`#/search?q=`); List opens Browse with the query of the cards.

- In the list, a row found by search text shows under its key the first reason
  it matched: `Words` or `Meaning`, where (title, description, tags, or a
  pointer into fields), and an excerpt with the matching words marked.
- A card shows the title (opens the record; Back returns to the search with
  its query, loaded results, scroll position and focus), the key, type,
  project, status, tags and modification, the score, and one line for each
  reason: at most one `Words` and one `Meaning`. A `Meaning` line names the
  revision that is indexed, and says so when it is not the current one
  ("revision 3 · the current revision is 4"). A record without a reason shows
  the beginning of its description.
- The cards have no column order: with search text they are in relevance
  order, without it "No search text: ordered by Modified, newest first".
- Before a query is applied Search requests nothing and offers four examples;
  an example fills the query bar, and Enter or Search applies it.

An excerpt is at most 240 characters, shown as plain text. A changed query is
checked by the server before it is applied; an invalid one is not applied, and
the list keeps the previous query's rows. When the server refuses the applied
query itself, on a first batch, a later one or a reload, its diagnostics are
shown on the query and the results are cleared. A link of the earlier Search view
(`#/search?q=&mode=&project=&archived=`) is rewritten once into one visible
query: the old text in parentheses, then `project:`, `archived:all` and `mode:`
as terms. An old text in which the query language reads a `mode:` term is not
put into parentheses, where the server would refuse that term: the terms follow
it. The old text was web-search syntax, and the query language can read
it otherwise (`type:todo` is an attribute term, not two words): a link that
carried a text shows a notice that it was made for the earlier Search and that
its text is now read as a query; what the language refuses gets the server's
diagnostics. A link that cannot be composed runs nothing and says so.

## Checks

From `haystack/`:

```bash
npm run typecheck
npm test -w web
# Built UI + disposable test PostgreSQL + Chromium; see operations.md.
npm run test:browser -w web
```

`web/tests-browser/browse.mjs` checks real scrolling, global sort order,
keyboard activation, URL reload, mobile overflow, stale in-flight requests,
append retries, and tag-filter navigation. For `web/tests-browser/run.mjs`,
`HAYSTACK_FIREFOX` selects a Firefox executable explicitly instead of
`HAYSTACK_CHROMIUM`; there is no automatic browser fallback. Use a runtime
compatible with Playwright.
The local HTTP fixture injects delayed and failed search responses; production
server code has no fault-injection hooks.

`web/tests-browser/find-controlled.mjs` checks the list and the cards against
controlled answers of the unified search (the React UI in Chromium; `find`,
`find-analyze`, completion and the live socket answered by the script): the
requests of every interaction, the order controls, the List and Cards switch,
the mode line and notices, a refused mode, a refused later batch and a refused
cursor, the counter at the end of a list, the offer to include archived records
on an empty result, what a live change does, and an old Search link. It needs
no server.

`web/tests-browser/find.mjs` checks the unified search against two real
servers: one configured with a loopback stub embedding endpoint started by the
script (`embedding-stub.mjs`, deterministic vectors, requests recorded, no
external network) and one lexical-only. It covers attribute terms in Search,
search text and `mode:` in the list, both order controls, List and Cards with
the record round trip, the lexical notice on the lexical-only server and with
the stub stopped, the refusal of a mode the query names and **Search lexically
instead**, a refused later batch with and without a `mode:` term, an old Search
link, and a live change under a relevance-ordered answer with the pending
notice.
