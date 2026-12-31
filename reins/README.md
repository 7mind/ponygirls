# Reins — remote Pi

Answer a project's inbox, read the recent messages of a connected Pi session, send it a prompt or give it a name. Reins runs a shared Scala service. Browsers reach it directly or through a personal Tailscale node. **Both paths require the same account login**, including a second factor where configured. The bridge connects outbound; it opens no listening port on the Pi machine.

## Try it locally

From the `ponygirls` checkout on x86-64 Linux, build the static server and gateway and start a local demo. The browser assets are embedded. Neither Java nor Node is needed to run the server.

```sh
nix build .#reins
./result/bin/reins-server -u repo:dummy :reins-server
```

For declarative setup, see [Pi pairing, Home Manager and NixOS services](modules.md).

Open http://127.0.0.1:8723 and sign in as `demo` with password `reins-demo-only`. This mode uses in-memory accounts and simulates tailnet enrollment; the key `tskey-auth-refused` is refused, to show a failed enrollment. **Use only a disposable Pi home and project.** The sockets are real; anyone on the host can use this known login. Do not proxy the demo or enter a real Tailscale key.

## Pair a Pi host

1. In the authenticated web app, issue one API token per host under **Access tokens**. Save it to a private, owner-only file on the Pi machine. Treat it as a credential. Do not put it in a repository or a command line.
2. Set `PI_REINS_URL` to the canonical HTTPS origin (the demo uses the loopback URL above). Set `PI_REINS_TOKEN_FILE` to the token file's absolute path. Start Pi with the Reins extension loaded.
3. In `/pony` → Reins → settings, enable **Share project inbox**, **Accept prompts**, or both. Both start off. Either lists the session, sends its recent messages and lets your browsers rename it. A prompt has the authority of the local Pi session; use a server trusted to exercise that authority.

Pi’s own inbox remains authoritative. SQLite is the default; [PostgreSQL for Pi](../nix/pkg/pi-extensions/ponygirls-inbox/README.md#persistence-and-isolation) is a separate option from the server’s account database. Choosing it does not migrate existing SQLite data or enable offline access. No action is replayed after reconnect. If delivery is uncertain, check Pi or reload the item before deciding whether to send again.

A connected session is listed by its name, or without one by the beginning of its first prompt, with the host and OS user that run it, its directory, when it was created and since when it works or rests. The server holds this in memory while the session is connected, like its recent messages.

A connected session sends the server its recent messages: at most the last 200 entries of its current branch, each shortened, with tool calls and their output, without the system prompt. **Tool output can contain secrets.** The server holds these entries in memory for that connection only and never writes them down. They are gone when the session disconnects; a reconnecting Pi sends them again.

See [protocol and trust boundaries](PROTOCOL.md), [accounts](accounts.md) and [the tsnet gateway](tsnet/README.md).

## Run the shared service

Use one running instance, a dedicated OS user and a fresh PostgreSQL database. The relay has no shared session bus: do not load-balance the two sides over independent processes. Build as above. `nix build .#reins-tsnet` produces the gateway alone.

1. Start the server with `./result/bin/reins-server -c /etc/reins/server.conf :reins-server`. The `auth` section of [accounts.md](accounts.md) is a starting point for the file. `listen.port` defaults to 8723, `gateway.socket` to `/run/reins/control.sock`. Omitting `-u repo:dummy` selects PostgreSQL and the real control socket. Missing production credentials do not select a demo.
2. Terminate direct HTTPS at a trusted reverse proxy on the same host. Forward the site and API to `http://127.0.0.1:8723`. Preserve WebSocket upgrades and subprotocols, allow idle intervals longer than the 12-second heartbeat, disable caching, and follow the Host, Origin and forwarding rules in [accounts.md](accounts.md#transport). Restrict local access to the listener. Keep request bodies, passwords and cookies out of logs.
3. Run the gateway under the same UID. Create the private parent directories first, with mode 0700. Use the same `auth.allowedOrigin` as at the direct edge:

```sh
./result/bin/reins-tsnet --socket /run/reins/control.sock --state-dir /var/lib/reins/nodes \
  --target http://127.0.0.1:8723 --origin https://reins.example.org
```

4. Sign in directly. In **Hosts**, pair the Pi hosts. For personal access, enable MagicDNS and HTTPS in the tailnet, then add a short-lived, single-use Tailscale auth key. Open the returned address from a device on that tailnet and sign in there too. TLS certificate transparency can publish the node DNS name. `Online` means the gateway opened its listener, not that any given device can reach it. When joining fails, the card says why, as far as the gateway could establish it. The gateway logs the cause as well; [its README](tsnet/README.md) lists the reasons.

Treat the gateway state directory as credentials. Disconnecting forgets local node state, not the device entry in the Tailscale console. Disable the node there too when retiring one. Removing an account does not remove its transport; disconnect before deprovisioning. Do not reuse account IDs. For the accounts of provider sign-in Reins keeps to this itself: it deletes an application and never an account, so the ID of an account is never given to another, whether or not anybody signed in to it. When its identity is given to a declared user ([accounts](accounts.md#provider-sign-in)), the account is disabled and stays in the user list; **Delete…** is not offered for it. Its transport stays until an operator disconnects it.

## Development

`scripts/verify reins` at repository root checks the packaged bridge, module evaluations and deployed native binaries. It uses disposable PostgreSQL, Chromium, a scripted Pi model and simulated Tailscale nodes. It does not activate a system service or join a tailnet.

See [packaging and lock refresh](packaging.md) for the offline build. For local development with the pinned JDK, from repository root:

```sh
nix develop .#reins
cd reins
./scripts/build.sh
# JVM and static image have the same flags and configuration.
java -cp 'target/server/lib/*' reins.Launcher :help
./scripts/native.sh "$PWD/target/server/lib" "$PWD/target/reins-server"
./target/reins-server :help
```

`./scripts/test.sh` in `reins/` builds the components, runs the Go, Scala, TypeScript and cross-language suites, and uses temporary PostgreSQL and demo instances. No Tailscale account is needed. The Scala build is separate because the role launcher and testkit require different dependencies from the root service build. It still uses the shared accounts, Baboon runtime and lossless JSON sources.

Regenerate both clients' and the server's codecs with `./scripts/generate.sh`. The lock holds the model's wire signature, so an unintended change fails there. While Reins is not in production use, a deliberate change keeps version 0.1.0: remove `models/lock.json` and regenerate, which records the new signature. Change the model first, not its generated output.
