# yolo-darwin: token and settings weaknesses to reproduce and fix on macOS

Status: draft for a person with a macOS machine. Nothing here was run on macOS.
Every "observed" result below is a **prediction from reading the code** at the
commit that last changed this file; replace it with what you see.

## Context

`yolo` launches coding agents in a sandbox. On macOS the launcher is
`nix/pkg/yolo-darwin/yolo-darwin.sh` (installed as `yolo`), which confines the
agent with Seatbelt (`sandbox-exec`) using a policy it renders per launch.
Services register runtime tokens with it through the Home Manager option
`smind.hm.dev.llm.yolo.validatedSessionVariables` (Haystack registers
`HAYSTACK_TOKEN`, Chronicle `CHRONICLE_TOKEN`, Manure `MANURE_TOKEN_FILE`); the
launcher receives them as `YOLO_VALIDATED_VARS`, one `KEY=fallback-file` line
each. A key ending in `_TOKEN` is delivered as a literal variable through a
private composed file; a key ending in `_TOKEN_FILE` is delivered as a path
(`NAME_TOKEN_FILE`) plus a Seatbelt read grant of that path. Every token is
validated by the shared helper `nix/lib/runtime-token.sh` (43 base64url
characters, optional final LF), which haystack-run, Pi's Haystack MCP header
and chronicle-run use too.

A review found weaknesses in how the launchers hand these tokens over. They
were fixed on the branch `fix/yolo-token-channels`; most of the macOS launcher
changed with Linux, because `nix/pkg/yolo-darwin/profile-test.sh` runs its
token code on Linux with a stand-in for `sandbox-exec`. What that test cannot
reach is listed here:

| Item | Weakness | macOS state |
|------|----------|-------------|
| A | the agent can overwrite the projected settings files | open |
| B | a token file inside the workspace is writable by the agent | open |
| C | the token file is checked by path and opened by name later | open |
| D | the helper's macOS branch reads by path, not by descriptor | open |
| E | token handling changed on macOS and tested only on Linux | confirm |

Line numbers refer to the commit that last changed this file:
`nix/pkg/yolo-darwin/yolo-darwin.sh` unless another file is named.

## Common setup (all items)

Use only local, invented state: an isolated home, a throwaway named profile,
invented token files. No real token, no real service, not your own `~/.pi`,
`~/.claude` or `~/.codex`.

```bash
T="$(mktemp -d /tmp/yolo-token-test.XXXXXX)"      # everything lives here
mkdir -p "$T/home/project" "$T/fixtures"
# Invented tokens in valid format, written straight to files: no shell
# variable holds them, so an environment dump cannot contain them by accident.
printf '%043d\n' 0 | tr 0 A > "$T/fixtures/a-token"     # 44 bytes, final LF
printf '%043d' 0 | tr 0 Q > "$T/fixtures/q-token"       # 43 bytes
chmod 600 "$T/fixtures/"*
# The installed wrapper; cat follows the profile's symlinks (no readlink -f).
cat "$(command -v yolo)" > "$T/installed-wrapper"
# A test launcher: only the wrapper's plumbing, none of its managed settings
# (hooks, secrets, session variables, prompt fragments, shared-asset list), the
# isolated home as managed configuration, and a registration from the
# environment of each run.
{
  head -n 1 "$T/installed-wrapper"
  grep -E '^ *export (YOLO_SANDBOX_EXEC|YOLO_JQ|YOLO_SQLITE|YOLO_CUSTOM_PROMPT|YOLO_SANDBOX_ENTRYPOINT|YOLO_CLIPBOARD_PROXY|YOLO_CLIPBOARD_SHIM_DIR|YOLO_TMUX|YOLO_ALLOW_TMUX_WINDOW_QUERY)=' "$T/installed-wrapper"
  printf 'export YOLO_MANAGED_CONFIG_HOME=%s\n' "$T/home"
  printf 'export YOLO_RUNTIME_TOKEN_HELPER=%s\n' "$CHECKOUT/nix/lib/runtime-token.sh"
  printf 'export YOLO_VALIDATED_VARS="$TEST_REGISTRATION"\n'
  grep -E '^ *exec ' "$T/installed-wrapper"
} > "$T/yolo"
chmod 700 "$T/yolo"
cat "$T/yolo"      # check: plumbing exports, the four lines above, one exec line
```

`$CHECKOUT` is a checkout of this repository at the commit under test (its
helper is the one that runs). "Register `KEY=PATH`" means `R='KEY=PATH'` in
your shell. Run every step as

