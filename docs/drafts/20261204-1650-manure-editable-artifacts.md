# Manure: editable artifacts

Status: implemented on 2026-12-04 on branch `agent/manure-editable-artifacts`: part 1 of section 10, and of
part 2 the Markdown form; the binding of an HTML page's controls without code was built and taken out again
(below). Owner's decisions: Q410 (verbatim: "A: a Save action; the viewer as in variant A of the mockup") and
Q415 (below). The normative text is now `manure/docs/editable-artifacts.md`; this draft stays as the proposal
it was, with its rationale. What was built differs from it in these points:

- The flag can be set before publishing: the owner of an upload opens it (`SetEditable`), and
  `upload --editable` does so before the first chunk, so that no interrupted command leaves a published
  artifact that is closed. Section 6 said "after publishing".
- An edit that leaves every value as it is adds no revision, so a repeated request changes nothing.
- A page of the history is bounded by bytes as well (1 MiB of keys and values), not only by `limit`.
- A README under a directory listing shows its form read only and links to the document's own page: the
  editing toolbar is that page's.
- In the viewer's toolbar the file's facts stand where the product's other toolbars have them (the
  size and upload time in the middle, the section and line counts at the end), not as one sentence as
  the mockup drew them.
- After an independent review (two reviewers; 27 blocking findings in the full pass, 16 more and one
  reopened in three checks of the corrections): a value is handed to the Python client's caller as its
  stored JSON text (`JsonText`), since Python cannot hold every JSON number; `set-values` stores a
  `key=<json>` operand as it is written; the key of a control is its name without surrounding whitespace;
  an input of a Markdown form needs a `name`; one edit may replace every key of a full artifact; while a
  save is on its way the form's buttons are disabled.
- **The binding of an HTML page's named controls without code (`data-manure-bind`, `bind()`) was built and
  taken out again.** A page reads and writes with `load()` and `save()` from its own code. The viewer's
  reviewer still had five blocking findings in it after three correction steps, each with a reproduction
  in Chromium, and the exit fixed before the last step was to split that part off, not to correct again.
  The last state that had it is commit `d24b09be7` (`manure/web/viewer/src/editable.js`, `form.js`,
  `dom-fields.js`, and the page cases of `manure/tests/browser/editable.mjs`). The open findings there:
  1. Radios named `r` and ` r ` in one form have one key (names are trimmed) and are two groups of the
     browser: a choice made while the values load is not seen, and two that are declared checked open
     unsaved and save `r` without reader input.
  2. Leaving the page after that early choice does not ask.
  3. A checkbox inside an element marked `data-manure-save` cannot be ticked: the save handler cancels
     the click.
  4. A radio of the same name that the page adds after binding unchecks a bound radio natively; the
     state still says "1 unsaved change" and Save sends nothing.
  What these have in common: the browser groups radios by exact name and form and changes them without
  events, while the binding groups controls by key, on a page whose own code keeps changing its DOM.
  The owner decided to leave it out (Q415, verbatim: "Leave it out: HTML pages use load() and save() from
  their own code; the Markdown form is the form without code").
- In a Markdown form, duplicate values (options of one select, radios or checkboxes of one name) are
  outside what the form specifies; a select without a selection and one on its empty-valued option are
  the same to the form; the form sets `disabled` of its controls itself. These three answer the last
  findings of the review in the Markdown form by narrowing what is claimed, and were not read again by
  the reviewer, as the removal of the page binding was not.

The assistant's own choices listed in Q410 (the words, who may write, the limits, the Markdown syntax,
what is not in this version) were built as listed; the owner's answer chose the variant and struck none.

Request (owner, verbatim): "editable artifacts. […] assume that we have some new HTML/MD artifact
type - with an "editable" flag. Let's start with HTML first: assume that the user might fill some
input fields or just click on some controls. The input fields state would be saved as the user
edits. The JS working in the page could write some JSON objects into a special KV manure endpoint -
and this JSON gets stored together with the artifact. Same for MD - the agent could declare some
inputs - buttons/radiobuttons/checkboxes/text inputs, the user could fill them, the data gets saved,
the agent can see what the user entered. Anyone with the link could edit. Last write wins, the
history is preserved. Granularity is the question. Perhaps, instead of automatic saving we could
have a "save" button."

