package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{AccountAdmission, AccountReading, AccountUnit, AccountUnits, Check, ChronicleAccounts, Identity, OwnerTarget, RunAuthority, RunAuthorization, StorageFailure, StorageFailureClass}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{AccountCredential, AccountEffects, AccountFailure, AccountGrant, AccountIssued, AccountReads, AccountSessions, AccountStore,
  AccountUser, DeclaredDirectory, Derived, IdentityHistory, ImperativeAccounts, ImperativePolicy, ImperativeSettings, IndexingChoice, IndexingPolicy,
  IndexingPreference, IndexingPreferences, IndexingService, ManagedToken}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{Columns, Found, KeyRange, ReadView, Record, Row, SnapshotQuery, StagedTable, WriteView}
import ponygirls.retrieval.RetrievalUnit
import scala.util.control.NonFatal

private[clickhouse] final class ClickHouseAccountUnits(storage: ClickHouseStorage, clock: Clock, profile: () => String,
    search: () => Option[ClickHouseSearchUnits]) extends AccountUnits {
  import ClickHouseSearchAdmission.Effects

  private val observer = new AtomicReference[Option[ClickHouseSearchAdmission.Observer]](None)
  private[clickhouse] def observingAdmission[A](hooks: ClickHouseSearchAdmission.Observer)(work: => A): A = {
    require(observer.compareAndSet(None, Some(hooks)), "an admission observer is already installed on this handle")
    try work finally observer.set(None)
  }
  private val retrievalObserver = new AtomicReference[Option[(String, String) => Unit]](None)
  private[clickhouse] def observingRetrievalMutations[A](after: (String, String) => Unit)(work: => A): A = {
    require(retrievalObserver.compareAndSet(None, Some(after)), "a retrieval observer is already installed on this handle")
    try work finally retrievalObserver.set(None)
  }
  private[clickhouse] def afterAdmissionMutation(namespace: String, operation: String): Unit = {
    operation match {
      case "setAdmissionEnabled" | "setAdmissionMembership" => observer.get().foreach(_.afterMutation(namespace, operation))
      case _ => ()
    }
    retrievalObserver.get().foreach(_(namespace, operation))
  }
  def installingAdmission[A](view: WriteView, declared: Int)(install: WriteView => A): A =
    ClickHouseSearchAdmission.installing(view, search(), declared, observer.get())(install)

  def read[A](work: AccountReading => A): A = storage.reading(joinReading(_)(work))
  def write[A](work: AccountUnit => A): A = storage.writing(joinWriting(_)(work))

  def joinReading[A](view: ReadView)(work: AccountReading => A): A =
    ClickHouseAccounts.reading(view, clock, ChronicleAccounts.rules)(rows => work(new Projection(view) { val accounts = rows }))

  def joinWriting[A](view: WriteView)(work: AccountUnit => A): A = joining(view)((_, joined) => work(joined))

  def joining[A](view: WriteView)(work: (AccountWrites, AccountUnit) => A): A = search() match {
    case None => joiningWith(view, Effects.Off)(work)
    case Some(index) =>
      val pending = new AccountAdmission.Pending
      val answer = joiningWith(view, Effects.Deferred(pending))(work)
      if (pending.checkpoint > 0) AccountAdmission.boundary {
        index.admissionOn(view, ClickHouseSearchAdmission.Batch.Changes(pending))
      }
      answer
  }

  def joiningOn[A](view: WriteView, pieces: RetrievalUnit, heads: RetrievalUnit)(work: (AccountWrites, AccountUnit) => A): A =
    joiningWith(view, Effects.Joined(pieces, heads))(work)

  private def joiningWith[A](view: WriteView, admission: Effects)(work: (AccountWrites, AccountUnit) => A): A = {
    val guarded = new AccountWrites(view, admission)
    ClickHouseAccounts.writing(guarded, clock, identity, ChronicleAccounts.rules, guarded.effects(() => ())) { rows =>
      val answer = work(guarded, new Joined(guarded, rows))
      guarded.usable()
      answer
    }
  }

  private abstract class Projection(view: ReadView) extends AccountReading {
    protected final def projected(id: String): Option[StoredUser] = Users.get(view, id)
    def enabled(id: String): Boolean = projected(id).exists(_.enabled)
    def login(id: String): Option[String] = projected(id).filter(_.enabled).map(_.login)
    def credential(id: String): Option[String] = projected(id).filter(_.enabled).map(_.credential)
  }

  private final class Joined(view: AccountWrites, rows: AccountStore) extends Projection(view) with AccountUnit {
    def accounts: AccountStore = store
    private val store: AccountStore = new AccountStore {
      export rows.{indexing as _, live as _, grant as _, reconciled as _, issue as _, install as _, lockOwners as _, pin as _, endSession as _,
        sessions as _, imperativeOver as _, reconcile as _, installDeclared as _, *}
      override def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = rows.live(users, credential)
      override def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = rows.live(users, owner, id, digest)
      override def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = rows.grant(users, secret)
      override def grant(users: Vector[AccountUser], credential: AccountCredential): Option[AccountGrant] = rows.grant(users, credential)
      override def reconciled(users: Vector[AccountUser]): Boolean = rows.reconciled(users)
      def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = rows.issue(users, session, name)
      override def issue(users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued =
        rows.issue(users, session, name, scopes)
      override def install(on: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]]): Unit =
        rows.install(on, declared, users, managed)
      def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = rows.installDeclared(declared, users)
      override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = rows.installDeclared(declared)(users)
      override def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = rows.lockOwners(declarative, imperative)
      override def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = {
        view.usable()
        val live = rows.pin(users, credential)
        if (live) mutex(credential.userId)
        live
      }
      override def endSession(users: Vector[AccountUser], session: AccountCredential): Unit = rows.endSession(users, session)
      override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = rows.sessions(directory)
      override def sessions(directory: () => Vector[AccountUser], key: String => String): AccountSessions & IdentityHistory = rows.sessions(directory, key)
      override def imperativeOver(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
          derived: Derived, clock: Clock): ImperativeAccounts = rows.imperativeOver(settings, declared, sessions, history, derived, clock)
      override def reconcile(users: Vector[AccountUser]): Unit = rows.reconcile(users)

      def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = {
        val preferences = rows.indexing(service, policy)
        new IndexingPreferences {
          def lock(owner: String): Unit = { preferences.lock(owner); mutex(owner) }
          def get(owner: String): IndexingPreference = preferences.get(owner)
          def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(owner)(preferences.setChoice(owner, choice))
          def setOverride(owner: String, choice: IndexingChoice): IndexingPreference = change(owner)(preferences.setOverride(owner, choice))
          private def change(owner: String)(write: => IndexingPreference): IndexingPreference = {
            val before = get(owner)
            val after = write
            if (service == IndexingService.Chronicle && before.epoch != after.epoch) view.required {
              Epochs.indexingChanged(view)
            }
            after
          }
        }
      }
    }
    // The engine serializes writers in this process and checks the head on commit across processes.
    // Even a unit that only takes exclusion must send a block. One marker suffices for the entire unit.
    def mutex(owner: String): Unit = view.put(AccountFenceRow.row)
    def shared(id: String): Boolean = { mutex(id); enabled(id) }
    def sharedActor(id: String): Boolean = shared(id)
    def taken(id: String): Option[String] = { mutex(id); projected(id).map(_.credential) }
    def retained(name: String): Boolean = Users.all(view).exists(user => ImperativePolicy.fold(user.id) == name || ImperativePolicy.fold(user.login) == name)
    def activated(id: String, login: String, credential: String): Unit = {
      import ChronicleKinds.{Login, Target}
      view.usable()
      if (projected(id).nonEmpty || view.get(Login.name, Login.key(login)).nonEmpty) {
        view.refuse(StorageFailure(StorageFailureClass.Fault, Some("account-activation-refused"), new IllegalStateException("an account activation refused the unit")))
        throw AccountFailure("username-unavailable")
      }
      view.required {
        view.put(UserRow.row(StoredUser(id, login, true, false, credential)))
        view.put(LoginRow.row(login -> id))
        view.put(TargetRow.row(id -> OwnerTarget(profile(), 0L)))
        view.admissionEnabled(id, true)
      }
    }
    def updated(id: String, credential: String, enabled: Boolean): Boolean = projected(id).exists { before =>
      val after = before.copy(credential = credential, enabled = enabled)
      if (before != after) view.required {
        view.put(UserRow.row(after))
        Epochs.secure(view, Epochs.security(view), 1)
        if (before.enabled != after.enabled) view.admissionEnabled(id, after.enabled)
      }
      true
    }
  }
}

