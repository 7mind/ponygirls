# Behavioral-Active/Blackbox-GoodCommunication. Full discovered executable
# suites with the actual static ELF and least-privileged shared provider role.
# `storage = "clickhouse"` is the same suites with servers whose configuration selects ClickHouse (the check
# haystack-clickhouse-native): the same ELF and the same assertions on it, each server on a database of its own on a
# ClickHouse server the check owns (a process of nixpkgs' build, as the engine's suites own one), and no PostgreSQL.
{ pkgs, haystackPackage, storage ? "postgresql" }:
assert builtins.elem storage [ "postgresql" "clickhouse" ];
let
  sources = pkgs.callPackage ../pkg/chronicle/source.nix { };
  dependencies = pkgs.callPackage ../pkg/haystack/test-dependencies.nix { };
  native = haystackPackage.nativeArtifact;
  lane = {
    postgresql = {
      name = "haystack-native-current-transport";
      environment = {
        HAYSTACK_TEST_PROVISION_COMMAND = pkgs.writeShellScript "provision-owned-haystack-database" ''exec ${pkgs.python3}/bin/python3 ${./provision-owned-database.py} "$@"'';
        PONYGIRLS_TEST_PROVISION_SERVICE = "haystack";
      } // (import ./owned-postgres-environment.nix { inherit pkgs; });
      owner = ./with-owned-postgres.py;
    };
    clickhouse = {
      name = "haystack-clickhouse-native-current-transport";
      environment = { HAYSTACK_TEST_STORAGE = "clickhouse"; CLICKHOUSE_BIN = "${pkgs.clickhouse}/bin/clickhouse"; };
      owner = ./with-owned-clickhouse.py;
    };
  }.${storage};
in pkgs.runCommand lane.name ({
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs pkgs.coreutils pkgs.binutils ];
  HAYSTACK_SERVER_COMMAND = "${native}/libexec/haystack-server";
} // lane.environment) ''
  cp -r ${sources.haystackTests} source
  chmod -R u+w source
  cd source
  ln -s ${dependencies}/lib/node_modules haystack/node_modules
  # Toolchain-only adaptation: the sandbox has no /bin/sh.
  substituteInPlace haystack/server/tests-current/fixture.mjs \
    --replace-fail "'/bin/sh'" "'${pkgs.runtimeShell}'"
  readelf -lW ${native}/libexec/haystack-server > headers.txt
  readelf -dW ${native}/libexec/haystack-server > dynamic.txt
  if grep -q INTERP headers.txt; then echo 'unexpected: INTERP program header in headers.txt (dynamically linked server)' >&2; exit 1; fi
  if grep -q NEEDED dynamic.txt; then echo 'unexpected: NEEDED entry in dynamic.txt (dynamically linked server)' >&2; exit 1; fi
  HAYSTACK_REPORT_DIR="$out" python3 ${lane.owner} ${pkgs.runtimeShell} haystack/scripts/test-current.sh
''
