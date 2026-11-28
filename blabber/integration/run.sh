#!/usr/bin/env bash
# The integration driver (blabber/integration/README.md): builds its tools, then runs the named scenarios against the
# stack it starts inside private user, network, mount and PID namespaces. Usage: run.sh <scenario…|browser|full>.
unset $(compgen -e | grep -E 'TOKEN|API_KEY|SECRET|PASSWORD')
set -euo pipefail

# The machine's load at which a run is refused (the units' rule: runs start only below it).
readonly LOAD_LIMIT=60

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
root=$(cd "$here/../.." && pwd)

if (( $# == 0 )); then
  printf 'usage: %s <scenario…|browser|full>\n' "$0" >&2
  exit 2
fi
read -r load _ < /proc/loadavg
if ! awk -v current="$load" -v limit="$LOAD_LIMIT" 'BEGIN { exit !(current < limit) }'; then
  printf 'run.sh: refused: the load is %s, at or above %s\n' "$load" "$LOAD_LIMIT" >&2
  exit 2
fi
printf 'load at start: %s\n' "$load"

nix=$(command -v nix)
tools=$("$nix" build --impure --no-link --print-out-paths --file "$here/environment.nix" --argstr root "$root")
field() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$tools" "$1"; }
ln -sfn "$(field nodeModules)" "$here/node_modules"

run="$here/runs/$(date -u +%Y%m%dT%H%M%SZ)-$$"
mkdir -p "$run"
chmod 0700 "$run"
printf 'run directory: %s\n' "${run#"$root"/}"

# Outer namespace: root of a new user namespace (for the loopback and the capture), new network, mount and PID
# namespaces; every process of the run is in that PID namespace and ends with it.
exec "$(field unshare)" --user --map-root-user --net --mount --pid --fork --mount-proc --kill-child -- \
  /usr/bin/env bash "$here/namespace.sh" "$tools" "$run" "$root" "$nix" "$(id -u)" "$(id -g)" "$@"
