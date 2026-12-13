package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{PostgresLifecycle, TransferCommandBindings}
import chronicle.storage.transfer.*
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoInventory, MongoLimits}
import ponygirls.runtime.DatabaseWait
import scala.concurrent.duration.*

/** Use the default installed families. No import operation is exposed to the command. */
private[chronicle] object MongoCommandEndpoint {
  import TransferCommandBindings.{NativeRequest, ObservedTarget, observedTarget, sanitized}

  private val NamespaceNotFound = 26

  /** Only the read-only readiness observation can retry, and only on a transient primary failure. */
  private[chronicle] def awaitInventory[A](waitFor: FiniteDuration, limits: MongoLimits)(read: MongoLimits => IO[A]): IO[A] =
    IO.monotonic.flatMap { start =>
      val deadline = start + waitFor
      def expired: IO[A] = IO.raiseError(TransferFailure(Refusal.Interrupted))
      def poll: IO[A] = IO.monotonic.flatMap { now =>
        val remaining = deadline - now
        if (remaining < DatabaseWait.minimumAttempt) IO.sleep(remaining.max(Duration.Zero)) *> expired
        else {
          val wholeMillis = remaining.toMillis.millis
          val budgets = limits.copy(connect = limits.connect.min(wholeMillis), selection = limits.selection.min(wholeMillis))
          read(budgets).timeoutTo(remaining, expired).attempt.flatMap {
            case Right(value) => IO.monotonic.flatMap(at => if (at <= deadline) IO.pure(value) else expired)
            case Left(e: MongoFailure) if e.kind == MongoFailure.Kind.Unavailable =>
              IO.monotonic.flatMap { after =>
                IO.sleep(DatabaseWait.interval.min((deadline - after).max(Duration.Zero))) *> poll
              }
            case Left(error) => IO.raiseError(error)
          }
        }
      }
      poll
    }

  def inspect(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest): Resource[IO, ObservedTarget] = {
    val limits = MongoLimits.production
    val expected = request.authority.bindings
    val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), expected.deployment,
      expected.accountKeyIdentity, expected.adoption, expected.policy, request.authority.declaration.users,
      request.authority.keyId, request.authority.defaultIndexing.enabled, request.authority.declaration.profiles)
    def inventory(budgets: MongoLimits) = IO.interruptibleMany(MongoInventory.read(endpoint, budgets)).adaptError {
      case e: MongoFailure if e.server.contains(NamespaceNotFound) => TransferFailure(Refusal.TargetChanged)
    }
    def identity(found: MongoInventory.Database): Option[TargetId] =
      found.runtime.flatMap(_.uuid).map(TargetId(_, endpoint.database, Backend.MongoDB))
    for {
      // Do not install even a genesis at a replacement database named by a resumed invocation.
      before <- Resource.eval(sanitized(awaitInventory(waitFor, limits)(inventory)))
      _ <- Resource.eval(IO(request.frozen.foreach { f =>
        if (!identity(before).contains(f.request.successor)) throw TransferFailure(Refusal.TargetChanged)
      }))
      importer <- MongoTransfer.open(endpoint, limits, deployment, request.bounds)
      result <- Resource.eval(sanitized(for {
        standing <- importer.standing(Some(request.freeze))
        // Observe the collection incarnation from the actual catalogue, not a stored reservation or the URI.
        found <- inventory(limits)
        id <- IO(identity(found).getOrElse(throw TransferFailure(Refusal.TargetOccupied)))
        seen <- IO(observedTarget(request, id, Backend.MongoDB, endpoint.database, standing))
        opened <- importer.targetId
        _ <- IO {
          if (opened != id || identity(before).exists(_ != id)) throw TransferFailure(Refusal.TargetChanged)
        }
        // `standing` has no reservation inventory proof; `journal` is not that proof either. Do not
        // call reserve to obtain one: on a concurrent loss of the reservation it has a write path.
        _ <- standing match {
          case _: TargetStanding.Reserved | _: TargetStanding.Verified | _: TargetStanding.Complete =>
            IO.raiseError(TransferFailure(Refusal.NotReady))
          case _ => IO.unit
        }
      } yield seen))
    } yield result
  }
}
