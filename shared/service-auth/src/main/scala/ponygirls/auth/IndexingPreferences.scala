package ponygirls.auth

import java.sql.Connection
import java.nio.charset.StandardCharsets.UTF_8

/** Service accounts are separate even when two services use the same database. */
enum IndexingService(private[auth] val key: String) {
  case Manure extends IndexingService("manure")
  case Haystack extends IndexingService("haystack")
  case Chronicle extends IndexingService("chronicle")
  case Blabber extends IndexingService("blabber")
}

final case class IndexingPreference(choice: IndexingChoice, overrideChoice: IndexingChoice, epoch: Long) {
  def enabled(policy: IndexingPolicy): Boolean = policy.enabled(choice, overrideChoice)
}
object IndexingPreference {
  val inherited: IndexingPreference = IndexingPreference(IndexingChoice.Inherit, IndexingChoice.Inherit, 0)
  /** What a change of `before` into `requested` (its choices; its epoch is `before`'s) leaves under `policy`, for a
    * store that keeps the preference as a row of its own: `before` itself when nothing changes, and then nothing is
    * written; otherwise `requested`, with the epoch advanced exactly when the change turns effective indexing on or
    * off. `IndexingPreferenceSql.store` states the same rule beside its statements. */
  private[auth] def changed(before: IndexingPreference, requested: IndexingPreference, policy: IndexingPolicy): IndexingPreference =
    if (before == requested) before
    else requested.copy(epoch = if (before.enabled(policy) == requested.enabled(policy)) before.epoch else Math.incrementExact(before.epoch))
}

/** The indexing preferences of one service's accounts in the caller's transaction, one per exact account id; an id that
  * UTF-8 cannot encode is `invalid`. After `lock(owner)` no change that another unit of work makes to the owner's
  * preference takes effect before this unit ends: of two units that lock one owner, one takes effect after the other,
  * reading after its `lock` what the earlier one left, or one fails with the store's `conflict-with-writer` and nothing
  * of it exists. Lock before a read that will authorize a change based on it. A change advances `epoch` exactly
  * when it turns the account's effective indexing on or off under the store's policy, and `epoch` never falls. */
trait IndexingPreferences {
  def lock(owner: String): Unit
  def get(owner: String): IndexingPreference
  def setChoice(owner: String, choice: IndexingChoice): IndexingPreference
  def setOverride(owner: String, overrideChoice: IndexingChoice): IndexingPreference
}

object IndexingPreferenceSql {
  import ImperativeStatements.{query, text, update}

  private val table = "ponygirls_indexing_preferences"
  private val schemaLock = 71393724
  private val ownerLockSeed = 71393725L

  private def requireTransaction(c: Connection): Unit = if (c.getAutoCommit) throw AccountFailure("config")

  def initialize(c: Connection): Unit = {
    requireTransaction(c)
    update(c, "SELECT pg_advisory_xact_lock(?)", SqlValue.Integer(schemaLock))
    update(c, s"""CREATE TABLE IF NOT EXISTS $table(
      service text NOT NULL, owner_key text NOT NULL CHECK(owner_key ~ '^[0-9a-f]{64}$$'),
      user_choice boolean, admin_override boolean, epoch bigint NOT NULL CHECK(epoch>=0),
      PRIMARY KEY (service,owner_key))""")
    ()
  }

  /** A bounded key for byte-exact account IDs, including Manure IDs which are not PostgreSQL text. */
  def ownerKey(owner: String): String = {
    if (!UTF_8.newEncoder().canEncode(owner)) throw AccountFailure("invalid")
    Secrets.digest(owner)
  }

  /** Whether the table has, for whatever service, a preference of `owner` that is not the one of an account without
    * a row (`IndexingPreference.inherited`). Two statements, of which a database without the table (a service that
    * keeps no such preference makes none) gets the first alone: there the answer is no, and the caller's
    * transaction goes on. */
  private[auth] def held(c: Connection, owner: String): Boolean =
    query(c, s"SELECT to_regclass('$table') IS NOT NULL")(_.getBoolean(1)).head &&
      query(c, s"SELECT EXISTS(SELECT 1 FROM $table WHERE owner_key=? AND (user_choice IS NOT NULL OR admin_override IS NOT NULL OR epoch<>0))",
        text(ownerKey(owner)))(_.getBoolean(1)).head

  /** Hash of a trusted SQL expression of type text (not a value supplied by a request). */
  def ownerKeySql(ownerSql: String): String = s"encode(sha256(convert_to(($ownerSql),'UTF8')),'hex')"

