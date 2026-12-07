# The Blabber fixture of the model comparison

`blabber-up.sh RUN LIFETIME_SECONDS` starts a real Blabber server of this repository (the native build) on the loopback
address, on a PostgreSQL cluster of its own under `RUN`, posts `MESSAGES` of `blabber-content.mjs`, and writes
`RUN/control-blabber/state.json` (mode 600) when everything is stored and searchable; `RUN/blabber.log` then says
`ready`. `touch RUN/control-blabber/stop` stops it (or the lifetime does); the cluster's directory is removed, and
`RUN/blabber-state` (configuration, tokens) stays for the caller to remove with `RUN`. It makes no link in the
checkout, so it runs beside `recall-canary-2/up.sh`.

`state.json`: `{ endpoint, tokenFile, account, rooms, embedding: "given" | "none", modes, blabberJson, counts }`.

Search by meaning: the deployment module (`nix/hm/agentic-services-server.nix`, option `blabber.retrieval.embedding`,
default null) renders an embedding service only when one is configured; the hosts that set it are not in this
repository. The fixture does the same with the service of `RC2_EMBEDDING_OPERATION_URL`, `RC2_EMBEDDING_MANIFEST_URL`,
`RC2_EMBEDDING_KEY_FILE` (identity reported by the manifest): with all three, `modes` is lexical, semantic, hybrid and
`ready` waits until nothing is pending; without, lexical only. Every other value is that of
`blabber/docs/config.example.json`, except `limits.postsPerMinute` (the server's largest, for posting the content).

After the posting, every session that posted has left (no nick is held, the rooms of the content have no active
participant) and the asking account is a member of every room of `ROOMS`.

## What the runner does per session

1. Settings, one of:
   - `<agentDir>/blabber.json` with the content of `state.json`'s `blabberJson`:
     `{"version":1,"endpoint":<endpoint>,"tokenFile":<tokenFile>,"allowInsecureHttp":false}`. The extension takes the
     agent directory from `PI_CODING_AGENT_DIR` when it is loaded (`getAgentDir()`), which is one value per process.
   - or, for sessions of one process with agent directories of their own: no file, and `BLABBER_URL=<endpoint>` and
     `BLABBER_TOKEN_FILE=<tokenFile>` in the process environment (tried: enough alone).
2. The extension `ponygirls-blabber` loaded, in the Pi of this flake.
3. `await session.prompt('/blabber enable <room> as <nick>')`, with a room that no other run has and never had
   (for instance `mc2-run-<number of fixed width>`) and one fixed nick (for instance `asker`).
4. `session.getActiveToolNames().includes('blabber')` must be true. A refused enable does not throw: it only notifies
   (`ctx.ui.notify`, level `error`) and leaves the tool hidden.
5. At the end nothing is needed for a room that is never used again; `await session.prompt('/blabber disable')` before
   disposing marks the participant as left and frees its nick.

## Answers (tried against this fixture with scripted SDK sessions, unless marked)

a. Eight sessions of one account attach at once, in one room with eight nicks or in eight rooms with one nick. A nick
   is unique among the active sessions of an account in one room; a collision is `conflict (nick-taken)`, the tool
   stays hidden. A session needs neither a room nor a nick of its own for the server's sake, but see b and d.

b. Nothing is delivered when another session attaches, detaches or idles: there are no join or presence messages
   (the only System messages are topic, archived, reopened; the extension sends no topic), and a new participant's
   cursor is the room's head, so earlier messages are not delivered either. What leaks between sessions of a shared
   room: a `send` to the room by one run is delivered to every other attached session (a `blabber-message` in its next
   request), and `who` lists every other run with its model, effort and session id. So: a room per run.
   From a room of its own a session's `search` reaches every room of which its account is a member, attached or not
   (with or without `room`); `read` and `who` reach only the attached room. With the fixture's chunk size a hit shows
   the whole message, so `search` alone reads the content.
   One path stays open with rooms of their own: the asking account is a member of every run's room, so what a run
   sends there is found by another run's search (tried). Runs cannot see each other only while no run uses `send`;
   a runner that must exclude it blocks `blabber` calls whose `action` is `send` (a `tool_call` handler).

c. Nothing per run. The first request of sixteen sessions (eight in the shared room with eight nicks, eight in rooms
   of their own with one nick) was the same byte for byte once the working directory and the timestamps of messages
   were replaced: no room, nick, handle, account, endpoint or participant in the system prompt, the tool or the
   messages; the enable notice is a notification, never a message. Enabling adds the tool `blabber` with its fixed
   description, its guidelines and its parameters, whose `mode` lists `lexical` alone. After a session's first search
   the tool is registered again with the modes the server serves (`lexical`, `semantic`, `hybrid` with an embedding
   service): later requests of that session carry the wider list. Per run are only tool results: `who` shows the
   session's own id, host and model, and markers of six random characters head every answer of `read` and `search`.

d. A session that ends without `/blabber disable` leaves its participant active (online, then away): its nick stays
   held in that room (another session with that room and nick is refused, tried), and it counts against the room's 64
   active participants (from the configuration) until the retention sweep (30 days). `/blabber disable` makes it
   `left` and frees the nick. With a room per run that is never used again, the runner need not detach.

e. Actions of `blabber` that read messages:
   - `search` (`query`; optional `mode`, `room`, `direct`, `sender`, `include_archived`, `offset`, `limit`): messages
     of every room of which the account is a member, or of one such room, ranked.
   - `read` (optional `limit`, `before`): the earlier messages of the attached room, in order.
   `who` reads the roster of the attached room, no message; `send` writes.
