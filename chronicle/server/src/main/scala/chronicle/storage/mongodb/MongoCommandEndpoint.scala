package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{PostgresLifecycle, TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.transfer.*
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoInventory, MongoLimits}
import ponygirls.runtime.DatabaseWait
import scala.concurrent.duration.*

/** Use the default installed families. `inspect` exposes no import operation; `open` hands the command the one live
  * importer that made the observation, so that the command never selects a second connection by URI. */
private[chronicle] object MongoCommandEndpoint {
  import TransferCommandBindings.{Native, NativeRequest, ObservedTarget, Opener, observedTarget, sanitized}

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

  private[mongodb] def deployment(request: NativeRequest): MongoTransfer.Deployment = {
    val expected = request.authority.bindings
    MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), expected.deployment,
      expected.accountKeyIdentity, expected.adoption, expected.policy, request.authority.declaration.users,
      request.authority.keyId, request.authority.defaultIndexing.enabled, request.authority.declaration.profiles)
  }

  /** The observation alone: the importer is closed when the resource is released. */
  def inspect(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest): Resource[IO, ObservedTarget] =
    open(endpoint, waitFor, request).map(_.observed)

  /** The way a release opens a MongoDB target; registering it is the release's decision, not this object's. */
  val opener: Opener = (target, request) => target match {
    case TransferCommandConfig.Target.Mongo(endpoint, waitFor) => open(endpoint, waitFor, request)
    case _ => Resource.eval(IO.raiseError(TransferFailure(Refusal.TargetChanged)))
  }

  /** STUB of the red commit: no Files entrance yet. */
  val filesOpener: TransferCommandBindings.FilesOpener = (_, _, _) => Resource.eval(IO.raiseError(TransferFailure(Refusal.Placement)))
  def openFiles(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest, files: TransferCommandBindings.FilesPlacement): Resource[IO, Native] =
    Resource.eval(IO.raiseError(TransferFailure(Refusal.Placement)))

  /** Observe the target and, only when its standing is one the request can continue from, deliver its importer. A
    * saved reservation, verification or completion is delivered after its own read-only check (MongoTransfer). */
  def open(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest): Resource[IO, Native] = {
    val limits = MongoLimits.production
    val expected = deployment(request)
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
      importer <- MongoTransfer.open(endpoint, limits, expected, request.bounds)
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
        // No reserve here: on a concurrent loss of the reservation it has a write path. A saved standing is
        // delivered only after the importer's own read-only check of it.
        checked <- standing match {
          case TargetStanding.Reserved(reservation, progress) => importer.checkedReopen(reservation, progress).map { (target, reopened) =>
            (target, reopened == standing)
          }
          case TargetStanding.Verified(witness) => importer.checkedVerified(witness).map((_, true))
          case TargetStanding.Complete(witness) => importer.checkedComplete(witness).map((_, true))
          case _ => IO.pure((id, true))
        }
        _ <- IO(if (checked._1 != id || !checked._2) throw TransferFailure(Refusal.TargetChanged))
      } yield new Native(seen, importer)))
    } yield result
  }
}
