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
| `src/workspace.ts` | The data layer of one credential of one account: room list, opened rooms, hints, timers, loss of access, the administrator's switch as a timeline of its own |
| `src/shell.ts` | Who is signed in: the identity reads, each bound to the transition that started it, and the workspace of that account |
| `src/App.tsx` | The shell's views (booting, unreachable, refused, signed out, signed in), routes (`src/router.ts`) |
| `src/Masthead.tsx`, `RoomList.tsx`, `RoomPage.tsx`, `Timeline.tsx`, `Roster.tsx`, `MessageBody.tsx`, `Connect.tsx` | The views |
| `src/format.ts`, `src/words.ts` | The safe Markdown subset; the confirmed words of wire values |
| `src/blabber.css` | The view CSS of the confirmed mockup (tokens only; the composer's and the search page's sections come with their units) |

## Rules the code keeps

- Limits come from `Identity.limits`; refusals are told apart by `Failure.code` and `Failure.reason`; the message is
  only shown.
- Live frames are hints. On a `room` hint the page reads the list again and, for an opened room, reads forward from its
  cursor until `next` equals `head`, and the roster; on `rooms` it reads `whoami` and the list. After every open of the
  socket, on the return of a hidden tab and every 60 s it reads everything; the roster of an open room every 20 s. It
  never waits for a hint with a particular head.
- A read applies only to the state it was started for (the account's workspace, the room's data, the timeline shown,
  the switch's generation). A room that answers `not-found` or leaves the list loses what was cached for it, its entry
  in the list at once. A `forbidden` to an ordinary read concerns the page's origin or session: the workspace ends and
  the page says that the server refused it (with the server's message and Retry).
- What is read with `othersDirect` is a timeline of its own (pages, cursor, start, target; `TimelineView.others` marks
  what only the switch shows), never shared with the ordinary one and never written to browser storage (the page
  writes nothing there but the theme). It is discarded as a whole, and the ordinary history read again, when the switch
  goes off, when the account is no administrator any more (`whoami`, the socket's `rooms`, a `forbidden` answer to such
  a read), and with the workspace (sign-out, another account).
- A credential that ends (4401 on the socket) ends the workspace at once: nothing of it stays on screen and the
  signed-out state is shown, whatever a `whoami` does afterwards; the shell then reads who is signed in (nobody, the same
  account in a fresh workspace, or another account with the notice of view 3e). `401` from any request: signed out.
  `409 actor-mismatch`: the identity is read again. Every identity read belongs to the shell's transition that started
  it; a newer one aborts it.
- Older history is read until the view is filled or the start is reached, without a scroll; a failed older read is
  retried as such. A link to a message of the open room places the view there, whatever the "Direct only" filter.
- The heartbeat's nonce comes from `crypto.getRandomValues` (an opted-in plain-HTTP origin is no secure context and has
  no `crypto.randomUUID`); a ping that cannot be made ends the socket like a pong that does not come.

## What the later units find

- U16: the `composer` slot of `RoomPage`; `Api.call` for `join`, `leave`, `say`, `readMark`; `Workspace.retryTimeline`
  reads a room forward (after a post); `Identity.limits` in the snapshot.
- U17: `Workspace.setOthersDirect` (the switch; the data layer above), `TimelineView.others` (the messages to mark "not
  addressed to you" and to offer no Reply), the administrator's rooms in `rooms` (`RoomEntry.member` false; the list and
  the rail show member rooms only for now), `Api.call` for `archive` and `detach`.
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
with the server's page headers and its content security policy, pass `/api/` to the bridge (the live socket included,
its text frames recorded on the way) and answer `/api/account/v1/` with a small account plane over the service's
sessions. The service's heartbeat is set beyond the service time a scene spans: the browser answers it itself, and
its 1001 is the contract suite's case. Messages are found by their sequence; no failure prints a message's text, an
input, a cookie or a secret.

What this test double does not exercise: the real server and its account transport (the account plane answers
sign-in, sign-out and the degraded account read only: no imperative accounts, profile, password, two-factor, token issue
or revocation, users or indexing, and none of the shared module's transport and authority checks of the account plane),
the proxy of the Home Manager server module (its headers, the 421 for a foreign host name), and the server's heartbeat.
An end-to-end browser run against the real server belongs to the integration unit.

Checks: the package `nix/pkg/blabber/web.nix` (type check, build, Node cases gated through JUnit) and
`nix/tests/blabber-browser.nix` (the Chromium cases, gated through JUnit), both members of `verify-blabber`. Not covered
here: real devices, Firefox, Safari, screen readers and IME.
