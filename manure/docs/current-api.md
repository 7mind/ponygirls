# Manure current API — 1.0.0

Normative schema: [`../models/manure.baboon`](../models/manure.baboon).
Pinned compiler: Baboon 0.0.202, SHA256
`d0c1d10441d3e6d0adcf6967d720dfad8956ef627c26d4998b28d7c91f56830c`.
One current contract only. All owned clients and the server must switch together:
**UEBA replaces the previous JSON wire even though the domain version is unchanged.**
There is no REST or JSON fallback and no cursor conversion. This transport change
does not change stored artifacts, manifests, digests or client resume records.
Pending uploads can continue with the new client. This is not deployment approval.

## Browser-account boundary

[`account-auth.md`](account-auth.md) defines the independent `/api/account/v1`
password/session/settings protocol. It uses its own [Baboon types](../../shared/account-wire/models/accounts.baboon)
and compact UEBA messages, not the artifact command envelopes. Browser SSO callbacks
remain navigations. Browser sessions are durable, no-expiry and distinct from
configured/issued bearer API tokens. The generated `Login(token)` variant is
retained in current codecs but rejected without a cookie; browser clients use
account password login. New account mutations bind their displayed `user.actor`
through `X-Account-Actor`, validated inside the session mutation transaction.
Domain logout still invalidates browser sessions and bound grants without
revoking bearer tokens or requiring the account actor header.

## Models view boundary

`GET /api/models/v1` and `GET /api/models/v1/history/<range>` are the shared answers of the dashboard's Models view
(`shared/model-http/README.md`, "The answer"), for a browser session only; they are no part of this API. No command,
result, error code or member of `Capabilities` was added for them. These GETs return the shared
[Models UEBA types](../../shared/models-wire/models/current.baboon). A refusal is the `Manure` branch of the shared
`Failure` ADT; the browser projects it as a `ServerEnvelope` with the nil request id: `Unauthorized` for a bearer token and for no
credential, `Forbidden` for an `Origin` that is not the management origin, `NotFound`, `BadEnvelope` for a query
string, `Unavailable`. Details: [`../backend/README.md`](../backend/README.md), "The Models view".

## Transport

Send `Accept: application/x-baboon-ueba` for every structured reply, including
Version, account and Models reads and raw chunk PUTs. For a structured body also
send `Content-Type: application/x-baboon-ueba`. Use one media type, without
parameters. A missing or wrong Accept gets **406**, a wrong or missing structured
body type gets **415**. Both refusals have an empty body and `Cache-Control: no-store`
and occur before command effects. Host, transport and security checks still apply.
Successful structured replies and typed failures have that same UEBA Content-Type;
clients must not interpret HTML, JSON or another media type as a service message.
Byte downloads, HTML forms and native navigations are separate (see below).

* Management: `POST /api/current`.
  Generated `ClientEnvelope {requestId: uid, apiVersion: "1.0.0", command: Command}`
  produces `ServerEnvelope {requestId: uid, result: Result}`. Echo the request ID;
  it is correlation, **not** write deduplication or an exactly-once guarantee.
  For that reason the owned Python client, which may keep a connection per origin
  inside an explicit scope (README “Connections”), repeats a request that lost its
  kept connection before any response byte only when a second copy changes nothing:
  raw `GET`, chunk `PUT`, Version, GetCapabilities, Whoami, ListArtifacts,
  GetArtifact, GetManifest (management and content), GetUploadStatus, Search,
  GetValues, ListEdits and FinishUpload. Every other command is sent at most once.
* Content control: `POST /__manure/current`, or
  `POST /view/<artifactId>/__manure/current` in path mode. Generated
  `ContentEnvelope` has the same correlation/version fields and a narrower
  `ContentCommand` (Unlock, RedeemGrant, Logout, GetManifest, GetValues, PutValues). Return
  `ServerEnvelope`. Artifact identity comes exclusively from validated routing,
  never from a body field or an untrusted Host-derived absolute URL.
* Encode exactly one compact Baboon value. The route, direction and HTTP status
  select the root type. Do not send outer type metadata, indexed records or an
  extra length prefix. Use the generated codecs: field and ADT/enum declaration
  order matter. In particular `i64` fields such as offsets and totals are signed
  binary integers, not decimal strings. The JSON projections in the codec fixtures
  are for local use only.
