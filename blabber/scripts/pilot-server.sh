#!/usr/bin/env bash
# A throwaway Blabber server on one host, for tests and trials (named after the pilot, which ran on it; deployment is
# the Home Manager module, blabber/README.md "Deployment"): an owned PostgreSQL cluster (or a database given at init),
# a configuration and user tokens in one state directory, and blabber-server in the foreground: the JVM build, or an
# executable given at run (the packaged native one). The real-server legs of the contract suite and of the Pi extension
# start their instances with it. Run it inside the repository's backend shell:
#   nix develop .#backend --command blabber/scripts/pilot-server.sh init ~/blabber-pilot
set -euo pipefail
tool=pilot-server.sh
repository=$(cd "$(dirname "$0")/../.." && pwd -P)
default_listen=127.0.0.1:47333
database=blabber
database_user=blabber
token_bytes=32
token_chars=43

usage() {
  cat <<EOF
Usage: $tool init STATE_DIR [--listen HOST:PORT]
                [--database-url JDBC_URL --database-user USER --database-password-file PATH | --owned-mongodb]
       $tool add-user STATE_DIR USER_ID [--admin] [--agent] [--name TEXT]
       $tool run STATE_DIR [--server EXECUTABLE]
       $tool --help

init      Creates STATE_DIR (mode 0700) with an owned PostgreSQL cluster (scram password in a 0600 file, loopback
          TCP only, no Unix socket) and a config.json without users, whose one browser origin is http://HOST:PORT
          (a plain-HTTP origin: cookie blabber-dev). HOST:PORT is where the server will listen (default
          $default_listen); HOST is an IPv4 address or a host name. The server starts once a user exists.
          With the three --database-* options (all or none) there is no cluster: config.json names that existing
          database (JDBC_URL jdbc:postgresql://HOST:PORT/DATABASE, its role, an absolute password file), which the
          server migrates; it is not this tool's, and run neither starts nor stops it.
add-user  Mints a token into STATE_DIR/tokens/USER_ID.token (0600) and adds the user to config.json: of type human,
          a person's account with the login USER_ID and a password of 64 hexadecimal characters minted into
          STATE_DIR/passwords/USER_ID.password (0600, never a token's form; its PBKDF2 hash beside it), or with
          --agent of type agent, a service account that belongs to no person and has no login. --admin makes a
          person an administrator. Prints the paths of the credential files, never a secret. A running server reads
          the users at its next configuration reload (authReloadMs).
run       Builds the server when its jar is missing or older than its sources (or, with --server, runs that
          executable of blabber-server instead of the jar), starts the cluster unless it runs, checks the
          configuration (check-config), applies the migrations and serves in the foreground. On exit it stops the
          PostgreSQL process it launched (its own child), and no other: a cluster that ran before, or was restarted
          meanwhile, keeps running.

Needs nothing but the backend shell (nix develop .#backend): POSTGRES_HOME, java, the sbt launcher, python3, flock
and setsid. With --database-* no POSTGRES_HOME, with --server no java and no sbt.
EOF
}
usage_error() {
  printf '%s: %s\n' "$tool" "$1" >&2
  printf "Try '%s --help'.\n" "$tool" >&2
  exit 2
}
fail() {
  printf '%s: %s\n' "$tool" "$1" >&2
  exit 1
}

for argument in "$@"; do
  case "$argument" in
    --help | -h) usage; exit 0 ;;
  esac
done
[[ $# -ge 1 ]] || usage_error "a subcommand is required"
command=$1
shift

need_postgres() {
  [[ -n "${POSTGRES_HOME:-}" && -x "$POSTGRES_HOME/bin/pg_ctl" ]] || fail "POSTGRES_HOME is not set: run inside nix develop .#backend"
}
need_tool() {
  command -v "$1" >/dev/null || fail "$1 not found on PATH"
}
# The JSON edits of config.json, by the python3 of the backend shell. Each prints the whole new configuration on
# standard output (the caller decides where it lands) or answers by its exit status; none writes a file itself.
#   config_json init EXAMPLE HOST PORT JDBC_URL DATABASE_USER PASSWORD_FILE
#   config_json has-user CONFIG USER_ID                  exit 0 when the user is in CONFIG, 3 when it is not
#   config_json add-user CONFIG USER_ID TYPE NAME ADMIN HASH_FILE PASSWORD_HASH_FILE (empty: no login)
#   pbkdf2 PASSWORD_FILE                                  the password's PBKDF2 hash, as the shared account code reads it
config_json() {
  python3 - "$@" <<'PY'
import base64, hashlib, json, os, sys

action, path, arguments = sys.argv[1], sys.argv[2], sys.argv[3:]
if action == "pbkdf2":
    # ponygirls.auth.Password: pbkdf2-sha256$600000$<16-byte salt>$<32-byte key>, standard base64 with padding.
    with open(path, encoding="ascii") as source:
        password = source.read().strip("\n")
    salt = os.urandom(16)
    derived = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, 600000, 32)
    sys.stdout.write("pbkdf2-sha256$600000$%s$%s\n" % (base64.b64encode(salt).decode("ascii"), base64.b64encode(derived).decode("ascii")))
    sys.exit(0)
with open(path, encoding="utf-8") as source:
    config = json.load(source)
if action in ("init", "init-owned-mongodb"):
    host, port, *connection = arguments
    # A host name in any case is one name; the shared origin policy accepts an origin in lower case only.
    host = host.lower()
    config["listenHost"] = host
    config["listenPort"] = int(port)
    if action == "init-owned-mongodb":
        import re, uuid
        from pathlib import Path
        uri = os.environ.get("MONGODB_TEST_URL", "")
        directory = Path(os.environ.get("PONYGIRLS_OWNED_MONGODB_ROOT", ""))
        try:
            owned = (directory / ".owned-test-only").read_text().strip() == "ponygirls-owned-mongodb-test-v1 " + uri
        except OSError:
            owned = False
        if not (owned and directory.is_absolute() and directory.resolve() == directory and directory.name.startswith("ponygirls-owned-mongodb-")
                and re.fullmatch(r"mongodb://127[.]0[.]0[.]1:[0-9]{1,5}/[?]replicaSet=owned[0-9a-f]{8}", uri)):
            sys.exit("not inside the owned MongoDB fixture (nix/tests/with-owned-mongodb.py)")
        del config["database"]
        config["storage"] = "mongodb"
        config["mongodb"] = {"uri": uri, "database": "blabber_contract_" + uuid.uuid4().hex}
    else:
        jdbc_url, user, password_file = connection
        config["database"]["jdbcUrl"] = jdbc_url
        config["database"]["user"] = user
        config["database"]["passwordFile"] = password_file
    config["auth"]["users"] = []
    # The one browser origin is the listener's own, over plain HTTP; its host is the only allowed host.
    origin = "http://%s" % host if int(port) == 80 else "http://%s:%s" % (host, port)
    config["auth"]["allowedHosts"] = [host]
    config["auth"]["allowedOrigins"] = [origin]
    config["auth"]["insecureHttpOrigins"] = [origin]
elif action == "has-user":
    sys.exit(0 if any(user["id"] == arguments[0] for user in config["auth"]["users"]) else 3)
elif action == "add-user":
    user, account_type, name, admin, hash_file, password_hash_file = arguments
    config["auth"]["users"].append({"id": user, "type": account_type, "displayName": name,
                                    "login": user if password_hash_file else None, "passwordHashFile": password_hash_file or None,
                                    "admin": admin == "true", "enabled": True, "tokens": [{"id": "pilot", "hashFile": hash_file}]})
else:
    sys.exit("unknown action: " + action)
json.dump(config, sys.stdout, indent=2, ensure_ascii=False)
sys.stdout.write("\n")
PY
}
# An existing state directory, as an absolute path in $state: a cluster of its own (pgdata) or a database given at init
# (the marker external-database).
existing_state() {
  [[ -f "$1/config.json" && (-d "$1/pgdata" || -f "$1/external-database") ]] || fail "not a state directory (run init first): $1"
  state=$(cd "$1" && pwd -P)
}
cluster_running() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" status >/dev/null 2>&1
}
start_cluster() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -l "$state/postgres.log" -w start >/dev/null ||
    fail "PostgreSQL did not start; see $state/postgres.log"
}
stop_cluster() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -m fast -w stop >/dev/null || true
}
# The children `run` launches (the server's commands, the postmaster) are this shell's jobs, known by the process id
# recorded at the launch; nothing is ever found by name. Each is also recorded in STATE_DIR/children/ROLE as "PID
# START" (START: field 22 of /proc/PID/stat) from its launch until it is reaped, so that a caller that had to kill this
# shell can end exactly those processes (contract-suite/tests/run-real.sh does).
# Seconds a child has to end after its signal before it is killed: the server after TERM, the postmaster after INT.
server_grace_s=10
postmaster_grace_s=15
# Whether the job $1 of this shell still runs (its status not yet collected by the shell).
running_job() {
  local listing job
  listing=$(jobs -rp) || fail "could not list the jobs of this shell"
  for job in $listing; do
    [[ $job != "$1" ]] || return 0
  done
  return 1
}
# The start time of process $1, or "gone".
start_time() {
  local stat
  stat=$(cat "/proc/$1/stat" 2>/dev/null) || { printf 'gone\n'; return 0; }
  local -a fields
  read -r -a fields <<<"${stat##*) }"
  printf '%s\n' "${fields[19]}"
}
record_child() {
  mkdir -p "$state/children"
  printf '%s %s\n' "$2" "$(start_time "$2")" >"$state/children/$1.next"
  mv "$state/children/$1.next" "$state/children/$1"
}
# Sends signal $3 to the child $2 (role $1) if it still runs, waits at most $4 seconds for its end, then kills it; reaps
# it either way and forgets its record. Its status is in $child_status.
child_status=0
stop_child() {
  local role=$1 pid=$2 signal=$3 grace=$4 tenths
  if running_job "$pid"; then
    kill -"$signal" "$pid" 2>/dev/null || true
  fi
  tenths=$((grace * 10))
  while running_job "$pid" && ((tenths > 0)); do
    sleep 0.1
    tenths=$((tenths - 1))
  done
  if running_job "$pid"; then
    printf '%s: the %s (pid %s) did not end within %s s of %s; killing it\n' "$tool" "$role" "$pid" "$grace" "$signal" >&2
    kill -KILL "$pid" 2>/dev/null || true
  fi
  # A signal that interrupts this wait leaves the status to the next one.
  while :; do
    signal_ran=false
    child_status=0
    wait "$pid" 2>/dev/null || child_status=$?
    [[ $signal_ran == true ]] || break
  done
  rm -f "$state/children/$role"
}
# Starts the cluster's postmaster as a child of this shell, in a session of its own, and waits until it accepts
# connections. $launched_postmaster is that child: the process this invocation launched and no other, whatever
# runs in the cluster directory later.
launched_postmaster=""
launch_postmaster() {
  need_tool setsid
  setsid "$POSTGRES_HOME/bin/postgres" -D "$state/pgdata" >>"$state/postgres.log" 2>&1 &
  launched_postmaster=$!
  record_child postmaster "$launched_postmaster"
  local waited=0
  # Ready: postmaster.pid is this child's and its status line says so.
  until [[ "$(sed -n '1p' "$state/pgdata/postmaster.pid" 2>/dev/null)" == "$launched_postmaster" &&
    "$(sed -n '8p' "$state/pgdata/postmaster.pid" 2>/dev/null | tr -d ' ')" == ready ]]; do
    if ! running_job "$launched_postmaster"; then
      wait "$launched_postmaster" 2>/dev/null || true
      rm -f "$state/children/postmaster"
      launched_postmaster=""
      # Another postmaster took the directory first, or replaced ours at once: the cluster runs, and is not ours.
      cluster_running || fail "PostgreSQL did not start; see $state/postgres.log"
      return 0
    fi
    [[ -z "$stop_signal" ]] || exit $((128 + stop_signal))
    ((waited < 600)) || fail "PostgreSQL did not become ready within 60 s; see $state/postgres.log"
    sleep 0.1
    waited=$((waited + 1))
  done
}
# Stops the postmaster this invocation launched, if it still runs: a signal to that child, never to whatever
# postmaster.pid names now.
stop_launched_postmaster() {
  [[ -n "$launched_postmaster" ]] || return 0
  stop_child postmaster "$launched_postmaster" INT "$postmaster_grace_s" # INT: PostgreSQL's fast shutdown
  launched_postmaster=""
}
# The signal number of a stop that TERM or INT requested of `run`, or empty; whether such a trap ran during a wait.
stop_signal=""
signal_ran=false
# URL-safe base64 without padding of N random bytes, on standard output.
random_token() {
  head -c "$1" /dev/urandom | base64 -w0 | tr '+/' '-_' | tr -d '='
}

