# Chronicle application CLI

`chronicle` is a standalone Node24 application client, not the collector or server
administration executable. No server/Graal dependency is installed. Run
`chronicle --help` for commands/examples; help and `rpc help` need neither
credentials nor a running service, with one exception below.

Human-readable, untruncated output is the default, even in pipes. Use
`chronicle COMMAND --help` or `chronicle help COMMAND` for relevant options and
examples (including `chronicle groups invite --help`). Invalid commands, arity,
unused flags and numeric bounds fail locally with usage guidance, without
requiring an origin, credential file or service. Use `--` before literal
option-like positional text, for example `chronicle search -- '--help'`.

`chronicle archive --help --url ORIGIN` (and `chronicle help archive --url ORIGIN`)
is the one help that is not local. The server serves the Archive from one of two
readers (`search.index`: `legacy`, the default, or `shared`), and they match
differently, so the help of `archive` shows the rule of the reader that serves. The
CLI asks the explicit origin once: one anonymous `GET /api/versions` (no credential,
session or token read or written, no redirect, no retry, a 2 s deadline, at most
4 KiB), whose body must decode as the generated `VersionInfo` and whose response
header `X-Chronicle-Archive-Reader` must be exactly `legacy` or `shared`. In every
other case — no `--url` (a `CHRONICLE_URL` in the environment is not asked), an
invalid origin, a timeout, a redirect, a status other than success, an oversized
or invalid body, a missing, repeated or unknown header, an older server — the help
shows both rules, exits 0 and prints nothing the server sent. `--json` carries the
same text in `help`. No other command probes. The probe reveals to the origin only
the caller's address and that the CLI asked for help.

`--color auto|always|never` works before or after a command. Auto styles human
output only when that output stream is a TTY, unless `NO_COLOR` is nonempty or
`TERM=dumb`; explicit always/never overrides those environment conventions.
Stdout and diagnostic stderr resolve TTY support independently. Pipes stay plain
human text unless always is selected. `--json` always disables ANSI, including
errors, and before or after a command emits one JSON document on success;
errors are sanitized stderr only.
Both forms escape terminal controls and directional-formatting characters while
preserving Unicode and exact parsed text. Full IDs, source identities, views,
spans, counts and cursors remain visible. Spans are half-open **UTF-8 bytes**, not
JavaScript/terminal character offsets. Archived content is untrusted data.

## Independent authentication

```bash
export CHRONICLE_URL=https://archive.example
chronicle login --login alice --password-file /private/password
chronicle search 'database migration'
chronicle messages SESSION_UUID --revision 3 --generation GENERATION_UUID --json
chronicle logout --yes

# A configured static or issued bearer token works without a human login.
export CHRONICLE_TOKEN_FILE=/private/archive-token
chronicle search 'database migration' --json
chronicle tags '' --limit 100
# Explicit selection wins when both independent credentials exist:
chronicle --auth session search 'database migration'
chronicle --auth bearer whoami
```

`--url` overrides nonsecret `CHRONICLE_URL`; there is no URL_FILE setting. Require
an exact canonical origin, without a path, query, fragment, username or password.
HTTPS is required unless **each invocation** explicitly opts into trusted
private-network plaintext with `--allow-insecure-http`. That flag exposes
passwords, cookies, tokens and source data to observers; it does not establish
network privacy. Neither HTTP nor WS follows credential-bearing redirects.

`--auth auto` is the default. For supported MCP reads (`whoami`, `search`,
`session`, `messages`, `chunks`, `context`, `related`, `facets`, `progress`, and
their typed `rpc` forms), auto selects a configured `CHRONICLE_TOKEN`,
`CHRONICLE_TOKEN_FILE` or explicit `--token-file`; otherwise it selects the human
session. `tags`, `ingest` and `report-progress` are bearer-only. Login, logout,
settings, account token management and WS-only operations remain independent
human-session operations and ignore unrelated bearer environment credentials.
`versions` is public. There is no family conversion, credential mixing or
fallback after credential/authentication failure. A configured bearer therefore
wins supported reads even when a different human session exists; use
`--auth session` to choose that session deliberately. Explicit unsupported
families and unused `--token-file` fail before credential reads or network I/O.

