# The package as landed at 3ff457ff8

What the package `@ponygirls/pi-search` is built from, as it was at commit
`3ff457ff87989bd91ef7dd86a55c4bf2eb604ffc`, copied byte for byte: `package.json`, `package.nix`,
`tsconfig.build.json` and `src/`. It is the last version in which a document could not name a group. The flake
builds this directory with its own `package.nix` into a package and gives the engine's check its path
(`PI_SEARCH_LANDED`); `tests/landed.test.ts` runs that package, through its entry point, beside the present
sources on one index, to show what each does with an index the other wrote. The flake cannot fetch the commit
itself: a flake's source has no history. Nothing here is edited. The copy and its test may be deleted when an
index written by that version can no longer be met. To compare the copy with the commit, in this directory:

```bash
for f in package.json package.nix tsconfig.build.json $(find src -name '*.ts'); do
  git show 3ff457ff8:nix/pkg/pi-extensions/ponygirls-pi-search/$f | cmp - $f
done
```
