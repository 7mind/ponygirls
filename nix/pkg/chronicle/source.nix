{ lib }:
let
  root = ../../..;
  chronicle = ../../../chronicle;
  excluded = [ "target" "node_modules" "dist" ".cache" ".local" ".bsp" ".metals" "test-results" "playwright-report" "artifacts" "__pycache__" ".worktrees" ];
  clean = path: type: lib.cleanSourceFilter path type && !(builtins.elem (baseNameOf path) excluded);
  sourceAt = base: name: entries: lib.cleanSourceWith {
    inherit name;
    src = base;
    filter = path: type:
      let
        relative = lib.removePrefix "${toString base}/" (toString path);
        selected = entry: relative == entry || lib.hasPrefix "${entry}/" relative
          || (type == "directory" && lib.hasPrefix "${relative}/" entry);
        metaBuildOutput = relative == "project/project" || lib.hasPrefix "project/project/" relative;
      in clean path type && !metaBuildOutput && (toString path == toString base || lib.any selected entries);
  };
  source = sourceAt chronicle;
  backendSource = sourceAt root;
  common = [ "build.sbt" "deps.lock.json" "project" "lockfile-config.json" "scripts/backend-sbt.sh" ];
  # Shared JVM inputs participate in consumer identities. Never include the full
  # repository: Manure/Haystack UIs, data and unrelated tooling are not inputs.
  shared = [ "shared/lossless-json/src/main" "shared/baboon-runtime/src/main"
    "shared/account-wire/generated/scala" "shared/models-wire/generated/scala"
    "shared/service-runtime/src/main" "shared/service-auth/src/main" "shared/model-http/src/main"
    "shared/retrieval-core/src/main" "shared/retrieval-postgres/src/main" "shared/clickhouse-runtime/src/main"
    "shared/service-auth-clickhouse/src/main" "shared/retrieval-clickhouse/src/main" "shared/mongodb-runtime/src/main"
    "shared/retrieval-mongodb/src/main" "shared/service-auth-mongodb/src/main" ];
  # The primitive POSIX JNI bridge, by what its consumers read: the two Java classes that sbt (posixJni) and javac
  # compile; its C and the header the library builds compile and compare with javac's; the build-only hosted feature
  # and the script that compiles and links it into a native image. Not in `shared`: only the builds that read one of
  # them select it.
  posixJniJava = [ "shared/posix-jni/src/main/java" ];
  posixJniC = [ "shared/posix-jni/src/main/c" ];
  posixJniImage = [ "shared/posix-jni/native-image" "scripts/posix-jni-image.sh" ];
  manure = [ "manure/server/src" ] ++ posixJniJava ++ posixJniImage;
  manureScripts = [ "scripts/manure-native-image.sh" "scripts/manure-probe-classpath.sh" ];
  # Manure and Blabber share the PBKDF2 transaction guard and the file/memory credential fixture (test->test).
  # Manure also supplies its own account plane with the test hasher; Blabber runs the snapshot contract.
  accountTestFixtures = testkit ++ [ "shared/service-auth/src/test/scala/ponygirls/auth/UnitsOpen.scala"
    "shared/service-auth/src/test/scala/ponygirls/auth/Pbkdf2Probe.scala"
    "shared/service-auth/src/test/scala/ponygirls/auth/http4s/AccountFrames.scala"
    "shared/service-auth/src/test/scala/ponygirls/auth/boundary/DigestReaderContract.scala" ];
  manureSharedTestFixtures = accountTestFixtures ++ [ "shared/service-auth/src/test/scala/ponygirls/auth/FastPasswordHasher.scala" ];
  blabberSharedTestFixtures = accountTestFixtures ++ [ "shared/service-auth/src/test/scala/ponygirls/auth/boundary/CredentialSnapshotContract.scala" ];
  # The account module's test sources, which Haystack's suites take whole (sbt test->test dependency): the guard of
  # the password derivations (no derivation while a unit of work of the account storage is open), the account
  # plane's contract, which they run on each of Haystack's stores, and the corpus of account rows that the suites of
  # the migration carry (AccountTransferSupport).
  testkit = [ "shared/service-testkit/src/main" ];
  serviceAuthTests = testkit ++ [ "shared/service-auth/src/test" ];
  # Web assets the JVM HTTP suites serve from MANURE_SOURCE_ROOT.
  manureServedAssets = [ "manure/web/dashboard/index.html" "manure/web/dashboard/favicon.svg" "manure/web/dashboard/current"
    "manure/web/unlock" "manure/web/viewer/index.html" "manure/web/viewer/styles.css" ];
  # The bridge's two Java classes are Chronicle's runtime (chronicleServer depends on posixJni); its feature is the image's.
  runtime = common ++ shared ++ [ "chronicle/generated/scala" "chronicle/server/src/main" "chronicle/migrations" ] ++ posixJniJava;
  webEntries = [ "package.json" "web" "generated/typescript" "tests/archive-expression-cases.json" "tests/recorded-yolo-profile-cases.json" "tests/archive-search-word-place.json" "tests/archive-row-tags.json" "tests/archive-one-item-terms.json" ];
  # The scripts the fast gate and chronicle-backend-full run; not the inner-loop dispatcher chronicle/scripts/test.sh.
  tests = testkit ++ [ "chronicle/server/src/test" "chronicle/tests" "chronicle/models" "chronicle/config.example.json"
    "shared/retrieval-postgres/src/test/scala/ponygirls/retrieval/postgres/ManifestAnnFixture.scala"
    "chronicle/scripts/test-postgres.sh" "chronicle/scripts/test-fast.sh" "chronicle/scripts/fast-suites.txt" "chronicle/scripts/sbt.sh"
    # LegacyFreeCheckTest runs the retained post-deployment check, EpochDownScriptTest the S1 down-script, UploadBoundaryTest the S2 one,
    # StagedGenerationTest the streamed publication's, WindowReuseTest the window reuse's, GenerationLineageTest the lineage's,
    # TransientPublicationTest the transient failures', AnnotationContinuationTest the continuations' and their counts,
    # ClaimOrderMigrationTest the claim order's, StartTimeDomainCheckTest the count of stored start times outside the
    # domain of search's time rule, SharedCredentialsCheckTest the count of what the credential store's move will find,
    # SearchWordsMigrationTest the build of the word lists and its way back, EmbeddingPartRetirementTest the count of the
    # embedding parts by what becomes of each, ClearUnservedVectorsTest the clearing of the vectors of the pieces that
    # search no longer serves, EmbeddingProfileIdsTest the operator's script of the profile ids of model identity v1
    # and v2 (python3 is an input of both checks).
    "chronicle/scripts/check-legacy-free.sql" "chronicle/scripts/down-024-epoch-layout.sql" "chronicle/scripts/down-025-uploads.sql"
    "chronicle/scripts/down-026-staged-generations.sql" "chronicle/scripts/down-027-window-reuse.sql" "chronicle/scripts/down-028-generation-lineage.sql"
    "chronicle/scripts/down-029-transient-failures.sql" "chronicle/scripts/down-031-annotation-partials.sql" "chronicle/scripts/down-033-claim-order.sql"
    "chronicle/scripts/annotation-counts.sql" "chronicle/scripts/check-start-time-domain.sql"
    "chronicle/scripts/check-shared-credentials.sql" "chronicle/scripts/down-034-shared-sessions.sql"
    "chronicle/scripts/down-035-shared-tokens.sql" "chronicle/scripts/build-036-search-words.sql"
    "chronicle/scripts/down-036-search-words.sql"
    "chronicle/scripts/embedding-part-counts.sql" "chronicle/scripts/clear-unserved-vectors.sql"
    "chronicle/scripts/embedding-profile-ids.py" ];
  sharedModuleTests = testkit ++ [ "shared/lossless-json/src/test"
    "shared/service-runtime/src/test" "shared/service-auth/src/test" "shared/model-http/src/test"
    "shared/retrieval-core/src/test" "shared/retrieval-postgres/src/test" ];
  # The engine's suites need a ClickHouse server: they run in a check of their own, not in shared-jvm.
  clickhouseRuntimeTests = [ "shared/clickhouse-runtime/src/test" ];
  # The account storage on ClickHouse: its suites run in a check of their own, on a ClickHouse server.
  serviceAuthClickhouseTests = testkit ++ [ "shared/service-auth-clickhouse/src/test" ];
  # The retrieval index on ClickHouse: its suites run in a check of their own, on an owned ClickHouse server.
  retrievalClickhouseTests = testkit ++ [ "shared/retrieval-clickhouse/src/test" ];
  # The MongoDB runtime's suites need a MongoDB server: they run in a check of their own, not in shared-jvm.
  mongodbRuntimeTests = [ "shared/mongodb-runtime/src/test" ];
  # The retrieval index on MongoDB: its suites run in a check of their own, on an owned MongoDB server.
  retrievalMongodbTests = testkit ++ [ "shared/retrieval-mongodb/src/test" ];
  serviceAuthMongodbTests = testkit ++ [ "shared/service-auth-mongodb/src/test" ];
  sharedTests = [ "shared/baboon-runtime/src/test" ] ++ sharedModuleTests ++ clickhouseRuntimeTests ++ serviceAuthClickhouseTests
    ++ retrievalClickhouseTests ++ mongodbRuntimeTests ++ retrievalMongodbTests ++ serviceAuthMongodbTests;
  ontologyRuntime = [ "ontology/generated/scala" "ontology/generated/wire"
    "ontology/server/src/main" "ontology/migrations" ];
  ontologyTests = [ "ontology/server/src/test" "ontology/models" "ontology/scripts"
    "ontology/generated/typescript" "ontology/generated/schema-input"
    "ontology/web/package.json" "ontology/web/package-lock.json" "ontology/web/tsconfig.json" "ontology/web/tsconfig.fixtures.json"
    "ontology/web/src" "ontology/web/tests" "ontology/web/tests-browser"
    "ontology/worker/src" "ontology/worker/scripts" "ontology/worker/tests"
    "ontology/worker/package.json" "ontology/worker/package-lock.json" "ontology/worker/tsconfig.json" ];
