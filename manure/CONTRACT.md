> **Coordinated UEBA transport amendment:** This supersedes historical JSON HTTP representations below, not
> stored formats. First-party structured requests and replies use one compact Baboon UEBA value. Require exactly
> one `Accept: application/x-baboon-ueba` for commands, probes and raw chunk PUTs. A command also requires one
> `Content-Type: application/x-baboon-ueba`, without parameters. Reject incompatible `Accept` with 406 and a wrong
> or missing command media type with 415, empty and `no-store`, before reading the body or performing the operation.
> There is no JSON fallback. `POST /api/current` takes `ClientEnvelope`; `POST /__manure/current` under the
> artifact root takes `ContentEnvelope`. Both answer `ServerEnvelope`. A raw chunk still carries file bytes:
> success answers `ChunkReceipt`, failure `ServerEnvelope`, as for errors on downloads. Echo the request id of a
> decoded command, including an unsupported version; use the nil UUID when none was decoded. Normal forms,
> navigation, range reads and downloads keep their own request formats. A browser document navigation accepting
> HTML gets an inert plain-text HTTP reason instead of a binary error download. The status and security headers
> are unchanged. This does not change API error envelopes. JSON text in editable values, CLI output,
> MCP, stored hashes, receipts, pending uploads and their replay semantics are unchanged.
>
> Account and Models requests on the management host use the same `Accept` and UEBA replies, with the method,
> path and HTTP status selecting the shared Baboon type. Account POST bodies are UEBA, including an `EmptyRequest`
> value when an operation has no fields. The provider callback remains a browser navigation, not a structured
> request. Neither plane is available on an artifact's content host.

> **2026-11-03 unified-port amendment (implementation/acceptance in progress):**
> The sole coordinated application API is Baboon `manure.api` 1.0.0 in
> [`docs/current-api.md`](docs/current-api.md). The Scala/distage/cats-effect/http4s
> backend at `backend/`, PostgreSQL byte-exact metadata, tested descriptor-relative
> POSIX payload store at `server/` supersede the Python/
> SQLite production-runtime freeze, old REST wire schemas/routes/cursors and
> no-search implementation restrictions below. Current generated owned clients
> replace the old wire API together; no historical codec/API promise is made.
> All stored-data/credential/authorization/durability/hosting/browser-security
> invariants below remain normative unless an explicit current document replaces
> only their transport representation. Search is management-authenticated,
> ready/unexpired metadata+manifest paths ONLY; no implicit binary embedding.
> This amendment is NOT a live activation/migration/rotation authorization or
> a claim that required target/native/browser/recovery acceptance has passed.

> **2026-11-08 password retrieval amendment (Q38):** New external passwords
> are stored recoverably in a dedicated PostgreSQL table as well as hashed for
> unlock verification. Every registered user may explicitly retrieve the current
> password through management `GetExternalPassword`; the result is
> `ExternalPasswordRetrieved { externalPassword: opt[str] }`. A historical
> hash-only password returns null until a user explicitly rotates it. Retrieval
> never rotates passwords, revokes grants or changes activity. Cookie requests
> require the exact management Origin. Ordinary listings, metadata, manifests,
> search, payload sidecars, logs and errors remain secret-free. Clearing external
> access or deleting the artifact removes its recoverable password. The secret
> table and backups require credential-grade protection; no separate encryption
> key is configured. This explicitly supersedes hash-only storage, one-time-only
> disclosure and rotate-only recovery below, not any other authorization rule.

> **Artifact metadata amendment:** The coordinated sole-current API adds explicit
> optional tags, hostname and project-path labels to artifact initialization and
> management metadata, with exact conjunctive filters in catalogue and all
> retrieval modes. Catalogue literal text and retrieval corpus include these
> labels. See [`docs/current-api.md`](docs/current-api.md#artifact-tags-and-provenance)
> for bounds and matching semantics. No automatic machine/path collection, new
> authorization boundary, payload inspection or deployment is implied. Existing
> artifacts retain empty tags and absent provenance through migration.

> **2026-12-04 editable artifacts amendment (Q410):**
> [`docs/editable-artifacts.md`](docs/editable-artifacts.md) is normative for the **values** of an artifact and their
> history. An artifact may be opened for editing (`SetEditable`: its owner while it is an upload, every registered
> user once it is ready); while it is open, whoever may read its content may write its values, through the content
> command `PutValues` (exact content `Origin`, 60 writes a minute per artifact and client, the key in the table of
> §5.8's throttles) or, for registered users, the management command of the same name. A write is an edit of keys
> set and keys removed together; every edit is kept under the next revision; of two edits of a key the later holds;
> at a bound of the history further edits are refused and none is dropped. Values are JSON text of at most 64 KiB
> each, 256 keys and 1 MiB per artifact; a history is at most 20,000 edits and 16 MiB. They live in three PostgreSQL
> tables of migration 6 that cascade with the artifact, never in its row, manifest, files, catalogue or search, and
> an edit is no upload activity. New commands `GetValues`, `PutValues`, `SetEditable`, `ListEdits`, content commands
> `GetValues`, `PutValues`, results `ValuesInfo`, `EditHistory`, and error `not-editable` (409) are additions to the
> sole current API: no existing type gained a field. The viewer turns the named controls and task lists of a
> Markdown document of such an artifact into a form saved by an explicit Save action, and serves a script for an
> artifact's own pages at `<content root>/__manure/editable.js` (viewer assets; reserved namespace of §5.3). CLI
> `values`, `edits`, `set-values`, `editable` and `upload --editable`, and MCP `get_values`, `set_values`,
> `set_editable` (twelve tools) extend §9 and §10. This supersedes "uploaded Markdown is never interactive" of
> §7.3.1 for such artifacts only and no authorization rule: path mode's shared-origin limitation (§0.1) applies to
> values as to everything else. This is not a deployment authorization.

> **2026-11-15 persistent browser-account amendment:**
> [`docs/account-auth.md`](docs/account-auth.md) is normative for browser
> password login, durable independent no-expiry sessions and the separately
> versioned `/api/account/v1` settings/token protocol. It supersedes historical
> stateless/token-valued/24-hour dashboard cookies and token-login forms/commands
> below. Browser sessions and API bearer credentials are disjoint. Logout deletes
> the server session and its bound content grants, not configured/API tokens.
> Configured token IDs/hashes, user attribution, machine authority, content-grant
> expiry and live delivery checks remain unchanged. Human users may add paired
> `login`/`passwordHashFile`, omit static tokens, and set optional `enabled`
> (default true); agents remain token-only. Settings display immutable configured
> tokens and issue/revoke owner-bound runtime tokens. New account mutations bind
> `X-Account-Actor` to the current owner inside their effect transaction. This is
> not a live deployment, credential mapping or migration authorization.

> **Per-client sign-in window amendment (fix 1 of the account HTTP deduplication, part C):**
> At its entry, `POST /api/account/v1/login` is limited by the shared per-client sign-in window only, in both account
> modes, and no longer by a throttle keyed by the socket peer that counted every request. `login_rate_per_min_per_ip` keeps its
> name and default (10) and is now the number of sign-in attempts per client and minute that do not end signed in; an
> attempt that ends signed in gives its slot back. Who the client is: §5.8. The window is consulted before the body,
> the database and any password work: its refusal answers `429 rate-limited` with `Retry-After` and costs nothing
> more. Separate: an imperative account locked by its persistent failure counters after repeated wrong passwords is
> answered after its body was read and the account was looked up, as the Q246 amendment below says. The password check
> runs in the shared credential gate (two running, sixteen waiting); a full gate answers `503 unavailable` with
> `Retry-After: 5`. Every `503` of the route carries `Retry-After`. This is not a deployment authorization.

> **The lock's answer and the unlock key (Q246):** While an imperative account's password lock holds, its sign-in
> answers as an unknown login does (`401 unauthorized`, no `Retry-After`), unless the request carries the right
> password and an accepted TOTP code, which signs in (or answers `pending-approval`); a request with a code writes the
> account's row once whatever its factors, and a failing write answers `503 unavailable` with `Retry-After` whatever
> its factors; recovery while its lock holds answers as for an unknown name. The rules are the shared module's ([`docs/account-auth.md`](docs/account-auth.md),
> "Login and limits"). The artifact unlock throttle (`unlock_rate_per_min`) keys on the artifact and the client as
> §5.8 resolves it, counted by the same bucket as sign-in, no longer on the socket peer: behind the trusted proxy the
> clients of an artifact no longer share one attempt counter. The table's rule stands: a new key is refused while the
> table (`rate_map_max_entries`, shared with the mutation and navigation keys) is full, so a client can still be
> refused because others filled it. This is not a deployment authorization.

> **Replies when the store fails, and a file beside a deletion (owner decisions Q354, Q355 and Q373, 2026-12-03;
> Q378, Q379 and Q383, 2026-12-04):**
> "The store fails" means that a unit of work of the metadata store was refused or ended by the store, or that its
> answer was lost: nothing the client sent is wrong, and the same request is to be made again. Three replies follow.
> (1) Every `503 unavailable` carries `Retry-After: 5`. §7.4 said so of the artifact routes; it now holds on the
> account plane too (`/api/account/v1…`), on every route of it and whatever raised the `503` (the store, the
> admission of its connections, `request_timeout_s`, a credential file that cannot be read, the account rules),
> where only `POST /api/account/v1/login` and the account protocol's dispatcher carried one.
> (2) §6.3, "`publishing` → 409 `state-conflict`": a publish that finds the artifact `publishing` recovers it by the
> table above and answers `409 state-conflict` when that recovery succeeded (the conflict is real: this request
> completed another publish; asked again it is answered `ready`) or failed with a file error. When the store failed
> the recovery, or refused it a connection, the answer is `503 unavailable` with `Retry-After: 5`. After it the
> artifact is `publishing` when the store refused the recovery's unit, and may be `ready` when the unit committed and
> its answer was lost (owner decision Q378, 2026-12-04): the client cannot tell and makes the same request again,
> which answers the ready artifact or recovers it. Nothing is retried or undone in place. (Where the table takes the
> artifact back to `uploading`, a lost answer leaves it `uploading` likewise.)
> (3) §7.2 and §7.3, a file's bytes (`…/files/<p>/content` of the API, and under the artifact's origin the file's
> own path, `/__manure/raw/<p>`, `/__manure/files/<p>/content` and `/__manure/view/<p>` with a `Range`): the file is
> opened before the head of the response is made. A request for a file of an artifact that is deleted meanwhile is
> answered `404 not-found`, or `200`/`206` with every byte its head announces; it is never a head whose body ends
> early because the artifact went. A failure of the store before the file is open is `503 unavailable` with
> `Retry-After: 5`. A request that its artifact stops authorising meanwhile (the artifact made internal, or its
> external password rotated, after the request was authorised and before its file is open) is answered `401` with
> `grant-required` or `password-required` in the API's envelope (owner decisions Q379 and Q383): neither the unlock
> page, nor the redirect that exchanges a dashboard session for a grant, nor the redirect to the dashboard's open
> address (§7.3.2) follows it, and no grant is made; all three answer a request that is refused from its beginning. A response whose body nobody reads keeps its file open for
> `request_timeout_s` at most.
> This is not a deployment authorization.

# manure — file & directory hosting (v0.2.0, amended)

Original implementation freeze, with the explicit §0.1 amendment below.
Later agents build strictly to this document.
No drift without a contract amendment. Runtime is Python ≥3.12 stdlib
only (`http.server`, `sqlite3`, `hashlib`, `urllib`, MCP over stdio line
JSON-RPC). Typed dataclasses, explicit constructor dependencies, no
global mutable state.

## 0. Status and references

- Version: `0.2.0` (this file + `pyproject.toml` + `manure/__init__.py`
  `__version__` must agree).
- Candidate-1 was never frozen. Candidate-2 dispositions (reviewer notes):
  bespoke `{id,tool,params}` RPC dropped — §10 is now real JSON-RPC 2.0
  MCP stdio; external token-free download added via authorized content
  endpoints (`/__manure/manifest`, `/__manure/files/...`, R6); browser
  POSTs use `application/x-www-form-urlencoded` with 303 (R1); crash
  recovery given durable ordering + reconciliation (R3); metadata
  separated from payload tree with manifest topology rules (R4);
  resource bounds, reservation, throttling added (R5); exact schemas,
  examples, state matrix added (R7); edge trust boundary frozen with
  minimal proxy options (R8); CLI resume/cache frozen (R9); single
  web-asset resolution rule frozen (R10); M1 sunset at first
  implementation commit; fixture exposes effective origin for port 0.
