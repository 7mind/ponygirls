#!/usr/bin/env bash
# Captures the mockup of the status pane /session-index with the proposed fact of the search by meaning, from a Pi
# that runs in a fixture of its own.
#
# usage: capture.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane alone) for each state and
# width, and provenance.txt.
#
# The way of `capture.sh` of the mockup that the owner confirmed for this pane
# (`docs/drafts/20261206-1300-recall-and-session-index-panes/`): Pi, the extensions and a Python with Pillow are
# built from this checkout's flake; the agent directory, the home, the project and the tmux server are made under
# $XDG_RUNTIME_DIR and removed at the end; the model is a scripted endpoint on the loopback interface and is never
# asked anything. The mock extension stands beside the landed session index, whose own code draws the facts around
# the proposed one. The real ~/.pi/agent is not read, and no session file of anybody is.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: capture.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
crop="$here/../20261206-1300-recall-and-session-index-panes/crop.py"
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
python=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; python3.withPackages (p: [p.pillow])')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/sm.XXXXXX")
provider=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
cleanup() {
  tm kill-server 2>/dev/null || true
  [ -z "$provider" ] || kill "$provider" 2>/dev/null || true
  rm -rf "$run"
}
trap cleanup EXIT

# The fixture: an account whose agent directory is ~/.pi/agent, and a project outside its home.
agent="$run/home/.pi/agent"
mkdir -p "$agent" "$run/demo" "$run/xdg" "$run/mock"
git -C "$run/demo" init -q
port=$("$python/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$python/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 & provider=$!
printf '{"theme":"dark"}\n' > "$agent/settings.json"
printf '{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:%s/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}\n' "$port" > "$agent/models.json"
# The mock, with the packages it imports and the landed session index beside it.
cp "$here/mock/index.ts" "$run/mock/index.ts"
ln -s "$extensions/node_modules" "$run/mock/node_modules"
ln -s "$extensions/ponygirls-session-index" "$run/ponygirls-session-index"

# The context archive is loaded for its badge, which ends a pane's rows.
{
  printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=/usr/bin:/bin LANG=C.UTF-8 COLORTERM=truecolor TERM="$TERM" XDG_RUNTIME_DIR=%q ' "$run/home" "$run/xdg"
  printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 ' "$agent"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
  printf -- '-e %q -e %q --provider scripted --model scripted --approve\n' "$extensions/ponygirls-context-archive" "$run/mock/index.ts"
} > "$run/mock.sh"

wait_screen() { # wait_screen TEXT SECONDS
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t tui:0.0 > "$run/current.txt"
    [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && { echo "capture: Pi exited" >&2; cat "$run/current.txt" >&2; return 1; }
    grep -Fq -- "$1" "$run/current.txt" && return 0
    sleep 0.1
  done
  echo "capture: no '$1' on the screen after $2 s" >&2; cat "$run/current.txt" >&2; return 1
}
start() { # start COLUMNS ROWS
  tm resize-window -t tui:0 -x "$1" -y "$2"
  tm respawn-pane -k -t tui:0.0 bash --noprofile --norc "$run/mock.sh"
  wait_screen 'scripted' 30; sleep 1.5
}
stop() {
  tm send-keys -t tui:0.0 C-d
  local deadline=$((SECONDS + 10))
  while (( SECONDS < deadline )); do [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && return 0; sleep 0.2; done
  echo "capture: Pi did not exit" >&2; return 1
}
key() { tm send-keys -t tui:0.0 "$@"; sleep 0.5; }
command() { # command TEXT EXPECTED: the first Enter may only accept the completion of an argument
  tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.4; tm send-keys -t tui:0.0 Enter
  if ! wait_screen "$2" 2 2>/dev/null; then tm send-keys -t tui:0.0 Enter; wait_screen "$2" 10; fi
  sleep 0.4
}
shot() { # shot NAME
  tm capture-pane -p -e -t tui:0.0 > "$out/$1.ansi"
  tm capture-pane -p -N -t tui:0.0 > "$out/$1.txt"
  ANSI2PNG_FONT=$font ANSI2PNG_FONT_BOLD=$bold "$python/bin/python3" "$helpers/ansi2png.py" "$out/$1.ansi" "$out/$1.png"
  "$python/bin/python3" "$crop" "$out/$1.png" "$out/$1.txt" "$out/$1.pane.png"
}

tm new-session -d -s tui -x 100 -y 40 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "commit: $(git rev-parse HEAD)"; echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; } > "$out/provenance.txt"

ROWS=40
for width in 100 60; do
  start "$width" "$ROWS"
  at=0
  for state in none nothing embedding complete failing again; do
    at=$((at + 1))
    command "/mock-meaning $state" 'Meaning'; shot "$at-$state-$width"; key Escape
  done
  stop
done
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
