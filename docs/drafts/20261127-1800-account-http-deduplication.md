# Account HTTP code: one shared implementation for Haystack, Manure and Chronicle

Status: stages 1 to 5 on `main` (stage 4, shrunk by the owner (Q235), landed on 28 November 2026 as `37e9bd0e` after a review of seven findings; stage 5, judged the same way, landed as `ed1f583a`); fix 2 (Haystack's strict digest reader) and fix 3 (Chronicle's session cookie name), each reviewed, landed; fix 1 (a per-client limit on password sign-in attempts and one gate for every password check of a caller without a session, in all four services): part A landed as `f84bba08`, part C (Manure) landed, part B (Chronicle), reviewed twice, landed; with it all three security fixes are on `main`. Q246 (a locked account
answers like a wrong password, the authenticator opens it, Manure's unlock is keyed by the client) is on `main` with the
commits that carry this line, in two units of one branch: S, the server side in all four services, and W, the sign-in
page's code field and texts. This file records the work for a reader
who has not seen the plan it condenses (`account-glue-dedup.md`, a survey kept outside the repository).

## What the work is and why

Haystack, Manure and Chronicle each carry their own HTTP side of accounts around the shared account logic of
`shared/service-auth`: cookies, Host and Origin checks, same-origin proof for writes, credential selection, tokens
declared in the configuration, and the account routes. A fourth service, Blabber, needs the same. The question was
whether to copy Haystack's code into Blabber or to move it into a shared module that all of them use.

## The owner's decisions

- **Q204**: "Option 2. Check if we have a shared library already. If thre is duplication across
  manure/haystack/chronicle -- deduplicate!"
- **Q214**: "Fix the three security-relevant ones (1 to 3), each as its own change with a failing test first;
  record the minor ones"
- **Q216**: "Land each stage and each fix on `main` when it is verified and reviewed; I am told at each landing"

Option 2 is read as: move the code into a shared module the services use; where the move cannot be made without
changing what a service's tests assert, stop.

## The three questions

**Was there a shared library?** Yes. `shared/service-auth` (sbt project `serviceAuth`) already held about half of
the account plane: the HTTP-neutral dispatcher of every account route except five (login with imperative accounts
off, logout, the account read, token issue, token revoke), the account JSON protocol, sessions, issued tokens,
attempt limits, the client-address rule and the cookie lifetime. All three services call that dispatcher. No shared
code touched http4s, cookie names or attributes, Host, Origin, Fetch Metadata, configured tokens or configuration
parsing. Its classpath already carried http4s.

**How much was duplicated?** About 585 lines of glue in Haystack, 510 in Manure and 575 in Chronicle. Of 29
responsibilities compared between Haystack and Manure, 4 were textually the same, 8 were the same rule written
differently and 17 were different rules (9 deliberate, 5 drift, 3 with no reason found). Chronicle shares with the
other two the pipeline around the dispatcher and nothing at the store level: it keeps its own tables.

**Why one module with per-service parameters, not one behaviour?** All three run http4s on Ember with cats-effect
`IO`, so one implementation can serve them. But the composition of the rules differs and is pinned by each
service's tests: the Host and Origin rules, the same-origin proof for cookie writes, the status of the same refusal
(a bearer token on the account plane is 401 in Haystack, 400 or 401 in Manure, 403 in Chronicle), cookie value
trimming, when configured digests are read. Changing any of these would change tested behaviour. So the module
owns the mechanisms, and each service passes its policy values (hosts, origins, cookie names, which rule variant it
selects) and maps each refusal to its own failure code, message and status.

Placement: two packages inside the existing `serviceAuth` project, `ponygirls.auth.boundary` (HTTP-neutral) and,
from stage 2, `ponygirls.auth.http4s`. No new sbt project, no change to `build.sbt` or the lock files.

## Stages and fixes

Stages, in order:

1. Haystack's transport rules, configured tokens, declared-user validation and imperative settings move into
   `ponygirls.auth.boundary`; Haystack keeps thin façades.
2. Haystack's account service and the five account routes move into the shared module (service and http4s adapter).
3. The parameters Blabber needs (cookie-only routes, an actor helper for domain routes, its id rule, its indexing
   service), so that Blabber uses the module instead of a copy.
4. Manure adopts the shared code (reply writer, pipeline, configured tokens with per-check reading, the shared
   account store over its transactions).
5. Chronicle adopts the pipeline only; its store, typed scopes and static tokens stay.

**Stop rule, every stage.** The stage stops and nothing of it lands if an existing test file needs any edit beyond
an import line, if the expected counts of Haystack's `HttpAuthenticationCountTest` change, or if a pinned status,
failure code, message, cookie string or log line changes.

Fixes, after the stages, each its own change with a failing test first (Q214):

1. A per-client limit on password-login attempts in all three services. Today Haystack has none while imperative
   accounts are off, Manure keys its limit by the socket peer (behind its proxy that is the proxy, one bucket for
   all clients), Chronicle limits concurrency only.
2. Haystack's strict reader for token-digest files: today it opens any path, so a FIFO would block start-up or a
   reload; Manure's bounded reader refuses non-regular files.
3. Chronicle's session cookie gets a `__Host-` name. This logs every Chronicle user out once.

## What stage 1 did

**Moved** from `haystack/server/src/main/scala/haystack/auth/Auth.scala` (230 lines before, 151 after) into
`shared/service-auth/src/main/scala/ponygirls/auth/boundary/` (about 465 lines in three files):

- origin canonicalisation and Host parsing (`CanonicalOrigin`, `RequestAuthority`);
- the origin policy: Host admission, Origin admission, the same-origin proof for writes, the account-plane rule
  with the `X-Account-Request` header on opted-in plain-HTTP origins (`OriginPolicy`);
- session cookie serialisation and selection (`SessionCookie`, `SessionCookies`);
- credential selection: one bearer or the session cookie of the request's security class (`CredentialSelection`);
- the digest-file reader, configured tokens and declared-user validation (`DigestReader`, `ConfiguredTokens`,
  `DeclaredUsers`, `DeclaredIdRules`);
- the imperative-account settings (`ImperativeConfig`, `KeyFilePolicy`).

**Shared interface, in brief.** Request checks throw `BoundaryRefused(Refusal)`; configuration loaders return
`Either[ConfigRefusal, A]`. Parameters where services differ: `SecureAttribute` (`Last` for Haystack,
`BeforeMaxAge` for Manure), `CookieValue` (`Trimmed`, `Exact`), `DeclaredIdRules` (`Haystack`, `Manure`),
`DigestRead` (`Snapshot`, `PerCheck`), `DigestReader` (`Stream`, `Bounded`), `KeyFilePolicy`
(`LiteralStorePrefix`, `NormalizedPath`), `CredentialAccept` (`BearerOrCookie`, `BearerOnly`). An `OriginPolicy`
parses a configured origin only when a check first needs it and keeps the parse; `OriginPolicy.load` validates
every origin up front. `ConfiguredTokens.live(userId, tokenId, digest)` answers whether a persisted grant is still
live. The values Manure will need in stage 4 are implemented and tested now, so stage 4 does not widen the types.

**Stayed in Haystack**: its configuration types (`AuthConfig`, `UserConfig` and the rest), configuration parsing,
the reload loop, and façades with today's names and signatures (`Tokens`, `Origin`, `Sessions`, `Auth`,
`RequestHeaders`, `Presented`, `Authenticated`). A private `Refused` object maps every shared refusal to Haystack's
`Fault` with today's code and message, by an exhaustive match. `AuthConfig` compiles its origin policy once per
configuration value (a lazy member); a reload builds a new configuration value and so a new policy.

**Review round.** An advisory review found three blockers, all fixed with a failing test first: the façades rebuilt
and validated the whole origin policy on every request, which changed which failure wins for a configuration built
without `Auth.load` and cost work on requests refused at the Host check; the request-header type printed bearer
tokens and cookie values in its string form; and (advisory) Manure's key-file check on the normalised path and a
grant-liveness check without the user type were missing. The regression test for the first passes unchanged
against the code before the move.

**Verification.** `scripts/verify haystack` and `scripts/verify all` passed on the first round. Haystack JVM
suites: 40 suites, 758 cases before the review round; 41 suites, 764 cases after it (one new regression suite).
Shared JVM: 44 suites, 359 cases on the first round. Manure backend 303 cases, Manure native 411, Chronicle
backend 1464, all unchanged by the stage. The counts of the verification of the landed tree are in its landing
report. No existing test file of Haystack changed; Manure and Chronicle are untouched.

## What stage 2 did

**Moved** from `haystack/server/src/main/scala/haystack/auth/AccountService.scala` (172 lines before, 73 after) and
`haystack/server/src/main/scala/haystack/http/Http.scala` (469 lines before, 343 after) into `shared/service-auth`:

- `ImperativeRuntime` and the account service itself (`DeclarativeAccountService`, package `ponygirls.auth`):
  credential resolution with configured tokens first, liveness, password login, the imperative and indexing
  dispatch, logout, the account read, token issue and revoke. It reads the service's configuration exactly where
  Haystack read it, so the number of reads per route (pinned by `HttpAuthenticationCountTest`) is unchanged.
- The storage it needs as a port, `AccountStore` / `AccountStorage`, with `SharedAccountStorage` making exactly the
  calls on the shared tables that Haystack made.
- The account routes (`AccountPlane`, package `ponygirls.auth.http4s`): the five endpoints, the imperative and
  indexing pipelines, the account boundary and body envelope, the reply writer, `Retry-After` on a 503 outside the
  dispatcher, and the telemetry labels.

**Shared interface, in brief.** `DeclarativeAccountService[S <: AccountSnapshot[S]](storage, current, runtime,
indexingService, indexingPolicy, scopes)` with `install`, `reloaded`, `suspended`, `resolve(select: S => Presented)`,
`live`, `login`, `imperativeLogin`, `imperativeRequest`, `indexingRequest`, `logout`, `account`, `issue`, `revoke`.
Refusals are `AccountRefused(AccountRefusal)`. `AccountPlane[S](service, AccountPlaneSettings[S])` with `routes`, plus
`AccountPlane.label` and `AccountPlane.headers`. The settings carry the service's transport supplier and origin
policy, cookie names and attribute order, JSON responses, failure codes and statuses, the audit sink, what ends with a
session, the client address, admission and labelling of authenticated requests, the body timeout and the `Retry-After`
choice.

**Stayed in Haystack**: `AccountService` with its constructor and methods as a façade that maps the shared refusals
to its `Fault`s; `HaystackIdentityHistory`; `Http` with its constructor, the domain routes, the access log, the
per-principal rate limiter, the live sockets and the legacy `/api/v1/login` and `/api/v1/logout`. Haystack passes
`SecureAttribute.Last`, its `json` response, its failure-code mapping, its status map, one JSON log line per security
event, `LiveHub.endSession`, a loopback-trusting client address, its rate limiter, the access-log attribute, a 30 s
body timeout and `Retry-After` on 503.

**Tests.** New shared suites state the service's and the plane's rules over the shared types and run on a hand-written
in-memory store and on the shared PostgreSQL tables (dual tests); the value Manure will use for `Retry-After` was tested
first. No existing test file changed. Inner loop: Haystack JVM 41 suites, 764 cases; `serviceAuth` 21 suites, 193 cases,
PostgreSQL cases executed.

**Review round of stage 2.** Three changes to the shared interface, each tested first:

- *Login admission.* `AccountPlaneSettings.loginAdmission: LoginAdmission` is required, with no default: `Unguarded` or
  `Guarded(admit: Request => IO[Unit])`. A guard runs before a declared user's password is verified (imperative
  accounts off); an error it raises refuses the attempt with that error's failure. Haystack states `Unguarded`, which is
  what it did before; its imperative dispatcher, with its own limits, is unchanged. The owner's later fix (a per-client
  limit on password-login attempts in all three services) plugs in here.
- *One scope.* The scope parameters of the service and the plane are gone. `AccountScopes.Api` (`["api"]`) is the one
  scope the account read advertises, `POST /tokens` accepts, and issued and configured tokens carry: the shared tables and
  the services' authorisation represent nothing narrower. Haystack's answers are unchanged.
- *No-store.* Every final response of the account plane carries exactly one `Cache-Control: no-store`, whatever the
  service's responder writes; a responder that already writes exactly that keeps its headers as they are (Haystack).

Also in that round: a failure code the protocol does not know is normalised to `unavailable` once, before body and
status are derived; Haystack's translation of a shared refusal into its `Fault` keeps the cleanup failures (a failed
rollback or close) that the transaction engine attached; the new suites run on a fixed clock with timers that never
fire and a fresh credential runtime per case, and the new PostgreSQL suite fails with setup instructions where the
module's older suites skip. A browser session's id (`session-<uuid>`) is a row id, not a secret: Haystack logs it as
`tokenId`; the session's cookie secret and its stored digest are what the string forms never print.

**What stages 3 to 5 still need** (not provided yet): for Blabber, a cookie-only credential kind, an actor helper for
domain routes, refusing a token secret as a password, an install hook for retained declared ids, its indexing service
key, and a shared version of Haystack's domain-route credential pipeline if Blabber wants it; for Manure, an owner-key
mapping in the shared store, a store over its own transactions and memory dummy, a hook for grant revocation inside the
transaction, the "configured and issued at once is ambiguous" precedence, a boundary parameter in place of the fixed
origin-policy boundary (its Host and TLS context, three cookie names), its body handling of indexing requests, its
login throttle, and statuses that depend on the route; for Chronicle, the reply writer and pipeline as separately
usable functions. Narrower token scopes need a store and an authorisation model that represent them first.

## Stage 3: what Blabber's accounts unit needs

Written before stage 3's code. Sources, read on 2026-11-27: **R** = `blabber/README.md` of branch `product/blabber`
at `2c444ad4` (into which `product/blabber-u9` was merged meanwhile), section "For the accounts unit" (lines 363-400)
unless a line is given; **M** = `blabber/models/current.baboon` there (header comment, `Failure`, `Identity`); **D** =
`docs/drafts/20261127-1430-blabber-product-design.md` on `main`, read with the owner's later corrections (the shared
module; administrators are the accounts administrators, only on a browser session, Q209; the browser password is
separate from every bearer secret; a declared id stays bound to one principal). "After stage 2" is what the shared
module has at `58c40b55`.

