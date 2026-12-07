#!/usr/bin/env bash
# Drives the real status pane /session-index of the built extensions in a fixture account whose worker embeds
# through a scripted embedding service, and captures the fact `Meaning` in its states.
#
# usage: session-index-meaning-evidence.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png and NAME.pane.png for each step and width, print-mode.txt (the
# command's text in a print run), cost.txt (what a pane's reading costs on the fixture's index) and provenance.txt.
#
# As session-index-evidence.sh: Pi and the extensions are built from this checkout's flake; the account, the
# project and the tmux server are made under $XDG_RUNTIME_DIR and removed at the end; the session files are
# invented text; no prompt is sent to the scripted model. The embedding service is the scripted one of the
# extension's tests (session-index-meaning-service.mjs), on the loopback interface: no text leaves the host. It
# is held, and made to fail, by files that this script makes. The real ~/.pi/agent is not read.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: session-index-meaning-evidence.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
mkdir -p "$out"
umask 077
# The long sessions of the fixture: enough passages for the embedding to last while it is looked at.
LONG_ROUNDS=2500

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
tools=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; buildEnv { name = "evidence-tools"; paths = [ (python3.withPackages (p: [p.pillow])) nodejs git ]; }')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/sv.XXXXXX")
provider=""; embedding=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
cleanup() {
  tm kill-server 2>/dev/null || true
  [ -z "$provider" ] || kill "$provider" 2>/dev/null || true
  [ -z "$embedding" ] || kill "$embedding" 2>/dev/null || true
  chmod -R u+w "$run" 2>/dev/null || true
  rm -rf "$run"
}
trap cleanup EXIT

