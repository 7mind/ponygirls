# Chronicle v1.9 contract (2026-10-30)

Authoritative schema: `models/chronicle.baboon` (`chronicle.api`, `1.9.0`), the sole self-contained API model. Only this version's Scala and TypeScript codecs are generated; no historical schemas or cross-version converters are retained. Generated Scala: `generated/scala/chronicle/api/`; TypeScript: `generated/typescript/chronicle/api/`, with runtime at `generated/typescript/BaboonRuntime.ts` and `BaboonSharedRuntime.ts`. Use `Type_JsonCodec.instance.encode/decode(BaboonCodecContext.Default, value)`; do not use plain `JSON.stringify` on generated ADTs. ADTs encode as one-key objects (e.g. `{"Whoami":{}}`); enums encode their named string (`Lexical`, `Pi`, `Read`). UUID strings. Optional fields encode null. Timestamp metadata is ISO8601 string or null. Spans use UTF-8 byte offsets, half-open.

## HTTP/auth
- `POST /api/login`: legacy generated `LoginRequest` -> `LoginResponse`; password authentication sets the same durable session cookie as the account API. HttpOnly, host-only, SameSite=Strict, `Path=/`, no `Domain`. Its name follows `secureCookies`: with it (an `https:` origin) `__Host-chronicle`, with `Secure`; without it (the explicitly configured HTTP development/trusted private-network deployments, where no `__Host-` prefix is possible) `chronicle_session`, without `Secure`. The server reads only its mode's name: a cookie of the other name authenticates nothing and does not make a request ambiguous. That holds within one `Cookie` header field: the account routes, the owner profile switch and raw downloads refuse a request with more than one `Cookie` field, whatever the names, as before (the field count of `accountBoundary`); the WebSocket, the refresh and the legacy sign-out read the cookies of every field.
- **Deployment (session cookie name):** after a server with `secureCookies` (HTTPS) is upgraded from a release that named its cookie `chronicle_session`, every browser signs in once more. The server neither ends existing sessions nor expires the old cookie: the old cookie stays in the browser until its own lifetime ends (400 days after it was last set or renewed) and is not read; its session stays valid in the database until it is logged out or invalidated (new sessions have no server deadline). A CLI older than this change can neither sign in (`chronicle: protocol-error: Login did not return exactly one independent session cookie.`) nor use a session it stored (on an account route `chronicle: unauthorized: Authentication rejected; login again or check the selected bearer credential. Server unauthorized: unauthorized`, on the WebSocket and on raw downloads `chronicle: unauthorized: Authentication rejected; login again or check the selected bearer credential. Server unauthorized: session expired or revoked`) until it is upgraded; a CLI of this change works against servers of both kinds, and its own sessions stored before the change need `chronicle login` once. Deployments without `secureCookies` (plain HTTP) are unaffected. Bearer tokens (collectors, MCP, the CLI in token mode) are unaffected.
- `POST /api/logout`: cookie + exact Origin, deletes the server session and clears the cookie.
- `POST /api/session/refresh`: cookie ONLY + exact Origin, no URL parameters; revalidates an existing session and enabled user, returns generated `UserInfo`, and resets the same cookie. `X-Chronicle-Session-Ttl-Seconds` is retained as a compatibility header but reports **cookie persistence**, 34560000 seconds (400 days), not a server session timeout. `Cache-Control: no-store`. New sessions have no idle or absolute server deadline; `sessionTtlSeconds` is a legacy configuration input with no effect on session or cookie lifetime. Cookie refresh does not mutate session authority or extend a server deadline. Browser eviction/caps can still require sign-in. Migration promotes only legacy sessions still live when the migration acquires its lock; expired/deleted/revoked sessions are never recreated. Explicit historical expiry boundaries remain enforced. Disabling/removing a configured user or replacing its password hash invalidates existing sessions persistently, including after later re-enabling/restoring the old password. Cookie refresh does not advance the security epoch; credential/principal changes, explicit expiry imposition/reduction and expired-row revival do. Browser sessions are rows of the shared account library's table `ponygirls_account_sessions` (migration 034; before it, of `ch_sessions`, which is now a view naming the migration); the server keeps only the SHA-256 of a session's secret, its owner, its optional end and the digest of the password hash it was made with. A server process serves a configured user's session, and signs that user in, only while its own configuration of the user (id, login, password hash, enabled) is the one the last start installed: beside a later start with another declaration of the user, a process that still runs with the earlier one answers `401` until it is restarted.
- `GET /api/versions`: generated `VersionInfo`, public.
- `GET /api/ws`: cookie ONLY and exact configured Origin; text JSON `ClientEnvelope` -> `ServerEnvelope`. First operation Hello(versions containing `1.9.0`); only that version is accepted for the socket's lifetime. Removed and future-only offers return `version-mismatch` without a compatibility fallback. Repeated Hello is a protocol error. VersionInfo reports current `1.9.0`, minimum `1.9.0`, supported `[1.9.0]`. No browser HTTP version header is required. Per-request cookie/session/live-user authorization. Ping/Pong nonce heartbeat; server Ping uses a fresh envelope requestId, answer Pong with SAME requestId and nonce. 20s heartbeat / 10s pong deadline. Client Ping -> Result.Pong. Hello/Ping/Pong are consumed independently of serialized application work; its per-socket queue is bounded32 and saturation returns unavailable. Queued operations reauthenticate at execution; captured ordinary replies revalidate the same browser credential and owner again when pulled for delivery. The sole self-revoking exception is an explicitly tagged, already-committed Logout receipt, not arbitrary mutation results. Authentication-store delivery failures close retryably with1013; revoked/reassigned authority closes4401. MCP run delivery additionally retains its security-epoch and resource authority checks. No mutation replay on reconnect. Committed Logout acknowledgement is best effort: an earlier protected reply, revocation tick or transport failure can close the socket before its receipt is pulled. After fresh login, `Receipt(requestId)` recovers the durable result; the bypass does not give Logout priority over already queued replies.
- `POST /api/ingest`: bearer ONLY, Ingest scope; generated `IngestRequest` -> `IngestReceipt`; errors JSON Failure and non-2xx.
- `POST /api/jobs/v1`: bearer ONLY, a token with the OperateJobs account scope; the generated envelopes of exactly four operations ("Job operations for tokens" below).
- `POST /mcp`: bearer ONLY, Read scope (Raw additionally for raw, which is deliberately not an MCP tool). Stateless Streamable HTTP; JSON responses. Supported MCP versions 2025-11-25, 2025-06-18, 2025-03-26. GET returns 405; notifications return 202. Origin if present must match configured origin. No URL credentials anywhere.
- Database unavailable (restart-robustness spec §5): a REST request — the MCP request's bearer phase and the account plane (`/api/account/v1`, the account HTTP v1 endpoints) included — that gets no database connection (the admission full or timed out, none by the acquisition deadline, a fenced role, the server closing) or whose connection fails (SQLSTATE 08xxx, 57P01-57P03) is answered 503 `unavailable` with `Retry-After: 5` (previously REST and the MCP bearer phase answered 500; the account plane already answered 503 `unavailable`, and its imperative-account routes already added `Retry-After: 5`, its other routes — e.g. `GET /api/account/v1`, logout, tokens — did not); a later request may succeed. An MCP tool call's failure stays a JSON-RPC result with tool error `unavailable` in HTTP 200; WebSocket operations answer `unavailable` as before.

## Account HTTP v1 (independent of Baboon domain version)

All routes are under `/api/account/v1`. JSON is strict UTF-8, at most16KiB/depth8; duplicate keys, unexpected fields and ambiguous cookie/Origin/Host/Authorization headers are rejected. No query strings. Host must match the configured Origin's authority; Origin, when present, must match exactly and is required for every POST. POST requires `Content-Type: application/json`. Logout/issue/revoke additionally require exactly one `X-Account-Actor` copied from the displayed account user; this public opaque owner binding is checked against the current cookie owner inside the effect transaction. Missing/duplicate/malformed bindings return invalid400; a valid binding for another owner returns conflict409. This prevents an account switched in another tab from receiving an action intended for the previously displayed user; it is not an authentication credential. Browser-session cookie only: bearer tokens, including configured tokens, cannot access settings or mutations. All responses have `Cache-Control: no-store`; errors are sanitized `{ "error": { "code": "unauthorized|forbidden|not-found|invalid|conflict|too-large|unavailable", "message": "..." } }` with appropriate non2xx status. Database failure is unavailable, never invalid credentials. Credential values never occur in errors or logs.

- `POST /login` body `{login,password}` -> `{user:{id,login,displayName,actor}}` plus persistent cookie. A configured user's sign-in adds a session and leaves a session the request presented valid until it expires or is signed out; an in-service account's sign-in (imperative accounts) ends it. The legacy `POST /api/login` does the same.
- **Sign-in limits** (this `POST /login` and the legacy `POST /api/login`, with imperative accounts on or off). After the route's header checks, each request takes a slot of one per-client window of 10 sign-in attempts a minute, shared by both routes, before its body is read. The header checks of this route: no query string; at most one `Origin`, exactly one `Host`, at most one `Cookie` field and at most one session cookie of the mode's name; no `Authorization`; the `Origin` present and equal to the configured origin; the `Host` the configured origin's host and port; exactly one `Content-Type`, `application/json`. Those of `/api/login`: no query string, an `Origin` equal to the configured origin, no `Authorization`; it selects its session cookie later (the first of the mode's name), without the ambiguity check. A request that sets a session gives its slot back; every other keeps it: a body that is too large, not JSON or misses a field, a wrong password, a second factor or an approval still needed, a locked account, a full gate, a failure, a cancelled request. A full window answers `429` `rate-limited` with `Retry-After` (the whole seconds until the window ends, at least 1) and the route's failure body (here `{"error":{"code":"rate-limited","message":"rate limited"}}`, on `/api/login` the `Failure` `rate-limited` "too many login attempts"), without reading the body, touching the database or writing a log line. The password is verified in the account plane's credential gate, which every unauthenticated password check shares: two at a time and sixteen waiting; beyond that `503` `unavailable` with `Retry-After: 5` (on `/api/login` the `Failure` "login capacity exhausted"), nothing verified, the slot kept. An in-service account's password is verified between two transactions, against the hash the first one read, and again when that hash was replaced meanwhile; a sign-in whose hash was replaced after each of four verifications gets the same `503` on its route, nothing written, the slot kept. The body is read before the gate is entered, never inside it. Every `429` and `503` of both routes carries `Retry-After`. A client is its address, an IPv6 address counted by its /64: the socket peer, or the right-most `X-Forwarded-For` element when the peer is loopback (the local reverse proxy, which must set that header); without the header all proxied clients share one window.
- `GET` root -> `{user:{id,login,displayName,actor},tokens:[{id,name,source:"configured"|"issued",createdAt:string|null,revoked:boolean,scopes:string[]}],scopes:["Ingest","Read","Raw"]}`. With the optional request header `X-Account-Scopes: all` (at most one; any other value or a second one is 400 `invalid`) the offered list is `["Ingest","Read","Raw","OperateJobs"]` and a token with OperateJobs lists it after its typed scopes; without the header every account answer is unchanged and names typed scopes only. OperateJobs is an account-plane scope ("Job operations for tokens"), not a `chronicle.api` `Scope` value. Only the current owner's tokens are listed, active tokens first, at most100 metadata entries. Of an owner's revoked issued tokens the 100 newest are kept: the older ones are removed when that owner revokes a token, and for every declared user at a start whose declaration of the users changed (before migration 035 none was removed). `createdAt` is to the microsecond. No token/session secret or password hash is returned. Tokens, issued and configured, are rows of the shared account library's table `ponygirls_account_tokens` (migration 035; before it, of `ch_tokens`, which is now a view naming the migration); the server keeps only the SHA-256 of a token's secret, and a configured token's secret stays in its token file.
- `POST /tokens` body `{name,scopes:string[]}` -> `{token:<listed metadata>,secret:string}`. The name is 1 to 128 characters, none of them a control character (else 400 `invalid`; since migration 035, as the WS `MintToken`, which answers a control character `invalid` "invalid token name"; a token that exists keeps its name). Scopes are Chronicle's case-sensitive `Ingest`, `Read`, `Raw`, and `OperateJobs` only with `X-Account-Scopes: all` (else 400 `invalid`); nonempty/distinct, at most 16, Raw and OperateJobs require Read. The token is scoped to the authenticated owner and counts toward the shared100-active-token limit including configured tokens.
- `POST /tokens/{id}/revoke` body `{}` -> `{ok:true}`. Ownership and current browser authority are checked transactionally after the same owner mutation lock used by WS mint/revoke. Unknown/other-owner IDs return not-found; configured tokens are immutable server-side and return forbidden.
- `POST /logout` body `{}` -> `{ok:true}`, removes only the independent browser session, not API tokens.

### Imperative accounts (self-signup, admin enrollment)

Exist only while the server configuration sets `accounts.enabled` (the master switch). With it off — the default — none of the routes below is registered (they answer the same 404 as any unknown path), `POST /login` and the legacy `POST /api/login` take exactly the path above, and accounts created earlier are **suspended, not revoked**: their `ch_users` row is disabled at startup, their browser sessions are ended by that start (no such account is in the directory it installs), their API tokens are refused by the disabled-owner gate but kept, and all of it works again once the switch returns (sign-in is required again). Turning `signup.enabled` or `enrollment.enabled` off never suspends anything.

The wire contract is the shared one: paths, bodies, statuses and error codes are specified in [`shared/service-auth/README.md`](../shared/service-auth/README.md#imperative-accounts-additions-to-v1) and are identical in Haystack and Manure. Summary: unauthenticated `GET /policy`, `POST /signup`, `POST /enrollments/inspect`, `POST /enrollments/redeem`, `POST /recover`; session-authenticated `GET /profile`, `POST /profile/{email,password,totp,totp-required}`, `GET /admin/users`, `POST /admin/users/{username}/{approve,reject,enabled,admin,reset}`, `GET /admin/enrollments`, `POST /admin/enrollments`, `POST /admin/enrollments/{enrollment}/revoke`. The boundary of this section applies unchanged (exact Host/Origin, no bearer credential, no query string, strict JSON at most16KiB, `Content-Type: application/json` and one `X-Account-Actor` on authenticated POSTs). Additional error codes: `totp-required`401, `pending-approval`403, `proof-rejected`403, `weak-password`400, `totp-mismatch`400, `username-unavailable`409, `rate-limited`429; every429/503 carries `Retry-After`. The five routes above keep their exact shapes; `POST /login` additionally accepts `{login,password,totp}`.

Chronicle specifics:

- **Identity.** An imperative user's id, login and display name are its immutable username (`^[a-z][a-z0-9_-]{2,31}$`). It has every right of a configured user (own archive, groups and invitations by id, `Ingest`/`Read`/`Raw` tokens through the routes above) and no other. `UserInfo{id,login,scopes}`, the WebSocket protocol and `chronicle.api` are unchanged; the dashboard reads the admin flag from `GET /profile`.
- **Projection.** `ch_users` stays the effective user directory. A newly active account (approval, signup without approval, redeemed invitation) receives its `ch_users` row and its `ch_owner_targets` row by plain insert in the activating transaction; later password changes and enable/disable update exactly that row. Pending applications have no row. Disabling an account disables the row (tokens gated, archive hidden from group members, sessions deleted); nothing is deleted.
- **Names are never reused.** Signup, invitation and approval refuse a username that equals, ASCII case-insensitively, the id or login of **any** `ch_users` row — configured, disabled, or removed from configuration but retained with its archives, memberships and tokens — besides the reserved names and configured ids/logins. A configured id or login that collides with an imperative account that has been active is a configuration fault: startup fails before writing anything, with the master switch on or off; choose another configured id/login.
- **Login.** A configured login is verified exactly as before. Any other login is decided by the imperative account: wrong password, unknown and disabled accounts answer the same `unauthorized` after one password verification; failed attempts are counted persistently (the failure is committed before the response) and back off. An account whose password lock holds answers as an unknown login does (`unauthorized`, no `Retry-After`) unless the request carries the right password and an accepted TOTP code (`POST /login` only), which signs in (a pending account gets `pending-approval`403 instead, its password counter cleared and the step used, and no session); a request with a code writes the account's row once whatever its factors, and when that write fails it answers `unavailable` 503 with `Retry-After`, whatever its factors, and leaves nothing; the rules are those of the shared module (`shared/service-auth/README.md`, "The lock's answer"). The legacy `POST /api/login` cannot carry a TOTP code: an account that requires TOTP at login, and a locked account, are refused there as `unauthorized`; a pending applicant with the correct password gets `pending-approval`403, as generated `Failure` bodies.
- **Limits.** Both login routes take the sign-in limits above, in both modes. The other unauthenticated operations, which exist while the switch is on: `POST /signup`, `POST /recover` and `POST /enrollments/redeem` each take a slot of their own route class (10 requests a minute per client and class, the same client rule) and derive a password in the same credential gate (two at a time, a queue of16, 503 beyond); a sign-up also takes a slot of its success quotas (5 per client a day, 20 in all an hour), which a sign-up that does not succeed gives back. `POST /enrollments/inspect` takes a slot of its own class and does no password work. `GET /policy` takes no slot. The WebSocket's operations need a session cookie and verify no password. Who may forward: a connection from a loopback address is taken to be the local reverse proxy, so its `X-Forwarded-For` is believed. An edge that forwards to the loopback listener must overwrite any forwarding header a client sent (the shipped proxies set it to the client's address), and the backend port must not be reachable by untrusted local users, who could otherwise choose their window.
- **Audit.** Signup, approval, rejection, enrollment, reset, recovery, lock, credential and admin changes are logged after commit as `account security event=… actor=… target=… outcome=… clientAddress=…`; no secret, e-mail address, code or request body is logged.

