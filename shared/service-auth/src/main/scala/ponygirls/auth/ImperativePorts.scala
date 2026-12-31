package ponygirls.auth

import java.time.{Duration, Instant}
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}

trait PasswordHasher {
  def hash(chars: Array[Char]): String
  def verify(chars: Array[Char], encoded: String): Boolean
}
object PasswordHasher {
  val Pbkdf2: PasswordHasher = new PasswordHasher {
    def hash(chars: Array[Char]): String = Password.hash(chars)
    def verify(chars: Array[Char], encoded: String): Boolean = Password.verify(chars, encoded)
  }
}

/** The imperative user store. Every method runs in the caller's transaction: its writes are kept when that transaction
  * commits and gone when it rolls back. A user is unique by id; an enrollment by id, by digest and by username. What the
  * store itself refuses (a user id outside the username pattern, an e-mail address shorter than 3 or longer than 254
  * characters, a negative failure counter, a pending administrator, a digest that is not 64 lower-case hexadecimal
  * digits, U+0000 in a text) is a fault: an exception that is no `AccountFailure`, after which the transaction can only
  * roll back.
  *
  * The identities of provider sign-in are rows of this store too. An identity is unique by its key. What the store
  * refuses of one, as such a fault (`RowChecks.identity`): a provider name outside its pattern; a scope or a subject
  * that is empty, longer than 255 characters, holds a control character or has no UTF-8 form; an account outside the
  * username pattern; a login, a name or an e-mail address longer than 254 characters; a rule outside the rule-name
  * pattern; U+0000 in any text. A key is refused so before it is looked up. A row is read with every value or not at
  * all. An identity row is read for a decision, written and deleted only after `lockDirectory`. The four members have
  * a body that refuses, so that a view which wraps a store and states nothing of them keeps compiling
  * (`AccountReads.unstated`); every store of the library states each. So has `removeUser`.
  */
private[auth] trait ImperativeUserRepository {
  /** Level 1 of the lock order (design D22): the same exclusion as `AccountRepository.lockDirectory`. */
  def lockDirectory(): Unit
  /** Every row, by id. */
  def users: Vector[StoredImperativeUser]
  def user(id: String): Option[StoredImperativeUser]
  /** Insert only: an existing id aborts the transaction as `username-unavailable`; nothing is ever adopted. */
  def insertUser(row: StoredImperativeUser): Unit
  /** Exactly one existing row; without it the transaction aborts as `unavailable`. */
  def updateUser(row: StoredImperativeUser): Unit
  /** Rejection of a pending application: exactly one pending row; without it the transaction aborts as `unavailable`. */
  def deleteUser(id: String): Unit
  /** The removal of an account that is no application: exactly one row that is not pending; without it the
    * transaction aborts as `unavailable`. */
  def removeUser(id: String): Unit = AccountReads.unstated("removeUser")
  /** Every row, by creation time, then by id. */
  def enrollments: Vector[StoredEnrollment]
  def enrollmentByDigest(digest: String): Option[StoredEnrollment]
  /** Replaces the pending row for the same username. An id or a digest that another username's row holds is a fault. */
  def putEnrollment(row: StoredEnrollment): Unit
  def deleteEnrollment(id: String): Unit
  /** Deletes every row with `expiresAt <= now`. */
  def deleteExpiredEnrollments(now: Instant): Unit
  /** Every identity row, by `key.digest`. */
  def identities: Vector[StoredIdentity] = AccountReads.unstated("identities")
  def identity(key: IdentityKey): Option[StoredIdentity] = AccountReads.unstated("identity")
  /** Stores the row under its key: inserts it, or replaces the row of that key. */
  def putIdentity(row: StoredIdentity): Unit = AccountReads.unstated("putIdentity")
  /** Nothing changes when no row has the key. */
  def deleteIdentity(key: IdentityKey): Unit = AccountReads.unstated("deleteIdentity")
}

/** Service-owned sessions, tokens, owner locks and projections, in the caller's transaction.
  * A method may abort the transaction with an `AccountFailure`; it never reports a rejection that way.
  */