## 1. The proposal in short

- Every artifact can carry **values**: a map from a key to a JSON value, kept in the database
  beside the artifact, not in its files. The files stay immutable.
- A write is an **edit**: a set of keys to set and keys to remove, applied together. Each edit
  gets the next revision number and is kept: the history is the list of edits.
- **Last write wins per key.** Two people who change different inputs do not overwrite each other;
  two who change the same input: the later edit holds, the earlier one is in the history.
- An artifact is **editable** while a flag says so. Then whoever may read its content may write
  its values: anyone for a public artifact, whoever has the password for an external one, a
  signed-in user for an internal one. The flag is set after publishing (`manure upload --editable`)
  and can be turned off again, which closes the form and keeps what was entered.
- **Markdown**: the agent writes ordinary HTML form controls with a `name` in the document, and
  GFM task-list items; the viewer makes them live in an editable artifact.
- **HTML**: the page loads a small script from Manure, `__manure/editable.js`, which reads and
  writes the values and can bind the page's named controls.
- **The agent** reads with `manure values <id>` and `manure edits <id>` (MCP: `get_values`).

The word "state" is not used: an artifact already has a state (`uploading`, `publishing`,
`ready`; `manure list --state`).

## 2. What the owner decides

1. **When a change is saved** (the granularity question). Proposed: a **Save** action. A change
   marks the document as having unsaved changes; **Save** writes every changed input as one edit.
   A button that carries a name (`<button name="decision" value="approve">`) saves at once, with
   its own value. The alternative is to save each input when it changes.

   | | Save action (proposed) | Save on every change |
   |---|---|---|
   | One history entry is | one deliberate submission | one changed input (a text field: each pause in typing) |
   | What the agent reads | what somebody decided to submit | possibly a half-filled form |
   | "The user is done" | a named button, or the revision that the Save produced | nothing says so |
   | Lost work | unsaved changes of a closed tab (the page warns) | none |
   | Accidental changes | not stored until saved | stored at once |
   | Writes | few; the limits of section 5 are far away | many; the history cap is reached sooner |

   The storage and the API are the same for both: an edit is whatever the client sends at once.
2. **The viewer's design** for an editable Markdown document: the mockup linked from the inbox
   question. Nothing of the viewer's interface is built before it is confirmed.

Both are asked in Q410.

## 3. Values and edits

- Key: 1 to 128 Unicode scalars, no control characters. Value: any JSON value (string, number,
  boolean, array, object, null), stored as the text that was sent.
- Edit: `set` (key and value pairs) and `remove` (keys), applied together, at least one of them
  non-empty. The store orders edits of one artifact; an edit is accepted or refused as a whole.
  There is no compare-and-set: the request says nothing about the revision it was made from.
- Each accepted edit records its revision (1, 2, …), its time and its author: the user id for a
  write through the management API and for a signed-in reader of an internal artifact; nobody
  for a public or external artifact (no address is recorded).
- Reading returns the editable flag, the revision, the time of the last edit and every key with
  its value. The history is read newest first, in pages; management API only.
- Values and edits are removed with the artifact (deletion, expiry). They are not in the
  manifest, not fetched by `manure fetch`, not indexed by search, and do not refresh the
  artifact's activity time.

## 4. Who may read and write

| Access | Reads the values | Writes while editable |
|---|---|---|
| public | anyone with the link | anyone with the link |
| external | whoever unlocked with the password | the same |
| internal | signed-in users (content grant) | the same |
| management API (token or dashboard session) | every registered user and agent | the same |

- While the artifact is not editable nobody writes, the management API included: a closed form
  does not change. Reading is unaffected.
- A write from a content page must carry the exact origin of that page (`Origin`), as the unlock
  and logout requests already must, and is limited to 60 a minute per artifact and client address.
- Only a `ready`, unexpired artifact has values that can be read or written.
- Path mode (the mode of the instance at `manure-lne`): all artifacts and the dashboard share one
  origin, so a script of one artifact can write another artifact's values, as it can already call
  the management API with the visitor's session (`CONTRACT.md` §0.1). Editable artifacts add
  nothing to that and remove nothing from it. In subdomain mode the origin check keeps one
  artifact's script away from another's values.
