#!/usr/bin/env bash
# Drives the real pane /recall of the built extensions as a user, in a fixture account, and captures each step.
#
# usage: evidence.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane alone) for each step and
# width, rpc-mode.txt and print-mode.txt (what the command says without a terminal interface) and provenance.txt.
#
# Pi and the extensions are built from this checkout's flake. The agent directory, the home, the project and the
# tmux server are made under $XDG_RUNTIME_DIR and removed at the end. The model is a scripted endpoint on the
# loopback interface: a prompt "CALL recall {…}" makes it call the tool. The two sources are the real Historian and
# the real context archive of that account; no request leaves the host. The real ~/.pi/agent is not read.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: evidence.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
tools=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; buildEnv { name = "evidence-tools"; paths = [ (python3.withPackages (p: [p.pillow])) nodejs git ]; }')
font=$(fc-match -f '%{file}' 'DejaVu Sans Mono'); bold=$(fc-match -f '%{file}' 'DejaVu Sans Mono:bold')

run=$(mktemp -d "$XDG_RUNTIME_DIR/rp.XXXXXX")
provider=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
cleanup() {
  tm kill-server 2>/dev/null || true
  [ -z "$provider" ] || kill "$provider" 2>/dev/null || true
  chmod -R u+w "$run" 2>/dev/null || true
  rm -rf "$run"
}
trap cleanup EXIT