* Enforce frame bounds and full consumption. Reject truncated or trailing bytes,
  noncompact headers, malformed lengths, invalid UTF-8, flags or discriminators,
  unexpected result types and mismatched request IDs. Domain limits and validation
  still apply. Failure responses must not echo submitted fields.
* Unknown/removed/future `apiVersion` returns `UnsupportedVersion` before a
  command can execute. Version/Capabilities are unauthenticated safe reads;
  Version returns current `1.0.0`, supported `["1.0.0"]`. There is no minimum
  compatibility range. All management commands except Version, GetCapabilities,
  Login and eligible public GetManifest require live management authentication.
* Management HTTP failures keep their domain status; generated Result.Error
  carries `Failure {code, message, retryAfterSeconds}` and `Retry-After` for
  429/503. A pre-envelope framing/Host/TLS fault cannot echo an unparsed ID;
  use the reserved all-zero UUID in the generated error envelope. Raw paths
  use that same error envelope on failure. Codes map to historical kebab-case
  meanings in CONTRACT §7.4; new UnsupportedVersion=400,
  SearchUnavailable=503 and SearchNotReady=503. No secrets in errors/logs.

## Command/result mapping

| Command | Success Result | Authority / special behavior |
|---|---|---|
| Version | Version | safe, no cookie mutation |
| GetCapabilities | CapabilityInfo | finite bounds; available search modes only |
| Login(token) | Error(BadEnvelope) | legacy token login rejected; no cookie; exact Origin guard retained |
| Logout | Ok | Origin/auth guards; delete actual browser session and bound grants; clear cookie; do not revoke bearer credentials |
| Whoami | Identity | live principal attribution, not role-based authorization |
| ListArtifacts(query) | Catalogue(page) | all authenticated users; exact catalogue |
| InitUpload(name,kind,visibility,expiresInSeconds,files,tags,hostname,projectPath) | UploadInitialized | atomic quota/session reservation; initial external password |
| GetArtifact(artifactId) | ArtifactInfo | any authenticated user; expired=410 |
| PatchArtifact(artifactId,patch) | ArtifactPatched | owner while incomplete; everyone when ready; external password only on transition |
| DeleteArtifact(artifactId) | Ok | everyone, any state, frees reservation and revokes grants |
| RotateExternalPassword(artifactId) | PasswordRotated | everyone, any state; external only; revoke old grants |
| GetExternalPassword(artifactId) | ExternalPasswordRetrieved | everyone, any state; external only; optional recoverable current password; strict cookie Origin |
| GetManifest(artifactId) | ArtifactManifest | auth, or public anonymous only; hashes and empty directories |
| GetUploadStatus(artifactId) | UploadProgress | any authenticated user; no activity refresh |
| FinishUpload(artifactId) | UploadFinished | owner; ready retry idempotent; publishing=409 until recovery |
| CreateGrant(artifactId) | GrantCreated | internal + ready, authenticated, single-use handoff |
| Search(query) | SearchResults | authenticated only; ready/unexpired only |
| GetValues(artifactId) | ValuesInfo | any authenticated user; unexpired; no activity refresh |
| PutValues(artifactId,change) | ValuesInfo | any authenticated user; ready and open for editing, else NotEditable; one edit |
| SetEditable(artifactId,editable) | ValuesInfo | owner while incomplete; everyone when ready; closing keeps values and edits |
| ListEdits(artifactId,before,limit) | EditHistory | any authenticated user; newest first; pages by revision |

### Recoverable external passwords (Q38)

The additive sole-current1.0.0 command `GetExternalPassword {artifactId: str}`
returns `ExternalPasswordRetrieved {externalPassword: opt[str]}`. All registered
human and agent managers may retrieve, regardless of artifact ownership. This
sensitive read uses the same authentication, exact-cookie-Origin, bearer-Origin
and rate guards as management mutations, and returns `Cache-Control: no-store`.
Revoked credentials fail before artifact lookup. Anonymous/content-grant users
cannot retrieve. Non-external artifacts return `InvalidVisibility`; unknown or
deleted IDs return `NotFound`. Like existing rotation, retrieval is available for
uploading/publishing/ready and expired-but-not-deleted records. It does not refresh
idle activity, change the hash, revoke grants or automatically rotate anything.