Job operations — `jobs`, `jobs retry`, `retry-failed preview|apply` and `rpc`/`call`
with `ActivityJobs`, `RetryJob`, `PreviewRetryFailed`, `ApplyRetryFailed` — use the
human session under `auto` and `POST /api/jobs/v1` with `--auth bearer`, for a token
that has the OperateJobs scope with Read (Settings "Indexing operations", or
`tokens mint --scopes Read,OperateJobs`). `--request-id UUID` names the request.
A token without the scope exits 3 with a text naming OperateJobs; a server without
the route exits 6 ("predates job operations for tokens"), as does a spent limit
(429, with the seconds to wait); a stored conflict exits 5. Any other answer to
`jobs retry` or `retry-failed apply` after sending (lost connection, 503, an
answer that does not match the request) exits 7: run the same command with the
printed `--request-id` to read the stored outcome; it is never applied twice. The
bearer preview adds `selection: {jobs, windowsToAnnotate}`; the server does not
count the windows still to annotate, so it is `unknown`.

`CHRONICLE_TOKEN` and `CHRONICLE_TOKEN_FILE` are mutually exclusive when nonempty;
`--token-file` is an alternative, not an overriding third credential. Tokens use
Chronicle's43..1024-character `[A-Za-z0-9_+/.=-]` domain (not exact43/base64url);
credential files are bounded to4096bytes. Trailing whitespace is removed from
both literal and file inputs; leading whitespace is rejected. This follows the
Chronicle configured-token normalization rather than the separate runtime-token
wrapper's exact43/single-LF boundary. Password handling is independent. Ambiguity
for the selected family fails before credential reads/network. Human login,
settings and WS commands do not read unrelated bearer credential contents.
Bearer credentials never accompany cookies. No token/password argv option is
provided. Protected credential references resolve once (including managed/agenix symlinks)
to bounded regular files with no group/other permissions, outside `/nix/store`;
replacement symlinks and FIFOs/special files are rejected without blocking.
CLI-owned state separately requires current-user ownership and no symlinks.

Login accepts exactly one `--password-file` or `--password-stdin` (explicit
noninteractive pipe/redirection). Passwords do not appear in errors. Human
sessions use independent `/api/account/v1` cookies and owner-bound
`X-Account-Actor`, then exact-Origin WS negotiation/heartbeat/correlation. No
server authentication changes or bearer-to-session conversion are attempted.

Session files are bound to the exact origin and displayed owner, under
`CHRONICLE_STATE_DIR` or `${XDG_STATE_HOME:-$HOME/.local/state}/chronicle-cli`.
The CLI-owned directory must be0700 and session files0600; symlinks and cross-origin
state are rejected. This is separate from the collector's `chronicle` spool.
A session file records the session cookie's name as the server gave it at login (`__Host-chronicle` from a
server on HTTPS, `chronicle_session` from an older or plain-HTTP server); a file written by an earlier CLI has no
name and is read as `chronicle_session`, so after its server moved to HTTPS's name it needs `chronicle login` once.
Session secrets stay in those private files and are not emitted. This client
manages one independent human session per origin/state directory. A second
login replaces local state; it does not revoke an earlier server session.
Use different private `CHRONICLE_STATE_DIR` directories for separate accounts.

Sandbox/container ephemeral filesystems do not establish cross-launch session or
uncertainty recovery. If persistence is required, explicitly provision a separate
private persistent state directory/bind for that context and retain request/run
identities. Do not bind a host human-login folder into an agent sandbox: that
would expose independent account/cookie authority. No automatic bind is created.
Logout removes only the captured session and preserves a concurrently replaced
local account. State writers serialize through a short-lived origin-specific
private lock directory; an interrupted writer leaves an explicit lock error,
never an automatic stale-lock deletion/retry. Inspect the directory and ensure
no writer remains before manually removing an interrupted lock. The server owns
revocation and cookie lifetime, not a fabricated local TTL.

## Coverage