agent="$run/home/.pi/agent"; root="$agent/session-index"; control="$run/control"
mkdir -p "$run/demo" "$run/xdg" "$control"
git -C "$run/demo" init -q
port=$("$tools/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$tools/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 &
provider=$!
# The scripted embedding service, from a copy of the extension in which plain Node resolves its imports.
"$here/session-index-layout.sh" "$run/layout" > /dev/null 2>&1
PATH="$tools/bin:$PATH" "$tools/bin/node" "$here/session-index-meaning-service.mjs" "$run/layout" "$control" > "$run/embedding.log" 2>&1 &
embedding=$!
for _ in $(seq 1 100); do [ -s "$control/search-defaults.json" ] && break; sleep 0.1; done
[ -s "$control/search-defaults.json" ] || { echo "evidence: the embedding service did not start" >&2; cat "$run/embedding.log" >&2; exit 1; }

account() { # a new account with the fixture's session files, the switch on for the account, and no index
  chmod -R u+w "$run/home" 2>/dev/null || true; rm -rf "$run/home" "$control/hold" "$control/fail"; mkdir -p "$agent"
  printf '{"theme":"dark"}\n' > "$agent/settings.json"
  printf '{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:%s/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}\n' "$port" > "$agent/models.json"
  printf '{"version":2,"enabled":true}\n' > "$agent/session-index.json"
  "$tools/bin/node" "$here/session-index-evidence-fixture.mjs" "$agent" "$run/demo" "$LONG_ROUNDS"
}
launch() { # launch [ARGUMENTS OF PI…]
  printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=%q LANG=C.UTF-8 COLORTERM=truecolor TERM="${TERM:-dumb}" XDG_RUNTIME_DIR=%q ' "$run/home" "$tools/bin:/usr/bin:/bin" "$run/xdg"
  printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 ' "$agent"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
  printf -- '-e %q --provider scripted --model scripted --approve' "$extensions/ponygirls-session-index"
  printf ' %q' "$@"; printf '\n'
}
launch > "$run/launch.sh"

wait_screen() { # wait_screen TEXT SECONDS: TEXT as the screen has it once its lines are joined, since a pane wraps
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t tui:0.0 > "$run/current.txt"
    tr -s '[:space:]' ' ' < "$run/current.txt" > "$run/current.flat"
    [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && { echo "evidence: Pi exited" >&2; cat "$run/current.txt" >&2; return 1; }
    grep -Fq -- "$1" "$run/current.flat" && return 0
    sleep 0.1
  done
  echo "evidence: no '$1' on the screen after $2 s" >&2; cat "$run/current.txt" >&2; return 1
}
start() { tm resize-window -t tui:0 -x "$1" -y "$2"; tm respawn-pane -k -t tui:0.0 bash --noprofile --norc "$run/launch.sh"; wait_screen 'scripted' 30; sleep 1.5; }
stop() {
  tm send-keys -t tui:0.0 C-d
  local deadline=$((SECONDS + 15))
  while (( SECONDS < deadline )); do [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && return 0; sleep 0.2; done
  echo "evidence: Pi did not exit" >&2; return 1
}
key() { tm send-keys -t tui:0.0 "$@"; sleep 0.5; }
command() { # command TEXT EXPECTED
  tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.4; tm send-keys -t tui:0.0 Enter
  if ! wait_screen "$2" 3 2>/dev/null; then tm send-keys -t tui:0.0 Enter; wait_screen "$2" 10; fi
  sleep 0.4
}
shot() { # shot NAME
  tm capture-pane -p -e -t tui:0.0 > "$out/$1-$width.ansi"
  tm capture-pane -p -N -t tui:0.0 > "$out/$1-$width.txt"
  ANSI2PNG_FONT=$font ANSI2PNG_FONT_BOLD=$bold "$tools/bin/python3" "$helpers/ansi2png.py" "$out/$1-$width.ansi" "$out/$1-$width.png"
  "$tools/bin/python3" "$here/crop.py" "$out/$1-$width.png" "$out/$1-$width.txt" "$out/$1-$width.pane.png"
}
status_until() { # status_until TEXT SECONDS: opens the status pane again and again until it shows TEXT, and leaves it open
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    command '/session-index' 'esc close'
    grep -Fq -- "$1" "$run/current.flat" && return 0
    key Escape; sleep 0.5
  done
  echo "evidence: the status pane did not come to '$1' within $2 s" >&2; cat "$run/current.txt" >&2; return 1
}

tm new-session -d -s tui -x 100 -y 44 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "commit: $(git rev-parse HEAD)$(git diff --quiet HEAD -- nix flake.nix flake.lock || echo ' (with uncommitted changes)')";
  echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; echo "load: $(cut -d' ' -f1-3 /proc/loadavg)"; } > "$out/provenance.txt"

ROWS=44
for width in 100 60; do
  account
  start "$width" "$ROWS"
  # 1. No embedding service in the account's search settings: the worker indexes, and the fact says off.
  status_until 'idle' 120; shot 1-no-service; key Escape
  # 2. A service is configured while its requests for vectors are held: the worker adopts its model and counts,
  #    and has nothing to rank with.
  touch "$control/hold"; cp "$control/search-defaults.json" "$agent/search-defaults.json"
  status_until 'not embedded' 60; shot 2-nothing-to-rank; key Escape
  # 3. Let go until a graph is saved, then held again: embedding in progress.
  rm "$control/hold"
  status_until 'graph of' 180; touch "$control/hold"; key Escape
  command '/session-index' 'graph of'
  grep -Fq -- 'not embedded' "$run/current.flat" || { echo "evidence: the embedding was complete before it was held" >&2; cat "$run/current.txt" >&2; exit 1; }
  shot 3-embedding; key Escape
  # 4. Let go to its end: complete.
  rm "$control/hold"
  status_until 'passages embedded ·' 600; shot 4-complete; key Escape
  if [ "$width" = 100 ]; then
    # What the command says in a print run of the same account, and what a pane's reading costs on this index.
    launch -p '/session-index' > "$run/print.sh"
    timeout 60 bash --noprofile --norc "$run/print.sh" < /dev/null > "$run/print.out" 2> "$run/print.err"
    sed -n '/^Session index/,$p' "$run/print.err" > "$out/print-mode.txt"
    grep -q '^Meaning: ' "$out/print-mode.txt" || { echo "evidence: the print run said nothing of the fact" >&2; cat "$run/print.err" >&2; exit 1; }
    PATH="$tools/bin:$PATH" "$tools/bin/node" "$here/session-index-trial.mjs" measure --extensions "$run/layout" --root "$root" --account "$agent" --rounds 20 2>&1 | grep -v Warning > "$out/cost.txt"
  fi
  # 5. The service fails: a session is written after it began to, and the worker's request for its vectors fails.
  touch "$control/fail"; sleep 1
  "$tools/bin/node" -e 'const fs = require("node:fs"); const [path, cwd] = process.argv.slice(1); fs.writeFileSync(path, [{ type: "session", version: 3, id: "written-later", timestamp: "2026-12-02T10:00:00.000Z", cwd }, { type: "message", id: "00000001", parentId: null, timestamp: "2026-12-02T10:00:01.000Z", message: { role: "user", content: "Where is the lantern of the quay?", timestamp: 1 } }].map((entry) => JSON.stringify(entry) + "\n").join(""));' \
    "$agent/sessions/--fixture--/2026-12-02T10-00-00-000Z_written-later.jsonl" "$run/demo"
  status_until 'embedding failed' 60; shot 5-failing; key Escape
  rm "$control/fail"
  stop
done
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