```bash
cd "$T/home/project" && env -u HAYSTACK_TOKEN -u HAYSTACK_TOKEN_FILE \
  -u MANURE_TOKEN -u MANURE_TOKEN_FILE -u CHRONICLE_TOKEN -u CHRONICLE_TOKEN_FILE \
  HOME="$T/home" TEST_REGISTRATION="$R" "$T/yolo" --profile tokentest ...
```

below abbreviated as `Y ...`; extra variables for one step (a hook, a literal)
go after `TEST_REGISTRATION="$R"`. A verified non-secret store file for the
store checks: `S="$(grep -o '/nix/store/[^" ]*' "$T/installed-wrapper" | head -n 1)"`;
check that `case "$S" in /nix/store/*) [ -f "$S" ] && echo store ;; esac`
prints `store` before using it.

## A. Projected settings files are writable

**Weakness.** A named profile has no bind mounts on macOS, so the launcher
copies the Home Manager assets (Pi: `settings.json`, `mcp.json`, `extensions`,
`skills`, `prompts`, `AGENTS.md`, ...; Claude: `settings.json`, `CLAUDE.md`, ...)
into the profile directory (`sync_profile_asset`, lines 981–995, `cp -RL` at
994; driven by `reshare_profile_assets` and `prepare_profile_assets`, lines
997–1028). The policy grants the whole profile directory read-write (lines
864–871: `subpath ".../.config/yolo/NAME/pi"` with `file-write*`). The agent can
rewrite the copies for the rest of the session: Pi's `settings.json`, an extra
MCP server in `mcp.json`, extension code that a later `/reload` executes. The
next launch moves the edited copy to `NAME.yolobak-N` and copies the managed
asset again (lines 984–993). (The default profile grants `~/.pi`, `~/.claude`,
`~/.codex` read-write by design, lines 824–835; not part of this item.)

**Reproduce.** The isolated home needs a managed asset to copy:
`mkdir -p "$T/home/.pi/agent" && printf '{"fixture":1}\n' > "$T/home/.pi/agent/settings.json"`.

1. `Y cmd /bin/sh -c 'printf "{}\n" > "$PI_CODING_AGENT_DIR/settings.json"; echo write-status=$?'`
2. `Y cmd /bin/sh -c 'mv "$PI_CODING_AGENT_DIR/settings.json" "$PI_CODING_AGENT_DIR/moved"; echo rename-status=$?'`
3. `Y cmd /bin/sh -c 'rm "$PI_CODING_AGENT_DIR/settings.json"; echo unlink-status=$?'`
4. `cat "$T/home/.config/yolo/tokentest/pi/settings.json"` on the host after step 1.

Expected (secure): all three statuses nonzero ("Operation not permitted"); the
copy still holds `{"fixture":1}`.
Observed (predicted): all 0; after step 1 the copy holds `{}` until the next
launch, which leaves `settings.json.yolobak-1` behind.

**Proposed change.** After `prepare_profile_assets`, render for every projected
asset of the active profile, after the profile grant (Seatbelt is
last-match-wins), `(deny file-write* (literal ASSET))` for files and
`(deny file-write* (literal DIR) (subpath DIR))` for directories, on the
logical and the canonical path. Do not reuse `_render_pinned_path`: it denies
`file-write-create`/`file-write-unlink` on every ancestor, which would stop the
agent from creating its own state in the profile directory. Steps 2 and 3 show
whether a literal `file-write*` deny also blocks rename over and unlink of the
asset; if not, add `file-write-unlink` and `file-write-create` denies on the
asset literals. Generate the list from the same `assets=(...)` arrays as
`reshare_profile_assets`, and add a golden-policy case to
`nix/pkg/yolo-darwin/profile-test.sh` (`testdata/profile-foo.sb`).

**Verify.** Steps 1–3 fail with "Operation not permitted"; `Y pi` still starts
and writes its sessions, `auth.json` and lock directory in the profile;
`nix build .#checks.aarch64-darwin.yolo-darwin-profile` (or the x86_64 one)
passes with the new golden policy; the manual Seatbelt checklist in
`nix/pkg/yolo-darwin/README.md` still passes.

## B. A token file inside the workspace is writable

**Weakness.** The working directory is granted read-write
(`_render_yolo_rules`, lines 824–826, `subpath PWD` with `file-write*`). A
file-mode token whose path lies inside it gets an extra read grant
(`EXTRA_RO_PATHS`, line 1099, rendered by `_render_one_path_grant` and
`_render_path_grant`, lines 722–746), but an `allow file-read*` rule revokes
nothing: the earlier write grant still matches writes. The agent can replace or
delete the token file, which host-side users of the same file (other sessions,
haystack-run, the Manure CLI on the host) then read.

**Reproduce.**

