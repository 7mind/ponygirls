# Shared Models view

The "Models" view of the four dashboards (Chronicle, Haystack, Manure, Blabber): which embedding model the service
uses, what its index holds of that model, the models before it, and how the calls went. It shows what
`GET /api/models/v1` and `GET /api/models/v1/history/<range>` answer (`shared/model-http/README.md`, "The answer").
Plain JavaScript modules and SVG: no framework, charting library or browser-side build step. The standalone Baboon codec bundle is checked in.

| File | What it is |
|---|---|
| `models.js` | The view: `installModelsUI({document, window, fetch})` returns `{dispose()}`; the file's last line installs it for the page |
| `models-client.js` | The DOM-free part, also run under Node: reading and refusing answers, the states as descriptions, scales, labels, a chart's geometry, formats, the refresh |
| `models-ueba.js` | Generated ESM bundle for the shared `ponygirls.models.api` protocol and the dashboard's local projection |
| `models.css` | The view's rules, tokens only (`shared/ui-web`); loaded after `components.css` and `account.css` |
| `dev/` | The harness: a static server with Manure's dashboard policy, a fake of the plane, scenarios, captures, the mockups' data |
| `tests/` | `models-client.test.mjs`, `census.test.mjs` (node:test), `browser.mjs` (pinned Chromium), `e2e/view.mjs` (one scenario for a real dashboard) |

The design, with the reasons and the readings it rests on, is
`docs/drafts/20261205-0030-embedding-models/v2-models-web-design.md`.

## Host contract

- **Files.** A host serves `models.js`, `models-client.js`, `models-ueba.js` and `models.css` beside each other at its origin's root,
  links `models.css` after `account.css` and loads `<script type="module" src="/models.js">` **after**
  `/account.js`. The module needs `tokens.css`, `components.css` and `<html data-app>` (`chronicle`, `haystack`,
  `manure` or `blabber`; another value is refused).
- **Routed outlet** (Haystack, Manure, Blabber). While signed in the host renders
  `<div data-models-outlet="routed" hidden></div>` as a sibling of its `<main>`. On a fragment that starts with
  `#models` the module sets `data-models-open` on the outlet's parent (`models.css` then hides the sibling `main`
  elements, which stay mounted), shows the outlet, renders `div.page.page-narrow` with the page head and the view,
  and dispatches `models:route` on `document` with `detail.open: true`. On any other fragment it undoes all of it and
  dispatches `detail.open: false`. **A host's router must ignore fragments that start with `#models`**, as it ignores
  `#account`. The selected range is not in the address. **The routed outlet stays a child of the same parent while
  the view is open**: the mark that hides the host's mains is on that parent, and it is taken off when the view
  closes.
- **Embedded outlet** (Chronicle). The host renders `<div data-models-outlet="embedded"></div>` inside a page of its
  own, where and while it shows that page. The module renders the page head and the view into it and works while the
  outlet is in the document and has a box. It owns no fragment, hides nothing and dispatches no event. It replaces the
  outlet's children and never its attributes, so the host may lay the outlet out (`class="stack-lg"`).
- One outlet a document. Two, or another value of the attribute, throw.
- **The entry** is the host's: a plain link `<a class="menu-item" role="menuitem" href="#models">` with the icon
  `activity` and the text "Models", in a group of its own between the account entries and "Sign out".
- **What the module takes from the host** is the outlet, `data-app` and `window.fetch` (taken when the module is
  evaluated, so a host that observes its fetch counts these requests). It asks `/api/models/v1` at the origin's root,
  with the session's cookie and `Accept: application/x-baboon-ueba`, and sends nothing else. A structured answer,
  including a refusal, must be one complete compact UEBA value of that type, at most 4 MiB. A malformed or proxy
  response cannot invalidate a session or report a store outage. The index's unit word, the words
  of its third figure and the sentences that differ by service come from `APP_TEXT` in `models-client.js`, by
  `data-app`.
- **Signed out** there is no outlet: nothing is rendered or asked; the view opens when the outlet appears. On 401 or
  403 the view shows "Your session is no longer authorized. Sign in again.", ends the automatic refresh of that
  resource and dispatches `account:invalidate` on `document`.