Authenticated settings/use refreshes cookie persistence. No account response/receipt/browser storage contains a generated bearer secret after the issuing response. The HTTP mint endpoint has no request-ID receipt or automatic retry: a lost acknowledgement is an **uncertain outcome**. Refresh the token list, identify/revoke the newly issued token and deliberately mint a replacement; never silently resubmit. Existing WS payload-bound receipt and replay semantics below are unchanged. Configured tokens are changed only through configuration reconciliation, not runtime revocation.

## WS operations
`Hello`, `Ping`, `Pong`, `Whoami`; reads `Search(SearchQuery)`, `GetSession`, `GetChunks(offset,limit)` (Result.Chunks: chunks,total,offset), `GetMessages(offset,limit)`, `GetRaw`, `Related(limit)`, `Facets(filter)`, `IngestStatus(offset,limit)`; browser-only mutations `RetryJob`, `MintToken`, `RevokeToken`, `CreateGroup`, `Invite`, `AcceptInvite(confirmSharing=true)`, `RemoveMember`, `LeaveGroup`, `DeleteGroup`, `Purge`, `Logout` (a token with OperateJobs reaches `RetryJob` and `ApplyRetryFailed` only through `POST /api/jobs/v1`); management `ListTokens`, `ListGroups`, `Receipt(mutationId)`. Result ADT branches are defined in model. Every request has UUID requestId; mutating receipts bind requestId to operation payload, changed replay conflicts. Mint returns secret exactly once; receipt lookup/replay returns token metadata with null secret (revoke/remint after uncertain outcome). Scopes `Ingest`, `Read`, `Raw`; Raw requires Read. Groups grant direct nontransitive read-only sharing. Owner must delete group rather than leave. Missing/unauthorized IDs indistinguishable. Search modes never silently degrade. Offset >=0, limits 1..100, transcript message page <=100 and cut by its byte bound (see "Oversize guards"); all results bounded. Receipt is Result.Mutation; errors Result.Error(Failure(code,message)).

MCP tools: `search_sessions` (query,mode lexical|semantic|hybrid, project/gitBranch/after/before/tags, sessionIds/producerSessionIds, limit/offset), `get_session` (sessionId or producerSessionId), `get_chunks` (sessionId or producerSessionId,offset,limit), `get_messages` (sessionId or producerSessionId,offset,limit), `read_message_context` (sessionId,view,anchor,beforeBytes,afterBytes), `related_sessions` (sessionId,limit), `list_facets` (same filters and scope), `search_tags` (required query; same filters and scope; limit/afterTag), `ingest_status` (offset,limit), `whoami` (no arguments). Outputs share application generated result codecs inside MCP text content. `search_tags` reuses `Result.Facets` with only `tags` populated; its empty `projects` and `branches` arrays are intentional, not evidence those values are absent. The tag catalog itself requires no additional browser operation or model version.

## Ingestion
Source key = authenticated owner + collectorNamespace + discoveryRootId + format + producerSessionId + nullable subagentId; namespace persistent across collector restarts, discoveryRootId stable across root rescans. Owner is NEVER supplied. expectedRevision=0 for new source; CAS increments by one. Revisions are 32-bit: a source at revision 2,147,483,647 takes no further one, and `/api/ingest` or a part-upload open on it is 413 `too-large` before anything is written. requestId persists through retries; same payload same receipt, changed payload conflict. digest is SHA256 over UTF-8 file contents concatenated in files order (each file separately has sha256); files are relative logical paths, exact permitted JSONL UTF-8 bytes. Max defaults: 8MiB HTTP body, 16 files, 4MiB/file, 10000 messages. Messages preserve parent IDs, role and recordIndex referring to original JSONL record; display text follows the NUL projection below. Completion is Quiescent or Closed (not assistant-turn completion). Metadata missing fields null. No real source content in development tests. Upload acknowledgement means raw revision+durable job committed, not searchable yet. A newer archive head terminalizes unfinished older jobs as Failed/error `superseded-revision` and fences their workers, except a job that is Running with a valid lease: it keeps its claim (renewal, checkpoints, progress) and may publish the generation of its own revision; every other authority check (live owner, target/profile/epoch, live source, immutable revision binding, job/run/fence/lease) still applies. One job per source and profile runs at a time: the head job is not claimable while an older job is Running, becomes claimable when that job ends, and the next claim terminalizes an older job whose lease ended as `superseded-revision`. A job of an older revision never returns to the queue: a retryable failure or a large-job deferral that would requeue it ends it `superseded-revision`. Publication is monotonic: a job never replaces the published generation of a newer revision (it ends `superseded-revision` and its publication rolls back), so the default view is the newest published revision. A server start terminalizes every unfinished older job, Running ones included: their leases belong to the previous process. Older Complete jobs/generations remain available to pinned views. RetryJob for a superseded revision or obsolete model profile returns conflict, never a receipt for work that cannot run. Current-head AND current target-profile eligibility are checked under owner/target→source→job locks. A retained target that is not executable by this deployment rejects NEW ingestion and retry with `unavailable` before mutation; it is never silently queued under the new model's identity. A freshly authorized, payload-bound committed ingest receipt remains observable without an executable target. Collectors retain/retry pending uploads until a fresh confirmed owner rebuild establishes the current target. Startup preserves existing targets (including opaque targets inherited from pre-owner-target archives); only genuinely new configured owners seed current.

### Historian summary sources

`SourceFormat.Historian` uses this same ingestion, identity, revision-CAS, durable-job, indexing and read/ACL contract. One episode is one source within an approved destination/credential stream: an opaque `collectorNamespace` derived from that binding, journal UUID `discoveryRootId`, episode UUID `producerSessionId`, and null `subagentId` remain stable across its uploads. A changed destination or bearer starts a distinct source stream; an Ingest-only credential cannot establish owner continuity for reusing remote heads. Old queued work is never retargeted or backfilled. Producer-local episode revisions are distinct from the server's acknowledged archive revision.

The producer submits one normalized `historian` role message (`id=episode`, `recordIndex=0`) with the episode title, kind, status, claims with section/basis and citation references, and coverage notices. Raw `episode.jsonl` preserves the structured episode, generator metadata, claims and evidence references/metadata, never underlying evidence text bodies. These are historical model interpretations, not verified current state. The backend validates and stores generic JSONL/provenance; it neither parses a separate Historian domain nor follows evidence references. Archive/Activity format expressions and hints include `historian`; existing indexing policy, eligibility and authorization are unchanged.

### Oversize guards

