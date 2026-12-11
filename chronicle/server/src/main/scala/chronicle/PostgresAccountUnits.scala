package chronicle

import java.sql.{Connection,SQLException}
import cats.effect.IO
import AccountAdmission.Fact
import ponygirls.auth.{AccountEffects,AccountFailure,AccountReads,AccountStore,ConnectionTransactions,SharedAccountStorage}

/** [[AccountUnits]] on PostgreSQL: a unit is one transaction of `db`, a unit that only reads among them (under read
  * committed each of its statements reads the state at its own start). The library's store of a unit is the shared
  * account library's over the unit's connection (`SharedAccountStorage.store`, on `ponygirls_account_sessions`,
  * `ponygirls_account_tokens`, `ponygirls_account_users` and the imperative accounts' tables), under Chronicle's
  * rules; the projection is `ch_users`, with `ch_owner_targets` for a new account's target.
  *
  * The view of a unit that only reads is an object of its own, not the unit of a transaction under a narrower type:
  * the projection row's three reads and the library's reads on the unit's connection (`SharedAccountStorage.reads`,
  * which are no store). Nothing its work is given has a call that writes or excludes, whatever the work tests it
  * for. Its statements are those of the same reads in a unit that may write.
  *
  * How the port's guarantees are kept here. A transaction commits or leaves nothing. The security epoch is advanced
  * by triggers in the transaction of the change: of migration 034 on `ponygirls_account_sessions` for every removal
  * of a session, whoever removes it, and of migration 009 on `ch_users` for every row that changes; so the unit tells
  * the library no effect of its own (`AccountEffects.none`). A shared projection row is `FOR SHARE` on the row, for
  * which every write of it waits; a row taken for writing is `FOR NO KEY UPDATE`. The mutation mutex is an advisory
  * lock of the transaction under the key `mutation:<owner>`. A wait that outlasts the pool's lock timeout fails the
  * transaction, which then leaves nothing. PostgreSQL makes the later of two units wait and refuses none for
  * another writer.
  *
  * Serving units publish changed projection bits in both search namespaces before their transaction ends. */