- **Leaving** (another fragment; an embedded outlet removed): the requests in flight are aborted, the timers
  cleared, the observers disconnected, the outlet's children removed. **Pausing** (the page is hidden; an embedded
  outlet has no box because the host hid an ancestor): the same with nothing removed; on return a resource older
  than its interval is asked at once. Whether the page is visible and the view has a box is also looked at each time
  a request is about to be made: a host that hides the view just before a read is due gets no request. A refresh that is due while the view has no box is skipped; the next is at
  the browser's report of the box's return, or else one interval later. "At once on return" is of a return that the
  browser reports: a hide and a show inside one rendering frame are reported as nothing, and a refresh skipped across
  them is made an interval later (for the two long ranges up to an hour).

### The two modules on one page

`account.js` records the sibling mains that were not `hidden` when it opens and un-hides exactly those when it
closes. So this module never writes `main.hidden`: it hides by its own attribute and rule
(`[data-models-open] > main { display: none }`), and the right page shows in either order of the two. It reads the
document's scroll offset when it opens, before it changes anything of the layout, scrolls to the top, and restores
that offset at the first fragment that is neither its own nor an account page's: whichever way the view is left
(Back, or a link of the host), and whether the browser or the host restores scroll positions
(`history.scrollRestoration` `auto` or `manual`). A chain through an account page, and a navigation that the account module refuses and puts
back, come out right only when `account.js`'s `hashchange` listener runs first: hence the order of the two scripts. A
link to `#models` is held by the account module while one of its requests runs, as every in-page link is.

**The view does not open while the account module shows its outlet.** That module shows its outlet for its own
fragments and also, whatever the fragment, for an enrollment link opened while signed in (its landing stays until
the link is redeemed or the page is left). So the routed view opens only when the fragment is its own **and** the
host's `[data-account-outlet]` element is absent or `hidden`, and closes when that element is shown. What this
module relies on of the account module is that module's host contract and nothing else
(`shared/account-web/README.md`, "Host contract": "Signed in" and "Events"): the element `[data-account-outlet]`,
which the host renders and the account module shows and hides; its `hidden` attribute, the one thing read of it;
and the event `account:route`. It looks again at a change of the fragment, at `account:route`, when an element comes
or goes, and when a `hidden` attribute changes anywhere in the document; where nothing of these changed for the
view, nothing is asked and nothing is rendered. `account:route` is not dispatched when the enrollment landing is
shown, which is why the attribute is read.

### What a host must do

Common to the four: serve the four files as fixed-name entry points;
mount the plane with the service's own authorization, for **every signed-in user**; run `tests/e2e/view.mjs` in the
browser suite; confirm for the service the sentences of the hold and of a model change (below).

- **Chronicle.** Script and style sheet in `chronicle/web/index.html`; the four files in the shared assets of the
  Vite configuration, of `nix/pkg/chronicle/web.nix` and of `nix/tests/chronicle-browser.nix`; the server's
  entry-point set. The Activity section "Model usage" becomes "Models": a `section.page.page-narrow` with the embedded
  outlet and, after it, today's live table under the heading "Right now". Chronicle's unit word is "pieces": the
  figures of its index count the pieces of the published generations of the sessions that its index shows some
  reader (the owner's decision; the mockups' "passages" is that dashboard's word for a session's problem passages,
  which is another thing). Chronicle's alone are the sentence "The figures cover the whole service, not only your
  conversations.", the words of the index's third figure with the line under the figures, and the sentence under the
  notice of a model change: "Chronicle's index: its words and what they count" below.
- **Haystack.** `index.html`, the Vite configuration, `nix/pkg/haystack/web.nix` and the browser tests' source; the
  server's fixed entries. The router reads `#models` as the Browse list today: it must let the prefix through as it
  lets `#account`. The outlet beside the account outlet; `models:route` handled as `account:route`; the menu entry.
- **Manure.** Four symbolic links in `manure/web/dashboard/` beside the account's; link and script in `index.html`,
  the script after `account.js`; the menu entry; the names in both of the server's sets and in
  `nix/pkg/manure/package.nix`. `handleRoute` must return for `#models…` as for `#account`. The outlet is made and
  removed with the account's; `models:route` clears the navigation mark.