| # | Need | Source | After stage 2 | Missing |
|---|---|---|---|---|
| 1 | A caller per request, before the body: account id, account type, credential kind (bearer or browser session), credential id | R 365-369; `Caller` (`blabber/.../domain/Model.scala:116`) | `CredentialSelection.resolve`, `DeclarativeAccountService.resolve` (`Captured`: user id, type, token id, cookie or not) | one call that also gives 2 and 3 |
| 2 | The account's display name | R 371 (`Caller.displayName` at each `join`) | read only inside the service | the directory entry's display name with the caller |
| 3 | The administrator flag, read per request, effective only on a browser session | R 369-370, R 142; M `Identity.admin`; D 4.8 (`ImperativeAccountSql.admin` requested) | computed privately inside `ImperativeAccounts` | a public read (service level and connection level) |
| 4 | A route served by one credential kind only; the other kind is `forbidden` for an authenticated caller, decided first | M header ("forbidden: a route used with the other kind of credential (the caller is authenticated)"); R 139-142; D 4.4 table | `CredentialAccept.BearerOnly` refuses a cookie *before* authentication (Haystack's `/mcp`, `unauthorized`); no browser-only kind | a post-authentication kind check. The earlier list's "cookie-only `CredentialAccept`" would refuse before authentication and contradict M |
| 5 | `X-Account-Actor` on browser-session requests of the service's own routes (not `whoami`, not the socket): missing or malformed `invalid`, another account's `conflict` with reason `actor-mismatch` | M header, M `Failure` reasons; R 396-398; D 4.5 | `AccountJson.requireActor` (untyped `AccountFailure` codes), applied by the account plane only | the check on domain routes, with typed refusals so that only the mismatch gets the reason |
| 6 | The same-origin proof for every cookie `POST` | D 4.5 | `CredentialSelection.resolve(mutate = true)` | — (already there) |
| 7 | The re-check of authority after the body and after a pull's waits, before delivery | R 368; D 4.7 | `live(captured)` (no transport re-check); Haystack's own `revalidate` in its `Http.scala` | a shared re-check for a service's routes |
| 8 | The session cookie renewed on use | D 4.4 | `SessionCookie.serialize`; Haystack renews in its own `delivered` | a shared renewal for a service's routes |
| 9 | The live socket's standing: does the browser session still authenticate, is the account an administrator now | R 381-384; `LiveSessions.standing` | `live(captured)` (a boolean) | a re-read giving both |
| 10 | Ending live connections after logout, a replacing login, any session revocation; `accountChanged` after role, enabled or display-name changes | R 385-389 | `AccountPlaneSettings.endSession` with the session *secret* (logout, replacing login); every dispatcher change reaches `audit` as an event with its target (`account.admin.granted`, `account.disabled`, `account.password.changed`, ...) | see "found, not built" below |
| 11 | No bearer secret (configured or live issued token) accepted as a password; same `401` as a wrong password | D 4.4, D 4.10 (acceptance); owner's correction | none: any password that verifies signs in | a service choice; Haystack keeps accepting (its stack derives the operator's password from a token file, D 4.10) |
| 12 | Attempt limits per client address on `POST /login` | D 4.6 table | `LoginAdmission` (required; `Unguarded` must be written out); `AttemptLimiter` | nothing to build in stage 3 (fix 1); the README states what Blabber passes |
| 13 | Declared ids `[a-z0-9][a-z0-9._-]{0,31}` | D 4.2 | `DeclaredIdRules` (a trait; Haystack's and Manure's values) | Blabber's value |
| 14 | A declared id bound to one principal: Blabber's own check of the declared ids (`declared_ids`, `reinstatedIds`) in the installing transaction, at start and every reload; refused installation writes nothing | D 4.3; R 399 | `install` = the shared collision check and reconciliation only | an installation hook in the same transaction |
| 15 | Its own indexing-preference key | D 8.2 | `IndexingService` with three keys | `IndexingService.Blabber` |
| 16 | `Identity.actor` from the shared rule | R 372-373 | `AccountJson.actor` | — (already there) |
| 17 | Retained names for imperative creation (chat columns) | D 4.7 end | `SharedAccountStorage(transactions, history)` | — (already there) |
| 18 | Host and Origin model, cookies `__Host-blabber` / `blabber-dev`; account plane with its one scope, `endSession`, a bearer on the plane `401` | D 4.4-4.6 | `OriginPolicy`, `SessionCookies`, `AccountPlane` | — (already there) |
| 19 | `LiveSessions.allowsOrigin`: the one `Origin` of an upgrade is the service's own | R 380 | Blabber's configured origins; `OriginPolicy.validateTransport` | — (already there; the count check is Blabber's) |

Choices the mechanisms leave to Blabber's unit, named so that it makes them: whether its own domain code keeps its kind
check once the shared one runs (4); which of its routes require the actor (5; the socket and `whoami` do not); whether
it reads the administrator flag in the account transaction at admission or again in its chat transaction (3); how its
live sockets keep the session secret that the standing re-read needs, since `LiveSessions.standing` receives a
`Caller` without it (9); its token-id and login rules (13: Haystack's, unless it states others); the content of its
installation check (14).

## What stage 3 did

**Added to the shared module** (each test first; signatures in brief):

- `DeclarativeAccountService` takes two more choices, without defaults: `BearerSecretPasswords` (`Accepted` |
  `Refused`) and `DeclaredInstallation[S]` (`Reconciled` | `Own(install: S => IO[Unit])`). With `Refused`, a password
  that is the secret of a configured token or of a live issued token is refused as a wrong password is: after the
  declared user's verification (the throw rolls the new session back) and inside the imperative core's verifications
  (a wrapped `PasswordHasher`, so failure counting is a wrong password's). `install` runs the chosen installation;
  `SharedAccountStorage.checked(check: (Connection, S) => Unit)` runs the service's rule under the directory lock, after
  the shared collision check and before the reconciliation, in one transaction.
- `identify(select: S => Presented): IO[Identified]` and `standing(captured): IO[Option[Identified]]`, with
  `Identified(captured, displayName, administrator)`; `administrator` is read in the same transaction for a browser
  session and is false for every bearer token. `ImperativeAccounts.administrator(userId)` (the rule of the
  authenticated operations, now one private function both use) and `ImperativeAccountSql.administrator(c, settings,
  declared, userId)`.
- `ServiceCallers[S](service, ServiceCallerSettings(origins, cookies, cookieOrder))` with `admit(r, route)`,
  `recheck(r, route, admitted: Captured)`, `renewed(response, current: Captured)`; `CallerRoute(accept:
  CredentialAccept, serves: RouteCredential, mutate, actor: ActorRule)`; refusals `CallerRefused(CallerRefusal)`
  (`CredentialKindNotServed`, `ActorRequired`, `ActorMismatch`). Admission order: transport and the one credential, its
  authority, the kind the route serves, the actor.
- `DeclaredIdRules.Blabber` (`[a-z0-9][a-z0-9._-]{0,31}`; token ids and logins as Haystack's) and
  `IndexingService.Blabber` (key `blabber`).

Corrections to the plan (7.6, 8): the bearer-secret rule is the service's choice, not an `AccountPlane.routes`
parameter, because the imperative core verifies passwords too; the per-route kind is checked after authentication
(Blabber's contract answers `forbidden` to an authenticated caller), not as a `CredentialAccept.CookieOnly`; the
design's `ImperativeAccountSql.admin` is `administrator`. The stage-2 constructor signature of
`DeclarativeAccountService` stays as a package-private secondary constructor with Haystack's choices, because the
stage-2 suites construct the service with it and their files may not change.

**Haystack** moved its own routes' `admitted`, `revalidate` and the cookie renewal of `delivered` onto
`ServiceCallers` (`RouteCredential.Either`, `ActorRule.NotRequired`; `/mcp` with `CredentialAccept.BearerOnly`);
`AccountService.caller` maps the shared refusals to the same `Fault`s. Its legacy logout, live upgrade and the access
log's own lookup keep `AccountService.resolve`. The stop rule did not trigger: no existing test file changed, and
`HttpAuthenticationCountTest`'s counts are as before. It passes `BearerSecretPasswords.Accepted` (its Home Manager
stack derives the operator's browser password from the operator's token when no hash is supplied,
`nix/hm/agentic-services-credentials.py`) and `DeclaredInstallation.Reconciled`. Manure and Chronicle untouched.

**Tests.** `ServiceCallersContract` runs a test-only consumer, wired as Blabber's unit will be (its own routes for
bearer only, browser session only, either, `whoami`, an administrator-only route and a waiting `pull`; the account
plane with `Refused` and a `Guarded` login admission; its own declared-id rule and indexing key), on the in-memory
store and on the shared PostgreSQL tables (`MemoryServiceCallersSuite`, `PostgresServiceCallersSuite`, 12 cases each);
`ServiceCallersTypesSuite` and `BlabberIdRulesSuite` beside them. Failing first: with each new rule disabled in one
run (no password rule, no kind or actor check, no administrator read, the own installation ignored, Haystack's id rule
for Blabber's), 8 of 12 cases failed on each backend and the id-rule case failed, each at the assertion of the
disabled rule; the four that passed exercise what was not disabled (the re-check, `Accepted`, the indexing key, the
login guard).

**Verification (inner loop only).** `nix develop .#backend --command bash shared/service-auth/scripts/test-postgres.sh`:
25 suites, 232 cases, PostgreSQL cases executed, no skip (before: 21 suites, 205 cases). `nix develop .#chronicle
--command bash haystack/scripts/test-postgres-scala.sh`: 42 suites, 765 cases (before: the same). `manureServer` and
`chronicleServer` `Test/compile` pass against the changed module. `scripts/verify`, the native, browser and VM checks
were not run (the owner runs them behind a load gate). The Haystack suites ran on the final tree; the first code commit
alone (Haystack's construction choices without the pipeline move) was compiled, not tested.

**Found, not built.** Blabber's live hub ends sockets by credential id (`LiveHub.endSession(credentialId)`), the
plane's `endSession` passes the session secret (logout, replacing login); the unit keeps the secret with its sockets
anyway (the standing re-read needs it, need 9). Session revocations inside the dispatcher (password change, TOTP
requirement, disable, reset) and role, enabled or display-name changes reach the service only as `audit` events with
their target, and declared changes through its own reload; a dedicated hook would need a new `AccountPlaneSettings`
field, which the stage-2 suite constructs. The per-client login limit is fix 1.

## Stage 3 review round

An advisory review (7 findings, 3 advisories) was accepted in full by the owner, with these rulings. **Stop rule:** it
protects Haystack's, Manure's and Chronicle's behaviour as their tests pinned it before this refactor; the suites the
refactor wrote (stages 1 to 3) may get a new argument at a construction site when a settings type gains a member, with
no assertion changed; the package-private five-argument constructor kept for the stage-2 suite is removed.

What changed, item by item (each test first; the failing run is below):

1. *haystack-extra-reads.* What a service learns of a caller beyond the credential is `ServiceCallerSettings.reads:
   CallerReads[C]`, no default: `CredentialOnly` (`Captured`, exactly the reads of `resolve`) or `WithAdministrator`
   (`Identified`). Haystack names `CredentialOnly`; `ServiceCallers` became `ServiceCallers[S, C]`. New Haystack test
   `HttpAccountReadsTest`: a JDBC driver registered ahead of PostgreSQL's records every statement; one `whoami` by an
   imperative user's browser session makes exactly two statements on the shared tables (the imperative accounts of the
   merged directory, the session by digest). It failed on `e79a5b54` (a third: the imperative row by id) and passed on
   `58c40b55`'s code and on the new code.
2. *ambiguous-domain-transport.* `ServiceCallerSettings.ambiguity: RequestAmbiguity`, no default:
   `FirstHostClassCookie` (Haystack's present rule; its `version` counts `Host` headers itself) or `OneHostAnyCookie`
   (exactly one `Host`, `AmbiguousHost`; a bearer beside a session cookie of either name, `AmbiguousCredentials`).
3. *stale-declared-admin.* `identify` and `standing` judge a credential looked up in a transaction against the
   configuration read inside the transaction's callback. Gated test: the demotion (and a re-promotion) is published by a
   probe that runs after the check started and before its transaction. Haystack's path (`resolve`) is unchanged; its
   count test is unchanged.
4. *missing-live-hooks.* `DeclarativeAccountService` takes `lifecycle: AccountLifecycle`, no default: `Unobserved`
   (Haystack: its plane's `endSession` by secret keeps its behaviour) or `Observed(credentialEnded, accountChanged)`,
   told after the commit, never after a rollback: a session's id at sign-out and when a sign-in replaced it (declared,
   imperative, sign-up, redemption, recovery, password change), an issued token's id at revocation; an account's id
   when the dispatcher committed a disable or enable, a role change, a password change or recovery, a reset redemption
   or a TOTP-requirement change, when a reload changed or removed its declared entry or administrator flag (compared with
   the configuration installed before), and for every active imperative account when a reload turned the master switch
   off. Sessions revoked in bulk are told through their account. Tests from real operations through the consumer
   (declared and imperative sign-ins, a password change, promotion, disable, reloads; sign-up, redemption and recovery
   with a replaced cookie take the same reply path, not tested),
   including a rolled-back sign-out and revocation (nothing told, credentials still valid) and a refused reload.
5. *disabled-configured-secret.* `ConfiguredTokens.configures(secret)`: membership over every declared user's digests,
   enabled or not, shared or not (per check: the files as they are now). `Refused` uses it. Cases: a disabled owner's
   retained digest (snapshot and per check), a digest two tokens share after the load (per check), and a person whose
   password is a disabled owner's token through the consumer.
6. *distinguishable-declared-refusal.* With `Refused`, every canonical candidate password is looked up (configured,
   then live issued), whatever the outcome; a refused one is replaced by a fresh 256-bit random secret before
   `loginReplacing`, so it fails inside the verification, on the wrong password's path and with its failure, before any
   lock or session write. The imperative core's verification does the same. `PostgresDeclaredRefusalSuite` counts
   session-table writes with a trigger into a sequence (a rollback does not undo it) while another connection holds the
   owner's lock: both a refused and a wrong password answer `unauthorized` with no write and no lock attempt; a control
   sign-in counts its two writes. The consumer case compares the two answers byte for byte.
7. *unusable-new-password.* With `Refused`, a new password that is a bearer secret (sign-up, redemption, recovery,
   password change) is `weak-password` (`400`, the plane's existing failure for an unacceptable password) before it is
   hashed; the operation's transaction rolls back. Cases: a refused sign-up creates no account; a refused change keeps
   the old password and both sessions and tells nothing. Redemption and recovery hash on the same path; not tested.
   `Accepted` (Haystack) unchanged.
8. *test-secret-diagnostics.* The stage-3 suites compare cookies with a fixed message and report the redaction test's
   failing type and field only.
9. *consumer-reload-example.* The test consumer publishes a reload's result, a failure included (Haystack's pattern);
   one case shows every request refused (`503`) while the failure is published, another the return to a valid
   configuration and that the refused installation wrote nothing.
10. *retry-after-doc.* The README states that Blabber's contract requires `Retry-After` on every `429` and that a
    guard's `429` lacks it until fix 1.

**Edits to suites of stages 1 to 3.** `AccountPlaneContract.scala` (stage 2): the service construction gets
`BearerSecretPasswords.Accepted, DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved`; nothing else.
`ServiceCallersContract.scala` (stage 3): construction of the service and the callers (new settings members), the probe
storage and the published configuration; assertions changed only where items 7 to 9 require: the cookie comparisons and
the redaction clue (same conditions, sanitised messages), the password test's imperative case (a token secret can no
longer be set as a password under `Refused`: the configuration now declares a token with the password's digest
afterwards), and the installation test (split in two: refusals while the failure is published; the return to a valid
configuration). No test that existed before the refactor changed.

**Failing first.** With each new rule disabled in one run (no strict ambiguity, the selected configuration in the
callback, nothing told, membership as authentication, the stage-3 declared path, new passwords unchecked), 6 consumer
cases failed on each backend, `PostgresDeclaredRefusalSuite` failed with PostgreSQL's lock timeout, and the three
`ConfiguredSecretsSuite` cases failed; the strict-ambiguity case failed in a run of its own (the first mutation did not
disable it). Each at the assertion of its rule.

**Verification (inner loop).** Shared: 27 suites, 258 cases, PostgreSQL cases executed, no skip. Haystack JVM: 43
suites, 766 cases (the new `HttpAccountReadsTest`; the 765 before unchanged). `manureServer` and `chronicleServer`
`Test/compile` pass. Not run: `scripts/verify`, native, browser, VM.

## Stage 3, last review round

A focused review of the first round found twelve points; the owner accepted them as a closed list with item 13 (my own
open points) and a relaxed stop rule (Haystack's, Manure's and Chronicle's behaviour and their tests from before the
refactor do not change; the refactor's own suites may change where an item requires it).

1. *F1.* `identify` and `standing` take the whole decision under one configuration: a configured token is decided
   under the current one without waiting; otherwise, inside the lookup's transaction callback, the configuration is
   read again and the transport rule, the credential selection, the configured-token precedence and the lookup all
   use it. Haystack's `resolve` path is unchanged (its reads test passes unchanged).
2. *F2.* Notifications are delivered by `committed`: observed, the transaction and the delivery run in one
   uncancelable region, and a failure the storage reports as after the commit (`AccountStorage.afterCommit`,
   `ConnectionTransactions.afterCommit`; `ConnectionTransactions.jdbc(database)` recognises `JdbcDatabase`'s
   `database-close-failed`) is raised after delivering. Each callback is isolated: a failure is reported to
   `AccountLifecycle.Observed.log` as one line with the kind and the id (the failure's class, never its message) and
   changes neither the result nor later notifications. No queue. The README says callbacks must be quick and must not
   block.
3. *F3.* `reloaded(next, publish)`: installs, publishes through `publish`, then tells; a failing notification is
   logged and the reload stays successful. Unobserved (Haystack) it is `next.flatTap(install).attempt.flatTap(publish)`,
   with Haystack's façade passing a `publish` that does nothing and publishing itself afterwards, as before.
4. *F4.* `ConfiguredTokens.sameFor(other, owner)` (ids and digests; per check, ids and digest files): a reload that
   removes or rotates an owner's configured token tells `accountChanged` for the owner.
5. *F5.* What is told as ended is carried out of the committing operation: `loginReplacing`'s replaced credential
   (declared sign-in), `SharedAccountSessions.establishing` through `RecordingSessions` (imperative sign-up,
   redemption, recovery; the in-memory store records the same), the deleted session of the separate replacement
   transaction after a `Refused` imperative sign-in (item 6), the session a sign-out deleted, the token a revocation
   revoked. The reply-and-lookup inference is gone; account changes are recorded in the transaction by the sessions
   port (`revokeSessions`, `revokeTokens`, `activated`, `updated`, and the new hook `adminChanged`, which does nothing
   by default so that Manure's and Chronicle's implementations are unchanged).
6. *F6.* With `Refused`, `imperativeLogin` dispatches the sign-in without the presented cookie (no read or lock of the
   earlier session's owner for a wrong or refused password); once a sign-in succeeded, the earlier session, if still
   live, is deleted in its own transaction and told. `Accepted` (Haystack) is unchanged. The declared path already
   verified before any session work.
7. *F7 (no change).* With `Refused`, every canonical candidate password is looked up among all configured digests
   (the same constant-time comparison over every digest, hit or miss) and among issued tokens (one read by digest). A
   string that is a bearer secret can therefore cost more work than one that is not; that difference can tell an
   attacker only whether the string is a bearer secret, which presenting the same string as `Authorization: Bearer`
   answers directly. The remaining difference, named: on a hit of a live issued token of a declared owner,
   `Accounts.bearer` reads the owner's fingerprint row once more; on a miss it does not.
8. *F8.* A bearer secret offered as a new password no longer fails in the hasher: the hasher marks it, the operation
   runs its password-independent checks, and only an operation that completed is turned into `weak-password` and
   rolled back. A taken or reserved name stays `username-unavailable`, a malformed one `invalid`, disabled sign-up
   `not-found`.
9. *F9.* Approval (and every activation: sign-up, redemption) tells `accountChanged`; a reload that turns the master
   switch on tells every active imperative account it restores.
10. *F10.* `OneHostAnyCookie` checks the presence of either cookie name (`SessionCookie.present`) before any value is
    read: a bearer beside duplicate cookies of one name is `AmbiguousCredentials`; `FirstHostClassCookie` still answers
    `DuplicateSessionCookie`. Typed refusals asserted.
11. *F11.* Assertions of the stage 1 to 3 suites that could print a secret, a cookie value or a value derived from one
    now compare with `assert(a == b, fixed message)` or report booleans: `SessionCookieSuite`,
    `CredentialSelectionSuite`, `DeclaredUsersSuite`, `OriginPolicySuite` (stage 1), `AccountPlaneContract` (stage 2),
    `ServiceCallersContract` (stage 3). Conditions unchanged.
12. *F12.* The sign-up test signs up the same name with an allowed password after the refusal.
13. Tests for the lifecycle at sign-up, redemption and recovery (each tells the session it replaced and the account),
    and for `weak-password` at redemption (the code is not consumed: it redeems afterwards) and at recovery (the
    password is unchanged).

**Edits to suites of stages 1 to 3.** Construction and plumbing: `MemoryAccountStorage` (records into the lifecycle
record, `afterCommit`), `AccountPlaneContract` and `AccountPlaneSuites` (new members passed through), the stage-3
suites (the probe, the published configuration, the consumer's policy in `ChatSnapshot`). Assertions: item 11's
messages (conditions unchanged); in `ServiceCallersContract` the expectations items 5, 9 and 12 change (a sign-up now
tells its activation, a password change tells its account rather than an inferred session, the refused sign-up is
followed by a sign-up of the same name), and effects run off the test's thread no longer assert (a gate's reload
fails its effect instead): an `assert` evaluating a blocking condition held the suite's monitor while a gate's
assertion on another thread waited for it (observed as a deadlock in a thread dump).

**Failing first.** One run with each rule of this round reverted to the present head's behaviour (the early selection
and precedence kept, delivery after the transaction and unisolated, told before published, tokens not compared,
reply-inferred replacement with the cookie passed to the sign-in, the hasher throwing, activation and restoration not
told, duplicate cookies selected): 11 consumer cases failed on the in-memory store, 12 on PostgreSQL (the
sign-up/redemption/recovery case also there: the reverted activation lives in the shared tables' recorder), and the
imperative case of `PostgresDeclaredRefusalSuite` failed with PostgreSQL's lock timeout; each at the assertion of its
rule.

**Verification (inner loop).** Shared: 27 suites, 285 cases, PostgreSQL cases executed, no skip. Haystack JVM: 43
suites, 766 cases. `manureServer` and `chronicleServer` `Test/compile`. Not run: `scripts/verify`, native, browser, VM.

## What stage 4 did

**The owner's decision (Q235)**, verbatim: "Shrink stage 4: land the pinning tests, the configured-token reader and the
reply writer where they are exact; leave Manure's account operations and routes where they are, with the reasons
recorded; judge stage 5 the same way".

**Characterisation first.** `manure/backend/src/test/scala/manure/AccountHttpCharacterisationSuite.scala`, over the owned
PostgreSQL fixture, committed before anything moved; Manure's suites pass on that commit with `main`'s code. After the
review of the shrunk stage it has 17 cases, every one passing on `main`'s production code (the suite file against an
archive of `main`'s sources) and on this branch. Expected refusals are literal bodies (status, code, message); headers are
compared with their multiplicities; no assertion prints a header value, a listing or a body that could carry a
credential. It pins:

- the exact `Set-Cookie` strings (loopback, HTTPS with `Secure` before `Max-Age`, plain HTTP) and the headers of account
  responses; sixteen refusals with status and failure body, without `Retry-After` or cookie; a dispatched imperative
  sign-in refused by the shared attempt window: `429` with `Retry-After: 60`;
- the login limit as one bucket per socket peer whatever `X-Forwarded-For` says, counted before the body, and the
  mutation limit per user (two peers, two users);
- the `MANURE_ACCOUNT_EVENT` line, captured without echo: none is written when the JDBC commit of the sign-up's
  transaction has returned, one is written afterwards (the probe is a recording driver's `commit`; it shows that the
  line follows the commit, not how long after);
- a `503` outside the dispatcher without `Retry-After`;
- password hashes read again in every account transaction: between requests; when a hash rotates while an account read
  waits at the acquisition of the metadata lock (a gate on the lock statement in a recording JDBC driver, no clock);
  when it rotates between an indexing request's cookie lookup and its transaction (the same gate on the second
  acquisition); and a configured bearer's request waiting at its transaction's entry while the hash rotates and a sign-in
  with the new password commits, which leaves that new session valid. That last gate sits at the entry, not at the lock,
  because every metadata transaction runs inside the root lease, an in-process monitor taken before the lock: while one
  transaction waits at the lock no other can commit. The request fibers are scoped: a failure releases the gate and then
  cancels them;
- digest files read on every check, also when one is replaced between the checks before and after one request's body;
  a secret both configured and issued refused as `ambiguous-credentials`;
- the metadata transactions of the account routes, and the SQL statements, counted after each response body was drained,
  of these requests: with imperative accounts off a declared sign-in, the account read, a token issued and revoked,
  `Whoami` with the configured bearer and with the session cookie, the indexing read and the indexing choice, the
  sign-out; with them on a declared sign-in through the dispatch, the profile, the account read. Other routes' statements
  are not counted;
- the rows of a session's grants deleted by sign-out and by a replacing sign-in, in the same committed transaction as the
  deletion of the session (the recording driver's statements between its commits).

**Moved**, each under the whole suite:

- Manure's configured tokens through `ConfiguredTokens.perCheck(users, reader)` (new; `DeclaredUsers.load` uses it for
  `DigestRead.PerCheck`) with `DigestReader.Bounded`: authentication, grant liveness and the listing. Manure keeps its
  start-up validation and reads, whose failures are its start-failure lines. All cases pass, the replaced digest and
  the statement counts included. Reads: construction reads no file; authentication of a canonical secret and `live`
  read the enabled users' digest files, each once; `configures` of a canonical secret reads every declared user's;
  authentication and `configures` of a non-canonical value, the listing and `sameFor` read none. The one known
  inexactness: the shared reader takes the path as a string, so Manure converts its `Path` to `String` and back. A
  `UserConfig`'s token paths come in production only from the configuration decoder, `Path.of(String)` in
  `Config.load` (the distage plugin passes `config.users` on), so for every path a configuration can express the result
  is the same `Path`; it would differ only for a `Path` holding bytes that no string produces, which the decoder cannot
  create.
- Manure's dispatcher replies through `AccountReplies.write` (new, package `ponygirls.auth.http4s`): status and body
  through the service's responder, `Retry-After`, the security events, then the cookie effect; the session-ending effect
  is taken by name and built only for a new session. Manure passes its own cookie serialiser and event line and ends
  nothing. All cases pass. `AccountPlane`'s dispatcher replies delegate to it too (its private writer had the same
  steps; its sign-in and sign-out paths still call `endSession` themselves): one writer in the shared module.
  `AccountRepliesSuite` pins the writer (a kept cookie neither builds nor runs the session-ending effect, a new one builds
  and runs it once; a reply's wait as `Retry-After`) and that the plane does not call `endSession` for a reply that keeps
  the cookie;
  with the effect taken strictly instead of by name, both its cases failed (run once, then reverted). Haystack's
  `HttpAuthenticationCountTest` and `HttpAccountReadsTest` pass unchanged.

**Stays in Manure, and why (measured).** A move of Manure's account operations onto a shared `AccountOperations` (with
two new choices, `ConfiguredPrecedence` and `PresentedSessions`), and of its imperative and indexing dispatch onto
`DeclarativeAccountService`, was built on `refactor/account-http-stage4` (head `a4541d8b`, kept as the record of the
attempt). On that head three cases of the suite fail, each passing on `main`:

- *Password-hash files read before the metadata lock.* The shared operations read the configuration before their
  transaction; Manure's supplier reads the hash files, so they were read before waiting for the lock. An account read
  with the old session, waiting while the hash rotated, answered `200` (`main`: `401`); a configured bearer's request,
  waiting while the hash rotated and a sign-in with the new password committed, reconciled the old fingerprint and
  deleted that new session (its next read `401`; `main`: `200`).
- *The indexing transaction.* The shared indexing core uses the configuration read before dispatch; a password rotated
  between the cookie lookup and the transaction answered `403` (`main`: `401`), without effect in either.
- *Extra reads.* Statements per request: account read 7 → 8, token issue 17 → 18, revoke 20 → 21, sign-out 20 → 23,
  account read with imperative accounts on 7 → 8.

Manure's five routes stay because HttpSuite's "the account read authenticates its session cookie in its own
transaction" pins one transaction for `GET /api/account/v1` and the shared `AccountPlane` takes three (resolve, read,
revalidation before renewal); its boundary, statuses per refusal and login admission after the body differ from Manure's
too. Manure's session-cookie serialisation and selection, which `SessionCookie` reproduces with
`SecureAttribute.BeforeMaxAge` and `CookieValue.Exact`, were not part of the decision and stay.

**Yield.** Manure main: 28 lines removed, 18 added (`Auth.scala` 19/12, `Http.scala` 9/6). Shared main: 34 added, 10
removed (`AccountPlane`'s writer replaced by a call). No public signature of the shared module changed and no settings type gained a member.

**Verification (inner loop).** Shared: 29 suites, 289 cases (before 27, 285). Manure: 25 suites, 320 cases (before 24,
303); the characterisation suite's 17 cases also on `main`'s production code. Haystack JVM: 43 suites, 766 cases (unchanged). `chronicleServer` `Test/compile`. PostgreSQL cases executed, no
skip. Each part's suites ran on its commit. Not run: `scripts/verify`, native, browser, VM. The message of the third
characterisation commit says that three cases fail "on this branch's head": it was written on the attempted branch.

## What stage 5 did

Judged as stage 4 was (Q235): characterised first against `main`, then only what passes the whole characterisation
unchanged moved. Branch `refactor/account-http-stage5`, from `main` at `4c36d43b`.

**Characterisation first.** `chronicle/server/src/test/scala/chronicle/AccountHttpCharacterisationTest.scala`, over the owned
PostgreSQL fixture and a real Ember server. First committed alone (`a565d51f`, 10 cases) and passing on `main`'s production
code; after the stage's review (below) it has 11 cases, and the file as it now is passes on `main`'s production code (the
file over an archive of `4c36d43b`'s sources) and on the branch's, 11 cases, none failed, in both. Account responses are
compared whole: status, a body written literally in the case, and every header in its order and multiplicity, after
Ember's one leading `Date`. Each cookie a case receives is shown to read its own account: the profile it answers is that
account's literal profile (with accounts off, the account read). The cookie's lifetime is written in the case
(`34560000`), not taken from the production constant. Whatever could carry a header value, a cookie, a body or a log line is
compared behind a Boolean with a fixed message; `Retry-After` is parsed without throwing; statuses and statement counts are
compared as numbers. Two places compare less than a whole answer: the transactions-and-statements case checks statuses and
counts (its cookies' profiles are compared literally), and `/api/session/refresh`, not an account route, is checked for
status and `Set-Cookie`. Without `CHRONICLE_TEST_JDBC` every case fails with the instruction to run
`chronicle/scripts/test-postgres.sh`; the fixture's synthetic accounts key is removed on release (also when a later set-up
step fails), and indexing choices are deleted at set-up and release (they outlived a fixture and made two cases depend on
their order). It pins:

- the `Set-Cookie` of a session the dispatcher sets (declared sign-in through the dispatcher, imperative sign-up and
  sign-in), with and without `secureCookies`: `chronicle_session=<secret>; Max-Age=34560000; Path=/; SameSite=Strict;
  HttpOnly`, with `; Secure` after `SameSite=Strict`; the cleared cookie of the account and the legacy sign-out,
  `chronicle_session=; Max-Age=0; Path=/; SameSite=Strict; HttpOnly` (same `Secure` position); the account sign-in without
  the dispatcher. Answers that keep the cookie set none. Headers of an account answer: `Connection: keep-alive`,
  `Content-Length`, `Content-Type: application/json`, `Cache-Control: no-store`, then `Retry-After`, then `Set-Cookie`;
  no `WWW-Authenticate` on an account `401`;
- `Retry-After`: the dispatcher's `503` (an imperative sign-in whose projection row is disabled: Chronicle's store cannot
  insert the session) carries `5`; the dispatcher's `429` (the eleventh sign-in from one address within a minute) carries
  one `Retry-After` between bounds derived from instants read around the first and the eleventh request, not one exact
  value: the attempt window runs on the system clock and the production code offers no seam to control it (below); a `503` raised outside the dispatcher, at the session lookup before it, carries `5` both
  for a connection-class SQLSTATE (handled as database unavailable, log line `account request refused: database
  unavailable` at warn) and for any other (log line `account request failed` at error, the header added by the outer
  rule), on `/profile` and on `/indexing`;
- the `account security` lines of a pending sign-up, an approval, an indexing choice, an active sign-up (a reply that sets
  a cookie), four refused recoveries (one line each) and the fifth, which locks recovery and carries two events
  (`event=account.locked target=<name> outcome=recovery` before `event=account.recovery.rejected target=<name>
  outcome=unauthorized`): the exact lines (`account security event=... [actor=...] [target=...] [outcome=...]
  clientAddress=` the fixture's loopback peer), their order and number, level info, the argument name `fields`, none for a
  read; and the position of each in one recorded order with the account database's statements, commits and rollbacks (a
  JDBC driver in front of PostgreSQL's under `Auth` only, the logger's sink writing into the same queue): every transaction
  of the request that prepared a write committed before the line. No gate and no clock: the order is recorded;
- the boundary's refusals on dispatched routes, 21 of them with literal bodies (query `400 invalid`; two `Host`, two
  `Origin`, two `Cookie` headers, a duplicate session cookie, a bearer beside the cookie or alone, also on `/indexing` and
  on the dispatched sign-in, another port, a `Host` with user information, a write without or from another `Origin`:
  `403 forbidden`; a write without, of another or with two `Content-Type`: `400 invalid`; beyond the 16 KiB bound `413
  too-large`; not JSON `400`; without `X-Account-Actor` `400 invalid`, another actor `409 conflict`; no session `401
  unauthorized`), none with a cookie or `Retry-After`;
- cookie selection: a duplicate `chronicle_session` refused on an account route, an unrelated cookie beside it accepted,
  an empty one treated as absent (`401`); on `/api/session/refresh` the first one taken, across one or two `Cookie`
  headers;
- the body rule: an indexing read with a body `400 invalid`, with a `Content-Length` and also streamed (chunked, no
  `Content-Length`), other reads (`/profile`, `/policy`, `/admin/users`, literal bodies) ignore one, writes need their JSON
  object (`400 invalid` for an empty body, an array, an unknown field);
- transactions and statements (prepared, the pool's reset excluded) per dispatched request, counted after the body was
  read: declared sign-in (1, 3), sign-up (1, 11), imperative sign-in (1, 3), policy without a session (0, 0) and with one
  (1, 1), profile (2, 4), e-mail change (2, 5), user list (2, 7), indexing read (2, 7) and choice (2, 11), a wrong password
  (1, 3). The `2` is the session lookup's own transaction before the dispatcher's.

**Moved**, each under the whole characterisation:

- *The reply writer* (`793f1107`). `accountReply` calls `AccountReplies.write` with Chronicle's `json`, one `account
  security` line per event, nothing ended for a replaced session, and as the cookie
  `Header.Raw("Set-Cookie", sessionCookie(secret, maxAge).renderString)`. Byte equality, read from http4s 0.23.38's
  bytecode: `Response.addCookie(c)` is `headers.add(Set-Cookie(c))`, which appends `Header.Raw("Set-Cookie",
  Renderer.renderString(c))`; `putHeaders` of a raw header appends it after dropping headers of its name, of which Chronicle's
  `json` writes none; `Retry-After` is the same raw header in both. Shown by the characterisation cases that set a session
  (7 dispatched `Set-Cookie` strings with fresh secrets, with and without `Secure`), the `429` and `503` replies with
  `Retry-After`, and the security-line cases, all passing unchanged, and by mutation runs: with the cookie rendered by the
  shared `SessionCookie.serialize` (`SecureAttribute.Last`) both session cases failed; with the events of a reply that sets a
  cookie dropped, the active sign-up's lines failed; with only a reply's first event written, the locking recovery's
  failed. One behavioural difference found and
  closed: Chronicle logged a reply's events in one `IO`, the shared writer one `IO` per event, so a cancellation could fall
  between two of them; Chronicle runs the writer in `IO.uncancelable` (inside `IO.defer`), so its events are again written
  all or none. The response is built before the events in both (only `Status.fromInt` can throw, before any event).
- *The `503` rule* (`b4f1d00c`). Chronicle's "a `503` without `Retry-After` gets
  `ImperativeAccountApi.UnavailableRetryAfterSeconds`" was `AccountPlane`'s rule under `retryAfterOn503`, the same predicate
  and header. It is now `AccountReplies.unavailableRetryAfter(response)`, called by both. Shown by the characterisation's
  `503`s raised outside the dispatcher (with the outer rule removed in the mutation run, that case failed) and by
  `AccountPlaneContract`'s `retryAfterOn503` cases, both unchanged.

**Stays in Chronicle, and why.**

- *The session cookie's serialisation.* `SessionCookie.serialize` writes `Path=/; HttpOnly; SameSite=Strict; Max-Age=N`
  and `Secure` last or before `Max-Age`; Chronicle's `ResponseCookie` writes `Max-Age=N; Path=/; SameSite=Strict; Secure;
  HttpOnly`. Neither `SecureAttribute` reproduces that order (with `Last`, the mutation run failed both session cases), and
  the name changes with fix 3.
- *The request pipeline* (`accountOperation`, `accountBoundary`, `handleAccount`): its Host rule (one `Host`, parsed as an
  authority, compared host case-insensitively and port defaulted by the configured scheme), exact `Origin` equality, `403`
  for every ambiguity, the duplicate-cookie rule of the account routes only, the strict read on indexing GETs, its failure
  statuses (Chronicle's map, no `WWW-Authenticate`), its log lines, and the session lookup in its own transaction before the
  dispatch. `AccountPlane`'s pipeline is private and bound to `OriginPolicy` and `DeclarativeAccountService`; a shared
  pipeline would be new shared code with per-service choices.
- *The store over `ch_*`, typed scopes, static tokens and their files, the legacy routes, the five own account routes and
  the cookie name*: as the record's plan said. `clientAddress` and the body parse already call `ClientAddress.resolve` and
  `AccountJson.parseUtf8`.

**Yield.** Chronicle main: 11 lines removed, 8 added (`Http.scala`). Shared main: 8 added, 5 removed (`AccountReplies` 6/1,
`AccountPlane` 2/4). Tests: 428 added (the characterisation). One public member added to the shared module
(`AccountReplies.unavailableRetryAfter`); no type gained a member, no construction site changed, no existing test file was
edited.

**Review round.** An advisory review (seven points, two advisories) found the production change exact for every production
input it could find, no existing test file edited and nothing changed for Haystack, Manure or Blabber; its points concern the
characterisation and this record. The owner closed the list; no production code changed in the round. What changed in the
suite: literal success bodies and the profile each cookie reads (point 1); log lines and `Retry-After` behind Booleans with
fixed messages (2); the security lines of an active sign-up and of the two-event locking recovery (3); the streamed indexing
read (6); the failing fixture without PostgreSQL (5); the key removed on release (8); the indexing choices cleared, found on
the way. Each strengthened or new case gave the same result on `main`'s production code and on the branch's. A mutation run
replacing the strict read of indexing GETs by a `Content-Length` check failed the streamed case. *The clock (4):* the
production code offers no seam today. Chronicle's attempt window is the `AttemptLimiter` that `AccountPlane.resource` builds
on `Clock.systemUTC()`, and the imperative core's second-factor checks get `Clock.systemUTC()` from `Auth`'s `accountCore`;
the graph's bound `java.time.Clock` reaches neither, and no configuration value sets them. So the `429` case stays on real
time with its bounds, the sign-up's TOTP code is computed for the real clock's step (the core accepts a step either side), and
the recoveries' wrong code is one that matches no step within ten of it; the case comment says so, and the missing seam is
listed below. Declined by the owner: replacing the fixture's loopback addresses.

**Verification (inner loop).** Before the review: Chronicle backend (`chronicle/scripts/test.sh backend`, 16 groups on owned
clusters): 165 suites, 1474 cases, none failed or skipped, on `793f1107` and again on `b4f1d00c`, the characterisation's
first 10 cases included (a full run of `4c36d43b` itself was not made). Shared JVM (`nix/tests/shared-jvm.sh`, the `jvm`
part of `shared/scripts/test.sh`) on `b4f1d00c` only (`793f1107` changes no shared file): 56 suites, 502 cases, no failure,
error or skip. Haystack JVM (`haystack/scripts/test-postgres-scala.sh`) on `b4f1d00c`: 43 suites, 766 cases, passed, but
**that run started with the load at 64.44, above the gate of 60** (the run script did not check the load between its steps);
it is superseded by the run below. `manureServer`, `blabberServer` and `haystackServer` `Test/compile`. After the review:
on `e2c6421c` (the commit after it changes this record only), each started once the
one-minute load, checked immediately before, was below 60: shared JVM (load 47.87) 56 suites, 502 cases, no failure, error or
skip; Haystack JVM (load 22.95) 43 suites, 766 cases, none failed or skipped (`HttpAuthenticationCountTest` and
`HttpAccountReadsTest` unchanged); Chronicle backend (load 25.59) 165 suites, 1475 cases, none failed or skipped (the
characterisation's 11 included). The characterisation alone, `testOnly`, 11 cases, none failed, on the branch and on an archive
of `4c36d43b` with the file copied in. Not run by this stage: `scripts/verify`, the `account-web` part of `shared/scripts/test.sh` (JavaScript, untouched;
the owner's landing verification runs it), native, browser, VM.

## Fix 2: Haystack reads its token-digest files with the strict reader

**What was wrong.** Haystack read configured token digests with `DigestReader.Stream` (`ExactCredentialFile`): it opened
any path. Opening a FIFO for reading blocks until a writer opens it, so a FIFO (or a link to one) at a declared token's
`hashFile` never returned: at start-up the config stage hung and the process never became ready; at a reload the reload
loop hung inside `IO.blocking`, so the configuration loaded before kept serving and no later reload ran (a removed token
or user stayed authorised). A FIFO with a writer was read like a file and its digest loaded.

**Reproduction** (commit before the fix; fails there, passes after). `StartupConfigTest` "a FIFO at a token's digest
path fails the config stage at once with the line of an unreadable credential file" (`check-config`, `migrate` and
`serve` through `Main.run`) and `AccountHttpTest` "a reload that finds a token's digest file missing, or a FIFO there,
fails closed at once ..." (`AccountService.reloaded` and the published reference, as `Main`'s reload does). Each runs the
load through `Fifo.probe` (`haystack/server/src/test/scala/haystack/auth/Fifo.scala`, 59 lines). `probe` has no writer:
a load that opens the FIFO for reading blocks in its open until a writer comes, so it cannot end, and a load that ends is
proof that it did not block on the FIFO, with no open to observe and no race. A load that has not ended within a hard
bound of 8 s, which fires only when the code is wrong, is a failure with a fixed reason ("it did not end within 8
seconds: an open of a FIFO without a writer blocks"). `offering` (the `TokensTest` case) holds the FIFO open for reading
and writing with a valid digest in it, so a load that reads and accepts it shows in its outcome and one that reads past
it meets the bound; it does not see a load that opens and closes without reading, which `probe` catches because there
such a load blocks. On every way out the load is released without a blocking call (the hold closed, the FIFO opened for
reading and writing and closed: on Linux such an open never blocks, and a load waiting in its open returns and reads the
end of the file), joined within the bound, cancelled if that does not end it, and reported if it remains. No writer
thread, no inotify, no foreign-function call. On the fix the three FIFO cases pass in 0.022 s (start-up, three
commands), 0.164 s (reload, with its database work) and 0.022 s (`TokensTest`). On `8d04240c^`'s production code each
fails at the bound with its fixed reason (8.07 s, 8.14 s, 8.01 s), the load ends after its release (no thread reported),
and `System.err` and `System.out` were restored after the start-up case (checked once with a temporary clue, not kept).
In a run not kept in the suite (AGENTS.md: no tests of test tooling), a load that never returns for another reason ends
at the bound with the fixed reason and is cancelled (16 s); one stuck in an uncancelable call is reported after 24 s as
"its thread remains", which nothing in a process can end. The first version of this helper (a copy of Blabber's, a
writer waiting in its open) could not tell a load that opened and closed at once from one that never opened, and its
cleanup could block; the reviewed version answered that with an inotify watch, replaced by this design. Failure texts carry fixed messages and no captured output or digest. Before the
FIFO, both cases pin what Haystack does today with a missing digest file: start-up prints `haystack failure stage=config
code=config error=Fault message="unreadable credential file"` and exits 1; a reload yields
`Fault("config","unreadable credential file")`, which is published, so requests that need the credentials answer 503
`unavailable` (the old configuration is not kept) until a later reload succeeds; `GET /api/v1/health` and
`GET /api/versions` keep answering 200 and do not show it (pinned); no log line is written at the reload.

**The fix.** Haystack names `DigestReader.Bounded` (`BoundedSecretFile`) in `Auth.load` and `Tokens.readDigest`. A
FIFO is now refused without being opened, with the refusal of an unreadable file, on the same paths as above.
`DigestReader.Stream` had no other user and is removed with its shared case; `ExactCredentialFile` stays (Haystack's
`Tokens.readToken`).

**The guarantee, as it is.** `BoundedSecretFile` resolves the path (`toRealPath`), checks that the result is a regular
file, then opens that leaf without following links. A FIFO or device that is there when it looks is refused without
being opened. A leaf replaced by a FIFO or device between the check and the open, or an ancestor directory replaced so
that the same name leads to one, is outside the guarantee and can still block a start-up or a reload: the directories on
the path must be writable by the operator only, the assumption the reader's own comment states
(`shared/service-runtime/.../JdbcConfig.scala`, `BoundedSecretFile`). The read is bounded (66 bytes read, more than 65
refused); it is not an atomic snapshot of a file that is being written.

**The two readers, by input** (observed by running both readers on `main`'s code; M malformed, U unreadable credential
file):

| Input | Before (`Stream`) | After (`Bounded`) |
|---|---|---|
| regular file: 64 hex + LF, or 64 hex | loads | loads |
| + CRLF; + space + LF; + LF + LF; + LF + more lines; 2 MiB | M (read 66 bytes) | U (more than 65 bytes) |
| + one trailing space; empty; upper-case or non-hex; NUL | M | M |
| not UTF-8 (a high byte) | M | U |
| FIFO, no writer; link to such a FIFO | does not return | U, not opened |
| FIFO with a writer offering a valid digest | **loads** | U, not opened |
| `/dev/null`, `/dev/zero` (character devices) | M after reading | U, not opened |
| directory; socket; dangling link; missing; mode 000 | U | U |
| link to a regular file; relative path (against the working directory) | loads | loads |
| regular file reachable only through a descriptor path without a resolvable name (`/proc/self/fd/N` of a deleted file; read, not run) | loads | U: name a regular file |

**What an operator could notice.** Only a non-regular file that yielded a valid digest loaded before and is refused now
(a FIFO or other pipe fed by a writer, a device), and a regular file reachable only through a descriptor path without a
resolvable name. Nothing documented or provisioned produces one: the Home Manager
helper (`nix/hm/agentic-services-credentials.py`) publishes each `*.sha256` as a regular file of 64 hex digits and one LF
(temporary file, then a hard link) and refuses an existing special file; `haystack/docs/operations.md` writes
`sha256sum ... | cut ... > agent.sha` (64 hex and LF); the example configuration names `$CREDENTIALS_DIRECTORY/...`,
regular files under systemd. Refused files keep failing closed, but some now report `unreadable credential file` where
they reported `malformed credential file` (the rows marked U above that were M). The helper accepts an existing digest
file with CRLF; both readers refuse it, unchanged. Publishing a digest is two steps, now in Haystack's README and
`haystack/docs/operations.md`: write the complete digest to a temporary file in the same directory, then rename it over
the live path; a redirect onto the live path truncates it first, and a reload in that moment refuses everybody.

**Verification (inner loop).** Haystack JVM: 43 suites, 769 cases (before 766: the two reproductions and `TokensTest`'s case for the other
kinds). Shared: `serviceAuth` 29 suites, 288 cases (before 289: `DigestReader.Stream`'s case removed); all six modules 56
suites, 501 cases. `manureServer`, `blabberServer`, `chronicleServer` `Test/compile`. PostgreSQL cases executed, no skip.
Not run: `scripts/verify`, native, browser, VM. After the review (tests and documents only, no production source
changed): Haystack JVM 43 suites, 769 cases (the same cases, the reload case now also pins health and versions); shared 56 suites,
501 cases (`serviceAuth` 29 suites, 288 cases). No compile of the other services: no shared source changed. With the helper's last form: Haystack JVM 43 suites, 769 cases.

## Fix 3: Chronicle's session cookie is `__Host-chronicle` on HTTPS

Branch `fix/chronicle-host-cookie`, from `main` at `ed1f583a`, rebased onto `4b09458d` (the CPU-target change and fix 2,
neither touching Chronicle) before landing; the commit ids below are the rebased ones, and the runs named below were made
on their counterparts before the rebase, with the same Chronicle sources. Rulings of the owner for this fix: the name per mode, the
server reads only its mode's name, no transition, existing sessions not ended and the old cookie not expired, the CLI works
with servers before and after, what an operator must know in `chronicle/CONTRACT.md`.

**What was wrong.** Chronicle named its browser session cookie `chronicle_session` in every mode. A cookie without the
`__Host-` prefix can be set for the host by another origin of the same registrable domain or by the same host over plain
HTTP. The browser then sends the planted cookie to Chronicle: without a session of its own the person acts inside the
planter's account; with one, the request carries two cookies of that name and the account routes refuse it as ambiguous.
Haystack, Blabber and Manure already use `__Host-` names.

**Reproduction** (`00abdb70`, failing on `main`'s production code, 5 of the characterisation's then 15 cases, and 3 of the
CLI's 164 tests):

- the two existing secure-mode cases of the characterisation (the session the dispatcher sets; the cleared session), with
  the cookie strings expected as `__Host-chronicle=…`: `declared sign-in: the headers differ…` and `account sign-in without
  the dispatcher: the headers differ…`;
- secure mode, the legacy sign-in, the refresh and a token's issue and revoke set `__Host-chronicle`: `legacy sign-in: the
  session cookie differs`;
- secure mode, a request with only `chronicle_session=<a valid session's secret>`: on `main` the account read answered
  `200` (expected `401`), a raw read `404` (expected `401`; with `__Host-chronicle`, `401` instead of `404`), the refresh
  `200`, the WebSocket's Hello the session's user (expected `unauthorized`; with `__Host-chronicle`, `unauthorized`), a
  bearer beside it `403` (expected `401`: the cookie is not looked at; beside `__Host-chronicle`, `401` instead of `403`);
- secure mode, `__Host-chronicle=<a's secret>` beside a planted `chronicle_session=<b's secret>`, in both orders: on
  `main` the account read and the WebSocket served `b`, the planter (expected `a`); two `__Host-chronicle` cookies were
  `401` on an account route and on a raw read (expected `403`, as two session cookies are today);
- CLI against a stub answering sign-in with `__Host-chronicle`: `chronicle: protocol-error: Login did not return exactly
  one independent session cookie.` (exit 6); with `chronicle_session`: the stored session had no `cookieName` (expected
  `chronicle_session`); one cookie of each name at login was accepted (exit 0, expected the protocol error).

Passing on `main` as well, kept as guards: plain-HTTP mode (sign-in sets `chronicle_session`; a `__Host-chronicle` cookie
is not read, alone or beside the session's, on the account read and the WebSocket), and the CLI's session stored without a
name, sent as `chronicle_session` on HTTP, the WebSocket and a raw download. Plain-HTTP behaviour is otherwise pinned by the
characterisation's `secureCookies=false` cases and cookie-selection case, `PersistentBrowserSessionTest`'s plain cases, and
every other server suite, all on `Fixtures.config()` (`http://127.0.0.1:8448`, `secureCookies` off), and by the CLI's tests
against plain-HTTP stubs.

**The fix** (`c60ed88b`). Server: `Config.sessionCookieName` (`Core.scala`) is `__Host-chronicle` with `secureCookies`,
`chronicle_session` without; `Http.scala` reads (`cookie`, which every session read and the bearer separation use) and
counts (`accountBoundary`'s duplicate rule) cookies of that name only and writes it in `sessionCookie` (already `Path=/`, no
`Domain`, `Secure` with `secureCookies`). No other production code names the cookie. CLI: login takes exactly one
`Set-Cookie` named `__Host-chronicle` or `chronicle_session`, checks what it checked (value, `HttpOnly`,
`SameSite=Strict`, no `Domain`, `Secure` for an `https:` origin) and for `__Host-chronicle` also `Secure` and `Path=/`;
the session file gains `cookieName`; a file without it is read as `chronicle_session`, any other value is no valid session;
`sessionCookie(session)` (`files.ts`) is the `Cookie` value of the HTTP transport, the WebSocket and raw downloads.

**Review round.** An advisory review (two points, one advisory); the owner kept the server's change and the bearer
behaviour below, and asked for three changes.

- *The CLI reads a login's `Set-Cookie` as name and value pairs* (`304d33d6`, after `af7550b4`). As a browser does (RFC 6265
  §5.2): split at `;`, each part at its first `=`, name and value trimmed, attribute names compared without regard to case;
  the first pair is the cookie's own, its name exactly one of the two, its value the existing pattern. Then `HttpOnly`
  present, every `SameSite` `Strict`, no `Domain`, `Secure` for an `https:` origin, and for `__Host-chronicle` `Secure`, at
  least one `Path` and every `Path` `/`. Before, white space before `=` hid an attribute from the prefix match. On
  `8ea95c3f`'s CLI: `Domain =example.test` (plain and prefixed) and a prefixed cookie with `Path=/` then `Path =/x` were
  accepted (exit 0), now refused; `Path = /` as a prefixed cookie's only path was refused (`Unsafe or malformed independent
  session cookie.`), now accepted, since a browser trims it to the root path; `domain= example.test` and a prefixed cookie
  without `Path` were already refused (the old match trimmed the part and saw `domain=`; no path), and are now refused by the
  parsed rule.
- *The other paths that set the cookie, in secure mode* (`af7550b4`). One case pins the exact `Set-Cookie` of an active
  sign-up (a dispatched reply) and of the legacy sign-in with the dispatcher on (`legacyLogin`'s own line); on `main`'s
  production code both comparisons were false (the old name). Enrollment redemption, recovery and the password change are
  not pinned separately: they answer through `accountReply` and its one cookie callback, `secret =>
  Header.Raw(CIString("Set-Cookie"),sessionCookie(secret,PersistentCookie.maxAgeSeconds).renderString)` (`Http.scala` line
  89), which the sign-up's case exercises, and each needs a second factor on the system clock, the missing seam recorded
  under stage 5.
- *The contract's deployment note* gives the older CLI's full texts for a stored session.

**Last round.** A final review of the rebased branch (seven points); the owner ruled on each, and declined as code the
modelling of expiry and of the old name's path, making a new session file unreadable to an older CLI, redacting a response
cookie in a failed sign-in's diagnostic and joining several `Cookie` fields (recorded below where they remain).

- *`__Host-chronicle` only from an `https:` origin* (`46b5abb7`, after `2d79e159`), whatever the host: a browser accepts a
  `__Host-` cookie only from a secure origin. On `1cc0828b`'s CLI the prefixed cookie was stored from all three origins
  tried (the loopback HTTP origin, exit 0 end to end; `http://chronicle.invalid:8448`; `https://chronicle.invalid`); now
  the two `http:` ones are refused with `Unsafe or malformed independent session cookie.`. The prefixed cookie's attribute cases now run on an `https:`
  origin, `login` called in the test's process with the sign-in answered without network (`loginAt`); the transport case
  of `__Host-chronicle` reads a stored session of that name instead of signing in on the loopback HTTP origin; the refusal
  list keeps its plain and two-cookie cases and gains the prefixed cookie from the loopback HTTP origin.
- *Trim what a browser trims* (same commits): names and values are trimmed of space and horizontal tab only, as RFC 6265
  §5.2 does, not of every white space `String.prototype.trim` removes. On `1cc0828b` a prefixed cookie whose `Path` is `/`
  and a no-break space was stored; now refused (a browser reads another path). `Path = /` and `Path=` tab `/` tab stay
  accepted.
- *A valid token beside the cookies, in secure mode* (`2d79e159`). On `main`'s production code a valid token's MCP `whoami`
  answered `200` alone, `403` beside a planted `chronicle_session` (a mix of transports) and `200` beside
  `__Host-chronicle`; now `200` (the token's own answer), and `403` beside the mode's own name. The invalid-token assertions
  stay.
- *The contract*: the old name is ignored within one `Cookie` field (the account routes, the owner profile switch and raw
  downloads refuse more than one field whatever the names, `accountBoundary`'s field count; the WebSocket, the refresh and
  the legacy sign-out read every field), and the configuration sentence on `secureCookies=false` now names the
  `allowInsecureHttp` opt-in that `Config.validate` permits.

**Rollback.** A session file written by this CLI is readable by an older one, which ignores `cookieName` and sends the
cookie under the old name: against an upgraded HTTPS server that is refused, as the deployment note says. If server and CLI
are both rolled back, the session keeps working: the session's secret is the credential, and the name only its transport.

**Existing assertions changed on purpose**, each a secure-mode expectation of the old name; nothing else in those tests:

- `AccountHttpCharacterisationTest.setCookie` and `clearedCookie`: `chronicle_session=<secret>; Max-Age=34560000; Path=/;
  SameSite=Strict; Secure; HttpOnly` and `chronicle_session=; Max-Age=0; …; Secure; HttpOnly` become `__Host-chronicle=…`
  with `secureCookies` (unchanged without); `Reply.secret`, `stripPrefix("chronicle_session=")`, takes the value after the
  first `=`;
- `PersistentBrowserSessionTest` (`durable`, `remaining`, the restart's `Auth.browser`): `stripPrefix("chronicle_session=")`
  becomes `stripPrefix(config.sessionCookieName+"=")`, needed by its `secure=true` case;
- CLI fixtures that build a `Session` in memory (three in `transport.test.ts`, one in `cli.test.ts`) gain
  `cookieName: 'chronicle_session'`, which the type now requires.

**Other places that name the cookie.** `git grep chronicle_session` on `main`: 79 lines. Production 8 (server 3, CLI 5),
now through the two functions. Secure mode: 6 lines in the two suites above, changed. Plain-HTTP mode, unchanged: the other
server suites and the plain cases (33 lines), the CLI's tests (5), the dashboard's browser tests (12; Playwright stubs on a
loopback HTTP origin), the scripts `scripts/restart-acceptance.py`, `chronicle/scripts/ann-budget.py`, `upload-bounds.py`
and `test-claim-order-compat.sh` (7; each configures `secureCookies: false` on an `http://127.0.0.1` origin). Documents: the
contract (2) and the README (1), changed; this record's stage-5 text (3), `20261121-0055-ingest-limits-spec.md` and
`20261118-0110-browser-suite-reliability/intervention-a.patch` (2), historical, unchanged. Nothing else depends on the name:
the dashboard's sources do not name it (the cookie is `HttpOnly`); the NixOS and Home Manager modules and their tests set only
`secureCookies`, which selects the name; no proxy configuration rewrites cookies (`proxy_cookie_*`, `Set-Cookie`: none
under `nix/`); the OCI image builder (`nix/pkg/oci/image.nix`, generic over the service binaries, configuration mounted by the caller) and its layout test do not name it; the collector and the Pi extensions use tokens (searches:
`git grep -i` for `chronicle_session`, `cookie`, `secureCookies`, `proxy_cookie`, `dockerTools` over `nix/`, `chronicle/web/src`,
`chronicle/collector`, `nix/pkg/pi-extensions`).

**What an operator and a user notice.** After a server on HTTPS is upgraded, every browser signs in once more (its old
cookie is ignored). A CLI older than this change cannot sign in against it (`chronicle: protocol-error: Login did not return
exactly one independent session cookie.`) and its stored session is refused (`chronicle: unauthorized: Authentication
rejected; login again or check the selected bearer credential. Server unauthorized: unauthorized` on an account route,
`… Server unauthorized: session expired or revoked` on the WebSocket and a raw download; observed with this change's CLI
sending `chronicle_session` to a stub that answers as the server's code does, not against a real server). A CLI of this
change works against both kinds of server; its sessions stored before the change carry no name, so after the server's
upgrade it needs `chronicle login` once. Plain-HTTP deployments and bearer tokens are unaffected. In secure mode a bearer
request that also carries a `chronicle_session` cookie is no longer refused for mixing transports: that cookie is not
looked at (with `__Host-chronicle` it is refused as before). All of this is in `chronicle/CONTRACT.md` (HTTP/auth); the
README and the CLI's README name the cookie per mode and the session file's `cookieName`.

**Verification (inner loop),** on `c60ed88b`, each started with the one-minute load, checked immediately before, below 60:
Chronicle backend (`chronicle/scripts/test.sh backend`, 16 groups on owned clusters; load 14.47) 165 suites, 1479 cases,
none failed, ignored or skipped (the characterisation's 15 included); the CLI (`npm run typecheck && npm test` in
`chronicle/cli`, the `cli` part; load 16.74) 164 tests, none failed, cancelled or skipped. The characterisation and
`PersistentBrowserSessionTest` alone (`testOnly`): 15 and 12 cases, none failed. Not run: `scripts/verify`, the dashboard's
`web` and `browser` parts (no file they run changed), the CLI's real-server leg, native, VM.
After the review round, on `304d33d6` (the docs commit after it changes no code): Chronicle backend (load 50.62) 165 suites,
1480 cases, none failed, ignored or skipped (the characterisation's 16 included); the CLI (load 49.97) 165 tests, none
failed, cancelled or skipped. One intermediate CLI run of the round started at load 81.10, above the gate; it is superseded
by the run above.
After the last round, on `46b5abb7` (the docs commit after it changes no code): Chronicle backend (load 43.44) 165 suites,
1480 cases, none failed, ignored or skipped; the CLI (load 35.90) 166 tests, none failed, cancelled or skipped.

**Recorded, not done.** The old cookie and its session, the CLI's check of a sign-in's cookie, a failed sign-in's
diagnostic (below).

## Fix 1: a per-client limit on password sign-in attempts

Part A of three, on the branch `fix/login-attempts-shared` from `main` at `8d2b6a1f`: the shared mechanism, Haystack and
Blabber. Part B (Chronicle) and part C (Manure) follow as their own changes. Besides the limit, the owner chose the
shared credential gate for every unauthenticated password check (verbatim: "Limit and bounded work: also put every
unauthenticated password check behind the shared gate, replace Chronicle's permit with it and read request bodies
outside it; a saturated server then answers 503 with Retry-After").

**What was wrong** (read from the code at `8d2b6a1f`). With accounts from the configuration only, Haystack had no limit
on password sign-in attempts (`LoginAdmission.Unguarded`) and verified them outside the credential gate; Blabber guarded
them with a second `AttemptLimiter` of its own (`LoginGuard`), apart from the one that counted them with imperative
accounts on, and wrote `Retry-After` through a request attribute because the plane did not. With imperative accounts on,
a window inside `ImperativeAccountApi.login` counted every request per address, successes included, after the body was
read. Every per-address window keyed an IPv6 address as one address, so one host with a /64 was never limited.
Chronicle and Manure are parts B and C.

**What was built** (part A), as the owner's rulings state it:

1. One window, consulted once per attempt, by construction. The window is a bracket around one attempt,
   `AttemptLimiter.signIn(address)(attempt)(established)`, and the only maker of a `LoginAttempt` (its constructor is
   private to `AttemptLimiter`; the admission has no way to give a slot back). Every function that verifies a password
   for a caller without a session takes one and uses it first, once: `DeclarativeAccountService.login`,
   `ImperativeAccountApi.login` (which `imperativeLogin` calls; its fallback to the declared path is the same use); a
   second use raises a violated invariant before anything is verified. `CredentialEndpoint.Login` is gone, so no other
   window can count a sign-in. The account plane (Haystack, Blabber) puts the bracket at the route's entry, after the
   boundary checks (Host, origin, query, content type and length) and before the body is read, the gate or any
   database read, with imperative accounts on and off, around the body read, the gate, the verification, the
   replacement of the previous session and the response, inside the route's failure handling. Chronicle's and Manure's
   call sites put it where their inner window was consulted before: after the body was read, with imperative accounts
   on only, around `ImperativeAccountApi.login` (`ImperativeAccountApi.admitLogin`); Chronicle's legacy route around
   its gate and verification, before its body, as it consulted the window before. Their reply writers stay outside the
   bracket in this part; parts B and C move the bracket to their routes' entry.
2. What is counted. A slot is taken when the attempt starts and given back when, and only when, the bracketed attempt
   completed and established a session (the dispatcher's reply sets one; the declared sign-in returned one; Chronicle's
   legacy outcome is established). A failure or a cancellation keeps the slot, also after the session was committed; so
   do a wrong password, a malformed request, a second factor or an approval still needed and a full gate. Ten a minute per
   client (`RequestsPerAddress`, `RequestWindow`); the count is a constructor parameter of `AttemptLimiter`.
3. The client. `ClientAddress.resolve` with the service's trust rule, then `ClientBucket`: an IPv4 address (an
   IPv4-mapped IPv6 address too) is its own bucket, an IPv6 address counts by its /64, and every address that is not an
   IP literal (a peer the service could not establish) is one bucket. Every per-address window of the shared limiter
   (sign-in, sign-up, recovery, inspection, redemption, successful sign-ups per address) uses the same bucket: one
   definition of a client. Audit events keep the full address.
4. The refusal. `429` with the service's rate-limited body and always `Retry-After` (whole seconds, rounded up, at
   least 1), written by the plane itself; no account is looked up before it; it causes no audit event and no credential
   lookup; the service's ordinary request log writes its line as for every response (in Haystack without `userId` and
   `tokenId`).
5. The clock is the limiter's constructor parameter (`ImperativeRuntime.resource(clock, …)` in Haystack and Blabber).
6. Memory: the window is one more map of the limiter with its bound (16,384 keys, expired windows purged, a new key
   refused while the map is still full).
7. The gate. With imperative accounts off, the declared login now runs in the runtime's `CredentialGate` (two running,
   sixteen waiting), the one the dispatcher's password work uses; its body is read before, outside the gate. A full
   gate answers `503` with `Retry-After` `ImperativeAccountApi.UnavailableRetryAfterSeconds` (5: the plane's rule for a
   `503`, whose cause gives no better estimate) and verifies nothing; the attempt keeps its slot. The order on the
   plane's sign-in, in both modes: boundary checks, window, body, gate, verification.

The plane's other routes on which a caller without a session makes the server derive a password were checked and not
changed: sign-up (a hash), recovery (a hash after a correct code) and the redemption of an enrollment or a reset (a
hash) derive inside the gate (`gate.run`, `gated`), and the plane reads their body before the dispatch, outside it;
inspection derives nothing. Derivations of callers with a session, ungated (for the owner to decide): a password change
(verifies the current password, hashes the new one), the replacement of the TOTP secret (verifies the current
password), granting or revoking the admin flag and issuing a reset (verify the actor's password as a fresh proof). The
indexing override's proof is gated.

**Part A in Chronicle and Manure.** Only their call sites: the attempt is taken where the inner window was. Through the
one window they get its two changes: an IPv6 client counts by its /64, and an attempt that ends signed in gives its slot
back (before, every request counted). One more difference, accepted by the owner: their sign-in requests whose fields
do not decode (`400 invalid`) now count, because the attempt is taken before `ImperativeAccountApi.login` decodes them
(before, the window came after the decoding); after parts B and C a malformed body counts in all four services.
Chronicle's `CONTRACT.md` ("Limits") and Manure's `docs/account-auth.md` say that every sign-in request that does not
end signed in counts, a malformed one included; Manure's peer-keyed throttle (`login_rate_per_min_per_ip`, its §5.8) is unchanged.

**Reproductions** (commit `8ca96109`, each run on `main`'s code at `b6a7e81f`, which only lets a test build the runtime
with a gate of its own). The shared plane on both stores, on the fixed clock: an IPv6 /64, and an IPv4 address with its
mapped form, are one client each (`200` instead of `429`, both modes); a session gives its slot back (on: the eleventh
attempt `429` instead of `401`; off: `200` instead of `429`); a refused attempt reads no body, verifies nothing and
carries `Retry-After` (off: `200`; on: the body was read); a wrong password, a malformed body, an error and a cancelled
attempt keep their slot (off: `200` instead of `429`; on: the malformed body and the cancelled attempt were not
counted); with the gate full, a declared sign-in answers `503` with `Retry-After` and verifies nothing (`200`).
`AttemptLimiterSuite`: an IPv6 /64, a mapped address and unknown peers share their buckets in the other windows
(admitted instead of refused). Haystack (`LoginAttemptsHttpTest`, PostgreSQL, a movable clock, behind the loopback
proxy): the eleventh wrong password of a client within a minute is `429` with `Retry-After: 40` (`401` before); ten
verifications, counted as the rollbacks of the sign-in transactions, because the declared path verifies with
`Password.verify`, not through the injectable hasher; another client behind the proxy is admitted; the first again
after the window. Blabber (`AccountsContract`, both stores): ten failures with imperative accounts off, then on, and the
next sign-in is `429` (`200` before). Two cases pass on `main` by design and guard the new code: the window is consulted
once with imperative accounts on (the eleventh wrong password is refused, not the sixth), and a second factor or an
approval still needed keeps its slot.

**Tests changed on purpose.** `AttemptLimiterSuite` "request windows per address and endpoint class …": the endpoint
`Login` becomes `Inspect` (the class is gone), with the same values. `AccountPlaneContract` "a guarded password login is
refused by its guard before any password is verified; an admitting guard lets it through" is removed with
`LoginAdmission` (old: a guard raising `rate-limited` gives `429` and no verification); its successor is "a refused
attempt reads no body, verifies no password and answers 429 with Retry-After" (new: `429`, `Retry-After: 60`, no
verification, no body read, both modes). `ServiceCallersContract` "the consumer's login guard refuses a client address's
eleventh declared login …": the second client `client-b` becomes `192.0.2.2` (two addresses that are not literals are
one client now), with the same assertions. Signatures only, no assertion changed: the tests' callers of `login` and
`imperativeLogin` pass an attempt (`DeclaredSignIn` in the shared tests, `AuthFixtures.signIn` in Haystack's), the
sign-ins of `ImperativeAccountApiSuite` go through `admitLogin`, Blabber's fixture builds the account layer without a
limiter. Blabber's guard case ("ten attempts a minute per client address, then 429 with Retry-After until the window
ends") passes unchanged. No suite of the runs below needed a change for more than ten failing sign-ins a minute from
one client against one server; the integration driver signs in from a loopback address per device (not run here).

**What a user and an operator notice.** Haystack with accounts from the configuration only: eleven wrong passwords from
one client within a minute are refused with `429` until the window ends (before, unlimited). Blabber: one window across
the master switch, and a malformed sign-in request now counts. On the plane of both: a sign-in that succeeds no longer
uses a slot; an IPv6 /64 is one client; a saturated password gate answers a declared sign-in `503` with
`Retry-After: 5` instead of letting it wait without bound. Behind the reverse proxy the client is the right-most
`X-Forwarded-For` element from a loopback peer: the proxy must set it to its own client (the Home Manager module does);
a loopback peer is trusted as the proxy, so the backend port must not be reachable by untrusted local users; without
the header everybody behind the proxy is one client.

**Verification (inner loop)** of the code at `c844f149`, each run started with the one-minute load below 60: shared
(`shared/scripts/test.sh jvm`; load 38.35) 56 suites, 527 cases, `serviceAuth` 29 suites, 314 cases (288 at fix 2; this
change adds 28 and removes 2); Haystack JVM (`haystack/scripts/test.sh jvm`; load 12.86) 44 suites, 770 cases; Blabber
(`blabber/scripts/test-postgres.sh` in the owned fixture; load 19.22) 20 suites, 666 cases (PostgreSQL 8 and 232);
Chronicle backend (`chronicle/scripts/test-postgres.sh`, 8 groups; load 29.18) 165 suites, 1480 cases; Manure
(`manure/scripts/test-backend.sh`, 4 groups; load 18.67) 25 suites, 320 cases. None failed, errored or was skipped.
Not run: `scripts/verify`, native, browser, VM, the integration driver.

**Review round** (six points and one advisory; the owner's rulings). (1) One place gives a slot back, the window's own
bracket, above; before, `ImperativeAccountApi.login` and `DeclarativeAccountService.login` gave it back as soon as the
session was committed, before the replacement of the previous session and the response, and a fabricated or reused
admission compiled and verified. (2) Haystack's request log resolves no credential for a `429` of the sign-in route (a
refused client may send any number of them); every other line is unchanged. (3) Chronicle's and Manure's malformed
sign-ins count, as built. (4) No refusal assertion compares a `Set-Cookie` value. (5) Haystack's case says what it
observes: each of the ten wrong passwords begins one transaction and rolls it back, none commits; the refused attempt,
with a session cookie that names no session, makes no JDBC call at all (no connection opened, no call on a pooled
connection); that a refused attempt verifies nothing is the shared plane's case, whose counter counts `loginReplacing`,
the store operation that verifies a declared user's password, on both stores and in both modes (the declared fallback
with imperative accounts on included; an imperative user's verification goes through the runtime's hasher and is not
counted there). (6) Recorded below.

Cases (commit `a0652420`, each failing on `74fa8efe` as stated): through the plane with imperative accounts on and bearer
secrets refused, the new session committed and the replacement of the previous session then fails: the slot is kept
(before: given back, the eleventh attempt `200`); with accounts from the configuration only, `endSession` fails after
the sign-in committed: kept (before: `200`); a sign-in cancelled after its session was committed, held by a barrier of
the test's store before the replacement's transaction: kept (before: `200`); a second use of one admission, through
`DeclarativeAccountService.login` and through `ImperativeAccountApi.login`: refused with `IllegalStateException`, the
verification counter and the transaction count unchanged (before: verified again). Haystack: the refused attempt with a
stale session cookie made a lookup (before: a transaction begun and committed by the request log). Through the services'
bracket around `ImperativeAccountApi.login`, a body without its fields answers `400` and keeps its slot (passed before:
pinned as built).

For parts B and C: Chronicle's and Manure's reply writers are outside the bracket in this part, and their brackets
move to their routes' entry there. Chronicle's account route looks up the presented session (`auth.accountSession`)
before it dispatches, so before the window with imperative accounts on; its legacy route's verification
(`Auth.legacyLogin`) does not take the admission. No outer request log that resolves a caller was found in Chronicle's
or Manure's HTTP layer. Real-server suites outside the inner loop (read, not run): none makes more than ten failing
sign-ins a minute from one client or depends on an IPv6 client being its own bucket; the closest is Haystack's
`server/tests-current/account.test.mjs` (at most eight from 127.0.0.1, some of them refused before the window).

**Verification (inner loop)** of the code at `cfdef734`, each run started with the one-minute load below 60: shared
(load 23.98) 56 suites, 537 cases; Haystack JVM (load 16.06) 44 suites, 770 cases; Blabber (load 32.26) 20 suites, 666
cases (PostgreSQL 8 and 232); Chronicle backend (8 groups; load 18.33) 165 suites, 1480 cases; Manure (4 groups; load
31.04) 25 suites, 320 cases. None failed, errored or was skipped.

**Last round** (five points of a focused review; the owner's rulings). (1) The plane marks its `429` of the window with
the response attribute `AccountPlane.WindowRefusal`, and Haystack's request log looks no caller up for a response that
carries it, whatever its label: before, the log decided from its label, computed from the raw path, while the route
matches decoded segments, so `/api/account/v1/%6Cogin` reached the route, was refused, and the log's lookup began and
committed a transaction. (2) The plane's one failure handling (`handled`) adds `Retry-After` to every `503` where the
service chose so (`retryAfterOn503`), so a `503` raised outside the dispatcher carries it on every route: before, a sign-in
whose body did not arrive in time, a declared sign-in whose store failed and the account read's `503` had none in
Haystack (Blabber's own wrapper added it). (3) `LoginAttempt.use()` is public for the services' own verifying functions.
(4) and (5) The texts above say exactly which requests count and what a refusal logs. Declined: a new identity for
windows (recorded below). Cases (commit `2f5cc8ae`, failing on `290ab7d4` as stated): Haystack's refused attempt under the
encoded path makes no JDBC call (before: a transaction begun and committed), with a control that an ordinary failed
sign-in carrying a live session is logged with its `userId` and `tokenId`; the plane, both stores: a sign-in body that
does not arrive within the body time limit (a test scheduler fires the fixture's timer; both modes), a declared sign-in
whose store fails: `503 unavailable` with `Retry-After: 5` (before: none). Changed on purpose: "a 503 raised outside the
dispatcher on its routes carries Retry-After exactly when chosen": the account read's `503` was asserted without
`Retry-After` in both variants (old: `None`); now with `5` when chosen and none otherwise (new: `Option.when(retry)("5")`),
with its body code asserted too.

For parts B and C, besides the notes above: Haystack labels requests and decides its static and `/mcp` branches from the
raw path while its routes match decoded segments; nothing in this fix depends on it any more.

**Verification (inner loop)** of the code at `70be2fb6`, each run started with the one-minute load below 60: shared
(load 26.46) 56 suites, 543 cases; Haystack JVM (load 41.27) 44 suites, 770 cases; Blabber (load 21.96) 20 suites, 666
cases (PostgreSQL 8 and 232); Chronicle and Manure `Test/compile` (load 38.08). None failed, errored or was skipped.

### Part B: Chronicle

On the branch `fix/login-attempts-chronicle` from part A's head `f84bba08`.

**What was wrong** (read from the code at `f84bba08`, then reproduced). Chronicle has two sign-in routes, `POST
/api/account/v1/login` and the legacy `POST /api/login`, each in two modes. With accounts from the configuration only
neither had a per-client limit, and both verified under a permit of Chronicle's own (`Semaphore[IO](2)` made in `Main`,
an unbounded waiting line) while holding it across the body read (up to 30 s a body), so two clients that held their
bodies open stalled every other sign-in. With imperative accounts on, the account route read the body and looked up the
presented session (a transaction whenever a cookie came with the request) before part A's window, and wrote its reply
outside the bracket; the legacy route read its body inside the gate, and its verification (`Auth.legacyLogin`) took no
admission. Chronicle's window and its second-factor and lock checks read `Clock.systemUTC()`, not the clock of its
wiring. The account route's `503` for a failure that was not a database outage carried no `Retry-After` with accounts
from the configuration only.

**Reproductions** (commit `47dc0753`, `LoginAttemptsHttpTest`, each run on `f84bba08`; PostgreSQL, the routes called in
process from a client address per case, `Auth`'s database and the logger recorded, a controlled clock in the wiring):
with accounts from the configuration only, on both routes, the eleventh wrong password of a client within a minute was
verified (`200` instead of `429` with `Retry-After: 40`); a refused attempt read its body (both routes with accounts from
the configuration only, the account route with imperative accounts on); a sign-in did not wait in the account plane's gate
(both routes, accounts from the configuration only) or waited in it before its body was read (the legacy route, imperative
accounts on); two sign-ins holding their bodies open stalled a third (the permit's count turned negative: the third waited for a permit the two held); with accounts from the configuration only nothing counted (the eleventh malformed attempt after a
sign-in `400` instead of `429`), and with imperative accounts on a body that is not JSON was not counted; a sign-up
whose second-factor code is the current one on the wiring's clock, set a day ahead, was refused (`400` instead of `200`).
Passed on `f84bba08` by design and kept as guards: the refused attempt and the counting case of the legacy route with
imperative accounts on, the gate case of the account route with imperative accounts on, and a second factor still required, a pending and a locked
account keeping their slots with imperative accounts on.

**What was built** (commit `8a60baf0`), as the rulings of part B state it:

1. One order on all four paths: the route's checks that read no body and no database (`noUrlSecrets`, Origin, no
   `Authorization`; on the account route `accountBoundary`: Host, Origin, the cookie and header counts, `Content-Type`),
   then the client's slot of the sign-in window (`Http.signIn`, a bracket of `AttemptLimiter.signIn`), then the body, then
   the account plane's `CredentialGate`, then the verification, then the reply and its audit lines. Only an in-service
   account's sign-in replaces the session its request presented, inside the sign-in transaction; a configured account's
   sign-in only adds a session and leaves the presented one valid, on both routes and in both modes, as before this fix
   (review round, below). The bracket encloses everything after the checks,
   the reply writer included.
2. A refused attempt reads no body, opens no transaction, prepares no statement and writes no log line (counted on the
   recorded database and logger, with a well-formed stale session cookie beside it as well). It answers `429` with the
   route's rate-limited body (`{"error":{"code":"rate-limited","message":"rate limited"}}` on the account route, the
   `Failure` `rate-limited` "too many login attempts" on the legacy route) and `Retry-After` (`Http.retryAfterSeconds`).
   Chronicle has no request log in its HTTP layer (`Main` serves the routes without middleware); `handle` and
   `handleAccount` resolve no caller. The one outer lookup was `accountOperation`'s session lookup, which the sign-in
   no longer passes through: the dispatcher's sign-in reads the presented secret (`sessionSecret`), never the looked-up
   session, so the account route passes none and looks none up, also for a sign-in that is admitted.
3. Chronicle's permit is gone from `Main` and from `Http.routes`, which now takes the account plane only (the overload
   without a plane, used by fixtures, is gone). All four paths verify in the plane's one gate; the body is read before
   it. A full gate answers `503` with `Retry-After: 5` (`ImperativeAccountApi.UnavailableRetryAfterSeconds`) and
   Chronicle's unavailable body for the route, verifies nothing, and the attempt keeps its slot. Every `503` of both
   routes carries `Retry-After` (`AccountReplies.unavailableRetryAfter` on both).
4. `Auth.accountLogin` and `Auth.legacyLogin` take the admission and use it before anything else; `Auth.login` (a
   verification without one, used by the configured-only legacy route and by tests) is gone. The dispatcher's fallback
   for a configured login is private to `Auth` and handed out only by `Auth.dispatchedLogin`, together with the
   admission, to `ImperativeAccountApi.login`, which uses the admission first (review round, below). So the service-level
   sign-in entries (`accountLogin`, `legacyLogin`, `dispatchedLogin`) cannot be called without an admission, and a second
   verification on one admission raises before it touches the database. Code that holds a transaction's account core
   (`ImperativeAccounts`, which `Auth.imperative(access).run` and `Auth.indexing(plane).run` hand to their caller) can
   verify without one through the core's `login`; no route does (recorded below).
5. The slot is given back only for an answer judged established structurally: the dispatcher's reply sets a session
   (`CookieEffect.Set`), the configured login returned a session, the legacy outcome is `Established`. Kept (cases on
   every path): a body that misses a field or is not JSON, a wrong password, a full gate, a failed statement, a sign-in
   cancelled while it waits in the gate; with imperative accounts on also a second factor still required, a pending and
   a locked account.
6. `Auth` takes the clock of Chronicle's wiring (the graph's `java.time.Clock`, `Clock.systemUTC()` in production) and
   gives it to the imperative core (second factor, locks) and to `AccountPlane.resource` (the window). This closes the
   seam recorded at stage 5 below.
7. Nothing else changes: `AccountHttpCharacterisationTest` passes, with one assertion changed on purpose (below).

**Tests changed on purpose.** `AccountHttpCharacterisationTest` "Retry-After on the dispatcher's 429 and 503 …": the
`429`'s `Retry-After` was pinned between bounds derived from real-time instants read around the requests (old: within
`[earliest, latest]`); its fixture now gives `Auth` a controlled clock, which moves 15 s before the eleventh attempt, and
the header is pinned exactly (new: `"45"`). Its sign-up and wrong TOTP codes are computed for the controlled clock's
instant instead of `Instant.now()`; no other expected value changed. Signatures only, no assertion changed: 17 suites
build the account plane and pass it to `Http.routes` instead of a `Semaphore` (those that used the overload without a
plane now serve the plane's indexing routes too, which none of their cases requests); the tests' 81 calls of `Auth.login`
go through `Fixtures.signIn` (an admission of a window of its own, then `Auth.legacyLogin`), the 4 of `Auth.accountLogin`
through `Fixtures.admitted`; `JobOperationsHttpTest` builds its `Auth` with the system clock, as before.

**What a user and an operator notice.** With accounts from the configuration only: eleven sign-ins that do not end
signed in from one client within a minute are refused with `429` and `Retry-After` until the window ends, on both
routes (before, unlimited); a saturated server answers a sign-in `503` with `Retry-After: 5` instead of letting it wait
without bound, and a client that holds its body open no longer holds a verification place. In both modes: a malformed
sign-in counts (with imperative accounts on also a body that is not JSON or is too large, refused before the window
until now); a sign-in that succeeds does not use a slot; the account route's sign-in no longer looks up the presented
session (one transaction less when a cookie comes with it). The client rule is part A's: behind the reverse proxy the
right-most `X-Forwarded-For` element from a loopback peer, an IPv6 /64 as one client.

**Verification (inner loop)** of the code at `8a60baf0`: Chronicle backend (`chronicle/scripts/test.sh backend`, 16 groups;
load 23.79 at start) 166 suites, 1500 cases (part A's 1480 and the 20 cases of `LoginAttemptsHttpTest`). None failed,
errored or was skipped. Not run: `scripts/verify`, native, browser, VM, the CLI and web suites (their code is unchanged),
the real-server suites.

**Review round** (two points and two advisories; the owner's rulings). Cases in commit `1ca18ba2`, the fix in `aedb14f5`.
(1) No service-level sign-in entry is, or hands out, a reusable verifier. `Auth.configuredAccountLogin(dispatched, …)` was public and
ignored its admission, so two calls with one admission verified twice. The configured fallback is now a private
`DeclarativeLogin` of `Auth`, handed out only by `Auth.dispatchedLogin(api, attempt, access, request)`, which passes it to
`ImperativeAccountApi.login` together with the admission that call uses first. The service-level sign-in entries are
`accountLogin(attempt, …)`, `legacyLogin(attempt, …)` and `dispatchedLogin`; a transaction's account core still
verifies without an admission (the narrowing in item 4 above; recorded below). A call of `auth.configuredAccountLogin(attempt, login, password)` from outside `Auth` no longer
compiles (a case checks the compiler's errors; on `44910578` there were none). The replay guard now covers every service-level
entry in both modes, the dispatcher's sign-in of a configured account (its fallback) and of an in-service account included:
the first use begins a transaction, a repeat with the same admission raises `IllegalStateException` and begins no
transaction and prepares no statement, so it reaches no verification (every verification of these entries runs inside a
transaction of `Auth`'s database).
(2) A configured account's sign-in does not end a presented session: Chronicle's configured sign-in (the account route's
fallback and its configured-only branch, the legacy `login`) only inserts a session; only an in-service account's
sign-in replaces the presented one. That was so on `main` and stays (ruling 7); the texts above and `CONTRACT.md` now say
so, and "Recorded, not fixed" has it. `AccountHttpCharacterisationTest` "a configured account's sign-in with a live cookie
leaves that cookie's session valid, on both routes" pins it in both modes: after a sign-in of `a` with a live cookie on
the account route, and again on the legacy route, the earlier cookie still reads `a`'s account. It passes on the branch,
and on `main`'s production code (`f84bba08`'s server sources with only this case added: 2 cases, none failed).
(3) Late outcomes of the bracket, with imperative accounts on, on both routes: an in-service account's successful sign-in
gives its slot back (the tenth counted attempt after it is admitted, the eleventh refused); a sign-in whose session
PostgreSQL committed and whose transaction then fails keeps its slot (account route `503` with `Retry-After: 5`, legacy
route `500`; one more session in the database; nine more attempts fill the window). That attempt is stopped by the
test's JDBC driver in `Connection.commit` of the transaction that inserted the session, after PostgreSQL's commit
returned and before `Database.transaction` returns, so before the reply is built. Not built: a cancellation at that
point. Chronicle's sign-in has no asynchronous boundary between the commit and the reply (a blocking JDBC call, then
pure code and the uncancelable reply writer), so a test cannot order a cancellation before the attempt completes there
without real time; a cancellation while the attempt waits in the gate is the existing case.
(4) The legacy route's `503` for a verification whose database is unavailable (SQLSTATE 08006 on the configured
verification's statement), both modes: `{"code":"unavailable","message":"database unavailable"}`, `Retry-After: 5`, the
slot kept. A rejection `unavailable` from the imperative core cannot reach the legacy route: the core returns it only
when it cannot open a TOTP secret to check a code, and the legacy request carries none.
(5) `README.md` and the contract's "Limits": a connection from a loopback address is taken to be the local proxy and its
`X-Forwarded-For` is believed; an edge that forwards to the loopback listener must overwrite a client's own forwarding
header (the shipped nginx configurations set it to `$remote_addr`); the backend port must not be reachable by untrusted
local users, who could otherwise choose their bucket.

**Verification (inner loop)** of the code at `aedb14f5`: Chronicle backend (`chronicle/scripts/test.sh backend`, 16 groups;
load 14.52 at start) 166 suites, 1508 cases (eight more: `LoginAttemptsHttpTest` 26, the characterisation 18). None
failed, errored or was skipped.

**Last list** (five points of a focused review; the owner's rulings; cases in commit `631c665d`). (1) The access check
calls the current members with correctly typed arguments, `auth.configuredFallback.login("a", "synthetic", None)` and
`auth.configuredAccountLogin(c, "a", "synthetic")` with a `java.sql.Connection`, and requires the compiler's error
"<member> cannot be accessed as a member of"; with `private` removed from both (a temporary edit, reverted) both cases
failed. (2) A locked in-service account's `429` carries `Retry-After` on both routes: on the controlled clock, 15 s after
the tenth wrong password, `45` on the account route and on the legacy route; nothing was missing. The characterisation's
assertion of the window's `429` is named as the window's. (3) No raw response body in a failure text of
`LoginAttemptsHttpTest`. (4) `CONTRACT.md` names each route's header checks (the legacy route checks the query string,
`Origin` and `Authorization` only and selects its cookie later, without the ambiguity check; unchanged) and the
unauthenticated operations that are limited, by name. (5) Declined as code: the admission is a guarantee of the
service-level sign-in entries only (item 4 above; "Recorded, not fixed"); the shared README and the comment of
`LoginAttempt` say so. Verification (inner loop) of the code at `631c665d` with the comment of `AttemptLimiter.scala`:
Chronicle backend (16 groups; load 19.93 at start) 166 suites, 1509 cases; none failed, errored or was skipped;
`serviceAuth` `Test/compile` (load 20.59) passed.

### Part C: Manure

On the branch `fix/login-attempts-manure` from part A's head `f84bba08`: Manure's password sign-in on the mechanism
of part A. It changes `manure/`, this record and, under `nix/`, the description text of two options of the NixOS module
(`loginRatePerMinPerIp` and `trustedProxies` in `nix/nixos/manure.nix`; review round); no proxy's behaviour and no
option's name, type or default changed, and nothing of the shared module.

**What was wrong** (read from the code at `f84bba08`, reproduced below). `POST /api/account/v1/login` first consulted
Manure's own throttle, `throttle.allow("login:" + peer(req), login_rate_per_min_per_ip)`, keyed by the socket peer
and counting every request, successes included. Behind the reverse proxy the peer is the proxy, so all clients shared
one bucket: one client's ten requests a minute refused everybody's sign-in, and a user who signed in ten times in a
minute refused himself. With imperative accounts on, the request was then counted a second time, by the shared window
inside `ImperativeAccountApi.admitLogin`, after its body was read. With accounts from the configuration only, the
password check (`Accounts.login`) ran outside the credential gate, and `Accounts.login` took no admission. The
throttle's `429` carried no `Retry-After`, nor did a `503` of the route raised outside the dispatcher. The contract
(§5.8, the configuration table) said that `X-Forwarded-For` was never used for a throttle; for the shared window,
already on `main`, that was untrue. No outer layer of Manure's HTTP stack resolves a caller or opens a transaction for
a response: there is no request log, `context` (Host, TLS) reads no database, the envelope and failure handling only
render, and `MaxActiveRequests` only counts (read in `Http.app` and `Main.runServer`; the refusal case below shows it).

**What was built**, ruling by ruling:

1. One window. Manure's `login:` throttle is gone; the route calls `AccountPlane.signIn`, which is the plane's
   `AttemptLimiter.signIn`, in both account modes, keyed by `clientAddress(req)` through `ClientBucket`.
   `ImperativeAccountApi.admitLogin` is no longer called by Manure, so no request is counted twice. The `Throttle`
   keeps its unlock, mutation and navigation keys.
2. The count. `login_rate_per_min_per_ip` (name and default 10 unchanged) is the limiter's constructor parameter
   (`ManurePlugin` passes it to `AccountPlane`): sign-in attempts per client and minute that do not end signed in.
   Manure has no configuration reload (`Main.runServer` loads the configuration once; nothing re-reads it), so the
   count changes only with a restart. The window's table holds `AttemptLimiter.Capacity` (16,384) clients;
   `rate_map_max_entries` no longer bounds the sign-in.
3. The client: `ClientAddress.resolve` as before (the right-most element of the last `X-Forwarded-For` field from a
   peer in `trusted_proxies`, if it is an IP literal; otherwise the socket peer). `CONTRACT.md` §5.8 now says so, says
   what the edge must send and that the unlock throttle keeps the socket peer.
4. The order on the route: Host and TLS (`context`), content host, query, Origin, `Authorization` and the cookie's
   parse; then the window; then the body (`accountJson`); then the gate; then the verification; then the replacement
   of the previous session and the response (`accountReply`, with its event lines, or the declared reply with its
   cookie). The bracket encloses everything after the window; the body is read before the gate in both modes.
5. A refused attempt: `429` with Manure's rate-limited body and `Retry-After` (`ImperativeAccountApi.retryAfterSeconds`);
   no body read, no statement sent to the database, no commit, nothing written to standard output.
6. The gate in both modes: with accounts from the configuration only, `AccountPlane.declaredLogin` runs the sign-in in
   the plane's `CredentialGate`; a full gate answers `503` with Manure's unavailable body and `Retry-After: 5`
   (`ImperativeAccountApi.UnavailableRetryAfterSeconds`), verifies nothing, and the attempt keeps its slot. Every
   `503` of the sign-in route now carries `Retry-After` (`AccountReplies.unavailableRetryAfter`, applied by the route's
   own predicate, `signInRoute`, on the raw path as the route itself matches it).
7. The admission: `Accounts.login(attempt, …)` uses it first. With imperative accounts on, `Accounts.imperativeLogin(
   attempt, api, …)` hands the declared fallback, a private member of `Accounts`, to `ImperativeAccountApi.login` (a
   final class) together with the admission, and that call uses it first; no member returns a verifier (review round,
   below). No other function of Manure verifies an account password for a caller without a session; the artifact
   unlock verifies an artifact's external password and is not part of this fix.
8. The slot is given back only by an attempt whose result says it established a session: the dispatcher's reply sets
   a cookie (`CookieEffect.Set`), or the declared sign-in returned a session (`SignInOutcome.signedIn`); no header is
   parsed.
9. The edges this repository ships for Manure: the Home Manager server module's nginx listener
   (`nix/hm/agentic-services-server.nix`, `proxyHeaders`: `X-Forwarded-For $remote_addr`, the only element; rendered
   `trusted_proxies = [ "127.0.0.1/32" ]`, the backend is asserted to listen on 127.0.0.1, so nginx connects from
   there); the NixOS module's proxy (`nix/nixos/manure.nix`: `X-Forwarded-For $remote_addr`; `trustedProxies` default
   `127.0.0.1/32`, `::1/128`, backend 127.0.0.1 only); the VM check (`nix/tests/manure-vm.nix`: its `edge` node is the
   NixOS module's proxy, its `strict` node has no proxy and `trustedProxies = [ ]`); `manure-portable-root.nix` has no
   edge; the OCI image (`nix/pkg/oci/default.nix`) carries no configuration and no edge, and no Kubernetes material
   exists in the repository. All send the header; no edge's configuration changed (under `nix/` only the two option
   descriptions named above). The browser suites' TLS edge
   (`manure/tests/browser_fixtures.py`, `TlsEdgeProxy`) stripped forwarded headers and sent none; it now sets
   `X-Forwarded-For` to the browser's address (127.0.0.1, the bucket it had before).
10. Every other outcome keeps its status, body, cookie and log lines. Headers changed only where stated: the window's
    `429` and every `503` of the sign-in route carry `Retry-After`.

**Reproductions** (commit `86a347c4`, the cases only, run on part A's code at `f84bba08`; each case runs in both account
modes, ten cases in all): behind the trusted proxy, another client after one client's ten wrong passwords got `429`
instead of `401`; with a client-supplied left part, the right-most element of the last field decided nothing (`429`
instead of `401` for a new right-most element); the eleventh successful sign-in of one client got `429` instead of `200`;
a refused attempt carried no `Retry-After` (the run stopped at that assertion; on `main` the throttle refused before the
body as well, read from the code, so the no-body and no-database assertions guard the new order); with the gate full (two running, sixteen waiting, the shared production
bounds), a sign-in with accounts from the configuration only answered `200` instead of `503`, and with imperative
accounts on the next attempt of that client got `429` without `Retry-After`. Guards that passed on `main` by design: ten
attempts from an untrusted peer with ten different header values are one client; with imperative accounts on the full
gate's answer was already `503` with `Retry-After: 5`.

**Tests changed on purpose** (`AccountHttpCharacterisationSuite`, stage 4's characterisation):

- "the login limit keys by the socket peer and counts before the body; …" became "the sign-in window counts before
  the body what does not end signed in, a malformed body included, and its refusal carries Retry-After; …". Old, count 2:
  malformed `400`, sign-in `200`, sign-in `429` without `Retry-After`; imperative, count 1: `200`, `429`. New: malformed
  `400`, sign-in `200`, sign-in `200`, malformed `400`, sign-in `429` with `Retry-After: 60`; imperative `200`, `200`. The
  mutation limit's assertions are unchanged.
- "the login limit is one bucket per socket peer, whatever X-Forwarded-For says; …" became "the sign-in window is one
  bucket per client, …". Old, count 1, successful sign-ins: proxy with `192.0.2.10` `200`, same proxy with `192.0.2.11`
  `429`, peer 127.0.0.2 `200`. New: those three `200` (a success gives its slot back), then a wrong password of
  `192.0.2.10` `401`, its next sign-in `429`, a wrong password of `192.0.2.11` `401`, the untrusted peer 127.0.0.2 with a
  forwarded `192.0.2.10` `401` and then with `192.0.2.12` `429` (one client). The mutation limit's assertions are unchanged.
- "an account 503 raised outside the dispatcher carries no Retry-After": the sign-in's `503` (a malformed password-hash
  file) old: no `Retry-After`; new: `Retry-After: 5`. The account read and the indexing read keep none.
- "a dispatched imperative sign-in refused by the shared attempt window …": its configuration raised
  `login_rate_per_min_per_ip` to 100 to keep the old throttle out of the way; that value is now the window's count, so the
  override is removed (the default 10), with the same assertions.
- Signatures only: the direct callers of `Accounts.login` in `AccountsContract`, `HttpSuite` and `RuntimeSuite` pass an
  admission from `SignInAdmission.run` (a window of its own on a fixed clock); the constructors of `AccountPlane` in the
  tests pass the configured count.

No other test pins Manure's sign-in throttle. Searched: the backend suites, the target suites the native check runs
(`manure/scripts/target-suite.py` and `manure/tests`), the Python client's tests and the VM checks' scripts
(`nix/tests/manure-vm*.{nix,py}`). The browser suites raise `login_rate_per_min_per_ip` to 1000 or keep 10 and sign in a
few times from 127.0.0.1; under the new rule they count only attempts that do not end signed in, in the same bucket, so
none can newly reach the window. `manure/tests/browser/viewers.mjs` pins the unlock throttle, unchanged.

The fix is commit `b81bd238`; this text and the other documents follow it.

**Review round** (two points and two advisories; the owner's rulings). (1) `Accounts.declarative(attempt)` took the
admission, ignored it and returned a function that verified a declared password as often as it was called. It is gone:
the fallback is the private `Accounts.declarativeLogin`, handed only by `Accounts.imperativeLogin(attempt, api, …)` to
`ImperativeAccountApi.login` together with the admission. The public entries to a declared verification for a caller
without a session are now `Accounts.login(attempt, …)` and that dispatcher call, and each consumes its admission
first. (2) The no-body reproduction filled the old socket-peer throttle, which also refused before the body, so on the
base it stopped at the missing `Retry-After`. With imperative accounts on it is now one client's shared window, filled
through two trusted proxies with five wrong passwords each (each below the old limit of ten). (3) §5.8 of the contract
says that the hop next to Manure must take the client's address from a hop it trusts, that an address from a header a
caller controls is the caller's choice of bucket, and that no client may connect from an address in `trusted_proxies`.
The amendment says that the window is the only limit at the route's entry, and that the lock of an imperative account
after repeated wrong passwords is separate and unchanged: it answers `429` after the body was read and the account was
looked up. (4) The NixOS module's descriptions of `loginRatePerMinPerIp` and `trustedProxies` state the rule (description
text only).

Cases (commit `4ef259bf`). `AccountsContract` (both stores): `accounts.declarative(attempt)` must not compile, checked
with munit's `compileErrors`, beside a control expression that must compile. On `bd336c69` it compiled ("Accounts hands
out a declared verifier"). Beside it, a guard that passed there: a second use of one admission through `Accounts.login`
and through `AccountPlane.login` is refused with `IllegalStateException`, and no metadata transaction starts.
`AccountHttpCharacterisationSuite`, run on part A's production code at `f84bba08`: with imperative accounts on, the shared
window's `429` (with `Retry-After: 60`) pulled the probe's body, sent no SQL statement, committed nothing and wrote nothing
to standard output. Read from the code, it had also read every declared user's password-hash file (`auth.declared`)
before the window. Now it pulls no body either. The configuration-only case is kept as a guard and its title says so:
on the base it failed only on the missing `Retry-After`, with no body pulled and no SQL.
The change is commit `04d4b98f`.

**Verification (inner loop)** of the code at `04d4b98f`, the run started with the one-minute load at 32.35: Manure
(`manure/scripts/test-backend.sh`, 4 groups) 25 suites, 332 cases (330 before this round: plus the admission case on two
stores, the two refusal cases replace the per-mode one). None failed, errored or was skipped. The new cases failed as
stated in one run each: `AccountsContract` and the characterisation suite on `bd336c69` (load 12.10), the
characterisation suite on part A's production code (load 56.95). Not run: as above, and the NixOS module's evaluation
(its description strings only changed).

**Verification (inner loop)** of the code at `b81bd238`, the run started with the one-minute load at 11.75: Manure
(`manure/scripts/test-backend.sh`, 4 groups) 25 suites, 330 cases (320 at part A; this part adds 10). None failed,
errored or was skipped. The reproductions failed as stated in one run of `AccountHttpCharacterisationSuite` alone (load
24.90). Not run: `scripts/verify`, the native target suites, the browser suites (whose edge changed by one header), the
VM checks, the shared, Haystack, Blabber and Chronicle suites (no file of theirs changed).

**Last round** (the owner's rulings on a focused review of five points; tests and documents only, no production code).
Cases (commit `d151276c`). The successful sign-ins of the declared owner, in both modes, now also check that each reply's
session cookie reads the owner's account (`GET /api/account/v1` answers `200` with that `login`; the check is a
boolean, so the cookie is never printed). A new case, with imperative accounts on: an active imperative account signs
up, signs in ten times from one client, each session reading that account, and the client's eleventh attempt is
admitted (`401` for a wrong password, not `429`). The full-gate case fills the bounds written out in the test (two
running, sixteen waiting), no longer read from `CredentialGate.Concurrency` and `QueueLength`. The shared module has no
test that asserts those two production values. Each was shown once to fail against a deliberately broken
expectation in the test, in one run: with the expected `login` replaced by another name, the three sign-in cases
obtained `(200, false)`; with sixteen waiting changed to fifteen, the probe was admitted by the gate and waited for a
permit until munit's 30-second test timeout ended both full-gate cases. The rest are documents: the scope statements of
this part (above), the contract's description of the throttle table (it drops expired windows and refuses a new key
while full; it was described as LRU), and three items under "Recorded, not fixed".

**Verification (inner loop)** of the code at `d151276c`, the run started with the one-minute load at 26.84: Manure
(`manure/scripts/test-backend.sh`, 4 groups) 25 suites, 333 cases (one more than the review round). None failed,
errored or was skipped. Not run: as above.

**The artifact-unlock throttle, as it is** (unchanged; for the note that follows fix 1, read from `Http.contentCommand`
and `Throttle`). Key: `"unlock:" + artifact id + ":" + socket peer`; `X-Forwarded-For` plays no part. Count:
`unlock_rate_per_min` (default 10) requests in a fixed 60-second window that starts with the key's first request. Every
request counts, a correct password included, and it is counted before the password is checked. The table is the shared
`Throttle` map (`rate_map_max_entries`, 4096 keys with the mutation and navigation keys): expired windows are dropped,
and a new key is refused while the map is still full. A refusal is `429 rate-limited` (the API envelope with
`Retry-After: 5`, the form with the unlock page and no `Retry-After`). It bounds guessing of one artifact's external
password by one peer. Behind the reverse proxy the peer is the proxy, so it is one limit per artifact for all clients
of the proxy: a bound on guessing that artifact's password, however many clients a guesser has, and a way for any one
client that knows the artifact's id to lock all the others out of unlocking it for up to a minute. Keying it by the
client would give a guesser with many addresses more guesses. The owner decides about it, together with a related
question.

**What an operator of an existing deployment must check.** The reverse proxy's address must be in `trusted_proxies`
(already required for `X-Forwarded-Proto: https`), and the proxy must set its client's address as the right-most
`X-Forwarded-For` element; the repository's modules do. A proxy that sends no such header keeps all its clients in one
bucket, now counting only attempts that do not end signed in. With several proxies in front, the one next to Manure must
receive the real client's address from the hops before it, or the outer hop is one client. A deployment that raised
`login_rate_per_min_per_ip` because many users shared the proxy's bucket can lower it again: it is now per client.

## Q246: the lock's answer, the second factor, Manure's unlock key

The owner chose "B + F + D" of the Q245 note (`q245-design-note.md`, kept outside the repository): a locked account
answers like a wrong password, the authenticator opens it, Manure's unlock is keyed by the client. The orchestrator's
rulings K1 to K12 and, after the unit's review, K13 to K17 (`contract-rulings-12.md`, outside the repository) are the
specification; in one line each:

- K1: while an account's password lock holds and the store accepts the write, a sign-in has two kinds of answer only:
  the unlocked sign-in's after all its proofs, for the right password with an accepted code; or the unknown name's
  reply, equal in status, headers, body.
- K2: no code in the request: one derivation against the dummy hash, the unknown name's answer, nothing stored.
- K3: a code: a locked code counter or an unopenable secret is judged as K2; otherwise one derivation against the
  account's hash and the code judged too: both right sign in (counter cleared, step stored, `totpRequired` not
  consulted), exactly one right counts one failure on the sign-in code counter, both wrong record nothing (K13: the row
  is written unchanged).
- K4: the code counter's lock and the vault's fault are hidden there, since either would tell that the password was right.
- K5: both factors are judged and "exactly one right" counts, so that neither the authenticator nor the password alone
  buys uncounted guesses at the other; a stranger with neither counts nothing and cannot lock this way in.
- K6: the unlocked path is unchanged (the tenth failure's answer, `totp-required`, a wrong code's `unauthorized`, the
  code counter's `429` with `Retry-After` at the second step).
- K7: recovery while its lock holds answers as for an unknown name (dummy code check, `401`, no `Retry-After`), nothing
  stored (what ends that lock: K16).
- K8: a signed-in caller's password and code proofs keep `429` with `Retry-After`.
- K9: no new audit event kind, option, table or protocol field.
- K10: configured accounts are untouched; A, C and E of the note are not built.
- K11: Manure's artifact-unlock key is the artifact with the client bucket of the resolved client address.
- K13: every locked attempt with a code makes exactly one derivation and exactly one write of the row, the row written
  unchanged where nothing is recorded; an attempt without a code writes nothing. Read with K18.
- K14: a count is never dropped to keep an answer equal: a failing write answers the service's `unavailable`, alike for
  every code-carrying locked attempt; under it a locked account differs from an unknown name (recorded below).
- K15: a wrong password with a valid code counts, as built; the code-only capability it gives is recorded below; the
  owner accepted it (Q249).
- K16: a recovery lock ends by time, an administrator's reset, or the signed-in replacement of the authenticator.
- K17: Manure's sentence says that clients no longer share one attempt counter, and keeps the full-table rule.
- K18: the cost of a code-carrying locked attempt is one derivation and one write of the row whatever the factors, plus,
  for the failure that starts or renews the code lock, its audit record written before the reply (`AccountReplies.write`);
  the shared audit-before-reply rule is not changed here.
- K19: a locked attempt that carries a code makes the server write a row; at `main` an attempt during a lock wrote nothing.

**What changed.** `ImperativeAccounts.imperativeLogin` takes the locked path before `passwordProof` when the row's
password lock holds: without a code it answers as `unknown` does; with one, the private `lockedLogin` applies K3 with
one derivation and one `store` in every branch (K13; `passwordProof` and `codeProof` are unchanged for their other
callers). `ImperativeAccounts.recover` answers as
`unknown` while the recovery counter's lock holds. Manure's `Http.contentCommand` keys the unlock throttle on
`ClientBucket.of(clientAddress(req))` in place of the socket peer. Documents: the shared README ("Enumeration posture",
"The lock's answer"), `chronicle/CONTRACT.md`, `manure/CONTRACT.md` (an amendment, the `unlock_rate_per_min` row, §5.8,
the limits list), `manure/docs/account-auth.md`, `blabber/README.md`, the NixOS option text of `unlockRatePerMin`.

**Tests.** The shared module: `ImperativeAccountApiSuite` "while the password lock holds, every sign-in answers as an
unknown account does after one derivation; with a code it writes the row exactly once, without one not at all, and
that write is the complete expected row, no other row changing" (every row, the hasher's inputs and the complete rows
written and stored compared), "… five
right passwords with wrong codes lock the code counter with one audit event; every attempt with a code, before and after,
costs one derivation and one write, and no reply shows the lock", "without a lock on the password, the code counter's lock answers at the second
step rate-limited with its Retry-After", "recovery while its lock holds answers as an unknown account's recovery …",
"a signed-in caller's proofs keep rate-limited with Retry-After during their locks …", and the changed "login: …"
case; the account contract (memory and PostgreSQL) cases 7 and 9 (changed), 18 (a wrong password with a valid code,
both wrong), 19 (the accepted row, `totpRequired` off, pending), 20 (the code counter through the locked path, an
unopenable secret) and 21 (a spent code inside the window during the lock: refused, no session, one code failure). Over HTTP: Haystack `AccountHttpTest`, Blabber `AccountsContract` (memory and PostgreSQL), Manure
`AccountHttpCharacterisationSuite`, each "a sign-in of an in-service account whose password lock holds answers as one
of an unknown name …"; Chronicle `LoginAttemptsHttpTest` "… a locked account answers as an unknown name" on both
routes, and "… while the password lock holds and the account row cannot be written, every attempt with a code answers
alike, unavailable with Retry-After and no cookie; one without a code answers as an unknown name; the rows and sessions
are as before, column for column" (a fixed instant; its statement fault fails the `UPDATE ponygirls_imperative_users`
only). Manure `HttpSuite` "the unlock throttle counts per artifact and client …" (client and artifact isolation).

### The page (unit W)

The design note said the shared page already asks for a code when sign-in is paused; it only showed a sentence. A
locked person therefore needed a field, and the owner confirmed its design from a mockup (Q247: "Confirmed as shown:
all four sections") and one sentence the mockup did not show (Q248). The rulings W1 to W22 are in
`contract-rulings-12.md`. What changed in `shared/account-web`:

- **The sign-in card.** After the first refused sign-in of a page view, and only when the policy read has answered
  (the condition of the "Forgot password?" link), the module's own card shows an optional "Authenticator code" field
  under the password, with one constant hint. It stays until the page is left. The first view is unchanged, and a
  host-rendered `form[data-account-login]` gets no field (no service renders one).
- **What is sent.** The field's value is trimmed; empty sends no `totp`; six digits are sent with that one request and
  never kept for the second step; anything else is refused in the page with "Enter the 6-digit code." (announced as an
  alert), nothing is sent and what was typed stays. After every request sent the password and the code are cleared.
- **The sentences.** A refused attempt without a code keeps "Invalid username or password. Check both and try again.";
  one that carried a code shows "Invalid username, password or authenticator code. Check them and try again." (Q248).
  The page chooses from what it sent, never from the answer. "Too many attempts" reads "Sign-in is paused. Try again
  …" in both steps and "Recovery is paused. Try again …"; a refused recovery adds "After repeated failed attempts,
  recovery pauses for 15 minutes or longer."
- **Two details found by review.** A field that appears while a sign-in is in flight (the policy answered late) is
  disabled until that request settles. After a successful sign-in the card stays disabled until the page reloads; that
  holds for every sign-in, not only one with the field.
- **The durations** in the hint ("up to 15 minutes") and in the recovery sentence ("15 minutes or longer") repeat
  `LockSchedule.Password`'s cap and `LockSchedule.Recovery`'s base. No test ties them: neither check's sources contain
  the other language's file. A comment at the constants and one at the sentences name each other.
- **Tests.** `tests/account-client.test.mjs` (the code of the credentials step is sent with it and never kept),
  `tests/browser.mjs` against the page's fake server (the field's appearance and absence, its accessible description,
  malformed and trimmed values, a locked account opened through the page, the field shown during a sign-in in flight,
  the card after a success, both alert sentences in order, the pause sentences, the card at 390 px), and step g2 of
  `tests/e2e/flow.mjs` against the real servers of Haystack, Manure and Chronicle: a stranger at another client address
  locks the account with ten refused sign-ins; the person is refused with the right password alone, the field appears,
  and the password with a code signs in, within less than the first lock's minute of the tenth refusal (the step
  measures that span and fails if a run is too slow to prove that the lock still held). No harness runs that flow for
  Blabber; its dashboard loads the same page.

## Recorded, not fixed

Each item was noticed and deliberately left. "Read" means read from the code; "reproduced" means a test or run
showed it.

- Fix 3: the server neither ends the sessions of old `chronicle_session` cookies nor expires those cookies (ruling 3). A
  browser keeps such a cookie until its own lifetime ends, `Max-Age` 34560000 s (400 days, `PersistentCookie.maxAgeSeconds`)
  after the server last set or renewed it, and sends it, unread, with every request; its session row stays valid until it
  is logged out or invalidated (a disabled user, a changed password hash), since sessions created since migration 020 have
  no server deadline (`expires` null) and older ones keep theirs. Read.
- Fix 3: the CLI's check of a sign-in's `Set-Cookie` is a check of the server's answer, not a browser's cookie store: it does
  not model expiry (`Max-Age`, `Expires`) nor, for `chronicle_session`, the path's scope. As on `main` before this fix. Read.
- Fix 3: a failed sign-in's diagnostic is redacted for the password only; a server that echoed a cookie value in an error
  body would have it printed. As on `main` before this fix. Read.
- Manure answers some account 503s without `Retry-After` (those raised outside the shared dispatcher); Haystack and
  Chronicle add it, since stage 5 through one function (`AccountReplies.unavailableRetryAfter`). Read. Fixed for the sign-in route by fix 1, part C
  (every `503` of `POST /api/account/v1/login` carries `Retry-After: 5`); the account read and the indexing routes still
  answer without (pinned by the characterisation).
- Manure answers `GET /api/account/v1/policy` with imperative accounts off and no session with 401 instead of 404.
  Read.
- In Manure and Chronicle, an answer for a failure code outside the account set can carry a status that disagrees
  with the code in its body (the body code is sanitised to `unavailable`, the status is not). Read.
- Haystack's key-file store check is literal, Manure's is on the normalised path: a path that enters the store
  through `..` (for example `/etc/../nix/store/x`) passes Haystack's check; `/nix/store` itself passes it too.
  Reproduced in the shared suite (`KeyFilePolicy`).
- Haystack's id rule allows NUL in a declared administrator id; the shared imperative-account tables cannot store
  NUL in their provenance columns, which Manure's rule respects. Noticed, not reproduced.
- Haystack's `RequestHeaders` (its own type, kept as it was) prints Authorization and Cookie values in its
  generated string form; the shared `PresentedHeaders` now redacts them. Read.
- Configured versus issued tokens: Haystack takes the configured token first; Manure refuses a secret that matches
  both. Reachable only if an operator declares the digest of an issued secret. Read.
- Haystack accepts `Sec-Fetch-Site: same-origin` without `Origin` as the same-origin proof of a cookie write;
  Manure and Chronicle demand `Origin`. Pinned by tests in both directions. Read.
- The same refusal answers with different statuses across the services (see above). Pinned. Read.
- Cookie values: Haystack trims them, Manure deliberately does not. Read.
- Declared-user rules differ beyond the documented id rule: Haystack refuses logins with surrounding spaces and
  token ids with whitespace or `:`, Manure accepts both; no reason found. Read.
- Haystack applies its per-principal rate limit to account routes, Manure a per-user mutation throttle, Chronicle
  none. Read.
- Manure's bounded digest reader accepts a relative path (it resolves it against the working directory first). Read.
  Haystack, which accepted one before, does so with the same reader since fix 2 (pinned in `TokensTest`).
- For stage 4: the shared declared-user loader checks users one at a time, Manure validates all users before reading
  any file; Manure raises `bad-envelope` for an empty hash-file path where the shared loader reports an unreadable
  file; Manure reads password hashes again in every account transaction while the shared loader keeps a snapshot.
  Each needs a decision or a parameter in stage 4. Read.
- The plan's statement that the imperative-settings requirements of Haystack and Manure are the same is wrong on
  the key-file check (above). Read.
- Haystack decides transport (Host, Origin, cookie selection) with the configuration its HTTP layer reads and account
  questions with the configuration its account service reads; in production both read the same reference, so a reload
  between two reads of one request can split them. Stage 2 keeps both reads where they were. Read.
- The account plane's body timeout (30 s) and the probe for a body on an indexing GET are real-time limits; unchanged.
  Read.
- The shared test sources keep their in-memory account rows private to one file, so the new in-memory store has its
  own copy of those rows (test code only). Read.
- The module's older PostgreSQL suites skip their cases when the owned database is not configured and
  `ACCOUNT_REQUIRE_POSTGRES` is unset; both runners set it, so no case is skipped there. The suites added in stage 2 fail
  instead. Read.
- The shared type `AccountCredential` is a plain case class whose generated `toString` prints the stored digest of its
  session or token secret. It exists on `main` in that form and is not known to be logged anywhere. Read from the code,
  not reproduced.
- A `429` that a `LoginAdmission.Guarded` guard raises carries no `Retry-After` (the plane's login path is not a
  dispatched route); Blabber's contract requires it on every `429`. For fix 1. Read. Fixed by fix 1, part A: the plane
  writes `Retry-After` on its own `429`, and `LoginAdmission` is gone.
- Fix 1: successful sign-ins are not limited per client: an attempt that ends signed in gives its slot back (before
  this fix, the shared window counted them when imperative accounts were on). Read.
- Fix 1, part B: in Chronicle a configured account's sign-in leaves an earlier session of the same browser valid until it
  expires or is signed out, on both routes and in both modes (the new session is added beside it); an in-service account's
  sign-in ends it. As on `main` before fix 1; pinned in `AccountHttpCharacterisationTest`. Reproduced.
- Fix 1: the admission is required by the service-level sign-in entries only (in Chronicle `accountLogin`, `legacyLogin`,
  `dispatchedLogin`; in the shared module `ImperativeAccountApi.login`, `DeclarativeAccountService.login`). Beneath them the
  account core's `login` (`ImperativeAccounts`) and the store's `loginReplacing` take none, and both are public: Chronicle's
  `Auth.imperative(access).run` and `Auth.indexing(plane).run` hand a transaction's core to their caller, so code holding one
  can verify a password without an admission or the gate. No route does. A follow-up could pass the admission down to the
  core and the store as a witness. Read.
- Fix 1: configured (declared) accounts have no limit per account: a guesser with many clients is bounded only by the
  per-client window and the credential gate. Imperative accounts keep their persistent per-account lock. Read.
- Fix 1: the credential gate is held across the whole sign-in transaction, its wait for a database connection included,
  in both modes (with imperative accounts on it was so before). The wait is bounded per transaction by the request
  admission's queue (`queueTimeoutMs`; beyond `maxConnections + maxQueued` the admission refuses at once) and the pool's
  acquisition budget (`connectTimeoutMs` rounded up to whole seconds), the statements by `statementTimeoutMs`,
  `lockTimeoutMs` and `socketTimeoutMs`; the Nix modules' defaults (`nix/lib/jdbc-limits-options.nix`) are 5000, 5000,
  30000, 5000 and 40000 ms. With a slow database or an exhausted pool, sign-ins hold the gate's two places up to about
  ten seconds before their transaction starts, sixteen wait, and the rest answer `503`. Read.
- Fix 1: password derivations caused by a caller with a session run outside the gate: a password change
  (`POST /profile/password`), replacing the second factor's secret (`POST /profile/totp`), setting the administrator
  flag (`POST /admin/users/{username}/admin`) and issuing a reset (`POST /admin/users/{username}/reset`). Not decided.
  Read.
- Fix 1: a window is identified by its start instant, so a slot is given back to another window of the same client if,
  and only if, the clock returns to exactly that instant after the first window was purged; the effect is one more
  attempt for that client. A new identity for windows would touch every per-address window of the limiter for a case
  that needs the server's clock to repeat an instant: declined. Read.
- Fix 1: the sign-in window's table holds 16,384 client buckets; when it is full, a new client is refused for up to a
  minute. Filling it takes that many distinct IPv4 addresses or IPv6 /64 networks within a minute; saturating the gate
  takes far fewer. Read.
- `ServiceCallers` repeats the actor pattern of `AccountJson.requireActor` (with typed refusals instead of its
  `AccountFailure` codes); the service's `authenticate` and `identified` repeat the configured, issued and browser
  branching, kept apart so that the account plane's resolution does exactly what it did. Read.
- A failed configuration reload writes no log line: `Main`'s reload loop publishes the result into its reference and
  logs nothing (`haystack/server/src/main/scala/haystack/Main.scala:82`), and `AccountService.reloaded` passes a
  publisher that does nothing (`haystack/server/src/main/scala/haystack/auth/AccountService.scala:45`). An operator
  learns of a failed reload only from the `503`s. Read.
- Blabber's tests have the FIFO helper Haystack's was copied from (`blabber/server/src/test/scala/blabber/support/Fifo.scala`,
  used by `ConfigSuite` and `auth/AuthSuite`), with the two weaknesses Haystack's had before its review: no hard bound
  on the race, the joins or the cleanup; and a writer whose failure is not observed, with a cleanup that opens the
  reading end blocking and so relies on that writer still being there (Haystack's copy, which wrote a digest after its
  open, could hang there when a reader opened and closed at once and the write failed with a broken pipe; Blabber's
  writes nothing). Its decision also relies on the writer thread recording its open before the load's end is seen, so a
  load that opens and closes at once can pass. It can take the simpler form of Haystack's (no writer: a load that ends
  did not block on the FIFO; a hard bound; release by an open for reading and writing). Not changed here. Read.