trait AccountSessions {
  /** Excludes, for the rest of the unit of work, every other unit that names one of these owners in this call. Of two
    * such units one takes effect after the other, and what the later one reads of a common owner after the call is
    * what the earlier one left; or one of them fails with the store's `conflict-with-writer`, and nothing of it
    * exists. A store that excludes by a lock takes the locks in one order, so that no two units wait for each other:
    * levels 2 and 3 of the lock order, declarative-scope owners sorted, then imperative owners sorted.
    * The imperative core calls it exactly once per operation, after any directory lock.
    */
  def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit
  /** Owner of the stored browser session with this secret, valid or not; a read before the exclusion, used only to
    * put the owner of a session that is about to be replaced into the `lockOwners` call.
    */
  def sessionOwner(secret: String): Option[String]
  /** Whether the browser session is live now. Called after `lockOwners` named its owner, before any effect. */
  def live(session: AccountCredential): Boolean
  /** Creates a browser session for the verified `user` and revokes the presented session `replaced` when it is valid. */
  def establish(user: AccountUser, replaced: Option[String]): AccountSession
  /** `establish`, for a session that is live only before `lifetime` has passed since its creation, by the store's
    * clock. The owner's sessions that are past their end are removed with it. A wrapper of sessions passes it on; one
    * that states nothing of it refuses (`AccountReads.unstated`). */
  def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = AccountReads.unstated("establishEnding")
  def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit
  /** Haystack/Manure: marks issued tokens revoked. Chronicle: nothing (its disabled-owner gate applies). */
  def revokeTokens(userId: String): Unit
  /** A newly active imperative user. Chronicle inserts its projection; a conflict aborts the transaction. */
  def activated(user: AccountUser): Unit
  /** The password hash or the enabled state of an imperative user that has been active changed. */
  def updated(user: AccountUser): Unit
  /** The administrator flag of an imperative user changed. A notification hook; nothing by default. */
  def adminChanged(userId: String): Unit = ()
  /** Whether the store holds a session, a token or an indexing preference of the owner: a session, live or past its
    * end; a token, issued or managed by configuration, revoked or not; a preference, of whatever service, that is
    * not the one of an account without any (`IndexingPreference.inherited`), so the account's own choice, an
    * administrator's override, or an epoch that a change left. The preference is kept by the account's id itself,
    * whatever key the service keeps its sessions under, and outlives the account's row: the next account of that
    * name would have it. Sessions that state nothing of this answer that the store does: no account of theirs is
    * found unused, so none is deleted, only disabled. */
  def holds(userId: String): Boolean = true
}

/** Whether the service retains a historical identity under this (ASCII-lower-cased) name: design §4.1.3 rule 3. */
trait IdentityHistory {
  def retained(username: String): Boolean
}

enum AccountRejection(val code: String) {
  case Invalid extends AccountRejection("invalid")
  case WeakPassword extends AccountRejection("weak-password")
  case TotpMismatch extends AccountRejection("totp-mismatch")
  case UsernameUnavailable extends AccountRejection("username-unavailable")
  case Forbidden extends AccountRejection("forbidden")
  case NotFound extends AccountRejection("not-found")
  case Unauthorized extends AccountRejection("unauthorized")
  case TotpRequired extends AccountRejection("totp-required")
  case PendingApproval extends AccountRejection("pending-approval")
  case ProofRejected extends AccountRejection("proof-rejected")
  case RateLimited(retryAfter: Duration) extends AccountRejection("rate-limited")
  case Unavailable extends AccountRejection("unavailable")
}

/** Result of every imperative operation (design D27). A rejection can carry state that must persist — a
  * failure counter, a consumed TOTP step — so it is a value: the caller commits the transaction whatever
  * the outcome is and turns a `Rejected` into an error response afterwards. `Rejected` is deliberately not
  * a `Throwable` and has no accessor that raises it.
  */
sealed trait AccountOutcome[+A]
object AccountOutcome {
  final case class Completed[+A](value: A) extends AccountOutcome[A]
  /** `locked` names the counter that this very failure put into a lock (audit event `account.locked`). */
  final case class Rejected(reason: AccountRejection, locked: Option[FailurePath]) extends AccountOutcome[Nothing]
}

enum LoginDecision {
  /** The master switch is off or the login is a declared one: the caller takes its declarative path. */
  case NotImperative
  case Imperative(outcome: AccountOutcome[SignedIn])
}

final case class SignedIn(user: AccountUser, session: AccountSession)
enum SignupResult {
  case Pending
  case Active(signedIn: SignedIn)
}

/** Password and client-generated TOTP secret (canonical base32) with the code that proves possession of it. */
final case class NewCredentials(password: String, totpSecret: String, totpCode: String, requireTotp: Boolean) {
  override def toString: String = "NewCredentials(<redacted>)"
}

