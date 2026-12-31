# Account v1 messages

[`models/accounts.baboon`](models/accounts.baboon) defines the compact binary
messages shared by the services. See the [account protocol](../service-auth/README.md#account-http-protocol-v1)
for HTTP selection and security rules. The separately deployed code must be
updated together: there is no JSON fallback or transport change to stored data.

`ponygirls.auth.http4s.AccountWire` and [`account-ueba.ts`](account-ueba.ts)
select a root type by HTTP method, absolute path and response status. They use
the same generated type's JSON codec **only in memory** to project fields for
the existing validators. A request is limited to 16 KiB and a response to 16 MiB.
Manure uses `decodeOpaqueIndexingTarget` for the one route whose `userId` may
contain NUL; its other fields and every other service's requests reject it.

## Regenerate

From the repository root, with the lockfile dependencies installed (`npm ci`
in both `chronicle/web` for `tsc` and `chronicle/tests` for `esbuild`):

```sh
nix develop .#backend --command shared/account-wire/scripts/generate.sh
shared/account-wire/scripts/bundle.sh
```

Commit the model, lock, generated Scala and TypeScript and the self-contained
browser/Node ESM `shared/account-web/account-ueba.js` together. The bundle
needs no network, npm packages or import map at runtime. Scala uses the shared
Baboon runtime instead of a private copy. Local projection parity and strict
frame checks run in `AccountWireSuite` and `shared/account-web/tests`.
