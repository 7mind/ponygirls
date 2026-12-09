package chronicle.storage.mongodb

import chronicle.{AccountReading, AccountUnit, AccountUnits, ChronicleAccounts, OwnerTarget, StorageFailure, StorageFailureClass}
import com.mongodb.MongoWriteException
import java.time.Clock
import ponygirls.auth.{AccountEffects, AccountFailure, AccountReads, AccountStore, ImperativePolicy}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, ReadUnit, WriteUnit}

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
    private var refused = false
    override protected def usable(): Unit = if (refused) throw StorageFailure(StorageFailureClass.Fault,
      Some(MongoAccountUnits.ActivationRefused), new IllegalStateException("an account activation refused the unit"))
    def accounts: AccountStore = { usable(); rows }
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
          refused = true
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
