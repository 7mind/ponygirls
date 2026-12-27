#!/usr/bin/env bash
set -euo pipefail

usage='Usage: native.sh ABSOLUTE_STAGED_JAR_DIRECTORY ABSOLUTE_EXECUTABLE_PATH'
if [[ $# == 1 && ( $1 == --help || $1 == -h ) ]]; then
  printf '%s\n' "$usage"
  exit 0
fi
if [[ $# != 2 || $1 != /* || $2 != /* || ! -d $1 || -d $2 || -L $2 ]]; then
  printf '%s\n' "$usage" >&2
  exit 2
fi

threads=${NIX_BUILD_CORES:-$(nproc)}
if (( threads > 8 )); then threads=8; fi
exec native-image -J-Xmx24g --parallelism="$threads" -march=compatibility --static --libc=musl \
  --enable-url-protocols=http,https \
  --initialize-at-run-time=org.postgresql.Driver,org.postgresql.util.SharedTimer,org.postgresql.core.v3.AuthenticationPluginManager,org.postgresql.ssl.LibPQFactory \
  -cp "$1/*" reins.Launcher "$2"
