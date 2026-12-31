# Shared account web UI

`account.js` renders the account surfaces of the four dashboards (spec:
`docs/drafts/20261117-2130-dashboard-redesign-spec.md` §4) as a thin vanilla-JS
layer over the DOM-free client `account-client.js` (behaviour: accounts design
§4.9, §5.1, §12). `account.css` styles them with the host's `tokens.css` and
`components.css` only; it has no palette, font, unit system or literal colour of
its own. Both files and `account-client.js` are served next to each other
(`account.js` imports `./account-client.js`).

## Host contract

- **Signed out.** Render `<main data-account-auth></main>` in the login view. The
  module renders the login card (`form[data-account-login]`), the second-factor
  step, sign-up (`#account/signup`), recovery (`#account/recover`) and the
  enrollment landing into it. Links to sign-up and recovery appear only when
  `GET /policy` allows them. A host-rendered `form[data-account-login]` with
  `login` and `password` inputs keeps working without the mount; it gains the
  second-factor step, the awaiting-approval notice and the rate-limit wait, but
  never the optional code field below (no production host renders one).
- **Optional code at sign-in.** After the first refused sign-in of the page
  view, and only once `GET /policy` has answered (the condition of the links),
  the module's own card shows an optional "Authenticator code" field under the
  password. It stays until the page is left: through further attempts, the "too
  many attempts" notice and "Use a different account". A code entered there is
  sent as `totp` with login and password. While an account's password lock
  holds, the right password with a current, unused code opens it, provided the
  server can open the account's authenticator key and the sign-in code counter
  is not itself locked; otherwise the answer is the ordinary refusal, as for a
  wrong password (shared/service-auth README, "The lock's answer"). The value is
  trimmed, as the second step trims its code: empty after trimming sends no
  `totp`; not six digits after trimming is refused in the field ("Enter the
  6-digit code."), nothing is sent, the password and the code stay as typed and
  the focus goes to the code; the field's error element is an alert, so the text
  is announced also when Enter is pressed inside the field. After every request
  sent both fields are empty, and the credentials kept for the second step never
  hold the code. The hint is the field's accessible description
  (`aria-describedby`; the error joins it while shown); the page's other hints
  are not descriptions. When the policy answers while a sign-in is in flight,
  the field appears disabled until that request settles, so the request carries
  what the form held when it was sent and no code stays in the document during a
  successful sign-in. After a successful sign-in the card stays disabled until
  the page has reloaded. The alert of a refused attempt is chosen from what the
  page sent: "Invalid username or password. Check both and try again." without a
  code, "Invalid username, password or authenticator code. Check them and try
  again." with one.
- **Pauses.** A `429` at sign-in, in either step, reads "Sign-in is paused. Try
  again <wait>."; at recovery "Recovery is paused. Try again <wait>.". A refused
  recovery adds "After repeated failed attempts, recovery pauses for 15 minutes
  or longer." The field's hint ("up to 15 minutes") and that sentence repeat
  `LockSchedule.Password`'s cap and `LockSchedule.Recovery`'s base
  (`shared/service-auth`); no test ties them, a comment at the sentences names
  the constants.
- **Provider sign-in** (design `docs/drafts/20261226-1330-sso-plan/design.md`
  §10). Once `GET /policy` has answered with a non-empty `providers`, the
  module's own card shows one button for each, in the policy's order, with the
  provider's label, above the password form. With `passwordForm: "folded"` the
  form, with its code field and its links, is behind "Use a password", and once
  unfolded or used it stays shown for the rest of the page view (a sign-in in
  flight, a refusal and the second step keep it shown). A policy without
  `providers`, or with an empty list, shows the card as before; a host-rendered
  form gains no buttons. A click sends `POST /sso/{name}/start` with
  `{returnTo}` (the page's path and query, or `/` when the server would refuse
  their form: R53 of the design). It is one of the card's requests: the card is disabled while it
  is in flight, and it waits for a sign-out that has not been answered. On
  `200` the module navigates to `location` only if that is an `https:` URL or
  an `http:` URL of the page's own origin, and the card stays disabled until
  the page unloads. A page that the browser kept in its back/forward cache and
  shows again (Back from the provider: `pageshow` with `persisted`) has its
  card usable again, without a notice and without a request. A refusal shows a notice and leaves the card usable: `404`
  (the policy is read again, and the provider's button goes), `429` (the pause
  sentence with the wait), anything else, also an address that is not followed
  (not available).
- **A returned provider sign-in.** The callback leaves
  `#account-sso=<outcome>[&provider=<name>][&user=<username>]`. The fragment is
  captured and removed from the address bar when the module is evaluated, before
  the host's router runs. It selects a notice and decides nothing: an unknown
  word is `failed`; the provider is named by the policy's label and only when
  the policy lists it; the username is shown only when it matches the policy's
  pattern. Nothing is shown before the policy has answered, and nothing at all
  when the policy offers no provider. In a signed-out view: `pending` replaces
  the card by the waiting card (the provider's label and the assigned username;
  "Use a different account" leads back to the card), and without a provider of
  the policy or a username it is shown as `failed`; `refused`, `failed`,
  `rate-limited` and `unavailable` are an alert on the card, `cancelled` a
  status; `ok` there means that the browser did not keep the session, and the
  card says that the sign-in did not complete. On a view with the outlet `ok`
  shows nothing and every other outcome is a toast. An outcome is shown once.
- **Signed in.** Render `<div data-account-outlet data-account-user-id="<user id>" hidden></div>`
  as a sibling of the host's `<main>`. On an `#account/<section>` route
  (`profile`, `password`, `two-factor`, `tokens`, `users`, `sign-in`) the module hides the
  sibling `<main>` elements (they stay mounted), shows the outlet, and restores
  them and `scrollY` when the route leaves. Host routers must ignore fragments
  starting with `#account`.
- **Triggers.** Any `[data-account-settings]` element opens `#account/profile`;
  `data-account-settings="tokens"` (or another section name) opens that section.
  Plain links to `#account/<section>` work as well.
- **Sign-out.** Mark the sign-out control `[data-account-logout]`. Sign-out is
  single-flight and shares the one write slot with section writes: while either
  runs, the other (and a second sign-out click) is held with a toast. With an
  unacknowledged secret or link shown it asks first; the confirmation only starts
  sign-out. After `POST /api/account/v1/logout` succeeded (actor from a fresh
  read) the module drops the value, tears the account page down and dispatches
  `account:changed`; the host then revalidates its identity and shows its login
  view. A failed sign-out changes nothing and says so (in the dialog or a toast).
  The answer to `/logout` clears the session cookie, so until every sign-out sent
  has its answer the signed-out views send no request: a sign-in on a login view
  the host shows earlier waits for it and keeps its new session cookie.
- **Events.** In: `account:invalidate` means "authority may have changed" (a
  reconnect is enough). The module re-reads the account and tears nothing down
  meanwhile (see "Authority"). A host that signed out by itself dispatches
  `new CustomEvent('account:invalidate', { detail: { reason: 'signed-out' } })`:
  that is authoritative, the area is torn down at once without a read, with the
  lost-value notice. A plain `account:invalidate` after such a sign-out also ends
  there once the re-read answers 401, or in `unverified` while it cannot. Out: `account:changed` after a response
  belongs to another account than `data-account-user-id`, after a forced
  teardown and after sign-out (the host revalidates its identity and updates the
  attribute or shows its login view); `account:route` with `detail.section`
  (`null` when the account page closes) so that the host can clear its
  navigation highlight.
- **Capabilities.** Every new surface is driven by `GET /policy` and
  `GET /profile`. When they answer 404 (accounts switched off, or a server
  without the accounts feature) the module degrades to the login form and the
  Access tokens section over the five existing endpoints.
- **Per-application wording.** `<html data-app>` names the application (`APP_NAMES`); the explanation of
  the indexing preference is the application's own where `INDEXING_APP_TEXT` has one (Blabber: messages are not
  embedded and not found by search, delivery and history are not affected), otherwise the shared two sentences.
