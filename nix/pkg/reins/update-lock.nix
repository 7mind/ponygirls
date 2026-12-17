{ lib, callPackage, writeShellApplication, writeShellScriptBin, coursier, bash, coreutils, gnugrep, jq, lockfileGenerator }:
let
  tools = callPackage ../chronicle/toolchain.nix { };
  src = callPackage ./source.nix { };
  sbt = writeShellScriptBin "sbt" ''
    set -euo pipefail
    [[ "$1" == --batch ]]
    shift
    export JAVA_TOOL_OPTIONS="$SBT_OPTS -Dsbt.ci=true -Dsbt.log.noformat=true -Dsbt.global.base=$SBT_GLOBAL_BASE -Dsbt.ivy.home=$HOME/.ivy2 -Dcoursier.cache=$COURSIER_CACHE"
    ${tools.sbt}/bin/chronicle-sbt "$@" 2>&1 | tee "$HOME/sbt.log"
    if grep -Eq '^[[:space:]]*\[error\]' "$HOME/sbt.log"; then exit 1; fi
  '';
  # The Coursier CLI's own bootstrap jars must not enter the project lock.
  cs = writeShellScriptBin "cs" ''
    set -euo pipefail
    [[ "$1" == fetch ]]
    shift
    cache="$COURSIER_CACHE"
    export COURSIER_CACHE="$TOOL_CACHE"
    exec ${(coursier.override { jre = tools.graal; })}/bin/cs fetch --cache "$cache" --no-default --repository https://repo.maven.apache.org/maven2 "$@"
  '';
  generationPath = lib.makeBinPath [ sbt cs tools.graal bash coreutils gnugrep ];
in writeShellApplication {
  name = "reins-update-sbt-lock";
  runtimeInputs = [ coreutils gnugrep jq ];
  text = ''
    if [[ $# != 1 || "$1" != /* || -d "$1" || -L "$1" ]]; then
      echo 'Usage: reins-update-sbt-lock ABSOLUTE_LOCKFILE_PATH (not a directory or symlink)' >&2
      exit 2
    fi
    destination="$1"
    work="$(mktemp -d)"
    trap 'rm -rf -- "$work"' EXIT
    mkdir "$work/home" "$work/tmp" "$work/tool-cache"
    cp -r ${src} "$work/project"
    chmod -R u+w "$work/project"
    cd "$work/project/reins"
    env -i HOME="$work/home" TMPDIR="$work/tmp" PATH=${lib.escapeShellArg generationPath} \
      JAVA_HOME=${tools.graal} TOOL_CACHE="$work/tool-cache" \
      COURSIER_REPOSITORIES=https://repo.maven.apache.org/maven2 \
      timeout 1200 ${lockfileGenerator}/bin/squish-lockfile ${../../../reins/lockfile-config.json} \
      --output "$work/lock" 2>&1 >/dev/null | tee "$work/log" >&2
    if grep -q 'Warning: Failed' "$work/log"; then
      echo 'Dependency fetch failed; refusing to publish the lock' >&2
      exit 1
    fi
    for jar in target/server/lib/*.jar; do test -s "$jar"; done
    jq -e '.version == 1 and (.artifacts | length > 0) and
      ([.artifacts[].url] | . == unique and all(startswith("https://repo.maven.apache.org/maven2/")))' "$work/lock" >/dev/null
    temporary="$(mktemp "$destination.XXXXXXXX")"
    trap 'rm -f -- "$temporary"; rm -rf -- "$work"' EXIT
    install -m644 "$work/lock" "$temporary"
    mv -T -- "$temporary" "$destination"
  '';
}
