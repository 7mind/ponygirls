package blabber.support

import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** `blabber.Main` as deployed, in a child JVM (IOApp's own runtime and failure reporter), to its exit or kept running;
  * its stderr and stdout in files of a directory of the caller's. As Haystack's suites start `haystack.Main`
  * (`haystack.auth.MainFixtures`). */
object MainChild {
  /** The known notices a fresh JVM prints on stderr that are not the service's, matched exactly: the JDK's warning about
    * Scala's LazyVals, SLF4J's no-binding notice and cats-effect's CPU-starvation warning on a loaded host. */
  val KnownJvmNotices: Vector[String] = Vector(
    """WARNING: A terminally deprecated method in sun\.misc\.Unsafe has been called""",
    """WARNING: sun\.misc\.Unsafe::objectFieldOffset has been called by scala\.runtime\.LazyVals\$ \(file:[^)]+\)""",
    """WARNING: Please consider reporting this to the maintainers of class scala\.runtime\.LazyVals\$""",
    """WARNING: sun\.misc\.Unsafe::objectFieldOffset will be removed in a future release""",
    """SLF4J: Failed to load class "org\.slf4j\.impl\.StaticLoggerBinder"\.""",
    """SLF4J: Defaulting to no-operation \(NOP\) logger implementation""",
    """SLF4J: See http://www\.slf4j\.org/codes\.html#StaticLoggerBinder for further details\.""",
    """.+ \[WARNING\] Your app's responsiveness to a new asynchronous event \(such as a new connection, an upstream response, or a timer\) was in excess of .+\. Your CPU is probably starving\. .+""")
  /** What a child that came to serve prints besides: SLF4J's notice for its MDC binding, when Ember's server says
    * through log4cats that its listener is bound. */
  val BoundListenerNotices: Vector[String] = Vector(
    """SLF4J: Failed to load class "org\.slf4j\.impl\.StaticMDCBinder"\.""",
    """SLF4J: Defaulting to no-operation MDCAdapter implementation\.""",
    """SLF4J: See http://www\.slf4j\.org/codes\.html#no_static_mdc_binder for further details\.""")

  private val children = new AtomicInteger
  final class Child private[MainChild] (process: Process, err: Path, out: Path) {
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
  /** A child JVM of `blabber.Main` with the given arguments. It does not inherit the JVM option variables of the test
    * environment (the Nix check sets JAVA_TOOL_OPTIONS), whose "Picked up …" notice would be a stderr line that is
    * not the service's. */
  def start(dir: Path, arguments: String*): Child = startWithMain(dir, "blabber.Main", arguments*)
  private[blabber] def startWithMain(dir: Path, main: String, arguments: String*): Child = {
    val number = children.incrementAndGet()
    val (err, out) = (dir.resolve(s"child$number.err"), dir.resolve(s"child$number.out"))
    val launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val classpath = classOf[blabber.Main.type].getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case other => throw new AssertionError("the child needs the URL class loader of sbt's forked test JVM, got " + other)
    }
    val builder = new ProcessBuilder((Vector(launcher, "-cp", classpath, main) ++ arguments)*)
    Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
    new Child(builder.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectError(err.toFile).redirectOutput(out.toFile).start(), err, out)
  }
  /** Runs `blabber.Main` in a child JVM to its end, which must come within `bound`: the exit code, the stderr lines
    * other than [[KnownJvmNotices]], and stdout. */
  def run(dir: Path, bound: FiniteDuration, arguments: String*): (Int, List[String], String) = {
    val started = start(dir, arguments*)
    try {
      val exit = started.exited(bound).getOrElse(throw new AssertionError("the child did not exit; its stderr so far: " + started.errors.mkString(" | ")))
      (exit, started.errors, started.output)
    } finally started.close()
  }
}
