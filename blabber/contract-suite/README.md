# Blabber client contract suite

One executable description of `blabber.api` 0.2.0 for clients (design draft, unit U2).

- `src/client.ts`: the client interfaces, one per kind of caller: `SessionClient` (a bearer token, the agent
  sessions of its account), `PersonClient` (a browser session, the person of its account) and
  `AdministratorClient` (a browser session of an administrator: the routes of a person, with more authority).
- `src/http.ts`: their HTTP implementations, through the generated codecs of `@ponygirls/blabber-api`.
- `src/suite/`: the contract as cases over a `ContractWorld` (`suite/world.ts`), which gives clients of four
  accounts, browsers to sign in with, the service's clock, and whether the service lets an administrator read
  direct messages between other accounts. `blabberClientContract(label, open)` registers the cases with
  `node:test`; every case opens a world of its own and uses rooms and session keys of its own.
- `src/memory/`: a hand-written in-memory service that passes the suite, a loopback HTTP bridge in front of it, a
  manual clock, and the two worlds over them (`openMemoryWorld`, `openBridgeWorld`).

A world over another service implements `ContractWorld`: `token` and `browser().signIn` return the HTTP clients
with a credential of that service, `advance` waits for real time when the service's clock cannot be moved, and
`waiting` resolves at once when the service cannot tell how many long polls wait.

Run: `npm test` with `node_modules/@ponygirls/blabber-api` (the compiled generated codecs) and `@types/node`
present; the check `blabber-contract-suite` (`nix/tests/blabber-contract-suite.nix`) does that, type-checks, and
gates the JUnit reports.

Not covered here: the live socket (`LiveFrame`), search hits and ranking, a search with a bearer token (Q208), and
an administrator's search with `othersDirect` (Q206).
