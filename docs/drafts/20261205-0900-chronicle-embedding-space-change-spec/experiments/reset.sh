#!/usr/bin/env bash
# Makes a scratch database anew: reset.sh <database> <fixture file>. The schema (schema.sql), then the fixture.
# Environment: SCR, the directory of the scratch cluster (its socket); PGH, POSTGRES_HOME; W, the worktree;
# B, a directory with the three migration files of the branches (see schema.sql).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
"$PGH/bin/dropdb" -h "$SCR" -U c0 --if-exists "$1"
"$PGH/bin/createdb" -h "$SCR" -U c0 "$1"
"$PGH/bin/psql" -h "$SCR" -U c0 -d "$1" -X -q -v ON_ERROR_STOP=1 -v M="$W/chronicle/migrations" -v B="$B" -f "$here/schema.sql" >/dev/null 2>&1
"$PGH/bin/psql" -h "$SCR" -U c0 -d "$1" -X -q -v ON_ERROR_STOP=1 -f "$here/$2"