| Interface | Commands / coverage |
|---|---|
| Public discovery | `versions` requires the sole current1.9.0 API |
| Bearer Read/MCP | Auto with a configured token, or explicit `--auth bearer`: `whoami`, `search`, `session`, `messages`, `chunks`, `context`, `related`, `facets`, `progress`, `tags` (all ten current tools) |
| Bearer Ingest | `ingest --file PATH\|- --yes`, `report-progress --file PATH\|- --yes` |
| Bearer OperateJobs | explicit `--auth bearer`: `jobs`, `jobs retry`, `retry-failed preview/apply` over `/api/jobs/v1` |
| Human retrieval | `search`, `archive`, `session`, `messages`, `chunks`, `passages`, `passage-spans`, `find`, `locate`, `context`, `raw` (and `raw --output` over `/api/raw`), `related`, `facets` |
| Activity/settings | `activity`, `jobs`, `usage`, `collectors`, `progress`, `settings`, `session-status`, `tokens list` |
| Deliberate management | `jobs retry`, `retry-failed preview/apply`, `reindex preview/apply/status`, groups/invitations/membership, token mint/revoke, purge, logout |
| Complete typed application API | `rpc help [Operation]`, `rpc --file PATH\|-` (`call` alias); every current operation has a checked effect policy. Includes expression hints, legacy Archive result, LocateMessage, MCP test catalog/start/read/cancel, durable receipt lookup, and the mass retry of failed indexing jobs (`PreviewMassRetry`, a read, and `ApplyMassRetry`, a mutation): it has no command of its own, and its two operations go with the human session only, being no job operations for tokens. Hello/Ping/Pong are transport-owned, not a raw escape hatch. |

Chronicle HTTP requests and replies (including account, version probes and raw
manifests) use compact Baboon UEBA only, `application/x-baboon-ueba`. The socket
sends a binary `ArchiveHelpOffer` with `wantArchiveReader=false` first, then
`ClientEnvelope` messages, and accepts only binary `ServerEnvelope` responses.
Upgrade the CLI and server together. Raw file bytes, the MCP JSON-RPC endpoint,
JSON input documents and `--json` output retain their own formats.

All RPC input is validated against a checked-in boundary schema derived directly
from `models/chronicle.baboon`, **then** decoded/encoded with its sole current
Baboon generated codecs. Missing/extra fields, duplicate JSON keys, invalid
UUIDs, primitives, enum values, unsupported unions, unsafe numeric i64 and
out-of-range integers fail before transport.

UUID comparisons use their case-insensitive domain identity, including envelope
correlation, receipt IDs, pinned generations and MCP run keys. UEBA carries the
UUID value, without case; recovery instructions retain the supplied spelling.
Payload text is not rewritten. Null generation equals only null;
opaque user/source identifiers, JSON-RPC IDs and profile names remain exact.

`rpc help Operation` describes
required-present nullable fields and nested types. JSON i64 output is exact
decimal strings; safe numeric input is accepted, unsafe numeric input is
rejected rather than silently rounded. No removed-version compatibility path.

```bash
chronicle rpc help ReadMessageContext
# An operation, not a hand-constructed HTTP request:
printf '%s\n' '{"ListTokens":{}}' | chronicle rpc --file - --json
chronicle reindex preview --json
# Review target/profile and selection before explicitly applying:
chronicle reindex apply --target-profile PROFILE --selection-hash HASH --yes
```

Ingestion accepts a complete generated `IngestRequest` JSON document, including
explicit source identity, CAS revision, request UUID, raw files/digests and
normalized messages. It **never** discovers, reads or uploads local session
history implicitly. `report-progress` accepts a generated
`CollectorProgressUpdate`. Use the collector for deliberate discovery/parser
workflows, not this application's read commands.

### Views and pagination

Null view discovers current publication or unindexed HEAD. Copy its returned
`revision` and optional `generationId` into all subsequent content reads.
Revision without generation explicitly selects archive-only content.
Find/context/passages/locate require `--revision`; they never silently repin to
HEAD. Returned pins/pages must match the request. Retired indexed views return
`indexed-view-retired`, not newer content. Raw reads accept an explicit revision;
without `--revision`, `raw` reads the archive head.

Pages are explicit: `--offset/--limit` or returned `--cursor`, with no hidden
all-pages traversal. Tag cursors are **exact last tag values**, including the
empty string (`--cursor ''`); pages are live, not a frozen snapshot. Search
retains ExactMatches/CandidateWindow and ranking limits rather than presenting
candidate counts as global counts. Archive uses generated expressions and
cursor/relevance/sort metadata without treating MCP filters as expressions.

