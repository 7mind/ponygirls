# yolo: token and settings weaknesses on macOS, and further recorded weaknesses

Status: draft. Items A to E concern the macOS launcher and are for a person
with a macOS machine; the section "Further weaknesses, recorded and not
changed" covers both platforms (R-A and R-B on Linux, R-C to R-E on macOS).
Nothing here was run on macOS. Every "observed" result is a **prediction from
reading the code** at the commit that last changed this file, unless it says
it was run; replace predictions with what you see.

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

## Further weaknesses, recorded and not changed

The owner decided to record these five and change nothing. They were found
while the token weaknesses above were being fixed and lie outside them. They
are labelled R-A to R-E to keep them apart from items A to E above. Line
numbers refer to the commit that last changed this file.

The Linux reproductions use invented values in an isolated home, like the
common setup above:

```bash
T="$(mktemp -d /tmp/yolo-token-test.XXXXXX)"
mkdir -p "$T/home/project" "$T/fixtures"
printf '%043d\n' 0 | tr 0 A > "$T/fixtures/a-token"
chmod 600 "$T/fixtures/a-token"
cd "$CHECKOUT" && nix build --out-link "$T/yolo-pkg" .#yolo   # no registrations of its own
```

`$CHECKOUT` is a checkout of this repository at the commit under test.

### R-A. Traced sandbox hooks show credentials (Linux)

**Weakness.** `nix/pkg/yolo/sandbox-entrypoint.sh` loads the composed
credentials into its environment (lines 24–28) and then, when the launch is
traced (`yolo --trace` sets `YOLO_SANDBOX_TRACE=1`, `nix/pkg/yolo/yolo.sh`
lines 1815–1819), switches on xtrace (lines 34–37) before it sources the
sandbox pre-start hooks (lines 39–42). Every hook statement is printed with its
variables expanded, so a hook as simple as `test -n "$HAYSTACK_TOKEN"` prints
the token to the launch terminal. The secrets loop itself runs traced when the
entrypoint's bash starts with xtrace from `SHELLOPTS`. For an *inherited*
`SHELLOPTS` in `--cowboy-ride`, the launcher removes the export before the
launch (`yolo.sh` line 1723); by reading the code, `yolo --env SHELLOPTS=xtrace`
(in either mode) still sets it for the entrypoint.

**Reproduce** (needs unprivileged user namespaces for bubblewrap):

1. Hook trace:
   `cd "$T/home/project" && env -i PATH="$PATH" HOME="$T/home" YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$T/fixtures/a-token" YOLO_RUNTIME_TOKEN_HELPER="$CHECKOUT/nix/lib/runtime-token.sh" YOLO_CMD_HOOKS_JSON='[{"command":"test -n \"$HAYSTACK_TOKEN\"","tags":[]}]' "$T/yolo-pkg/bin/yolo" --trace cmd true 2> "$T/trace-hook"; echo status=$?`,
   then `grep -c -F -f "$T/fixtures/a-token" "$T/trace-hook"; echo grep-status=$?`.
2. Secrets loop: the same command without `--trace` and `YOLO_CMD_HOOKS_JSON`,
   with `--env SHELLOPTS=xtrace` before `cmd`, stderr to `$T/trace-load`, then
   the same `grep` on `$T/trace-load`.

Expected (secure): `status=0`, and each `grep` prints `0` with `grep-status=1`.
Observed (predicted): each `grep` prints `1` with `grep-status=0`.

**Fix.** In the entrypoint, switch xtrace off unconditionally before the
secrets loop (`{ set +x; } 2>/dev/null`), and do not trace hook statements
expanded once credentials are loaded: trace each hook's text (for example
`printf '+ %s\n'` of the unexpanded command) instead of `set -x`. Optionally
refuse `SHELLOPTS` and `BASH_ENV` through `--env` and the session variables.

**Verify.** Both `grep`s print `0` with status 1; `yolo --trace` still prints
the `exec bwrap` line, the hook commands (unexpanded) and the final exec; a
case in `nix/pkg/yolo/sandbox-entrypoint-test.sh` with a hook that tests a
loaded variable.

### R-B. The Home Manager module accepts what the launcher refuses (Linux)

