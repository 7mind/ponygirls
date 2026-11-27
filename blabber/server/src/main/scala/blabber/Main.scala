package blabber

import blabber.application.{ChatService, PostLimiter, RoomSignals, Sweeper, TimeSource}
import blabber.auth.Auth
import blabber.domain.ConfigFault
import blabber.http.{Callers, Connections, Http, LiveCommits, LiveHub, LiveSessions, LiveTiming}
import blabber.storage.{Migrations, PostgresChatStore}
import cats.effect.{ExitCode, IO, IOApp}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import distage.*
import fs2.io.net.Network
import java.nio.file.Path
import java.time.Duration
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.runtime.{CatsIOInjector, DatabaseWait, JdbcDatabase, JdbcPoolSizing, StartFailure}
import scala.concurrent.duration.*

final class Services(val http: Http, val sweeper: Sweeper)

object Main extends IOApp {
  private val Service = "blabber"
  private val Commands = Set("serve", "migrate", "check-config")

  def run(args: List[String]): IO[ExitCode] = unobserved.around(args match {
    case List(command, path) if Commands.contains(command) =>
      stage("config", IO.blocking { val config = Config.load(Path.of(path)); (config, Auth.load(config.auth), Option.when(command == "serve")(listener(config))) }).flatMap { (config, auth, address) =>
        if (command == "check-config") IO.unit
        else stage("database-wait", IO.interruptibleMany(DatabaseWait.await(config.database, config.databaseStartWait, line => System.err.println(s"$Service $line")))) *>
          JdbcDatabase.service(config.database, poolSizing(config, address.nonEmpty)).adaptError(staged("database")).use { database =>
            stage("migrate", Migrations.initialize(database)) *> address.fold(IO.unit)(serve(config, auth, database, _))
          }
      }.as(ExitCode.Success)
    case _ => IO.println("usage: blabber-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json").as(ExitCode.Error)
  })(failure)

  private final case class StageFailure(stage: String, port: Option[Int], error: Throwable) extends RuntimeException(stage, error)
  /** Names the start step that failed; the innermost stage wins, a failure outside every stage is `start`. */
  private def staged(name: String, port: Option[Int] = None): PartialFunction[Throwable, Throwable] = { case error if !error.isInstanceOf[StageFailure] => StageFailure(name, port, error) }
  private def stage[A](name: String, work: => IO[A], port: Option[Int] = None): IO[A] = IO.defer(work).adaptError(staged(name, port))
  /** A configuration fault's text is fixed text and member names. */
  private val known: StartFailure.Known = { case fault: ConfigFault => ("config", fault.message) }
  private def failure(error: Throwable): IO[ExitCode] = {
    val (name, port, cause) = error match {
      case failed: StageFailure => (failed.stage, failed.port, failed.error)
      case other => ("start", None, other)
    }
    IO { unobserved.settle(Some(cause)); System.err.println(StartFailure.line(Service, name, StartFailure.classify(cause, known), port)) }.as(ExitCode.Error)
  }
  /** IOApp's default prints the stack trace of a failure no fiber observed; one sanitized `background` line instead. */
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line(Service, "background", StartFailure.classify(error, known), None)))
  override protected def reportFailure(error: Throwable): IO[Unit] = IO(unobserved.report(error))

  /** The process's one pool: serving, the configured sizing; `migrate`, the compatible pool opened on use. */
  private def poolSizing(config: Config, serving: Boolean): JdbcPoolSizing =
    if (serving) config.databasePool else JdbcPoolSizing.compatible(config.database.limits)
  private def listener(config: Config): (Host, Port) =
    (Host.fromString(config.listenHost).getOrElse(throw ConfigFault("invalid configuration: listenHost")), Port.fromInt(config.listenPort).getOrElse(throw ConfigFault("invalid configuration: listenPort")))

  private def serve(config: Config, auth: Auth, database: JdbcDatabase, address: (Host, Port)): IO[Unit] =
    GracefulShutdown.resource.use(stop => serveOwned(config, auth, database, address).race(stop).void)
  private def serveOwned(config: Config, auth: Auth, database: JdbcDatabase, address: (Host, Port)): IO[Unit] = (RoomSignals.create, Connections.create, LiveCommits.create).flatMapN { (signals, connections, commits) =>
    val time = TimeSource.system
    val notice: String => IO[Unit] = line => IO.println(s"$Service: $line")
    // Requests through the request admission; retention through the background admission of the same pool. The live
    // hints learn of commits through `commits`.
    val service = new ChatService(new PostgresChatStore(database), new PostgresChatStore(database.background), signals,
      new PostLimiter(config.limits.postsPerMinute, Duration.ofMillis(config.limits.duplicateWindow.toMillis), PostLimiter.Capacity),
      time, config.limits, config.presenceWindow, config.retention.defaultDays, config.administrators.othersDirect, commits, notice)
    // Until the account unit, every caller holds a bearer token: the socket refuses them all (LiveSessions.bearerOnly).
    val sessions = LiveSessions.bearerOnly
    // The hub's failure lines go where the request log's do.
    LiveHub.resource(service, sessions, service, commits, config.live, LiveTiming.Production, time, IO.println(_)).use { hub =>
      val graph = new ModuleDef {
        make[ChatService].fromValue(service)
        make[LiveHub].fromValue(hub)
        make[Http].from((service: ChatService, hub: LiveHub) =>
          new Http(Callers.bearer(auth), sessions, service, hub, connections, Http.maxRequestBytes(config.limits), IO.println(_)))
        make[Sweeper].from((service: ChatService) => new Sweeper(service, time, config.retention.sweepInterval, notice))
        make[Services]
      }
      stage("wiring", CatsIOInjector().produceGet[Services](graph).use { services =>
        stage("bind", EmberServerBuilder.default[IO](using IO.asyncForIO, connections.network(Network[IO])).withHost(address._1).withPort(address._2)
          .withShutdownTimeout(2.seconds).withMaxConnections(config.maxConnections).withMaxHeaderSize(16384)
            // The listener refuses a frame whose declared length exceeds this before it reads the frame's payload.
            .withMaxWebSocketMessageSize(config.live.frameBytes).withHttpWebSocketApp(services.http.app).build.use { _ =>
            IO(unobserved.settle(None)) *> IO.println(s"$Service: ready") *> stage("serve", services.sweeper.run)
          }, Some(config.listenPort))
      })
    }
  }
}
