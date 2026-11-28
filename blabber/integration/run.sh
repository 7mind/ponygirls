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

# The run's private directories exist before anything else runs: the Nix client that builds the tools uses them as its
# HOME, XDG and temporary directories, so that it reads no configuration and fills no cache of the invoking user's.
run="$here/runs/$(date -u +%Y%m%dT%H%M%SZ)-$$"
mkdir -p "$run"
chmod 0700 "$run"
mkdir -m 0700 "$run/home" "$run/runtime" "$run/tmp"
: > "$run/home/nix-user.conf"
printf 'run directory: %s\n' "${run#"$root"/}"

# The Nix client, with an explicit environment: the run's HOME, XDG and TMP directories, no user configuration file (an
# empty one of the run's), and the host's Nix daemon as the store (README "Isolation": the one exception).
# The store path of the client: the owner's home (where a profile's link may be) is hidden inside the namespaces.
nix=$(readlink -f "$(command -v nix)")
nix_client=(/usr/bin/env -i HOME="$run/home" XDG_CONFIG_HOME="$run/home/.config" XDG_CACHE_HOME="$run/home/.cache"
  XDG_STATE_HOME="$run/home/.local/state" XDG_DATA_HOME="$run/home/.local/share" XDG_RUNTIME_DIR="$run/runtime"
  TMPDIR="$run/tmp" NIX_REMOTE=daemon NIX_USER_CONF_FILES="$run/home/nix-user.conf" PATH="$(dirname "$nix"):/usr/bin:/bin" "$nix")
tools=$("${nix_client[@]}" build --impure --no-link --print-out-paths --file "$here/environment.nix" --argstr root "$root")
field() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$tools" "$1"; }
ln -sfn "$(field nodeModules)" "$here/node_modules"

# Outer namespace: root of a new user namespace (for the loopback and the capture), new network, mount and PID
# namespaces; every process of the run is in that PID namespace and ends with it. `unshare` passes no signal on to its
# child, so this script stays: TERM or INT to it goes, as TERM, to the namespace's first process (namespace.sh, `unshare`'s only
# child, by the id the kernel lists for it), which passes it on to the driver; KILL to `unshare` ends everything at once.
"$(field unshare)" --user --map-root-user --net --mount --pid --fork --mount-proc --kill-child -- \
  /usr/bin/env bash "$here/namespace.sh" "$tools" "$run" "$root" "$nix" "$(id -u)" "$(id -g)" "$@" &
namespace=$!
pass_on() {
  local child=""
  read -r child _ < "/proc/$namespace/task/$namespace/children" 2>/dev/null || true
  [[ -n "$child" ]] && kill "-$1" "$child" 2>/dev/null || true
}
# INT as TERM: an asynchronous command of a script starts with INT ignored, so namespace.sh could not trap INT.
trap 'pass_on TERM' TERM INT
status=0
while :; do
  wait "$namespace" && status=0 || status=$?
  kill -0 "$namespace" 2>/dev/null || break
done
exit "$status"
