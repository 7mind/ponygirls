# The store of the engine as landed at 3ff457ff8

`src/` holds the sources of the store of `@ponygirls/pi-search` (the text index and the stored vectors) as they
were at commit `3ff457ff87989bd91ef7dd86a55c4bf2eb604ffc`, copied byte for byte: the last version in which a
document could not name a group. `tests/landed.test.ts` runs them beside the present sources, on one index, to show
what each does with an index the other wrote. Nothing here is edited; to check it:

```bash
for f in $(cd src && find . -name '*.ts' -printf '%P\n'); do
  git show 3ff457ff8:nix/pkg/pi-extensions/ponygirls-pi-search/src/$f | cmp - src/$f
done
```