`chronicle search 'TEXT'` without `--mode` sends **hybrid**; `--mode lexical`,
`semantic` or `hybrid` is honoured exactly and never substituted. Only when the
mode was defaulted and the server fails the query embedding (error code
`model-transport`, `model-timeout` or `model-http`), the CLI re-runs the query
once with `--mode lexical` (a fresh `--timeout-ms` budget), writes one line to
stderr, `chronicle: hybrid search unavailable (REASON); showing lexical
results`, in human and `--json` modes (also when the lexical retry itself then
fails; the notice precedes that error), and prints the lexical result on stdout
with its exit status. Any other failure, but for the two of the next paragraph,
is reported unchanged. Human output of a search starts with `mode:
EFFECTIVE_MODE`; `--json` stdout is exactly the server result, with stderr
silent unless a fallback happened.

The same fallback, under the same conditions, follows two error codes, by which
the server refuses semantic and hybrid search for the state of its embedding
model. `embedding-held`: its embedding service reports another model than the
index was built with (a hold, which lasts until the server is restarted or the
service serves the earlier model again). `embedding-change`: the archive is
embedded again after a change of the embedding model, and a session that the
caller may read waits to be embedded again as it stands (one with a newer
revision than its publication, or whose job was retried, refuses nobody; until
it is published `--mode lexical` finds it by its words, and so does the
fallback of a search without `--mode` while another session refuses the
caller; a search without `--mode` that the server answers, which is hybrid and
is not refused for it, does not find it); the server's message says how far
that is, in two numbers (the caller's embedded sessions, of those and the ones
that wait so), and the refusal lasts for that caller for as long as one
session waits so. The CLI decides by the code alone
and reads nothing out of the server's text. `REASON` is then the server's own
message and the code, `MESSAGE [embedding-held]` or
`MESSAGE [embedding-change]`: the message as the CLI shows every server text,
with the request's credential masked, as one terminal-safe line, of a longer
one its first 512 characters and an ellipsis; where the server sent no message
the CLI's own words for the code stand in its place. A search with
`--mode semantic` or `--mode hybrid` is not asked again: it ends with status 6
and `chronicle: unavailable: Service temporarily unavailable; no automatic
mutation retry was attempted.`, followed by ` Server embedding-held: MESSAGE`
or ` Server embedding-change: MESSAGE` where the server sent a message, as for
every failure whose text the CLI shows.

A fallback costs two search operations in the place of one, each with what the
CLI sends before a search (with a bearer token `GET /api/versions`; with a
session a WebSocket and its `Hello`). During a hold the first is refused before
the server sends any embedding request. During a change the server embeds the
query of the first before it refuses it, and so for each search without
`--mode` of a caller whom it refuses so, for as long as that refusal lasts.
`--mode lexical` is one operation.

### Raw downloads

`chronicle raw UUID [--revision N]` returns the revision's raw files as JSON
(`GetRaw`) up to the server's raw read bound (`maxRawReadBytes`); above it the
server answers `too-large` and the CLI adds the hint `use --output FILE`.
`--output` downloads one raw file of any size, byte-exact, through the server's
raw download API (`/api/raw`, human session only, like `GetRaw`):

```bash
chronicle raw SESSION_UUID --output ./session.jsonl            # head revision, file 0
chronicle raw SESSION_UUID --revision 3 --file 1 --output ./b.jsonl
chronicle raw SESSION_UUID --revision 3 --output - | sha256sum   # stdout
```

- The manifest request pins the revision (`--revision`, or the head at that
  moment) and lists its files with size and SHA-256. A revision of several files
  needs `--file INDEX`; without it the command fails (exit 2) listing them.
- The file is read in sequential range requests of 64 MiB, each sent with the
  manifest's ETag as `If-Range` and accepted only as a `206` of exactly that
  range and ETag (else `protocol-error`). Bytes are written as they arrive and
  hashed incrementally: memory does not grow with the file.
- **To a file:** `PATH` must not exist (`state`, exit 6, before any request).
  Bytes go to `.NAME.UUID.partial` (created exclusively, mode 0600) in the same
  directory; the size and SHA-256 must equal the manifest's, then the CLI
  fsyncs it, links it to `PATH` (never replacing a file that appeared
  meanwhile), removes the partial name and fsyncs the directory. The saved file
  keeps mode 0600. Any failure — and SIGINT, SIGTERM or SIGHUP — removes the
  partial file; the message names the bytes received. There is no resume:
  run the command again. Success prints `{sessionId, revision, file, path,
  bytes, sha256}` (`path` the absolute path written, `bytes` a decimal string).