- `#account-enroll=<code>` is captured and removed from the address bar when the
  module is evaluated, before the host's router runs.

## Provider sign-in for the signed-in account and for administrators

Every addition is read from members that a server without provider sign-in
leaves out (`providers` and `passwordForm` of the policy, `identities` of the
profile, `identities`, `standing`, `credentials`, `superseded`, `namesake` and
`deletable` of a managed user, the `declaration` of an identity); absent they
mean none, present they are validated like every other member.

- **Profile.** An account with `identities` gets the card "Sign-in identities"
  (label, the reported name and login, the last check). Password and Two-factor
  follow `manage.password` and `manage.totp` as before, so an account without
  credentials of its own has neither.
- **Users.** A row shows the account's identities, the one checked last first:
  the provider's label and the reported login (else the name, else the
  subject); then the time of the last check, and in "Source" the rule that
  decided at that check (and who approved).
  The label comes from `GET /admin/sign-in`, else from the policy, else it is
  the provider's name: an identity of the list carries none. `standing:
  "denied"` on an account in use reads "No longer admitted" and is announced
  above the list; `"waiting"` on an account in use reads "Waiting for approval",
  counts as waiting for approval (the filter, the notice and the count in the
  navigation) and has "Approve…" in the row's menu. A pending application of a
  provider sign-in opens the application dialog with its identity, Approve and
  "Reject application…", and the JSON object to copy into `identities` of a
  declared user instead (`declarationText`: `provider`, `subject` and the
  `scope` the server gave, no other member). An account with `credentials:
  "none"` has no "Reset credentials…".
- **Users: a second account of a declared user** (design
  `docs/drafts/20261231-0000-assigned-identity-duplicates/design.md` §5). The
  server says three things of a managed user, each absent where it does not
  apply: `superseded` (`{by}`: the declared user to whom configuration assigns
  the identity that signed in to the account before; `by: null` when no
  identity signs in to it any more), `namesake` (the declared user whose name
  the account's derived name had to avoid) and `deletable` (a disabled account
  without credentials of its own holds nothing).
  - A row with `superseded`, whatever its status, has the mark "Superseded by
    …" or "No identity signs in to it", and neither "Approve…" nor "Enable"
    nor the change of the administrator role: the server refuses the first
    two and takes the role away. It does not count as waiting for approval,
    and its source is who approved it. Disabled, its one control is "Delete…",
    when `deletable` is true.
  - A row with `namesake` and without `superseded` has the warning mark "Same
    name as declared user …". Its approval, of an application and of an account
    in use that waits, leads with the object to put into `identities` of that
    declared user and with what the server then does to the account; "Approve"
    is enabled only while the box "This is another person than the declared
    user …" is ticked, and the request then carries `distinctFrom`. An account
    in use that does not wait has "Link to … instead…" in its menu: the same
    object and consequence, in a dialog that changes nothing.
  - A disabled account with `deletable: true` that is not superseded has
    "Delete…" in the menu beside "Enable".
  - The deletion (`POST /admin/users/{id}/delete`, action `delete-user`) is
    confirmed once, in a dialog of the rejection's kind.
  - A refusal that tells of a list out of date keeps its dialog with the
    text, and the list is read again; the rows are drawn again once the dialog
    closes. Such are `not-found` and `forbidden` of an approval, a rejection,
    an enabling or disabling, a deletion, a change of role and a revoked link,
    and `invalid` of an approval (a declared user of the name came or went).
  - A mark carries `data-account-mark` (`superseded`, `stranded`, `namesake`),
    and every control of a row `data-account-action` (`approve`, `enable`,
    `delete`, `link`, `admin`, `disable`, `reset`, `revoke-reset`, `indexing`),
    whether it is a button of the row or an item of its menu: the browser
    cases find rows' controls by these, not by their wording.
- **Sign-in methods** (`#account/sign-in`): offered while `manage.users` is true
  and `GET /admin/sign-in` has answered. A server without the route answers
  `404` and is not asked again. After another failure the section is not
  offered yet and the read is repeated: wherever `/admin/users` is read again
  (Retry in Users, after an action there), and when the account is confirmed
  again (window focus, `online`, `account:invalidate`, Retry of the connection
  notice). The read is always started before that of `/admin/users`, which so
  stays the newest read that bears on authority: its verdict counts, and a
  failure of the methods' read alone does not question the account. It shows the providers
  with their public settings and the redirect address (Copy), the rules in
  their order, the outcome when no rule matches, the days a provider session
  lasts and the switches. It has no control that changes anything. The read is
  the coordinator's resource `signIn`, not owner-checked, as `admin` is.

