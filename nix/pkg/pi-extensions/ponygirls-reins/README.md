# Reins in Pi

`/reins` shows the connection, actual access, setting origins and last remote action. Press `s` for settings, or open `/reins settings` directly. In `/pony`, select **Reins**, then press Enter for status or `s` for settings.

## Pair a host

Create an access token in your Reins account. Put the issued token alone in a private regular file owned by you (mode `0600`, not a symlink). An optional final newline is accepted. Set these variables **before starting Pi**:

- `PI_REINS_URL`: the trusted HTTPS server origin, optionally with a port. Plain HTTP is allowed only on literal `127.0.0.1` or `[::1]` for local tests.
- `PI_REINS_TOKEN_FILE`: the absolute path to the token file. Never put the token in a URL, settings or session.

## Choose access

Both switches start off. Either publishes session and project identifiers, display names, host, busy state and capabilities. Trust the server with that metadata and whatever you enable:

- **Share project inbox** lets signed-in browsers review and update this project's inbox, including items from closed sessions. Another enabled Pi can keep the inbox available when you disconnect.
- **Accept prompts** lets signed-in browsers send user messages with this session's permissions. Busy sessions take follow-ups. Submitted means offered to Pi, not necessarily received by a model. Disconnecting cannot withdraw an already submitted message.

Tab changes scope. Space toggles, `r` inherits, Ctrl-S saves the selected scope, Escape discards remaining drafts. Session overrides beat trusted `<cwd>/.pi/reins.json` and global `<agent-dir>/reins.json`. In an untrusted project only an explicit session override can enable access.

Only interactive Pi connects. Reins does not upload the transcript, queue offline requests or replay prompts. Local transcript markers identify submitted prompts and saved inbox changes without their text.
