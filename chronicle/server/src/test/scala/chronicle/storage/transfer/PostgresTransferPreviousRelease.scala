package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Config, Database, IdentityCases, IndexProfileCatalog, PostgresTransferFence}
import io.circe.Json
import java.net.{InetSocketAddress, Socket}
import java.nio.file.{Files, Path}
import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import scala.concurrent.duration.*
import scala.sys.process.Process
import scala.util.Using

/** On-demand rehearsal on an owned PostgreSQL database. The old server is a real executable in all cases. */
object PostgresTransferPreviousRelease {
  import PostgresTransferFenceFixture.*
  private val bound = 60.seconds
  private val listening = "chronicle listening address="

  private def requireIt(ok: Boolean, reason: => String): Unit = if (!ok) throw new AssertionError(reason)

  private final class Child(binary: Path, mode: String, config: String) extends AutoCloseable {
    private val child = new ProcessBuilder(binary.toString,mode,config).redirectErrorStream(true).start()
    private val lines = new LinkedBlockingQueue[Option[String]]()
    private val reader = Thread.ofPlatform().daemon().start(() => {
      try Using.resource(child.inputReader()) { input =>
        Iterator.continually(input.readLine()).takeWhile(_ != null).foreach(line => lines.add(Some(line)))
      } finally lines.add(None)
    })

    def untilListening(port: Int): Unit = {
      val deadline = bound.fromNow
      var seen = false
      var reason = Option.empty[String]
      while (!seen && deadline.hasTimeLeft() && reason.isEmpty) {
        Option(lines.poll(deadline.timeLeft.toNanos.max(0L),TimeUnit.NANOSECONDS)).foreach {
          case Some(line) =>
            seen = line.contains(listening)
            if (line.contains("chronicle failure")) reason = code(List(line)).orElse(Some("unknown"))
          case None => reason = Some("exited")
        }
      }
      requireIt(seen && child.isAlive,s"previous $mode did not listen on Active: ${reason.getOrElse("timeout")}")
      Using.resource(new Socket())(_.connect(new InetSocketAddress("127.0.0.1",port),1000))
    }

    def requireGuard(): Unit = {
      requireIt(child.waitFor(bound.toSeconds,TimeUnit.SECONDS),s"previous $mode did not exit")
      requireIt(reader.join(java.time.Duration.ofSeconds(5)),s"previous $mode did not close its output")
      import scala.jdk.CollectionConverters.*
      val logged = lines.asScala.flatten.toList
      val refused = code(logged.filter(_.contains("chronicle failure")))
      requireIt(child.exitValue() != 0 && !logged.exists(_.contains(listening)) && refused.contains(s"jdbc-${PostgresTransferFence.GuardState}"),
        s"previous $mode: exit=${child.exitValue()} code=${refused.getOrElse("none")} (not a guard refusal)")
    }

    def close(): Unit = {
      if (child.isAlive) {
        child.destroy()
        if (!child.waitFor(5,TimeUnit.SECONDS)) { child.destroyForcibly(); child.waitFor(5,TimeUnit.SECONDS); () }
      }
      requireIt(!child.isAlive && reader.join(java.time.Duration.ofSeconds(5)),s"could not stop owned previous $mode")
    }
  }

  def main(arguments: Array[String]): Unit = {
    require(arguments.isEmpty,"use PREVIOUS_REV and PREVIOUS_SERVER")
    val rev = sys.env("PREVIOUS_REV")
    require(rev.matches("[0-9a-f]{40}"),"PREVIOUS_REV must be a full commit ID")
    val server = Path.of(sys.env("PREVIOUS_SERVER")).toRealPath()
    require(Files.isRegularFile(server) && Files.isExecutable(server),"PREVIOUS_SERVER must be executable")
    val previous = io.circe.parser.parse(Process(Seq("git","show",s"$rev:chronicle/config.example.json")).!!).toOption.get
    require(previous.isObject,"the previous example must be a configuration object")
    owned { f =>
      val c = f.config.copy(allowedOrigin=s"http://127.0.0.1:${f.config.listenPort}")
      val fixture = IdentityCases.json(c,IdentityCases.declared(c)).asObject.get
      val replace = List("listenHost","listenPort","allowedOrigin","secureCookies","jdbcUrl","databaseUser","databasePasswordFile","users","annotation","embedding")
      val config = previous.mapObject(fields => replace.foldLeft(fields.remove("accounts").remove("staticTokens")) { (o,key) =>
        o.add(key,fixture(key).getOrElse(Json.Null))
      })
      IdentityCases.written(config) { path =>
        def active(layout: String): Unit = {
          Using.resource(new Child(server,"serve-standby",path))(_.untilListening(c.listenPort))
          println(s"previous $rev Active ($layout) serve-standby listened")
        }
        active("previous layout")
        val (exit,_,err) = IdentityCases.command("migrate",path)
        requireIt(exit == 0,s"current upgrade failed: ${code(err)}")
        active("upgraded layout")
        val cfg = Config.load(path)
        Using.resource(new Database(cfg,IndexProfileCatalog.current(cfg))) { db =>
          val fence = current(db)
          def refused(standing: String): Unit = List("serve","serve-standby","migrate","reseed-claim-order").foreach { mode =>
            Using.resource(new Child(server,mode,path))(_.requireGuard())
            println(s"previous $rev $standing $mode refused SQLSTATE=${PostgresTransferFence.GuardState}")
          }
          val frozen = fence.freeze(request()).unsafeRunSync()
          refused("Frozen")
          val reservation = Reservation(frozen,digest("synthetic rehearsal seal"))
          fence.retire(reservation,proof(reservation)).unsafeRunSync()
          refused("Retired")
        }
      }
    }
  }
}
