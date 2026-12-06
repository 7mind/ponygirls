#!/usr/bin/env bash
# The owned PostgreSQL cluster of unit SV0's experiments: PostgreSQL 18.7 with pgvector 0.8.7 of the repository's
# shell (POSTGRES_HOME, set inside `nix develop .#chronicle`), in the directory SV0_DIR, which the caller made with
# mktemp under the data directory the unit's brief names. No TCP: the socket is in SV0_DIR. No service's database.
#   cluster.sh init [postgres settings ...] | start | stop | destroy | psql [psql arguments ...]
set -euo pipefail
: "${POSTGRES_HOME:?run inside nix develop .#chronicle}"
: "${SV0_DIR:?set SV0_DIR to the directory made for this unit}"
data="$SV0_DIR/data"
case "${1:?command}" in
  init)
    shift
    "$POSTGRES_HOME/bin/initdb" -D "$data" -U postgres -A trust --no-locale --encoding=UTF8 >"$SV0_DIR/init.log"
    { echo "listen_addresses = ''"; echo "unix_socket_directories = '$SV0_DIR'"; for setting in "$@"; do echo "$setting"; done; } >>"$data/postgresql.conf"
    ;;
  start) "$POSTGRES_HOME/bin/pg_ctl" -D "$data" -l "$SV0_DIR/server.log" -w start >/dev/null ;;
  stop) "$POSTGRES_HOME/bin/pg_ctl" -D "$data" -m fast -w stop >/dev/null ;;
  destroy) "$POSTGRES_HOME/bin/pg_ctl" -D "$data" -m immediate -w stop >/dev/null 2>&1 || true; rm -rf "$data" "$SV0_DIR/init.log" "$SV0_DIR/server.log" ;;
  psql) shift; exec "$POSTGRES_HOME/bin/psql" -X -q -h "$SV0_DIR" -U postgres "$@" ;;
  *) echo "unknown command $1" >&2; exit 2 ;;
esac
