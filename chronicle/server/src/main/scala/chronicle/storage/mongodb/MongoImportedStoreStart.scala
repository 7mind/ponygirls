package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{DomainError, EmbeddingResolution, IndexProfileCatalog, PostgresLifecycle, TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.transfer.{Complete, FreezeId, Refusal, Sequence, TargetStanding, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement}
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoLimits, MongoStore}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import ponygirls.retrieval.{AdoptedManifest, Adoption, ManifestSource, RetrievalError}

/** The checked, READ-ONLY start of a completed Store import into the MongoDB store (dark: nothing calls it yet, and no
  * launcher selects it). `MongoDeclaredBootstrap` refuses every transfer standing and `MongoTransferJournal.guard` admits a
  * mode string and a layout number; this is the one entrance that proves that ONE particular completed transfer
  * (PostgreSQL to MongoDB, the upload bytes in the database) can be reopened, and only then lends one joined handle.
  *
  * '''It writes nothing, on success or on refusal''': no DDL, no genesis, no rule binding, no receipt, no adoption, no
  * repair, no account projection. A Files reservation, a hand-off or file residue is refused without opening a directory
  * (a disk placement in the settings is refused before the database is contacted).
  *
  * '''Two steps''' (as the declared start's `observe` and `start`):
  *  - [[probe]] reads what the database itself holds: the saved adoption, and an opaque [[Occurrence]] of the completion.
  *  - [[start]] proves THAT occurrence against trusted inputs and lends the handle. Its order: the trusted bindings
  *    (`TransferCommandBindings.authority`, never values copied out of control); the observation on one store, which is
  *    closed; the checks of the default importer, which is the caller's REQUIRED reader of the identified store; the
  *    observation again; and, on the store that will serve, the observation a third time before anything is lent.
  *
  * '''Trusted inputs''' (never read from the rows being checked): the independently resolved configuration in
  * `settings.config` (declaration, the accounts' key file, the indexing default, profiles), `resolution`
  * (`EmbeddingResolution.declared(config, Some(probe.adoption))`; only a `Kept` decision passes), `bounds` (they are part
  * of the run's identity) and `reader`.
  *
  * '''The reader''' is an explicit REQUIRED input and not a call of `MongoTransfer.open`, which prepares a genesis on an
  * empty replacement. It builds the default importer's composition over the store this start identified; its only
  * provisioning-free constructor is the class's, and the default composition lives in `MongoTransfer`'s companion (not
  * this unit's file). The join hands the factory over; this entrance never calls `open`.
  *
  * '''What is compared with what.'''
  *  - the reservation's header (layout, Store placement, account key, deployment, adoption, policy) with the trusted
  *    bindings;
  *  - the run's identity (declaration identity of the composition, the users, the indexing default, the profiles, the
  *    bounds) by the importer's own `standing`, `journal`, `committed` and `checkedComplete`, which are compared with the
  *    stored decision, journal and last receipt;
  *  - on ONE snapshot with the incarnation observed on both sides of it: the control document, the anchor, the absence of
  *    the reservation's negative decision, Ready progress, the last journal receipt (nonce included) with the inspected
  *    head, distinct successive Verified and Complete heads not ahead of today's head, the absence of a hand-off and of
  *    file residue, the Chronicle layout, the counters, the registry as configured, the ledger's newest adoption with its
  *    ordinal, each namespace's rule, and the installation receipt when there is one. A rule that is present must be
  *    exact; an absent one is admissible only where the library's own bounded check finds nothing in the namespace that
  *    needs one (imported admission facts are not installed search content). A bad rule is never absence.
  *
  * '''Immutable facts''' (the [[Occurrence]]): the incarnation, the control state (reservation, progress, heads, bounds,
  * certificate), the last receipt, the ledger's newest adoption and ordinal. '''Live facts''' (read again, not frozen):
  * today's head (at least the completion's), the counters, the registry, the rules and the receipt, the catalogue.
  *
  * Today's head may be LATER than the completion's, never earlier. The Verified and Complete heads are recorded only in the
  * control document (see [[MongoImportedStoreEvidence]]). The source archive identifier in the header is not authenticated:
  * no trusted value of it exists here. A later serving installation (binding the rules, writing the receipt) is a separate
  * transition and never part of this strict reopen: a store that was never started has no rule rows (when the import wrote
  * no search content), no receipt and not every collection of the catalogue; this entrance answers that state, and
  * [[Ready.installed]] is empty there. */
