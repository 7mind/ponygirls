package ponygirls.runtime

import cats.effect.{ExitCode, IO}
import cats.effect.unsafe.IORuntime
import distage.Lifecycle
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.{Await, ExecutionContext, Future, Promise}
import scala.concurrent.duration.Duration
import scala.util.control.NonFatal
import zio.{Task, ZIO}

/** One conversion per process, not per request. The shutdown hook also covers cancellation during
  * acquisition, before the service installs any listener-specific graceful signal handlers. */
private[runtime] final class CatsProcess private (command: ServerCommand, runtime: IORuntime) extends CommandProcess[zio.IO] {
  private val cancel = Promise[() => Future[Unit]]()
  private lazy val cancelled = cancel.future.flatMap(stop => stop())(using ExecutionContext.parasitic)
  private val terminating = new AtomicBoolean
  private[runtime] def shutdown(): Unit = {
    terminating.set(true)
    Await.result(cancelled, Duration.Inf)
  }
  private val hook = new Thread(() => {
    try shutdown()
    catch { case NonFatal(error) => command.reportFailure(error) }
  }, "server-command-shutdown")

  def execute(args: List[String]): Task[Unit] = ZIO.uninterruptibleMask { restore =>
    ZIO.attempt {
      Runtime.getRuntime.addShutdownHook(hook)
      val (result, stop) = IO.defer(command.execute(args)).unsafeToFutureCancelable()(using runtime)
      cancel.success(stop)
      result
    }.flatMap { result =>
      restore(ZIO.fromFuture(_ => result)).onInterrupt(ZIO.fromFuture(_ => cancelled).orDie).foldZIO(
        {
          // The JVM owns the signal exit. Another hook may still be draining when cancellation arrives.
          case _: CancellationException if terminating.get() => ZIO.unit
          case failed => ZIO.fail(failed)
        },
        status => if (status == ExitCode.Success) ZIO.unit else ZIO.fail(new CatsProcess.Reported(status))
      )
    }
  }

  private def close(): Unit = {
    cancel.trySuccess(() => Future.unit)
    try Await.result(cancelled, Duration.Inf)
    finally {
      try Runtime.getRuntime.removeShutdownHook(hook)
      catch { case _: IllegalStateException => () } // JVM shutdown is already waiting on the same cancellation.
      runtime.shutdown()
    }
  }
}

private[runtime] object CatsProcess {
  final class Reported(val status: ExitCode) extends RuntimeException with scala.util.control.NoStackTrace

  final class Managed(command: ServerCommand) extends Lifecycle.Make[Task, CatsProcess](ZIO.attempt {
    new CatsProcess(command, IORuntime.builder().setFailureReporter(command.reportFailure).build())
  })(host => ZIO.attemptBlocking(host.close()))
}
