package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{PostgresLifecycle, TransferCommandBindings}
import chronicle.storage.transfer.*
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoInventory, MongoLimits}
import scala.concurrent.duration.FiniteDuration

/** Use the default installed families. No import operation is exposed to the command. */
private[chronicle] object MongoCommandEndpoint {
  import TransferCommandBindings.{NativeRequest, ObservedTarget, observedTarget, sanitized}

  private val NamespaceNotFound = 26

  private[chronicle] def awaitInventory[A](waitFor: FiniteDuration, limits: MongoLimits)(read: MongoLimits => IO[A]): IO[A] =
    read(limits).timeout(waitFor)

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
