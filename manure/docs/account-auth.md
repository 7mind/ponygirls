# Browser accounts and API credentials

This is the normative Manure browser-account protocol, independently versioned
from `manure.api` 1.0.0. It supersedes historical token-login, stateless dashboard
cookies and 24-hour dashboard session descriptions. It does not change artifact
visibility, ownership, content-grant expiry, password unlock, or machine API wire
formats. No deployment or credential migration is authorized by this document.

## Configuration and persistence

Each configured user retains its exact `id`, `type`, `displayName` and configured
`tokens: [{id,hashFile}]`. `enabled` defaults to true when absent. Human users may
add the paired optional fields `login` and `passwordHashFile`; agents cannot.
Logins are unique, nonempty, at most 128 characters and contain no control
characters. `tokens` may be empty or absent for a password-only human. Token-only
humans and agents continue to authenticate using their existing bearer tokens.
All users must have at least one configured token or the paired human password
credentials. Unknown user fields, duplicate identities/logins/token IDs within
an owner, and unpaired password fields are invalid configuration.

`passwordHashFile` references a bounded UTF-8 secret file, optionally ending in
one LF, containing `pbkdf2-sha256$600000$<base64-salt>$<base64-derived-key>` as
implemented by `ponygirls.auth.Password` (higher supported iteration counts are
accepted). It is not a token SHA-256 file. Plaintext passwords, API tokens and
browser secrets must not appear in configuration, logs or Nix store paths.
`check-config` checks the typed shape without opening referenced secret files;
service acquisition validates them. Missing/malformed password files fail closed
as unavailable rather than being reported as invalid credentials.

Browser sessions and issued API tokens use the common account tables and its
schema-version/state fencing in the application's existing PostgreSQL database.
The root lease, existing JDBC admission and caller-owned transactions remain the
owners of all account effects; authentication does not allocate another pool or
open nested transactions. Manure maps only internal account-store owner keys to
bounded namespaced digests: public user IDs, configured token IDs, audit
attribution and grant credential references remain byte-exact, including existing
wide/NUL-containing user IDs. Duplicate mapped keys fail closed.

Each successful password login generates a fresh independent server session.
Sessions have no server idle or absolute deadline and survive process restart.
Removal/disable/password-hash replacement invalidates browser sessions durably.
Removal/disable also revokes issued API tokens; re-enabling the user must not
resurrect those credentials. Password replacement alone does not revoke API
tokens. Current declarative eligibility governs every authorization check.

A browser session never authenticates as a bearer token. Neither configured nor
issued API tokens authenticate as browser cookies. API tokens retain full
existing Manure management authority (`["api"]`); no new role/scoped authority is
introduced. Configured token metadata is displayed but immutable through HTTP.
Issued tokens belong to their issuing human and can be revoked only by that
owner's current browser session. There may be at most 100 active issued tokens
per owner; retained revoked metadata is bounded by the common account policy.

## Imperative accounts (self-signup and admin enrollment)

Accounts created at runtime ("imperative" accounts) are off by default. With the
`accounts` block absent, or present with `"enabled": false`, no new endpoint is
reachable, `/login` is handled exactly as above, and the only difference from a
deployment without this feature is three empty tables (`ponygirls_imperative_*`),
created at startup and by `migrate`. The protocol of the added endpoints is the
shared one in `shared/service-auth/README.md` ("Imperative accounts"); Manure adds
no endpoint or shape of its own.

Configuration (top-level keys snake_case, per-user keys camelCase, closed key
sets at every level; an unknown key is a configuration fault):

```json
"users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "...", "admin": true}],
"accounts": {"enabled": true, "key_file": "/run/credentials/manure.service/accounts-key",
             "signup": {"enabled": true, "require_approval": true, "max_users": 100},
             "enrollment": {"enabled": false, "ttl_s": 86400},
             "issuer": "Manure (artifacts.example.net)", "reserved_usernames": []}
```

- `accounts.enabled` is required whenever `accounts` is present and is the master
  switch. It is never derived from `signup.enabled` or `enrollment.enabled`;
  either of those set while the master is off is a configuration fault.
