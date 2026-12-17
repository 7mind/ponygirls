package reins.http

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import distage.Lifecycle
import izumi.functional.bio.{Async2, F, IO2, UnsafeRun2}

/** The shared account server runs on Cats Effect. Keep its runtime and cancellation here. */
trait Boundary[F[+_, +_]] {
  def serve[A](effect: F[Throwable, A]): IO[A]
  def manage[A](resource: Resource[IO, A]): Lifecycle[F[Throwable, _], A]
}
object Boundary {
  final class Runtime[F[+_, +_]: IO2] extends Lifecycle.Make[F[Throwable, _], IORuntime](
    F.syncThrowable(IORuntime.builder().build())
  )(runtime => F.sync(runtime.shutdown()))

  final class Live[F[+_, +_]: Async2](runner: UnsafeRun2[F], runtime: IORuntime) extends Boundary[F] {
    def serve[A](effect: F[Throwable, A]): IO[A] = IO.async { callback => IO {
      val running = runner.unsafeRunAsyncInterruptible(effect)(exit => callback(exit.toThrowableEither))
      Some(IO.async_[Unit](done => runner.unsafeRunAsync[Nothing, Unit](running.interrupt)(exit => done(exit.toThrowableEither))))
    }}

    private def evaluate[A](effect: IO[A]): F[Throwable, A] =
      F.async(cb => effect.unsafeRunAsync(cb)(using runtime))

    def manage[A](resource: Resource[IO, A]): Lifecycle[F[Throwable, _], A] =
      Lifecycle.makePair[F[Throwable, _], A](evaluate(resource.allocated).map((value, release) => (value, evaluate(release))))
  }
}