- **Blabber.** `index.html`, the Vite configuration, `nix/pkg/blabber/web.nix` and `nix/pkg/blabber/source.nix`. The
  router replaces an unknown fragment with `#/rooms`: `#models…` must be let through as `#account` is. The outlet
  beside the account's; the menu entry. On a room page the body does not scroll: the unit gives the models outlet
  what the account page has there.

### Chronicle's index: its words and what they count

Haystack, Manure and Blabber show the answer's `index.failed` as "failed", red above 0. Chronicle shows it as
**"found by words only"**, amber above 0 and idle at 0, in the figure and in the bar's text alternative, and while it
is above 0 one muted line stands under the figures (the owner's decision of 2026-12-09; `APP_TEXT.chronicle`:
`apart`, `apartStatus`, `apartHint`):

> **Found by words only:** these conversations' published pieces are not embedded with this model, and the refusal
> after a model change does not wait for them, for example because their indexing failed, or because they changed or
> were retried and are queued or running again. Search here does not find them by meaning until they are published
> with this model. For your own failed jobs, see Activity.

At 0 nothing is rendered for the line. The line names the model, at its two places, by the words that the first
figure has for it, which `indexPart` chooses once for both: "this model", and during a hold, where the page names two
models, "the model the index was built with". The figure was drawn in Manure artifact
981e8706030f4165d8c4f95cc84f3a67 with a line that listed the counted kinds and said that nobody is refused because
of them. The line here lists no kinds as all of them: it says what holds of every conversation that the figure
counts, and gives the usual cases as examples, because the count holds more than such a list (below).

What the words say is read from Chronicle's server (`chronicle/server`, `IndexProfiles`: `archive` counts the
classes, `Archive.index` gives them to the answer, `semantic` refuses). The index counts the sessions that are not
purged, of an enabled owner whose indexing is on, and published under a registered profile. Of those that are
published under another embedding space than the deployment's:

- **"waiting"** (`index.pending`) is the server's class *pending*, a session of which all of this holds: its owner
  targets the deployment's profile; its head has a job under that profile, and that job is queued or running; what
  is published is its head revision; and no retry took that job since a start or a rebuild last queued it. It waits
  to be embedded again as it stands. A reader's semantic or hybrid search for a text (Chronicle's search in such a
  mode, and its archive search with a text operand in such a mode; without a text operand an archive search asks for
  no meaning and is not refused) is refused, with the change's refusal, while a session that the reader can read is
  of this class. That is the first sentence under the notice of a model change.
- **"found by words only"** (`index.failed`) is every other one, the server's class *waiting*: a session of which
  one of those conditions does not hold. The owner's target is asked first.
  - *An owner who targets another profile, or none.* A session of such an owner is counted here whatever job its
    head has under the deployment's profile: a job there that failed or completed at an earlier time says nothing
    of work now. A start retargets only the owners whose target is a registered profile of the deployment's
    annotation identity on another embedding space (`EmbeddingSpaceChange.selection`); an owner of another
    annotation identity, and one whose target is no registered profile, keeps its target. The deployment embeds no
    session of an owner while that owner targets another profile: it runs the jobs of its own profile, for the
    owners who target it. That ends, for example, with the owner's rebuild, or, where both profiles are of one
    embedding space, with a profile switch, after which a new revision of the session is indexed under the new
    target.
  - *An owner who targets the deployment's profile: the usual cases.* The job of the head failed; or that job is
    queued or running, and the head is ahead of what is published (the session got a newer revision) or a retry
    took the job.
  - *Others that the condition counts, these among them.* A head that has no job under the deployment's profile: a
    start queues one only for a head that has a job under its owner's earlier target (`EmbeddingSpaceChange.heads`;
    `rowHeads` leaves out a head whose job there is Complete while the head is not published under the
    destination's annotation identity), and a profile switch moves the target and writes no job
    (`OwnerProfileSwitch.apply`); a rebuild, and a later revision of the session, give the head a job. And a head
    whose job under the deployment's profile is Complete while what is published is of another space: that job
    completed with a publication under the deployment's profile (`PostgresArchive.switch` writes both in one
    transaction), and the session was published under another space after it. That job is queued again by a
    single retry of it, which takes a job in any state (`Jobs.retry`), and by a rebuild, and a later revision of
    the session has a job of its own. That job is no failed job, and Retry failed, which takes failed jobs alone,
    does not queue it.

  The line states what holds of every session of this class and gives the usual cases as examples: it does not
  define the class, and it lists no kinds as all of them. What is published of such a session is of another
  embedding space, so no search finds it by its meaning; and the change's refusal waits for none of them, since it
  is of pending sessions alone. The second sentence under the notice says the same: "A piece counted as found by
  words only is not waited for: no search finds it by its meaning, and word search finds it, until it is embedded
  again." The line does not say that nobody is refused for them: a session whose owner's target is no registered
  profile is counted here where it is published under another space, and the server refuses its readers as it did
  before a change (`unavailable`). Its last sentence points to Activity, which shows a signed-in user that user's
  own jobs. The figure's words hold of Chronicle's search in its lexical mode and of its archive search in the
  Lexical and the Hybrid mode: neither the line nor the sentence says that the search's hybrid mode finds no such
  session, by its words either.

