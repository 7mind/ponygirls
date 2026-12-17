package ponygirls.dev

import cats.effect.{Deferred, IO, Outcome, Resource}
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import distage.Lifecycle
import izumi.distage.roles.launcher.AppShutdownInitiator
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import ponygirls.auth.Secrets
import scala.concurrent.Promise
import scala.jdk.CollectionConverters.*
import scala.util.Using
import zio.{Task, ZIO}

final case class Listening(origin: String, credential: Path)

trait LocalHost[F[+_, +_]] {
  def start(name: String, port: Int, server: LocalServer): Lifecycle[[A] =>> F[Throwable, A], Listening]
}

/** A service runs on one of the shared Cats runtime's fibers, never through an IOApp process entrypoint.
  * The shutdown hook covers startup too: a signal while a later role is binding releases the earlier ones. */
private[dev] final class LocalProcess(runtime: IORuntime, shutdown: AppShutdownInitiator) extends LocalHost[zio.IO] {
  private val ended = Promise[Unit]()
  private val released = new CountDownLatch(1)
  private val hook = new Thread(() => {
    stop(Right(()))
    released.await()
  }, "ponygirls-dev-shutdown")

  private def stop(result: Either[Throwable, Unit]): Unit = {
    if (ended.tryComplete(result.toTry)) shutdown.releaseAwaitLatch()
  }

  private[dev] def install(): Unit = Runtime.getRuntime.addShutdownHook(hook)
  private[dev] def close(): Unit = {
    try {
      try Runtime.getRuntime.removeShutdownHook(hook) catch { case _: IllegalStateException => () }
      runtime.shutdown()
    } finally released.countDown()
    // A listener that exited after readiness must also fail the command, not just stop its peers.
    ended.future.value.foreach(_.get)
  }

  private def supervise(name: String, port: Int, server: LocalServer): Resource[IO, Listening] = for {
    home <- LocalProcess.directory(name)
    settings <- Resource.eval(IO(new LocalSettings(port, home, Secrets.generate())))
    credential <- Resource.eval(IO.blocking {
      val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      Files.writeString(Files.createFile(home.resolve("secret"), privateFile), settings.secret + "\n")
    })
    bound <- Resource.eval(Deferred[IO, Unit])
    closing <- Resource.eval(Deferred[IO, Unit])
    _ <- Resource.make {
      IO.defer(server.serve(settings, bound.complete(()).void)).guaranteeCase { outcome =>
        closing.tryGet.flatMap {
          case Some(_) => IO.unit
          case None => IO {
            val reason = outcome match {
              case Outcome.Succeeded(_) => "returned unexpectedly"
              case Outcome.Canceled() => "was cancelled unexpectedly"
              case Outcome.Errored(error) => s"failed (${error.getClass.getName})"
            }
            stop(Left(new IllegalStateException(s"$name on ${settings.origin} $reason")))
          }
        }
      }.attempt.start
    }(fiber => closing.complete(()).void *> fiber.cancel)
    // A listener that became ready must be able to stop waiting without completing the shared promise.
    _ <- Resource.eval(IO.race(bound.get, IO.fromFutureCancelable(IO.pure((ended.future, IO.unit)))).flatMap {
      case Left(_) => IO.unit
      case Right(_) => IO.raiseError(new IllegalStateException("shutdown during startup"))
    })
  } yield Listening(settings.origin, credential)

  def start(name: String, port: Int, server: LocalServer): Lifecycle[Task, Listening] = Lifecycle.makePair {
    ZIO.fromFuture(_ => supervise(name, port, server).allocated.unsafeToFuture()(using runtime)).map { (listening, close) =>
      (listening, ZIO.fromFuture(_ => close.unsafeToFuture()(using runtime)))
    }
  }
}

private[dev] object LocalProcess {
  def managed(shutdown: AppShutdownInitiator): Lifecycle[Task, LocalProcess] = Lifecycle.make[Task, LocalProcess](ZIO.attempt {
    val runtime = IORuntime.builder().setFailureReporter { error =>
      System.err.println(s"ponygirls-dev: background failure (${error.getClass.getName})")
    }.build()
    val host = new LocalProcess(runtime, shutdown)
    try { host.install(); host } catch { case failure: Throwable => host.close(); throw failure }
  })(host => ZIO.attemptBlocking(host.close()))

  private def directory(name: String): Resource[IO, Path] = Resource.make(IO.blocking {
    val privateDir = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    Files.createTempDirectory(s"ponygirls-$name-", privateDir)
  })(root => IO.blocking {
    // Only the fresh private tree, without following symbolic links.
    Using.resource(Files.walk(root))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  })
}