## One-time secrets and links

A token secret, an invitation link and a reset link are shown once in a panel
that is not dismissed by Escape or window focus changes. "I have saved it" is
enabled after Copy or Reveal. Window focus re-reads the account silently and
updates only the token rows. While a link is shown or requested, further
link-producing actions (Enroll user, Reset credentials) are disabled until it is
acknowledged.

## Section ownership

Every dialog, prompt, form and in-flight write request belongs to the view that
opened it (an account section, or the signed-out view). Every way of leaving a view
— link click, `hashchange`/Back, programmatic navigation, routing triggered by the
DOM observer or `pageshow` — passes through one function, `mayLeave()`:

- a write request of the view is in flight → leaving is refused, the fragment is
  put back and a toast explains;
- a shown-once secret or link is unacknowledged → "Hide the secret for good?" asks
  first (closing the tab: `beforeunload`);
- otherwise the view's dialogs, prompts and open menus are closed (their
  document listeners removed) and their input discarded before the next view
  renders; a forced teardown and `dispose()` do the same.

Busy rule: while the sequencer slot is occupied (a section write or sign-out) or
authority is not verified, every control that would start another write or
discard the submitted form (New token, Enroll user, Replace authenticator…, the
require-code switch, row actions and menus, form submit and dialog confirm
buttons) is disabled; one function (`applyBusy()`) drives all of them.

