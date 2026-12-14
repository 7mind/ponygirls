package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{ArchiveDeclaration, Config, DomainError, IndexProfileCatalog, StorageFailure}
import chronicle.storage.files.ByteFailure
import chronicle.storage.transfer.TransferFailure
import ponygirls.auth.mongodb.MongoAccountTransferData
import java.nio.file.Path
import java.util.UUID
import ponygirls.mongodb.{MongoEndpoint, MongoInventory, MongoLimits, MongoStore, Query, ReadUnit, WriteUnit}
import scala.util.control.NonFatal

/** Dark entrance that starts a wholly NEW deployment, its bytes in the store, under a declared embedding identity.
  * It is neither the joined-only entrance ([[MongoSearchReady.start]], which starts from a bare archive and refuses a
  * pristine or partial one) nor the strict reopen: it reads what is there first ([[observe]]), starts only a
  * database that nothing has started ([[Standing.New]], or the DDL residue of an earlier attempt of this entrance,
  * [[Standing.Prepared]]), and answers every other state by a typed [[Refused]] that names it. It repairs and adopts
  * nothing it did not find in one of those two states.
  *
  * A new deployment is made in two real starts of the guarded lifecycle, with the one [[MongoSearchStartup.Resolved]]
  * that the caller made before the call and never a resolution of this entrance's own:
  *  1. the bare start of the archive (`MongoStorage.start` of a storage without search units), whose first writer
  *     must find the head at its pristine value in its own unit ([[Fence]]);
  *  2. the joined start (`MongoSearchStartup.start`), which prepares the joined collections, adopts the identity and
  *     writes the receipt in one unit.
  *
  * '''What survives an interruption''' (nothing of MongoDB's DDL is transactional; no declaration, adoption or receipt
  * is ever written outside the two units):
  *  - before or inside the first unit: the collections and indexes of the bare catalogue that were made, and the
  *    head at 0 ([[Standing.Prepared]], or [[Standing.New]] if nothing was made). No layout document, user, target,
  *    registry row, adoption or receipt exists. The next call of this entrance re-enters it: the statements leave what
  *    exists as it is.
  *  - after the first unit and before the second: the bare archive is laid out with the declaration, and has no
  *    adoption and no receipt, possibly with some of the joined collections ([[Standing.Bare]]). It cannot be told
  *    from an ordinary bare archive, so this entrance refuses it: the joined-only entrance finishes it, with the same
  *    resolution when the ledger is unchanged.
  *  - after the second unit: [[Standing.Joined]], which the strict reopen checks.
  *
  * Against a transfer's reservation the guard of the unit and the head are the whole fence ([[MongoStorage.start]]):
  * a reservation that commits first makes the first unit fail `transfer-reserved` (the DDL that the entrance made
  * remains, empty); one that commits after the unit began makes the unit fail `conflict-with-writer`; a reservation
  * cannot be made once the first unit committed. Inventory is an observation, not a lock. No selector calls this. */
