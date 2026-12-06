#!/usr/bin/env bash
# The spike of the question "can a command run a tool": Pi in a fixture account, a scripted model, a private tmux.
# usage: spike.sh OUT_FILE HELPERS   (from the root of the repository; HELPERS holds fake_openai.py of the skill tui-visual-review)
set -euo pipefail
out=$(realpath -m "$1"); helpers=$(realpath "$2"); here=$(dirname "$(realpath "$0")")
built=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions' '.#pi-coding-agent')
extensions=$(printf '%s\n' "$built" | grep -- '-ponygirls-pi-extensions$'); pi=$(printf '%s\n' "$built" | grep -- '-pi-coding-agent-')
python=$(nix build --no-link --print-out-paths --impure --expr 'with (builtins.getFlake (toString ./.)).inputs.nixpkgs.legacyPackages.${builtins.currentSystem}; python3.withPackages (p: [p.pillow])')
umask 077; run=$(mktemp -d "$XDG_RUNTIME_DIR/rp.XXXXXX"); provider=""
tm() { tui-tmux -S "$run/server.sock" "$@"; }
cleanup() { tm kill-server 2>/dev/null || true; [ -z "$provider" ] || kill "$provider" 2>/dev/null || true; rm -rf "$run"; }
trap cleanup EXIT
agent="$run/home/.pi/agent"; mkdir -p "$agent" "$run/demo" "$run/xdg" "$run/spike"; git -C "$run/demo" init -q
cp "$here/spike.ts" "$run/spike/index.ts"; ln -s "$extensions/node_modules" "$run/spike/node_modules"
port=$("$python/bin/python3" -c "import socket; s = socket.socket(); s.bind(('127.0.0.1', 0)); print(s.getsockname()[1])")
"$python/bin/python3" "$helpers/fake_openai.py" "$port" > "$run/provider.log" 2>&1 & provider=$!
printf '{"theme":"dark"}\n' > "$agent/settings.json"
printf '{"providers":{"scripted":{"baseUrl":"http://127.0.0.1:%s/v1","api":"openai-completions","apiKey":"dummy","models":[{"id":"scripted","contextWindow":200000,"maxTokens":4096}]}}}\n' "$port" > "$agent/models.json"
{ printf 'cd %q\n' "$run/demo"
  printf 'exec env -i HOME=%q PATH=/usr/bin:/bin LANG=C.UTF-8 COLORTERM=truecolor TERM="$TERM" XDG_RUNTIME_DIR=%q PI_CODING_AGENT_DIR=%q PI_OFFLINE=1 SPIKE_OUT=%q ' "$run/home" "$run/xdg" "$agent" "$run/found.json"
  printf '%q --offline -ne --no-mcp --no-skills --no-context-files --no-prompt-templates -e %q -e %q -e %q --provider scripted --model scripted --approve\n' "$pi/bin/pi" "$extensions/ponygirls-context-archive" "$extensions/ponygirls-historian" "$run/spike/index.ts"
} > "$run/launch.sh"
wait_screen() { local deadline=$((SECONDS + $2)); while (( SECONDS < deadline )); do tm capture-pane -p -t tui:0.0 > "$run/current.txt"; grep -Fq -- "$1" "$run/current.txt" && return 0; sleep 0.1; done; echo "spike: no '$1'" >&2; cat "$run/current.txt" >&2; return 1; }
tm new-session -d -s tui -x 120 -y 40 -c "$run/demo" sleep 86400
tm set-option -g status off; tm set-option -g remain-on-exit on
tm respawn-pane -k -t tui:0.0 bash --noprofile --norc "$run/launch.sh"; wait_screen 'scripted' 30; sleep 1.5
say() { tm send-keys -t tui:0.0 -l -- "$1"; sleep 0.4; tm send-keys -t tui:0.0 Enter; }
say '/spike'; wait_screen 'spike: findings written' 15; cp "$run/found.json" "$out.before"; rm "$run/found.json"; sleep 0.5
say 'CALL spike_keep {}'; wait_screen 'done' 30; sleep 1
say '/spike'; for i in $(seq 1 100); do [ -f "$run/found.json" ] && break; sleep 0.1; done; sleep 0.5
cp "$run/found.json" "$out"; tm capture-pane -p -t tui:0.0 | grep -v '^ *$' | tail -25 > "$out.screen"
