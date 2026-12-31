# Reins: what a connection can do

Reins is a live relay, not a second inbox. The Pi host owns every answer, user action and prompt. The server knows which bridges are connected and holds messages in transit. Of a connected session it also holds what the session announced of itself and its recent messages, in memory and for as long as that one connection lasts. It has no history database, offline delivery or replay. A project can remain available through another bridge on the same host after a particular session has closed.

The server is trusted. A compromised server can send instructions to every enabled session, including through answers to questions, and can read the recent messages of every connected one. Pair Pi only with a server trusted to that extent. This is not end-to-end encryption between a browser and Pi. Both public transport and tailnet transport require HTTPS and application authentication. Never expose the loopback HTTP listener to untrusted clients or let an untrusted process serve the gateway control socket.

## Identity and transport

```text
Pi on host A ── WSS · bearer ──┐
Pi on host B ── WSS · bearer ──┤ direct TLS proxy ───┐
Browser ─ HTTPS/WSS · cookie ──┘                     │
                                                     ├── loopback http4s ── account service
Browser ─ HTTPS/WSS · cookie ── tsnet node ──────────┘         │             live BIO relay
                                  │                             │
                                  └─ Go gateway ─ private Unix socket
```

- The direct reverse proxy and the gateway are alternative transports. The private HTTPS endpoint verifies its own external host and origin before forwarding the canonical origin. Neither the network address nor a Tailscale identity authenticates an operator. Log in separately on each domain. Browser credentials are host-only. A Pi API token is not a browser credential.
- `/api/account/v1` is the [shared HTTP account protocol](../shared/service-auth/README.md#account-http-protocol-v1), including configured accounts, opt-in runtime accounts, TOTP when required and revocable API tokens. Reins does not index inboxes or prompts.
- Each upgrade authenticates to **one** account. Neither a frame nor the request body may select the owner. Every incoming action and outgoing delivery checks the credential again. Periodic checks also retire idle connections. Revocation does not undo an action that has already been accepted.
- `POST /api/v1/network` takes a Baboon `NetworkRequest` and returns `NetworkStatus`. Browser only, exact origin and `X-Account-Actor`. The controls are `Status`, `Connect` with a one-time Tailscale auth key, and `Disconnect`. HTTP 409 means a node already exists. On a lost response check status rather than repeating the operation. A `Failed` status names in `failure` why the enrollment failed, when [the gateway](tsnet/README.md) gave a reason this server knows; with `Refused`, `detail` holds the coordination server's own words. The gateway receives the account's opaque actor as its node key, never a user-provided path, host to proxy, or account name.

## Live protocol

The wire authority is [reins.baboon](models/reins.baboon). The service advertises `current` and `minimum` in `VersionInfo` at `GET /api/versions`. For structured HTTP requests, including this probe, send `Accept: application/x-baboon-ueba`. A structured request body requires the same `Content-Type` without parameters. Each body contains one compact UEBA value. A wrong Accept gets 406; a wrong body type gets 415. Network failures are status-only. The account SSO callback remains a browser navigation.

Both WebSocket endpoints require the exact `reins.ueba.<version>` subprotocol. Browser clients additionally offer `actor.<actor>` from the account response as their second protocol; the server selects the first only if the second names the actual cookie owner. The actor is a public account binding, not a secret. Revalidate the account before reconnecting. Never put a credential in a URL or subprotocol.

One compact UEBA `ClientFrame` or `ServerFrame` per binary message, at most 1 MiB. No outer type metadata. Text messages, trailing bytes, unknown alternatives and invalid UTF-8 are rejected. The relay also rejects NUL in incoming `ClientFrame` text, including nested fields. Check the discriminator as well as a reply's correlation id. This replaces the text protocol without fallback; upgrade server, gateway and clients together. The relay has no persisted frames to convert.

| Sender | Frame | Meaning |
| --- | --- | --- |
| Bridge, `/api/v1/bridge` | `Publish` | Announce the session and enabled capabilities; repeat on status, name or inbox changes. No transcript or inbox body. Host, session id and project key cannot change on a connection. See [a session's announcement](#a-sessions-announcement). |
| Bridge | `Transcript` | After `Publish`. `reset` replaces the tail the server holds for this connection, as on a move to another branch; otherwise the entries extend it. An entry has at most 8,000 UTF-16 units of text, 128 of label and 64 of time, and no control character but tab and line feed. |
| Server → browser, `/api/v1/browser` | `Roster` | Replace the previous roster, including on initial connection. Collapse inboxes by project key, never by display name. Changes in `inboxVersion` invalidate a prior read. |
| Browser | `Watch` | Name the one route whose tail this connection wants, or none; it holds until the next `Watch`. A route that has left has no tail to send. |
| Server → browser | `Transcript` | The watched route's tail: first all of it in one frame (`reset`), then what is added. `reset` again means: what follows replaces what was sent. A session that has sent nothing reads as an empty tail. |
| Browser | `Call` | Strictly increasing positive id on this socket. `Target.Project` for inbox commands; `Target.Session` for a prompt or a name, using the exact current route. |
| Server → bridge | `Dispatch` | Single command and a fresh ticket. Only that connection can finish it. No alternate recipient after dispatch. |
| Bridge | `Finish` | Return the result for this ticket. Late replies to expired calls are discarded. |
| Server → browser | `Reply` | Result sent only to the requesting browser with its original call id. |

A bridge's project key represents the host's selected inbox store and canonical project identity. The optional PostgreSQL store supplies its own persistent database UUID. The relay never opens that database. When sharing starts, SQLite records a random store ID once. Bridges to the same file use it together with filesystem identity, host, path and project; switching stores needs a new connection. Fully cloned machines retaining every identifier must have distinct hostnames before pairing. The key is not a credential.

**Restoring an inbox:** stop the Pi processes using that database, close remote views and restore to a fresh file before restarting. Never overwrite the existing inode in place: a rollback can retain the store ID and file identity while reusing an old item number and revision for a different question. A session route is random and changes on reconnect even for the same session id. Never silently retarget a drafted prompt. The server makes pending calls and rosters private to one owner; even an administrator cannot select another account through these endpoints.

## Results and interruption

- `ListInbox` returns paged summaries; `ReadItem` gives full detail. `UpdateItem` carries the revision actually reviewed, including for follow-ups. A `Conflict` must lead to a fresh read and user reconciliation. The local inbox's own delivery rules apply; saving an answer does not prove that the originating model saw it.
- A plain `Prompt` can be offered to an idle Pi or handed to its in-process follow-up mechanism when busy. `Submitted` is not proof of execution or persistence. It is never a remote shell or a Pi command channel.
- `Rename` gives one session a name, and with an empty name takes its name away. A name is one line of at most 256 UTF-16 units. It is not a prompt and reaches no inbox, so every listed session takes one, whatever it shares; sent to a project it is `Offline`. `Renamed` carries the name Pi set, which is the one sent without the space around it. The bridge announces the name before it finishes the call: no roster after the reply has the old one. A rename that is repeated leaves the same name; Pi writes each one down.
- Before dispatch, a vanished target is `Offline`. After dispatch, a missing acknowledgement is `Uncertain`. A lost browser connection can also leave the result unknown. Re-read the inbox or inspect Pi before taking further action. Neither reconnects nor timeouts replay prompts or answers.
- Calls expire after 30 seconds; the next activity or heartbeat collects expired calls. An overloaded bridge can return `Busy`. A browser that stops consuming results is disconnected rather than accumulating an unbounded outbox.

## A session's announcement

- `Publish` says who runs the session and where: `host`, `user` (the OS account, empty where the system has no name for it) and `cwd`, written from that user's home as `~` where it is that home or lies below it; a home that is the root directory shortens nothing. A directory longer than 1,024 UTF-16 units keeps its end.
- It says what the session is called: `name`, the name given in Pi or from a browser, or empty; and `firstMessage`, the beginning of its first prompt on one line, or empty before that prompt. The bridge sends at most 160 units of it and nothing else of the prompt. Pi lists its own sessions by the same text.
- `startedAt` is when the session was created. `since` is when it began to work while `busy`, and otherwise when it came to rest: the end of its last run under this bridge, before the first such run the time of the last prompt or reply on its branch, and for a session in which nobody spoke yet its creation. It is absent where that time is not known: a run that has not yet said when it began, or a journal that does not date its last message.
- Each of these is one line without control characters: at most 256 units, 1,024 for `cwd`, 64 for a time. An announcement that breaks a bound ends the connection.
- The server holds the newest announcement of a connection in memory and drops it with the connection. Only browsers of the same account are sent it, in the roster.

## Recent messages

- A tail is the newest entries of one connection's session: at most 200, and at most 256 KiB of text (UTF-16 units). Older entries are dropped as newer ones arrive. The bridge chooses and shortens what it sends: finished messages of the current branch, with tool calls and their output; never the system prompt, images or what Pi hides. A reply that is still being written is sent when it is finished.
- The server keeps a tail in memory only, under the account and the route of the connection that sent it. Closing that connection removes it at once. Nothing of it survives for the session's next connection, which sends its tail again.
- Only browsers of the same account can read a tail, one route per browser connection; a bridge cannot read one. A reader that falls behind what the tail still holds is restarted with `reset` instead of being sent a tail with a gap.
- A whole tail fits one frame, so a reader never holds half of one: without control characters, 256 KiB of text with its entries stay below the 1 MiB frame limit in either direction. A `Transcript` before `Publish`, or with an entry that breaks a limit, ends the connection.
- If the bridge cannot read its session's journal, it replaces the tail with an empty one and reads again from the start; the inbox and prompts go on.
- An account can have 64 bridges, so its tails can hold about 32 MiB at most. No limit spans accounts: give the server memory for the accounts it has.
- The model has one version and no path for an older peer. A Pi offering the old subprotocol is refused at upgrade, before it can announce itself. Restart Pi to load its new extension.
