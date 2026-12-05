# Unit V2: the shared web module of the "Models" view (`shared/models-web`): design

Design note of 2026-12-05 (part A), **corrected the same day by the build (part B)**: the module, its harness, its
tests and the check `models-web-browser` exist and follow this note with the coordinator's rulings, which the last
section lists; a sentence that the build changed says "built:". Part A was written from the worktree at `ec328fbf3`; the mockups in
`.local/embedding-models-20261205/mockups/` of the main checkout (the generator `build.py` read in full, with the six
pages' annotation panels, which it holds; `mock.css`; the head of `checks/audit.txt`); and the answer as unit V1's
note describes it (sections 1, 5, 11; working tree of `wt-ponygirls-em-v1`) with the rulings of `unit-V1-partB.md`.

Marks: **[C]** read in this worktree's code, with file and line; **[K]** read in the mockups (`build.py` or
`mock.css`, with the line); **[V1]** V1's note; **[R]** run for this note: `build.py`'s five series functions in a
scratch copy, for each chart's largest value (4.3), and one Node script that builds the largest history answer by V1's
bounds and times its parsing and shaping (5). Part A ran no browser, no build and no test; part B ran the suites of
section 7 and read V1's answer from its README and its file of example answers at commit `fdd56b75f` of
`agent/em-v1`, and after the review at `ea8f78e41`. A choice of this note reads "(mine; alternative: …)". Section 10 lists what was not established; above
all: **no picture was looked at by the author** (the file tool returns a picture's bytes), neither the mockups'
`shots/` nor the build's captures, so "as shown" is read from the pages' markup, their style sheet and the generator,
and compared by the lists of 7.3.

## 1. The module

`shared/models-web/`, in the manner of `shared/account-web` (`README.md:3-9` **[C]**): a DOM-free part, a rendering
part that imports it as `./models-client.js`, one style sheet; no framework, no build step, no dependency.

| File | Role | Exports |
|---|---|---|
| `models-client.js` | No DOM, no storage, no clock or timer but the injected ones, no network but the injected `fetch` (as `account-client.js:1-2`). Reads and validates the two answers; shapes them into plain descriptions; computes every chart's geometry; formats numbers and times; schedules the refresh | built: constants `MODELS_API_PATH` (`/api/models/v1`), `MODELS_VERSION`, `MODELS_REQUEST_TIMEOUT_MS`, `RANGES`, `RANGE_LABELS`, `DEFAULT_RANGE`, `RATE_RANGE`, `SUMMARY_REFRESH_MS`, `HISTORY_REFRESH_MS` (an interval a range), `ROLES`, `PURPOSES`, `FAILURE_KINDS`, `APP_TEXT`, `TEXT`, `CHART_HEIGHT`, `CHART_MIN_WIDTH`, `BAR_UNITS`; errors `ModelsApiError(status)`, `ModelsResponseError(reason)`, `ModelsVersionError(version)`, with `classifyFailure(cause)` and `isAbort(cause, signal)`; `createModelsClient({fetch, requestTimeoutMs})` giving `summary(signal)` and `history(range, signal)`; `appText(app)`; `describeSummary(summary, rateHistory, app)`; `entryOf(history, role, purpose)`; `describeHistory(history, selection, app)`; `layoutChart(chart, width)`; `niceScale(max, whole)`; `timeLabels(from, until, range)`; `barWidth(share)`; `formatCount`, `formatMillis`, `formatRate`, `formatShare`, `formatUtc`, `formatDay`, `formatAge`, `formatSpan`; `createRefresher({read, intervalMs, now, setTimeout, clearTimeout, fault})` giving `start()`, `pause()`, `restart()` |
| `models.js` | The view: mounts into the outlet, owns the fragment `#models`, renders the three parts from the descriptions, draws SVG from `layoutChart`, holds the controls' state | `installModelsUI({document, window, fetch})` returning `{dispose()}`; its last line installs it with the page's `document`, `window` and `window.fetch`, as `account.js:2131` |
| `models.css` | The rules of part 2 of `mock.css` (`:39-170` **[K]**), unlayered as `account.css`; tokens and shared components only | – |
| `README.md` | Host contract, states, verification, as `shared/account-web/README.md` | – |
| `dev/` | `index.html`, `harness.js`, `harness.css`, `serve.mjs`, `fake-server.js`, `scenarios.js`, `capture.mjs`; `mock/`: the mockups' data as answers, what the six pages show, and the scripts that wrote and compare them (7.3); the plane's example answers (A7) are read from the plane's own file, `shared/model-http/src/test/resources/models-answer-examples.json` | – |
| `tests/` | `models-client.test.mjs`, `census.test.mjs`, `browser.mjs` with `audit.js`, `e2e/view.mjs` | – |

Deliberately not shared with `account-web`, and nothing of it edited:

- **The DOM helpers.** `h`, `append`, `icon`, `notice`, `toast`, `copyText` are closures inside `installAccountUI`
  (`account.js:335-426` **[C]**), not exports. Sharing them means editing a module whose browser cases and end-to-end
  flows guard sign-in and one-time secrets, to save about forty lines. `models.js` has its own `h`, an SVG builder and
  three icons as path data, as `account.js:58-77` holds its own: `shared/ui-web/icons.js` is not served by the three
  Vite hosts, only its sprite (`chronicle/web/vite.config.ts:16` **[C]**).
- **The client.** `createAccountClient` (`account-client.js:99-164`) sends account headers and an actor and checks an
  owner. The models client is two `GET`s with the same request options (`credentials: 'same-origin'`,
  `cache: 'no-store'`, `redirect: 'error'`, a timeout joined with the view's signal: `:101-103`) and shape checks of
  its own.
- **The router, the coordinator, the dev server.** `account.js:145` and `:1978-2118` sequence writes and authority;
  this view writes nothing. `account-web/dev/serve.mjs:16,33` names its own three files: the models harness has its
  own server and only *reads* `account-web`'s files, for the case of the two modules on one page (7.2).

## 2. The host contract

- **Files.** A host serves `models.js`, `models-client.js` and `models.css` beside each other at its origin's root,
  links `models.css` after `account.css`, and loads `<script type="module" src="/models.js">` **after** `/account.js`
  (module scripts run in document order; the reason is under "The two modules"). The module needs `tokens.css`,
  `components.css` and `<html data-app>`, which all four hosts have (`index.html:2` of each **[C]**).
- **Routed outlet** (Haystack, Manure, Blabber). While signed in the host renders
  `<div data-models-outlet="routed" hidden></div>` as a sibling of its `<main>`, beside the account outlet. On a
  fragment that starts with `#models` the module sets `data-models-open` on the outlet's parent (`models.css` hides
  the sibling `<main>` elements, which stay mounted), shows the outlet, renders `div.page.page-narrow` with the page
  head and the view into it (`build.py:604-610` **[K]**, whose outlet has no value), and dispatches `models:route`
  with `detail.open: true`, for the host's navigation highlight, as `account:route` (README `:83-85`). On any other
  fragment it undoes all of it and dispatches `detail.open: false`. **Host routers must ignore fragments starting with
  `#models`**, as they ignore `#account` (README `:58-59`). The selected range is not in the address (mine;
  alternative: `#models/7d`, a history entry for each selection).
- **Embedded outlet** (Chronicle). The host renders `<div data-models-outlet="embedded"></div>` inside a page of its
  own, where and while it shows that page, and puts what it keeps (the live table) after it. The module renders the
  page head and the view into it and works while the outlet is in the document and has a box; it owns no fragment and
  hides nothing. It replaces the outlet's children and never its attributes or classes, so a host may lay it out
  (`class="stack-lg"` gives mockup 1's distances, `build.py:554-558` **[K]**, which has no outlet element). The
  attribute's value is the mode: two outlets in one document, or another value, throw (as `account.js:2051` does).
- **The entry.** The host renders it, as it renders the account entries: a plain link
  `<a class="menu-item" role="menuitem" href="#models">` with the icon `activity` and the text "Models", in a group of
  its own between the account entries and "Sign out" (`build.py:592-602` **[K]**). No trigger attribute and no click
  listener of the module: there is nothing to choose, and "plain links … work as well" (README `:62`;
  `manure/web/dashboard/index.html:55` is one). `account.js:2070-2071` holds such a link while an account write runs.
- **What the module takes from the host: nothing but the outlet.** No base path: it asks `/api/models/v1` absolutely,
  as `account-client.js:10`. No name: the texts say "this service". The accent is `data-app`'s
  (`shared/ui-web/README.md:22`). The unit word of the index (passages, records, artifacts, messages) and the
  sentences that differ by service come from a table `APP_TEXT` keyed by `data-app`, as `account.js:42,54` keys its
  names and its indexing text (ruled: O6 (a)). `window.fetch` is taken when the module is evaluated, so
  Manure's observed fetch counts its requests (`manure/web/dashboard/app.js:144-146` **[C]**).
- **Signed out.** No outlet is in the document: nothing is rendered or asked; the fragment stays, and the view opens
  when the outlet appears (a `MutationObserver`, as `account.js:2114-2115`). An answer 401 or 403: a notice "Your
  session is no longer authorized. Sign in again.", the automatic refresh of that resource ends, and `account:invalidate` is
  dispatched ("authority may have changed", README `:74-80`) for the account module and the host (mine; alternative:
  the notice alone).
- **Leaving.** Routed: another fragment. Embedded: the outlet leaves the document. Then the view's `AbortController`
  aborts both requests, both timers are cleared, the `ResizeObserver` is disconnected, the outlet's children are
  removed and (routed) the host is shown again. **Pausing** (the tab is not visible; an embedded outlet has no box
  because the host hid an ancestor, as Chronicle hides a retained view, `chronicle/web/src/App.tsx:312` **[C]**): the
  same, with nothing removed; on return a resource older than its interval is asked at once ("on return" is a return
  that the browser reports: section 5). The installation's
  `hashchange` and `visibilitychange` listeners and its observer live with the page and end with `dispose()`.

**The two modules on one page (routed hosts).** `account.js` records the sibling mains that were not `hidden` when it
opens and un-hides exactly those when it closes (`:1999-2001`, `:2010`): a second module writing that attribute would
have its hiding undone, or undo the account's, in one of the two listener orders. So the models module never writes
`main.hidden`; it hides by its own attribute and rule (`[data-models-open] > main { display: none }`), and the right
page is shown in either order. Scroll: it saves `scrollY` when it opens and none is saved, scrolls to the top, and
restores and forgets the position at the first fragment that is neither its own nor `#account…` (host → Models → host
returns to the place, as `account.js:2000-2003,2011`). A chain through an account page, and a navigation the account
module refuses and puts back (`:2029`), are right only when `account.js`'s `hashchange` listener runs first: hence the
script order. (Ruled: O1 (a).)

## 3. States

"Summary" is `GET /api/models/v1`, "history" `GET /api/models/v1/history/<range>` **[V1 §5]**. Page numbers are the
mockups'; "proposed" marks what no page draws.

| State of the answer | The view shows | Mockup |
|---|---|---|
| `embedding: null` | "In use" with one card: chip "Not configured", title "Not configured: word search only" and its paragraph; no "Index", no "Performance" (with `annotation` present, proposed: its card beside it; built: no "Performance" for that role alone, which no page draws and no task asked) | 6 |
| `source: declared` (`details: null`) | Chip "In use". Title: the last part of `model`. Vector without "of N". Runtime: "Not stated: a declared identity has no runtime details". Identity: outline chip "Declared in configuration" | 5 |
| `identity.state: verified` | Chip "In use". Title `details.name`. Identity: info chip "Reported by the service", "checked <age> ago" (`identity.at` against the answer's `at`) | 1, 3 |
| `identity.state: unverified` | Warning chip "Not reachable" (named in page 1's panel, `build.py:807` **[K]**). Identity: "Reported by the service", "no answer since <time> (<age>)". No notice: the bound manifest stays in use | proposed |
| `identity.state: changed` (the hold) | Above the three parts a warning notice (`role="alert"`): title, the list "Reported now" / "Index built with" from `identity.reported`, `identity.since`, `manifest`, `adopted.at`, and the two paragraphs, the second with `index.sources`. The card keeps the bound manifest, with the warning chip "Service reports another model". The index line reads "embedded with the model the index was built with" (`build.py:881-894`) | 4 |
| A model change being worked off (`embedding.rebuilding`, A3) | See the table below: the notice in "Index", with the new "In use since", the replaced model as first row of "Earlier models" and the mark in every chart. Without the member: no notice, whatever the counts are | 2 |
| `adopted` of another id than `manifest` (another process adopted, **[V1 §5]**) | Built: a neutral notice titled "Another process of this service took another model into use": "Manifest <id> is in use since <time>; this process serves <id> until it is restarted." "In use since" is shown only from an adoption of the bound id (else, and with `adopted: null`, the row is absent) | proposed |
| `index: null` with an embedding | The "Index" card reads "The index has not been read yet." and has no bar; "Earlier models" as usual | proposed |
| `earlier: []` / an entry without `embedded` | "No earlier model: …" (`build.py:430`) / the cell "–" with the title "not recorded" | 3 / proposed |
| History not yet answered (opening; a range switch) | The toolbar with the new range pressed; under it `role="status"` "Reading the history…" in place of tiles and charts | proposed |
| A range without calls (recorded) | Tiles: Calls "0", Texts "0" "nothing was sent", the other four "–" "no calls". Latency, Throughput and Failures keep grid and time labels and read "No calls in this range."; the backlog is drawn (`build.py:164-165,873-876`) | 4 |
| Calls but no failure | Failures reads "No failures in this range." over its grid; its legend stays | 3 |
| A gap (`covered[i]` is 0; the index arrays `null`) | Lines and areas break, no bar; a sunken band over the gap's points in all four charts and a legend note "not recorded"; the row of "Data" reads "not recorded" | proposed |
| Nothing recorded in the whole range | Tiles "–"; all four charts keep grid and labels and read "Nothing was recorded in this range." | proposed |
| The store unavailable (503), or a request that fails (no answer in `MODELS_REQUEST_TIMEOUT_MS`, another status, no JSON, another shape) | An inline danger notice (`role="alert"`) with "Retry", where the resource is shown: for the history in "Performance" under the toolbar, in place of tiles and charts ("The history is unavailable right now." / "The history could not be read."), the two parts above untouched; for the summary above the parts, which keep the last answer (built: the notice adds "What is shown was read at <time>."), or are absent when there was none. The body of a refusal is each service's own form (`refused`, **[V1 §5]**): the view reads the status only | proposed |
| An answer of another `version` | A warning notice in place of that resource's parts: "This page does not know version N of the server's answer. Reload the page." with "Reload"; nothing of the answer is rendered and the automatic refresh of that resource ends | proposed |

The progress of a model change (page 2, `build.py:757-768` **[K]**): what each element needs.

| Element | Members | In the answer today |
|---|---|---|
| That the notice is shown at all | `embedding.rebuilding` (A3): present and `true` while the service says its sources are being embedded again | yes |
| "Since <time> (16 h ago)" | `embedding.adopted.at`, `at` | yes |
| "built with <name> at 256 of 768 dimensions on <runtime>" | `manifest.dimensions`, `details.name`, `.nativeDimensions`, `.runtime` | yes |
| "Before, it was …; the weights are the same (…)" | `earlier[0].manifest` against `manifest`: `dimensions`, `details.runtime`, `details.weights` | yes; with a declared identity only model, revision and dimensions |
| "1,801,857 of 5,812,443 passages embedded again · 31 %", the bar | `index.embedded`, `index.sources` | yes; what a source is, is the service's probe **[V1 §1.4]** |
| "1,880 passages per minute over the last hour" | The growth of `index.embedded` between the first and the last reading of `history/1h` ("over the last N minutes" where the readings span fewer) | yes, for one more request while another range is selected |
| "about 36 h left at this rate" | The two above | derived. With fewer than two readings, or no growth: the counts without a rate and without a time left (O3) |
| "Semantic and hybrid search return when everything you can see is embedded again. Word search is not affected." | Chronicle's rule (Q421); what the other three do meanwhile was not read (10) | a text of `APP_TEXT`; page 2 draws Chronicle's only |
| The counts without a bar, the first earlier row, the mark, the falling backlog | `index`, `earlier`, `marks`, `index.pendingMax` | yes |

## 4. The charts

The mockups draw **four** charts: Latency, Throughput, Failures, "Waiting to be embedded" (`build.py:159` **[K]**).
The task's list also names one of calls: no page has it; calls are a tile and a column of "Data". Four are built (O7).

### 4.1 Frame and geometry

- One SVG a chart, `role="img"`. Its `viewBox` is `0 0 <W> 200`, `W` being the measured content width of the chart's
  body, fractions kept, so that one unit is one CSS pixel at every width and display scale and the labels are 12 px
  (`mock.css:173-175` **[K]**: "The module would set the viewBox from the measured width"). The plot: left 48, right
  `W − 6`, top 20, base line 176, as named constants (`build.py:48-49`; at 1440 px `W` is 534).
- `x` of point `i` of `n`: `left + (i + 0.5) / n · (right − left)`; `y` of a value:
  `base − value / top · (base − top)` (`build.py:51-55,82-84`); written with one decimal (`:25-27`). Grid: four lines
  at 0, ⅓, ⅔ and the top of the scale, each at a rounded `y` plus 0.5, the line of 0 in the stronger class, a value
  label right-aligned at `left − 6`. Time: a tick of 4 below the base line and a label at `base + 17`, left-aligned at
  the plot's start, right-aligned at its end, else centred (`build.py:57-69`).
- Built: the widths come from one `ResizeObserver`, on each chart's body (and on the view's root, for whether the
  view has a box); a change redraws the four charts once in the next animation frame. A chart's height does not depend on its width, so an appearing scrollbar cannot start a loop (7.2).
- **No inline style, no `style` element** (`shared/ui-web/README.md:21` **[C]**; the page policies of Manure, Blabber
  and Haystack are `style-src 'self'`: `manure/backend/…/Http.scala:448`, `blabber/server/…/WebRoot.scala:53-54`,
  `haystack/web/index.html:8`). Geometry is SVG attributes set with `setAttribute` on nodes made with
  `createElementNS`; every colour, stroke, dash and font is a class of `models.css`; the index's bar is an SVG of
  rectangles with `width` attributes (`mock.css:91` **[K]**). So the module needs **no CSSOM write at all**.

### 4.2 The four charts

| Chart (head, unit) | Series from the history's entry | Drawn as | Legend |
|---|---|---|---|
| Latency, "milliseconds per call" | `total.p50`, `.p95`, `.p99` of the chosen pair (the ruling: the chart is `total`), ÷ 1000 | Three lines, drawn 99th, 95th, median. Median: solid, accent; 95th: dashes `6 3`, warning; 99th: dots `1.5 3.5`, danger. Where a point is at least 8 px wide (`(right − left) / n ≥ 8`: at 1440 px the 1-hour range only) each point also has a marker: circle of radius 2.6, triangle, square of 5.2 (`build.py:103-115,160,170-174`; `mock.css:134-141`). A line breaks at a point without a value; a point with no neighbour is drawn as its marker at any width (mine; the mockups' series have no such point **[R]**) | Three samples, each its line and, when drawn, its marker: "Median", "95th percentile", "99th percentile" |
| Throughput, "texts per second" | `texts` of a point ÷ its recorded seconds (`covered[i] · 60`) (mine; `build.py` divides by the step, which understates a partly recorded point, the newest above all) | An area in the soft accent and its line in the accent | "Texts sent to the model" |
| Failures, "failed calls per <step>" | `failed`, grouped into kinds (4.5) | Stacked bars: `step = (right − left) / n`; a bar is `step − 1` wide and starts 0.5 in when `step ≥ 4`, else `step` wide; kinds are stacked in the legend's order from the base line upwards; a kind of 0 has no rectangle (`build.py:196-207`) | One square a kind, always all five |
| Waiting to be embedded, "<unit> · not narrowed by Calls" | `index.pendingMax` (a point is the highest value of its minutes, `build.py:703`) | Area and line as Throughput; breaks at `null` | "<Unit> waiting" |

The controls "Calls" (All, Documents, Queries) and, where the summary has `annotation`, "Model" (Embedding,
Annotation) choose the entry of `calls` by role and purpose; "All" is the entry `all`, or the role's only entry where
the answer has no `all` (one "for each role with two" **[V1 §5]**). A choice asks nothing of the server. What "Model:
Annotation" shows was drawn nowhere (`build.py:812`). Ruled (O2): a seventh page of the mockups draws it, and the
owner confirmed that page ("Build it as drawn on this page."). Built: with "Annotation" the control "Calls" is All,
Annotation, MCP test; the tile "Tokens" stands where "Texts" stands (input and output together, in millions with one
decimal from a million on); Throughput is tokens per second in one series; Latency and Failures are of that role's
calls; the backlog does not change. The denominators are the answer's: tokens are what the provider reported for
completed calls and `usageCalls` is how many of them reported, so "per call on average" divides by `usageCalls` (the
page divides by all calls, failed ones too), and a point in which calls completed and none reported has no number of
tokens. A range without an entry of the role is a range without calls.

### 4.3 Scales, ticks and labels

- **Value scale.** Three intervals. The step is the smallest of 1, 1.2, 1.5, 2, 3, 4, 5, 7 times a power of ten with
  `3 · step ≥` the largest value drawn; for Failures and the backlog a whole number, at least 1. Labels: "0"; whole
  thousands with a comma ("1,200"); from a million on "2 M"; fractions with the step's decimals ("0.05", "0.10"). The
  mantissas are those of the mockups' sixteen scales, but the generator's scales are written literals: against the
  largest values of its data **[R]** the rule gives the same top for eleven and a lower one for five (throughput of
  page 2: 36, not 45, for 34.9; of page 3: 0.12, not 0.15, for 0.117; failures of pages 1 and 2: 12, not 15, for 11
  and 12; the backlog of page 4: 9, not 12, for 9). No one rule gives all sixteen: the literals put 11 under 15 and 10
  under 12, 9 under 12 and 3 under 3. (Mine; alternative: 5 % of head room, which differs in four **[R]**.)
- **Time labels**, UTC, by range; the number of points and the step are the answer's, not constants of the view.

  | Range | Points **[V1 §5]** | Labels at 1440 px | First column of "Data" |
  |---|---|---|---|
  | 1 h | 60 of 1 minute | every 15 minutes back from `until`, "13:15" (5; `build.py:723`) | "Minute from" |
  | 24 h | 288 of 5 minutes | every 4 hours back from `until`, "18:00" (7; `:722`) | "5 minutes from" |
  | 7 d | 168 of 1 hour | every UTC midnight in the range, "Nov 29" (7; `:933-935`) | "Hour from" (`:945`) |
  | 30 d | 180 of 4 hours | every fifth UTC midnight back from the last, "Nov 10" (6): not drawn, mine | "4 hours from" |

- Where the plot gives a label less than 64 px, labels are left out evenly, counted from the newest, which stays
  (built; mine; no page is narrow).
- **"model changed".** For each of `marks`: a dashed vertical line from `y` 3 to the base line at the mark's place in
  the range, and the words at `y` 13, to its right, or to its left when it stands in the last quarter
  (`build.py:71-80`). Drawn in every chart that draws data, not in one that reads "No calls…" (`:149-152,164-169`). A
  label that would overlap the label before it is left out, its line stays (mine; the pages have at most one mark).
- **An empty chart** keeps grid and time labels, labels only 0, and has its sentence centred (`build.py:149-156`).

### 4.4 "Data": the same numbers as a table

A `<details>` under each chart: summary "Data" and, at the right, "<n> rows · newest first · times in UTC"; closed at
first (page 5 opens one, `build.py:943`). One row a point, all of them, newest first (confirmed with the mockups;
`build.py:970` names the alternatives). The table (`table table-static table-inset`) is built when the disclosure is
opened and removed when it is closed; no wrapper scrolls it (`shared/ui-web/README.md:17`). "Calls" is the calls that
ended in the point: completed, cancelled and failed (mine; alternative: completed only, which makes "N of M calls
failed" read wrongly).

| Chart | Columns after the time ("Dec 5 13:00") |
|---|---|
| Latency | Calls · Median, ms · 95th, ms · 99th, ms (`build.py:945`); "–" where the point had no call |
| Throughput | Calls · Texts · Texts per second (mine: the pages draw only Latency's table) |
| Failures | Calls · Failed · one column a kind of the legend (mine) |
| Waiting | Waiting (mine) |

### 4.5 Failure names and kinds

V1 counts under eleven names **[V1 §1.2]**; the mockups' legend has five kinds (`build.py:18`). The legend shows the
five, always, in the mockups' order, and the names map so:

| Kind (colour) | Names |
|---|---|
| Timeout (`--warn-fg`) | `model-timeout` |
| Transport (`--danger-fg`) | `model-transport` |
| HTTP error (`--info-fg`) | `model-http`. The mockups read "HTTP 5xx"; the name is every status that is no answer (`shared/model-http/…/ModelHttp.scala:90` **[C]**; V1: "no split by status class"), so the word changes |
| Invalid output (`--role-assistant`) | `model-json`, `model-response-bound`, `model-output` |
| Busy (`--neutral-fg`) | `model-busy` |
| Other (`--border-strong`), on top; in legend and table only when it occurs in the range | `model-identity`, `invalid`, `config`, `other` |

(Ruled: O4 (a), and the word "HTTP error".) The map is `FAILURE_KINDS`; a name it does not hold fails the answer's shape check.
During a hold the worker's calls are refused as `model-identity` **[V1 O7]**: real data then shows "Other" where page
4 draws no call.

### 4.6 Units and formats

- Durations arrive in microseconds and are shown in milliseconds: whole from 10 on, one decimal below (mine; the
  smallest value drawn is 19). Counts with a comma for thousands; a share with two decimals ("0.21 %"), "0 %" for
  none, a whole number in the progress line ("31 %").
- Times in UTC (the owner's point 3): "2026-12-05 14:00 UTC" in cards, notices and the range's line ("From … to …
  UTC."); "Dec 5 13:00" in tiles and tables; a `<time datetime>` each, as `build.py:40-44`. Ages ("12 s", "16 h", "2 h
  12 min") are computed against the answer's `at`, not the browser's clock, and change when an answer arrives (mine;
  alternative: a timer of one second that ages them).
- A manifest id as its first 8 and last 4 characters; a revision that begins with 40 hexadecimal digits as the first
  8, "…" and the rest; each with a "Copy" button that copies the whole text and answers with a toast.
- Tiles, from the entry's `range` **[V1 §5]**: Calls; Texts with "<x> per call on average" (texts ÷ completed); Median
  and 95th percentile (`total.p50`, `.p95`); Failed (share, "N of M calls"); "Busiest minute" (A2): `busiest.calls`
  is the calls of one minute, and the note is that minute's time (`seconds` 60) or "in the hour from <time> UTC"
  (3600: the long ranges know the hour that held it); "· at most N in flight" only where the entry has `inFlightMax`,
  which version 1 gives a purpose and not "All". A busiest minute of no call is none.

## 5. Refresh and cost

- **Summary**: on opening, then `SUMMARY_REFRESH_MS` (30 s) after each answer or failure: the identity is checked
  every 30 s (`shared/model-http/…/HttpEmbeddingService.scala:17` **[C]**), the index read every minute, and V1
  answers from memory and two small reads **[V1 §1.4, §5]**.
- **History**: on opening and at a range switch (which aborts the request of the range left), then
  `HISTORY_REFRESH_MS[range]` after each answer or failure: 60 s, 5 minutes, an hour, an hour (built as a table of
  the four; the values are those of `min(stepSeconds, an hour)`). Answers are
  not kept across switches (mine; alternative: keep each range's answer until its time). While a change notice is
  shown and another range than 1 h is selected, the 1-hour history is asked too, at its own interval (section 3).
- One request a resource in flight; the next is timed from the settling of the last, so a slow answer is never
  overlapped (as `chronicle/web/src/ModelUsage.tsx:16-18` **[C]**). A failure does not hasten the next: at most one
  request a resource and interval, however the server fails. After 401, 403 or another version the automatic
  refresh of that resource ends; a reader's own act (Retry, another range, reopening) asks once, and ends the same
  way if it meets the same refusal (narrowed after the review: the sentence read "none until Retry or reopening").
  Nothing is asked while paused or after leaving (section 2), and whether the view has a box is looked at each time
  a request is about to be made, not only when an observer reports. Narrowed after the reviewer's check, no code:
  (a) the 1-hour history read beside another range for a change's rate is a reading of its own: refused, it ends
  until the view is opened again, whatever the reader reads meanwhile, and the notice then gives the counts alone
  while another range than 1 h is selected; (b) a refresh that is due while the view has no box is skipped, and the
  next is at the browser's report of the box's return, or else one interval later: "at once on return" is of a
  return that the browser reports (a hide and a show inside one rendering frame are reported as nothing, and a
  refresh skipped across them is made an interval later, for the two long ranges up to an hour).
- **The largest answer.** V1 bounds it at 2 MiB and 50,000 numbers. **[R]** A history of 288 points, 6 entries and 32
  arrays an entry with large numbers: 430,515 bytes, 55,365 numbers; `JSON.parse` 1.5 ms median (5.8 ms worst of 20);
  shaping one entry into the four charts' paths and 3,168 bar rectangles 4.3 ms median (9.8 ms worst); Node 24 on this
  loaded host. The drawing is bounded by construction: 3 paths and at most three markers a point (at 288 points only
  a point without a neighbour has one); 2 paths; at most 6 rectangles a point (1,728); 2 paths; 22 nodes of frame a
  chart and two a mark; a "Data" table only while open (at most 288 rows). Part B asserts these counts on V1's largest
  example (192,245 bytes, 288 points, 6 entries) and prints the time of one draw of the whole part with layout and an
  open table of 288 rows, measured in the page: 47 to 85 ms median over six runs of nine draws on this loaded host
  (62 to 108 ms worst). No assertion is made on a time.
- A summary answer replaces a part's nodes only when the part's description differs; ages are text nodes of their own.
  So a reader's focus on a "Copy" button and an open "Data" survive a refresh.

## 6. Accessibility and keyboard

- **Headings**: `h1` "Models" with the sub-line (also embedded: the section it replaces has one, `ModelUsage.tsx:56`
  **[C]**); `h2` "In use", "Index", "Performance"; `h3` a card (role, "Earlier models", each chart). Each `section` is
  labelled by its heading (`build.py:449-477`).
- **Charts**: `role="img"` with a sentence as `aria-label` that names the unit and the series and ends "The same
  figures are in the table Data below." (`build.py:175,184,208,214`); legend samples are `aria-hidden`; nothing inside
  an SVG takes focus. The index's bar is an image with its counts as label (`:410-413,426`). **Not by colour alone**:
  line pattern and marker for latency; order in the stack, the legend and the table for failures (the owner's point
  4); every chip and state has its word, and counts carry the shared status dot (`:418-423`).
- **Range, Calls, Model**: each a `div.segmented` with `role="group"` and `aria-label`, its visible label
  `aria-hidden`; buttons with `aria-pressed` (`build.py:442-444`). Focus stays on the pressed button; the range's line
  ("From … to … UTC.") is `aria-live="polite"`, so a switch is announced. Controls are 32 px high, "Copy" 28 px.
- **Focus order** is the document's: the copy buttons, the three controls, each "Data" summary. Tables are no tab stop
  (spec §8 item 11). Opening the view moves no focus, as an account section does not (`account.js:986-996`).
- **Narrow and dark** (no page draws them; spec §8 item 9 asks 1440, 1024 and 390 px, light and dark, without sideways
  scrolling): charts in one column and tiles three a row from 1100 px down (`mock.css:164-167`), two a row from 720;
  the cards' two grids take `min(<their minimum>, 100%)`; below 720 px "Earlier models" and the "Data" tables stack
  their rows under captions, by the rules of `account.css:92-110` **[C]**. All colours are tokens with a dark value.

## 7. Tests of Part B

### 7.1 Unit tests (`node:test`; `tests/models-client.test.mjs` with a fake `fetch`, as `account-client.test.mjs`)

| Subject | The case that fails without it |
|---|---|
| Reading | Each resource: the path, `GET`, the request options; 401, 503, a body that is no JSON, a missing member, a failure name outside the eleven, `version: 2`: each its own error, none a rendered state |
| The state table | One summary and one history a row of section 3: `describeSummary` and `describeHistory` give the chips, texts and absences of that row; the hold with both manifests; an adoption of another id |
| "What changed" | Two manifests that differ in dimensions and runtime with equal weights; a declared pair; equal manifests |
| Calls and Model | `all` present; one pair only; the pair chosen absent (an empty range, not an error) |
| Scales | The sixteen largest values of the mockups' data with the tops of 4.3; 0; a value on a top; whole steps for counts |
| Time labels | The mockups' three ranges give the mockups' labels; a 30-day range; a `from` that is no round time |
| Geometry | `layoutChart` at width 534 for the mockups' series: the paths, markers, bars and marks of `build.py`, to one decimal; a break at `null`; a lone point; a mark in the last quarter; a gap's band. Built: the unit cases lay out small charts whose numbers are written out; the mockups' own series are compared in the browser (7.3) |
| Formats | Counts, shares, milliseconds below and above 10, "2 M"; UTC for an instant near midnight with the process's zone set east and west of UTC; ages across each unit |
| The refresher | With a controlled clock and timers: nothing before the interval, one read at it; a read in flight is not overlapped; a failure schedules at the same interval; paused, nothing; resumed after longer than the interval, at once. One case asserts the production values (30 s; the four ranges' intervals). Built: that the view's own reads go on at the same interval after a failure is a browser case (7.2), where the view's code runs |
| The style sheet (`tests/census.test.mjs`) | `shared/ui-web/tests/census.mjs` over `models.css` reports no violation, as `blabber/web/tests/census.test.ts:7-10` **[C]** runs it for Blabber's sheet (no check found runs it over `account.css`) |

### 7.2 Browser tests (`tests/browser.mjs`: the harness in the pinned Chromium, as `account-web/tests/browser.mjs`)

`dev/fake-server.js` answers the injected `fetch` from a fixture; `dev/scenarios.js` has one scenario a row of section
3 and one a mockup page; the harness builds a host-like page with a routed outlet (and the account outlet and
`account.js`), or an Activity-like page with an embedded outlet. `dev/serve.mjs` sends Manure's dashboard policy
(`Http.scala:448`) with every page.

| Case | It fails without |
|---|---|
| Every scenario renders its row | The row's texts and roles (by role and name, then `data-*` hooks: spec §7.4) |
| No inline style | In every scenario: no `[style]`, no `style` element, and no `securitypolicyviolation` event under the policy |
| Nothing below 12 px, nothing cut or overlapping | The checks of the mockups' audit (`audit.mjs` **[K]**), kept as `tests/audit.js`, over each scenario at 1440, 1024 and 390 px, light and dark; no sideways scrolling. Built: it found, and the style sheet now prevents, a model's name cut in "Earlier models" at 1024 px and a count's sentence wider than the card at 390 px |
| Leaving ends everything | Routed: after another fragment, and embedded: after the outlet is removed, the page clock is advanced past the longest interval: no request; a request held by the fake at that moment was aborted |
| Hidden asks nothing | The tab hidden, and an embedded outlet under a `hidden` ancestor: no request while so; one at once on return when due |
| A range switch | One history request for the new range; the former aborted; the pressed state; the line announced |
| A failure does not loop | A fake that answers 503 for ever: the number of requests in ten intervals is ten |
| "Data" | Opened: as many rows as points, newest first, the chart's numbers; closed: the rows are gone; it stays open over a refresh |
| The two modules | Host → Models → host restores `scrollY`; Models → an account page → Back → Back: the right page each time, the host's place at the end; an account write in flight holds the link |
| The largest answer | The node counts of section 5; the draw time is printed |
| Quiescence | The view around its scroll threshold at 100 % and 125 % with space-taking scrollbars (`shared/ui-web/tests/layout-quiescence.mjs`) |
| Signed out | No outlet: no request, nothing rendered; a 401: the notice, one `account:invalidate`, no further request |

`tests/e2e/view.mjs` is one scenario for a real dashboard and server: open the view as that dashboard opens it, see
the configured model, switch a range, leave, and see no further request; routed, also the chain through an account
page. `browser.mjs` runs it against the harness, the four mounting units against their servers, as
`account-web/tests/e2e/flow.mjs` is run (README `:292-296`).

### 7.3 The comparison with the mockups

The mockups are not in the repository, and the generator's series come from Python's seeded generator, which a port
would have to reproduce bit for bit. So Part B exports once, with a script kept beside its output and given the path
of `build.py`: (a) `dev/mock/<page>.json`, each page's series and facts as the two answers in V1's shape, 254 kB
together; (b) `dev/mock/<page>.expected.json` (128 kB), what the page shows, read from its markup: the view's visible texts in
document order with each one's kind (heading, chip and variant, tile part, table cell, legend entry, notice and role,
pressed state), every chart's `aria-label`, grid values, time labels with their `x`, the number of points, markers and
bars, each mark's `x` and side. (Mine; alternative: commit the six pages, 200 kB of markup; the earlier reference
mockups were kept out, `shared/ui-web/README.md:31-32`.)

- **Must be equal**, for each of the six pages rendered from (a) in its dashboard's mode at 1440 px: the texts and
  kinds of (b) in order; every `x` of the geometry and every bar's width, to one decimal; the `y` geometry of the
  eleven charts whose scale is the generator's. Built: 671 items over the six pages, and with the seventh page
  (the annotation model's calls; all four of its charts have the generator's scale) 805 over seven. **Of the layout**, the facts of
  the mockups' audit (`checks/audit.txt` **[K]**): card widths 1152, or 568 and 568; chart cards 568 × 331; tiles 118
  high where the last note has two lines and 101 where it has one; legends 20; a fact row 28; the charts' scale 1.000.
  Built after the coordinator looked at the captures (the first build drew the tiles, the charts and the foot line
  with no distance between them: they stood in a wrapper without the part's gap): **the vertical distance between each
  two consecutive blocks of the view**, 53 over the six pages (63 with the seventh), read from the mockups' pages by the measure that reads
  the module's; and in every scenario at every width the mockups' three distances (12 px in a part, 32 px above a
  part's head, 24 or 48 px under the page head).
- **Different on purpose**, each named in the script with the items it changes (built: nine entries, 29 items over
  the seven pages; the ninth is "per completed call on average" for "per call on average"): the five scale tops of 4.3; "HTTP error" (O4); on the seventh page the tokens "per call on
  average" (8,945 for the page's 8,853: over the calls that reported them, not over all calls); the hold's Identity row, "another
  model since <time>" (A1), which is two lines there; no "In use since" on the Annotation card (A4); no number in
  flight with Calls "All", which makes Chronicle's tiles a line lower; "in the hour from <time> UTC" on the 7-day page
  (A2); all 168 rows of the open "Data", of which the mockups draw 8. The three rulings change no text of a page:
  latency is `total` (the foot line says so already), the prefixes are shown as drawn, and (a) gives every earlier
  model its `embedded`.
- **A screenshot comparison** (`dev/capture.mjs` writes `<app>-models-<state>-1440.png`, the mockups' shot names, for
  a person or the `look` tool, spec §8 item 10) would show what the lists cannot: distances, colours, line patterns, a
  clipped or overlapping text where the audit does not probe. It would not show names and roles, that a figure comes
  from the data, other widths or the dark theme, and it differs for reasons that are no defects (stand-in chrome, the
  mockups' notes panel, font rendering). It is made and looked at once; it is no gate.

### 7.4 The Nix checks

`nix/tests/models-web-browser.nix` after `nix/tests/account-web-browser.nix:9-41` **[C]**: the two `node:test` files
with JUnit output, then `browser.mjs` as one JUnit case, each part gated by `scripts/junit-gate.py`. Its source
`modelsWebBrowserTests` stands in `nix/pkg/chronicle/source.nix` beside `accountWebBrowserTests` (`:166-167`):
`shared/models-web`, `shared/account-web`, `shared/ui-web` and Chronicle's two package files, whose locked
`playwright-core` (1.64.1) it loads. `flake.nix`: the check beside `account-web-browser` (`:796`), and a member of the
verification targets `chronicle`, `haystack`, `manure`, `blabber` (`:936-972`; `account-web-browser` is in the last
three).

## 8. What each dashboard's unit must do

This unit changes no dashboard and no server. Common to the four: serve the three files as fixed-name entry points;
mount V1's plane with the service's own authorization, **every signed-in user**, for a same-origin `GET` that carries
the dashboard's session cookie and `Accept: application/json` and nothing else; run `tests/e2e/view.mjs` in the
browser suite; confirm for the service the sentences of the hold and of a change (section 3).

- **V3 Chronicle.** Script and style sheet in `chronicle/web/index.html:2`; three more files and a `MODELS_WEB_ROOT`
  in `sharedAssets` (`vite.config.ts:10-16`), `nix/pkg/chronicle/web.nix:5-8,29` and
  `nix/tests/chronicle-browser.nix:16-19`; the server's entry-point set (`chronicle/server/…/Http.scala:418`). The
  Activity section "Model usage" (`activity/Activity.tsx:27,105`) becomes "Models": a `section.page.page-narrow` with
  the embedded outlet and, after it, today's `ModelUsageView` (`ModelUsage.tsx:53-72`), its `h1` and sub-line turned
  into the heading row of "Right now" (`build.py:580-590` **[K]**); its table, popover and "Indexing settings" card,
  `useModelUsage` (`Activity.tsx:79`) and the Overview's card (`Overview.tsx:59-68`) stay. Whether the segment stays
  `usage` (`router.ts:8`) is V3's to say: a new name breaks saved addresses unless the old is kept. No fragment to
  ignore (the router replaces an unknown one, `router.ts:236`); the retained, hidden view (`App.tsx:312`) needs
  nothing. For the coordinator: Activity shows its sections only with the `Read` scope (`Activity.tsx:82`), while
  "Models" is for every signed-in user (O8); and "passages" is true only if V3's probe counts passages (O6).
- **V4 Haystack.** `index.html:16,22`; `vite.config.ts:16-22`; `nix/pkg/haystack/web.nix:3-6,22` and the browser
  tests' source (`nix/pkg/chronicle/source.nix:121`); the server's fixed entries (`haystack/server/…/Http.scala:247`).
  Today `parseRoute` reads `#models` as the Browse list (`router.ts:46-49,65-66`): `isAccountHash`'s three uses
  (`router.ts:56`, `App.tsx:50,232`) need the second prefix. The outlet beside the account outlet (`App.tsx:298`);
  `models:route` handled as `account:route` is (`App.tsx:220-229`); the entry in `Masthead.tsx:72-76`.
- **V5 Manure.** Three symbolic links in `manure/web/dashboard/` beside the account's; link and script in
  `index.html:13-16`, the script after `account.js`; the entry in the menu (`:53-57`); the names in both of the
  server's sets (`manure/backend/…/Http.scala:387,435`) and in `nix/pkg/manure/package.nix:9-12,30`. `handleRoute`
  must return for `#models…` as for `#account` (`app.js:468`; `parseAddress` reads it as the catalogue,
  `common.js:77-83`). The outlet is made and removed with the account's (`app.js:566-569,624-628`); `models:route`
  clears the navigation mark as `account:route` does (`:1240`).
- **V6 Blabber.** `index.html:16,22`; `vite.config.ts:17-23`; `nix/pkg/blabber/web.nix:6-9,26` and
  `nix/pkg/blabber/source.nix:12-14`; the server serves every file of the web root (`WebRoot.scala:24-29`). `useRoute`
  replaces an unknown fragment with `#/rooms` (`App.tsx:75-79`): `#models…` must be let through as `#account` is
  (`router.ts:16`). The outlet in `Session` beside the account's (`App.tsx:151-163`); the entry in
  `Masthead.tsx:62-66`. On a room page the body is the split shell, which does not scroll (`App.tsx:224`): V6 reads
  how the account page scrolls there and gives the models outlet the same. Nothing enters the frozen wire contract.

## 9. Asked of V1, and open for the coordinator

Kept as written in part A. All of it was ruled on 2026-12-05: the last section has each ruling in a line.

### Asked of V1

Until a member is there, the element that needs it is absent or reads as the state table says; nothing is derived in
its place.

- **A1. The hold's identity line** (page 4, the card's row "Identity": "matched until 11:47 UTC · checked 8 s ago",
  `build.py:881`). `changed` gives `since` and `reported` only (`IdentityState.Changed`,
  `shared/model-http/…/EmbeddingService.scala:31-32` **[C]**): no time of the last check and none of the last match.
  That is the coordinator's port, not only V1's answer. Without: "another model since <since>".
- **A2. "Busiest minute"** (pages 1, 2, 3 and 5, the sixth tile: the calls of the minute with the most, and when;
  `build.py:741,836,929`). A point of 5 minutes, an hour or 4 hours cannot give it, and the long ranges read hours
  only. Needed: in an entry's `range`, that minute and its calls. "At most N in flight" is `range.inFlightMax` today.
- **A3. That a change is being worked off** (page 2, the notice): one member that is there while sources are still to
  be embedded again after an adoption. It is the unit's that performs a change; the answer has to carry it.
- **A4. The annotation's "In use since"** (pages 1 and 2, the Annotation card): V1 records none (its O10).
- **A5. `marks`**: whether the first adoption of an index is among them. Drawn as given it reads "model changed" where
  a first model was taken into use. Asked: only adoptions that replaced another, or a member that tells.
- **A6. Shapes, as questions.** Are `from` and `until` whole multiples of `stepSeconds` (the labels count back from
  `until`)? May the newest point be partly recorded (the view divides by `covered`)? Does `earlier` say when more than
  its 20 exist?
- **A7. Example answers in one file that both suites read**, one for each row of section 3, as
  `embedding-manifest-cases.json` is read by Scala and Python (campaign brief, section 2): the plane's suite proves
  them and this module's fake serves them, so the fake cannot drift. Without it Part B's fixtures follow V1's text.

### Open, for the coordinator

- **O1. Who routes the view in Haystack, Manure and Blabber.** (a) The module, by the account pages' precedent and the
  mockups' markup: a host adds an outlet, an entry and one prefix to ignore; the price is the care of section 2 for
  two modules covering one `main`, and a script order. (b) Each host's router gets a route and renders the embedded
  outlet in a page, as Chronicle does: one mode in the module, no interplay, and three routers to change with their
  state machines (Haystack's lists and scroll places, `App.tsx:30-60`). Recommended: (a).
- **O2. "Model: Annotation"** (the control of pages 1 and 2; what it shows is "not decided and not drawn",
  `build.py:812`). The answer has the annotation's calls, tokens and three histograms, but no `texts`. (a) Latency and
  Failures as for embeddings; Throughput in tokens per second (input and output), the tile "Tokens"; "Calls" becomes
  All, Annotation, MCP test; the backlog stays (it is the index's). (b) The control is not built until it is drawn:
  pages 1 and 2 then differ by one control. Recommended: (a), with the new words confirmed.
- **O3. The notice of a change in Part B.** (a) Agree the member's name now (A3): the notice, a scenario and page 2's
  comparison are built against the fake. (b) Leave them to the unit that performs a change: page 2 is then compared
  without its notice. Recommended: (a); the cost is one function and its rules.
- **O4. Failure kinds.** (a) As 4.5: the five, and "Other" when it occurs. (b) The four further names folded into the
  five: no sixth entry, and `model-identity` drawn as something it is not. (c) The eleven names as they occur: no map,
  and eleven fills from tokens that do not hold eleven distinguishable colours. Recommended: (a).
- **O5. "Busiest minute" if V1 cannot give it** (A2). (a) V1 adds it: for the long ranges one more stored number an
  hour and pair. (b) The tile becomes the busiest point ("Busiest 5 minutes", "Busiest hour"): no new data, other
  words than shown. (c) The tile only for 1 h. Recommended: (a) if V1 calls it small, else (b).
- **O6. The words that differ by service.** (a) `APP_TEXT` in the module, by `data-app` (the account module's way): no
  attribute; but Chronicle's "passages" is then true only if V3's probe counts them (the ruling on V1's O10). (b) The
  host gives the unit word as an attribute of the outlet: the unit that owns the probe owns the word. Recommended:
  (a), V3 confirming the word. In the same table: "The figures cover the whole service, not only your conversations."
  stands on Chronicle's pages only (`build.py:555`), while the owner's first point is not limited to Chronicle. As
  shown, or in all four with each service's noun? Recommended: all four.
- **O7. A chart of calls.** The task names one; the mockups draw four charts and none of calls. Not built unless
  asked.
- **O8. Chronicle without the `Read` scope** (section 8, V3): does a dashboard session always have it? If not, where
  does such a reader reach "Models"? V3's unit and the coordinator's ruling; the module shows what it is given.

## 10. Not established

- No picture was seen by the author, neither the mockups' shots nor the twelve captures of the build
  (`dev/capture.mjs`): what the suite measures is texts, kinds, geometry and boxes; distances between parts, colours
  and line patterns are for a person to look at. Drawn in no mockup: 1024 and 390 px, dark (README, "Not drawn in the
  mockups").
- The answer's final shape: read from V1's README and example answers at commits `fdd56b75f` and `ea8f78e41` of
  `agent/em-v1`, and since then from the campaign's line: the file of example answers exists once, with the plane
  (22 cases), and the harness and the check read it there.
- "Model: Annotation" (O2) is built as the mockups' `chronicle-models-annotation.html` draws it. The state in which
  annotation calls completed without reporting their tokens is held by unit cases on the mockup's data, edited, and
  by the scenario `state-annotation-usage-partial` on the plane's own example
  `history/24h-annotation-usage-partial`, whose browser case takes every expected figure from the example file.
- What Haystack, Manure and Blabber answer to a semantic search while a change is worked off, and whether the hold's
  "Word search continues" holds for each. How Blabber's account page scrolls over a room page. Whether a host
  re-renders the parent of the routed outlet in a way that drops `data-models-open` (not tried).
- The servers' routes and authorization for the plane beyond the static file sets; V1's section 6 names the places.

## 11. Rulings

The coordinator's, of 2026-12-05 (`unit-V2-partB.md` of the campaign, and its messages of the same day).

- **A1** Not in version 1: the hold's Identity row reads "another model since <since>".
- **A2** `range.busiest` is `null` or `{calls, from, seconds}`, also for `all`; `calls` is always one minute's, and
  with `seconds` 3600 only the hour that held it is known. The tile stays "Busiest minute"; its note is the minute's
  time or "in the hour from <time> UTC". The coordinator's first wording, "Busiest hour", is withdrawn: it would have
  been read as the calls of an hour.
- **A2, in flight** "At most N in flight" only where the entry has `inFlightMax` (one purpose); with "All" the note is
  the time alone.
- **A2, no call** `busiest` with `calls: 0` (which the plane stops answering) is read as no busiest minute.
- **A3** `embedding.rebuilding`: present and `true` while the service says its sources are being embedded again.
- **A4** Not in version 1: the Annotation card has no "In use since".
- **A5** `marks` holds only adoptions that replaced another.
- **A6** `from` and `until` are whole multiples of `stepSeconds`, `until` excluded; the last point may be partly
  recorded; `earlierTruncated: true` where more than the 20 shown exist.
- **A7** The plane's file of example answers is what the fake serves and the check's source includes; a case the
  scenarios need and the file lacks is asked for, not invented.
- **O1** (a): the module routes the view in Haystack, Manure and Blabber; the embedded outlet is Chronicle's.
- **O2** The control "Model" is built; "Annotation" was in it disabled until the owner had seen the page that draws
  it. The owner's answer (inbox Q452): **"Build it as drawn on this page."** The choice is built so, with the
  denominators of the answer (4.2): the one difference from the page is the average of tokens a call. A purpose
  outside a role's closed set is the shape error for both roles; "Other" is a failure kind only.
- **O3** (a): the notice of a model change is built now, on `embedding.rebuilding`; without two readings or without
  growth it gives the counts and neither a rate nor a time left.
- **O4** (a): five kinds and "Other" when it occurs; the word is "HTTP error".
- **O5** Settled by A2.
- **O6** (a): `APP_TEXT` in the module, by `data-app`. "passages" for Chronicle until its mounting unit says what its
  probe counts. The sentence on the whole service stands on Chronicle's pages and nowhere else.
- **O7** Four charts; none of calls.
- **O8** Not this unit's: the module shows what it is given.
- **After the captures** The distances between the view's blocks are part of "must be equal" (7.3); the wrapper that
  swallowed the part's gap in "Performance" is gone.
- **After the review** (second family, `evidence/V2/review-1.md` of the campaign; the coordinator's classification
  beside it). (1) A history is of its range exactly: its step, its number of points, their span; a busiest minute is
  of at least one call and of its range's unit. (2) One request a resource also between the hour asked for a rate and
  the hour asked as the range. (3) The refusal's sentence is narrowed to the automatic refresh. (4) The view's box is
  looked at when a request is about to be made. (5) The routed outlet stays under its parent while the view is open
  (host contract). (6) The view does not open while the account module shows its outlet; what is read is the
  `hidden` attribute of the host's `[data-account-outlet]`, since `account:route` is silent for an enrollment landing.
  (7) A lone point of an area is drawn as a marker. (8) A rate that would read 0 is no rate.
- **After the reviewer's check** (`evidence/V2/review-2.md`; settled by sentences, section 5). A refused background
  reading of the rate ends until the view is opened again. A refresh due while the view has no box is skipped; "at
  once on return" is of a return that the browser reports.
- **After the review of "Model: Annotation"** (`evidence/V2/review-annotation-1.md`). Token figures are decided by the
  token members, never by the completed calls. An average names its divisor: "per completed call on average" on every
  page, "per reporting call on average" where fewer calls reported than completed, with the chart's legend saying so
  and its "Data" showing the calls that reported (the column is always there for the annotation model). A count is a
  whole number as the browser reads it, not a "safe" one. "1 call". The return to "Embedding" is of a summary that
  shows "Performance" without the annotation model. The recorder counts a call's usage as a whole, so the average
  over `usageCalls` is exact.
- **After the last check of "Model: Annotation"** (`evidence/V2/review-annotation-2.md`). A count of a point is null
  exactly in a gap, and a count is at most 2^63: another answer is the shape error. Stated as limits, not corrected:
  a call at a minute's edge can have its numbers in two minutes; sums beyond 2^53 − 1 are rounded. The host's place
  is read before the layout is changed (found by the first dashboard that mounted the view).
- **After the coordinator looked at the gallery.** No header and no cell of a table "Data" is cut: the columns are as
  wide as their content and a header wraps (the mockups' one open table has equal columns). The annotation model's
  Throughput table is headed "Calls", "Reported", "Tokens", "Per second". The audit opens every "Data" of every
  scenario at the three widths.
- **With the plane's example of partly reported tokens** (`history/24h-annotation-usage-partial`, the scenario owed
  since the review). At 390 px its audit found the legend's sentence "… of the calls that reported their tokens" wider
  than the card (a legend item did not wrap): an item now wraps where the card is narrower than it.
- **The author's own choices** marked "(mine; …)" stand, with two notes: an age is counted against the answer's `at`
  and changes when an answer arrives; the selected range is not in the address.
