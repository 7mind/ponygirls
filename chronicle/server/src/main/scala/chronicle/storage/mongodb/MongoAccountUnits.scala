package chronicle.storage.mongodb

import chronicle.{AccountReading, AccountUnit, AccountUnits, ChronicleAccounts, OwnerTarget, StorageFailure, StorageFailureClass}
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
  def write[A](work: AccountUnit => A): A = storage.writing(joinWriting(_)(work))

  def joinReading[A](view: ReadUnit)(work: AccountReading => A): A =
    MongoAccounts.reading(view, clock, ChronicleAccounts.rules)(rows => work(new Projection(view) { val accounts = rows }))

  def joinWriting[A](view: WriteUnit)(work: AccountUnit => A): A =
    MongoAccounts.writing(view, clock, identity, ChronicleAccounts.rules, MongoAccountUnits.effects(view, () => ())) { rows =>
      val joined = new Joined(view, rows)
      val answer = work(joined)
      joined.finish()
      answer
    }

  private abstract class Projection(view: ReadUnit) extends AccountReading {
    protected def usable(): Unit = ()
    protected final def projected(id: String): Option[StoredUser] = { usable(); Users.get(view, id) }
    def enabled(id: String): Boolean = projected(id).exists(_.enabled)
    def login(id: String): Option[String] = projected(id).filter(_.enabled).map(_.login)
    def credential(id: String): Option[String] = projected(id).filter(_.enabled).map(_.credential)
  }

  private final class Joined(view: WriteUnit, rows: AccountStore) extends Projection(view) with AccountUnit {
    private var excludes = false
    private var refused = Option.empty[Throwable]
    override protected def usable(): Unit = refused.foreach(failure => throw failure)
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
      override def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = rows.pin(users, credential)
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
            if (service == IndexingService.Chronicle && before.epoch != after.epoch) {
              try Epochs.indexingChanged(view) catch {
                // The shared adapter already wrote the preference. A caught admission failure must not commit it alone.
                case NonFatal(failure) => refused = Some(failure); throw failure
              }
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
      view.admit(2, Users.collection.entries + Targets.collection.entries)
      // A duplicate-key write aborts the transaction at the server, including account views the caller already holds.
      try Users.insert(view, StoredUser(id, login, true, false, credential)) catch {
        case error: MongoWriteException if error.getError.getCategory == com.mongodb.ErrorCategory.DUPLICATE_KEY =>
          refused = Some(StorageFailure(StorageFailureClass.Fault, Some(MongoAccountUnits.ActivationRefused),
            new IllegalStateException("an account activation refused the unit")))
          throw AccountFailure("username-unavailable")
      }
      Targets.insert(view, id, OwnerTarget(profile(), 0L))
    }
    def updated(id: String, credential: String, enabled: Boolean): Boolean = projected(id).exists { before =>
      val after = before.copy(credential = credential, enabled = enabled)
      if (before != after) view.admit(1, Users.collection.entries)
      if (Users.put(view, Some(before), after)) MongoAccountUnits.secure(view, 1)
      true
    }
    def finish(): Unit = {
      usable()
      // A unit that only takes exclusion still has to participate in the runtime's commit fence.
      if (excludes && !view.wrote) {
        view.admit(1, MongoAccountUnits.exclusion.entries)
        MongoAccountUnits.exclusion.in(view).put(Doc("_id" -> Doc.text(MongoAccountUnits.ExclusionId)))
      }
    }
  }
}

private[mongodb] object MongoAccountUnits {
  private val ActivationRefused = "account-activation-refused"
  private val ExclusionId = "account"
  val exclusion: Collection = Collection("ch_account_exclusion", Vector.empty)

  def secure(view: WriteUnit, changes: Int): Unit = if (changes > 0) {
    view.admit(1, Epochs.collection.entries)
    Epochs.secure(view, changes)
  }
  def effects(view: WriteUnit, install: () => Unit): AccountEffects = new AccountEffects {
    def installing(): Unit = install()
    def sessionEnded(owner: String, sessionId: String): Unit = secure(view, 1)
  }
}