`chronicle/docs/operations.md`, "The Models view", says for an operator which of these sessions a job embeds and
what the others need, and what a process that still runs under an earlier manifest counts.

## States

"Summary" is `GET /api/models/v1`, "history" `GET /api/models/v1/history/<range>`. A scenario of the harness renders
each row (`dev/scenarios.js`); the seven pages of the confirmed mockups are scenarios under the pages' names.

| State of the answer | The view shows |
|---|---|
| `embedding: null` | "In use" with one card: "Not configured", "Not configured: word search only" and its paragraph. No "Index", no "Performance"; the history is not asked. With an annotation model: its card beside that one, and still no "Performance" and no control |
| `source: declared` | "In use". The title is the last part of the model's id. Vector without "of N". Runtime "Not stated: a declared identity has no runtime details". Identity: the outline chip "Declared in configuration" |
| `identity.state: verified` | "In use". The title is the service's name of the model. Identity: "Reported by the service", "checked <age> ago" |
| `identity.state: unverified` | The warning chip "Not reachable". Identity: "no answer since <time> (<age>)". No notice: the model stays in use |
| `identity.state: changed` (the hold) | Above the parts an alert with both manifests and the two paragraphs. The card keeps the model the index was built with, under "Service reports another model"; its Identity row reads "another model since <time>". The index line reads "embedded with the model the index was built with" |
| `embedding.rebuilding` | In "Index" the notice "The embedding model changed: every <unit> is being embedded again" with what changed, the count, the share and the one bar. A rate and a time left come from the 1-hour history (asked beside the selected range when that is another): the growth of what is embedded between its first and last reading. Fewer than two readings, or no growth: the counts alone |
| `adopted` of another id | A neutral notice "Another process of this service took another model into use". No "In use since" (also with `adopted: null`) |
| `index: null` | "The index has not been read yet.", no counts, no bar |
| `index.failed`, the third figure | "N failed", red above 0, in Haystack, Manure and Blabber. In Chronicle "N found by words only", amber above 0, and while it is above 0 the line "Found by words only: …" under the figures ("Chronicle's index: its words and what they count" above); at 0 no line |
| `earlier` | The table; "No earlier model: …" when empty; "–" titled "not recorded" for an entry without a count; "The 20 most recent are shown; the index has had more." with `earlierTruncated` |
| `annotation` present | A second card. With it the control "Model" is shown (see below) |
| History not answered yet | The controls, and "Reading the history…" in place of tiles and charts |
| A range without calls | Tiles "0", "0 nothing was sent" and four "– no calls". Three charts keep grid and labels and read "No calls in this range."; what waits is drawn |
| Calls, none completed | Latency and Throughput read "No completed calls in this range." |
| Calls, no failure | Failures reads "No failures in this range."; its legend stays |
| A gap (`covered` 0 before the last recorded point) | Lines and areas break; a band over the gap's points in all four charts, the legend's note "not recorded", and the rows of "Data" read "not recorded". Points after the last recorded one read "not yet recorded" and have no band |
| Nothing recorded in the range | Tiles "–"; all four charts read "Nothing was recorded in this range." |
| A model change inside the range (`marks`) | A dashed line through every chart, named "model changed" |
| 503, or a read that fails (no answer in 15 s, another status, no valid UEBA, another shape: a member missing, a failure name outside the eleven, a history that is not of its range's step and number of points, a count that is null in a recorded point or a number in a gap, a count beyond 2^63, a busiest minute of no call or of another unit than its range's) | An alert with "Retry" where the resource is shown: "The history is unavailable right now." / "The history could not be read." in "Performance"; for the summary above the parts, which stay with "What is shown was read at <time>." or are absent when there was no answer yet. The resource is asked again at its interval |
| An answer of another `version` | "This page does not know version N of the server's answer. Reload the page." with "Reload" in place of that resource's parts; its automatic refresh ends |
| 401, 403 | The notice of "Signed out" above, with "Retry"; the automatic refresh of that resource ends |

