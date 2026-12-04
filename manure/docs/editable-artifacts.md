# Editable artifacts: values and edits

Normative for the values of an artifact, their history, the form of a Markdown document in the viewer and the
script for an artifact's own pages. Owner decision Q410: a change is saved by a Save action, not as it is made.
Design and rationale: `docs/drafts/20261204-1650-manure-editable-artifacts.md` in the repository root.

An artifact's files never change. What readers enter is kept beside the artifact as **values**; an agent reads it
with `manure values <id>`.

## 1. Values and edits

- An artifact has **values**: a map from a key to a JSON value. A key is 1 to 128 Unicode scalars without control
  characters (U+0000 to U+001F, U+007F to U+009F). A value is any JSON value, kept as the text that was sent: it is
  never re-encoded, so a number keeps its digits and its spelling, whatever a client's number type can hold. A value
  nests arrays and objects at most 64 deep and names no object key twice.
- A write is an **edit**: keys to set (with their values) and keys to remove, applied together or not at all. An
  edit names no key twice and sets or removes at least one.
- Every accepted edit gets the next **revision** (1, 2, …) and is kept with its time and its author. The revision
  of an artifact is the number of its edits.
- **Of two edits of a key the later one holds.** A request carries no revision and no condition: edits of different
  keys do not disturb each other, and an edit of a key replaces what an earlier one wrote.
- An edit that leaves every value as it is (the same text for every key it sets, and no key removed that exists) is
  not recorded and answers the values as they are. A repeated request therefore adds nothing.
- The author of an edit is the user id of the manager who made it through the management API, or of the signed-in
  user whose grant reads an internal artifact. An edit through a public or an external artifact's content has no
  author. No address is recorded.

## 2. Who reads and writes

| Access of the artifact | Reads the values | Writes while the artifact is editable |
|---|---|---|
| public | anyone with the link | anyone with the link |
| external | whoever presents the password or its grant | the same |
| internal | a signed-in user's content grant | the same |
| any (management API) | every registered user and agent | the same |

- An artifact is **editable** while it is open for editing. It is opened and closed by `SetEditable`: by its owner
  while it is an upload, by every manager once it is ready (as for `PatchArtifact`). A new artifact is closed.
- While an artifact is closed, every write is refused with `not-editable`, a manager's too. Closing keeps the
  values and the edits; they stay readable.
- Values are read and written through the content address by whoever may read the artifact's files there, and
  under the same conditions: the artifact is ready and unexpired; anything else is `not-found`, a missing password
  `password-required`, a missing grant `grant-required`. A management credential is nothing at a content address.
- A manager reads the values of any stored, unexpired artifact; an expired one answers `expired`. A manager writes
  values of a ready artifact only (`state-conflict` before).
- Values are as readable as the artifact: what a reader enters into a public artifact, every other reader of it
  can read.

## 3. Limits

| Limit | Value | Refusal |
|---|---|---|
| keys of one artifact | 256 | `too-large` |
| one value | 65,536 bytes of JSON text | `too-large` |
| all keys and values of one artifact | 1 MiB | `too-large` |
| edits of one artifact | 20,000 | `quota-exceeded` |
| stored changes of one artifact's history | 16 MiB | `quota-exceeded` |
| writes from content pages | 60 a minute per artifact and client | `rate-limited` |
| one request | `max_request_body_bytes` | `too-large` |

- The limits on values are judged on the values as they would be after the edit: an edit that removes keys and
  sets others in their place is accepted at the bound, all 256 at once included. One edit sets at most 256 keys and
  removes at most 256 (`too-large` beyond).
- **At a bound of the history the artifact refuses further edits; no edit is ever dropped to make room.** On a
  public artifact anyone can overwrite the values, and the history is then the only way back.
- The client of the rate limit is the client of the unlock throttle (`CONTRACT.md` §5.8). Reads are not counted. A
  manager's writes count as management mutations instead.
- The limits are constants of the server (`Limits`), not configuration keys.

## 4. API

Model `manure.api` 1.0.0, changed by additions only: no existing type gained a field.

```
data ValueEntry { key: str json: str }                  // json: the value as JSON text
data ValueChange { set: lst[ValueEntry] remove: lst[str] }
data ArtifactValues { artifactId: str editable: bit revision: i64 updatedAt: opt[str] entries: lst[ValueEntry] }
data Edit { revision: i64 createdAt: str author: opt[str] change: ValueChange }
data EditPage { edits: lst[Edit] nextBefore: opt[i64] }
```

