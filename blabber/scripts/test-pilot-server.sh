#!/usr/bin/env bash
# Exercises pilot-server.sh against a state directory of its own: usage, concurrent add-user, and which PostgreSQL
# process a `run` stops when it exits. Run inside the backend shell; it builds the server jar when that is stale.
#   nix develop .#backend --command blabber/scripts/test-pilot-server.sh
# Everything runs without jq: the backend shell does not provide it, and a personal profile must not be needed.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${POSTGRES_HOME:?run inside nix develop .#backend}"
tool=blabber/scripts/pilot-server.sh
# The PATH of this test: every directory of the caller's that does not hold a jq.
PATH=$(python3 -c 'import os, sys; print(os.pathsep.join(d for d in os.environ["PATH"].split(os.pathsep) if d and not os.path.exists(os.path.join(d, "jq"))))')
export PATH
work=$(mktemp -d "${TMPDIR:-/tmp}/blabber-pilot-test.XXXXXX")
state="$work/state"
runner=""
checks=0
cleanup() {
  [[ -z "$runner" ]] || kill -TERM "$runner" 2>/dev/null || true
  [[ -z "$runner" ]] || wait "$runner" 2>/dev/null || true
  "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -m immediate -w stop >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
check() { # description, command...
  local description=$1
  shift
  if "$@"; then
    checks=$((checks + 1))
  else
    printf 'FAILED: %s\n' "$description" >&2
    exit 1
  fi
}
equals() { [[ "$1" == "$2" ]] || { printf '  expected %q, got %q\n' "$2" "$1" >&2; return 1; }; }
status_of() { local status=0; "$@" >/dev/null 2>&1 || status=$?; printf '%s\n' "$status"; }
# A Python expression over the configuration `c`, as compact JSON.
config() { python3 -c 'import json, sys; c = json.load(open(sys.argv[1])); print(json.dumps(eval(sys.argv[2]), separators=(",", ":")))' "$1" "$2"; }
identity() { sed -n '1p;3p' "$state/pgdata/postmaster.pid" 2>/dev/null | tr '\n' ' '; }
running() { "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" status >/dev/null 2>&1; }
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
healthy() {
  python3 -c 'import sys, urllib.request
media = "application/x-baboon-ueba"
request = urllib.request.Request("http://127.0.0.1:%s/api/v1/health" % sys.argv[1], headers={"Accept": media})
with urllib.request.urlopen(request, timeout=2) as response:
    sys.exit(0 if response.status == 200 and response.headers.get("Content-Type") == media else 1)' "$port" 2>/dev/null
}
start_run() {
  "$tool" run "$state" >"$work/run.out" 2>"$work/run.err" &
  runner=$!
  local waited=0
  until healthy; do
    kill -0 "$runner" 2>/dev/null || { cat "$work/run.err" >&2; printf 'FAILED: run ended before it served\n' >&2; exit 1; }
    ((waited < 600)) || { printf 'FAILED: run did not serve within 300 s\n' >&2; exit 1; }
    sleep 0.5
    waited=$((waited + 1))
  done
}
stop_run() {
  kill -TERM "$runner"
  local status=0
  wait "$runner" || status=$?
  runner=""
  check "run ends with status 0 on TERM" equals "$status" 0
}

check "jq is not on the PATH" equals "$(status_of command -v jq)" 1
check "--help exits 0" equals "$(status_of "$tool" --help)" 0
check "--help exits 0 without the backend environment" equals "$(status_of env -i PATH="$PATH" "$BASH" "$tool" run --help)" 0
check "no subcommand is a usage error" equals "$(status_of "$tool")" 2
check "an unknown subcommand is a usage error" equals "$(status_of "$tool" frobnicate)" 2
check "a malformed user id is a usage error" equals "$(status_of "$tool" add-user "$state" Bad_User)" 2
check "a usage error is one line and the hint" equals "$("$tool" frobnicate 2>&1 >/dev/null || true)" "pilot-server.sh: unknown subcommand: frobnicate
Try 'pilot-server.sh --help'."

"$tool" init "$state" --listen "127.0.0.1:$port" >/dev/null
check "init leaves the cluster stopped" equals "$(status_of running)" 3
# A port with leading zeros is decimal and is written without them.
"$tool" init "$work/padded" --listen 127.0.0.1:00080 >/dev/null
check "a zero-padded port is read as decimal" equals "$(config "$work/padded/config.json" 'c["listenPort"]')" 80
check "a port beyond the range is a usage error" equals "$(status_of "$tool" init "$work/beyond" --listen 127.0.0.1:65536)" 2
check "a refused init creates nothing" test ! -e "$work/beyond"
check "the state directory is private" equals "$(stat -c %a "$state")" 700
check "init wrote the example's values with this directory's listener, database and no users" equals \
  "$(config "$state/config.json" '[c["listenHost"], c["listenPort"], c["database"]["user"], c["database"]["passwordFile"], c["auth"]["users"], c["limits"]["bodyBytes"], c["retention"]["defaultDays"]]')" \
  "[\"127.0.0.1\",$port,\"blabber\",\"$state/database-password\",[],8192,30]"
check "init's one browser origin is the listener's own, over plain HTTP, and its host the one allowed host" equals \
  "$(config "$state/config.json" '[c["auth"]["allowedHosts"], c["auth"]["allowedOrigins"], c["auth"]["insecureHttpOrigins"]]')" \
  "[[\"127.0.0.1\"],[\"http://127.0.0.1:$port\"],[\"http://127.0.0.1:$port\"]]"
# A host name in any case is the same name: the allowed host and the origin are written in lower case, which the
# shared origin policy requires of an origin.
"$tool" init "$work/mixed" --listen Blabber.Example:8080 >/dev/null
check "a mixed-case host name gives a lower-case allowed host and origin" equals \
  "$(config "$work/mixed/config.json" '[c["listenHost"], c["auth"]["allowedHosts"], c["auth"]["allowedOrigins"], c["auth"]["insecureHttpOrigins"]]')" \
  '["blabber.example",["blabber.example"],["http://blabber.example:8080"],["http://blabber.example:8080"]]'
check "on port 80 the origin names no port" equals "$(config "$work/padded/config.json" 'c["auth"]["allowedOrigins"]')" '["http://127.0.0.1"]'
check "init refuses a directory that is not empty and leaves its configuration alone" equals "$(status_of "$tool" init "$state")" 1

# A database given at init: no cluster, the configuration names it, and run starts none.
check "the --database-* options go together" equals "$(status_of "$tool" init "$work/partial" --database-url jdbc:postgresql://127.0.0.1:5/blabber)" 2
check "--database-url is a JDBC URL of PostgreSQL without user information or query" equals \
  "$(status_of "$tool" init "$work/badurl" --database-url 'jdbc:postgresql://u:p@127.0.0.1:5/blabber?x=1' --database-user blabber --database-password-file /secret)" 2
check "--database-password-file is an absolute path" equals \
  "$(status_of "$tool" init "$work/relative" --database-url jdbc:postgresql://127.0.0.1:5/blabber --database-user blabber --database-password-file secret)" 2
check "a refused init with a database creates nothing" test ! -e "$work/partial" -a ! -e "$work/badurl" -a ! -e "$work/relative"
env -u POSTGRES_HOME "$tool" init "$work/external" --listen "127.0.0.1:$port" --database-url jdbc:postgresql://127.0.0.1:5/given \
  --database-user given --database-password-file /run/given-password >/dev/null
check "init with a database needs no POSTGRES_HOME and makes no cluster" test ! -e "$work/external/pgdata" -a -f "$work/external/external-database"
check "init with a database names it in the configuration" equals \
  "$(config "$work/external/config.json" '[c["database"]["jdbcUrl"], c["database"]["user"], c["database"]["passwordFile"], c["auth"]["users"], c["listenPort"]]')" \
  "[\"jdbc:postgresql://127.0.0.1:5/given\",\"given\",\"/run/given-password\",[],$port]"
"$tool" add-user "$work/external" given-user >/dev/null
check "add-user works on a state directory with a given database" equals "$(config "$work/external/config.json" '[u["id"] for u in c["auth"]["users"]]')" '["given-user"]'
check "an unknown option of run is a usage error" equals "$(status_of "$tool" run "$work/external" --serve /bin/true)" 2
check "run --server refuses what is not an executable file by an absolute path" equals \
  "$(env -u POSTGRES_HOME "$tool" run "$work/external" --server relative/blabber-server 2>&1 >/dev/null; printf 'status %s' "$?")" \
  "pilot-server.sh: --server names no executable file by an absolute path: relative/blabber-server
status 1"

# Eight concurrent add-user calls for one id: one adds the user, seven are refused, nothing is overwritten.
for n in 1 2 3 4 5 6 7 8; do
  (status_of "$tool" add-user "$state" same >"$work/same.$n.status") &
done
wait
check "exactly one of eight concurrent add-user calls for one id succeeds" equals "$(cat "$work"/same.*.status | sort | uniq -c | tr -s ' ' | tr '\n' ';')" " 1 0; 7 1;"
check "the id is in the configuration once" equals "$(config "$state/config.json" 'sum(u["id"] == "same" for u in c["auth"]["users"])')" 1
check "an account is of type human by default" equals "$(config "$state/config.json" '[(u["type"], u["displayName"], u["admin"]) for u in c["auth"]["users"] if u["id"] == "same"]')" '[["human","same",false]]'
check "its digest is the digest of its token" equals "$(head -c 43 "$state/tokens/same.token" | sha256sum | cut -d' ' -f1)" "$(cat "$state/tokens/same.sha256")"
check "add-user prints the path of the token file and not the token" equals "$("$tool" add-user "$state" printed --admin --name 'Printed "user" ü' | head -1)" "token file: $state/tokens/printed.token"
check "the added user is as given" equals "$(config "$state/config.json" '[u for u in c["auth"]["users"] if u["id"] == "printed"]')" \
  "[{\"id\":\"printed\",\"type\":\"human\",\"displayName\":\"Printed \\\"user\\\" \\u00fc\",\"login\":\"printed\",\"passwordHashFile\":\"$state/passwords/printed.pbkdf2\",\"admin\":true,\"enabled\":true,\"tokens\":[{\"id\":\"pilot\",\"hashFile\":\"$state/tokens/printed.sha256\"}]}]"
check "a person's password is 64 hexadecimal characters and a line feed, never a token's form" equals "$(grep -cxE '[0-9a-f]{64}' "$state/passwords/printed.password")" 1
check "the password-hash file is the PBKDF2 hash of the password, as the shared account code reads it" equals "$(python3 - "$state/passwords/printed.password" "$state/passwords/printed.pbkdf2" <<'PY'
import base64, hashlib, sys
password = open(sys.argv[1]).read().strip("\n")
scheme, rounds, salt, derived = open(sys.argv[2]).read().strip("\n").split("$")
print(scheme == "pbkdf2-sha256" and rounds == "600000" and
      hashlib.pbkdf2_hmac("sha256", password.encode(), base64.b64decode(salt), int(rounds), 32) == base64.b64decode(derived))
PY
)" True
check "adding it again is refused" equals "$(status_of "$tool" add-user "$state" printed)" 1
"$tool" add-user "$state" robot --agent >/dev/null
check "--agent adds a service account of type agent without a login or a password" equals \
  "$(config "$state/config.json" '[(u["type"], u["displayName"], u["admin"], u["login"], u["passwordHashFile"]) for u in c["auth"]["users"] if u["id"] == "robot"]')" '[["agent","robot",false,null,null]]'