- `PostgresServiceCallersSuite` creates the test table `consumer_declared_ids` in the owned database and empties it; it
  does not drop it. Read.
- A refused bearer-secret password is verified as a fresh random secret: it would verify against a stored hash with
  probability 2^-256. The wrong-password path still rolls back its read-only transaction, as before; no written work is
  rolled back on either path. Read.
- Sessions revoked in bulk are told by account, not by id. Read.
- `HttpAccountReadsTest` re-registers PostgreSQL's JDBC driver behind its recorder in the JVM-wide `DriverManager` for
  the test; Haystack's suites run in sbt's JVM, one at a time. `PostgresDeclaredRefusalSuite` waits for PostgreSQL's
  200 ms `lock_timeout` only when the owner's lock is attempted, which the code under test must not do. Read.
- With `Observed`, a mutation and its delivery are one uncancelable region, including the wait for a connection: a
  cancelled request still waits for its connection and completes its mutation. Unobserved (Haystack) is unchanged.
  Read.
- With `Refused`, replacing the earlier session after a sign-in is a second transaction: a request cancelled between
  them keeps the earlier session (its browser never received the new cookie either). Read.
- With `Refused`, a sign-up refused for a bearer-secret password keeps its per-address successful-sign-up slot: the
  dispatcher keeps the slot inside the transaction that is then rolled back. Read.