- Review round 1 dispositions (contract stays `0.2.0`; documents the
  already-implemented wire, no new protocol): web-asset staging made
  an explicit Nix-owned pre-build step, wheel/sdist guarantees
  conditional on it (R1, §11/M2); client ownership paths corrected to
  `manure/manure/cli.py` + `manure/manure/mcp.py` (R2, §1); init/PATCH
  request objects, unknown-field rejection (for server-side
  validation), and management success statuses/envelopes documented
  to the implemented shapes — init key `files`, flat JSON login
  identity, form-login/logout 303s, PATCH keeps
  name/visibility/expires_in_s, delete `{ok:true}`, rotate
  `{external_password}` only, publish `{artifact_id,state,
  content_url}`, manifests `{artifact_id,state,files}` (R3 correction,
  §§7.1–7.2); MCP initialize shape + per-tool inputSchemas frozen
  against spec `2025-11-25` (R4, §10); dashboard CSP wildcard carries
  the effective non-default content port (R5, §5.5);
  `/__manure/grant` exempted to API Origin + grant-invalid/expired
  aligned to 403 (R6, §§7.3–7.4/9); server-side no-follow containment
  added (R7, §6.6); decoded-segment `/` explicitly rejected (A1,
  §7.3).
- Security clarification (no version change; reproduced Chromium 154
  constraint): trusted HTML ONLY (dashboard shell plus
  server-generated unlock/password form HTML) is served
  `Referrer-Policy: strict-origin` (origin-only, no
  path/query, no HTTPS-downgrade leak) because `no-referrer` on a
  navigational form POST yields `Origin: null`, which exact-Origin
  checks always reject; API JSON/dynamic responses and uploaded
  untrusted bytes retain `no-referrer`;
  the no-URL-secrets invariant (§7.5) is unchanged; B2/B3b assert the
  served policy and a non-`null` form-POST Origin.
- Dashboard/API origin (production): `https://artifacts.7mind.io`.
- Content origin (default): `https://<artifact-id>.artifacts.7mind.io`.
  A separate registrable content suffix/domain is configurable and
  strongly recommended (see §5.6).
- Auth codec follows haystack (`haystack/docs/auth.md`, `server/src/auth/`):
  32 random bytes → 43-char canonical unpadded base64url. Canonical
  means exactly: 43 ASCII chars from the URL-safe base64 alphabet that
  url-base64-decode to 32 bytes and re-encode to the identical 43 chars
  (non-canonical forms are rejected, never normalized). Direct values
  (env, `Authorization: Bearer`, login bodies, cookies) are matched
  exactly: no terminator, no surrounding trim. Plaintext token files
  hold the 43 chars plus at most one final LF (CR, NUL, non-ASCII,
  multiline, extra LF, or surrounding whitespace → rejected). SHA-256
  hex digests live server-side (digest files: 64 lowercase hex plus at
  most one final LF); constant-time compare; generation never via
  argv/logs.
- Browser cookie rules cite
  <https://developer.mozilla.org/en-US/docs/Web/Security/Practical_implementation_guides/Cookies>
  (`__Host-` + `Secure` + `Path=/`, no `Domain`, `HttpOnly`).
- `Origin-Agent-Cluster` MUST be emitted (see §5.5) but is an optional
  performance hint and explicitly NOT a security boundary, per
  <https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Origin-Agent-Cluster>.
  Actual controls are SOP separate origins, Host checks, Origin-checked
  APIs, `__Host-` cookies, and content restrictions below.

### 0.1 Amendment: opt-in LOW-SECURITY path hosting

This is an explicit amendment to the previously frozen origin/routing,
configuration, cookie and client rules. Version/runtime/dependency pins stay
unchanged. **Subdomain mode remains the secure default.** Statements below
about isolated content hosts, session separation, wildcard certificates and
cross-artifact SOP describe **subdomain mode only**; this amendment takes
precedence for path mode.

- JSON `content_mode` is the closed enum `"subdomain"` (default) | `"path"`;
  Nix `smind.services.manure.contentMode` has the same values/default.
  `content_suffix`/`contentSuffix` remains required in subdomain mode, but
  may be omitted in path mode. Unknown modes fail startup/evaluation.
- **LOW-SECURITY / TRUSTED CONTENT ONLY:** path mode serves uploaded bytes
  inline on the dashboard/API origin and every artifact shares that origin.
  Uploaded JavaScript can invoke authenticated management APIs using a
  visiting browser's session and read other accessible artifacts. **Cookie
  Path is routing, not origin isolation.** HttpOnly/SameSite, exact Origin
  checks, COOP/CORP/OAC and the existing CSP do not restore the lost boundary.
  This mode MUST NOT be represented as safe for untrusted HTML/JavaScript.
- `content_url` is `<effective-api-origin>/view/<hex32>` (fixed literal prefix,
  lowercase 32-hex ID). The API host is the only accepted host in path mode;
  wildcard content hosts are not accepted/created. To avoid ambiguous client
  URL parsing, a path-mode API hostname MUST NOT have a valid 32-lowercase-hex
  artifact-ID first label (startup failure). Valid artifact-subdomain hosts
  retain precedence, including URLs containing `/view/<id>/...` paths.
  The managed proxy needs
  only the API host's certificate. No DNS or certificate fallback is implied.
- Map every §7.3 content route beneath `/view/<id>`; its content root is
  `/view/<id>/`. Entry URLs without the trailing slash redirect with 303;
  nested directory redirects retain the artifact prefix and percent-encode
  their path. The existing strict, single-pass decoding applies **after** the
  exact prefix; encoded/invalid IDs do not select an artifact. Relative site
  URLs resolve beneath the canonical mount. Root-relative `/assets/...`
  targets the API root; uploaded bytes are NOT rewritten.
- Password/grant/logout form redirects land on `/view/<id>/`. The trusted
  unlock shell's absolute asset/form URLs receive the prefix, including the
  `/view/<id>/__manure/password` entry. Dashboard Open accepts only an exact
  same-origin `/view/<matching-id>` URL (optional terminal slash), in addition
  to the existing per-artifact subdomain URLs. Dashboard form-action is
  `'self'` in path mode, without a wildcard.
- Origin comparisons remain exact **bare origins**, never the content path
  base: grant redemption requires the API Origin; unlock/logout require
  their own origin, which in path mode is also the API Origin. Missing,
  `null`, other origins, trailing slashes and path-bearing Origin values
  remain forbidden. This does not distinguish same-origin artifact scripts.
- Path grants use production `__Secure-mgrant-<id>` (`Secure`, `HttpOnly`,
  `SameSite=Lax`, no `Domain`) or loopback-dev `mgrant-dev-<id>` (no Secure),
  with `Path=/view/<id>/`. `__Host-` is not used because its required Path=/
  would be incompatible. Artifact-specific names and paths avoid ordinary
  authentication collisions; server-side artifact/password/token bindings,
  expiry and revocation remain authoritative. Dashboard session cookies are
  unchanged and necessarily reach this shared host.
- Clients parse the fixed path prefix, use prefixed unlock/manifest/ranged
  file endpoints, and key path grants by origin + artifact prefix. They send
  the bare Origin on POST and no bearer on content-URL fetch. Public/external
  token-free URL fetch, authenticated ID fetch, visibility gates, lifecycle,
  one-time semantics, revocation and API attachment behavior are unchanged.
- Path-mode tests supplement, never replace, retained subdomain-origin
  isolation tests. Browser checks cover internal handoff, password forms,
  relative assets and nested redirects. Path mode has no isolation assertion.

## 1. Scope, non-goals, ownership

In scope: authenticated human/agent file & directory hosting; directory
artifacts served as static sites when `index.html`/`index.htm` present, otherwise
manifest-backed directory browsing with optional local `README.md` rendering;
visibilities internal / external(password) / public; optional TTL; bounded
resumable chunked uploads with atomic publish; CLI; stdio MCP tools +
skill; dashboard UI shell; NixOS/HM storage configuration.

Non-goals: no archive upload/extraction (manifest per-file chunks only),
no filesystem-backed listings outside the artifact manifest, no per-artifact ACLs beyond visibility (every
authenticated user lists/inspects/deletes all artifacts), no versioning
inside an artifact (re-upload = new artifact), no server-side search,
no OAuth server, no non-stdio MCP transport.

