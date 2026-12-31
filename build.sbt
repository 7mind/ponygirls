scalaVersion := "3.9.0"
organization := "dev.chronicle"
version := "0.1.0"
lazy val contractCoassembly = taskKey[File]("Coassemble the service domains with exactly one canonical compiled runtime")
lazy val verifySingleBaboonRuntime = taskKey[Unit]("Prove every Baboon runtime class has exactly one compiled classpath owner")
lazy val verifyBaboonRuntime = taskKey[Unit]("Verify domain runtime sources against the one canonical runtime")
lazy val baboonRuntime = project.in(file("shared/baboon-runtime")).settings(
  scalaVersion := "2.13.18",
  scalacOptions += "-Xsource:3",
  libraryDependencies ++= Seq("io.circe" %% "circe-core" % "0.14.17", "io.circe" %% "circe-parser" % "0.14.17")
)
def contractSettings = Seq(
  scalaVersion := "2.13.18",
  scalacOptions += "-Xsource:3",
  Compile / unmanagedSourceDirectories := Seq(baseDirectory.value.getParentFile / "scala"),
  Compile / unmanagedSources ~= (_.filterNot(f => f.getName.startsWith("Baboon") && f.getParentFile.getName == "scala")),
  verifyBaboonRuntime := Def.uncached {
    val canonical = (file("shared/baboon-runtime/src/main/scala") * "Baboon*.scala").get().sortBy(_.getName)
    val generated = (baseDirectory.value.getParentFile / "scala" * "Baboon*.scala").get().sortBy(_.getName)
    require(canonical.nonEmpty, "missing canonical Baboon runtime")
    // --runtime without is supported by pinned 0.0.202. With-runtime domains must
    // prove complete byte identity, not silently select duplicate class definitions.
    if (generated.nonEmpty) {
      require(canonical.map(_.getName) == generated.map(_.getName), "Baboon runtime file set differs")
      canonical.zip(generated).foreach { case (a,b) =>
        require(java.util.Arrays.equals(IO.readBytes(a), IO.readBytes(b)), "Baboon runtime differs: " + b)
      }
    }
    require(((baseDirectory.value.getParentFile / "scala") ** "*.scala").get().exists(f => !f.getName.startsWith("Baboon")), "missing generated domain sources")
  },
  Compile / compile := Def.uncached { (Compile / compile).dependsOn(verifyBaboonRuntime).value }
)
lazy val serviceContracts = project.in(file("shared/wire")).dependsOn(baboonRuntime).settings(
  scalaVersion := "2.13.18",
  scalacOptions += "-Xsource:3",
  Compile / unmanagedSourceDirectories := {
    val shared = baseDirectory.value.getParentFile
    Seq("account-wire", "models-wire").map(shared / _ / "generated/scala")
  }
)
lazy val contracts = project.in(file("chronicle/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val haystackContracts = project.in(file("haystack/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val blabberContracts = project.in(file("blabber/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val manureContracts = project.in(file("manure/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val ritesContracts = project.in(file("rites/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val ontologyContracts = project.in(file("ontology/generated/.build")).dependsOn(baboonRuntime).settings(contractSettings)
lazy val validationInventory = taskKey[File]("Write the discovered, unfiltered release test inventory")
// Read only by rites/scripts/test-postgres.sh and ontology/scripts/test-postgres.sh.
lazy val validationInventorySettings = Seq(
  Test / validationInventory := Def.uncached {
    val names = (Test / definedTests).value.map(_.name).sorted
    require(names.nonEmpty && names.distinct.size == names.size, "empty or duplicate foundation test inventory")
    val output = baseDirectory.value / "target" / "validation-inventory.txt"
    IO.writeLines(output, names)
    output
  }
)
lazy val testChildClasspath = taskKey[String]("Export the physical classpath for isolated test children")
// Libraries use only artifacts already present in the common dependency lock.
lazy val scala3LibrarySettings = Seq(
  cleanFiles += baseDirectory.value / "target",
  Test / fork := true,
  Test / testReportsDirectory := baseDirectory.value / "target" / "test-reports",
  libraryDependencies += "org.scalameta" %% "munit" % "1.3.6" % Test
)
lazy val manureTestChildSettings = Seq(
  Test / testChildClasspath := Def.uncached {
    val converter = fileConverter.value
    val classpath = (Test / fullClasspath).value.map(entry => converter.toPath(entry.data).toString).mkString(java.io.File.pathSeparator)
    val exportStream = (Test / streams).value.text("export")
    try exportStream.println(classpath)
    finally exportStream.close()
    classpath
  },
  Test / javaOptions += "-Dmanure.test.childClasspath=" + (Test / testChildClasspath).value
)
lazy val losslessJson = project.in(file("shared/lossless-json")).settings(scala3LibrarySettings).settings(
  name := "lossless-json"
)
// Set by manure/scripts/test-backend.sh: MANURE_TEST_GROUP_JDBC lists one JDBC URL per group (one owned cluster each).
// Unset (plain sbt test/testOnly): sbt's single forked group against MANURE_TEST_JDBC_URL.
lazy val manureTestGrouping: Option[TestGrouping] = sys.env.get("MANURE_TEST_GROUP_JDBC").map { databases =>
  TestGrouping(databases.split(' ').toSeq, sys.env.get("MANURE_TEST_GROUP_SEED").fold(0L)(_.toLong))
}
// ClickHouse and MongoDB suites are separate lanes, not members of the PostgreSQL groups.
def manureTestGroupingSettings(isolated: Seq[IsolatedSuite], serial: Seq[IsolatedSuite]): Seq[Setting[?]] =
  manureTestGrouping.toSeq.flatMap(grouping => TestGroupSettings.of(Test, suite => !onClickHouse(suite) && !onMongo(suite), grouping.databases.map(database => Map("MANURE_TEST_JDBC_URL" -> database)), grouping.seed, "manure", isolated, serial))
// The primitive POSIX JNI bridge (the two Java classes; its C and the build-only native-image feature are Nix inputs).
lazy val posixJni = project.in(file("shared/posix-jni")).settings(name := "posix-jni")
lazy val manureStorage = project.in(file("manure/server")).dependsOn(posixJni).settings(scala3LibrarySettings ++ manureTestChildSettings).settings(
  name := "manure-storage"
).settings(manureTestGroupingSettings(Nil, Nil))
lazy val catsBoundary = Seq(
  ("org.typelevel" %% "cats-effect" % "3.7.1").cross(CrossVersion.for3Use2_13),
  "org.typelevel" % "scalac-compat-annotation_2.13" % "0.1.4"
)
lazy val serviceDependencies = catsBoundary ++ Seq(
  "io.7mind.izumi" %% "distage-core" % "1.2.25",
  "io.7mind.izumi" %% "distage-extension-plugins" % "1.2.25",
  "io.7mind.izumi" %% "distage-framework-api" % "1.2.25",
  "io.7mind.izumi" %% "logstage-core" % "1.2.25",
  "org.http4s" %% "http4s-ember-server" % "0.23.38" cross CrossVersion.for3Use2_13,
  "org.http4s" %% "http4s-ember-client" % "0.23.38" cross CrossVersion.for3Use2_13,
  "org.http4s" %% "http4s-dsl" % "0.23.38" cross CrossVersion.for3Use2_13,
  "io.circe" %% "circe-core" % "0.14.17" cross CrossVersion.for3Use2_13,
  "io.circe" %% "circe-parser" % "0.14.17" cross CrossVersion.for3Use2_13,
  "io.circe" %% "circe-generic" % "0.14.17" cross CrossVersion.for3Use2_13,
  "org.postgresql" % "postgresql" % "42.7.14",
  // The pool (restart-robustness spec §5). It logs through the SLF4J API it finds (1.x and 2.x alike, no provider: no
  // output); excluding its own 2.x API keeps each service's existing SLF4J version and its start notices unchanged.
  ("com.zaxxer" % "HikariCP" % "7.1.0").exclude("org.slf4j", "slf4j-api")
)
lazy val serviceSettings = scala3LibrarySettings ++ Seq(
  // Scala 3 services consume Baboon contracts and their Scala 2.13 runtime.
  allowMismatchScala := true,
  scalacOptions += "-Yretain-trees",
  Test / parallelExecution := false,
  libraryDependencies ++= serviceDependencies,
  assembly / assemblyMergeStrategy := {
    case PathList("META-INF", "services", _*) => MergeStrategy.concat
    case PathList("META-INF", "native-image", _*) => MergeStrategy.first
    case PathList("META-INF", _*) => MergeStrategy.discard
    case path if path.startsWith("baboon/runtime/") => MergeStrategy.deduplicate
    case _ => MergeStrategy.first
  }
)
lazy val baboonAssemblySettings = Seq(
  verifySingleBaboonRuntime := Def.uncached {
    val converter = fileConverter.value
    val entries = (Compile / fullClasspath).value.map(entry => converter.toPath(entry.data).toFile).flatMap { entry =>
      val names = if (entry.isDirectory) (entry ** "*.class").get().flatMap(_.relativeTo(entry).map(_.getPath.replace('\\', '/')))
      else if (entry.getName.endsWith(".jar")) {
        val zip = new java.util.zip.ZipFile(entry)
        try {
          import scala.jdk.CollectionConverters.*
          zip.entries().asScala.map(_.getName).toVector
        } finally zip.close()
      } else Seq.empty
      names.filter(n => n.startsWith("baboon/runtime/") && n.endsWith(".class")).map(_ -> entry)
    }
    require(entries.nonEmpty, "no compiled Baboon runtime found")
    val owners = entries.groupBy(_._1)
    owners.foreach { case (name, found) => require(found.size == 1, "duplicate compiled Baboon runtime class: " + name + " in " + found.map(_._2).mkString(",")) }
    require(entries.map(_._2).distinct.size == 1, "Baboon runtime must come from exactly one compiled module")
    streams.value.log.info("Verified " + owners.size + " Baboon runtime classes from one owner: " + entries.head._2)
  },
  assembly := Def.uncached {
    val built = assembly.dependsOn(verifySingleBaboonRuntime).value
    val source = fileConverter.value.toPath(built).toFile
    val output = baseDirectory.value / "target" / (assembly / assemblyJarName).value
    IO.createDirectory(output.getParentFile)
    if (source != output) IO.copyFile(source, output)
    streams.value.log.info("Published assembly: " + output)
    built
  }
)
// Baboon's generated domains own the Scala 2.13 Circe/Cats graph. Do not mix in their Scala 3 artifacts.
lazy val backendZio = "dev.zio" %% "zio" % "2.1.28"
lazy val bioTestkit = ("io.7mind.izumi" %% "distage-testkit-scalatest" % "1.2.25").exclude("io.circe" %% "circe-core")
lazy val productionRun = Seq(
  Compile / run / fork := true,
  Compile / run / javaOptions += "--sun-misc-unsafe-memory-access=allow"
)
// Test-only, including through test->test dependencies.
lazy val serviceTestkit = project.in(file("shared/service-testkit")).settings(
  name := "service-testkit",
  scalacOptions += "-Yretain-trees",
  libraryDependencies ++= catsBoundary ++ Seq(bioTestkit, backendZio)
)
def isolateTestkit(extra: Configuration*): Seq[Setting[?]] = (Test +: extra).flatMap { lane => Seq(
  lane / testGrouping ~= TestGroups.isolateTestkit,
  lane / executeTests ~= TestGroups.requireComplete
)}
lazy val serviceRuntime = project.in(file("shared/service-runtime")).dependsOn(baboonRuntime, serviceTestkit % "test->compile").settings(serviceSettings).settings(
  name := "service-runtime",
  libraryDependencies ++= Seq(("io.7mind.izumi" %% "distage-framework" % "1.2.25").exclude("io.circe" %% "circe-core"), backendZio)
).settings(isolateTestkit())
lazy val serviceAuth = project.in(file("shared/service-auth")).dependsOn(serviceContracts, serviceRuntime, losslessJson, serviceTestkit % "test->compile").settings(serviceSettings).settings(name := "service-auth").settings(isolateTestkit())
// Its test sources hold the contract suites of the retrieval index (ponygirls.retrieval.contract), which name the account
// library's indexing policy: the modules that run them on a store take them by a test-to-test dependency.
lazy val modelHttp = project.in(file("shared/model-http")).dependsOn(serviceContracts, serviceRuntime, retrievalCore, serviceAuth % "test->compile", serviceTestkit % "test->compile").settings(serviceSettings).settings(name := "model-http").settings(isolateTestkit())
lazy val retrievalCore = project.in(file("shared/retrieval-core")).settings(scala3LibrarySettings).settings(name := "retrieval-core", libraryDependencies ++= Seq("io.circe" %% "circe-core" % "0.14.17" cross CrossVersion.for3Use2_13, "io.circe" %% "circe-parser" % "0.14.17" cross CrossVersion.for3Use2_13))
// The storage engine over ClickHouse's HTTP interface (the JDK's client: no library beyond the services').
lazy val clickhouseRuntime = project.in(file("shared/clickhouse-runtime")).dependsOn(serviceRuntime).settings(serviceSettings).settings(name := "clickhouse-runtime")
// Units of work on one MongoDB database (the official sync driver, the one library a store on MongoDB adds to the services'). Its suites need a
// MongoDB server the runner owns (shared/mongodb-runtime/scripts/test-mongodb.sh).
lazy val mongodbRuntime = project.in(file("shared/mongodb-runtime")).dependsOn(serviceRuntime).settings(serviceSettings).settings(name := "mongodb-runtime", libraryDependencies += "org.mongodb" % "mongodb-driver-sync" % "5.16.0")
// The account storage of shared/service-auth on the ClickHouse engine. Its suites are the account contracts of
// shared/service-auth (test->test) on an owned server, with the engine's fixtures (test->test).
lazy val serviceAuthClickhouse = project.in(file("shared/service-auth-clickhouse")).dependsOn(serviceAuth % "compile->compile;test->test", clickhouseRuntime % "compile->compile;test->test").settings(serviceSettings).settings(name := "service-auth-clickhouse").settings(isolateTestkit())
lazy val serviceAuthMongodb = project.in(file("shared/service-auth-mongodb")).dependsOn(serviceAuth % "compile->compile;test->test", mongodbRuntime % "compile->compile;test->test", retrievalMongodb).settings(serviceSettings).settings(name := "service-auth-mongodb").settings(isolateTestkit())
lazy val retrievalPostgres = project.in(file("shared/retrieval-postgres")).dependsOn(serviceRuntime, serviceAuth, retrievalCore, modelHttp % "compile->compile;test->test").settings(serviceSettings).settings(name := "retrieval-postgres").settings(isolateTestkit())
// The retrieval index on the ClickHouse engine. Its suites take the engine's owned-server fixtures and the contract suites by test-to-test dependencies,
// and the account adapter for one suite (ClickHouseAccountLayoutSuite: the index over that adapter's own preference rows); its main code depends on neither.
lazy val retrievalClickhouse = project.in(file("shared/retrieval-clickhouse")).dependsOn(serviceRuntime, retrievalCore, modelHttp % "compile->compile;test->test", clickhouseRuntime % "compile->compile;test->test", serviceAuth % "test->compile", serviceAuthClickhouse % "test->compile").settings(serviceSettings).settings(name := "retrieval-clickhouse").settings(isolateTestkit())
// The retrieval index on the MongoDB runtime. Its suites take the runtime's owned-server fixtures and the contract suites by test-to-test dependencies, and the
// account library for the indexing policy the contract's cases name; its main code names no account library. They need a MongoDB server the runner owns
// (shared/retrieval-mongodb/scripts/test-mongodb.sh).
lazy val retrievalMongodb = project.in(file("shared/retrieval-mongodb")).dependsOn(serviceRuntime, retrievalCore, modelHttp % "compile->compile;test->test", mongodbRuntime % "compile->compile;test->test", serviceAuth % "test->compile").settings(serviceSettings).settings(name := "retrieval-mongodb").settings(isolateTestkit())
  // Its integration suite needs the account adapter, whose Compile already depends on the index layout type.
  .settings(Test / unmanagedClasspath ++= (LocalProject("serviceAuthMongodb") / Compile / exportedProducts).value)
// Haystack's suites on its third store. The suites of the ClickHouse storage (haystack.storage.clickhouse) are the classes of the server's test sources whose
// names hold "ClickHouse": the ClickHouse legs of the contract suites, beside their Memory and Postgres legs, and what only that store has. They need a
// ClickHouse server the runner owns and run in this configuration (haystack/scripts/test-clickhouse.sh: haystackServer/ClickHouseSuites/testFull); every other
// suite runs in Test (haystack/scripts/test-postgres-scala.sh), which needs PostgreSQL only. Each suite is in exactly one configuration; all write their JUnit XML
// to haystack/server/target/test-reports, which each runner empties first.
lazy val ClickHouseSuites = config("clickHouseSuites").extend(Test)
// The provisioned lane: the suites whose names hold "Provisioned" run the engine and Haystack's storage as the restricted user of a database that the managed
// ClickHouse provider made (nix/clickhouse), on a server started from the provider's written configuration (haystack/scripts/test-clickhouse-provisioned.sh:
// haystackServer/ProvisionedSuites/testFull). They cannot create a database, so they are in neither of the two configurations above.
lazy val ProvisionedSuites = config("provisionedSuites").extend(Test)
def onProvisioned(suite: String): Boolean = suite.contains("Provisioned")
// The suites of the migration from PostgreSQL to ClickHouse: the classes whose names hold "BothStores" need an owned PostgreSQL cluster and an owned ClickHouse
// server in one run (haystack/scripts/test-both-stores.sh: haystackServer/BothStoresSuites/testFull), so they are in none of the configurations above.
lazy val BothStoresSuites = config("bothStoresSuites").extend(Test)
def onBothStores(suite: String): Boolean = suite.contains("BothStores")
def onClickHouse(suite: String): Boolean = suite.contains("ClickHouse") && !onProvisioned(suite) && !onBothStores(suite)
// The suites of a storage on MongoDB: the classes of a server's test sources whose names hold "Mongo", the MongoDB legs of the contract suites and what only
// that store has. They need a MongoDB server the runner owns and run in this configuration (chronicle/scripts/test-mongodb.sh:
// chronicleServer/MongoSuites/testFull); each suite is in exactly one configuration.
lazy val MongoSuites = config("mongoSuites").extend(Test)
def onMongo(suite: String): Boolean = suite.contains("Mongo")
// The ClickHouse storage composes the engine and the two shared adapters; its suites take the engine's owned-server fixtures by a test-to-test dependency, and
// from the account module's test sources the account plane's contract, which they run on each of Haystack's stores, the guard of the password derivations,
// and the corpus of account rows that the migration's suites carry (AccountTransferSupport).
lazy val haystackServer = project.in(file("haystack/server")).dependsOn(haystackContracts, serviceRuntime, serviceTestkit % "test->compile", serviceAuth % "compile->compile;test->test", losslessJson, modelHttp, retrievalCore, retrievalPostgres, clickhouseRuntime % "compile->compile;test->test", serviceAuthClickhouse, retrievalClickhouse, mongodbRuntime % "compile->compile;test->test", serviceAuthMongodb, retrievalMongodb).configs(ClickHouseSuites, ProvisionedSuites, BothStoresSuites, MongoSuites).settings(serviceSettings ++ baboonAssemblySettings ++ inConfig(ClickHouseSuites)(Defaults.testTasks) ++ inConfig(ProvisionedSuites)(Defaults.testTasks) ++ inConfig(BothStoresSuites)(Defaults.testTasks) ++ inConfig(MongoSuites)(Defaults.testTasks)).settings(
  Test / testOptions += Tests.Filter(suite => !onClickHouse(suite) && !onProvisioned(suite) && !onBothStores(suite) && !onMongo(suite)),
  ClickHouseSuites / testOptions := Seq(Tests.Filter(onClickHouse)),
  ProvisionedSuites / testOptions := Seq(Tests.Filter(onProvisioned)),
  BothStoresSuites / testOptions := Seq(Tests.Filter(onBothStores)),
  MongoSuites / testOptions := Seq(Tests.Filter(onMongo)),
  MongoSuites / parallelExecution := false,
  name := "haystack-server",
  Compile / unmanagedResourceDirectories += baseDirectory.value.getParentFile / "migrations",
  Compile / mainClass := Some("haystack.Main"),
  assembly / mainClass := Some("haystack.Main"),
  assembly / assemblyJarName := "haystack-server.jar"
).settings(productionRun).settings(isolateTestkit(ClickHouseSuites, ProvisionedSuites, BothStoresSuites, MongoSuites))
// Suites that run while no other test group runs: each of its 17 child JVMs had to finish within 2 s (now 30 s), which failed in
// 2 of 11 grouped runs (CPU contention from the other groups) and was marginal even serially (1.5 s observed).
lazy val manureSerialSuites = Seq(
  IsolatedSuite("manure.CheckConfigSuite", "17 child JVMs, each with a 30 s wait; about 20 s")
)
// Suites that get a group (and cluster) of their own: slow ones bound the grouped wall time.
lazy val manureIsolatedSuites = manureSerialSuites ++ Seq(
  IsolatedSuite("manure.HttpPostgresSuite", "43 cases, one PostgreSQL fixture each; 21 s"),
  IsolatedSuite("manure.RootAuthoritySuite", "TLS loopback authority fixture per case; 13 s"),
  IsolatedSuite("manure.PostgresCatalogueSuite", "33 cases, one PostgreSQL fixture each; 16 s"),
  IsolatedSuite("manure.RootMigrationPostgresSuite", "PostgreSQL and payload-root migration cases; 18 s")
)
// Manure's storage on ClickHouse (manure.storage.clickhouse) composes the engine and the two shared adapters, the accounts' and the retrieval index's; no
// configuration selects it. Its suites take the engine's owned-server fixtures by a test-to-test dependency. They are the classes of the backend's test sources
// whose names hold "ClickHouse": the ClickHouse legs of the contract suites, beside their in-memory and Postgres legs, and what only that store has. They need a
// ClickHouse server the runner owns and run in ClickHouseSuites (manure/scripts/test-clickhouse.sh: manureServer/ClickHouseSuites/testFull); every other suite
// runs in Test, as before (manure/scripts/test-backend.sh), in its groups. Each suite is in exactly one configuration; both write their JUnit XML to
// manure/backend/target/test-reports, which each runner moves aside first.
lazy val manureServer = project.in(file("manure/backend")).dependsOn(manureContracts, manureStorage, serviceRuntime, serviceTestkit % "test->compile", serviceAuth % "compile->compile;test->test", modelHttp, retrievalCore, retrievalPostgres, clickhouseRuntime % "compile->compile;test->test", serviceAuthClickhouse, retrievalClickhouse, mongodbRuntime % "compile->compile;test->test", serviceAuthMongodb, retrievalMongodb).configs(ClickHouseSuites, MongoSuites).settings(serviceSettings ++ baboonAssemblySettings ++ manureTestChildSettings ++ inConfig(ClickHouseSuites)(Defaults.testTasks) ++ inConfig(MongoSuites)(Defaults.testTasks)).settings(
  Test / testOptions += Tests.Filter(suite => !onClickHouse(suite) && !onMongo(suite)),
  ClickHouseSuites / testOptions := Seq(Tests.Filter(onClickHouse)),
  MongoSuites / testOptions := Seq(Tests.Filter(onMongo)),
  name := "manure-server",
  Compile / mainClass := Some("manure.Main"),
  assembly / mainClass := Some("manure.Main"),
  assembly / assemblyJarName := "manure-server.jar"
).settings(productionRun).settings(manureTestGroupingSettings(manureIsolatedSuites, manureSerialSuites)).settings(isolateTestkit(ClickHouseSuites, MongoSuites))
// The server's test sources hold the contract legs for both owned server fixtures (test->test).
// ClickHouseSuites and MongoSuites select their database legs; Test runs the other suites. Each lane owns its reports.
lazy val blabberServer = project.in(file("blabber/server")).dependsOn(blabberContracts, serviceRuntime, serviceTestkit % "test->compile", serviceAuth % "compile->compile;test->test", losslessJson, modelHttp, retrievalCore, retrievalPostgres, clickhouseRuntime % "compile->compile;test->test", serviceAuthClickhouse, retrievalClickhouse, mongodbRuntime % "compile->compile;test->test", serviceAuthMongodb, retrievalMongodb).configs(ClickHouseSuites, MongoSuites).settings(serviceSettings ++ baboonAssemblySettings ++ inConfig(ClickHouseSuites)(Defaults.testTasks) ++ inConfig(MongoSuites)(Defaults.testTasks)).settings(
  Test / testOptions += Tests.Filter(suite => !onClickHouse(suite) && !onMongo(suite)),
  ClickHouseSuites / testOptions := Seq(Tests.Filter(onClickHouse)),
  MongoSuites / testOptions := Seq(Tests.Filter(onMongo)),
  name := "blabber-server",
  Compile / unmanagedResourceDirectories += baseDirectory.value.getParentFile / "migrations",
  Compile / mainClass := Some("blabber.Main"),
  assembly / mainClass := Some("blabber.Main"),
  assembly / assemblyJarName := "blabber-server.jar"
).settings(productionRun).settings(isolateTestkit(ClickHouseSuites, MongoSuites))
lazy val ritesServer = project.in(file("rites/server")).dependsOn(ritesContracts, serviceRuntime).settings(serviceSettings ++ baboonAssemblySettings ++ validationInventorySettings).settings(
  name := "rites-server",
  Compile / unmanagedResourceDirectories += baseDirectory.value.getParentFile / "migrations",
  Compile / mainClass := Some("rites.Main"),
  assembly / mainClass := Some("rites.Main"),
  assembly / assemblyJarName := "rites-server.jar",
)
lazy val ontologyServer = project.in(file("ontology/server")).dependsOn(ontologyContracts, serviceRuntime, losslessJson, modelHttp, retrievalCore, retrievalPostgres).settings(serviceSettings ++ baboonAssemblySettings ++ validationInventorySettings).settings(
  name := "ontology-server",
  libraryDependencies ++= Seq(
    "org.eclipse.rdf4j" % "rdf4j-repository-sail" % "6.1.0",
    "org.eclipse.rdf4j" % "rdf4j-sail-memory" % "6.1.0",
    "org.eclipse.rdf4j" % "rdf4j-sail-nativerdf" % "6.1.0"
  ),
  // MapDB's version ranges require floating Maven metadata even with locked artifacts.
  dependencyOverrides ++= Seq(
    "org.eclipse.collections" % "eclipse-collections-api" % "10.4.0",
    "org.eclipse.collections" % "eclipse-collections" % "10.4.0",
    "org.eclipse.collections" % "eclipse-collections-forkjoin" % "10.4.0",
    "org.jetbrains.kotlin" % "kotlin-stdlib" % "1.9.25"
  ),
  Compile / unmanagedResourceDirectories ++= Seq(baseDirectory.value.getParentFile / "migrations", baseDirectory.value.getParentFile / "generated" / "wire"),
  Compile / mainClass := Some("ontology.Main"),
  assembly / mainClass := Some("ontology.Main"),
  assembly / assemblyJarName := "ontology-server.jar"
)
// The developer JVM consumes the four applications; none of their native assemblies depends on it.
lazy val developer = project.in(file("developer")).dependsOn(haystackServer, manureServer, blabberServer, chronicleServer).settings(serviceSettings ++ baboonAssemblySettings).settings(
  name := "ponygirls-dev",
  libraryDependencies += bioTestkit % Test,
  Compile / run / fork := true,
  Compile / mainClass := Some("ponygirls.dev.Launcher"),
  assembly / mainClass := Some("ponygirls.dev.Launcher"),
  assembly / assemblyJarName := "ponygirls-dev.jar",
  // Izumi scans every suite in a test jar before sbt has finished selecting suites. Each selected suite
  // owns one registry; the testkit suites also restrict discovery to their own class.
  Test / executeTests ~= TestGroups.requireComplete,
  Test / testGrouping := Def.uncached {
    val fork = (Test / forkOptions).value
    (Test / definedTests).value.map(t => Tests.Group(t.name, Seq(t), Tests.SubProcess(fork)))
  }
)
lazy val root = project.in(file(".")).aggregate(developer, serviceTestkit, serviceContracts, ontologyContracts, ontologyServer, baboonRuntime, contracts, chronicleServer, losslessJson, posixJni, manureStorage, serviceRuntime, serviceAuth, modelHttp, retrievalCore, retrievalPostgres, clickhouseRuntime, serviceAuthClickhouse, retrievalClickhouse, mongodbRuntime, retrievalMongodb, serviceAuthMongodb, haystackContracts, blabberContracts, manureContracts, ritesContracts, haystackServer, blabberServer, manureServer, ritesServer).settings(
  name := "backend-foundation",
  publish / skip := true,
  cleanFiles += baseDirectory.value / "target" / "contracts-coassembly.jar",
  contractCoassembly := Def.uncached {
    val compiled = Seq(
      (baboonRuntime / Compile / compile).value,
      (serviceContracts / Compile / compile).value,
      (contracts / Compile / compile).value,
      (haystackContracts / Compile / compile).value,
      (blabberContracts / Compile / compile).value,
      (manureContracts / Compile / compile).value,
      (ritesContracts / Compile / compile).value,
      (ontologyContracts / Compile / compile).value
    )
    val roots = Seq(
      (baboonRuntime / Compile / classDirectory).value,
      (serviceContracts / Compile / classDirectory).value,
      (contracts / Compile / classDirectory).value,
      (haystackContracts / Compile / classDirectory).value,
      (blabberContracts / Compile / classDirectory).value,
      (manureContracts / Compile / classDirectory).value,
      (ritesContracts / Compile / classDirectory).value,
      (ontologyContracts / Compile / classDirectory).value
    )
    val files = roots.flatMap(root => (root ** "*.class").get().map(f => f -> f.relativeTo(root).get.getPath.replace('\\', '/')))
    val owners = files.groupBy(_._2)
    owners.foreach { case (name, found) => require(found.size == 1, "duplicate coassembled class: " + name) }
    val runtime = files.filter(_._2.startsWith("baboon/runtime/"))
    require(runtime.nonEmpty && runtime.forall(_._1.toPath.startsWith(roots.head.toPath)), "noncanonical compiled runtime owner")
    Seq("chronicle/api/", "haystack/api/", "blabber/api/", "manure/api/", "rites/api/", "rites/worker/", "ontology/api/",
      "ponygirls/accounts/api/", "ponygirls/models/api/").foreach(prefix => require(files.exists(_._2.startsWith(prefix)), "missing compiled domain: " + prefix))
    val output = baseDirectory.value / "target" / "contracts-coassembly.jar"
    IO.zip(files.sortBy(_._2), output, Some(315532800000L))
    streams.value.log.info("Coassembled the service domains: " + files.size + " classes; " + runtime.size + " runtime classes from exactly one canonical owner")
    output
  }
)
// Suites that get a group (and database) of their own: slow ones bound the grouped wall time; order-dependent ones need a fresh database.
lazy val chronicleIsolatedSuites = Seq(
  IsolatedSuite("chronicle.IndexedSearchTest", "seeds and plans over an indexed corpus; 111-130 s"),
  IsolatedSuite("chronicle.ModelTransportTest", "real 65 s server delay before headers, beyond the Ember idle default"),
  IsolatedSuite("chronicle.ModelTransportBodyGapTest", "real 65 s gap inside the body, beyond the Ember idle default"),
  IsolatedSuite("chronicle.HttpTest", "real WebSocket hello/ping/pong intervals; 73 s"),
  IsolatedSuite("chronicle.ArchiveSearchTest", "real 30 s statement deadline and a 2 MiB literal; 67 s"),
  IsolatedSuite("chronicle.BrowserWebSocketTest", "real WebSocket liveness intervals; 45 s"),
  IsolatedSuite("chronicle.IndexedSearchSnapshotTest", "seeds a search corpus; 23 s"),
  IsolatedSuite("chronicle.PostgresContextWorkerRecoveryTest", "real 2 s worker back-off per failure case; 27 s"),
  IsolatedSuite("chronicle.PostgresPassageWorkerTest", "real 2 s worker back-off per failure case; 22 s"),
  IsolatedSuite("chronicle.ArchivePostgresTest", "not order-dependent since PostgresAdapter empties its store; alone for the wall time: shared, 7 round-robin groups put 276 s of suites into one (162 s with 6)")
)
lazy val PostgresMongoSuites = config("postgresMongoSuites").extend(Test)
lazy val PostgresClickHouseSuites = config("postgresClickHouseSuites").extend(Test)
def onChroniclePostgresMongo(suite: String): Boolean = suite.startsWith("chronicle.storage.mongodb.PostgresToMongo")
def onChroniclePostgresClickHouse(suite: String): Boolean = suite.startsWith("chronicle.storage.clickhouse.PostgresToClickHouse")
def onChroniclePair(suite: String): Boolean = onChroniclePostgresMongo(suite) || onChroniclePostgresClickHouse(suite)
def onChronicleTest(suite: String): Boolean = !onChroniclePair(suite) && !onClickHouse(suite) && !onMongo(suite)
def onChronicleClickHouse(suite: String): Boolean = !onChroniclePair(suite) && onClickHouse(suite)
def onChronicleMongo(suite: String): Boolean = !onChroniclePair(suite) && onMongo(suite)
def chroniclePairSettings(lane: Configuration, accepts: String => Boolean): Seq[Setting[?]] =
  inConfig(lane)(Defaults.testTasks) ++ Seq(
    lane / testOptions := Seq(Tests.Filter(accepts)),
    lane / fork := true,
    lane / parallelExecution := false,
    lane / testForkedParallel := false
  ) ++ chroniclePairPartSettings(lane, accepts)
// Set by chronicle/scripts/test-postgres.sh: CHRONICLE_TEST_GROUP_JDBC lists one JDBC URL per group.
// Unset (plain sbt test/testOnly): sbt's single forked group against CHRONICLE_TEST_JDBC.
lazy val chronicleTestGrouping: Option[TestGrouping] = sys.env.get("CHRONICLE_TEST_GROUP_JDBC").map { databases =>
  TestGrouping(databases.split(' ').toSeq, sys.env.get("CHRONICLE_TEST_GROUP_SEED").fold(0L)(_.toLong))
}
lazy val chronicleTestGroupingSettings: Seq[Setting[?]] = chronicleTestGrouping.toSeq.flatMap { grouping =>
  Seq(
    Test / testGrouping := Def.uncached {
      // The suites of ClickHouseSuites and of MongoSuites are no suites of Test (its filter): they take no place in a group either.
      val tests = (Test / definedTests).value.filter(test => onChronicleTest(test.name))
      val fork = (Test / forkOptions).value
      val log = streams.value.log
      TestGroups.assign(tests, chronicleIsolatedSuites, grouping.databases.size, grouping.seed).zipWithIndex.map { case (group, i) =>
        val name = "chronicle-g" + i
        log.info(name + ": " + group.map(_.name).mkString(" "))
        Tests.Group(name, group, Tests.SubProcess(fork.withEnvVars(fork.envVars.updated("CHRONICLE_TEST_JDBC", grouping.databases(i)))))
      }
    },
    // Groups run concurrently; suites inside one forked group stay serial (one suite at a time per database).
    Test / parallelExecution := true,
    Test / testForkedParallel := false,
    // sbt 2.0.12 defaultRestrictions with the forked-test-group limit (default 1) raised to the group count.
    Global / concurrentRestrictions := Seq(Tags.limitAll(EvaluateTask.SystemProcessors), Tags.limit(Tags.ForkedTestGroup, grouping.databases.size), Tags.exclusiveGroup(Tags.Clean), TestGroups.oneForkPerFixture)
  )
}
// Suites of ClickHouseSuites that run while no other group runs, before the other groups or after them as sbt orders its tasks: a case of theirs comes near
// its bound once the other groups take of the host beside it. The owner decides which suites: none is added without his word.
lazy val chronicleClickHouseSerialSuites = Seq(
  IsolatedSuite("chronicle.ClaimOrderLargeClickHouseTest", "measured with the suite beside the five other groups (slice H14-4: three lanes at a14946bf4, each passed): \"T5: a Running incremental job whose lease ended ...\" took 152, 146 and 184 s of its bound of 300 s, half of the bound or more in two of the three, against 89 to 139 s in the exclusive group (eleven runs). Those three lanes are judged against the bounds of this tree: \"T5 worker run\" took 148, 178 and 164 s in them, half or more of the 300 s it had when measured in two of the three and under half of the 600 s that this slice declares for it on this leg; the three other cases stayed under half of their bounds, which did not change. The suite took 858 to 936 s beside them and 607 to 786 s in this group, the lane 986 to 1,132 s without the group and 1,246 to 1,653 s with it (ten runs that passed). The race for which the group was made is gone: since the owner's decision Q387 the leases of \"T11 (25 Nov restart), flag off\" are that case's bound on this leg")
)
// Suites of ClickHouseSuites that get a group (and server) of their own: slow ones bound the grouped wall time. Beside the exclusive suite there is none: with
// six groups the five that run side by side share 2,379 s of suites (the longest group 751 s), and a group for one of the longest (PublicationClickHouseTest
// 297 s, ClaimOrderLargeContinuationClickHouseTest 243 s, ClickHousePublicationTest 241 s) would leave fewer for the rest; it pays from about ten groups on.
lazy val chronicleClickHouseIsolatedSuites = chronicleClickHouseSerialSuites
// Set by chronicle/scripts/test-transfer-pair.sh (--part): the classes of a pair lane (its configuration and predicate, chroniclePairSettings)
// in CHRONICLE_PAIR_PARTS parts by one TestGroups.assign (seed CHRONICLE_PAIR_SEED, no isolated suite); this run is part CHRONICLE_PAIR_PART, one forked group whose
// classes stay serial. The names of that group go to the file CHRONICLE_PAIR_ASSIGNMENT, which the runner holds against the fresh JUnit XML. Unset: the lane's one
// unpartitioned group.
lazy val chroniclePairPart: Option[(Int, Int, Long, File)] = sys.env.get("CHRONICLE_PAIR_PART").map { _ =>
  def number(name: String): String = sys.env.get(name).filter(_.matches("[0-9]{1,15}")).getOrElse(sys.error("a part run needs " + name + " in decimal digits"))
  val (part, parts) = (number("CHRONICLE_PAIR_PART").toInt, number("CHRONICLE_PAIR_PARTS").toInt)
  require(part < parts, "part " + part + " is not one of " + parts)
  (part, parts, number("CHRONICLE_PAIR_SEED").toLong, file(sys.env.getOrElse("CHRONICLE_PAIR_ASSIGNMENT", sys.error("a part run needs CHRONICLE_PAIR_ASSIGNMENT"))))
}
def chroniclePairPartSettings(lane: Configuration, accepts: String => Boolean): Seq[Setting[?]] = chroniclePairPart.toSeq.map { case (part, parts, seed, assignment) =>
  lane / testGrouping := Def.uncached {
    val tests = (lane / definedTests).value.filter(test => accepts(test.name))
    val fork = (lane / forkOptions).value
    val log = streams.value.log
    val groups = TestGroups.assign(tests, Nil, parts, seed)
    require(groups.size == parts, "the pair lane's " + tests.size + " classes fill " + groups.size + " of " + parts + " parts")
    groups.zipWithIndex.foreach { case (group, i) => log.info("chronicle-pair-part-" + i + ": " + group.map(_.name).mkString(" ")) }
    IO.writeLines(assignment, groups(part).map(_.name))
    Seq(Tests.Group("chronicle-pair-part-" + part, groups(part), Tests.SubProcess(fork)))
  }
}
// Set by chronicle/scripts/test-clickhouse.sh: CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS names a directory that holds one file a group, 0 to n-1: the
// variables of the group's owned ClickHouse server as its run of the fixture gave them, a line NAME=value each. Unset (plain sbt ClickHouseSuites/testFull or
// testOnly inside one run of the fixture): sbt's single forked group on the server of its environment.
lazy val chronicleClickHouseGroupServers: Option[Seq[Map[String, String]]] = sys.env.get("CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS").map { directory =>
  val servers = IO.listFiles(file(directory)).toSeq.sortBy(_.getName.toInt).map(group => IO.readLines(group).map(_.split("=", 2)).map(line => line(0) -> line(1)).toMap)
  // A group's JVM inherits sbt's environment, which names the server of group 0 (sbt is the command of that run of the fixture): a name that a group's file
  // lacked would be that server's in the group's JVM.
  val named = Set("CLICKHOUSE_TEST_URL", "CLICKHOUSE_TEST_USER", "CLICKHOUSE_TEST_CONTROL", "PONYGIRLS_OWNED_CLICKHOUSE_ROOT")
  require(servers.nonEmpty && servers.forall(server => named.subsetOf(server.keySet) && server.keySet == servers.head.keySet), "every test group needs the variables of an owned ClickHouse server, the same names in each")
  require(servers.map(_("CLICKHOUSE_TEST_URL")).distinct.size == servers.size, "test groups need distinct ClickHouse servers")
  servers
}
// The grouping of the PostgreSQL lanes (TestGroupSettings) on owned ClickHouse servers: groups run concurrently, suites inside one forked group stay serial
// (one suite at a time per server), and the group of a suite of chronicleClickHouseSerialSuites runs while no other group runs.
lazy val chronicleClickHouseGroupingSettings: Seq[Setting[?]] = chronicleClickHouseGroupServers.toSeq.flatMap { servers =>
  TestGroupSettings.of(ClickHouseSuites, onChronicleClickHouse, servers, sys.env.get("CHRONICLE_TEST_GROUP_SEED").fold(0L)(_.toLong), "chronicle-clickhouse", chronicleClickHouseIsolatedSuites, chronicleClickHouseSerialSuites)
}
// Set by chronicle/scripts/test-mongodb.sh: CHRONICLE_MONGODB_TEST_GROUP_SERVERS names a directory that holds one file a group, 0 to n-1: the variables of
// the group's owned MongoDB server as its run of the fixture gave them, a line NAME=value each. Unset (plain sbt MongoSuites/testFull or testOnly inside one
// run of the fixture): sbt's single forked group on the server of its environment.
lazy val chronicleMongoGroupServers: Option[Seq[Map[String, String]]] = sys.env.get("CHRONICLE_MONGODB_TEST_GROUP_SERVERS").map { directory =>
  val servers = IO.listFiles(file(directory)).toSeq.sortBy(_.getName.toInt).map(group => IO.readLines(group).map(_.split("=", 2)).map(line => line(0) -> line(1)).toMap)
  // A group's JVM inherits sbt's environment, which names the server of group 0: a name that a group's file lacked would be that server's in the group's JVM.
  val named = Set("MONGODB_TEST_URL", "PONYGIRLS_OWNED_MONGODB_ROOT")
  require(servers.nonEmpty && servers.forall(server => named.subsetOf(server.keySet) && server.keySet == servers.head.keySet), "every test group needs the variables of an owned MongoDB server, the same names in each")
  require(servers.map(_("MONGODB_TEST_URL")).distinct.size == servers.size, "test groups need distinct MongoDB servers")
  servers
}
// The grouping of the PostgreSQL lanes (TestGroupSettings) on owned MongoDB servers: groups run concurrently, suites inside one forked group stay serial
// (one suite at a time per server).
lazy val chronicleMongoGroupingSettings: Seq[Setting[?]] = chronicleMongoGroupServers.toSeq.flatMap { servers =>
  TestGroupSettings.of(MongoSuites, onChronicleMongo, servers, sys.env.get("CHRONICLE_TEST_GROUP_SEED").fold(0L)(_.toLong), "chronicle-mongodb", Nil, Nil)
}
// Chronicle's storage on MongoDB (chronicle.storage.mongodb) is built on shared/mongodb-runtime; its suites take that module's owned-server fixtures by a
// test-to-test dependency. They are the classes of the server's test sources whose names hold "Mongo" (MongoSuites, chronicle/scripts/test-mongodb.sh).
// Chronicle's storage on ClickHouse (chronicle.storage.clickhouse) is built on the engine; its suites take the engine's owned-server fixtures by a
// test-to-test dependency. They are the classes of the server's test sources whose names hold "ClickHouse": the ClickHouse legs of the contract suites, beside
// their Dummy and Postgres legs, and what only that store has. They need a ClickHouse server the runner owns and run in ClickHouseSuites
// (chronicle/scripts/test-clickhouse.sh: chronicleServer/ClickHouseSuites/testFull), in groups as the suites of Test do on PostgreSQL: one forked JVM and one
// owned server a group, the groups side by side (chronicleClickHouseGroupingSettings). Every other suite runs in Test, as before (test-postgres.sh, test-fast.sh).
lazy val chronicleServer = project.in(file("chronicle")).dependsOn(contracts, serviceRuntime, serviceTestkit % "test->compile", serviceAuth, modelHttp, retrievalCore, retrievalPostgres, retrievalClickhouse, clickhouseRuntime % "compile->compile;test->test", mongodbRuntime % "compile->compile;test->test", serviceAuthMongodb, serviceAuthClickhouse, posixJni).configs(ClickHouseSuites, MongoSuites, PostgresMongoSuites, PostgresClickHouseSuites).settings(serviceSettings ++ baboonAssemblySettings ++ inConfig(ClickHouseSuites)(Defaults.testTasks) ++ inConfig(MongoSuites)(Defaults.testTasks)
  ++ chroniclePairSettings(PostgresMongoSuites, onChroniclePostgresMongo)
  ++ chroniclePairSettings(PostgresClickHouseSuites, onChroniclePostgresClickHouse)).settings(
  Test / unmanagedSources += (LocalRootProject / baseDirectory).value / "shared/retrieval-postgres/src/test/scala/ponygirls/retrieval/postgres/ManifestAnnFixture.scala",
  Test / testOptions += Tests.Filter(onChronicleTest),
  ClickHouseSuites / testOptions := Seq(Tests.Filter(onChronicleClickHouse)),
  MongoSuites / testOptions := Seq(Tests.Filter(onChronicleMongo)),
  name := "chronicle-server",
  // PostgreSQL suites truncate shared tables and mutate profile state.
  Test / parallelExecution := false,
  // Tests use Chronicle-relative fixture/config paths. Forking keeps the real
  // process cwd at this project's base, rather than the common build root.
  Test / fork := true,
  Compile / run / baseDirectory := baseDirectory.value,
  // The POSIX bridge's first use (chronicle/posix/PosixProvider.scala) calls System.load, a restricted method: the forked
  // JVMs of Test, of the configurations that extend it and of `run` allow it without the JDK's warning. The library's
  // path is not an option: it comes from the environment (CHRONICLE_POSIX_LIBRARY), which their children inherit too.
  Test / javaOptions += "--enable-native-access=ALL-UNNAMED",
  Compile / run / javaOptions += "--enable-native-access=ALL-UNNAMED",
  scalacOptions += "-Yretain-trees",
  Compile / unmanagedSourceDirectories ++= Seq(baseDirectory.value / "server/src/main/scala"),
  Test / unmanagedSourceDirectories += baseDirectory.value / "server/src/test/scala",
  Compile / unmanagedResourceDirectories ++= Seq(baseDirectory.value / "server/src/main/resources", baseDirectory.value / "migrations"),
  Compile / mainClass := Some("chronicle.Main"),
  assembly / mainClass := Some("chronicle.Main"),
  assembly / assemblyJarName := "chronicle-server.jar",
  assembly / assemblyMergeStrategy := { case PathList("META-INF", "services", _*) => MergeStrategy.concat; case PathList("META-INF", "native-image", _*) => MergeStrategy.first; case PathList("META-INF", _*) => MergeStrategy.discard; case path if path.startsWith("baboon/runtime/") => MergeStrategy.deduplicate; case _ => MergeStrategy.first }
).settings(productionRun).settings(chronicleTestGroupingSettings).settings(chronicleClickHouseGroupingSettings).settings(chronicleMongoGroupingSettings)
  .settings(isolateTestkit(ClickHouseSuites, MongoSuites, PostgresMongoSuites, PostgresClickHouseSuites))
