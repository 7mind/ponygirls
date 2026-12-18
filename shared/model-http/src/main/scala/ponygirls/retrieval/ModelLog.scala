package ponygirls.retrieval

import cats.effect.IO
import ponygirls.runtime.CheckedIO

/** A service's existing reporting callback. A lost line is advisory, never a lost minute or answer. */
private[retrieval] trait ModelLog[F[+_, +_]] {
  def report(line: String): F[ModelLog.Lost.type, Unit]
}
private[retrieval] object ModelLog {
  case object Lost
  def callback(send: String => IO[Unit]): ModelLog[CheckedIO] =
    line => IO.defer(send(line)).attempt.map(_.left.map(_ => Lost))
}