- The values are as readable as the artifact: what a visitor types into a public form, every
  other visitor can read. They are stored unencrypted in PostgreSQL.

## 5. Limits

Fixed in the code, not configuration keys in this version:

| Limit | Value | Refused with |
|---|---|---|
| keys of one artifact | 256 | `too-large` |
| one value | 65,536 bytes of JSON text | `too-large` |
| all keys and values of one artifact | 1 MiB | `too-large` |
| edits of one artifact | 20,000 | `quota-exceeded` |
| history of one artifact (the stored edits) | 16 MiB | `quota-exceeded` |
| writes from content pages | 60 a minute per artifact and client | `rate-limited` |

At the history cap the artifact refuses further edits; old edits are never dropped to make room.
Reason: on a public artifact anyone can overwrite the current values, and the history is then the
only way back, so a flood of writes must not be able to erase it. The way out for an artifact that
legitimately reaches the cap is a new upload.

## 6. API

Additions to the one current model `manure.api` 1.0.0 (`models/manure.baboon`), all of them new
types and new variants; no existing type gains a field. An older client therefore keeps working
with a new server, and a new client's new commands are refused by an older server as `bad-envelope`.

```
data ValueEntry { key: str json: str }
data ValueChange { set: lst[ValueEntry] remove: lst[str] }
data ArtifactValues { artifactId: str editable: bit revision: i64 updatedAt: opt[str] entries: lst[ValueEntry] }
data Edit { revision: i64 createdAt: str author: opt[str] change: ValueChange }
data EditPage { edits: lst[Edit] nextBefore: opt[i64] }

Command:         GetValues { artifactId }            -> Result.ValuesInfo { values: ArtifactValues }
                 PutValues { artifactId change }     -> Result.ValuesInfo
                 SetEditable { artifactId editable } -> Result.ValuesInfo
                 ListEdits { artifactId before: opt[i64] limit: i32 } -> Result.EditHistory { page: EditPage }
ContentCommand:  GetValues {}                        -> Result.ValuesInfo
                 PutValues { change }                -> Result.ValuesInfo
ErrorCode:       NotEditable (409)
```

- `json` is the value as JSON text (Baboon has no type for arbitrary JSON). The script for pages
  and the Python client hide that: they take and return JSON values.
- The content commands go to the existing `POST <content-base>/__manure/current`.
- Why the flag is not a field of `Artifact` or of `InitUpload`: the search index derives the
  version of every artifact from the encoded `Artifact`, so a new field would give every artifact
  a new version at the next start and queue all of them for indexing again; and a new field in
  `InitUpload` would make every older client's upload fail. The flag is therefore set by its own
  command after publishing and read with the values.

## 7. Writing an editable document

### 7.1 Markdown

In an editable artifact the viewer keeps these controls and binds each to a key:

| In the document | Key | Value the agent reads |
|---|---|---|
| `<input type="text" name="k">`, `<textarea name="k">` | `k` | string |
| `<select name="k">` (`multiple`: array) | `k` | string, or array of strings |
| `<input type="radio" name="k" value="v">` | `k` | the `value` of the chosen one |
| `<input type="checkbox" name="k">` | `k` | boolean |
| `<input type="checkbox" name="k" value="v">` (several share `k`) | `k` | array of the checked `value`s |
| `<button name="k" value="v">` | `k` | `v`; a click saves at once, together with unsaved changes |
| `- [ ] item`, `- [x] item` (GFM task list) | `task-1`, `task-2`, … in document order | boolean |

- A key exists only after somebody changed that control: what the document declares (`checked`,
  `selected`, `value="…"`) is shown until then and is not written. A missing key means "left as
  declared". That keeps a reader with an old page from overwriting other people's inputs with
  defaults.
- Other `input` types are removed, as every `input` is today. `form`, scripts, styles and the
  rest of the viewer's rules do not change. Browser autofill is turned off for bound controls.
- Not editable and never edited: the document renders as it does today. Not editable but with
  values (a closed form): the controls show the values and are disabled.
