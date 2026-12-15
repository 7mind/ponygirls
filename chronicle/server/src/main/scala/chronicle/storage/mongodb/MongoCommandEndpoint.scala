package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{PostgresLifecycle, TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoInventory, MongoLimits}
import ponygirls.runtime.DatabaseWait
import scala.concurrent.duration.*

/** Use the default installed families. `inspect` exposes no import operation; `open` hands the command the one live
  * importer that made the observation, so that the command never selects a second connection by URI. */
private[chronicle] object MongoCommandEndpoint {
  import TransferCommandBindings.{FilesOpener, FilesPlacement, Native, NativeRequest, ObservedTarget, Opener, observedTarget, sanitized}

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

  private[mongodb] def deployment(request: NativeRequest): MongoTransfer.Deployment =
    deployment(request, PostgresLifecycle.transferReleaseLayout, PostgresLifecycle.searchFillSchema._2)

  /** The deployment of the layouts from `released` to `current`: a completed transfer of any of them is served, one in flight only at `current`. */
  private[mongodb] def deployment(request: NativeRequest, released: Int, current: Int): MongoTransfer.Deployment = {
    require(released <= current, "the release layout is not above the current one")
    val expected = request.authority.bindings
    MongoTransfer.Deployment((released to current).toSet, expected.deployment,
      expected.accountKeyIdentity, expected.adoption, expected.policy, request.authority.declaration.users,
      request.authority.keyId, request.authority.defaultIndexing.enabled, request.authority.declaration.profiles)
  }

  /** The observation alone: the importer is closed when the resource is released. */
  def inspect(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest): Resource[IO, ObservedTarget] =
    open(endpoint, waitFor, request).map(_.observed)

  /** The placement a request names, against the entrance it reaches. The Store entrance is never given a Files request (the header
    * of a resumed one, or the authority's own placement, names a root), and the Files entrance admits only the root it was
    * given: the header of a resumed request names THAT root. A fresh request names no header; its manifest is compared at preflight. */
  private def placed(request: NativeRequest, files: Option[FilesPlacement]): Unit = {
    val named = request.frozen.map(_.header.placement).toVector :+ request.authority.bindings.placement
    named.foreach {
      case Placement.Files(root) => files match {
        case None => throw TransferFailure(Refusal.Placement)
        case Some(held) => if (root != held.pin) throw TransferFailure(Refusal.RootAuthority)
      }
      case Placement.Store =>
    }
    // A frozen Store header is not a Files archive, whichever entrance asked for it.
    if (files.nonEmpty && request.frozen.exists(_.header.placement == Placement.Store)) throw TransferFailure(Refusal.Placement)
  }

  /** The observation of a Files target, with the checks of `observedTarget` that name a placement for a Files reservation. */
  private def observedFiles(request: NativeRequest, observed: TargetId, database: String, standing: TargetStanding, pin: RootBinding): ObservedTarget = {
    def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
    check(observed.backend == Backend.MongoDB && observed.database == database && request.frozen.forall(_.request.successor == observed), Refusal.TargetChanged)
    def reservation(r: Reservation): Unit = {
      check(r.target == observed && r.id == request.freeze && request.frozen.forall(_ == r.frozen), Refusal.WrongReservation)
      check(r.frozen.header.archive == request.archive && r.frozen.header.freeze == request.freeze.value, Refusal.SourceChanged)
      check(r.placement == Placement.Files(pin), Refusal.Placement)
    }
    standing match {
      case TargetStanding.Empty(inventory) => check(inventory.head.target == observed, Refusal.TargetChanged); inventory.requireEmpty()
      case TargetStanding.Occupied => throw TransferFailure(Refusal.TargetOccupied)
      case TargetStanding.Reserved(r, _) => reservation(r)
      case TargetStanding.Disabled(w) => check(w.target == observed && w.id == request.freeze, Refusal.WrongReservation)
      case TargetStanding.Verified(w) => reservation(w.reservation)
      case TargetStanding.Complete(w) => reservation(w.retirement.reservation); check(w.head.target == observed, Refusal.TargetChanged)
    }
    new ObservedTarget(observed, standing)
  }

  /** The way a release opens a MongoDB target; registering it is the release's decision, not this object's. */
  val opener: Opener = (target, request) => target match {
    case TransferCommandConfig.Target.Mongo(endpoint, waitFor) => open(endpoint, waitFor, request)
    case _ => Resource.eval(IO.raiseError(TransferFailure(Refusal.TargetChanged)))
  }

  /** The way a release opens a MongoDB target for a file-placed archive; registering it is the release's decision, not this object's. */
  val filesOpener: FilesOpener = new FilesOpener {
    def open(target: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = target match {
      case TransferCommandConfig.Target.Mongo(endpoint, waitFor) => openFiles(endpoint, waitFor, request, files)
      case _ => Resource.eval(IO.raiseError(TransferFailure(Refusal.TargetChanged)))
    }
  }

  /** The Files entrance: the pin and the loan are REQUIRED, and the importer it delivers can admit only that root's archive. */
  def openFiles(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
    native(endpoint, waitFor, request, Some(files))

  /** Observe the target and, only when its standing is one the request can continue from, deliver its importer. A
    * saved reservation, verification or completion is delivered after its own read-only check (MongoTransfer). */
  def open(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest): Resource[IO, Native] = native(endpoint, waitFor, request, None)

  private def native(endpoint: MongoEndpoint, waitFor: FiniteDuration, request: NativeRequest, files: Option[FilesPlacement]): Resource[IO, Native] = {
    val limits = MongoLimits.production
    val expected = deployment(request)
    def inventory(budgets: MongoLimits) = IO.interruptibleMany(MongoInventory.read(endpoint, budgets)).adaptError {
      case e: MongoFailure if e.server.contains(NamespaceNotFound) => TransferFailure(Refusal.TargetChanged)
    }
    def identity(found: MongoInventory.Database): Option[TargetId] =
      found.runtime.flatMap(_.uuid).map(TargetId(_, endpoint.database, Backend.MongoDB))
    for {
      // Before anything is observed or opened: the entrance and the placement of the request agree.
      _ <- Resource.eval(sanitized(IO(placed(request, files))))
      // Do not install even a genesis at a replacement database named by a resumed invocation.
      before <- Resource.eval(sanitized(awaitInventory(waitFor, limits)(inventory)))
      _ <- Resource.eval(IO(request.frozen.foreach { f =>
        if (!identity(before).contains(f.request.successor)) throw TransferFailure(Refusal.TargetChanged)
      }))
      importer <- files.fold(MongoTransfer.open(endpoint, limits, expected, request.bounds))(held =>
        MongoTransfer.openFiles(endpoint, limits, expected, request.bounds, MongoTransfer.Seam.none, held))
      result <- Resource.eval(sanitized(for {
        standing <- importer.standing(Some(request.freeze))
        // Observe the collection incarnation from the actual catalogue, not a stored reservation or the URI.
        found <- inventory(limits)
        id <- IO(identity(found).getOrElse(throw TransferFailure(Refusal.TargetOccupied)))
        seen <- IO(files.fold(observedTarget(request, id, Backend.MongoDB, endpoint.database, standing))(held =>
          observedFiles(request, id, endpoint.database, standing, held.pin)))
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
