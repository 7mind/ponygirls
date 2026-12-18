package ponygirls.runtime

import cats.effect.{ExitCode, IO}
import distage.ModuleDef
import distage.plugins.PluginConfig
import izumi.distage.roles.launcher.AppShutdownInitiator
import izumi.distage.testkit.model.TestConfig
import izumi.fundamentals.platform.cli.model.EntrypointArgs
import java.util.concurrent.{CancellationException, TimeoutException}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.testkit.BackendSpec
import scala.concurrent.Promise
import scala.concurrent.duration.*
import zio.ZIO

final class ControlledCommand extends ServerCommand with AppShutdownInitiator {
  val started = Promise[Unit]()
  val stopped = Promise[Unit]()
  val cancellations = new AtomicInteger
  val releases = new AtomicInteger

  def releaseAwaitLatch(): Unit = { stopped.trySuccess(()); () }
  def reportFailure(error: Throwable): Unit = throw error
  def execute(args: List[String]): IO[ExitCode] = (args match {
    case List("held") => (IO(started.success(())) *> IO.never[ExitCode]).timeout(10.seconds).onCancel(IO(cancellations.incrementAndGet()).void)
    case List("error") => IO.raiseError(new CancellationException)
    case List(status) => IO(ExitCode(status.toInt))
    case _ => IO.raiseError(new AssertionError("one argument required"))
  }).guarantee(IO(releases.incrementAndGet()).void)
}

final class ServerLifecycleSpec extends BackendSpec {
  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.const(List(ProcessPlugin)),
    moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
      make[ControlledCommand]
      make[ServerCommand].using[ControlledCommand]
      make[AppShutdownInitiator].using[ControlledCommand]
    }
  )

  private def await(signal: Promise[Unit]): zio.Task[Unit] =
    ZIO.fromFuture(_ => signal.future).timeoutFail(new TimeoutException("command signal was not delivered"))(zio.Duration.fromSeconds(10))

  "the process hook" should {
    "wait for cleanup without converting signal cancellation into a startup failure" in { (process: CatsProcess, command: ControlledCommand) =>
      for {
        running <- process.execute(List("held")).fork
        _ <- await(command.started)
        _ <- ZIO.attemptBlocking(process.shutdown())
        _ <- assertIO(command.cancellations.get() == 1 && command.releases.get() == 1)
        _ <- running.join
      } yield ()
    }
    "propagate a cancellation exception raised by the command without a signal" in { (process: CommandProcess[zio.IO]) =>
      process.execute(List("error")).either.flatMap(result => assertIO(result.left.exists(_.isInstanceOf[CancellationException])))
    }
  }

  "the serving role" should {
    "cancel the command and await its finalizers on early release" in { (role: Serving[zio.IO], command: ControlledCommand) =>
      role.start(EntrypointArgs.empty.copy(freeArgs = Vector("held"))).use(_ => await(command.started)) *>
        assertIO(command.cancellations.get() == 1 && command.releases.get() == 1)
    }
    "wake the host on a failed command without losing the exit code" in { (role: Serving[zio.IO], command: ControlledCommand) =>
      val status = 42
      for {
        result <- role.start(EntrypointArgs.empty.copy(freeArgs = Vector(status.toString))).use(_ => await(command.stopped)).exit
        _ <- assertIO(result.causeOption.exists(_.squash match {
          case reported: CatsProcess.Reported => reported.status.code == status
          case _ => false
        }))
        _ <- assertIO(command.releases.get() == 1 && command.cancellations.get() == 0)
      } yield ()
    }
  }
}