A stored revision is bounded only by what stored it: one request (`maxBodyBytes`, up to 512 MiB) or a part upload (`maxFileBytes`, "Part uploads"); the reads and the indexing of a revision never hold more than these bounds:
- `GetRaw` of a revision whose raw files exceed `maxRawReadBytes` (UTF-8 bytes, known before anything is built) answers `too-large`; the bytes stay retained and exact, but `GetRaw` does not return them (the raw download endpoints do, "Raw downloads"). "A positive revision pins historical bytes" holds for every revision within the bound. The default bound equals `maxBodyBytes`, so nothing `/api/ingest` accepts becomes unreadable by default.
- A message page (`GetMessages`, MCP `get_messages`, which is also byte-admitted as before) holds the longest prefix of its at most `limit` messages whose stored values fit 64 MiB, and always at least one message while `offset < total`. A page holds fewer than `limit` messages before the end exactly when the byte bound cuts it: continue at `offset + messages.length` (not `offset + limit`); the end is `offset + messages.length == total`, never a short page. `total` is unchanged. The CLI reads every page of several messages: it accepts WebSocket answers up to 6 × 64 MiB + 1 MiB (403,701,760 bytes; the server's JSON escapes U+007F–U+009F in six bytes, which the jsonb measure counts as one or two) and MCP responses up to 7 × 64 MiB + 1 MiB (470,810,624 bytes), and refuses a larger answer — possible for a page of one message whose stored value alone exceeds 64 MiB — before reading more than its bound.
- Indexing holds one window of a revision at a time, whatever the revision's size (streamed indexing): a job reads its messages by position in short transactions, keeps each window's accepted annotation and embedding parts as its durable checkpoints (not in memory), and then publishes from those checkpoints in bounded committed batches into a staged generation that no read reaches, switching the source to it in one short transaction. `maxIndexingBudgetBytes` bounds one window and one message, not the job: a window whose pieces would hold more than `pieces · (8·d + 13312) + ContextSpans · 256` bytes (`d` embedding dimensions), or a message whose decode would take more than 7 times its stored text, ends the job `Failed` with error `index-budget-exceeded` and failure stage `Embedding`, terminally, before the window is embedded or the message fetched (a valid annotation that cuts its fragments into many pieces or Context spans; a message above `maxIndexingBudgetBytes / 7` bytes of stored text). No job is refused for the size of its revision. The job keeps its attempt count, is visible in `IngestStatus`, Activity and MCP `ingest_status`, and `RetryJob` reaches the same verdict until the budget or the dimensions change. Jobs that an earlier release ended `index-budget-exceeded` for their whole size stay so (nothing is retried automatically); `RetryJob` indexes them, and so does the source's next upload, which queues an ordinary job. A message above 8 MiB of stored text is fetched and decoded under the same one-at-a-time admission as a large ingest. One lane at a time holds the large-job permit, which a job of more than 100 windows needs: it shares lane time, not heap. A job's heap is bounded by its window, its decision (`annotation.maxResponseBytes`), one embedding part, one statement batch (at most 500 rows and 8 MiB), the carry between windows (at most 16 KiB of JSON) and the message being decoded (about 7 times its stored text while it is decoded, 2 times while a window stands inside it). The publication becomes visible only at its switch: before it, no search, Archive, Activity, tag or content read reaches the staged generation, and an explicit content view of it is `not-found`; a crashed or interrupted publication is continued by the same job's run, and one no run will continue is deleted by the background upkeep. After the switch the search rows of the replaced generation are deleted in bounded statements, and so are the derived rows of the generations an accepted explicit rebuild retires at that switch (their pins answer `indexed-view-retired` from the switch on); the background upkeep completes what a crash leaves; until PostgreSQL vacuums deleted search rows they cost semantic search time in an embedding space of the form `piece`, whose vector index holds the search rows (in one of the form `text` it holds each owner's texts, and "Indexed search and count scope" says what costs a scan there). The session stays readable and searchable throughout: pages, `LocateMessage`, context, Find and Archive search read stored rows and never decode it. `maxSmallJobBudgetBytes` is retired: still accepted (positive) so existing configurations start, it has no effect, and a server that finds it logs one warning at start.
- An append publishes only its tail (incremental publication): when a source's new revision continues the epoch of its published revision, the job indexes the windows from that publication's last window on and publishes them as the next version of its generation: a new generation (a new `ContentView` pin) that shares the earlier pieces, passages, spans and Context spans with the published one (their chunk and passage IDs persist across such revisions), and rewrites only the pieces of the passage open at that window whose metadata the new windows change: by default all of that passage's earlier pieces when its final summary or tags change, under a finite metadata horizon those of at most that many windows ("Problem-context passages"). It reads exactly as a full publication of the same content up to chunk and passage IDs; earlier pins read exactly as before. Limit: append publication work = the addition plus the passage still open at the cut (clone: p99 20 windows / 1,210 pieces, max 64 windows / 3,858 pieces); the open passage's pieces are written again when the new windows change its summary or tags. A full publication (a new epoch, a legacy revision, an explicit rebuild, `indexing.incrementalPublication` false, the first publication of a session published by an earlier release or under another `indexing.metadataHorizonWindows`) starts a new lineage. Server JSON `indexing` takes optional `incrementalPublication` (default true) and `metadataHorizonWindows` (1..2147483647, default 2147483647: every piece its passage's final metadata); neither is part of the index profile.
- Purge makes a source's content unreachable at its commit. Revisions stored per revision are deleted at the commit; the shared rows of revisions stored append-only (an epoch: messages by position, raw by byte offset) are deleted by a later pass of the server's background upkeep, and an epoch that an ingest in flight still holds waits for a later pass. In an embedding space of the form `text` ("A change of the embedding space") a vector is of an owner's text and of no one source: the vectors of a purged source's texts to which no other piece of its owner refers are erased by the next pass of the same upkeep that reaches them, is granted that owner's lock and succeeds, unless the owner has published the text again by then, which keeps its vector for the new piece. No time is promised for either: a pass begins 60 s after the one before it ended, and the 60 s are no bound of the deletion or of the erasure. While no piece of the owner refers to such a vector, no read is answered from it: it is no hit and gives no piece its distance.

### NUL display projection (all API ingesters)

Valid JSONL may encode U+0000 as `\u0000`. Raw file content, its SHA256, the source digest, and record provenance remain unchanged. Before archive persistence or any fragment/index derivation, each U+0000 in message text and human-readable metadata (title, project, gitRemote, gitBranch, gitCommit, producer, model, tags) becomes the literal six-character text `\u0000`. Tabs, newlines, other previously accepted Unicode controls and scalar Unicode remain unchanged. Transcript reads and all derived spans address these archived normalized UTF-8 message bytes, not decoded text from raw JSONL. Literal backslash escapes already in input are not changed; raw records are the fidelity source when these display representations coincide.

Source identity and receipt payload hashes bind the ORIGINAL request, before display projection. Retrying the same requestId and unchanged pending payload returns the exact receipt; changing original NUL text to a literal escape with the same requestId conflicts even when the display projection matches. A part upload's declaration is bound otherwise, after its display projection ("Part uploads"). No collector/spool rewrite, API version change, migration or reindex of previously accepted data is required.

U+0000 is unsupported in source/message/parent IDs, file paths, metadata workdir, digests, roles and timestamps and returns `invalid`/HTTP400 (existing format validations still apply). Unpaired UTF-16 surrogates in request strings are unsupported non-scalar Unicode and return `invalid` rather than reaching PostgreSQL (collectors from the part-upload release on replace them with U+FFFD in derived message text and metadata, leave raw content unchanged and refuse identifiers holding one locally). This does not reject other previously accepted controls in opaque IDs or POSIX paths.

Start times (owner decision Q282; no wire change, 1.9.0): `metadata.startedAt` is an instant that the time filters of search compare, which is an ISO-8601 instant with a year written as the four digits `0001` to `9999`, an offset under 16 hours and no second 60 with a fraction of a microsecond or more. `/api/ingest` and the open of a part upload refuse any other instant `invalid`/HTTP400 (`start time out of range`); earlier releases admitted every instant the JVM reads (`java.time.Instant.parse`). `metadata.endedAt` and a message's `timestamp` are not bound by this. A session stored with a start outside that domain keeps it as it was stored. To the filters `after` and `before` of `Search`, `Facets` and the tag catalog (the MCP tools `search_sessions`, `list_facets` and `search_tags`) it is a session without a start: it passes neither bound, and no read fails for it. A bound outside the domain is `invalid` (`time filter out of range`); it was `unavailable`, the failure of the store's statement, before. The archive expression's `after:` and `before:` compare the last timestamp with instants of any year and offset, as before.

### Part uploads (additive in 1.9.0)

For sessions above what one `/api/ingest` request carries. Bearer ONLY, Ingest scope, no query string, Origin as for `/api/ingest`; bodies and answers are the generated `UploadOpen`, `UploadPart`, `UploadLimits`, `UploadState` and `IngestReceipt`; every error is a JSON `Failure` with a non-2xx status. Every body bound is checked against `Content-Length` before the body is read and enforced while reading. Digests, chains and part hashes are lowercase hex; byte sizes are i64 (decimal strings on JSON).

- `GET /api/ingest/uploads` (no body) -> `UploadLimits`: the capability probe. A server without part uploads answers this path 404 without a `Failure` body; this API never does.
- `POST /api/ingest/uploads` `UploadOpen` (at most 64 KiB, or a smaller `maxBodyBytes`) -> `UploadState`. The open declares the complete resulting revision: `digest` (SHA-256 of the whole raw), `rawBytes`, `messageCount`, `messageChain` (message chain v1 of the stored messages), completion, redaction flag and metadata (each metadata string and `rawPath` at most 4,096 UTF-8 bytes). The human-readable metadata strings may hold U+0000 as those of `/api/ingest` may: the declaration is stored after the NUL display projection, and the committed session holds what `/api/ingest` stores of the same metadata; `base` names the head (its digest, raw bytes, message count and chain) for an append, which then sends only what follows the head. `requestId` with its declaration is the intent: replaying the same open answers its live attempt, after the commit its `Committed` state with the receipt, and after an expired, aborted or failed attempt a new attempt (`receivedParts` 0); another declaration under the same `requestId` is `conflict`. Declarations are compared as they are stored, after the display projection: one that has the literal six characters `\u0000` where the other has U+0000 is the same declaration (`/api/ingest` binds the original request and answers `conflict` there). `expectedRevision` is the head (CAS, `conflict`); a `base` that is not the head is `base-mismatch` (no attempt). Declared raw bytes above `maxFileBytes` or messages above `maxMessages` are `too-large`. Another live attempt of the source, or 8 live attempts of the owner, is `upload-busy`.
- `GET /api/ingest/uploads/{id}` -> `UploadState`. An unknown attempt, or another owner's, is 404 `not-found` with a `Failure` body.
- `POST /api/ingest/uploads/{id}/parts` `UploadPart{ordinal,sha256,raw,messages}` -> `UploadState`. Ordinals count from 0: an accepted ordinal sent again with the same `sha256` answers the current state, with another `sha256` `conflict`; an ordinal beyond the next one is `conflict`. `sha256` = SHA-256(`chronicle.upload-part.v1` ‖ 0x00 ‖ u64be(UTF-8 length of raw) ‖ raw ‖ u32be(message count) ‖ m(x₁) ‖ … ‖ m(xₙ)) with m of message chain v1, else `invalid`. `raw` is whole JSONL lines (empty or ending with a newline), each non-empty line one JSON value; messages follow the rules of `/api/ingest`, `recordIndex` counts records over the whole revision (base included), and a `parentId` may name a message or raw record id of the base, of any part or of a later part (the commit requires all resolved). A part body is at most `maxPartBytes` (8 MiB); a part of exactly one record may be up to `maxLargePartBytes` (4 × `maxRecordBytes` + 1 MiB) with an announced `Content-Length`, and waits for admission like a large `/api/ingest` body (one at a time; 503 `unavailable` after 30 s, retry). A record — a non-empty line as `/api/ingest` counts records, split at LF, CRLF or a bare CR — above `maxRecordBytes` is 413 `record-too-large`, whose message names the record, its size and the limit; every other bound is 413 `too-large`. Among them, record counts and indexes being 32-bit: a revision holds at most 2,147,483,647 records, its base included, and the part that would pass that is 413 `too-large` before anything of it is stored, its message naming the limit and the count the part would reach (a record takes at least two bytes, so this needs at least 4 GiB of raw); an attempt holds at most ceil(`maxFileBytes` / 1 MiB) + 1,024 parts, and never more than 2,147,483,647; raw bytes are bounded for every `maxFileBytes` up to the largest i64. Neither adds a code, status or field: collectors see them as any other 413 `too-large` of a part. The lease, `expiresInSeconds` (3,600 s), restarts with each accepted part; after it parts and the commit are `upload-expired` (open again).
- `POST /api/ingest/uploads/{id}/commit` (empty body) -> `IngestReceipt`. The digest, raw bytes, message count and chain computed from the base and the parts must equal the declaration, every `parentId` must be resolved and every `recordIndex` below the record count; otherwise 409 `content-mismatch` and the attempt ends `Failed` (`UploadState.failure`), so send a replacement (no `base`) under a new `requestId`; an attempt that an earlier server staged past 2,147,483,647 records ends so too. An attempt that an earlier server opened at revision 2,147,483,647 ends `Failed` with failure `too-large` (413). Then the revision CAS and the switch: the revision, its durable job and its receipt become visible together, as for `/api/ingest`; a replay answers the same receipt.
- `POST /api/ingest/uploads/{id}/abort` (empty body) -> `UploadState`: `Aborted`, or the attempt's final state (`Committed` with its receipt when its commit won).
- Parts are durable when acknowledged but unreachable to every reader until the commit. The server deletes the staged content of attempts that ended (in the background: at the latest by a later pass of the same upkeep as after a purge, for which no time is promised) and forgets them 7 days later; committed attempts are kept like receipts. Purge ends the source's live attempt first: its later parts and commit are 410 `gone`. `/api/ingest` on a source with a live attempt is 409 `upload-busy` (collectors before part uploads report it as `cas-conflict`).
- New statuses: `base-mismatch`, `upload-busy`, `content-mismatch`, `upload-expired` 409; `record-too-large` 413. Optional server key `maxRecordBytes` (default 33,554,432; 1,048,576..134,217,728); `UploadLimits.maxRawBytes` is `maxFileBytes`.
- **Deployment:** deploy this server before collectors with `uploadProtocol = "parts"`: a collector in front of an older server pauses its uploads, with nothing lost, until the server is upgraded or the collector is set to `uploadProtocol = "whole"`. Rollback: set every collector to `whole`, stop the server, run `scripts/down-025-uploads.sql` (read-only preflight, then `mode=apply` with the confirmation it names), deploy the previous server (a rollback that is closed once an embedding space of the form `text` is registered: `docs/operations.md`, "Vectors of a `text` space", "The one-way step"); revisions committed through parts stay.

### Raw downloads (additive in 1.9.0)

A revision's raw files of any size, in bytes, for the CLI and a browser's download manager. Browser session cookie ONLY, exactly as `GetRaw` (Read and Raw scope, which every browser session holds): no query string, no `Authorization` header (a bearer token, also one with Raw scope, is `forbidden`), at most one `Cookie`, session cookie (of the mode's name, above), `Origin` and `Host`, `Host` the configured origin's authority, `Origin` optional (a download navigation sends none) but exact when present. Every error before the body is a JSON `Failure` (`Cache-Control: no-store`) with a non-2xx status, on every path under `/api/raw` (a server without this API answers 404 without a `Failure` body).

- `GET /api/raw/{sessionId}` -> `RawManifest` of the archive head at the time of the request; `GET /api/raw/{sessionId}/{revision}` -> `RawManifest` of that revision (decimal, at least 1). `RawManifest{sessionId,revision,files:[RawFileInfo{index,path,sha256,bytes}]}` lists the revision's files in their order from index 0, as `GetRaw` returns them. `sha256` is the lowercase hex SHA-256 of the file's bytes, `bytes` its size (i64, a decimal string on JSON).
- `GET /api/raw/{sessionId}/{revision}/{file}` -> the bytes of file `file` (decimal, from 0): 200, or 206 for a range, with `Content-Type: application/octet-stream`, `Content-Length`, `Content-Disposition: attachment; filename="chronicle-<sessionId>-r<revision>-f<file>.jsonl"`, `ETag: "sha256:<sha256>"` (strong: revisions are immutable), `Repr-Digest: sha-256=:<base64 of the SHA-256>:` (RFC 9530, of the whole file also on a 206), `Accept-Ranges: bytes`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
- `Range` (at most one header): exactly one range `bytes=FIRST-LAST`, `bytes=FIRST-` or `bytes=-SUFFIX` -> 206 with `Content-Range: bytes FIRST-LAST/TOTAL`, LAST clipped to TOTAL−1 and a suffix longer than the file meaning the whole file. A range with no byte in the file (FIRST ≥ TOTAL, a zero suffix, any range of an empty file) -> 416 `range-not-satisfiable` with `Content-Range: bytes */TOTAL`. Several ranges, another unit or any other syntax (LAST < FIRST included) -> 400 `invalid`. `If-Range` (at most one) not equal to the ETag -> the range is ignored: 200 with the whole file.
- Statuses before the body: 400 `invalid` (query string, malformed session id, revision < 1, file or range syntax), 401 `unauthorized` (no or expired session), 403 `forbidden` (bearer, foreign Origin or Host, ambiguous headers), 404 `not-found` (session, revision or file absent or not visible, indistinguishable), 416, 503 `unavailable` with `Retry-After: 5` when all four download permits are taken (a manifest takes none).
- The server pins the revision and file in one repeatable-read transaction, then reads the bytes in windows (4 MiB of an epoch revision, 16 MiB of any other), each in a short transaction of its own that checks the browser session, the session's visibility and the revision again, and reads the next window only after the previous one was written. Appends and replacements never change a pinned revision's bytes. A purge, a removed sharing, a logout or a disabled account stops the download at the next window; after the first byte any failure ends the response and closes the connection: the client receives fewer bytes than `Content-Length`, never other bytes. A permit is returned when the response ends, fails or the client disconnects. No resume beyond what `Range`/`If-Range` give a client.
- `GetRaw` is unchanged: below `maxRawReadBytes` it returns the revision whole, above it `too-large`; these endpoints have no size bound.

### Job operations for tokens (additive in 1.9.0)

A bearer token given the account-plane scope **OperateJobs** (with Read) can list its owner's indexing jobs, retry one and run Retry failed — nothing else. No existing token, configured default or migration has it: it is given to a configured token by naming it in `staticTokens[].scopes` (and removed the same way; reconciliation at start follows configuration) or chosen for a token issued in Settings / by `chronicle tokens mint` with the account header above. It is stored as the scope `OperateJobs` of the token's row in `ponygirls_account_tokens`, after its typed scopes (migration 035; before it, as `ch_tokens.operate_jobs`); typed values (`TokenInfo`, `UserInfo`, WS `ListTokens`/`Whoami`, MCP `whoami`, receipts) carry the token's typed scopes only, so a WS `MintToken` cannot request it.

`POST /api/jobs/v1`, body a generated `ClientEnvelope{requestId,operation}`, answer 200 with a generated `ServerEnvelope{requestId,result}`. In order:
1. no query string; `Origin`, when present, the configured origin; no cookie; `Authorization: Bearer`; `Content-Type: application/json`;
2. a credential without OperateJobs (unknown, revoked or disabled owner: 401 `unauthorized`) is refused 403 with exactly `{"code":"forbidden","message":"browser session required"}` — the answer a bearer gets for a mutation everywhere else — before the body is read;
3. one of 2 process-wide permits for the request's lifetime, else 503 `unavailable` "job operations busy" with `Retry-After: 5`;
4. a body of at most min(`maxBodyBytes`, 64 KiB) that decodes as `ClientEnvelope`, else 400/413;
5. the operation must be one of `ActivityJobs`, `RetryJob`, `PreviewRetryFailed`, `ApplyRetryFailed`; any other — including one added later — is refused 403 with the same body, before dispatch;
6. dispatch to the browser's implementation: ownership from the token's owner only (another owner's job is `not-found`), the owner's mutation lock, the payload-bound request-ID receipts (same ID and payload replay the stored result; another payload `conflict`), `Jobs.retry` eligibility and Retry failed's preview/selection-hash/`confirm` rules unchanged. A token's mutation re-checks, after the owner lock, that the token is still unrevoked with OperateJobs and an enabled owner (else 401). A stored Retry failed `conflict` is a `Result.Error` in a 200 envelope, as on the WebSocket; raised failures are `Failure` bodies with the usual statuses;
7. any other method or path under `/api/jobs/v1` is 404 with a `Failure` body. A server without job operations answers 404 without one.

Limits per owner (shared by all its tokens) and operation, in fixed 30-minute windows, in memory (a restart resets them; browser sessions are never counted): 120 `ActivityJobs`, 20 `RetryJob`, 6 `PreviewRetryFailed`, 2 `ApplyRetryFailed`. Each charge is one atomic per-owner, per-operation step taken before any effect — reads before their transaction, mutations only when they execute (an exact replay of a stored result is free) — and every fresh attempt counts whatever its outcome. A spent budget is 429 `rate-limited` "job operation limit reached" with `Retry-After` (seconds to the window's end); nothing ran, so it is definitive. A window opens at the first charge after the previous one ended: at most N per window, at most 2N in any 30 minutes.

The preview's answer counts the jobs Retry failed would re-queue (`counts.eligibleCurrentFailed`) and carries `X-Chronicle-Windows-To-Annotate: unknown`: the windows they still have to annotate are not computed (a Failed job keeps only its last run's window count, none when it failed before counting, and which windows reuse accepted work is known only once their content is windowed again).

Audit: the receipt row (`ch_mutations.token`) names the token that executed the mutation first (a replay never changes it; NULL for a browser session); after commit the server logs `jobs operation operation=<RetryJob|ApplyRetryFailed> owner=<id> caller=<token id> request=<id> replay=<true|false> actor=<token id|browser> outcome=<receipt|retried=<n>|<code>>`, no secret.

CLI: `chronicle jobs`, `jobs retry`, `retry-failed preview|apply` (and `rpc`/`call` with these four operations) use this route with `--auth bearer`; `auto` keeps the human session. A lost or unrecognized answer to a mutation is uncertain: run the same command with the same `--request-id` to read the stored outcome; it is never applied twice.

## Server JSON config

The optional `indexing` object includes [per-account indexing policy](../docs/indexing-preferences.md), independent of worker capacity and model profiles.

`listenHost`, `listenPort`, `allowedOrigin`, `secureCookies`, `jdbcUrl`, `databaseUser`, `databasePasswordFile`, `users` (array `{id,login,passwordHashFile,enabled}` plus optional `admin`, default false; ids distinct and logins distinct, an `id` of 1 to 128 characters without U+0000 and a `login` of 1 to 128 characters without control characters, for every user, enabled or not: another configuration is refused, `config`, and so is a start that is declared such a user), optional `staticTokens` (array `{id,userId,name,scopes,tokenFile}`; scopes nonempty, distinct, from `Ingest`, `Read`, `Raw`, `OperateJobs`, Raw and OperateJobs require Read), optional `accounts` (below), `maxBodyBytes`, `maxFiles`, `maxFileBytes`, `maxMessages`, optional `maxRawReadBytes` and `maxIndexingBudgetBytes` ("Oversize guards"; the retired `maxSmallJobBudgetBytes` is accepted without effect), optional `maxRecordBytes` ("Part uploads"), `sessionTtlSeconds`, `annotation` (`endpoint,model,revision,credentialFile,timeoutSeconds,maxResponseBytes`), `embedding` (same plus `dimensions,queryPrefix,documentPrefix,sendDimensions`). `sessionTtlSeconds` remains a required positive legacy-shape input but imposes no server timeout or cookie policy. Keys are required except public-config `sendDimensions`, whose omission explicitly means false for existing config files. `dimensions` is the expected response/index dimension (1..4000); `sendDimensions` independently opts into the OpenAI request's optional dimensional truncation parameter. Native fixed-dimension endpoints commonly reject that parameter: use false, not a fabricated model revision. Byte sizes `maxFileBytes`, `maxRawReadBytes`, `maxIndexingBudgetBytes` and `maxSmallJobBudgetBytes` are 64-bit integers; `maxBodyBytes` (at most 512 MiB) bounds one request held in memory. `maxRawReadBytes` defaults to `maxBodyBytes` and is 1..536870912 (PostgreSQL cannot build a value of 1 GiB, and the JSON response doubles it); `maxIndexingBudgetBytes` defaults to 2147483647 and is at least 1 (one window and one message, "Oversize guards"); `maxSmallJobBudgetBytes`, retired, is optional and when present at least 1, without effect. None of these keys is part of the index profile: changing one queues no work. No HTTP400 retry or automatic model fallback occurs. New generated configs should always provide the flag. Password files contain PBKDF2-SHA256 string from password helper, DB/model credentials single-line files. Index execution uses only the configured current context-aware policy; there is no retained annotation-model registry or Legacy/P1 executor. An existing target of another annotation identity than the deployed profile's (another annotation model, revision, request policy or passage algorithm) requires a fresh confirmed owner rebuild, or the explicit switch below, not automatic startup retargeting or a global maintenance switch. A target that differs from the deployed profile in the embedding space alone is moved by the start itself ("A change of the embedding space" below).

`databaseLimits` holds the eight required database limits (`shared/service-runtime/README.md`), optional `requestConnections` and `backgroundConnections` (set together or omitted; the process's one connection pool, restart-robustness spec §5: omitted, `maxConnections` − 2 halved from `maxConnections` 8 up, e.g. 12 → 5 + 5, and below 8 one shared admission of `maxConnections`; set, request ≥ 1, background ≥ 3 and together ≤ `maxConnections` − 2; anything else is a `config` failure) and optional `startWaitMs` (default 120000, 1000..3600000; anything else is a `config` failure): `serve`, `serve-standby` and `migrate` wait up to that long for PostgreSQL to accept queries before they start, printing `chronicle database-wait code=jdbc-<SQLSTATE>` once when the wait begins and `chronicle database-wait ready seconds=<n>` when it ends; at the bound the start fails with `chronicle failure stage=database-wait code=jdbc-<SQLSTATE> error=JdbcFailure message="database-wait-timeout"` (exit 1). A refused login, an unknown database or a missing credential fails at once.

`accounts` (imperative accounts; absent = off): `{enabled, keyFile, signup:{enabled,requireApproval,maxUsers}, enrollment:{enabled,ttlSeconds}, issuer, reservedUsernames}`. `enabled` is the master switch and the only required member of a present object; it is never derived from the creation flags, and `signup.enabled` or `enrollment.enabled` without it is a configuration fault. Omitted members default to off: `signup.enabled=false`, `signup.requireApproval=true` (a self-registered account stays pending until an administrator approves it), `signup.maxUsers=100` (1..1000, counts every imperative row including pending ones), `enrollment.enabled=false` (administrator invitations; credential resets follow the master switch), `enrollment.ttlSeconds=86400` (300..604800), `issuer` = `Chronicle (<host of allowedOrigin>)` (1..64 printable characters without `:`; shown by authenticator apps), `reservedUsernames=[]` (refused in addition to the built-in reserved names). With `enabled=true`: `keyFile` is required, an absolute runtime path outside `/nix/store` holding the base64url encoding (43 characters, no padding) of 32 random bytes that encrypts TOTP secrets at rest; at least one enabled user must have `admin: true` (approval, enable/disable, admin flags and credential resets need an administrator, and a configured one is the break-glass path). `users[].admin` does not enable imperative account administration while the switch is off. An explicit `null` for any of these members is rejected. Rebuild and deploy the server before adding the object: an older binary ignores it.

## Error/close vocabulary
`unauthorized`: revoked/expired browser session or disabled user (terminal WS4401); `version-mismatch`: unsupported Hello versions (terminal4406); `protocol-error`: malformed text/frame/handshake or unexpected Pong (terminal4400); `forbidden`: request-level missing scope/browser-only denial (NOT connection-terminal); `invalid`: fields/pages; `conflict`: payload-bound receipt or revision CAS; `not-found`: missing OR unauthorized entity; `unavailable`: model/profile failure, never lexical fallback; `embedding-held`: a semantic or hybrid `Search` (the dashboard socket's operation, MCP `search_sessions`) while the embedding service reports another model than the index was built with (a hold; reported identities only), refused before any embedding request is sent, nonterminal, and the server answers no other mode than the one asked. Only the command-line client's `search` without `--mode` then asks again, once, in the lexical mode, by this code alone (`cli/README.md`). A query embedding whose answer is refused for its stamp, with no hold, is `unavailable`; `ArchiveSearch` answers every failed query embedding `unavailable`; `embedding-change`: a semantic or hybrid `Search`, and an `ArchiveSearch` with a text operand in such a mode, while a session that the reader may read is still to be embedded again after a change of the embedding space, with the message `semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: <embedded> of <embedded+pending> sessions that you can read are embedded; word search is not affected` (the two numbers are the reader's progress, "A change of the embedding space" below), refused after the query was embedded (a query embedding that is held or fails is answered as it is at any time, whatever is pending), nonterminal, and the server answers no other mode than the one asked. Only the command-line client's `search` without `--mode` then asks again, once, in the lexical mode, by this code alone (`cli/README.md`); `gone`: purged source; `indexed-view-retired`: an authorized exact generation pin whose derived payload was retired by an accepted explicit rebuild (nonterminal; never redirected); `range-not-satisfiable` (HTTP 416, raw downloads only): no byte of the requested range lies within the file. Exact Origin is checked BEFORE upgrading; same-origin absent/expired cookie upgrades then receives typed unauthorized plus4401 so browsers can distinguish authentication failure from network failure. Hello deadline10s, server Ping every20s with10s matching-pong deadline. Missing either liveness deadline closes with1013 (Try Again Later), which permits bounded automatic replacement after a pause or transient network failure; it is not a terminal protocol or authentication verdict. Malformed frames/unexpected Pong remain4400, revoked/expired credentials4401, and unsupported versions4406. Cookie expiry/revocation checked each operation and heartbeat. Authentication-store failures are availability failures (retryable WS1013), not evidence of expired credentials; only an actual unauthorized verdict closes with4401. Temporary reconnects clear protected views while checking the existing cookie rather than presenting them as a rejected login. A request-level Whoami failure offers an explicit session retry without requiring credentials.

Operation record: for an operation sent over the browser WebSocket (after `Hello`; not `Ping`/`Pong`) and for an MCP `tools/call` of a tool of the catalog, the server logs `client operation transport=<browser|mcp> operation=<operation type, e.g. ArchiveSearch|tool name> outcome=<ok|failure code> millis=<duration> user=<id>` when the operation ended with a failure, or took at least 1 second; a successful operation that took less leaves no line. Recorded as failures also: a browser operation refused because its socket's queue of operations is full (`unavailable`), and a `tools/call` of a catalog tool with arguments the server refuses (`invalid`; the answer is the JSON-RPC error -32602). `millis` is the time of the operation's execution: the time it waited in its socket's queue behind earlier operations is not in it (the ordinary operations of one socket run one after another). The outcome is the operation's: a reply that is then not delivered because the session was revoked meanwhile is not recorded as a failure. The line holds nothing of the operation's content (no expression, query or message text) and no secret. No line: the MCP-test operations (`McpTestTools`, `StartMcpTest`, `ReadMcpTest`, `CancelMcpTest`), whose answers are read after the operation returns, and the tool calls of an MCP-test run; a `tools/call` that names no tool of the catalog; an operation refused before its user is known (`unauthorized`); and an operation cancelled before its end: its socket closed, or it is one of `ExpressionHints`, `ModelUsage` and `Logout` and the server's 20-second bound on these ended it (answered `unavailable`).

Endpoint keys are FULL operation URLs, e.g. `/v1/chat/completions` and `/v1/embeddings`. Explicit empty credential files omit Authorization for unauthenticated local endpoints. An absent/unreadable file fails; there is no ambient-secret fallback. `secureCookies=false` is permitted ONLY with an HTTP allowedOrigin and either a loopback listenHost with a loopback allowedOrigin or `allowInsecureHttp=true`.

## Current indexing and durable accepted work (1.7)

Only `ContextAwareProblemsV1` is executable, and only its index profiles are read: registry rows of the retired policies `LegacyV4` and `ContiguousPassagesV1` remain solely as inert labels of retired generations and old jobs. The maximum-reasoning request policy retains `max_tokens=65536`, maximum reasoning and a 900-second operation deadline. Annotation `model-output` and exact `model-output/truncated` rejections share a durable limit of five per immutable window/input/retry epoch; each retry uses identical input and policy. Transport/deadline errors use the separate existing five-job-claim infrastructure limit, not local retries. Before calling the annotator, the worker durably reserves an authorization bound to job/run/retry epoch/window/input hash/fence. Cancellation or a response/commit crash may consume an authorization without a recorded rejection or an observed provider call. A ten-authorization backstop independently bounds unknown outcomes; the serial-window/five-claim invariant normally bounds the composition to nine. Rejections are recorded idempotently against their original reservation/fence. Exhaustion is terminal regardless of job claim count: `annotation-attempts-exhausted` for five rejections, `annotation-reservations-exhausted` for the authorization backstop. With server JSON `indexing.annotationContinuations` true (default false, read at start, part of no profile), a response that stops at a fragment boundary of its window is kept (reason `annotation-partition-continued`, one of the five; the fifth non-final response ends the window even then, and one whose rest would exceed the request bounds is rejected `annotation-continuation-unrequestable`): the rest of the window is requested from that fragment on, with the carry after the kept parts, and the stored decision is still one complete partition. Kept parts are committed with their authorization before the rest is requested and are resumed by later claims only after validation against the window's own authorization rows and active chain; anything else is discarded and the whole window requested. A window whose authorizations were reserved for another input then fails the job `annotation-input-changed`, terminally. With it false, every response that does not cover its window is rejected `annotation-partition-incomplete`, nothing of it is kept or resumed, and the whole window is requested again. `index-budget-exceeded` (the indexing budget, "Oversize guards") is terminal in the same way. Accepted checkpoint reads and local state reconstruction never spend or retry the provider budget.

The annotator explicitly partitions every nonempty normalized source scalar into `Problem` or `Context` using canonical half-open fragment/Unicode-scalar coordinates. A provider point written at a fragment's scalar count is read as the next fragment's offset 0 and stored canonically. Windows contain at most64 fragments of at most2048 UTF8 bytes. Substantive domain facts, decisions, parameters, ownership, outcomes and rejected factual alternatives are Problem material even without an explicit question or imperative; Context is non-task runtime/bootstrap/heartbeat/tool-inventory material. Context has exactly kind/start/end: no invented summary, tags, problem ID or vector. Only real Problem slices become exact-source retrieval pieces; pieces never join distinct messages or bridge omitted Context. Context advances the original cursor without closing an open problem, and continuation may refer to a problem opened earlier in the same window. System/developer/subagent role or bootstrap-looking prefixes are not blanket exclusion rules. Empty/context-only sessions can publish a complete, zero-problem generation without embedding calls.

Carry contains only bounded existing-problem information: original/updated summaries, tags and at most4096 source bytes/16 fragments. **No Context text is buffered across windows.** Thus antecedents solely in an earlier Context window are not supplied as semantic carry; this is an explicit bounded-quality limit, not deletion of archived source. Every normalized message byte and original position remains available to revision-only reads and selected-history Find. Publication validates the exact once-only Problem-piece/Context coverage union.

Metadata horizon: a retrieval piece produced in window k carries its passage's summary and tags as they stood after window min(k + H, the passage's last window), H = `indexing.metadataHorizonWindows`. The default, H = 2147483647, gives every piece its passage's final summary and tags. A finite H is opt-in; its effect on real-model relevance is not measured (scripted mechanism result only: reports/ingest-c/REL/RESULTS.md); on the clone it would save ≈ 2 % of append work. It bounds what an append writes again within a long open passage: the pieces of a passage longer than H + 1 windows, except those of its last H + 1 windows, then carry the summary and tags the annotator held H windows after them, not the final ones, so lexical and hybrid search, Related, tag filters, facets and the tag catalog see that intermediate vocabulary for them (vectors embed the piece text only and are unchanged). Passage rows (`GetPassages`) carry the final metadata. The generated tags of a publication (facets, tag filters, the tag catalog) are its pieces' tags. A changed H applies to a session from its next publication (a full one); generations published earlier keep their rows.

Transient database failures (restart robustness, no wire change, 1.9.0): a statement cut by its timeout, a lost or refused connection while the database starts, stops or is full, a full admission, or a lock timeout at the start of a publication while a statement of an earlier attempt of the same job still runs is not charged to a job's attempts. The job stays `Queued` with `JobInfo.error` `database-transient` and its `failureStage`, held until `ActivityJob.leaseExpiresAt` (its next attempt; `leaseActive` false; the `lease` filter value `inactive`), 1, 2, 4, 8, then 15 minutes after each consecutive one; the 10th in a row ends it `Failed` with `database-transient`. An attempt that commits progress starts the count again; `RetryJob`, retry-failed and a rebuild reset it. The worker writes the hold while the attempt's lease lasts, each try within one 4.5 s deadline (a try cut during its commit is read again, never written twice), so a PostgreSQL restart that ends at least 45 s before the in-flight job's lease ends charges no attempt, provided no other transaction holds that job's rows; longer outages charge one attempt through reclaim and can lose one paid model answer; crashed jobs resume as today. The 45 s assume PostgreSQL in the same pod (logins before it is ready fail at once) and that the records do not queue behind long background work on the shared connections (right after a restart the interrupted publications are themselves held for at least 1 minute); both are stated with the derivation in docs/operations.md, "Publication after a database restart". A publication's statements run under `indexing.publicationStatementTimeoutMs` (default 300000, at least `databaseLimits.statementTimeoutMs`, at most 3600000); every other transaction keeps `databaseLimits`. With `databaseLimits.maxConnections` of 2 or more one connection is kept for lease renewals (with 1, one admission for everything, as before).

A job run UUID persists across automatic reclaim and Failed retry; a Complete job's retry or a confirmed owner rebuild rotates it, and so does a start that retargets the job's owner, for the jobs that it ends or writes again and for the jobs of another profile that had failed at their source's head ("A change of the embedding space" below). A new run takes the accepted annotation decisions of earlier runs of the same source and profile, and embeds its pieces itself: a window whose source fragments (with their message positions) and carry equal an earlier run's accepted input takes that decision by a reference to the exact accepted checkpoint, which publication and resume read (never a new lookup); no run takes an embedding batch of another run. After an append only the windows from the previous revision's last one on are annotated; a Complete job's retry republishes its revision with no annotation call and embeds its pieces again. A run of a confirmed owner rebuild reuses no other run's work: it calls the models for every window, which is how accepted annotations are replaced; within its own run it resumes from its checkpoints like any run. The accepted embedding batches of a run are removed once the run has ended (its job was given another run, is Complete, or is Failed at a revision below its source's head), by the worker after its switch and by the background upkeep, except a batch that a reference of a run that has not ended still names (earlier releases wrote such references, and each goes only with the batch it names); a run that has not ended keeps all of them, that of a job Failed at its source's head included (a retry keeps its run), and the annotation decisions stay as long as their job. Single-job and bulk Failed retry advance a separate annotation retry epoch without deleting prior reservation evidence or accepted outputs. Automatic reclaim never resets either window budget. Legacy Failed jobs are not retried at startup. Drain old workers before cutover; old binaries cannot enforce the new budget. Validated annotation decisions and each accepted exact-source embedding batch are durably committed before later work. Keys bind run, profile, logical immutable revision identity, algorithm, exact input and bounded carry. Opaque JSON TEXT preserves scientific numeric lexemes and negative zero. No accepted output is silently replaced or treated as a cache miss on corruption/input mismatch. Every get/put and final publication rechecks owner, target/profile/epoch, source, job/run/fence and lease; stale authority is denial. The logical revision binding survives logical backup/restore, unlike physical xmin; normal snapshot/identity UPDATE is prohibited. Claim-local immutable snapshot bindings avoid full-source serialization on each checkpoint. No global mutable source cache is used.

There is no exactly-once provider-call claim across response/commit crashes: only committed accepted work, and (with `indexing.annotationContinuations`) a window's committed kept parts, are reusable. Rejection diagnostics use typed stable reason tokens and bounded numeric/enum structural fields, never transcript text, summaries, tags or rejected values. Annotation call telemetry records provider usage before decoder validation; an HTTP-success response rejected by the annotation decoder counts as a failed annotation call while retaining observed usage. `JobInfo.failureStage` is required-present nullable Annotation/Embedding/Publication; unknown historical stages remain null. Failed retry retains the prior error/stage; supersession or lease exhaustion replaces it with an unknown stage, and completion clears it.

## A change of the embedding space (no wire change, 1.9.0)

Two index profiles of one *annotation identity* (the annotation model, its revision, the request policy's identity, the response bound and the passage algorithm) differ in the embedding space alone. Every server start retargets each owner whose target is a registered profile of the deployed profile's annotation identity on another embedding space: the target becomes the deployed profile at its next epoch, with no confirmation, and a claim taken under the earlier target writes nothing afterwards (the compare-and-swap of the explicit switch below). An owner whose target is of another annotation identity, or is not a registered profile, keeps it. The first such start is a one-way step for the release, and so is the installation of this release on a database where a second embedding space of an annotation identity is registered already; its preconditions, which no gate of the server enforces, are in `docs/operations.md`, "A change of the embedding model", the first of them a backup of the database before this release is installed.

Jobs. Of the live sources of a retargeted owner: an unfinished job of another profile ends `Failed` with `JobInfo.error` `embedding-space-superseded` and no `failureStage`; for as long as it is no job of its owner's target it is not retried (`RetryJob`: `conflict`), and a start that returns to its profile writes it again as the job of its source's head, by the rule of the next sentence (where that rule gives no job, the retries treat it as any Failed job; below its source's head it stays `Failed`, and no retry takes it); its run and the run of each job of another profile that had failed at its source's head are rotated, so their accepted embedding batches go as those of any ended run. A source whose head has a job under the owner's earlier target, and that is not published under the deployed profile at its head, gets that head's job under the deployed profile: `Queued` with no attempt charged in the place of an unfinished job (with that job's `waitingSince` and `bulk`), and in the place of a Complete or a Failed one whose head revision is published under the annotation identity (bulk work, waiting from the start's time); `Failed` with the earlier job's `error`, `failureStage` and attempts in the place of a Failed one whose head is not so published; none in the place of a Complete one whose head is not so published. A job in the place of an unfinished or a Failed one continues that job's run: it takes the decisions which that run accepted for content that is not published.

A job whose source is published under a profile of its annotation identity on another embedding space, and that is no member of a confirmed owner rebuild, embeds the session again: it has no parent publication, indexes every window, embeds every piece itself and publishes a whole generation, and the replaced generation's views stay readable (its text is kept, its search rows go and with them, in a space of the form `piece`, its vectors; in one of the form `text` its pieces stop referring to their owner's vectors when their search rows go, and a vector to which no piece of its owner refers any more is erased by the background upkeep as after a purge, with no time promised: "Oversize guards", the purge). A rebuild's member takes no work of another run and retires the earlier generations, as "Explicit fixed-current owner rebuild" says. For a window of published content (every fragment of a message of the published revision) it takes the annotation decision that the published generation was built from, verified by its input hash computed again from stored rows, or the window fails `annotation-decision-unmatched`: `failureStage` `Annotation`, terminal (the job is `Failed` at once, whatever its attempts), no annotation authorization reserved and no request sent; a retry fails at the same window, as does the job of a newer revision while that window holds published content alone, and a confirmed owner rebuild lets the annotation model decide again. Where a second embedding space of an annotation identity is registered, a run takes accepted decisions of the source's runs across the registered profiles of that identity (a decision of another profile only when verified so); where none is, accepted work is taken as "Current indexing and durable accepted work" says, unchanged.

Search. For a reader, a session it may read whose owner's indexing is on and that is published under a registered profile is *embedded* (a profile of the deployed embedding space), *pending* (another space; its owner targets the deployed profile; the job of its head under that profile is `Queued` or `Running`) or *waiting* (another space, not pending: its job failed, or its head has none under the deployed profile, or its owner targets another profile). While one is pending the reader's semantic and hybrid `Search` and `ArchiveSearch` with a text operand in such a mode are `embedding-change` with the message of "Error/close vocabulary", under a scope as without one, once their query is embedded: a query embedding that is held or fails is answered as it is at any time ("Error/close vocabulary"), whatever is pending, and the operation record has that outcome. No reader is refused for a waiting session or for an owner whose target is a registered profile of another embedding space: a waiting session is in no semantic leg, lexical `Search` finds it, hybrid `Search` does not (its text leg reads the deployed space's pieces only), and `ArchiveSearch` holds it as a member of a text operand in the Lexical mode and, by its words alone, in the Hybrid mode, so a negated operand holds for it in the Semantic mode and, without the operand's words, in the Hybrid mode. Where a session that the reader may read is published under a profile that is not registered, or has an owner without a target of a registered profile, both modes are `unavailable`, "visible publications or owner targets have an unknown or incompatible embedding profile", also while another session is pending. Before either check a reader whose indexing is on and whose own target is not a registered profile is `unavailable`, "index profile has no verified descriptor". No operation of 1.9.0 answers the three counts.

The stored form of a space's vectors (no wire change). An embedding space has one of two forms, recorded when a start registers the space and never changed (`docs/operations.md`, "Vectors of a `text` space"). `piece`: a 4-byte vector in each piece's rows; every space that a release before migration 044 registered. `text`: one stored 2-byte vector for each distinct text of an owner (the piece's text alone, byte for byte: not its summary or its tags), to which that owner's pieces of that text refer while search serves them, while their generation is being published and while a published generation holds them; every space registered from migration 044 on, a new database's first one included. Pieces of one text of two owners have each owner's own vector. Once a start has registered a space of the form `text` no release before migration 044 is started on the database (the same section, "The one-way step").

## The Models view (no wire change, 1.9.0)

`GET /api/models/v1` and `GET /api/models/v1/history/<range>` (`<range>` one of `1h`, `24h`, `7d`, `30d`) are the two resources that the dashboard's Models view reads. They are outside the unchanged WebSocket wire protocol and no operation of the generated contract: the services' shared plane answers them (`ponygirls.retrieval.ModelsPlane`, whose Scaladoc states every member of both answers) behind this server's own admission. They take no body and no query. Every answer, a refusal too, carries exactly one `Cache-Control: no-store` and sets no cookie; a refusal has the server's `Failure` body.

| Request | Status | `Failure` |
|---|---|---|
| a query string, whoever asks | 400 | `invalid` |
| an `Authorization` header, with or without a cookie; an `Origin` other than the configured one; a `Host` other than the configured origin's; more than one `Origin`, `Host` or cookie | 403 | `forbidden` |
| no cookie, or a cookie that names no live browser session | 401, with `WWW-Authenticate` as every 401 of this server | `unauthorized` |
| a live session, either resource | 200 | none: the answer |
| a live session, any other path or method under `/api/models/` | 404 | `not-found` |
| a live session; the store fails, a read gets no connection in time, or a statement of the answer's reads runs out of its 5 s | 503, with `Retry-After: 5` | `unavailable` |
| a live session; anything else fails the answer (a stored row that fails its read) | 500 | `unavailable`, "request failed" |
| a session that ended while the answer was read | 401 | `unauthorized`, in the place of whatever was read |

The first three rows are checked in that order, and nothing of the readings, of the ledger of adopted manifests or of the archive is read before them: a token with a query is 400, not 403. No scope is asked, so every signed-in user reads both resources and a bearer token reads neither. A server whose wiring mounts no view (a storage without a store for the readings; no configuration selects one) answers every request under `/api/models/` 404 without a `Failure` body, as any path that it does not have. The dashboard takes that answer alone for a server without the view, and then shows the live table of model calls (the WebSocket operation `ModelUsage`) as the whole section.

What Chronicle fills in of the shared answers. `embedding.manifest`, `source` and `identity` are of the answering process's embedding identity: `declared`, or of a reported one `verified`, `unverified` or `changed` (the hold). `adopted` and `earlier` are the adoptions of `ch_embedding_manifests`; an earlier one has `embedded` and `at` where a reading of the index was written under it. `annotation` is always present: its `model`, `revision` and `policy` are the configuration's `annotation.model`, `annotation.revision` and the request policy's `identity`. The numbers of `index`, in the summary and in a history, are pieces of published generations, of the sessions that the index shows some reader and that are published under a registered profile, in the three classes of "A change of the embedding space" above, counted for the whole archive: `embedded` the pieces of the embedded sessions (those published under the answering process's embedding space), `pending` those of the pending ones, `failed` those of the *waiting* ones (a session that waits without a failed job among them), `sources` the three together; a session that was never published is in none. The summary's `index` is the last reading written under the adoption that the answering process is bound under, where it is at most 60 minutes old, and null otherwise: after a start that adopted another manifest, until a process under that adoption has written its first minute. `embedding.rebuilding` is decided at each summary: present and true while a session of the archive is pending under the answering process's profile and that process's embedding identity is not held when it is asked. A summary made while a hold begins or ends can carry `identity.state` `changed` and `rebuilding` together. The histories have the four pairs `embedding/documents`, `embedding/queries`, `annotation/annotation` and `annotation/mcp-test`; `inFlightMax` of a pair is at most its slots (`indexing.embeddingRequests`; `indexing.annotationSessions` for the two annotation purposes together), and no call fails `model-busy`, the queue of Chronicle's model requests having no bound. A failed call has no tokens; which answers make a failed call and which a completed one, the loop that writes the readings, their retention and the lines of the log are in `docs/operations.md`, "The Models view".

## Explicit owner profile switch without backfill

`GET /api/maintenance/v1/profile-switch` is an owner-only preview outside the unchanged WebSocket wire protocol. It requires a browser session with Read scope, the configured Host, and same-origin proof. It returns `{ownerId, actor, currentProfile, targetProfile, selectionHash, backfillJobs:0}`. A different embedding space is not switchable by this operation.

`POST` to the same path requires the exact Origin, JSON, the preview's `X-Account-Actor`, and `{requestId, targetProfile, selectionHash, confirm:true}`. The selection binds the owner, old target and epoch, and deployed destination; an obsolete preview or an already-current target conflicts. A preview from before a start that retargeted the owner ("A change of the embedding space") is refused as well, and nothing of it is applied: `unavailable` while the owner's target is of another embedding space than the deployed profile's, `conflict` where the two are of one space again. Confirmation advances the owner target epoch, fences unfinished obsolete-profile jobs, and queues no new jobs. It changes no archived revision, publication, or historical view. Newly accepted source revisions use the new target; old receipts remain bound to their original outcomes. Success returns `{requestId,targetProfile,backfillJobs:0}` and is recoverable through the existing owner-bound `Receipt` operation (`owner-profile-switch`). Loss of the response never authorizes automatic resubmission.

## Explicit fixed-current owner rebuild (1.7)

`PreviewOwnerReindex` and confirmed `ApplyOwnerReindex` bind an exact owner selection hash, current destination and request receipt. They force replacement of ALL selected live HEADs, including already-current and Running work: `alreadyCurrent=0`, replacements/queued equal selected heads. Each replacement annotates and embeds every window again, also into an unchanged profile (no accepted work of earlier runs is reused). Each accepted intent rotates target epoch and runs; stale previews conflict. There is no unsafe global maintenance CLI or old-model fallback, and no implicit boot retarget to another annotation identity: a start retargets only an owner whose target differs from the deployed profile in the embedding space alone ("A change of the embedding space" above).

`GetReindexStatus(requestId)` returns targetProfile and a finite captured cohort: total, complete, superseded, failed, pending are i64 values, exclusive and summing to total. Future HEADs never enlarge it; purge/job deletion cannot shrink it. Recorded exact-member completion survives later revisions and run rotation. A member whose job is still Running with a valid lease after a newer revision is pending, not superseded: it may still complete.

Old publication/search stays intact until validated atomic replacement and final live-lease acceptance. Then all obsolete derived generations for that selected source are retired; raw data, normalized revisions, receipts and job IDs are not deleted by rebuild. Retirement consent is ONE-SHOT per captured source/target epoch/profile, separate from exact revision/job/run completion: a validated superseding revision may fulfill retirement while its captured member remains Superseded. Later ordinary publications preserve the new current-policy history unless another explicit rebuild is accepted. Publication rollback also rolls back completion/retirement markers and all derived changes.

Retired full-generation pins first reauthorize, then return exactly `indexed-view-retired`, never redirect to HEAD. A valid, authorized indexed view hidden by the owner's indexing preference returns `indexed-view-disabled` instead of redirecting. Clients may offer to open the same revision without the generation, but must not do so automatically. Revision-only views, Find and raw revisions remain available. The old publication formats exist only as such retired generations (see "Published generation format"); removing old wire codecs does not remove raw revisions.

`GetChunks` / MCP `get_chunks` pages every published annotation in deterministic original source order, never UUID order. Read scope and live same-session ACL apply before limits. Count+rows use one REPEATABLE READ transaction and captured generation pointer; concurrent publication cannot mix generations within one page. GetSession retains its first100chunk compatibility response.

## Immutable content views (final v1 freeze)
`ContentView{revision:i32,generationId:UUID|null}` identifies immutable source content and optionally its immutable annotation generation. `SessionInfo.view` identifies the content supplying its metadata; `SessionInfo.revision` remains the current archive HEAD, and `indexedRevision` remains the current published source revision, so indexing lag stays explicit.

GetSession/GetChunks/GetMessages have an appended `view:ContentView|null` selector. Null is discovery: resolve current published view, or archive head without annotations if never published. Clients MUST retain the returned `SessionInfo.view`, `ChunksResult.view`, or `MessagesResult.view` and send that same view on all subsequent source/chunk pages. A non-null view with null generationId explicitly selects raw/normalized archive-only content for that revision, with no annotations. A generationId must belong to exactly that session and revision; mismatches and unauthorized historical views return not-found. Revisions remain immutable and retained until owner purge. Generation identities remain retained, but an accepted explicit rebuild may retire obsolete derived payloads; full retired pins return `indexed-view-retired` after fresh authorization. Ordinary later publications do not retire historical generation payloads. Reannotation of the same source creates a different generation pin.

GetRaw has `revision:i32|null`: null explicitly means latest archived HEAD (including failed/pending indexing), a positive revision pins historical bytes (above `maxRawReadBytes` the bytes are retained but answered `too-large`, see "Oversize guards"). RawResult files and revision are obtained in ONE repeatable-read transaction. To render a selected annotation's original bytes, use `GetRaw(revision=selectedView.revision)`, never resolve HEAD again.

MCP get_session/get_chunks/get_messages accept optional `revision` and `generationId` (generationId requires revision). Omit both to discover the published view; retain and resend both returned fields for immutable annotated reads. A revision without generationId explicitly reads archive-only content. Other MCP tool arguments are unchanged.

## Indexed search and count scope (1.1)

`SearchResult{hits,total,countScope:SearchCountScope,rankingLimit:i32|null}` adds `SearchCountScope` (`ExactMatches` or `CandidateWindow`). Lexical search uses an indexable `words @@ websearch_to_tsquery` GIN predicate over the pieces' word lists; each typed term and phrase is cut into words first (`gateway_deploy.py` is the phrase `gateway deploy py`), exact authorized matching-session `total`, `ExactMatches`, and null rankingLimit; an empty query browses eligible published sessions. A text that matches more than200000 pieces of the reader's authorized, filtered corpus, counted inside the scope where the search has one (`sessionIds`, `producerSessionIds`), still returns and counts every matching session exactly, but each session's score and chunk are then the best of its first8 matching pieces (by the chunk's place in its session, then chunk ID) and no longer of all of them; up to200000 matching pieces every one is ranked, and a session with at most8 matching pieces is always scored by all of them.

Semantic search obtains at most1000 authorized, filtered chunk candidates through HNSW. Hybrid unions that ANN leg with at most1000 independently authorized lexical candidates, then applies RRF(k=60). The lexical leg reads at most 10001 authorized, filtered, profile-compatible pieces that match the text, inside the scope where the search has one (the rule of 10001 and 10000 is the PostgreSQL index's own: the search port leaves to its backend whether Hybrid's lexical part adds pieces of its own): at most 10000, and its candidates are the 1000 best of them; more, and it has no candidates of its own: the text's words then only give lexical credit to the ANN leg's candidates that match (below). Where the ANN leg holds fewer than 1000 pieces it holds every such piece already. The ANN leg, the rerank, `total`, `countScope` and `rankingLimit` are as otherwise. Both modes exactly rerank retained candidates using the cosine distances of their stored vectors: 4-byte floats in an embedding space of the form `piece`; 2-byte floats in one of the form `text` ("A change of the embedding space"), where an owner's pieces of one text have one vector and one distance, and where the stored vector and the query's vector are both scaled to unit length and rounded to 2-byte floats, by one function of the server; candidate discovery remains approximate. `total` is the exact number of distinct sessions in that candidate window, NOT the global eligible-session/match count. `countScope=CandidateWindow` and `rankingLimit=1000` (semantic) or2000 (hybrid) expose this boundary. rankingLimit bounds chunk candidates before session deduplication, not the number of hits or an assurance that the window fills. Offset must be smaller than rankingLimit; otherwise `invalid`. Pages still return at most100 sessions and offsets beyond the actual candidate-session total return empty. Search pages are not a frozen search snapshot across requests; live ACL/publication changes may change membership/order. Facets remain exact distinct-session counts over their authorized filtered published corpus, not the ANN window.

Exact ties (equal cover density, equal distance, equal fused score) are ordered by session, the chunk's place in its session (Hybrid's ranking and lexical leg, and Lexical with a text, read it from the chunk's word list; a semantic leg's exact pass, Semantic and the empty Lexical query read the search row's, unknown for rows published before it: last), then chunk ID, in every mode. Current Hybrid recomputes lexical and stored-vector ranks (the stored vectors of the paragraph above) over the candidate union, then selects each session's best fused chunk. A candidate receives lexical RRF credit only when its word list satisfies the full `@@ websearch_to_tsquery('english', …)` predicate of the word-cut query; a positive cover-density score alone is insufficient. Nonmatching ANN candidates remain eligible for the vector term, but receive zero lexical score before lexical rank assignment. In particular, lexical exclusions are not hard semantic filters.

Live ACLs, owner/reader enabled state, profile identity, published-generation equality and all structured filters apply before EACH candidate LIMIT. pgvector strict iterative scanning continues beyond rejected tuples (ef_search1000, max_scan_tuples200000, scan_mem_multiplier4), and every rejected index entry spends that budget: other owners' or filtered-out rows, and rows of generations being published or retired and not yet vacuumed. An index entry is a search row in a space of the form `piece` and one owner's text in a space of the form `text`: there the entries that give a scan no piece are also the texts whose pieces are all rejected, and a text to which no piece refers any more and whose vector is not yet erased, or is erased and not yet vacuumed. A semantic leg (Search, each Archive operand) that returns fewer chunks than min(1000, its visible set) is short: the server counts the visible set (bounded) only then and runs the leg again in the same snapshot — ranked exactly by the distance to the stored vectors when the visible set holds at most 125000 chunks, otherwise by a wider iterative scan (max_scan_tuples1000000, scan_mem_multiplier64, at most5s). A leg that is still short after that scan, or whose scan its 5s ended, has its visible set counted once more, to 500001, and where the set holds at most 500000 chunks the leg is run a third time, ranked exactly, under the request's own statement deadline. Under a structured filter without a scope (Search), and for a clause with a field (Search by clauses), the visible set is counted first: to 125001 where the piece counts that the admitted sessions' publications recorded under the configured embedding space sum to at most 125000, and at most 125000 chunks are then ranked exactly through their sessions and no index scan is sent; to 20001 where they sum to more, and at most 20000 chunks are then ranked so (a publication of a release before the count was recorded, migration 028, has none and adds none; the sum chooses where the count stops, and only the count decides what is ranked exactly); a larger set is scanned through the index, once more under the wider budget when short, and then counted once more and ranked exactly as above. The count and the exact ranking of an Archive operand ask for the search rows of the sessions that the reader may see whose owner's indexing is on and that pass the expression's required fields, session by session; the count stops at 125001, and the count that follows a wider scan at 500001. A leg still short then fails the request with `unavailable` and the message `semantic candidates incomplete: …` (retry later, narrow the filters or use lexical mode): its visible set holds more than 500000 chunks, or an exact ranking returned fewer chunks than were counted, or, in a statement of several legs, a leg that was full before came back short in an execution that nothing follows; Hybrid fails as a whole, never a silently partial or lexical-only window. Outside a scope, a count or an exact ranking that a statement deadline ends is not that refusal and has no words of its own: the request fails as it does whenever one of its statements meets its deadline, also without a partial window. A full leg remains approximate. There is no unbounded application postfilter of a global topK and no unauthorized count contribution. An excluded text of Search by clauses removes candidates of the window inside the statement and fetches none in their place. In a space of the form `piece` full vectors are `vector` and HNSW indexes their normalized `halfvec(dimensions)` by an expression; in a space of the form `text` an owner's text has one stored vector, as `halfvec(dimensions)`, and HNSW indexes those in a table of the space's own; both include2048-dimensional models. Literal dimension and partial-index predicates match even under generic prepared plans.

There is no API-version-based exact search path or compatibility fallback. MCP and the dashboard use the same current result shape, including scope metadata. The exact search oracle retained for diagnostics is not a negotiated API.

Structured tag filters apply AND across requested tags, with each tag allowed in the union of published-source metadata tags and ANY chunk's generated work tags for that same session/generation. Facets use the same published revision and live ACL; tag counts are DISTINCT sessions, not chunk occurrences. Pending mutable-head metadata never labels an older published search generation.

`search_tags` searches tag names, not conversation contents. Required `query` is a literal substring; `""` browses all matching tags. Matching uses PostgreSQL `lower(... COLLATE pg_unicode_fast)` on both operands: case-insensitive Unicode-lower matching, not fuzzy search, wildcard/Boolean syntax, normalization, accent removal or full Unicode case folding (`ß` is not `ss`). Whitespace, `%`, `_`, quotes and backslashes remain literal. Exact case-distinct tag values remain separate entries and counts.

Pages contain 1..100 maximum requested entries (`limit`, default20), ordered by the exact tag value under `COLLATE "C"`, not by popularity. Continue with `afterTag` equal to the last returned `value`, exclusively; stop when `tags` is an empty array. An empty tag value is legal, so preserve `afterTag:""` rather than treating it as an absent position. Positions need not still exist and confer no authorization. Query length is at most2048 UTF-16 units; the copied position has no smaller tool-specific length cap than existing request budgets, so historical long tags are not stranded by an arbitrary query-length limit. Query and position require valid Unicode scalars without NUL.

Every page reevaluates current published revisions, structured filters and live authorization; unpublished heads, superseded generations and unauthorized sessions do not contribute. Shared source/generated tags count once per session, not per annotation. Returned counts retain the generated `Facet.count` signed-i32 contract; out-of-range counts fail explicitly rather than wrap. Read scope suffices; Raw/browser privileges and model/embedding readiness are not required. The in-dashboard model adapter uses the same parser and query with source-byte admission before selected payload decoding, bounded to the requested page; ordinary public MCP retains its existing request/response policy. Existing argument/read budgets can reject oversized requests or pages explicitly—no truncation or silent omission. The row bound does not bound aggregate SQL work. Pages are live, not snapshot-pinned: complete enumeration assumes a stable authorized dataset; concurrent inserts before a position may be missed and counts or visibility may change.

Example: `tools/call` with `{"name":"search_tags","arguments":{"query":"postgres","limit":20,"project":"ponygirls"}}` returns generated `Facets.result.tags` entries such as `{"value":"PostgreSQL","count":3}`. Nonempty returned values of at most128 UTF-16 units can be used unchanged in `search_sessions.tags`; that existing filter still rejects empty or longer historical values even though the catalog exposes them. Pass the last value, without truncation, as `afterTag` with the same query/filters to continue. `list_facets` remains the separate top100/popularity tool.

## Session scope (additive in 1.9.0)

A search, the facets and the tag catalog can be confined to sessions, and a session can be read by the id its producing
tool gave it. Nothing of an existing request or answer changes: `SearchFilter`, `SearchQuery`, `Search` and `Facets`
keep their members (the generated decoder refuses a member that is missing and ignores one it does not know, so the
scope is not a member of the filter), and a call without the new arguments is answered as before, byte for byte.

- **The scope** is two lists: `sessionIds`, Chronicle's ids (`session.id` of a hit), and `producerSessionIds`, ids as
  producers gave them (`session.source.producerSessionId`; Pi: the environment variable `PI_SESSION_ID` of the running
  session; Claude Code and Codex: the session id of the transcript). 1 to 100 ids each; the scope is the union of the
  sessions they name and holds together with every filter (AND). It applies as authorization and the filters do:
  before ranking, counting and each candidate limit. A scope may name at most 1,000 sessions the caller may read
  (both lists together, after the rule of names below; unreadable sessions do not count): one that names more is
  refused `invalid`, "session scope names more than 1000 sessions; name fewer sessions", never cut to the bound; so
  is a read by a producer's id that names more, in words of its own (**MCP**, below). The resolution of a scope to
  its sessions is not charged.
- **What a producer's id names** for a caller: the caller's own sessions that carry it; when the caller owns none,
  the sessions shared with the caller that carry it. All of them: a producer that gives a session and its subagents
  one id (Claude Code) is scoped with them. The names are taken among the sessions the caller may read, indexed or
  not: an own upload that is not indexed yet keeps the name, and the scope then holds no searchable session.
- **Authorization.** A scope is resolved to the sessions the caller may read before any statement of the read ranks,
  counts or limits. An id that names nothing and an id of a session the caller may not read are the same: they add no
  session and are not reported, and a scope that names no searchable session is answered as an empty corpus is (no
  hit, `total` 0, the mode's `countScope` and `rankingLimit`; empty facets; an empty tag page).
- **Semantic and hybrid under a scope** rank the scope's pieces exactly (no vector-index pass): the window is complete
  whatever the archive holds beside the scope, and `semantic candidates incomplete` of an index scan does not occur.
  The ranking is linear in the pieces of the scope's sessions; when the statement deadline ends it the answer is
  `unavailable`, "semantic candidates incomplete: the pieces of the scope's sessions could not be ranked within the
  statement deadline; name fewer sessions or use lexical mode", never a partial window. `countScope`,
  `rankingLimit` and the offset bound are those of the mode.
- **MCP.** `search_sessions`, `list_facets` and `search_tags` take `sessionIds` and `producerSessionIds`; a list that
  is given holds 1 to 100 ids (an empty one, a 101st id, a `sessionIds` entry that is no UUID, a producer's id that is
  empty or longer than 256 characters: JSON-RPC `-32602`, as any malformed argument). `get_session`, `get_chunks` and
  `get_messages` take `producerSessionId` in the place of `sessionId` (exactly one of the two; `sessionId` is no longer
  listed as `required` in their schemas): of the sessions the id names, the only one; of several, the only one whose
  source has no `subagentId`; otherwise `conflict`, "producer session id names N sessions; read one by sessionId: …"
  with at most five ids, all readable by the caller; none: `not-found`, "session not found", the answer of an unknown
  `sessionId`. An id that names more than 1,000 sessions the caller may read (the bound of a scope, counted the same
  way) is refused whatever those sessions are: `invalid`, "producer session id names more than 1000 sessions; read one
  by sessionId", with no ids; the caller named no scope and cannot name fewer sessions with one id, so the text sends
  it to a read by `sessionId`. The lookup is a read of its own before the session's read, which authorizes again. The
  result of a read named by the producer's id carries Chronicle's id of the session that was read as `_meta.sessionId`
  (both response formats; a read by `sessionId` has no `_meta`, as before): its text is rendered of that session, and
  the MCP tester's projection for its model takes the id from there.
- **WebSocket.** `data SearchScope { sessionIds: lst[uid] producerSessionIds: lst[str] }` and the operations
  `ScopedSearch { query: SearchQuery scope: SearchScope }` → `Result.Search` and `ScopedFacets { filter: SearchFilter
  scope: SearchScope }` → `Result.Facets`, Read scope, authorized as `Search` and `Facets`. A scoped operation names
  at least one id (`invalid` otherwise, as a 101st). A server before this change answers them `invalid` ("invalid
  payload"): it never answers a scoped request unscoped. The tag catalog stays MCP-only.
- **CLI.** `search`, `facets` and `tags` take `--session UUID` and `--producer-session ID`, each repeatable. Without
  them `search` and `facets` send `Search` and `Facets` as before; with one, the scoped operation (session mode) or
  the tool's arguments (token mode).
- **Cost.** `sessionIds` cost one lookup of a session by its key each. `producerSessionIds` cost one statement over
  the caller's readable sessions (no index holds the producer's id): 142 to 155 ms measured over 200,000 sessions
  with 600,000 revisions; the same work whether or not a session the caller may not read carries the id.
- **Not here.** "This session and the subagents it started" for producers whose subagents have ids of their own
  (Pi): the archive does not record who started a session. A lookup tool, and the dashboard's expression language.

## Ingestion and provenance

- Persisted `TokenInfo` and `TokenResult` are unchanged. Token lists use `ListedToken{info:TokenInfo,source:TokenSource}` (`Issued` / `StaticConfig`). Existing issued tokens are wrapped as `Issued`; static credential configuration/enforcement is a later backend implementation.
- `JobInfo` appends required `completedWindows:i32` and `totalWindows:opt[i32]`. Unknown progress is represented as 0/null. Database reads currently return unknown progress; worker persistence is a later backend implementation.
- `CollectorProgressUpdate` and `CollectorProgressAck` are root wire types. `CollectorCounters` includes all twelve discovery/upload counters plus `scannedBytes:i64`; phase is Discovering/Scanning/Uploading/Idle/Failed. Sequence and byte counts are i64 **decimal strings on JSON**, bigint in TypeScript / Long in Scala. `uploadedBytes` denotes ACKNOWLEDGED payload bytes only.
- `Operation.CollectionStatus{}` / `Result.CollectionStatus{result:CollectorStatusResult}` carry owner-filtered `CollectorStatus{report,receivedAt,stale}` snapshots. These types are published now; the browser/Read handler, Ingest-only POST endpoint, 64KiB bound, owner limit100, durable monotonic sequence, and >120s staleness computation are deliberately deferred to the backend feature implementation. No placeholder healthy/empty response is supplied.

### Regeneration and negotiation

Run `BABOON=<pinned 0.0.200 executable> scripts/generate.sh`. The executable hash is checked. `models/chronicle.baboon` contains every current type directly, with no version imports; `models/lock.json` locks only1.9.0. Both output trees are emitted entirely by the pinned compiler, without handwritten codec edits or post-generation conversion/whitespace rewriting. Edit this single schema in place for this owned deployment rather than adding historical API versions.

VersionInfo and browser/native workflow Hello offers use the generated current version. The dashboard and server accept only1.9.0; old/future versions are rejected explicitly. Domain↔API mappings remain separate from codecs. PostgreSQL workflow coverage exercises current Hello/Ping/token mint/list/receipt/revoke/status/search, Archive/Activity, passages/spans and MCP controls. `ApiVersionCompatibilityTest` checks sole-version negotiation and removed/future-version rejection. `scripts/test-codecs.sh` exercises current Scala/TypeScript golden payloads, exact i64 values, required flags and bounded context. Recorded historical wire fixtures remain immutable even when their old shapes are no longer accepted.

MCP tester responses are bounded against the sole current envelope/DTO shape. Its call/round ceilings derive from the256-event trace capacity (at least call+result events and a final response):127calls/128rounds, not a token/cost budget. Whole-run900seconds, context/source/result/trace byte limits, fresh authorization and cancellation still apply; multipart items may reach the trace limit sooner.


## Archive and Activity (1.3)

New operations are Archive(ArchiveQuery), Activity(ActivityQuery),
ActivityJobs(ActivityJobsQuery), LocateMessage(sessionId,view,messageId); locator
responds with Result.LocatedMessage(MessageLocation). All current operations and existing MCP tools remain available.

Archive is all authorized live raw HEADs, not the published-only Search corpus.
Empty/metadata-only browsing never requires annotation, embeddings or an available
semantic profile. Default mode is Hybrid; initial browsing sort is LastTimestamp Desc.
The explicit relevance preference is described below.
A text operand is a *term* (owner decisions Q111 and Q112). In an expression of the
Archive and Search views `AND`, `OR` and `NOT` are operators only when written in
capitals, unquoted and unescaped; in any other spelling (`and`, `Or`, `"NOT"`,
`\AND`) they are words. An *item* is a bare word or a quoted phrase. The items
that stand together without a written operator are a *run*: a written `AND`, `OR`
or `NOT`, a parenthesis and a brace end a run; the operand of a `NOT` is the one
item, field or group after it, by itself (`a NOT b c` is `a`, `NOT b`, `c`); the
content of a group is read by itself. A field, and the mode directive, inside a
run stays what it is: it does not end the run and is no part of the term
(`a project:x b` is the term `a b` and the field).

In Hybrid and Semantic the items of a run are ONE term, in the order typed: one
query embedding, of the term's text (its items joined by one space, a quoted item
without its quotation marks), one candidate window, one rank, one score and one
place of evidence. Written operators keep making terms of their own: `a AND b` is
two terms. In Search by clauses a written AND between texts joins them into one
clause ("Search by clauses"). There a clause has the one query embedding, the one
candidate window and the one score, and no place of evidence of its own: a row has
at most two places, of its session's best pieces, whichever clauses found them.
A term is its items' texts in order, quoted or not: `a "b c" d` (items
`a`, `b c`, `d`) and `a b c d` are two terms of one text, embedded once, each with
its own word match. In Lexical nothing merges: every item is a term and a
substring search, as before terms; the operators' spelling is the same in every
mode. A term of one item is what a text operand was before terms: for an
expression whose every term has one item (single words, single quoted phrases,
items joined by written operators) the statements and the answers are unchanged.
This is said of the Archive list and of a search that is not answered by clauses;
Search by clauses answers `a AND b` by its own rule ("Search by clauses").
Bounds: at most 16 distinct terms; a term's text at most 2,048 characters, the
bound of an MCP query; at most 64 nodes of the tree, a term counting one; the
bounds on the expression's bytes, tokens, nesting and a literal's bytes are
unchanged, and in Lexical every item counts as a term and a node, as before. The
Activity views' expressions keep their rule: operators in any letter case, every
item an operand, no mode.

In the Archive list, and in a search that is not answered by clauses, text
membership is exact normalized HEAD literal matching in Lexical and bounded
published ANN membership in Semantic. In Hybrid it is that ANN membership or a
word match: ONE piece of the published generation, or ONE metadata value of the
HEAD, holds every item of the term under the store's word rule, each item as it
was held before terms (its words as a phrase; a quoted item is a phrase of
several words). An item without a word, or one whose words the store drops as
stop words, adds nothing; a term of such items alone has no word match and is
found by its window only. Accepted: a session that holds one item of a term in
one passage and another item in a different passage is no word match of that
term; it can still be found by the term's window, and `a AND b` asks for each
word by itself. The word match
has no candidate bound: what is read of a term of several items is the word lists
that hold them all. On PostgreSQL the rule cuts at every character that is
not a letter or a digit, also at a change of case while keeping the compound, and
stems with the `english` configuration (`WordRule`,
`docs/drafts/20261204-2000-chronicle-word-search-spec.md`). A HEAD that is not
published, and text newer than its publication, match in Hybrid only by metadata;
Lexical finds them. annChunkLimitPerOperand=1000 bounds a term's chunks before session
deduplication, not Archive rows. A short ANN term is completed or fails `unavailable` as in
Indexed search. NOT excludes the retrieved set, not a proof of
semantic unrelatedness. Mode directives must be outer conjuncts; field names and
mode values are case-insensitive, the operators are not (above). Literal text and metadata
strings use deterministic Unicode lowercase matching, except opaque owner IDs.

### Claim order in Activity (additive in 1.9.0: two new operations)

Why a job is not running and where the claim order in force puts it (indexing claim-order spec §7), in operations of their own: the replies of `Activity` and `ActivityJobs` (and every other existing operation) are exactly those of the release before — an older client validates their exact fields (the CLI: `cli/src/wire.ts` exact key sets) and negotiates only `1.9.0`. Both operations are owner-scoped reads with the `Activity` reads' authorisation: browser WebSocket, `Read` scope; they are not job operations for tokens (`POST /api/jobs/v1` keeps its four). Everything is evaluated on the stored rows at the read's observation instant (`observedAt`, microsecond precision: lease flags, reasons, candidates and ranks all at that instant) with the scheduler's own predicates.
- `ActivityClaimOrderSummary{}` → `Result.ActivityClaimOrderSummary{result:{observedAt,queue:ActivityQueue}}` — the viewing owner's own current unfinished jobs only: `claimOrder` (`SourceId`/`Waiting`), per class `fresh`, `bulk`, `unclassified` an `ActivityClassQueue{queued (any waiting reason), claimable (candidates), held, awaitingReclaim (`AwaitingReclaim` + `LeaseExpiredAwaitingReclaim`), oldestWaitingSince}`, `awaitingLarge` (own jobs waiting for the large-job lane/permit), `largeAhead` (the rank of the first of them) and `activeRunning` (own current jobs Running with a valid lease and no waiting reason — the same snapshot as the reasons, unlike `Activity`'s `current.activeRunning`).
- `ActivityClaimOrderJobs{query:{jobs:ActivityJobsQuery,order:opt[ActivityClaimOrderSort]}}` → `Result.ActivityClaimOrderJobs{result:{page:ActivityJobsResult,claimOrder,jobs:lst[ActivityJobClaimOrder]}}`: `page` is the job list `ActivityJobs` answers for `jobs` (the same rows, total and order), with cursors of its own kind (neither list accepts the other's); `jobs` holds one `ActivityJobClaimOrder{jobId,waitingSince,bulk,waiting,ahead}` per row of `page`, in its order; `claimOrder` is the order the ranks were computed in. `order`, when present, replaces `jobs.sort`: `WaitingSince` (nulls last), `JobClass` (bulk, fresh; unclassified last), `WaitingReason` (the reasons in the precedence below, then jobs without one), each with ascending job-id ties and cursor paging.
- `waitingSince` (ISO-8601, when the job joined its order: upload, single retry, retry-all apply, rebuild, or the start that queued a published session to be embedded again after a change of the embedding space; a job that such a start puts in the place of an unfinished job keeps that job's values; kept through claim, sizing, deferral, back-off and reclaim; a finished job keeps the value of its last wait), `bulk` (`true` retry-all, rebuild and the job that such a start queues for a published session in the place of a Complete or a Failed job; `false` uploads and single retries; the job that such a start puts in the place of an unfinished job has that job's `bulk`, also where its session is published, until `reseed-claim-order` files it). Null on a row an older release wrote: an unfinished one until this release's next start (the start fill classifies every unfinished job; `reseed-claim-order` redoes all), a finished one for good. Shown whatever the claim order.
- `waiting: ActivityJobWaiting` — null for a job that is not current (older revision, other profile), finished, or running (Running, lease valid, current indexing epoch). Otherwise, first match: `IndexingOff` (the owner's indexing is off: Account settings → Profile → Indexing); `ProfileNotRun` (the owner's retained target is a profile this deployment does not execute: no claim takes its jobs whatever the setting — the read answers, no rank; the owner's Rebuild archive index moves it to the profile the deployment runs); `AwaitingReclaim` (Running attempt invalidated by an indexing-policy change); `RunningWithoutLease` (Running with no lease: no claim compares it, no cleanup ends it; `RetryJob` requeues it); `LeaseExhaustedPending` (Running, lease ended, attempt limit reached: the next claim ends it `lease-exhausted`); `LeaseExpiredAwaitingReclaim` (Running, lease ended: never reported as running); `Held{nextAttemptAt}` (Queued with a future attempt time); `BlockedByOlderRevision{revision}` (an older revision of the source and profile Running with a valid lease and a current indexing epoch — one whose lease ended or epoch moved does not block: the claim supersedes it first); `AwaitingLargePermit` (claim order `source-id`) / `AwaitingLargeLane` (`waiting`) for a job deferred to the large-job lane; `Queued` (claimable).
- `ahead: i64` — for a job a claim may take now (by the claim's predicates: claimable and not blocked): its rank, the NUMBER of claim candidates of all eligible owners (enabled, indexing allowed, target profile claimed, head job of a live source) that the order in force takes before it. A count only: no id, title, owner or other attribute of another owner's job appears in any response. `waiting`: a sized job — among sized candidates (the large-job lane's order); a fresh or bulk job — among the unsized candidates of its class (the order every lane takes that class in); both by (`waitingSince`, source id); an unclassified job: none. `source-id` (owner id, then source id): with one lane (`annotationSessions` 1, the permit at every claim) every candidate over all; with more lanes only a job the large-job permit is needed for (sized, or more than 100 windows), over all — any other job is taken by lanes with and without the permit, whose orders differ: none. An order, not a time estimate: older work that returns (a retry after its back-off, a reclaimed lease) moves ahead again.
- An older server does not answer the dashboard: each server serves its own dashboard. Clients of the existing operations (an older CLI) are unaffected; `chronicle rpc`/`call` of this tree can send the two operations (no command uses them).
- On demand (when a reply of an existing operation or the claim-order view changes): `chronicle/scripts/test-claim-order-compat.sh` runs the fe4f69f7 CLI against this tree's server on one owned database, under each claim order — the existing replies byte-identical between the two orders (the observation instant `observedAt` aside), and the older CLI's `activity`, `jobs` (session and bearer), `rpc`, `retry-failed preview` and `jobs retry` without a protocol error. It is not signal-safe in two short windows (between starting a server and registering it, and during the final clean-up); if interrupted, check the process group it prints at start and stop only those PIDs.

### Relevance preference and live ordering (1.8)

`ArchiveQuery` appends required `preferRelevance:bit`; `ArchiveResult` appends
required `relevanceOrdered:bit`. The server applies relevance only when the
preference is true and the parsed expression has at least one distinct positive
term under even NOT parity. Otherwise it applies the requested existing
`sort`/`direction`; this is an explicit preference contract, not a model fallback.
The result reports which ordering was applied. Empty, metadata-only, mode-only
and negative-only queries retain column ordering. Negative-only Semantic/Hybrid
membership still requires the same embeddings as before.

The dashboard initially requests this preference, retaining LastTimestamp Desc
as its browsing tuple. A deliberate column sort disables the preference and
remains sticky across text/mode edits, refresh and same-owner reconnect. The
explicit relevance action reenables it without losing the remembered column
order; clearing text or submitting metadata restores that tuple. Ordering intent
is account-scoped tab memory, not persistent browser storage. Consumers must
validate the returned Boolean: the pinned generated TypeScript primitive casts
alone do not reject an absent or incorrectly typed field.

In the Archive list, and in a search that is not answered by clauses, Boolean
membership, HEAD substring fragments, published ANN candidate sets,
authorization and `matchedView` provenance are unchanged. For every distinct
positive term, Lexical literal membership and Hybrid word membership
contribute `1/61`, once a term however many items it has.
Semantic/Hybrid contributes `1/(60+rank)`, where SQL `rank()` orders sessions by
their nearest stored-vector cosine distance among that term's same
bounded ANN candidates. Chunks are deduplicated into sessions before ranking;
equal distances share a rank. Sum contributions as PostgreSQL numeric, then order
by score descending, last message time descending with nulls last, and UUID
ascending. Negative terms contribute nothing; rows admitted only through
metadata/negative branches remain with score zero. Lexical literal membership
stays unbounded, including stale or unindexed heads; Hybrid word membership is
unbounded over published pieces and HEAD metadata.

Literal evidence is binary, not a graded full-text score. Lexical AND matches
can all tie and therefore retain recency order; OR can reward matching more
terms. In Search by clauses a session has its best score of its best clause:
matching more clauses adds nothing; sessions that only their HEAD's metadata
matches all tie, in recency order. Semantic noise is ordered, not removed. RRF scores are not confidence
and have no acceptance threshold. Dashboard Lexical substring retrieval remains
distinct from MCP's published-passage websearch/RRF algorithm; Dashboard Hybrid
and MCP read the same word lists, and Search by clauses and MCP rank by one
implementation.

In the Archive list, and in a search that is not answered by clauses, column
ordering retains version2 opaque cursors. Relevance uses version4 with
the name of the store's ranking (`postgres-terms-1`), exact numeric score text
and nullable timestamp, binding the exact expression, reader, requested column
tuple and UUID. Search by clauses names `postgres-clauses-1`, with its own
score's decimal text and the timestamp as here. A relevance cursor of another ranking (`postgres-words-1` of the
release before terms, which scored every item of a run by itself, among them), or
the unnamed version3 cursor of a release before the word search, fails `invalid`:
the page is asked again from its start. Mixed ordering versions and malformed
numeric positions fail before embedding calls. Counts retain their existing
retrieved-set scope. These are live keysets, not search snapshots: publication,
ACL, ANN or query-vector changes can shift ranks and cause duplicates or omissions
between pages; client deduplication does not guarantee complete enumeration.

Both relevance flags are required in the current wire format; missing flags do not receive compatibility defaults. All column enums, limits, model failures and query language remain unchanged. No migration, embedding/profile change or reindex is required.

`ArchiveRow.tags` is the first 32 of the session's tags, not the whole list
(owner decision Q111; no wire change, 1.9.0), on a page of `Archive` and of
`ArchiveSearch` alike. A session's tags are its HEAD metadata's and, while its
owner's indexing is on, the generated ones of its published generation, each
once, in the order of their Unicode-lowercase folds and then of the tags
themselves, both by code point. A session with at most 32 shows all of them; of
a longer list no reply carries the rest or their number: the length of `tags`
is what the row carries, not how many tags the session has. `tag:` and the Tags
column order read the whole list: `tag:` selects a session by any of its tags,
also one its row does not show, and Tags orders by the session's first tag,
which is the row's first. `head.metadata.tags` is unchanged: the HEAD
metadata's own, at most 32.

ArchiveRow.head.view is archive-only HEAD; publishedView and matchedView are
separate immutable pins. A representative matchedView does not prove that every
Boolean term matches the same revision. Both dialog panes must retain the same
selected pin, with an explicit latest-HEAD switch. LocateMessage resolves a
message's position within that required pin without scanning previous pages.

Activity is owner-only. Current HEAD/target-profile jobs and all historical jobs
are counted separately. Running state is not an active lease: active, expired and
unleased Running counts remain distinct. retryable is Current AND Failed, while
the legacy RetryJob fencing behavior is unchanged. Absent collector reports are
unknown; freshness refers to actual report receipt, not a socket connection.
All summary totals are i64 decimal strings on JSON / bigint in TypeScript.

Migration006 adds normalized per-revision info, message and bounded literal
projections plus generation tags. Backfill uses committed batches of4 revisions,
streamed message reads and transactional projection writes, without loading raw
files into JVM listing paths or calling models. Source normalization, annotation
policy and semantic profile identities are unchanged. pg_trgm1.6 is bundled in
the pinned PostgreSQL18.6 and can be installed by a non-superuser database owner.
Whole fields/messages are lowercased in PostgreSQL before fragmentation; original
normalized content and spans are unchanged. A lexical-version marker rebuilds
obsolete fragments transactionally. Content paging has no100000 offset ceiling;
GetMessages seeks by indexed position. After normalization backfill, migration017
replaces the canonical trigram GIN with `GIN(value gin_trgm_ops) WHERE head_candidate`.
The non-null mask defaults TRUE for every fragment insertion, including older
writers and historical rebuilds. Source revision updates mark the selected HEAD
and prune unlocked obsolete candidates; locked or rebuilt historical TRUE extras
are permitted. Every query still requires authorized source/revision equality:
the mask is a complete candidate superset, not authority to identify HEAD.
Historical fragments, original source data, content pins and lexical version1
remain unchanged. Restart cleanup and missing-index recovery retain the current
partial stored-column representation. Index creation and its completion marker
commit together; failed normalization backfill defers the migration.

Membership uses `value LIKE lower(pattern COLLATE pg_unicode_fast)`, without
lowercasing every candidate again. Operands containing at least two distinct
known ASCII alphanumeric trigrams materialize their exact candidate matches
before the corpus join; other operands retain per-source EXISTS early exit.
This is an access policy, not a different matching rule. Both paths preserve
whole-field folding before slicing, escaping, Boolean membership and provenance.
Raw, unfolded `ILIKE` indexing remains unsupported due to the observed Unicode
false-negative constraint.

## Published generation format (1.5)

`ArchiveRow` appends `publishedFormat:opt[PassageFormat]`, read from the same
stored generation as its authorized `publishedView` in the Archive snapshot; no
publication has no published format. HEAD metadata/source format, stale
revisions, profile hashes and Complete/Failed job states cannot substitute for
this value.

Every generation that is not retired is stored as `ContextAwareProblems`: the
database refuses any other format, or none, on such a generation (start-up
migration 22; a database that still holds one refuses the start with
`migration-required`). So `publishedFormat` of a publication and
`PassagesResult.format` of an indexed view are always `ContextAwareProblems`,
and `Unindexed` marks a revision-only view. `PassageFormat` keeps
`LegacyAnnotations` and `ContiguousProblems` as dead values without an API
version change: no response carries them. Generations in those formats exist
only as retired tombstones (row, revision, historical format and profile
labels); a pin of one answers `indexed-view-retired`. A generation stored in
another format regardless (only a manual schema change admits one) is never
relabeled or served: every read of its content view (session, chunks, pinned
messages, passages, spans, search hits) and, as its generated tags are derived
content too, every facet, tag-catalog or tag-hint read of a reader who can see
it is `unavailable`, and an Archive
page that would show it as a publication fails with `projection`.
Revision-only views and raw revisions stay readable.

Historical wire fixtures remain frozen. No migration, re-ingestion, owner retargeting or generation rewrite is implicit in the single-API consolidation.

## Agent expression predicate
Archive expressions and Activity job expressions accept `agent:main` and `agent:subagent` (field and values case-insensitive). They are ordinary metadata atoms supporting AND, OR, NOT and the existing candidate-filter policy; `producer`, `model` and `format` keep their existing meanings. Main means `SourceIdentity.subagentId` is absent or null; subagent means it is present. No title, producer/model label, filename, producer session ID or raw `parentSession` link affects classification. Archive evaluates the current HEAD identity; Activity evaluates the job's own revision identity, including historical jobs. Activity collector expressions do not accept `agent`. Expression hints expose the fixed `main`/`subagent` vocabulary for Archive and Activity jobs, independent of corpus contents. This is recorded-source classification, not cryptographic identity or proof of legacy lineage: a legacy source with no recorded subagent ID is main operationally, even if its true lineage is unknown. Missing provenance is never inferred or backfilled.

## Recorded yolo profile attribute

Archive and Activity job expressions accept `yolo-profile:<name>` as an ordinary metadata atom. The field name is case-insensitive; values match case-sensitively and exactly (`Foo` differs from `foo`). The attribute is derived only from the displayed revision's `SourceIdentity.discoveryRootId`: an exact `yolo:` prefix followed by a nonempty `[A-Za-z0-9._-]+` name other than `.` or `..`. Native/default, missing and unrecognized root claims have no value, so their positive atoms are false and negation uses ordinary Boolean semantics. Titles, tags, paths and transcript prose are never profile signals. Archive uses authorized live HEADs; Activity uses each owner's job revision, including historical jobs. Activity collectors do not accept this field. Hints use the same authorized revision universes; suggestion prefix matching retains the existing case-insensitive behavior without changing exact predicate matching. Activity `profile:` remains the annotation/index policy hash.

This is a **recorded source-root claim**, not proof of auto-discovery, original launch profile or host identity. Explicit collector roots and authenticated ingestion clients can supply such IDs; copied sessions retain their bytes under a different storage root. The dashboard labels it “Recorded yolo profile”. Existing archives expose it without rewriting tags, payloads, raw digests, source keys, revisions or receipts. No wire schema/API change, re-ingestion or backfill is involved. This display/filter helper is not a collector upload-admission policy.

MCP `search_sessions` retains its existing structured filters and PostgreSQL websearch query contract, applied to the word-cut terms, not the Archive expression DSL: `yolo-profile:` is not an MCP filter or an added structured argument. `get_session` exposes the recorded `source.discoveryRootId` for inspection. Selected-history message Find still searches only normalized message text, not this attribute.

## Selected-history message find (1.6)

`SearchSessionMessages(sessionId:UUID, view:ContentView, literal:str, cursor:str|null, limit:i32)` requires Read scope and an explicit immutable view. `Result.SessionMessageSearch` wraps `SessionMessageSearchResult{view:ContentView,hits:MessageSearchHit[],nextCursor:str|null}`; each hit is `{messageId:str,position:i32}`. No snippet, message body, exact total, regex or model request is returned or performed. Use existing `LocateMessage` and `GetMessages` with the same pin for navigation. No new MCP tool is registered.

The server matches all archived normalized `message.text` values in exactly the selected session/revision, including unindexed revisions. It does not search raw records, annotations, metadata, Archive fragments, loaded pages or current HEAD. The complete selected view (including optional generation) is validated and echoed, although text is revision-scoped. `ContentView(revision,None)` never follows HEAD. Owner/reader enabled state, current direct sharing and non-tombstoned source authorization are checked together with view validation in each page's repeatable-read transaction; cursors grant no access.

Matching uses PostgreSQL `strpos(lower(message.text COLLATE pg_unicode_fast),lower(literal COLLATE pg_unicode_fast))>0`: case-insensitive literal matching with database-collation semantics, not universal Unicode casefold. Percent, underscore and backslash are literal characters. Unicode, emoji, tabs and other accepted controls are preserved; a literal U+0000 query uses the same `\\u0000` display projection as archived text. One locator per matching message is returned in stable normalized source-position order, using position keyset pagination with limit+1 lookahead after matching.

Named bounds in `SessionMessageSearchPolicy`: nonempty scalar query <=2048 UTF-8 bytes, cursor <=4096 UTF-8 bytes, limit 1..100, selected locator JSON <=64KiB including lookahead. The database measures the limited locator selection and charges it before fetching/decoding IDs, even for unrestricted browser reads; an admitted caller's source budget is also charged. Budget excess fails explicitly with `read-budget`, never silent truncation. Each database statement has a five-second deadline (or a stricter existing deadline), including authorization, lock waits and preflight; cancellation fails with `deadline`, never no-matches or partial success.

Opaque base64url JSON cursors bind reader, session, full view, matching policy, exact query digest and last position, and are HMAC authenticated by the stable archive reader instance. Mismatch/tampering is invalid. Restart/replacement of that instance invalidates outstanding cursors; restart the find from its first page. No cursor authenticates a reader or overrides fresh authorization. APIs1.0–1.5 remain frozen, available and unchanged.


## Byte-bounded message context (1.9)

`Operation.ReadMessageContext{sessionId,view,anchor,beforeBytes,afterBytes}` returns
`Result.MessageContext{result:MessageContextResult}`. `MessageContextResult` carries
`sessionId`, the exact `view`, a resolved `anchor:PassageSourceSpan`,
`excerpts:ContextExcerpt[]`, and nullable `previous`/`next:Span`.
Each excerpt is `{source:PassageSourceSpan,role:str,text:str}`; source carries
`messageId`, `messagePosition`, `start`, `end`. There is no whole-message or raw
payload, parent ID, timestamp, snapshot, or synthesized text separator.

MCP `read_message_context` requires exactly these five arguments:

```json
{"sessionId":"00000000-0000-4000-8000-000000000001","view":{"revision":1,"generationId":null},"anchor":{"messageId":"m0","start":0,"end":12},"beforeBytes":2048,"afterBytes":2048}
```

Copy `session.id`, the complete `session.view`, and one `chunk.spans` entry from
a search hit. The existing search/session/chunk/span shapes are unchanged; a
multi-span chunk permits independent navigation from each span. Unlike older
MCP content tools, this tool requires a nested `view` with both fields present
(`generationId` may be null). Unknown/missing fields are invalid. Read scope is
sufficient; browser/Raw scope, indexing work and model requests are not needed.

Offsets address archived normalized UTF-8 bytes, half-open, on Unicode-scalar
boundaries: `0 <= start <= end <= message UTF-8 length`. A zero-width anchor is
valid, including at a message boundary. The anchor is included in full and may
not exceed2048bytes (`read-budget`); it is never silently clipped. Each required
side budget is zero (direction disabled) or4..2048bytes. Positive budgets admit
any Unicode scalar, not necessarily a grapheme cluster. Expand first within the
anchor message, then into at most four adjacent messages per side. Stop at the
first scalar that does not fit remaining bytes; do not skip it. Encountered
empty messages count toward the adjacency cap. Omit a nonempty neighbor when
no scalar fits; keep continuation at the preceding returned boundary. The
anchor itself is always retained, including when zero-width. Return at most nine excerpts in
source order, with the anchor message merged once and original roles/boundaries
preserved. Every excerpt's UTF-8 bytes equal exactly its source slice; no text
separators are injected.

`previous`/`next` are zero-width spans at the outer returned boundaries, nonnull
iff bytes or messages remain in that direction. Continue with that anchor and
the exact same session/view, setting the other direction to zero. At a message
start/end, navigation proceeds into the neighbor. Empty sequences advance by
position. Boundary metadata can repeat, but continuation never repeats text.

`PostgresArchive` delegates to its private `PostgresContextReader`, with one
REPEATABLE READ source transaction, fresh same-session ACL/pin validation and a
five-second per-statement deadline (preserving stricter configured deadlines).
Direct numeric message location, byte lengths and scalar-boundary projections
are bounded; only bounded exact-source excerpt text is selected. Complete
selected JSON framing/metadata is measured and admitted before text transfer to
the JVM. The endpoint always applies a cumulative64KiB source cap, including
numeric source projections and excerpt framing, even with an unrestricted
caller; admitted callers additionally consume their own cumulative budget.
Generated serialized `Result.MessageContext` and the complete MCP tool-content
wrapper (including its additional JSON string escaping) are each capped at128KiB. These are
conservative initial resource limits, not measured semantic sufficiency.
PostgreSQL may inspect/decompress full stored text internally: this bounds
application transfer, not database CPU independently of source size.

Public HTTP supplies explicit fresh bearer authentication before and after this
new read and compares the captured global security epoch. Browser API1.9 uses
fresh `currentBrowser` and the same epoch policy. Live MCP tester calls retain
fresh captured-run authority through `ReadAccess.blocking`. The old two-argument
MCP handler cannot invoke context without explicit fresh authority; the nine
older tools retain their former behavior. Source ACL/pin validity is checked
in the source transaction's snapshot; credential/epoch checks are delivery
checks, not a second source snapshot. Global epoch changes can conservatively
deny an unrelated context read. No final check can prevent revocation occurring
after that check or retract a previously delivered result.

Malformed ranges, scalar cuts and side budgets return `invalid`; absent,
unauthorized or purged source/message/view returns `not-found`; an authorized
retired generation returns `indexed-view-retired`; source/caller/result limits
return `read-budget`; SQL cancellation returns `deadline`. The one-shot MCP
runner retains named `deadline` and `indexed-view-retired` failure codes with
a generic sanitized message and no automatic retry. Ordinary append or
republication preserves old full pins; foreign session/revision generations
never fall back to HEAD. APIs1.0–1.8 signatures/codecs remain frozen, and reject
the new operation/result branch explicitly rather than fabricating compatibility.

## Archive-expression source cards (current 1.9)

Browser `Operation.ArchiveSearch{query:ArchiveQuery}` returns
`Result.ArchiveSearch{result:ArchiveSearchResult}`. The result contains a
`page:ArchiveResult` and one ordered `ArchiveSearchEvidence{sessionId,matches}`
per page row. Existing `Operation.Search`, `SearchQuery`, structured `SearchFilter`
and all MCP tools are unchanged; no Archive-expression MCP tool is added.

The application shares Archive expression parsing and validation with ordinary
Archive browsing, and for a request that is not answered by clauses the query
embeddings (one request for each distinct text of a term, none in Lexical); a
request answered by clauses embeds each distinct clause text once. For a request
that is not answered by clauses one shared PostgreSQL kernel
implements both paths: identical all-authorized-live-HEAD universe, Boolean
membership, candidate restrictions before ANN limits, ranking by the distance
to the stored vectors, keysets, i64 totals and count scope. Source cards use the same
REPEATABLE READ transaction for page selection and evidence. There, the selected page
(including lookahead and retained ANN witness IDs) is materialized once in a
transaction-local relation; admission does not rerun candidate retrieval.

Each `ArchiveSourceMatch{view,span,kind,operand,summary}` has its own immutable
view and exact normalized-source UTF8 byte span; `operand` is the term's text, in Search by clauses the clause's text. In Lexical, literal evidence
selects actual HEAD messages using PostgreSQL whole-field `lower`/`strpos`, never
metadata fragments or a fabricated first chunk. Whole-field folded character coordinates
are mapped to original scalar boundaries by bounded binary search over lengths
of PostgreSQL-lowercased original prefixes, then converted to UTF8 byte offsets.
Under pinned `pg_unicode_fast` default Unicode lower, U+0130 expands, while
contextual sigma changes character value but not length; prefix lengths remain
strictly monotone. Matches inside an expansion round outward to the original
scalar. SQL checks the enclosing prefix-length inequalities; a violated
projection invariant fails rather than returning an unrelated preview. In a
search that is not answered by clauses, in
Hybrid, `Literal` evidence is a term's word match: the published view and, in the
piece of the lowest ordinal that holds every item of the term, the bytes of the
first item, in typed order, that the word match asks for and that stands in the
piece's text as typed; else that piece's whole span (every asked-for item held by
stem, or in the piece's summary or tags). An item is asked for when its own word
query is not empty: not an item without a word, and not one all of whose words
the store drops (on PostgreSQL the stop words of the `english` configuration):
`a zebra and a quince` shows `zebra`, never an `a` or `and` that stands in the
piece. Which items the store drops is asked of the store, once a search and only
for a term of several items that has a word place on the page.

In a search that is not answered by clauses, semantic evidence comes only from
retained positive-term ANN candidate IDs,
ordered deterministically by the distance to the stored vector, term order, the chunk's
place in its session and chunk ID. The selected chunk is fetched without
retrieval or model calls, after validating
its exact same-session generation/revision pin. At most two representative
matches are returned: word or literal places first (in Hybrid one a positive
term, in the terms' order), then semantic chunks not already shown, two in
all. Representatives are bounded, not exhaustive and not
proof of every Boolean operand. Negated terms do not supply evidence (double
negation is positive). Metadata-only, negative-only and metadata-text-only rows
may have no evidence. HEAD and older published matches can coexist without
pretending their revisions are identical. Summary is null for Literal and the
selected stored chunk summary for Semantic.

`ArchiveSearchPolicy` bounds page size to10 and matches per row to2. Mandatory
cumulative source/locator admission is256KiB, including selected page metadata
(of a session's tags the at most 32 its row carries, once),
lookahead, cursor-anchor materialization, view projections and selected complete
chunk JSON; admission occurs before selected variable-sized fields are fetched
or decoded. Caller source budgets are additionally charged, never enlarged.
Serialized generated `Result.ArchiveSearch` is capped at128KiB. Every statement
(including ACL, cursor resolution, page execution and witnesses) has a thirty-second
deadline or the stricter inherited timeout. Browser source-search requests have a
sixty-second transport deadline, allowing for query embeddings and multiple bounded
source statements; ordinary browser request deadlines are unchanged. These are
per-statement and transport budgets, not a single database transaction deadline. Oversized reads fail `read-budget`,
cancellation fails `deadline`; neither truncates rows, drops required evidence,
changes retrieval membership nor silently falls back. PostgreSQL may inspect
full stored message bodies internally; these limits bound application transfer,
not independent database CPU. Lexical/Hybrid text execution sets transaction-local
`work_mem` to at least16MB (preserving a higher inherited setting) to reduce lossy
bitmap rechecks, without forcing GIN or correlated scans for every query. PostgreSQL applies this budget per plan node,
not per request or process; it is not a global memory cap. Ordinary Archive browse
shares this memory policy, retaining unrestricted materialization and its existing
page-size contract.

Browser dispatch uses explicit fresh `currentBrowser` and the context-read
captured security-epoch delivery checks, before and after the source read.
Source ACL and immutable views are validated in the shared source snapshot;
retired/foreign pins never redirect to HEAD. The existing final-check revocation
race boundary remains unchanged.

## Search by clauses (current 1.9; no change of the model)

A request of `ArchiveSearch` in Hybrid or Semantic mode that prefers relevance is
answered by clauses when its expression converts into OR-ed clauses, at most 16 at
every step of the conversion, each with a text that is not negated and of at most
2048 characters. A clause is the texts that an AND joins, written or not (`a AND b`
is the clause `a b`), the texts that a NOT excludes, and a formula of fields; OR and
NOT are distributed. A clause that asks for a text and excludes it is dropped, and
clauses of the same texts and exclusions are one, under the OR of their fields; an
expression of which no clause is left (`a AND NOT a`) is answered with no row and a
total of zero, with no embedding. Each clause embeds its texts as one text, once (a
request, each distinct clause text once); a negated text is not embedded.

A clause's candidates are the at most 1000 pieces of the sessions that pass its
fields, nearest to that vector, and in Hybrid at most 1000 more that hold every item
of the clause in ONE piece (an item's words as a phrase), while at most 10000 such
pieces exist in the sessions that pass its fields; above that the words only raise
the candidates that hold them. The sessions that pass a clause's fields are the
published sessions that the reader may read and whose owner's indexing is on, each
by the fields of its HEAD, as in the list. A clause's leg is completed, counted
first under a field, or fails `unavailable`, as a leg of Indexed search is ("Indexed
search and count scope"). A candidate that holds every item of an excluded text (by
stem; in its text, summary or tags) is dropped; an excluded text of which the store
keeps no word excludes nothing. Candidates are scored as Indexed search scores them.

In Hybrid a piece of a session that waits under another embedding space ("A change of
the embedding space": published, and not embedded again) stays a candidate by its
words alone: as one of the at most 1000 pieces that hold the clause's items best,
while at most 10000 hold them with such pieces counted. It has no distance and no
place among the vector ranks, and its score is its lexical part alone. Indexed
search takes no such piece, so for a text that a waiting piece matches the two can
rank and score one embedded piece differently. In Semantic a waiting piece is no
candidate.

In Hybrid a session is also found by its HEAD's metadata, published or not: ONE
metadata value holds every item of the clause (for `a AND b` one value holds both),
no metadata value holds an excluded text, the HEAD passes the clause's fields and its
owner's indexing is on; for that clause such a session has at least the score `1/61`.
In Semantic no session is found by a metadata value. A session takes its best score
of its clauses, for each the larger of its best piece's score and, where a metadata
value matched, that `1/61`: matching more clauses, or a piece and a metadata value,
adds nothing. Rows are ordered by that
score descending, last message time descending with nulls last, and UUID ascending;
`total` counts the sessions that are a candidate or such a metadata match, not every
match of the archive; `textScope=BoundedCandidateSets`,
`annChunkLimitPerOperand=1000`. The cursor is of version4 and names the ranking
`postgres-clauses-1`; a cursor of the list's ranking fails `invalid` here, and this
one there, before any embedding call.

Evidence is at most two places a row, of the session's best pieces in the order of
their scores; a piece that several clauses found counts once, at its best score and
for the clause that gave it. In Hybrid a piece that holds its clause's items is one
`Literal` place: the bytes of the first of the clause's asked-for items, in typed
order, that stands in the piece's text as typed, else the piece's whole span; no
summary. Any other piece gives `Semantic` places, its spans, with the piece's
summary. `operand` is the clause's text. `matchedView` is the published view where
a piece of the session was found; a row that only a metadata value selected has no
evidence and its `matchedView` is the HEAD's view. A piece that is shown is read
through the row's published view and checked as a witness is checked today: a
word's place needs a piece of one span whose text has that span's length in bytes,
else the whole request fails `projection`. The text's bytes are not compared with
the source's, so a stored text of that length and other bytes is answered, and its
place is where the item stands in the stored text. A search with a candidate whose
score is no finite number (in Semantic, a stored vector of length zero) is refused,
`projection`, with the UUIDs of the session and of the chunk.

The bounds of "Archive-expression source cards" hold (page size, matches per row,
source admission, the result's cap, the statement deadline; in Hybrid the floor of
`work_mem`), and every statement of the request runs in one REPEATABLE READ
transaction. Admission charges the page's rows, as many as the page has (there is no
lookahead row: whether a next page exists is known from the merged sessions), each
view projection and each shown piece's complete chunk JSON; the clauses' candidates
and the HEADs' ids, times and flags never leave the read and are not charged.

Every other request of `ArchiveSearch` (Lexical, another order, a clause without a
text, more clauses, a longer text) is answered as the list answers it, by terms.