enum TotpState(val text: String) {
  case Ok extends TotpState("ok")
  /** The stored secret cannot be decrypted with the loaded key. */
  case Unavailable extends TotpState("unavailable")
  /** The account has no authenticator of its own (`ownCredentials` is false): the word a declared user has. */
  case Absent extends TotpState("none")
}
/** An identity of provider sign-in as a listing gives it. `label`: the configured label of its provider, or the
  * provider's name when it is no longer configured. `login`, `name`, `email`: what the provider reported at the last
  * check. `checkedAt`, `outcome`, `rule`: of the last check; none for an identity that configuration assigns to a
  * declared user and that has not signed in here. */
final case class ListedIdentity(key: IdentityKey, label: String, login: Option[String], name: Option[String], email: Option[String],
  checkedAt: Option[Instant], outcome: Option[RuleOutcome], rule: Option[String])
/** Where an account stands by the last judgement of its identity: admitted; sent to review and approved by an
  * administrator, or waiting for one; denied. */
enum SignInStanding(val text: String) {
  case Admitted extends SignInStanding("admitted")
  case Approved extends SignInStanding("approved")
  case Waiting extends SignInStanding("waiting")
  case Denied extends SignInStanding("denied")
}
/** That nobody can sign in to an account without credentials of its own. `by`: the declared user that configuration
  * assigns the identity to whose row binds the account; none for an account that no identity row binds. */
final case class ListedSuperseded(by: Option[String])
/** What the users list says of an account's provider sign-in. `identities`: of an imperative account the identity
  * rows that bind it, of a declared user the identities configuration assigns to it. `standing`: of an imperative
  * account by the identity row of the latest check, none for an account without one and for a superseded one; of a
  * declared user `Admitted` while a row of one of its identities is stored. `superseded`: of an account without
  * credentials of its own whose identity configuration assigns to a declared user, or that no identity row binds.
  * `namesake`: of an account without credentials of its own that is not superseded, the declared user whose id or
  * login its derived name had to avoid. `deletable`: of a disabled account without credentials of its own, whether
  * `ImperativeAccounts.delete` removes it. */
final case class ListedSignIn(identities: Vector[ListedIdentity], standing: Option[SignInStanding], superseded: Option[ListedSuperseded],
  namesake: Option[String], deletable: Option[Boolean])
/** What a reconciliation did to an account: deleted it; disabled it, without the administrator flag, its sessions
  * and its tokens; or took the administrator flag from an account that was disabled. `text`: the word of each. */
enum ReconciledAction(val text: String) {
  case Deleted extends ReconciledAction("deleted")
  case Disabled extends ReconciledAction("disabled")
  case AdminRevoked extends ReconciledAction("admin-revoked")
}
/** An account that a reconciliation changed (`ImperativeAccounts.reconciled`). `provider`, `declared`: the provider
  * of the identity whose row binds the account and the declared user that configuration assigns that identity to;
  * neither for an account that no identity row binds. */
final case class Reconciled(account: String, action: ReconciledAction, provider: Option[ProviderName], declared: Option[String])
/** `ownCredentials`: whether the account has a password and an authenticator of its own; for one that has none,
  * `totpRequired` is false and `totp` is `Absent`. */
final case class ProfileDetails(email: String, totpRequired: Boolean, totp: TotpState, ownCredentials: Boolean)
/** `imperative` is empty for a declarative user, whose credentials are owned by configuration. `identities`: the
  * account's identities of provider sign-in, as the users list has them; empty for an account without one. */
final case class AccountProfile(user: AccountUser, admin: Boolean, imperative: Option[ProfileDetails], identities: Vector[ListedIdentity])
/** `ownCredentials`: as in `ProfileDetails`; for an account that has none, `locked` is false as well: nothing is
  * counted on its counters by a way in. */
final case class ListedDetails(email: String, createdAt: Instant, createdVia: CreatedVia, createdBy: Option[String],
  approvedBy: Option[String], totpRequired: Boolean, totp: TotpState, locked: Boolean, pendingEnrollment: Option[EnrollmentKind], ownCredentials: Boolean)
/** `signIn`: present for every account of a list exactly while provider sign-in is configured or the store holds an
  * identity row, and absent otherwise. */
final case class ListedAccount(id: String, login: Option[String], displayName: String, userType: String, origin: AccountOrigin,
  status: AccountStatus, admin: Boolean, imperative: Option[ListedDetails], signIn: Option[ListedSignIn])
final case class EnrollmentInfo(username: String, kind: EnrollmentKind, expiresAt: Instant)
final case class ListedEnrollment(id: String, username: String, kind: EnrollmentKind, createdBy: String, createdAt: Instant, expiresAt: Instant)
/** The code is returned once and stored nowhere. */
final case class IssuedEnrollment(enrollment: ListedEnrollment, code: String) {
  override def toString: String = s"IssuedEnrollment(${enrollment.id},<redacted>)"
}