- `ConnectionTransactions.jdbc` names `JdbcTransactionEngine`'s failure code `database-close-failed` as a literal of its
  own. `ConfiguredTokens.sameFor` compares a per-check owner by token ids and digest files, not file contents. A failure
  to read the imperative accounts a master-switch change affects is logged, and those accounts are not told. Read.
- The `assert(a == b, message)` form of item 11 no longer prints a diff for any mismatch, secret or not. Read.
- Stage 5: no clock seam in Chronicle's account plane. `AccountPlane.resource` builds its `AttemptLimiter` on
  `Clock.systemUTC()` and `Auth.accountCore` passes `Clock.systemUTC()` to the imperative core; neither takes a constructor
  parameter or configuration value for it, and the graph's bound `java.time.Clock` does not reach them. The characterisation
  therefore pins the `429`'s `Retry-After` between bounds derived from instants read around the requests, not as one value at
  a known instant, and computes its TOTP codes from the real clock, as `AccountHttpTest` does. Read; observed. Fixed by fix 1, part B:
  `Auth` takes the wiring's clock and gives it to the core and to `AccountPlane.resource`; the case pins `Retry-After` exactly.
- Stage 5: `AccountReplies.write` writes a reply's events one `IO` each. For `AccountPlane` (Haystack, Blabber) and Manure a
  cancellation can fall between two events of one reply (a reply carries at most two: a lock beside a refused proof or a refused recovery);
  Chronicle runs the writer uncancelable. Read.
