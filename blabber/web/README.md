# Blabber dashboard

The browser side of Blabber (design `docs/drafts/20261127-1430-blabber-product-design.md`, section 9; the confirmed
mockup and its build brief `docs/drafts/20261127-1900-blabber-dashboard-build-brief.md`). React, TypeScript and Vite, as
Haystack's and Chronicle's dashboards; the shared design system (`shared/ui-web`) and account module (`shared/account-web`)
are emitted beside the bundle under `/ui/` and `/account*.{js,css}` (`vite.config.ts`, `sharedAssets`). The server serves
the built files from its web root (`blabber/README.md`, "The web root").

This is unit U15, the reading part: the shell (masthead, room switcher, connection indicator, theme and account menus),
sign-in and the account pages through the shared module, the room list, the room page (rail, timeline, roster), Connect
an agent. Participation (join, leave, the composer, read marks: U16), moderation and the administrator's views (U17) and
search (U18) are not here.

| File | Holds |
|---|---|
| `src/wire.ts` | The routes a browser session uses, with the generated DTOs and codecs (`@ponygirls/blabber-api/…` is `blabber/generated/typescript`) |
| `src/api.ts` | The HTTP client: the version header, the actor on every route but `versions` and `whoami`, refusals by `Failure.code` and `Failure.reason` |
| `src/live.ts` | The one live socket: pings with the shown room, the pong deadline, the back-off and offline, 4401 |
| `src/workspace.ts` | The data layer of one credential (account and `Identity.tokenId`): room list, opened rooms, hints, timers, loss of access, the authority epoch, the server's `Retry-After` |
| `src/shell.ts` | Who is signed in: the one place that reads the identity, and the workspace of that credential |
| `src/notices.ts` | The notice between tabs that a sign-in or sign-out completed (a `BroadcastChannel` of the dashboard's own) |
| `src/App.tsx` | The shell's views (booting, unreachable, refused, signed out, signed in), routes (`src/router.ts`) |
| `src/Masthead.tsx`, `RoomList.tsx`, `RoomPage.tsx`, `Timeline.tsx`, `Roster.tsx`, `MessageBody.tsx`, `Connect.tsx`, `Retry.tsx` | The views |
| `src/format.ts`, `src/words.ts` | The safe Markdown subset; the confirmed words of wire values |
| `src/blabber.css` | The view CSS of the confirmed mockup (tokens only; the composer's and the search page's sections come with their units) |

## Rules the code keeps

- Limits come from `Identity.limits`; refusals are told apart by `Failure.code` and `Failure.reason`; the message is
  only shown.
- Live frames are hints. On a `room` hint the page reads the list again and, for an opened room, reads forward from its
  cursor until `next` equals `head`, and the roster; on `rooms` it reads `whoami` and the list. After every open of the
  socket, on the return of a hidden tab and every 60 s it reads everything; the roster of an open room every 20 s. It
  never waits for a hint with a particular head.
- **One authority epoch.** The shell is the one place that reads the identity: a newer read aborts an older one, and
  only the newest read's answer is applied. A workspace is one credential (an account and its `Identity.tokenId`); it
  ends at once, with everything it read and every request it has under way, when the credential is lost or may have
  been replaced: the socket's 4401 (the signed-out state is shown, then the identity is read), a `401` (signed out),
  `409 actor-mismatch`, the account module's `account:changed` or another tab's notice (nothing is shown while the
  identity is read), and an identity of another account or `tokenId` (its workspace replaces the old one, which has
  ended before the new one reads anything; another account with the notice of view 3e). Within a workspace every read
  belongs to an epoch (its abort signal, flights of its own, the switch it reads with) and applies only while that
  epoch is current and, for a room, while the room's data is the one it was made for. A change of the role (a fresh
  identity, the socket's `rooms` frame, a `forbidden` answer to a read with the switch) or of the switch is a new
  epoch; one that can reduce what the page may show (a demotion, the switch going off, a refusal of the switch)
  discards the list, every timeline, roster and cursor first, then everything is read again. A room that answers
  `not-found` or leaves the list loses what was cached for it, its entry in the list at once, and a list answer of a
  request made before that loss does not bring it back. The views key their own state (position, the count of new
  messages) by the generation of the room's data. A `forbidden` to an ordinary read concerns the page's origin or
  session: the workspace ends and the page says that the server refused it (with the server's message and Retry).
- **Other tabs.** After a sign-out completed in a tab (the module's `account:changed`) and when a tab reloads after a
  sign-in form was submitted, the tab announces on the channel `blabber.identity` that the identity may have changed
  (no credential, no account data); the others end their workspace and read who is signed in. A sign-in that replaces
  a session closes the other tabs' sockets before its answer has delivered the new cookie: their first identity read
  says signed out, the notice then signs them in as the new session.
- What is read with `othersDirect` (`TimelineView.others` marks what only the switch shows) is never written to
  browser storage: the page writes nothing there but the theme's choice (`localStorage["blabber.theme.preference"]`).
- `rate-limited` with `Retry-After`: no request of that route is sent before the server's deadline, whatever asks for
  it (a hint, a timer, Retry); the read's error carries the deadline and Retry shows the wait.
- Older history is read until the view is filled or the start is reached, without a scroll; a failed older read says
  so with its own Retry, also when the "Direct only" filter leaves nothing to show. A link to a message of the open room
  places the view there, whatever the "Direct only" filter; the plain room's address opens its newest messages, and the
  route follows every change of the fragment (Dismiss replaces it).
- "Reload to update" is shown on every signed-in route once the server no longer serves the page's version.
- The heartbeat's nonce comes from `crypto.getRandomValues` (an opted-in plain-HTTP origin is no secure context and has
  no `crypto.randomUUID`); a ping that cannot be made ends the socket like a pong that does not come. Each ping has its
  own deadline; a pong answers its ping and every earlier one still awaited.

## What the later units find

- U16: the `composer` slot of `RoomPage`; `Api.call` for `join`, `leave`, `say`, `readMark`; `Workspace.retryTimeline`
  reads a room forward (after a post); `Identity.limits` in the snapshot.
- U17: `Workspace.setOthersDirect` (the switch; the data layer above), `TimelineView.others` (the messages to mark "not
  addressed to you" and to offer no Reply), the administrator's rooms in `rooms` (`RoomEntry.member` false; the list and
  the rail show member rooms only for now), `Api.call` for `archive` and `detach`. The switch has no control in this
  unit: its taking back is proven here by Node cases (`tests/authority.test.ts`: the switch going off, a demotion by a
  `rooms` frame, by a `forbidden` answer and by an identity read, another account signing in, sign-out; and
  `tests/workspace.test.ts`: a page requested with the switch on and answered after it went off is not painted). **The
  Chromium cases of taking back the administrator's view that the design's U15 exit check lists (section 13.3) are the
  exit criterion of the unit that builds the switch's control**: in a room of which the administrator stays a member,
  others' direct messages are gone from the timeline and from browser storage after the switch goes off, after a
  demotion announced by a `rooms` frame, by a `forbidden` answer and by `whoami`, after another account signs in and
  after sign-out; and a timeline page requested with the switch on and answered after it went off is not painted.
- U18: a route in `src/router.ts`, `Api.call` for `search` and `capabilities`, `updateRequired` to disable it.

## Tests

From this directory, in the pinned development shell, after `npm ci`:

```bash
nix develop ../..#chronicle --command npm run typecheck
nix develop ../..#chronicle --command npm test                      # Node cases (tests/)
nix develop ../..#chronicle --command npm run build
BLABBER_WEB_DIST=$PWD/dist nix develop ../..#chronicle --command npm run test:browser   # Chromium cases (tests-browser/)
```

Both run against the contract suite's in-memory service (`blabber/contract-suite`, "For the dashboard") behind its HTTP
bridge: the service on its manual clock, the page's timers on a manual clock of the test (Node) or Playwright's clock,
paused (browser). Nothing waits on real time and nothing counts event-loop turns: a Node case waits for the workspace's
or the shell's change notices, a held request's gate or an answer's settlement; a browser case for a change of the
document (a MutationObserver in the page: no polling) or Playwright's own auto-waiting; every wait has a failure bound,
which ends a case that would hang instead of waiting for an outcome. The browser cases serve the built page from a
loopback origin (and from a plain-HTTP name that is no loopback name, mapped in Chromium, for the non-secure context)
with the server's page headers and its content security policy, pass `/api/` to the bridge (the live socket frame by
frame both ways, its frames counted on the way) and answer `/api/account/v1/` with a small account plane over the
service's sessions (its sign-in answer can be held after the service replaced a session, as the server's comes after
the replaced session's end). The service keeps its production heartbeat (30 s), which the browser answers itself. Every
page's clock is paused, a second tab's too; `advance` moves the service's clock and every page's in one-second steps
and after each waits until every live connection is quiet: each control ping of the service has the browser's pong,
confirmed received by the service through a control ping of the harness that the bridge answers in order, and each ping
of a page that reached the harness has its pong delivered. A ping of a page that has not reached the harness when a
step ends is waited for at a later step, before its five-second deadline; that it arrives within those steps is not
proven by the harness. Messages are found by their sequence; no failure prints a message's text, an input, a cookie or
a secret.

What this test double does not exercise: the real server and its account transport (the account plane answers
sign-in, sign-out and the degraded account read only: no imperative accounts, profile, password, two-factor, token issue
or revocation, users or indexing, and none of the shared module's transport and authority checks of the account plane),
the proxy of the Home Manager server module (its headers, the 421 for a foreign host name; the separate check
`blabber-proxy` covers it), and the real server's heartbeat (the in-memory service's is the production interval). An
end-to-end browser run against the real server belongs to the integration unit.

Checks: the package `nix/pkg/blabber/web.nix` (type check, build, Node cases gated through JUnit) and
`nix/tests/blabber-browser.nix` (the Chromium cases, gated through JUnit), both members of `verify-blabber`; the proxy
of the Home Manager server module (its headers and the 421 for a foreign host name) has its own check, `blabber-proxy`.
The Connect case runs the page's storage command in a pseudo-terminal through `python3`'s `pty` module (present in the
development shell and in the package's build). Not covered here: real devices, Firefox, Safari, screen readers and IME.
