package ponygirls.auth

import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.auth.boundary.ConfiguredTokens

private[auth] final case class StoredUser(id: String, identity: String, enabled: Boolean)
/** `expiresAt`: the session's end, for a session that has one. No field has a default: whoever makes a row states
  * every value of it, and whoever reads one reads every value or fails. */
private[auth] final case class StoredSession(id: String, owner: String, digest: String, passwordIdentity: String, expiresAt: Option[Instant])
/** `scopes`: the list the token was given, in its order. `managed`: whether configuration manages the row, and no
  * request issued it. */
private[auth] final case class StoredToken(id: String, owner: String, digest: String, name: String, createdAt: Instant, revoked: Boolean, scopes: Vector[String],
  managed: Boolean)

/** The rows the shared account logic keeps: the fingerprints of the declared directory, the browser sessions and the
  * tokens, issued and managed by configuration. Every method runs in the caller's transaction: its writes are kept when
  * that transaction commits and gone when it rolls back. A fingerprint is unique by id, a session by digest and by id,
  * a token by id and by digest. A second session or token under a stored key, a digest that is not 64 lower-case
  * hexadecimal digits and U+0000 in a text (a scope among them) are faults (an exception that is no `AccountFailure`),
  * after which the transaction can only roll back. A row is read with every value it has or not at all: a stored row
  * without one of them, or with one of another type, is a fault and never a default.
  */
private[auth] trait AccountRepository {
  /** The store's clock, by which the end of a session is judged: asked when a session that has an end is judged, and
    * by nothing else, so a store whose sessions have no end is never asked. PostgreSQL: `clock_timestamp()` on the
    * unit's connection. In memory: the clock the rows were given. ClickHouse: the stamp of the unit, the server's clock
    * at the unit's opening read. */
  def now: Instant
  /** Level 1 of the lock order (design D22); every fingerprint write happens after it. Until the unit of work ends it
    * excludes every other unit that calls it: of two of them one takes effect after the other, reading after the call
    * what the earlier one left, or one fails with the store's `conflict-with-writer` and nothing of it exists. */
  def lockDirectory(): Unit
  /** As `lockDirectory`, among the units of work that call it for this owner. */
  def lockOwner(owner: String): Unit
  def allUsers: Vector[StoredUser]
  def user(owner: String): Option[StoredUser]
  def putUser(row: StoredUser): Unit
  def sessions: Vector[StoredSession]
  def ownerSessions(owner: String): Vector[StoredSession]
  def session(digest: String): Option[StoredSession]
  def insertSession(row: StoredSession): Unit
  def deleteSession(digest: String): Unit
  def allTokens: Vector[StoredToken]
  def tokenByDigest(digest: String): Option[StoredToken]
  def token(id: String): Option[StoredToken]
  /** The owner's tokens: those not revoked first, then by creation time, then by id. */
  def tokens(owner: String): Vector[StoredToken]
  def insertToken(row: StoredToken): Unit
  /** Nothing changes when the token is not stored; so for `deleteToken` and `deleteSession`. */
  def revokeToken(id: String): Unit
  def deleteToken(id: String): Unit
}

/** The account logic over the rows of one unit of work. `clock` stamps the creation time of an issued token and
  * judges nothing: the end of a session is judged by the store's clock (`AccountRepository.now`). `rules` are the
  * service's ([[AccountRules]]); without them the standard ones. */
