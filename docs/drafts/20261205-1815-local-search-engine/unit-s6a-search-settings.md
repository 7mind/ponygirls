# Unit S6a: the engine's embedding service as a Home Manager option, and its reader

Read first: `campaign.md` in this directory (rules with their sources, and who is trusted; they bind this unit);
`nix/lib/embedding-options.nix` and `nix/lib/embedding-identity.nix` (the block with which every service of this
repository states its embedding service, and the rule of its identity) with one module that uses them, for example
`nix/nixos/haystack.nix`; in `nix/hm/pi.nix` the options `programs.pi.historian.*` and the files they write
(`historian-defaults.json`, `historian-chronicle-defaults.json`): they are the precedent for an option of Pi that
becomes a read-only file in Pi's configuration directory; in the package
`nix/pkg/pi-extensions/ponygirls-pi-search/` the README's section on the embedding client and
`src/embedding/configuration.ts` (`EmbeddingConfiguration`, whose members are those of the block, one for one).

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

## Purpose

The engine can embed and search by meaning, bound to an embedding service by its manifest. Nothing tells a Pi
extension which service that is. This unit lets a host's configuration say it, in Home Manager, and gives the
engine one reader of what was said. No extension uses it yet: the Historian's search by meaning is the next unit.

What can go wrong here: a file that Home Manager writes and the reader does not accept, or reads differently, so
that a host believes it has configured a service and has not; a configuration that is wrong and is taken for "no
service" in silence; a credential that ends up in the Nix store.

## What is fixed

- **One option**, `programs.pi.search.embedding`, null by default: the block of `nix/lib/embedding-options.nix`,
  as the services use it, with the rule of `nix/lib/embedding-identity.nix` asserted as they assert it (reported:
  `manifestUrl` alone; declared: all seven members of the identity). The five bounds have no default in the
  block; give them defaults here, the ones the services' own configurations use for a local service, and say in
  each description where the value comes from.
- **One file.** With the option set, Home Manager writes `<configDir>/search-defaults.json`:
  `{ "version": 1, "embedding": { ... } }`, the members of the block under their names. With the option null it
  writes no file (as `historian-defaults.json` is written only when an option of it is set).
- **Assertions at evaluation**: `credentialFile` is an absolute path and is not in the Nix store (the precedent is
  the assertion on `programs.pi.historian.chronicle.tokenFile`).
- **One reader**, in the engine package: `readSearchSettings(agentDirectory, dependencies)` gives
  `{ embedding: EmbeddingConfiguration | null }`.
  - No file: `embedding` is null. That is the one case of "no service".
  - A file that cannot be read, is not JSON, has another version, lacks a member, has a member the reader does
    not know, or states a configuration that the client refuses (`embeddingService` validates one): a typed error
    that names the fault and holds no content of the file. Never null.
  - The reader reads that one file through a passed dependency, makes no request and does not open the
    credential file: the client reads the credential at each request.
- **The embedding server's start time.** `homeManagerModules.embeddingServer` gives
  `systemd.user.servicesStartTimeoutMs` a default (`lib.mkDefault`) while it is enabled: the unit's own stop and
  start times and a named margin, in milliseconds. Home Manager's sd-switch waits two minutes for a unit unless
  that option says more, and the server needs about two and a half to answer, so an activation that starts it
  fails without this (seen on the first deployment of the module, 2026-12-05). A host that sets the option itself
  wins.

## What the checks must show

1. **The module**: a Home Manager evaluation with the option set to a reported identity gives the file with
   exactly the expected content; the same for a declared identity; with the option null no such file is among the
   home files; a credential file in the store fails the evaluation with the assertion's message; both ways of
   stating an identity at once, and neither, fail it.
2. **The file Home Manager writes is the file the reader accepts.** The flake check of the engine package gets the
   files that the evaluations of test 1 produced (reported and declared), and a test reads each with
   `readSearchSettings` and passes the result to `embeddingService`, which accepts it; the members read equal the
   members set. This is the test that fails when the module and the reader drift apart.
3. **The reader**: no file; each of the faults above, each with its own reason, and no content of the file in the
   error.
4. **The server module's default**: with the embedding server enabled, `servicesStartTimeoutMs` is at least the
   unit's stop and start times in milliseconds; a configuration that sets the option keeps its own value.

Tests must not skip. Timing is not asserted.

## Paths

- Yours: in `nix/hm/pi.nix` the option, the file and the assertions, and nothing else of that file; in
  `nix/hm/embedding-server.nix` the default; a new evaluation test under `nix/tests/` with its flake check
  (`pi-search-hm-eval`), and the addition to `nix/tests/embedding-server-hm-eval.nix`; in `flake.nix` those checks
  and what gives the engine's check the files of test 2; in `nix/pkg/pi-extensions/ponygirls-pi-search/` a
  directory `src/settings/`, tests, one export line in the entry file, and a README section; the repository's
  `README.md` where it lists Pi's options, if it does.
- Not yours: every extension; anything else of the engine; `nix/lib/embedding-options.nix` and
  `nix/lib/embedding-identity.nix` (use them as they are); a setting that can be changed at run time; a pane or a
  command.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#checks.x86_64-linux.pi-search-hm-eval' --no-link
nix build '.#checks.x86_64-linux.embedding-server-hm-eval' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.pi-providers-hm-eval' --no-link
nix build '.#ponygirls-pi-extensions' --no-link
```

Also run every other flake check that evaluates `nix/hm/pi.nix` (find them; name them in the report).

## Report (at most 400 words)

The commits; the result of each acceptance command and of the other checks you found; the option's members with
their defaults and where each default comes from; the file's content for a reported identity; the lines a host's
configuration needs to point the option at the embedding server of the same profile
(`config.smind.hm.services.embeddingServer.client`) and at a server of another account (addresses and a key file
given by the host); every place where the brief left behaviour open, with the option you took; and what you did not
verify.