New external initialization, transitions to External and explicit rotations
atomically write the hash and recoverable value. A metadata-only patch preserves
both; switching away removes the recoverable value; deletion cascades. Historical
hash-only records return null until an explicit rotation, even if their existing
password still unlocks content. A stored value whose hash disagrees with the
artifact fails sanitized `Unavailable`, never returns a possibly stale secret.

Recoverable values live in a separate FK table, not `Artifact`, manifests,
catalogue, search corpus/evidence, sidecars, errors or logs. Only dedicated
password-bearing command responses disclose them (including the existing
initialization, visibility-transition and rotation responses). The named storage
wrapper redacts `toString`. PostgreSQL and its snapshots/backups are now
secret-bearing like credential files; protect DB access and backup access
accordingly. There is no separately configured encryption key or new key service.
This feature grants no deployment, backup export or credential access authority.

The exact current schema mirrors are `migration/schema.sql` and
`backend/src/main/resources/manure-schema.sql`. Migration4 creates the separate
table without backfill. Original migration1 SQL is frozen as `001_metadata.sql`
to preserve existing checksum ledgers; startup applies migration4 to old databases
without rewriting metadata or reconstructing historical passwords.

Content Unlock and RedeemGrant return Ok and set a bound content cookie;
Logout returns Ok and clears/revokes it. GetManifest returns ArtifactManifest,
public anonymously or after a valid grant. Content expiry remains masked 404.

`ArtifactPatch` uses optional name/visibility (null = keep); `expiry` is the
explicit ADT `Keep {}`, `Clear {}`, or `Set {seconds}`. An empty name is never
"keep". File manifests are immutable; Directory variants cannot carry sizes
or hashes. Keep manifest entry ordering and every empty directory.

### Values and edits (editable artifacts)

Normative text: [`editable-artifacts.md`](editable-artifacts.md). The additive
sole-current 1.0.0 types `ValueEntry {key, json}`, `ValueChange {set, remove}`,
`ArtifactValues {artifactId, editable, revision, updatedAt, entries}`,
`Edit {revision, createdAt, author, change}` and `EditPage {edits, nextBefore}`
carry a value as JSON **text** in `json` (the model has no type for arbitrary
JSON); clients parse it. The content commands `GetValues {}` and
`PutValues {change}` return `ValuesInfo` to whoever may read the artifact's
content; `PutValues` requires the exact content Origin and is limited per
artifact and client. `NotEditable` is HTTP 409. Values and edits live in the
three tables of migration 6 (`006_artifact_values.sql`, mirrored in the two
schema files), referencing the artifact with `ON DELETE CASCADE`; they are not
part of `Artifact`, manifests, catalogue or the search corpus, so the search
version of an artifact does not change when it is opened or edited.

## Artifact tags and provenance

The sole-current contract adds `tags: lst[str]`, `hostname: opt[str]`, and
`projectPath: opt[str]` to `Artifact` and `InitUpload`, and to `CatalogueQuery`
and `SearchFilter`. Owned clients and server must be upgraded together. Empty
metadata is `[]`, `null`, `null`; existing artifacts receive these values through
a schema migration. Metadata is provided explicitly, never inferred from the
server's hostname or a client's working directory, and cannot change through
`ArtifactPatch`. It does not alter manifests, payload paths or authorization.

Tags are unique exact strings: at most 32, each nonblank and at most 128 Unicode
scalars. A supplied hostname is nonblank and at most 253 scalars; a supplied
project path is nonblank and at most 4096 scalars. Blank means containing only
the query dialect's ECMAScript whitespace characters. Values are retained without
trimming, normalization or filesystem resolution. Invalid metadata or filters
return `BadEnvelope`. These are descriptive labels, not verified host identities
or server-accessible filesystem locations. Avoid sensitive provenance in public
artifacts; every registered manager can read all metadata.

Catalogue and all retrieval modes accept conjunctive, case-sensitive exact
metadata filters; every requested tag must be present. Catalogue free text also
matches casefolded literal substrings in these fields. Retrieval indexes these
metadata fields alongside names and manifest paths, not file bytes. Evidence
uses `Tag`, `Hostname` and `ProjectPath` with null manifest pointers. Metadata
changes are included in source-version identity. The expanded corpus uses policy
`manure-metadata-paths-v2`. Migration5 adds byte-exact metadata columns and the
per-artifact tag relation without rewriting earlier migration checksums. Startup
backfills projections and upgrades historical internal search snapshots only when
all three metadata fields are absent; partially missing or invalid current
metadata fails explicitly.

