#!/usr/bin/env bash
# Captures the web search pane as it is today and the mockup's panes, from a Pi that runs in a fixture of its own.
#
# usage: capture.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane alone) for each state.
#
# Pi, the extensions, the search hub and a Python with Pillow are built from this checkout's flake. The agent
# directory, the home, the project and the tmux server are made under $XDG_RUNTIME_DIR and removed at the end. The
# model is a scripted endpoint on the loopback interface and is never asked anything. The web search pane's two
# sources are a scripted search service on the loopback interface: no request leaves the host. The real
# ~/.pi/agent is not read.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: capture.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent' '.#pi-search-hub')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
hub=$(printf '%s\n' "$built" | grep -- '-pi-search-hub-')
python=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; python3.withPackages (p: [p.pillow])')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/rp.XXXXXX")
provider=""; search=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
cleanup() {
  tm kill-server 2>/dev/null || true
  [ -z "$provider" ] || kill "$provider" 2>/dev/null || true
  [ -z "$search" ] || kill "$search" 2>/dev/null || true
  rm -rf "$run"
}
trap cleanup EXIT

# The fixture: an account whose agent directory is ~/.pi/agent, and a project outside its home.
agent="$run/home/.pi/agent"
mkdir -p "$agent/extensions" "$run/demo" "$run/xdg" "$run/mock"
git -C "$run/demo" init -q
free_port() { "$python/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])"; }
port=$(free_port); "$python/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 & provider=$!
searching=$(free_port); "$python/bin/python3" "$here/fake_search.py" "$searching" > "$run/search.log" 2>&1 & search=$!
printf '{"theme":"dark"}\n' > "$agent/settings.json"
cat > "$agent/models.json" <<JSON
{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:$port/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}
JSON
# The search hub's settings: one main source and one that is always included, both the loopback service.
cat > "$agent/extensions/search.json" <<JSON
{"defaultBackend":"fastcrw","selectionStrategy":"sequential","combine":true,"combineMode":"targeted","targetUsableSources":3,
 "alwaysInclude":{"searxng":{"timeoutMs":3000,"maxResults":3}},"papers":{"sources":{}},
 "backends":{"fastcrw":{"enabled":true,"apiKey":"FASTCRW_API_KEY","baseUrl":"http://127.0.0.1:$searching"},
             "searxng":{"enabled":true,"instanceUrl":"http://127.0.0.1:$searching"}}}
JSON
cp "$here/mock/index.ts" "$run/mock/index.ts"
ln -s "$extensions/node_modules" "$run/mock/node_modules"

launcher() { # launcher NAME EXTENSION: writes $run/NAME.sh; the context archive is loaded for its badge, which ends a pane's rows
  {
    printf 'cd %q\n' "$run/demo"
    printf 'exec env -i HOME=%q PATH=/usr/bin:/bin LANG=C.UTF-8 COLORTERM=truecolor TERM="$TERM" XDG_RUNTIME_DIR=%q ' "$run/home" "$run/xdg"
    printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 FASTCRW_API_KEY=dummy ' "$agent"
    printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
    printf -- '-e %q -e %q --provider scripted --model scripted --approve\n' "$extensions/ponygirls-context-archive" "$2"
  } > "$run/$1.sh"
}
launcher today "$hub/extensions/search-hub.ts"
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
expect() { wait_screen "$1" 10; }
command() { # command TEXT EXPECTED: the first Enter may only accept the completion of an argument
  tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.4; tm send-keys -t tui:0.0 Enter
  if ! wait_screen "$2" 2 2>/dev/null; then tm send-keys -t tui:0.0 Enter; wait_screen "$2" 10; fi
  sleep 0.4
}
shot() { # shot NAME [FIRST]: FIRST is a text of the first row to keep, where the screen holds no pane title
  tm capture-pane -p -e -t tui:0.0 > "$out/$1.ansi"
  tm capture-pane -p -N -t tui:0.0 > "$out/$1.txt"
  ANSI2PNG_FONT=$font ANSI2PNG_FONT_BOLD=$bold "$python/bin/python3" "$helpers/ansi2png.py" "$out/$1.ansi" "$out/$1.png"
  "$python/bin/python3" "$here/crop.py" "$out/$1.png" "$out/$1.txt" "$out/$1.pane.png" "${@:2}"
}
query() { # query TEXT EXPECTED: one test search in the web search pane
  tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.3; tm send-keys -t tui:0.0 Enter; expect "$2"; sleep 0.5
}

tm new-session -d -s tui -x 100 -y 40 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "search hub: $hub"; echo "commit: $(git rev-parse HEAD)"; echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; } > "$out/provenance.txt"

ROWS=40
for width in 100 60; do
  # The web search pane as it is: before a search, a test, and the statistics after three tests.
  start today "$width" "$ROWS"
  command '/websearch' 'next tab'; shot "today-websearch-stats-fresh-$width"
  key Tab; key Tab; key Tab; expect 'Enter a query above'; shot "today-websearch-test-idle-$width"
  query 'pane layout' 'Search result'; shot "today-websearch-test-result-$width"
  key BTab; key BTab; key BTab; expect 'LAST'
  key Tab; key Tab; key Tab; key C-u; query 'a broken thing' 'Search result'
  key C-u; query 'nothing at all' 'Search'
  key BTab; key BTab; key BTab; sleep 0.5; shot "today-websearch-stats-used-$width"
  key '?'; expect 'policy and legend'; shot "today-websearch-policy-$width"; key Escape
  key Escape
  stop

  start mock "$width" "$ROWS"
  # /recall
  command '/mock-recall none' 'next tab'; shot "recall-sources-none-$width"
  key Tab; expect 'No source is installed'; shot "recall-stats-none-$width"; key Escape
  command '/mock-recall fresh' 'next tab'; shot "recall-sources-fresh-$width"
  key Tab; expect 'has not called recall'; shot "recall-stats-fresh-$width"
  key '?'; expect 'legend'; shot "recall-legend-$width"; key Escape; key Escape
  command '/mock-recall used stats' 'next tab'; shot "recall-stats-used-$width"; key Escape
  command '/mock-recall full' 'next tab'; shot "recall-sources-full-$width"
  key Tab; shot "recall-stats-full-$width"; key Escape
  # /session-index
  for state in off building current other-lease removing failed with-meaning; do
    command "/mock-session-index $state" 'd details'; shot "index-status-$state-$width"; key Escape
  done
  # /session-index settings
  command '/mock-session-settings off' 'SETTING'; shot "index-settings-off-$width"
  key Down; expect 'One index for the whole account'; shot "index-settings-activity-session-$width"; key Escape
  command '/mock-session-settings on' 'SETTING'; shot "index-settings-on-$width"
  key Down; key Tab; key Tab; expect 'edit'; shot "index-settings-activity-global-$width"
  key Enter; expect 'navigate'; sleep 0.5; shot "index-settings-activity-editor-$width" ' Activity indexed'
  key Down; key Enter; expect '1 unsaved change in global'; shot "index-settings-activity-staged-$width"
  key C-s; wait_screen 'Saved global' 10; shot "index-settings-activity-saved-$width"; key Escape
  command '/mock-session-settings removing' 'SETTING'; key Down; key Tab; key Tab; expect 'removing'; shot "index-settings-removing-$width"; key Escape
  stop
done
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
