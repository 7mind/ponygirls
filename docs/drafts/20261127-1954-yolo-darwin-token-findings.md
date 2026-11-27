# yolo-darwin: token and settings weaknesses to reproduce and fix on macOS

Status: draft for a person with a macOS machine. Nothing here was run on macOS.
Every "observed" result below is a **prediction from reading the code** at the
commit that adds this file; replace it with what you see.

## Context

`yolo` launches coding agents in a sandbox. On macOS the launcher is
`nix/pkg/yolo-darwin/yolo-darwin.sh` (installed as `yolo`), which confines the
agent with Seatbelt (`sandbox-exec`) using a policy it renders per launch.
Services register runtime tokens with it through the Home Manager option
`smind.hm.dev.llm.yolo.validatedSessionVariables` (Haystack registers
`HAYSTACK_TOKEN`, Manure registers `MANURE_TOKEN_FILE`); the launcher receives
them as `YOLO_VALIDATED_VARS`, one `KEY=fallback-file` line each. A key ending
in `_TOKEN` is delivered as a literal variable through a private composed file;
a key ending in `_TOKEN_FILE` is delivered as a path (`NAME_TOKEN_FILE`) plus a
Seatbelt read grant of that path. Every token is validated by
`nix/lib/runtime-token.sh` (43 base64url characters, optional final LF).

A review found six weaknesses. Numbers 1 to 5 were fixed on the branch
`fix/yolo-token-channels`; this note covers what remains on macOS:

| Item | Weakness | macOS state |
|------|----------|-------------|
| A | (6) the agent can overwrite the projected settings files | open |
| B | (6) a token file inside the workspace is writable by the agent | open |
| C | (4, remainder) the token file is granted and opened by name after the check | open |
| D | (1–3) token variables in host processes, `--env` | fixed in the shared code path; confirm on macOS |
| E | (4) store check in the helper uses `realpath` | fixed; confirm on macOS |

Linux (number 5, a file under `/nix` not mounted) has no macOS counterpart:
Seatbelt grants are rules, not mounts.

Line numbers refer to `nix/pkg/yolo-darwin/yolo-darwin.sh` at the commit that
adds this file. Use invented token values only (the commands below build one),
never a real token, and a throwaway named profile.

Common setup for the reproductions (an invented token in valid format, a
project directory, a token file outside it):

```bash
export TOKEN="$(printf '%043d' 0 | tr 0 A)"
mkdir -p ~/yolo-token-test/project && cd ~/yolo-token-test/project
printf '%s\n' "$TOKEN" > ../outside-token && chmod 600 ../outside-token
```

"Register `KEY=PATH`" below means: the installed `yolo` is a wrapper script
that exports its settings (among them `YOLO_VALIDATED_VARS` and
`YOLO_RUNTIME_TOKEN_HELPER` when a token is configured) and then runs
`exec bash <store path>/yolo-darwin.sh`. Copy it
(`cp "$(readlink -f "$(command -v yolo)")" ~/yolo-token-test/yolo`), set its
`export YOLO_VALIDATED_VARS=` line to `'KEY=PATH'` (add that line and the
helper line if they are missing; the helper is
`nix/lib/runtime-token.sh` of the same checkout), and run
`~/yolo-token-test/yolo` wherever the steps say `yolo`. Unset `MANURE_TOKEN`,
`MANURE_TOKEN_FILE`, `HAYSTACK_TOKEN` and `HAYSTACK_TOKEN_FILE` in the shell
first unless a step sets them.

## A. Projected settings files are writable (finding 6)

**Weakness.** A named profile has no bind mounts on macOS, so the launcher
copies the Home Manager assets (Pi: `settings.json`, `mcp.json`, `extensions`,
`skills`, `prompts`, `AGENTS.md`, ...; Claude: `settings.json`, `CLAUDE.md`, ...)
into the profile directory (`sync_profile_asset`, lines 897–911, `cp -RL` at
910; driven by `reshare_profile_assets`/`prepare_profile_assets`, lines
913–944). The policy then grants the whole profile directory read-write
(lines 780–787: `subpath ".../.config/yolo/NAME/pi"` with `file-write*`). The
agent can therefore rewrite the copies for the rest of the session: change
Pi's `settings.json`, add an MCP server to `mcp.json`, or edit extension code
that a later `/reload` in the same session executes. The next launch notices
the difference, moves the edited copy to `NAME.yolobak-N` and copies the
managed asset again (lines 900–909), so the change does not outlive the
session, but it is in effect during it. (For the default profile the policy
grants `~/.pi`, `~/.claude`, `~/.codex` read-write by design, lines 740–751;
there an edit persists on the host. That is a design decision, listed here
only so it is not mistaken for this item.)

