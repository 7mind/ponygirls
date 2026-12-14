package chronicle.storage.mongodb

import chronicle.{AccountAdmission, AccountReading, AccountUnit, AccountUnits, ChronicleAccounts, OwnerTarget, StorageFailure, StorageFailureClass}
import com.mongodb.MongoWriteException
import java.time.Clock
import ponygirls.auth.{AccountCredential, AccountEffects, AccountFailure, AccountGrant, AccountIssued, AccountReads, AccountSessions, AccountStore,
  AccountUser, DeclaredDirectory, Derived, IdentityHistory, ImperativeAccounts, ImperativePolicy, ImperativeSettings, IndexingChoice, IndexingPolicy,
  IndexingPreference, IndexingPreferences, IndexingService, ManagedToken}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, ReadUnit, WriteUnit}
import scala.util.control.NonFatal

private[mongodb] final class MongoAccountUnits(storage: StorageUnits, clock: Clock, profile: () => String) extends AccountUnits {
  def read[A](work: AccountReading => A): A = storage.reading(joinReading(_)(work))
  def write[A](work: AccountUnit => A): A = writeChanges((_, account, _) => work(account))

  def writeChanges[A](work: (WriteUnit, AccountUnit, AccountWrites) => A): A = {
    def run(view: WriteUnit, effects: MongoSearchAdmission.Effects): A =
      joinChanges(view, effects)((account, changes) => work(view, account, changes))
    storage.searchAdmission match {
      case Some(admission) => admission.writing(run)
      case None => storage.writing(view => run(view, MongoSearchAdmission.Effects.Absent))
    }
  }

  def joinReading[A](view: ReadUnit)(work: AccountReading => A): A =
    MongoAccounts.reading(view, clock, ChronicleAccounts.rules)(rows => work(new Projection(view) { val accounts = rows }))

  def joinChanges[A](view: WriteUnit, admission: MongoSearchAdmission.Effects)(work: (AccountUnit, AccountWrites) => A): A = {
    val changes = new AccountWrites(view, storage.limits.unit, admission)
    MongoAccounts.writing(view, clock, identity, ChronicleAccounts.rules, changes.effects(() => ())) { rows =>
      val joined = new Joined(view, rows, changes)
      val answer = work(joined, changes)
      joined.finish()
      answer
    }
  }

  private abstract class Projection(view: ReadUnit) extends AccountReading {
    protected def usable(): Unit = ()
    protected final def projected(id: String): Option[StoredUser] = { usable(); Users.get(view, id) }
    def enabled(id: String): Boolean = projected(id).exists(_.enabled)
    def login(id: String): Option[String] = projected(id).filter(_.enabled).map(_.login)
    def credential(id: String): Option[String] = projected(id).filter(_.enabled).map(_.credential)
  }

  private final class Joined(view: WriteUnit, rows: AccountStore, changes: AccountWrites) extends Projection(view) with AccountUnit {
    private var excludes = false
    override protected def usable(): Unit = changes.usable()
    def accounts: AccountStore = { usable(); store }
    private val store: AccountStore = new AccountStore {
      export rows.{indexing as _, live as _, grant as _, reconciled as _, issue as _, install as _, lockOwners as _, pin as _, endSession as _,
        sessions as _, imperativeOver as _, reconcile as _, installDeclared as _, *}
      // Scala's wildcard exports do not replace the concrete defaults on AccountStore and AccountReads.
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
        usable()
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
        usable()
        val preferences = rows.indexing(service, policy)
        new IndexingPreferences {
          def lock(owner: String): Unit = {
            mutex(owner)
            preferences.lock(owner)
          }
          def get(owner: String): IndexingPreference = { usable(); preferences.get(owner) }
          def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(owner)(preferences.setChoice(owner, choice))
          def setOverride(owner: String, choice: IndexingChoice): IndexingPreference = change(owner)(preferences.setOverride(owner, choice))
          private def change(owner: String)(write: => IndexingPreference): IndexingPreference = {
            val before = get(owner)
            val after = write
            if (service == IndexingService.Chronicle && before.epoch != after.epoch) changes.required {
              changes.admit(2, 2L * Epochs.collection.entries)
              Epochs.indexingChanged(view)
            }
            after
          }
        }
      }
    }
    def mutex(owner: String): Unit = {
      usable()
      if (!excludes) {
        val _ = view.head
        excludes = true
      }
    }
    def shared(id: String): Boolean = { mutex(id); enabled(id) }
    def sharedActor(id: String): Boolean = shared(id)
    def taken(id: String): Option[String] = { mutex(id); projected(id).map(_.credential) }
    def retained(name: String): Boolean = {
      usable()
      Users.all(view).exists(row => ImperativePolicy.fold(row.id) == name || ImperativePolicy.fold(row.login) == name)
    }
    def activated(id: String, login: String, credential: String): Unit = {
      usable()
      changes.admit(2, Users.collection.entries + Targets.collection.entries)
      // A duplicate-key write aborts the transaction at the server, including account views the caller already holds.
      try Users.insert(view, StoredUser(id, login, true, false, credential)) catch {
        case error: MongoWriteException if error.getError.getCategory == com.mongodb.ErrorCategory.DUPLICATE_KEY =>
          changes.refuse(StorageFailure(StorageFailureClass.Fault, Some(MongoAccountUnits.ActivationRefused),
            new IllegalStateException("an account activation refused the unit")))
          throw AccountFailure("username-unavailable")
      }
      Targets.insert(view, id, OwnerTarget(profile(), 0L))
      changes.enlist(AccountAdmission.Fact.Enabled(id, true))
    }
    def updated(id: String, credential: String, enabled: Boolean): Boolean = projected(id).exists { before =>
      val after = before.copy(credential = credential, enabled = enabled)
      if (before != after) changes.required {
        changes.admit(2, Users.collection.entries + Epochs.collection.entries)
        Users.put(view, Some(before), after)
        Epochs.secure(view, 1)
        if (before.enabled != after.enabled) changes.enlist(AccountAdmission.Fact.Enabled(id, enabled))
      }
      true
    }
    def finish(): Unit = {
      usable()
      // A unit that only takes exclusion still has to participate in the runtime's commit fence.
      if (excludes && !view.wrote) {
        changes.admit(1, MongoAccountUnits.exclusion.entries)
        MongoAccountUnits.touchExclusion(view)
      }
    }
  }
}

