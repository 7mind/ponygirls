package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import chronicle.{AccessEpochs, ArchiveDeclaration, ArchiveLifecycle, ClaimOrderReseed, DeclaredUser, DomainError, IndexProfile, OwnerTarget, StorageFailure, StorageFailureClass}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, KeyRange, ReadLimits, ReadView, Row, WriteView}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailureClass as UnitFailure
import scala.collection.mutable

/** A member of a port that Chronicle's storage on ClickHouse does not have yet: `slice` of the design's section 7
  * builds it. No configuration can select this store, so no deployment reaches one. */
final class NotBuilt(what: String, slice: String) extends UnsupportedOperationException(s"$what is not built on ClickHouse yet (slice $slice of the design)")

/** How the engine's failures reach a caller of Chronicle's ports, which decides on the class of a
  * `chronicle.StorageFailure` and never on what a backend reported (the design's 2.5, the row of `StorageFailure`):
  *
  * | The engine's failure | Here |
  * |---|---|
  * | `store-unavailable`, `admission-full`, `admission-timeout` | `Unavailable` |
  * | `outcome-unknown` | `OutcomeUnknown` |
  * | `unit-too-long` | `DeadlineExceeded` |
  * | `runtime-closed` | `Closed` |
  * | `conflict-with-writer`, `unit-too-large` | passed on as the engine raised them, `ponygirls.storage.StorageFailure`: to every caller a failure of Chronicle's class `ConflictWithWriter` or `UnitTooLarge`, which `chronicle.StorageFailure.classOf` answers for the common type (the design's C3 and C7; slice S2-PC1 made the two vocabularies one) |
  * | `store-fault`, `lease-ended` | passed on: after the first the service stops; no unit of this storage relies on a lease yet |
  *
  * The state of the failure is the engine's code. What a unit's work threw (a `DomainError`, a storage failure of the
  * adapter's own) is passed on as it is. */
private[clickhouse] object Failures {
  private def classified(failureClass: StorageFailureClass, code: String, origin: Throwable): StorageFailure = StorageFailure(failureClass, Some(code), origin)
  def ofStore(error: Throwable): Throwable = error match {
    case failure: ponygirls.storage.StorageFailure => failure.failureClass match {
      case UnitFailure.OutcomeUnknown => classified(StorageFailureClass.OutcomeUnknown, failure.failureClass.code, failure)
      case UnitFailure.UnitTooLong => classified(StorageFailureClass.DeadlineExceeded, failure.failureClass.code, failure)
      case UnitFailure.ConflictWithWriter | UnitFailure.UnitTooLarge => failure
    }
    case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Unavailable => classified(StorageFailureClass.Unavailable, failure.code, failure)
    case failure: RuntimeFailure if failure.code == "runtime-closed" => classified(StorageFailureClass.Closed, failure.code, failure)
    case failure: RuntimeFailure if failure.code == "admission-full" || failure.code == "admission-timeout" => classified(StorageFailureClass.Unavailable, failure.code, failure)
    case other => other
  }
}

/** The two counters of AccessEpochs as rows ([[ChronicleKinds.Epoch]]). A unit that makes a change the port's list
  * counts puts the counter's next value in its own block, so the change and the advance take effect together or not at
  * all (the design's M6): there is no trigger. */
private[clickhouse] object Epochs {
  val unprepared = "no start has prepared this store"
  /** The counter under `key` in the unit's state. On a store without the layout's row no start has ended: the reading
    * fails as the store fails. A store that a start prepared and that holds no counter is inconsistent: `unavailable`
    * names the counter for the refusal `security-state`. */
  def read(view: ReadView, key: String, unavailable: String): Long = view.get(ChronicleKinds.Epoch.name, key) match {
    case Some(row) => EpochRow.value(row)
    case None =>
      if (view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey).isEmpty)
        throw StorageFailure(StorageFailureClass.Fault, Some("unprepared"), new IllegalStateException(unprepared))
      throw DomainError("security-state", unavailable)
  }
  val SecurityUnavailable = "security epoch is unavailable"
  def security(view: ReadView): Long = read(view, ChronicleKinds.SecurityKey, SecurityUnavailable)
  def indexing(view: ReadView): Long = read(view, ChronicleKinds.IndexingKey, "indexing epoch is unavailable")
  /** Advances the security epoch from `current`, its value in the unit's state, by `changes`: the changes this unit
    * made that the epoch counts. Without one nothing is put. */
  def secure(view: WriteView, current: Long, changes: Int): Unit =
    if (changes > 0) view.put(EpochRow.row(ChronicleKinds.SecurityKey, Math.addExact(current, changes.toLong)))
}