init() {
  local directory="" listen=$default_listen database_url="" given_database_user="" database_password_file="" owned_mongodb=false
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --listen) [[ $# -ge 2 ]] || usage_error "--listen needs HOST:PORT"; listen=$2; shift 2 ;;
      --owned-mongodb) owned_mongodb=true; shift ;;
      --database-url) [[ $# -ge 2 ]] || usage_error "--database-url needs JDBC_URL"; database_url=$2; shift 2 ;;
      --database-user) [[ $# -ge 2 ]] || usage_error "--database-user needs USER"; given_database_user=$2; shift 2 ;;
      --database-password-file) [[ $# -ge 2 ]] || usage_error "--database-password-file needs PATH"; database_password_file=$2; shift 2 ;;
      -*) usage_error "unknown option for init: $1" ;;
      *) [[ -z "$directory" ]] || usage_error "init takes one STATE_DIR"; directory=$1; shift ;;
    esac
  done
  [[ -n "$directory" ]] || usage_error "init needs STATE_DIR"
  local host=${listen%:*} port=${listen##*:}
  [[ "$listen" == *:* && "$host" =~ ^[A-Za-z0-9.-]+$ && "$port" =~ ^[0-9]{1,5}$ ]] || usage_error "--listen must be HOST:PORT"
  # Decimal whatever its leading zeros (the shell would read 00080 as octal), and written without them.
  port=$((10#$port))
  ((port >= 1 && port <= 65535)) || usage_error "--listen port must be 1 to 65535"
  local external=false
  if [[ $owned_mongodb == true ]]; then
    [[ -z "$database_url$given_database_user$database_password_file" ]] || usage_error "--owned-mongodb and PostgreSQL options are exclusive"
  elif [[ -n "$database_url$given_database_user$database_password_file" ]]; then
    [[ -n "$database_url" && -n "$given_database_user" && -n "$database_password_file" ]] ||
      usage_error "--database-url, --database-user and --database-password-file go together"
    [[ "$database_url" =~ ^jdbc:postgresql://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[A-Za-z0-9_]+$ ]] ||
      usage_error "--database-url must be jdbc:postgresql://HOST[:PORT]/DATABASE"
    [[ "$database_password_file" == /* ]] || usage_error "--database-password-file must be an absolute path"
    external=true
  else
    need_postgres
  fi
  need_tool python3
  if [[ -e "$directory" ]]; then
    [[ -d "$directory" && -z "$(ls -A "$directory")" ]] || fail "exists and is not an empty directory: $directory"
  fi
  umask 077
  mkdir -p "$directory"
  chmod 700 "$directory"
  state=$(cd "$directory" && pwd -P)
  mkdir "$state/tokens" "$state/passwords"
  if [[ $owned_mongodb == true ]]; then
    set -o noclobber
    config_json init-owned-mongodb "$repository/blabber/docs/config.example.json" "$host" "$port" >"$state/config.json" || fail "could not write $state/config.json"
    printf 'MongoDB fixture: run neither starts nor stops it.\n' >"$state/external-database"
    set +o noclobber
    printf 'state directory: %s\n' "$state"
    return 0
  fi
  if [[ $external == true ]]; then
    printf 'The database is %s, given at init: run neither starts nor stops it.\n' "$database_url" >"$state/external-database"
    set -o noclobber
    config_json init "$repository/blabber/docs/config.example.json" "$host" "$port" "$database_url" "$given_database_user" \
      "$database_password_file" >"$state/config.json" || fail "could not write $state/config.json"
    set +o noclobber
    printf 'state directory: %s\n' "$state"
    printf 'next: %s add-user %s USER_ID, then %s run %s\n' "$tool" "$state" "$tool" "$state"
    return 0
  fi
  random_token 32 >"$state/database-password"
  # Loopback only. The port is chosen once and kept: the configuration names it.
  local database_port
  database_port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
  "$POSTGRES_HOME/bin/initdb" -D "$state/pgdata" -U "$database_user" --auth=scram-sha-256 --pwfile="$state/database-password" \
    --no-locale --encoding=UTF8 >"$state/initdb.log"
  cat >>"$state/pgdata/postgresql.conf" <<EOF

# $tool init
listen_addresses = '127.0.0.1'
port = $database_port
unix_socket_directories = ''
EOF
  printf '127.0.0.1:%s:*:%s:%s\n' "$database_port" "$database_user" "$(cat "$state/database-password")" >"$state/pgpass"
  start_cluster
  PGPASSFILE="$state/pgpass" "$POSTGRES_HOME/bin/createdb" -h 127.0.0.1 -p "$database_port" -U "$database_user" "$database" ||
    { stop_cluster; fail "could not create the database; see $state/postgres.log"; }
  stop_cluster
  # The values of blabber/docs/config.example.json, with this directory's database, listener and no users.
  # Created, never overwritten: the directory was empty.
  set -o noclobber
  config_json init "$repository/blabber/docs/config.example.json" "$host" "$port" "jdbc:postgresql://127.0.0.1:$database_port/$database" \
    "$database_user" "$state/database-password" >"$state/config.json" || fail "could not write $state/config.json"
  set +o noclobber
  printf 'state directory: %s\n' "$state"
  printf 'next: %s add-user %s USER_ID, then %s run %s\n' "$tool" "$state" "$tool" "$state"
}

add_user() {
  local directory="" user="" admin=false account_type=human name=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --admin) admin=true; shift ;;
      --agent) account_type=agent; shift ;;
      --name) [[ $# -ge 2 ]] || usage_error "--name needs TEXT"; name=$2; shift 2 ;;
      -*) usage_error "unknown option for add-user: $1" ;;
      *)
        if [[ -z "$directory" ]]; then directory=$1; elif [[ -z "$user" ]]; then user=$1; else usage_error "add-user takes STATE_DIR and USER_ID"; fi
        shift
        ;;
    esac
  done
  [[ -n "$directory" && -n "$user" ]] || usage_error "add-user needs STATE_DIR and USER_ID"
  [[ $admin == false || $account_type == human ]] || usage_error "--admin is for a person: an administrator signs in with a password, which an agent has none of"
  [[ "$user" =~ ^[a-z0-9][a-z0-9._-]{0,31}$ ]] || usage_error "USER_ID must match [a-z0-9][a-z0-9._-]{0,31}"
  [[ -n "$name" ]] || name=$user
  [[ ${#name} -le 64 && ! "$name" =~ [[:cntrl:]] ]] || usage_error "--name must be at most 64 characters without control characters"
  need_tool python3
  need_tool flock
  existing_state "$directory"
  umask 077
  # One add-user at a time per state directory: the check, the credential files and the configuration are one step.
  exec 9>"$state/add-user.lock"
  flock 9
  local known=0
  config_json has-user "$state/config.json" "$user" || known=$?
  case "$known" in
    0) fail "user exists: $user" ;;
    3) ;;
    *) fail "could not read $state/config.json" ;;
  esac
  local token_file="$state/tokens/$user.token" digest_file="$state/tokens/$user.sha256" next_config
  local password_file="" password_hash_file=""
  if [[ $account_type == human ]]; then
    password_file="$state/passwords/$user.password"
    password_hash_file="$state/passwords/$user.pbkdf2"
  fi
  [[ ! -e "$token_file" && ! -e "$digest_file" ]] || fail "token files exist for $user: remove them deliberately before adding the user again"
  [[ -z "$password_file" || (! -e "$password_file" && ! -e "$password_hash_file") ]] ||
    fail "password files exist for $user: remove them deliberately before adding the user again"
  # Credential files are created, never overwritten.
  set -o noclobber
  random_token "$token_bytes" >"$token_file" || fail "could not create $token_file"
  [[ $(wc -c <"$token_file") -eq $token_chars ]] || { rm -f "$token_file"; fail "could not mint a token"; }
  # The digest of the 43 characters, without the line feed that ends the token file.
  head -c "$token_chars" "$token_file" | sha256sum | cut -d' ' -f1 >"$digest_file" || { rm -f "$token_file"; fail "could not create $digest_file"; }
  if [[ -n "$password_file" ]]; then
    # 64 hexadecimal characters: never the 43-character form of a token.
    head -c 32 /dev/urandom | od -An -vtx1 | tr -d ' \n' >"$password_file" || { rm -f "$token_file" "$digest_file"; fail "could not create $password_file"; }
    printf '\n' >>"$password_file"
    config_json pbkdf2 "$password_file" >"$password_hash_file" || { rm -f "$token_file" "$digest_file" "$password_file"; fail "could not create $password_hash_file"; }
  fi
  set +o noclobber
  printf '\n' >>"$token_file"
  # The new configuration is written beside the old one and replaces it in one rename.
  next_config=$(mktemp "$state/config.json.XXXXXX")
  config_json add-user "$state/config.json" "$user" "$account_type" "$name" "$admin" "$digest_file" "$password_hash_file" >"$next_config" ||
    { rm -f "$next_config" "$token_file" "$digest_file" "$password_file" "$password_hash_file"; fail "could not update config.json"; }
  mv "$next_config" "$state/config.json"
  printf 'token file: %s\n' "$token_file"
  [[ -z "$password_file" ]] || printf 'password file: %s (login %s)\n' "$password_file" "$user"
  printf 'a running server admits %s at its next configuration reload\n' "$user"
}

jar="$repository/blabber/server/target/blabber-server.jar"
# Everything the jar is built from.
jar_sources=(blabber/server/src/main blabber/migrations blabber/generated/scala shared/service-runtime/src/main shared/lossless-json/src/main
  shared/baboon-runtime/src/main shared/account-wire/generated/scala shared/models-wire/generated/scala
  shared/service-auth/src/main shared/model-http/src/main shared/retrieval-core/src/main
  shared/retrieval-postgres/src/main shared/mongodb-runtime/src/main shared/service-auth-mongodb/src/main shared/retrieval-mongodb/src/main build.sbt project/plugins.sbt project/TestGroups.scala)
jar_is_current() {
  [[ -f "$jar" ]] || return 1
  local source
  for source in "${jar_sources[@]}"; do
    [[ -z "$(find "$repository/$source" -newer "$jar" -print -quit)" ]] || return 1
  done
}

run() {
  local directory="" executable=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --server) [[ $# -ge 2 ]] || usage_error "--server needs EXECUTABLE"; executable=$2; shift 2 ;;
      -*) usage_error "unknown option for run: $1" ;;
      *) [[ -z "$directory" ]] || usage_error "run takes one STATE_DIR"; directory=$1; shift ;;
    esac
  done
  [[ -n "$directory" ]] || usage_error "run takes one STATE_DIR"
  existing_state "$directory"
  local own_cluster=false
  [[ ! -d "$state/pgdata" ]] || own_cluster=true
  [[ $own_cluster == false ]] || need_postgres
  local -a server_command
  if [[ -n "$executable" ]]; then
    [[ "$executable" == /* && -f "$executable" && -x "$executable" ]] || fail "--server names no executable file by an absolute path: $executable"
    server_command=("$executable")
  else
    need_tool java
    if ! jar_is_current; then
      [[ -n "${SBT_LAUNCH_JAR:-}" ]] || fail "the server jar must be built and SBT_LAUNCH_JAR is not set: run inside nix develop .#backend"
      printf '%s: building %s\n' "$tool" "$jar" >&2
      (cd "$repository" && bash scripts/backend-sbt.sh blabberServer/assembly) >"$state/build.log" 2>&1 || fail "the build failed; see $state/build.log"
      [[ -f "$jar" ]] || fail "the build did not produce $jar; see $state/build.log"
    fi
    server_command=(java -jar "$jar")
  fi
  # The child of the server's command that runs now (check-config, migrate or serve), from its launch.
  server=""
  # On every way out: the server's child, then the postmaster this run launched, each within its grace.
  cleanup() {
    local status=$?
    if [[ -n "$server" ]]; then
      stop_child server "$server" TERM "$server_grace_s"
      server=""
    fi
    stop_launched_postmaster
    exit "$status"
  }
  trap cleanup EXIT
  # The server ends itself on TERM and INT; this shell passes TERM on to the child that runs, whichever it is.
  requested() {
    [[ -n "$stop_signal" ]] || stop_signal=$1
    signal_ran=true
    if [[ -n "$server" ]] && running_job "$server"; then
      kill -TERM "$server" 2>/dev/null || true
    fi
  }
  trap 'requested 15' TERM
  trap 'requested 2' INT
  if [[ $own_cluster == true ]] && ! cluster_running; then
    launch_postmaster
  fi
  # As the deployment starts it: the configuration checked, the migrations applied, then serve. Each command runs as a
  # child of this shell, waited for with `wait`, which a signal interrupts: after a requested stop the child has
  # server_grace_s, then it is killed.
  local status=0 step
  for step in check-config migrate serve; do
    [[ -z "$stop_signal" ]] || exit $((128 + stop_signal))
    "${server_command[@]}" "$step" "$state/config.json" &
    server=$!
    record_child server "$server"
    # A stop requested between the check above and the launch.
    [[ -z "$stop_signal" ]] || kill -TERM "$server" 2>/dev/null || true
    signal_ran=false
    status=0
    wait "$server" || status=$?
    if [[ $signal_ran == true ]]; then
      # Interrupted by a requested stop: the child's own status is collected by the next wait.
      stop_child server "$server" TERM "$server_grace_s"
      status=$child_status
    fi
    rm -f "$state/children/server"
    server=""
    if [[ $step == serve && -z "$stop_signal" ]]; then
      # serve runs until it is asked to stop: an end of its own is a crash, whatever its status.
      printf '%s: serve ended by itself (exit %s)\n' "$tool" "$status" >&2
      ((status != 0)) || status=1
    fi
    ((status == 0)) || exit "$status"
  done
  # serve ended with status 0 on a requested stop: a clean shutdown.
  exit 0
}

case "$command" in
  init) init "$@" ;;
  add-user) add_user "$@" ;;
  run) run "$@" ;;
  *) usage_error "unknown subcommand: $command" ;;
esac
