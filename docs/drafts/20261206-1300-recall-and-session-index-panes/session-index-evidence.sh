#!/usr/bin/env bash
# Drives the real panes /session-index and /session-index settings of the built extensions as a user, in a fixture
# account with a real worker over fixture session files, and captures each step.
#
# usage: session-index-evidence.sh HELPERS OUT_DIR [off]        (from the root of the repository)
#
# With `off`, only the steps of an account that has the index off (01 to 07) are driven again, into an OUT_DIR
# that holds the captures of a whole run: their files are replaced, and provenance.txt gains a line.
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane or the dialog alone) for each
# step and width, rpc-mode.txt and print-mode.txt (what the commands say without a terminal interface) and
# provenance.txt.
#
# Pi and the extensions are built from this checkout's flake. The agent directory, the home, the project and the
# tmux server are made under $XDG_RUNTIME_DIR and removed at the end; the session files are invented text
# (session-index-evidence-fixture.mjs). The model is a scripted endpoint on the loopback interface, and no prompt
# is sent to it. The real ~/.pi/agent is not read. The worker is the real one, started by the session when the
# pane saves the switch; the script holds it still with SIGSTOP where a state must stay on the screen for a
# capture, and lets it go on with SIGCONT. Only the worker of the fixture's own Pi is signalled.
set -euo pipefail