/** The users of the store ([[ChronicleKinds.User]]) with the row of each one's login ([[ChronicleKinds.Login]]): what a
  * start reconciles, and what a later slice's credential store builds on. */
private[clickhouse] object Users {
  /** Rows of a page: a user's row is a few hundred bytes, so a page stays far below an answer's bound. */
  val PageRows = 1000
  /** Every row of `kind` in the unit's state, page by page, given its first page of `PageRows` rows at the most. */
  def rest(view: ReadView, kind: Kind, first: Vector[Row]): Vector[Row] = {
    val rows = Vector.newBuilder[Row] ++= first
    var last = first
    while (last.size == PageRows) {
      last = view.range(kind.page()(Some(last.last.key), PageRows))
      rows ++= last
    }
    rows.result()
  }
  def all(view: ReadView): Vector[StoredUser] = rest(view, UserRow.kind, view.range(UserRow.kind.page()(None, PageRows))).map(UserRow.value)
  /** Writes `user` in place of `known`, the user's row in the unit's state (None: the store does not know the user):
    * its row, when it differs. Returns whether that is a change the security epoch counts: another login, credential
    * or `enabled` of a user the store knew. A new user is no change of a user. The caller advances the epoch by the
    * changes of its unit ([[Epochs.secure]]) and keeps the logins' rows. */
  def put(view: WriteView, known: Option[StoredUser], user: StoredUser): Boolean = {
    if (!known.contains(user)) view.put(UserRow.row(user))
    known.exists(user.changes)
  }
  /** One unit's change of whether a user is enabled, as the account plane's projection of a suspended or an activated
    * account makes it: the user's row and the security epoch's advance in one block, or nothing when the user is as
    * asked or unknown. One statement reads the user and the counter. */
  def enable(view: WriteView, id: String, enabled: Boolean): Unit = {
    val found = view.getAll(Vector(UserRow.kind.name -> UserRow.kind.key(id), ChronicleKinds.Epoch.name -> ChronicleKinds.SecurityKey), Nil).rows
    found(0).map(UserRow.value).foreach { known =>
      val changes = if (put(view, Some(known), known.copy(enabled = enabled))) 1 else 0
      Epochs.secure(view, found(1).map(EpochRow.value).getOrElse(throw DomainError("security-state", Epochs.SecurityUnavailable)), changes)
    }
  }
}

/** Chronicle's storage in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the one
  * object that is to implement every storage port of Chronicle, as the in-memory archive does, over the kinds of
  * [[ChronicleKinds]] in the database's `control` table and the staged tables of [[ChronicleTables]]. This is its
  * skeleton (slice A0 of `docs/drafts/20261201-1717-chronicle-clickhouse-design.md`): [[AccessEpochs]] and the first
  * phase of [[ArchiveLifecycle.start]]. No configuration selects it.
  *
  * '''One state.''' Every operation of a port is one unit of `engine`: its reads are of the state at the head it
  * opened at, and what it writes is one block of the log or nothing. An operation that only reads is a unit that only
  * reads, which waits for no unit that writes, of this process or another.
  *
  * '''Order.''' One engine for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive. Between processes nothing waits: of two units that read the same head, whatever they name,
  * one commits and the other fails with the engine's `conflict-with-writer` and writes nothing; made again, it reads
  * the new head. A unit that puts nothing sends no block and cannot fail so.
  *
  * '''Bounds.''' A unit ends within the engine's bound from its opening read (60 s in production) or fails
  * `unit-too-long`, here a storage failure of the class `DeadlineExceeded`; it is one block, `unit-too-large` beyond.
  *
  * '''Failures of the store''' are classified by [[Failures]].
  *
  * The ports are synchronous, as PostgreSQL's are: an operation runs its unit to its end on `runtime` and blocks the
  * calling thread meanwhile, which is a blocking thread of its caller (`Main` runs a start so). */
