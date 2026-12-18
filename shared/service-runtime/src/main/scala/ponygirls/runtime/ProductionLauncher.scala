package ponygirls.runtime

import cats.effect.{ExitCode, IO}
import distage.{Activation, ClassConstructor, Lifecycle, Module, ModuleDef, Tag, TagKK}
import distage.StandardAxis.World
import distage.config.AppConfig
import distage.plugins.PluginConfig
import izumi.distage.plugins.PluginDef
import izumi.distage.roles.RoleAppMain
import izumi.distage.roles.launcher.{AppFailureHandler, AppShutdownInitiator, AppShutdownStrategy}
import izumi.distage.roles.model.{RoleDescriptor, RoleService, RoleTask}
import izumi.distage.roles.model.definition.RoleModuleDef
import izumi.functional.bio.{Error2, F, Fork2, IO2, Primitives2}
import izumi.fundamentals.platform.cli.model.{EntrypointArgs, RoleAppArgs, RoleArgs}
import izumi.logstage.api.logger.LogRouter
import logstage.{IzLogger, LogIO2}
import scala.concurrent.Promise
import zio.{Task, ZIO}

/** The Cats resource boundary of one executable. One instance per command, including its failure reporter. */
trait ServerCommand {
  def execute(args: List[String]): IO[ExitCode]
  def reportFailure(error: Throwable): Unit
}

private[runtime] trait CommandProcess[F[+_, +_]] {
  def execute(args: List[String]): F[Throwable, Unit]
}

private[runtime] final class Maintenance[F[+_, +_]: Error2](process: CommandProcess[F], log: LogIO2[F])
  extends RoleTask[[A] =>> F[Throwable, A]] {
  def start(params: EntrypointArgs): F[Throwable, Unit] =
    log.debug("Starting maintenance command") *> process.execute(params.freeArgs.toList)
}
private[runtime] object Maintenance extends RoleDescriptor { final val id = "maintenance" }

private[runtime] final class Serving[F[+_, +_]: IO2: Fork2: Primitives2](process: CommandProcess[F], stop: AppShutdownInitiator, log: LogIO2[F])
  extends RoleService[[A] =>> F[Throwable, A]] {
  def start(params: EntrypointArgs): Lifecycle[[A] =>> F[Throwable, A], Unit] = {
    val serve = log.debug("Starting listener") *> process.execute(params.freeArgs.toList)
    // A failed bind or worker wakes the launcher. Publish completion before waking it so release
    // joins that result, but interrupts a still-running command if the scope itself closes first.
    Lifecycle.makePair[[A] =>> F[Throwable, A], Unit](for {
      finished <- F.mkRef(false)
      fiber <- F.fork(serve.guarantee(finished.set(true) *> F.sync(stop.releaseAwaitLatch())))
    } yield ((), finished.get.flatMap(done => if (done) fiber.join else fiber.interrupt)))
  }
}
private[runtime] object Serving extends RoleDescriptor { final val id = "serve" }

private[runtime] object ProcessPlugin extends PluginDef {
  def roles[F[+_, +_]: TagKK]: RoleModuleDef = new RoleModuleDef {
    makeRole[Maintenance[F]]
    makeRole[Serving[F]]
  }
  include(roles[zio.IO])
  make[CatsProcess].fromResource[CatsProcess.Managed]
  make[CommandProcess[zio.IO]].using[CatsProcess]
}

/** Translate only the process lifetime. Paths, options, the JSON configuration and command refusal
  * diagnostics belong to the executable, not to the distage CLI or its HOCON/environment overrides. */
abstract class ProductionLauncher[C <: ServerCommand: Tag: ClassConstructor](service: String, serving: Set[String])
  extends RoleAppMain.LauncherBIO[zio.IO] {
  protected def commandBindings: Module = Module.empty
  private val production = Activation(World -> World.Real)
  private object Commands extends PluginDef {
    include(commandBindings)
    make[C]
    make[ServerCommand].using[C]
  }

  final override protected def pluginConfig: PluginConfig = PluginConfig.const(List(Commands, ProcessPlugin))

  /** In-process callers already own the runtime and signal handling. */
  protected final def withCommand[A](use: C => IO[A]): IO[A] = IO.defer(CatsIOInjector().produceGet[C](Commands, production).use(use))
  final def run(args: List[String]): IO[ExitCode] = withCommand(_.execute(args))

  override protected def roleAppBootOverrides(argv: RoleAppMain.ArgV): Module = super.roleAppBootOverrides(argv) ++ new ModuleDef {
    val role = if (argv.args.headOption.exists(serving)) Serving.id else Maintenance.id
    val params = EntrypointArgs.empty.copy(freeArgs = argv.args.toVector)
    make[RoleAppArgs].fromValue(RoleAppArgs(EntrypointArgs.empty, Vector(RoleArgs(role, params))))
    make[AppConfig].fromValue(AppConfig.empty)
    make[Activation].named("roleapp").fromValue(production)
    // Boot banners, graph diagnostics and raw arguments cannot go to the server's protocol streams.
    make[IzLogger].named("early").fromValue(IzLogger.NullLogger)
    make[LogRouter].fromValue(LogRouter.nullRouter)
  }

  override protected def shutdownStrategy: AppShutdownStrategy[Task] = new AppShutdownStrategy.BIOShutdownStrategy[zio.IO] {
    private val stopped = Promise[Unit]()
    override def awaitShutdown(logger: IzLogger): Task[Unit] = ZIO.fromFuture(_ => stopped.future)
    override def releaseAwaitLatch(): Unit = { stopped.trySuccess(()); () }
  }

  // ZIO installs its own hook before the command graph exists. The JVM can refuse registration
  // during signal shutdown. Removing a never-registered hook probes that state without changing it.
  private def shutdownInProgress: Boolean = try {
    Runtime.getRuntime.removeShutdownHook(new Thread())
    false
  } catch { case _: IllegalStateException => true }

  override protected def earlyFailureHandler(args: RoleAppMain.ArgV): AppFailureHandler = new AppFailureHandler {
    def onError(error: Throwable): Unit = error match {
      case reported: CatsProcess.Reported => System.exit(reported.status.code)
      case failure: zio.FiberFailure if failure.getCause.isInstanceOf[IllegalStateException] && shutdownInProgress => ()
      case _: IllegalStateException if shutdownInProgress => ()
      case failure =>
        System.err.println(StartFailure.line(service, "wiring", StartFailure.classify(failure, PartialFunction.empty), None))
        System.exit(ExitCode.Error.code)
    }
  }
}
