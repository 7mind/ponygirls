---
name: manure
description: Store, find and share files and directories on Manure (CLI or MCP). Use before producing a report, plan, mock-up or data bundle to find an earlier one; to publish deliverables; to keep evidence, logs and data too large for Haystack; to hand work to another session; to record terminal demos; to publish a form or page that a person fills in and read back what they entered.
---

# manure skill

Use `manure` (CLI) or `manure-mcp` (MCP stdio) to host files and directories.
Both wrap the same client code; bearer auth never travels on the command line
(env/file only).

## Human-facing deliverables

Prefer Manure for artifacts produced for human consumption: summaries, briefs,
reports, slides, diagrams, images, and other deliverables. Publish the artifact
and return its link, with a concise explanation in chat. This is a preference,
not a requirement to turn every short chat answer into a file.
Respect user restrictions and applicable publication, privacy, visibility, and
expiry policies; this preference does not authorize publishing secrets or
private source data. Do not assume public access is appropriate. If Manure is
unavailable or publication is not authorized, provide the artifact locally and
state that it was not published.

When sharing a Manure link with the user, always show the full URL as plain text on its own line.
Do not use Markdown links, angle brackets, or code formatting.
The URL must remain visible and copyable even when a terminal
cannot follow Markdown hyperlinks.

## Triggers