- Stage 5: Chronicle's account `503`s carry `Retry-After: 5` from two constants of equal value,
  `Http.unavailableRetryAfterSeconds` (database unavailable, `handleAccount`) and
  `ImperativeAccountApi.UnavailableRetryAfterSeconds` (the dispatcher and the rule outside it). Read.
- Stage 5: Chronicle's account `401`s carry no `WWW-Authenticate`; the `401`s of its other routes do. Pinned by the
  characterisation.
- Fix 1, part C, the layering of the declared sign-in, as it is (declined as a code change): `Accounts.login(attempt,
  …)` is the store-level declared sign-in; it requires an admission, which it consumes first, and is not gated.
  `AccountPlane.declaredLogin` is the gated entry and the only one the HTTP layer uses. `Accounts.imperativeLogin` hands
  the private fallback to the dispatcher that the plane owns. A new caller goes through the plane; the full-gate case
  pins the HTTP path. A transaction adapter that retried its callback could verify twice under one admission; that is
  not a case, because the plane's adapter runs the callback once. Read.
- Fix 1, part C: a local caller chooses its client. A process that can connect to the backend port from an address in
  `trusted_proxies` (with the defaults, any local process, since loopback is trusted) is believed about
  `X-Forwarded-For`. Before this part such a caller shared the proxy's one sign-in bucket, and could exhaust it for
  everybody. Now it can name any client, so the per-client limit does not bind it, and only the credential gate and an
  in-service imperative account's lock bound its guessing (a declared account has no lock); it can also fill another client's window by naming it. The contract's
  rule stands (§5.8): the backend port must not be reachable by untrusted local users. Neither shipped module enforces
  that on a host with untrusted local users. Read.