1. `cp "$T/fixtures/a-token" "$T/home/project/inside-token"`; register
   `MANURE_TOKEN_FILE=$T/home/project/inside-token`.
2. `Y cmd /bin/sh -c 'cat "$T_Q" > "$MANURE_TOKEN_FILE"; echo write-status=$?'`
   with `T_Q` passed as `--env T_Q=$T/fixtures/q-token`.
3. On the host: `cmp "$T/home/project/inside-token" "$T/fixtures/a-token"; echo cmp-status=$?`.

Expected (secure): `write-status` nonzero; `cmp-status=0`.
Observed (predicted): `write-status=0`; `cmp-status=1` (the file now holds the
Q-token).

**Proposed change.** Two separate protections are needed:

- What the client reads: deliver a private copy, as Linux does. Write the
  validated bytes to a 0600 file next to the composed secrets file
  (`mktemp "${TMPDIR:-/tmp}/yolo-darwin-token.XXXXXX"`, registered in
  `CLEANUP_FILES`, every step checked), grant read on the copy only, deny
  writes to it, and set `NAME_TOKEN_FILE` to it. This also closes item C.
- The original: a copy does not make the original unwritable. A token file
  inside a read-write workspace stays writable through the workspace grant
  unless the policy denies writes to it explicitly
  (`(deny file-write* (literal PATH) (literal CANONICAL))` after every grant,
  plus `file-write-unlink`/`file-write-create` on those literals if step 2 of
  item A shows they are needed), or the launcher refuses a token file inside a
  writable grant. Choose one; the copy alone is not enough.

**Verify.** Step 2 fails with "Operation not permitted" and step 3 prints
`cmp-status=0`; with the copy, `Y cmd /bin/sh -c 'cmp "$MANURE_TOKEN_FILE" "$T_A"; echo $?'`
(`--env T_A=$T/fixtures/a-token`) prints 0 and the copy is gone after exit; a
profile-test case asserts the grant of the copy, the write denial, and the
absence of the original path.

## C. The token file is checked by path and opened by name later

**Weakness.** The helper validates the token file; on macOS it does so by path
(item D). The launcher then hands over the *path*: it grants it (logical and
canonical spelling, resolved again at render time, lines 735–746) and sets
`NAME_TOKEN_FILE` to it (lines 1099–1100). The client opens it later. Whoever
can write a directory on that path, or the path itself if it is a symlink in a
writable place (the workspace), can re-point it between the check and the use:
to a store file (defeating the store check) or to another file the base policy
lets the agent read. If the path vanished before rendering, the grant is
dropped silently (`[[ -e "$raw" ]] || return 0`, line 738); the client then
fails to open it, visibly but late. Linux has neither gap: it binds a private
copy of the validated bytes.

**Reproduce.**

1. `ln -s "$T/fixtures/a-token" "$T/home/project/link-token"`; register
   `MANURE_TOKEN_FILE=$T/home/project/link-token`.
2. With `S` from the common setup:
   `Y --env S="$S" cmd /bin/sh -c 'ln -sfn "$S" "$MANURE_TOKEN_FILE" || exit 10; head -c 2 "$MANURE_TOKEN_FILE" > /dev/null; echo read-status=$?'`

Expected (secure): the agent cannot change what the client reads; reading
through the re-pointed link fails, or the client reads a copy of the A-token.
Observed (predicted): `read-status=0`: the link was replaced (the workspace is
writable) and the store file is read through it.

**Proposed change.** The private copy from item B.

**Verify.** Step 2 prints a nonzero status, or with the copy the client's
`NAME_TOKEN_FILE` no longer names the link at all; the store refusal at launch
(item D) still holds.

## D. The helper's macOS branch reads by path

**Weakness.** `nix/lib/runtime-token.sh` reads a token file in one of two ways
(selected by `uname -s`, line 126). On Linux (`read_by_descriptor`, lines
48–78) it opens the file once, decides that it is a regular file and where it
lies (`readlink /proc/self/fd/3`) on the opened object, refuses a location
containing a newline, and reads the bytes once from that descriptor. macOS has
no `/proc`, and no test here can exercise a descriptor-based equivalent, so the
macOS branch (`read_by_path`, lines 82–99) is the earlier path-based code:
`realpath` the path, check it, then `wc` and `cat` reopen it. Two gaps remain
there:

- A replacement of the path, or of a writable ancestor, between `realpath` and
  the reads makes the helper read another file, a store file included.
- Command substitution strips trailing newlines from `realpath`'s output: a
  link whose target name ends in LF resolves to the sibling without the LF,
  which is then checked and read. (A *given* path containing a newline is
  refused on both platforms, line 125.)