private[clickhouse] object AccountFenceRow {
  val row: Row = Row(ChronicleKinds.AccountFence.name, ChronicleKinds.AccountFenceKey, "", Columns.empty)
}

/** A required companion write must refuse the whole unit even if the caller catches its failure. All writes,
  * including the library's, use the same engine block, whose row and byte bounds apply to its final changes. */
private[clickhouse] final class AccountWrites(view: WriteView, admission: ClickHouseSearchAdmission.Effects) extends WriteView {
  def this(view: WriteView) = this(view, ClickHouseSearchAdmission.Effects.Off)

  def admissionEnabled(id: String, enabled: Boolean): Unit = admission.add(AccountAdmission.Fact.Enabled(id, enabled))
  def admissionMembership(id: String, group: UUID, member: Boolean): Unit = admission.add(AccountAdmission.Fact.Membership(id, group, member))

  private var refused = Option.empty[Throwable]
  def refuse(failure: Throwable): Unit = if (refused.isEmpty) refused = Some(failure)
  def usable(): Unit = refused.foreach(throw _)
  private def admitted[A](work: => A): A = { usable(); work }
  def required[A](work: => A): A = admitted {
    try work catch { case NonFatal(failure) => refuse(failure); throw failure }
  }
  def effects(install: () => Unit): AccountEffects = new AccountEffects {
    def installing(): Unit = required(install())
    def sessionEnded(owner: String, sessionId: String): Unit = required(Epochs.secure(view, Epochs.security(view), 1))
  }
  def unitLimits: ponygirls.clickhouse.UnitLimits = admitted(view.unitLimits)
  def maxAnswerBytes: Long = admitted(view.maxAnswerBytes)
  def head: Long = admitted(view.head)
  def stamp: Long = admitted(view.stamp)
  def get(kind: String, key: String): Option[Row] = admitted(view.get(kind, key))
  def range(range: KeyRange): Vector[Row] = admitted(view.range(range))
  def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = admitted(view.getAll(keys, ranges))
  def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[ponygirls.clickhouse.StagedRow] =
    admitted(view.staged(table, namespace, source, stage, from, limit))
  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = admitted(view.select(query)(decode))
  def put(row: Row): Unit = admitted(view.put(row))
  def delete(kind: String, key: String): Unit = admitted(view.delete(kind, key))
  def relyOnLease(until: Long): Unit = admitted(view.relyOnLease(until))
  def record(stage: ponygirls.clickhouse.Stage): String = admitted(view.record(stage))
  def staging: ponygirls.clickhouse.Staging = admitted(view.staging)
  def attempt[A](work: => A): A = admitted {
    val mark = admission.checkpoint
    var kept = false
    try {
      val answer = view.attempt(work)
      kept = true
      answer
    } finally if (!kept) admission.rollback(mark)
  }
}

private[clickhouse] final class ClickHouseRunAuthorization(storage: ClickHouseStorage, judge: (AccountReading, Identity) => Identity) extends RunAuthorization {
  def capture(identity: Identity): IO[RunAuthority] = IO.blocking {
    identity.requireBrowser()
    identity.requireScope(chronicle.api.Scope.Read)
    storage.reading { view =>
      // The account library asks for a timestamp only for sessions with an end. The opening stamp cannot judge
      // their expiry at re-check, and neither a raw SELECT nor another admitted read is a checked in-unit clock.
      val timed = new ReadView {
        export view.{stamp as _, *}
        def stamp: Long = throw chronicle.DomainError("unavailable", "run authorization for expiring sessions requires a checked in-unit clock")
      }
      storage.accountUnits.joinReading(timed)(unit => RunAuthority(judge(unit, identity), Epochs.security(view)))
    }
  }
  def verify(authority: RunAuthority): IO[Identity] = capture(authority.identity).map { current =>
    Check(current.revision == authority.revision, "authorization-changed", "access changed; run data is no longer available")
    current.identity
  }
}
