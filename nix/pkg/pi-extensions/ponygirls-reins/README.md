# Reins in Pi

`/reins` shows the connection, actual access, setting origins and last remote action. Press `s` for settings, or open `/reins settings` directly. In `/pony`, select **Reins**, then press Enter for status or `s` for settings.

## Pair a host

Create an access token in your Reins account. Put the issued token alone in a private regular file owned by you (mode `0600`, not a symlink). An optional final newline is accepted. Set these variables **before starting Pi**:

- `PI_REINS_URL`: the trusted HTTPS server origin, optionally with a port. Plain HTTP is allowed only on literal `127.0.0.1` or `[::1]` for local tests.
- `PI_REINS_TOKEN_FILE`: the absolute path to the token file. Never put the token in a URL, settings or session.

## Choose access

Both switches start off. Either lists the session for your signed-in browsers and sends its recent messages. Trust the server with all of that and whatever you enable. What a listed session says of itself:

- the host, the OS user that runs Pi and its directory, written from the home as `~`; the project's name and an identifier of its inbox;
- the session's id, its name and, for telling sessions without a name apart, the first 160 characters of its first prompt on one line;
- when it was created, whether it is working, and since when it works or rests; which of the two switches are on.

A listed session can be renamed from a browser, with either switch: Pi sets the name as `/name` does, an empty one takes the name away, and the transcript gets a marker that says so without the name.


- **Share project inbox** lets signed-in browsers review and update this project's inbox, including items from closed sessions. Another enabled Pi can keep the inbox available when you disconnect.
- **Accept prompts** lets signed-in browsers send user messages with this session's permissions. Busy sessions take follow-ups. Submitted means offered to Pi, not necessarily received by a model. Disconnecting cannot withdraw an already submitted message.

Tab changes scope. Space toggles, `r` inherits, Ctrl-S saves the selected scope, Escape discards remaining drafts. Session overrides beat trusted `<cwd>/.pi/reins.json` and global `<agent-dir>/reins.json`. In an untrusted project only an explicit session override can enable access.

**Recent messages.** While a session is connected, your signed-in browsers can read its last messages: at most 200 entries of the current branch, each shortened to its beginning and end, with thinking, tool calls and their output. Tool output can contain secrets. The system prompt, images and messages Pi hides are never sent, and a reply appears when it is finished, not while it is written. The server holds the entries in memory while this connection lasts; after a reconnect Pi sends them again. If Pi cannot read the session's journal, `/reins` says so, the server is told to drop what it holds of the session, and the inbox and prompts go on.

**Border indicator.** While either switch is on for the session, `🪢` stands on the editor's bottom border: on the standard chip while Reins works, on the red chip in every state that `/reins` reports as an error (reconnecting, a rejected token or server, an unreadable inbox or journal). A first connection attempt counts as working; after a failure the indicator stays red until a connection works again. Where no chip is drawn (below 120 columns, or a theme that gives no fill) a failure is `🪢!`. While Reins is off or not configured there is no indicator.

Only interactive Pi connects. Reins does not queue offline requests or replay prompts. Local transcript markers identify submitted prompts, saved inbox changes and renames without their text.