**Weakness.** `nix/hm/yolo.nix` declares `sessionVariables` (line 587),
`secretSessionVariables` (line 604) and `validatedSessionVariables` (line 629)
independently; its assertions (lines 804 onwards) check only forge tokens
against registered names (lines 847–850). A configuration that registers one
token twice (`HAYSTACK_TOKEN` and `HAYSTACK_TOKEN_FILE`) or sets a registered
name or its `_FILE` partner through `sessionVariables` or
`secretSessionVariables` evaluates and activates, and every launch then fails
at start (`yolo.sh` lines 76 and 675; `yolo-darwin.sh` line 47 and its
`check_registered_token_sources`).

**Reproduce** (evaluation only; this one was run, on Linux). Write
`$T/eval.nix`:

```nix
{ checkout, case }:
let
  flake = builtins.getFlake "path:${checkout}";
  inherit (flake.inputs) nixpkgs;
  lib = nixpkgs.lib;
  yoloModule = import "${checkout}/nix/hm/yolo.nix" { inputs = flake.inputs; };
  # The stub of nix/tests/yolo-forge-tokens-eval.nix.
  stub = { lib, ... }: {
    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
    options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
    options.smind.hm.dev.llm.memorySections = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
    options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
    options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
    options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
    options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
    options.xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
    options.xdg.configHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.config"; };
  };
  cases = {
    twice = { validatedSessionVariables = { HAYSTACK_TOKEN = "/run/invented/a"; HAYSTACK_TOKEN_FILE = "/run/invented/b"; }; };
    session = { validatedSessionVariables.HAYSTACK_TOKEN = "/run/invented/a"; sessionVariables.HAYSTACK_TOKEN_FILE = "/run/invented/b"; };
  };
  evaluated = lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { system = builtins.currentSystem; }; };
    modules = [ yoloModule stub { config.smind.hm.dev.llm.yolo = { codegraph = null; } // cases.${case}; } ];
  };
in map (a: a.message) (builtins.filter (a: !a.assertion) evaluated.config.assertions)
```

then, for `case` in `twice` and `session`:
`nix eval --impure --json --expr "import $T/eval.nix { checkout = \"$CHECKOUT\"; case = \"twice\"; }"`.

Expected (secure): a list with one message naming `HAYSTACK_TOKEN`.
Observed (run): `[]` for both cases.

**Fix.** Assertions in `nix/hm/yolo.nix`: no two keys of
`validatedSessionVariables` share a base name (the key without `_FILE`); no key
of `sessionVariables` or `secretSessionVariables` equals a registered base
name or its `_FILE` partner. Messages name the variable, never a value.

**Verify.** The two evaluations above each return one message; a negative case
per rule in `nix/tests/yolo-forge-tokens-eval.nix`, whose happy configuration
(Haystack registered, an unrelated secret) still evaluates with `[]`.

### R-C. The macOS launcher runs the token helper with the first `bash` on `PATH`

**Weakness.** `nix/pkg/yolo-darwin/yolo-darwin.sh` line 557 runs the helper as
`bash "$helper"`. The wrapper starts the launcher itself with its own bash
because a non-interactive SSH session can put macOS's `/bin/bash` 3.2 first
(`nix/pkg/yolo-darwin/default.nix` lines 119–121), but the helper is not
started that way. Whether the helper's syntax works under 3.2 was not tested.

**Reproduce** (macOS, common setup above):

1. A probe helper that records its interpreter:
   `printf '%s\n' '#!/bin/sh' 'printf "%s\n" "$BASH_VERSION" > "$PROBE_OUT"' 'exec bash "$REAL_HELPER" "$@"' > "$T/probe-helper"; chmod +x "$T/probe-helper"`.
2. In `$T/yolo`, set `export YOLO_RUNTIME_TOKEN_HELPER="$T/probe-helper"` (with
   `$T` written out) and add `export REAL_HELPER=$CHECKOUT/nix/lib/runtime-token.sh PROBE_OUT=$T/bash-version`.
3. Register `HAYSTACK_TOKEN=$T/fixtures/a-token`; run
   `Y cmd /usr/bin/true; echo status=$?` with `PATH=/usr/bin:/bin` among the
   `env` assignments.
4. `cat "$T/bash-version"`.