## Sequencer and authority

The coordinator (`createCoordinator` in `account.js`) is the only holder of the
account client and of the existing-endpoint requests. The signed-in area gets an
`io` from it and nothing else; its section code never sees a client:

- `io.read(resource, apply, first)` — `account`, `profile`, `policy`, `admin` or `signIn`.
  Each read takes a per-resource generation and, if it bears on authority, a new
  authority epoch. `apply({ ok, data, cause, kind, verdict })` runs only while
  the area lives and only if the read is newer than the data already applied
  (an older snapshot never rolls the display back). The verdict counts only while
  the read is the newest authority read.
- `io.write(applyAccount, work)` — takes the one slot for {section write |
  sign-out} (a refused start is an invariant violation: the busy rule disables
  every entry point), preflights `GET /` with the owner check, runs
  `work(ops)` with the fresh actor (`ops.post`, `ops.action`, `ops.readAccount`)
  and releases the slot in `finally`. A failed preflight rejects with
  `AccountStop`; a disposed area's write never resumes its caller.
- `io.signOut()` — single-flight in the same slot; the preflight read is bound to
  the area (its signal aborts on dispose) and to its owner: another owner means
  no `POST /logout` and a lost area.

Resources `account` and `profile` are owner-checked and confirm authority;
`admin` and `signIn` are not owner-checked (their success decides nothing). For `account`,
`profile` and `admin` a transport failure moves a live area to `unverified` (only an area's very first
load ignores it) and 401 or another owner means `lost`; `signIn` is always started just before `admin`,
so its verdict is never that of the newest authority read. Reads never rebuild a
section while the slot is taken or the section has an open dialog, menu, form or
card: the re-render waits and is flushed when the slot is freed or the prompt
closes; list re-renders keep persistent panels (and their focus) in place.