Ownership (files; no agent touches another owner's paths except review):

| Owner | Paths |
|---|---|
| Contract (this task) | `manure/CONTRACT.md`, `manure/pyproject.toml`, `manure/MANIFEST.in`, `manure/README.md`, `manure/.gitignore`, `manure/manure/__init__.py`, `manure/tests/test_contract_*.py` (sunsets, §13 M1) |
| Server agent | `manure/manure/server.py`, `manure/manure/domain.py`, `manure/manure/storage.py`, `manure/manure/auth.py`, `manure/tests/test_server_*.py`, `manure/tests/test_storage_*.py` |
| Client agent | `manure/manure/client.py`, `manure/manure/cli.py`, `manure/manure/mcp.py`, `manure/tests/test_client_*.py`, `manure/tests/test_cli_*.py`, `manure/tests/test_mcp_*.py`, `manure/skill/SKILL.md` |
| UI/security agent | `manure/web/*` sources (dashboard shell + unlock shell), `manure/tests/test_browser_*.py` (+ `manure/tests/browser_fixtures.py` helper only) |
| Nix agent | `nix/nixos/manure.nix`, `nix/hm/manure.nix`, `nix/pkg/manure/package.nix` (owns the web-tree copy/install mapping, §11), root `flake.nix`/`flake.lock` edits |

Packaging-metadata adjustments (pyproject package-data, sdist include)
are contract-owned; the Nix copy rule is Nix-owned (§11).

Test discovery is `python -m unittest discover -s manure/tests -p "test_*.py"`.
Filename prefixes above are exclusive. `test_contract_*` runs
pre-implementation only and MUST be removed/replaced at the first
implementation commit (see M1).

This task implements no `server.py`/`client.py`/`cli.py`/`mcp.py`/
`domain.py`/`storage.py`/`auth.py`, no `web/*`, no `nix/*`, no root
flake edits.

## 2. Runtime and entrypoints (frozen)

- `requires-python >= 3.12`. Zero runtime dependencies
  (`pyproject.toml` `[project] dependencies = []`). Test-only browser
  driver and MCP SDK interop check are NOT runtime dependencies (§11).
  Service/storage supported runtime is Linux: the exclusive `data_dir`
  claim requires Linux abstract Unix sockets and fails closed elsewhere
  (`unavailable`); CLI/MCP client portability beyond Linux is unverified.
- Modules (frozen import paths; signatures below are minimal, agents may
  add private helpers but not change these):
  - `manure.server`: `create_server(config: ServerConfig) -> RunningServer`,
    `ServerConfig` dataclass (§3), `RunningServer` with
    `api_url: str`, `bound_port: int`, `effective_api_origin: str`,
    `content_url(artifact_id: str) -> str`,
    `close() -> None`, context-manager support. `main()` for
    `python -m manure.server --config PATH`.
  - `manure.client`: `ManureClient(api_base, token=None, token_file=None,
    cache_dir=None)` (token/token_file ambiguity → `AmbiguousCredentials`
    without network, §9).
  - `manure.cli`: `main(argv=None) -> int`.
  - `manure.mcp`: `main() -> None` (JSON-RPC stdio loop, §10).
  - `manure.domain`, `manure.storage`, `manure.auth`: dataclasses and
    helpers; no network/globals.
- Entrypoints: `python -m manure.server`, `python -m manure.cli`,
  `python -m manure.mcp`; console scripts `manure-server`, `manure`,
  `manure-mcp` map to the same `main`s. `manure/__init__.py` exposes
  only `__version__ = "0.2.0"` (plus `__all__`).
- Single-socket Host dispatch: one bounded-thread HTTP server
  (`http.server.ThreadingHTTPServer` + connection semaphore, §12) serves
  both the API host and `<id>.<content_suffix>` hosts, routed by `Host`.
  No globals; all state via explicit `data_dir`/sqlite handles.

## 3. Configuration (closed sets — no other options without amendment)

### 3.1 Server JSON config (pointed at by `--config` / `MANURE_CONFIG`)

Top-level keys are exactly (unknown keys → startup failure, fail closed):

| Key | Type | Default | Notes |
|---|---|---|---|
| `listen_address` | str | `"127.0.0.1"` | Non-loopback requires documented operator ack (Nix layer); server itself only binds. |
| `port` | int | `47329` | `0` = ephemeral (tests; see `effective_api_origin`, §11). |
| `data_dir` | str | — (required) | sqlite + staging + live dirs live here. Tests use tmp. |
| `api_origin` | str | — (required) | e.g. `https://artifacts.7mind.io`; local `http://127.0.0.1:PORT`. |
| `content_mode` | enum | `"subdomain"` | `subdomain` or LOW-SECURITY `path` (§0.1). |
| `content_suffix` | str | required in subdomain; `""` in path | e.g. `artifacts.7mind.io`; local `artifacts.localhost`. Content host `<id>.<suffix>`. |
| `loopback_dev` | bool | `false` | `true` allows http + non-Secure dev cookies on loopback only (§5.7). Production MUST be `false`. |
| `allow_insecure_http` | bool | `false` | Explicit plaintext HTTP opt-in for an operator-secured private overlay; independent of `loopback_dev`. |
| `allowed_api_origins` | list[str] | `[]` | Additional exact API origins, path mode only and `loopback_dev=false`; distinct hostnames including canonical origin. HTTP requires `allow_insecure_http=true`. |
| `trusted_proxies` | list[str] | `["127.0.0.1/32", "::1/128"]` | CIDRs of the reverse proxies whose `X-Forwarded-Proto` is honored and whose right-most `X-Forwarded-For` element names the client of the account plane's per-client windows (§5.8). All other forwarded headers ignored. |
| `dashboard_dir` | str\|null | package `manure/manure/web/dashboard` (repo fallback `manure/web/dashboard`, §11) | `null` = JSON API only (`dashboard-disabled`). |
| `unlock_shell_dir` | str\|null | package `manure/manure/web/unlock` (repo fallback `manure/web/unlock`, §11) | `null` = built-in minimal unlock form (§5.4). |
| `viewer_dir` | str\|null | repo fallback `manure/web/viewer/dist` (build first; installed packages and OCI images set `…/share/manure/web/viewer`) | `null` = no formatted viewers, raw bytes only (§7.3.1). |
| `users` | list | `[]` (≥1 required, fail closed) | `{id,type:human\|agent,displayName?,enabled?,login?,passwordHashFile?,tokens:[{id,hashFile}]}`. Password fields are paired/human-only; see current account amendment. |
| `storage_quota_bytes` | int | `21474836480` (20 GiB) | Cap enforced by atomic reservation (§6), not best-effort check. |
| `chunk_bytes` | int | `1048576` | Server-dictated; 256 KiB–4 MiB enforced. |
| `max_file_bytes` | int | `536870912` (512 MiB) | Per file. |
| `max_artifact_bytes` | int | `2147483648` (2 GiB) | Sum of file sizes; reserved at init. |
| `max_files_per_artifact` | int | `10000` | Files + dir entries. |
| `max_request_body_bytes` | int | `4194304` (4 MiB) | All non-chunk request bodies; over → 413 before parsing. Chunk PUT bodies capped at `chunk_bytes` (§8). |
| `max_list_limit` | int | `200` | List pagination ceiling. |
| `max_connections` | int | `128` | Global concurrent-request semaphore; excess → 503 `unavailable` + `Retry-After`. |
| `request_timeout_s` | int | `30` | Per-connection socket timeout (slow-request bound). |
| `max_sessions_per_user` | int | `10` | Concurrent `uploading` artifacts per user_id; over → 429 `session-limit`. |
| `max_sessions_global` | int | `1000` | Concurrent `uploading` artifacts total; over → 429 `session-limit`. |
| `max_grants_per_artifact` | int | `10000` | Grant cookies per artifact; oldest evicted. |
| `rate_map_max_entries` | int | `4096` | In-memory throttle-table cap (unlock, mutation, navigation); expired windows are dropped, and a new key is refused while the table is still full. The sign-in window's table holds 16,384 clients, not configurable. |
| `rate_limit_per_min` | int | `600` | Per-principal API mutations (haystack-like). |
| `unlock_rate_per_min` | int | `10` | Password attempts per artifact and client (§5.8: an IPv4 address or an IPv6 /64, the right-most `X-Forwarded-For` element from a trusted proxy, else the socket peer). |
| `login_rate_per_min_per_ip` | int | `10` | Password sign-in attempts per client and minute that do not end signed in (the shared sign-in window); the client is defined in §5.8, an IPv6 client counts by its /64. Read at start (no reload). |
| `sweep_interval_s` | int | `300` | Expired/orphan sweeper period. |
| `incomplete_session_ttl_s` | int | `86400` | Idle `uploading` sessions become sweepable (§6). |
| `grant_ttl_s` | int | `86400` | Content grant lifetime (capped by artifact TTL). |
| `one_time_grant_ttl_s` | int | `60` | Single-use handoff grant lifetime. |

Dashboard sessions use independent durable records with no server expiry;
see the persistent browser-account amendment above. Upload-session caps do not
limit browser sessions. Web asset loading: explicit
`dashboard_dir`/`unlock_shell_dir` with the §11 resolution order; a
configured-but-missing dir → startup failure. `null` semantics above.

### 3.2 Env names (frozen)

- Server: `MANURE_CONFIG` (config path; `--config` flag wins if both).
- Client/CLI: `MANURE_URL` / `MANURE_URL_FILE`, `MANURE_TOKEN` /
  `MANURE_TOKEN_FILE`, `MANURE_EXTERNAL_PASSWORD` /
  `MANURE_EXTERNAL_PASSWORD_FILE` (external unlock/fetch), secret pairs
  with ambiguous-direct+file rejection (§9). `MANURE_CACHE_DIR`
  (non-secret upload-session cache; precedence flag > env > HM default >
  `~/.cache/manure`; no ambiguity error, first-set wins).
- Tests: `MANURE_PLAYWRIGHT_CORE_PATH` (absolute dir of `playwright-core`
  package), `MANURE_CHROMIUM_BIN` (optional override; default PATH/Nix
  chromium), `MANURE_MCP_SDK_PATH` (absolute dir of the official
  `@modelcontextprotocol/sdk` package), `MANURE_OPENSSL_BIN` (optional
  override; default PATH/Nix openssl). No other envs. No `MANURE_ALLOW_INSECURE`: http URLs are
  accepted by the client only for loopback hosts (`127.0.0.1`, `::1`,
  `localhost`, `*.localhost`), else rejected before network.

### 3.3 Nix option names (frozen names; implemented by the Nix agent)

- `smind.services.manure.{enable, package, listenAddress, port,
  apiOrigin, contentMode, contentSuffix, dataDir, users, storageQuotaBytes,
  chunkBytes, maxFileBytes, maxArtifactBytes, maxFilesPerArtifact,
  maxRequestBodyBytes, maxConnections, requestTimeoutS,
  maxSessionsPerUser, maxSessionsGlobal, maxGrantsPerArtifact,
  loginRatePerMinPerIp, sweepInterval, incompleteSessionTtl, grantTtl,
  oneTimeGrantTtl, rateLimitPerMin, unlockRatePerMin, loopbackDev,
  trustedProxies, dashboardDir, unlockShellDir,
  proxy.{enable, acmeHost, openFirewall}}`.
  `users` mirrors the JSON shape but with `tokenHashFile` secret-manager
  paths loaded via `LoadCredential` (haystack pattern), never store
  material. The `proxy.*` trio + `trustedProxies` are the whole edge
  contract (§5.8); the edge MUST forward Host intact and terminate TLS.
- `smind.hm.dev.llm.manure.{enable, url, tokenFile, userId, tokenId,
  cacheDir}`. `cacheDir` feeds the CLI default cache (§9). Nothing else.

## 4. Identity and auth

- Users static, exactly haystack semantics: `type` is attribution, never
  authorization. Every authenticated user lists/inspects/deletes every
  artifact. Token codec/validation identical to haystack (§0).
- API auth: `Authorization: Bearer <43-char token>` for machines;
  browser dashboard session cookie for humans (`POST /api/v1/login`
  verifies token, sets cookie; `POST /api/v1/logout` clears it). Both
  present on one request → `ambiguous-credentials` (no side effects).
  `GET /api/v1/whoami` returns `{user_id, type, token_id}`.
- `POST /api/v1/login` ALWAYS requires an exact `Origin == api_origin`
  (missing or mismatched → 403, no cookie, no session effect): login sets
  a credentialed cookie from a body token, so it is CSRF-relevant even
  without a pre-existing cookie. Bearer-authed non-login mutations allow
  absent `Origin` but reject a mismatched one; cookie-authed mutations
  always require exact `api_origin`.
- Dashboard session cookie: production `__Host-manure`, `Secure`,
  `HttpOnly`, `Path=/`, no `Domain`, `SameSite=Strict`, 180-day sliding
  renewal; loopback-dev `manure-dev` without `Secure` (browsers reject
  Secure-less `__Host-`; same split as haystack). Never in URLs,
  localStorage, logs.
- Internal content views without leaking the long-term token to uploaded
  JS: origin-safe POST one-time handoff. Authenticated dashboard client
  calls `POST /api/v1/artifacts/<id>/grants` → `{grant, expires_in_s}`
  (single-use, `one_time_grant_ttl_s`, bound to artifact+principal).
  Dashboard then top-level form-POSTs the grant (urlencoded body, never
  URL) to `https://<id>.<suffix>/__manure/grant` (see §7 for encodings
  and 303). The form may carry the page to continue to (`next`, §7.3.2):
  a path, never a secret. Uploaded JS on the content origin sees only the grant cookie
  (scoped to that artifact host), never the dashboard session or bearer.
- External password: generated by the server at init/rotate/patch-to-
  external, 32 random bytes base64url (43 chars), stored as SHA-256 hex
  only. Returned once in the generating response; never in listings,
  info, manifest, publish, logs, or errors (§7.5). Entry is
  `POST /__manure/unlock` on the content host (body, never URL),
  rate-limited, constant-time compare; success sets a host-only grant
  cookie (fresh random value bound to the artifact), failure is
  `password-invalid` with identical timing shape.
- Content grant cookie: production `__Host-mgrant`, `Secure`,
  `HttpOnly`, `Path=/`, no `Domain`, `SameSite=Lax` (Lax so the
  dashboard→content top-level navigation after handoff carries it;
  dashboard session stays Strict). Loopback-dev `mgrant-dev` without
  `Secure`. Value is a fresh random grant id (NOT the password, NOT the
  one-time grant); server-side record binds it to exactly one artifact
  host and expiry (`min(grant_ttl_s, artifact TTL)`). Revoked by logout,
  artifact delete/rotate/visibility-change, TTL expiry, or timeout.
- Revocation: remove token/user from config + restart/reload; cookies and
  grants revalidate against live config/DB on every request (persistence
  ≠ immunity). Rotating an external password invalidates old password
  and all its grant cookies immediately. Rotation is deletion-class: any
  authenticated user, any state (no upload-ownership check, §7).

## 5. Origins and browser security

### 5.1 Split

- Dashboard/API origin serves management API + dashboard shell. Content
  origin(s) serve artifact bytes inline. Artifact bytes MUST NEVER be
  served inline (or executed) under the dashboard/API origin: API byte
  downloads use `Content-Type: application/octet-stream` +
  `Content-Disposition: attachment` + `X-Content-Type-Options: nosniff`
  + `Cross-Origin-Resource-Policy: same-origin`.
- Each artifact gets its own origin (`<artifact-id>.<content_suffix>`).
  `artifact_id` = 128-bit CSPRNG, 32 lowercase hex chars (DNS-safe,
  unguessable). Cross-artifact SOP isolation is the boundary; tests
  assert two artifacts' pages cannot read each other's DOM/storage.
  Nothing manure does re-enables `document.domain` relaxation (removed
  in modern Chromium); uploaded pages get no affordance to weaken it.

### 5.2 Management APIs exist only on the API origin

Content hosts serve ONLY the §7 control/file routes (`GET` files and
indexes, `GET /__manure/password`, `GET /__manure/manifest`,
`GET /__manure/files/...`, `GET /__manure/continue/...`,
`POST /__manure/grant|unlock|logout`).
Any `/api/*` (or other unknown `/__manure/*`) on a content host → 404
`not-found` JSON. Tests assert this from a browser and over HTTP.
In subdomain mode the API origin answers `GET /view/<hex32>...` with a
redirect to the artifact's own host (§7.3.2); it serves nothing there.
A request that carries the header field `Service-Worker` is refused on
every host (§7.3).

### 5.3 Reserved namespace (no collision with uploads)

- Reserved top-level segments: `__manure` and `api`. Manifest validation
  rejects any entry equal to one of these or starting with `seg + "/"`
  (`invalid-path`). Rationale: uploaded `api/...` files would be
  unservable-but-confusing under the §5.2 no-`/api/*` rule, and
  `__manure/...` would shadow control endpoints.
- Manifest path rules (also §6): relative POSIX only; no leading `/`,
  no drive, no backslash escapes, no NUL; `posixpath.normpath(p) == p`;
  not `.`/`..`-escaping; length ≤1024, depth ≤64; reject reserved prefix.
  `manifest.json` as a user filename is ALLOWED (private metadata lives
  in the sidecar, §6, never in the tree).

### 5.4 External unlock shell

`unlock_shell_dir` provides the password-entry page (static, no secrets,
`no-store`). If `null`, content hosts fall back to a built-in minimal
stdlib form (same field names, target, and rate limits, §7) so the
external flow stays offline-testable. Both shells POST urlencoded to
`/__manure/unlock` on the SAME content origin (no cross-origin form
issue); only the dashboard→content grant handoff is cross-origin
(form-action entry below covers it).

### 5.5 Headers (normative minima)

API/dashboard responses (dynamic + shell). `Origin-Agent-Cluster: ?1`
MUST be emitted on all responses (normative emission); it remains a
performance hint, NOT the boundary (§0).

- `Cross-Origin-Opener-Policy: same-origin` (defense-in-depth)
- `Cross-Origin-Resource-Policy: same-origin`
- `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`
  for API JSON/dynamic/error responses; `Referrer-Policy:
  strict-origin` ONLY for trusted HTML documents (the dashboard shell
  page; server-generated unlock/password forms are covered by the
  content-origin exception below). `strict-origin` is origin-only
  (no path/query, no HTTPS→HTTP downgrade leak) and REQUIRED on those
  pages so Chromium sends a real `Origin` on navigational form POSTs —
  `no-referrer` there yields `Origin: null`, which §5.7 always
  rejects — while secrets never appear in URLs per §7.5, so the
  origin-only referrer exposes nothing)