| Command | Result | Rules |
|---|---|---|
| `GetValues {artifactId}` | `ValuesInfo {values}` | any manager; unexpired artifact; an artifact that was never opened is closed, at revision 0, without entries |
| `PutValues {artifactId, change}` | `ValuesInfo` | any manager; ready and editable; a management mutation (Origin rule, mutation rate) |
| `SetEditable {artifactId, editable}` | `ValuesInfo` | owner while an upload, any manager when ready; a management mutation |
| `ListEdits {artifactId, before, limit}` | `EditHistory {page}` | any manager; newest first; `limit` 1 to the list limit of `GetCapabilities` |
| content `GetValues {}` | `ValuesInfo` | whoever reads the artifact's content |
| content `PutValues {change}` | `ValuesInfo` | the same, while editable; `Origin` must be the exact origin of the content address, else `forbidden`; rate limit of §3 |

- `entries` are in the order of the keys' UTF-8 bytes. `updatedAt` is the time of the last edit, null before the
  first.
- `ListEdits` answers the edits whose revision is below `before` (all without it; none for a `before` that no
  revision is below). `nextBefore` is the revision to continue from, null when no older edit is left. A page holds
  at most `limit` edits and ends before the edit that would take its keys and values beyond 1 MiB, so it may hold
  fewer than `limit`; it holds at least one edit when one exists, and that one alone may be larger (an edit sets
  at most 1 MiB and names at most 256 keys to remove).
- New error code `NotEditable` (`not-editable`, HTTP 409). `too-large` and `quota-exceeded` are 413, `rate-limited`
  429 with `Retry-After`.
- `GetValues` and `ListEdits` may be sent again by a client that lost its connection; `PutValues` and
  `SetEditable` are sent at most once.
- An older client's requests are unchanged. An older server refuses the new commands as `bad-envelope`.

## 5. A Markdown document as a form

The agent writes ordinary HTML controls with a `name`, and GFM task lists:

```markdown
## When

<label><input type="radio" name="window" value="tonight"> Tonight</label>
<label><input type="radio" name="window" value="weekend" checked> Saturday morning</label>

## Scope

- [x] Rebuild the lexical index
- [ ] Rebuild the embedding index

Shards: <select name="shards"><option>2</option><option selected>4</option></select>

Reviewer: <input type="text" name="reviewer" placeholder="your name">

<textarea name="notes" rows="4"></textarea>

<button name="decision" value="approve">Approve</button>
<button name="decision" value="reject">Send back</button>
```

| In the document | Key | Value |
|---|---|---|
| `<input type="text" name="k">`, `<textarea name="k">` | `k` | string |
| `<select name="k">` | `k` | the chosen option's value |
| `<select name="k" multiple>` | `k` | array of the chosen options' values, in the order of the options |
| `<input type="radio" name="k" value="v">` (several share `k`) | `k` | the `value` of the chosen one |
| `<input type="checkbox" name="k">` | `k` | `true` or `false` |
| `<input type="checkbox" name="k" value="v">` (several share `k`) | `k` | array of the checked `value`s, in the order of the document |
| `<button name="k" value="v">` (several share `k`) | `k` | `v`; written at once when clicked |
| `- [ ] item`, `- [x] item` | `task-1`, `task-2`, … in the order of the document | `true` or `false` |

- The key of a control is its `name` without surrounding whitespace. A name that is no key (§1; the empty name
  too) leaves the control out: it is disabled and says so.
- The form itself sets whether its controls accept input, whatever the document declares (`disabled`): all of them
  do while the artifact is editable, except the buttons while a save is on its way. A field that readers should
  only read is `readonly`.
- **A key exists only after a reader changed its control.** What the document declares (`checked`, `selected`,
  `value="…"`, `[x]`) is shown until then and is never written by itself. A missing key means "left as declared".
- A change is **unsaved** until the reader saves: the Save button of the editing toolbar or Ctrl+S (⌘S). A save
  writes every unsaved key as one edit. A named button writes its own key at once, together with whatever is
  unsaved, as one edit. Discard returns every unsaved control to what is stored.
- While a save is on its way no second one starts: Save, Discard and the named buttons are disabled until it is
  answered. The other controls stay open; what a reader does to them meanwhile, to a key that is being saved
  included, is unsaved after the answer.
- After a save the form shows what is stored then, other readers' edits included, and keeps what its reader
  entered meanwhile. Open pages do not follow each other otherwise.
- The first control of a name decides its kind. Radios, checkboxes with a `value` and buttons share a name; any
  other second control of a name, and a control of another kind than its name's first, takes no part: it is
  disabled and says so. Radios or checkboxes of one name with one `value`, and options of one select with one
  value, are one choice shown more than once: which of them shows it is not specified.
- Radios of one name of which none is chosen have no value: nothing is written for them.
- A stored value that a control cannot show is not overwritten unless the reader chooses: a value that is no option
  of a select leaves it as declared, a value that is no `value` of the radios leaves them unchosen, and of a stored
  array a select of several options and checkboxes show the values they offer. A text field shows a stored value
  that is no string as its stored JSON text. A field is compared with a stored value as it shows it (a field of
  one line shows no line breaks), so a field that was touched and left as it was is not unsaved.
