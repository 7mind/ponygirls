package haystack.auth

import haystack.Main
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** What the suites that start `haystack.Main` share: a complete configuration as JSON, and `Main` as deployed, in a
  * child JVM (IOApp's own runtime and failure reporter), to its exit or kept running. */
private[haystack] object MainFixtures {
  import AuthFixtures.*
  /** The child JVM must not inherit the JVM option variables of the test environment (the Nix check sets JAVA_TOOL_OPTIONS),
    * whose "Picked up …" notice would be a stderr line that is not the service's; the complete stderr stays asserted. */
  private def childEnvironment(builder: ProcessBuilder): ProcessBuilder = {
    Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
    builder
  }
  /** The known notices a fresh JVM prints on stderr that are not the service's, matched exactly: the JDK's warning about
    * Scala's LazyVals, SLF4J's no-binding notice and cats-effect's CPU-starvation warning on a loaded host. */
  val KnownJvmNotices = Vector(
    """WARNING: A terminally deprecated method in sun\.misc\.Unsafe has been called""",
    """WARNING: sun\.misc\.Unsafe::objectFieldOffset has been called by scala\.runtime\.LazyVals\$ \(file:[^)]+\)""",
    """WARNING: Please consider reporting this to the maintainers of class scala\.runtime\.LazyVals\$""",
    """WARNING: sun\.misc\.Unsafe::objectFieldOffset will be removed in a future release""",
    """SLF4J: Failed to load class "org\.slf4j\.impl\.StaticLoggerBinder"\.""",
    """SLF4J: Defaulting to no-operation \(NOP\) logger implementation""",
    """SLF4J: See http://www\.slf4j\.org/codes\.html#StaticLoggerBinder for further details\.""",
    """.+ \[WARNING\] Your app's responsiveness to a new asynchronous event \(such as a new connection, an upstream response, or a timer\) was in excess of .+\. Your CPU is probably starving\. .+""")
  /** What a child that came to serve prints besides: SLF4J's notice for its MDC binding, when Ember's server says
    * through log4cats that its listener is bound. Only the suites whose children serve take these. */
  val BoundListenerNotices = Vector(
    """SLF4J: Failed to load class "org\.slf4j\.impl\.StaticMDCBinder"\.""",
    """SLF4J: Defaulting to no-operation MDCAdapter implementation\.""",
    """SLF4J: See http://www\.slf4j\.org/codes\.html#no_static_mdc_binder for further details\.""")
  def valid(dir: Path): Json = {
    val auth = config(dir)
    Json.obj(
      "listenHost" -> Json.fromString("127.0.0.1"), "listenPort" -> Json.fromInt(8765), "webRoot" -> Json.Null, "authReloadMs" -> Json.fromInt(1000),
      "auth" -> Json.obj(
        "activityProjectId" -> Json.fromString(auth.activityProjectId), "users" -> Json.arr(auth.users.map { user => Json.obj(
          "id" -> Json.fromString(user.id), "type" -> Json.fromString(user.userType), "displayName" -> Json.fromString(user.displayName),
          "tokens" -> Json.arr(user.tokens.map(token => Json.obj("id" -> Json.fromString(token.id), "hashFile" -> Json.fromString(token.hashFile)))*)) }*),
        "cookieSecure" -> Json.True, "allowedHosts" -> Json.arr(Json.fromString("nb.test"), Json.fromString("ts.test")),
        "allowedOrigins" -> Json.arr(Json.fromString(Plain), Json.fromString(Secure)), "insecureHttpOrigins" -> Json.arr(Json.fromString(Plain)), "rateLimit" -> Json.Null),
      // Deliberately unreachable: valid check-config must never contact a DB;
      // invalid auth must fail before serve/migrate acquires DB resources.
      "database" -> Json.obj("jdbcUrl" -> Json.fromString("jdbc:postgresql://127.0.0.1:1/haystack_synthetic_test"), "user" -> Json.fromString("synthetic"),
        "passwordFile" -> Json.fromString(write(dir, "database.password", "synthetic-not-a-secret")), "limits" -> Json.obj(
          "maxConnections" -> Json.fromInt(4), "maxQueued" -> Json.fromInt(4), "queueTimeoutMs" -> Json.fromInt(1000), "connectTimeoutMs" -> Json.fromInt(1000),
          "statementTimeoutMs" -> Json.fromInt(3000), "lockTimeoutMs" -> Json.fromInt(1000), "idleTransactionTimeoutMs" -> Json.fromInt(3000), "socketTimeoutMs" -> Json.fromInt(5000))),
      "retrieval" -> Json.obj("policy" -> Json.fromString("synthetic-approved"), "includeMetadata" -> Json.True, "approvedFieldPrefixes" -> Json.arr(Json.fromString("/public")),
        "maxChunkBytes" -> Json.fromInt(4096), "embedding" -> Json.Null, "maxConcurrent" -> Json.fromInt(2), "maxQueued" -> Json.fromInt(2), "batchSize" -> Json.fromInt(16)))
  }
  def set(json: Json, path: String, value: Json): Json = {
    def update(current: Json, parts: List[String]): Json = parts match {
      case key :: Nil => current.mapObject(_.add(key, value))
      case key :: rest => current.mapObject(obj => obj.add(key, update(obj(key).get, rest)))
      case Nil => value
    }
    update(json, path.split('/').toList)
  }
  /** The section `clickhouse` for a database `database` on the server whose HTTP interface is `url`; `members` are
    * added to it, or replace its own. */
  def clickhouse(url: String, database: String, user: String, members: (String, Json)*): Json =
    Json.fromFields(Vector("url" -> Json.fromString(url), "database" -> Json.fromString(database), "user" -> Json.fromString(user)) ++ members)
  /** `json` as a configuration that selects ClickHouse, with the given section. */
  def onClickHouse(json: Json, section: Json): Json = json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("clickhouse", section))
  def file(dir: Path, json: Json): Path = {
    val path = dir.resolve("service.json"); Files.writeString(path, json.noSpaces); path
  }
  private val children = new AtomicInteger
  /** A child JVM of `haystack.Main` with the given JVM options, its stderr and stdout in files of `dir`. */
  final class Child private[MainFixtures] (process: Process, err: Path, out: Path) {
    /** The stderr lines so far other than [[KnownJvmNotices]]. */
    def errors: List[String] = errors(KnownJvmNotices)
    /** The stderr lines so far other than `notices`. */
    def errors(notices: Vector[String]): List[String] = Files.readString(err).linesIterator.filterNot(line => notices.exists(line.matches)).toList
    def output: String = Files.readString(out)
    def alive: Boolean = process.isAlive
    /** The exit code, once the child has ended within `bound`. */
    def exited(bound: FiniteDuration): Option[Int] = Option.when(process.waitFor(bound.toMillis, TimeUnit.MILLISECONDS))(process.exitValue)
    /** SIGTERM, as a supervisor stops the service. */
    def terminate(): Unit = process.destroy()
    /** Ends whatever is left of the child. */
    def close(): Unit = { process.destroyForcibly(); process.waitFor(); () }
  }
  def start(dir: Path, options: Vector[String], arguments: String*): Child = start(dir, options, Map.empty, arguments*)
  /** With `environment` added to the child's own. */
  def start(dir: Path, options: Vector[String], environment: Map[String, String], arguments: String*): Child =
    startWithMain(dir, options, environment, "haystack.Main", arguments*)
  private[haystack] def startWithMain(dir: Path, options: Vector[String], environment: Map[String, String], main: String, arguments: String*): Child = {
    val number = children.incrementAndGet()
    val (err, out) = (dir.resolve(s"child$number.err"), dir.resolve(s"child$number.out"))
    val launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val classpath = classOf[Main.type].getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case other => throw new AssertionError("the child needs the URL class loader of sbt's forked test JVM, got " + other)
    }
    val builder = childEnvironment(new ProcessBuilder((Vector(launcher) ++ options ++ Vector("-cp", classpath, main) ++ arguments)*))
    environment.foreach((name, value) => builder.environment().put(name, value))
    val process = builder.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectError(err.toFile).redirectOutput(out.toFile).start()
    new Child(process, err, out)
  }
  /** Runs `haystack.Main` as deployed in a child JVM to its end, which must come within `bound`: exit code, the stderr
    * lines other than [[KnownJvmNotices]], and stdout. */
  def child(dir: Path, options: Vector[String], bound: FiniteDuration, arguments: String*): (Int, List[String], String) = child(dir, options, Map.empty, bound, arguments*)
  def child(dir: Path, options: Vector[String], environment: Map[String, String], bound: FiniteDuration, arguments: String*): (Int, List[String], String) = {
    val started = start(dir, options, environment, arguments*)
    try {
      val exit = started.exited(bound).getOrElse(throw new AssertionError("the child did not exit; its stderr so far: " + started.errors.mkString(" | ")))
      (exit, started.errors, started.output)
    } finally started.close()
  }
}
