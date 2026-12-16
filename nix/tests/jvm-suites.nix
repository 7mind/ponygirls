# Full JVM suites as exact-input checks (Tier F): each runs its suite runner on an owned PostgreSQL cluster in the sandbox
# (clickhouse-runtime-jvm, service-auth-clickhouse-jvm, retrieval-clickhouse-jvm, haystack-clickhouse-jvm, chronicle-clickhouse-jvm,
# blabber-clickhouse-jvm and manure-clickhouse-jvm: on an owned ClickHouse server; haystack-clickhouse-provisioned-jvm: on one the managed provider made;
# haystack-both-stores-jvm: on an owned cluster and an owned ClickHouse server together).
{ pkgs, squishLib }:
let
  sources = pkgs.callPackage ../pkg/chronicle/source.nix { };
  suite = pkgs.callPackage ./sbt-suite.nix { inherit squishLib; };
  ownedPostgres = pkgs.lib.concatStringsSep " " (pkgs.lib.mapAttrsToList (name: value: "${name}=${pkgs.lib.escapeShellArg value}")
    (import ./owned-postgres-environment.nix { inherit pkgs; }));
  withOwnedPostgres = "env ${ownedPostgres} python3 ${./with-owned-postgres.py}";
  # A root directory that belongs to the runner's user, for the suites that start the shipped process on a directory of
  # upload bytes: the service refuses the build sandbox's own root (trusted-root.nix).
  trustedRoot = "${pkgs.callPackage ./trusted-root.nix { }}/bin/trusted-root";
  # The server of the MongoDB suites: `mongod` as it starts in the build sandbox (sandboxed-mongod.nix).
  ownedMongod = "${pkgs.callPackage ./sandboxed-mongod.nix { }}/bin/mongod";
  # The POSIX bridge through which Manure's suites claim their payload roots: the library of manure-backend.
  manurePosix = pkgs.callPackage ../pkg/manure/posix.nix { };
  # Its library for Chronicle's provider (posix-link.nix), in each Chronicle runner's environment: sbt, the test JVMs and their children inherit it.
  chronicleLibrary = (pkgs.callPackage ../pkg/chronicle/posix-link.nix { }).library;
  withChroniclePosix = check: check.overrideAttrs (_: { CHRONICLE_POSIX_LIBRARY = chronicleLibrary; });
  # The fixture interlock of blabber/scripts/test-postgres.sh: outside the owned fixture, with an unmarked fixture
  # root, with a database named by the caller inside the fixture, or with a live fixture's root paired with a
  # descriptor of another cluster or of another database of the same cluster, the runner refuses before it starts sbt.
  blabberRefusals = pkgs.writeShellScript "blabber-test-postgres-refusals" ''
    set -euo pipefail
    refused() {
      local reason=$1 status=0
      shift
      "$@" >refusal.log 2>&1 || status=$?
      if [[ $status -ne 2 ]] || ! grep -qF "test-postgres.sh: refused: $reason" refusal.log; then
        printf 'runner not refused (exit %s): %s\n' "$status" "$*" >&2; cat refusal.log >&2; exit 1
      fi
      printf 'refused: %s\n' "$(<refusal.log)"
    }
    descriptor='{"jdbcUrl":"jdbc:postgresql://127.0.0.1:1/other","user":"other","passwordFile":"/nonexistent"}'
    outside='not inside the owned PostgreSQL fixture'
    foreign="PONYGIRLS_TEST_DATABASE_BLABBER does not name the fixture's own database blabber"
    refused "$outside" env -u PONYGIRLS_OWNED_FIXTURE_ROOT PONYGIRLS_TEST_DATABASE_BLABBER="$descriptor" bash blabber/scripts/test-postgres.sh
    mkdir unmarked-fixture
    printf 'something-else\n' > unmarked-fixture/.owned-test-only
    refused "$outside" env PONYGIRLS_OWNED_FIXTURE_ROOT="$PWD/unmarked-fixture" PONYGIRLS_TEST_DATABASE_BLABBER="$descriptor" \
      bash blabber/scripts/test-postgres.sh
    refused 'BLABBER_TEST_JDBC is set' ${withOwnedPostgres} env BLABBER_TEST_JDBC=jdbc:postgresql://127.0.0.1:1/other bash blabber/scripts/test-postgres.sh
    refused "$foreign" ${withOwnedPostgres} env PONYGIRLS_TEST_DATABASE_BLABBER="$descriptor" bash blabber/scripts/test-postgres.sh
    refused "$foreign" ${withOwnedPostgres} bash -c \
      'PONYGIRLS_TEST_DATABASE_BLABBER=$PONYGIRLS_TEST_DATABASE_HAYSTACK exec bash blabber/scripts/test-postgres.sh'
    rm -r unmarked-fixture refusal.log
  '';
  # The number of parts of a pair lane is the runner's own (pair_parts in that lane's branch of chronicle/scripts/test-transfer-pair.sh),
  # not a second number here: a branch without exactly one, or with one that is not a positive decimal, fails the evaluation.
  pairParts = lane: let
    # The script as its branches: [ before [ label ] branch [ label ] branch ... ], a label being a line `  mongodb)`.
    pieces = builtins.split "\n  ([a-z]+|\\*)\\)" (builtins.readFile ../../chronicle/scripts/test-transfer-pair.sh);
    at = pkgs.lib.lists.findFirstIndex (piece: piece == [ lane ]) null pieces;
    found = if at == null then [ ] else pkgs.lib.concatMap (line: let m = builtins.match " *pair_parts=([1-9][0-9]*)" line; in if m == null then [ ] else m)
      (pkgs.lib.splitString "\n" (builtins.elemAt pieces (at + 1)));
  in if builtins.length found == 1 then pkgs.lib.toInt (builtins.head found)
    else throw "the ${lane} branch of chronicle/scripts/test-transfer-pair.sh needs exactly one pair_parts=<positive decimal>, found ${toString (builtins.length found)}";
  # A pair lane, a part a check: its own source copy, PostgreSQL and target server, the classes serial inside. One command for the parts of a lane.
  pairLaneParts = { lane, source, binary }: builtins.listToAttrs (map (i: rec {
    name = "chronicle-postgres-${lane}-jvm-${toString i}";
    value = suite {
      inherit name source;
      nativeBuildInputs = [ pkgs.util-linux ];
      runner = "${trustedRoot} env ${binary} bash chronicle/scripts/test-postgres-${lane}.sh --part ${toString i}";
      reports = [ "chronicle/target/test-reports" ];
    };
  }) (pkgs.lib.range 0 (pairParts lane - 1)));
  pairLanes = {
    mongodb = { lane = "mongodb"; source = sources.chroniclePostgresMongodbJvmTests; binary = "MONGODB_BIN=${ownedMongod} CHRONICLE_POSIX_LIBRARY=${chronicleLibrary}"; };
    clickhouse = { lane = "clickhouse"; source = sources.chroniclePostgresClickhouseJvmTests; binary = "CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse CHRONICLE_POSIX_LIBRARY=${chronicleLibrary}"; };
  };