**The control "Model"** (the mockups' page 7, confirmed by the owner). It is shown when the summary has an annotation
model; a service without one has no such control. "Embedding" is chosen at first. With "Annotation" the part
"Performance" is of the calls to the annotation model, from the answer the view already has (a choice asks nothing):

- "Calls" is All | Annotation | MCP test (with "Embedding": All | Documents | Queries). A change of the model returns
  "Calls" to All. A purpose outside a role's set is no answer of version 1 and is refused as another shape.
- The tiles are Calls, **Tokens**, Median, 95th percentile, Failed, Busiest minute. Tokens is the sum of the input and
  output tokens, whole below a million and in millions with one decimal from there ("136.1 M"), with "input and
  output · N per completed call on average".
- Latency and Failures are of that role's calls. Throughput is **tokens per second**, one series "Input and output
  tokens". "Waiting to be embedded" is the index's and does not change.
- **What the tokens are.** An answer's `inputTokens` and `outputTokens` are what the provider reported for completed
  calls, and `usageCalls` is the completed calls that reported their tokens (`shared/model-http/README.md`). A
  failed call, and a completed one that reported nothing, is in no sum and in no average.
- **An average names what it divides by.** "per completed call on average" where every completed call reported (as
  for texts, on every page); "per reporting call on average" where fewer reported than completed. Then Throughput's
  legend reads "Input and output tokens of the calls that reported their tokens" (it wraps inside the card where
  the card is narrower than the sentence, as on a phone). The "Data" of Throughput always
  has the column "Reported" (the calls that reported their tokens) beside "Calls"; its headers are "Calls",
  "Reported", "Tokens" and "Per second".
- **Token figures are decided by what was counted of tokens, never by the count of completed calls** (a call that
  ends while the server's recorder is drained can have its numbers in two minutes). The tile shows the sum wherever
  tokens were reported; "–", "no call reported its tokens" where calls completed and nothing was reported; "–", "no
  completed calls" where calls ended and none completed (the same for texts); "0", "nothing was sent" only for a
  range without calls. A point of Throughput is the tokens reported in it over the seconds recorded in it; it has no
  value (the area breaks, "Data" shows "–") only where calls completed, none reported and no token is there, since
  not known is not zero; without a completed call and without a token it is 0. Where no call of the range reported,
  Throughput reads "No call reported its tokens in this range."
- A range in which no annotation call was made (the answer has no entry of the role) is a range without calls: "0",
  "0 nothing was sent", four "– no calls", and three charts that say so.
- The choice stays over a refresh and over another range. A summary that shows "Performance" without the annotation
  model returns the view to the embedding model; a summary that shows no "Performance" (no embedding service, or a
  read that failed) leaves the reader's choice as it is.

**The tile "Busiest minute".** `range.busiest.calls` is the calls of one minute. For 1 h and 24 h the note is that
minute; for 7 d and 30 d the answer knows the hour that held it: "in the hour from <time> UTC". "· at most N in
flight" follows only where the entry has `inFlightMax` (one purpose). With "All" of a role that has two purposes
the note is the time alone; a role of which one purpose has readings has no entry of all, and "All" is then that
purpose's entry, with its number in flight. One call is "1 call". None
for a range that has calls is shown as "–", "not known"; a busiest minute of no call (`calls: 0`) is no answer of
version 1 and is refused as another shape.

### Not drawn in the mockups

No page of the confirmed mockups draws these; they are this unit's proposals for states the answer can have.

- "Not reachable" and its Identity row (`unverified`).
- The notice of an adoption by another process; the absent "In use since".
- "The index has not been read yet."; "–" for an earlier model without a count; the line under 20 earlier models.
- "Reading the models…" and "Reading the history…".
- A gap's band, its legend note and its rows; "not yet recorded"; "Nothing was recorded in this range."; "The index
  was not read in this range."; "No completed calls in this range."
- The sixth failure kind "Other" (grey, last in the stack), where a name outside the five kinds occurs.
- A model change without a rate (fewer than two readings, no growth, or a growth whose rate would read 0); a rate
  "over the last N minutes" where the hour has readings of fewer.
- One recorded point between two gaps: a marker in every chart (a line or an area has nothing to join it with).
- The four notices of a failed read, of another version and of a session that is no longer authorized.
- With "Annotation": "Annotation" or "MCP test" pressed in "Calls" (the page draws All); a range without annotation
  calls; a sum of tokens below a million; calls that reported no tokens ("per reporting call on average", the
  legend's "of the calls that reported their tokens", "no call reported its tokens", a point without a value, "No
  call reported its tokens in this range."); the column "Reported" of Throughput's "Data".
- "–", "no completed calls" in the tile of texts or tokens for a range whose calls all failed.
- An annotation model beside "Not configured" (no embedding service): its card, and no "Performance".
- The 30-day range (labels at every fifth day); a busiest minute known by its hour; "not known".
- The toasts of "Copy": "Copied the <what>." and "The <what> could not be copied: the clipboard is not available."
- Every width but 1440 px and the dark theme: charts in one column and tiles three a row from 1100 px down, two a row
  from 720 px; below 720 px the tables stack each row under captions; "Earlier models" lets a name, an id and a
  checkpoint wrap instead of cutting them. A value label wider than the margin of a chart runs into the card's
  padding.
- Where a mark's name stands: right of its line, left of it in the last quarter, and not at all over another's.

### Known limits

- **A minute's edge.** A call that ends in the instant in which the service closes a minute can have its numbers in
  two neighbouring minutes: the recorder adds a call's numbers one after another, without a lock on a model call's
  path. A range's sums are exact but for the calls at its two edges; a point's average or rate, of texts as of
  tokens, can be off by those calls.
- **Large sums.** A sum beyond 2^53 − 1, and what is computed from it (an average, a rate), is rounded to what a
  browser's number holds.
- **The rate of a model change** is read beside the chosen range; refused once, that reading ends until the view is
  opened again ("Refresh and cost").
- **A refresh due while the view has no box** is skipped; "at once on return" is of a return the browser reports
  ("Host contract").
- **The count of an earlier model** is the last reading written under that adoption (`earlier[].embedded`, with its
  minute in `at`, which the table does not show). The column's hover title says "… embedded with the model when it
  was replaced", as the confirmed pages have it. A process that still runs under a replaced adoption goes on
  writing its reading, so for that row the count can be later than "Until".

## Charts

One unit of a chart is one pixel: the view measures each chart's body and draws for that width; nothing is scaled.
Geometry is SVG attributes; colours, strokes and dashes are classes of `models.css`. No inline style is written, so
the view works under `style-src 'self'`.

- **Latency**: median, 95th and 99th percentile of `total` in milliseconds; three lines that differ in colour, dash
  pattern and, where a point is at least 8 px wide, marker.
- **Throughput**: texts sent, divided by the seconds recorded in the point (`covered`); for the annotation model the
  tokens its calls reported, input and output together.
- **Failures**: failed calls a point, stacked by kind in the legend's order: Timeout (`model-timeout`), Transport
  (`model-transport`), HTTP error (`model-http`), Invalid output (`model-json`, `model-response-bound`,
  `model-output`), Busy (`model-busy`), and Other (`model-identity`, `invalid`, `config`, `other`) where it occurs.
- **Waiting to be embedded**: the greatest number waiting in the point (`index.pendingMax`); not narrowed by "Calls".
- **The value scale** has three intervals; its step is the smallest of 1, 1.2, 1.5, 2, 3, 4, 5, 7 times a power of ten
  that reaches the largest value, whole for counts. **Time labels** stand at round times of the UTC clock and are
  thinned where they would be closer than 64 px.
- **"Data"** under each chart is its numbers as a table, newest first, built while it is open. A table has a column
  for each series of its chart (nine where calls failed in every way), in a card of half the page: its columns are as
  wide as their content, a header wraps to a second line where the card is too narrow for one, and no header and no
  cell is cut by an ellipsis.
- **A count** is a whole number from zero to 2^63 as the browser reads it; one above 2^53 − 1 is shown as the nearest
  number a browser holds. A count of a point is null exactly where the point was not recorded.

## Refresh and cost

The summary is read on opening and 30 s after each answer or failure. The history is read on opening and at a range
switch (which aborts the request of the range left), then after 1 minute (1 h), 5 minutes (24 h) or an hour (7 d,
30 d). One request a resource is in flight; the next is timed from the settling of the last, so a failing or slow
server is asked at most once an interval. After 401, 403 or an answer of another version the automatic refresh of
that resource ends; a reader's own act (Retry, another range, opening the view again) asks once more, and ends the
same way if it meets the same refusal. The 1-hour history that is read beside another range for the rate of a model
change is a reading of its own: refused, it ends until the view is opened again, whatever the reader reads
meanwhile, and the notice then gives the counts alone while another range than 1 h is selected. An age ("checked 12 s ago") is counted against the answer's `at` and
changes when an answer arrives; an answer that only aged changes those texts and nothing else, so focus and an open
"Data" survive it.

## Development harness

```sh
node shared/models-web/dev/serve.mjs 8124
# open http://127.0.0.1:8124/?scenario=chronicle-models-change&theme=dark
```

`/?scenario=<name>&theme=light|dark&steps=0`: a scenario names the dashboard, what each resource answers and how
the view is driven into its state (`dev/scenarios.js`); `steps=0` leaves the view as it opens. The page is a
stand-in host with the account module beside the view; `window.fetch` is the fake of `dev/fake-server.js`. Answers
are the mockups' data (`dev/mock/<page>.json`) or named example answers of the plane. The fake encodes those local
fixtures with `encodeModelsResponse(path, status, value)` before handing the `Response` to the real client.

**The example answers** exist once, with the plane: `shared/model-http/src/test/resources/models-answer-examples.json`.
The plane's contract suite proves that file against the plane, byte for byte; this module's suites prove the view
against the file. The harness serves it by name (`dev/serve.mjs` names it in one place), and it is in the source of
the check `models-web-browser`, so a change of the examples runs the view's suites again.

`dev/capture.mjs <outDir>` renders the seven pages of the mockups at 1440 px under the mockups' shot names, four of
them at 390 px and in the dark theme, and page 7 with "MCP test" pressed, for a person to look at.

### The comparison with the mockups

The mockups are not kept in the repository. `dev/mock/export.mjs`, run once with the path of their generator, wrote
`dev/mock/<page>.json` (each page's data as the two answers) and `dev/mock/<page>.expected.json` (what the page
shows: its texts with their kinds in document order, and of every chart its text alternative, grid, labels, marks and
shapes). `tests/browser.mjs` renders each page from the first and compares with the second (`dev/mock/compare.mjs`).

- **Must be equal**: every item of the seven lists, 808 in all, in order; of the 20 drawn charts every x and every
  bar's width to one decimal, and the y of the 15 whose value scale is the mockups'. Of the layout: the cards' widths (1152,
  or 568 and 568), the chart cards (568 × 331), one line of legend, the rows of facts, the controls' heights; and the
  vertical distance between each two consecutive blocks of the view (the page head, a notice above the parts, each
  part's head and the blocks under it: the cards, a card, the range's line, the tiles, the charts, the foot line),
  63 distances, read from the mockups' pages by the measure that reads the module's (`measureDistances` in
  `dev/mock/extract.js`). Every scenario keeps the mockups' three distances at every width: 12 px between two blocks
  of a part, 32 px above a part's head, 24 px (routed) or 48 px (embedded) under the page head.
- **Different on purpose**, named in `export.mjs` with the items each changes (59 in all):
  - "per completed call on average" for "per call on average" (5 pages): the tile beside it counts every call that
    ended, while texts and tokens are of completed calls. On page 7 the note then has three lines and the row of
    tiles is a line higher than drawn (136 px for 118);
  - "HTTP error" for the mockups' "HTTP 5xx" (6 pages);
  - on page 7, 8,945 for 8,853 in that note: the mockups divide the tokens by all calls of the range, failed ones
    too; an answer's tokens are of the completed calls that reported them (1);
  - the hold's Identity row, "another model since <time>" for "matched until … · checked … ago" (1), which makes that
    row two lines;
  - no "In use since" on the Annotation card (3 pages);
  - no number in flight with Calls "All" (3 pages);
  - "in the hour from Dec 2 10:00 UTC" for a minute of a 7-day range (1);
  - five of the sixteen value scales, whose tops follow the rule and are lower than the mockups' written ones;
  - the open "Data" has all 168 rows where the mockups draw 8 (the first 8 are compared);
  - "pieces" and "piece" for the mockups' "passages" and "passage" on Chronicle's three pages (21): the notice of a
    model change, its progress and rate, the index's line and bar, and the name, the unit and the text alternative of
    the chart of what waits;
  - the sentence under Chronicle's notice of a model change (1): "A semantic or hybrid search for a text is refused
    while a session that you can read is waiting to be embedded again; word search is not affected. A piece counted
    as found by words only is not waited for: no search finds it by its meaning, and word search finds it, until it
    is embedded again." for the mockups' "Semantic and hybrid search return when everything you can see is embedded
    again. Word search is not affected.", which was drawn before it was decided for which sessions the change's
    refusal waits: for those that wait to be embedded again as they stand, and for no other;
  - Chronicle's third figure on its three pages (8): "3 found by words only" with the amber dot for the mockups' "3
    failed" in red (3), the same words in the text alternative of the index's bar on the two pages that have that
    bar (2), and the line under the figures, which the mockups' pages do not have (3). The figure is of a later
    drawing, and the line is worded as "Chronicle's index: its words and what they count" above says.
- Not measured by the comparison, and different: the columns of an open "Data" are as wide as their content, where
  the mockups' one open table (Manure's Latency) has five equal columns. With equal columns the tables of other pages
  cut their headers and, with eight columns, their times.

## Regeneration and verification

Edit `shared/models-wire/models/current.baboon` and the projection in `shared/models-wire/models-ueba.ts`, not the
generated code. With the pinned Baboon compiler (`BABOON` in the backend shell) and the locked `chronicle/web`
Node dependencies installed, `shared/models-wire/generate.sh` regenerates both languages, checks TypeScript and
bundles the self-contained `models-ueba.js`. Supply `bigint` in fixture data for exact counts above JS's safe integer
range. Only the view's display projection rounds such readings to browser numbers.

```sh
node --test shared/models-web/tests/*.test.mjs
nix develop .#chronicle --command node shared/models-web/tests/browser.mjs
nix build .#checks.x86_64-linux.models-web-browser
```

The check `models-web-browser` runs the three and is a member of the verification targets of all four services.
`tests/browser.mjs` holds and moves the page's clock; no case waits for an interval. It prints, and does not assert,
the time the largest example answer takes to draw.

`tests/audit.js` measures the built view for what a reader would see wrong (type below 12 px, a text cut off or over
another, a box outside its card, content wider than its box). `browser.mjs` runs it for every scenario at 1440, 1024
and 390 px, and once more at each width with every "Data" open: a table "Data" is in the page only while its
disclosure is open, so an audit of the view as it opens does not see it.

`tests/e2e/view.mjs` exports `modelsViewFlow`: open the view as the dashboard opens it, see the configured model,
switch the range, pass through an account page and back (routed), leave, and see no further request. Each dashboard's
browser suite runs it against its real server, with the page's clock installed before the dashboard loads;
`browser.mjs` runs it against the harness in both modes.
