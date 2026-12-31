# Reins tailnet gateway

Run one gateway beside Reins under the same dedicated service UID. HTTPS
on port 443 is **tailnet-only**. Visitors still need the ordinary Reins login
and any required MFA. No Funnel, subnet routing or identity headers.

```sh
CGO_ENABLED=0 go test -tags ts_omit_logtail ./...
CGO_ENABLED=0 go build -tags ts_omit_logtail -o reins-tsnet .
./reins-tsnet --socket /run/reins/control.sock --state-dir /var/lib/reins/nodes \
  --target http://127.0.0.1:8723 --origin https://reins.example.org
```

Real mode requires ACME and disabled Tailscale log upload. Put the socket
parent and state directory under trusted, existing parents. Both must be
UID-owned and 0700, or absent. Protect state as machine credentials.
The proxy checks Host, TLS name and any Origin against the node before
rewriting Host and a present Origin to the JVM's canonical HTTPS origin.
A missing Origin stays missing.

**The 0600 socket grants control of every enrollment.** The server derives
`owner` (64 lowercase hex characters) from the authenticated user, never
from browser input. Send one compact UEBA `GatewayRequest` (at most 8192
bytes), then half-close the write side. The gateway waits for EOF before
acting and returns one compact UEBA `GatewayReply` (at most 4096 bytes),
then closes. A lost reply is not permission to repeat an enrollment.
See [reins.baboon](../models/reins.baboon); both processes must be upgraded
together. The old JSON line protocol is not supported.

- `Connect`: enable MagicDNS and HTTPS first. Send a single-use Tailscale
  key (`tskey-auth-[A-Za-z0-9_-]{1,512}`) through the socket only. Public
  certificate transparency logs can disclose the node DNS name.
- `Status` and `Disconnect` carry no key. Disconnect closes WebSockets and
  forgets local state, not the device entry in the tailnet admin console.
  Restart uses only each enabled owner's tsnet state.
- `Connecting` has a two-minute setup deadline. Only `Online` has a nonempty
  URL. It means the listener opened, not that certificate issuance or ongoing
  reachability was verified. An expired or removed node can still show
  `Online` while the listener lives. Setup or listener failure gives `Failed`.
- `Failed` carries a `reason`, and with `refused` a `detail`. Once published it
  stays until the owner disconnects or the gateway restarts.

  | `reason` | What the gateway established |
  | --- | --- |
  | `unreachable` | The node had not signed in ten seconds before the deadline, and a TCP connection to the coordination server then failed. The key has normally not been used. Check outbound access and DNS where the gateway runs. |
  | `refused` | The coordination server answered with an error. `detail` holds its words (printable ASCII, at most 200 bytes, key-shaped text removed), for example `invalid key: API key does not exist`. |
  | `approval-pending` | The node registered, but the tailnet had not approved the device in time. The key is used. |
  | `magicdns-off` | The node joined a tailnet without MagicDNS. |
  | `https-off` | The node joined, but the tailnet offers no certificate for its name: HTTPS certificates are off, or the name is not under `ts.net`. |
  | `node-invalid` | After a restart: the enrollment has no saved node, or the saved node cannot sign in again (never registered, removed or expired). |
  | `timeout` | The deadline passed and none of the above was established. |
  | `internal` | The node could not start, or its listener stopped. The gateway log has the cause. |

  After `approval-pending`, `magicdns-off` and `https-off` the device exists in
  the tailnet. Remove
  it in the admin console before joining again, or the next node gets another
  name. Behind an HTTP proxy the gateway does not test the coordination server,
  and reports `timeout` where it would report `unreachable`.

  The Reins server passes `reason` and `detail` to its web view. It shows a
  reason it does not know as a failure without a reason, and does not accept
  a refusal whose `detail` breaks the bound above.
- Error replies: `Invalid`, `Conflict` (already enabled), `Unavailable`.
  Disconnect before retrying. Failed nodes count toward `--max-nodes` (64 by
  default); startup refuses to restore more than the configured limit.

The gateway writes one line to standard error when an enrollment starts, comes
online, fails or is removed. It names the owner, never a key or a tailnet
name; a failure line ends with the cause:

```text
reins-tsnet: node aaaa…aaaa: connecting with a new key
reins-tsnet: node aaaa…aaaa: failed: unreachable: dial tcp 192.200.0.105:443: i/o timeout
```

The node's own log stays discarded: it lists the tailnet's other devices and
their addresses.

Add `--dummy` for protocol tests with synthetic keys. The dummy tailnet refuses
the key `tskey-auth-refused`, so that a failed enrollment can be exercised. Only the private socket
is real. No tailnet, public listener, backend calls or persistent state.