- Dynamic/API/errors: `Cache-Control: no-store`. Static hashed assets
  only may be immutable-cached; shell carries no item/token data.
- Dashboard shell CSP, delivered via response HEADER computed from
  config (static files stay static):
  `default-src 'self'; base-uri 'none'; frame-ancestors 'none';
  form-action 'self' <scheme>://*.<content_suffix><port>; object-src 'none'`
  where `<scheme>` matches `api_origin` (`https` prod, `http` loopback)
  and `<port>` is empty for the scheme default (production `https`/443)
  but MUST carry the effective content port otherwise — including local
  `47329` and the port-0 bound port (via `effective_api_origin`, §11) —
  or the handoff POST is CSP-blocked. The wildcard entry exists exactly
  to permit the grant-handoff form POST to per-artifact hosts; tests
  assert it contains the configured suffix and nothing broader.
- Content responses (untrusted bytes, per-artifact origin):
  `Cross-Origin-Opener-Policy: same-origin`,
  `Cross-Origin-Resource-Policy: same-origin`,
  `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`
  (uploaded bytes stay origin-hiding; EXCEPTION: server-generated
  auth forms — the built-in `null`-fallback unlock form — are served
  `Referrer-Policy: strict-origin` for the same Chromium form-POST
  reason as above),
  `Content-Security-Policy: frame-ancestors 'none'; base-uri 'none';
  form-action 'self'` (uploaded JS may run under its own origin, but it
  cannot frame anything or submit off-origin; no `sandbox` directive so
  plain static sites keep working — isolation comes from the separate
  origin, not CSP sandbox),
  `Cache-Control: no-store` (the refusal of a service worker's script,
  §7.3, relies on it: a script that a cache may keep could be given to
  a registration without the server being asked).
- Correct MIME via stdlib `mimetypes` (+ `text/html; charset=utf-8` for
  `.html`/`.htm`); unknown → `application/octet-stream`.
- No `Access-Control-Allow-Origin` on either origin by default.

### 5.6 Residual risks (explicit)

- COOP/COEP/CORP/`Origin-Agent-Cluster` are hardening hints, not the
  boundary. The boundary is: distinct origins + Host enforcement +
  Origin-checked state-changing endpoints + `__Host-` cookies.
- Parent-domain cookies from unrelated sibling apps: manure never sets
  a `Domain=` cookie and never trusts non-`__Host-` cookies, but it
  cannot stop another app on the shared parent from setting
  `Domain=artifacts.7mind.io` cookies, nor stop uploaded JS from
  reading/writing NON-`HttpOnly` parent-domain cookies (including ones
  scoped as high as `7mind.io`) — that is inherent to sharing a parent
  domain and is NOT fixed by distinct subdomains alone. State-changing
  dashboard/content endpoints therefore require `Origin` checks (§4,
  §5.7) in addition to cookies. Hosts running unrelated apps on the
  parent domain MUST deploy content on a SEPARATE registrable domain;
  the default `<id>.artifacts.7mind.io` is same-site-isolated but not
  separate-site. Tests assert no `Domain` attribute on any manure
  cookie; the separate-domain recommendation is documented, not assumed.
- An artifact's script cannot install a service worker. A content
  response carries no `script-src`, so a script of an artifact may ask
  the browser to register one; the browser then asks for the worker's
  script with the header field `Service-Worker`, the service refuses
  every request that carries it (§7.3), and a registration whose script
  is refused fails: on an artifact's host and under the path-mode mount.
- A service worker that a browser already holds stays. One that was
  installed for an artifact's address under a version of the service
  without the refusal is kept by that browser until its data for the
  site is cleared; the refusal fails the worker's updates and removes
  nothing. On an artifact's own host such a worker sees the navigations
  to that origin, among them the dashboard's form `POST /__manure/grant`
  with the one-time value, each time that browser opens the artifact.
  Its author can redeem the value outside the browser within
  `one_time_grant_ttl_s` (a client that is no browser writes any
  `Origin`) and hold the grant for `grant_ttl_s` while the viewer's
  credential is live. This gives the reading and, where the artifact is
  editable, the writing of that one artifact as that viewer. It does
  not reach another artifact, the session or the API, and once the
  artifact is deleted nothing is left to capture: no grant is made or
  redeemed for an artifact that is gone. In path mode such a worker
  answers at the addresses under its `/view/<hex32>/` on the API origin,
  with the session at hand as every script there has it (§0.1),
  whatever became of the artifact and of its author's account, and
  still does after a move to subdomain mode (§7.3.2). What an operator
  can do: have the site's data cleared in the browsers concerned; and a
  deployment that cannot vouch for what was uploaded in path mode moves
  the dashboard and the API, when it leaves that mode, to a host name
  that never served artifacts.
- The refusal of service workers rests on the browser's header. The
  Service Workers specification requires the field on every request for
  a worker's script; only Chromium was observed to send it. A browser
  that does not send it is not protected, nor is a deployment whose
  edge removes it (§5.8). It rests as well on content responses staying
  `no-store` (§5.5).
- Opening needs no click. A signed-in browser that is sent to an
  internal artifact's address, or to the dashboard's open address or
  Open link, obtains the grant and shows the artifact (§7.3.2). Any site
  can send a browser there; it cannot read what opens. The artifact's
  own script then runs with a grant bound to the viewer: in an editable
  artifact its edits carry the viewer's user id. Since §7.3.2 this also
  completes across a provider sign-in: a signed-out person who follows a
  link and signs in at the provider lands on the artifact with no
  further click, where a page can imitate a sign-in. Before §7.3.2 only
  a password sign-in completed so.

### 5.7 Host and Origin checks

- Every request validates `Host`: equals the API host or
  `<hex32>.<content_suffix>` (port ignored for loopback/ephemeral).
  Else 404/400 `bad-host`, no cookies set/read.
- Cookie-authenticated state changes (dashboard `/api/*` mutations,
  content `/__manure/*` POSTs) require `Origin` exactly equal to the
  owning origin (`api_origin` for dashboard mutations and
  `/__manure/grant`; own content origin for `/__manure/unlock|logout`).
  Missing/mismatched → `forbidden` (CSRF); `Origin: null` is never an
  exact match and is always rejected (the §5.5 `strict-origin` serving
  rule exists so first-party auth forms never emit it).
  `POST /api/v1/login` always
  requires exact `api_origin` (§4). Bearer-authed non-login API calls
  allow absent `Origin` but reject a mismatched one.
- TLS by default: `loopback_dev=false` requires `api_origin` starting `https:` and
  `Secure` cookies; acceptance of a request as secure is defined ONLY by
  §5.8. `loopback_dev=true` permits `http:` only for loopback hosts and
  uses dev cookie names. Fully functional default local HTTP mode uses
  `127.0.0.1` / `*.localhost` with Host dispatch; no extra hosts edits
  or network needed (§11).

#### Explicit private-overlay HTTP endpoints

`allow_insecure_http=true` permits HTTP canonical origins and HTTP aliases, not
implicit downgrade of HTTPS endpoints. The operator must restrict access to an
encrypted private overlay; the server does not verify overlay membership.
`allowed_api_origins` is initially path-mode only, requires distinct hostnames
(no same-host scheme/port aliases), and never enables CORS. Origin values must
be bare HTTP(S) origins (optional terminal `/`); explicit ports must be valid.
With HTTP opt-in or aliases configured, authority matching is exact: omitted
ports denote the configured scheme's default port, not an arbitrary backend port.

Request origin is selected exclusively from configured origins by Host/port,
never from Origin or forwarded headers. In this mode references to `api_origin`
in login/mutation/bearer/grant Origin guards mean the matched endpoint origin
(without a trailing slash). All exact Origin checks remain; an HTTPS alias does
not authorize mutations at HTTP or vice versa. HTTP ignores X-Forwarded-Proto;
HTTPS retains §5.8 even when HTTP is also enabled. Path content/grant URLs in API
responses use the matched endpoint, while `RunningServer.content_url()` and
`effective_api_origin` remain canonical. HTTP cookies are host-only, HttpOnly,
non-Secure `manure-http` (SameSite=Strict) and `mgrant-http-<id>` (SameSite=Lax,
path `/view/<id>/`); HTTP subdomain mode uses `mgrant-http`. HTTPS cookie names,
Secure attributes, expiry, revocation and artifact scoping remain unchanged.
Loopback development retains its separate existing rules/names.

The Python client independently requires `allow_insecure_http=True` (default
false), including content URL fetch and redirect targets. CLI uses the global
`--allow-insecure-http` flag or `MANURE_ALLOW_INSECURE_HTTP=1`; stdio MCP uses the
same environment variable. Unset/empty/`0` means false; all other values fail
closed. No URL alone opts in. Redirect and credential-forwarding rules remain.

### 5.8 Edge trust boundary (production)

- The backend is a plain-HTTP `ThreadingHTTPServer`. In production it
  MUST sit behind a TLS-terminating reverse proxy on a trusted network
  peer (loopback by default). Rule: a request counts as secure IFF its
  socket peer ∈ `trusted_proxies` AND `X-Forwarded-Proto: https`
  (exact, single value). Direct-plaintext requests (peer ∉ trusted, or
  header absent/≠https) targeting an HTTPS endpoint with `loopback_dev=false` → 403 `tls-required`
  (no redirect; the edge owns redirects/HSTS).
- `X-Forwarded-Host` (and any `Forwarded:` header) is ALWAYS ignored;
  authority comes only from the request `Host`. Client-IP headers other
  than `X-Forwarded-For` are ignored for all auth/throttle decisions.
  `X-Forwarded-For` decides only who the client is for the account
  plane's per-client windows (the password sign-in window,
  `login_rate_per_min_per_ip`, and the shared windows of the other
  unauthenticated account endpoints) and for the `clientAddress` of
  account events: when the socket peer ∈ `trusted_proxies`, the client
  is the right-most element of the last `X-Forwarded-For` field if that
  element is an IP literal; from any other peer the header is ignored and
  the client is the socket peer, as it is when the trusted proxy sends no
  usable element. A client is counted by its IPv4 address, or an IPv6
  address by its /64. The artifact unlock throttle keys on the artifact
  and that client (its bucket), so behind the proxy the clients of an
  artifact no longer share one attempt counter; a new key is still refused
  while the shared throttle table is full (§3, `rate_map_max_entries`).
  Authenticated throttling keys on the principal.
- The edge MUST set the address of its own client as the right-most
  element of `X-Forwarded-For` (nginx: `proxy_set_header X-Forwarded-For
  $remote_addr`, or `$proxy_add_x_forwarded_for` to append), and its own
  address MUST be in `trusted_proxies`. Without the header all clients
  of that proxy share its bucket: stricter, and one client can then
  refuse the others' sign-ins. With more than one proxy in front, the
  right-most element is the previous hop: the hop next to Manure must
  receive the client's address from a hop it trusts and put it as the
  right-most element, or all clients of the outer hop share one bucket.
  An address taken from a header that a caller controls is the caller's
  choice of bucket. No client may be able to connect to Manure from an
  address listed in `trusted_proxies` (with loopback trusted, the
  backend port must not be reachable by untrusted local users).
- The edge MUST forward the original Host intact, including any explicit port (`proxy_set_header Host $http_host`, or an identity-preserving map of it — never normalized `$host`, which drops the port; `or equivalent` means port-preserving only) and MUST NOT add `Access-Control-Allow-Origin`. These are
  asserted by N2 with hostile-header cases: spoofed `X-Forwarded-Proto`
  from an untrusted peer still yields `tls-required`; spoofed
  `X-Forwarded-Host` never routes.
