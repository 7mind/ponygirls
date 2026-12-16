package chronicle

import cats.effect.{IO, Resource}
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.posix.{PosixDirectory, PosixIdentity, PosixUnavailable}
import chronicle.storage.clickhouse.ClickHouseTransfer
import chronicle.storage.files.{BoundedBlocks, ByteFailure, CandidatePage, DiskImmutableBytes, ImmutableBytes, ObjectId, Prepared, RootBinding, Shard, WriterToken}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.LostTargetCancellation.{Confirmation, DeclaredLost, Decision, TargetUnobserved}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path}
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.TotpVault
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.runtime.DatabaseWait
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** The checked offline bindings of `migrate-store`. `source` is an observation only. `executing` adds the
  * capabilities a run needs, and nothing else: the one exporter over the checked fence (the only way to retire the
  * source), limited by the invocation's mode at each step, and the one live importer that a release's opener made the
  * observation with. This object cannot start a service. */
private[chronicle] object TransferCommandBindings {
  import TransferCommandConfig.{Invalid, Mode, Placements, Spec, Target}

  final case class IndexingDefault(enabled: Boolean)
  final class Authority private[TransferCommandBindings] (val declaration: ArchiveDeclaration, val keyId: Option[String],
    val defaultIndexing: IndexingDefault, val adoption: AdoptedManifest, val placement: Placement) {
    def bindings: PostgresTransferFence.Bindings = PostgresTransferFence.Bindings(placement,
      ClickHouseTransfer.deploymentWitness(declaration), Digest.hash(canonicalJson(keyId.fold(Json.Null)(Json.fromString))),
      Digest.hash(canonicalJson(Json.arr(Json.fromString("chronicle-transfer-adoption-v1"), adoption.manifest.json,
        Json.fromString(adoption.source.toString), Json.fromString(adoption.adoptedAt.toString)))), policy(defaultIndexing, declaration.profiles))
  }
  final class NativeRequest(val authority: Authority, val archive: UUID, val freeze: FreezeId,
    val frozen: Option[Frozen], val bounds: Bounds)
  final class ObservedTarget(val identity: TargetId, val standing: TargetStanding)
  /** What a native store hands the command: its observation, and the live importer that made it. */
  final class Native(val observed: ObservedTarget, val importer: StoreImport)
  trait Opener { def open(target: Target, request: NativeRequest): Resource[IO, Native] }
  /** The command's one lender of its offline exclusion to a Files-capable native importer (the frozen interface). Both
    * functions are scoped to their callback and revocable. They work only while the runner holds the exclusion for
    * non-terminal work (inside the importer's `preflight`, `commit`, `fill`, `verifyAt`, `complete` and `exporting`),
    * refuse at any other time (`RootAuthority` during `open`, after the callback and after the execution; outside the
    * runner's work `reading` may hand the callback a view whose own operations then refuse), and hand out no `Offline` handle, no writable bytes and no saved directory handle. A callback's exit
    * re-reads both standings, so a callback must have ended before the importer changes the target's own decision
    * (`complete`, `disable`). `standing(id)` and `disable(c)` of the opened importer need neither function: the root
    * reads them locally while it holds the exclusion. No function takes another lock, and an importer never re-enters
    * PostgreSQL or the other endpoint from inside a callback. */
  trait RootLoan {
    /** The point reads of the held directory and, beside them, its paged inventory, for the duration of `use`. */
    def borrowing[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A]
    /** The exact frozen source of this request, as the runner reads it (one exporter over the checked fence and the
      * scratch, whose borrow is lent per operation), for the duration of `use`: pages answer `NotReady` until the
      * exporter has sealed, and it answers only while the source stands Frozen. An importer that resumes reads the
      * source again through it, outside any view of the runner's own. */
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A]
  }
  /** What the command gives a Files-capable opener beside the request: THIS endpoint's own pin (complete, checked
    * against the other endpoint's and the source archive; the offline acquisition compares it with the held directory
    * later, still before any freeze) and the loan. */
  final class FilesPlacement private[chronicle] (val pin: RootBinding, val loan: RootLoan)
  /** A native opener that can import a file-placed archive. A Store-only [[Opener]] is never given a Files request. */
  trait FilesOpener { def open(target: Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] }
  /** The released openers of the native stores. A store without one is not released: no request for it is carried
    * out, and none is frozen to find out. There is no switch of the operator that fills a gap. A file-placed request
    * is carried out only by a [[FilesOpener]] of the selected backend; a Store-only opener is not Files-capable by
    * receiving one. */
  final case class Release(mongo: Option[Opener], clickhouse: Option[Opener],
      mongoFiles: Option[FilesOpener] = None, clickhouseFiles: Option[FilesOpener] = None) {
    def opener(target: Target): Option[Opener] = target match {
      case _: Target.Mongo => mongo
      case _: Target.ClickHouse => clickhouse
    }
    def filesOpener(target: Target): Option[FilesOpener] = target match {
      case _: Target.Mongo => mongoFiles
      case _: Target.ClickHouse => clickhouseFiles
    }
  }

  /** How the command opens its source's database. */
  type OpenDatabase = (Config, IndexProfileCatalog) => Database
  /** The root interlock's entrance as the flagged call uses it: the lease of a file-placed source's directory around the
    * one decision (location, the pin, the comparison of both candidate directories, the decision). */
  type LostRoot = (DiskImmutableBytes.Location, RootBinding, IO[Unit], IO[Decision]) => IO[Decision]
  /** The three seams of a command run. Production passes [[productionSeams]]; only a test passes others. `closing` is
    * held around the whole run and released after the outcome was kept. */
  final case class Seams(closing: Resource[IO, Unit], database: OpenDatabase, lostRoot: LostRoot)
  val productionSeams: Seams = Seams(Resource.unit[IO], (config, profiles) => new Database(config, profiles),
    (location, selected, candidates, decide) => PostgresTransferRoot.underLostRoot(location, selected, candidates)(decide))

  final class Source private[TransferCommandBindings] (val archive: UUID, val observed: SourceStanding,
    val authority: Authority, private val fence: PostgresTransferFence, private[TransferCommandBindings] val recheckActiveRun: IO[Unit],
    val closed: Option[Frozen], val lost: Option[Decision], private[TransferCommandBindings] val db: Database,
    private[TransferCommandBindings] val lent: Option[Lent], private val invocation: TransferCommandConfig.Invocation) {
    /** D must call this after the freeze and before trusting observations used to open the resources. The
      * comparison and the reads are under the fence's checked frozen read, not under a pre-freeze snapshot. */
    def recheckFrozen(frozen: Frozen, request: FreezeRequest): IO[Unit] = IO {
      check(frozen.request == request, Refusal.WrongReservation)
      requireHeader(frozen.header, archive, request.id, authority.bindings)
    } *> sanitized(fence.readFrozen(frozen) { session =>
      isolate(session.connection, session.schema)
      verifyStored(session.connection, session.table, authority)
    })

    /** After the offline acquisition and before the runner's first decision, hence before any freeze: the standing is
      * the one this source observed, and what the observation checked of the archive's facts (an Active source's
      * history and its placement facts; a Frozen source's stored state under the fence's checked read) still holds. */
    private[TransferCommandBindings] def recheckHeld: IO[Unit] = sanitized(fence.standing.flatMap { now =>
      IO(check(now == observed, Refusal.SourceChanged)) *> (observed match {
        case _: SourceStanding.Active => IO.blocking(db.transaction { c =>
          val table = checkedSession(c, archive)
          checkActiveHistory(c, table, invocation)
          verifyStored(c, table, authority)
        })
        case SourceStanding.Frozen(f) => recheckFrozen(f, f.request)
        case _ => IO.unit
      })
    })

    /** The flagged call, after this source was observed. PostgreSQL alone decides: no opener, no importer, no inspection
      * of the target and (for a file-placed source) no byte root beyond the interlock around the one transaction.
      * `slot` is whether the selected release has the opener of this placement; `scratch` is the checked scratch path;
      * `around` is the interlock the decision runs under.
      *
      * An Active source declares nothing new: it replays exactly its own lost receipt (then the confirmation must be
      * its freeze's) and finishes the scratch; an ordinary receipt or no history is `WrongReservation`. A Frozen or
      * Cancelling source is decided once, in the fence's one transaction, from what this observation saw; if its
      * reply is lost or fails, PostgreSQL is read again on a fresh connection: the decision committed (exactly this
      * freeze's keyed lost receipt, however it was won and whatever PostgreSQL stands at since), or the guarded state is unchanged and the failure
      * stands, or the reread itself fails and the outcome is unknown. Active alone is never taken for success. */
    private[TransferCommandBindings] def declare(confirmation: Confirmation, slot: Boolean, scratch: IO[Path],
        around: IO[Decision] => IO[Decision]): IO[LostTargetCancellation.Outcome] = {
      def cleanup(decision: Decision, base: Path, unknown: Boolean): IO[LostTargetCancellation.Outcome] =
        IO.defer(PostgresTransferPreparation.finishLost(fence, decision, base, authority.declaration.profiles, authority.defaultIndexing.enabled))
          .attempt.flatMap {
            case Right(_) => IO.pure(if (unknown) LostTargetCancellation.Outcome.DeclaredAfterUnknown(decision) else LostTargetCancellation.Outcome.Declared(decision))
            case Left(e: TransferFailure) => IO.pure(LostTargetCancellation.Outcome.CleanupIncomplete(decision, StoreMigration.CleanupFailure(e.code)))
            case Left(NonFatal(_)) => IO.pure(LostTargetCancellation.Outcome.CleanupIncomplete(decision, StoreMigration.CleanupFailure(Refusal.Interrupted)))
            case Left(fatal) => IO.raiseError(fatal)
          }
      // The keyed row is the decision, whatever PostgreSQL stands at now: a new freeze may have followed the commit.
      def reread(frozen: Frozen): IO[Either[Throwable, Option[Decision]]] = fence.closedStanding(frozen.request.id).attempt.map(_.map {
        case (_, Some(LostTargetCancellation.Closed.Lost(d))) if d.frozen == frozen => Some(d)
        case _ => None
      })
      def certified(frozen: Frozen, reply: Either[Throwable, Decision]): IO[(Decision, Boolean)] = reply match {
        case Right(made) => reread(frozen).flatMap {
          case Right(Some(d)) if d == made => IO.pure((d, false))
          case Right(_) => IO.raiseError(TransferFailure(Refusal.SourceChanged))
          case Left(_) => IO.raiseError(TransferFailure(Refusal.Interrupted))
        }
        case Left(failure) => reread(frozen).flatMap {
          // Committed though the call did not answer cleanly: the lease's release after the commit, a lost reply, or
          // a concurrent identical declaration. Never a failed decision; told as unknown, then as a replay.
          case Right(Some(d)) => IO.pure((d, true))
          case Right(None) => IO.raiseError(failure)
          case Left(_) => IO.raiseError(TransferFailure(Refusal.Interrupted))
        }
      }
      def decide(expected: SourceStanding, frozen: Frozen): IO[LostTargetCancellation.Outcome] = for {
        _ <- IO(check(slot, Refusal.NotReady))
        _ <- IO(check(Confirmation.of(frozen) == confirmation, Refusal.WrongReservation))
        base <- scratch
        reply <- around(fence.declareLost(expected, confirmation) { (session, found) =>
          requireHeader(found.header, archive, found.request.id, authority.bindings)
          isolate(session.connection, session.schema)
          verifyStored(session.connection, session.table, authority)
        }).attempt
        made <- certified(frozen, reply)
        out <- cleanup(made._1, base, made._2)
      } yield out
      sanitized(observed match {
        case _: SourceStanding.Active => lost match {
          case Some(d) => IO(check(d.confirmation == confirmation, Refusal.WrongReservation)) *> scratch.flatMap(cleanup(d, _, false))
          case None => IO.raiseError(TransferFailure(Refusal.WrongReservation))
        }
        case SourceStanding.Frozen(f) => decide(observed, f)
        case SourceStanding.Cancelling(c) => decide(observed, c.frozen)
        case _: SourceStanding.Retired => IO.raiseError(TransferFailure(Refusal.WrongRetirement))
      })
    }

    private def exporter(scratch: Path, bounds: Bounds): PostgresTransferExport = new PostgresTransferExport(fence, scratch,
      authority.declaration.profiles, authority.defaultIndexing.enabled, bounds, bounds, lent.map(_.borrow),
      lent.fold[PostgresTransferExport.Lending](PostgresTransferExport.Lending.Unscoped)(identity))
    private def restricted(source: StoreExport, request: FreezeRequest): StoreExport = new StoreExport {
      def exporting[A](requested: Bounds)(work: ExportView => IO[A]): IO[A] = source.exporting(requested) { view =>
        IO {
          view.witness match {
            case ExportWitness.Source(frozen) =>
              check(frozen.request == request, Refusal.WrongReservation)
              requireHeader(frozen.header, archive, request.id, authority.bindings)
            case _ => throw TransferFailure(Refusal.SourceChanged)
          }
        }.flatMap(_ => work(view))
      }
    }

    private[chronicle] def reader(scratch: Path, bounds: Bounds, request: FreezeRequest): StoreExport =
      restricted(exporter(scratch, bounds), request)

    /** The run's one source: a single exporter over the checked fence, scratch, authoritative profile catalogue and
      * default, and for a file-placed source the borrow of the one offline exclusion, lent per operation. Retirement is only that exporter's (it re-derives the seal itself); the raw fence's
      * `retire` is never lent. Each step the mode forbids is refused here, at execution, whatever the standings the
      * runner reads. */
    private[chronicle] def retirement(scratch: Path, bounds: Bounds, request: FreezeRequest, mode: Mode): StoreRetirement = {
      val base = exporter(scratch, bounds)
      val view = restricted(base, request)
      def refuse[A](code: Refusal): IO[A] = IO.raiseError(TransferFailure(code))
      def mine(frozen: Frozen): Boolean = frozen.request == request
      new StoreRetirement {
        def exporting[A](requested: Bounds)(work: ExportView => IO[A]): IO[A] = view.exporting(requested)(work)
        def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] =
          if (id == request.id) base.terminalEvidence(id) else refuse(Refusal.WrongReservation)
        def finishPreparation(decision: TransferTerminal): IO[Unit] =
          if (mine(decision.frozen)) base.finishPreparation(decision) else refuse(Refusal.WrongReservation)
        def standing: IO[SourceStanding] = base.standing
        // A fresh run alone starts a freeze, once and for exactly this request; the state it leaves is checked at once.
        def freeze(asked: FreezeRequest): IO[Frozen] =
          if (mode == Mode.Run && asked == request) base.freeze(asked).flatTap(recheckFrozen(_, request))
          else refuse(Refusal.SourceChanged)
        def beginCancel(id: FreezeId): IO[Cancelling] =
          if (mode == Mode.Cancel && id == request.id) base.beginCancel(id) else refuse(Refusal.SourceChanged)
        def thaw(cancelling: Cancelling, disabled: Disabled, root: Option[RootReclaim]): IO[SourceStanding] =
          if (mode == Mode.Cancel && mine(cancelling.frozen) && disabled.id == request.id && disabled.target == request.successor)
            base.thaw(cancelling, disabled, root)
          else refuse(Refusal.SourceChanged)
        // A cancellation never retires, and never undoes a retirement.
        def retire(reservation: Reservation, verified: Verified): IO[Retirement] =
          if (mode != Mode.Cancel && mine(reservation.frozen)) base.retire(reservation, verified) else refuse(Refusal.WrongRetirement)
      }
    }
  }
  /** A cancellation takes no part in importing: its target answers standings, the negative decision and Disable only. */
  private final class CancelOnly(base: StoreImport) extends StoreImport {
    private def refuse[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.NotImporting))
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = refuse
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = refuse
    def reserve(admission: Admission): IO[TargetStanding] = refuse
    def commit(unit: ImportUnit): IO[JournalEntry] = refuse
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = refuse
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = refuse
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = refuse
  }
  /** What `executing` delivers: the two ports a `StoreMigration` takes, the request they are bound to and the bounds. */
  final class Execution private[TransferCommandBindings] (val archive: UUID, val request: FreezeRequest, val mode: Mode,
    val source: StoreRetirement, val target: StoreImport, val bounds: Bounds, val roots: Option[StoreRootTransfer])
  /** The checked selection of both endpoints' placements, made once from the command's grammar. */
  sealed trait Selection { def placement: Placement }
  object Selection {
    case object Store extends Selection { def placement: Placement = Placement.Store }
    /** One pin for both endpoints, and the two candidate locations they were declared with. */
    final class Files private[TransferCommandBindings] (val pin: RootBinding, val source: Path, val target: Path) extends Selection {
      def placement: Placement = Placement.Files(pin)
    }
  }

  /** Pure and before anything is opened: each endpoint was pinned independently, and the two pins (complete, as the
    * grammar insists) must be equal to each other and to the archive the source is pinned to. Neither the directory nor
    * a database is read, so no pin is defined by a candidate, and a mate is never defaulted. The held directory is
    * compared with the pin by the offline acquisition itself, and both candidate paths with it by [[candidates]], before
    * any freeze. */
  private[chronicle] def select(spec: Spec): Selection = spec.placements match {
    case Placements.Store => Selection.Store
    case Placements.Files(source, target) =>
      check(source.pin == target.pin, Refusal.Placement)
      check(source.pin.archive == spec.sourceArchive, Refusal.Placement)
      new Selection.Files(source.pin, source.directory, target.directory)
  }

  private def physical(path: Path): (Long, Long) = {
    val found = Files.readAttributes(path, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS)
    (found.get("dev").asInstanceOf[java.lang.Number].longValue(), found.get("ino").asInstanceOf[java.lang.Number].longValue())
  }
  /** Inside the exclusion and before the runner's work (so before any freeze), each candidate location, read without
    * following a link, must be the directory of the pin: a path string is no authority. A terminal replay never
    * enters the exclusion, so it never reads the directory either. */
  private def candidates(selected: Selection.Files, base: StoreRootTransfer, recheck: IO[Unit]): StoreRootTransfer = new StoreRootTransfer {
    def exclusively[A](request: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = base.exclusively(request) { view =>
      checkCandidates(selected) *> recheck *> work(view)
    }
  }
  /** Both candidate locations against the pins the operator configured independently, read without following a link. */
  private def checkCandidates(selected: Selection.Files): IO[Unit] = IO.blocking {
    List(selected.source, selected.target).foreach { path =>
      val found = try physical(path) catch { case NonFatal(_) => throw TransferFailure(Refusal.RootAuthority) }
      check(found == ((selected.pin.device, selected.pin.inode)), Refusal.RootAuthority)
    }
  }

  /** The one revocable lender of a Files run's offline exclusion, to the source's exporter (as `Lending`, around each
    * checked operation) and to the importer (as [[RootLoan]]). It holds no handle: every function opens a callback of
    * `PostgresTransferRoot.borrowingInventory`, which exists only while the runner holds the exclusion for nonterminal
    * work, and `revoke` ends all of them before the importer closes. */
  private[chronicle] final class Lent(pin: RootBinding) extends PostgresTransferExport.Lending {
    private val port = new AtomicReference[Option[(PostgresTransferRoot, StoreExport)]](None)
    private val current = new AtomicReference[Option[RootBorrow]](None)
    private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
    private def deny: Nothing = throw TransferFailure(Refusal.RootAuthority)

    def bind(root: PostgresTransferRoot, reader: StoreExport): Unit = port.set(Some((root, reader)))
    def revoke(): Unit = { port.set(None); current.set(None) }

    private def lend[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer(port.get match {
      case Some((root, _)) => root.borrowingInventory(use)
      case None => denied[A]
    })
    def around[A](op: IO[A]): IO[A] = IO.defer {
      if (current.get.nonEmpty) op
      else lend((borrow, _) => IO.uncancelable(poll => IO(current.set(Some(borrow))) *> poll(op).guarantee(IO(current.set(None)))))
    }

    /** What the exporter holds for its whole life: it reads only through the borrow lent at that moment. */
    val borrow: RootBorrow = RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(pin, new ImmutableBytes {
      private def held: ImmutableBytes = current.get.getOrElse(deny).root.bytes
      def withStaging[A](token: WriterToken)(body: => A): A = deny
      def tryReclaim[A](shard: Shard)(body: => A): Option[A] = deny
      def put(token: WriterToken, blocks: BoundedBlocks): Prepared = deny
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = held.read(id, offset, count)
      def erase(id: ObjectId): Unit = deny
      def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = deny
    }), IO.defer(current.get.fold[IO[Unit]](denied)(_.requireUnchanged)))

    val loan: RootLoan = new RootLoan {
      def borrowing[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = lend(use)
      def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer(port.get match {
        case Some((_, reader)) => reader.exporting(bounds)(use)
        case None => denied[A]
      })
    }
  }

  private val LayoutStates = Set("42P01", "42703", "42804", "3F000")
  private val Layout = PostgresLifecycle.searchFillSchema._2
  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private val sanitizing: PartialFunction[Throwable, Throwable] = {
    case e: Invalid => e
    // The command's own two private outcomes carry nothing but a decision or a sanitized failure and a freeze.
    case e: DeclaredLost => e
    case e: TargetUnobserved => e
    case e: TransferFailure => TransferFailure(e.code, e.kind, e.range)
    case e: StorageFailure if e.state.exists(LayoutStates) => TransferFailure(Refusal.SourceLayout)
    case e: java.sql.SQLException if LayoutStates(e.getSQLState) => TransferFailure(Refusal.SourceLayout)
    case e: StorageFailure if e.state.exists(Set("55P03", "57014", "40P01")) => TransferFailure(Refusal.SourceBusy)
    case NonFatal(_) => TransferFailure(Refusal.Interrupted)
  }
  private[chronicle] def sanitized[A](io: IO[A]): IO[A] = io.adaptError(sanitizing)

  /** Tag the failure of the opener's own acquisition and first observation, and nothing else: not its use, not its
    * release, not the caller's checks before or after. The tag carries the sanitized failure and the exact freeze the
    * source was observed in, so that, after the failure, PostgreSQL can be read again independently and the operator
    * be offered the declaration; it is never itself a verdict about the target. Only a Frozen or Cancelling source
    * has a freeze to carry. */
  private def tagged(open: Resource[IO, Native], standing: SourceStanding): Resource[IO, Native] = {
    val frozen = standing match {
      case SourceStanding.Frozen(f) => Some(f)
      case SourceStanding.Cancelling(c) => Some(c.frozen)
      case _ => None
    }
    frozen.fold(open) { f =>
      open.attempt.evalMap {
        case Right(native) => IO.pure(native)
        case Left(e) => sanitizing.lift(e) match {
          case Some(failure: TransferFailure) => IO.raiseError[Native](TargetUnobserved(failure, f))
          case Some(other) => IO.raiseError[Native](other)
          case None => IO.raiseError[Native](e)
        }
      }
    }
  }

  // The SQL exporter reads owner admission using this default; profile selection and descriptors give the
  // same rows their meaning. Serving deadlines, transports and preference-edit permissions do not interpret rows.
  private[chronicle] def policy(default: IndexingDefault, catalog: IndexProfileCatalog): Digest = {
    val profiles = catalog.profiles.sortBy(_.profile).map { profile =>
      Json.arr(Json.fromString(profile.profile), Json.fromString(profile.policy.toString), profile.embedding.json, profile.descriptor)
    }
    Digest.hash(canonicalJson(Json.arr(Json.fromString("chronicle-transfer-policy-v1"), Json.fromBoolean(default.enabled),
      Json.fromString(catalog.preferred.profile), Json.arr(profiles*))))
  }

  private def configured[A](member: String)(read: => A): A = try read catch {
    case NonFatal(_) => throw Invalid(member)
  }
  private[chronicle] def authority(config: Config, adopted: AdoptedManifest): Authority = authority(config, adopted, Placement.Store)
  private[chronicle] def authority(config: Config, adopted: AdoptedManifest, placement: Placement): Authority = {
    val read = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val snapshot = new ArchiveDeclaration {
      val profiles = read.profiles
      val users = configured("users.passwordHashFile")(read.users)
      val tokens = configured("staticTokens.tokenFile")(read.tokens)
      val accountsEnabled = read.accountsEnabled
    }
    val key = config.accounts.filter(_.enabled).map(a => configured("accounts.keyFile") {
      TotpVault.load(Path.of(a.keyFile.get), AccountsConfig.service).keyId
    })
    new Authority(snapshot, key, IndexingDefault(config.indexingPolicy.defaultEnabled), adopted, placement)
  }

  private def requireHeader(header: Header, archive: UUID, id: FreezeId, expected: PostgresTransferFence.Bindings): Unit = {
    check(header.sourceLayout == Layout, Refusal.SourceLayout)
    check(header.archive == archive && header.freeze == id.value, Refusal.SourceChanged)
    check(header.placement == expected.placement, Refusal.Placement)
    check(header.accountKeyIdentity == expected.accountKeyIdentity, Refusal.AccountKey)
    check(header.deployment == expected.deployment && header.adoption == expected.adoption && header.policy == expected.policy, Refusal.Deployment)
  }

  def observedTarget(request: NativeRequest, observed: TargetId, backend: Backend, database: String, standing: TargetStanding): ObservedTarget = {
    check(observed.backend == backend && observed.database == database && request.frozen.forall(_.request.successor == observed), Refusal.TargetChanged)
    def reservation(r: Reservation): Unit = {
      check(r.target == observed && r.id == request.freeze && request.frozen.forall(_ == r.frozen), Refusal.WrongReservation)
      requireHeader(r.frozen.header, request.archive, request.freeze, request.authority.bindings)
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

  /** Everything a run needs, in the order that keeps a refusal before any change: the checked selection (pure), the
    * checked source (read-only), then the release's decision for this target and placement (no opener, no request is
    * carried out, and nothing is frozen or opened to find that out), then the scratch directory, then the live native
    * importer, then the pair of standings, and for a file-placed archive the one offline root, constructed here and
    * acquired by the runner alone (`StoreMigration.withRoot`) for nonterminal work. It is bound to the importer's own
    * local `standing(id)` and `disable(c)`, and lent, scoped to callbacks, to the source's exporter and to the
    * importer's [[RootLoan]]; the loan is revoked before the importer closes.
    * `checkScratch` is the production check of the scratch path; only a test replaces it. This is the Store entrance. */
  def executing(spec: Spec, release: Release, bounds: Bounds = Bounds.Production,
    checkScratch: Path => Path = checkedScratch): Resource[IO, Execution] =
    untagged(execution(spec, release, bounds, checkScratch, None, productionSeams.database))

  /** The entrance of a file-placed request: the opening of the source's directory is REQUIRED, as is every other
    * argument. The Store entrance `executing` refuses a Files request (and this one a Store request), typed and before
    * anything is read, opened or frozen. */
  def executingFiles(spec: Spec, release: Release, bounds: Bounds, checkScratch: Path => Path,
    locate: Path => DiskImmutableBytes.Location): Resource[IO, Execution] =
    untagged(execution(spec, release, bounds, checkScratch, Some(locate), productionSeams.database))

  /** The tag of an unobserved target belongs to the command's own path (`TransferCommand.ordinary` calls `execution`): the
    * two public entrances above fail as they always did, with the typed failure the tag carries. */
  private def untagged(open: Resource[IO, Execution]): Resource[IO, Execution] =
    open.handleErrorWith(error => Resource.eval(IO.raiseError[Execution](error match {
      case tag: TargetUnobserved => tag.failure
      case other => other
    })))

  private[chronicle] def execution(spec: Spec, release: Release, bounds: Bounds, checkScratch: Path => Path,
    entrance: Option[Path => DiskImmutableBytes.Location], database: OpenDatabase): Resource[IO, Execution] = (for {
    chosen <- Resource.eval(sanitized(IO {
      val selected = select(spec)
      check((selected == Selection.Store) == entrance.isEmpty, Refusal.Placement)
      selected
    }))
    from <- source(spec, chosen, database)
    // The durable declaration is told before anything is opened, whatever the release says.
    _ <- Resource.eval(from.lost.fold(IO.unit)(d => IO.raiseError[Unit](DeclaredLost(d))))
    launch <- Resource.eval(IO(chosen match {
      case Selection.Store =>
        val store = release.opener(spec.target).getOrElse(throw TransferFailure(Refusal.NotReady))
        (request: NativeRequest) => store.open(spec.target, request)
      case files: Selection.Files =>
        val native = release.filesOpener(spec.target).getOrElse(throw TransferFailure(Refusal.NotReady))
        val lent = from.lent.getOrElse(throw TransferFailure(Refusal.RootAuthority))
        (request: NativeRequest) => native.open(spec.target, request, new FilesPlacement(files.pin, lent.loan))
    }))
    scratch <- Resource.eval(IO.blocking(checkScratch(spec.scratch)))
    frozen = frozenOf(from.observed).orElse(from.closed)
    native = new NativeRequest(from.authority, from.archive, spec.invocation.id, frozen, bounds)
    to <- tagged(Resource.suspend(IO(launch(native))), from.observed)
    _ <- Resource.eval(IO(checkPair(spec.invocation.mode, from.observed, to.observed.standing, from.closed)))
    _ <- Resource.eval(IO.whenA(spec.invocation.mode == Mode.Run)(from.recheckActiveRun))
    request = FreezeRequest(spec.invocation.id, to.observed.identity, chosen.placement)
    mode = spec.invocation.mode
    retirement = from.retirement(scratch, native.bounds, request, mode)
    roots <- chosen match {
      case files: Selection.Files => Resource.make(IO.defer {
        val lent = from.lent.getOrElse(throw TransferFailure(Refusal.RootAuthority))
        PostgresTransferRoot.offline(entrance.getOrElse(throw TransferFailure(Refusal.Placement))(files.source), files.pin, from.db, from.authority.bindings, new PostgresTransferRoot.Target {
          def standing(id: FreezeId): IO[TargetStanding] = to.importer.standing(Some(id))
          def disable(c: Cancelling): IO[Disabled] = to.importer.disable(c)
        }).flatMap(root => IO(lent.bind(root, retirement)).as(Option[StoreRootTransfer](candidates(files, root, from.recheckHeld))))
      })(_ => IO(from.lent.foreach(_.revoke())))
      case Selection.Store => Resource.pure[IO, Option[StoreRootTransfer]](None)
    }
  } yield new Execution(from.archive, request, mode, retirement,
    if (mode == Mode.Cancel) new CancelOnly(to.importer) else to.importer, native.bounds, roots))
    .handleErrorWith(error => Resource.eval(sanitized(IO.raiseError[Execution](error))))

  /** Whether the release has the opener of this selection's placement. It is never invoked by a declaration; its
    * existence is the only thing of the release that a declaration needs. */
  private def released(spec: Spec, chosen: Selection, release: Release): Boolean = chosen match {
    case Selection.Store => release.opener(spec.target).nonEmpty
    case _: Selection.Files => release.filesOpener(spec.target).nonEmpty
  }

  /** The flagged call `cancel UUID --target-is-lost H`: the checked source (PostgreSQL only: nothing else is read or
    * opened, and no target capability exists in this function's reach), then the decision the delivered IO takes.
    * A file-placed source additionally holds its byte root through the interlock around the one decision, and only
    * there: a replay of an ID already declared lost never calls the interlock and opens no directory. The answers of
    * the interlock keep their meaning: its acquisition refusals pass as they are, a busy root is the command's
    * `SourceBusy`, and an unknown failure of the directory stays unknown (it is sanitized, never a verdict). */
  private[chronicle] def declaring(spec: Spec, confirmation: Confirmation, release: Release, checkScratch: Path => Path,
    entrance: Option[Path => DiskImmutableBytes.Location], seams: Seams): Resource[IO, IO[LostTargetCancellation.Outcome]] = (for {
    chosen <- Resource.eval(sanitized(IO {
      val selected = select(spec)
      check((selected == Selection.Store) == entrance.isEmpty, Refusal.Placement)
      selected
    }))
    from <- source(spec, chosen, seams.database)
  } yield {
    val around: IO[Decision] => IO[Decision] = chosen match {
      case Selection.Store => decide => decide
      case files: Selection.Files => decide => IO.defer {
        val locate = entrance.getOrElse(throw TransferFailure(Refusal.Placement))
        seams.lostRoot(locate(files.source), files.pin, checkCandidates(files), decide).adaptError {
          case _: ByteFailure.Busy => TransferFailure(Refusal.SourceBusy)
        }
      }
    }
    from.declare(confirmation, released(spec, chosen, release), IO.blocking(checkScratch(spec.scratch)), around)
  }).handleErrorWith(error => Resource.eval(sanitized(IO.raiseError[IO[LostTargetCancellation.Outcome]](error))))

  /** After an ordinary cancel failed at its target's acquisition or first observation: read PostgreSQL again,
    * independently, and give the confirmation only if the source still stands Frozen or Cancelling in exactly the freeze
    * the failure carried, its checked authority still holds and the release still has the opener. Any failure of
    * this read, a stop, a retirement or a thaw in between gives none. It never opens the target. */
  private[chronicle] def offer(spec: Spec, release: Release, frozen: Frozen, database: OpenDatabase): IO[Option[Confirmation]] =
    IO(select(spec)).flatMap { chosen =>
      if (!released(spec, chosen, release)) IO.pure(Option.empty[Confirmation])
      else source(spec, chosen, database).use(from => IO(from.observed match {
        case SourceStanding.Frozen(f) if f == frozen => Option(Confirmation.of(f))
        case SourceStanding.Cancelling(c) if c.frozen == frozen => Option(Confirmation.of(c.frozen))
        case _ => Option.empty[Confirmation]
      }))
    }.handleError(_ => Option.empty[Confirmation])

  private def checkPair(mode: Mode, source: SourceStanding, target: TargetStanding, closed: Option[Frozen]): Unit = (mode, source, target) match {
    case (Mode.Run, _: SourceStanding.Active, _: TargetStanding.Empty) => ()
    // A closed cancellation already bound to this archive, request and target, and its negative at the target.
    case (Mode.Cancel, _: SourceStanding.Active, _: TargetStanding.Disabled) if closed.nonEmpty => ()
    case (Mode.Resume, _: SourceStanding.Frozen, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified) => ()
    case (Mode.Cancel, _: SourceStanding.Frozen, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified) => ()
    case (Mode.Cancel, _: SourceStanding.Cancelling, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified | _: TargetStanding.Disabled) => ()
    case (Mode.Resume, SourceStanding.Retired(r), TargetStanding.Verified(v)) if r.verified == v => ()
    case (Mode.Resume, SourceStanding.Retired(r), TargetStanding.Complete(c)) if c.retirement == r && c.verified == r.verified => ()
    case (_, _: SourceStanding.Retired, _) => throw TransferFailure(Refusal.WrongRetirement)
    case _ => throw TransferFailure(Refusal.WrongReservation)
  }

  private def frozenOf(standing: SourceStanding): Option[Frozen] = standing match {
    case _: SourceStanding.Active => None
    case SourceStanding.Frozen(frozen) => Some(frozen)
    case SourceStanding.Cancelling(cancelling) => Some(cancelling.frozen)
    case SourceStanding.Retired(retired) => Some(retired.reservation.frozen)
  }

  private[chronicle] def source(spec: Spec): Resource[IO, Source] =
    Resource.eval(sanitized(IO(select(spec)))).evalTap(chosen => sanitized(IO(check(chosen == Selection.Store, Refusal.Placement)))).flatMap(source(spec, _))

  private[chronicle] def source(spec: Spec, chosen: Selection): Resource[IO, Source] = source(spec, chosen, productionSeams.database)

  private[chronicle] def source(spec: Spec, chosen: Selection, database: OpenDatabase): Resource[IO, Source] = (for {
    saved <- Resource.eval(sanitized(bootstrap(spec)))
    config <- Resource.eval(IO {
      val manifest = spec.source.embedding match {
        case EmbeddingBlock.Declared(embedding) =>
          val declared = EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None)
          check(declared.id == saved.manifest.id, Refusal.Deployment)
          declared
        case _: EmbeddingBlock.Reported =>
          check(saved.source == ManifestSource.Reported, Refusal.Deployment)
          saved.manifest
      }
      configured("embedding")(spec.source.resolved(manifest))
    })
    trusted <- Resource.eval(IO.blocking(authority(config, saved, chosen.placement)))
    db <- Resource.fromAutoCloseable(IO.blocking(database(config, trusted.declaration.profiles)))
    fence = new PostgresTransferFence(db, trusted.bindings)
    standing <- Resource.eval(sanitized(fence.standing))
    _ <- Resource.eval(sanitized(IO.blocking(db.transaction { c =>
      val table = checkedSession(c, spec.sourceArchive)
      standing match {
        case _: SourceStanding.Active => checkActiveHistory(c, table, spec.invocation)
        case _ => ()
      }
      verifyStored(c, table, trusted)
    })))
    _ <- Resource.eval(sanitized(fence.standing.flatMap(s => IO(check(s == standing, Refusal.SourceChanged)))))
    history <- Resource.eval(sanitized(standing match {
      case _: SourceStanding.Active if spec.invocation.mode == Mode.Cancel => closedHistory(fence, spec, trusted)
      case _ => IO.pure[History]((None, None))
    }))
    _ <- Resource.eval(IO {
      val frozen = frozenOf(standing)
      frozen.foreach(bound(_, spec, trusted))
      spec.invocation.mode match {
        case Mode.Run => check(standing == SourceStanding.Active(spec.sourceArchive), Refusal.SourceChanged)
        case Mode.Resume => check(frozen.nonEmpty, Refusal.SourceChanged)
        case Mode.Cancel => check(!standing.isInstanceOf[SourceStanding.Retired], Refusal.WrongRetirement)
      }
    })
    recheck = sanitized(IO.blocking(db.transaction { c =>
      checkActiveHistory(c, checkedSession(c, spec.sourceArchive), spec.invocation)
    }))
    lent = chosen match {
      case files: Selection.Files => Some(new Lent(files.pin))
      case Selection.Store => None
    }
    from = new Source(spec.sourceArchive, standing, trusted, fence, recheck, history._1, history._2, db, lent, spec.invocation)
    _ <- Resource.eval(standing match {
      case SourceStanding.Frozen(f) => from.recheckFrozen(f, f.request)
      case _ => IO.unit
    })
  } yield from)

  // The backend and database a freeze names are the configured ones; a replacement is a different TargetId.
  private def bound(f: Frozen, spec: Spec, trusted: Authority): Unit = {
    requireHeader(f.header, spec.sourceArchive, spec.invocation.id, trusted.bindings)
    val backend = spec.target match {
      case Target.Mongo(endpoint, _) => Backend.MongoDB -> endpoint.database
      case Target.ClickHouse(endpoint, _) => Backend.ClickHouse -> endpoint.database
    }
    check((f.request.successor.backend, f.request.successor.database) == backend, Refusal.TargetChanged)
  }

  /** What an Active source's closed row for this ID says: the frozen request of an ordinary cancellation, or the
    * decision of a declaration that the target is lost. */
  private type History = (Option[Frozen], Option[Decision])

  /** An Active source with a closed row for this ID: the row's own evidence (what the fence stored when it thawed, or
    * when it declared the loss) must name this archive, this request ID and the configured target before any native
    * store is opened, so that a replacement database is never opened for it. The standing and the row are one
    * observation. */
  private def closedHistory(fence: PostgresTransferFence, spec: Spec, trusted: Authority): IO[History] =
    fence.closedStanding(spec.invocation.id).flatMap { (standing, row) => IO {
      check(standing == SourceStanding.Active(spec.sourceArchive), Refusal.SourceChanged)
      row.getOrElse(throw TransferFailure(Refusal.WrongReservation)) match {
        case LostTargetCancellation.Closed.Ordinary(saved) =>
          val frozen = saved.negative.cancelling.frozen
          check(frozen.request.id == spec.invocation.id && saved.negative.disabled.id == spec.invocation.id &&
            saved.negative.disabled.target == frozen.request.successor, Refusal.WrongReservation)
          bound(frozen, spec, trusted)
          (Option(frozen), Option.empty[Decision])
        case LostTargetCancellation.Closed.Lost(decision) =>
          check(decision.frozen.request.id == spec.invocation.id, Refusal.WrongReservation)
          bound(decision.frozen, spec, trusted)
          (Option.empty[Frozen], Option(decision))
      }
    }}

  private def bootstrap(spec: Spec): IO[AdoptedManifest] = Resource.fromAutoCloseable(IO.interruptibleMany(
    DatabaseWait.connection(spec.source.jdbcConfig, spec.source.databaseStartWait, _ => ()))).use { c => IO.blocking {
    DatabaseWait.reset(c, spec.source.databaseLimits)
    c.setAutoCommit(false)
    checkedSession(c, spec.sourceArchive)
    val adoption = saved(c)
    c.commit()
    adoption
  } }

  private def saved(c: Connection): AdoptedManifest = try EmbeddingLedger.saved(c).getOrElse(throw TransferFailure(Refusal.Deployment)) catch {
    case _: DomainError | _: IllegalStateException => throw TransferFailure(Refusal.Deployment)
  }

  // No serving entrance or layout repair. Never resolve a table through a trailing schema on the search path.
  private def checkedSession(c: Connection, archive: UUID): String => String = {
    Sql.exec(c, "SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY")
    Sql.exec(c, PostgresTransferFence.StartLock)
    val schema = Sql.one(c, "SELECT pg_catalog.current_schema()")(_.getString(1)).flatMap(Option(_))
      .getOrElse(throw TransferFailure(Refusal.SourceLayout))
    isolate(c, schema)
    val table = (name: String) => s"${quote(schema)}.${quote(name)}"
    val (_, layout, required) = PostgresLifecycle.searchFillSchema
    val ledger = table("ch_schema_migrations")
    val numbers = Sql.rows(c, s"SELECT version FROM ONLY $ledger WHERE version BETWEEN ? AND ?", required.min, layout)(_.getInt(1)).toSet
    check(required.subsetOf(numbers) && Sql.one(c, s"SELECT max(version) FROM ONLY $ledger")(_.getInt(1)).contains(layout), Refusal.SourceLayout)
    val controls = Sql.rows(c, s"SELECT archive FROM ONLY ${table("ch_transfer_control")} LIMIT 2")(_.getObject(1, classOf[UUID]))
    check(controls.size == 1, Refusal.SourceLayout)
    check(controls.head == archive, Refusal.SourceChanged)
    table
  }

  // The caller holds StartLock in the same read-only transaction. Both the fence decisions and the
  // archive's durable cancellation history are serialized by it.
  private def checkActiveHistory(c: Connection, table: String => String, invocation: TransferCommandConfig.Invocation): Unit = {
    val control = table("ch_transfer_control")
    check(Sql.one(c, s"SELECT phase='Active' FROM ONLY $control WHERE singleton")(_.getBoolean(1)).contains(true), Refusal.SourceChanged)
    val past = table("ch_transfer_cancellations")
    val closed = Sql.one(c, s"SELECT 1 FROM ONLY $past WHERE freeze_id=?", invocation.id.value)(_ => true).nonEmpty
    invocation.mode match {
      case Mode.Run => check(!closed, Refusal.SourceChanged)
      // A closed row consumes the ID but certifies nothing. `closedHistory` binds the row's own evidence to
      // this archive, request and target, and D's `cancelled` alone compares it with the target's negative.
      case Mode.Cancel => check(closed, Refusal.WrongReservation)
      case Mode.Resume => throw TransferFailure(Refusal.SourceChanged)
    }
  }

  private def quote(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""
  private def isolate(c: Connection, schema: String): Unit = {
    // Implicit pg_catalog precedes name resolution without becoming current_schema() for EmbeddingLedger.
    Sql.exec(c, "SELECT pg_catalog.set_config('search_path',?,true)", quote(schema) + ",pg_temp")
    ()
  }

  private def verifyStored(c: Connection, table: String => String, trusted: Authority): Unit = {
    def exists(query: String, args: Sql.Param*): Boolean = Sql.one(c, s"SELECT EXISTS($query)", args*)(_.getBoolean(1)).contains(true)
    trusted.placement match {
      case Placement.Store =>
        // These are the external placement's authority roots, including reservations without a live source.
        val external = exists(s"SELECT 1 FROM ONLY ${table("ch_file_sources")}") || exists(s"SELECT 1 FROM ONLY ${table("ch_file_objects")}") ||
          exists(s"SELECT 1 FROM ONLY ${table("ch_revisions")} WHERE files_binding IS NOT NULL") ||
          exists(s"SELECT 1 FROM ONLY ${table("ch_uploads")} WHERE files_binding IS NOT NULL")
        check(!external, Refusal.Placement)
      case Placement.Files(pin) =>
        // The pin is the caller's. The archive's own facts must each carry exactly it: a revision or an upload
        // without a binding (a database-placed one), a source, or an object reservation bound elsewhere refuses. No
        // fact, and no absence of facts, ever supplies a binding.
        val mine = java.util.HexFormat.of().formatHex(pin.encode)
        def foreign(relation: String, test: String): Boolean = exists(s"SELECT 1 FROM ONLY ${table(relation)} WHERE $test", mine)
        check(!foreign("ch_revisions", "files_binding IS DISTINCT FROM pg_catalog.decode(?,'hex')"), Refusal.Placement)
        check(!foreign("ch_uploads", "files_binding IS DISTINCT FROM pg_catalog.decode(?,'hex')"), Refusal.Placement)
        check(!foreign("ch_file_sources", "binding <> pg_catalog.decode(?,'hex')"), Refusal.Placement)
        check(!foreign("ch_file_objects", "reservation_binding IS NOT NULL AND reservation_binding <> pg_catalog.decode(?,'hex')"), Refusal.Placement)
    }
    val users = table("ponygirls_imperative_users")
    val wrongKey = trusted.keyId match {
      case None => exists(s"SELECT 1 FROM ONLY $users")
      case Some(key) => exists(s"SELECT 1 FROM ONLY $users WHERE totp_key_id IS DISTINCT FROM ?", key)
    }
    check(!wrongKey, Refusal.AccountKey)
    check(saved(c) == trusted.adoption, Refusal.Deployment)
    trusted.declaration.profiles.profiles.foreach { p =>
      check(exists(s"""SELECT 1 FROM ONLY ${table("ch_index_profiles")} p JOIN ONLY ${table("ch_embedding_spaces")} s ON s.id=p.embedding_space
        WHERE p.profile=? AND p.policy=? AND p.descriptor=?::jsonb AND s.id=? AND s.descriptor=?::jsonb""",
        p.profile, p.policy.toString, p.descriptor.noSpaces, p.embedding.id, p.embedding.json.noSpaces), Refusal.Deployment)
    }
    val declared = table("ch_users")
    trusted.declaration.users.foreach { u =>
      check(exists(s"SELECT 1 FROM ONLY $declared WHERE id=? AND login=? AND enabled=? AND credential=?",
        u.id, u.login, u.enabled, u.credential) && !exists(s"SELECT 1 FROM ONLY $users WHERE id=?", u.id), Refusal.Deployment)
    }
    // Removed declared users may be retained disabled, but an enabled unconfigured user must be imperative.
    val ids = Json.arr(trusted.declaration.users.map(u => Json.fromString(u.id))*).noSpaces
    check(!exists(s"SELECT 1 FROM ONLY $declared d WHERE d.enabled AND NOT (?::jsonb ?? d.id) AND NOT EXISTS(SELECT 1 FROM ONLY $users i WHERE i.id=d.id)", ids), Refusal.Deployment)
    val tokens = table("ponygirls_account_tokens")
    trusted.declaration.tokens.foreach { t =>
      val scopes = Json.arr(ChronicleAccounts.stored(t.scopes, t.operateJobs).map(Json.fromString)*).noSpaces
      check(exists(s"""SELECT 1 FROM ONLY $tokens WHERE id=? AND managed AND NOT revoked AND owner=? AND name=? AND digest=?
        AND to_jsonb(scopes) = ?::jsonb""", t.id.toString, t.owner, t.name, t.hash, scopes), Refusal.Deployment)
    }
    val tokenIds = Json.arr(trusted.declaration.tokens.map(t => Json.fromString(t.id.toString))*).noSpaces
    check(!exists(s"SELECT 1 FROM ONLY $tokens WHERE managed AND NOT revoked AND NOT (?::jsonb ?? id)", tokenIds), Refusal.Deployment)
  }

  private val UnixModeBits = Integer.parseInt("7777", 8)
  private val PrivateDirectoryMode = Integer.parseInt("700", 8)
  private val SharedWrite = Integer.parseInt("22", 8)
  private val Sticky = Integer.parseInt("1000", 8)
  private val Superuser = 0
  private val ScratchMember = "transfer.scratchDirectory"
  private val UnsafeMounts = Set("tmpfs", "ramfs", "nfs", "nfs4", "cifs", "smb", "smb2", "smb3", "9p", "ceph", "lustre", "glusterfs", "virtiofs")

  /** This checks ownership, exact mode bits, a symlink-free path, protected parents, the mount and effective write
    * access at inspection time; the exporter's exclusive lock acquisition is authoritative, and failure there calls
    * for cancelling the transfer rather than proceeding with unusable scratch. */
  private[chronicle] def checkedScratch(path: Path): Path = {
    if (!path.isAbsolute || path.normalize() != path || path == path.getRoot) throw Invalid(ScratchMember)
    checkedScratchWithin(path.getRoot, path)
  }

  /** Verify each name from an already trusted ancestor (the filesystem root at the command boundary). Each directory
    * from the base to the leaf is held through the POSIX bridge (`chronicle.posix`), opened relative to its held parent
    * and never followed, and must be the inode its name shows now (no-follow named facts: type, device and inode, read
    * with the owner and mode the rules judge) before the walk descends into it or returns. Nothing is created or
    * changed; every directory held is closed on every exit. The bridge's prerequisite refusal is this member's. */
  private[chronicle] def checkedScratchWithin(base: Path, path: Path): Path = inspectedScratch(base, path, _ => ())

  /** `checkedScratchWithin` with `observing` called just before each name's facts are read (a test changes a name there). */
  private[chronicle] def inspectedScratch(base: Path, path: Path, observing: Path => Unit): Path = configured(ScratchMember) {
    val proc = Path.of("/proc")
    def need(ok: Boolean): Unit = if (!ok) throw Invalid(ScratchMember)
    need(base.isAbsolute && base.normalize() == base && path.startsWith(base) && path.normalize() == path)
    need(Files.getFileStore(proc).`type`() == "proc")
    val uid = Files.getAttribute(proc.resolve("self"), "unix:uid").asInstanceOf[java.lang.Number].intValue()

    def descend(dir: PosixDirectory, name: Path, rest: List[String]): Unit = {
      val held = dir.stat()
      observing(name)
      val named = Files.readAttributes(name, "unix:dev,ino,uid,mode,isDirectory", LinkOption.NOFOLLOW_LINKS)
      def number(key: String): java.lang.Number = named.get(key).asInstanceOf[java.lang.Number]
      val owner = number("uid").intValue()
      val mode = number("mode").intValue()
      need(held.isDirectory && named.get("isDirectory") == java.lang.Boolean.TRUE &&
        held.identity == PosixIdentity(number("dev").longValue(), number("ino").longValue()))
      rest match {
        case segment :: tail =>
          // A sticky directory protects the next entry only if both owners are trusted.
          need((owner == Superuser || owner == uid) && ((mode & SharedWrite) == 0 || (mode & Sticky) != 0))
          Using.resource(dir.child(segment))(descend(_, name.resolve(segment), tail))
        case Nil =>
          need(owner == uid && (mode & UnixModeBits) == PrivateDirectoryMode)
          checkScratchLeafAccess(name)
      }
    }
    val rest = if (base == path) Nil else base.relativize(path).iterator().asScala.map(_.toString).toList
    val opened = try PosixDirectory.openRootSearch(base) catch { case _: PosixUnavailable => throw Invalid(ScratchMember) }
    Using.resource(opened)(descend(_, base, rest))
    path
  }

  private[chronicle] def checkScratchLeafAccess(leaf: Path): Unit = configured(ScratchMember) {
    val fs = Files.getFileStore(leaf)
    val mount = fs.`type`().toLowerCase(java.util.Locale.ROOT)
    if (fs.isReadOnly || UnsafeMounts(mount) || mount.startsWith("fuse") || !Files.isWritable(leaf)) throw Invalid(ScratchMember)
  }
}
