# Reins with Home Manager and NixOS

Pair a Pi host, select its inbox database and run a shared server independently. All three are opt-in. The server and its optional gateway run on Linux. Neither needs credentials for any Pi inbox.

## Pi operator

`inputs.ponygirls.homeManagerModules.dev-llm` already imports the settings below and supplies the Pi extensions when the harness is enabled. For an existing Pi installation, import `inputs.ponygirls.homeManagerModules.reins` alone and load `ponygirls-inbox` and `ponygirls-reins` yourself.

```nix
{
  smind.hm.dev.llm = {
    reins = {
      enable = true;
      url = "https://reins.example.org";
      tokenFile = "/run/user/1000/private/pi-token";
    };
    # Optional: omit this block to keep SQLite.
    inbox.postgres = {
      enable = true;
      host = "127.0.0.1";
      port = 5432;
      database = "alice_inbox";
      user = "alice_inbox";
      passwordFile = "/run/user/1000/private/inbox-db";
      caFile = null;
    };
  };
}
```

Start a fresh session after applying Home Manager. Pairing sets `PI_REINS_URL` and `PI_REINS_TOKEN_FILE`. Save a separate API token per host, not its digest. Only use a trusted origin, without a path. Plain HTTP is for the local demo on literal loopback only. No session permissions are written: choose **Share project inbox** or **Accept prompts** in `/reins settings` as needed.

The inbox switch sets `PI_INBOX_POSTGRES_CONFIG` to a non-secret JSON file. Provision a separate database and role for this operator, never the Reins account database. Only `127.0.0.1` and `::1` permit plaintext. For other hosts set `caFile` to an absolute PEM CA path (up to 1 MiB) for verified TLS. Use private, operator-owned regular files (0600 or tighter, not symlinks) for the token and password. The password is at most 4 KiB, no CR or LF except an optional final LF.

With `dev-llm`, yolo gets the same URLs and paths, **not** new file grants. Before using a sandbox, explicitly provision read-only access to the individual files at those paths in the intended profile. Do not mount a whole credentials directory.

## Server operator

Choose **one** instance. Import `inputs.ponygirls.nixosModules.reins` for NixOS:

```nix
{
  smind.services.reins = {
    enable = true;
    allowedOrigin = "https://reins.example.org";
    port = 8723;
    database = {
      jdbcUrl = "jdbc:postgresql://127.0.0.1:5432/reins";
      user = "reins";
      passwordFile = "/run/secrets/reins-db";
    };
    users.operator = {
      type = "human";
      displayName = "Operator";
      login = "operator";
      passwordHashFile = "/run/secrets/reins-operator-hash";
      admin = true;
      # Optional: tokens.laptop.tokenHashFile = "/run/secrets/reins-laptop-digest";
    };
    accounts = {
      enable = true;
      keyFile = "/run/secrets/reins-totp-key";
      signup = { enable = true; requireApproval = true; };
      enrollment.enable = true;
    };
    gateway.enable = true; # Omit for direct HTTPS only.
  };
}
```

For user services import `inputs.ponygirls.homeManagerModules.reinsServer` and use `smind.hm.services.reins` with the same settings. Strongly prefer a dedicated hosting UID, separate from Pi operators: processes sharing a UID can read each other's files. The HM service reads files directly. NixOS runs both units as the `reins` system user and loads credentials into `reins.service` only.

[Provider sign-in](accounts.md#provider-sign-in) is `accounts.sso` (`enable`, `providers.<name>`, `rules`, and `users.<id>.identities`): the modules render the block and pass each provider's `clientSecretFile` and `caFile` as they pass `accounts.keyFile`.

Provision [the account database, role, credentials and trusted TLS proxy](accounts.md) separately. Use quoted, normalized absolute runtime paths, never Nix path literals, secrets or hashes. Use plain path components (letters, digits, `._+@=,-`). The HTTP listener is always `127.0.0.1`; preserve WebSocket upgrades, Host and Origin. No database provider, proxy or firewall rule is enabled. Stop the service before changing the declared directory or its credentials; restart to reconcile. The demo is manual only.

Inspect `systemctl status reins.service reins-tsnet.service` (add `--user` for HM; omit the second name without the gateway). The [gateway](tsnet/README.md) keeps the control socket and node credentials under `/run/reins` and `/var/lib/reins/nodes` on NixOS, or under the HM account's `xdg.stateHome/reins` directory. Protect these paths and disconnect nodes before deprovisioning. Tailnet transport never replaces login or MFA.