final class ClickHouseStorage(engine: ClickHouseEngine, runtime: IORuntime) extends ArchiveLifecycle with AccessEpochs {
  private def run[A](unit: IO[A]): A = try unit.unsafeRunSync()(using runtime) catch { case scala.util.control.NonFatal(error) => throw Failures.ofStore(error) }
  /** A unit of this storage that only reads, for what is package-private until its port is built. */
  private[clickhouse] def reading[A](work: ReadView => A): A = run(engine.read(work))
  /** A unit of this storage that may write. */
  private[clickhouse] def writing[A](work: WriteView => A): A = run(engine.write(work))

  // AccessEpochs. Each reading is a unit that only reads: the opening read and the counter's key, two statements; a
  // third, the layout's key, only where the counter is not there.
  def security(): Long = reading(Epochs.security)
  def indexing(): Long = reading(Epochs.indexing)

  // ArchiveLifecycle.
  /** The tables, by repeatable statements that leave an existing table as it is (several statements, not atomic: what
    * a failed call created stays and the next call uses it); then the first phase, one unit ([[firstPhase]]). This
    * store has no later phase: no earlier release wrote one. A second process that commits between this unit's opening
    * read and its block makes it fail `conflict-with-writer`; nothing of it exists then, and the start made again
    * reads what the other wrote. `report` gets the fill's line once the unit has committed. */
  def start(declaration: ArchiveDeclaration, report: String => Unit): Unit = {
    run(engine.createTables(ChronicleTables.all(declaration.profiles.profiles.map(_.embedding.dimensions))))
    val filled = writing(firstPhase(_, declaration))
    report(ArchiveLifecycle.startFillLine(filled))
  }

