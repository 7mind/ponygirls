ThisBuild / scalaVersion := "3.9.0"
ThisBuild / organization := "io.7mind.ponygirls"
ThisBuild / version := "0.1.0"

val izumiVersion = "1.2.25"
val http4sVersion = "0.23.38"
val circeVersion = "0.14.17"
val shared = file("../shared").getCanonicalFile
lazy val stageServer = taskKey[File]("Package the runnable Reins server and its runtime dependencies")

lazy val contracts = project.in(file("generated/.build")).settings(
  scalaVersion := "2.13.18",
  scalacOptions += "-Xsource:3",
  Compile / unmanagedSourceDirectories := Seq(baseDirectory.value.getParentFile / "scala", shared / "baboon-runtime/src/main/scala", shared / "account-wire/generated/scala"),
  libraryDependencies ++= Seq("io.circe" %% "circe-core" % circeVersion, "io.circe" %% "circe-parser" % circeVersion)
)

lazy val reins = project.in(file(".")).dependsOn(contracts).settings(
  allowMismatchScala := true,
  Compile / unmanagedSourceDirectories ++= Seq("service-runtime", "service-auth", "lossless-json").map(shared / _ / "src/main/scala"),
  scalacOptions ++= Seq("-Yretain-trees", "-Xkind-projector:underscores") ++ Seq(
    "product-name" -> name.value, "product-version" -> version.value, "product-group" -> organization.value, "sbt-version" -> sbtVersion.value
  ).map { case (k, v) => s"-Xmacro-settings:$k=$v" },
  // Keep the entire Circe/Cats graph on the same ABI as Baboon's compiled runtime.
  excludeDependencies ++= Seq("circe-core_3", "circe-parser_3").map(ExclusionRule("io.circe", _)),
  libraryDependencies ++= Seq(
    "io.7mind.izumi" %% "distage-core" % izumiVersion,
    "io.7mind.izumi" %% "distage-framework" % izumiVersion,
    "io.7mind.izumi" %% "distage-extension-config" % izumiVersion,
    "io.7mind.izumi" %% "logstage-adapter-slf4j" % izumiVersion,
    "io.7mind.izumi" %% "distage-testkit-scalatest" % izumiVersion % Test,
    "dev.zio" %% "zio" % "2.1.26",
    ("org.typelevel" %% "cats-effect" % "3.7.1").cross(CrossVersion.for3Use2_13),
    "org.typelevel" % "scalac-compat-annotation_2.13" % "0.1.4",
    "org.postgresql" % "postgresql" % "42.7.14",
    "com.zaxxer" % "HikariCP" % "7.1.0",
    ("org.http4s" %% "http4s-ember-server" % http4sVersion).cross(CrossVersion.for3Use2_13),
    ("org.http4s" %% "http4s-dsl" % http4sVersion).cross(CrossVersion.for3Use2_13)
  ),
  Compile / unmanagedResourceDirectories ++= Seq(baseDirectory.value / "web/dist", shared / "service-runtime/src/main/resources"),
  Compile / run / fork := true,
  Test / fork := true,
  stageServer := Def.uncached {
    val converter = fileConverter.value
    val jars = (Runtime / fullClasspath).value.map(entry => converter.toPath(entry.data).toFile)
    require(jars.forall(jar => jar.isFile && jar.getName.endsWith(".jar")), "Expected an all-JAR runtime classpath")
    require(jars.map(_.getName).distinct.size == jars.size, "Duplicate runtime JAR name")
    val output = baseDirectory.value / "target/server"
    val lib = output / "lib"
    IO.createDirectory(lib)
    val names = jars.map(_.getName).toSet
    (lib * "*.jar").get().filterNot(jar => names.contains(jar.getName)).foreach(jar => IO.delete(jar))
    jars.foreach(jar => IO.copyFile(jar, lib / jar.getName))
    output
  }
)
