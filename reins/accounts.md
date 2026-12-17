# Reins accounts

Use a dedicated PostgreSQL database and role for `repo:prod`. Reins installs and reconciles the complete declared directory at startup. Never reassign a stable `id` to another person. Stop the old process before changing declarations or credential files; restart to apply them. Runtime account changes and token revocations take effect without restarting.

Start with an empty database. Reins creates its `reins_accounts_owner` marker with the account tables. A restart refuses existing account tables without the marker, or under a different schema or role. Restore the whole database, including the marker. Never add a marker to adopt another service's tables.

Example `auth` section for the launcher configuration:

```hocon
auth {
  allowedOrigin = "https://reins.example.org"
  jdbcUrl = "jdbc:postgresql://127.0.0.1:5432/reins"
  databaseUser = "reins"
  databasePasswordFile = "/run/secrets/reins-db"
  users = [{
    id = "operator"
    userType = "human"
    displayName = "Operator"
    login = "operator"
    passwordHashFile = "/run/secrets/reins-operator-hash"
    enabled = true
    admin = true
    tokens = []
  }]
  accounts {
    enabled = true
    keyFile = "/run/secrets/reins-totp-key"
    issuer = "Reins"
    signup { enabled = true, requireApproval = true, maxUsers = 100 }
    enrollment { enabled = true, ttlSeconds = 600 }
    reservedUsernames = []
  }
}
```

Keep secrets in service-private runtime files outside the Nix store. Use the shared PBKDF2 format (Chronicle's `password-hash` command reads stdin). The TOTP key is 32 random bytes encoded as unpadded base64url. Back it up separately from the database. With `accounts.enabled`, keep at least one enabled declared human administrator with a login. The shared [account protocol](../shared/service-auth/README.md#account-http-protocol-v1) handles approval, invitations, recovery and second-factor challenges. A declared login is password-only. To disable runtime accounts, turn off both creation switches and the master switch.

Users can issue and revoke their own `api` tokens. Alternatively declare a token with `tokens = [{id = "laptop", hashFile = "/run/secrets/reins-laptop-digest"}]`. Its file contains the lowercase hex SHA-256 digest of the canonical token, not the bearer secret. Only configuration can revoke it. Give the bridge the secret, never the digest. Account audit events contain the event kind only. Reins does not offer indexing preferences.

## Transport

Expose production only through a trusted loopback TLS proxy. Preserve the exact canonical Host, Origin and the client's Authorization or Cookie as appropriate. Strip incoming forwarding and identity headers and set `X-Forwarded-For` to the actual peer for rate limiting. Do not grant cross-origin access. Browser sockets and network changes require the exact Origin and a session cookie; bridges require a bearer with no Origin or cookies. A tailnet connection grants no account rights.

`repo:dummy` is local only. **Never proxy or publish the demo.** Use `http://127.0.0.1:8723` with login `demo` and password `reins-demo-only`. Leave `users`, database settings and `keyFile` empty. The default demo needs no files. If you enable runtime accounts, the shared vault requires a file: Reins writes a fresh random key to a private 0600 temporary file and deletes it immediately after loading. All demo accounts and grants disappear on exit.

## Checks

From `reins/` run `chronicle-sbt testFull` with JDK 25 and PostgreSQL's `initdb`, `pg_ctl` and `postgres` together on PATH. The shared HTTP contract runs in process against memory and an isolated, temporary, SCRAM-authenticated PostgreSQL cluster on loopback. It does not use a provided database or connect to a tailnet.
