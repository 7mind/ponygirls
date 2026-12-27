package ponygirls.auth

import java.time.{Clock, Duration, Instant}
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
  /** The session under the digest, as `session` reads it, with the row's own exclusion for writing: until the unit
    * of work ends no other unit removes the row or holds it so. Of two units that hold or remove one row, one takes
    * effect after the other, and the later one reads what the earlier one left (no row, after a removal); or one
    * fails with the store's `conflict-with-writer`. It excludes no other row and no other unit of the owner.
    * PostgreSQL: `FOR UPDATE` on the row, for which every `DELETE` of it waits. In memory: nothing to take, one unit
    * at a time. ClickHouse: nothing to take; of two units that write, the one that commits second is refused. */
  def pinSession(digest: String): Option[StoredSession]
  def insertSession(row: StoredSession): Unit
  /** Removes the session under the digest and answers whether this call removed a row: false when none is stored
    * under it, and nothing changes then. On a store whose units read and write side by side the answer is of the
    * write itself and not of an earlier read: PostgreSQL answers the number of rows its `DELETE` removed, which is
    * none when another unit removed the row and committed after this unit read it (a unit that holds the row makes
    * the `DELETE` wait, and it answers for the row as that unit left it). In memory and on ClickHouse the answer is
    * the row as this unit reads it: no other unit runs beside this one in memory, and on ClickHouse a unit that
    * removed a row which another unit removed first does not commit (`conflict-with-writer`), so that nothing of it
    * exists, whatever it answered and told. */
  def deleteSession(digest: String): Boolean
  def allTokens: Vector[StoredToken]
  def tokenByDigest(digest: String): Option[StoredToken]
  /** As `pinSession`, for the token under the digest, shared: units that hold one token so do not wait for each
    * other, and every unit that changes or removes the row (a revocation, a rewrite, a removal) waits for them.
    * PostgreSQL: `FOR SHARE` on the row. */
  def pinToken(digest: String): Option[StoredToken]
  def token(id: String): Option[StoredToken]
  /** The owner's tokens: those not revoked first, then by creation time, then by id. */
  def tokens(owner: String): Vector[StoredToken]
  def insertToken(row: StoredToken): Unit
  /** Nothing changes when the token is not stored; so for `deleteToken`. */
  def revokeToken(id: String): Unit
  def deleteToken(id: String): Unit
  /** Writes the stored token under `id` again with this digest, name and list of scopes, and as not revoked. Its
    * owner, its creation time and whether configuration manages it are not written and stay as stored: no call
    * changes them. A digest that another token holds is a fault. */
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit
}

/** The account logic over the rows of one unit of work. `clock` stamps the creation time of an issued token and of a
  * managed token an installation adds, and judges nothing: the end of a session is judged by the store's clock
  * (`AccountRepository.now`). `rules` are the service's ([[AccountRules]]), without them the standard ones; `effects`
  * what the service changes with the account rows ([[AccountEffects]]), without them none. */
