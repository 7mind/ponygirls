# Four local APIs, one JVM

On Linux run `nix run .#ponygirls-dev` from the repository root. No database, web build, model endpoint or existing account is needed. Wait for one `Developer API ready` line per service. Each gives the loopback origin and the path of a private file containing that service’s fresh credential. This is the only file in its private directory. The server verifies credentials against in-memory hashes.

| Role | Default port | Credential |
|---|---:|---|
| `:haystack` | 48328 | Bearer token |
| `:manure` | 48329 | Bearer token |
| `:chronicle` | 48330 | Password for login `developer` |
| `:blabber` | 48331 | Bearer token |

Start a subset with `nix run .#ponygirls-dev -- :haystack :blabber`. For structured launcher logs, add `-lf json` before the roles. To change ports, pass `-c /absolute/path/to/ports.conf` before the roles. For example:

```hocon
developer { haystack = 49110, manure = 49111, chronicle = 49112, blabber = 49113 }
```

To check Haystack, set `credential` to the **path** reported for that service. Request a binary reply, show the status and discard the body:

```bash
printf 'Authorization: Bearer %s\n' "$(<"$credential")" |
  curl --fail --header @- --header 'Accept: application/x-baboon-ueba' \
    --output /dev/null --write-out '%{http_code}\n' http://127.0.0.1:48328/api/v1/whoami
```

Use only synthetic data. The real API handlers use separate memory stores. Manure’s in-memory file, artifact and total limits are 64 MiB each. Embeddings use hashed word counts. Chronicle applies its 16 KiB per-input ceiling before dispatch, even if the simulator permits more. Its annotation and MCP test model return deterministic synthetic answers. This tests workflows, not model quality. Dashboards are not included. Production executables remain separate.

Ctrl+C stops all selected services and removes the private directories. Failure of any listener stops the group. A forced kill can leave temporary files; the next run creates new identities and empty stores.

To build the JVM assembly directly, run `nix develop .#backend --command bash scripts/backend-sbt.sh developer/testFull developer/assembly`, then `java -jar developer/target/ponygirls-dev.jar` with the project JDK. The Nix package also exercises the installed launcher and partial-startup cleanup.