- The edge MUST forward the request header `Service-Worker` unchanged:
  the refusal of a service worker's script (§7.3) is decided on it.

## 6. Data model and storage

- Artifact: `{id (hex32), name, kind: file|dir, visibility:
  internal|external|public, created_by_user, created_by_token,
  created_at, expires_at|null, state: uploading|publishing|ready,
  total_bytes, file_count, external_password_hash|null, content_url}`.
  `created_by_token` is a label (rotation-safe ownership keys on
  `created_by_user`, §6.5). Timestamps RFC3339 UTC (`...Z`).
- Manifest (per artifact, immutable after init): ordered list of
  `{path, kind: file|dir, size (files only), sha256 (files only,
  lowercase hex)}`. Empty directories ARE retained as `kind: dir`
  entries (no size/sha); upload MUST include them and fetch MUST
  recreate them. `kind: dir` with zero entries = empty root site.
  Topology validation at init (all `invalid-manifest`/`invalid-path`):
  per-entry path rules (§5.3); no duplicate normalized paths; no FILE
  path that is a strict prefix-parent of another entry (file/descendant
  conflict, either direction incl. file-vs-dir same path); `kind: file`
  artifacts contain exactly 1 file entry and 0 dir entries; `kind: dir`
  contains 0..N entries.
- `total_bytes` = sum of file sizes (dirs excluded). Init validation:
  per-file ≤ `max_file_bytes`, total ≤ `max_artifact_bytes`, entries ≤
  `max_files_per_artifact`, TTL within bounds (§12), visibility valid.
  Quota is enforced by ATOMIC RESERVATION: init runs one `BEGIN
  IMMEDIATE` transaction that sums live `reserved_bytes`, rejects with
  `quota-exceeded` if `sum + total_bytes > storage_quota_bytes`
  (concurrent inits serialize; exactly the fitting subset succeeds),
  else inserts the artifact row with `reserved_bytes = total_bytes`.
  Session-count caps (`max_sessions_per_user/global`) are checked in the
  same transaction (`session-limit`). Manifests are immutable, so a
  reservation never grows. Delete/expire/sweep removes the row and frees
  the reservation. Disk-full mid-chunk → chunk PUT fails 503
  `unavailable`; the session stays resumable; no partial commit (ack
  only after DB commit, §8).

### 6.1 On-disk layout (metadata NEVER in the served tree)

```
data_dir/
  manure.db                      # sqlite, journal_mode=WAL, synchronous=FULL
  staging/<hex32>/tree/...       # user payload being assembled
  staging/<hex32>.json           # private session record (manifest copy, owner, activity)
  live/<hex32>/...               # published user bytes ONLY
```

Publish renames `staging/<id>/tree` → `live/<id>` (same filesystem);
the sidecar is deleted only after the `ready` commit (§6.3).

### 6.2 Durable chunk receipt ordering

Per chunk PUT: (1) write bytes at `offset` (`os.pwrite` semantics),
(2) `fsync` file + containing dir, (3) insert/update `receipts` row
`(artifact_id, path, offset, length, sha256)` in one transaction,
(4) advance `last_activity_at`, COMMIT, (5) ONLY THEN respond 200.
Receipt rows without matching bytes (crash between 2–3) and bytes
without rows (crash between 1–2) are both treated as MISSING at startup:
startup truncates each staging file to the max receipted end and drops
receipts not fully covered by bytes. Progress is acknowledged exactly
when durable.

### 6.3 Publish ordering and crash windows

Publish (owner-only): (P1) verify every per-file SHA-256 read-only;
(P2) `BEGIN IMMEDIATE`, assert state `uploading`, set `publishing`,
COMMIT (durable); (P3) fsync staging tree; (P4) `os.rename(
staging/<id>/tree → live/<id>)`; fsync `live/` + `data_dir`; (P5)
`BEGIN IMMEDIATE`, set `ready`, delete receipts, COMMIT; (P6) remove
`staging/<id>.json` + empty dir (idempotent; safe to repeat).
`rename` is NOT inside the DB transaction (they cannot be atomic);
instead startup reconciliation (runs before serving, single process
claim via sqlite lock) maps every crash window to exactly one outcome:

| Window | Observable state | Recovery |
|---|---|---|
| before P2 commit | `uploading`, tree partial/complete | resumable (§6.2 reconcile) |
| `publishing`, staging tree complete, `live/<id>` absent | interrupted publish | redo from P4 → `ready` |
| `publishing`, `live/<id>` present (complete per manifest sizes) | rename done, P5 lost | COMMIT `ready`, cleanup staging remnants |
| `publishing`, NEITHER tree complete/present | P2 committed, payload lost/unfinished | back to `uploading` + reconcile (resumable, never served) |
| `ready` + stray `staging/<id>*` remnants | P5 committed, P6 lost | delete remnants, stay `ready` |
| `live/<id>` with NO artifact row | operator/tamper case | delete tree, log (never served) |

Publish POST is idempotent: `ready` → 200 same `content_url`;
`publishing` → 409 `state-conflict` (client retries with backoff).
Partial trees are NEVER served: content/API byte routes require
`ready` + `live/<id>` present.

### 6.4 TTL