check "an agent has no password file" equals "$(find "$state/passwords" -name 'robot.*' | wc -l)" 0
check "--agent does not go with --admin: an administrator signs in with a password" equals "$(status_of "$tool" add-user "$state" service --agent --admin)" 2
"$tool" add-user "$state" service --name "Build service" --agent >/dev/null
check "--agent goes with --name" equals "$(config "$state/config.json" '[(u["type"], u["displayName"], u["admin"]) for u in c["auth"]["users"] if u["id"] == "service"]')" '[["agent","Build service",false]]'
before_unknown=$(sha256sum <"$state/config.json")
check "an unknown option of add-user is a usage error" equals "$("$tool" add-user "$state" unknown --agnet 2>&1 >/dev/null; printf 'status %s' "$?")" "pilot-server.sh: unknown option for add-user: --agnet
Try 'pilot-server.sh --help'.
status 2"
check "a refused add-user leaves the configuration alone" equals "$(sha256sum <"$state/config.json")" "$before_unknown"
check "a refused add-user mints no token" equals "$(find "$state/tokens" -name 'unknown.*' | wc -l)" 0

# Eight concurrent add-user calls for different ids: every user is in the configuration with a working token.
for n in 1 2 3 4 5 6 7 8; do
  (status_of "$tool" add-user "$state" "user$n" >"$work/user.$n.status") &