in {
  # JVM derivations consume the active repository-root build. Non-JVM sources
  # deliberately retain their existing Chronicle-relative layouts and identities.
  server = backendSource "chronicle-server-source" (runtime ++ posixJniImage);
  ontologyServer = backendSource "ontology-server-source" (common ++ shared ++ ontologyRuntime);
  ontologyTests = backendSource "ontology-tests-source" (common ++ shared ++ sharedTests ++ ontologyRuntime ++ ontologyTests);
  ontologyWorker = sourceAt (root + "/ontology") "ontology-worker-source" [
    "worker" "generated/typescript" "web/src/json.ts" "web/src/wire-validation.ts" "web/src/wire-plan.ts"
  ];
  ontologyWeb = sourceAt (root + "/ontology") "ontology-web-source" [
    "web" "generated/typescript" "generated/schema-input" "generated/wire" "models" "scripts"
  ];
  ritesServer = backendSource "rites-native-source" (common ++ shared ++ [ "rites/generated/scala" "rites/models" "rites/server/src/main" "rites/migrations" ]);
  ritesTests = backendSource "rites-tests-source" (common ++ shared ++ [ "rites/generated/scala" "rites/server/src" "rites/migrations" "rites/models" "rites/tests" "rites/scripts" "rites/config.example.json" ]);
  haystackServer = backendSource "haystack-native-source" (common ++ shared ++ [ "haystack/generated/scala" "haystack/models" "haystack/server/src/main" "haystack/migrations" ]);
  manureServer = backendSource "manure-native-source" (common ++ shared ++ [ "manure/generated/scala" "manure/models" "manure/migration/schema.sql" "manure/backend/src/main" "manure/migrations" "manure/server/src/main" ] ++ posixJniJava ++ posixJniImage);
  haystackTests = backendSource "haystack-native-tests-source" (common ++ shared ++ [ "haystack/generated/scala" "haystack/migrations" "haystack/tests" "haystack/server/tests-current" "shared/account-web/account-ueba.js"
    "haystack/scripts/test-current.sh" "haystack/scripts/test-migrate-store-native.sh" "haystack/scripts/register-generated.mjs" "scripts/junit-gate.py"
    "haystack/docs/scala-config.example.json" "haystack/generated/typescript" "haystack/package.json" "haystack/package-lock.json" "haystack/web/package.json" "haystack/server/package.json" ]);
  # The server's test sources hold the ClickHouse and MongoDB legs too; their owned-server fixtures (sbt test->test)
  # compile here. The legs run in haystack-clickhouse-jvm and haystack-mongodb-jvm.
  haystackJvmTests = backendSource "haystack-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ serviceAuthTests ++ [ "haystack/generated/scala"
    "haystack/models" "haystack/server/src" "haystack/migrations" "haystack/scripts/test-postgres-scala.sh" "scripts/junit-gate.py"
    # LegacyFreeCheckTest runs the retained post-deployment check.
    "haystack/scripts/check-legacy-free.sql" ]);
  # The suites of Haystack's ClickHouse storage: the same test sources, their runner and the fixture it starts.
  haystackClickhouseJvmTests = backendSource "haystack-clickhouse-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ serviceAuthTests ++ [
    "haystack/generated/scala" "haystack/models" "haystack/server/src" "haystack/migrations"
    "haystack/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The migration from PostgreSQL to ClickHouse: the same test sources, its runner and the ClickHouse fixture it starts.
  haystackBothStoresJvmTests = backendSource "haystack-both-stores-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ serviceAuthTests ++ [
    "haystack/generated/scala" "haystack/models" "haystack/server/src" "haystack/migrations"
    "haystack/scripts/test-both-stores.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The provisioned lane: the same test sources, its runner, the fixture and the provider's script that the fixture runs.
  haystackClickhouseProvisionedJvmTests = backendSource "haystack-clickhouse-provisioned-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ serviceAuthTests ++ [
    "haystack/generated/scala" "haystack/models" "haystack/server/src" "haystack/migrations"
    "haystack/scripts/test-clickhouse-provisioned.sh" "nix/tests/with-provisioned-clickhouse.py" "nix/clickhouse/provider.py" "scripts/junit-gate.py" ]);
  haystackMongodbJvmTests = backendSource "haystack-mongodb-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ serviceAuthTests ++ [
    "haystack/generated/scala" "haystack/models" "haystack/server/src" "haystack/migrations"
    "haystack/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  haystackBrowserTests = backendSource "haystack-browser-tests-source" (common ++ shared ++ [ "haystack" "shared/account-web" "shared/models-web" "shared/ui-web" ]);
  manureTargetTests = backendSource "manure-target-tests-source" (common ++ shared ++ [
    "manure/tests" "manure/manure" "manure/web" "manure/models" "manure/generated/typescript"
    # The runner, and the launcher and tool pins that test_current_target_harness.py reads.
    "manure/scripts/target-suite.py" "manure/scripts/run-owned-target.sh" "manure/scripts/acceptance-tools-x86_64-linux.json"
    "manure/pyproject.toml" "shared/account-web" "shared/models-web" "shared/ui-web" ]);
  # ConfigSuite reads the example configuration; the runner takes its database from the owned fixture only. The server's
  # test sources hold the ClickHouse legs of its suites too, which name the engine's owned-server fixtures (sbt
  # test->test): they compile here and run in blabber-clickhouse-jvm.
  blabberJvmTests = backendSource "blabber-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ blabberSharedTestFixtures ++ [ "blabber/generated/scala"
    "blabber/server/src" "blabber/migrations" "blabber/docs/config.example.json" "blabber/scripts/test-postgres.sh"
    "scripts/junit-gate.py" ]);
  # The suites of Blabber's ClickHouse storage: the same test sources, their runner and the fixture it starts.
  blabberClickhouseJvmTests = backendSource "blabber-clickhouse-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ blabberSharedTestFixtures ++ [
    "blabber/generated/scala" "blabber/server/src" "blabber/migrations" "blabber/docs/config.example.json"
    "blabber/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  blabberMongodbJvmTests = backendSource "blabber-mongodb-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ blabberSharedTestFixtures ++ [
    "blabber/generated/scala" "blabber/server/src" "blabber/migrations" "blabber/docs/config.example.json"
    "blabber/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  # The native executable: the server's main sources, its generated contract code and the migrations it embeds.
  blabberServer = backendSource "blabber-native-source" (common ++ shared ++ [ "blabber/generated/scala" "blabber/server/src/main" "blabber/migrations" ]);
  # The native check's runner and its HTTP driver; the executable comes from the package.
  blabberNativeTests = backendSource "blabber-native-tests-source" [ "blabber/server/tests-native" "blabber/scripts/test-native.sh" "scripts/junit-gate.py"
    "shared/account-web/account-ueba.js" "shared/models-web/models-ueba.js" ];
  # The backend compiles all the contract legs; the ClickHouse and MongoDB fixtures come from test->test dependencies.
  manureJvmTests = backendSource "manure-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ manureSharedTestFixtures ++ manureServedAssets ++ [
    "manure/generated/scala" "manure/backend/src" "manure/server/src" "manure/migration/schema.sql" "manure/models/fixtures"
    # LegacyFreeCheckSuite runs the retained post-deployment check.
    "manure/scripts/check-legacy-free.sql" ] ++ posixJniJava);
  # The suites of Manure's ClickHouse storage: the same test sources, their runner and the fixture it starts. The
  # served assets are named by the fixture's configuration, as in manureJvmTests.
  manureClickhouseJvmTests = backendSource "manure-clickhouse-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ manureSharedTestFixtures ++ manureServedAssets ++ [
    "manure/generated/scala" "manure/backend/src" "manure/server/src"
    "manure/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ] ++ posixJniJava);
  manureMongodbJvmTests = backendSource "manure-mongodb-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ manureSharedTestFixtures ++ manureServedAssets ++ [
    "manure/generated/scala" "manure/backend/src" "manure/server/src"
    "manure/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ] ++ posixJniJava);
  manureTests = backendSource "manure-native-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ manureSharedTestFixtures ++ [ "manure/generated/scala" "manure/backend/src" "manure/migrations" "manure/server/src" "manure/tests" ] ++ posixJniJava);
  # The server's test sources hold the ClickHouse and the MongoDB legs of its suites too, which name the owned-server
  # fixtures of the engine and of the MongoDB runtime (sbt test->test): they compile here and run in
  # chronicle-clickhouse-jvm and chronicle-mongodb-jvm.
  backendTests = backendSource "chronicle-backend-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests);
  # The suites of Chronicle's ClickHouse storage: the same test sources, their runner and the fixture it starts.
  chronicleClickhouseJvmTests = backendSource "chronicle-clickhouse-jvm-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ [
    "chronicle/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The suites of Chronicle's MongoDB storage: the same test sources, their runner and the fixture it starts.
  chronicleMongodbJvmTests = backendSource "chronicle-mongodb-jvm-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ [
    "chronicle/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  chroniclePostgresMongodbJvmTests = backendSource "chronicle-postgres-mongodb-jvm-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ [
    "chronicle/scripts/test-postgres-mongodb.sh" "chronicle/scripts/test-transfer-pair.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  chroniclePostgresClickhouseJvmTests = backendSource "chronicle-postgres-clickhouse-jvm-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ [
    "chronicle/scripts/test-postgres-clickhouse.sh" "chronicle/scripts/test-transfer-pair.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The native acceptance of the packaged executable (nix/tests/chronicle-posix-native.nix): the same test sources, its runner,
  # and the fixtures and transfer runners it calls.
  chroniclePosixNativeTests = backendSource "chronicle-posix-native-tests-source" (runtime ++ tests ++ clickhouseRuntimeTests ++ mongodbRuntimeTests ++ [
    "chronicle/scripts/test-posix-native.sh" "chronicle/scripts/test-postgres-mongodb.sh" "chronicle/scripts/test-postgres-clickhouse.sh"
    "chronicle/scripts/test-transfer-pair.sh" "nix/tests/with-owned-mongodb.py" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  sharedJvmTests = backendSource "shared-jvm-tests-source" (common ++ shared ++ sharedModuleTests ++ [ "scripts/junit-gate.py" ]);
  # The runner and the fixture it starts: a MongoDB server the run owns.
  mongodbRuntimeJvmTests = backendSource "mongodb-runtime-jvm-tests-source" (common ++ shared ++ mongodbRuntimeTests ++ [
    "shared/mongodb-runtime/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  # The runner and the fixture it starts: a ClickHouse server the run owns.
  clickhouseRuntimeJvmTests = backendSource "clickhouse-runtime-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests ++ [
    "shared/clickhouse-runtime/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "nix/tests/with-owned-clickhouse-test.py"
    "scripts/junit-gate.py" ]);
  # Its suites are the account contracts of shared/service-auth (sbt test->test) with the engine's fixtures (test->test).
  serviceAuthClickhouseJvmTests = backendSource "service-auth-clickhouse-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests
    ++ serviceAuthClickhouseTests ++ [ "shared/service-auth/src/test"
    "shared/service-auth-clickhouse/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The contract suites of the retrieval index are test sources of model-http, the owned-server fixtures of the engine.
  retrievalClickhouseJvmTests = backendSource "retrieval-clickhouse-jvm-tests-source" (common ++ shared ++ clickhouseRuntimeTests
    ++ [ "shared/model-http/src/test" ] ++ retrievalClickhouseTests ++ [
    "shared/retrieval-clickhouse/scripts/test-clickhouse.sh" "nix/tests/with-owned-clickhouse.py" "scripts/junit-gate.py" ]);
  # The account contracts on an owned MongoDB server, with an owned PostgreSQL source for the transfer leg.
  serviceAuthMongodbJvmTests = backendSource "service-auth-mongodb-jvm-tests-source" (common ++ shared ++ mongodbRuntimeTests
    ++ serviceAuthMongodbTests ++ serviceAuthTests ++ [
    "shared/service-auth-mongodb/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  # The contract suites of the retrieval index are test sources of model-http, the owned-server fixtures of the MongoDB
  # runtime; the runner and the fixture it starts.
  retrievalMongodbJvmTests = backendSource "retrieval-mongodb-jvm-tests-source" (common ++ shared ++ mongodbRuntimeTests
    ++ [ "shared/model-http/src/test" ] ++ retrievalMongodbTests ++ [
    "shared/retrieval-mongodb/scripts/test-mongodb.sh" "nix/tests/with-owned-mongodb.py" "scripts/junit-gate.py" ]);
  # The account browser test loads playwright-core from the Chronicle dashboard's locked dependencies.
  accountWebBrowserTests = backendSource "account-web-browser-tests-source" [ "shared/account-web" "shared/ui-web"
    "chronicle/web/package.json" "chronicle/web/package-lock.json" ];
  # The Models view's browser test serves the account module beside the view, as a dashboard does, and loads
  # playwright-core from the same locked dependencies. Its fake of the plane serves the plane's example answers: that
  # one file of shared/model-http, so that a change of the examples rebuilds this check and nothing else of the plane does.
  modelsWebBrowserTests = backendSource "models-web-browser-tests-source" [ "shared/models-web" "shared/account-web" "shared/ui-web"
    "shared/model-http/src/test/resources/models-answer-examples.json"
    "chronicle/web/package.json" "chronicle/web/package-lock.json" ];
  # The probe of Chronicle's POSIX provider (nix/tests/chronicle-posix-link.nix): it links as the image does and reads the
  # bridge's native methods; Chronicle's classes come from the assembly.
  chroniclePosixProbe = backendSource "chronicle-posix-probe-source" (posixJniJava ++ posixJniImage
    ++ [ "chronicle/server/native-image/ChroniclePosixProbe.java" ]);
  manurePosix = backendSource "manure-posix-source" (posixJniC ++ posixJniJava);
  manureDirectJni = backendSource "manure-direct-jni-source" (posixJniC ++ posixJniJava ++ [ "manure/server/native-tests/NativeSelfTest.java" ]);
  # The extension driver with what it is compiled against, compared with and linked by (nix/tests/posix-jni-extensions.nix).
  posixJniExtensions = backendSource "posix-jni-extensions-source" (posixJniC ++ posixJniJava ++ posixJniImage
    ++ [ "shared/posix-jni/native-tests/PosixExtensionsProbe.java" ]);
  manureAcceptance = backendSource "manure-posix-acceptance-source" (common ++ manure ++ manureScripts);
  developer = backendSource "ponygirls-dev-source" (runtime ++ posixJniJava ++ [
    "developer/tests/launcher.py" "scripts/ueba_fixture.py" "scripts/ueba_fixture.mjs" "shared/account-web/account-ueba.js"
    "chronicle/generated/typescript" "haystack/generated/typescript" "manure/generated/typescript" "blabber/generated/typescript"
    "developer/src" "haystack/generated/scala" "haystack/server/src/main" "haystack/migrations"
    "manure/generated/scala" "manure/backend/src/main" "manure/server/src/main" "manure/migrations" "manure/migration/schema.sql"
    "blabber/generated/scala" "blabber/server/src/main" "blabber/migrations"
  ]);
  backendDevelopment = backendSource "backend-development-source" (runtime ++ tests ++ sharedTests ++ ontologyRuntime ++ ontologyTests ++ [
    "developer/src"
    "haystack/generated/scala" "haystack/server/src" "haystack/migrations"
    "manure/generated/scala" "manure/backend/src" "manure/server/src" "manure/migrations"
    "manure/migration/schema.sql"
    "rites/generated/scala" "rites/server/src" "rites/migrations" "rites/models" "rites/config.example.json"
    "blabber/generated/scala" "blabber/server/src" "blabber/migrations"
  ] ++ posixJniJava);
  protocol = source "chronicle-protocol-source" [ "package.json" "generated/typescript" "models" "server/src/test/fixtures" "scripts/codec-fixtures.mjs" "web/package.json" "web/package-lock.json" ];
  # The dashboard typecheck covers the browser harness components (tsconfig
  # includes tests-browser/*.tsx); the browser scenarios are not package inputs.
  web = lib.cleanSourceWith {
    name = "chronicle-web-source";
    src = source "chronicle-web-source-entries" webEntries;
    filter = path: type:
      let relative = lib.removePrefix "${toString chronicle}/" (toString path);
      in type == "directory" || !(lib.hasPrefix "web/tests-browser/" relative) || lib.hasSuffix ".tsx" relative;
  };
  # theme-retry.mjs compares the dashboard CSP with the server's Http.scala.
  webBrowserTests = source "chronicle-web-browser-tests-source" (webEntries ++ [ "server/src/main/scala/chronicle/Http.scala" ]);
  # test_source_observations_v3.py reads Core.scala.
  eval = source "chronicle-eval-source" [ "eval/relevance" "generated/typescript" "server/src/main/scala/chronicle/Core.scala" ];
  collector = source "chronicle-collector-source" [ "package.json" "collector" "generated/typescript" "tests/message-chain-v1.json" ];
  documentation = source "chronicle-documentation-source" [ "README.md" "models" "migrations" ];
  development = lib.cleanSourceWith { name = "chronicle-development-source"; src = chronicle; filter = clean; };
}