`expires_at` set at init (`expires_in_s`) and patchable
  (shorten/extend/clear within `max_ttl_s`; PATCH `expires_in_s: null`
  clears). Expiry is authorization-immediate: after `expires_at` every
  read/grant/unlock fails (`expired`: 410 for authenticated API reads,
  404 on content and for anonymous) even before the sweeper runs. The
  sweeper (every `sweep_interval_s`) physically deletes expired
  artifacts, idle `uploading` sessions (`now - last_activity_at >
  `incomplete_session_ttl_s`), orphan staging/sidecars, and expired
  grants. `last_activity_at` advances ONLY on: init, successful chunk
  PUT commit, completed publish request, PATCH. Reads/status never
  advance it.
### 6.5 Incomplete-session ownership (explicit decision)

The creating
  `user_id` owns mutation of an `uploading`/`publishing` artifact
  (chunk PUTs, publish, PATCH while not `ready`). Other user_ids get
  `session-not-owned` (403). Rationale: prevents concurrent
  interference while surviving token rotation within one identity.
  Reads (`info`, `upload-status`, `files` manifest), `grants` (when
  eligible), `rotate`, and `delete` (abort) are allowed to ANY
  authenticated user, consistent with "every user sees/deletes all
  artifacts" and letting anyone GC a stuck session. Rotation is
  explicitly NOT ownership-gated (§4).

### 6.6 Server-side containment (no-follow, normative)

Client-side symlink rules (§§8–9) are not the boundary. The server
MUST NOT create or follow symlinks anywhere under `data_dir`: chunk
writes, publish rename (§6.3), content/API byte serving (§7), startup
reconciliation (§§6.2–6.3), sweeps, deletes, and grant/cookie handling
resolve every payload path strictly inside `staging/<id>/tree` or
`live/<id>` and refuse any path with a symlink component or resolving
outside its artifact tree (writes: 400 `invalid-path`; reads: 404
`not-found`; recovery: treated as MISSING). Metadata (`manure.db`,
`staging/*.json` sidecars, receipt rows) is never addressable through
a served path (§6.1). Cleanup removes without traversing: unlink
files/symlinks themselves, never follow them. (Documentation
requirement; no runtime is implemented by this task.)

## 7. REST API v1 (API origin prefix `/api/v1` + content-host controls)

JSON bodies (cap `max_request_body_bytes`); errors
`{error: {code, message}}` with stable codes, no secrets/hashes beyond
the request, no grant values. Auth per §4. Timestamps RFC3339 UTC.

### 7.1 Schemas (exact; `...` never appears on the wire)

`ArtifactSummary`:
```json
{"artifact_id":"a3f9c1d2e4b5476890abcdef12345678","name":"site",
 "kind":"dir","visibility":"internal","state":"ready",
 "created_by_user":"w-agent","created_at":"2026-10-08T12:34:56Z",
 "expires_at":null,"total_bytes":1048576,"file_count":3,
 "content_url":"https://a3f9c1d2e4b5476890abcdef12345678.artifacts.7mind.io"}
```
`GET .../files` → `{"artifact_id":"...","state":"ready",
"files":[{"path":"index.html","kind":"file","size":1234,
"sha256":"e3b0..."},{"path":"assets","kind":"dir"}]}` — dir entries
carry ONLY `path`+`kind`. This is the ONLY listing carrying hashes.
`GET .../upload-status` → `{"artifact_id":"...","state":"uploading",
"chunk_bytes":1048576,"files":[{"path":"big.bin","size":5000000,
"received_bytes":3145728,"received_ranges":[[0,2097152],[2097152,3145728]]}]}`.
Ranges are `[start_inclusive, end_exclusive]`, sorted, non-overlapping.
`PUT .../chunks` → `{"path":"big.bin","offset":2097152,"length":1048576,
"received_bytes":3145728}` (per-file scope).
Paginated `GET /api/v1/artifacts` → `{"artifacts":[<summary>...],
"next_cursor":"opaque" | null}`. `limit` default 50 clamped to
`1..max_list_limit`; `cursor` opaque; absent/empty = start; invalid →
400 `bad-envelope`; `next_cursor: null` ⇔ exhausted. Optional filters:
`include_expired` (default false), `visibility` (`internal` / `external` /
`public`), and `state` (`uploading` / `publishing` / `ready`).

Catalogue mode is selected by the presence of any of `q`, `sort_by`, or
`direction` (including `q=`). `q` is a literal Unicode case-insensitive
substring of name OR artifact ID, using Python Unicode casefold, not a
wildcard or regular expression; `%` and `_` are literal. Empty/omitted
`q` matches all; no normalization, whitespace trimming, truncation, or
additional search-length cap beyond the HTTP request-line bound. `sort_by` is one of `name`, `created_at`,
`expires_at`, `total_bytes`, `file_count`, `visibility`, `state`, `kind`,
`created_by_user` (default `created_at`); `direction` is `asc` or `desc`
(default `desc`). Dates sort by stored numeric timestamps, counts by
integer value, text by SQLite binary order (not casefolded or locale
collation). Artifact ID breaks ties in the requested direction.
`expires_at: null` (never) sorts last in BOTH directions. Browser calls
always specify sort and direction; initial order is `created_at desc`.
Filtering and ordering cover the full dataset in SQLite with keyset
pagination and `LIMIT limit+1`, never OFFSET or Python catalogue sorting.

Catalogue cursors carry a typed last sort value and ID, and bind the
effective search, filters, sort, direction, and clamped limit. Changing
any effective option requires restarting without a cursor (casefold-
equivalent searches are the same option). Cursors are opaque, unsigned
pagination positions, not credentials or snapshots. Removing or moving
the boundary row does not require a lookup of that row; concurrent
changes can still add, omit, or repeat changed rows relative to the
saved position. Expiry is evaluated at each request, not frozen in the
cursor. Invalid UTF-8 list query values, unknown sort/direction,
duplicate recognized catalogue-mode arguments, malformed or mismatched
cursors → 400 `bad-envelope`.

Legacy calls omitting ALL three new arguments retain `created_at ASC,
artifact_id ASC` and the existing base64url `(created_at, artifact_id)`
cursor format. Legacy cursors are accepted only in legacy mode;
catalogue cursors only in catalogue mode. Existing CLI, Python client,
and MCP list interfaces remain in legacy mode.

`expires_in_s`: int|null; present ⇒ `60 <= v <= max_ttl_s`, else 400
`invalid-ttl`; PATCH `null` clears (any authed user when ready, owner
when uploading).
`POST .../artifacts:init` request (JSON object; unknown top-level
fields → 400 `bad-envelope`):
`{"name"*: str (1..256 chars), "kind"*: "file"|"dir",
"visibility"*: "internal"|"external"|"public",
"expires_in_s"?: int|null (omitted ≡ null ≡ no expiry),
"files"*: [entries]}` (the artifact manifest). Each entry: `{"path"*: str (path rules
§5.3), "kind"*: "file"|"dir"}`; `kind: file` entries additionally
require `"size"*: int (`0 <= size <= max_file_bytes`) and
`"sha256"*: str (64 lowercase hex)`; `kind: dir` entries carry ONLY
`path`+`kind` (extra `size`/`sha256` → 400 `invalid-path`). Entry
topology validated per §6 (`invalid-manifest`/`invalid-path`).
`PATCH .../artifacts/<id>` request (JSON object): permitted fields
ONLY `{"name"?: str (1..256), "visibility"?:
"internal"|"external"|"public", "expires_in_s"?: int|null}`;
omitted fields are left unchanged, `expires_in_s: null` clears the
expiry. `kind`, `manifest`, `artifact_id`, or any other field present
→ 400 `bad-envelope` (manifests are immutable, §8).

### 7.2 API routes (summary of §0-table with state/permission rules)

- `POST /api/v1/login` — body `{token}` (JSON) or `token=...`
  (urlencoded form); exact-Origin required (§4). JSON success → 200
  flat `{user_id, type, token_id}` + session cookie; form success →
  303 to `/` + session cookie.
- `POST /api/v1/logout` — JSON → 200 `{"ok":true}` + cleared cookie;
  urlencoded form → 303 to `/` + cleared cookie;
  `GET /api/v1/whoami` → 200 `{user_id, type, token_id}`;
  `GET /api/v1/health` → 200 `{ok:true, version}` (unauthenticated).
- `GET /api/v1/artifacts?...` — any authed user; expired hidden unless
  `include_expired=true` (then shown with state, still unservable).
  Success → 200 paginated envelope (§7.1).
- `POST /api/v1/artifacts:init` — any authed user (within session caps);
  request per §7.1, manifest validated (§6). Success → 200
  `{artifact_id, chunk_bytes, content_url}` + `external_password`
  exactly once iff external.
- `GET /api/v1/artifacts/<id>` — any authed user (`ready` or
  `uploading`); expired → 410. Success → 200 `ArtifactSummary` (§7.1).
- `PATCH /api/v1/artifacts/<id>` — request per §7.1; owner-only while
  not `ready`, any authed user once `ready`. Success → 200
  `ArtifactSummary`. Switching TO external generates and returns
  `{external_password}` once (a generation event under §7.5);
  switching AWAY clears the hash and kills grants.
- `DELETE /api/v1/artifacts/<id>` — any authed user, any state (aborts
  uploads, frees reservation, kills grants). Success → 200 `{"ok":true}`.
- `POST /api/v1/artifacts/<id>/external-password:rotate` — any authed
  user, any state; artifact must be external else `invalid-visibility`.
  Success → 200 `{external_password}` (once);
  kills old password + grants.
- `GET /api/v1/artifacts/<id>/files` — manifest+hashes; internal: any
  authed; public: anon ok; external: authed ONLY (anonymous uses content
  `/__manure/manifest`). While `uploading`, hashes visible but byte
  reads below always 409.
- `GET /api/v1/artifacts/<id>/upload-status` — any authed user.
- `PUT /api/v1/artifacts/<id>/chunks?path=<urlenc>&offset=<n>` —
  owner-only, `uploading` only (`ready` → 409 `state-conflict`);
  `application/octet-stream`, header `X-Chunk-Sha256: <hex>`; alignment
  §8; unknown path → 404; hash/length mismatch → 400/409
  (`invalid-range` / `chunk-conflict`).
- `POST /api/v1/artifacts/<id>/publish` — owner-only; see §6.3
  idempotency. All-hashes-verified else 409 `hash-mismatch`.
  Success → 200 `{artifact_id, state, content_url}`.
- `GET /api/v1/artifacts/<id>/files/<p>/content` — internal: any
  authed; public: anon ok; external: authed ONLY; `uploading` bytes →
  409 `incomplete-upload` (never partial bytes). Served `attachment`.
  `Range: bytes=<s>-<e>` supported → 206 + `Content-Range`,
  unsatisfiable → 416, absent → 200. Always `Accept-Ranges: bytes`.
- `POST /api/v1/artifacts/<id>/grants` — any authed user; internal
  `ready` only (external/public → `invalid-visibility`); returns
  `{grant, expires_in_s}` one-time.

### 7.3 Content routes (`https://<id>.<suffix>`, or `/view/<id>` per §0.1)

Path handling (frozen): split the RAW path on `/` (percent-encoded
`%2F` never becomes a separator), single-pass percent-decode each
segment (UTF-8 strict; `+` stays literal `+`), then apply manifest
validation (§5.3): a `/` inside a decoded segment (reachable only via
percent-encoding such as `%2F`, since the split precedes decoding),
empty segments (except one trailing slash), `.`, `..`, NUL, invalid
UTF-8, reserved top segment → 400 `invalid-path`
(directory traversal incl. encoded `..` rejected here). File lookup
uses the decoded path against the manifest (exact match).

- `GET /` — `kind: file` → serve the single file; `kind: dir` →
  `<dir>/index.html` then `<dir>/index.htm`, otherwise a directory page listing
  only immediate manifest files/subdirectories, including empty directories.
  Names are HTML-escaped, links segment-encoded. Parent/nested navigation stays
  within the artifact; supported files link to the explicit viewer route when
  enabled, with original-file attachment links. A regular immediate child named `readme.md` (case-insensitive), if present
  and viewers enabled, renders below the listing using the bundled Markdown
  viewer and its existing safety rules. Prefer `README.md`, then `readme.md`,
  then lexicographic filename order for other case variants. Explicitly disabled viewers leave a
  usable listing with raw-file links, without a README preview.
  Auth: public anon; internal/external need grant cookie (external
  without → password form 200; internal without → 401
  `grant-required` in the API's envelope, except a document navigation
  in subdomain mode, which is redirected to the dashboard: §7.3.2).
- `GET /<p>` — exact file → serve inline; `<p>` a dir without trailing
  slash → 303 to `<p>/`; `<p>/` → index lookup as `/`. Else 404.
- `GET /__manure/password` — HTML form (external `ready` only; else
  404). Field `password`. Served from `unlock_shell_dir` or built-in.
- `POST /__manure/unlock` — body EITHER `application/json`
  `{"password":"..."}` (machine clients) OR
  `application/x-www-form-urlencoded` `password=...` (browsers, incl.
  the built-in form). Other content types → 415. Exact own-Origin
  required. Success: urlencoded → `303` to `/` + grant cookie; JSON →
  `200 {"ok":true}` + grant cookie. Failure → 401 `password-invalid`
  (same shape class as request: HTML form with error / JSON envelope).
  Rate-limited (§3). No URL secrets anywhere.
- `POST /__manure/grant` — body `{"grant":"..."}` (JSON) or
  `grant=...` (urlencoded, the dashboard handoff form). Exact
  `Origin == api_origin` required (exempt from the §9 target-Origin
  rule; unlock/logout use their own content origin). Single-use:
  unknown/expired/used → 403 `grant-invalid`/`grant-expired`. Success: urlencoded → `303` to
  `/` + grant cookie; JSON → `200 {"ok":true}` + cookie. 303 (never
  302: 303 deterministically converts to GET). The urlencoded form may
  carry a second field `next`, a path of the artifact: then the `303`
  is to `/__manure/continue<next>` (§7.3.2). A `next` that is no such
  path → 400 `invalid-path`, before the grant is used.
- `GET /__manure/continue/<p>` — where the form with `next` sends the
  browser (§7.3.2): `303` to `/<p>` for a request that may read the
  artifact; `401` with an HTML page and no redirect for an internal
  artifact without a grant that holds; any other refusal as every
  route answers it.
- `POST /__manure/logout` — own-Origin; clears grant cookie
  (urlencoded → 303 `/`; JSON → 200 `{"ok":true}`).
- `GET /__manure/manifest` — grant-cookie authorized manifest WITH
  hashes + empty-dir entries (same shape as API `files`); public anon
  ok; enables token-free external download (§9/R6).
- `GET /__manure/files/<p>/content` — grant-authorized byte serving
  INLINE with `Range`/206/416 semantics identical to the API route
  (same `<p>` decoding). Public anon ok.
- Unknown `/__manure/*`, all `/api/*` → 404 `not-found` JSON.
- Any request that has a header field named `Service-Worker`, whatever
  the field's value → 403 `forbidden`: on every host of the service (an
  artifact's host, the path-mode mount and the API origin alike), for
  every path and method. A browser puts the field on every request for
  the script of a service worker, so the service serves none and no
  page can install one (§5.6). The refusal follows the checks of host
  and transport (`bad-host`, `tls-required`) and precedes every route:
  no credential, artifact or body is read for it and no cookie is set.
  Under `/api/account/v1` on the API origin the failure has the account
  plane's shape.

### 7.3.1 Formatted file viewer amendment

The current Scala adapter's protocol routes are specified in
`docs/current-api.md`; this amendment adds browser presentation, not a new
Baboon API version. With `viewer_dir` enabled, standalone supported file roots
may return a trusted viewer for HTML navigation (`Accept: text/html`). Non-HTML
and range requests retain byte-serving behavior; responses vary on Accept.
Supported formats: Markdown, images including SVG, PDF, Mermaid and Graphviz;
text (source code, configuration, diffs, JSON, delimited tables, logs), audio,
video, and `.cast` terminal recordings (asciicast v2/v3); archives and every other
type except HTML get a viewer page that offers the download, and unlisted types
are shown as text when their content is UTF-8. HTML roots are always served as
the stored page.
Directory static-site paths are not replaced by viewers.

Inline content types (own URL and `/__manure/raw/<p>`): files of text types are
`text/plain; charset=utf-8` (script, style, JSON, SVG and HTML keep their own
types), audio and video files have their media types, `.cast` files use
`application/x-asciicast`, and unlisted types are `application/octet-stream`.
`X-Content-Type-Options: nosniff` applies to all of them. The viewer policy
admits same-origin media (`media-src 'self'`).

`/__manure/view/<p>` explicitly selects a supported manifest file viewer;
`/__manure/raw/<p>` serves original inline bytes; and
`/__manure/viewer/<asset-name>` serves only allowlisted packaged assets.
All require the same artifact authorization and expiry checks. Existing current
attachment routes remain attachments, with unchanged range semantics.

Viewer assets and renderers are bundled locally, never fetched from a CDN or
external rendering service. Untrusted markup and renderer output must not
execute scripts or automatically load off-origin resources. Preserve the
viewer's restrictive CSP through final middleware. Explicit `viewer_dir: null`
disables viewer presentation; it does not disable raw content. This amendment
does not change the low-security trust warning for shared-origin path mode.

#### Path-mode internal document continuation

Only GET navigations with `Sec-Fetch-Mode: navigate` and
`Sec-Fetch-Dest: document`, on ordinary content paths or explicit viewer paths,
may exchange a live human management cookie for a scoped content grant in path
mode. This is not management authorization for raw/download bytes or content
API calls; bearer credentials do not enable the exchange. External/password
entry and subdomain isolation retain their existing policies.

When Internal content authorization fails and management credentials are absent
(including a cross-site link withholding the Strict cookie), return trusted
inert HTML with a meta refresh to the canonical same-origin local path and a
nonsecret `manure-continue=1` query marker. Validate/segment-encode the target
before any effects; do not carry caller query data into the retry or handoff.
The page permits no scripts, subresources, forms, framing or base changes.
This retry also covers stale/revoked content cookies. A marker of any value
is only a loop bound, never authority: without a session it yields 401 HTML
with a dashboard sign-in/artifact-detail link and no refresh or new grant.
Explicit invalid/ambiguous credentials and hostile/null Origin remain denied.
Raw/API 401s, unknown artifact 404s and content-grant revocation stay intact.

### 7.3.2 Content links: an internal artifact's own address, and addresses of path hosting

**Subdomain mode only.** Path mode keeps its own continuation above and
answers every request as before.

*The open address.* `<api_origin>/?open=<hex32>&next=<path>` is the
dashboard page with a query. `next` is a path inside the artifact in
canonical form (the segments percent-encoded as §7.3 decodes them, a
final `/` kept, the prefix `/__manure/view` kept, no mount), encoded as
a query value. The server answers the address as it answers `/` and
reads neither the query nor a session for it; only the page's script
reads the query. Its path and query are at most 2048 characters.

*An artifact's host.* A `GET` with `Sec-Fetch-Mode: navigate` and
`Sec-Fetch-Dest: document`, to a content path or an explicit viewer
path of an internal `ready` artifact, without a grant that holds, is
answered `303` to the open address of its path. No credential is read
for it (a session cookie or a bearer changes nothing), nothing is
stored, and no `Set-Cookie` is sent. The path is validated before the
artifact is looked up (`invalid-path` as before). Every other request
is answered as before: a request without the two headers, a frame, a
subresource, another method, the reserved routes and `/api/*`, a public
or external artifact, an unknown, expired or unready id (404), a
refusal after the request's first authorisation, and a path whose open
address would pass 2048 characters (`401 grant-required`). A server
without a dashboard (`dashboard_dir: null`) sends no browser there.

*The dashboard.* With a session, the page takes the query out of its
address, shows the artifact's page and hands off as its Open link does:
`CreateGrant`, then the form to `<content_url>/__manure/grant`, with
`next`. Without a session it shows its sign-in and leaves the address,
which is the return path of a provider sign-in (at most 512 characters;
with a longer one the person returns to `/` and opens the link again).
An open address is exactly one `open` that is an id and one `next` that
starts with `/`; any other query with an `open` is refused visibly and
nothing is requested for it. For an artifact that is no longer internal
the page navigates to `<content_url><next>` without a query or
fragment, and to no other origin. The Open link itself is unchanged and
sends no `next`.

*The continuation route.* The form's answer leads to
`GET /__manure/continue<next>` and nowhere else. That route answers
`303` to `<next>` when the request may read the artifact, and for an
internal artifact without a grant that holds a `401` HTML page with one
link to `<next>`, no redirect, no refresh, no script and no cookie
(`default-src 'none'`). So a browser that does not keep the grant
cookie ends there after one grant; nothing repeats without a click.
Under a path-mode mount both addresses carry the mount once.

The grant is unchanged: single-use, bound to the artifact and the
credential, `one_time_grant_ttl_s`, redeemed only with the API origin
as `Origin`, a host-only `HttpOnly` `SameSite=Lax` cookie. No secret is
in an address; only the path is carried, never the query or fragment
of the address that was asked for.

*Addresses of path hosting.* On the API origin `GET /view/<hex32>`,
`/view/<hex32>/` and `/view/<hex32>/<rest>[?<query>]` are answered
`308` to `<content_url><rest>[?<query>]`: the content address for the
origin the request came on, then `/` or the rest of the raw path, then
the raw query, each as it came. The answer is the same for every id and
credential: no artifact is looked up, no credential is read, no cookie
is set, and it is `no-store`. The artifact's host judges the rest. Every
other method and every other path is answered as before (404).

A request that carries the header field `Service-Worker` is refused
here as everywhere (§7.3), before the redirect. A browser that holds a
service worker from path hosting, installed for an artifact's
`/view/<hex32>/`, asks that worker before the server about every
navigation to an address under it. What the worker answers itself is a
page of the API origin, with the session at hand, and the server is not
asked: neither the redirect nor a refusal reaches that browser there.
This lasts until that browser's data for the API origin is cleared
(§5.6).

### 7.4 Error codes (stable codes)

Error codes (stable; HTTP in parentheses): `bad-envelope` (400),
`invalid-path` (400), `invalid-manifest` (400), `invalid-range`
(400), `invalid-ttl` (400), `invalid-visibility` (400), `bad-host`
(400), `ambiguous-credentials` (400), `unauthorized` (401),
`password-required`/`password-invalid` (401), `grant-required` (401),
`grant-invalid`/`grant-expired` (403), `session-not-owned` (403),
`forbidden` = CSRF/origin, or a request that carries `Service-Worker`
(§7.3) (403), `tls-required` (403),
`not-found` (404), `dashboard-disabled` (404), `chunk-conflict`
(409), `state-conflict` (409), `hash-mismatch` (409),
`incomplete-upload` (409), `expired` (410 authed / 404 anon+content),
`too-large`/`quota-exceeded` (413), `session-limit` (429),
`rate-limited` (429), `unavailable` (503). 429/503 carry
`Retry-After`. No password/hash/token/grant values in faults or logs
(allowlisted logging: route label, request id, timing, status,
principal/token LABELS, artifact id, byte counts only).

### 7.5 Password/hash non-leak rule (normative)

Password PLAINTEXT appears ONLY in generating responses (init-with-external,
rotate, patch-to-external), the explicit authenticated `GetExternalPassword`
response and the unlock POST body. It NEVER appears in listings, info,
manifest, publish, search, payload sidecars, errors or logs. The recoverable
server-side table is secret-bearing; artifact metadata remains secret-free.
Retrieval returns null for historical hash-only passwords, which require an
explicit rotation before retrieval is possible. File-content hashes appear in
authorized manifests; external password hashes remain server-side. Tests assert
these boundaries.

## 8. Upload protocol (mandatory chunked, bounded, resumable)

Manifests are IMMUTABLE after init (quota reservation soundness, §6).

1. `init` with full manifest (`files` array, §7.1; including empty-dir entries, §6). Server
   returns `artifact_id`, authoritative `chunk_bytes`, `content_url`
   (+ one-time `external_password` iff external).
2. Client splits each file on deterministic `chunk_bytes` boundaries
   (all chunks except each file's tail MUST be exactly `chunk_bytes`;
   any chunk body > `chunk_bytes` → 413; misaligned → `invalid-range`).
   Chunk `PUT` carries raw bytes with `?path=&offset=` and
   `X-Chunk-Sha256`. Server verifies length/hash, persists per §6.2,
   appends idempotently: identical `(offset, bytes, sha)` re-PUT → 200
   no-op; same offset different bytes → 409 `chunk-conflict`.
3. Disconnects/restarts resume via `upload-status` (received ranges per
   file persisted in sqlite + staging bytes on disk). CLI/MCP MUST
   implement resume (skip received ranges), never restart from zero
   when status shows progress. 200 is sent ONLY after the receipt
   commit (§6.2), so unacked chunks are always safe to resend.
4. `publish` when every file is complete. Server re-verifies every
   per-file SHA-256 against the manifest, then follows §6.3. Hash
   mismatch → 409 `hash-mismatch`, stays `uploading`.
5. Fetch (`files`/`manifest` + per-file `content` GETs with `Range`)
   streams, writes temp + rename per file, verifies SHA-256, recreates
   empty dirs, never creates/follows symlinks, caps total bytes against
   quota/bounds before writing.

## 9. CLI (frozen)

Commands: `list [--limit N] [--cursor C] [--include-expired]
[--visibility V] [--state S] [--json]`, `info <id> [--json]`,
`upload <path> [--name N] --access internal|external|public
[--expires-in 3600|30m|7d|...] [--resume ID] [--fresh] [--json]`,
`fetch <id-or-url> <dest> [--password P] [--password-file F] [--json]`,
`delete <id> [--json]`, `rotate-password <id> [--json]`, `whoami [--json]`;
global `--cache-dir D` (overrides `MANURE_CACHE_DIR` over HM default).

CLI presentation amendment: human-readable text is the default for all commands,
including redirected/piped stdout. `list` renders a compact table and explicit
empty/pagination states; other commands render labeled details or receipts.
Untrusted text escapes terminal controls; full IDs, URLs and passwords are not
abbreviated. Every command accepts `--json` both globally and after the command,
with unchanged JSON success shapes. This is explicit selection, not automatic
TTY detection. Errors remain sanitized text on stderr with empty stdout and
unchanged exit codes in either mode (0 success, 2 usage/validation, 1 other
failure). The upload fields below describe JSON; text carries the same receipt
information with human labels, `never` for no expiry and an explicit unavailable
password/resume note instead of literal null.

CLI ergonomics amendment: `--color auto|always|never` is global and accepted
before or after every command, as are `--cache-dir` and `--allow-insecure-http`.
`auto` styles only human output on the particular terminal stream; nonempty
`NO_COLOR` or `TERM=dumb` disables it. Explicit `always`/`never` overrides those
environment controls. `--json` disables all ANSI, including help and errors,
without changing JSON payloads, integer precision or provenance. Help and usage
errors follow the same stream-specific policy independently of Python's argparse
version. Parser diagnostics never reflect arbitrary argv values or raw terminal
controls. Structural usage validation precedes credential-file reads; `--access`
remains required on every upload, including explicit and cached resume. This does
not infer access from cache or change source/cache/server matching. Long option
names must be spelled in full; implicit argparse abbreviations are not accepted.

CLI search amendment: `manure search QUERY [--limit N] [--cursor C] [--json]`
uses the existing shared dashboard/MCP expression grammar and management API.
Without `mode:`, search text selects hybrid when GetCapabilities offers it,
else lexical, and a defaulted hybrid answered `search-unavailable` is re-run
once lexically; each substitution prints a notice with the reason on stderr
(docs/query.md "Mode selection"). No text, a catalogue-only field or `--cursor`
selects the catalogue. Catalogue results preserve catalogue JSON; retrieval
results preserve SearchPage JSON (including `pending`), evidence, pinned
source/index provenance, count scope and ranking limit; human output names the
effective mode. Search indexes metadata/manifest paths, not file contents.
Cursors are catalogue-only and bind the same expression/options; invalid
expressions or retrieval cursors exit 2 without a search request. An explicit
unavailable retrieval mode fails explicitly, without any fallback.

`upload` of a directory walks regular files + empty dirs (never
symlinks), posts the manifest, streams chunk-resumable PUTs, publishes,
prints `{artifact_id, content_url, access, expires_at}` with `--json` and — ONLY for
the generating call with `--access external` — `{external_password}`
once (resumed uploads that did not generate it print
`{external_password: null, password_note: "rotate-password to re-issue"}`).

Restart resumption (frozen): after EVERY successful init the CLI writes
`<cache_dir>/uploads/<artifact_id>.json` =
`{artifact_id, api_base, local_path, manifest_sha256, access}` — NEVER
bearer secrets, NEVER external passwords. Plain `upload <path>`
auto-resumes when exactly one cache record matches `(api_base,
local_path, manifest_sha256)`; `--resume ID` selects explicitly;
`--fresh` ignores cache and inits anew. Manifest mismatch on a selected
record → `source-changed` (exit 2), no clobber. Two processes racing
one record are safe (chunk idempotency; publish idempotent). Lost
external password across restart → resume prints null + note (above);
`rotate-password` re-issues.

Token-free external fetch: `fetch` against a content URL uses the §7.3
flow (unlock POST with `--password[-file]`, in-memory grant cookie,
`/__manure/manifest`, ranged `/__manure/files/...` streaming). No
registered token needed; no secrets in URLs.

Env precedence: for each SECRET pair (`MANURE_URL`/`MANURE_URL_FILE`,
`MANURE_TOKEN`/`MANURE_TOKEN_FILE`,
`MANURE_EXTERNAL_PASSWORD`/`MANURE_EXTERNAL_PASSWORD_FILE`): both
direct and file non-empty → stderr `ambiguous-credentials` + exit 2,
no network. Direct values are used exactly as given (no terminator
stripping, no surrounding trim); empty = unset. Token/password files
(`MANURE_TOKEN_FILE`, `MANURE_EXTERNAL_PASSWORD_FILE`) follow the §0
codec: at most one final LF is accepted and removed, and the remainder
MUST be the exact 43-char canonical form (CR, NUL, non-ASCII,
multiline, extra LF, or surrounding whitespace → rejected: stderr +
exit 2, no network). URL files hold one URL: strip one trailing LF
then surrounding whitespace; empty = unset (http only for loopback
hosts, else reject).
Credential isolation (normative for `ManureClient`/CLI/MCP): bearer and
dashboard-session values are sent ONLY to the configured API origin;
grant cookies ONLY to their exact content host (jar keyed by exact
host, never parent/sibling); machine clients send `Origin: <target
content origin>` on content POSTs — EXCEPT `/__manure/grant`, which
sends `Origin: <api_origin>` (§7.3) — and no `Origin` on content GETs;
redirects are followed at most 3× same-origin-with-credentials, and
credentials are ALWAYS dropped on cross-origin redirect. `fetch` of
public artifacts works without any token; other authed commands fail
`missing-credentials` (exit 2) before network.

Client connection amendment (normative for `ManureClient`/CLI/MCP; no wire
or server change): a client keeps HTTP/1.1 connections only inside an
explicit keep-alive scope and only per origin (scheme, host, port); a
connection never carries a request for another origin, and every rule
above applies to each request whatever connection it travels on. A
request whose kept connection ended before any byte of its response was
read is sent once more, on a new connection, only when a second copy is
harmless: `GET`, the chunk `PUT` (§8), the commands and the content
manifest read that have no effect, and publish (§6.3). No other request
is ever sent twice, and none after a timeout or a partly read response.
Scopes, limits and the measured server behaviour: README “Connections”.

## 10. MCP stdio (real JSON-RPC 2.0 + MCP, stdlib-only)

`python -m manure.mcp` speaks MCP over stdio exactly like the official
SDK servers (interop test, F10): newline-delimited JSON-RPC 2.0 objects
(UTF-8, one object per `\n`) on stdin/stdout; NO `Content-Length`
framing; stdout carries ONLY protocol messages — all logs/diagnostics
go to stderr (stdout-purity test).

- Version: `2025-11-25` (frozen set `{"2025-11-25"}`). `initialize`
  with a supported version → echoed; anything else → server answers
  `2025-11-25` as the offer and proceeds only after the client's
  `notifications/initialized` (client MAY disconnect instead).
- Lifecycle: `initialize` → `notifications/initialized` → `ping` ↔
  pong, `tools/list` → `{tools: [{name, description, inputSchema}]}`,
  `tools/call {name, arguments}` → `{content: [{type: "text", text:
  "<json result>"}]}` or `isError: true` with manure-code text for
  domain faults; malformed frames → JSON-RPC errors (`-32700`,
  `-32600`, `-32601`, `-32602`, `-32603`). No server→client
  notifications; no roots/sampling; no progress tokens.
- Normative reference: the Model Context Protocol specification,
  protocol version `2025-11-25` (JSON-RPC 2.0 over stdio as framed
  above). `initialize` request: `{protocolVersion, capabilities,
  clientInfo}`; result: `{protocolVersion: "2025-11-25",
  capabilities: {tools: {}}, serverInfo: {name: "manure", version:
  <__version__>}}` (negotiation per the version rule above).
- Tools (frozen names; every `inputSchema` is a JSON Schema object with
  `"type": "object"` and `"additionalProperties": false`):
  `whoami` `{}` (no properties); `list_artifacts` `{limit?: integer,
  cursor?: string, include_expired?: boolean}`; `get_artifact` /
  `get_manifest` `{artifact_id*: string}`; `upload_artifact`
  `{local_path*: string, access*: "internal"|"external"|"public",
  expires_in_s?: integer|null, name?: string}`; `fetch_artifact`
  `{artifact_id*: string, dest_dir*: string, password?:
  string|null}`; `delete_artifact` / `rotate_external_password`
  `{artifact_id*: string}`. `annotations`:
  read-only+idempotent for whoami/list/get/manifest; open-world
  (destructive/hint) for upload/fetch/delete/rotate. Uploads/fetches
  chunk-resume like the CLI (MCP wraps the same client code, no
  shell-outs). Auth from process env (§3.2 precedence; never argv);
  passwords live in `arguments` memory only.
- The skill at `manure/skill/SKILL.md` (client-agent owned) documents
  bearer setup, visibility choice, TTL syntax, resume behavior, and the
  external-password-once rule; it MUST NOT embed credentials.

## 11. Test fixtures, browser harness, asset resolution (frozen)

- Standalone server fixture (integration + browser tests alike):

  ```python
  from manure.server import create_server, ServerConfig
  config = ServerConfig(data_dir=str(tmp_path), api_origin=...,
                        content_suffix=..., loopback_dev=True, users=[...])
  server = create_server(config)          # ephemeral port when port=0
  try:
      api = server.api_url                # e.g. http://127.0.0.1:PORT
      origin = server.effective_api_origin # configured api_origin with the BOUND port substituted
      content = server.content_url(artifact_id)  # uses content_suffix + bound port + loopback scheme
      ...
  finally:
      server.close()
  # or: with create_server(config) as server: ...
  ```

  Test clients MUST build Host/Origin expectations from
  `effective_api_origin` (this is the port-0 rule). No subprocess
  servers except `test_cli_*` (which may exec `python -m manure.server
  --config ...` against tmp dirs). No module globals; parallel tests
  use separate `data_dir`s/ports.
- `ManureClient` import: `from manure.client import ManureClient`.
- Browser tests (`manure/tests/test_browser_*.py`, unittest-discoverable)
  drive the REAL Chromium via the installed `playwright-core` JS driver:
  Node ≥24 executes small `.mjs` helpers from the test via subprocess;
  Python asserts. Driver resolution: `MANURE_PLAYWRIGHT_CORE_PATH` MUST
  be an absolute directory containing `playwright-core`'s `package.json`
  (dev-only; e.g. the repo's `haystack/node_modules/playwright-core`
  or the Nix-provided driver). Chromium via `MANURE_CHROMIUM_BIN` else
  PATH/Nix chromium; TLS fixture via `MANURE_OPENSSL_BIN` else PATH/Nix
  openssl. Targeted dev runs `SkipTest` cleanly when driver/browser/node
  are absent; full/release acceptance requires them (missing or skipped
  mandatory case fails, never green). The Nix check provides all. No global installs, no private network:
  local runs use `artifacts.localhost`-style suffixes with Chromium
  `--host-resolver-rules="MAP *.artifacts.localhost 127.0.0.1"`. The
  suite runs the handoff/unlock/isolation cases against BOTH the
  default sibling suffix and a separate content domain.
- MCP interop: F10 includes the mandatory real-service SDK lifecycle
  driven by the official `@modelcontextprotocol/sdk` client (1.32.1 verified;
  fails without `MANURE_MCP_SDK_PATH` or node, never skips; Nix provides it;
  complementary FakeHTTP unit coverage in `test_mcp_protocol` never
  substitutes); the stdlib-only requirement applies to the
  shipped server, not the check.
- Offline: targeted non-browser suites run with stdlib only, no
  network, no playwright, no SDK. Full/release acceptance requires the
  live dependencies on Linux (official SDK + Node, Chromium + Playwright
  + openssl TLS, actual NixOS/HM runtimes); ordinary targeted server
  tests staying stdlib-only does not count as acceptance.
- Web assets, single resolution rule: sources live at
  `manure/web/{dashboard,unlock}/` (UI-owned). A Nix-owned pre-build
  staging step copies that tree into the Python package as
  `manure/manure/web/` (generated, gitignored, never hand-edited).
  `pyproject.toml` `package-data` ships only files already staged at
  build time and performs no copy; wheel/sdist asset guarantees hold
  only when the staging step ran (unstaged builds fall back to `null`
  semantics per shell, §3.1). At runtime the server resolves each shell
  dir as: explicit config value → package path
  `manure/manure/web/<name>` → repo fallback `manure/web/<name>`
  (source-checkout fixture) → `null` semantics (§3.1). M2 asserts the
  packaged service starts on defaults and serves both shells.

## 12. Defaults and limits (normative)

`chunk_bytes=1048576` (256 KiB–4 MiB); `max_file_bytes=512 MiB`;
`max_artifact_bytes=2 GiB`; `max_files_per_artifact=10000`;
`max_request_body_bytes=4 MiB`; path ≤1024 chars, depth ≤64;
`storage_quota_bytes=20 GiB` (reserved, §6);
`max_connections=128`, `request_timeout_s=30`;
`max_sessions_per_user=10`, `max_sessions_global=1000`;
`max_grants_per_artifact=10000` (evict oldest);
`rate_map_max_entries=4096` (expired windows dropped; a new key refused while full);
`rate_limit_per_min=600`, `unlock_rate_per_min=10` per artifact and client (§5.8),
`login_rate_per_min_per_ip=10` per client (§5.8), counting attempts that do not end signed in;
session cookie 180 d sliding; grant `grant_ttl_s=86400` (capped by TTL);
one-time grant 60 s single-use; `sweep_interval_s=300`;
`incomplete_session_ttl_s=86400`; TTL input
`<seconds>|<n>s|m|h|d`, `60 <= ttl <= max_ttl_s=31536000` (365 d);
server port `47329`; API prefix `/api/v1`. These are the ONLY tunable
bounds; anything else is an amendment.

## 13. Acceptance matrix

H = here (this skeleton: metadata/agreement only). S/C/U/N = later
server/client/UI+security/Nix agents. All non-H rows MUST pass before
release. M1 MUST NOT survive past the skeleton stage.

| # | Check | Owner | How |
|---|---|---|---|
| F1 | upload file + fetch round-trip (bytes+sha identical) | S/C | unittest offline |
| F2 | upload dir incl. EMPTY dirs recreated; `index.html` over `index.htm`; dir without index → immediate-child listing, empty/nested navigation and local README preview; uploaded `manifest.json` served as plain user file | S/C/U | unittest + browser |
| F2b | topology: duplicate paths, file/descendant conflicts, reserved `__manure`/`api` prefixes rejected; empty-root dir artifact; single-file `/` and `/<name>` both serve; encoded `..`/`%2F`/NUL rejected | S | unittest |
| F3 | visibilities: internal (authed ok, anon denied), external (password unlock, no URL secret), public (anon ok) | S/C/U | unittest + browser |
| F4 | every user lists/inspects/deletes all artifacts; incomplete mutation owner-only (403 `session-not-owned` cross-user), delete/rotate-anyone | S | unittest |
| F5 | TTL: immediate auth cut-off (410 authed/404 anon+content) + sweeper physically removes; PATCH TTL/clear semantics | S | unittest (fake clock + sweep) |
| F6 | resume: kill mid-upload → `upload-status` → resume completes; duplicate chunk idempotent; conflicting chunk 409; unacked chunk resend safe; fault-injection across §6.2 orderings (bytes-without-row, row-without-bytes) reconciles to resumable | S/C | unittest + SIGKILL restart |
| F7 | publish windows (§6.3 table): each maps to complete-`ready` OR safely-resumable `uploading`; never stuck/publishing-served/partial; double-publish idempotent; `publishing` → 409 | S | state-construction + SIGKILL |
| F8 | list pagination (default 50, order, opaque cursor, invalid→400, stable full traversal); `files` carries hashes; list/info carry none | S | unittest |
| F8b | exact schemas: summary/`files`/`upload-status`/PUT-ack examples validate; Range 206/416; `hash-mismatch` on bad publish; uploading byte reads 409; PATCH/rotate permission matrix (§7.2) | S | protocol unittest |
| F9 | CLI env precedence: direct+file → exit 2 `ambiguous-credentials` no-network; exact-byte token files | C | unittest |
| F9b | bounds: oversized JSON body 413; concurrent inits overcommit → quota-respecting subset only; session caps 429 `session-limit`; per-client sign-in window 429 with `Retry-After` (§5.8); idle sessions swept; activity definition | S | unittest |
| F10 | MCP: initialize negotiation (supported + offered-downgrade), `tools/list` (12 tools+schemas), `tools/call` round-trip, JSON-RPC error shapes, stdout-purity, official-SDK-client lifecycle against the real service (1.32.1 verified; fail without SDK/node, never skip) | C | unittest + SDK (official `@modelcontextprotocol/sdk` + Node; `MANURE_MCP_SDK_PATH` required) |
| F10b | token-free external `fetch` (password→manifest→ranged files→verify incl. empty dirs); credential isolation: no bearer/session to content hosts, jar exact-host, cross-origin redirect drops credentials (canary asserts) | C | unittest |
| F9c | CLI resume: proc1 dies mid-upload → `upload --resume`/auto-resume completes; changed source → `source-changed`; cache holds no secrets/passwords; resumed external prints null+note | C | two-process unittest |
| B1 | dashboard login sets `__Host-`/`-dev` session, NO `Domain` attr; CSRF without `Origin` rejected; login REQUIRES exact Origin | U | browser + HTTP |
| B2 | internal view: dashboard form-POST handoff (urlencoded→303) sets `Lax` grant cookie; dashboard shell served `Referrer-Policy: strict-origin` so the handoff POST carries a real (non-`null`) `Origin`; uploaded JS cannot read dashboard token (assert via page JS); Sustained on sibling suffix AND separate domain | U | browser ×2 suffixes |
| B3 | external unlock: password POST (no URL secret), wrong password 401 + rate-limit, grant revocable via rotate | U | browser |
| B3b | built-in unlock form (`unlock_shell_dir=null`) completes the same flow; form served `Referrer-Policy: strict-origin` with a real (non-`null`) `Origin` on POST | U | browser |
| B4 | content isolation: artifact A JS cannot read artifact B (SOP); `/api/*` on content host 404s; framing blocked (`frame-ancestors 'none'`) | U | browser |
| B5 | API byte downloads are `attachment`, never execute under API origin | U | browser |
| B6 | reserved `__manure/*` + `api/*` never servable as user content | S/U | unittest + browser |
| B7 | hostile sibling: wrong-Origin login creates no session; wrong-Origin mutation with planted cookie leaves state unchanged (both suffix modes) | U | browser + HTTP |
| D1 | dashboard shell: list/open/change-access/delete/rotate flows work; artifact names/paths rendered escaped (XSS probe names) | U | browser |
| N1 | Nix eval: options shape, `LoadCredential` digests (no material), storage paths configurable, service starts, health ok | N | `nix flake check` |
| N2 | production edge: spoofed `X-Forwarded-Proto` from untrusted peer → `tls-required`; `X-Forwarded-Host` never routes; Host-intact proxy serves login+handoff end-to-end | N | `nix flake check` + browser |
| N3 | HM `cacheDir` reaches CLI default; `--cache-dir`/env precedence | N/C | eval + unittest |
| M1 | H, SUNSET: `pyproject.toml` parses stdlib-only, version triple-agrees, entrypoints frozen, no impl modules, no root/nix changes. MUST be deleted at first implementation commit; never a release gate. | H | `test_contract_*` |
| M2 | packaged service from staged assets (Nix, or wheel/sdist built after the §11 staging step) starts on default asset resolution and serves dashboard + unlock shells 200 | N/S | install + HTTP |

## 14. Versioning

Contract `0.2.0`. Amendment log: §0 records the disposition of every
review round per candidate. Any change to paths, envelopes, codes,
cookie names, env/config/Nix names, entrypoints, fixture signatures,
defaults, or the reserved namespace requires a version bump + a new
§0 entry.
Additive new tools/endpoints are minor; breaking/rename/removal is
major. Builders MUST NOT accept or emit anything outside this document.