- Producing a human-facing artifact, even without an explicit upload request.
- About to write a report, plan or review that may already exist.
- Need the logs or data behind an earlier claim.
- Handing work to another session or agent.
- A result too large for Haystack.
- Demonstrating a CLI command or a terminal UI workflow with a replayable recording.
- Needing a decision, a review or answers from a person: publish an editable
  document and read what they entered ([Editable artifacts](#editable-artifacts-collect-answers)).
- "upload this file/dir", "share a static site", "publish artifacts"
- "fetch/download artifact <id>", "unlock external link"
- "list/inspect/delete artifacts", "rotate external password", "whoami"

## Artifacts as memory

An artifact stays after the session that made it (until its expiry, if it has
one), and every registered user can find it. `<level>` below is `internal`,
`external` or `public`, chosen by the publication rules above.

- Find an earlier report before writing one:
  `manure search '<words> tag:<ticket>'`, then `manure fetch <id> <dir>` and
  read the files.
- A new version that supersedes an earlier one (the content of an artifact
  cannot be replaced):
  `manure upload report.md --access <level> --name '<title>' --tag report --tag series=<slug> --tag supersedes=<old id>`.
- The evidence behind a Haystack record (logs, command output):
  `manure upload evidence/ --access <level> --name '<what it shows>' --tag evidence --tag <ticket>`,
  then put the artifact ID and URL into the record.
- Data and logs over 1 MiB, which a Haystack record cannot hold:
  `manure upload results.csv --access <level> --name '<title>' --tag dataset`.
- A handoff bundle, a directory whose `README.md` says where the work stands
  (where the server has viewers enabled, the listing of a directory without
  an index file shows it below):
  `manure upload handoff/ --access <level> --name '<ticket>: handoff' --tag <ticket>`.
- A mock-up to show before an interface change:
  `manure upload mockup/ --access <level> --name '<title>' --tag mockup`.

Tags: what it is (`report`, `plan`, `evidence`, `dataset`, `mockup`, `demo`),
the ticket ID exactly as its tracker writes it, `series=<slug>` on an artifact
that will have versions and `supersedes=<old id>` on each new version. Add
`--hostname "$(hostname -s)"` and `--project-path <root of the main checkout>`,
unless the host name or the path is itself something the owner would not show
to every user of the instance: see [Upload metadata](#upload-metadata).

## Setup (bearer, never manufacture values)

- API origin: `MANURE_URL` (e.g. `http://127.0.0.1:47329` loopback-dev,
  `https://artifacts.7mind.io` production). `MANURE_URL_FILE` holds one URL.
- Token: `MANURE_TOKEN` (43-char base64url) or `MANURE_TOKEN_FILE`
  (exact 43 chars plus at most one LF; haystack codec). One of each pair
  only: setting both direct and file values is `ambiguous-credentials`
  (exit 2, no network).
- External password for unlock/fetch: prefer `MANURE_EXTERNAL_PASSWORD_FILE`
  or `fetch --password-file` (file, haystack 43-char codec); `MANURE_EXTERNAL_PASSWORD`
  or `fetch --password` also work but expose the value via process env/argv
  and possibly shell history. Setting more than one password source is
  `ambiguous-credentials` (exit 2, no network). Passwords are sent only in
  JSON request bodies, never in URLs, logs, or the upload cache.
- `http:` URLs are accepted only for loopback hosts (`127.0.0.1`, `::1`,
  `localhost`, `*.localhost`); anything else must be `https:` (rejected
  before network otherwise).
- Bearer goes ONLY to the configured API origin; content-URL fetch never
  sends it. Grant cookies go ONLY to their exact content host (subdomain mode)
  or origin + `/view/<artifact-id>` prefix (path mode). Cross-origin redirects drop credentials, and any
  cross-origin redirect that would replay a request body (unlock password,
  chunk bytes) is refused outright.
- One `upload`, `fetch` or `search` (CLI command or MCP tool call) reuses a
  connection per origin; a connection never serves another origin, and the
  rules above apply to every request on it.

## Content routing and trust

- Secure default `content_mode: "subdomain"` uses per-artifact origins.
- Explicit `content_mode: "path"` (Nix `contentMode = "path"`) is
  **LOW-SECURITY / TRUSTED CONTENT ONLY**. URLs are
  `https://<api-origin>/view/<artifact-id>`; all artifacts and management
  share one origin. Uploaded JavaScript can exercise a visiting browser's
  authenticated management permissions. Cookie Path is not origin isolation.
  Do not enable it as a workaround for hosting untrusted content.
- Path mode needs no content suffix or wildcard DNS/cert. Its API hostname
  must not start with a 32-lowercase-hex artifact-ID label (startup rejects
  ambiguous URLs). Use returned URLs,
  not invented hostnames. Token-free external/public fetch works in both
  modes; internal authenticated ID fetch remains the API flow.
- Mounted sites must use relative asset URLs. Directory URLs have canonical
  trailing slashes; `/assets/...` targets the API root, not the artifact.
  Uploaded HTML/CSS/JS is not automatically rewritten.

## File viewers (agent publishing)

Upload the source file directly; do not build an HTML wrapper just to make it
readable. With viewer assets enabled, opening a standalone file's returned
content URL in a browser shows:

- `.md` / `.markdown`: formatted Markdown, including tables, fenced
  `mermaid`, `dot` or `graphviz` diagrams, and syntax-highlighted code blocks
  (name the language after the fence: `python`, `sh`, `diff`, `json`, `scala`, …).
- Common images, including `.svg`: an image viewer.
- `.pdf`: a paginated PDF viewer.
- `.mmd` / `.mermaid`: Mermaid diagrams; `.dot` / `.gv`: Graphviz diagrams.
- Source code and configuration (`.py`, `.c`, `.cpp`, `.java`, `.kt`, `.scala`,
  `.go`, `.rs`, `.sh`, `.yaml`, `.toml`, `.nix`, `Makefile`, `Dockerfile`, …) and
  plain `.txt` / `.log`: numbered, syntax-highlighted text. Append `#L12` or
  `#L12-L18` to the viewer URL to point at lines.
- `.diff` / `.patch`: coloured additions, deletions and hunks with totals.
- `.json` / `.jsonl`: formatted view (numbers and strings exactly as stored)
  beside the raw text; invalid JSON is reported with its line and column.
- `.csv` / `.tsv`: a table (first row as header, first 2,000 rows) beside the raw text.
- Logs with ANSI colour codes: rendered colours beside the raw text.
- Audio and video (`.mp3`, `.wav`, `.ogg`, `.m4a`, `.flac`, `.mp4`, `.webm`,
  `.mov`): the browser's player.
- Asciinema `.cast` (asciicast v2/v3, up to 2 MiB for preview): replay in the
  built-in terminal player. See [Record and share a terminal demo](#record-and-share-a-terminal-demo).
- Anything else except `.html`: shown as text when the content is UTF-8 text,
  otherwise a page that offers the download.
- Text over 2 MiB or 50,000 lines shows only its leading part: CSV/TSV as a
  table of the first rows, JSON as plain text; split larger results or link
  the download.

So upload a diff, a JSON result, a CSV table, a log or a script as the file it
is; do not wrap it in Markdown to make it readable.

Renderers are bundled locally; source is not sent to a rendering service.
Viewers provide original-file download links. CLI/MCP fetch remains byte-exact;
non-HTML requests and byte ranges are not replaced with viewer HTML.
Directory paths with `index.html` (preferred) or `index.htm` serve static sites
unchanged. Without an index, browse immediate children and empty/nested directories;
An immediate regular `readme.md` (case-insensitive) renders below the listing
using the local Markdown viewer when enabled. Preference: `README.md`, then
`readme.md`, then lexicographic order for other case variants.
To view a supported file
inside a directory, append `/__manure/view/<segment-encoded-file-path>` to its
content base (e.g. `/__manure/view/reports/summary.md`). Use relative paths for
Markdown resources; automatic external resource loading is blocked. A viewer
is not an authorization change: internal/external/public and expiry still apply.
Do not present the existence of these source changes as proof that a particular
server has been upgraded; verify the deployed instance when that matters.

## Record and share a terminal demo

Use a short asciinema recording when the sequence of terminal output or a TUI
interaction is the useful part of the demo. Record a dedicated session with
synthetic or otherwise approved inputs; don't record your live agent session,
login flow, or shell history. Check that input capture is off in the recorder
configuration (`session.capture_input` in asciinema 3.x). Check
`asciinema rec --help` if flags differ on this host. For a scripted demo with
asciinema 3.x:

```bash
asciinema rec --headless --return --idle-time-limit 2 --capture-env '' \
  -c './demo.sh' demo.cast
```

For an interactive demo, omit `--headless`, set `-c` to the demo program, and
use the private `tui-tmux` PTY from the `tui-testing` skill when available. A
regular shell tool call is not an interactive terminal; use a scripted demo
if you cannot drive a PTY.

Do not put secrets in `-c` (the header can contain the command).
`--capture-env ''` omits environment metadata; it does not clear the demo's environment.
Even with input capture off, echoed commands and sensitive terminal output can
be recorded. Inspect the actual `.cast` header and events before sharing, and
re-record with sanitized inputs if necessary.

When publication is authorized, upload the reviewed `.cast` directly to Manure,
not to asciinema.org and not inside an HTML wrapper. Choose access and expiry
appropriate for the audience; for example:

```bash
manure upload demo.cast --access internal --expires-in 7d --json
```

You can also use `upload_artifact` with the same access and expiry. Briefly
explain what the recording shows and give the user a link as a plain line:

- **Internal:** Use the signed-in dashboard's **Open** link for the returned
  artifact ID (`/#/artifact/<id>?open` on the dashboard origin). This obtains the
  browser grant; the raw content URL alone may not open.
- **Public or external:** Use the returned content URL. For external access,
  deliver the unlock password separately via an approved channel, not in chat
  or in the URL.

Verify browser playback on the target Manure instance before promising it.
If it doesn't offer playback, the user can download the original and run
`asciinema play demo.cast` locally with a compatible recorder (3.x for the
example above).

## Editable artifacts (collect answers)

Upload with `--editable` (MCP `upload_artifact` with `editable: true`). The
files never change; what readers enter is stored beside the artifact as
**values** (key → JSON value) with every edit kept. Read them with
`manure values <id>` (MCP `get_values`).

Who can fill it in: whoever can read it. `public`: anyone with the link.
`external`: whoever has the password. `internal`: signed-in users. Everything
entered is as readable as the artifact, so do not ask for secrets in a public
form. Close it when you have the answers: `manure editable <id> off` (the
values stay readable).

**Markdown** (`.md`): write HTML controls with a `name`, and task lists.

```markdown
## When

<label><input type="radio" name="window" value="tonight"> Tonight</label>
<label><input type="radio" name="window" value="weekend" checked> Saturday</label>

- [x] Rebuild the lexical index
- [ ] Rebuild the embedding index

Reviewer: <input type="text" name="reviewer" placeholder="your name">

<textarea name="notes" rows="4"></textarea>

<button name="decision" value="approve">Approve</button>
<button name="decision" value="reject">Send back</button>
```

- Keys and values: text input and textarea → string; `<select>` → the chosen
  value (`multiple` → array); radios of one name → the chosen `value`;
  checkbox → `true`/`false` (checkboxes of one name with `value`s → array);
  `<button name value>` → its `value`; task items → `task-1`, `task-2`, … in
  document order → `true`/`false`.
- Only `text`, `checkbox` and `radio` inputs exist in Markdown, and every
  input needs a `name`; `<form>`, scripts, styles and other input types are
  removed. Put each radio or checkbox inside its `<label>`; a blank line
  separates HTML from Markdown. Give the radios or checkboxes of one name, and
  the options of one select, different values; a select that may stay
  unanswered has no option with an empty value. The form enables and disables
  its controls itself.
- The reader's changes are saved when they press **Save** (or Ctrl+S), all
  together as one edit; a `<button name=… value=…>` saves at once with its own
  value, so give the form such a button when you need to know that the reader
  is done.
- **A key exists only after the reader changed that control.** `checked`,
  `selected`, `value="…"` and `[x]` are what is shown first, not stored
  values: a missing key means "left as you declared it".

**HTML** (`.html` or a directory with `index.html`): the page brings its own
design and its own code, and loads Manure's script by a relative address
(`../__manure/editable.js` from a page one directory down). The script reads
and writes JSON; it binds no controls, so the page does that itself:

```html
<input id="reviewer"> <label><input id="approved" type="checkbox"> Approved</label>
<button id="save">Save</button> <span id="state"></span>
<script type="module">
  import { load, save } from './__manure/editable.js';
  const reviewer = document.querySelector('#reviewer'), approved = document.querySelector('#approved');
  const { values, editable } = await load();          // values: { key: JSON value }
  reviewer.value = values.reviewer ?? ''; approved.checked = values.approved === true;
  document.querySelector('#save').disabled = !editable;
  document.querySelector('#save').addEventListener('click', async () => {
    try {
      const saved = await save({ reviewer: reviewer.value, approved: approved.checked });   // one edit
      document.querySelector('#state').textContent = `Saved, revision ${saved.revision}`;
    } catch (error) { document.querySelector('#state').textContent = `Not saved: ${error.code}`; }
  });
</script>
```

**Reading**: `manure values <id> --json` returns `editable`, `revision` (the
number of edits so far), `updated_at` and `values`. To wait for an answer,
remember the revision and read again later; a named button's key (`decision`)
tells you the reader finished. `manure edits <id>` lists every edit with its
time and author (a signed-in user, or nobody for public and external links).
`manure set-values <id> key=<json> … [--text key=text] [--remove key]` writes
from your side; a `key=<json>` operand is stored exactly as written. Limits: 256 keys, 64 KiB per value, 1 MiB of values, 20,000
edits or 16 MiB of history per artifact, after which edits are refused.

Two people editing the same input: the later save holds, the earlier one is in
the history. Different inputs do not disturb each other.

## Visibility / access

- `--access internal|external|public` is required on `upload` (and
  `access` on MCP `upload_artifact`).
- `internal`: authenticated reads only (API bearer or grant handoff).
- `external`: password-protected link. The generating call
  (`upload --access external`, `rotate-password`, patch-to-external)
  returns `external_password`. Every registered user can retrieve the current
  password with the dashboard's **Copy current password** or management
  `GetExternalPassword`. It never appears in listings, info, manifests, search,
  payload sidecars, errors or logs. Historical hash-only passwords require one
  explicit `rotate-password` before retrieval is available. Retrieval itself
  does not rotate or revoke grants. Passwords and database backups are secret-bearing.
- `public`: anonymous reads allowed.

## TTL

- `--expires-in 3600|30m|2h|7d|...` (also `expires_in_s` seconds in MCP).
  Range `60..31536000` (365d); invalid values fail before network.
  Expiry cuts authorization immediately (410 authed / 404 anon+content);
  the sweeper deletes physically later.

## Upload metadata

Describe an artifact: always a name and tags; hostname and project path
unless one of them is itself sensitive. Search finds an artifact by these and
by the file paths inside it. CLI: `--name`, repeatable `--tag`,
`--hostname`, `--project-path`; MCP/Python: `name`, `tags` (string array),
`hostname`, `project_path`. The client supplies none of them: without them the
name is the source's name and the others are `[]`, `null`, `null`
(hostname/current directory are never inferred). Metadata is visible to
authorized management/search users and included in the search-provider corpus;
do not put secrets or sensitive local paths in it. Tags, hostname and project
path cannot be changed after upload, and the content cannot be replaced: a new
upload is the only way. Name, access and expiry can be changed later, in the
dashboard or through the management API (`PatchArtifact`; `patch_artifact` of
the Python client), not through the CLI or the MCP tools.

Values are preserved exactly, without trimming or normalization. Up to 32 unique
case-sensitive nonblank tags (128 Unicode scalars each), optional nonblank
hostname (253) and project path (4096). Invalid values fail before network.

## CLI

```bash
manure whoami [--json]
manure list [--limit N] [--cursor C] [--include-expired] [--visibility V] [--state S] [--json]
manure search 'QUERY' [--limit N] [--cursor C] [--json]
manure info <artifact-id> [--json]
manure upload <path> --access internal|external|public [--name N] [--tag T ...] [--hostname H] [--project-path P] [--expires-in 7d] [--resume ID] [--fresh] [--editable] [--json]
manure fetch <artifact-id-or-content-url> <dest-dir> [--password P] [--password-file F] [--json]
manure delete <artifact-id> [--json]
manure rotate-password <artifact-id> [--json]
manure values <artifact-id> [--json]
manure edits <artifact-id> [--limit N] [--before REVISION] [--json]
manure set-values <artifact-id> [KEY=JSON ...] [--text KEY=TEXT ...] [--remove KEY ...] [--json]
manure editable <artifact-id> on|off [--json]
manure --cache-dir <dir> <subcommand>...
manure <subcommand>... --color auto|always|never
```

All global options (`--json`, `--color`, `--cache-dir`, `--allow-insecure-http`)
work before or after the command. `--color auto` is the default: style human
terminal streams only, keeping pipes plain. Nonempty `NO_COLOR` or `TERM=dumb`
disables automatic color; explicit `always`/`never` overrides the environment.
`--json` always disables ANSI, including help and diagnostics. Use `--help` on
any command for operands, limits and safety notes; it never reads credentials.
`--access` remains required on every upload, including resume, and missing
required arguments fail before credential-file reads. Parser errors omit argv
values to avoid disclosing misplaced passwords. Spell long options in full;
implicit abbreviations are not accepted.

Output is human-readable by default, even when piped: artifact tables, labeled
metadata and upload/download/mutation receipts. For automation, pass `--json`
before or after any command (including `delete`); JSON success shapes are
unchanged. Errors remain sanitized text on stderr with empty stdout and the
same exit codes (0 success, 2 usage/validation, 1 other failure). Human output
escapes terminal controls, does not abbreviate IDs/URLs/passwords, and displays
pagination cursors explicitly; continue with `--cursor` and the same list options.
Generated external passwords appear on stdout in either format: do not log them.

- `upload` walks regular files plus empty dirs; symlinks are rejected
  before network. Manifest topology (`__manure`/`api` reserved, no `..`,
  depth/length bounds, file/descendant conflicts) is validated client-side.
- Uploads are chunked, resumable, and published atomically. After every
  successful init the CLI writes `<cache>/uploads/<id>.json`
  (`artifact_id`, `api_base`, `local_path`, `manifest_sha256`, `access`, `tags`, `hostname`, `project_path`;
  never secrets). Plain `upload <path>` auto-resumes when exactly one
  record matches, including exact metadata; `--resume ID` selects and rejects
  metadata mismatch; `--fresh` inits anew. Older cache records mean empty
  metadata only, not a wildcard. Resume verifies the actual server metadata
  before mutation or success; changed metadata never reuses the old artifact.
  Changed sources fail `source-changed` (exit 2). A resumed external
  upload explains the missing password with a `rotate-password to re-issue`
  note. With `--json` this remains `external_password: null` plus
  `password_note: "rotate-password to re-issue"`.
- `fetch` streams with `Range`, writes temp plus atomic rename, verifies
  SHA-256 per file, recreates empty dirs, and never creates, follows, or
  overwrites symlinks. Token-free external fetch uses the content URL:
  JSON unlock POST (with `Origin`), in-memory grant cookie,
  `/__manure/manifest`, ranged `/__manure/files/.../content`.

## MCP stdio (`python -m manure.mcp`)

- Real JSON-RPC 2.0 over stdio, one object per line, no `Content-Length`
  framing. Stdout carries only protocol messages; diagnostics go to stderr.
- Version `2025-11-25`. Lifecycle: `initialize` → `notifications/initialized`
  → `ping` / `tools/list` / `tools/call`.
- Tools: `whoami`, `list_artifacts`, `search`, `get_artifact`, `get_manifest`,
  `upload_artifact`, `fetch_artifact`, `delete_artifact`,
  `rotate_external_password`, `get_values`, `set_values`, `set_editable`.
  Read tools are read-only+idempotent; upload/fetch/delete/rotate and the two
  value writers are open-world. Auth comes from process env
  with the same precedence/ambiguity rules as the CLI.
- `get_values {artifact_id, edits?}` returns `values` (key → JSON value),
  `revision`, `updated_at`, `editable`, and with `edits: N` the latest N edits.
  `set_values {artifact_id, set?, remove?}` writes one edit; `set_editable
  {artifact_id, editable}` opens or closes.

### Search expressions

Search finds an artifact by its name, tags, hostname, project path and the file
paths inside it, never by file contents. Two recipes:

- an earlier artifact on a subject, by words plus an exact tag:
  `manure search '<words> tag:<ticket>'`;
- the versions of a series, the latest first:
  `manure search 'tag:series=<slug> sort:created_at direction:desc'`, which
  finds the versions that carry the tag.

Without an explicit `mode:`, any of `state:`, `sort:`, `expired:` and
`direction:` selects the catalogue listing: the words then become one literal
substring of name, ID, tags, hostname or project path (not of file paths), and
`kind:` and `owner:` are refused. With an explicit retrieval mode those four
fields are refused. The `total` of a semantic or hybrid result (`Count:` with
scope `CandidateWindow`) is the size of the candidate window, not the number of
matches; a lexical total (`ExactMatches`) is exact.

CLI `manure search 'QUERY' [--limit N] [--cursor C] [--json]` and MCP `search`
(required `query`, optional `limit` / `cursor`) share the dashboard query dialect,
with no separate filtering arguments. CLI output is human-readable unless
`--json` is supplied; retrieval output includes evidence, provenance and count
scope. Bad expressions exit 2; an explicit unavailable mode is an error, never substituted:

```text
access:public state:ready sort:name direction:asc report
mode:lexical access:internal kind:dir owner:"Exact User" "quarterly report"
mode:semantic tag:release tag:report hostname:build-host project:"/work/project" text:"release notes"
```

Without `mode:`, search text runs `hybrid` when the server offers it, else
`lexical`; a hybrid search the server cannot run (`search-unavailable`) is
re-run once lexically. Each substitution prints `Hybrid search is not available
on this server: <reason>; showing lexical results` (CLI stderr; MCP `notice`).
The effective mode is shown (`Mode:` line; MCP `mode`). Semantic/hybrid pages
report `pending` items whose current version is not yet indexed (an older indexed
version may still match; CLI stderr note; MCP `pending_note`).
No text, a catalogue-only field or `--cursor` selects `mode:catalogue`, which
matches literal name/artifact-ID/tag/hostname/project substrings, hides
expired items and sorts `created_at desc`. Catalogue-only fields are `state`,
`expired`, `sort`, `direction`. Retrieval-only fields are `kind:file|dir` and
`owner:<exact creator>`. `access:internal|external|public`, repeatable
`tag:<exact tag>`, `hostname:<exact host>` and `project:<exact path>` work in all
modes. These metadata values are case-sensitive exact matches; repeated tags
require all of them (AND), with no duplicates.
Retrieval modes `lexical`, `semantic`, `hybrid` search artifact metadata/manifest
paths, not file bytes; retrieval requires nonblank text and rejects cursors.
Semantic/hybrid use the configured provider; only a defaulted hybrid falls back, visibly.
Fields conjoin; Boolean metadata expressions are unsupported. Only distinct
tags may repeat. Field names are case-insensitive, closed values lowercase. Quote values with JSON strings.
Bare quoted retrieval phrases preserve their quotes for the English search
engine. Use `text:<JSON string>` for exact text or literal colon/operator-shaped
data; do not combine it with bare terms. Expressions over 131072 UTF-16 units, compiled search text over 4096 UTF-16 units,
invalid fields/values/escapes and unsupported filter combinations fail explicitly.
See `docs/query.md` for all sort values and pagination semantics.

## Safety

- Do not paste tokens, passwords, or grant values into chat, URLs, or logs.
- Do not overwrite or follow symlinks in fetch destinations.
- Public links are world-readable; external links need the password;
  internal links need the API token or a grant handoff.
- An artifact cannot be replaced in place (the CLI has no such command); a
  correction is a new artifact with a new URL. Upload it, re-point the links
  you know of, read each back, and only then delete the superseded artifact:
  deleting first left a tracker link dead for a few minutes, at most seven.
  If links may exist that you cannot list or edit, do not delete; let the
  old one expire (hypothesis).
