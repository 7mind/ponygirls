package ponygirls.runtime

import cats.effect.IO
import distage.{Identity, Injector, Module, ModuleDef, Tag}
import izumi.functional.bio.{Applicative2, Error2, Monad2}
import scala.util.Try

/** Interpret BIO on the same fiber as the cats-effect routes and storage. Only declared errors are values;
  * failures of the underlying IO and cancellation must not be handled by a domain `catchAll`. */
type CheckedIO[+E, +A] = IO[Either[E, A]]

object CheckedModule extends ModuleDef {
  make[Error2[CheckedIO]].from[CheckedIOError]
  make[Monad2[CheckedIO]].using[Error2[CheckedIO]]
  make[Applicative2[CheckedIO]].using[Error2[CheckedIO]]

  /** Pure constructor graphs only. Clients, stores and gates are supplied and owned by the outer scope. */
  def wire[A: Tag](module: Module): A = Injector[Identity]().produceGet[A](module ++ this).use(identity)
}

final class CheckedIOError extends Error2[CheckedIO] {
  def pure[A](a: A): CheckedIO[Nothing, A] = IO.pure(Right(a))
  def fail[E](error: => E): CheckedIO[E, Nothing] = IO(Left(error))
  def flatMap[E, A, B](io: CheckedIO[E, A])(next: A => CheckedIO[E, B]): CheckedIO[E, B] =
    io.flatMap(_.fold(error => IO.pure(Left(error)), next))
  def catchAll[E, A, E2](io: CheckedIO[E, A])(handle: E => CheckedIO[E2, A]): CheckedIO[E2, A] =
    io.flatMap(_.fold(handle, value => IO.pure(Right(value))))
  def guarantee[E, A](io: CheckedIO[E, A], cleanup: CheckedIO[Nothing, Unit]): CheckedIO[E, A] = io.guarantee(cleanup.void)
  def fromEither[E, A](effect: => Either[E, A]): CheckedIO[E, A] = IO(effect)
  def fromOption[E, A](error: => E)(effect: => Option[A]): CheckedIO[E, A] = IO(effect.toRight(error))
  def fromTry[A](effect: => Try[A]): CheckedIO[Throwable, A] = IO(effect.toEither)
  def fromAttempt[A](effect: => A): CheckedIO[Throwable, A] = IO(effect).attempt
}