- Inputs of any type but `text`, `checkbox` and `radio` are removed, as are inputs without a `name`, `form`
  elements, event handlers, scripts and styles: the viewer's rules for uploaded Markdown are otherwise unchanged.
  The type is judged as the sanitizer leaves it. A bound control does not keep the document's `name` (radios carry
  a generated group name), so any key is a usable name, `title` and `constructor` included.
- **When a document is a form.** A document that declares a control (a task-list item, or a control with a `name`
  that the rules above leave in it) asks once for the values of its artifact. It is a form when the artifact is
  editable or holds a value: editable, the controls are live and the meta line is the editing toolbar; closed with
  values, the controls show the values and are disabled. Otherwise, and for every document without controls, the
  document renders as it always did (inputs of an upload are removed, task lists are static). When the service
  does not answer that question, the document is shown that way with a notice, never as a form that cannot save.
- A README shown under a directory listing shows its form read only and links to the document's own page, where it
  is filled in.
- Leaving a page with unsaved changes asks first. A refused save keeps what was entered and says why; when the
  artifact was closed meanwhile the form becomes read only, and leaving it still asks. A save that got no answer,
  or the answer that the service is unavailable, is said to be unconfirmed: whether it was stored is not known.
  Saving again writes the same keys once more, as any save does: it adds no edit where the values are still what
  it writes (§1), and it holds over what another reader wrote to those keys in between.
- Raw view, section and table copy and Download original work on the source as before. Download PDF renders what
  the controls show at that moment (☑/☐, ◉/○, the text of fields, the labels of the chosen options, the label of
  a button in brackets), in preformatted text too. As for all text of the export, what the document marks `hidden`
  is left out, and a character the PDF fonts lack refuses the export.

## 6. An HTML page: `__manure/editable.js`

The server does not rewrite uploaded pages. A page loads the script itself, by an address relative to the page so
that it works in both hosting modes: `./__manure/editable.js` from the artifact's root, `../__manure/editable.js`
one directory down. The script is served to whoever may read the artifact, and is absent where the operator
disabled the viewers (`viewer_dir: null`).

From the page's own code, any JSON:

```html
<script type="module">
  import { load, save, ValuesError } from './__manure/editable.js';
  const { values, revision, updatedAt, editable } = await load();   // values: { key: JSON value }
  await save({ board: { columns: ['todo', 'done'] }, done: true });  // one edit; answers the values after it
  await save({}, { remove: ['draft'] });
</script>
```

A value is stored as `JSON.stringify` writes it, with its rules inside a value (a number that is not finite and
`undefined` in an array become `null`). `load` also answers `json`: the stored texts by key, where a number of more
digits than a JavaScript number holds is exact. `save` rejects with a `ValuesError` whose `code` is the server's
(`not-editable`, `too-large`, `quota-exceeded`, `rate-limited`, `password-required`, `grant-required`, `not-found`)
or `unavailable` when no answer of this request arrived; what is no edit (nothing to set or remove, a value that
`JSON.stringify` does not write: `undefined`, a function, a symbol, a BigInt, a cycle) is a `TypeError` before any
request.

Without code of the page's own, a form:

```html
<body data-manure-bind>
  <input type="text" name="reviewer">
  <label><input type="checkbox" name="approved"> Approved</label>
  <button data-manure-save>Save</button> <span data-manure-status></span>
  <script type="module" src="__manure/editable.js"></script>
</body>
```