  /** Predicate on a nonempty text[] of owner keys. A source without attributed owners is not eligible.
    * SQL fragments must be trusted; booleans and the service namespace are not user-controlled text.
    */
  def allowsAllSql(service: IndexingService, defaultEnabled: Boolean, ownerKeysSql: String): String =
    s"""(cardinality(($ownerKeysSql))>0 AND NOT EXISTS(
      SELECT 1 FROM unnest(($ownerKeysSql)) AS indexing_owner(owner_key)
      LEFT JOIN $table AS indexing_pref ON indexing_pref.service='${service.key}' AND indexing_pref.owner_key=indexing_owner.owner_key
      WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,$defaultEnabled)))"""

  /** Fence over a fixed set of owners: their epochs only advance, including when clearing overrides. */
  def epochSql(service: IndexingService, ownerKeysSql: String): String =
    s"""COALESCE((SELECT sum(indexing_pref.epoch) FROM $table AS indexing_pref
      WHERE indexing_pref.service='${service.key}' AND indexing_pref.owner_key=ANY(($ownerKeysSql))),0)::bigint"""

  private def lockArguments(service: IndexingService, key: String): List[SqlValue] =
    List(text(s"${service.key}:$key"), SqlValue.BigInt(ownerLockSeed))

  private def lockKey(c: Connection, service: IndexingService, key: String, shared: Boolean): Unit = {
    val function = if (shared) "pg_advisory_xact_lock_shared" else "pg_advisory_xact_lock"
    update(c, s"SELECT $function(hashtextextended(?,?))", lockArguments(service,key)*)
    ()
  }

  /** Serialize a fresh eligibility check, and any associated JDBC effects, with preference changes.
    * Take any source locks before this or after it consistently within the service. Never hold across a model call.
    */
  def lockRead(c: Connection, service: IndexingService, ownerKeys: Iterable[String]): Unit = {
    requireTransaction(c)
    ownerKeys.iterator.toVector.distinct.sorted.foreach(key => lockKey(c, service, key, shared = true))
  }

  /** Non-waiting `lockRead`. On false, earlier keys stay held until the transaction ends. */
  def tryLockRead(c: Connection, service: IndexingService, ownerKeys: Iterable[String]): Boolean = {
    requireTransaction(c)
    ownerKeys.iterator.toVector.distinct.sorted.forall { key =>
      query(c, "SELECT pg_try_advisory_xact_lock_shared(hashtextextended(?,?))", lockArguments(service,key)*)(_.getBoolean(1)).head
    }
  }

  def store(c: Connection, service: IndexingService, policy: IndexingPolicy): IndexingPreferences = new IndexingPreferences {
    private def read(key: String): IndexingPreference =
      query(c, s"SELECT user_choice,admin_override,epoch FROM $table WHERE service=? AND owner_key=?", text(service.key), text(key)) { r =>
        def choice(column: Int): IndexingChoice = r.getObject(column, classOf[java.lang.Boolean]) match {
          case null => IndexingChoice.Inherit
          case value if value.booleanValue() => IndexingChoice.Enable
          case _ => IndexingChoice.Disable
        }
        IndexingPreference(choice(1), choice(2), r.getLong(3))
      }.headOption.getOrElse(IndexingPreference.inherited)

    def lock(owner: String): Unit = {
      requireTransaction(c)
      lockKey(c, service, ownerKey(owner), shared = false)
    }
    def get(owner: String): IndexingPreference = read(ownerKey(owner))

    def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(owner, _.copy(choice = choice))
    def setOverride(owner: String, overrideChoice: IndexingChoice): IndexingPreference = change(owner, _.copy(overrideChoice = overrideChoice))

    private def change(owner: String, select: IndexingPreference => IndexingPreference): IndexingPreference = {
      val key = ownerKey(owner)
      lock(owner)
      val before = read(key)
      val requested = select(before)
      if (before == requested) before
      else {
        val next = requested.copy(epoch = if (before.enabled(policy) == requested.enabled(policy)) before.epoch else Math.incrementExact(before.epoch))
        def flag(value: IndexingChoice): SqlValue = value.setting.fold[SqlValue](SqlValue.NullFlag)(SqlValue.Flag(_))
        update(c, s"""INSERT INTO $table(service,owner_key,user_choice,admin_override,epoch) VALUES(?,?,?,?,?)
          ON CONFLICT (service,owner_key) DO UPDATE SET user_choice=excluded.user_choice,admin_override=excluded.admin_override,epoch=excluded.epoch""",
          text(service.key), text(key), flag(next.choice), flag(next.overrideChoice), SqlValue.BigInt(next.epoch))
        next
      }
    }
  }
}