- With the master on: `key_file` is required, absolute and outside `/nix/store`;
  at least one enabled declarative user has `admin: true`. `signup`,
  `enrollment` and their members default to off, `require_approval` true,
  `max_users` 100 (1–1000), `ttl_s` 86400 (300–604800); `issuer` defaults to
  `Manure (<api_origin host>)` and must be 1–64 characters without `:` or
  control characters; `reserved_usernames` must satisfy the username policy.
- `admin: true` requires a human user with `login`/`passwordHashFile` whose id
  contains no NUL character (admin ids are recorded as approver/issuer in text
  columns). `admin` defaults to false. Imperative account administration
  remains unavailable with the master off, even for a declarative admin.
- `check-config` stays parse-only and does not open `key_file`. Service
  acquisition (`serve`, `migrate`) reads it as the base64url encoding of 32 bytes;
  an unreadable or malformed key fails startup with code `config`.

Switch semantics. `signup.enabled` governs self-registration, `enrollment.enabled`
invitations. Credential resets, recovery, profile and user management exist
whenever the master is on (turning both creation flags off leaves existing
accounts, sessions and tokens working). **Turning the master off suspends every
imperative account without revoking anything:** their names are unknown to
`/login`, their browser sessions and issued API tokens are refused but kept, and
they work again when the master returns. To destroy credentials, an admin disables
the accounts first. Rolling back to a binary without this feature is different: its
reconciliation deletes imperative sessions and irreversibly revokes their tokens.

Identity and directory. An imperative user id is its lower-case username
(`^[a-z][a-z0-9_-]{2,31}$`), also its login. Every authentication (bearer,
browser, liveness and content-grant checks) uses the merged directory: the
configured users, reconciled as before (a lock-free read when unchanged), plus
the active imperative users (one further read of the imperative table, no lock).
Imperative accounts are never reconciled; their sessions and tokens use the same
digest-mapped owner keys as configured users. A name can never be registered
when it is declared (id or login, ASCII case-insensitively), reserved, an existing
imperative account, or a retained identity: any user id that ever had a
reconciled account row (including removed users), that is the
`created_by_user` of an artifact, or that is the author of an edit of an
artifact's values. An active or disabled imperative account whose
id equals a declared id or login fails startup with `config`, with the master on
or off; choose another declarative id or login. Imperative users get the rights
of a regular human user: they read internal artifacts, upload, and can delete any
artifact.