- Under the first element marked `data-manure-bind`, every control with a `name` that exists when the script runs
  is bound by the table and the rules of §5 (task lists are Markdown's). Radios of one name are one choice within
  one form of the page, as the browser groups them. A change is unsaved until an element marked `data-manure-save` is
  clicked, Ctrl+S is pressed, or a form inside the bound element is submitted; such a form is never sent to its
  address, while the values are still being read either. An element marked `data-manure-save` only saves: neither
  its own `name` nor that of a button around it is a key.
- What the page's HTML declares (`value`, `checked`, `selected`) is what a control shows until somebody changes it.
  What a control shows beyond that when the values have been read (typed while the page loaded, set by a script of
  the page, restored by the browser) is such a change: unsaved, and written by the next save. A page that computes
  what its controls start with sets it as what it declares (`defaultValue`, `defaultChecked`, `defaultSelected`).
- From the moment the script runs the page asks before it is left while a control shows what nobody saved: until
  the values are read (`loading`) that is whatever the page does not declare.
- The script itself sets `disabled` of the bound controls and of the save elements, whatever the page declares: the
  bound controls are disabled while the artifact is closed, the bound buttons while a save is on its way, a save
  element unless something is unsaved. A field that readers should only read is `readonly`. When the values cannot
  be read, nothing of the page's controls is changed.
- The page can style and follow the form: the bound element carries `data-manure-state` (`loading` until the
  values are read, then `saved`, `unsaved`, `saving`, `failed` or `closed`; `unavailable` when the values could not
  be read), `data-manure-revision` and, after a refusal, `data-manure-error`; an unsaved control carries
  `data-unsaved`; a button whose value is stored has `aria-pressed="true"`; elements marked `data-manure-status`
  receive the state in words; a `manure:state` event with the state as its detail (`phase`: `ready`, `saving`,
  `failed` or `unavailable`) is dispatched on the bound element after every change.
- **Not bound**: inputs of other types (`number`, `date`, `file`, …), a second control of a name that is no group,
  a radio in another form than the first radio of its name, a control whose name is no key, and controls that the
  page adds after the script ran. Those that exist when the script runs carry `data-manure-unbound` and a
  console warning names them; they stay as the page made them (a page's control is disabled only by the page).
  Their values are the page's to save with `save`.
- `await bind(element)` binds another element of the page's own document, with the controls it has when `bind` is
  called, and answers the form's session (`save()`, `discard()`, `act(key, value)`, `state`); it rejects with a
  `ValuesError`, binding nothing, when the values cannot be read. An element is bound once.

## 7. Clients

```
manure upload ./review.md --access public --editable   # publish and open for editing
manure values <id> [--json]                             # editable, revision, every key with its value
manure edits <id> [--limit N] [--before REV] [--json]   # the history, newest first
manure set-values <id> key=<json> … [--text key=text] … [--remove key] …
manure editable <id> on|off                             # open or close; closing keeps the values
```

- `upload --editable` opens the upload before its first chunk, and again when the same command resumes it, so no
  published artifact of that command is closed. Its result carries `editable: true`. Without the flag nothing is
  changed and the result is as it was.
- `set-values` stores a `key=<json>` operand as it is written, digit for digit, and refuses one that is not one
  JSON value or names an object key twice.
- `values` and `edits` print each stored value as one line of JSON of the same value: the stored text, in which a
  line break or tab between tokens is a space and a character that is not printable is its `\u` escape. With
  `--json` each value stands in the output as JSON of the same value, its numbers digit for digit and, as
  everywhere in `--json` output, its characters outside ASCII as `\u` escapes.
- MCP: `upload_artifact` takes `editable`; `get_values` (optionally with the latest `edits`), `set_values`
  (`set`: object of JSON values, `remove`: keys) and `set_editable`. `get_values` answers the values as `--json`
  does. What `set_values` writes went through JSON-RPC first: a number is stored as an integer or a double, and of
  a name given twice in an object the last holds.
- Python: `ManureClient.get_values`, `set_values`, `set_editable`, `list_edits`. A value of a result is a
  `JsonText` (`.text`: the stored JSON, character for character; `.value()`: decoded by Python, which refuses a
  number it cannot hold); `set_values` sends a `JsonText` as it is and any other value as `json.dumps` writes it.
  `dumps_json` writes a result as JSON with each text standing as JSON of its own (numbers digit for digit;
  characters outside ASCII as escapes unless `ensure_ascii=False`) and refuses a float that is not finite.

## 8. Storage and what stays untouched

- PostgreSQL migration 6: `manure.artifact_editing` (flag, revision, time of the last edit, bytes of history),
  `artifact_values` (key, value) and `artifact_edits` (revision, time, author, change), each referencing the
  artifact with `ON DELETE CASCADE`. Keys, values and changes are exact UTF-8 in `bytea`.
- Values and edits are removed with the artifact: by deletion, by the expiry sweep, by an abandoned upload.
- They are not in the artifact's row, manifest, files, downloads (`manure fetch`), catalogue or search. An edit
  changes nothing of the artifact itself and is no upload activity.
- They are stored unencrypted, as the artifact's metadata is. Backups of the database hold them.

## 9. Trust

- **Path mode** (`content_mode: "path"`): every artifact and the dashboard share one origin, so a script of one
  artifact can read and write another artifact's values, as it can already use a visitor's management session
  (`CONTRACT.md` §0.1). Editable artifacts add nothing to that and remove nothing from it. In subdomain mode an
  artifact's scripts cannot write another artifact's values (the origin rule of content writes), and read them
  only where any anonymous client could.
- An editable public artifact accepts writes from anyone: up to the limits of §3 per artifact, at the rate of §3
  per client. Only registered users create artifacts and open them.
- There is no compare-and-set and no locking: a form is a shared sheet, not a ballot. Who needs one answer per
  person collects it under different keys.

## 10. Not provided

A view of values and history in the dashboard; live updates between open pages; restoring a revision; clearing or
compacting a history; waiting for an edit; `editable` in the search dialect; inputs of other types in Markdown; a
Markdown syntax of its own for inputs.