- **To stdout (`-`):** bytes are written with back-pressure and nothing else
  goes to stdout. The digest can only be checked after the last byte: a
  mismatch exits 6 after the bytes were written, so consumers must check the
  exit status (with a shell pipe, `set -o pipefail`). A terminal is refused as
  stdout.
- `--timeout-ms` bounds the manifest request and then each range request,
  writing its bytes included (a stdout consumer that stops reading ends the
  command with `deadline`, exit 6), not the whole download; the default 30 s
  needs about 2.2 MB/s per range.
- The server answers `503 unavailable` with `Retry-After` when all its download
  slots (4, shared by every client) are taken; each range request takes one.
  The CLI requests the same range again after `Retry-After` (at most 30 s),
  announcing each wait on stderr, up to 5 requests of that range; then it fails
  (`unavailable`, exit 6). A 503 without `Retry-After` fails at once. A
  response that ends before its `Content-Length` is the server's failure signal
  (logout, lost access, purge, server failure): `unavailable`, exit 6.
- A server without the raw download API answers the manifest with a 404 that is
  not a `Failure`: the CLI exits 6 with `The server at ORIGIN has no raw
  download API (it predates it): upgrade the server; …` and writes nothing.
  There is no fallback to `GetRaw`.

### Mutations, secrets and uncertainty

Every mutation requires `--yes`. Read commands reject unused `--yes` rather than
silently ignoring it. `--request-id` is accepted only for WS operations, and
`--secret-out` only for token mints; supplying either to another operation is a
usage error. Sharing acceptance also requires
`--confirm-sharing`. Reindex/failed-retry apply binds an exact reviewed
`--target-profile`/`--selection-hash`; it does not preview and silently apply.
No automatic mutation retry, WS reconnect or token-secret replay is performed.

Typed faults do not by themselves prove rejection before commit. A dispatched
WS mutation followed by a delivery-time authentication, availability, protocol
or unrecognized error remains uncertain and retains its original receipt UUID.
Current transaction/pre-admission business rejections remain definitive. HTTP
failures must match their independent account wrapper or generated Failure DTO,
recognized status/code semantics and route before they count as rejections;
malformed, wrong-family and availability faults after dispatch remain uncertain.

A schema-valid acknowledgement must also bind to the submitted request UUID,
operation and known entity/target. A mismatched receipt remains uncertain with
its **original** UUID; it is never printed as success. Retry, mass-retry and reindex
apply bind both UUID and target profile. Receipt lookup instead validates the historical
UUID requested by the lookup, not its new transport-envelope UUID. Token results
contain no request UUID: dispatch checks the requested name/permission set;
lookup can verify metadata-only/no-secret semantics but cannot independently
bind an absent UUID or infer an unknown original operation/entity payload.

All token mints additionally require `--secret-out NEW_PATH` in an existing
private0700 directory. The secret is written exclusively as0600, never printed.
The response contains metadata with null/omitted secret plus `secretSaved`.
Replay/receipt responses have no recoverable secret. Account HTTP mint has no
request-ID receipt; after acknowledgement loss inspect token metadata,
identify/revoke the uncertain token and deliberately issue a replacement.
Use typed WS `MintToken` when durable **metadata** receipt recovery is needed.

For ordinary WS mutations, `--request-id UUID` provides an explicit receipt
identity. After an uncertain acknowledgement, the error includes the UUID:

```bash
chronicle receipt REQUEST_UUID --json
```

Do not blindly replay, especially when a secret was returned once. An ingest
retry must deliberately retain exactly the same source, requestId, payload and
expectedRevision; an acknowledgement means durable ingestion, not publication.

`StartMcpTest` is a connection-owned run, not a durable request-ID mutation.
The CLI retains that same socket, answers heartbeats, polls `ReadMcpTest` and
collects its bounded trace until terminal state, then emits **one** result.
There is no watch/NDJSON or partial stdout. Closing the owner socket cancels and
erases the server trace, including after completed retrieval. On interruption,
provider execution is unknown; inspect the original instanceId/runId explicitly
and never restart blindly. AuthorizationLost discards accumulated protected
trace. Scripted tests do not establish model/semantic relevance quality.

