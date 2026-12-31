# Blabber dashboard

The browser side of Blabber (design `docs/drafts/20261127-1430-blabber-product-design.md`, section 9; the confirmed
mockup and its build brief `docs/drafts/20261127-1900-blabber-dashboard-build-brief.md`). React, TypeScript and Vite, as
Haystack's and Chronicle's dashboards; the shared design system (`shared/ui-web`), account module (`shared/account-web`)
and Models view (`shared/models-web`) are emitted beside the bundle under `/ui/`, `/account*.{js,css}` and
`/models.js`, `/models-client.js`, `/models-ueba.js`, `/models.css` (`vite.config.ts`, `sharedAssets`). The server serves the built files
from its web root (`blabber/README.md`, "The web root").

Units U15 (the reading part: the shell with masthead, room switcher, connection indicator, theme and account menus,
sign-in and the account pages through the shared module, the room list, the room page with rail, timeline and roster,
Connect an agent) and U16 (participation: join and leave, the composer with recipients and replies, the frozen retry, the
outlook line, read marks) and U17 (moderation and the administrator's views: the switch "Show direct messages of others" in
the banner of a room of others and in the menu of a member room, the administrator's room list, Remove, Archive and
Unarchive behind their dialogs) and U18 (search: the masthead's field, "Search this room" in the room menu, the search
page `#/search` with its one query field, which holds scope, mode, kind, sender and archived rooms as terms of the query
string (unit B1 of the search unification), and its shortcut row, paging, the notices of the client rule, and a hit's
room at its message, or "Back to results" when retention removed it).

| File | Holds |
|---|---|
| `src/wire.ts` | The routes a browser session uses, with the generated DTOs and codecs (`@ponygirls/blabber-api/…` is `blabber/generated/typescript`) |
| `src/api.ts` | The HTTP client: the version header, the actor on every route but `versions` and `whoami`, refusals by `Failure.code` and `Failure.reason`; every answer decoded as one compact Baboon UEBA value and checked against its exact shape (`blabber/api-shapes`), one that is neither the route's result nor a `Failure` an `InvalidResponse` (`invalid-response`, treated as no answer) |
| `src/live.ts` | The one live socket: pings with the shown room, the pong deadline, the back-off and offline, 4401; text closes the connection, a binary UEBA hint that is not exactly a `LiveFrame` of a known kind is read as a `rooms` hint |
| `src/workspace.ts` | The data layer of one credential (account and `Identity.tokenId`): room list, opened rooms, hints, timers, loss of access, the authority epoch, the server's `Retry-After` |
| `src/participation.ts` | The person's part (U16): drafts per room, the frozen act of sending and its retry, join, leave, the read mark, under the mutation epoch the workspace reduces and ends |
| `src/shell.ts` | Who is signed in: the one place that reads the identity, and the workspace of that credential |
| `src/notices.ts` | The notice between tabs that the identity may have changed (a `BroadcastChannel` of the dashboard's own) |
| `src/App.tsx` | The shell's views (booting, unreachable, refused, signed out, signed in), routes (`src/router.ts`) |
| `src/models-view.ts` | The page's one question of the server, whether it has a Models view ("The Models view" below) |
| `src/Masthead.tsx`, `RoomList.tsx`, `RoomPage.tsx`, `Timeline.tsx`, `Roster.tsx`, `MessageBody.tsx`, `Connect.tsx`, `Retry.tsx`, `Composer.tsx`, `JoinDialog.tsx` | The views |
| `src/Moderation.tsx` | The administrator's banner and its switch, the line of P10, the dialogs of the moderation acts (U17) |
| `src/format.ts`, `src/words.ts` | The safe Markdown subset; the confirmed words of wire values, of the outlook line, of the composer's lines and refusals |
| `src/query.ts` | The query language of the search field: tokens, the terms `room:`, `sender:`, `kind:`, `archived:` and `mode:`, the refusals with their ranges, the shortcut row's edits of a draft |
| `src/search.ts` | Search (U18): a query string compiled to the search request (`searchOf`), checks before sending, the modes from `capabilities`, the one retry rule, paging inside the ranking window, the check of an answer against its request, the excerpt; one search at a time under the workspace's authority |
| `src/SearchPage.tsx` | The search page (the mockup of the search unification, page 11: the field and its shortcut row; 9a to 9g, 9i to 9m for results, notices and states) and its words |
| `src/blabber.css` | The view CSS of the confirmed mockup (tokens only) |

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
  been replaced: the socket's 4401 (the signed-out state is shown, then the identity is read; while the person's own
  session change is in flight the page holds instead, see C3 below), a `401` to a workspace read (the same as the 4401:
  only the identity read's answer concludes "signed out"),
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
- **Privileged data and loss of access.** Privileged is what the page shows only by the administrator's role: what was
  read with the switch, and any room of which the account is no member. A `rooms` frame purges it at once (a new
  epoch) when the workspace holds any; nothing privileged is read until an identity read confirmed the role, and nothing
  privileged is shown while that read fails or waits; a workspace without privileged data keeps its view. A room that
  had data or a list entry under the epoch and is lost (`not-found`, or no longer listed) reduces the whole epoch and
  reads the identity again. Every reduction of authority mounts the account outlet anew (the shared module has no
  unmount of its own; it ends the area of an outlet that left the document).
- **The Models view (unit V6 of the embedding models).** The page "Models" is the shared module's
  (`shared/models-web/README.md` is its host contract): which embedding model the server uses, what its index holds
  and how its calls went. Blabber mounts it and draws nothing of it. `index.html` links `/models.css` after
  `/account.css` and loads `/models.js` after `/account.js`; the module finds its outlet, `<div
  data-models-outlet="routed" hidden>`, which `App.tsx` renders after the account's, a sibling of `<main>` under the
  same parent, the same node for as long as it is rendered.
  - *Whether the server has it* is asked once for each signed-in workspace, by one `GET /api/models/v1` with the
    session's cookie and `Accept` alone, as the module asks (`src/models-view.ts`; the resource is no route of the
    contract and is not asked through `Api`). Only `404` means that it has none (a server on a store that keeps no
    readings: `blabber/README.md`, "The Models view"): then neither the entry nor the outlet is rendered. Every other
    outcome (an answer, a refusal, no answer) offers the view, which shows its own state and reads again by itself.
    The question has the module's own deadline for a request (`MODELS_REQUEST_TIMEOUT_MS` of
    `shared/models-web/models-client.js`, 15 s), on the page's clock: a request that nothing has answered by then is
    ended by the page, and that is one of the other outcomes. Until the question has an outcome there is no entry and
    no outlet, and a page loaded at `#models` shows its room list under that address; with the outcome the view opens
    there by itself. Nothing asks again on a timer; a new workspace asks again. A hold has no outlet for it.
  - *The entry* is "Models" in the user menu, in a group of its own before "Sign out", a link to `#models`.
  - *The router* leaves a fragment that begins with `#models` to the module, as it leaves `#account…`, from the first
    load on and while the answer is awaited; once the server is known to have no view, such a fragment is replaced by
    `#/rooms`, as every fragment that is no route (`isForeignHash`, `src/router.ts`).
  - *The document under it.* The module hides `<main>` and says so with the document event `models:route`
    (`detail.open`). While it is open the body is `on-canvas`, also when the page under it is a room, whose split
    shell (`split-shell bb-room`) does not scroll: a view taller than the window scrolls with the document; Back
    restores the room's shell. An account page opened over a room is as it was before this unit: the page does not
    handle the account module's `account:route`, the body stays the room's shell there and the account page is cut
    where the window ends (observed at a window 300 px high: 309 px of page in 252 px, and a wheel scrolls nothing).
  - *What it asks while it is open* is the module's: the summary every 30 s and, where the server has an embedding
    model, the chosen range's history every minute (1 h), five minutes (24 h) or hour (7 d, 30 d); nothing while the
    tab is hidden or the view is left. On a
    `401` or `403` the module says that the session is no longer authorized and dispatches `account:invalidate`; the
    account module then reads its authority, and the page follows that module's `account:changed` as it does for a
    sign-out there.