Search expressions use
`tag:<value>`, `hostname:<value>` and `project:<value>`; only `tag:` may repeat,
and repeated values must be unique. These filters do not remove retrieval's
nonblank-text requirement. Expressions allow at most 131072 UTF-16 units, while
the actual underlying search text remains bounded to 4096 UTF-16 units. The
separate bounds allow fully escaped maximum-length metadata filters to coexist
with search text; preserved retrieval phrase quotes count in the text budget.

## Streaming and browser protocol adapters

These are current routes, not retained legacy management APIs:

* `PUT /api/current/artifacts/<id>/chunks?path=<urlencoded>&offset=<decimal>`:
  raw `application/octet-stream` with `X-Chunk-Sha256`, the global chunk size bound
  and UEBA Accept. Success is the generated **ChunkReceipt** UEBA root (not a
  Result variant); a typed failure is a **ServerEnvelope** with the nil request ID.
* `GET /api/current/artifacts/<id>/files/<encoded-segments>/content`:
  authorized/public eligible raw attachment download. `Range`/206/416,
  `Accept-Ranges`, `Content-Range` and streaming bounds unchanged.
* `GET /__manure/files/<encoded-segments>/content`: grant-authorized/public
  attachment download; same range contract. Prefix `/view/<id>` in path mode.
* `GET /__manure/raw/<encoded-segments>`: authorized inline original bytes,
  with the same range contract; viewer source/image reads use this route.
* Standalone supported file roots negotiate a trusted formatted viewer for
  `Accept: text/html` when viewer assets are enabled. Responses vary on Accept;
  range requests and non-HTML clients receive original bytes. Unsupported files
  remain raw. Supported formats are Markdown, images/SVG, PDF, Mermaid and
  Graphviz; no generated API version or model change is required.
* `GET /__manure/view/<encoded-segments>` explicitly views a supported manifest
  file (including directory members). `GET /__manure/viewer/<asset-name>` serves
  only allowlisted bundled assets, after artifact authorization. Viewers retain
  restrictive CSP through final response middleware. No external renderer/CDN.
* Directory `/`, nested static paths, canonical 303 redirects and
  `GET /__manure/password` retain their behavior. Never auto-list.
* HTML navigation uses URL-encoded form adapters `POST /__manure/unlock`,
  `/__manure/grant`, `/__manure/logout` and API `/api/current/login` and
  `/api/current/logout`, with the same Origin/auth checks as their typed
  commands and 303 to the canonical root. The `/__manure/grant` form may
  carry `next`, a path of the artifact: its 303 is then to
  `/__manure/continue<next>`, and `GET /__manure/continue/<path>` answers
  303 to the path with a grant that holds and a 401 page without one
  (CONTRACT §7.3.2). These exist because cross-origin
  browser navigation cannot submit UEBA commands. They are not alternate
  management DTOs. Only `application/x-www-form-urlencoded` is admitted.
* No JSON `GET /__manure/manifest` alternate: use ContentCommand.GetManifest.
* A request that has a header field named `Service-Worker`, whatever the field's
  value, is answered `403` with `Forbidden`: on every host, for every path and
  method, after the checks of host and transport and before any route, so no
  credential, artifact or body is read for it. A browser puts the field on its
  requests for the script of a service worker; none is served, and no page can
  install one (CONTRACT §7.3). Under `/api/account/v1` on the API origin the
  failure has the account protocol's shape.

Every content route above receives the path-mode prefix when selected.
Strict single-pass segment decoding, reserved namespaces, symlink containment,
MIME, headers, grant separation and low-security path-mode warning remain.

