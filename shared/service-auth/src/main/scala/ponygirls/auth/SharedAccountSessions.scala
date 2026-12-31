package ponygirls.auth

import java.sql.Connection
import java.time.Duration

/** `AccountSessions` over the shared account tables of `AccountSql` (Haystack, Manure), and the shared part of
  * `IdentityHistory`. `ownerKey` maps a public user id to its owner key in those tables (Haystack: the identity;
  * Manure: its digest mapping). `directory` reads the merged directory (`ImperativeAccountSql.directory`) on the
  * same connection; it is read again on every call, because an operation changes it within its transaction.
  * Owner locks keep their existing keys, so imperative and declarative operations of one owner serialise. `rules` are
  * the service's choices about its tokens ([[AccountRules]]), the same as its other account operations on the
  * connection run under; without them the standard ones. `effects` is what the service changes with the account rows
  * in the unit of this connection ([[AccountEffects]]): it is told of every session these sessions remove (the one a
  * sign-in replaces, those a revocation ends), with the owner's key; without it none.
  *
  * It is the library's own sessions as an object to pass calls on to: a service that puts sessions of its own between
  * the imperative core and these (`ImperativeAccountSql.accounts` over the service's) builds one for the unit and
  * adds its part to each call (design `20261201-1843`, 2.8).
  */
final class SharedAccountSessions(c: Connection, ownerKey: String => String, directory: () => Vector[AccountUser], rules: AccountRules, effects: AccountEffects)
  extends AccountSessions with IdentityHistory {
  def this(c: Connection, ownerKey: String => String, directory: () => Vector[AccountUser], rules: AccountRules) = this(c, ownerKey, directory, rules, AccountEffects.none)
  def this(c: Connection, ownerKey: String => String, directory: () => Vector[AccountUser]) = this(c, ownerKey, directory, AccountRules.standard)
  import ImperativeStatements.{query, text}
  private val sql = AccountSql.under(rules, effects)

  private def keyed(users: Vector[AccountUser]): Vector[AccountUser] = users.map(user => user.copy(id = ownerKey(user.id)))
  private def keyed(credential: AccountCredential): AccountCredential = credential.copy(userId = ownerKey(credential.userId))

  def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit =
    sql.lockOwners(c, declarative.map(ownerKey), imperative.map(ownerKey))
  /** Resolved through the directory: the owner of a session outside it cannot be validated by `establish` either. */
  def sessionOwner(secret: String): Option[String] =
    if (!Secrets.canonical(secret)) None
    else query(c, "SELECT owner FROM ponygirls_account_sessions WHERE digest=?", text(Secrets.digest(secret)))(_.getString(1)).headOption
      .flatMap(owner => directory().find(user => ownerKey(user.id) == owner).map(_.id))
  def live(session: AccountCredential): Boolean =
    sql.live(c, keyed(directory()), ownerKey(session.userId), session.tokenId, session.digest)
  def establish(user: AccountUser, replaced: Option[String]): AccountSession = establishing(user, replaced, None).session
  override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = establishing(user, replaced, Some(lifetime)).session
  /** `establish` with the session it replaced; with a `lifetime`, `establishEnding`. */
  def establishing(user: AccountUser, replaced: Option[String], lifetime: Option[Duration]): AccountLogin = {
    val users = keyed(directory().filterNot(_.id == user.id) :+ user)
    val login = lifetime.fold(sql.establish(c, users, ownerKey(user.id), replaced))(sql.establishEnding(c, users, ownerKey(user.id), replaced, _))
    AccountLogin(login.session.copy(credential = login.session.credential.copy(userId = user.id)), login.replaced)
  }
  def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = sql.revokeSessions(c, ownerKey(userId), keep.map(keyed))
  /** Under `OwnerTokens.Gated` nothing: the owner's state gates its tokens. */
  def revokeTokens(userId: String): Unit = sql.revokeTokens(c, ownerKey(userId))
  def activated(user: AccountUser): Unit = ()
  def updated(user: AccountUser): Unit = ()
  /** One statement: a row of the sessions' or of the tokens' table under the owner's key. Where there is none, an
    * indexing preference under the id itself (`IndexingPreferenceSql.held`), which a database without the
    * preferences' table does not have. */
  override def holds(userId: String): Boolean = query(c,
    "SELECT EXISTS(SELECT 1 FROM ponygirls_account_sessions WHERE owner=?) OR EXISTS(SELECT 1 FROM ponygirls_account_tokens WHERE owner=?)",
    text(ownerKey(userId)), text(ownerKey(userId)))(_.getBoolean(1)).head || IndexingPreferenceSql.held(c, userId)
  /** A fingerprint row, live or tombstoned, under the name's owner key or, ASCII case-insensitively, under the name itself. */
  def retained(username: String): Boolean = query(c,
    "SELECT EXISTS(SELECT 1 FROM ponygirls_account_users WHERE id=? OR translate(id,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')=?)",
    text(ownerKey(username)), text(username))(_.getBoolean(1)).head
}

/** What one transaction ended or changed, for the account service's lifecycle notifications: the credentials it ended
  * (by id) and the accounts whose rights it ended or changed, each in order. Filled inside the transaction; told only
  * once it committed. */
final class LifecycleRecord private[auth] () {
  private val endedIds = Vector.newBuilder[String]
  private val changedIds = Vector.newBuilder[String]
  private[auth] def ended(credentialId: String): Unit = synchronized { endedIds += credentialId; () }
  private[auth] def changed(accountId: String): Unit = synchronized { changedIds += accountId; () }
  private[auth] def credentials: Vector[String] = synchronized(endedIds.result().distinct)
  private[auth] def accounts: Vector[String] = synchronized(changedIds.result().distinct)
}

/** The imperative core's sessions over the library's own of a store (`shared`, with its `establishing`, which also
  * answers the session a sign-in replaced and takes the lifetime of a session that has an end), recording for the lifecycle what they end and change: the session a
  * sign-in replaced, and the account whose sessions or tokens are revoked, that becomes active, whose password,
  * enabled state or administrator flag changed. */
private[auth] final class RecordingSessions(shared: AccountSessions, establishing: (AccountUser, Option[String], Option[Duration]) => AccountLogin, record: LifecycleRecord)
  extends AccountSessions {
  def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = shared.lockOwners(declarative, imperative)
  def sessionOwner(secret: String): Option[String] = shared.sessionOwner(secret)
  def live(session: AccountCredential): Boolean = shared.live(session)
  private def recorded(login: AccountLogin): AccountSession = {
    login.replaced.foreach(previous => record.ended(previous.tokenId))
    login.session
  }
  def establish(user: AccountUser, replaced: Option[String]): AccountSession = recorded(establishing(user, replaced, None))
  override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = recorded(establishing(user, replaced, Some(lifetime)))
  def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = { shared.revokeSessions(userId, keep); record.changed(userId) }
  def revokeTokens(userId: String): Unit = { shared.revokeTokens(userId); record.changed(userId) }
  def activated(user: AccountUser): Unit = { shared.activated(user); record.changed(user.id) }
  def updated(user: AccountUser): Unit = { shared.updated(user); record.changed(user.id) }
  override def adminChanged(userId: String): Unit = { shared.adminChanged(userId); record.changed(userId) }
  override def holds(userId: String): Boolean = shared.holds(userId)
}