# The fixture: an account whose agent directory is ~/.pi/agent, and a project outside its home.
agent="$run/home/.pi/agent"; block="$run/block-archive"
mkdir -p "$run/demo" "$run/xdg" "$run/hook" "$run/journal/node_modules/@earendil-works"
git -C "$run/demo" init -q
port=$("$tools/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$tools/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 &
provider=$!
account() { # a new account: the statistics, the journal and the sessions of the run before are gone
  chmod -R u+w "$run/home" 2>/dev/null || true; rm -rf "$run/home" "$block"; mkdir -p "$agent"
  printf '{"theme":"dark"}\n' > "$agent/settings.json"
  printf '{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:%s/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}\n' "$port" > "$agent/models.json"
}
cp "$here/evidence-hook.ts" "$run/hook/index.ts"; ln -s "$extensions/node_modules" "$run/hook/node_modules"
# The Historian's own fixture writes the journal's episode: its files are copied beside the packages they import.
sdk="$pi/lib/node_modules/pi-monorepo"
cp -r "$extensions/ponygirls-historian" "$extensions/ponygirls-inbox" "$run/journal/"; cp "$here/evidence-journal.mjs" "$run/journal/"; chmod -R u+w "$run/journal"
ln -s "$extensions/node_modules/@ponygirls" "$run/journal/node_modules/@ponygirls"
ln -s "$sdk" "$run/journal/node_modules/@earendil-works/pi-coding-agent"
for package in pi-ai pi-agent-core pi-tui; do ln -s "$sdk/node_modules/@earendil-works/$package" "$run/journal/node_modules/@earendil-works/$package"; done
ln -s "$sdk/node_modules/typebox" "$run/journal/node_modules/typebox"
episode() { (cd "$run/journal" && HOME="$run/home" PATH="$tools/bin:/usr/bin:/bin" "$tools/bin/node" evidence-journal.mjs "$agent" "$run/demo"); }

launch() { # launch [ARGUMENTS OF PI…]: the command line of Pi in the fixture, with the three extensions, the hook and the overview
  printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=%q LANG=C.UTF-8 COLORTERM=truecolor TERM="${TERM:-dumb}" XDG_RUNTIME_DIR=%q ' "$run/home" "$tools/bin:/usr/bin:/bin" "$run/xdg"
  printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 RECALL_EVIDENCE_BLOCK=%q ' "$agent" "$block"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
  for name in ponygirls-context-archive ponygirls-historian ponygirls-recall ponygirls-pony; do printf -- '-e %q ' "$extensions/$name"; done
  printf -- '-e %q --provider scripted --model scripted --approve' "$run/hook/index.ts"
  printf ' %q' "$@"; printf '\n'
}
launch > "$run/launch.sh"

wait_screen() { # wait_screen TEXT SECONDS
  local deadline=$((SECONDS + $2))
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t tui:0.0 > "$run/current.txt"
    [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && { echo "evidence: Pi exited" >&2; cat "$run/current.txt" >&2; return 1; }
    grep -Fq -- "$1" "$run/current.txt" && return 0
    sleep 0.1
  done
  echo "evidence: no '$1' on the screen after $2 s" >&2; cat "$run/current.txt" >&2; return 1
}
start() { # start COLUMNS ROWS
  tm resize-window -t tui:0 -x "$1" -y "$2"
  tm respawn-pane -k -t tui:0.0 bash --noprofile --norc "$run/launch.sh"
  wait_screen 'scripted' 30; sleep 1.5
}
stop() {
  tm send-keys -t tui:0.0 C-d
  local deadline=$((SECONDS + 10))
  while (( SECONDS < deadline )); do [[ $(tm display-message -p -t tui:0.0 '#{pane_dead}') == 1 ]] && return 0; sleep 0.2; done
  echo "evidence: Pi did not exit" >&2; return 1
}
key() { tm send-keys -t tui:0.0 "$@"; sleep 0.5; }
expect() { wait_screen "$1" 10; } # expect TEXT: what the step must show, or the run ends here
command() { # command TEXT EXPECTED: the first Enter may only accept the completion of an argument
  tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.4; tm send-keys -t tui:0.0 Enter
  if ! wait_screen "$2" 2 2>/dev/null; then tm send-keys -t tui:0.0 Enter; wait_screen "$2" 10; fi
  sleep 0.4
}
# How many turns the scripted model has ended with its "done": counted in the fixture's own session file, since the screen keeps no count.
ended_turns() { cat "$agent"/sessions/*/*.jsonl 2>/dev/null | grep -c '"text":"done"' || true; }
turn() { # turn JSON: the scripted model calls recall with these arguments, and the turn ends with its "done"
  local before deadline=$((SECONDS + 40))
  before=$(ended_turns)
  tm send-keys -t tui:0.0 -l -- "CALL recall $1"; sleep 0.4; tm send-keys -t tui:0.0 Enter
  while (( SECONDS < deadline )); do [ "$(ended_turns)" -gt "$before" ] && { sleep 1; return 0; }; sleep 0.2; done
  echo "evidence: the turn did not end" >&2; tm capture-pane -p -t tui:0.0 >&2; return 1
}
reload() { # /reload: while it runs Pi shows "Reloading …" in place of the editor
  local deadline=$((SECONDS + 30))
  tm send-keys -t tui:0.0 -l -- '/reload'; sleep 0.4; tm send-keys -t tui:0.0 Enter; sleep 0.5
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t tui:0.0 > "$run/current.txt"
    if grep -Fq 'Reloaded keybindings' "$run/current.txt" && ! grep -Fq -e 'Reloading keybindings' -e '/reload' "$run/current.txt"; then sleep 0.5; return 0; fi
    sleep 0.1
  done
  echo "evidence: /reload did not end" >&2; cat "$run/current.txt" >&2; return 1
}
shot() { # shot NAME
  tm capture-pane -p -e -t tui:0.0 > "$out/$1.ansi"
  tm capture-pane -p -N -t tui:0.0 > "$out/$1.txt"
  ANSI2PNG_FONT=$font ANSI2PNG_FONT_BOLD=$bold "$tools/bin/python3" "$helpers/ansi2png.py" "$out/$1.ansi" "$out/$1.png"
  "$tools/bin/python3" "$here/crop.py" "$out/$1.png" "$out/$1.txt" "$out/$1.pane.png"
}
both() { # both NAME SOURCES_TEXT STATS_TEXT: opens the pane, captures both tabs, each with what it must show, and closes it
  command '/recall' 'next tab'; expect "$2"; shot "$1-sources-$width"
  key Tab; expect "$3"; shot "$1-stats-$width"
  key Escape
}

tm new-session -d -s tui -x 100 -y 44 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
tm set-option -g history-limit 20000
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "commit: $(git rev-parse HEAD)$(git diff --quiet HEAD -- nix flake.nix flake.lock || echo ' (with uncommitted changes)')";
  echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; } > "$out/provenance.txt"

ROWS=44
LONG=$(printf 'kestrel gateway %.0s' $(seq 1 12))
account
# Which copies of the extensions the running Pi loaded: the paths it lists itself.
start 100 "$ROWS"
key C-o; tm capture-pane -p -t tui:0.0 | grep -F -e "$extensions/" | sed 's/^ *//' >> "$out/provenance.txt"
stop

for width in 100 60; do
  account
  start "$width" "$ROWS"
  # 1. Before any call. The Historian is off and the project's journal has no episode: its tool is withdrawn.
  both 01-before 'historian_recall is withdrawn' 'No call of recall has run'
  command '/recall' 'next tab'; key '?'; expect 'legend'; shot "02-legend-$width"; key Escape; key Escape
  # 2. A call with the Historian withdrawn: the archive is asked and finds nothing, the Historian is not asked.
  turn '{"query":"kestrel gateway"}'
  both 03-withdrawn 'historian_recall is withdrawn' 'unavailable'
  # 3. Another session of the project commits an episode; after /reload the Historian offers its tool. The statistics
  #    begin again with the reload. A call then reaches both sources.
  episode
  reload
  both 04-reloaded '2 of 2 installed sources available' 'No call of recall has run'
  turn '{"query":"kestrel gateway"}'
  both 05-both '2 of 2 installed sources available' 'ok'
  # 4. A source that fails: a hook of another extension refuses the archive's nested call.
  touch "$block"
  turn '{"query":"kestrel gateway"}'
  both 06-failed '2 of 2 installed sources available' 'failed'
  rm "$block"
  # 5. A query longer than the archive's tool takes: the archive is not applicable, the Historian is asked.
  turn "{\"query\":\"$LONG\"}"
  both 07-not-applicable '2 of 2 installed sources available' 'n/a'
  # 6. The overview lists the pane.
  command '/pony' 'Recall'; shot "08-overview-$width"; key Escape
  stop
done

# Without a terminal interface the command says the same facts as text: RPC mode, in a new session of the account
# of the last run, where the notification reaches the client.
launch --mode rpc --no-session > "$run/rpc.sh"
(printf '%s\n' '{"id":"recall","type":"prompt","message":"/recall"}'; sleep 5) | (timeout 60 bash --noprofile --norc "$run/rpc.sh" > "$run/rpc.jsonl" 2> "$run/rpc.err" || true)
"$tools/bin/python3" - "$run/rpc.jsonl" > "$out/rpc-mode.txt" <<'PY'
import json, sys
said = [event for event in map(json.loads, filter(str.strip, open(sys.argv[1], encoding="utf-8"))) if event.get("type") == "extension_ui_request" and event.get("method") == "notify"]
texts = [event["message"] for event in said if event["message"].startswith("Recall:")]
if len(texts) != 1: sys.exit(f"evidence: {len(texts)} notifications of /recall in RPC mode, not one")
print(texts[0])
PY
# A print run, in the same account: pi drops notifications there, and puts what the extension writes on the standard
# error; the standard output is the model's answer, and the command is not a prompt.
launch -p '/recall' > "$run/print.sh"
timeout 60 bash --noprofile --norc "$run/print.sh" < /dev/null > "$run/print.out" 2> "$run/print.err"
[ ! -s "$run/print.out" ] || { echo "evidence: the print run wrote to its standard output" >&2; exit 1; }
sed -n '/^Recall: /,$p' "$run/print.err" > "$out/print-mode.txt"
grep -q '^Recall: ' "$out/print-mode.txt" || { echo "evidence: the print run said nothing of /recall" >&2; cat "$run/print.err" >&2; exit 1; }
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