private[mongodb] object MongoDeclaredBootstrap {
  enum Reason {
    /** The layout document is of another number than this release's. */
    case LayoutNumber
    /** The bytes are not in the store: a disk placement was asked for, or the archive is placed on disk. */
    case Placement
    /** An object or index that no bare start of this release makes, or a head that is not pristine, before any layout. */
    case Foreign
    /** Documents, or a head that moved, with no layout document. */
    case Unlaid
    /** Laid out, but the bare catalogue is incomplete or an index is incompatible: an existing broken archive. */
    case Incomplete
    /** The head moved between the observation and the unit that decides. */
    case Moved
    /** Transfer rows that are not a state this release reads. */
    case TransferRows
    /** A new archive starts only under its declared identity, and the resolution is a reported one. */
    case Identity
  }
  enum Standing {
    /** The database holds no object at all. */
    case New
    /** The head at 0, and only empty objects of the bare catalogue that a bare start makes; the importer would
      * accept the same database as empty. The residue of an interrupted first start, to be re-entered. */
    case Prepared
    /** Laid out and complete, no joined receipt: an ordinary bare archive (or an interrupted joined start). */
    case Bare
    /** A disk placement only: laid out, the root reserved in the archive's binding, no receipt (an interrupted first adoption). */
    case Reserved
    /** Carries the joined installation receipt. */
    case Joined
    /** Reserved, verified, disabled or completed by a transfer (`None`: transfer rows with no state). */
    case Transfer(mode: Option[MongoTransferJournal.Mode])
    case Unsafe(reason: Reason)

    def starts: Boolean = this == Standing.New || this == Standing.Prepared
    def remedy: String = this match {
      case Standing.New | Standing.Prepared => "nothing to do"
      case Standing.Bare | Standing.Reserved => "the archive is laid out and has no joined installation: start it by the joined entrance, which adopts the declared identity"
      case Standing.Joined => "the archive is installed: reopen it, or start it again by the joined entrance"
      case Standing.Transfer(_) => "the archive belongs to a transfer: leave it to the transfer"
      case Standing.Unsafe(_) => "this entrance repairs nothing: inspect the database by hand"
    }
  }

  final class Refused(val standing: Standing) extends RuntimeException(s"declared MongoDB bootstrap refused: $standing; ${standing.remedy}")

  /** Places the caller can stop an attempt at, for a case; none in a process that serves. */
  final case class Hooks(observed: () => Unit = () => (), laid: () => Unit = () => ())
  object Hooks { val none: Hooks = Hooks() }

  /** Read-only: opens a store, creates nothing. */
  def observe(endpoint: MongoEndpoint, runtime: MongoLimits): IO[Standing] = observe(endpoint, runtime, disk = false)

  /** `disk`: the standing as a selection of a file root sees it (the binding and the receipt must name a root). */
  def observe(endpoint: MongoEndpoint, runtime: MongoLimits, disk: Boolean): IO[Standing] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(endpoint, runtime, "chronicle-declared-observe")))
      .use(store => IO.blocking(standing(store, endpoint, disk)))

  /** The release unit's choice for a store of in-store bytes whose archive nothing has started: this, in the place of
    * [[MongoSearchReady.start]]. `resolved` is the caller's resolution of the declared identity, made on
    * [[MongoSearchReady.saved]] before the call. Any state but a new one fails [[Refused]]. */
  def start(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit): Resource[IO, MongoSearchReady] =
    startWith(settings, resolved, report, Hooks.none, UnitSeam.none)

  private[mongodb] def startWith(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit,
      hooks: Hooks, seam: UnitSeam): Resource[IO, MongoSearchReady] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(settings.endpoint, settings.runtime, "chronicle-declared-bootstrap"))).evalMap { store =>
      IO.blocking {
        settings.placement match {
          case MongoSearchReady.Placement.Native => ()
          case _: MongoSearchReady.Placement.Disk => throw new Refused(Standing.Unsafe(Reason.Placement))
        }
        val entry = declare(store, settings, resolved, hooks, seam)
        MongoSearchReady.delivered(entry, resolved, entry.start(resolved, report))
      }
    }

  /** The launcher's entrance: it classifies what the database holds, as the selected placement sees it, and takes
    * ONE route, never trying another after a refusal. `declared`: the resolution is the declared identity. A new or
    * prepared database is declared first (in store: [[startWith]]; on a disk: the root is judged adoptable before
    * anything is made, then the same fenced bare declaration, then the joined start, which reserves, adopts and opens
    * the root as for any bare archive); a bare, reserved or joined one is started by the joined start, which
    * reconciles a changed declaration and never recreates a root; every other standing, a transfer's and a finished
    * import's among them, is refused by its type, and nothing is made. */
  def launch(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, declared: Boolean,
      report: String => Unit): Resource[IO, MongoSearchReady] =
    launchWith(settings, resolved, declared, report, Hooks.none, UnitSeam.none, IO.unit, MongoSearchReady.DiskAccess.confined)

  private[mongodb] def launchWith(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, declared: Boolean,
      report: String => Unit, hooks: Hooks, seam: UnitSeam, afterReservation: IO[Unit],
      access: MongoSearchReady.DiskAccess): Resource[IO, MongoSearchReady] = {
    def joined = MongoSearchReady.startWith(settings, resolved, report, afterReservation, seam, access)
    def refuse(found: Standing) = Resource.raiseError[IO, MongoSearchReady, Throwable](new Refused(found))
    Resource.eval(observe(settings.endpoint, settings.runtime, onDisk(settings))).flatMap {
      case Standing.New | Standing.Prepared if !declared => refuse(Standing.Unsafe(Reason.Identity))
      case Standing.New | Standing.Prepared => settings.placement match {
        case MongoSearchReady.Placement.Native => startWith(settings, resolved, report, hooks, seam)
        case MongoSearchReady.Placement.Disk(path) =>
          Resource.eval(IO.blocking(eligible(path, access)).flatMap(_ => declaring(settings, resolved, hooks, seam))).flatMap(_ => joined)
      }
      case Standing.Bare | Standing.Reserved | Standing.Joined => joined
      case other => refuse(other)
    }
  }

  private def onDisk(settings: MongoSearchReady.Settings): Boolean = settings.placement.isInstanceOf[MongoSearchReady.Placement.Disk]

  /** Whether a root could take a first binding: its identity and entries are looked at, nothing is made or written.
    * A root that holds a marker (another archive's, or this one's) or anything foreign is refused here, before the
    * archive is committed to a placement; the binding that is later reserved is another one for the same inode. */
  private def eligible(path: Path, access: MongoSearchReady.DiskAccess): Unit =
    access.checkAdoptable(path, access.reserve(path, UUID.randomUUID()))

  private def declaring(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, hooks: Hooks, seam: UnitSeam): IO[Unit] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(settings.endpoint, settings.runtime, "chronicle-declared-bootstrap")))
      .use(store => IO.blocking { declare(store, settings, resolved, hooks, seam); () })

  /** The fenced bare declaration: only a new or prepared database, and only while the head is still pristine. */
  private def declare(store: MongoStore, settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved,
      hooks: Hooks, seam: UnitSeam): MongoSearchStartup = {
    val found = standing(store, settings.endpoint, onDisk(settings))
    if (!found.starts) throw new Refused(found)
    val fenced = new Fence(seam)
    val entry = MongoSearchStartup.on(store, settings.endpoint, settings.config, settings.limits, fenced, MongoFilePlacement.Native)
    store.read(unit => MongoSearchStartup.requireCurrentDecision(unit, resolved, entry.catalog.preferred))
    hooks.observed()
    // The bare start is the plain storage's: a storage with search units writes the account admission into the
    // retrieval collections in its own start, and the joined start's layout would then find data and refuse.
    new MongoStorage(store, settings.config, entry.catalog, settings.limits, fenced, MongoFilePlacement.Native)
      .start(ArchiveDeclaration.of(settings.config, entry.catalog), _ => ())
    fenced.laid()
    hooks.laid()
    entry
  }

  /** The unit of the first start decides in its own snapshot: the head is still the pristine one. What is observed
    * before is not a lock; this is where a writer that won in between, a transfer's reservation among them, is seen. */
  private final class Fence(inner: UnitSeam) extends UnitSeam {
    @volatile private var pristine = true
    def laid(): Unit = pristine = false
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = inner.unit(name, work)
    def left(name: String): Unit = inner.left(name)
    def part(part: StagedPart): Unit = inner.part(part)
    override def uploadPartChecked(): Unit = inner.uploadPartChecked()
    override def archiveInstalled(): Unit = inner.archiveInstalled()
    override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = {
      val deciding = inner.archiveInstallation(work)
      if (!pristine) deciding
      else unit => {
        if (unit.head != 0L) throw new Refused(Standing.Unsafe(Reason.Moved))
        deciding(unit)
      }
    }
  }

  private def standing(store: MongoStore, endpoint: MongoEndpoint, disk: Boolean): Standing = {
    val observed = MongoInventory.read(endpoint, store.limits)
    store.read(unit => classify(unit, observed, new MongoTransferInventory(store, endpoint), disk))
  }

  private def populated(unit: ReadUnit, collection: Collection): Boolean =
    collection.in(unit).first(Query.all.projected(ContentRows.only("_id"))).nonEmpty

  private def transfer(unit: ReadUnit): Option[Standing] = try {
    MongoTransferJournal.current(unit).map(state => Standing.Transfer(Some(state.mode))).orElse(
      Option.when(MongoTransferJournal.anchored(unit) || Vector(MongoTransferJournal.control, MongoTransferJournal.journal,
        MongoTransferJournal.anchor).exists(populated(unit, _)))(Standing.Transfer(None)))
  } catch {
    case failure: StorageFailure => throw failure
    case NonFatal(_) => Some(Standing.Unsafe(Reason.TransferRows))
  }

  private lazy val bareNames: Set[String] =
    Catalogue.all.map(_.name).toSet ++ MongoAccountTransferData.catalogue.keySet

  private def classify(unit: ReadUnit, observed: MongoInventory.Database, importer: MongoTransferInventory, disk: Boolean): Standing =
    transfer(unit).getOrElse {
      if (observed.objects.isEmpty) Standing.New
      else Layout.held(unit) match {
        case None => unlaid(observed, importer)
        case Some(held) if held != Layout.Number.toString => Standing.Unsafe(Reason.LayoutNumber)
        case Some(_) => laid(unit, observed, disk)
      }
    }

  private def unlaid(observed: MongoInventory.Database, importer: MongoTransferInventory): Standing = {
    val reservable = try { importer.empty(observed).requireEmpty(); true } catch { case _: TransferFailure => false }
    if (reservable && observed.objects.forall(obj => observed.runtime.contains(obj) || bareNames(obj.name))) Standing.Prepared
    else if (observed.generation.exists(_ > 0L) || observed.objects.exists(obj => !observed.runtime.contains(obj) && obj.hasDocuments)) Standing.Unsafe(Reason.Unlaid)
    else Standing.Unsafe(Reason.Foreign)
  }

  /** Laid out. What the archive holds of a placement is judged against the selected one: a disk selection needs the
    * binding (and a receipt that names its root) or neither; a missing or damaged binding of an installed disk archive
    * is `Placement`, and is never made again from a path. */
  private def laid(unit: ReadUnit, observed: MongoInventory.Database, disk: Boolean): Standing = {
    def holds(code: String)(check: => Unit): Boolean = try { check; true } catch { case error: DomainError if error.code == code => false }
    val complete = holds(MongoSearchStartup.BareLayoutRequired)(Catalogue.requireBare(observed))
    def placed: Standing = {
      val root = if (disk) MongoFilePlacement.binding(unit) else None
      MongoFilePlacement.requirePlacement(unit, root)
      val receipt = MongoSearchStartup.installed(unit, root)
      MongoFilePlacement.requireSelection(!(disk && root.isEmpty && receipt))
      MongoFilePlacement.requireSelection(root.forall(held => observed.runtime.flatMap(_.uuid).contains(held.archive)))
      if (disk && !receipt) MongoFilePlacement.requireFreshDisk(unit, reserved = root.nonEmpty)
      if (!complete || (root.nonEmpty && !holds("migration-required")(Catalogue.requireExternal(observed)))) Standing.Unsafe(Reason.Incomplete)
      else if (receipt) Standing.Joined
      else if (root.nonEmpty) Standing.Reserved
      else Standing.Bare
    }
    try placed catch {
      case error: DomainError if error.code == "file-placement" => Standing.Unsafe(Reason.Placement)
      case _: ByteFailure.Binding => Standing.Unsafe(Reason.Placement)
    }
  }
}