private[mongodb] object MongoImportedStoreStart {
  /** Why a store is not started. Each is a typed verdict on what was read; nothing was written by the call that raised it. */
  enum Reason {
    /** A collection of the release's catalogue that this database holds has another shape. */
    case Catalogue
    /** No transfer left a reservation here (an empty or an ordinary store, or no store at all). */
    case NotImported
    /** A transfer that is not complete (Reserved, Verified, Disabled) or that has a negative decision. */
    case Standing
    /** A Files reservation, a hand-off, a file binding or file residue, or a disk placement asked for. */
    case Placement
    /** A trusted input is not the one the import was made under, or the declared embedding is not the adopted one. */
    case Declaration
    /** The completion's evidence: control, anchor, heads, journal receipt. */
    case Evidence
    /** The layout, counters, registered profiles and spaces, a rule, a receipt that does not agree with the rules. */
    case Registry
    /** The ledger's adoption is missing or damaged. */
    case Adoption
    /** A read beyond its stated bound. */
    case Limit
    /** The occurrence changed between the probe and the acquisition, or during an observation. */
    case Moved
    /** The directory of a Files import is not the one the transfer handed over: marker, device and inode, the hand-off stamp, or the
      * service lock's standing. The database's own facts were not the refusal. */
    case Root
    /** The directory's service lock is held by a holder that excludes a shared one (an exclusive holder of the root). */
    case Busy
  }
  final case class Refused(reason: Reason, detail: String = "") extends RuntimeException(s"imported MongoDB store refused: $reason ($detail)")

  /** The default importer's composition over THIS store (never provisioning). The deployment and the bounds are the ones
    * derived from the trusted inputs, not copied out of the store. */
  type Reader = (MongoStore, MongoEndpoint, MongoTransfer.Deployment, Bounds) => MongoTransfer

  /** The completed import as the probe read it: opaque; compared as a whole with what the start reads again. */
  final class Occurrence private[mongodb] (private[mongodb] val facts: MongoImportedStoreEvidence.Completion) {
    override def equals(other: Any): Boolean = other match {
      case that: Occurrence => that.facts == facts
      case _ => false
    }
    override def hashCode: Int = facts.hashCode
    override def toString: String = "Occurrence(<opaque>)"
  }
  /** What the probe saw: the adoption as persisted (with the ordinal that the caller's resolution must be based on) and the occurrence. */
  final class Probe private[mongodb] (private[mongodb] val saved: MongoSearchStartup.Saved, val occurrence: Occurrence) {
    def adoption: AdoptedManifest = saved.adoption.getOrElse(throw Refused(Reason.Adoption, "the probe saw no adoption"))
  }

  /** The lent handle. `startup` is the joined entrance over the store this resource owns: nothing has been written, bound
    * or installed by it. `installed` is the existing installation receipt's witness, when the store was started before;
    * None for a never-started import (no receipt exists and none is manufactured). `unbound` names the namespaces whose
    * rule is absent, `absent` the catalogue's collections that the database does not hold yet. */
  final class Ready private[mongodb] (val startup: MongoSearchStartup, val resolved: MongoSearchStartup.Resolved, val completed: Complete,
      val installed: Option[MongoSearchStartup.Witness], val unbound: Vector[String], val absent: Vector[String])

  /** A failure of what was read, typed. An unknown outcome or an unavailable store is no verdict and passes unchanged. */
  private[mongodb] val translate: PartialFunction[Throwable, Throwable] = {
    case failure: TransferFailure if failure.code != Refusal.Interrupted => Refused(failure.code match {
      case Refusal.TargetOccupied | Refusal.Disabled | Refusal.NotImporting | Refusal.NotReady => Reason.Standing
      case Refusal.Placement | Refusal.RootAuthority => Reason.Placement
      case Refusal.Deployment | Refusal.AccountKey | Refusal.SourceLayout => Reason.Declaration
      case Refusal.Limit => Reason.Limit
      case _ => Reason.Evidence
    }, failure.code.toString)
    case error: DomainError => Refused(error.code match {
      case "file-placement" => Reason.Placement
      case "conflict" => Reason.Moved
      case "transfer-reserved" => Reason.Standing
      case "internal" => Reason.Adoption
      case "security-state" | "config" | "migration-required" | "bare-layout-required" => Reason.Registry
      case _ => Reason.Evidence
    }, error.code)
    case error: RetrievalError if error.code == "config" => Refused(Reason.Registry, "config")
    case failure: StorageFailure if failure.failureClass == StorageFailureClass.UnitTooLarge || failure.failureClass == StorageFailureClass.UnitTooLong =>
      Refused(Reason.Limit, failure.failureClass.toString)
    case failure: MongoFailure if failure.kind == MongoFailure.Kind.StoredRow => Refused(Reason.Evidence, "a stored row")
    case failure: MongoFailure if failure.kind == MongoFailure.Kind.Layout => Refused(Reason.NotImported, "the store has no layout")
    case _: IllegalArgumentException | _: NoSuchElementException => Refused(Reason.Evidence, "a stored value that no release writes")
  }

  /** The completed Store import that this database holds and the adoption it persisted: read-only, with nothing of a
    * deployment to compare against. Refused typed for an empty or an ordinary store, a transfer that is not complete, a
    * Files placement or file residue, and evidence that is not whole. */
  def probe(endpoint: MongoEndpoint, runtime: MongoLimits): IO[Probe] = probeOn(endpoint, runtime, Placement.Store)

  /** The same observation for the placement the caller SELECTED: a Store import, or a Files import over `Placement.Files(pin)`, the
    * root the operator chose independently of the database and of the directory. The directory is not touched. */
  private[mongodb] def probeOn(endpoint: MongoEndpoint, runtime: MongoLimits, selected: Placement): IO[Probe] =
    MongoStore.resource(endpoint, runtime, "chronicle-imported-probe").use { store =>
      IO.blocking {
        val found = MongoImportedStoreEvidence.read(store, endpoint, None, selected)
        new Probe(found.saved, new Occurrence(found.completion))
      }
    }.adaptError(translate)

  /** Proves the import of `probed` against the trusted inputs and lends one joined handle over it. The observation's store
    * is closed before the acquisition's opens; the acquisition's first act is to read the occurrence again.
    *
    * @param resolution `EmbeddingResolution.declared(settings.config, Some(probed.adoption))`, made by the caller
    * @param bounds the bounds the import's run was made under (the transfer command's)
    * @param reader the default importer's composition over the store (see above); required, never defaulted */
  def start(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, reader: Reader): Resource[IO, Ready] =
    started(settings, resolution, probed, bounds, reader, Placement.Store, MongoFilePlacement.Native, UnitSeam.none)

  /** [[start]] for the placement the caller selected, over the bytes it holds: `Placement.Store` over the database's own
    * (`MongoFilePlacement.Native`), or `Placement.Files(pin)` over the directory's bytes, which the caller has opened (and holds
    * until it releases the handle). The settings' placement must be the selected one (a disk path for a Files import). `seam` is the place
    * around the lent handle's units that a case names ([[UnitSeam]]); the entrances of a process that serves give [[UnitSeam.none]]. */
  private[mongodb] def started(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, reader: Reader,
      selected: Placement, bytes: MongoFilePlacement, seam: UnitSeam): Resource[IO, Ready] =
    started(settings, resolution, probed, bounds, reader, selected, bytes, seam, PostgresLifecycle.transferReleaseLayout, PostgresLifecycle.searchFillSchema._2)

  /** [[started]] over the layouts a completed import's header may carry, from `released` to `current` ([[chronicle.storage.transfer.SourceLayouts]]);
    * the entrance above passes the release layout and the build's current one. */
  private[mongodb] def started(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, reader: Reader,
      selected: Placement, bytes: MongoFilePlacement, seam: UnitSeam, released: Int, current: Int): Resource[IO, Ready] =
    for {
      seen <- Resource.eval(observe(settings, resolution, probed, bounds, reader, selected, released, current))
      store <- MongoStore.resource(settings.endpoint, settings.runtime, "chronicle-imported-start")
      ready <- Resource.eval(lend(store, settings, seen, selected, bytes, seam))
    } yield ready

  private final case class Seen(authority: TransferCommandBindings.Authority, wanted: MongoImportedStoreEvidence.Wanted, read: MongoImportedStoreEvidence.Read)

  private def trusted(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe,
      selected: Placement): (TransferCommandBindings.Authority, MongoSearchStartup.Resolved) = {
    (settings.placement, selected) match {
      case (MongoSearchReady.Placement.Native, Placement.Store) => ()
      case (_: MongoSearchReady.Placement.Disk, _: Placement.Files) => ()
      case (_: MongoSearchReady.Placement.Disk, Placement.Store) => throw Refused(Reason.Placement, "the bytes of an imported Store archive are in the database")
      case (MongoSearchReady.Placement.Native, _: Placement.Files) => throw Refused(Reason.Placement, "the bytes of an imported Files archive are in its directory")
    }
    // Only the kept adoption passes: a changed declared embedding is refused here, and nothing is adopted.
    resolution.decision match {
      case Adoption.Kept(_) => ()
      case _ => throw Refused(Reason.Declaration, "the declared embedding is not the adopted one")
    }
    if (resolution.source != ManifestSource.Declared || !resolution.saved.contains(probed.adoption))
      throw Refused(Reason.Declaration, "the resolution was not made on the probed adoption")
    val resolved = try probed.saved.resolve(resolution) catch {
      case _: DomainError => throw Refused(Reason.Declaration, "the resolution was not made on the probed adoption")
    }
    val authority = try TransferCommandBindings.authority(settings.config, probed.adoption, selected) catch {
      case _: TransferCommandConfig.Invalid => throw Refused(Reason.Declaration, "the configuration cannot be resolved")
    }
    authority -> resolved
  }

  private def moved(found: MongoImportedStoreEvidence.Read, other: MongoImportedStoreEvidence.Read): IO[Unit] =
    IO.raiseUnless(found.same(other))(Refused(Reason.Moved, "the completed import changed while it was observed"))

  /** The whole proof, on one store that is closed when it ends: the probe's reading again, the header against the trusted
    * bindings, the default importer's standing, journal and decision, and the reading once more. Every disagreement between
    * two readings is [[Reason.Moved]]. */
  private def observe(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, reader: Reader,
      selected: Placement, released: Int, current: Int): IO[Seen] =
    IO.blocking(trusted(settings, resolution, probed, selected)).flatMap { (authority, resolved) =>
      val wanted = MongoImportedStoreEvidence.Wanted(IndexProfileCatalog.current(settings.config), resolved)
      MongoStore.resource(settings.endpoint, settings.runtime, "chronicle-imported-observe").use { store =>
        (for {
          first <- IO.blocking(MongoImportedStoreEvidence.read(store, settings.endpoint, Some(wanted), selected))
          _ <- IO.raiseUnless(first.completion == probed.occurrence.facts)(Refused(Reason.Moved, "the completed import is not the probed one"))
          _ <- IO(MongoImportedStoreEvidence.bound(first.completion.state.reservation, authority.bindings, released, current))
          // The deployment the importer is built under is derived from the trusted authority, as the transfer command derives it.
          deployment = MongoCommandEndpoint.deployment(new TransferCommandBindings.NativeRequest(authority,
            first.completion.state.reservation.frozen.header.archive, FreezeId(first.completion.state.reservation.frozen.header.freeze), None, bounds), released, current)
          importer <- IO(reader(store, settings.endpoint, deployment, bounds))
          _ <- prove(importer, first.completion)
          after <- IO.blocking(MongoImportedStoreEvidence.read(store, settings.endpoint, Some(wanted), selected))
          _ <- moved(after, first)
        } yield Seen(authority, wanted, first)).adaptError(translate)
      }
    }

  /** The default importer's own readers agree with the stored decision: the incarnation it sees, its standing (Complete, with
    * no negative decision of this freeze), the decision as it decodes it, its journal's progress, the last receipt, and its
    * check of the decision against the deployment, the account key, the composition and the bounds of the run. */
  private def prove(importer: MongoTransfer, found: MongoImportedStoreEvidence.Completion): IO[Unit] = {
    val reservation = found.state.reservation
    def evidence(detail: String): IO[Nothing] = IO.raiseError(Refused(Reason.Evidence, detail))
    for {
      id <- importer.targetId
      _ <- IO.raiseUnless(id == found.target)(Refused(Reason.Moved, "the importer's store is another incarnation"))
      standing <- importer.standing(Some(reservation.id))
      done <- standing match {
        case TargetStanding.Complete(done) => IO.pure(done)
        case TargetStanding.Empty(_) | TargetStanding.Occupied => IO.raiseError[Complete](Refused(Reason.NotImported, "the importer finds no reservation"))
        case _ => IO.raiseError[Complete](Refused(Reason.Standing, "the importer finds a standing that is not complete"))
      }
      _ <- IO.whenA(done != found.state.completed)(evidence("the importer's completion is not the stored one"))
      progress <- importer.journal(reservation)
      _ <- IO.whenA(progress != found.state.progress)(evidence("the importer's journal is not the stored progress"))
      last <- importer.committed(reservation, Sequence(progress.sequence.value - 1L))
      _ <- IO.whenA(!last.contains(found.last))(evidence("the importer's last receipt is not the stored one"))
      _ <- importer.checkedComplete(done)
    } yield ()
  }

  /** On the store that will serve: the observation again, before the handle exists. */
  private def lend(store: MongoStore, settings: MongoSearchReady.Settings, seen: Seen, selected: Placement, bytes: MongoFilePlacement, seam: UnitSeam): IO[Ready] =
    IO.blocking {
      val again = MongoImportedStoreEvidence.read(store, settings.endpoint, Some(seen.wanted), selected)
      if (!again.same(seen.read)) throw Refused(Reason.Moved, "the completed import changed before its acquisition")
      val startup = MongoSearchStartup.on(store, settings.endpoint, settings.config, settings.limits, seam, bytes)
      val serving = again.serving.get
      new Ready(startup, seen.wanted.resolved, again.completion.state.completed, serving.installed,
        serving.rules.collect { case (namespace, false) => namespace }, serving.absent)
    }.adaptError(translate)
}