done
wait
check "all eight concurrent add-user calls for different ids succeed" equals "$(cat "$work"/user.*.status | sort -u)" 0
check "all twelve users are in the configuration" equals "$(config "$state/config.json" 'sorted(u["id"] for u in c["auth"]["users"])')" '["printed","robot","same","service","user1","user2","user3","user4","user5","user6","user7","user8"]'
for n in 1 2 3 4 5 6 7 8; do
  check "user$n: the configured digest file holds the digest of its token" equals \
    "$(cat "$(python3 -c 'import json, sys; print(next(u["tokens"][0]["hashFile"] for u in json.load(open(sys.argv[1]))["auth"]["users"] if u["id"] == sys.argv[2]))' "$state/config.json" "user$n")")" \
    "$(head -c 43 "$state/tokens/user$n.token" | sha256sum | cut -d' ' -f1)"
done
check "no temporary configuration is left" equals "$(find "$state" -maxdepth 1 -name 'config.json.*' | wc -l)" 0
check "the configuration is private" equals "$(stat -c %a "$state/config.json")" 600
check "credential files are private" equals "$(stat -c %a "$state"/tokens/* "$state"/passwords/* | sort -u)" 600

# A cluster that this run starts is stopped by it.
start_run
check "run started the cluster" running
stop_run
check "run stopped the cluster it started" equals "$(status_of running)" 3

