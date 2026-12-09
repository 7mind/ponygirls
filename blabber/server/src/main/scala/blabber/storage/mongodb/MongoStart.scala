package blabber.storage.mongodb

import cats.effect.IO
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoLimits, MongoStore}
import ponygirls.runtime.RuntimeFailure
import scala.concurrent.duration.*

private[blabber] object MongoStart {
  private val Interval = 1.second
  private val WaitTimeout = "database-wait-timeout"

  /** A read from the primary is enough; an empty database is ready too. No writes or layouts during the wait. */
  def await(endpoint: MongoEndpoint, bound: FiniteDuration, application: String, report: String => Unit): IO[Unit] =
    MongoStore.resource(endpoint, MongoLimits.production, application).use { store =>
      def loop(start: FiniteDuration, waited: Boolean): IO[Unit] =
        IO.interruptibleMany(store.direct.prepared).attempt.flatMap {
          case Right(_) => if (waited) IO.monotonic.flatMap(now => IO(report(s"database-wait ready seconds=${(now - start).toSeconds}"))) else IO.unit
          case Left(failure: MongoFailure) if failure.kind == MongoFailure.Kind.Unavailable =>
            (if (waited) IO.unit else IO(report(s"database-wait code=${failure.code}"))) *> IO.sleep(Interval) *> IO.defer(loop(start, waited = true))
          case Left(error) => IO.raiseError(error)
        }
      IO.monotonic.flatMap(loop(_, waited = false))
    }.timeoutTo(bound, IO.raiseError(RuntimeFailure(WaitTimeout)))
}
