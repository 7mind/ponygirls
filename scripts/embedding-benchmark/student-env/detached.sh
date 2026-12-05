#!/usr/bin/env bash
# Runs a command detached with a log and a status file under student/logs: detached.sh <name> <command...>
set -uo pipefail
NAME=$1; shift
LOGS=/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student/logs
: > "$LOGS/$NAME.status"
start=$(date +%s)
"$@" > "$LOGS/$NAME.log" 2>&1
echo "exit $? seconds $(( $(date +%s) - start )) ended $(date -u +%FT%TZ)" >> "$LOGS/$NAME.status"