- Raw view, section copy, PDF export and Download original keep working on the source.

### 7.2 HTML

The page is served as the file it is; Manure does not rewrite it. It loads the script itself, by
a relative address so that it works in both hosting modes:

```html
<script type="module">
  import { load, save } from './__manure/editable.js';
  const { values, revision, editable } = await load();   // values: { key: JSON value }
  await save({ board: { columns: [...] }, done: true });  // one edit; returns the new values
</script>
```

Declarative use, with no code of the page's own: the same binding of named controls as in
Markdown, for the subtree marked `data-manure-bind`; an element marked `data-manure-save` saves
(depending on decision 1, each change saves instead). The script is part of the viewer bundle
and is absent where the operator disabled viewers (`viewer_dir: null`); the protocol of section 6
works without it.

## 8. The agent's side

```
manure upload ./review.md --access public --editable     # publish, then open for editing
manure values <id> [--json]                               # editable, revision, every key and value
manure edits <id> [--limit N] [--before REV] [--json]     # history, newest first
manure set-values <id> key=<json> … [--remove key] …      # an edit by the agent
manure editable <id> on|off                               # open or close
```

MCP: `upload_artifact` gains `editable`; new tools `get_values` (optionally with the latest
edits), `set_values`, `set_editable`. Python: the same four operations on `ManureClient`.

## 9. Storage

PostgreSQL, migration 6, three tables that reference `manure.artifacts` with `ON DELETE CASCADE`:
`artifact_editing` (flag, revision, time of the last edit, bytes of history), `artifact_values`
(key, value, revision that set it), `artifact_edits` (revision, time, author, the change as JSON).
The artifact's own row and the type `Artifact` are untouched.

The storage port `Metadata` gains the reads and writes of these three in its units of work, with
implementations for PostgreSQL and for the in-memory store of the tests. A third store (the
ClickHouse work on `agent/manure-clickhouse-skeleton`) has to implement them when it implements
`Metadata`; everything here is bounded by the limits of section 5 (about 20,000 rows and 17 MiB
per artifact), below the bound of one unit of work that store's design states (`UnitBound.Engine`).

## 10. Order of work and checks

1. Model, storage, service, the management and content commands, `editable.js` with `load` and
   `save`, the CLI, MCP and Python operations, documentation (`CONTRACT.md` amendment,
   `docs/current-api.md`, README, skill). This part does not depend on the decisions of section 2.
   After it an HTML page can save JSON and an agent can read it.
2. After the decisions: the Markdown controls in the viewer and the binding of named controls in
   `editable.js`.

Checks: contract suites of the backend on both stores (who may read and write per access mode,
last write wins per key, the order and paging of the history, every limit, refusal while closed,
removal with the artifact, the origin rule and the rate limit of content writes); codec fixtures
and client, CLI and MCP tests in Python; Node tests of the binding rules; Chromium cases against
the native server (fill, save, reload, a second reader, a closed form, an HTML page using the
script); `scripts/verify manure` on the final tree of each part.

## 11. Not in this version

- A view of values and history in the dashboard, and an "editable" switch there.
- Live updates between open pages: a page shows the values of its load and of its own saves.
- Restoring an old revision, clearing or compacting the history.
- Waiting for an edit (`manure values --wait`); the agent compares revisions.
- `editable:` in the search dialect; values in search.
- Other input types (number, date, file) and a Markdown syntax of its own for inputs.

## 12. Risks

- Other sessions have unmerged work on the same backend files and on the storage port
  (`agent/storage-ports-2`, `agent/manure-clickhouse-skeleton`). The changes here are additions;
  conflicts in `Http.scala`, `Artifacts.scala`, `Metadata.scala` and the contract suites are likely
  and mechanical. Whichever lands second merges the other.
- A public editable artifact accepts anonymous writes into the database: up to 17 MiB per such
  artifact, at 60 writes a minute per client. Editable artifacts are created only by registered
  users.
- Names of controls that are also names of DOM properties (`name`, `title`, `action`, …) are
  removed by the sanitizer today. The viewer will move a control's name to an attribute of its own
  before sanitizing, so that every name works; this needs a test per kind of control.
