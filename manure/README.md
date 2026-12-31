# manure — human/agent file & directory hosting

Authenticated file and directory hosting behind `artifacts.7mind.io`.
Python ≥3.12, stdlib only, no runtime dependencies.
Service/storage supported runtime is Linux (exclusive `data_dir` claim
requires Linux abstract Unix sockets, fails closed elsewhere);
CLI/MCP client portability beyond Linux is unverified.
The native server is built by default for a CPU with x86-64 level 3 and the SHA extensions
(as examples from general knowledge, not a check: AMD Zen and later and Intel Ice Lake and later generally have
them, but low-power and older server lines of the same years can lack AVX2 or SHA; `/proc/cpuinfo` decides);
on a CPU without those features it exits at once with status 1 and a message naming the required features. Such a host
sets the oldest baseline, `smind.hm.services.agentic.nativeCpuTarget = { march = "compatibility"; features = [ ]; };`, or builds the
package with `override { cpuTarget = { march = "compatibility"; features = [ ]; }; }` (root README, `agenticServicesServer`).
Normative spec: `CONTRACT.md` (v0.2.0 plus explicit path-mode amendment); this README is a handoff
summary, not a second contract. Where they disagree, `CONTRACT.md` wins.

> Docs state: commands/JSON ran against the Python-era server+UI and client/CLI/MCP
> snapshots on 2026-10-08; the server is now the Scala/native backend
> ([backend/README.md](backend/README.md)). Nix modules were still under repair —
> re-validate Nix examples if they change. Not acceptance until the
> parent F/B/N gates (`CONTRACT.md` §13).

## What it does

- Upload a **file** or a **directory** (regular files plus **empty
  directories**, preserved in the manifest and recreated on fetch;
  symlinks rejected). **Chunked** (server-dictated, default 1 MiB),
  resumable, atomically published: readers never see partial artifacts. On MongoDB and ClickHouse, an upload resumed
  with a different chunk size may be refused part-way when the next receipt would exceed the store's limit. If the
  server reports `restart-upload-required`, delete that artifact and start the upload again with the current settings.
- Dirs with `index.html` (preferred) or `index.htm` serve as static
  sites unchanged; without an index, browse immediate files/subdirectories
  (including empty directories), with a local Markdown preview of `README.md`.
  A site cannot install a service worker: the server refuses a worker's script
  (CONTRACT §7.3), so a site's offline copy, and a site that needs its service
  worker to function, do not work here. Its dedicated and shared workers work.
- All **registered users** (human/agent `type` is attribution only)
  **share all artifacts**: anyone authenticated lists, inspects, and
  deletes anything (only in-progress-upload mutation is owner-checked).
  No per-artifact ACLs, no versioning (re-upload = new artifact).
- `internal` (authed reads) / `external` (password link, password
  returned at issuance and retrievable by every registered user; older
  hash-only passwords need one explicit rotation first) /
  `public` (anonymous reads); optional TTL on upload.