[ $# -eq 2 ] || { [ $# -eq 3 ] && [ "$3" = off ]; } || { echo "usage: session-index-evidence.sh HELPERS OUT_DIR [off]" >&2; exit 2; }
steps=${3:-all}
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
tools=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; buildEnv { name = "evidence-tools"; paths = [ (python3.withPackages (p: [p.pillow])) nodejs git ]; }')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/sx.XXXXXX")
provider=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
worker=""
cleanup() {
  [ -z "$worker" ] || kill -CONT "$worker" 2>/dev/null || true
  tm kill-server 2>/dev/null || true
  [ -z "$provider" ] || kill "$provider" 2>/dev/null || true
  chmod -R u+w "$run" 2>/dev/null || true
  rm -rf "$run"
}
trap cleanup EXIT

# The fixture: an account whose agent directory is ~/.pi/agent, and a project outside its home.
agent="$run/home/.pi/agent"; root="$agent/session-index"
mkdir -p "$run/demo" "$run/xdg"
git -C "$run/demo" init -q
port=$("$tools/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$tools/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 &
provider=$!
account() { # a new account with the fixture's session files and no index
  chmod -R u+w "$run/home" 2>/dev/null || true; rm -rf "$run/home"; mkdir -p "$agent"
  printf '{"theme":"dark"}\n' > "$agent/settings.json"
  printf '{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:%s/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}\n' "$port" > "$agent/models.json"
  "$tools/bin/node" "$here/session-index-evidence-fixture.mjs" "$agent" "$run/demo"
}

launch() { # launch [ARGUMENTS OF PI…]: the command line of Pi in the fixture, with the session index and the overview
  printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=%q LANG=C.UTF-8 COLORTERM=truecolor TERM="${TERM:-dumb}" XDG_RUNTIME_DIR=%q ' "$run/home" "$tools/bin:/usr/bin:/bin" "$run/xdg"
  printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 ' "$agent"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
  for name in ponygirls-session-index ponygirls-pony; do printf -- '-e %q ' "$extensions/$name"; done
  printf -- '--provider scripted --model scripted --approve'
  printf ' %q' "$@"; printf '\n'
}
launch > "$run/launch.sh"

pane=tui:0.0
wait_screen() { # wait_screen TEXT SECONDS: TEXT as the screen has it once its lines are joined, since a pane wraps
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t "$pane" > "$run/current.txt"
    tr -s '[:space:]' ' ' < "$run/current.txt" > "$run/current.flat"
    [[ $(tm display-message -p -t "$pane" '#{pane_dead}') == 1 ]] && { echo "evidence: Pi exited" >&2; cat "$run/current.txt" >&2; return 1; }
    grep -Fq -- "$1" "$run/current.flat" && return 0
    sleep 0.1
  done
  echo "evidence: no '$1' on the screen after $2 s" >&2; cat "$run/current.txt" >&2; return 1
}
start() { # start COLUMNS ROWS
  tm resize-window -t "${pane%.*}" -x "$1" -y "$2"
  tm respawn-pane -k -t "$pane" bash --noprofile --norc "$run/launch.sh"
  wait_screen 'scripted' 30; sleep 1.5
}
stop() {
  tm send-keys -t "$pane" C-d
  local deadline=$((SECONDS + 15))
  while (( SECONDS < deadline )); do [[ $(tm display-message -p -t "$pane" '#{pane_dead}') == 1 ]] && return 0; sleep 0.2; done
  echo "evidence: Pi did not exit" >&2; return 1
}
key() { tm send-keys -t "$pane" "$@"; sleep 0.5; }
expect() { wait_screen "$1" 10; } # expect TEXT: what the step must show, or the run ends here
command() { # command TEXT EXPECTED: the first Enter may only accept the completion of an argument
  tm send-keys -t "$pane" -l -- "$1"; sleep 0.4; tm send-keys -t "$pane" Enter
  if ! wait_screen "$2" 3 2>/dev/null; then tm send-keys -t "$pane" Enter; wait_screen "$2" 10; fi
  sleep 0.4
}
shot() { # shot NAME [FIRST]: the screen, and the pane alone; with FIRST a dialog of Pi's own, from the row with that text
  tm capture-pane -p -e -t "$pane" > "$out/$1-$width.ansi"
  tm capture-pane -p -N -t "$pane" > "$out/$1-$width.txt"
  ANSI2PNG_FONT=$font ANSI2PNG_FONT_BOLD=$bold "$tools/bin/python3" "$helpers/ansi2png.py" "$out/$1-$width.ansi" "$out/$1-$width.png"
  "$tools/bin/python3" "$here/crop.py" "$out/$1-$width.png" "$out/$1-$width.txt" "$out/$1-$width.pane.png" ${2:+"$2"}
}
# The worker that the fixture's Pi started: a process of this checkout's bundle whose parents lead to the pane's.
find_worker() {
  local top candidate at
  top=$(tm display-message -p -t tui:0.0 '#{pane_pid}')
  for candidate in $(pgrep -f -- "$extensions/ponygirls-session-index/src/worker-process.ts" || true); do
    at=$candidate
    for _ in 1 2 3 4; do at=$(ps -o ppid= -p "$at" 2>/dev/null | tr -d ' '); [ -n "$at" ] || break; [ "$at" = "$top" ] && { echo "$candidate"; return 0; }; done
  done
  return 1
}
hold() { worker=$(find_worker) || { echo "evidence: the fixture's Pi runs no worker" >&2; return 1; }; kill -STOP "$worker"; }
go_on() { kill -CONT "$worker"; worker=""; }
status_until() { # status_until TEXT SECONDS: opens the status pane again and again until it shows TEXT, and leaves it open
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    command '/session-index' 'esc close'
    grep -Fq -- "$1" "$run/current.flat" && return 0
    key Escape; sleep 0.5
  done
  echo "evidence: the status pane did not come to '$1' within $2 s" >&2; cat "$run/current.txt" >&2; return 1
}
settings() { command '/session-index settings' 'Session index settings'; } # the settings pane, on the session tab
setting_row() { settings; key Tab; key Tab; key Down; expect 'Saved to'; } # the row Activity indexed on the global tab
choose() { # choose DOWNS EXPECTED: opens the value list of the selected row, moves down and takes the value
  key Enter; expect 'main sessions (default) ·'
  for _ in $(seq 1 "$1"); do key Down; done
  key Enter; expect "$2"
}

tm new-session -d -s tui -x 100 -y 44 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
tm set-option -g history-limit 20000
commit="$(git rev-parse HEAD)$(git diff --quiet HEAD -- nix flake.nix flake.lock || echo ' (with uncommitted changes)')"
if [ "$steps" = off ]; then
  echo "steps 01 to 07 driven again: commit $commit; extensions $extensions; date $(date -u +%Y-%m-%dT%H:%MZ)" >> "$out/provenance.txt"
else
  { echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "commit: $commit";
    echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; echo "load: $(cut -d' ' -f1-3 /proc/loadavg)"; } > "$out/provenance.txt"
fi

ROWS=44
account
if [ "$steps" = all ]; then
  # Which copies of the extensions the running Pi loaded: the paths it lists itself.
  width=100; start 100 "$ROWS"
  key C-o; tm capture-pane -p -t "$pane" | grep -F -e "$extensions/" | sed 's/^ *//' >> "$out/provenance.txt"
  stop
fi

for width in 100 60; do
  account
  start "$width" "$ROWS"
  # 1. Off, the default: the status pane, and the settings pane on its three tabs.
  command '/session-index' 'the index is not read'; shot 01-off; key Escape
  settings; expect 'Applies to this session only'; shot 02-settings-session
  key Tab; shot 03-settings-project
  key Tab; shot 04-settings-global
  key Down; expect 'Saved to'; shot 05-setting-global
  key Enter; expect 'not read: the session index is off'; shot 06-value-list-off 'Activity indexed'
  key Escape; expect 'Session index settings'
  key Tab; expect 'One index for the whole account'; shot 07-setting-closed
  if [ "$steps" = off ]; then key Escape; stop; continue; fi
  # 2. On for the account: saved, and the worker runs at once. It is held in its first file.
  key Tab; key Tab; key Up; key Space; expect 'unsaved change'
  key C-s; expect 'Saved global'
  hold
  shot 08-saved-on; key Escape
  command '/session-index' 'first build'; shot 09-first-build; key Escape
  # 3. It reads on; held again when a file is read to its end.
  go_on
  status_until 'indexing ·' 60; hold; key Escape
  command '/session-index' 'indexing ·'; shot 10-indexing; key Escape
  setting_row; expect 'to read:'; shot 11-setting-indexing
  key Enter; expect 'counted in'; shot 12-value-list-part 'Activity indexed'
  key Escape; expect 'Session index settings'; key Escape
  # 4. A worker that stands still does not renew its lease, which expires after 30 s.
  sleep 32
  command '/session-index' 'has expired'; shot 13-lease-expired; key Escape
  # 5. It goes on and comes to its end: up to date.
  go_on
  status_until 'idle' 120; shot 14-up-to-date; key Escape
  # 6. A change of the setting: every session. Saved while the worker is held, so that what is to be done stays.
  setting_row; hold
  key Enter; expect 'main sessions (default) ·'; shot 15-value-list 'Activity indexed'
  key Down; key Enter; expect 'every session •'
  key C-s; expect 'Saved global'; shot 16-setting-saved; key Escape
  command '/session-index' 'to add'; shot 17-change-adding; key Escape
  go_on
  status_until 'idle' 120; key Escape
  # 7. And back to none: the activity is to be removed.
  setting_row; hold
  choose 2 'none •'
  key C-s; expect 'Saved global'; key Escape
  command '/session-index' 'to remove'; shot 18-change-removing; key Escape
  go_on
  status_until 'idle' 120; key Escape
  # 8. Another session of the account: its worker waits, and its pane names the holder as another session's.
  tm split-window -d -t tui:0 -l 50% bash --noprofile --norc "$run/launch.sh"
  pane=tui:0.1
  wait_screen 'scripted' 30; sleep 1.5
  command '/session-index' "another session's worker"; shot 19-other-session
  key Escape; stop; tm kill-pane -t tui:0.1; pane=tui:0.0; sleep 0.5
  # 9. A file that cannot be read: the worker records it and goes on.
  chmod 000 "$agent/sessions/--fixture--/2026-12-01T10-00-00-000Z_short-3.jsonl"
  status_until 'Error' 30; shot 20-file-failure; key Escape
  chmod 600 "$agent/sessions/--fixture--/2026-12-01T10-00-00-000Z_short-3.jsonl"
  # 10. A worker that cannot work: the index's directory is opened to others while the session has the switch off,
  #     and the worker that the switch then starts ends by itself.
  settings; key Space; expect 'unsaved change'; key C-s; expect 'Saved session'
  chmod 755 "$root"
  key r; expect 'unsaved change'; key C-s; expect 'Saved session'; key Escape
  status_until "this session's worker ended" 30; shot 21-worker-ended; key Escape
  chmod 700 "$root"
  # 11. A save that is refused: the host's configuration puts a link at the setting's path while a change is staged.
  setting_row
  choose 1 'every session •'
  printf '{"version":1,"indexed":"conversation-only"}\n' > "$run/store-file"; ln -sf "$run/store-file" "$agent/session-index-activity.json"
  key C-s; expect 'Apply did not complete'; shot 22-refused-save; key Escape
  settings; key Tab; key Tab; key Down; expect 'is a symbolic link and is not written here'; shot 23-setting-managed; key Escape
  rm "$agent/session-index-activity.json"
  # 12. The overview lists the entry.
  command '/pony' 'Session index'; shot 24-overview; key Escape
  stop
done

[ "$steps" = all ] || { echo "captured steps 01 to 07 again in $out"; exit 0; }

# Without a terminal interface the commands say their rows as text. RPC mode, in a new session of the account of the
# last run, where a notification reaches the client.
launch --mode rpc --no-session > "$run/rpc.sh"
(printf '%s\n' '{"id":"status","type":"prompt","message":"/session-index"}'; sleep 4; printf '%s\n' '{"id":"settings","type":"prompt","message":"/session-index settings"}'; sleep 4) \
  | (timeout 60 bash --noprofile --norc "$run/rpc.sh" > "$run/rpc.jsonl" 2> "$run/rpc.err" || true)
"$tools/bin/python3" - "$run/rpc.jsonl" > "$out/rpc-mode.txt" <<'PY'
import json, sys
said = [event for event in map(json.loads, filter(str.strip, open(sys.argv[1], encoding="utf-8"))) if event.get("type") == "extension_ui_request" and event.get("method") == "notify"]
texts = [event["message"] for event in said if event["message"].startswith("Session index")]
if len(texts) != 2: sys.exit(f"evidence: {len(texts)} notifications of the two commands in RPC mode, not two")
print("\n\n".join(texts))
PY
# Print runs, in the same account: pi drops notifications there, and puts what the extension writes on the standard
# error; the standard output is the model's answer, and a command is not a prompt.
: > "$out/print-mode.txt"
for asked in '/session-index' '/session-index settings'; do
  launch -p "$asked" > "$run/print.sh"
  timeout 60 bash --noprofile --norc "$run/print.sh" < /dev/null > "$run/print.out" 2> "$run/print.err"
  [ ! -s "$run/print.out" ] || { echo "evidence: the print run wrote to its standard output" >&2; exit 1; }
  { echo "\$ pi -p '$asked'"; sed -n '/^Session index/,$p' "$run/print.err"; echo; } >> "$out/print-mode.txt"
done
[ "$(grep -c '^Session index' "$out/print-mode.txt")" -ge 2 ] || { echo "evidence: a print run said nothing" >&2; cat "$run/print.err" >&2; exit 1; }
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
