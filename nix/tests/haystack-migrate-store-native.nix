# `haystack-server migrate-store` as the static ELF runs it: a server on the owned fixture's PostgreSQL database (its
# least-privileged provider role) takes writes through HTTP, the command carries the store into a database of an owned
# ClickHouse server, and a server on ClickHouse answers the same (haystack/server/tests-current/migrate-store.native.mjs).
# Both stores are owned in one sandbox: the PostgreSQL fixture around the ClickHouse one.
{ pkgs, haystackPackage }:
let
  sources = pkgs.callPackage ../pkg/chronicle/source.nix { };
  dependencies = pkgs.callPackage ../pkg/haystack/test-dependencies.nix { };
  native = haystackPackage.nativeArtifact;
in pkgs.runCommand "haystack-migrate-store-native" ({
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs pkgs.coreutils ];
  HAYSTACK_SERVER_COMMAND = "${native}/libexec/haystack-server";
  CLICKHOUSE_BIN = "${pkgs.clickhouse}/bin/clickhouse";
} // (import ./owned-postgres-environment.nix { inherit pkgs; })) ''
  cp -r ${sources.haystackTests} source
  chmod -R u+w source
  cd source
  ln -s ${dependencies}/lib/node_modules haystack/node_modules
  HAYSTACK_REPORT_DIR="$out" python3 ${./with-owned-postgres.py} python3 ${./with-owned-clickhouse.py} ${pkgs.runtimeShell} haystack/scripts/test-migrate-store-native.sh
''