- Fix 1, part C: the NixOS option `loginRatePerMinPerIp` (`lib.types.ints.positive`) accepts a count above
  2,147,483,647, which the server's configuration check then refuses at start (`login_rate_per_min_per_ip` is an `Int`).
  As before this part. Read.
- Q246: password correctness changes neither the number of derivations nor the number of writes of a locked sign-in;
  what remains is that an account's existence and its lock can show in the cost of a write when a code is sent (an
  unknown name writes nothing), as for an unlocked account. Not measured. Read.
- Q246 (K18): audit delivery is not isolated from refusals. The failure that starts or renews the code lock carries its
  `account.locked` record, written before the reply (`AccountReplies.write`), as every lock's start is; a slow or failing
  audit sink therefore shows on that one reply, which during a password lock only an attempt with exactly one right
  factor can cause, and so can tell that a guessed password was right. With a working sink the difference is one log line
  per started lock. A possible follow-up; it would change the audit-before-reply rule of every account endpoint. Read.
- Q246 (K19): a locked attempt that carries a code makes the server write a row; before Q246 an attempt during a lock
  wrote nothing (an unlocked wrong password wrote then and writes now). The per-client window and the credential gate
  bound it. Read.
- Q246 (K14): when the account row's write fails, every code-carrying sign-in of a locked account answers `503
  unavailable` with `Retry-After` and leaves nothing, where an unknown name answers `401`: under such a fault a locked
  account differs from an unknown name, as an unlocked account's wrong password already does. Reproduced
  (Chronicle's `LoginAttemptsHttpTest`).
- Q246 (K15; the owner accepted it, Q249: "Keep it as built"): a caller who holds a valid code and not the password
  moves the sign-in code counter during a password lock (five such attempts start the 15-minute code lock), also on a
  pending account; and a person's own mistyped passwords with valid codes during a lock add to that counter, which a
  successful sign-in does not clear. Reproduced (contract case 18).
- Q246: a person without the authenticator still waits out a password lock (or asks an administrator for a reset); during
  a password lock a locked code counter or an unopenable secret is answered as a wrong password. Read.
- Q246: recovery's lock is hidden from the person; anonymous recovery cannot end it. It ends by time (15 minutes doubling
  to 24 hours), by an administrator's reset, or by the signed-in replacement of the authenticator
  (`ImperativeAccounts.replaceTotp`, which clears the code and recovery counters). Read.
- Q246: sign-up's `409 username-unavailable` still tells that a name exists where sign-up is on; an unlocked wrong password
  still costs a write of its counter that an unknown name does not. Read.
- Q246: the Haystack and Chronicle command-line clients send no code with a password (both send `{login,password}`
  only), and Chronicle's legacy `POST /api/login` cannot carry one, so none of them can open a locked account; a locked account's refusal is now their ordinary `unauthorized` (Haystack:
  "authentication required"; Chronicle: the server's `unauthorized`), where before Haystack printed "server rate limit
  reached" and Chronicle refused the `429` as outside its fault protocol. Read.
- Q246: an unknown well-formed artifact id takes an unlock key before the artifact is looked up (the note's look-up-first
  was not built, K11). Read.
- Q246: the unlock keys share the `Throttle` table of `rate_map_max_entries` (4096) with the mutation and navigation keys;
  while it is full every new key is refused until a window expires, so a client can still be refused unlocking because
  others filled the table (K17). Read.
- Q246 (W17): when a host disposes the signed-out mount while it is still in the document, the sign-in card's inputs and
  a password held for the second step are not scrubbed (`dispose` aborts the policy read only). That is the mount's
  behaviour before Q246 as well, and the new code field shares it. A possible follow-up to the page's lifecycle. Read.
- Q246: the fake server of the page's suites models the answers the page can see, not the counters, replay or sessions
  of the real server; step g2 is the one place where the page meets real servers' locks. Read.
- Fix 1, part C: §5.8 of Manure's contract still calls the backend a plain-HTTP `ThreadingHTTPServer` (the retired Python
  server); not changed. Read.