Login and limits. A declared login takes the existing path. Any other login is
decided by the imperative core (optional TOTP step `401 totp-required`, `403
pending-approval` for a correct password of an unapproved applicant, persistent
per-account failure counters that are committed before the rejection is
answered). While an account's password lock holds, its sign-in answers as an
unknown login does (`401 unauthorized`, no `Retry-After`) unless it carries the
right password and an accepted TOTP code, which signs in (a pending account gets
`403 pending-approval`, its password counter cleared and the step used, and no
session); an attempt with a code
writes the account's row once whatever its factors, and a failing write answers
`503 unavailable` with `Retry-After` whatever its factors; a locked recovery
answers as for an unknown name (the shared module's README, "The lock's
answer"). `/login` passes the shared per-client window of sign-in attempts in
both modes: `login_rate_per_min_per_ip` attempts a minute per client (default 10)
that do not end signed in; an attempt that ends signed in gives its slot back. The
window is consulted after the request's Host, Origin, query, `Authorization` and
cookie checks and before its body is read, so every request that reaches it and
does not end signed in counts, one whose body is not JSON, has another media type,
is too large or lacks a field included. A refused attempt answers `429
rate-limited` with `Retry-After` (whole seconds until the window admits again, at
least 1); it reads no body, opens no database transaction, verifies nothing and
writes no event. The password check of either mode runs in the shared PBKDF2 gate
(two running, sixteen waiting), with the body read before it; a full gate answers
`503 unavailable` with `Retry-After: 5`, and that attempt keeps its slot. Every
`503` of `/login` carries `Retry-After`. The other unauthenticated endpoints use
only the shared limits. The client address is the socket peer, or the right-most
element of the last `X-Forwarded-For` field when the peer is in `trusted_proxies`
and that element is an IP literal; the edge must set it (CONTRACT §5.8), or all
its clients share one bucket. The shared windows count an IPv6 address by its
/64. The count is read when the server starts; Manure has no configuration
reload. The added endpoints accept only the
browser session cookie (an `Authorization` header is `400 invalid`), exist only
in the management context and never on content hosts or `/view/<id>/` mounts.

Security events are written to standard output after commit, one line each:
`MANURE_ACCOUNT_EVENT {"event":...,"actor":...,"target":...,"outcome":...,"clientAddress":...,"provider":...,"declared":...}`
with exactly these optional fields (`provider`, the configured name of an
identity provider, on the events of provider sign-in alone; `declared`, the id
of a declared user, on `account.sso.superseded` alone); never a secret,
e-mail address, code or request body. `clientAddress` is personal data in logs.

Operations. Back up the key file separately from the database. Database dumps
contain password hashes, e-mail addresses (also of pending applicants) and the
encrypted TOTP secrets; a dump together with the key file allows recovering every
imperative account. Losing the key makes TOTP `unavailable` for existing accounts
(recovery and mandatory-TOTP login stop working) until an admin issues a reset;
password login without mandatory TOTP keeps working. Key rotation is not provided.

**Self-signup and path-mode hosting.** In `path` content mode artifacts are served from the dashboard origin. Script in an uploaded artifact runs with the viewer's browser session and can call the account API as that viewer. For an administrator this includes approving or rejecting applicants, issuing invitations, enabling or disabling users and reading the user list; it does not include changing an admin flag or issuing a credential reset, which require the administrator's current password, nor changing the viewer's own password or TOTP secret. Enabling self-signup in path mode is permitted. Approving an applicant then means trusting every artifact that user uploads. Keep `signup.requireApproval` enabled, approve only trusted people, and prefer `subdomain` content mode whenever uploaders are not fully trusted. With provider sign-in on, such a script can also start and complete a sign-in for a signed-out viewer whose session at the provider needs no interaction, and it then acts with that person's session; a deployment that serves content it does not fully trust should use `subdomain` content mode, or not switch provider sign-in on for this service.

Per-account [indexing preferences](../../docs/indexing-preferences.md) share that
path-mode boundary. An artifact script can change the viewer’s own indexing
choice when policy allows it, and can read indexing settings of other accounts
if the viewer is an administrator. Forcing or clearing an administrator override
additionally requires the acting administrator’s current password.

## Provider sign-in

Sign-in with an external identity provider (OpenID Connect, GitHub) is part of
imperative accounts and is off by default: with no `sso` block inside `accounts`
`start` and `callback` below are `404` and a configuration is read as before. The
protocol, the providers' settings, the rules and the limits are the shared ones
in `shared/service-auth/README.md` ("Provider sign-in"); what is Manure's own is
the spelling of the block, its boundary and its cookies.

```json
"users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "...", "admin": true,
           "identities": [{"provider": "github", "subject": "1234567"}]}],
"accounts": {"enabled": true, "key_file": "...",
  "sso": {"origin": "https://artifacts.example.org", "session_days": 7, "otherwise": "deny", "password_form": "shown",
    "providers": [
      {"name": "issuer", "kind": "oidc", "enabled": true, "label": "Example",
       "settings": {"issuer": "https://issuer.example.org", "clientId": "manure",
                    "clientSecretFile": "/run/credentials/manure.service/sso-issuer-client-secret"}},
      {"name": "github", "kind": "github", "label": "GitHub",
       "settings": {"clientId": "0123456789abcdef0123", "clientSecretFile": "/run/credentials/manure.service/sso-github-client-secret",
                    "organisations": [{"login": "acme", "id": 1234567}]}}],
    "rules": [
      {"name": "staff", "provider": "issuer", "asserted": {"groups": ["staff"]}, "outcome": "admit"},
      {"name": "acme", "provider": "github", "asserted": {"organisation": "acme"}, "outcome": "review"}]}}
```

- The block's own members are snake_case and form closed key sets, as the rest
  of `accounts`: `origin`, `session_days` (1–90, default 7), `otherwise`
  (`admit`, `review`, `deny`; default `deny`), `password_form` (`shown`,
  `folded`; default `shown`), `providers` (at most 8, in the order of the
  buttons) and `rules` (at most 64, in the order of judgement). A provider has
  `name` and `kind`, and optionally `enabled` (default true), `label` (default:
  its name) and `settings`. A rule has `name`, `provider`, `outcome` and exactly
  one of `asserted` (an attribute to one value or a list of values), `identity`
  (`{subject}`, with `scope` for a provider that has no one scope) and
  `everyone: true`.
- What is inside a provider's `settings` belongs to its kind and is spelled as
  the shared README has it (camelCase), on every service.
- `identities` is a per-user key (camelCase, as the other per-user keys): the
  provider identities that sign a declared human user in, at most 8, each
  `{provider, subject}` with `scope` for a provider that has no one scope.
- `origin` is the origin at which sign-in starts and returns, and the base of
  every redirect address. It must be `api_origin` or one of
  `allowed_api_origins`, in exactly the configured text, and canonical
  (lower-case host, no default port, no path, no trailing slash). Absent:
  `api_origin`, which must then be canonical itself.
- The redirect address to register with a provider is
  `<origin>/api/account/v1/sso/<name>/callback`. `GET /admin/sign-in` shows it
  for every provider.

**What `check-config` judges.** `check-config` reads the configuration and
opens no file it names; it has no registry of provider kinds either. It refuses
an unknown member of the block, of a provider, of a rule or of an identity and a
member of another shape (`bad-envelope`, as for any member), and what needs
neither a file nor a kind: a value out of its range (`session_days`,
`otherwise`, `password_form`), a malformed or repeated provider or rule name, a
label that is not 1 to 32 printable characters, more than 8 providers or 64
rules, a rule that names a provider the block does not have or that has not
exactly one of its three subjects, an identity of a user that names such a
provider, and an identity given twice. These faults name the member as this
configuration spells it and never a value, for example
`manure failure stage=config code=bad-envelope … message="accounts.sso.session_days: out of range"`;
a user is named by its place in the list (`users[1].identities[0].provider`),
not by its id.

It does not judge what needs a file or the kinds: a kind this build does not
have, settings that their kind refuses, an attribute or a value a provider
cannot assert, a `scope` given or missing against the provider's own, an
`origin` that is not one of the service's, the block with `accounts.enabled`
false, an identity of a user that is not a human with `login` and
`passwordHashFile`, and a secret or trust file that is absent, malformed or at
a path inside the Nix store. Each of these refuses the start (`serve`,
`migrate`) with the same kind of line at `stage=wiring`. The files of a
provider's secret and of its trust anchors are read once, at the start, through
the reader that reads the key file, and only at absolute run-time paths whose
normalised form is outside `/nix/store`; a client's assertion file is read at
each sign-in. A provider that is switched off is checked and read like the
others. Manure has no configuration reload: a rotated client secret takes
effect at the next start.

**Routes.** All three exist only in the management context, never on a content
host or a `/view/<id>/` mount.

| Method and path | Request | Answer |
|---|---|---|
| POST `/api/account/v1/sso/{provider}/start` | `{returnTo}`; the boundary of an account `POST`; no session | `200 {location}` and the flow cookie |
| GET `/api/account/v1/sso/{provider}/callback` | the provider's query (`code` and `state`, or `error` and `state`; optionally `iss`); the flow cookie | `303` to `returnTo` with `#account-sso=<outcome>`; on `ok` the session cookie |
| GET `/api/account/v1/admin/sign-in` | an administrator's session | the configured origin, providers with their redirect addresses, and rules; no secret and no path of one |

`start` is accepted at the sign-in origin alone: the request's `Origin` must be
that origin, also where the service has several management origins, and a start
from another of them is `403 forbidden` before it is counted in any window. It
is `404 not-found` for a provider that is not configured or is switched off,
before its body is read.

`callback` is a navigation that the provider's site starts, so it has a
boundary of its own, which is the one exception to the rules of "HTTP boundary"
below: it carries a query, and it needs neither an `Origin`, nor a proof of the
same origin, nor `X-Account-Request`, nor a session. What stands in their place
is the `state` of the query, which must equal the one sealed in the flow cookie
that only a browser that made `start` at this origin holds. In this order: one
`Host` of the service under the transport rules of every route; at most one
`Sec-Fetch-Site`; an `Origin`, if present, equal to the request's own origin
(`403`); `404` unless the provider is configured and switched on and the request
arrived at the sign-in origin; no `Authorization`; no body; at most one session
cookie and one flow cookie of each name; a query of at most 8192 bytes with
each of `code`, `state`, `error` and `iss` at most once (`400 invalid`). A
request that passes is always answered `303`, whatever came of the sign-in; the
outcome's word is in the fragment (`ok`, `pending`, `refused`, `cancelled`,
`failed`, `rate-limited`, `unavailable`). A request that the boundary refuses
is answered as the plane answers a refusal and leaves the flow cookie as it is.
Every answer of the route, a refusal included, carries
`Cache-Control: no-store` and `Referrer-Policy: no-referrer`: its address holds
the code.