Expected (secure): the launcher's own bash version (5.x).
Observed (predicted): `3.2.57(1)-release`; `status` then depends on whether the
helper runs under 3.2 (unknown).

**Fix.** Run the helper with the launcher's interpreter, `"$BASH" "$helper"`,
on both launchers, or have the packages export an absolute bash for it.

**Verify.** Step 4 prints the launcher's version with `PATH=/usr/bin:/bin`;
`yolo-darwin-profile` and `yolo-profile` pass.

### R-D. The macOS README misstates where `--env` values appear

**Weakness.** `nix/pkg/yolo-darwin/README.md` line 248 says `--env` values are
not visible in the command-line arguments of the spawned process. The launcher
passes every pair as an argument of `env -i` (`yolo-darwin.sh` lines
1209–1223), which then executes `sandbox-exec`: until then, the values are in
that process's arguments, readable by processes of the same user.

**Reproduce** (macOS): a recording `env` first on `PATH`:
`mkdir "$T/shadow"; printf '%s\n' '#!/bin/sh' 'printf "%s\n" "$@" >> "$ENV_ARGV_OUT"' 'exec /usr/bin/env "$@"' > "$T/shadow/env"; chmod +x "$T/shadow/env"`
(appending: every `env` the launcher runs is recorded);
then `Y --env DEMO_VALUE=invented-marker cmd /usr/bin/true` with
`PATH="$T/shadow:$PATH" ENV_ARGV_OUT="$T/env-argv"` among the `env`
assignments; `grep -c invented-marker "$T/env-argv"; echo grep-status=$?`.

Expected (as the README states): `0`, status 1.
Observed (predicted): `1`, status 0.

**Fix.** Either correct the README (the values pass briefly through the
arguments of an intermediate `env -i`), or start the sandbox from a subshell
that clears the environment and sets each pair with the `export` builtin
before `exec sandbox-exec`, so no pair is ever an argument.

**Verify.** After a README change: the text matches the observation. After a
code change: `$T/env-argv` is not written (no `env` runs) or contains no
marker, the agent still sees `DEMO_VALUE`, and `yolo-darwin-profile` passes.

### R-E. The macOS helper reads the token file again after checking it

**Weakness.** This is the first gap of item D above: the macOS branch of
`nix/lib/runtime-token.sh` (`read_by_path`, lines 82–99) resolves and checks a
path, then `wc` and `cat` open it again, so a replacement in between changes
what is read. Item D describes the code, the second gap (a target name ending
in a newline) with its reproduction, the fix and its verification; this item
adds only the reproduction of the replacement.

**Reproduce** (macOS): a 44-byte replacement (a size change would be caught by
the byte count), a `wc` on `PATH` that re-points the token path once, and the
helper:

1. `printf '%043d\n' 0 | tr 0 Q > "$T/fixtures/q-token-lf"; cp "$T/fixtures/a-token" "$T/swap-token"; mkdir -p "$T/shadow-wc"`
2. `printf '%s\n' '#!/bin/sh' "if [ ! -e $T/swapped ]; then : > $T/swapped; ln -sfn $T/fixtures/q-token-lf $T/swap-token; fi" 'exec /usr/bin/wc "$@"' > "$T/shadow-wc/wc"; chmod +x "$T/shadow-wc/wc"`
3. `env -u MANURE_TOKEN -u MANURE_TOKEN_FILE PATH="$T/shadow-wc:$PATH" bash "$CHECKOUT/nix/lib/runtime-token.sh" MANURE_TOKEN "$T/swap-token" > "$T/out"; echo status=$?; cmp "$T/out" "$T/fixtures/a-token"; echo cmp-status=$?`

Expected (secure): `cmp-status=0` (the bytes that were checked).
Observed (predicted): `status=0`, `cmp-status=1`: the replacement's Q-token was
read.

**Fix and verify.** As in item D.

### Looked at and declined (for information)

- A token typed on the command line under inherited tracing: it is already in
  the caller's own trace and in the installed wrapper's arguments before any
  code of the launcher runs; the launcher refuses it without printing it.
- A token path replaced by a FIFO between the regular-file check and the open
  (`nix/lib/runtime-token.sh`, Linux branch): the launch blocks, but only for
  someone who can already replace the user's token file; no credential is
  exposed.