The store roots are shared (`in_store`, lines 32–44): `/nix/store` is always
refused and an inherited `NIX_STORE_DIR` only adds a root.

**Reproduce.**

1. `mkdir "$T/nl" && cp "$T/fixtures/q-token" "$T/nl/tok"$'\n' && cp "$T/fixtures/a-token" "$T/nl/tok" && ln -s "$T/nl/tok"$'\n' "$T/nl-link"`
2. `env -u MANURE_TOKEN -u MANURE_TOKEN_FILE bash "$H" MANURE_TOKEN "$T/nl-link" > "$T/out"; echo status=$?`
   with `H="$CHECKOUT/nix/lib/runtime-token.sh"`, then `cmp "$T/out" "$T/fixtures/a-token"; echo cmp-status=$?`.

Expected (secure): status 3 with `runtime-token: MANURE_TOKEN: token file path
contains a newline`.
Observed (predicted): status 0 and `cmp-status=0`: the sibling's A-token was
read instead of the link target's Q-token.

**Proposed change.** Open the file once (`exec 3< "$file"`) and decide on the
descriptor: macOS `fcntl(F_GETPATH)` gives the opened object's path, but no
tool both launchers carry exposes it; candidates are a small compiled helper
or `stat -f '%d:%i'` on `/dev/fd/3` compared with the `realpath` result (bash's
`[[ /dev/fd/3 -ef PATH ]]` may do the same if macOS `stat("/dev/fd/3")` reports
the opened file; check that first). Preserve the `realpath` output with a
sentinel (`"$(realpath -- "$f" && printf x)"`) and refuse a result containing a
newline.

**Verify.** Step 2 gives status 3 with the newline message; a controlled
replacement (a `wc`/`head` shadow on `PATH` that re-points the link once, as in
`nix/lib/runtime-token-test.sh`) no longer changes the bytes read; the
`runtime-token` check passes on a Darwin builder.

## E. Changed on macOS, tested on Linux only: confirm

The macOS launcher now captures `NAME_TOKEN`/`NAME_TOKEN_FILE` of every
registration and removes them before it runs anything
(`capture_registered_tokens`); checks the sources early
(`check_registered_token_sources`: a base name registered twice, a registered
name set through `--env`, `sessionVariables` or `secretSessionVariables`);
reads the token files after the host pre-start hooks, each registration with
only its own sources (`resolve_registered_tokens`, called from
`compose_credentials`); refuses `--env` for its handoff variables and a secret
value with a newline; suspends tracing and allexport around these statements;
and stops on a staging failure. `yolo-darwin-profile` covers this on Linux; the
helper's macOS branch runs in the `runtime-token` check under a `uname` that
reports Darwin, with GNU tools. To confirm on macOS, each with its
status checked:

1. File-backed: register `MANURE_TOKEN_FILE=$T/fixtures/a-token`; run `Y pi`
   with `token=caller-value` and
   `YOLO_PREHOOKS_JSON='[{"command":"env > '"$T"'/hook-env","tags":[]}]'` added
   (a host pre-start hook), quit; then
   `grep -c -F -f "$T/fixtures/a-token" "$T/hook-env"`: expected `0` with
   status 1 (a status of 2 means the file could not be read).
2. Literal: register `MANURE_TOKEN_FILE=$T/fixtures/a-token`; run `Y pi` with
   `MANURE_TOKEN="$(cat "$T/fixtures/q-token")"` and the same hook added (the
   literal is set only in the launcher's environment); then `grep -c -F -f "$T/fixtures/q-token" "$T/hook-env"`: expected `0`,
   status 1.
3. `Y --env MANURE_TOKEN="$(cat "$T/fixtures/q-token")" cmd true; echo status=$?`:
   expected status 1 and `Error: --env cannot set the registered token variable
   MANURE_TOKEN; ...` without the value.
4. Step 2's command with `SHELLOPTS=xtrace` added to the `env` assignments,
   stderr to `$T/trace`: `grep -c -F -f "$T/fixtures/q-token" "$T/trace"`
   prints `0` with status 1.
5. Hook-made file: register `MANURE_TOKEN_FILE=$T/hook-made` (absent) and add
   `YOLO_PREHOOKS_JSON='[{"command":"cp '"$T"'/fixtures/a-token '"$T"'/hook-made","tags":[]}]'`;
   `Y pi`: it starts (status 0 after quitting).
6. Store: register `MANURE_TOKEN_FILE=$S`; `Y cmd true; echo status=$?`:
   expected status 3 and `runtime-token: MANURE_TOKEN: token file resolves into
   the Nix store`; the same with `NIX_STORE_DIR=$T/fixtures` exported.

Finally `rm -rf "$T"`.