The flow cookie is the session cookie's name of the request's security class
with `-sso` (`__Host-manure-sso`, `manure-http-sso`, `manure-dev-sso`):
host-only, `HttpOnly`, `SameSite=Lax`, `Path=/`, `Max-Age=600`, `Secure`
exactly when the session cookie is. `start` sets it and the `303` of a callback
clears it. A session made by a provider sign-in ends `session_days` after it was
made; its cookie is the ordinary session cookie.

An account that a provider sign-in made is an imperative account: its id is a
username derived from what the provider reported, it counts against
`signup.max_users`, and its sessions and issued tokens are stored under the same
digest-mapped owner keys as every other account's. It has no password and no
second factor of its own. The `account.sso.*` events are written as the other
security events are.

An identity under `identities` of a declared user signs in that user and
nothing else. What it signed in to before it was assigned (an application, an
account), and an account that no identity signs in to, is ended as the shared
module's README says ("The accounts that nobody can sign in to"), with one
difference: in Manure an application is deleted and an account never is. An
account is disabled and loses the administrator flag, its sessions and its
tokens; it stays in the users list, superseded, without the offer to delete it
(its deletion is `403 forbidden`), and its name is given to nobody else. Manure
cannot tell that nothing is kept under an account's id: beyond what it can ask
(the creator of an artifact, the author of an edit of an artifact's values),
the rows of the grants that the account's sessions and tokens made keep the id
until they are swept, and the shared retrieval index keeps the creator and the
owner keys of a deleted artifact for the life of the store.
The sessions and the tokens are ended under the owner keys they are kept under
and stay ended when the account is enabled again; a content grant that one of
them made is refused from then on and leaves with the sweep of the grants.
Manure does this at every start of `serve`, after the declared directory is
installed and before it listens, and with every users list, sign-in of an
assigned identity and approval. A start writes one line for each account it
changed, before `MANURE_READY`:
`MANURE_ACCOUNT_EVENT {"event":"account.sso.superseded","target":...,"outcome":...,"clientAddress":"installation","provider":...,"declared":...}`
with the `outcome` `deleted` (an application), `disabled` or `admin-revoked` (a
disabled account lost the administrator flag), and without `provider` and
`declared` for an account that no identity signs in to. A deleted application
leaves no other record.
The first start of a build that does this is the repair of a store on which the
builds before left such accounts. A failure of it fails the start at
`stage=auth`, as a failure to install the declared directory does: what the
units of work before the failure changed has its lines, and the next start does
the rest. With `accounts.enabled` false nothing is ended.

With `accounts.enabled` true and no `sso` block, `GET /admin/sign-in` answers an
administrator with empty lists; `start` and `callback` are `404`.

## HTTP boundary

Only the validated management/API context exposes `/api/account/v1`. These routes
never dispatch through artifact content hosts or `/view/<id>/` mounts. Every
account route but the callback of provider sign-in (above) rejects query
strings; every route rejects duplicate JSON keys/credentials/headers,
invalid UTF-8 and ambiguous bearer-plus-cookie credentials. JSON bodies are
limited to 16 KiB (or the smaller configured request limit), depth 8, and strict
endpoint fields. Mutations/login require exact matched API Origin; GET accepts
an absent Origin but rejects a mismatched one. Host, port, trusted-proxy and TLS
checks remain mandatory. No CORS access is enabled.

All responses carry `Cache-Control: no-store`. Errors have
`{"error":{"code":"...","message":"..."}}`, never a Baboon envelope or
submitted/provider/SQL details. Invalid input is 400, unauthenticated 401,
forbidden 403, unknown token 404, stale settings actor 409, oversized body 413,
rate-limited 429, and unavailable server/configuration state 503.

| Method and path | Body | Success |
|---|---|---|
| POST `/api/account/v1/login` | `{login,password}` | `{user}` and session cookie |
| GET `/api/account/v1` | none | `{user,tokens,scopes:["api"]}` |
| POST `/api/account/v1/tokens` | `{name,scopes:["api"]}` | `{token,secret}` |
| POST `/api/account/v1/tokens/{id}/revoke` | `{}` | `{ok:true}` |
| POST `/api/account/v1/logout` | `{}` | `{ok:true}` and cleared session cookie |

`user` is `{id,login,displayName,actor}`. `actor` is a public opaque owner binding,
not a credential. A settings client sends exactly one `X-Account-Actor` header
from the displayed user on issue/revoke/account-logout. The server compares it
with the current session owner **inside the mutation's transaction**; a missing,
duplicate or mismatched binding fails without mutation. This prevents a stale
settings tab from issuing/revoking another account's tokens after another tab
changes the browser cookie. Missing/duplicate/malformed actors are invalid (400);
a well-formed different owner binding is conflict (409). Login does not require
an actor header.

Listed `token` metadata is
`{id,name,source:"configured"|"issued",createdAt:string|null,revoked,scopes:["api"]}`.
Configured tokens have null creation times and their configured ID as name.
Settings never return stored secrets/hashes. Only the issue response returns its
new `secret`, once; clients must not retain it in web storage. Revoke rejects
configured tokens as forbidden and another owner's/unknown issued token as
not-found. Invalid scopes cannot escalate authority.

Settings and mutations require a browser session, not any bearer token. Login
rejects Authorization and duplicate cookie credentials. A single old browser
cookie does not authenticate login or prevent password reauthentication. Only
after successful password verification is an identifiable prior session ended,
together with its content grants; failed login leaves a valid prior session
untouched. Public dashboard shell/assets remain accessible with a stale single
cookie so the user can sign in again; duplicate credentials, Host and TLS
restrictions remain enforced.

Session cookies are host-only, HttpOnly, SameSite=Strict, Path=/, Secure on TLS.
Names remain `__Host-manure`, `manure-http` for explicit HTTP opt-in, and
`manure-dev` for loopback development. Max-Age is 400 days and is refreshed on
authenticated use; browser eviction/retention caps are not server expiry.
Logout deletes the durable session and credential-bound one-time/content grants,
then clears the cookie; replay fails, but configured/issued bearer tokens are
not revoked. Other independent browser sessions remain valid.

Generated `Command.Login(token)` and the legacy `/api/current/login` form reject
without installing cookies. Existing generated/domain form logout routes still
invalidate a real browser session and its grants. Their existing Origin guards
remain, and they do not require the new account actor header. Bearer-domain
logout preserves bearer credentials while revoking their existing bound grants.

## Content authorization

Only actual browser sessions enable path-mode document-navigation exchange for
an internal artifact grant. Raw content routes and content commands cannot use
management cookies; subdomain content never receives host-only dashboard cookies,
and a session authorises nothing on an artifact's host. There a document
navigation without a grant is sent to the dashboard's open address
(`/?open=<id>&next=<path>`, `CONTRACT.md` §7.3.2), which hands the grant over
once a session exists. That address is a path and query of the sign-in origin
without a fragment, so it is the `returnTo` of a provider sign-in started on it
and the callback returns the browser to it; over 512 characters the return is
to `/`.
Content grants keep their existing finite expiry and artifact/password/credential
bindings. Redemption, metadata delivery and each content open revalidate the
current session/runtime/configured token using the **same caller transaction**
as artifact authorization. Logout or token revocation atomically removes the
bound grants; deleting/rotating a configured token file still fails live checks.

Dashboard assets `/account.js` and `/account.css` are allowlisted only as trusted
dashboard assets; no general filesystem/static-path access is added. The shared
framework-independent account UI uses this protocol and does not store secrets
in localStorage/sessionStorage.
