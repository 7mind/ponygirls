package ponygirls.retrieval

import cats.effect.IO
import distage.{Injector, Module, ModuleDef, Tag}
import izumi.functional.bio.Error2
import ponygirls.runtime.{CheckedIO, CheckedIOError}

/** A service's existing reporting callback. A lost line is advisory, never a lost minute or answer. */
private[retrieval] trait ModelLog[F[+_, +_]] {
  def report(line: String): F[ModelLog.Lost.type, Unit]
}
private[retrieval] object ModelLog {
  case object Lost
  def callback(send: String => IO[Unit]): ModelLog[CheckedIO] =
    line => IO.defer(send(line)).attempt.map(_.left.map(_ => Lost))
}

/** The mounting services supply their already-open clients and stores after adoption. Their constructor
  * boundaries wire only resource-free components, once per mounted plane or background loop. Neither a
  * request nor an iteration builds a graph. The mounting service still owns every resource. */
private[retrieval] object ModelModule {
  def wire[A: Tag](module: Module): A = Injector().produceGet[A](module ++ new ModuleDef {
    make[Error2[CheckedIO]].from[CheckedIOError]
  }).use(value => value)
}