final class PostgresAccountUnits private[chronicle] (private[chronicle] val db: Database,search: () => PostgresSearchUnits) extends AccountUnits {
  def this(db: Database) = this(db,() => db.searchUnits)
  private[chronicle] def writeAdmission[A](work: (Connection,AccountAdmission.Pending) => A): A = search().writeAdmission(work)
  private[chronicle] def writeOwner[A](work: (Connection,PiecesPurge.Pending) => A): A = search().writeOwner(work)
  def write[A](work: AccountUnit => A): A = writeAdmission((c,pending) => work(joined(c,pending.add)))
  def read[A](work: AccountReading => A): A = db.transaction(c => work(new PostgresAccountUnits.Reading(c)))
  /** The unit of the transaction its caller runs on `c`: for the PostgreSQL code that judges a credential inside a
    * transaction of its own (the run authority, until it has its port). No member of the port. Nothing is committed,
    * rolled back or closed here. */
  private[chronicle] def joined(c: Connection): AccountUnit = joined(c,_ => throw new IllegalStateException("admission requires a joint search unit"))
  private[chronicle] def joined(c: Connection,fact: Fact => Unit): AccountUnit = new PostgresAccountUnits.Joined(c,db.profiles.preferred.profile,fact)
  /** The view of a unit that only reads, on the transaction its caller runs on `c`: the view that [[read]] gives its
    * work, which has no call that writes or excludes whatever it is tested for. For the PostgreSQL adapter of a port
    * that has a credential judged inside the transaction of one of its reads (the raw store's reads of a browser
    * session, PostgresRawStore; a plan and a rebuild's status of the owner's mutations, PostgresOwnerMutations). Its
    * statements are those of the same reads in a unit that may write. No member of the port. Nothing is committed,
    * rolled back or closed here. */
  private[chronicle] def reading(c: Connection): AccountReading = new PostgresAccountUnits.Reading(c)
}
private object PostgresAccountUnits {
  // ASCII folding independent of the database locale, as `ImperativePolicy.fold` compares names.
  private def asciiLower(column: String): String = s"translate($column,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')"
  /** The shared account library's storage of its tables under Chronicle's rules, here for one thing: its reads on the
    * connection of a unit that only reads (`reads`: the statements of the library's store for the same calls, and no
    * call that writes). It runs no unit: the units are this adapter's, on `Database.transaction`, and a unit asked of
    * it is a fault of the wiring. */
  private val library: SharedAccountStorage = {
    def runsNone: Nothing = throw new UnsupportedOperationException("Chronicle's account units run on Database.transaction: the shared account storage runs no unit here")
    new SharedAccountStorage(new ConnectionTransactions {
      def transaction[A](work: Connection => A): IO[A] = runsNone
      def afterCommit(failure: Throwable): Boolean = runsNone
    },(_,fingerprints) => fingerprints,ChronicleAccounts.rules)
  }
  /** The projection row's plain reads on the connection of a unit: the same three statements for both views. */
  private[chronicle] sealed abstract class Projection(c: Connection) extends AccountReading {
    def enabled(user: String): Boolean = Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled",user)(_ => true).nonEmpty
    def login(user: String): Option[String] = Sql.one(c,"SELECT login FROM ch_users WHERE id=? AND enabled",user)(_.getString(1))
    def credential(user: String): Option[String] = Sql.one(c,"SELECT credential FROM ch_users WHERE id=? AND enabled",user)(_.getString(1))
  }
  /** The view of a unit that only reads: it is no [[AccountUnit]], and its `accounts` are the library's reads and no
    * store. */
  private final class Reading(c: Connection) extends Projection(c) {
    val accounts: AccountReads = library.reads(c)
  }
  /** The unit of a transaction that may write. `profile`: the target of a new account's owner. The unit of an
    * owner's mutations is this unit with the owner's part (PostgresOwnerMutations). */
  private[chronicle] class Joined(c: Connection,profile: => String,fact: Fact => Unit) extends Projection(c) with AccountUnit {
    val accounts: AccountStore = SharedAccountStorage.store(c,identity,ChronicleAccounts.rules,AccountEffects.none)
    def shared(user: String): Boolean = Sql.one(c,"SELECT id FROM ch_users WHERE id=? AND enabled FOR SHARE",user)(_.getString(1)).nonEmpty
    def mutex(owner: String): Unit = Sql.lock(c,s"mutation:$owner")
    def sharedActor(user: String): Boolean = Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled FOR SHARE",user)(_ => true).nonEmpty
    def taken(user: String): Option[String] = Sql.one(c,"SELECT credential FROM ch_users WHERE id=? FOR NO KEY UPDATE",user)(_.getString(1))
    /** Insert only, never an upsert: an existing id or login aborts the transaction, so nothing is ever adopted. */
    def activated(user: String,login: String,credential: String): Unit = {
      try Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,true,?)",user,login,credential)
      catch { case failure: SQLException if PostgresFailures.uniqueViolation(failure) => throw AccountFailure("username-unavailable") }
      Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) VALUES(?,?)",user,profile)
      fact(Fact.Enabled(user,true))
    }
    /** Update only, exactly the projection row. */
    def updated(user: String,credential: String,enabled: Boolean): Boolean = {
      Sql.one(c,"UPDATE ch_users SET credential=?,enabled=? WHERE id=? RETURNING old.enabled",credential,enabled,user)(_.getBoolean(1)).exists { before =>
        if(before!=enabled) fact(Fact.Enabled(user,enabled))
        true
      }
    }
    def retained(name: String): Boolean =
      Sql.one(c,s"SELECT 1 FROM ch_users WHERE ${asciiLower("id")}=? OR ${asciiLower("login")}=? LIMIT 1",name,name)(_ => true).nonEmpty
  }
}