Authority is explicit: `verified` → `verifying` (a re-read is in flight: nothing
is torn down, capabilities stay as they were) → `verified` again, `unverified`
(one-time values are kept but re-masked, every write entry point is disabled
behind "Connection lost — reconnect to continue"; re-verification on `online`,
window focus, the next `account:invalidate` and Retry) or `lost` (forced
teardown; the notice lists the lost values by name, never their content).

One masking registry, `sensitive(element, kind)`, holds every element that
displays or copies a one-time value: the token secret field (`mask`), Reveal and
Copy (`action`), invitation/reset links (`mask`, `action`) and the
authenticator-replacement QR and key (`conceal`) and Copy key (`action`). The
signed-out signup and enrollment set-up blocks are deliberately unregistered:
their key is generated in this browser for an account that does not exist yet,
so there is no authority to lose while it is shown.

## Interleavings

Outcome of each pair of concurrent flows (W section write, N navigation,
V `account:invalidate` → verify, S sign-out, O an owner-changed or 401 response
of an authority read, D dispose/forced teardown, P the area's first profile read,
L a sign-in on the signed-out view). Rows marked † are rows of the
table-driven browser case "sequencer interleavings"; ‡ are covered by the
"section ownership" and invalidation cases; § by the case "the profile fallback
replaces only the routed fragment, never a navigation still being delivered".

| Pair | Outcome |
|---|---|
| W × W | second write's entry points disabled (one slot); exactly one request ‡ |
| W × N | navigation held with a toast; the result lands in the active section ‡ |
| W × V | both run; the newer read decides authority; same owner → the write completes and its value is shown † |
| W × S | sign-out held with a toast while the write runs † |
| S × W | write entry points disabled and navigation held while sign-out runs † |
| W × O | owner change or 401 from the newest read → forced teardown; the write's late completion is bound to the dead area and does nothing; a possibly created value is listed as lost |
| W × D | requests aborted, slot released; late completions do nothing; possibly created values recorded as lost |
| N × V | navigation is allowed (a read is not a write); the verdict applies to the area whatever section is shown |
| N × P | a section the profile does not offer falls back (`#account/profile`, else `#account/tokens`) only while the location is still the fragment the module routed; a navigation whose `hashchange` is not delivered yet keeps its fragment and is routed as usual § |
| V × V | the newest read decides: a stale 401 after a newer success is discarded †, a stale success after a newer 401 cannot revive the area † |
| V fails (transport) | `unverified`: masked, Reveal/Copy/writes disabled; `online` re-verifies and re-enables † |
| V with `reason: 'signed-out'` | `lost` at once, no read † |
| V × S | a successful sign-out starts a new epoch, so no read that started earlier decides anything; the area is torn down by the sign-out |
| S × S | second click held; one `/logout` request † |
| S fails | nothing changes; with a shown secret the dialog reports the failure and "Keep it visible" keeps it † |
| S × O | the sign-out preflight read must return the area's own owner: another owner (or 401) → no `POST /logout` for anyone; another owner → the area is lost with the notice † |
| S × D | dispose aborts the sign-out preflight (area signal): no POST; a POST already sent is not aborted (its response clears the session cookie); the completion is bound to the area that started it and a replacement area is not touched |
| S × L | the host shows its login view before the `/logout` answer: the sign-in request is sent only after that answer, so the answer cannot clear the new session cookie † |
| background read × W | a read that returns while a write holds the slot (or a form/dialog/card is open) applies its data but does not rebuild the section; the re-render waits until the slot is free and the prompt closed † |
| overlapping refreshes | per-resource generations: the newest list wins, an older snapshot arriving later is discarded † |
| W preflight fails (transport) | the write stops with "connection lost", authority becomes `unverified` (Reveal/Copy/writes disabled) and recovers on re-verification † |
| `unverified` × authenticator replacement | the replacement QR and key are hidden and Copy key disabled; the submit is disabled † |
| O × D | one teardown; the second does nothing (bound to the area instance) |