# A cluster that ran before the run survives it.
"$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -l "$state/postgres.log" -w start >/dev/null
before=$(identity)
start_run
stop_run
check "a cluster that ran before the run still runs, the same process" equals "$(identity)" "$before"
"$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -m fast -w stop >/dev/null

# A cluster restarted while the run serves is another process: the run leaves it running.
start_run
started=$(identity)
"$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -l "$state/postgres.log" -m fast -w restart >/dev/null
replacement=$(identity)
check "the restart replaced the process" test "$replacement" != "$started"
stop_run
check "the replacement still runs after the run ended" equals "$(identity)" "$replacement"

"$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -m fast -w stop >/dev/null

# Stub servers for `run --server`: each records its process id and start time when the command named in its name is
# reached, then holds there; the process is identified later by both, never by name.
mkdir "$work/stubs"
cat >"$work/stubs/deaf" <<STUB
#!$BASH
# serve ignores TERM: only KILL ends it.
case "\$1" in
  serve) trap '' TERM; cut -d' ' -f22 /proc/\$\$/stat | sed "s/^/\$\$ /" >"$work/stubs/deaf.serve"; printf 'blabber: ready\n'; exec sleep 3600 ;;
  *) exit 0 ;;
esac
STUB
cat >"$work/stubs/slow-migrate" <<STUB
#!$BASH
# migrate never ends by itself; TERM ends it.
case "\$1" in
  migrate) cut -d' ' -f22 /proc/\$\$/stat | sed "s/^/\$\$ /" >"$work/stubs/slow-migrate.migrate"; exec sleep 3600 ;;
  serve) printf 'serve\n' >"$work/stubs/slow-migrate.serve"; exit 0 ;;
  *) exit 0 ;;