Whole-command deadlines default30s, explicitly configurable with
`--timeout-ms`100..900000; stdin, HTTP and WS share the deadline. The one
exception is `raw --output`: the deadline bounds each of its requests, not the
download (see "Raw downloads"). Requests are at
most 8 MiB (HTTP) and 64 KiB (WS). Answers are bounded by the server's page bound:
a page of several messages holds at most 64 MiB of stored values, measured as
PostgreSQL jsonb text. The WS receive limit remains
6 × 64 MiB + 1 MiB = 403,701,760 bytes even though UEBA no longer escapes text as
JSON. An MCP response (JSON within a JSON string: seven bytes for `\u007f`) is
at most 7 × 64 MiB + 1 MiB = 470,810,624 bytes, and
every other HTTP response at most 8 MiB. The CLI raises pinned Node 24's native
WebSocket receive limit (128 MiB) to its bound; Node refuses a larger message from
its frame header, unread, which the CLI reports as a failed connection naming the
bound (exit 6). A page holding one message whose stored value alone exceeds
64 MiB (`maxRecordBytes` above 64 MiB, or a larger message sent through
`/api/ingest`) and a `GetRaw` answer above the bound end that way. Server answers
are single frames (native limit 131,072 fragments). MCP accumulation is bounded to
256 events/8 MiB. MCP test polling does not extend the command deadline.

Exit codes:0 success;2 usage/invalid;3 authentication/credentials/forbidden;
4 missing/gone/retired view;5 conflict;6 transport/protocol/deadline/state/
availability;7 uncertain mutation. A remote failure prints the CLI's text and then
the server's code and message on the same line (`Server CODE: MESSAGE`): control
and format characters escaped, its first 512 characters and an ellipsis where it
is longer, every secret the request
carried (bearer token, session cookie, login password) replaced by `[credential]`. An uncertain mutation prints only the CLI's recovery
guidance. Credentials and stack traces are never printed.

## Build and verification

Use the repository's pinned development shell and locked dependency tree:

```bash
nix develop .#chronicle --command bash -c 'cd chronicle/cli && npm ci && npm run typecheck && npm test'
```

The same suite runs as `chronicle/scripts/test.sh cli` in the inner loop. It
includes specified blackbox codec/command/output contracts and actual CLI
subprocesses against owned HTTP/WS fixtures. The Nix package (`nix build
.#chronicle-cli`, a member of `scripts/verify chronicle`) runs it once in its
build and then a short smoke test (`test/smoke.mjs`) against the installed
`bin/chronicle` wrapper. Set `CHRONICLE_CLI_EXECUTABLE` to an installed absolute
binary path to run the process tests against it: `node --test
dist/cli/test/cli.test.js` from `cli/` after a source build. No live credential
or service is used. Regenerate the boundary schema only when the current model
changes: `cd chronicle/cli && node scripts/schema.mjs`, then inspect/test it.
A normal build checks that this generated boundary is current.

An expired absolute budget rejects before WebSocket acquisition. Post-acquisition
budget/timer setup is covered by socket ownership and cleanup; it never restarts
the command budget. Direct native-adapter tests cover these resource guarantees.
The held-stdin CLI case checks input-budget rejection, not a whole-process
reproduction of the exported transport acquisition defect.

Real-server acceptance runs on demand, not in `scripts/verify chronicle`: run it
when the CLI's server contract changes. It requires a source-bound executable,
fresh owned provider cluster and Linux `/proc` listener-ownership proof. Inside
the pinned shell, from the repository root:

```bash
CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
  "$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" \
  bash chronicle/cli/scripts/test-server.sh
```

The provider supplies `PONYGIRLS_OWNED_FIXTURE_ROOT` and the Chronicle DB
manifest; arbitrary/live database options are deliberately unavailable. The
runner accepts `CHRONICLE_CLI_EXECUTABLE=/nix/store/.../bin/chronicle` for actual
installed-binary acceptance, or explicitly labels the default as source-built.
An installed run verifies every installed runtime JS/package file against the
fresh source build and binds its wrapper plus the pinned Node executable digest
and version in the receipt. Set that variable outside the owned-PG wrapper; it
does not select any live service or credential. The runner uses `serve-standby`,
synthetic content and an owned scripted model for
the actual MCP test/tool loop; no external models or semantic-quality claim. Each run
creates a fresh ignored `cli/artifacts/server-*/receipt.json` with source hashes,
case counts and errors/skips, plus sanitized owned server logs. It terminates
only its own child server and the provider removes its owned cluster.

These CLI checks do not replace full verification (`scripts/verify chronicle`). Native fixture
acceptance establishes only the exercised local application paths, not live
availability, deployment, real providers or semantic retrieval quality.
