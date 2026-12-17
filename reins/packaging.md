# Packaging Reins on x86_64-linux

From the checkout root, `nix build .#reins` installs `bin/reins-server` and `bin/reins-tsnet`. The server embeds the web client. The package rejects runtime references to the build JDK or staged JARs.

- `nix build .#reins.web` runs offline `npm ci`, typechecking, the web build and Node tests. The result is `share/reins/web/`.
- `nix build .#reins.jars` copies that site to `reins/web/dist/reins-web`, then runs `stageServer` in the independent Reins sbt build. `lib/` contains the server, generated contracts and runtime dependencies. The sbt launcher and compiler use a private home and a file-only Maven repository reconstructed from `reins/deps.lock.json`.
- `nix build .#reins.nativeArtifact` runs `reins/scripts/native.sh` on those JARs. It does not include the gateway.

Nix may need network access to fetch the pinned inputs first. **Pinned inputs do not mean byte-identical JARs.** In an offline `nix build --rebuild` comparison the web output matched and all 15 Node tests passed. `stageServer` succeeded but its output differed. `javap -p -c` showed timestamps with nanosecond precision in `reins.Launcher$` and `reins.ServerRole$`. Izumi 1.2.25's `BuildAttributesImpl$` calls `LocalDateTime.now()` directly; it does not consult `SOURCE_DATE_EPOCH` or a compiler setting for that timestamp.

## Refresh dependencies

After changing Reins JVM dependencies, run:

```sh
nix run .#reins-update-sbt-lock -- "$PWD/reins/deps.lock.json"
git diff -- reins/deps.lock.json
nix build .#reins
```

The updater runs the pinned Squish generator in a disposable filtered copy with separate project and tool caches. Never run the generator directly in your checkout: it removes build targets. Keep the sbt bootstrap coordinate in `reins/lockfile-config.json` aligned with `reins/project/build.properties`. The root service lock is separate.

For npm dependency changes, update `reins/web/package-lock.json` and use `prefetch-npm-deps reins/web/package-lock.json` to refresh the hash in `nix/pkg/reins/web.nix`.
