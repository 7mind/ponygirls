package chronicle

import java.sql.{Connection,SQLException}
import ponygirls.auth.{AccountEffects,AccountFailure,AccountStore,SharedAccountStorage}

/** [[AccountUnits]] on PostgreSQL: a unit is one transaction of `db`, a unit that only reads among them (under read
  * committed each of its statements reads the state at its own start). The library's store of a unit is the shared
  * account library's over the unit's connection (`SharedAccountStorage.store`, on `ponygirls_account_sessions`,
  * `ponygirls_account_tokens`, `ponygirls_account_users` and the imperative accounts' tables), under Chronicle's
  * rules; the projection is `ch_users`, with `ch_owner_targets` for a new account's target.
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
  * The statements are those `Auth` sent on its own transactions before the accounts had a port, each text as it
  * was. */
final class PostgresAccountUnits(private[chronicle] val db: Database) extends AccountUnits {
  def write[A](work: AccountUnit => A): A = db.transaction(c => work(joined(c)))
  def read[A](work: AccountReading => A): A = db.transaction(c => work(joined(c)))
  /** The unit of the transaction its caller runs on `c`: for the PostgreSQL code that judges a credential inside a
    * transaction of its own (a raw window, the run authority, an owner's mutation until those have their port). No
    * member of the port. Nothing is committed, rolled back or closed here. */
  private[chronicle] def joined(c: Connection): AccountUnit = new PostgresAccountUnits.Joined(c,db.profiles.preferred.profile)
}
private object PostgresAccountUnits {
  // ASCII folding independent of the database locale, as `ImperativePolicy.fold` compares names.
  private def asciiLower(column: String): String = s"translate($column,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')"
  /** `profile`: the target of a new account's owner. */
  private final class Joined(c: Connection,profile: => String) extends AccountUnit {
    val accounts: AccountStore = SharedAccountStorage.store(c,identity,ChronicleAccounts.rules,AccountEffects.none)
    def enabled(user: String): Boolean = Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled",user)(_ => true).nonEmpty
    def login(user: String): Option[String] = Sql.one(c,"SELECT login FROM ch_users WHERE id=? AND enabled",user)(_.getString(1))
    def credential(user: String): Option[String] = Sql.one(c,"SELECT credential FROM ch_users WHERE id=? AND enabled",user)(_.getString(1))
    def shared(user: String): Boolean = Sql.one(c,"SELECT id FROM ch_users WHERE id=? AND enabled FOR SHARE",user)(_.getString(1)).nonEmpty
    def mutex(owner: String): Unit = Sql.lock(c,s"mutation:$owner")
    def sharedActor(user: String): Boolean = Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled FOR SHARE",user)(_ => true).nonEmpty
    def taken(user: String): Option[String] = Sql.one(c,"SELECT credential FROM ch_users WHERE id=? FOR NO KEY UPDATE",user)(_.getString(1))
    /** Insert only, never an upsert: an existing id or login aborts the transaction, so nothing is ever adopted. */
    def activated(user: String,login: String,credential: String): Unit = {
      try Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,true,?)",user,login,credential)
      catch { case failure: SQLException if PostgresFailures.uniqueViolation(failure) => throw AccountFailure("username-unavailable") }
      Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) VALUES(?,?)",user,profile)
      ()
    }
    /** Update only, exactly the projection row. */
    def updated(user: String,credential: String,enabled: Boolean): Boolean = Sql.exec(c,"UPDATE ch_users SET credential=?,enabled=? WHERE id=?",credential,enabled,user)==1
    def retained(name: String): Boolean =
      Sql.one(c,s"SELECT 1 FROM ch_users WHERE ${asciiLower("id")}=? OR ${asciiLower("login")}=? LIMIT 1",name,name)(_ => true).nonEmpty
  }
}