private[mongodb] object MongoAccountUnits {
  private val ActivationRefused = "account-activation-refused"
  private val ExclusionId = "account"
  val exclusion: Collection = Collection("ch_account_exclusion", Vector.empty)
  def touchExclusion(unit: WriteUnit): Unit = exclusion.in(unit).put(Doc("_id" -> Doc.text(ExclusionId)))

}

/** Counts Chronicle's writes beside the account library's in the same unit. An effect required by an already
  * performed write must be allowed to abort the unit even if the caller catches its failure. */
private[mongodb] final class AccountWrites(view: WriteUnit, bounds: UnitBounds, admission: MongoSearchAdmission.Effects) {
  def this(view: WriteUnit, bounds: UnitBounds) = this(view, bounds, MongoSearchAdmission.Effects.Absent)
  def tracksAdmission: Boolean = admission.attached
  def enlist(fact: AccountAdmission.Fact): Unit = required(admission.enlist(fact))
  def purgeIndex(source: java.util.UUID): Unit = required(admission.purge(source))
  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = admission.attempt(view)(step)(refusal)
  private var documents = 0L
  private var entries = 0L
  private var refused = Option.empty[Throwable]
  def refuse(failure: Throwable): Unit = if (refused.isEmpty) refused = Some(failure)
  def usable(): Unit = refused.foreach(failure => throw failure)
  def required[A](work: => A): A = {
    usable()
    try work catch { case NonFatal(failure) => refuse(failure); throw failure }
  }
  def admit(documents: Long, entries: Long): Unit = required {
    val nextDocuments = Math.addExact(this.documents, documents)
    val nextEntries = Math.addExact(this.entries, entries)
    bounds.admit(nextDocuments, nextEntries)
    view.admit(documents, entries)
    this.documents = nextDocuments
    this.entries = nextEntries
  }
  def effects(install: () => Unit): AccountEffects = new AccountEffects {
    def installing(): Unit = install()
    def sessionEnded(owner: String, sessionId: String): Unit = required {
      admit(1, Epochs.collection.entries)
      Epochs.secure(view, 1)
    }
  }
}