In opt-in **low-security path mode only**, direct internal document navigation
(`GET`, `Sec-Fetch-Mode: navigate`, `Sec-Fetch-Dest: document`) can exchange a
valid human dashboard session cookie for the ordinary artifact-scoped content
grant. This covers root, nested document and `/__manure/view/...` bookmarks.
The server validates the local path, issues/redeems the credential-bound grant,
and sends an empty 303 to the same canonical path with an HttpOnly grant cookie;
no bearer/grant is put in a URL or HTML. Query data is not copied to Location.
An already valid content grant needs no exchange. Missing Fetch Metadata does
not opt in; fetches, raw/file endpoints, content APIs and management bearers do
not gain this session fallback. A supplied Origin must exactly match the API
origin; existing human/session, rate, visibility and revocation checks apply.
This does not restore path-mode origin isolation. In subdomain mode the
host-only dashboard cookie is not shared with content hosts and no session is
exchanged there: a document navigation to an internal artifact without a grant
is answered 303 to the dashboard's open address `/?open=<id>&next=<path>`,
which does Open's one-time POST handoff and continues to the path. On the API
origin `GET /view/<id>...` is answered 308 to the artifact's own host
(CONTRACT §7.3.2).

## Catalogue requirements and open matching regression

One catalogue, default `CreatedAt Desc`, limit 50 clamped 1..maxListLimit.
All filters/sorts and `limit+1` keyset pagination operate on the full authorized
metadata relation, not an in-memory page or OFFSET. Text ordering compares
**unsigned UTF-8 bytes of the exact stored value**, including embedded NUL in
names/owner labels. Persist source strings losslessly as bytea where PostgreSQL
text cannot represent them; never normalize stored names. Artifact ID breaks
all ties in the requested direction. Epoch values preserve original SQLite
binary64 precision in imported metadata; date sorting/cursors use that exact
numeric epoch, not API display text. `ExpiresAt` null sorts last both ways.
API timestamps are UTC RFC3339 with `Z`, whole-second display for this contract;
never round-trip displayed timestamps into authoritative migration state.

Literal substring query MUST preserve Python Unicode **casefold** from
`CONTRACT.md`§7.1; no wildcard/regex, Unicode normalization, whitespace trimming,
truncation or additional query-length cap beyond transport admission. `Straße`
and `STRASSE` match; final sigma folds with sigma. Composed/decomposed Unicode
strings remain distinct absent casefold equivalence. Original strings/epochs
remain lossless; unsigned UTF-8 ordering is independent of the matching fold.

**OPEN IMPLEMENTATION/VALIDATION GAP:** `3e4bd126` now embeds pinned Unicode16
full-fold mappings and independent dual expected vectors, replacing the
incorrect ROOT-lowercase implementation/characterization. The authorized effective-folded cursor fingerprint and removal of the
unapproved1024-character cap are now implemented in the integrated source,
with independent dual assertions. Compiled corrected assertions and actual
source-bound native all-scalar validation remain mandatory before closure. The previous claim in this document that changing
Python casefold was deliberate/approved was wrong and is withdrawn. Actual
query projection, effective-query cursor equivalence and valid long-query
assertions need the parent/reviewer fail-first+fix; SQL keyset tests alone do
not close this gap. Existing policy labels are not authority to change behavior.

Cursor binds effective casefold-equivalent query, includeExpired, visibility, state,
sort, direction and clamped limit plus typed saved sort value and exact ID.
Reject malformed/type-wrong/mismatched/old cursors with BadEnvelope. No legacy
branch. Cursor is a position, not authorization or a snapshot; boundary deletion
needs no lookup and live mutation can move rows. Evaluate expiry each request.

## Retrieval

Search is distinct from exact ListArtifacts. Lexical/Semantic/Hybrid are
explicit; missing endpoint advertises Lexical only, unavailable requested mode
returns typed failure, never silent fallback. `SearchUnavailable` carries a
fixed `message`: `semantic retrieval is not configured; lexical-only capability`
or `query embedding failed` (provider codes/text never), else the code
`search-unavailable`. Clients may show only these fixed reasons; the CLI/MCP
default rule (docs/query.md) falls back to lexical visibly. Authorize ready/unexpired rows
before every candidate limit/count/evidence selection, reauthorize at delivery.
Corpus is approved artifact metadata + manifest paths only
(Name/ManifestPath/Tag/Hostname/ProjectPath provenance); no credentials, hashes, passwords, grant values or binary contents.
Ordinary writes/catalogue/serving do not call a model. Published hits carry
sourceVersion/generationId/policyId/optional embeddingProfile/optional embeddingSpace and evidence.
ExactMatches versus CandidateWindow + rankingLimit are explicit. Scores are
ranking values, not confidence. `SearchPage.pending` (i64) declares partial
readiness: for Semantic/Hybrid, the number of sources in the query's
authorization/filter/expiry scope whose current head is not indexed under the
active profile (never published, published only for an older version, or only
under another profile/space). Such a source's current head is not ranked, but an
older publication of it under the active profile is still searchable (its pinned
older version is returned) until the new head's publication replaces it. Lexical
reads current text and reports 0. The active profile is that of the embedding
manifest the server adopted at its start: the one its embedding service reports,
or the one its configuration declares (`backend/README.md`). After a start that
adopted another manifest every source is embedded again by the indexing worker,
without an operator step, and counts as `pending` until then; hits of two vector
spaces are never mixed, and a hit of the earlier profile is never returned. While
a running server's embedding service reports another manifest than the adopted
one, Semantic and Hybrid requests fail `search-unavailable` with `query embedding
failed` until the service reports the adopted one again or the server is
restarted; Lexical answers throughout. `pending` was added to the sole `1.0.0` model in
place: an older strict client rejects the new field and must be upgraded.