private[auth] final class Accounts(repository: AccountRepository, clock: Clock, rules: AccountRules, effects: AccountEffects) {
  def this(repository: AccountRepository, clock: Clock, rules: AccountRules) = this(repository, clock, rules, AccountEffects.none)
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
  private def current(user: AccountUser): Boolean = currentBy(user, repository.user)
  /** `current`, by a reading of the fingerprints the caller holds. */
  private def currentBy(user: AccountUser, fingerprint: String => Option[StoredUser]): Boolean = user.origin match {
    case AccountOrigin.Declarative => fingerprint(user.id).contains(stored(user))
    case AccountOrigin.Imperative => true
  }
  /** A session is live while its owner is eligible and current, its password identity is its owner's, and its end,
    * if it has one, has not come: it is live only before its end, by the store's clock, which is asked last and only
    * for a session that has an end. */
  private def sessionLive(row: StoredSession, users: Map[String, AccountUser]): Boolean = sessionLiveBy(row, users, repository.user, () => repository.now)
  /** `sessionLive`, by a reading of the fingerprints and of the store's clock that the caller holds: for an
    * installation that judges every session, which reads each once. */
  private def sessionLiveBy(row: StoredSession, users: Map[String, AccountUser], fingerprint: String => Option[StoredUser], now: () => Instant): Boolean =
    users.get(row.owner).exists { user =>
      eligible(user) && currentBy(user, fingerprint) && user.passwordHash.exists(hash => Secrets.equal(Secrets.digest(hash), row.passwordIdentity))
    } && row.expiresAt.forall(end => now().isBefore(end))
  /** Removes a session and tells the service of it (`AccountEffects.sessionEnded`) when this unit removed it: every
    * removal of a session is this. The caller has read the session in this unit; where units run side by side
    * another unit can have removed it since, by its credential and under no exclusion of the owner (`endSession`).
    * That unit removed the session and told it: this one tells nothing, and goes on as it would have. */
  private def end(owner: String, id: String, digest: String): Unit =
    if (repository.deleteSession(digest)) effects.sessionEnded(owner, id)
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
    * owner's state. A token that configuration manages is not revoked. It tells the service that it installs
    * (`AccountEffects.installing`) and of each session it removes. Under `AccountInstallation.Sweeping` it is
    * refused `config`: it is not given whether the imperative accounts are on (`install`).
    */
  def reconcile(users: Vector[AccountUser]): Unit = install(users, None, None, false)
  /** Whether these fingerprint rows are those of `users`: every declared user's fingerprint is current and every
    * other fingerprint is disabled. */
  private def fingerprinted(users: Vector[AccountUser], all: Map[String, AccountUser], rows: Vector[StoredUser]): Boolean = {
    val fingerprints = rows.map(row => row.id -> row).toMap
    users.forall(user => fingerprints.get(user.id).contains(stored(user))) && rows.forall(row => all.contains(row.id) || !row.enabled)
  }
  /** Whether the stored fingerprints are those of `users`: exactly when `reconcile(users)` would return without a
    * lock and without a write. It is the read `reconcile` begins with (`AccountRepository.allUsers`) and its
    * comparison, and nothing else: no lock, no write, and the service is told nothing. What `reconcile` refuses of
    * `users` it refuses (`config`), under `AccountInstallation.Sweeping` too, where the fingerprints do not say
    * whether an installation has anything to end. */
  def reconciled(users: Vector[AccountUser]): Boolean = {
    val all = directory(users)
    check(users.forall(_.origin == AccountOrigin.Declarative), "config")
    check(rules.installation != AccountInstallation.Sweeping, "config")
    fingerprinted(users, all, repository.allUsers)
  }
  /** The installation: `reconcile` and, with it in the one unit, what a service states beyond the standard one.
    *
    * `merged`, given exactly under `AccountInstallation.Sweeping` (`config` otherwise): the merged directory, that is
    * `users` and after them, while the imperative accounts are on, the active imperative accounts. The installation
    * then ends every stored session that is not live under it, of the owners it holds (see the rule).
    *
    * `managed`: the tokens that configuration manages, all of them, or `None` for an installation that manages none
    * in the store, which reads and writes no token for it. Refused `config`, each judged on the rows as the unit
    * finds them under the exclusion of the installation's owners and before the installation writes any row: (1) a
    * listed id that a row of another owner holds, managed or issued; (2) a listed id that an issued token holds;
    * (3) a listed digest that a row of another id holds, issued or managed, a row that this installation would
    * remove or write again included; (4) two of the list with one id or one digest (and a listed token that no row
    * can hold: an empty id or owner, U+0000 in a text, a digest that is not 64 lower-case hexadecimal digits, a list
    * of scopes that is not one, each before anything is read); (5) an owner whose issued tokens that are not
    * revoked and listed tokens together exceed the limit. Then a managed token that the list no longer has is
    * removed; a listed token whose row differs is written again with its digest, name and scopes, its creation time
    * kept, and is active; a listed token without a row is added, created now. Issued tokens stay as they are, and
    * no row's owner is ever changed. A name is kept as the list gives it: the rule of an issued token's name is not
    * applied. A listed token whose row is as the list has it is not written, and its owner not held for it.
    *
    * `held`: whether the caller holds the directory's exclusion. With `merged` or `managed` the installation reads
    * under it from its start, and takes it when the caller does not hold it.
    *
    * '''Exclusion.''' One call of the lock order, after the directory's exclusion: the scope when a fingerprint
    * changes, the owners whose managed rows are written and the owners of the sessions a sweep found not live;
    * those of them outside the scope are taken after it, as imperative owners are. '''The service''' is told
    * `installing` once, after that call and after the refusals above, before the first write; an installation that
    * finds nothing to change takes no owner's exclusion, writes nothing and tells it all the same. */
  def install(users: Vector[AccountUser], merged: Option[Vector[AccountUser]], managed: Option[Vector[ManagedToken]], held: Boolean): Unit = {
    val all = directory(users)
    check(users.forall(_.origin == AccountOrigin.Declarative), "config")
    check(merged.isDefined == (rules.installation == AccountInstallation.Sweeping), "config")
    val whole = merged.map { entries =>
      check(entries.filter(_.origin == AccountOrigin.Declarative) == users, "config")
      directory(entries)
    }
    managed.foreach { tokens =>
      check(tokens.map(_.id).distinct.size == tokens.size, "config")
      check(tokens.map(_.digest).distinct.size == tokens.size, "config")
      check(tokens.forall(Accounts.storable), "config")
    }
    def unchanged(rows: Vector[StoredUser]): Boolean = fingerprinted(users, all, rows)
    // What a service states beyond the standard installation is read under the directory's exclusion from the start.
    val exclusive = whole.nonEmpty || managed.nonEmpty
    if (exclusive && !held) repository.lockDirectory()
    val first = repository.allUsers
    // The owners outside the fingerprints' own decision whose rows this installation would write, on a first reading.
    val beyond: Set[String] = {
      val swept = whole.fold(Set.empty[String]) { everyone =>
        val fingerprints = first.map(row => row.id -> row).toMap
        lazy val now = repository.now
        repository.sessions.filterNot(row => sessionLiveBy(row, everyone, fingerprints.get, () => now)).map(_.owner).toSet
      }
      swept ++ managed.fold(Set.empty[String])(tokens => managedOwners(tokens, repository.allTokens))
    }
    if (unchanged(first) && beyond.isEmpty) effects.installing()
    else {
      val rows = if (exclusive) first else { repository.lockDirectory(); repository.allUsers }
      val changed = !unchanged(rows)
      if (!changed && beyond.isEmpty) effects.installing()
      else {
        val declarative = all.keySet ++ rows.map(_.id)
        val scope = if (changed) declarative.toVector else Vector.empty
        val (inside, outside) = beyond.toVector.partition(declarative)
        lockOwners(scope ++ inside, outside)
        val writes = managed.map(tokens => managedWrites(tokens, repository.allTokens))
        effects.installing()
        if (changed) {
          rows.filterNot(row => all.contains(row.id)).foreach(row => repository.putUser(row.copy(enabled = false)))
          users.foreach(user => repository.putUser(stored(user)))
        }
        val inScope = scope.toSet
        whole match {
          case None => if (changed) repository.sessions.filter(row => inScope(row.owner) && !sessionLive(row, all)).foreach(row => end(row.owner, row.id, row.digest))
          case Some(everyone) =>
            // Every declared user's fingerprint is now the one being installed: written above, or found so.
            val owners = inScope ++ beyond
            lazy val now = repository.now
            repository.sessions.filter(row => owners(row.owner) && !sessionLiveBy(row, everyone, id => all.get(id).map(stored), () => now))
              .foreach(row => end(row.owner, row.id, row.digest))
        }
        if (changed) {
          if (rules.ownerTokens == OwnerTokens.Revoked)
            repository.allTokens.filter(row => inScope(row.owner) && !row.revoked && !row.managed && !all.get(row.owner).exists(eligible)).foreach(row => repository.revokeToken(row.id))
          scope.foreach(pruneRevoked)
        }
        writes.foreach { plan =>
          plan.removed.foreach(repository.deleteToken)
          plan.rewritten.foreach(token => repository.updateToken(token.id, token.digest, token.name, token.scopes))
          plan.added.foreach(token => repository.insertToken(StoredToken(token.id, token.owner, token.digest, token.name,
            clock.instant().truncatedTo(ChronoUnit.MICROS), false, token.scopes, true)))
        }
      }
    }
  }
  /** Whether the row is the listed token as an installation leaves it. */
  private def installed(row: StoredToken, token: ManagedToken): Boolean =
    row.managed && !row.revoked && row.owner == token.owner && row.digest == token.digest && row.name == token.name && row.scopes == token.scopes
  /** The owners whose rows the managed part would write, on a reading of the rows that refuses nothing: the owner of
    * every listed token whose row is not as the list has it, and of every managed row the list no longer has. */
  private def managedOwners(tokens: Vector[ManagedToken], rows: Vector[StoredToken]): Set[String] = {
    val byId = rows.map(row => row.id -> row).toMap
    val ids = tokens.map(_.id).toSet
    tokens.filterNot(token => byId.get(token.id).exists(installed(_, token))).map(_.owner).toSet ++ rows.filter(row => row.managed && !ids(row.id)).map(_.owner)
  }
  /** The refusals of the managed part that need the rows, and what it then writes. */
  private def managedWrites(tokens: Vector[ManagedToken], rows: Vector[StoredToken]): Accounts.ManagedWrites = {
    val byId = rows.map(row => row.id -> row).toMap
    val byDigest = rows.map(row => row.digest -> row).toMap
    tokens.foreach { token =>
      check(byId.get(token.id).forall(_.owner == token.owner), "config")
      check(byId.get(token.id).forall(_.managed), "config")
      check(byDigest.get(token.digest).forall(_.id == token.id), "config")
    }
    tokens.groupBy(_.owner).foreach { (owner, mine) =>
      check(rows.count(row => row.owner == owner && !row.revoked && !row.managed) + mine.size <= Accounts.maximumActiveTokens, "config")
    }
    val ids = tokens.map(_.id).toSet
    Accounts.ManagedWrites(rows.filter(row => row.managed && !ids(row.id)).map(_.id), tokens.filter(token => byId.get(token.id).exists(row => !installed(row, token))),
      tokens.filterNot(token => byId.contains(token.id)))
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
  def establish(users: Vector[AccountUser], userId: String, previous: Option[String]): AccountLogin = establish(users, userId, previous, None)
  /** `establish` for a session with or without an end. Without a `lifetime` the session has no end and the store's
    * clock is not asked. With one, which is positive (`config` otherwise), the store's clock is asked once: the
    * session's end is that instant and the lifetime, to the microsecond, so that the clock that sets the end is the
    * one that judges it; and after the insert, under the owner's exclusion this call holds, every session of the
    * owner whose end is not after that instant is removed, the service told of each (`AccountEffects.sessionEnded`).
    */
  def establish(users: Vector[AccountUser], userId: String, previous: Option[String], lifetime: Option[Duration]): AccountLogin = {
    check(lifetime.forall(length => !length.isNegative && !length.isZero), "config")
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
    val made = lifetime.map(length => repository.now -> length)
    repository.insertSession(StoredSession(id, user.id, digest, Secrets.digest(user.passwordHash.get),
      made.map((at, length) => at.plus(length).truncatedTo(ChronoUnit.MICROS))))
    made.foreach((at, _) => repository.ownerSessions(user.id).filter(_.expiresAt.exists(!_.isAfter(at))).foreach(row => end(row.owner, row.id, row.digest)))
    val replaced = previous.flatMap(secret => browser(users, secret))
    check(replaced.forall(prior => priorOwner.exists(_.id == prior.userId)), "unavailable")
    replaced.foreach(prior => end(prior.userId, prior.tokenId, prior.digest))
    AccountLogin(AccountSession(credential(user, id, digest, true), secret), replaced)
  }
  /** Deletes the owner's browser sessions except `keep`, under that owner's lock. */
  def revokeSessions(owner: String, keep: Option[AccountCredential]): Unit = {
    repository.lockOwner(owner)
    repository.ownerSessions(owner).filterNot(row => keep.exists(kept => kept.userId == owner && kept.digest == row.digest))
      .foreach(row => end(row.owner, row.id, row.digest))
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
  def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = grant(users, secret).map(_.credential)
  /** `bearer`, with the scopes of the token's row and whether configuration manages it: one read of the one row. */
  def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = {
    val all = directory(users)
    if (!rules.bearerForm.admits(secret)) None
    else repository.tokenByDigest(Secrets.digest(secret)).filter(row => !row.revoked && tokenOwner(row.owner, all))
      .map(row => AccountGrant(credential(all(row.owner), row.id, row.digest, false), row.scopes, row.managed))
  }
  /** The grant of a bearer's credential, read again from its row: none for a session's credential, and none unless
    * the token under the credential's digest is the credential's (its id and its owner), is not revoked and its
    * owner's state lets it authenticate. */
  def grant(users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = {
    val all = directory(users)
    if (bearer.browser) None
    else repository.tokenByDigest(bearer.digest).filter(row => tokenLive(row, bearer, all))
      .map(row => AccountGrant(credential(all(row.owner), row.id, row.digest, false), row.scopes, row.managed))
  }
  private def sessionOf(row: StoredSession, session: AccountCredential): Boolean = row.owner == session.userId && row.id == session.tokenId
  private def tokenLive(row: StoredToken, bearer: AccountCredential, users: Map[String, AccountUser]): Boolean =
    row.owner == bearer.userId && row.id == bearer.tokenId && !row.revoked && tokenOwner(row.owner, users)
  /** Whether the credential is live, judged by its kind: a session's by the session under its digest, a bearer's by
    * the token under its digest. One read of the one row, and the owner's fingerprint where the rules ask it. */
  def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = {
    val all = directory(users)
    if (credential.browser) repository.session(credential.digest).exists(row => sessionOf(row, credential) && sessionLive(row, all))
    else repository.tokenByDigest(credential.digest).exists(row => tokenLive(row, credential, all))
  }
  /** Takes the credential's own exclusion and answers whether the credential is live (`AccountRepository.pinSession`,
    * for writing; `pinToken`, shared). While the unit lasts no other unit ends that credential: of two units that
    * pin or end one credential, one takes effect after the other, or one fails with the store's
    * `conflict-with-writer`. It excludes no other credential and no other unit of the owner, and takes no owner's
    * exclusion: a unit that will call an operation that takes one (a sign-in, `issue`, `revoke`, `revokeSessions`)
    * takes it first, by `lockOwners`. */
  def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = {
    val all = directory(users)
    if (credential.browser) repository.pinSession(credential.digest).exists(row => sessionOf(row, credential) && sessionLive(row, all))
    else repository.pinToken(credential.digest).exists(row => tokenLive(row, credential, all))
  }
  /** A sign-out by the credential, under the session's pin alone: it pins, judges and removes. A bearer's credential
    * is `forbidden`; a session that is not stored under the credential's digest, id and owner, or is not live, is
    * `unauthorized`, and nothing is removed. It takes no owner's exclusion and waits for no unit that holds one. */
  def endSession(users: Vector[AccountUser], session: AccountCredential): Unit = {
    check(session.browser, "forbidden")
    val all = directory(users)
    check(repository.pinSession(session.digest).exists(row => sessionOf(row, session) && sessionLive(row, all)), "unauthorized")
    end(session.userId, session.tokenId, session.digest)
  }
  def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = {
    val all = directory(users)
    repository.session(digest).exists(row => row.owner == owner && row.id == id && sessionLive(row, all)) ||
      repository.tokenByDigest(digest).exists(row => row.owner == owner && row.id == id && !row.revoked && tokenOwner(row.owner, all))
  }
  def logout(users: Vector[AccountUser], secret: String): Unit = {
    val current = browser(users, secret).getOrElse(throw AccountFailure("unauthorized"))
    sessionAuthority(users, current)
    end(current.userId, current.tokenId, current.digest)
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
  /** What the managed part of an installation writes: the ids of the managed rows it removes, the listed tokens whose
    * rows it writes again, and those it adds. */
  final case class ManagedWrites(removed: Vector[String], rewritten: Vector[ManagedToken], added: Vector[ManagedToken])
  /** Whether a row can hold the listed token: what the rows refuse of a token, and what a list of scopes is. */
  def storable(token: ManagedToken): Boolean = token.id.nonEmpty && token.owner.nonEmpty && token.digest.matches("[0-9a-f]{64}") &&
    !(Vector(token.id, token.owner, token.name) ++ token.scopes).exists(_.indexOf('\u0000') >= 0) && AccountScopes.wellFormed(token.scopes)
}