  /** The first phase of a start, in the port's order, as far as this storage keeps what the phase works on; it returns
    * the number of jobs whose claim-order values it filled.
    *
    * Reads: one statement gives the layout's row, the two counters, the rows of the declaration's profiles and spaces
    * and the first page of the users, of the logins and of the targets (a page of each more for every
    * [[Users.PageRows]] rows beyond it). The declaration is read inside the unit, each part where its step needs it:
    * one that cannot be read refuses the unit, which then sends no block.
    *
    * Writes, all in the unit's one block, and only the rows that differ from the state read: a second start with the
    * same declaration puts nothing and sends no block.
    *
    *  1. The layout. A store without the layout's row is laid out: the row with [[ChronicleKinds.LayoutVersion]] and
    *     both counters at 0. A store of another number is refused, `migration-required`, before any other row is read.
    *  1. Jobs (superseded ones, the fill of claim-order values, the partial answers of superseded jobs): this storage
    *     keeps no job yet (slice A2), so none is filled.
    *  1. The declaration's profiles are registered: a space and a profile that the store does not know are written;
    *     one it knows must be described the same, or the start is refused, `config`.
    *  1. The users. Every user the store knows is disabled, then each declared user is written in the declaration's
    *     order; the block holds each user's last row. A declared login that another user holds at that point, declared
    *     or not, is refused by the store: a storage failure of the class `Fault`. Each user whose login, credential or
    *     `enabled` differs in the end from what the store held advances the security epoch by one; a new user and a
    *     user written as it was advance nothing.
    *  1. The switch of the imperative accounts and the configured tokens are read, so that a declaration that cannot
    *     give them refuses the start here; neither is kept yet (the credential store, slice A5), and no session is
    *     deleted.
    *  1. Every user without a target gets the declaration's preferred profile at epoch 0. */
  private def firstPhase(view: WriteView, declaration: ArchiveDeclaration): Int = {
    import ChronicleKinds.*
    val profiles = declaration.profiles.profiles
    val registry = (profiles.map(profile => Space.name -> SpaceRow.kind.key(profile.embedding.id)) ++ profiles.map(profile => Profile.name -> ProfileRow.kind.key(profile.profile))).distinct
    val own = Vector(Layout.name -> LayoutKey, Epoch.name -> SecurityKey, Epoch.name -> IndexingKey)
    val pages = Vector[KeyRange](User.page()(None, Users.PageRows), Login.page()(None, Users.PageRows), Target.page()(None, Users.PageRows))
    val asked = own ++ registry.take(ReadLimits.MaxKeys - own.size)
    val found = view.getAll(asked, pages)
    val stored = (asked.zip(found.rows) ++ registry.drop(asked.size - own.size).map(key => key -> view.get(key._1, key._2))).collect { case (key, Some(row)) => key -> row }.toMap

    // 1. The layout, before any other row is decoded.
    stored.get(Layout.name -> LayoutKey) match {
      case None =>
        view.put(LayoutRow.row(LayoutVersion))
        List(SecurityKey, IndexingKey).foreach(key => if (!stored.contains(Epoch.name -> key)) view.put(EpochRow.row(key, 0L)))
      case Some(row) => if (!LayoutRow.version(row).contains(LayoutVersion)) throw DomainError("migration-required",
        s"this ClickHouse store is of layout ${row.body}, and this release reads and writes layout $LayoutVersion: start the release that wrote it")
    }
    // The security epoch as the unit holds it: 0 in a store this unit lays out. A laid-out store without it is
    // inconsistent, and no counter is ever started again.
    val security = stored.get(Epoch.name -> SecurityKey).map(EpochRow.value)
      .getOrElse(if (stored.contains(Layout.name -> LayoutKey)) throw DomainError("security-state", Epochs.SecurityUnavailable) else 0L)

    // 2. Jobs: none is kept yet.
    val filled = 0

    // 3. The registry of profiles.
    profiles.foreach { (profile: IndexProfile) =>
      stored.get(Space.name -> SpaceRow.kind.key(profile.embedding.id)) match {
        case None => view.put(SpaceRow.row(profile))
        case Some(row) => if (!SpaceRow.same(row, profile)) throw DomainError("config", "immutable embedding space descriptor mismatch")
      }
      stored.get(Profile.name -> ProfileRow.kind.key(profile.profile)) match {
        case None => view.put(ProfileRow.row(profile))
        case Some(row) => if (!ProfileRow.same(row, profile)) throw DomainError("config", "immutable index profile descriptor mismatch")
      }
    }

    // 4. The users: all disabled, then the declared ones written, over the users as the unit read them.
    val known = Users.rest(view, User, found.ranges(0)).map(UserRow.value).map(user => user.id -> user).toMap
    val users = mutable.Map.from(known.view.mapValues(_.copy(enabled = false)))
    declaration.users.foreach { (declared: DeclaredUser) =>
      if (users.exists((id, user) => id != declared.id && user.login == declared.login))
        throw StorageFailure(StorageFailureClass.Fault, Some("login-held"), new IllegalStateException("a login is held by one user of the store"))
      users(declared.id) = StoredUser(declared.id, declared.login, declared.enabled, declared.admin, declared.credential)
    }
    val changed = users.valuesIterator.count(user => Users.put(view, known.get(user.id), user))
    // The logins' rows, as the users hold them in the end: a row for each, none for a login nobody holds any more.
    val logins = Users.rest(view, Login, found.ranges(1)).map(LoginRow.value).toMap
    val held = users.valuesIterator.map(user => user.login -> user.id).toMap
    logins.keysIterator.filterNot(held.contains).foreach(login => view.delete(Login.name, Login.key(login)))
    held.foreach((login, id) => if (!logins.get(login).contains(id)) view.put(LoginRow.row(login -> id)))
    Epochs.secure(view, security, changed)

    // 5. Read for their refusals; kept by the credential store, which is not built.
    declaration.accountsEnabled
    declaration.tokens

    // 6. The targets.
    val targets = Users.rest(view, Target, found.ranges(2)).map(TargetRow.value).toMap
    val preferred = OwnerTarget(declaration.profiles.preferred.profile, 0L)
    users.keysIterator.filterNot(targets.contains).foreach(owner => view.put(TargetRow.row(owner -> preferred)))
    filled
  }

  def reseedClaimOrder(): ClaimOrderReseed = throw new NotBuilt("ArchiveLifecycle.reseedClaimOrder", "A2")
  def activeImperativeAccounts(): Int = throw new NotBuilt("ArchiveLifecycle.activeImperativeAccounts", "A5")
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = throw new NotBuilt("ArchiveLifecycle.imperativeAccountsSealedByAnotherKey", "A5")
}
