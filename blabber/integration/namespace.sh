#!/usr/bin/env bash
# Inside the run's namespaces, as root of its user namespace (blabber/integration/README.md, "Isolation"): the loopback
# up, a private /tmp, the capture of the loopback's TCP segments (into a FIFO the driver reads), then the driver as the invoking user's id (a
# nested user namespace) under the owned PostgreSQL fixture, with a clean environment. Started by run.sh only.
unset $(compgen -e | grep -E 'TOKEN|API_KEY|SECRET|PASSWORD')
set -euo pipefail

tools=$1 run=$2 root=$3 nix=$4 uid=$5 gid=$6
shift 6
here="$root/blabber/integration"
python=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["python"])' "$tools" 2>/dev/null || true)
[[ -x "$python" ]] || { printf 'namespace.sh: no python in %s\n' "$tools" >&2; exit 2; }
field() { "$python" -c 'import json,sys; v=json.load(open(sys.argv[1])); [v:=v[k] for k in sys.argv[2:]]; print(v)' "$tools" "$@"; }
util=$(dirname "$(field unshare)")

"$(field ip)" link set lo up
# The pilot's port is never one of the run's: reserved in this network namespace before anything starts, so that no
# automatic port assignment (bind or connect with port 0) returns it; the driver checks the reservation.
echo 47333 > /proc/sys/net/ipv4/ip_local_reserved_ports
"$util/mount" -t tmpfs -o mode=1777 tmpfs /tmp
mkdir -p "$run/logs" "$run/journals"

# The file system the workload sees (README "Isolation"): an empty file system over the owner's home (with Pi's
# configuration and the pilot's state) and over the users' runtime directories (their sockets); bound back only this
# worktree (writable: the run directory is in it) and, read-only, the repository's Git directory (the rendering
# evaluates the worktree as a flake). The Nix daemon's socket (/nix/var/nix/daemon-socket) stays: the one exception.
owner_home=$("$python" -c 'import pwd,sys; print(pwd.getpwuid(int(sys.argv[1])).pw_dir)' "$uid")
git_dir=$(git -C "$root" rev-parse --path-format=absolute --git-common-dir)
mkdir /tmp/.keep-root /tmp/.keep-git
"$util/mount" --bind "$root" /tmp/.keep-root
"$util/mount" --bind "$git_dir" /tmp/.keep-git
"$util/mount" -t tmpfs -o mode=0755 tmpfs "$owner_home"
"$util/mount" -t tmpfs -o mode=0755 tmpfs /run/user
mkdir -p "$root" "$git_dir"
"$util/mount" --move /tmp/.keep-root "$root"
"$util/mount" --move /tmp/.keep-git "$git_dir"
"$util/mount" -o remount,bind,ro "$git_dir"
rmdir /tmp/.keep-root /tmp/.keep-git
cd "$root"
for hidden in "$owner_home/.pi" "$owner_home/.local/state/blabber-pilot"; do
  [[ ! -e "$hidden" ]] || { printf 'namespace.sh: %s is visible inside the namespace\n' "$hidden" >&2; exit 2; }
done
[[ -z "$(ls -A /run/user)" ]] || { printf 'namespace.sh: /run/user is not empty inside the namespace\n' >&2; exit 2; }
printf 'namespace: %s/.pi and %s/.local/state/blabber-pilot absent, /run/user empty\n' "$owner_home" "$owner_home"

# Every TCP segment on the namespace's loopback, into a FIFO the driver reads (lib/capture.ts): the driver keeps only the
# live sockets' frames and discards every other stream unread. tcpdump starts writing once the driver opens the FIFO.
mkfifo -m 0600 /tmp/capture.fifo
"$(field tcpdump)" -i lo -U -n -s 0 -w /tmp/capture.fifo tcp 2>"$run/logs/tcpdump.log" &
capture=$!

# The fixture and the driver in a session of their own (no terminal's INT reaches the fixture, which would end every
# process below it at once), in the background, so that this shell (the PID namespace's first process, which receives
# only signals it handles) can pass TERM on (run.sh sends TERM for INT too): to the driver's recorded id once it wrote
# it (the driver ends the environment in order and exits non-zero; the fixture then stops its cluster), before that to
# the fixture.
rm -f "$run/pids/driver"
"$util/setsid" -w "$util/unshare" --user --map-user="$uid" --map-group="$gid" -- /usr/bin/env -i \
  HOME="$run/home" XDG_CONFIG_HOME="$run/home/.config" XDG_CACHE_HOME="$run/home/.cache" XDG_STATE_HOME="$run/home/.local/state" \
  XDG_DATA_HOME="$run/home/.local/share" XDG_RUNTIME_DIR="$run/runtime" TMPDIR=/tmp \
  NIX_REMOTE=daemon NIX_USER_CONF_FILES="$run/home/nix-user.conf" \
  PATH="$(dirname "$(field node)"):$(dirname "$python"):$(dirname "$nix"):/usr/bin:/bin" \
  PG_BIN="$(field postgres PG_BIN)" PG_HBA="$(field postgres PG_HBA)" PG_POLICY="$(field postgres PG_POLICY)" \
  PG_PROVIDER="$(field postgres PG_PROVIDER)" PG_CONFIGURATION="$(field postgres PG_CONFIGURATION)" \
  PLAYWRIGHT_BROWSERS_PATH="$(field browsers)" FONTCONFIG_FILE="$(field fonts)" NO_COLOR=1 \
  BLABBER_INTEGRATION_RUN="$run" BLABBER_INTEGRATION_ROOT="$root" \
  BLABBER_INTEGRATION_NIX="$nix" BLABBER_INTEGRATION_CAPTURE=/tmp/capture.fifo BLABBER_INTEGRATION_TOOLS="$tools" \
  "$python" "$(field withOwnedPostgres)" \
  "$(field node)" --experimental-transform-types --no-warnings --import "$here/lib/resolve.mjs" "$here/driver.ts" "$@" &
workload=$!
pass_on() {
  local driver=""
  [[ -s "$run/pids/driver" ]] && read -r driver < "$run/pids/driver"
  kill "-$1" "${driver:-$workload}" 2>/dev/null || true
}
trap 'pass_on TERM' TERM
status=0
while :; do
  wait "$workload" && status=0 || status=$?
  # A trapped signal interrupts wait (status above 128) while the workload still runs.
  kill -0 "$workload" 2>/dev/null || break
done

kill -TERM "$capture" 2>/dev/null || true
wait "$capture" 2>/dev/null || true
exit "$status"
