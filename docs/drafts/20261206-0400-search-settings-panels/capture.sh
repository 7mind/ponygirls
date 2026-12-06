#!/usr/bin/env bash
# Captures today's panes and the mockup's panes from a Pi that runs in a fixture of its own.
#
# usage: capture.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane alone) for each state.
#
# Pi, the extensions and a Python with Pillow are built from this checkout's flake. The agent directory, the home,
# the project and the tmux server are made under $XDG_RUNTIME_DIR and removed at the end; the model is a scripted
# endpoint on the loopback interface; no embedding service is configured or called. The real ~/.pi/agent is not read.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: capture.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")"); repo=$PWD
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
python=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; python3.withPackages (p: [p.pillow])')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/ssp.XXXXXX")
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
"$python/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 &
provider=$!
# Pi's built-in dark theme, named so that the panes are drawn in its colours and not in palette indexes.
printf '{"theme":"dark"}\n' > "$agent/settings.json"
cat > "$agent/models.json" <<JSON
{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:$port/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}
JSON
# The mockup: its extension, the prototype copy of the shared pane, and the packages the real extensions use.
python3 "$here/prototype-panel.py" "$repo/nix/pkg/pi-extensions/ponygirls-pi-ui/src" "$run/mock/pi-ui-src"
cp "$here/mock/index.ts" "$run/mock/index.ts"
ln -s "$extensions/node_modules" "$run/mock/node_modules"

launcher() { # launcher NAME [extra -e arguments]: writes $run/NAME.sh
  local name=$1; shift
  {
    printf 'cd %q\n' "$run/demo"
    printf 'exec env -i HOME=%q PATH=/usr/bin:/bin LANG=C.UTF-8 COLORTERM=truecolor TERM="$TERM" XDG_RUNTIME_DIR=%q ' "$run/home" "$run/xdg"
    printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 MOCK_EXTENSIONS=%q ' "$agent" "$extensions"
    printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
    printf -- '-e %q -e %q ' "$extensions/ponygirls-context-archive" "$extensions/ponygirls-historian"
    for extra in "$@"; do printf -- '-e %q ' "$extra"; done
    printf -- '--provider scripted --model scripted --approve\n'
  } > "$run/$name.sh"
}
launcher today
launcher mock "$run/mock/index.ts"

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
start() { # start LAUNCHER COLUMNS ROWS
  tm resize-window -t tui:0 -x "$2" -y "$3"
  tm respawn-pane -k -t tui:0.0 bash --noprofile --norc "$run/$1.sh"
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
  "$python/bin/python3" "$here/crop.py" "$out/$1.png" "$out/$1.txt" "$out/$1.pane.png"
}

tm new-session -d -s tui -x 100 -y 34 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; } > "$out/provenance.txt"

ROWS=34
# Which copies of the extensions the running Pi loaded: the paths it lists itself.
start mock 100 "$ROWS"
key C-o; tm capture-pane -p -t tui:0.0 | grep -F -e "$extensions/" -e "$run/mock" | sed "s#$run#FIXTURE#" >> "$out/provenance.txt"
stop

for width in 100 60; do
  # Today, without the switch file.
  start today "$width" "$ROWS"
  command '/context-archive' 'd details'; shot "today-archive-status-$width"
  key d; shot "today-archive-details-$width"; key Escape
  command '/context-archive settings' 'SETTING'; shot "today-archive-settings-session-$width"
  key Tab; key Tab; shot "today-archive-settings-global-$width"; key Escape
  command '/historian' 'd details'; shot "today-historian-status-$width"
  key d; key End; shot "today-historian-details-$width"; key Escape
  command '/historian settings' 'SETTING'; key Down; key Down; key Down; key Tab; key Tab; shot "today-historian-settings-$width"; key Escape
  stop

  # Today, with the switch file written by hand: on, then faulty. No embedding service is configured.
  printf '{"version":1,"enabled":true}\n' > "$agent/context-archive-hybrid.json"
  start today "$width" "$ROWS"
  command '/context-archive' 'd details'; key d; shot "today-archive-details-switch-on-$width"; key Escape
  stop
  printf 'on\n' > "$agent/context-archive-hybrid.json"
  start today "$width" "$ROWS"
  command '/context-archive' 'd details'; key d; shot "today-archive-details-switch-faulty-$width"; key Escape
  stop
  rm "$agent/context-archive-hybrid.json"

  # The mockup.
  start mock "$width" "$ROWS"
  command '/mock-archive-settings off' 'SETTING'; key Down; key Down; shot "mock-archive-settings-off-session-$width"
  key Tab; key Tab; shot "mock-archive-settings-off-$width"
  key Space; shot "mock-archive-settings-staged-$width"
  key C-s; wait_screen 'Saved global' 10; shot "mock-archive-settings-saved-$width"; key Escape
  for state in on no-service faulty managed; do
    command "/mock-archive-settings $state" 'SETTING'; key Down; key Down; key Tab; key Tab; shot "mock-archive-settings-$state-$width"; key Escape
  done
  for state in off on-not-begun on on-request-failed no-service faulty failed saved-on saved-off managed; do
    command "/mock-archive-status $state" 'd details'; shot "mock-archive-status-$state-$width"; key Escape
  done
  for state in no-service faulty-settings available ranked refused failed; do
    command "/mock-historian-status $state" 'd details'; shot "mock-historian-status-$state-$width"; key Escape
  done
  command '/mock-historian-settings' 'SETTING'; key Down; key Down; key Down; key Down; shot "mock-historian-settings-switch-$width"; key Escape
  stop
done
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
