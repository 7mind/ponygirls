package chronicle

import java.io.{BufferedReader, IOException, InputStream, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.util.concurrent.{CompletableFuture, ConcurrentHashMap, ExecutionException, TimeUnit, TimeoutException}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** The entrance through which the acceptance cases start Chronicle's own processes, and the owner of every process it
  * starts.
  *
  * The native-required mode (the owner's decision Q674) is selected by the runner of the native check
  * (chronicle/scripts/test-posix-native.sh) and by nothing else: `CHRONICLE_ACCEPTANCE_ENTRANCE=native`, with
  * `CHRONICLE_ACCEPTANCE_EXECUTABLE` the absolute path of the packaged executable that the derivation passes. In that
  * mode every `serve` and every `migrate-store` a case claims is a process started here from that path, and its result
  * counts only after the executable of the LIVE process (`/proc/<pid>/exe`) has been read and found to be that file
  * (device and inode of the resolved path). Nothing falls back to the JVM: a missing or unusable executable fails the
  * case before any fixture is made ([[entrance]], the first statement of each case). Without the variables the cases
  * keep their JVM entrances, as their lanes run them.
  *
  * A process started here is owned from its start: its output is drained concurrently into a bounded buffer, the
  * secrets a case names are masked in every clue, and it is ended by its handle (TERM, then KILL when it has not ended
  * within the case's own bound) and reaped on every exit: by the case, by [[endAll]] after each case of a suite that
  * mixes in [[Owning]] (also one that its bound ended), and by a shutdown hook of the test JVM. Nothing is signalled by
  * name. */
object NativeAcceptanceProcess extends munit.Assertions {
  val ModeVariable = "CHRONICLE_ACCEPTANCE_ENTRANCE"
  val ExecutableVariable = "CHRONICLE_ACCEPTANCE_EXECUTABLE"

  /** A file by its device and inode. */
  final case class Identity(device: Long, inode: Long)
  sealed trait Entrance
  object Entrance {
    /** The JVM: the lanes' own entrances; for the directory suites a child JVM of `chronicle.Main`. */
    case object Jvm extends Entrance
    /** The packaged executable: the path the derivation passed, the file it resolves to and that file's identity. */
    final case class Native(path: Path, file: Path, identity: Identity) extends Entrance
  }

  private def identity(path: Path): Identity = {
    val unix = Files.readAttributes(path, "unix:dev,ino")
    Identity(unix.get("dev").asInstanceOf[Number].longValue, unix.get("ino").asInstanceOf[Number].longValue)
  }

  /** The entrance the environment selects. The native-required mode refuses a missing, relative, unresolvable,
    * non-regular or non-executable path, and an executable named without the mode. */
  def entrance(): Entrance = (sys.env.get(ModeVariable), sys.env.get(ExecutableVariable)) match {
    case (None, None) => Entrance.Jvm
    case (None, Some(_)) => fail(s"$ExecutableVariable is set without $ModeVariable=native")
    case (Some("native"), None) => fail(s"$ModeVariable=native without $ExecutableVariable: the native-required mode has no executable")
    case (Some("native"), Some(named)) =>
      val path = Path.of(named)
      if (!path.isAbsolute) fail(s"the native executable is not named by an absolute path: $named")
      val file = try path.toRealPath() catch { case e: IOException => fail(s"the native executable $named does not resolve: ${e.getClass.getName}", e) }
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(file)) fail(s"the native executable $named ($file) is not an executable regular file")
      val found = Entrance.Native(path, file, identity(file))
      println(s"native acceptance: the entrance is $named, resolved to $file (device ${found.identity.device}, inode ${found.identity.inode})")
      found
    case (Some(other), _) => fail(s"$ModeVariable names an entrance this check does not have: $other")
  }

  /** The child JVM of `chronicle.Main` on this test JVM's classpath (the directory suites' JVM entrance). */
  private lazy val classpath: String = classOf[Main.type].getClassLoader match {
    case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
    case _ => System.getProperty("java.class.path")
  }
  /** The executable of this test JVM itself. `java.home/bin/java` can be a wrapper script that ends by executing it: a
    * child started through the script would run the script's shell until then. The child inherits this JVM's
    * environment, which that script set. */
  private lazy val launcher: Path = Path.of("/proc/self/exe").toRealPath()
  /** The command line and the identity its process must run under. */
  private def started(entrance: Entrance, arguments: Seq[String]): (Seq[String], Path, Identity) = entrance match {
    case native: Entrance.Native => (native.path.toString +: arguments, native.file, native.identity)
    case Entrance.Jvm => (Seq(launcher.toString, "-cp", classpath, "chronicle.Main") ++ arguments, launcher, identity(launcher))
  }

  private val live = ConcurrentHashMap.newKeySet[Owned]()
  private lazy val hook: Unit = Runtime.getRuntime.addShutdownHook(new Thread(() => live.asScala.toVector.foreach(_.kill())))
  /** Ends and reaps every process this JVM started here that is still owned. */
  def endAll(): Unit = live.asScala.toVector.foreach(_.close())
  /** A suite whose cases select their entrance here: [[entrance]] is read before each case, before any fixture of it, and
    * a refused selection fails the case. Whatever a case started here, also a case that its bound ended, is ended after it. */
  trait Owning extends munit.FunSuite {
    private var selected = Option.empty[Entrance]
    /** The entrance of the running case. */
    protected def entrance: Entrance = selected.getOrElse(fail("no entrance was selected for this case"))
    /** The case's own bound, for the processes it starts. */
    protected def bound: FiniteDuration = FiniteDuration(munitTimeout.toNanos, TimeUnit.NANOSECONDS)
    override def beforeEach(context: munit.BeforeEach): Unit = {
      super.beforeEach(context)
      selected = None
      selected = Some(NativeAcceptanceProcess.entrance())
    }
    override def afterEach(context: munit.AfterEach): Unit = try endAll() finally { selected = None; super.afterEach(context) }
  }

  /** A serving process as the cases address it: its port, the last lines of its output, a credential to mask in them. */
  trait Listener extends AutoCloseable {
    def port: Int
    def output: String
    def hide(secret: String): Unit
  }

  private val Listening = """chronicle listening address=\S*:(\d+)""".r.unanchored
  /** The most bytes of a stream kept; a stream that writes more is an incomplete observation. */
  private val Kept = 1 << 20
  /** The most lines a clue shows. */
  private val Tail = 20

  /** One stream of a child, read on a thread of its own from the start into a bounded buffer. */
  private final class Drain(input: InputStream, name: String, line: String => Unit) {
    private val kept = new StringBuilder
    private val last = new java.util.ArrayDeque[String]()
    @volatile var overflowed = false
    val ended = new CompletableFuture[Unit]()
    private val thread = new Thread(() => {
      val reader = new BufferedReader(new InputStreamReader(input, UTF_8))
      try Iterator.continually(reader.readLine()).takeWhile(_ != null).foreach { text =>
        synchronized {
          if (kept.length + text.length + 1 > Kept) overflowed = true else kept.append(text).append('\n')
          last.addLast(text); if (last.size > Tail) last.removeFirst()
        }
        line(text)
      } catch { case _: IOException => () } finally { ended.complete(()); reader.close() }
    }, s"native-acceptance-$name")
    thread.setDaemon(true)
    thread.start()
    def text: String = synchronized(kept.toString)
    def tail: Vector[String] = synchronized(last.asScala.toVector)
    def join(millis: Long): Unit = thread.join(millis)
  }

  /** A process of `arguments` through `entrance`, owned from its start. `bound` is the case's own bound: the most it
    * waits for the process to listen, to end by itself, and to end after it was signalled. */
  final class Owned private[NativeAcceptanceProcess] (entrance: Entrance, arguments: Seq[String], secrets: Seq[String], bound: FiniteDuration, merged: Boolean) extends Listener {
    private val hidden = new java.util.concurrent.CopyOnWriteArrayList[String](secrets.filter(_.nonEmpty).asJava)
    private val (command, file, expected) = started(entrance, arguments)
    private val listening = new CompletableFuture[Int]()
    hook
    private val process: Process = {
      val builder = new ProcessBuilder(command.asJava)
      Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
      builder.redirectErrorStream(merged).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
      try builder.start() catch { case e: IOException => fail(s"${arguments.headOption.getOrElse("the process")} did not start from ${command.head}: ${e.getClass.getName}", e) }
    }
    val pid: Long = process.pid
    private val (out, err) = try {
      val out = new Drain(process.getInputStream, s"$pid-out", { case Listening(port) => listening.complete(port.toInt); case _ => () })
      out.ended.thenRun(() => { listening.completeExceptionally(new IllegalStateException("the output ended")); () })
      (out, if (merged) None else Some(new Drain(process.getErrorStream, s"$pid-err", _ => ())))
    } catch { case e: Throwable => process.destroyForcibly(); process.waitFor(bound.toNanos, TimeUnit.NANOSECONDS); throw e }
    // Owned whole from here: every exit below ends it by this handle.
    live.add(this)

    /** A credential that no clue may show. */
    def hide(secret: String): Unit = { if (secret.nonEmpty) hidden.add(secret); () }
    private def masked(text: String): String = hidden.asScala.foldLeft(text)(_.replace(_, "<secret>"))
    /** The last lines of its output, masked. */
    def output: String = masked((out.tail ++ err.fold(Vector.empty[String])(_.tail)).mkString(" | "))
    private def what: String = s"${arguments.take(1).mkString} (pid $pid, ${command.head})"

    /** The executable of the live process is `file`: read from `/proc/<pid>/exe`, then the process is still alive, so the
      * number named this process when it was read (an owned child is reaped only after it has ended). */
    def witness(): Unit = {
      val exe = Path.of("/proc", pid.toString, "exe")
      val seen = try identity(exe) catch { case e: IOException => close(); fail(s"$what could not be observed: ${e.getClass.getName}: $output", e) }
      val shown = scala.util.Try(Files.readSymbolicLink(exe).toString).getOrElse("?")
      if (!process.isAlive) { close(); fail(s"$what ended before its executable was observed (exit ${process.exitValue}): $output") }
      if (seen != expected) { close(); fail(s"$what runs $shown $seen, not $file $expected: $output") }
      println(s"native acceptance: $what runs $shown, the identity $seen of $file")
    }
    /** The effective user of the live process, from `/proc/<pid>/status`. */
    def uid: Int = {
      val line = Files.readAllLines(Path.of("/proc", pid.toString, "status")).asScala.find(_.startsWith("Uid:")).getOrElse(fail(s"$what has no Uid line"))
      if (!process.isAlive) fail(s"$what ended while its user was read: $output")
      line.split("\\s+")(2).toInt
    }
    /** The port it says it listens on; a process that ends first, or does not listen within the bound, is ended and fails. */
    lazy val port: Int = try listening.get(bound.toNanos, TimeUnit.NANOSECONDS) catch {
      case e: Throwable =>
        close()
        val why = e match {
          case _: TimeoutException => s"did not listen within $bound"
          case _: ExecutionException => s"ended before it listened (exit ${scala.util.Try(process.exitValue).getOrElse("?")})"
          case other => s"was interrupted (${other.getClass.getName})"
        }
        fail(s"$what $why: $output", e)
    }
    def alive: Boolean = process.isAlive
    private def reaped(within: FiniteDuration): Boolean = process.waitFor(within.toNanos, TimeUnit.NANOSECONDS)
    private def joined(): Unit = { out.join(bound.toMillis); err.foreach(_.join(bound.toMillis)) }
    /** Ended by its handle (TERM, then KILL when it has not ended within the bound) and reaped; idempotent. */
    def close(): Unit = {
      if (process.isAlive) { process.destroy(); if (!reaped(bound)) { process.destroyForcibly(); reaped(bound) } }
      joined()
      live.remove(this)
      ()
    }
    private[NativeAcceptanceProcess] def kill(): Unit = { process.destroyForcibly(); reaped(bound); () }
    /** The release a service manager makes: TERM to a live process, its end within the bound, exit 143 (the signal). */
    def stop(): Unit = {
      if (!process.isAlive) { close(); fail(s"$what had ended before it was released (exit ${process.exitValue}): $output") }
      process.destroy()
      val ended = reaped(bound)
      close()
      if (!ended) fail(s"$what did not end within $bound of its TERM: $output")
      assertEquals(process.exitValue, 143, s"$what did not end by its TERM: $output")
      println(s"native acceptance: $what released, exit 143")
    }
    /** Its end by itself within the bound: the exit, standard output, the lines of standard error, all read whole. */
    def result(): (Int, String, List[String]) = {
      if (!reaped(bound)) { close(); fail(s"$what did not end within $bound: $output") }
      joined()
      live.remove(this)
      if (out.overflowed || err.exists(_.overflowed)) fail(s"$what wrote more than $Kept bytes on a stream: an incomplete observation")
      if (!out.ended.isDone || err.exists(!_.ended.isDone)) fail(s"$what: its output was not read to its end")
      (process.exitValue, out.text, err.fold(List.empty[String])(_.text.linesIterator.toList))
    }
  }

  /** A command (`migrate-store`) of `entrance` that ends by itself: started, witnessed while it runs, waited for within
    * the bound; its exit, standard output and the lines of standard error. */
  def command(entrance: Entrance, bound: FiniteDuration, arguments: String*): (Int, String, List[String]) = {
    val owned = new Owned(entrance, arguments, Nil, bound, merged = false)
    owned.witness()
    val ran = owned.result()
    println(s"native acceptance: ${arguments.headOption.getOrElse("")} (pid ${owned.pid}) exit ${ran._1}")
    ran
  }

  /** `serve PATH` of `entrance`, witnessed at its start and again once it listens. */
  def serve(entrance: Entrance, path: String, secrets: Seq[String], bound: FiniteDuration): Owned = {
    val owned = new Owned(entrance, Seq("serve", path), secrets, bound, merged = true)
    owned.witness()
    owned.port
    owned.witness()
    owned
  }

  /** `use` while `serve PATH` listens; then it is released as a service manager releases it ([[Owned.stop]]). When `use`
    * fails, the process is ended and the failure is the case's. */
  def served[A](entrance: Entrance, path: String, secrets: Seq[String], bound: FiniteDuration)(use: Owned => A): A = {
    val owned = serve(entrance, path, secrets, bound)
    try { val done = use(owned); owned.stop(); done } finally owned.close()
  }
}
