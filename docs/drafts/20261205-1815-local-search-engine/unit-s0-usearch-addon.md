# Unit S0: the USearch Node addon as a Nix package

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit). The design this serves
is section 4.5 of `docs/drafts/20261205-1815-local-search-engine.md`.

**Base:** the commit your worktree starts from. Work only in that worktree; commit there; do not push.

## Purpose

The Pi extensions of this repository will search vectors with USearch (the owner's decision). They run in the Node
that the flake pins. This unit makes USearch's Node addon a package of the flake and establishes, by trial, the
facts about its JavaScript interface that the next unit builds on.

## Facts already established (use them; do not establish them again)

- The npm package `usearch`, version 2.26.5: `https://registry.npmjs.org/usearch/-/usearch-2.26.5.tgz`, integrity
  `sha512-Xa6rMvd+Dw+B2EpH+kJ9zlqiOuddwiGkt5udgWFP7Y3AWFXpvUXhcxcGnJG1zKEQi4yQlUb4Hont1mSf1/PDuA==`, licence
  Apache-2.0, `engines.node >= 22`, entry `javascript/dist/cjs/usearch.js` (an ESM build is beside it).
- The archive carries prebuilt addons: `prebuilds/linux-x64/usearch.node`, `prebuilds/linux-arm64/usearch.node`,
  `prebuilds/darwin-arm64+x64/usearch.node`, `prebuilds/win32-x64/usearch.node`. Most of its 25 MB is C++ sources
  that nothing needs at run time.
- Its dependencies: `node-gyp-build` ^4.8.4 and `bindings` ^1.5.0 (which needs `file-uri-to-path`) at run time;
  `node-addon-api` only to build.
- The Linux x64 addon needs `libstdc++.so.6`, `libm.so.6`, `libgcc_s.so.1`, `libc.so.6` and no glibc symbol newer
  than 2.34. Installed with `npm install --ignore-scripts` it loaded in Node v24.22.3 on this host and inserted,
  searched, saved and memory-mapped (`view`) an index of 20,000 vectors.
- Its type declarations offer `Index` (constructor with `dimensions`, `metric`, `quantization`, `connectivity`,
  `expansion_add`, `expansion_search`, `multi`; `add`, `search(vectors, k, threads)`, `contains`, `count`, `remove`,
  `dimensions`, `connectivity`, `size`, `capacity`, `save`, `load`, `view`) and `exactSearch`. Keys are `bigint`;
  results are `BigUint64Array` keys and `Float32Array` distances.

## What to deliver

1. **`nix/pkg/usearch-node/package.nix`**, wired as `packages.<system>.usearch-node` in `flake.nix`.
   - Its output is a directory that Node resolves as the package `usearch` when a consumer links it as
     `node_modules/usearch`. It holds only what runs: `package.json`, the licence, `javascript/dist`, the prebuilt
     addon of the platform being built, and the run-time dependencies under its own `node_modules`.
   - Every archive is fetched with `fetchurl` by the integrity the npm registry publishes for that exact version
     (read it from `https://registry.npmjs.org/<name>/<version>`). No `npm install` at build time, no network in the
     build.
   - On Linux the addon finds its libraries by its own library path (for example `autoPatchelfHook` with the C++
     run-time library), not by what the host process happens to have loaded.
   - `meta`: licence, `sourceProvenance` naming the binary, the four platforms `x86_64-linux`, `aarch64-linux`,
     `x86_64-darwin`, `aarch64-darwin`. Only `x86_64-linux` can be built and tried here; say so in the report.
2. **A flake check `checks.<system>.usearch-node`** with its script `nix/pkg/usearch-node/check.mjs`. In the Nix
   sandbox, with the flake's `nodejs`, it links the package as `node_modules/usearch` and fails unless all hold:
   - an index of inner-product metric, 2-byte floats (`f16`), 768 dimensions, connectivity 32, 256 candidates at
     insertion and search effort 1,024 takes 2,000 seeded unit vectors;
   - each of 200 of the stored vectors, asked as a query, comes back first under its own key;
   - the index saved to a file and opened by a second `Index` with `view` gives the same keys for the same queries;
   - a removed key is no longer returned;
   - keys and distances have the declared types.
   The script prints nothing but a failure. No test of the test.
3. **The facts below, established by reading the addon's sources in the archive and by trial**, as a table in your
   report (question, answer, how it was established). Mark an answer you could not establish as unknown.
   1. Does an index opened with `view` or with `load` take connectivity and the two expansion values from the
      object that opens it or from the file? Can the search effort be changed after construction?
   2. Which shapes does `add` accept for many vectors at once (an array of typed arrays, one flat typed array)?
      What does its `threads` argument do? Time per vector for 20,000 seeded vectors of 768 dimensions under the
      settings of the check, one at a time and in batches with 1, 4 and 16 threads (the host is busy: orders of
      magnitude).
   3. Does `add` grow the index by itself, or must capacity be reserved, and how?
   4. What do `search` on an empty index and `search` with `k` above the number of vectors return?
   5. With `multi: false`, what does adding an existing key do? Do `remove` and a new `add` of the same key work?
   6. Does an index opened with `view` keep answering after another file was renamed over its path?
   7. Does the native `search` accept anything the declarations do not show, in particular a filter over keys?
   8. Is an exact search over an index (not over a raw matrix) reachable through any exported call?
   9. Resident memory of the process after `load` and after `view` of that index of 20,000 vectors.

## Paths

- Yours: `nix/pkg/usearch-node/`; in `flake.nix` only the two entries named above, added in the style of the entries
  around them (see `ponygirls-pi-settings` there for a package and its check).
- Not yours: everything else. Do not link the package into `ponygirls-pi-extensions`; the next unit does.

## Acceptance (run from the worktree's root; stage new files first with `git add -N`)

```bash
nix build '.#usearch-node' --no-link
nix build '.#checks.x86_64-linux.usearch-node' --no-link
```

Both exit 0. Before reporting, show that the check can fail: break one assertion's expectation in a scratch copy of
the script, see the check fail for that reason, and restore the script.

## Out of scope

A build of the addon from source; Windows; any use of the addon by an extension.

## Report

At most 500 words and the table of facts: what was built, the commits (one per finished part), the result of each
acceptance command, every place where this brief did not fit or left behaviour open (with the options and what you
took), and what you did not verify.