- **Identity reads without an answer.** Signed in and signed out follow only a definitive answer (an identity, 401,
  403). A read without one (no answer, another refusal, none within 15 s) is read again after a back-off of 1 s doubling
  to 30 s, not before the server's `Retry-After`, and at once on the browser's `online` event; meanwhile nothing old is
  revived. After `rate-limited` or `unavailable` with `Retry-After` no identity read is sent before that deadline,
  whatever asks for it (Retry, `online`, a `rooms` frame, a notice, the end of a credential): what asked meanwhile is one
  read at the deadline.
- **The person's own session change (C3).** A password change, and a reset or invitation link redeemed in the signed-in
  outlet, end the old session on the server before the answer that carries the new cookie arrives, and the module
  aborts the request of an outlet that left the document. While such an operation is in flight, the end of the
  credential, whichever way the page learns it (the socket's 4401, a `401` to a workspace read, a `401` to the identity
  read), ends the workspace at once as always (its data, requests and acts go) but the shell holds: the masthead without
  an account and the same account outlet stay in the document, the page does not conclude "signed out", tells the module
  nothing, reads nothing and sends no act; the identification a notice of another tab or the module's `account:changed`
  asks for waits. A notice of another account or "signed out" during the operation ends the workspace at once and holds
  the same way (a notice of the same account is remembered and clears nothing); the account outlet is not replaced and
  a reconnect of the socket does not make the module re-verify until the operation has settled. Once the
  operation has settled (an answer, a refusal, the module's own request deadline), the hold is over: the page is in its
  ordinary identifying state (with "cannot reach its server" and Retry when the read gets no answer) and identifies once;
  a redeemed link instead reloads the page. Every own operation that settled is followed by one identification, also
  when no hold was entered because the answer came before any sign of the session's end, and it is announced (P9): that
  is how the other tabs learn the new session. A notice that arrives while that read is under way reads again; the
  newest read decides. The page sees the operation only by the module's markup: the submitting form's `aria-busy` in its
  Password section and on its enrollment form, which it sets from the operation's preparatory reads on and keeps while a
  redeemed link reloads the page. Neither attribute is part of the module's host contract; the session cases
  (`tests-browser/session.browser.ts`) pin them. Recorded limits (the shared module is not changed for them):
  - A window focus or the browser's `online` event between the server's end of the old session and the arrival of its
    answer makes the module read the account with the ended cookie (its own re-verification); its `401` tears its area
    down with the request, and the person lands at sign-in although the password was changed or the link spent
    (reproduced in the trial of this design, not by a committed case).
  - A click on Sign out right after a link was submitted, in the same interval (a redemption does not take the module's
    write slot, so Sign out stays enabled), runs the module's sign-out with the ended cookie; its outcome and an answer to
    `/logout` that clears the session cookie can leave the person at sign-in although the link was spent (inferred from
    the module's code, not reproduced).
  - The module's "Password changed." does not stay on screen: the identification after the change gives the new
    credential a new workspace (or, when the answer came first, a reduction), whose account outlet is new.
  - When the module's own request deadline ends the operation without an answer, the person lands at sign-in although the
    server may have changed the password (the new cookie never arrived).
  - Unsent drafts and acts are not kept across the hold: they end with the workspace.
- **Other tabs.** A page announces on the channel `blabber.identity` (no credential, no account data) once, when its
  first identification after the load reached a definitive answer, on the module's `account:changed` and after each own
  session change that settled (above); an identification a notice caused is never announced, unless it superseded the
  read of such an identification. Every session-changing operation of the module either reloads the page (sign-in,
  sign-up, recovery, an enrollment or reset redeemed, also in the signed-in outlet), fires `account:changed` (sign-out) or,
  for a password change, which replaces the session with a fresh cookie in its answer, settles its form. The others end their workspace and read who is signed in: a sign-in that replaced a
  session closes their sockets before its answer delivered the new cookie, so their first read says signed out and the
  notice signs them in as the new session.
- What is read with `othersDirect` (`TimelineView.others` marks what only the switch shows) is never written to
  browser storage: the page writes nothing there but the theme's choice (`localStorage["blabber.theme.preference"]`).
- `rate-limited` or `unavailable` with `Retry-After`: no request of that route is sent before the server's deadline,
  whatever asks for it (a hint, a timer, Retry, the switch, a scroll, a navigation); a read that became due meanwhile is
  sent once at the deadline; the read's error carries the deadline and Retry shows the wait.
- Older history is read until the view is filled or the start is reached, without a scroll; a failed older read says
  so with its own Retry, and only that Retry reads it again (no scroll does), also when the "Direct only" filter leaves nothing to show. A link to a message of the open room
  places the view there, whatever the "Direct only" filter; the plain room's address opens its newest messages, and the
  route follows every change of the fragment (Dismiss replaces it).
- "Reload to update" is shown on every signed-in route once the server no longer serves the page's version.
- An answer that is not the contract's DTO (`invalid-response`) is shown as an answer with an error ("The server answered
  with an error"), not as a lost connection; for the identity read at load too; for a send it is "Not confirmed".
- **Two authorities (P1 as amended).** What the page shows belongs to the read authority (credential, role, switch, a
  room's access). The person's acts (join, leave, say, the read mark, drafts, frozen sends, the Join dialog) belong to the
  actor, the account: they end, synchronously and for good, when the page is confirmed signed out or another account is
  confirmed or announced (`401`, `409 actor-mismatch`, another user's notice); a new credential of the same account keeps
  them (`Workspace.replaceCredential`: what was read goes and is read again). They also end with their room when the room
  leaves the page: the workspace remembers every room this actor had access to (a list entry or data, under any read
  epoch), and a fresh room list without it, a `not-found` or a loss under the epoch takes the room's acts and its Join
  dialog with it, so that no old Retry posts into a later room of the same id; a Join for a room never listed is not
  affected. A `rooms` frame, a demotion, the switch and the loss of another room end none of them. An act's answer only
  settles the act; what it changes in the page is read again under the read authority of that moment, and only for the
  room the page shows. A socket's `4401` still ends the workspace (and its acts) as in U15.
- **The notice between tabs (P9).** A tab announces on `blabber.identity` what an identification of its own established
  (`{kind:"identity", userId, tokenId}` or `{kind:"signed-out"}`; no secret, no name, no role) after its first definitive
  identification since the load and after one the account module's `account:changed` or the settlement of an own
  session change caused, never after one a notice caused. A receiving tab with a confirmed identity ignores a notice of its own user and credential (nothing cleared or
  read), keeps its acts and reads again for its own user with another credential, and discards everything at once for
  another user, "signed out" or a notice it cannot read; a tab without a confirmed identity identifies.
- **One act of sending is one frozen object** (`FrozenSend` in `src/participation.ts`): when the person presses Send, the
  draft's recipients, text and reply link and a `requestId` made then are frozen together; every attempt (the first and
  each Retry) is built from that object alone, so no re-render, room change, reconnect or retry sends other recipients,
  and the server's replay rule (R15) makes it one message, also after an archive or a removal.
- **Settling it (P3, R54).** Each attempt has a deadline of 15 s on the page's clock (`WORKSPACE_TIMING.attemptMs`),
  after which the act is "Not confirmed" with the same frozen request. A success of any attempt settles it as stored. A
  refusal of the first attempt is definite: it puts the message back into the composer only if the composer's revision is
  still the one that send left (every edit and every send makes a new one), otherwise the card stays as "Not sent". An
  act that ever had an uncertain attempt is never put back automatically (P3 as amended): a refusal of its latest attempt
  that the server judges after looking the `requestId` up (a reason the contract defines for `say`: `duplicate-body`,
  `room-archived`, `sequence-exhausted`, `recipient-not-active`, `reply-audience`; R54 in the model's comment of
  `PostRequest`) shows the card as "Not sent" with the reason and keeps Retry with the same `requestId`; any other
  refusal of a retry leaves it "Not confirmed" and names the refusal; a late success of any attempt settles the card as
  sent; "Put back into the composer" (into an empty composer) and Dismiss are the person's explicit actions. No answer,
  an answer of the wrong shape and `unavailable` are "Not confirmed" with Retry and Copy text; closing the tab then asks.
- **A direct draft is never a room draft by subtraction (P2).** Removing the last recipient, or clearing a direct reply
  with nobody preset, leaves a direct draft without a recipient; Send waits until the person picks an active recipient or
  presses "Choose the room".
- **A room id of the greatest length (63 characters).** A label that holds a room id is cut where its row ends and its
  `title` holds the id whole, as the search page's labels (below): the composer's room chip, also as "Choose the room";
  an entry of the masthead's room switcher, whose menu in the narrow layout (up to 720 px) ends where the masthead's row
  does (its minimum of 260 px gives way where the row leaves it less, below 304 px); the switcher's button, which gives
  way where the masthead's row has no room for the current room's id (the row keeps its right padding: the label is cut
  before the row's last control enters it). A dialog that names a room (Join, Remove, Archive, Unarchive) breaks the id
  inside its heading and its sentences instead: the person confirms an act on that room and reads its id whole. Recorded
  limits of the switcher's menu: its bound in the narrow layout is the viewport's width, which includes a classic
  vertical scrollbar, so in a window that shows one (a desktop browser, a page taller than the window) a menu that
  reaches the bound ends the scrollbar's width beyond the row: with a scrollbar of 15 px, 7 px beyond the width beside
  it, and the document overflows by as much while the menu is open; above 720 px the menu starts behind the brand's name,
  whose width no token holds, and is not bounded: with an id of 63 letters "w" it reaches beyond a viewport of 721 to
  869 px.
- **Pacing (P5).** One `Retry-After` deadline per route, the latest outstanding one, set by `rate-limited` and
  `unavailable` alike on every route, reads and acts. Nothing of that route is sent before it, Retry included (it
  shows the wait); an act asked for meanwhile is refused by the page, a read is sent once at the deadline; a read mark
  paced by `429` or `503` stays wanted and is sent when the pause ends and its row is still displayed, also after the
  tab was hidden meanwhile. Recorded limits: a read that is already running when another read of the same route sets
  the pause waits inside its request; a trigger during that wait can give one more read of it after the deadline. The
  identity read (`whoami`, the shell's) keeps its own pause of the same rule ("Identity reads without an answer").
- **The read mark (P6, P7)** moves to the highest sequence below which every message the server returned above the mark
  had its row in the viewport of a visible tab of a joined room (the log's `data-displayed-through`); a message hidden by
  "Direct only" was not displayed, so the mark stops before it. A row only the administrator's switch shows (marked "not
  addressed to you") is neither needed nor a target: the mark is what it would be without the switch for the rows
  displayed. The mark never passes a region the page has not read: it moves only once the loaded rows reach back to it
  (a row at or below it) or the start of the history is reached. One request per room at a time, forward only; a refused
  mark is not asked again for what it covered; the page reads the room list after it (other tabs learn it from theirs).
  After Leave succeeded the page sends no message and no read mark there until a room list read started after the leave
  says otherwise (never a Join's answer); frozen sends stay replayable.
- A `forbidden` to an ordinary act is a refusal of that act, shown with the server's message, and makes the page read its
  identity and rooms again (P8).
- Drafts live in the tab's memory per account and room (kept when the page shows another room); nothing of
  participation is written to browser storage.
- **Recorded limits (P8, P4).** A stored message whose answer was lost is shown twice (once from history, once as "Not
  confirmed") until Retry, because `Message` carries no request id; the page does not guess. Recipients stay in the
  composer after Send. Only active participants can be picked. Leave has no confirmation dialog. Retry is offered without
  a time bound: the server keeps a post's replay record as long as the message (the room's retention), but
  `Identity.limits` carries no such window and the page takes no constant of its own (P4); `RoomInfo.retentionDays` is
  per room and measured from the server's `createdAt` and sweep, not from the page's clock.
- The heartbeat's nonce comes from `crypto.getRandomValues` (an opted-in plain-HTTP origin is no secure context and has
  no `crypto.randomUUID`); a ping that cannot be made ends the socket like a pong that does not come. Each ping has its
  own deadline; a pong answers its ping and every earlier one still awaited.

- **The administrator's switch (rule 9.22).** Offered to an administrator (`Identity.admin`) in the banner "Reading as
  administrator" of a room of which the account is no member (4b, 4c, always shown there, with Join…) and, in a member
  room, as the entry of the room menu's section "Administrator" above "Archive room…" (a `menuitemcheckbox` drawn as the
  switch; choosing it closes the menu); in a member room the banner shows only while it is on (4f, 4j). One value of the
  workspace (`setOthersDirect`), never stored, off at every load and in every new workspace. An administrator's page
  shows a room only once a room list told whether the account is a member of it, so that a room of others never shows
  without its banner. **P10:** a `forbidden` to a read with the switch turns it off at once; if the identity read that
  follows still says administrator, one line says "This server does not allow reading direct messages between other
  accounts; the switch is off." (U17's words), until the switch is asked for again or the line dismissed; after a
  demotion nothing is said. **P11:** after a `rooms` frame with the switch on, the switch keeps the person's choice and
  no timeline is read until the identity confirms the role (the timeline shows its loading state; read without the
  switch it would contradict the banner); the list and the rosters of member rooms are read.
- **Moderation (P1).** Remove (`detach` by handle; the roster's row menu and the identification popover, for the
  account's own participants and, for an administrator, any active participant but the person), Archive and Unarchive
  (`archive`; the room menu's section "Administrator", Unarchive… also in the archived room's composer) are the
  person's acts (`Participation.detach`, `archive`): sent once per confirmation, ended with the actor or the room, paced
  like the other acts; their answer settles the act and makes the page read the list and the shown room again. The
  server decides whether the actor may; a refusal is shown in the dialog (classified by `Failure.code` and
  `Failure.reason`, the server's message shown) and makes the page read its identity and rooms again (P8). A dialog
  holds its act (room, participant) from its opening and is open only while the control that opened it would be offered
  now, for the same thing, by what the page renders now: Remove while the roster the page shows for that room has an
  active participant of the same handle, kind and, for an agent session, `agent.sessionId`, on a row that offers it to
  this identity; Archive and Unarchive while the page shows that room to an administrator and its archived state is the
  one the act changes. When that stops being true the dialog closes, whatever it shows, and never comes back by itself;
  an act already sent is not cancelled (its request completes; the next roster or list read shows its result). After
  Escape or Cancel the focus returns to the control that opened it (a row's action trigger for the row menu). Recorded
  limit: `detach` names a handle, so between the page's last roster read and the server's execution the handle can
  change hands; the contract's types are frozen. Its remove words for a person are U17's (the mockup words only
  an agent session's removal).

- **Search (U18; design 8.5, 8.8, 9.8; R37 to R48; the query string: unit B1 of the search unification,
  `docs/drafts/20261204-1930-search-unification.md`, section 6).** One field holds the whole query, on the search page
  and in the masthead: the search text and, as terms of the same string, what the form's separate controls chose before
  (`src/query.ts`; Manure's flat dialect cut down, `manure/docs/query.md`, "Quoting and text"). **The dialect.** Tokens
  are separated by white space; a token is a JSON string in double quotes or a run without white space and without a
  double quote, and a term may quote its whole value (`sender:"alice"`). A bare token that holds a colon is a term
  `name:value`, its name read in any case, each name at most once: `room:<room id>` (R28's syntax),
  `sender:<account id>` (R46), `kind:room|direct`, `archived:true|false`, `mode:lexical|semantic|hybrid` (closed values
  lower case, exact). Every other token is search text: those tokens joined by one space in their order, a quoted one
  in its raw spelling with its quotes. Nothing is taken as text silently and no term is ignored: an unknown name (the
  refusal says that text holding a colon goes into quotes, `"error: timeout"`; the name is judged before the form of its
  value, so a word with a colon gets this hint whatever follows the colon), a second term of a name, an empty or
  invalid value and a malformed JSON string (not closed, no JSON, half of a surrogate pair, a double quote inside a
  word) are refusals before anything is sent, the first in the string; on the search page its range is selected in the
  field (not for a refusal of the masthead's field, whose text is another field's). **The request** is the
  `SearchRequest` the form sent, member for member: `query` the search text; `mode` the term's, else automatic (below);
  `room` the term's, else every room of which the account is a member; `direct` true for `kind:direct`, false for
  `kind:room`, else not set; `sender` the term's; `includeArchived` true exactly for `archived:true`. The server refuses
  a blank text (R37), so a string of terms alone is refused by the page, in words that say attributes alone are not
  searched. **The shortcut row** under the page's field only edits the draft, through the same reading of its tokens:
  "This room: <id>" (where the page has an origin room) and "All my rooms" set or remove the `room:` term (exactly one
  is left, in place of the first or put first; a token with an open quote is never rewritten) and are shown pressed by
  what the draft holds; an administrator's chip follows them while the draft's one `room:` term names a room that is no
  member room (a label that holds a room id is cut where the row ends; its title holds the id whole); an inserter per term puts `name:` at the caret (at the end of a token the caret is inside, with the
  spaces needed) and the caret after it, or, when the draft holds a term of that name, inserts nothing and selects that
  term's value; "Query syntax" opens the dialect in short. While the field is disabled (offline) the scope buttons and
  the inserters are disabled too. A search runs when the person presses Enter (or Search), never while they type and
  never by an inserter. A scope button pressed after a search was made (or refused), and a result's own buttons
  ("Include archived rooms" and "Search all my rooms" of an empty result, "Search all my rooms" of a room that cannot
  be searched; they edit the draft's `archived:` or `room:` term), submit the draft as it then stands, exactly as Enter
  does. The masthead's field searches its string as typed (without a
  `room:` term every room of which the account is a member); a room's menu ("Search this room") and "/" on a room page
  open the search page with the draft `room:<id> ` and the caret after it (choice 10, view 9b; "/" in the composer or
  any other editable control, or inside a dialog, types or does what it does there); a search page shown without a
  search made has the focus in its field (after the room's menu and "/", and when the address or a refused submission
  from the masthead's field opens it); where the focus is after an accepted submission from the masthead's field is
  not guaranteed.
  Checks before sending: the dialect's refusals, then the contract's fixed bounds (a search text of 1 to 2,048 UTF-16
  units, without NUL; `limit` 20 of at most 50; an offset below the mode's remembered `rankingLimit`; the mode and the
  kind offered by `capabilities`, read first when they are not fresh); a refused search sends nothing and changes
  nothing but the refusal shown: the page on screen is not replaced and its request not cancelled until a submission
  passed every check,
  also from the masthead's field. **A page belongs to the search that made it:** each page holds the
  checked, immutable description of its search (the query string as typed, which the field shows for it, and what it
  compiles to: search text, scope, kind, sender, mode, archived rooms); its labels, an answer in flight for it, Next,
  Retry and its restart in a new epoch use that description, never the field's draft, and an answer is written only
  into the page it was asked for. The modes come from `capabilities` (read when the page is
  shown, before any search request when older than five minutes, a page's request included, whose ranking keeps its
  mode, and again for the retry of an `unavailable`); without a `mode:` term the mode is automatic: Hybrid when it is
  listed for the kind asked for (`directModes` for `kind:direct`, `modes` otherwise), else Lexical with the fallback
  notice; a `mode:` term is never replaced, and one the capabilities do not list for the kind is refused before sending. One retry rule, by `Failure.code` and `Retry-After`: an `unavailable` waits the route's pause (P5, the
  workspace's one code path) and is retried once with the capabilities read again; an automatic first page asked in
  another mode is retried as Lexical when Lexical is offered, with the fallback notice carrying the answer's message (as
  the extension does, design 10.3); an explicit mode and a later page keep their mode. Whether a request starts a
  ranking (a submission) or moves within one (Next, Previous, also to the first page) is recorded with it and kept by its
  Retry and its restart: only one that starts an automatic ranking falls back. The two fixed
  texts and R44's are shown, never parsed. Every request carries `othersDirect: false` (N40's reach), whatever the
  switch. An answer is checked against its request (mode, count scope, at most `limit` hits, Chat only, the named room,
  the kind and sender asked for, no message between other accounts, no duplicate, the chunk inside the body) or is an
  `invalid-response`. An excerpt is the hit's chunk as plain text (it can begin or end inside Markdown), at most 240 UTF-16
  units around the first word of the search text, cut on character boundaries, the search text's words marked; a quoted
  token is looked for as the string it stands for (its words, without its quotes and escapes), while the request
  carries its raw spelling. **Held apart:** an
  administrator's search in a room the list does not show as a member room is privileged (rule 9.13.7), by the
  membership as the page knows it now, the same answer for "is something privileged held" and "must this page go": a
  `rooms` frame purges its hits, counts and `pending` at once and it is read again only once the identity confirmed the
  role; every reduction discards what the search read and reads it again (after a demotion the room answers
  `not-found`); both happen before any read of the new authority starts and before anybody is told; every authority
  transition (a purge, a reduction, a loss, a replaced credential) tells its subscribers once, when its synchronous part
  is complete; it ends with the workspace (sign-out, another account). An answer of an epoch or of a search that is no
  longer current is never applied. An accepted answer of a named room is a read of that room under its epoch. A named
  room's `not-found` is a loss of the room (rule 9.13.8): the workspace's handling of a lost room, which reduces the
  epoch for a room listed or read under it; the search page keeps its refusal and does not ask again by itself. The
  labels are the page's: the number of rooms of an all-my-rooms result is the room list's when the search was made
  ("in your rooms" without one), and the administrator's notice follows the result page's scope (the draft's scope has
  its chip). The list's foot follows `countScope`: a ranking mode's result that reaches `rankingLimit` ends with "End of
  the candidate window"; one that ended before it ends the list. The query and the results live in the tab's memory: not in the address (`#/search` alone), not in
  browser storage. A hit opens `#/room/<room>/m/<seq>`; when the message is gone there, the room page says that retention
  removed it, with "Back to results" (9g, N16). The marker of the opened hit belongs to the search's state and goes with
  it at a purge, a reduction and the end of the workspace; the address the person opened stays (the browser's history
  keeps it anyway), and nothing read from the server is shown for it once the authority is gone (the room page's rule).
  Recorded limits: reloading the page forgets the search. An input method's composition has
  no handling of its own in the field or the row. A `rooms` frame during the wait of a failed automatic first
  page starts that search again as a first attempt, so one more Hybrid request (after the deadline) can precede the
  Lexical retry: no request before a deadline, no wrong result (RETRY-ACROSS-EPOCH, declined). The freshness of the
  capabilities is checked when a search is asked for, not again after a pause it waits for: they can be older than five
  minutes by the length of that pause (CAPS-AFTER-PAUSE, declined).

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
service's sessions (its answers can be held after the service acted, as a sign-in's comes after the replaced session's
end; where a case asks for it, it also answers the policy, the profile, the administrator's users and one reset link). The service keeps its production heartbeat (30 s), which the browser answers itself. Every
context's clock is paused (Playwright's clock is the context's, shared by its tabs); `advance` moves the service's clock
and every context's in one-second steps
and after each waits until every live connection is quiet: each control ping of the service has the browser's pong,
confirmed received by the service through a control ping of the harness that the bridge answers in order, and each ping
of a page that reached the harness has its pong delivered, and nothing is in transit between a page and the harness:
every text frame a page's socket sent (Playwright's record of the page's socket) has reached the harness's connection
for it, every frame the harness passed has been received by the page's socket, and a connection that ended has ended in
the page. A heartbeat is asserted on one tab's current socket (`probe`: a pong to the ping of the step under test) and
then as the page itself observed it (its connection popover: answered 0 s ago). Messages are found by their sequence; no failure prints a message's text, an input, a cookie or
a secret.

The person's own session change (C3) and the identity read's pause: `tests/shell.test.ts` drives the shell's logic with
an own operation the case starts and settles (`OwnSwitch` in `tests/support.ts`, told in a microtask as the page's
observer is): the hold for each way the credential's end is learned (4401, a workspace read's 401, the identity read's
401), the identification after an operation that settled before any sign of the end and after a refused one, notices
during the operation and during the read after it, and the pause after `rate-limited` and `unavailable` for each
trigger alone and all together. The Chromium cases `session.browser.ts` hold both orders of a password change and of a
reset and an invitation redeemed in the signed-in outlet, each with a second tab, live sockets and real cookies (the
harness's `answerFirst` lets the case end the old session after the answer); the room page, its timeline and its roster,
mounted in the submitting document, are checked to have left it during the hold. Also: a session ended with nothing in
flight, a refused change, an answer that never comes (the module's request deadline is `AbortSignal.timeout`, which
Playwright's clock fakes: the context's clock drives it, with the module's own `ACCOUNT_REQUEST_TIMEOUT_MS`), and
`account:session`, which the page no longer listens to.

Search (U18): `tests/query.test.ts` holds the query language as tables of cases, without a service: what a string
holds (every term alone and combined, names in any case, quoted values, quoted text, the order and spacing of the
search text), each refusal with its range and its words, and the shortcut row's edits of a draft (the scope buttons,
"Include archived rooms", the inserters; drafts that hold the term already, several of it, or a malformed token).
`tests/search.test.ts` compares the request a query string compiles to, member for member, with what the form's
controls sent for the same choice, and runs the workspace's search through the bridge, against the contract world's service
(Lexical only, no embedding endpoint) and one whose modes the case sets and changes (`tests/search-world.ts`): what the
service received for every search, the checks before sending, the modes, the retry rule on a first and a later page,
the pause for every trigger (the page's requests timed on its clock), paging to the window, R39 and R40, the privileged
search across a `rooms` frame and a demotion with an obsolete answer delivered despite the abort, answers checked
against their requests, the excerpt and the view's words (the field with the string as typed, the shortcut row and
its pressed buttons, the administrator's chip beside them, the row disabled with the field, a refusal's words, the
excerpt of a quoted phrase, the labels of a room id of the greatest length); a page
bound to its search across a refused submission (hits
on screen, an answer in flight, Next, Retry, a new epoch), the order of the purge and the reduction (the first notice of
the new authority), a search's `not-found` as a loss, the Lexical retry of an automatic first page, stale capabilities
before a page request, the opened hit's marker, the foot of a full candidate window, and `Search` alone with answers
delivered whenever the case wants (an answer is written only into its own page); the last fixes: a member room's
search purged by the membership at the frame, one notification per authority transition (a loss, a replaced
credential), a named search's room read under its epoch, a refusal of the mode for the kind (also after reading the
capabilities), Previous and its Retry in the ranking's mode, the foot of a result that ended inside the window. The Chromium cases `search.browser.ts` hold the exit check of
U18 and of the query string (the page of the unified search's mockup with the request the form sent, a refusal shown
without a request and its range selected in the field, "Search this room" and "/" with the room's term as the draft, a
scope button before and after a search, an empty result's buttons with a draft that differs from the page's search, the
row by the keyboard with the syntax popover, a quoted phrase's hit with its words marked, the page at 390 px, also with a
room id of the greatest length, without
horizontal overflow; a search with results, the `kind:` term, the fallback notice without an endpoint and `mode:` terms
the server does not offer, paging to the window of a
contract-shaped answer, an `unavailable` on a later page retried in its mode, a jump to a message and to one that is gone,
N40 from the room and the masthead with the switch on, the taking back after a demotion and sign-out with the storage
audit, an answer after the demotion not painted, "/" on a room page, a blank masthead query with results on screen, the
number of rooms of a result across a change of the list, the administrator's notice of a result against a refused
draft); every search and retry there compares the whole
request the service received (all but the query) and the exact number since just before the person's act.

Moderation and the administrator's views (U17): `tests/moderation.test.ts` (the acts through the bridge with what the
service received, P1 across read epochs and the actor's end with an answer delivered despite the abort, P5, P10, P11
with the identity read held and an obsolete privileged page delivered despite the abort); the Chromium cases
`administrator.browser.ts` (views 1k, 4b, 4c, 4e to 4j, N39, one state per page, and the taking back in a member room
and in a room of others after the switch goes off, a demotion by a `rooms` frame, a `forbidden` answer and `whoami`,
another account's sign-in, sign-out, a late page; P11), `moderation.browser.ts` (7d, 8a to 8c, R11's repeat, the
service's refusals, a dialog that cannot be retargeted and closes with its opener, the focus after it) and `refused-switch.browser.ts` (P10, a world whose service
refuses `othersDirect`). The harness can withhold `rooms` frames (`dropRooms`: a role change the page learns only from
an answer); a case holds a page's request with Playwright's routing
(`holding` in `scenes.ts`; `handOver` accepts a failed hand-over only of a request the page aborted, as the browser
recorded it). A page's routes are removed once, where the scene ends, with Playwright's waiting removal
(`unrouteAll({ behavior: "wait" })`: no handler is dispatched to any more, the invocations still running finish, then the
interception ends); `page.unroute` cuts off an invocation still running, which then fails its hand-over. A case that only
needs its handler to stop interfering leaves it or switches it to pass-through (a released `holding` passes everything
through); the removals that remain inside cases each follow the one request they served. Recorded limits: the Retry
cases "1e: loading; 1f: …" (`rooms.browser.ts`), "2c, 7f: loading; 2j: …" and "a refusal that is not a Failure of the
contract …" (`timeline.browser.ts`) can pass without the Retry having caused the successful read when the socket's
resync is late and a further automatic read is queued, because scenes do not start from a settled page (a possible
follow-up for the harness); and when a case's body fails, the scene closes without the waiting removal, so a handler
still in its fetch can report a second error after the case's own.

Participation (U16): `tests/participation.test.ts` runs the workspace's mutations through the bridge, with a transport
that loses the answer after the service acted (an uncertain send) and `heedlessFetch` (obsolete answers delivered despite
the abort); `tests/participation-review.test.ts` holds the rulings P1 to P8 and R54 (held answers across a `rooms`
frame, a demotion, the loss of a room, attempt deadlines, refusals of a retry, pacing, Leave); `tests/participation-epoch.test.ts`
runs `Participation` alone with answers the case delivers whenever it wants, also after the abort, and counts every
effect of an applied answer (helpers: `tests/participating.ts`). The Chromium cases (`composer.browser.ts`,
`participation.browser.ts`, `rules.browser.ts`, helpers in `participants.ts`; the storage audit and `redacted`, which
keeps a typed text out of Playwright's failures, in `scenes.ts`) read what was sent from the service: its log of `say`
requests (recipients, reply link, request id) and its own record of the room ("one message" is the service's count).

The Models view (`models.browser.ts`, `tests/models-view.test.ts` with the question's deadline on a clock of the case,
`tests/router.test.ts`). The in-memory service has no such view, as a server on a store without readings: it answers
the path `not-found`. Where a case's server has it, the page's origin itself answers `/api/models/v1` and its
histories with **example answers of the shared plane**
(`shared/model-http/src/test/resources/models-answer-examples.json`, the file the plane's own suite holds its answers
to; `World.models` in `harness.ts`): 401 without a live session, the named example, a refusal, or no answer. So the
Chromium cases hold the mounting and not what a server measures: a server without the view (no entry, no outlet, one
question, `#models` replaced, set later or loaded first); a question that is never answered (held by the case; the
page's clock moved to the deadline: before it the room list under `#models` without entry or outlet, at it the entry,
the outlet and the view opened on what the server answers the view); 503 and no answer (the entry all the same, the
view's own notices); a server without an endpoint (the confirmed page "Not configured: word search only", the entry's
group, no request for a history); a declared model (the card, the index line in messages, the range and the calls, six
tiles and four charts drawn, no choice of a model); navigation (a first load at `#models…`, the scroll position kept
across the view and Back, and across the view, an account page and the brand's link, which holds only in the order of
the two modules' scripts in `index.html`; the document that scrolls over a room at a low window, the outlet the same
node, sign-out); and the shared module's own scenario (`shared/models-web/tests/e2e/view.mjs`, `modelsViewFlow`) in
Blabber's page. In the two cases that draw the view, nothing in it carries a `style` attribute and the page reports no
violation of its content security policy. The view draws its plots in an animation frame, which the paused clock holds
back: such a case runs the clock for a frame first. **Where the page meets a real server's answers** is the
integration driver's scenario `models-view` (`blabber/integration/README.md`, part C), which runs alone as the check
of the mounting (`blabber/integration/run.sh models-view`): the packaged executable with the scripted embedding
endpoint behind the rendered proxy. After its setup (the server ready, the page open) one bound of 90 s is around all
it checks: one round of its own calls (the view's reading of the current minute, three posts, one search by meaning)
that lies wholly within one minute of the clock, or the scenario fails; then, once the server's loop has written that
minute at its boundary, the point of exactly that minute in the view, with exactly the round's one call of the
queries' client more than before the round. It is run by hand and on the landing tree of a change of the mounting, not
by a flake check. What the server answers and to whom is `PostgresModelsMountSuite`'s (`blabber/README.md`, "Tests").

A room id of the greatest length (`layout.browser.ts`): at 390 px the member's room page does not overflow sideways with
the composer's room chip nor with "Choose the room" of a direct draft without a recipient, the chip inside its row's
content box with the whole id in its text and title; with the room switcher open the document does not overflow either,
the menu inside the content box of the masthead's row and the room's entry inside the menu's, also at 300 px on a room's
page, where the row leaves the menu less than its minimum; the Join dialog (also with a refusal that names the room),
the Archive dialog and the Remove dialog, at 390 and at 1440 px, are not wider inside than their box and not scrolled
sideways, the id wrapped whole; at 721 px, the narrowest wide layout, the masthead's row on the room's page is not wider
than its content box, the switcher's button with the id in its title and the account button inside the viewport. Every
label that is cut is one line that ends in an ellipsis (the computed `text-overflow`). Like every browser case these run
in a viewport without a classic scrollbar (Playwright hides scrollbars in a headless Chromium).

What this test double does not exercise: the real server and its account transport (the account plane answers
sign-in, sign-out and the degraded account read, and where a case asks for it the policy, the profile, a password change,
the administrator's users and the redemption of one reset and one invitation link: no other imperative accounts,
two-factor, token issue or revocation, or indexing, and none of the shared module's transport and authority checks of the account plane),
the proxy of the Home Manager server module (its headers, the 421 for a foreign host name; the separate check
`blabber-proxy` covers it), and the real server's heartbeat (the in-memory service's is the production interval); search by meaning as the
server ranks it (since C6 the in-memory service, where a case serves Semantic or Hybrid, counts as the shared retrieval
library does over the contract suite's scripted vectors: Semantic the nearest embedded messages in scope up to a leg's
window of 1,000, Hybrid the distinct union with a lexical leg that matches by substring, `pending` the messages held
unembedded; it answers the whole body as the chunk, has no indexing preference per sender, does not pin the cap of
Hybrid's lexical leg and is no oracle for Hybrid hits or capped rankings; `blabber/contract-suite/README.md`, "Limits of the
in-memory service's search by meaning" and "For the dashboard"; the page's chunk offsets and pending notice are covered
by Node cases on its own excerpt and view, not by a server; the in-memory service matches each piece of the query
between white space by substring, so it is no oracle for the server's reading of a quoted text as a phrase); the Models
view's answers as a server computes them (the cases answer from the shared plane's examples; above). An
end-to-end browser run against the real server belongs to the integration unit.

Checks: the package `nix/pkg/blabber/web.nix` (type check, build, Node cases gated through JUnit) and
`nix/tests/blabber-browser.nix` (the Chromium cases, gated through JUnit), both members of `verify-blabber`; the proxy
of the Home Manager server module (its headers and the 421 for a foreign host name) has its own check, `blabber-proxy`.
The Connect case runs the page's storage command in a pseudo-terminal through `python3`'s `pty` module (present in the
development shell and in the package's build). Not covered here: real devices, Firefox, Safari, screen readers and IME.