## Build and rollout

`BABOON=<pinned executable> manure/scripts/generate.sh` generates Scala and
TypeScript codecs and the Python bridge. It applies the shared compact-only
primitive guards; never hand-edit generated files. The common Scala build compiles
one runtime rather than each domain's `Baboon*.scala` copies. Keep generated JSON
codecs for local projections. CLI `--json`, MCP JSON-RPC 2025-11-25 framing,
credentials and the on-disk cache retain their contracts. Schema, data migration
and projection-policy versions are independent. No activation, data deletion or
credential rotation is authorized here.

## Component verification (not release acceptance)

`scripts/generate-python.py` emits the closed dataclasses, enums, ADTs and their
binary layouts from the sole model. The stdlib runtime in `manure/_ueba.py` has no
HTTP server. The dashboard uses Baboon-generated TypeScript compiled to ES modules
under `web/dashboard/current/` by `scripts/generate-web.sh` with the lockfile-pinned
Chronicle dashboard compiler. `tests/test_current_protocol.py` compares compact
bytes and decoded values in both directions against those modules, using the
shared model fixtures and additional boundary values. Run the target suite as
described in the [README](../README.md); the native leg also exercises Python
against the Scala service and checks that legacy requests cannot mutate uploads.

### Historical pre-UEBA checks

Component checks on 2026-11-03, base `e9fda183` plus this contract/client
slice: generator digest verified; regenerate Scala/TS/Python/schema + fixtures
+ compiled browser codecs and compare every generated file SHA256 unchanged;
73 vectors (20 commands,48 results,4 content,1 raw chunk) round-trip in both
Python and generated TypeScript. Python current suites: 14 methods, 0
failures/errors/skips. Browser boundary Node suite: 6 cases, 0 failures/skips.
Existing dashboard markup suite: 7 methods, 0 failures/errors/skips. Commands:

```
BABOON=<pinned> manure/scripts/generate.sh
python3 manure/scripts/generate-fixtures.py
TSC=<lockfile-pinned> manure/scripts/generate-web.sh
PYTHONPATH=manure python3 -m unittest discover -s manure/tests -p 'test_current_*.py'
node --test manure/tests/browser/current-protocol.test.mjs
```

These are codec/client-controlled-transport/markup checks, **not** Scala server,
PostgreSQL, native, Chromium or MCP SDK acceptance. An exploratory historical
`test_client_hardening.py` run (49 methods) had 8 failures and 18 error reports
(one parameterized case has two reports): its old REST fixture callbacks still
need conversion to current typed fixtures; all assertions/cases remain present.
No successful full historical-suite claim is made. The baseline 353-method
register is retained as the migration checklist, not replaced by these 27
component methods/cases. Real target-binary fixture migration proceeds separately.

### Actual-target test harness

`tests/target_server.py` requires explicit `MANURE_TEST_SERVER_COMMAND_JSON`
(nonempty JSON argv array, appends `serve CONFIG`),
`MANURE_TEST_ALLOW_CREATEDB=1`, `MANURE_TEST_JDBC_URL`,
`MANURE_TEST_JDBC_USER`, `MANURE_TEST_JDBC_PASSWORD_FILE`, and `psql` on PATH.
The provider must be an owned disposable cluster with CREATEDB permission.
Every fixture creates `manure_browser_<randomhex>` and drops only that owned
name; it never truncates/resets an arbitrary supplied database. Passwords use
an O_EXCL/0600 temporary PGPASSFILE, never argv. Launcher config includes the
required finite JDBC bounds. Root preexists. `MANURE_POSIX_LIBRARY` selects
shared JNI mode for JVM checks; without it the fixture requests linked native
mode, not a Python/JVM fallback.