**Reproduce.**

1. `yolo --profile tokentest cmd bash -c 'ls -l "$PI_CODING_AGENT_DIR/settings.json"; printf "{}\n" > "$PI_CODING_AGENT_DIR/settings.json"; echo write-status=$?'`
2. `yolo --profile tokentest cmd bash -c 'mv "$PI_CODING_AGENT_DIR/mcp.json" "$PI_CODING_AGENT_DIR/mcp.json.moved"; echo rename-status=$?'`
3. `ls ~/.config/yolo/tokentest/pi/` on the host.

Expected (secure): `write-status` and `rename-status` nonzero ("Operation not
permitted"); the copies are unchanged.
Observed (predicted): both 0; `settings.json` contains `{}` until the next
launch, which leaves `settings.json.yolobak-1` behind.

**Proposed change.** After `prepare_profile_assets`, render a deny for every
projected asset of the active profile after the profile grant (Seatbelt is
last-match-wins): `(deny file-write* (literal ASSET))` for files and
`(deny file-write* (literal DIR) (subpath DIR))` for directories, on both the
logical and the canonical path. Do not reuse `_render_pinned_path`: it denies
`file-write-create`/`file-write-unlink` on every ancestor, which would stop
the agent from creating its own state in the profile directory. Whether a
literal `file-write*` deny also blocks `rename(2)` over the asset and
`unlink(2)` of it must be checked (step 2 above covers rename; add
`rm` and `ln -sf other ASSET`); if not, add `file-write-unlink` and
`file-write-create` denies on the asset literals themselves. Generate the list
from the same `assets=(...)` arrays `reshare_profile_assets` uses, so the two
cannot diverge, and add a golden-policy case to
`nix/pkg/yolo-darwin/profile-test.sh` (`testdata/profile-foo.sb`).

**Verify.** Steps 1 and 2 (plus `rm` and `ln -sf`) fail with "Operation not
permitted"; Pi still starts in the profile and writes its sessions, `auth.json`
and lock directory; `nix build .#checks.<system>.yolo-darwin-profile` passes
with the new golden policy; the manual Seatbelt checklist in
`nix/pkg/yolo-darwin/README.md` still passes.

## B. A token file inside the workspace is writable (finding 6)

**Weakness.** The working directory is granted read-write
(`_render_yolo_rules`, lines 740–742, `subpath PWD` with `file-write*`). A
file-mode token whose path lies inside it gets an additional read grant
(`EXTRA_RO_PATHS`, line 1028, rendered by `_render_one_path_grant` and
`_render_path_grant`, lines 638–662), but an `allow file-read*` rule revokes
nothing: the earlier write grant still matches writes. The agent can replace
or delete the token file, which host-side users of the same file (other
sessions, `haystack-run`, the Manure CLI on the host) then read.

**Reproduce.**

1. `cp ../outside-token ./inside-token` (inside the project directory).
2. Register `MANURE_TOKEN_FILE=$PWD/inside-token` (see Common setup).
3. `yolo cmd bash -c 'printf "%043d\n" 0 | tr 0 Q > "$MANURE_TOKEN_FILE"; echo write-status=$?'`
4. On the host: `cat ./inside-token`.

Expected (secure): `write-status` nonzero; the file still holds the A-token.
Observed (predicted): 0; the file now holds the Q-token.

**Proposed change.** Either (preferred, as on Linux) deliver a private copy:
write the validated bytes to a 0600 file next to the composed secrets file
(`mktemp "${TMPDIR:-/tmp}/yolo-darwin-token.XXXXXX"`, registered in
`CLEANUP_FILES`), grant read on that copy only, deny writes to it, and set
`NAME_TOKEN_FILE` to it; the original path is then neither granted nor
exposed. Or keep path transport and render
`(deny file-write* (literal PATH) (literal CANONICAL))` for every file-mode
token after all grants. The copy also closes item C.

**Verify.** Step 3 fails with "Operation not permitted" (or, with the copy,
writes only to the copy, which is removed on exit, and step 4 shows the
A-token); `manure whoami` (or the Haystack CLI) works inside the sandbox; a
profile-test case asserts the grant and the absence of the original path.

## C. The token file is used by name after the check (finding 4, remainder)

**Weakness.** The launcher validates the token file through the helper, which
now resolves the path and refuses one inside the Nix store (fixed, see E). The
macOS launcher then still hands over the *path*: it grants it (logical and
canonical spelling, resolved again at render time, lines 651–662) and sets
`NAME_TOKEN_FILE` to it (lines 1028–1029). The client opens it later. Whoever can
write a directory on that path, or the path itself if it is a symlink in a
writable place (the workspace), can re-point it between the check and the use:
to a store file (defeating the store check) or to another file the base policy
lets the agent read. The grant is also silently dropped if the path vanished
before rendering (`[[ -e "$raw" ]] || return 0`, line 654); the client then
fails to open it, which is visible but late. Linux no longer has this gap: it
binds a private copy of the validated bytes.

**Reproduce.**

1. `ln -s ../outside-token ./link-token`; register
   `MANURE_TOKEN_FILE=$PWD/link-token`.
2. Pick any store file:
   `S="$(readlink -f "$(command -v bash)")"`.
3. `yolo cmd bash -c "ln -sfn '$S' \"\$MANURE_TOKEN_FILE\"; head -c 16 \"\$MANURE_TOKEN_FILE\" | od -c | head -1; echo read-status=\$?"`

Expected (secure): the agent cannot re-point what the client reads; the client
reads the validated A-token.
Observed (predicted): the symlink is replaced (the workspace is writable) and
the read through it succeeds, returning the store file's bytes.

**Proposed change.** The private copy from item B. With it, the bytes the
client reads are the bytes the helper validated, and no host path is granted
by name.

**Verify.** Step 3 shows the copy's bytes (A-token) or "No such file" for the
re-pointed link outside the copy; the store refusal still applies at launch
(item E).

## D. Token variables in host processes and `--env` (findings 1–3): confirm

These were fixed in the macOS launcher too, because
`nix/pkg/yolo-darwin/profile-test.sh` executes the changed lines on Linux with
a stand-in for `sandbox-exec` (check `yolo-darwin-profile`). The resolution
block (lines 449–489) runs before any host-side helper: the caller's
`NAME_TOKEN`/`NAME_TOKEN_FILE` reach only the runtime-token helper, results
wait in bash arrays (never exported), both variables are unset afterwards, and
`--env NAME_TOKEN=...` / `--env NAME_TOKEN_FILE=...` for a registered token
are refused. Not observed on macOS. To confirm there:

1. `export token=caller-value; export MANURE_TOKEN="$TOKEN"`; register
   `MANURE_TOKEN_FILE` with a fallback; add a host pre-start hook that runs
   `env > ~/yolo-token-test/hook-env` (`hooks.pre-start.host`), launch
   `yolo pi` and quit. Expected: `grep -c AAAA ~/yolo-token-test/hook-env`
   prints 0.
2. `yolo --env MANURE_TOKEN="$TOKEN" cmd true`. Expected: exit 1 and
   `Error: --env cannot set the registered token variable MANURE_TOKEN; ...`,
   without the value.

## E. Store check uses `realpath` (finding 4): confirm

`nix/lib/runtime-token.sh` now runs `realpath -- FILE` and compares the result
with `${NIX_STORE_DIR:-/nix/store}` (resolved). macOS ships `/usr/bin/realpath`
since macOS 13; on an older system without it on `PATH` the helper refuses
every token file ("token file path cannot be resolved") instead of skipping
the check. To confirm:

1. `ln -s "$(readlink -f "$(command -v bash)")" ~/yolo-token-test/store-link`;
   register `MANURE_TOKEN_FILE=$HOME/yolo-token-test/store-link`;
   `yolo cmd true`. Expected: exit 3,
   `runtime-token: MANURE_TOKEN: token file resolves into the Nix store`.
2. Register `../outside-token` (absolute path); `yolo cmd true` exits 0.
