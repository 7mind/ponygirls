# Reins tailnet gateway

Run one gateway beside Reins under the same dedicated service UID. HTTPS
on port 443 is **tailnet-only**. Visitors still need the ordinary Reins login
and any required MFA. No Funnel, subnet routing or identity headers.

```sh
CGO_ENABLED=0 go test -tags ts_omit_logtail ./...
CGO_ENABLED=0 go build -tags ts_omit_logtail -o reins-tsnet .
./reins-tsnet --socket /run/reins/control.sock --state-dir /var/lib/reins/nodes \
  --target http://127.0.0.1:8080 --origin https://reins.example.org
```

Real mode requires ACME and disabled Tailscale log upload. Put the socket
parent and state directory under trusted, existing parents. Both must be
UID-owned and 0700, or absent. Protect state as machine credentials.
The proxy checks Host, TLS name and any Origin against the node before
rewriting Host and a present Origin to the JVM's canonical HTTPS origin.
A missing Origin stays missing.

**The 0600 socket grants control of every enrollment.** The server derives
`owner` (64 lowercase hex characters) from the authenticated user, never
from browser input. One UTF-8 JSON line each way per connection, at most
8192 bytes including LF:

```json
{"operation":"status","owner":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","authKey":""}
{"state":"off","url":""}
```

- `connect`: enable MagicDNS and HTTPS first. Send a single-use Tailscale
  key (`tskey-auth-[A-Za-z0-9_-]{1,512}`) through the socket only. Public
  certificate transparency logs can disclose the node DNS name.
- `status` and `disconnect`: empty key. Disconnect closes WebSockets and
  forgets local state, not the device entry in the tailnet admin console.
  Restart uses only each enabled owner's tsnet state.
- `connecting` has a two-minute setup deadline. Only `online` has a nonempty
  URL. It means the listener opened, not that certificate issuance or ongoing
  reachability was verified. An expired or removed node can still show
  `online` while the listener lives. Setup or listener failure gives `failed`.
- Errors: `{"error":"invalid"}`, `conflict` (already enabled), `unavailable`.
  Disconnect before retrying. Failed nodes count toward `--max-nodes` (64 by
  default); startup refuses to restore more than the configured limit.

Add `--dummy` for protocol tests with synthetic keys. Only the private socket
is real. No tailnet, public listener, backend calls or persistent state.
