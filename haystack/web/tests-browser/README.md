# Current browser acceptance

No leg skips successfully when a required prerequisite is absent. No historical
TypeScript server is launched or imported. Fixtures seed the selected JVM/native
process using the actual generated current codecs and authenticated public API.
`wire.mjs` decodes captured binary requests and encodes controlled replies and
live frames with those codecs. Its local JSON projections are not wire data.
The shared browser codecs come from `ACCOUNT_WEB_ROOT` and `MODELS_WEB_ROOT`
(or `shared/account-web` and `shared/models-web` in a checkout).
Browser sign-in uses a synthetic username/password and paired passwordHashFile;
the API seed token is never installed as a browser cookie. The preview restart
leg retains its owned private PostgreSQL database to prove session and edited
record durability, not merely credential-file persistence. Controlled process-stub
and owned-file tests separately check failed-start stop authority, retained
shutdown guards, exclusive test-directory ownership and namespace-link refusal;
those checks are not PostgreSQL/backend acceptance.

Run from the repository root inside the pinned shell (provision the locked npm
cache first if needed; the runner's `npm ci --offline` never changes the lock):

```sh
HAYSTACK_SERVER_COMMAND='java -jar /absolute/haystack-server.jar' \
HAYSTACK_CHROMIUM=/absolute/pinned/chromium \
HAYSTACK_NGINX=/absolute/pinned/nginx \
HAYSTACK_REPORT_DIR=/absolute/fresh-report \
nix develop .#chronicle --command bash haystack/scripts/test-browser.sh
```

The server under test is the one `HAYSTACK_SERVER_COMMAND` starts: for native
acceptance, the native executable. JVM results are not native behavioral
acceptance. `haystack/scripts/test.sh browser` runs this script with the native
executable built from the tree and the pinned Chromium and nginx, after it has
built the package from the tree (`nix build .#haystack`): without
`HAYSTACK_PROXY_CONFIG_FILE` the restart leg serves the web root that the
evaluated module names, the package's, and the evaluation builds nothing.

The runner needs pinned Node/npm, PostgreSQL (including pgvector), Python 3,
Bash, timeout, curl, OpenSSL, Chromium and nginx, and Nix unless
`HAYSTACK_PROXY_CONFIG_FILE` is set. It bounds the **whole** job to 660 seconds
plus a ten-second termination grace; the legs keep their own assertion,
heartbeat, concurrency and restart deadlines. Use the parent's background
execution lane rather than extending foreground tool timeouts.

The report directory (`HAYSTACK_REPORT_DIR`, an absolute path; without it a new
directory under `haystack/web/target/`) receives the logs of the run: those of
the owned PostgreSQL (`initdb.log`, `pg-start.log`, `postgres.log`,
`admin-init.log`, `cleanup.log`), `npm-ci.log`, `build.log`, and `browser.log`
with the output of every leg, which is also printed; the restart leg works in
`artifacts/` and removes its files when it ends. A directory that exists and
is not empty is refused. The run fails when a leg fails, when a check was
skipped (`# SKIP` in `browser.log`) and when no check passed.

## Optional paired provisioning helper

`HAYSTACK_TEST_PROVISION_COMMAND=/absolute/executable` is the same fixture
protocol as `server/tests-current/fixture.mjs`:

- Provision: argv `["haystack_current_<16 lowercase hex digits>"]`.
- Stdout: exactly `{ "jdbcUrl": "jdbc:postgresql://127.0.0.1:PORT/NAME",
  "user": "runtime-role", "passwordFile": "/absolute/nonempty-file" }`.
  `localhost` and `[::1]` are also accepted. The database name must match the
  generated argument. No credentials, query options or fragments in the URL.
- Cleanup: argv `["--drop", "NAME"]`, stdout exactly `{}`. Only the registered,
  harness-generated name is cleaned, including after failed provisioning.
- Each invocation has a real ten-second deadline and 16-KiB output ceiling;
  JSON, UTF-8, descriptor and credential-file checks fail closed. A configured
  helper's failure **never** falls back to the administrator or runtime user.

The owned-cluster runner provides `HAYSTACK_OWNED_TEST_DB=1`,
`HAYSTACK_TEST_JDBC`, `HAYSTACK_TEST_DB_USER`,
`HAYSTACK_TEST_DB_PASSWORD_FILE`, `HAYSTACK_FIXTURE_WORK_DIR`,
`HAYSTACK_OWNED_PGDATA`, and `HAYSTACK_TEST_PG` for the helper's explicit admin
lane. The helper should install `vector` administratively before returning a
least-privilege runtime descriptor. `configFor` receives only that returned
runtime descriptor, not the administrator connection or password.

Without a helper, direct `CREATE DATABASE` requires
`HAYSTACK_FIXTURE_ADMIN_AUTHORIZED=1`. The runner grants this only for its own
disposable loopback cluster. Direct manual harness invocations must provide
that authorization explicitly; supplying a connection URL alone is insufficient.
The preview owns a separate disposable cluster and installs the extension as
administrator before starting a NOSUPERUSER/NOCREATEDB/NOCREATEROLE runtime.

## Actual NixOS proxy input (filtered source builds)

Set `HAYSTACK_PROXY_CONFIG_FILE=/absolute/evaluated-proxy.json` to consume JSON
from the **actual evaluated NixOS module**, with exactly this shape:

```json
{
  "backendPort": 15433,
  "publicUrl": "https://127.0.0.1:15434",
  "root": "/nix/store/ACTUAL-package-assets",
  "locations": {
    "/api/": {"proxyPass":"http://127.0.0.1:15433/api/","proxyWebsockets":true,"tryFiles":null,"extraConfig":"ACTUAL module value"}
  }
}
```

This is a shape illustration, **not** a proxy fixture or substitute policy. The
producer must export all actual locations and their selected fields. The
consumer uses declared loopback ports and origin, requires every `proxyPass` to
match that backend port, and serves `root` unchanged (nullable; no substitution
with local `web/dist`). Non-null roots must contain the actual `index.html`.
Malformed or missing configured files fail closed: no Nix/Git evaluation or
fallback runs. The exact file is copied and SHA256-bound before/after acceptance.
Only the current generated direct `Failure` codec is accepted for gateway errors.

Without this variable, the ordinary Git-checkout path evaluates the actual
module with explicit external database consumer fields (`jdbcUrl`, `user`,
`passwordFile`, `readinessUnit = null`). It is not a canned proxy template.

Filtered Nix sources need no `.git`, fake Git stub or Nix executable when the
JSON is supplied. Set `HAYSTACK_SOURCE_REVISION` to the real 40-hex source commit
identity when `.git` is absent; full source-file hashes remain the binding, not
the label alone. The native/JAR artifact remains independently SHA256-bound.

On a non-isolated host the producer must select unused declared ports. Before
launch, the harness bind-checks both backend and proxy ports and refuses occupied
listeners without sending requests. Backend health checks begin only after its
own selected child emits the exact `haystack: ready` marker; an unrelated healthy
service cannot satisfy fixture readiness. Private Nix-network fixed ports remain
valid without changing the evaluated JSON.

## Controlled account integration

`npm run test:account` uses the real React app and shared account assets with
owned HTTP fixtures that answer only the five existing account endpoints (the
module's degraded mode). It checks username/password sign-in, distinct
invalid-login and outage feedback, independent HttpOnly cookies, the Access tokens
page in the account outlet over the kept list, configured-token immutability,
create/reveal/copy/"I have saved it"/revoke through in-app dialogs, secret-free web
storage, an identity change observed by the module, and module-owned sign-out at
1440 and 1024 pixels in both themes (the shared account page has no phone layout
yet). It does not establish backend account authorization or persistence.
The default assets are `shared/account-web`; an explicit absolute
`HAYSTACK_ACCOUNT_WEB_ROOT` can select another task worktree for integration
checks. The fixture records the three asset SHA-256 digests without secrets.

## Shell

`node tests-browser/shell.mjs` serves the built `web/dist` and drives it in pinned
Chromium against page-routed API responses and a routed live socket (no backend):
the five preset routes and record/edit routes with a state-preserving Back,
the masthead at 1440, 1024 and 390 pixels in both themes, live changes on scrolled
and untouched lists, which searches a route keeps (only settled ones), the session's
end when a 401 answers the read of a link's target of the record shown, that a list
which went with the reader's sign-out applies no late analysis of its draft, the account
outlet over a kept list and module-owned sign-out, and no native dialogs. Needs `HAYSTACK_CHROMIUM` and a prior `npm run build`.

## Masthead navigation

`node tests-browser/masthead-nav.mjs` serves the built `web/dist` as the shell checks do (page-routed API responses
and a routed live socket, no backend) and drives the masthead's navigation at 390 pixels, where it is a strip that
scrolls sideways. The current entry stands inside the part of the strip that shows on four occasions: after a load (of
each of the six addresses); when another entry becomes current (by address, Back and Forward, the brand link, a click
on an entry of which only an edge shows, the account page left); when the Inbox count arrives and moves the entries
behind it; and when the strip's own box changes its size (a phone turned upright makes the window that narrow).
Nothing else moves the strip: a navigation that keeps the entry current (a record opened from Archive and the way
back) leaves it where the reader scrolled it, and the reader's own scrolling sets nothing off. Only the strip is
scrolled: the document keeps its place when the account page is left, and when the count arrives while a record's wide
table is scrolled sideways. Needs `HAYSTACK_CHROMIUM` and a prior `npm run build`. It also runs in `test:browser`.

## Browse

`node --import ../scripts/register-generated.mjs tests-browser/browse.mjs` starts the selected server
(`HAYSTACK_SERVER_COMMAND`) with its own owned database (`HAYSTACK_TEST_PG` with
`HAYSTACK_FIXTURE_ADMIN_AUTHORIZED=1`, or `HAYSTACK_TEST_PROVISION_COMMAND`), seeds records through the public
API and drives the built `web/dist` in pinned Chromium: the document as the only scroller with the sticky view bar
and table header, sorting, infinite loading to an explicit end marker, append failure and retry, legacy URL
migration, Back from a record, live-change announcement, Search of the applied query as the list's refresh (also
at the address without a fragment; a "No changes" toast when nothing changed, also at 390 px), the query editor
(filter shortcuts, completions, draft versus applied query, analyzer rejection) and no native dialogs. Fault and timing scenarios use page routes and
Playwright's clock.

## Viewport layout regression

The controlled-API layout fixture renders the actual App in pinned Chromium at 1440, 1024 and 390 pixels in
light and dark with long unbroken titles, identifiers, projects, types, tags and modifier identities: no
horizontal overflow, the table stays a table (Project and Rev hide at 1100 px, all but Record and Modified at
720 px) with unclipped headers, every truncated value is available as a tooltip, visible text is at least 12 px
with 4.5:1 contrast, and every visible sort control, the skip link and the open-record action work by keyboard.
The long record is found by search text, so the mode line, the pending notice, the order control and the evidence
line under the row are in the sweep; the cards of the same answer (a line for each evidence entry, the score) are
swept at 1440 and 390 pixels in both themes.
Account identity changes refresh the principal, update the account outlet's owner and invalidate stale account
state; the uncertain-write recovery fits 320 pixels. The masthead is covered by the shell checks. This is UI
layout coverage, not backend/protocol acceptance. It also runs in `test:browser`.

```sh
HAYSTACK_CHROMIUM=/absolute/pinned/chromium \
nix develop .#chronicle --command bash -c 'cd haystack/web && npm run test:layout'
```

## Unified search against controlled answers

`find-controlled.mjs` renders the actual App in pinned Chromium and answers `find`, `find-analyze`, completion and
the live socket itself (the socket stand-in answers pings and sends the changes a check asks for; the dashboard's
own connection manager runs). It checks what the list and the cards ask for each interaction and what they draw
from an answer: relevance and column order with the Result order control, the mode line and notices, the evidence
under a row and on a card, the List and Cards switch (one group exposed at every width; at 390 pixels in the
shortcut row), the completion of `mode:`, a refused mode, a refused later page and a refused cursor, the counter at
the end of a chain whose last page names more records than were loaded, the offer to include archived records on an
empty result, what a changed record, a replaced
connection and a lost connection do to a relevance-ordered answer, the one limit of a reloaded chain, and an old
Search link. It needs no server and establishes no server or protocol acceptance. It also runs in `test:browser`.

```sh
HAYSTACK_CHROMIUM=/absolute/pinned/chromium \
nix develop .#chronicle --command bash -c 'cd haystack/web && node tests-browser/find-controlled.mjs'
```

## Unified search against the server

`node --import ../scripts/register-generated.mjs tests-browser/find.mjs` starts the selected server twice, each with
its own owned database (as Browse): once with the loopback stub embedding endpoint of `embedding-stub.mjs`
(deterministic vectors, requests recorded, no external network; its outage is a stop of its listener) and once
lexical-only. It seeds records through the public API and drives the built `web/dist` in pinned Chromium: attribute
terms in Search, search text and `mode:` in the list, Result order and a column heading, List and Cards with the
record round trip and a preset's expression, the lexical notice with each of the server's two reasons, the refusal of
a mode the query names and Search lexically instead, a refused later page with and without a `mode:` term, an old
Search link, and a live change under a relevance-ordered answer with the pending notice. The stub proves wiring,
fallbacks and refusals, never the quality of a ranking. It also runs in `test:browser`.

The leg ends with the scenarios of the dashboard's Models view (`models-scenarios.mjs`), on the same two servers:
a server without the view (the page's one question answered 404 in the browser: no entry, no outlet, `#models`
read as any unknown fragment, `#models?project=notes` as the old Browse link it then is), a server that does not
say whether it has the view (the question answered 503, and not answered: the entry is offered and the view says
what it could not read), a server that never answers the question (on a page whose clock stands still: no entry
and no outlet until the view module's own deadline of a request, `MODELS_REQUEST_TIMEOUT_MS`, a millisecond before
it too; at it the page ends the request, offers the entry, and the view opens and reads the server itself), the
lexical-only server ("Not configured"), the navigation (a first load at `#models`,
the entries of the navigation, a scrolled list and a scrolled answer of Search that return after Back, the same
outlet under the same parent, sign-out), an address that begins `#models` and reads as an old Browse link (the
view is shown and the address stays, also while the server has not answered yet), and the shared module's own
scenario (`shared/models-web/tests/e2e/view.mjs`, with the page's clock installed). Each asserts that the page's
content security policy refused nothing; the lexical-only and the last scenario also that nothing in the outlet
is styled inline. The last scenario is the only place where the server's own loop, its plane and the page meet.
A server has no clock to move, so that scenario reads the view in real time until a minute boundary's write of
the server shows. It reads the view first (its baseline, with the card of the stub's model), makes one search by
meaning of its own through the page, so that the loop has a call to write, and then reopens the view as a reader
would. What it observes: a later reading lists a recorded point with a call that the baseline reading did not
list (a minute that is not among the baseline's recorded points, or is there with fewer calls), the Calls figure
is higher, the Latency chart is not empty, and the index line counts every record of the leg as embedded. What
that is taken to show, on a host whose clock does not step back between the two readings: the server's loop
wrote a row of its readings after the server had read the store for the baseline reading, at a real boundary of
its clock, and the page showed it. What it does not establish: which call the new point counts; whether the
boundary came before or after the scenario's search; that the write came after the page had shown the baseline;
anything on a host whose clock steps back, where the check can pass on a row that was written before. A point
that the baseline reading lists with as many calls cannot satisfy it. Its bound is 90 s, one outer bound from the
page open and signed in to the last check; the terms it allows each part (a reading, the search, the time to the
next boundary, the loop's probe and write, the readings that show the point) stand beside the constant in
`models-scenarios.mjs` and come to 80 s. Whatever stalls, the scenario ends at the bound, as a failure in its own
words made of what it had noted until then: each step's time against its allowance, the step under way among
them, whether the loop's write had shown, and the host's load as a figure. It waits for a boundary's write to
show: at most the minute in progress and what the terms allow the loop and the readings. The whole run's bound is
the script's (660 s), which this scenario does not change.
