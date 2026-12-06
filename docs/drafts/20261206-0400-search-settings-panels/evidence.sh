#!/usr/bin/env bash
# Drives the real panes of the built extensions as a user, in a fixture account, and captures each step.
#
# usage: evidence.sh HELPERS OUT_DIR        (from the root of the repository)
#
# HELPERS holds ansi2png.py and fake_openai.py, written out of the appendix of the skill tui-visual-review.
# OUT_DIR gains NAME.ansi, NAME.txt, NAME.png (the screen) and NAME.pane.png (the pane alone) for each step and
# width, files.txt (what stood at the switch file's path after each step) and provenance.txt.
#
# Pi, the extensions and a Python with Pillow are built from this checkout's flake. The agent directory, the home,
# the project and the tmux server are made under $XDG_RUNTIME_DIR and removed at the end; the model is a scripted
# endpoint on the loopback interface and is never asked anything. The search settings of the fixture name a service
# on a host that does not exist; no step makes a request to it. The real ~/.pi/agent is not read.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: evidence.sh HELPERS OUT_DIR" >&2; exit 2; }
helpers=$(realpath "$1"); out=$(realpath -m "$2"); here=$(dirname "$(realpath "$0")")
mkdir -p "$out"
umask 077

built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$')
pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
python=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; python3.withPackages (p: [p.pillow])')
node=$(nix build --no-link --print-out-paths --impure --expr \
  'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; nodejs')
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
agent="$run/home/.pi/agent"; switch="$agent/context-archive-hybrid.json"; store="$run/store"
mkdir -p "$agent" "$run/demo" "$run/xdg" "$store"
git -C "$run/demo" init -q
port=$("$python/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$python/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 &
provider=$!
printf '{"theme":"dark"}\n' > "$agent/settings.json"
cat > "$agent/models.json" <<JSON
{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:$port/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}
JSON
# The host's search settings, as Home Manager writes them: a service on a host that does not exist, and a key file that is not there.
settings() {
  cat > "$agent/search-defaults.json" <<JSON
{"version":1,"embedding":{"operationUrl":"https://embed.example.net/v1/embeddings","credentialFile":"$run/no-such-key-file","manifestUrl":null,"model":"fixture/embedding","revision":"r1","dimensions":64,"sendDimensions":false,"queryPrefix":"","documentPrefix":"","normalization":"cosine","deadlineMs":30000,"maxBatch":16,"maxInputBytes":8192,"maxRequestBytes":1048576,"maxResponseBytes":8388608}}
JSON
}

{
  printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=/usr/bin:/bin LANG=C.UTF-8 COLORTERM=truecolor TERM="$TERM" XDG_RUNTIME_DIR=%q ' "$run/home" "$run/xdg"
  printf 'PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 ' "$agent"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates ' "$pi/bin/pi"
  printf -- '-e %q -e %q ' "$extensions/ponygirls-context-archive" "$extensions/ponygirls-historian"
  printf -- '--provider scripted --model scripted --approve\n'
} > "$run/launch.sh"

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
# What the extension's own reader says of the path of the switch file. The reader is the bundle's: its files are
# copied beside the packages they import, which Pi resolves for an extension itself.
sdk="$pi/lib/node_modules/pi-monorepo"
mkdir -p "$run/reader/node_modules/@earendil-works"
cp -r "$extensions/ponygirls-context-archive" "$run/reader/context-archive"; chmod -R u+w "$run/reader"
ln -s "$extensions/node_modules/@ponygirls" "$run/reader/node_modules/@ponygirls"
ln -s "$sdk" "$run/reader/node_modules/@earendil-works/pi-coding-agent"
for package in pi-ai pi-agent-core pi-tui; do ln -s "$sdk/node_modules/@earendil-works/$package" "$run/reader/node_modules/@earendil-works/$package"; done
ln -s "$sdk/node_modules/typebox" "$run/reader/node_modules/typebox"
reader() {
  (cd "$run/reader/context-archive" && SWITCH="$switch" HOME="$run/home" "$node/bin/node" --input-type=module -e \
    'import { readHybridSwitch } from "./src/hybrid.ts"; console.log(JSON.stringify(readHybridSwitch(process.env.SWITCH)));')
}
file() { # file STEP: appends to files.txt
  {
    printf '%s: ' "$1"
    if [ -L "$switch" ]; then printf 'a symbolic link to %s' "$(readlink "$switch" | sed "s#$run#FIXTURE#")"
    elif [ -e "$switch" ]; then printf 'a file of %s bytes, mode %s: %s' "$(stat -c %s "$switch")" "$(stat -c %a "$switch")" "$(tr -d '\n' < "$switch")"
    else printf 'nothing'; fi
    said=$(reader)
    printf '; the reader: %s; the agent directory: %s\n' "$said" "$(ls -A "$agent" | tr '\n' ' ')"
  } >> "$out/files.txt"
}
# /reload. While it runs Pi shows "Reloading …" in place of the editor, and afterwards one line "Reloaded …", also
# after a second one: so this waits for the editor to be back, and the step after it checks what the new session shows.
reload() {
  local deadline=$((SECONDS + 30))
  tm send-keys -t tui:0.0 -l -- '/reload'; sleep 0.4; tm send-keys -t tui:0.0 Enter; sleep 0.5
  while (( SECONDS < deadline )); do
    tm capture-pane -p -t tui:0.0 > "$run/current.txt"
    if grep -Fq 'Reloaded keybindings' "$run/current.txt" && ! grep -Fq -e 'Reloading keybindings' -e '/reload' "$run/current.txt"; then sleep 0.5; return 0; fi
    sleep 0.1
  done
  echo "evidence: /reload did not end" >&2; cat "$run/current.txt" >&2; return 1
}
expect() { wait_screen "$1" 5; } # expect TEXT: what the step must show, or the run ends here
# The archive's settings pane with the row of the switch selected on the global tab, and the status pane.
settings_global() { command '/context-archive settings' 'SETTING'; key Down; key Down; key Tab; key Tab; }
status() { command '/context-archive' 'd details'; expect "$2"; shot "$1"; key Escape; } # status NAME EXPECTED
historian() { command '/historian' 'd details'; expect "$2"; shot "$1"; key Escape; }

tm new-session -d -s tui -x 100 -y 34 -c "$run/demo" sleep 86400
tm set-option -g status off
tm set-option -g default-terminal tmux-256color
tm set-option -g extended-keys on
tm set-option -g extended-keys-format csi-u
tm set-option -g remain-on-exit on
{ echo "tmux: $(tm -V)"; echo "pi: $pi"; echo "extensions: $extensions"; echo "commit: $(git rev-parse HEAD)$(git diff --quiet HEAD -- nix flake.nix flake.lock || echo ' (with uncommitted changes)')";
  echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"; } > "$out/provenance.txt"
: > "$out/files.txt"

ROWS=34
settings
# Which copies of the extensions the running Pi loaded: the paths it lists itself.
start 100 "$ROWS"
key C-o; tm capture-pane -p -t tui:0.0 | grep -F -e "$extensions/" | sed 's/^ *//' >> "$out/provenance.txt"
stop

for width in 100 60; do
  rm -f "$switch"; rm -rf "$store"; mkdir "$store"; settings
  file "$width columns, before"
  start "$width" "$ROWS"

  # 1. The settings pane as it opens (the session tab), then the global tab; switch on and save.
  command '/context-archive settings' 'SETTING'; key Down; key Down; expect 'One switch for the whole account'; shot "01-settings-session-$width"
  key Tab; key Tab; expect 'space toggle'; shot "02-settings-global-off-$width"
  key Space; expect '1 unsaved change in global'; shot "03-staged-on-$width"
  key C-s; wait_screen 'Saved global' 10; expect 'not in this session yet: /reload'; shot "04-saved-on-$width"; file "$width columns, on saved"
  key Escape
  status "05-status-saved-on-$width" 'off in this session'

  # 2. /reload: the session starts again and finds the switch.
  reload
  settings_global; expect 'r inherit'; shot "06-settings-on-$width"; key Escape
  status "07-status-on-$width" 'the embedding has not begun'
  historian "08-historian-status-$width" 'not used in this session'

  # 3. Toggle off and save: the file stays and says off. Then inherit and save: the file is gone.
  settings_global; key Space; key C-s; wait_screen 'Saved global' 10; expect 'this session keeps it until /reload'; shot "09-saved-off-$width"
  file "$width columns, off saved"
  key Escape
  status "10-status-saved-off-$width" 'off after /reload'
  settings_global; key r; expect '1 unsaved change in global'; shot "11-staged-inherit-$width"
  key C-s; wait_screen 'Saved global' 10; shot "12-saved-inherit-$width"; file "$width columns, inherit saved"

  # 4. A link takes the place of the file while a change is staged: the save is refused, and the link stays.
  key Space; expect '1 unsaved change in global'
  printf '{"version":1,"enabled":true}\n' > "$store/context-archive-hybrid.json"; ln -s "$store/context-archive-hybrid.json" "$switch"
  stamp=$(stat -c '%i %Y %s' "$store/context-archive-hybrid.json"); file "$width columns, a link put at the path"
  key C-s; wait_screen 'Apply did not complete' 10; shot "13-link-save-refused-$width"; file "$width columns, after the refused save"
  [ "$(readlink "$switch")" = "$store/context-archive-hybrid.json" ] && [ "$(stat -c '%i %Y %s' "$store/context-archive-hybrid.json")" = "$stamp" ] \
    && [ "$(ls -A "$store")" = context-archive-hybrid.json ] || { echo "evidence: the link or its target changed" >&2; exit 1; }
  echo "$width columns: the link, its target (inode, time, size) and the target's directory are as before the refused save" >> "$out/files.txt"
  key Escape
  # The pane opened anew shows the link as the host's, and no key changes it.
  settings_global; expect 'on · managed'; shot "14-link-managed-$width"
  key Space; key r; key C-s; expect 'on · managed'; shot "15-link-keys-do-nothing-$width"; file "$width columns, after space, r and ^S on the managed row"
  key Escape
  status "16-status-managed-$width" "set by the host's configuration"

  # 5. A faulty file: its reason, in the session that has the mode and, after /reload, in one that has not.
  #    A value saved over it replaces it.
  rm "$switch"; printf 'on\n' > "$switch"; file "$width columns, a faulty file written by hand"
  settings_global; expect 'switch file faulty'; shot "17-faulty-$width"; key Escape
  status "18-status-faulty-session-on-$width" 'is faulty'
  reload
  status "19-status-faulty-$width" 'Hybrid      off'
  settings_global; expect 'switch file faulty'; shot "20-faulty-session-off-$width"
  key Space; key C-s; wait_screen 'Saved global' 10; expect 'not in this session yet: /reload'; shot "21-faulty-replaced-$width"
  file "$width columns, on saved over the faulty file"
  key Escape

  # 6. The switch on and no embedding service in the host's settings.
  rm "$agent/search-defaults.json"
  reload
  settings_global; expect 'needs an embedding service'; shot "22-settings-no-service-$width"; key Escape
  status "23-status-no-service-$width" 'not configured'
  historian "24-historian-no-service-$width" 'unavailable'
  stop
done
echo "captured $(find "$out" -name '*.pane.png' | wc -l) panes in $out"