- **Editable artifacts**: an artifact opened for editing (`upload --editable`)
  collects **values** from its readers, kept beside the unchanged files with
  their full history; the agent reads them with `manure values <id>`. A
  Markdown document becomes a form, an HTML page uses a small script
  ([Editable artifacts](#editable-artifacts)).

## Optional tags and provenance metadata

Uploads may explicitly attach tags, source hostname and project path:

```bash
manure upload ./report.md --access internal --tag release --tag report --hostname build-host --project-path /work/project
```

Python `init_upload` / `upload_path` and MCP `upload_artifact` accept optional
`tags` (string array), `hostname`, `project_path`, defaulting to `[]`, `None`,
`None` (JSON `null`). Hostname/cwd are never discovered automatically. Values
are preserved exactly: no trimming, host resolution or path normalization.
Up to 32 exact unique nonblank tags (128 Unicode scalars each); optional
nonblank hostname (253 scalars) and project path (4096 scalars). Invalid values
fail before network. Metadata is returned in artifact info/list/search and
upload results; it is immutable after init, so changing it requires a new upload.
These are searchable metadata, not secrets: they can reach the configured
embedding provider. Avoid sensitive hostnames/paths unless authorized.

Python/CLI/MCP HTTP responses have a finite 32 MiB transport ceiling, checked
both against `Content-Length` and while reading. This accommodates the default
maximum 200-row catalogue/search pages even when maximum-size metadata uses
12-byte JSON surrogate-pair escapes per Unicode scalar; oversized replies still
fail with `too-large`.

Resume cache records include this metadata, not only the source manifest.
Auto-resume selects only an exact metadata match; `--resume ID` rejects a
mismatch before network and verifies actual server metadata before mutation or
success. Old records without metadata fields mean empty tags/no hostname/no
project path, not a wildcard. `--fresh` initializes a new artifact.

## Convenient file viewers

Opening a standalone Markdown, image (including SVG), PDF, Mermaid (`.mmd`,
`.mermaid`) or Graphviz (`.dot`, `.gv`) artifact in a browser opens a formatted
viewer with an original-file download. Markdown supports GFM and fenced
`mermaid`, `dot` and `graphviz` diagrams; other fenced code blocks are syntax
highlighted and have a Copy control. Rendering uses bundled browser code;
there are no CDN or external rendering-service requests. External resources in
Markdown are not loaded automatically. **Download PDF** in a Markdown file's
viewer saves the formatted document directly in the browser, from either tab.
**Download original** still returns the source bytes.

Text files open as numbered text whose line numbers are links (`#L12`,
`#L12-L18`): source code and configuration are syntax highlighted (Python, C and
C++, Java, Kotlin, Scala, Go, Rust, shell, YAML, TOML, Nix and others), `.diff` and
`.patch` are coloured by line, `.json` and `.jsonl` get a Formatted | Raw switch,
`.csv` and `.tsv` a Table | Raw switch, and a log with ANSI colour codes a Rendered |
Raw switch. A text file over 2 MiB or 50,000 lines shows its leading part with a note. Audio and
video files open in the browser's player. Asciinema `.cast` recordings (asciicast
v2/v3) open paused in the locally bundled terminal player with playback, seek,
fullscreen and original download. Upload the `.cast` file directly to Manure;
there is no asciinema.org upload or external rendering service. For recording and
sharing instructions see `manure/skill/SKILL.md`.

Every other file except HTML has a viewer page too: unlisted types are shown
as text when the file is UTF-8 text, and otherwise (like archives) as a card
that offers the download.
HTML is always served as the page it is. Details and limits:
`manure/web/viewer/README.md`.

Non-HTML requests, range requests and existing attachment routes still return
original bytes. On their own and raw URLs, files of text types are
`text/plain; charset=utf-8`, audio and video files have their media types, and
`.cast` files use `application/x-asciicast`. Types that are not listed stay
`application/octet-stream`. Directory paths with an index remain unchanged static
sites. Without an index, a directory page lists immediate children with parent/nested navigation, viewer
links for supported files and original-file downloads. An immediate `readme.md` file
(case-insensitive) renders below the listing through the same local Markdown viewer.
Preference is `README.md`, then `readme.md`, then lexicographic case-variant order.
With viewers explicitly disabled, listing and raw-file links remain available
without a README preview. An explicit
`<content-base>/__manure/view/<segment-encoded-file-path>` opens a supported
file in a viewer without changing its static asset URL. The inline raw route
is `<content-base>/__manure/raw/<segment-encoded-file-path>`; the attachment
route remains `<content-base>/__manure/files/<segment-encoded-file-path>/content`.
All routes retain artifact authorization, expiry and revocation checks.

The packaged service installs viewer assets. Source development requires building
`manure/web/viewer` first; see its README. `viewer_dir` selects the asset
directory (development default `manure/web/viewer/dist`); explicit JSON `null`
disables viewers and preserves raw serving. Missing configured assets produce a
visible error, not a silent fallback. This feature does not remove path mode's
shared-origin trust limitation or authorize deploying a new server.

## Editable artifacts

Normative text: [`docs/editable-artifacts.md`](docs/editable-artifacts.md).

```bash
manure upload ./review.md --access public --editable   # publish and open for editing
manure values <id>                                      # what readers entered
manure edits <id>                                       # every edit, newest first
manure set-values <id> verdict='"done"' --remove draft  # the agent's own edit
manure editable <id> off                                # close; the values stay readable
```

- Whoever can read the artifact can fill it in while it is open: anyone with
  the link for `public`, whoever has the password for `external`, signed-in
  users for `internal`. Of two edits of a key the later holds; every edit is
  kept; nothing of the artifact's files changes.
- **Markdown**: write HTML controls with a `name` (`<input type="text">`,
  `<textarea>`, `<select>`, radios, checkboxes, `<button name value>`) and GFM
  task lists (`- [ ] …`, keys `task-1`, `task-2`, …). The viewer shows an
  editing toolbar; changes are saved by **Save** (Ctrl+S) as one edit, and a
  named button saves at once with its own value. A key exists only after a
  reader changed its control.
- **HTML**: `import { load, save } from './__manure/editable.js'` reads and
  writes any JSON from the page's own code.
- Limits per artifact: 256 keys, 64 KiB a value, 1 MiB of values, 20,000 edits
  or 16 MiB of history (then edits are refused; history is never dropped); 60
  writes a minute per client from content pages.
- Values are as readable as the artifact, and in path mode a script of any
  artifact can reach them, as everything else on the shared origin.

## Opt-in LOW-SECURITY path hosting (TRUSTED CONTENT ONLY)

The secure default remains `content_mode: "subdomain"`: each artifact has
its own origin. Opting into **`content_mode: "path"`** instead serves all
artifacts at **`https://<api-origin>/view/<artifact-id>`**, on the SAME origin
as the dashboard/API and every other artifact. **Uploaded JavaScript can
exercise a visiting browser's authenticated management permissions and read
other accessible artifacts. Do not host untrusted HTML/JavaScript here.**
HttpOnly, SameSite, cookie `Path`, CSP and exact Origin checks do NOT restore
origin isolation. Path mode is a deliberate security downgrade, not a
replacement security boundary.

Set JSON `"content_mode": "path"`; `content_suffix` may then be omitted
(no dummy suffix). In Nix set `smind.services.manure.contentMode = "path";`
and omit `contentSuffix`. Only the API hostname/certificate is needed; the
managed proxy creates no wildcard content vhost. The setting is explicit;
there is no automatic fallback from subdomain mode. After a switch from path
mode to subdomain mode, a stored address `https://<api-origin>/view/<id>/…`
still leads on: `GET` answers `308` to `https://<id>.<content-suffix>/…` with
the rest of the path and the query unchanged, for every id and without a
lookup (other methods stay `404`; CONTRACT §7.3.2). A path-mode API hostname
must not start with a 32-lowercase-hex artifact-ID label: such ambiguous
configurations are rejected so existing subdomain URLs keep their meaning.

A browser may hold a service worker that an artifact's script installed while
path mode served it, under a version of the server that did not yet refuse a
worker's script (CONTRACT §7.3). It keeps that worker across the switch, and
asks it before the server about every navigation to an address under the
worker's `/view/<id>/`. What the worker answers itself is a page of the API
origin, with the session at hand, and the server is not asked: neither the
`308` nor a refusal reaches that browser there, until its data for the site is
cleared. If path mode held trusted content only, as it demands, this is a
stale page at an old address in some browsers. A deployment that cannot vouch
for what was uploaded in path mode should, when it leaves path mode, move the
dashboard and the API to a host name that never served artifacts: on the old
name a leftover worker finds no session and no API, and can only show a page
of its own under that name. A worker left on a host of `allowed_api_origins`
is in that position without a move: after the switch that host is none of the
service's, every request to it is answered `bad-host`, and the worker stays,
with neither API nor dashboard on that name. The server removes no worker
from a browser; clearing the site's data in the browsers concerned does.

Directory entry URLs redirect to `/view/<id>/` (and nested directories to
trailing-slash URLs), so **relative** assets such as `assets/site.css` work.
Sites must be mount-point aware: root-relative `/assets/site.css` targets the
API origin's root, NOT the artifact. Uploaded HTML/CSS/JS is never rewritten.
The trusted password shell and dashboard handoff use the artifact prefix.
Content controls are `/view/<id>/__manure/{grant,unlock,logout,password,manifest}`
and `/view/<id>/__manure/files/<path>/content`; Origin is still the **bare
API origin**, never the path base.

Visibility gates, one-time handoffs, external password rotation, revocation,
TTL, ranged downloads and API attachment downloads are unchanged. Per-artifact
grant names/paths prevent ordinary cookie collisions but are not a boundary
against same-origin scripts. CLI/MCP fetch accepts the returned content URL
in either mode (public token-free; external with password); authenticated
fetch by ID still uses the API.

## Historical local fixture construction (not a server runtime)

The public Python server entrypoint is retired and refuses before startup
effects. Use the [Scala/native backend instructions](backend/README.md) for the
current server and its owned PostgreSQL provider. The small example below is
only a historical fixture/token-generation example, not a complete current
server configuration or an activation instruction.

Generate the token and its hash file entirely inside Python
(43-char base64url, haystack codec): an exclusively created 0700
directory (refuses a pre-existing path, symlink included), 0600
credential files, and the secret never passes through shell arguments,
redirection, or pipes — so tracing and symlinks cannot leak it:

```bash
umask 077
python3 - <<'EOF'
import base64, hashlib, json, os, secrets
from pathlib import Path
work = Path("/tmp/manure-local")
work.mkdir(mode=0o700)  # exclusive: FileExistsError if the path exists, symlink included
tok = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
(work / "m.token").write_text(tok + "\n"); os.chmod(work / "m.token", 0o600)
h = hashlib.sha256(tok.encode()).hexdigest()
(work / "m.token.sha256").write_text(h + "\n"); os.chmod(work / "m.token.sha256", 0o600)
cfg = {"port": 47329, "data_dir": str(work / "data"), "api_origin": "http://127.0.0.1:47329",
       "content_suffix": "artifacts.localhost", "loopback_dev": True, "users": [{"id": "me",
       "type": "human", "tokens": [{"id": "t1", "hashFile": str(work / "m.token.sha256")}]}]}
(work / "m.json").write_text(json.dumps(cfg, indent=2))  # token itself is never echoed
EOF
```

The generated config is historical source-format fixture data. Current server
configuration and launch use the backend instructions above.

Loopback HTTP needs no setup on `127.0.0.1` (one socket,
Host-routed). `*.localhost` content names depend on your resolver —
Python has no built-in wildcard — so fetch by artifact id when
content URLs do not resolve locally (id fetch uses the API origin).
### Private-overlay HTTP (explicit opt-in)

HTTPS remains the default. For an encrypted private overlay whose hostname has
no TLS endpoint, set server `allow_insecure_http: true` (not `loopback_dev`).
The operator must restrict network access: the application cannot verify overlay
encryption. Tokens, passwords and content otherwise travel in cleartext.

To retain an existing HTTPS endpoint alongside HTTP, use path mode, for example:

```json
{
  "api_origin": "https://existing-tailnet.example:8446",
  "content_mode": "path",
  "content_suffix": "",
  "allow_insecure_http": true,
  "allowed_api_origins": ["http://private-overlay.example:8086"]
}
```

These are additional keys in a complete server config (users/data directory still
required). Aliases require distinct hostnames and are initially path-mode only;
no wildcard origins, CORS relaxation, or forwarded-host/proto spoofing is used.
Each endpoint requires its exact configured Host/port and same-origin browser
mutations. HTTPS still requires a trusted TLS edge and retains Secure cookies;
HTTP uses separate host-only `manure-http` / `mgrant-http-<id>` cookies.
Path-mode content URLs returned over HTTP stay on HTTP, so handoff/unlock works
without reaching Tailscale. `RunningServer.content_url()` remains canonical HTTPS.
Sessions are separate per hostname; sign in independently. Path mode's existing
shared-origin trusted-content limitation still applies.

Clients must opt in independently: Python `ManureClient(...,
allow_insecure_http=True)`, CLI `manure --allow-insecure-http upload ...`, or
`MANURE_ALLOW_INSECURE_HTTP=1` for CLI **and stdio MCP**. Unset/empty/`0` keeps
rejection; other environment values fail closed. Public HTTP content URL fetch
also needs this opt-in, even without credentials. This does not relax redirect,
bearer-origin or artifact-grant scoping. Browsers need no flag: the dashboard
uses same-origin fetch/forms and no secure-context-only crypto APIs. File uploads use bounded incremental SHA-256 without requiring HTTPS-only
Web Crypto APIs; Python hashing/RNG are unchanged.

**Production: `loopback_dev: false`, `https:` `api_origin`, proxy**
(see “Security & deployment”). Cleanup: stop the server, then
`rm -rf /tmp/manure-local` (token, hash, config, data).

## CLI

Portable Python entrypoints: `manure` (CLI) and `manure-mcp`
(`python -m manure.cli` / `python -m manure.mcp`). `manure-server` is the built
Scala/native service, not a Python console script.

Output is human-readable by default, including when redirected or piped. `list`
shows a compact table with full artifact IDs, access/state and readable sizes;
`info` shows full metadata, and mutations/downloads print concise receipts.
Empty lists and continuation cursors are explicit. Names and metadata escape
terminal controls without changing stored values. IDs, URLs and passwords are
not abbreviated.

`--color auto|always|never` works before or after every command. The default
`auto` styles human output only on each terminal stream; pipes remain plain.
Nonempty `NO_COLOR` or `TERM=dumb` disables automatic color. Explicit `always`
and `never` override those environment controls; `--json` always disables ANSI,
including help and errors. Color never changes the output format or stored data.
The existing `--cache-dir` and `--allow-insecure-http` globals also work before
or after the command.

Every command accepts `--json`, before or after the command, for the existing
JSON result shape. Scripts should request it explicitly; there is no automatic
TTY-dependent format switching. Errors remain sanitized text on stderr in both
modes, with no success result on stdout (exit 0 success, 2 usage/validation,
1 service/local failure). Generated external passwords are secret-bearing
stdout in either format; do not log them. Help documents operands, access modes,
TTL bounds and password handling. `--access` is required for every upload,
including explicit/automatic resume, and missing operands/options fail before
credential files are read. Parser diagnostics identify usage mistakes without
echoing arbitrary argument values (which may contain passwords). Spell long
options in full; abbreviated forms are not accepted.

`search QUERY [--limit N] [--cursor C]` uses the same [query dialect](docs/query.md)
as the dashboard and MCP. Without `mode:`, search text runs hybrid retrieval when
the server offers it and lexical otherwise; a hybrid search the server cannot run
is re-run once lexically. Each substitution prints `Hybrid search is not available
on this server: <reason>; showing lexical results` on stderr, and items not yet
indexed for semantic search are reported there too ([mode selection](docs/query.md#mode-selection)).
No text, a catalogue-only field (`state`, `expired`, `sort`, `direction`) or
`--cursor` selects catalogue mode, which filters the full accessible catalogue
and supports opaque continuation cursors; repeat the identical expression and
options. `mode:lexical`, `mode:semantic` and `mode:hybrid` retrieve indexed
metadata and manifest paths, **not file contents**, and reject cursors. An
explicit mode is never substituted: semantic and hybrid require server
configuration and fail explicitly when unavailable. Human output starts with the
effective mode; retrieval output preserves evidence, source/index provenance,
exact counts and count scope; `--json` returns the existing catalogue or
SearchPage payload (with `pending`). Invalid expressions exit 2 without a search
request.

```bash
manure whoami
# User: me
# Type: human
# Token ID: t1
manure list
manure info <hex32>
manure search 'release tag:report'
manure search 'mode:lexical text:"nested/report.md"'
manure search 'mode:semantic release' --json
manure --json list --limit 10 | jq '.artifacts[].artifact_id'
manure delete <hex32> --json
```

Secrets are fail-closed ambiguous — flags do **not** override env.
**URL/token pairs** (`MANURE_URL`/`_FILE`, `MANURE_TOKEN`/`_FILE`):
URL values strip one trailing LF plus surrounding whitespace; direct tokens
are exact canonical43-character values (no trimming). Empty = unset;
**both halves set → `ambiguous-credentials`, exit 2, before file I/O/network**.
File references must resolve to regular files; trusted managed/agenix symlinks
remain supported, but FIFOs/process substitution and other special files do not.
Token/password files are bounded to44 bytes (45-byte maximum actual read);
URL files to65,536 raw bytes with an explicit oversize error, not truncation.
See [client file-boundary policy and regression evidence](docs/client-secret-files.md).
**Passwords** (`--password`/`--password-file` plus
`MANURE_EXTERNAL_PASSWORD`/`_FILE`): any two set across flags and
env → exit 2 (observed: flag + env is rejected, not overridden —
unset the env pair first). Secret files: exact-byte rule (43 chars +
optional LF). Flag-over-env holds **only** for the non-secret cache:
`--cache-dir` > `MANURE_CACHE_DIR` > Home Manager default >
`~/.cache/manure`. HTTP URLs: loopback hosts only by default, else rejected
pre-network.

```bash
export MANURE_URL=http://127.0.0.1:47329 MANURE_TOKEN_FILE=/tmp/manure-local/m.token
manure whoami --json
# {"token_id": "t1", "type": "human", "user_id": "me"}
manure upload ./site --access external --expires-in 7d --json
# {"access": "external", "artifact_id": "<hex32>",
#  "content_url": "http://<hex32>.artifacts.localhost:47329",
#  "expires_at": "<timestamp, 7d out>", "external_password": "<returned ONCE>"}
manure upload ./big --access internal --resume <id>   # or --fresh
manure list --visibility external --json              # + --limit/--cursor/--state/--include-expired
manure fetch <hex32-or-content-url> ./out --password-file /tmp/pw
manure delete <hex32>
manure rotate-password <hex32> --json                 # re-issues, revokes old password + grants
```

`--expires-in`: seconds or `<n>s|m|h|d`, within 60..31536000.
Resumed external uploads explain that no password was returned and show a
`rotate-password` note; `--json` preserves `external_password: null` and
`password_note` (cache holds source/manifest/metadata references only — never bearer
secrets or passwords). Token-free external fetch needs only the
content URL + `--password[-file]`; public fetch needs no token. No
secret ever goes in a URL, log, or error.

### Connections

The Python client (CLI, MCP server, `ManureClient`) speaks HTTP/1.1. A request opens
a connection and closes it after the response, unless it is sent inside a keep-alive
scope, `StdlibTransport.keep_alive()`. Inside a scope the client keeps one connection
per origin (scheme, host, port) and sends the next request to that origin on it.
Leaving the outermost scope closes every kept connection, also when the code inside
failed; nested scopes share the connections. These hold a scope:

- The client operations that send several requests: `upload_path` (fresh and
  resumed), `fetch_to_dest` (by ID and by content URL) and `search_expression`. So
  `manure upload`, `manure fetch` and `manure search`, and the MCP tools
  `upload_artifact`, `fetch_artifact` and `search`, use one connection per origin
  and leave none open when they return. `whoami`, `list`, `info`, `delete` and
  `rotate-password` (and the matching MCP tools) send one request.
- A Python caller that wants its own calls to share connections creates the
  transport and holds the scope itself:

  ```python
  transport = StdlibTransport()
  client = ManureClient(url, token_file=path, transport=transport)
  with transport.keep_alive():
      client.whoami(); client.list_artifacts()
  ```

What holds for a kept connection:

- It is kept only after a complete HTTP/1.1 response without `Connection: close`.
  An error, a timeout, a truncated or an oversized response closes it. At most 4
  are kept; the least recently used is closed first.
- It is never used for another origin. Bearer, grant-cookie and redirect rules are
  applied to every request as before; TLS verification is unchanged.
- Before reuse it is replaced, without any message, if it was idle for more than
  15 s or the peer has closed it (or sent anything) in the meantime.
- If the peer closes it while the request is being sent or before any byte of the
  response was read, the server may or may not have executed the request. The
  client then sends it once more on a new connection only where a second copy is
  harmless: `GET`; the chunk `PUT` (an identical chunk is a no-op, `CONTRACT.md`
  §8); the commands that only read (`Version`, `GetCapabilities`, `Whoami`,
  `ListArtifacts`, `GetArtifact`, `GetManifest`, `GetUploadStatus`, `Search`, content
  `GetManifest`); and `FinishUpload` (idempotent, `CONTRACT.md` §6.3). `InitUpload`,
  `PatchArtifact`, `DeleteArtifact`, `RotateExternalPassword`, `CreateGrant` and
  content `Unlock`, `RedeemGrant` and `Logout` are never sent twice: they fail with
  `unavailable: network error`, and the caller has to look at the server state
  before trying again. Nothing is sent again after a timeout or once any part of a
  response was read. The CLI and the MCP server send such a request only as the
  first one on a connection, so only a Python caller holding its own scope can meet
  this failure.
- Over HTTPS the previous rule applies in the same way when the peer ends the TLS
  connection, with or without its closure alert, or resets it, whether or not it
  had read the request (tested with TLS 1.2 and 1.3). A TLS failure of another
  kind on a kept connection, such as a record that does not decrypt, is an ordinary
  failure: `unavailable: network error`, and nothing is sent again.

Nothing is kept outside a scope, and `manure-mcp` does not keep a connection between
tool calls (it creates a client per call), because of how the server treats an idle
keep-alive connection (measured on the native server, 2026-11-26):

- It closes the connection only after `request_timeout_s` (30 s by default: closed
  after 30.00 s).
- Its graceful shutdown waits for the connection instead of closing it: the server
  exited 0.41 s after SIGTERM with no client connection open and 30.14 s after it
  with one idle keep-alive connection (5.43 s with `request_timeout_s: 5`).
- The connection occupies one of the `max_connections` + 1 connection slots: with
  `max_connections: 1` and `request_timeout_s: 5`, two idle keep-alive connections
  made a third connection wait 5.00 s for its answer.

Keeping a connection between MCP calls would save one connection setup for a call
that follows another within 15 s, and cost a slot and a delayed shutdown on every
server that is reached without a proxy in between.

## Artifact workspace

The dashboard and viewer must ship with the matching server. They use compact Baboon UEBA
(`application/x-baboon-ueba`) for commands, replies and chunk receipts; there is no JSON wire fallback.
The dashboard accepts successful `/api/current` command replies up to **32 MiB**, including catalogue
and search pages with multi-byte metadata, manifests and upload progress. Chunk receipts, viewer values
and errors on these Manure routes are limited to **4 MiB**. The browser counts UEBA bytes as it reads,
after HTTP decompression, and rejects an oversized reply before decoding it. Neither limit applies to
raw upload or download bytes. Rebuild the viewer and its editable-page module when the generated
dashboard codecs change; the JavaScript `load` and `save` interface and the stored JSON texts of
editable values are unchanged.

The dashboard uses the shared design system (`shared/ui-web`): a masthead with
Artifacts / Search / Upload / CLI views (fragment routes `#/artifacts`, `#/search`,
`#/artifact/<id>`, `#/upload`, `#/cli`), a System / Light / Dark theme menu and a user menu with the
account pages, Access tokens, Models (the embedding model in use and how its calls went: `backend/README.md`, "The
Models view") and Sign out. The catalogue is a table in the document
(one page scroller; the view bar and the table header stick), stays a table down to
tablet widths, and shows newest artifacts first. It loads batches of 25 as the page
is scrolled; the counter says how many rows are loaded and the list ends with an
explicit end marker. Failed batches preserve loaded rows and offer an explicit
retry. Back from an artifact returns to the same loaded rows and scroll position.
The access scope (All / Internal / External / Public) and the shortcut toggles apply
at once; field shortcuts only insert text. Search, filters and sort persist in the
URL fragment, never in web storage. Deleting and making an artifact public ask in
an in-app dialog. A connection pill in the masthead (Connecting… / Live / Offline, details
on click) tells whether the dashboard can reach the server: the outcome of every request
the page makes (the account pages' included) updates it once its response is complete,
and an idle visible tab sends the unauthenticated `Version` command as a heartbeat
(every 30 s; retries back off from 5 s to 60 s while the server does not answer; nothing
is sent from a hidden tab). A 401 or an application error is an answer; a refused or
lost connection (also in the middle of an answer), a timeout, or a 502/503/504 that
Manure did not produce (a gateway's page, JSON or not) is not.

One query field holds search text, mode and filters, with caret-aware completion
and an in-field clear button. The same expression is accepted by the MCP `search`
tool. As in the CLI and MCP, search text without `mode:` runs hybrid retrieval, or lexical
with a visible notice where the server offers no hybrid search; no text or a catalogue-only
field (`state`, `expired`, `sort`, `direction`) lists the catalogue (literal
name/ID/tag/hostname/project substring, nine sorts, state/expiry filters and keyset pages)
([mode selection](docs/query.md#mode-selection)). `mode:lexical`, `mode:semantic` and `mode:hybrid`
select retrieval through the current typed Search API over artifact metadata and
manifest **paths only**, not uploaded file bytes. For example:

```text
report access:internal state:ready
mode:lexical kind:dir text:"release notes"
mode:hybrid access:public owner:alice text:"deployment guide"
```

`tag:release tag:report hostname:build-host project:"/work/project"` works in
all search modes; tags conjoin (AND), and all three values are exact and
case-sensitive. Python structured `list_artifacts` / `search` accept `tags`,
`hostname`, `project_path` keyword filters. Duplicate tags and duplicate
hostname/project fields are rejected. Expressions allow up to 131072 UTF-16
units, independently of the 4096 UTF-16-unit compiled search-text limit.

The **Search** view (`#/search?query=…`) shows the same expression as cards, under the same
query bar, shortcut row and syntax help. A card has the artifact's kind, name (the link
to its page), access, ID, file count and size, creator, creation and expiry, every tag and the
supplied hostname and project path; a ranked hit adds its score and one line per matched
field (`Matched` · `Manifest path: …`; a name match is the line `Name`, because the card's
title is that name), then **Open** and **Copy link** as in the list. With nothing applied the
view requests nothing. An expression without search text lists the catalogue as cards in
the order it asks for, in batches of up to 25 (fewer where the server's advertised max list
limit is smaller) with the list's end marker; one that is not empty but only repeats the
defaults (`sort:created_at`) is the whole catalogue and is held there as `mode:catalogue`. A ranked expression
asks for one page of the advertised max list limit, because retrieval has no further pages;
the line above the cards names the mode, whether the expression chose it, and what the count
is (`Mode hybrid (default) · 37 artifacts in the candidate window of 2000`, `Mode lexical
(chosen) · 4 exact matches`). A **List | Cards** switch in the view bar of both views leads
to the other one with the applied expression, never a draft. The view it enters runs a
retrieval at once when the view it leaves has run it (Search or Refresh was pressed for it
there); otherwise, and when the switch's link is opened as an address, it waits for Search.
Each of the Artifacts and Search navigation entries returns to the expression last applied
in its own view. An artifact page opened from a card belongs to Search: its back control
returns to the cards with their results, scroll position and focus. That origin stays with
the page's history entry through Back, Forward and a reload, and the expression in the
artifact's address never changes what the other view remembers; an artifact address opened
afresh belongs to Artifacts.

Metadata filters are conjunctive, not Boolean expressions; retrieval text keeps
its existing search-engine semantics. Use `text:"..."` for literal colons or
arbitrary retrieval syntax. Unknown, duplicate (except distinct tags) and incompatible fields are
reported rather than ignored. See [the query contract](docs/query.md). Retrieval is
explicit-submit only; no model call occurs on typing, filter changes or ordinary
navigation. Availability comes from GetCapabilities: without a provider, lexical
remains usable but semantic/hybrid remain visibly unavailable, never silently
falling back. Lexical/hybrid text search uses English full-text words/stems,
quoted phrases, OR and -negation, not catalogue substring matching. Retrieval
supports access, kind and creator filters and returns only ready, unexpired
artifacts, in relevance order with a single bounded page (in the list at most 25 or the
advertised max list limit, whichever is smaller; in the Search view the advertised max
list limit). Exact matches count matching
artifacts; candidate-window counts are bounded ranked candidates, **not** the
whole corpus. Results show representative inert name/path evidence from a pinned
source snapshot; opening details makes a fresh GetArtifact request. Catalogue
sorts, state/expiry toggles and pagination do not apply to retrieval.

The draft is marked distinct from the URL-applied query; Search applies it.
The fragment carries search mode and filters through reload, detail and back,
but retrieval results on a fresh deep link require Search. Ctrl/Meta+K focuses
the input when the workspace list is visible. Arrow keys choose a suggestion,
Enter inserts the chosen one without submitting, and Escape dismisses suggestions
before clearing the draft. A suggestion is preselected only when it continues the
term being typed (a field of whose name a beginning is typed, or a value after
its field's colon); after a space, and with the caret inside a term, none is,
and Enter applies the draft as typed.
Completion is local and provider-free. No browser storage is used. Confirmed logout
or loss of an authenticated session removes the prior identity's URL query and
creator filter. Incoming unauthenticated shared links survive login but do not
auto-submit retrieval.

Details show metadata and the file manifest, with same-origin attachment
Downloads. **Open** (catalogue row, card and artifact page) is a link that opens the content in a new tab
(`target="_blank"`, `rel="noopener noreferrer"`); the dashboard tab keeps its route, list and scroll position and holds
no handle on the new tab. Public and external artifacts link to the configured content endpoint. Internal artifacts link
to `#/artifact/<id>?open`: that tab (signing in first when needed) shows the artifact page, obtains the one-time grant and
form-POSTs it to the content endpoint (isolated origin in default subdomain mode only); a refused grant is reported on
that page. Click, keyboard, middle-click, "open in new tab" and a copied link address all take this path. When content
hosting is unavailable, no working link is advertised.

In subdomain mode an internal artifact's own address opens too (CONTRACT §7.3.2). A browser that navigates to
`https://<id>.<content-suffix>/<page>` without a grant is sent to the dashboard at `/?open=<id>&next=<page>`. Signed in,
the dashboard obtains the one-time grant and form-POSTs it with the page; the artifact's host redeems it and leads through
`/__manure/continue/<page>` to the page. Signed out, the dashboard shows its sign-in first, by password or by a provider,
and then does the same. Only the path is carried: a query or fragment of the address is dropped. After a provider sign-in
an address whose `/?open=…` form is longer than 512 characters returns to the dashboard's start (open the link again),
and for a path whose form would pass 2048 characters the artifact's host answers `401` as before. A browser that does not
keep the artifact host's cookie ends on a `401` page of `/__manure/continue/…` with one link, not in a loop. Requests that
are no document navigation (scripts, frames, command-line clients) get `401 grant-required` as before.
All configured users can manage all artifacts; the sidebar is an access filter, not an ownership boundary.

**Quick upload:** after logging in, paste a screenshot (Ctrl+V) or drop files
anywhere in the dashboard (both continue on the Upload view), or choose files there
(including PDFs). These actions only
stage files; **Upload** explicitly publishes each file as a separate artifact.
The compact upload row contains the file picker, three adjacent access choices,
and Upload/Dismiss buttons. Choose access before clicking Upload: **Internal**
(default) requires authenticated readers, including remote agents; **External**
requires its password; **Public** permits anonymous reads by anyone
who can reach the link. The access choice applies to files that have not started
initialization; retrying an existing
artifact preserves its original access. Directories and cross-session resume
remain CLI features. Server limits apply; hashing reads bounded slices and
uploads use the server's chunk size.

Ready uploads show selectable content links and a Copy button (manual copy works
on HTTP where clipboard permission is unavailable). External passwords remain
transient, never in links or web storage; dismiss the password or sign out to
clear it. Dismissing uploads does not delete server reservations. Retry resumes
the same known artifact, including uncertain finalization. If initialization
could not be confirmed, check the catalogue before starting a new upload:
request correlation is not write deduplication and a reservation may exist.

In low-security **path mode**, opening an Internal artifact root, deep link or
viewer bookmark uses an existing human dashboard session to obtain an
artifact-scoped grant. Links from another site first display a trusted inert
continuation page, then retry once locally so the unchanged `SameSite=Strict`
management cookie can be sent. An expired/revoked content cookie does not block
that exchange. Without a dashboard session the retry shows a sign-in link to
the artifact details, not a loop. Raw/download and content API requests still
require their own content authorization; External links still ask for a password.
Subdomain hosting does not share the management session: an artifact's host reads no management credential, and a
document navigation without a grant is sent to the dashboard instead (above).

Ready artifacts have an **Access mode** selector in details. Any configured
user can change Internal, External, or Public access; Public changes require
confirmation. Changes revoke existing content grants. Switching to External
generates a password. Failed or ambiguous changes refresh metadata
without retrying the mutation; use **Copy current password** to retrieve it.
Incomplete uploads cannot change access in the dashboard.

External artifacts offer **Copy current password**, which explicitly retrieves
and copies the password without rotating it or revoking grants. Clipboard denial
leaves a transient reveal with a manual Copy button. Older hash-only artifacts
require one explicit rotation first; the dashboard never rotates automatically.
All registered users can retrieve these passwords. The separate PostgreSQL
secret table and its backups require credential-grade protection; passwords
are stored recoverably without a separate encryption key, never in artifact
metadata, search or payload sidecars. Dismissal, navigation and logout clear
the reveal. Login input is cleared after submission; the session
uses the existing host-only HttpOnly cookie. Tokens, passwords and grants
never enter URLs or web storage. A connection failure is distinguished from
an expired session, with an explicit recovery action.

## Dashboard catalogue API

`GET /api/v1/artifacts?q=report&sort_by=created_at&direction=desc&limit=50`
searches the full catalogue, not just the current page. Search is a literal
Unicode case-insensitive substring of name or artifact ID (`%` / `_` are
not wildcards). Sort fields: `name`, `created_at`,
`expires_at`, `total_bytes`, `file_count`, `visibility`, `state`, `kind`,
`created_by_user`; direction: `asc` / `desc`. Never-expiring artifacts sort
last either way; text sorts by UTF-8 bytes (the metadata columns are `bytea`), independent of the database locale. Existing visibility,
state, and expiry filters combine with search.

The presence of `q`, `sort_by`, or `direction` selects catalogue mode
(default `created_at desc`). Continue with `next_cursor` and the same
filters, search, sort, direction, and limit; restart on changes. Keyset pages
fetch at most `limit + 1` rows per page; search/sort may scan or order
more data inside PostgreSQL. This is not a snapshot. Requests omitting all three
new arguments, including existing CLI/Python/MCP calls, retain their
oldest-first order and legacy cursors. See `CONTRACT.md` §7 for details.

## MCP (stdio) + agent skill

Real JSON-RPC 2.0 over stdio, one object per line, protocol
`2025-11-25`: `initialize` → `notifications/initialized` → `ping` /
`tools/list` / `tools/call`; same env auth as the CLI. Twelve tools:
`whoami`, `list_artifacts`, `search`, `get_artifact`, `get_manifest`,
`upload_artifact`, `fetch_artifact`, `delete_artifact`,
`rotate_external_password`, `get_values`, `set_values`, `set_editable`
(`tools/list`-verified). A tool call uses one
connection per origin and none stays open between calls
([Connections](#connections)). Host entries use
file-backed credentials only — never `MANURE_TOKEN` beside
`MANURE_TOKEN_FILE`:

```json
{"mcpServers": {"manure": {
  "command": "/nix/store/<hash>-manure/bin/manure-mcp",
  "env": {"MANURE_URL": "http://127.0.0.1:47329",
          "MANURE_TOKEN_FILE": "/run/keys/manure-token",
          "MANURE_CACHE_DIR": "/home/alice/.cache/manure"}}}}
```

(`command` is the built wrapper; HM wires it automatically.) Skill:
`manure/skill/SKILL.md` (installed as `$out/share/manure/SKILL.md`).

## Nix

Package `.#manure` = the native server, the Python CLI/MCP clients **and the
web shells** (`share/manure/web/{dashboard,unlock,viewer}`), `bin/manure{,-server,-mcp}`. `mainProgram` is **`manure-server`**:

- `nix run .#manure -- --config /run/manure.json` → the **server**.
- CLI/MCP need the other wrappers: `nix shell .#manure -c manure
  list`, or `$(nix build --print-out-paths .#manure)/bin/manure
  whoami` (same for `/bin/manure-mcp`).

NixOS service, loopback-dev flavor (production flips `loopbackDev`
to `false`, sets an `https:` `apiOrigin`, and needs `proxy.acmeHost`
with a DNS-01 wildcard cert in subdomain mode — see “Security & deployment”):

```nix
smind.services.manure = {
  enable = true;
  apiOrigin = "http://127.0.0.1:47329";
  contentSuffix = "artifacts.localhost";
  loopbackDev = true;               # development only
  dataDir = "/var/lib/manure-dev";  # custom storage, created 0700 manure:manure
  # Quoted runtime path outside the store (via LoadCredential, never store bytes).
  users.alice = { type = "human"; tokens.t1.tokenHashFile = "/run/keys/manure-alice-t1"; };
  proxy.enable = false;             # no nginx for loopback-dev
};
```

Home Manager client (same machine or another):

```nix
smind.hm.dev.llm.manure = {
  enable = true;
  url = "http://127.0.0.1:47329";
  tokenFile = /run/keys/manure-token;      # raw 43-char bearer, file-backed
  cacheDir = /home/alice/.cache/manure;    # upload-session cache, source/manifest/metadata references only
};
```

This sets `MANURE_URL` / `MANURE_TOKEN_FILE` / `MANURE_CACHE_DIR`
session defaults, wires `programs.mcp.servers.manure` →
`…/bin/manure-mcp`, and ships the CLI. For agents it contributes the
AGENTS.md section of `nix/hm/manure/context.md`, the skill
(`skill/SKILL.md`) and, for Pi, the line the MCP server is listed by
(`nix/hm/manure/listing.txt`, through `smind.hm.dev.llm.pi.mcpServerOverrides`,
where the composition has that option, which `nix/hm/pi.nix` declares). Other tunables mirror the
§3.1 closed set — nothing outside it without amendment.

**Storage:** `storage` defaults to `postgresql`. For `clickhouse`, `mongodb` or `memory`, supply a server JSON
with that choice and its [storage section](backend/README.md#storage-selection). The NixOS and Home Manager
modules still generate PostgreSQL configurations; use an operator-supplied JSON to run a different adapter.
`files` defaults to `filesystem`: use a disposable payload root with memory and back up a durable metadata store
and its payload root together. `"storage": "memory", "files": "store"` needs neither a database nor a payload
root; all state is volatile. PostgreSQL, ClickHouse and MongoDB also support `files: store` (the database backup
then includes the bytes; on MongoDB back up the metadata and payload databases together). Changing either
setting alone does not move data. See the
[startup and configuration rules](backend/README.md#storage-selection).

#### ClickHouse collection

With `files: filesystem`, a pass runs ten minutes after startup or the previous pass. Look for `manure collection`
on standard error; shutdown drains any running pass. `manure-server collect-store CONFIG.json` runs one pass
on a current store with a verified filesystem root and refuses if `serve` or `migrate-store` holds that root.
Use the serving schedule instead of running the command beside that server. The managed provider's tenant user
lacks the required grants; the schedule and the command name the missing grants and deleted data remains.

With `files: store`, the same schedule collects the control and index rows and also unnamed payload bytes
older than seven days. The pass is guarded by the payload writer lease; the next holder settles unfinished
deletes before serving. `collect-store` is offline for this placement: it refuses an active lease and requires
a current laid-out store. Stop old binaries before upgrading: the first new store-backed start raises the
layout and older builds then refuse it. See the [backend collection rules](backend/README.md#clickhouse-collection)
for required grants, restart steps and the limits of protection against a clock jump or late receipt.

#### Store cut-over

1. The source needs a complete pre-fence or fenced Manure service ledger, current account tables, and a complete
   checksummed backlog, Manifest ANN or registered Direct ANN retrieval layout. The transfer does not upgrade the source.
   Stop and drain every Manure process, including workers and jobs that could use either store or the payload root.
   For a serving upgrade do this before the first fenced start; never restart an earlier binary on that store. To roll
   back, restore a consistent pre-upgrade backup and account for intervening writes; never remove migration rows.
   Take a consistent PostgreSQL backup **before retirement** and back
   up the same payload root, including staged uploads, plus any offline import control directory and relevant
   credential configuration. Protect the backups as secrets. The PostgreSQL role running transfer must be able to
   install triggers on every table; use an authorized migration role if an offline receipt table has another owner.
   The serving runtime role needs `TEMPORARY` on its database from this build on; the Nix provider grants it.
2. In a separate config file keep the PostgreSQL `database` section and name a dedicated, empty ClickHouse or
   MongoDB database in the matching target section. Set `storage` to that target. Keep the same payload directory,
   credentials, and enforced root binding and authority settings, with `files: filesystem`.
3. Run `manure-server migrate-store CONFIG.json`, then use that config to serve after
   `MANURE_STORE_MIGRATION_COMPLETE`. Until success, do not start either server. The first target start rebuilds
   search; it does not recopy payloads. Normal expiry and upload-idle rules still apply.

Before retirement the source is unchanged. If a target was reserved but the source is subsequently used, discard
that incomplete target before restarting the transfer. If a MongoDB reservation rolls back before retirement,
rerun with the original configuration while the source is still active. After retirement, keep the reserved database
and rerun with the same configuration to resume from the committed cursor; an empty replacement target is refused.
After the root hand-over the same command can reverify and complete an unfinished target; do not delete the root
marker or start PostgreSQL to make a failed verification pass. If completion cannot
be recovered, stop both stores and restore the **matching pre-transfer** PostgreSQL and filesystem/control backups,
including the root-owning directory's identity and pre-transfer marker state. Do not serve the old target after
rollback. Any writes made on the target after cut-over are not in those backups; separately retain the target and
matching payload state if they must be recovered. See the [transfer inventory and limits](backend/README.md#transfer-a-filesystem-deployment-from-postgresql).

For a **store-backed** PostgreSQL deployment, use `files: store` and `storage: clickhouse` or `storage: mongodb`
instead, with no filesystem settings. The PostgreSQL backup includes the payload tables; there is no root to move or back up for
this placement. Still stop both deployments and let PostgreSQL recover any Publishing artifacts before taking
that backup. Use the same target and admission settings on resume. Before reservation the target is still an
ordinary empty database: do not start a service on it before rerunning, or the rerun will refuse it as occupied.
From reservation, the target refuses `serve` and `migrate` until completion. It refuses `collect-store` even
thereafter. If read-back reports `verification-failed`, keep both stores stopped and retain the retired source
and quarantined target, including ClickHouse staging tables or both MongoDB databases, for diagnosis. Rerunning will not replace bad bytes. If the target cannot be repaired and reverified, restore the
pre-retirement PostgreSQL backup; never remove its guards in place or serve the failed target. See
store-backed transfer limits for [ClickHouse](backend/README.md#transfer-store-backed-payloads-from-postgresql-to-clickhouse)
and [MongoDB](backend/README.md#transfer-store-backed-payloads-from-postgresql-to-mongodb).

**Asset layout (release-critical):** UI sources live at `manure/web/{dashboard,unlock}/`
and the viewer at `manure/web/viewer/`; the package copies them into
`share/manure/web/{dashboard,unlock,viewer}` and fails the build if `dashboard` or
`unlock` is absent. The NixOS and Home Manager modules set `dashboard_dir`,
`unlock_shell_dir` and `viewer_dir` to those paths; a configured directory that does
not exist makes `serve` refuse to start, and only an explicit `null` disables a shell
(API-only dashboard, built-in minimal unlock form, no viewers). In the OCI image (`.#oci-manure`) the
directories are `/share/manure/web/{dashboard,unlock,viewer}`.

**Upgrade requirement (startup-breaking for OCI configurations):** an image configuration written against the
earlier contract names only `dashboard_dir` and `unlock_shell_dir`. Its `viewer_dir` defaulted to the relative
`manure/web/viewer/dist`, i.e. `/data/manure/web/viewer/dist`, which the image does not contain, so formatted
viewers answered 404. A server of this tree exits at startup with `stage=assets code=viewer-dir-missing` instead.
Before rolling it out, add `"viewer_dir": "/share/manure/web/viewer"` (or `"viewer_dir": null` to disable formatted
viewers on purpose; raw bytes are still served) to the mounted configuration. `check-config` does not look at the
directories, so only a started `serve` shows the problem. A complete image configuration is in
[backend/README.md](backend/README.md#oci-image-configuration-and-upgrade-requirement).

**Upgrade to the release whose account tables gain three columns** (`shared/service-auth/README.md`, "A first start of this release on a database"): make the first start of this release with no other process of the service serving on the database (the previous release, a stand-by, a second host): beside one, a single request of that process or the start itself may fail once with a deadlock that PostgreSQL ends (`40P01`), and is made again; the previous release keeps starting and serving on the database afterwards.

**PostgreSQL retrieval upgrade (v6).** Stop old readers and workers and take a tested pre-upgrade database
backup. The first `migrate` or `serve` rebuilds the `manure` lexical index after schema migration, in a
separate step before the root-binding transaction opens the profile. It logs the result, does not re-embed or replace publications, and resumes after
interruption before the index can serve. Lexical and hybrid results change. An owned-server rehearsal with the legacy HNSW index took
9.699 s for 10,000 chunks (1,031/s) and 81.273 s for 100,000 (1,230/s), excluding DDL and normal startup.
Allow for the migration process timeout when planning the window. Restarting resumes committed progress,
but a PostgreSQL timeout within the same batch can recur.

The old binary reads only retained old `tsvector` and parked token values; the new server no longer writes
those columns, and old chunk writes do not satisfy v6. Roll back with a pre-upgrade database restore plus
replay of any newer authoritative changes under the old layout, or a separately rehearsed old-layout rebuild.
Keep the database and payload root consistent across restore/replay. See the
[adapter runbook](../shared/retrieval-postgres/README.md#offline-upgrade-from-v1v5).

## Tests (what runs where — and what does not count)

- Full verification, the evidence for a finished change: `scripts/verify manure`
  from the repository root. It builds `verify-manure`, a set of exact-input Nix
  checks: the package (with the viewer's Node tests), the Scala suites on owned
  PostgreSQL clusters (`manure-backend`), the suites of the ClickHouse storage, which
  no configuration selects yet, on an owned ClickHouse server (`manure-clickhouse-jvm`,
  with the engine's own `clickhouse-runtime-jvm`), the target suite against the native ELF
  (`manure-native`, including Poppler inspection of downloaded browser PDFs), the
  client, configuration, JNI and POSIX checks, the NixOS
  and Home Manager evaluations and the shared modules. Unchanged checks are reused
  from the store. `nix build .#manure` alone is only the package gate.
- Inner loop (inside `nix develop .#chronicle`, after `npm ci` in
  `manure/web/viewer`): `manure/scripts/test.sh [jvm|clickhouse|target|viewer]` runs the parts
  concurrently (the two sbt parts, `jvm` and `clickhouse`, one after the other) and
  prints one line per part with its log under
  `manure/target/test-runs/`. `jvm` is `manure/scripts/test-backend.sh` (suite
  groups, one owned cluster each; `MANURE_TEST_GROUPS=1` runs them serially);
  `clickhouse` is `manure/scripts/test-clickhouse.sh` (the suites whose names hold
  `ClickHouse`, on a ClickHouse server the run owns: `backend/README.md`);
  `target` runs `manure/scripts/test-target.sh native` against the ELF built from
  the tree, in the environment of the `manure-native` check and on an owned
  provider cluster; `viewer` is the viewer's `npm test`. The target runner
  (`manure/scripts/target-suite.py`, also used by `manure-native`) discovers every
  `manure/tests/test_*.py` module and `*.test.mjs` suite, shards a full run by test
  class (`MANURE_TARGET_SHARDS=1` for one process) and fails on any failure, error,
  skip, expected failure, unexpected success or an empty run. A full run requires
  the paired provision helper and the driver/browser/SDK environment below, which
  `manure/scripts/test.sh target` supplies. Test names after the mode
  (`manure/scripts/test-target.sh jvm test_cli_process`) run a diagnostic subset
  on a disposable cluster of their own. Do not run `unittest discover` directly:
  the target tests need the owned PostgreSQL provider and target executable that
  these runners supply.
- Driver: absolute dir with `playwright-core`'s `package.json`;
  browser: `MANURE_CHROMIUM_BIN` else PATH/Nix; SDK:
  `MANURE_MCP_SDK_PATH` = the `@modelcontextprotocol/sdk` **package
directory** (resolved absolutely, first existing hit wins). Browser
  helpers + SDK interop need **Node ≥24** (official SDK 1.32.1 verified,
  protocol `2025-11-25`; pins unchanged). Targeted server suites stay
  stdlib-only; full/release acceptance requires the live dependencies
  on Linux: official SDK + Node, Chromium + Playwright + openssl TLS,
  and actual NixOS/HM runtimes. The real-service SDK stdio regression
  (`test_client_realserver.py`) is mandatory — without
  `MANURE_MCP_SDK_PATH` it fails, not skips — so a missing
  driver/browser/SDK/node/openssl or a skipped mandatory case is a
  failed acceptance, never a green run.
- Additional workspace UX checks: run
  `manure/scripts/test-target.sh jvm test_browser_dashboard_ux`
  with the same driver/browser environment. `MANURE_FIREFOX_BIN` explicitly
  selects Firefox instead of Chromium; `MANURE_UX_ARTIFACTS` optionally writes
  screenshots to a scratch directory. A Firefox UX run does not replace the
  mandatory Chromium, TLS or NixOS/HM security gates.
- On demand, not part of `scripts/verify manure`: `nix build .#onDemand.manure-vm`
  when the NixOS/Home Manager modules, the nginx/TLS edge or the HM client wiring
  change, and `nix build .#onDemand.manure-portable-root` when root-authority or
  root-binding code changes. Linux covers service/storage acceptance; CLI
  portability beyond Linux is unknown (not claimed).

## Security & deployment

No host/DNS/deployment change is implied here — operator configuration only.

- **In default subdomain mode**, `https://artifacts.7mind.io` is the **management/API origin only**.
  Uploaded HTML/JS serves **exclusively** from per-artifact content
  hostnames (`<hex32>.<content-suffix>`), **never** inline under the
  management origin (API byte downloads: `attachment` + `nosniff`).
- **Path mode has no origin isolation**; see the LOW-SECURITY warning above.
- The default `<id>.artifacts.7mind.io` subdomains are same-site, **not**
  separate-site: untrusted JS on one artifact host can read/write
  non-`HttpOnly` parent-domain cookies (including ones scoped as high
  as `7mind.io`), and a sibling app setting `Domain=.7mind.io`
  cookies breaks subdomain-only isolation. **Strong recommendation:
  serve content from a separate registrable domain you own**
  (placeholder only — `content-<yours>.example.net`, a name you
  control; claims no DNS). Shared-parent hosts must also audit every
  other app: host-only `__Host-` cookies, exact-`Origin` state-change
  checks, CSRF protection, no `document.domain` assumptions.
  `Origin-Agent-Cluster` is a performance hint, not a boundary.
- Edge contract (exact): the proxy terminates TLS and forwards **the
  original `Host` intact, including any explicit port** (`proxy_set_header Host $http_host`, or an identity-preserving map of it — never normalized `$host`, which drops the port) with
  `X-Forwarded-Proto`, and the request header `Service-Worker` unchanged (the
  server refuses a service worker's script by it, CONTRACT §5.8). Secure ⇔ socket peer ∈ `trusted_proxies`
  (default loopback) **and** `X-Forwarded-Proto: https`; direct
  plaintext on HTTPS endpoints with `loopback_dev=false` → 403 `tls-required` (unless the request targets an explicitly configured HTTP endpoint as described above).
  `X-Forwarded-Host`, `Forwarded:` and client-IP headers other than
  `X-Forwarded-For` are always ignored; unknown `Host` rejected. The edge
  must set its client's address as the right-most `X-Forwarded-For`
  element: from a peer in `trusted_proxies` that element is the client
  of the per-client sign-in window (`login_rate_per_min_per_ip` attempts
  a minute that do not end signed in), from any other peer the header is
  ignored. Without it all clients of the proxy share one window
  (CONTRACT §5.8). In subdomain mode, wildcard content hosts cannot use
  ACME HTTP-01 — provision a DNS-01 cert for the API host plus
  `*.<content-suffix>` out of band, point `proxy.acmeHost` at it.
- Header nuance (reproduced against Chromium): `no-referrer` on a native
  form POST yields `Origin: null`, which exact-Origin checks always
  reject — so **trusted HTML only** (the dashboard shell and the
  server-generated unlock/password forms) is served
  `Referrer-Policy: strict-origin`, while API UEBA/dynamic responses
  **and** uploaded untrusted bytes keep `no-referrer`. `Origin: null`
  is never accepted anywhere, and no secret ever travels in a URL.
- Opening needs no click, in either mode. A signed-in browser that is sent to an internal artifact's address
  (to the dashboard's Open link or `/?open=…` address in subdomain mode) obtains the grant and shows the artifact. Any
  site can send a browser there. In subdomain mode it cannot read what opens, and the artifact's script reaches its own
  artifact only, with a grant bound to the viewer (in an editable artifact its edits carry the viewer's user id); in path
  mode the script reaches the viewer's whole session. An artifact's script cannot install a service worker: the server
  refuses a worker's script (CONTRACT §7.3). Two residuals (CONTRACT §5.6): a service worker that a browser already
  holds from an earlier version of the server stays until that browser's data for the site is cleared, and on an
  artifact's own host it can still capture a grant for its own artifact and use it elsewhere for up to 24 h; and a
  signed-out person who follows a link and signs in, by password or now also by a provider, lands on the artifact with
  no further click, where a page can imitate a sign-in.
- Sharing, plainly: every registered user sees and deletes every
  artifact; external passwords revoke by rotation (also kills grant
  cookies); TTL expiry cuts auth immediately, sweeper deletes later.
- Bounds: 512 MiB/file, 2 GiB/artifact, 10000 entries, 20 GiB quota
  (atomic reservation), 128 connections, 10 sessions/user (1000
  global), grant TTL 24 h capped by artifact TTL. One process owns
  `data_dir` (payload staging + live; metadata is in PostgreSQL); back up quiesced. Full table:
  `CONTRACT.md` §§6/12.
