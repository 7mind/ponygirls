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

Users can issue and revoke their own `api` tokens. Alternatively declare a token with `tokens = [{id = "laptop", hashFile = "/run/secrets/reins-laptop-digest"}]`. Its file contains the lowercase hex SHA-256 digest of the canonical token, not the bearer secret. Only configuration can revoke it. Give the bridge the secret, never the digest. Account audit events contain the event kind only, except `account.sso.superseded` (an account that nobody can sign in to any more was ended, as [provider sign-in](#provider-sign-in) says), which is written with its fields, as one JSON object: its kind does not name the account, and nothing else records an application once it is deleted. Reins writes no `account.deleted`, because it refuses an administrator's deletion of any account. Reins does not offer indexing preferences.

## Provider sign-in

People can sign in with an external identity provider (OpenID Connect, GitHub) when `auth.accounts` has an `sso` block. Without the block nothing changes. It needs `accounts.enabled`, and it is read once: restart to apply a change of the block or of a client secret.

```hocon
auth {
  users = [{
    id = "operator"
    # ... as above; a human with login and passwordHashFile
    identities = [{ provider = "github", subject = "1234567" }]
  }]
  accounts {
    # ... as above
    sso {
      sessionDays = 7        # 1 to 90
      otherwise = "deny"     # for an identity that no rule matches: admit, review or deny
      passwordForm = "shown" # or "folded"
      providers = [
        { name = "work", kind = "oidc", enabled = true, label = "Work account",
          settings { issuer = "https://login.example.org", clientId = "reins",
                     clientSecretFile = "/run/secrets/reins-work-client-secret" } },
        { name = "github", kind = "github", enabled = true, label = "GitHub",
          settings { clientId = "0123456789abcdef0123", clientSecretFile = "/run/secrets/reins-github-client-secret",
                     organisations = [{ login = "acme", id = 1234567 }] } }
      ]
      rules = [
        { name = "acme", provider = "github", asserted { organisation = ["acme"] }, outcome = "review" },
        { name = "one-contractor", provider = "work", identity { subject = "7654321" }, outcome = "admit" }
      ]
    }
  }
}
```

The members and their meaning are those of the shared library's [provider sign-in](../shared/service-auth/README.md#provider-sign-in-ponygirlsauthsso); `settings` belongs to the provider's kind and is described there. `sessionDays`, `otherwise` and `passwordForm` may be left out and then have the values shown; `origin` is left out here and is then `allowedOrigin`. A rule has exactly one of `asserted`, `identity` and `everyone = true`. `identities` of a declared user sign that user in without any rule; give `scope` only for a provider that has no one scope. The demo takes the block too, without declared users.

An identity given to a declared user signs in that user and nothing else. What it signed in to before is ended at the next start, before Reins listens. An application is deleted. An account is disabled and loses its administrator flag, its sessions and its tokens, also an approved one that nobody signed in to, and it stays in the user list. Reins never deletes an account and offers no **Delete…** for one: it keeps what an account owns by the account's ID, the [transport](README.md#run-the-shared-service) first, and that ID must not pass to another account. An account that no identity signs in to any more is disabled in the same way. Each is one line of the log:

```
Account event={"event":"account.sso.superseded","target":"alice-2","outcome":"disabled","clientAddress":"installation","provider":"work","declared":"alice"}
```

`outcome` is `deleted` for an application, `disabled` for an account, or `admin-revoked` (a disabled account lost the flag). `declared` is the user the identity was given to; it and `provider` are absent for an account that no identity signs in to. `clientAddress` is the word `installation` at a start, and the client's address where a request ended the account: the user list, an approval, the declared user's sign-in. A deletion cannot be undone, and a disabled account keeps its tokens revoked: issue them again as the declared user. The rules are those of the shared library's [accounts that nobody can sign in to](../shared/service-auth/README.md#the-accounts-that-nobody-can-sign-in-to); in its words, Reins retains the name of every account that is not an application.

Register this redirect address with each provider, with the provider's `name` in it:

```
https://reins.example.org/api/account/v1/sso/<name>/callback
```

The routes are `POST /api/account/v1/sso/<name>/start`, `GET /api/account/v1/sso/<name>/callback` and, for administrators, `GET /api/account/v1/admin/sign-in`. The callback is the one account request that Reins accepts from another site (`Sec-Fetch-Site: cross-site`, no `Origin`): the proxy must pass it with its query and the exact Host. Its proof is the flow cookie that `start` set in the same browser.

Client secrets and trust anchors are absolute runtime files outside the Nix store, read at start; a provider with `enabled = false` is still checked, so its files must exist. A block that Reins refuses stops the start with the member at fault and the reason, for example `invalid auth.accounts.sso.rules[0].provider: is unknown; known: work, github`. A member that the block does not have is refused, not ignored. An account that a provider sign-in makes counts against `signup.maxUsers`.

## Transport

Expose production only through a trusted loopback TLS proxy. Preserve the exact canonical Host, Origin and the client's Authorization or Cookie as appropriate. Strip incoming forwarding and identity headers and set `X-Forwarded-For` to the actual peer for rate limiting. Do not grant cross-origin access. Browser sockets and network changes require the exact Origin and a session cookie; bridges require a bearer with no Origin or cookies. A tailnet connection grants no account rights.

`repo:dummy` is local only. **Never proxy or publish the demo.** Use `http://127.0.0.1:8723` with login `demo` and password `reins-demo-only`. Leave `users`, database settings and `keyFile` empty. The default demo needs no files. If you enable runtime accounts, the shared vault requires a file: Reins writes a fresh random key to a private 0600 temporary file and deletes it immediately after loading. All demo accounts and grants disappear on exit.

## Checks

From `reins/` run `chronicle-sbt testFull` with JDK 25 and PostgreSQL's `initdb`, `pg_ctl` and `postgres` together on PATH. The shared HTTP contract runs in process against memory and an isolated, temporary, SCRAM-authenticated PostgreSQL cluster on loopback. It does not use a provided database or connect to a tailnet.