esac
STUB
cat >"$work/stubs/quitter" <<STUB
#!$BASH
# serve ends by itself, with status 0, before anyone asked it to.
exit 0
STUB
chmod +x "$work/stubs/deaf" "$work/stubs/slow-migrate" "$work/stubs/quitter"
# Whether the process recorded in file $1 as "PID START" still runs as that process.
recorded_runs() {
  local pid start now
  read -r pid start <"$1"
  now=$(cut -d' ' -f22 "/proc/$pid/stat" 2>/dev/null) || return 1
  [[ $now == "$start" ]]
}
# Whether the run left no child record (the directory listed by itself first).
no_child_record() {
  local listing
  listing=$(find "$state/children" -type f) || return 1
  [[ -z "$listing" ]]
}
# Starts `run --server STUB` and waits (bounded) until the stub wrote FILE.
start_stub_run() { # STUB FILE
  "$tool" run "$state" --server "$work/stubs/$1" >"$work/run.out" 2>"$work/run.err" &
  runner=$!
  local waited=0
  until [[ -s "$work/stubs/$2" ]]; do
    kill -0 "$runner" 2>/dev/null || { cat "$work/run.err" >&2; printf 'FAILED: run ended before the stub reached %s\n' "$2" >&2; exit 1; }
    ((waited < 600)) || { printf 'FAILED: the stub did not reach %s within 60 s\n' "$2" >&2; exit 1; }
    sleep 0.1
    waited=$((waited + 1))
  done
}
# TERM to the run; its status in $run_status.
terminate_run() {
  kill -TERM "$runner"
  run_status=0
  wait "$runner" || run_status=$?
  runner=""
}

# A server that ignores TERM: after its grace the run kills it, reaps it, stops the cluster it launched and fails.
start_stub_run deaf deaf.serve
check "the deaf server runs" recorded_runs "$work/stubs/deaf.serve"
terminate_run
check "a run whose server had to be killed fails with the server's status" equals "$run_status" 137
check "the run said it killed the server" grep -q 'pilot-server.sh: the server (pid [0-9]*) did not end within 10 s of TERM; killing it' "$work/run.err"
check "the deaf server no longer runs" equals "$(status_of recorded_runs "$work/stubs/deaf.serve")" 1
check "the run stopped the cluster it launched" equals "$(status_of running)" 3
check "the run left no child record" no_child_record

# A serve that ends by itself is a crash of the run, whatever its status.
run_status=0
"$tool" run "$state" --server "$work/stubs/quitter" >"$work/run.out" 2>"$work/run.err" || run_status=$?
check "a run whose serve ended by itself fails" equals "$run_status" 1
check "the run said serve ended by itself" grep -qx 'pilot-server.sh: serve ended by itself (exit 0)' "$work/run.err"
check "the run whose serve ended by itself stopped the cluster it launched" equals "$(status_of running)" 3

# TERM during migrate: the migration is ended, serve never starts, the cluster is stopped.
start_stub_run slow-migrate slow-migrate.migrate
terminate_run
check "a run interrupted during migrate fails with the migration's status" equals "$run_status" 143
check "the migration no longer runs" equals "$(status_of recorded_runs "$work/stubs/slow-migrate.migrate")" 1
check "serve never started" test ! -e "$work/stubs/slow-migrate.serve"
check "the run interrupted during migrate stopped the cluster it launched" equals "$(status_of running)" 3
check "the interrupted run left no child record" no_child_record

# A cluster replaced while the run still waits for the PostgreSQL it launched: before the run could look at what
# runs in the directory. The run reads postmaster.pid with sed while it waits; this sed, on its first call, lets the
# launched postmaster come up, restarts the cluster, and then is sed.
mkdir "$work/shim"
real_sed=$(command -v sed)
cat >"$work/shim/sed" <<SHIM
#!$BASH
if mkdir "$work/replacing" 2>/dev/null; then
  until [[ "\$("$real_sed" -n '8p' "$state/pgdata/postmaster.pid" 2>/dev/null | tr -d ' ')" == ready ]]; do sleep 0.1; done
  "$real_sed" -n '1p;3p' "$state/pgdata/postmaster.pid" | tr '\\n' ' ' >"$work/launched"
  "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -l "$state/postgres.log" -m fast -w restart >/dev/null
  "$real_sed" -n '1p;3p' "$state/pgdata/postmaster.pid" | tr '\\n' ' ' >"$work/replaced"
fi
exec "$real_sed" "\$@"
SHIM
chmod +x "$work/shim/sed"
PATH="$work/shim:$PATH" start_run
check "the cluster was replaced while the run waited for the one it launched" test "$(cat "$work/replaced")" != "$(cat "$work/launched")"
check "the run serves on the replacement" equals "$(identity)" "$(cat "$work/replaced")"
stop_run
check "a replacement made during the run's own start still runs after the run ended" equals "$(identity)" "$(cat "$work/replaced")"

printf 'pilot-server.sh: %s checks passed\n' "$checks"