A shown-once value is delivered only into its owning section. If it ever arrives
while another section is shown (impossible through the routes above), the
violation is reported with `reportError` and the owning section is shown with
the value instead of rendering into detached DOM.

| Flow | Prompt / one-time value | Leaving with the prompt open | Leaving while in flight | Result |
|---|---|---|---|---|
| Token mint | inline form → secret panel | form discarded | held | secret panel in Access tokens, guarded until "I have saved it" |
| Invitation | inline form → link panel | form discarded | held | link panel in Users, guarded until "I have sent it" |
| Credential reset | password-proof dialog → link panel | dialog closed, password discarded | held | link panel in Users, guarded |
| Revoke reset/invitation, approve, reject, enable/disable, delete | confirmation dialog | dialog closed | held | list refreshed, toast; after a refusal that tells of a list out of date, the text stays in the dialog and the list is refreshed |
| Admin flag change | password-proof dialog | dialog closed, password discarded | held | toast, list refreshed |
| Two-factor: replace authenticator | inline card with a new secret (QR + key) | card and secret discarded (a new one is generated next time) | held | toast, section re-rendered |
| Two-factor: require-code toggle | code dialog | dialog closed | held | toast |
| Profile e-mail, password | inline forms | input discarded | held | inline result |
| Token revoke | confirmation dialog | dialog closed | held | list refreshed |
| Sign-up | form with a secret generated in the browser | form and secret discarded | held | pending screen (or reload when active) |
| Enrollment landing | form with a generated secret | other fragments do not replace the landing until “Go to sign-in” (the code is in memory only) | held | reload into the new session, or the field error in place |
| Recovery | form | input discarded | held | reload, or the rejection in place |
| Login (second factor) | code step holding login and password in memory | step and credentials discarded with the card | held | reload, or the code error in place |
| Same-section repeated replacement (authenticator, link, token) | a second card/form/link while one is pending | — | re-opening controls disabled; exactly one request | the first result only |
| `account:invalidate`, same owner | any | — | nothing torn down while the account is re-read | panels, dialogs and requests kept |
| `account:invalidate`, other owner or signed out | any | forced teardown | forced teardown after the read | outlet notice lists every lost secret or link: revoke and re-issue |
| `account:invalidate`, re-read fails | any | kept | kept | `unverified`: values masked, Reveal/Copy/writes disabled until re-verified |
| Sign-out via `[data-account-logout]` | — | allowed | held | guard asks for an unacknowledged secret or link first |

## Token creation recovery

A mint POST is non-idempotent. Once sent, any failure—including HTTP 400, 401,
403 or 409—can leave its commit outcome unknown. Account v1 has no validated
no-commit receipt, so an HTTP status never authorizes replay. A validated success
response establishes creation before the follow-up account read, but a failed
read still withholds the secret and requires recovery.

Recovery metadata belongs to its particular creation intent and owner. Leaving
the account page, invalidating or reopening it does not discard it while the page
remains loaded. Late responses cannot clear or relabel a newer intent. The
warning offers "Refresh list and check"; "Dismiss" (which enables creation again)
is available only after a successful refresh. If a token was created but its
one-time secret was lost, revoke it before creating a replacement.

Recovery metadata is **in memory only**. Reloading clears the warning; it never
submits or retries creation. Passwords, TOTP secrets, enrollment codes, token
secrets and links are never placed in browser storage; a password typed into a
proof prompt is used for that one request.

## Development harness

`dev/` holds a controlled-route page that mounts the production `account.js`
with an in-page fake of the account HTTP plane (`dev/fake-server.js`). One
scenario exists per mockup state (`dev/scenarios.js`):