Readiness requires the target's exact `MANURE_READY {apiOrigin,port,pid}` record
and a successful unauthenticated generated Version command **after** migration,
reconcile and HTTP bind. Missing launcher/provider/opt-in fails, not skips.
Shutdown waits for the real child before dropping its owned DB. Tests seed via
public typed API only; browser TLS retains the controlled Host-preserving edge.
Real TTL waits replace private clocks.


### Retained client fixture verification update

At committed source `3f5bba8162dad31fc8042ec3bb69e37837c506aa`, all114 retained
client-only hardening/transport/external/stateful/CLIresume/MCP protocol/hardening
methods now use current typed fixtures and pass without skips. Combined with
current codec/client/fixture-safety/markup/asset hygiene, the fresh Python run is
145 methods,0 failures/errors/skips; Node boundary/CDP run16 cases,0 failures/skips.
The official SDK1.32.1 controlled-current-HTTP stdio leg executes. Full logs and
source SHA binding are in `/tmp/manure-contract-evidence.Dc9gQ7`; the behavior
register records the earlier redirect-fixture failure/fix and current remaining
actual-target acceptance gates. The earlier old-fixture failures are historical,
not the current client-only suite status. No Python legacy server/API fallback
was introduced to make these pass. The nested real-target environment test
retains its real target prerequisite and must run under the parent's owned
PostgreSQL/executable fixture.


### Credential source configuration precedes secret-file I/O

Both a nonempty direct value and a nonempty file reference are always
`ambiguous-credentials`, even when the direct value is malformed or the file
would be missing, empty, unreadable or blocking. Presence is checked before
credential validation or opening a file. URL pairs retain their existing
whitespace/empty-as-unset rule; token/password direct values remain exact.
CLI/MCP preflight all relevant pairs before resolving any other pair's file;
CLI password flag/env combinations obey the same source-first rule. CLI returns
exit2 without file/network effects. Existing one-source canonical file codecs
and no-secret-diagnostics rules are unchanged.


### Search embedding-space identity (sole current1.0.0)

`SearchHit.embeddingSpace: opt[str]` follows `embeddingProfile`. Published semantic
hits carry the actual immutable embedding-space ID and profile ID independently;
never reconstruct space from endpoint URL, dimensions or profile text. Lexical
HEAD hits carry null for both profile and space while retaining their actual
source version, HEAD generation, policy and field/path evidence. The current
schema is replaced in place as authorized; no historical version/codec retained.
Goldens now contain74 vectors including distinct explicit published space/profile
identities and a lexical HEAD hit with both null. Server constructors must pass
`hit.embeddingSpace` after `hit.profile`, not duplicate the profile value.

### Q38 focused component receipt (2026-11-08)

On base `f347c282` plus the recoverable-storage slice: the new raw current codec
behavior failed first (`GetExternalPassword` rejected; Python protocol10 methods,
1 error). After implementation, `nix develop .#chronicle` pinned generation,
fixture generation and web compilation reproduced identical generated-file
SHA256 values on a second run. Compiler-generated trailing whitespace is retained;
generated outputs were not manually patched.

Focused owned-disposable-PG/real-FS JVM run: ArtifactsMemory20,
ArtifactsPostgres20, Http20, Runtime8 =68 tests,0 failures/errors/skips. The runner
uses `test-backend.sh` provisioning with only the final sbt command narrowed to
`manureServer/testOnly manure.ArtifactsMemorySuite manure.ArtifactsPostgresSuite
manure.HttpSuite manure.RuntimeSuite`. Full unfiltered acceptance is not claimed.
Local receipt: `backend/target/validation-runs/20261108T224051Z.uwVh23/`;
its compiled-input `source.sha256` digest is
`fa6aa4bf7c0af268f35598ae03c6f7402fb14e34a92b565a4ab958438d710ddd`.
Current Python component suites:35 methods; Node protocol boundary:9 cases;
TypeScript goldens:76 vectors (21 commands,50 results,4 content,1 raw chunk), all
passing without skips. These are not deployed/native/browser release acceptance.