private[auth] final class Accounts(repository: AccountRepository, clock: Clock, rules: AccountRules) {
  def this(repository: AccountRepository, clock: Clock) = this(repository, clock, AccountRules.standard)
  def this(repository: AccountRepository) = this(repository, Clock.systemUTC())
  private def check(ok: Boolean, code: String): Unit = if (!ok) throw AccountFailure(code)
  private def directory(users: Vector[AccountUser]): Map[String, AccountUser] = {
    check(users.map(_.id).distinct.size == users.size, "config")
    val logins = users.flatMap(_.login)
    check(logins.distinct.size == logins.size, "config")
    users.foreach { user =>
      check(user.id.nonEmpty && user.id.length <= 128 && !user.id.contains('\u0000') && Set("human", "agent").contains(user.userType), "config")
      check(user.login.isDefined == user.passwordHash.isDefined && (user.login.isEmpty || user.userType == "human"), "config")
      user.login.foreach(value => check(value.nonEmpty && value.length <= 128 && !value.exists(_.isControl), "config"))
      user.passwordHash.foreach(value => check(Password.validHash(value), "config"))
    }
    users.map(user => user.id -> user).toMap
  }
  private def eligible(user: AccountUser): Boolean = user.enabled && user.userType == "human"
  private def stored(user: AccountUser): StoredUser = StoredUser(user.id, Secrets.digest(Vector(user.id, user.userType,
    user.login.getOrElse(""), user.passwordHash.map(Secrets.digest).getOrElse(""), user.enabled.toString).mkString("\u0000")), user.enabled)
  // An imperative entry's authority is the live row its caller read in the same transaction.
  private def current(user: AccountUser): Boolean = user.origin match {
    case AccountOrigin.Declarative => repository.user(user.id).contains(stored(user))
    case AccountOrigin.Imperative => true
  }
  /** A session is live while its owner is eligible and current, its password identity is its owner's, and its end,
    * if it has one, has not come: it is live only before its end, by the store's clock, which is asked last and only
    * for a session that has an end. */
  private def sessionLive(row: StoredSession, users: Map[String, AccountUser]): Boolean = users.get(row.owner).exists { user =>
    eligible(user) && current(user) && user.passwordHash.exists(hash => Secrets.equal(Secrets.digest(hash), row.passwordIdentity))
  } && row.expiresAt.forall(end => repository.now.isBefore(end))
  /** Whether the state of its owner lets a token authenticate (`AccountRules.ownerTokens`): the owner is eligible in
    * the directory and, unless the rule is `Gated`, its entry is the one last installed. */
  private def tokenOwner(owner: String, users: Map[String, AccountUser]): Boolean = users.get(owner).exists { user =>
    eligible(user) && (rules.ownerTokens match {
      case OwnerTokens.Revoked => current(user)
      case OwnerTokens.Gated => true
    })
  }
  private def credential(user: AccountUser, id: String, digest: String, browser: Boolean): AccountCredential =
    AccountCredential(user.id, user.userType, id, digest, browser)
  /** A token as the account protocol lists it: with the scopes of its row, unchanged, and as `configured` when
    * configuration manages it. */
  private def listed(row: StoredToken): AccountToken =
    AccountToken(row.id, row.name, if (row.managed) ConfiguredTokens.Source else Accounts.IssuedSource, Some(row.createdAt.toString), row.revoked, row.scopes)
  /** Of the owner's revoked issued tokens the newest 100 stay, by creation time and then id;
    * a token that configuration manages is never removed here. */
  private def pruneRevoked(owner: String): Unit =
    repository.tokens(owner).filter(row => row.revoked && !row.managed).sortBy(row => (row.createdAt, row.id)).dropRight(Accounts.maximumRetainedRevoked)
      .foreach(old => repository.deleteToken(old.id))
  private def sessionAuthority(users: Vector[AccountUser], session: AccountCredential): AccountUser = {
    check(session.browser, "forbidden")
    val all = directory(users)
    repository.lockOwner(session.userId)
    val valid = repository.session(session.digest).exists(row => row.id == session.tokenId && row.owner == session.userId && sessionLive(row, all))
    check(valid && session.userType == "human", "unauthorized")
    all(session.userId)
  }
  /** Reconciles the declarative directory. Its scope is the declared owners and the owners with a
    * fingerprint row; imperative owners have none and are never touched. When every declared user's
    * fingerprint is current and every other fingerprint is disabled, it returns without locks or writes.
    * Otherwise it takes the directory lock before reading its scope: fingerprint rows are written only
    * under that lock, so the scope cannot grow before its owner locks are acquired. It then removes the sessions of
    * its scope that are not live, one past its end among them, and, under `OwnerTokens.Revoked`, revokes the issued
    * tokens of every owner of its scope that is not eligible; under `Gated` it reads and changes no token for an
    * owner's state. A token that configuration manages is not revoked.
    */
  def reconcile(users: Vector[AccountUser]): Unit = {
    val all = directory(users)
    check(users.forall(_.origin == AccountOrigin.Declarative), "config")
    def unchanged(rows: Vector[StoredUser]): Boolean = {
      val fingerprints = rows.map(row => row.id -> row).toMap
      users.forall(user => fingerprints.get(user.id).contains(stored(user))) && rows.forall(row => all.contains(row.id) || !row.enabled)
    }
    if (!unchanged(repository.allUsers)) {
      repository.lockDirectory()
      val rows = repository.allUsers
      if (!unchanged(rows)) {
        val scope = (all.keySet ++ rows.map(_.id)).toVector
        lockOwners(scope, Vector.empty)
        rows.filterNot(row => all.contains(row.id)).foreach(row => repository.putUser(row.copy(enabled = false)))
        users.foreach(user => repository.putUser(stored(user)))
        val inScope = scope.toSet
        repository.sessions.filter(row => inScope(row.owner) && !sessionLive(row, all)).foreach(row => repository.deleteSession(row.digest))
        if (rules.ownerTokens == OwnerTokens.Revoked)
          repository.allTokens.filter(row => inScope(row.owner) && !row.revoked && !row.managed && !all.get(row.owner).exists(eligible)).foreach(row => repository.revokeToken(row.id))
        scope.foreach(pruneRevoked)
      }
    }
  }
  /** Lock order of design D22: declarative-scope owners sorted, then imperative owners sorted.
    * A transaction acquires its complete owner set through one call, after any directory lock.
    */
  def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = {
    check(declarative.intersect(imperative).isEmpty, "config")
    (declarative.distinct.sorted ++ imperative.distinct.sorted).foreach(repository.lockOwner)
  }
  private def lockUsers(users: Vector[AccountUser]): Unit = {
    val (declarative, imperative) = users.partition(_.origin == AccountOrigin.Declarative)
    lockOwners(declarative.map(_.id), imperative.map(_.id))
  }
  /** The declared user `login` selects, when `derived` holds that `password` is the password of that user's hash.
    * Nothing is derived here, and the unit ends `DerivationRequired`, before any lock and any write, when the sign-in
    * lacks its derivation. The material is named here, from `users` as the unit of work has them. A login that
    * selects a user is judged against that user's hash, by a result made against exactly it under the refusal of the
    * password that `derived` finds now; a sign-in that holds none and was verified against the dummy hash (the login
    * selected nobody then), or against that hash under the other refusal (its password ceased or came to be one the
    * service refuses since), is `unauthorized` without a second derivation, and one verified against another hash only
    * (the hash was replaced) is verified again. A login that selects nobody is `unauthorized` whatever the password:
    * the check the sign-in already made stands for it, and one that made none is verified against the dummy hash
    * (`Derived.signInAttempted`, `signInDiscarded`). So a declared sign-in costs one derivation whether or not the user
    * its login selects came or went, or the refusal of its password changed, between its units. */
  private def verifiedLogin(users: Vector[AccountUser], login: String, password: String, derived: Derived): AccountUser = {
    check(login.nonEmpty && login.length <= 128 && password.nonEmpty && password.length <= 1024, "invalid")
    val all = directory(users)
    val selected = all.values.find(user => user.origin == AccountOrigin.Declarative && eligible(user) && user.login.contains(login))
    selected.flatMap(user => user.passwordHash.map(user -> _)) match {
      case Some((user, hash)) =>
        check(derived.signInAttempted(password, hash).contains(true), "unauthorized")
        user
      case None =>
        derived.signInDiscarded(password)
        throw AccountFailure("unauthorized")
    }
  }
  def login(users: Vector[AccountUser], login: String, password: String, derived: Derived): AccountSession =
    establish(users, verifiedLogin(users, login, password, derived).id, None).session
  /** The declared sign-in. `derived` holds the derivations made before the caller's unit of work began (`Derived`):
    * the password is not verified here. The standing of the user, the previous session and the new one are decided
    * by `establish`, on the rows as they are in the unit. */
  def loginReplacing(users: Vector[AccountUser], loginName: String, password: String, derived: Derived, previous: Option[String]): AccountLogin =
    establish(users, verifiedLogin(users, loginName, password, derived).id, previous)
  /** Creates a browser session for a user whose credentials the caller has already verified and,
    * atomically, revokes the presented previous session when it is valid.
    */
  def establish(users: Vector[AccountUser], userId: String, previous: Option[String]): AccountLogin = {
    val all = directory(users)
    val user = all.get(userId).filter(user => eligible(user) && user.passwordHash.nonEmpty).getOrElse(throw AccountFailure("unauthorized"))
    // The previous session's owner is locked whether or not that session is valid yet: it can become
    // valid before the locks are held, and its owner must never be acquired after the target.
    val priorOwner = previous.filter(Secrets.canonical).flatMap(secret => repository.session(Secrets.digest(secret))).flatMap(row => all.get(row.owner))
    lockUsers((Vector(user) ++ priorOwner).distinct)
    check(current(user), "unauthorized")
    val secret = Secrets.generate()
    val digest = Secrets.digest(secret)
    val id = "session-" + UUID.randomUUID().toString
    // A session made by a sign-in has no end: no operation gives a session one.
    repository.insertSession(StoredSession(id, user.id, digest, Secrets.digest(user.passwordHash.get), None))
    val replaced = previous.flatMap(secret => browser(users, secret))
    check(replaced.forall(prior => priorOwner.exists(_.id == prior.userId)), "unavailable")
    replaced.foreach(prior => repository.deleteSession(prior.digest))
    AccountLogin(AccountSession(credential(user, id, digest, true), secret), replaced)
  }
  /** Deletes the owner's browser sessions except `keep`, under that owner's lock. */
  def revokeSessions(owner: String, keep: Option[AccountCredential]): Unit = {
    repository.lockOwner(owner)
    repository.ownerSessions(owner).filterNot(row => keep.exists(kept => kept.userId == owner && kept.digest == row.digest))
      .foreach(row => repository.deleteSession(row.digest))
  }
  /** Marks every issued token of the owner revoked, under that owner's lock: what the imperative core asks when an
    * administrator disables an account. Under `OwnerTokens.Gated` it does nothing, and takes no lock: the owner's
    * state gates its tokens. A token that configuration manages is not revoked. */
  def revokeTokens(owner: String): Unit = if (rules.ownerTokens == OwnerTokens.Revoked) {
    repository.lockOwner(owner)
    repository.tokens(owner).filterNot(row => row.revoked || row.managed).foreach(row => repository.revokeToken(row.id))
    pruneRevoked(owner)
  }
  def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = {
    val all = directory(users)
    if (!Secrets.canonical(secret)) None
    else repository.session(Secrets.digest(secret)).filter(sessionLive(_, all)).map(row => credential(all(row.owner), row.id, row.digest, true))
  }
  /** The token a presented value is the secret of, issued or managed by configuration, while it is not revoked and
    * its owner's state lets it authenticate. A value outside `AccountRules.bearerForm` is not looked up. */
  def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = {
    val all = directory(users)
    if (!rules.bearerForm.admits(secret)) None
    else repository.tokenByDigest(Secrets.digest(secret)).filter(row => !row.revoked && tokenOwner(row.owner, all))
      .map(row => credential(all(row.owner), row.id, row.digest, false))
  }
  def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = {
    val all = directory(users)
    repository.session(digest).exists(row => row.owner == owner && row.id == id && sessionLive(row, all)) ||
      repository.tokenByDigest(digest).exists(row => row.owner == owner && row.id == id && !row.revoked && tokenOwner(row.owner, all))
  }
  def logout(users: Vector[AccountUser], secret: String): Unit = {
    val current = browser(users, secret).getOrElse(throw AccountFailure("unauthorized"))
    sessionAuthority(users, current)
    repository.deleteSession(current.digest)
  }
  def tokens(owner: String): Vector[AccountToken] = repository.tokens(owner).map(listed)
  /** A token with the scopes of a service with one authority (`AccountScopes.Api`). */
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = issue(users, session, name, AccountScopes.Api)
  /** A token with the list of scopes it is given, kept in its order. A name that is not 1 to 128 characters without a control character, a list that is
    * not well formed and a list the service's rule refuses are `invalid` before any lock and any write. The limit
    * counts every token of the owner that is not revoked, issued or managed by configuration. */
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued = {
    check(name.nonEmpty && name.length <= 128 && !name.exists(_.isControl), "invalid")
    check(AccountScopes.wellFormed(scopes) && rules.scopes(scopes), "invalid")
    val user = sessionAuthority(users, session)
    check(repository.tokens(user.id).count(!_.revoked) < Accounts.maximumActiveTokens, "invalid")
    val secret = Secrets.generate()
    val row = StoredToken(rules.tokenIds.make(), user.id, Secrets.digest(secret), name, clock.instant().truncatedTo(ChronoUnit.MICROS), false, scopes, false)
    repository.insertToken(row)
    AccountIssued(listed(row), secret)
  }
  /** Revokes an issued token of the session's user: another owner's is `not-found`, one that configuration manages is
    * `forbidden` and stays as it is. */
  def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = {
    val user = sessionAuthority(users, session)
    val row = repository.token(id).filter(_.owner == user.id).getOrElse(throw AccountFailure("not-found"))
    check(!row.managed, "forbidden")
    repository.revokeToken(row.id)
    pruneRevoked(user.id)
  }
}
private[auth] object Accounts {
  /** Tokens of one owner that are not revoked, issued and managed by configuration together. */
  val maximumActiveTokens = 100
  /** Revoked issued tokens of one owner that are kept: the newest, by creation time and then id. */
  val maximumRetainedRevoked = 100
  /** How the account protocol names the source of a token a request issued. */
  val IssuedSource = "issued"
}