```bash
nix develop .#chronicle --command node shared/account-web/dev/serve.mjs 8123
# open http://127.0.0.1:8123/?scenario=settings-tokens-secret&app=manure&theme=dark
```

The states of the provider sign-in mock-ups (`docs/drafts/20261226-1330-sso-plan/mockups`)
are scenarios named like them: `signin-providers-password`, `signin-providers-only`,
`signin-one-provider`, `waiting`, `refused`, `provider-failed`, `users`,
`users-application`, `sign-in-methods`, `profile`. The fake serves
`POST /sso/{name}/start` and `GET /admin/sign-in`; a returned sign-in is its
fragment after the scenario (`/?scenario=signin-providers-password#account-sso=cancelled&provider=github`).

The second accounts of declared users are the fixture `withDuplicates` of the
fake (a superseded, a stranded and two same-name rows, and a disabled account
that holds nothing): the list is `users-duplicates`, its dialogs are
`users-duplicates-approve` (the box not ticked), `users-duplicates-approve-confirmed`,
`users-duplicates-link` and `users-duplicates-delete`. The fake serves
`POST /admin/users/{id}/delete`, takes the approval of an account with a
namesake only with `distinctFrom`, and refuses the approval and the enabling of
a superseded account.

`?steps=0` loads a scenario's fixture without driving the views into the state.
`/ui/*` is served from `shared/ui-web/` when it exists, otherwise from the
reference copies in `docs/drafts/20261117-2130-dashboard-redesign/`.
`dev/capture.mjs` renders every scenario (1440×900; 1024×700, 390×844 and dark
for the main ones) named like the mockup shots.

Below 720 px (the shared `sm` breakpoint) the Access tokens and Users tables stack
their rows in document order, which is also the Tab order: the first cell on its
own line, the other cells two to a line under a caption with their column
header, the row actions last; nothing is hidden and the document does not scroll
sideways (spec §1, §8 item 9). Every surface the module renders into breaks
user-supplied strings anywhere (`overflow-wrap: anywhere`), so a token name,
login or e-mail without a break opportunity never widens the page; table cells
in table form keep truncating with an ellipsis. The harness scenarios
`settings-tokens-long-strings` and `users-long-strings` hold such strings.

## Verification

```bash
nix develop .#chronicle --command node --test shared/account-web/tests/account-client.test.mjs
nix develop .#chronicle --command node shared/account-web/tests/browser.mjs
```

The browser checks use the harness page in the pinned Chromium (playwright-core
from `chronicle/web`, provisioned with `npm ci`). They do not establish backend
or deployment behaviour; per-service smokes against the real endpoints belong
to the host integration.

`tests/e2e/flow.mjs` is that smoke: one scenario (sign-up → approval → opt-in
TOTP → recovery → invitation → admin flag → reset → lock → disable) through a service's
real dashboard and server, run by `haystack/web/tests-browser/accounts-e2e.mjs`
(`test:browser`, check `haystack-browser`), `manure/tests/test_browser_accounts.py`
(target suite, check `manure-native`) and `chronicle/scripts/account-e2e.mjs`
(check `chronicle-account-e2e`). Its step g2 locks an account from another
client address (a stranger's ten refused sign-ins, sent as the page sends them)
and opens it at the person's own address with the password and a current code.
The person's page and an unused code accepted for at least another minute are
prepared before the stranger starts; from the answer to the tenth refusal to the
answer of the successful sign-in nothing waits, and that span must be below the
first lock's minute (`LockSchedule.Password`), so the account was still locked
when it was opened. A run too slow for that fails; its failure text is the span
in whole seconds. The step relies on each harness trusting `X-Forwarded-For`
from its loopback peer and on a sign-in window of at least ten attempts a minute
per client. `ACCOUNT_E2E_EVIDENCE_DIR=/absolute/dir` saves a screenshot of each
step and the measured span (`g2-lock-span.json`).