in {
  # Grouped runner: one forked JVM and one cluster per group, group count from NIX_BUILD_CORES.
  chronicle-backend-full = withChroniclePosix (suite {
    name = "chronicle-backend-full";
    source = sources.backendTests;
    nativeBuildInputs = [ ];
    runner = "bash chronicle/scripts/test-postgres.sh";
    reports = [ "chronicle/target/test-reports" ];
  });
  # Chronicle's storage on ClickHouse: the ClickHouse legs of the server's contract suites and what only that store has
  # (the configuration ClickHouseSuites of chronicleServer), against a ClickHouse server the runner owns, as
  # clickhouse-runtime-jvm owns one. The in-memory and PostgreSQL legs of the same suites are chronicle-backend-full.
  chronicle-clickhouse-jvm = withChroniclePosix (suite {
    name = "chronicle-clickhouse-jvm";
    source = sources.chronicleClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "${trustedRoot} env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash chronicle/scripts/test-clickhouse.sh";
    reports = [ "chronicle/target/test-reports" ];
  });
  # Chronicle's storage on MongoDB: the MongoDB legs of the server's contract suites and what only that store has
  # (the configuration MongoSuites of chronicleServer), against MongoDB servers the runner owns, as mongodb-runtime-jvm
  # owns one, each started through `ownedMongod`. The in-memory and PostgreSQL legs of the same suites are
  # chronicle-backend-full.
  chronicle-mongodb-jvm = withChroniclePosix (suite {
    name = "chronicle-mongodb-jvm";
    source = sources.chronicleMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "${trustedRoot} env MONGODB_BIN=${ownedMongod} bash chronicle/scripts/test-mongodb.sh";
    reports = [ "chronicle/target/test-reports" ];
  });
  # The pair lanes exercise the frozen PostgreSQL reader and the target importer in one run. The checks of both lanes, one attribute
  # set: the exported checks and both verify farms (flake.nix) take it whole.
  chronicle-pair-parts = pkgs.lib.concatMapAttrs (_: pairLaneParts) pairLanes;
  haystack-jvm = suite {
    name = "haystack-jvm";
    source = sources.haystackJvmTests;
    nativeBuildInputs = [ ];
    runner = "bash haystack/scripts/test-postgres-scala.sh";
    reports = [ "haystack/server/target/test-reports" ];
  };
  # Haystack's storage on ClickHouse: the ClickHouse legs of the server's contract suites and what only that store has
  # (the configuration ClickHouseSuites of haystackServer), against a ClickHouse server the runner owns, as
  # clickhouse-runtime-jvm owns one. The in-memory and PostgreSQL legs of the same suites are haystack-jvm.
  haystack-clickhouse-jvm = suite {
    name = "haystack-clickhouse-jvm";
    source = sources.haystackClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash haystack/scripts/test-clickhouse.sh";
    reports = [ "haystack/server/target/test-reports" ];
  };
  # The MongoDB contract legs and transfer from PostgreSQL; the runner owns both fixtures.
  haystack-mongodb-jvm = suite {
    name = "haystack-mongodb-jvm";
    source = sources.haystackMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "env MONGODB_BIN=${ownedMongod} bash haystack/scripts/test-mongodb.sh";
    reports = [ "haystack/server/target/test-reports" ];
  };
  # Haystack's migration from PostgreSQL to ClickHouse (the configuration BothStoresSuites of haystackServer): the
  # migration's contract on that pair of stores and `haystack-server migrate-store` as Main runs it, against a
  # PostgreSQL cluster and a ClickHouse server the runner owns in one run.
  haystack-both-stores-jvm = suite {
    name = "haystack-both-stores-jvm";
    source = sources.haystackBothStoresJvmTests;
    nativeBuildInputs = [ ];
    runner = "env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash haystack/scripts/test-both-stores.sh";
    reports = [ "haystack/server/target/test-reports" ];
  };
  # The provisioned lane: the storage engine and Haystack's storage as the restricted user of a database that the managed
  # ClickHouse provider made (nix/clickhouse), on a server started from the provider's written configuration by the
  # provider's own script (the fixture's manifest: provisioned-clickhouse-fixture.nix). This is the check in which a
  # privilege the provider does not grant shows as a refused statement.
  haystack-clickhouse-provisioned-jvm = suite {
    name = "haystack-clickhouse-provisioned-jvm";
    source = sources.haystackClickhouseProvisionedJvmTests;
    nativeBuildInputs = [ ];
    runner = "env PONYGIRLS_CLICKHOUSE_MANIFEST=${(import ./provisioned-clickhouse-fixture.nix { inherit pkgs; }).manifest} bash haystack/scripts/test-clickhouse-provisioned.sh";
    reports = [ "haystack/server/target/test-reports" ];
  };
  # The server suites on the owned fixture's database `blabber`, as its role without superuser rights.
  blabber-jvm = suite {
    name = "blabber-jvm";
    source = sources.blabberJvmTests;
    nativeBuildInputs = [ ];
    runner = "bash ${blabberRefusals} && ${withOwnedPostgres} bash blabber/scripts/test-postgres.sh";
    reports = [ "blabber/server/target/test-reports" ];
  };
  # Blabber's storage on ClickHouse: the ClickHouse legs of the server's contract suites and what only that store has
  # (the configuration ClickHouseSuites of blabberServer), against a ClickHouse server the runner owns, as
  # clickhouse-runtime-jvm owns one. The in-memory, batching and PostgreSQL legs of the same suites are blabber-jvm.
  blabber-clickhouse-jvm = suite {
    name = "blabber-clickhouse-jvm";
    source = sources.blabberClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "${withOwnedPostgres} env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash blabber/scripts/test-clickhouse.sh";
    reports = [ "blabber/server/target/test-reports" ];
  };
  # Blabber's MongoDB contract legs against a replica set owned by the runner.
  blabber-mongodb-jvm = suite {
    name = "blabber-mongodb-jvm";
    source = sources.blabberMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "${withOwnedPostgres} env MONGODB_BIN=${ownedMongod} bash blabber/scripts/test-mongodb.sh";
    reports = [ "blabber/server/target/test-reports" ];
  };
  # Manure's storage on ClickHouse: the ClickHouse legs of the backend's contract suites and what only that store has
  # (the configuration ClickHouseSuites of manureServer), against a ClickHouse server the runner owns, as
  # clickhouse-runtime-jvm owns one. The in-memory and PostgreSQL legs of the same suites are manure-backend.
  manure-clickhouse-jvm = suite {
    name = "manure-clickhouse-jvm";
    source = sources.manureClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "${withOwnedPostgres} env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse MANURE_POSIX_LIBRARY=${manurePosix.shared}/lib/libmanure_posix.so bash manure/scripts/test-clickhouse.sh";
    reports = [ "manure/backend/target/test-reports" ];
  };
  manure-mongodb-jvm = suite {
    name = "manure-mongodb-jvm";
    source = sources.manureMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "${withOwnedPostgres} env MONGODB_BIN=${ownedMongod} MANURE_POSIX_LIBRARY=${manurePosix.shared}/lib/libmanure_posix.so bash manure/scripts/test-mongodb.sh";
    reports = [ "manure/backend/target/test-reports" ];
  };
  shared-jvm = suite {
    name = "shared-jvm";
    source = sources.sharedJvmTests;
    nativeBuildInputs = [ ];
    runner = "bash ${./shared-jvm.sh}";
    reports = map (module: "shared/${module}/target/test-reports")
      [ "lossless-json" "service-runtime" "service-auth" "model-http" "retrieval-core" "retrieval-postgres" ];
  };
  # The MongoDB runtime's suites against a MongoDB server the runner owns: a process of nixpkgs' `mongodb-ce` on a
  # loopback port, one member of a replica set of its own, data in a private temporary directory. The server is
  # started through `ownedMongod`: the plain binary does not start in the build sandbox.
  mongodb-runtime-jvm = suite {
    name = "mongodb-runtime-jvm";
    source = sources.mongodbRuntimeJvmTests;
    nativeBuildInputs = [ ];
    runner = "env MONGODB_BIN=${ownedMongod} bash shared/mongodb-runtime/scripts/test-mongodb.sh";
    reports = [ "shared/mongodb-runtime/target/test-reports" ];
  };
  # The account contracts and PostgreSQL-to-MongoDB transfer against fixtures this lane owns.
  service-auth-mongodb-jvm = suite {
    name = "service-auth-mongodb-jvm";
    source = sources.serviceAuthMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "env MONGODB_BIN=${ownedMongod} bash shared/service-auth-mongodb/scripts/test-mongodb.sh";
    reports = [ "shared/service-auth-mongodb/target/test-reports" ];
  };
  # The retrieval index on the MongoDB runtime: the contract suites of the index on MongoDB and what only that store
  # has, against a MongoDB server the runner owns, started as mongodb-runtime-jvm starts its own.
  retrieval-mongodb-jvm = suite {
    name = "retrieval-mongodb-jvm";
    source = sources.retrievalMongodbJvmTests;
    nativeBuildInputs = [ ];
    runner = "env MONGODB_BIN=${ownedMongod} bash shared/retrieval-mongodb/scripts/test-mongodb.sh";
    reports = [ "shared/retrieval-mongodb/target/test-reports" ];
  };
  # The storage engine's suites against a ClickHouse server the runner owns: a process of nixpkgs' build on loopback
  # ports, data in a private temporary directory, killed with SIGKILL and started again by the fault cases.
  clickhouse-runtime-jvm = suite {
    name = "clickhouse-runtime-jvm";
    source = sources.clickhouseRuntimeJvmTests;
    nativeBuildInputs = [ ];
    runner = "env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash shared/clickhouse-runtime/scripts/test-clickhouse.sh";
    reports = [ "shared/clickhouse-runtime/target/test-reports" ];
  };
  # The account storage on ClickHouse: the account contracts of shared/service-auth and the adapter's own suites, against
  # a ClickHouse server the runner owns, as clickhouse-runtime-jvm owns one.
  service-auth-clickhouse-jvm = suite {
    name = "service-auth-clickhouse-jvm";
    source = sources.serviceAuthClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash shared/service-auth-clickhouse/scripts/test-clickhouse.sh";
    reports = [ "shared/service-auth-clickhouse/target/test-reports" ];
  };
  # The retrieval index on the engine: the contract suites of the index on ClickHouse and what only that store has,
  # against a server the runner owns as above.
  retrieval-clickhouse-jvm = suite {
    name = "retrieval-clickhouse-jvm";
    source = sources.retrievalClickhouseJvmTests;
    nativeBuildInputs = [ ];
    runner = "env CLICKHOUSE_BIN=${pkgs.clickhouse}/bin/clickhouse bash shared/retrieval-clickhouse/scripts/test-clickhouse.sh";
    reports = [ "shared/retrieval-clickhouse/target/test-reports" ];
  };
}
