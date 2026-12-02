package chronicle
import cats.effect.{IO,IOApp,ExitCode}
import cats.syntax.all.*
import org.http4s.ember.server.EmberServerBuilder
import com.comcast.ip4s.{Host,Port}
import distage.*
import izumi.distage.model.definition.Lifecycle
import ponygirls.runtime.{DatabaseWait,StartFailure}
import ponygirls.runtime.StartFailure.{stage,unstage}
import scala.concurrent.duration.*

/** What the graph hands `Main`. `lifecycle` and `declaration`: the start and its diagnostics, through the port.
  * `database`: the process's pool, which the graph owns and closes; `Main` itself runs nothing on it. */
final class RuntimeServices(val database: Database,val http: Http,val worker: Worker,val archive: PostgresArchive,val logger: logstage.IzLogger,val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration)
object Main extends IOApp {
  def run(args: List[String]): IO[ExitCode] = unobserved.around(args match {
    case List("password-hash") => stage("password-hash",IO.blocking {
      val console=System.console()
      val chars=if(console!=null) console.readPassword() else { val line=scala.io.StdIn.readLine(); Check(line!=null,"invalid","password required on stdin"); line.toCharArray }
      Check(chars!=null && chars.nonEmpty && chars.length<=1024,"invalid","password required on stdin")
      try println(Password.hash(chars)) finally java.util.Arrays.fill(chars,'\u0000')
    }).as(ExitCode.Success)
    case List("migrate",path) =>
      stage("config",IO.blocking(Config.load(path))).flatMap { config =>
        awaitDatabase(config) *> command(config).use(archive => start(archive.lifecycle,archive.declaration,line => System.err.println("chronicle " + line)))
      }.as(ExitCode.Success)
    case List("reseed-claim-order",path) =>
      stage("config",IO.blocking(Config.load(path))).flatMap { config =>
        awaitDatabase(config) *> command(config).use(archive => reseed(archive.lifecycle,StoreUnits.Repeats.production).flatMap(seeded => IO.println(seeded.line)))
      }.as(ExitCode.Success)
    case List(mode,path) if mode=="serve" || mode=="serve-standby" =>
      stage("config",IO.blocking { val config=Config.load(path); listener(config); config }).flatMap { config =>
        awaitDatabase(config) *> stage("wiring",ModelHttp.client(config).use { client =>
          // Explicit graph registration: no classpath scanning in native images.
          val lifecycle = ChronicleInjector().produceGet[RuntimeServices](new ModuleDef {
            include(_root_.chronicle.plugins.ChroniclePlugin)
            make[Config].fromValue(config)
            make[org.http4s.client.Client[IO]].fromValue(client)
          })
          lifecycle.use { services =>
            // The start's progress lines go to the service log once it listens: a start that fails prints only its failure.
            val started=new java.util.concurrent.ConcurrentLinkedQueue[String]()
            start(services.lifecycle,services.declaration,line => { started.add(line); () }) *> IO.defer(serve(config,services,mode=="serve",started.toArray(Array.empty[String]).toList))
          }
        })
      }.as(ExitCode.Success)
    case _ => IO.println("usage: chronicle-server serve CONFIG.json | serve-standby CONFIG.json (writable API, no background workers) | migrate CONFIG.json | reseed-claim-order CONFIG.json (server stopped) | password-hash (stdin)").as(ExitCode.Error)
  })(failure)
  /** A refused start names its reason and remedy. Every `migration-required` and `config` detail in this server is fixed
    * text, code constants (table and index names, the operator's remedy) and database counts or sizes; any other detail
    * can carry a value, so only its code is printed. */
  private val known: StartFailure.Known = {
    case refused: DomainError if refused.code=="migration-required" || refused.code=="config" => (refused.code,refused.detail)
    case other: DomainError => (other.code,other.code)
    // A failure of a class that only a second store raises, classified by its adapter: the class's code in the stores'
    // common vocabulary, as the line names a failure of the common type. What PostgreSQL raises is named as before, by
    // the failure of the runtime it carries.
    case failure: StorageFailure if StorageFailureClass.beyondPostgres(failure.failureClass) && StorageFailure.code(failure).nonEmpty =>
      (StorageFailure.code(failure).get,StorageFailure.code(failure).get)
  }
  /** The one line of a failed start or command: its stage and the code of its cause. */
  private[chronicle] def failureLine(error: Throwable): String = {
    val (name,port,cause) = unstage(error)
    StartFailure.line("chronicle",name,StartFailure.classify(cause,known),port)
  }
  private def failure(error: Throwable): IO[ExitCode] = {
    val (_,_,cause) = unstage(error)
    IO.blocking { unobserved.settle(Some(cause)); System.err.println(failureLine(error)) }.as(ExitCode.Error)
  }
  /** IOApp's default prints the stack trace of a failure no fiber observed; one sanitized `background` line instead. */
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line("chronicle","background",StartFailure.classify(error,known),None)))
  override protected def reportFailure(error: Throwable): IO[Unit] = IO.blocking(unobserved.report(error))
  private def start(lifecycle: ArchiveLifecycle,declaration: ArchiveDeclaration,report: String => Unit): IO[Unit] = start(lifecycle,declaration,report,StoreUnits.Repeats.production)
  /** The stage `migrate`: the archive's start. A start whose unit the store refused because another writer committed
    * first (another process's start, or a serving process, on a store that cannot make the later of two wait) is made
    * again at once, a bounded number of times (StoreUnits): a refused unit left nothing, every unit of a start is
    * idempotent, and a start repeated completes what the one before left (ArchiveLifecycle); `report` receives the
    * lines of the start that succeeded alone. A start still refused, and one that fails otherwise, ends the process
    * with its one line; the next start does the rest. PostgreSQL refuses no unit so: there a start runs once. */
  private[chronicle] def start(lifecycle: ArchiveLifecycle,declaration: ArchiveDeclaration,report: String => Unit,repeats: StoreUnits.Repeats): IO[Unit] =
    stage("migrate",StoreUnits.unrefused(repeats)(IO.blocking(lifecycle.start(declaration,report))))
  /** The stage `reseed-claim-order`: one unit, made again as a start's is when the store refused it for another writer. */
  private[chronicle] def reseed(lifecycle: ArchiveLifecycle,repeats: StoreUnits.Repeats): IO[ClaimOrderReseed] =
    stage("reseed-claim-order",StoreUnits.unrefused(repeats)(IO.blocking(lifecycle.reseedClaimOrder())))
  /** A one-shot command's archive (`migrate`, `reseed-claim-order`), opened in the stage `database` and closed with the
    * command: the wiring of a process without the graph. */
  private def command(config: Config): cats.effect.Resource[IO,PostgresLifecycle.Command] =
    cats.effect.Resource.make(stage("database",IO.blocking(PostgresLifecycle.command(config))))(archive => IO.blocking(archive.close()))
  /** Before the database runtime and the graph's background work exist. */
  private def awaitDatabase(config: Config): IO[Unit] =
    stage("database-wait",IO.interruptibleMany(DatabaseWait.await(config.jdbcConfig,config.databaseStartWait,line => System.err.println("chronicle " + line))))
  /** The listen address; the config stage validates it before anything starts. */
  private def listener(config: Config): (Host,Port) =
    (Host.fromString(config.listenHost).getOrElse(throw DomainError("config","invalid listenHost")),Port.fromInt(config.listenPort).getOrElse(throw DomainError("config","invalid port")))
  private[chronicle] def background(workersEnabled: Boolean,worker: => IO[Unit]): IO[Unit] =
    if(workersEnabled) worker else IO.never[Unit]
  private def reportAccounts(s: RuntimeServices,accounts: AccountPlane): IO[Unit] = accounts.access match {
    case None => IO.blocking(s.lifecycle.activeImperativeAccounts()).flatMap { suspended =>
      IO(if(suspended>0) s.logger.warn(s"accounts.enabled is off: imperative accounts are suspended, their rows and tokens are kept; $suspended"))
    }
    case Some(access) => IO.blocking(s.lifecycle.imperativeAccountsSealedByAnotherKey(access.settings.vault.keyId)).flatMap { sealedByAnotherKey =>
      IO(if(sealedByAnotherKey>0) s.logger.warn(s"imperative accounts whose TOTP secret another key sealed need an administrator reset; $sealedByAnotherKey"))
    }
  }
  private[chronicle] def serve(config: Config,s: RuntimeServices,workersEnabled: Boolean,startLines: List[String] = Nil): IO[Nothing] = stage("accounts",s.http.accountPlane.use { accounts => for {
    _ <- reportAccounts(s,accounts)
    (host,port) = listener(config)
    _ <- stage("bind",EmberServerBuilder.default[IO].withHost(host).withPort(port).withMaxConnections(128).withMaxHeaderSize(16384).withHttpWebSocketApp(ws => s.http.routes(ws,accounts).orNotFound).build.use { server =>
      IO(unobserved.settle(None)) *> IO(s.logger.info(s"chronicle listening address=${server.address} workersEnabled=$workersEnabled")) *>
        IO(startLines.foreach(line => s.logger.info(s"chronicle start $line"))) *>
        // The configured claim order, once serving (a failed start prints only its failure line): the evidence of the mode.
        IO(s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(ClaimOrder.startLine(config)))) *>
        IO(ProviderBackoff.startLine(config).foreach(line => s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(line)))) *>
        stage("serve",background(workersEnabled,s.worker.run))
    },Some(config.listenPort))
    never <- IO.never[Nothing]
  } yield never })
}
