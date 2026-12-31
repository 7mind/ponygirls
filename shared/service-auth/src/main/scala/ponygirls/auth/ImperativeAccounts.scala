package ponygirls.auth

import java.security.SecureRandom
import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.auth.sso.{Admission, ExternalIdentity, ExternalSignIn, IdentityKey, Judgement, ProviderFingerprint, ProviderName, ProviderSignIn, ProviderUsername,
  RuleOutcome, SignInRefusal, StoredIdentity}

/** Accounts created at runtime: signup with approval, enrollment and reset, login with optional TOTP,
  * recovery, self-service and administration. No SQL and no HTTP: the caller owns the transaction, the
  * boundary checks and the per-address limits, and resolves the presented cookie to an `AccountCredential`.
  *
  * Every operation other than `directory` answers with a value. The caller commits whatever is returned
  * (design D27): a rejection may have counted a failure or consumed a TOTP step. Only faults that leave
  * nothing to persist are thrown (`AccountFailure("config")`, or a port aborting the transaction).
  *
  * With the master switch off (`settings` empty) the imperative accounts are suspended, never revoked:
  * `directory` omits them, `login` declines, and imperative-account operations answer `not-found`. The
  * independent indexing endpoints still serve declarative actors and can manage suspended indexing owners.
  *
  * No password is verified or hashed here (owner decision Q266): the core runs inside its caller's unit of work and has
  * no hasher. `derived` holds the derivations made before that unit began. Where the rules need one, they name the
  * material on the rows as the unit reads them (a row's hash, a new password; for a sign-in that is refused whatever
  * its password, the dummy hash) and ask `derived`; an operation that lacks the derivation ends `DerivationRequired`,
  * which the caller lets end its unit of work (`PasswordDerivations` makes the derivation and runs the operation in a
  * new unit). A yes or no is used only for exactly the material it was made against. A sign-in costs one derivation
  * whatever lock starts or ends between its two units, and whether or not its password ceases or comes to be one the
  * service refuses between them (`Derived`: `discarded`, `attempted`); the core asks for a second one only when the
  * hash was replaced. Every other decision is taken here, on the rows of the unit that is not ended so: the lock
  * schedules and their counters, the status, the code and its step, the sessions.
  *
  * An account that a provider sign-in made has no credentials of its own (`StoredImperativeUser.ownCredentials`): its
  * hash matches no password and every step of its authenticator counts as spent. Every operation that takes the
  * account's own password or code judges by that, whatever the row's hash: the password sign-in answers it as a name
  * without an account, a reset is neither issued nor redeemed for it, and its own proofs end `proof-rejected`. Its only
  * way in is `providerSignIn`, whose sessions have an end.
  *
  * Nobody can sign in to such an account once it is ''superseded'' (an identity row binds it whose key the settings of
  * this core assign to a declared user: that identity signs in the declared user and nothing else) or ''stranded'' (no
  * identity row binds it). The ''reconciliation'' leaves none of them able to act (`reconcile`), and notes what it
  * did in `reconciled`: all of them, in units, in `reconcileIdentities` and `listUsers`; the one account concerned in
  * `providerSignIn` and `approve`. `setEnabled` enables none of them.
  */
final class ImperativeAccounts private[auth] (repository: ImperativeUserRepository, settings: Option[ImperativeSettings],
  declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: Clock) {
  import AccountOutcome.{Completed, Rejected}
  import AccountRejection.*
  import ImperativeAccounts.accountUser
  import ImperativePolicy.*

  private final case class Actor(user: AccountUser, row: Option[StoredImperativeUser], admin: Boolean)
  private type Checked[A] = Either[Rejected, A]

  private def now: Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
  private def refuse(reason: AccountRejection): Rejected = Rejected(reason, None)
  private def outcome[A](checked: Checked[A]): AccountOutcome[A] = checked.fold(identity, Completed(_))
  private def whenOn[A](body: ImperativeSettings => AccountOutcome[A]): AccountOutcome[A] =
    settings.fold[AccountOutcome[A]](refuse(NotFound))(body)
  private def store(row: StoredImperativeUser, at: Instant): StoredImperativeUser = {
    val saved = row.copy(updatedAt = at)
    repository.updateUser(saved)
    saved
  }

  /** The declared users and, while the master switch is on, the active imperative users. An active or
    * disabled imperative id equal to a declared id or login (ASCII case-insensitively) is a configuration
    * fault with the switch on or off; a pending application never is.
    */
  def directory: Vector[AccountUser] = ImperativeAccounts.directory(repository, settings.nonEmpty, declared)

  // ---- locks, proofs ----

  /** The lock acquisition of an operation (design D22): the directory lock, then the complete owner
    * set — actor, owner of the session being replaced, targets — through one `lockOwners` call. `targets` is asked
    * for after the directory lock: an operation may learn them from a read under it.
    */
  private def acquire(directory: Boolean, actor: Option[String], previous: Option[String], targets: => Vector[String]): Unit = {
    if (directory) repository.lockDirectory()
    acquireOwners(actor, previous, targets)
  }
  /** For the one operation that learns its target from a read under the directory lock it already holds. */
  private def acquireOwners(actor: Option[String], previous: Option[String], targets: Vector[String]): Unit = {
    val prior = previous.flatMap(sessions.sessionOwner).filter(id => declared.contains(id) || repository.user(id).nonEmpty)
    val (declarative, imperative) = (actor.toVector ++ prior ++ targets).distinct.partition(declared.contains)
    sessions.lockOwners(declarative, imperative)
  }
  private def establish(row: StoredImperativeUser, previous: Option[String]): SignedIn = {
    val user = accountUser(row)
    SignedIn(user, sessions.establish(user, previous))
  }
  /** The proof of a caller who is signed in: whether the derivation made before this unit of work found `password` to
    * be the password of `encoded`; without a derivation against exactly that the operation ends `DerivationRequired`. */
  private def verifyPassword(password: String, encoded: String): Boolean = derived.verified(password, encoded)
  /** The hash of `password` made before this unit of work; without it the operation ends `DerivationRequired`. */
  private def hashPassword(password: String): String = derived.hashed(password)
  private def verifyCode(secret: Array[Byte], code: String, at: Instant, lastStep: Long): Option[Long] =
    try Totp.verify(secret, code, at, lastStep) match {
      case Totp.Verdict.Accepted(step) => Some(step)
      case Totp.Verdict.Rejected => None
    } finally java.util.Arrays.fill(secret, 0.toByte)
  private def opened(active: ImperativeSettings, row: StoredImperativeUser): Option[Array[Byte]] =
    try Some(active.vault.open(row.id, row.totp)) catch { case AccountFailure("unavailable") => None }
  private def lockStarted(row: StoredImperativeUser, path: FailurePath, at: Instant): Option[FailurePath] =
    Some(path).filter(_ => LockSchedule.of(path).lockedUntil(row.counter(path), at).nonEmpty)

  /** Judges a password against the row under its owner's lock and persists the password counter: a failure is counted
    * and returned as a value; a success clears the counter. `verified` is whether the password was found to be the
    * row's: a sign-in passes the result it holds, a signed-in caller's proof asks for it here (`verifyPassword`), and
    * it is asked only once the lock was judged, so a proof during the lock needs no derivation.
    */
  private def passwordProof(row: StoredImperativeUser, verified: => Boolean, wrong: AccountRejection, at: Instant): Checked[StoredImperativeUser] =
    LockSchedule.Password.retryAfter(row.passwordFailures, at) match {
      case Some(wait) => Left(refuse(RateLimited(wait)))
      case None if verified =>
        Right(if (row.passwordFailures == FailureCounter.Clear) row else store(row.copy(passwordFailures = FailureCounter.Clear), at))
      case None =>
        val counted = store(row.copy(passwordFailures = LockSchedule.Password.failed(row.passwordFailures, at)), at)
        Left(Rejected(wrong, lockStarted(counted, FailurePath.Password, at)))
    }
  /** Checks a code against the stored secret and yields the accepted step, which the caller must store.
    * A failure is counted on `path` and returned as a value; a success deliberately clears nothing.
    */
  private def codeProof(active: ImperativeSettings, row: StoredImperativeUser, code: String, path: FailurePath,
    wrong: AccountRejection, at: Instant): Checked[Long] = {
    val schedule = LockSchedule.of(path)
    schedule.retryAfter(row.counter(path), at) match {
      case Some(wait) => Left(refuse(RateLimited(wait)))
      case None => opened(active, row) match {
        case None => Left(refuse(Unavailable))
        case Some(secret) => verifyCode(secret, code, at, row.totpLastStep).toRight {
          val counted = store(row.withCounter(path, schedule.failed(row.counter(path), at)), at)
          Rejected(wrong, lockStarted(counted, path, at))
        }
      }
    }
  }
  /** Pure: the submitter holds the secret it wants stored. */
  private def secretProof(totpSecret: String, totpCode: String, at: Instant): Checked[(Array[Byte], Long)] =
    Totp.decodeSecret(totpSecret).filter(_ => validTotpCode(totpCode)) match {
      case None => Left(refuse(Invalid))
      case Some(secret) => Totp.verify(secret, totpCode, at, ImperativeAccounts.NoStep) match {
        case Totp.Verdict.Accepted(step) => Right((secret, step))
        case Totp.Verdict.Rejected => Left(refuse(TotpMismatch))
      }
    }
  /** Pure: shapes, then password policy, then the TOTP proof. */
  private def newCredentials(credentials: NewCredentials, username: String, email: Option[String], at: Instant): Checked[(Array[Byte], Long)] =
    if (Totp.decodeSecret(credentials.totpSecret).isEmpty || !validTotpCode(credentials.totpCode)) Left(refuse(Invalid))
    else if (!validPassword(credentials.password, username, email)) Left(refuse(WeakPassword))
    else secretProof(credentials.totpSecret, credentials.totpCode, at)

  // ---- namespace ----

  /** Design §4.1.3 rules 2 and 3: a currently declared id or login, or a retained historical identity. */
  private def claimed(name: String): Boolean = declared.claims(name) || history.retained(name)
  private def reserved(active: ImperativeSettings, name: String): Boolean = ReservedUsernames(name) || active.reservedUsernames(name)
  private def created(active: ImperativeSettings, id: String, email: String, hash: String, secret: Array[Byte], step: Long,
    requireTotp: Boolean, status: AccountStatus, via: CreatedVia, by: Option[String], at: Instant): StoredImperativeUser =
    StoredImperativeUser(id, status, email, hash, active.vault.seal(id, secret), step, requireTotp, false,
      FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, at, via, by, None, None, at, at)

  // ---- the accounts without credentials of their own that nobody can sign in to ----

  /** Why nobody can sign in to an account without credentials of its own. `by`: the identity whose row binds it and
    * the declared user that configuration assigns that identity to; none for an account that no identity row binds. */
  private final case class Superseded(by: Option[(IdentityKey, String)])
  private var changed = Vector.empty[Reconciled]
  /** The accounts that reconciliations changed in this unit of work, in their order. The caller reads it with the
    * result of its operation, a refusal too, and tells of them once the unit committed. */
  def reconciled: Vector[Reconciled] = changed

  /** What one operation reads to judge accounts without credentials of their own, under the directory's exclusion
    * and each when it is first asked: the identity rows, the imperative rows by id, the enrollments. */
  private final class Rows(active: ImperativeSettings) {
    lazy val identities: Vector[StoredIdentity] = repository.identities
    lazy val users: Vector[StoredImperativeUser] = repository.users.sortBy(_.id)
    lazy val enrollments: Vector[StoredEnrollment] = repository.enrollments
    def binding(row: StoredImperativeUser): Vector[StoredIdentity] = identities.filter(ImperativeAccounts.binds(_, row))
    /** Of the rows and the configuration, in every unit: no store records it. */
    def superseded(row: StoredImperativeUser): Option[Superseded] = if (row.ownCredentials) None else binding(row) match {
      case Vector() => Some(Superseded(None))
      case bound => bound.flatMap(identity => active.sso.flatMap(_.declared.get(identity.key)).map(identity.key -> _)).headOption.map(by => Superseded(Some(by)))
    }
    /** Made as an application, and its identity vouched for here once only: every sign-in that reaches the rows
      * writes `checkedAt`, and only such a sign-in gives the account a session. */
    private def neverSignedIn(row: StoredImperativeUser): Boolean = binding(row) match {
      case Vector(only) => only.outcome == RuleOutcome.Review && only.checkedAt == only.createdAt
      case _ => false
    }
    /** Whether deleting the account loses its row alone: the store holds no session and no token of it; no account
      * names it as approver or creator and no enrollment as creator; and either the rows show that nobody ever
      * signed in to it, or the service retains nothing under its name. */
    def unused(row: StoredImperativeUser): Boolean =
      !sessions.holds(row.id) && !users.exists(other => other.approvedBy.contains(row.id) || other.createdBy.contains(row.id)) &&
        !enrollments.exists(_.createdBy == row.id) && (neverSignedIn(row) || !history.retained(row.id))
    /** What a whole reconciliation has to change, in the order of the names: the superseded and the stranded
      * accounts that are not at rest, which is disabled and without the administrator flag. */
    def targets: Vector[(StoredImperativeUser, Superseded)] =
      users.filter(row => row.status != AccountStatus.Disabled || row.admin).flatMap(row => superseded(row).map(row -> _))
  }

  /** The reconciliation of one superseded or stranded account, under the directory's exclusion and its owner's, which
    * the caller took in the one call of its operation. The row is read again under them and judged on that reading:
    * a unit that holds the owner's exclusion alone may have written it since. An application is deleted. An active
    * account is deleted when it is superseded and unused; otherwise it is disabled, without the administrator flag,
    * its sessions and its tokens. A stranded one is never deleted: it is known by a row that is not there. A disabled
    * account loses the administrator flag and nothing else, and is not deleted either: whether an account is deleted
    * is decided once, when it could still act. The answer is the row as it is left, none for one that was deleted. */
  private def reconcile(id: String, why: Superseded, rows: Rows, at: Instant): Option[StoredImperativeUser] = {
    val row = repository.user(id).getOrElse(throw AccountFailure("unavailable"))
    def noted(action: ReconciledAction): Unit = changed :+= Reconciled(row.id, action, why.by.map(_._1.provider), why.by.map(_._2))
    row.status match {
      case AccountStatus.Disabled if !row.admin => Some(row)
      case AccountStatus.Disabled =>
        val plain = store(row.copy(admin = false), at)
        sessions.adminChanged(row.id)
        noted(ReconciledAction.AdminRevoked)
        Some(plain)
      case AccountStatus.Active if why.by.isEmpty || !rows.unused(row) =>
        val disabled = disable(row.copy(admin = false), rows.enrollments, at)
        if (row.admin) sessions.adminChanged(row.id)
        noted(ReconciledAction.Disabled)
        Some(disabled)
      case _ =>
        remove(row, rows)
        noted(ReconciledAction.Deleted)
        None
    }
  }
  /** One unit of a whole reconciliation over accounts whose owners' exclusion the caller holds: what it changed. */
  private def reconcile(found: Vector[(StoredImperativeUser, Superseded)], rows: Rows, at: Instant): Vector[Reconciled] = {
    val before = changed.size
    found.foreach((row, why) => reconcile(row.id, why, rows, at))
    changed.drop(before)
  }
  /** The whole reconciliation for a caller that is nobody: at a start and at a reload, in units of its own. Under the
    * directory's exclusion it finds the accounts to change (`Rows.targets`), takes the exclusion of their owners in
    * one call and reconciles at most `ReconciledPerUnit` of them. The answer is whether more are left, for another
    * unit. A store with none costs the two reads that find them: no owner's exclusion and no write. With the master
    * switch off it does nothing. It derives nothing and calls nothing outside the store. */
  def reconcileIdentities(): Boolean = settings.exists { active =>
    repository.lockDirectory()
    val rows = new Rows(active)
    val (found, left) = rows.targets.splitAt(ImperativeAccounts.ReconciledPerUnit)
    if (found.nonEmpty) {
      acquireOwners(None, None, found.map(_._1.id))
      reconcile(found, rows, now)
    }
    left.nonEmpty
  }
  /** A disabling, under the owner's exclusion: the row; the owner's sessions and tokens; the enrollments of the
    * name; then the service is told. */
  private def disable(row: StoredImperativeUser, enrollments: => Vector[StoredEnrollment], at: Instant): StoredImperativeUser = {
    val disabled = store(row.copy(status = AccountStatus.Disabled), at)
    sessions.revokeSessions(row.id, None)
    sessions.revokeTokens(row.id)
    enrollments.filter(_.username == row.id).foreach(pending => repository.deleteEnrollment(pending.id))
    sessions.updated(accountUser(disabled))
    disabled
  }
  /** Removes an account, under the directory's exclusion and its owner's. Of an account that was active the service
    * is told first, as of a disabling, so that what mirrors the account ends before the row is gone; an application
    * was never told to it. Then the enrollments of the name, every identity row that names the account, and the row,
    * which is not written before. */
  private def remove(row: StoredImperativeUser, rows: Rows): Unit = {
    val application = row.status == AccountStatus.Pending
    if (!application) {
      sessions.revokeSessions(row.id, None)
      sessions.revokeTokens(row.id)
      sessions.updated(accountUser(row.copy(status = AccountStatus.Disabled)))
    }
    rows.enrollments.filter(_.username == row.id).foreach(pending => repository.deleteEnrollment(pending.id))
    rows.identities.filter(_.account.contains(row.id)).foreach(identity => repository.deleteIdentity(identity.key))
    if (application) repository.deleteUser(row.id) else repository.removeUser(row.id)
  }
  /** The declared user whose id or login the derived name of an account without credentials of its own had to avoid:
    * the first, in the order of the declared directory, with an id or a login of which, lower-cased in ASCII and of
    * the form of a username, the account's name is a candidate with a suffix (`ProviderUsername.candidates`). It is
    * said of the account's name, which never changes, and not of what a provider reports. */
  private def namesake(row: StoredImperativeUser): Option[String] = if (row.ownCredentials) None else declared.users.find { user =>
    (user.id +: user.login.toVector).map(fold).filter(validUsername)
      .exists(name => ProviderUsername.candidates(name).exists(candidate => candidate != name && candidate == row.id))
  }.map(_.id)

  // ---- unauthenticated operations ----

  /** One transaction: the row and, without approval, the projection and the session commit together. */
  def signup(username: String, email: String, credentials: NewCredentials, previous: Option[String]): AccountOutcome[SignupResult] = whenOn { active =>
    if (!active.signup) refuse(NotFound)
    else if (!validUsername(username) || !validEmail(email)) refuse(Invalid)
    else newCredentials(credentials, username, Some(email), now) match {
      case Left(rejected) => rejected
      case Right((secret, step)) =>
        val hash = hashPassword(credentials.password)
        acquire(directory = true, None, previous.filterNot(_ => active.requireApproval), Vector(username))
        val at = now
        repository.deleteExpiredEnrollments(at)
        if (reserved(active, username) || claimed(username) || repository.user(username).nonEmpty ||
            repository.enrollments.exists(row => row.username == username && row.kind == EnrollmentKind.Invite)) refuse(UsernameUnavailable)
        else if (repository.users.size >= math.min(active.maxUsers, HardUserCeiling)) refuse(Forbidden)
        else {
          val status = if (active.requireApproval) AccountStatus.Pending else AccountStatus.Active
          val row = created(active, username, email, hash, secret, step, credentials.requireTotp, status, CreatedVia.Signup, None, at)
          repository.insertUser(row)
          if (active.requireApproval) Completed(SignupResult.Pending)
          else {
            sessions.activated(accountUser(row))
            Completed(SignupResult.Active(establish(row, previous)))
          }
        }
    }
  }

  /** Imperative login. A declared login, or the master switch being off, is `NotImperative`. */
  def login(loginName: String, password: String, totp: Option[String], previous: Option[String]): LoginDecision = settings match {
    case Some(active) if !declared.hasLogin(loginName) => LoginDecision.Imperative(imperativeLogin(active, loginName, password, totp, previous))
    case _ => LoginDecision.NotImperative
  }
  private def imperativeLogin(active: ImperativeSettings, loginName: String, password: String, totp: Option[String],
    previous: Option[String]): AccountOutcome[SignedIn] = {
    val name = fold(loginName)
    /** The answer of a name without an account, and of every attempt refused whatever its password: one derivation
      * whose result is discarded. The check this attempt already made stands for it, whatever it was made against (the
      * account's hash, when its lock started or the account ceased to stand after the check) and whether or not the
      * service refused the password then as it does now; an attempt that made none is verified against the dummy hash
      * (`Derived.discarded`). */
    def unknown: Rejected = {
      derived.discarded(password)
      refuse(Unauthorized)
    }
    if (loginName.isEmpty || loginName.length > LoginMaximumLength || password.isEmpty || password.length > PasswordMaximumLength) refuse(Invalid)
    else if (!validUsername(name)) unknown
    else {
      acquire(directory = false, None, previous, Vector(name))
      val at = now
      // An account without credentials of its own is a name without an account here, whatever its hash.
      repository.user(name).filter(row => row.status != AccountStatus.Disabled && row.ownCredentials) match {
        case None => unknown
        case Some(row) if LockSchedule.Password.retryAfter(row.passwordFailures, at).nonEmpty =>
          totp.fold[AccountOutcome[SignedIn]](unknown)(code => lockedLogin(active, row, password, code, previous, at))
        case Some(row) => derived.attempted(password, row.passwordHash) match {
          // No check the attempt made answers, and none is made (rule 2 of `Derived`). It was verified against the
          // dummy hash, as an attempt to be refused, and no lock holds now (the lock ended, or the account came to
          // stand, after the check); or against this hash under the other refusal (its password ceased or came to be
          // one the service refuses after the check). It is refused as it was verified, no factor judged, nothing
          // counted, and it writes what an attempt writes that is decided in the lock without being judged: the row
          // unchanged with a code and nothing without one.
          case None =>
            totp.foreach(_ => store(row, at))
            refuse(Unauthorized)
          case Some(rightPassword) => passwordProof(row, rightPassword, Unauthorized, at) match {
            case Left(rejected) => rejected
            case Right(proven) if proven.status == AccountStatus.Pending => refuse(PendingApproval)
            case Right(proven) if !proven.totpRequired => Completed(establish(proven, previous))
            case Right(proven) => totp match {
              case None => refuse(TotpRequired)
              case Some(code) => codeProof(active, proven, code, FailurePath.Totp, Unauthorized, at) match {
                case Left(rejected) => rejected
                case Right(step) => Completed(establish(store(proven.copy(totpLastStep = step), at), previous))
              }
            }
          }
        }
      }
    }
  }

  /** A sign-in with a code while the row's password lock holds: exactly one derivation and exactly one write of the
    * row, whatever the factors, the code counter or the vault, whatever lock started or ended since the attempt was
    * verified and whether or not the service refuses its password as it did then, so that none of them shows in the
    * attempt's cost. Neither factor is judged while the code counter is locked or the secret cannot be opened: the
    * result is discarded (the check the attempt already made stands for it, the dummy hash for an attempt that made
    * none) and the row is written unchanged. Neither is judged for an attempt that finds the code counter free and the
    * secret open and holds no check that answers (`Derived.attempted`): one that was verified against the dummy hash,
    * as an attempt to be refused, or against the row's hash under the other refusal, its password having ceased or
    * come to be one the service refuses since. The row is written unchanged, nothing is counted, no step is spent.
    * Every refusal is `Unauthorized`, the unknown account's answer too. The derivation is asked for before anything is
    * written, so the unit that ends for want of it writes nothing, whatever the factors. The opened secret is zeroed
    * on every path.
    */
  private def lockedLogin(active: ImperativeSettings, row: StoredImperativeUser, password: String, code: String,
    previous: Option[String], at: Instant): AccountOutcome[SignedIn] =
    (if (LockSchedule.Totp.retryAfter(row.totpFailures, at).nonEmpty) None else opened(active, row)) match {
      case None =>
        derived.discarded(password)
        store(row, at)
        refuse(Unauthorized)
      case Some(secret) =>
        try derived.attempted(password, row.passwordHash) match {
          case None =>
            store(row, at)
            refuse(Unauthorized)
          // Exactly one right factor counts once on the code counter (5 failures, then 15 minutes doubling): neither the
          // authenticator nor the password alone buys uncounted guesses at the other. Both wrong count nothing, so a
          // stranger cannot lock the code counter and with it this way in.
          case Some(rightPassword) => (rightPassword, verifyCode(secret, code, at, row.totpLastStep)) match {
            case (true, Some(step)) =>
              val cleared = store(row.copy(passwordFailures = FailureCounter.Clear, totpLastStep = step), at)
              if (cleared.status == AccountStatus.Pending) refuse(PendingApproval) else Completed(establish(cleared, previous))
            case (false, None) =>
              store(row, at)
              refuse(Unauthorized)
            case _ =>
              val counted = store(row.withCounter(FailurePath.Totp, LockSchedule.Totp.failed(row.totpFailures, at)), at)
              Rejected(Unauthorized, lockStarted(counted, FailurePath.Totp, at))
          }
        } finally java.util.Arrays.fill(secret, 0.toByte)
    }

  /** Username, current TOTP code and a new password. Its failures count on the recovery counter only. */
  def recover(username: String, totp: String, password: String, previous: Option[String]): AccountOutcome[SignedIn] = whenOn { active =>
    val name = fold(username)
    def unknown: Rejected = {
      verifyCode(new Array[Byte](Totp.SecretBytes), totp, now, ImperativeAccounts.NoStep)
      refuse(Unauthorized)
    }
    if (!validPassword(password, name, None)) refuse(WeakPassword)
    else if (!validUsername(name)) unknown
    else {
      acquire(directory = false, None, previous, Vector(name))
      val at = now
      repository.user(name).filter(_.status == AccountStatus.Active) match {
        case None => unknown
        case Some(row) if LockSchedule.Recovery.retryAfter(row.recoveryFailures, at).nonEmpty => unknown
        case Some(row) => codeProof(active, row, totp, FailurePath.Recovery, Unauthorized, at) match {
          case Left(rejected) => rejected
          case Right(_) if password.equalsIgnoreCase(row.email) => refuse(WeakPassword)
          case Right(step) =>
            val recovered = store(row.copy(passwordHash = hashPassword(password), totpLastStep = step, passwordFailures = FailureCounter.Clear,
              totpFailures = FailureCounter.Clear, recoveryFailures = FailureCounter.Clear, credentialsAt = at), at)
            sessions.revokeSessions(row.id, None)
            sessions.updated(accountUser(recovered))
            Completed(establish(recovered, previous))
        }
      }
    }
  }

  // ---- provider sign-in ----

  private def label(active: ImperativeSettings, provider: ProviderName): String =
    active.sso.flatMap(_.providers.find(_.name == provider)).fold(provider.value)(_.label)
  private def listedIdentity(active: ImperativeSettings, row: StoredIdentity): ListedIdentity =
    ListedIdentity(row.key, label(active, row.key.provider), row.login, row.name, row.email, Some(row.checkedAt), Some(row.outcome), row.rule)
  /** The identities that configuration assigns to a declared user, in the order of their keys, each with the values
    * of its row where one is stored. */
  private def assigned(active: ImperativeSettings, userId: String, rows: Vector[StoredIdentity]): Vector[ListedIdentity] =
    active.sso.toVector.flatMap(_.declared.collect { case (key, `userId`) => key }).sortBy(key => (key.provider.value, key.scope, key.subject)).map { key =>
      rows.find(_.key == key).fold(ListedIdentity(key, label(active, key.provider), None, None, None, None, None, None))(listedIdentity(active, _))
    }
  /** Where an account stands by the identity row of the latest check among `rows`. */
  private def standing(rows: Vector[StoredIdentity], approved: Boolean): Option[SignInStanding] = rows.maxByOption(_.checkedAt).map(_.outcome).map {
    case RuleOutcome.Admit => SignInStanding.Admitted
    case RuleOutcome.Review => if (approved) SignInStanding.Approved else SignInStanding.Waiting
    case RuleOutcome.Deny => SignInStanding.Denied
  }
  /** The imperative row that an identity row binds (`ImperativeAccounts.binds`). */
  private def bound(identity: StoredIdentity): Option[StoredImperativeUser] =
    identity.account.flatMap(repository.user).filter(ImperativeAccounts.binds(identity, _))
  /** The identity row of a sign-in that leaves its identity with an owner: what the provider reported, the judgement
    * and the instant of this check. `createdAt` is what binds the row to an account's. */
  private def vouched(identity: ExternalIdentity, account: Option[String], judgement: Judgement, createdAt: Instant, at: Instant): Unit =
    repository.putIdentity(StoredIdentity(identity.key, account, identity.display.login, identity.display.name, identity.display.email, judgement.outcome,
      judgement.rule.map(_.value), createdAt, at))
  private def establishEnding(user: AccountUser, previous: Option[String], sso: ExternalSignIn): SignedIn =
    SignedIn(user, sessions.establishEnding(user, previous, sso.sessionLifetime))

  /** The sign-in of an identity that a provider vouched for. The caller made the provider's calls and every check of
    * its answers before this unit of work: nothing is derived here (the operation asks nothing of `derived`) and
    * nothing outside the store is called. One unit decides and writes, on the configuration this unit reads.
    *
    * With the master switch off, provider sign-in off, the identity's provider absent or switched off, or built from
    * something else than `builtFrom` (a reload replaced it while it was asked): `not-found`, and nothing is read or
    * written. Otherwise, under the directory's exclusion, the owner of the identity is the declared user that
    * configuration assigns it to; else the imperative account that its row binds (`ImperativeAccounts.binds`); else
    * nobody. For every owner but a declared user the admission rules are judged, on what the provider asserts now:
    * nothing of an earlier judgement is used, and no judgement reads or sets the administrator flag. Then the owners'
    * exclusion is taken in the one call of the operation, and:
    *
    *  - a declared user that can hold a session is signed in, after the account that the identity's row binds was
    *    reconciled (`reconcile`); one that cannot is `Refused(Disabled)`, and nothing is written;
    *  - a disabled account is `Refused(Disabled)`; an account that the rules deny is `Refused(Denied)`;
    *  - an active account is signed in when the rules admit it, or send it to review and an administrator's approval
    *    is stored on it; sent to review without one it is `Waiting`;
    *  - a waiting application is activated and signed in when the rules admit it, unless configuration or retained
    *    data has claimed its name since: then it is deleted with its identity row (`Superseded`), and the next
    *    sign-in is a first one. Sent to review it stays `Waiting`;
    *  - for nobody the rules decide whether an account is made: none when they deny (`Refused(Denied)`), when the cap
    *    of rows is reached (`Refused(Full)`) or no candidate username is free (`Refused(NoName)`); an active account
    *    with a session when they admit; an application when a rule sends to review, or `otherwise` does and
    *    `applications` says that the window of such applications has room, and `Deferred` when it has none.
    *
    * An account made here has no credentials of its own. Every session made here ends `sessionLifetime` after it was
    * made, by the store's clock. The identity row is written, with what the provider reported, the judgement and the
    * instant of this unit, in every case that leaves the identity with an owner; a sign-in that leaves it with nobody
    * writes none. The row of a declared user's sign-in keeps binding an account that the reconciliation kept, and
    * names no account otherwise: no other write leaves a row without an account. The three failure counters are
    * neither read nor written, and no lock schedule is judged. */
  def providerSignIn(identity: ExternalIdentity, builtFrom: ProviderFingerprint, previous: Option[String], applications: Boolean): AccountOutcome[ProviderSignIn] = whenOn { active =>
    active.sso.filter(_.providers.find(_.name == identity.key.provider).exists(provider => provider.enabled && provider.fingerprint == builtFrom)) match {
      case None => refuse(NotFound)
      case Some(sso) =>
        repository.lockDirectory()
        val row = repository.identity(identity.key)
        Completed(sso.declared.get(identity.key) match {
          case Some(userId) => declaredSignIn(active, sso, identity, row, userId, previous)
          case None =>
            val judgement = Admission.judge(sso.rules, sso.otherwise, identity)
            row.flatMap(bound) match {
              case Some(account) => accountSignIn(sso, identity, judgement, account.id, previous)
              case None => firstSignIn(active, sso, identity, judgement, previous, applications)
            }
        })
    }
  }
  /** Configuration decides over a row: the sign-in is the declared user's, and the account that the row binds is
    * superseded by that user and reconciled first. The rules are not judged: the declaration is the admission. */
  private def declaredSignIn(active: ImperativeSettings, sso: ExternalSignIn, identity: ExternalIdentity, row: Option[StoredIdentity], userId: String,
    previous: Option[String]): ProviderSignIn = {
    val account = row.flatMap(bound).map(_.id)
    acquireOwners(None, previous, Vector(userId) ++ account)
    val at = now
    declared.user(userId).filter(user => user.enabled && user.userType == "human" && user.login.nonEmpty && user.passwordHash.nonEmpty) match {
      case None => ProviderSignIn.Refused(SignInRefusal.Disabled, Some(userId))
      case Some(user) =>
        val kept = account.flatMap(reconcile(_, Superseded(Some(identity.key -> userId)), new Rows(active), at))
        val signedIn = establishEnding(user, previous, sso)
        kept match {
          // The row keeps binding an account that was kept: it is what says which declared user superseded it.
          case Some(left) => vouched(identity, Some(left.id), Judgement(RuleOutcome.Admit, None), left.createdAt, at)
          // The instant of a row without an account is kept while the row stays one without an account.
          case None => vouched(identity, None, Judgement(RuleOutcome.Admit, None), row.filter(_.account.isEmpty).fold(at)(_.createdAt), at)
        }
        ProviderSignIn.Established(signedIn, created = false)
    }
  }
  private def accountSignIn(sso: ExternalSignIn, identity: ExternalIdentity, judgement: Judgement, id: String, previous: Option[String]): ProviderSignIn = {
    acquireOwners(None, previous, Vector(id))
    val at = now
    // Read again under its owner's exclusion: an operation that takes no directory exclusion may have written it.
    val account = repository.user(id).getOrElse(throw AccountFailure("unavailable"))
    def recorded(): Unit = vouched(identity, Some(account.id), judgement, account.createdAt, at)
    def waiting: ProviderSignIn = ProviderSignIn.Waiting(account.id, created = false, byRule = judgement.rule.nonEmpty)
    if (account.status == AccountStatus.Disabled) { recorded(); ProviderSignIn.Refused(SignInRefusal.Disabled, Some(account.id)) }
    else judgement.outcome match {
      case RuleOutcome.Deny => recorded(); ProviderSignIn.Refused(SignInRefusal.Denied, Some(account.id))
      case RuleOutcome.Review if account.status == AccountStatus.Pending || account.approvedBy.isEmpty => recorded(); waiting
      case _ if account.status == AccountStatus.Active =>
        recorded()
        ProviderSignIn.Established(establishEnding(accountUser(account), previous, sso), created = false)
      // A waiting application that a rule admits: the name is judged again, as an approval judges it.
      case _ if claimed(account.id) =>
        discard(account)
        ProviderSignIn.Superseded
      case _ =>
        val activated = accountUser(store(account.copy(status = AccountStatus.Active), at))
        sessions.activated(activated)
        recorded()
        ProviderSignIn.Established(establishEnding(activated, previous, sso), created = false)
    }
  }
  /** The username of a first sign-in: the first candidate of what the provider reported that no rule of the name
    * space makes unavailable, judged as a sign-up judges its name. */
  private def freeUsername(active: ImperativeSettings, identity: ExternalIdentity, taken: Set[String], at: Instant): Option[String] = {
    repository.deleteExpiredEnrollments(at)
    val invited = repository.enrollments.filter(_.kind == EnrollmentKind.Invite).map(_.username).toSet
    ProviderUsername.candidates(ProviderUsername.base(identity.display)).find(name => !(reserved(active, name) || claimed(name) || taken(name) || invited(name)))
  }
  private def firstSignIn(active: ImperativeSettings, sso: ExternalSignIn, identity: ExternalIdentity, judgement: Judgement, previous: Option[String],
    applications: Boolean): ProviderSignIn = {
    val at = now
    def refused(refusal: SignInRefusal): Either[ProviderSignIn, String] = Left(ProviderSignIn.Refused(refusal, None))
    val decided: Either[ProviderSignIn, String] =
      if (judgement.outcome == RuleOutcome.Deny) refused(SignInRefusal.Denied)
      else {
        val rows = repository.users
        if (rows.size >= math.min(active.maxUsers, HardUserCeiling)) refused(SignInRefusal.Full)
        else freeUsername(active, identity, rows.map(_.id).toSet, at) match {
          case None => refused(SignInRefusal.NoName)
          // An application that no rule names passes the window of such applications, which the caller keeps.
          case Some(_) if judgement.outcome == RuleOutcome.Review && judgement.rule.isEmpty && !applications => Left(ProviderSignIn.Deferred)
          case Some(username) => Right(username)
        }
      }
    acquireOwners(None, previous, decided.toOption.toVector)
    decided.fold(refusal => refusal, { username =>
      val status = if (judgement.outcome == RuleOutcome.Admit) AccountStatus.Active else AccountStatus.Pending
      val email = identity.display.email.filter(validEmail).getOrElse(UnreportedEmail)
      val secret = new Array[Byte](Totp.SecretBytes)
      new SecureRandom().nextBytes(secret)
      val row = try created(active, username, email, Password.unmatchable(), secret, ImperativeAccounts.NoAuthenticator, false, status, CreatedVia.Signup, None, at)
        finally java.util.Arrays.fill(secret, 0.toByte)
      repository.insertUser(row)
      vouched(identity, Some(row.id), judgement, row.createdAt, at)
      if (status == AccountStatus.Pending) ProviderSignIn.Waiting(row.id, created = true, byRule = judgement.rule.nonEmpty)
      else {
        val user = accountUser(row)
        sessions.activated(user)
        ProviderSignIn.Established(establishEnding(user, previous, sso), created = true)
      }
    })
  }

  // ---- enrollment: invitations follow `enrollment`, resets follow the master switch ----

  private def offered(active: ImperativeSettings, row: StoredEnrollment): Boolean = row.kind == EnrollmentKind.Reset || active.enrollment
  private def enrollment(active: ImperativeSettings, code: String, at: Instant): Option[StoredEnrollment] =
    Some(code).filter(Secrets.canonical).flatMap(value => repository.enrollmentByDigest(Secrets.digest(value)))
      .filter(row => offered(active, row) && row.expiresAt.isAfter(at))
  private def listed(row: StoredEnrollment): ListedEnrollment =
    ListedEnrollment(row.id, row.username, row.kind, row.createdBy, row.createdAt, row.expiresAt)
  /** Create-or-replace under the directory lock: the previous code for the username stops working. */
  private def issue(active: ImperativeSettings, username: String, kind: EnrollmentKind, by: String, at: Instant): IssuedEnrollment = {
    val code = Secrets.generate()
    val row = StoredEnrollment("enrollment-" + UUID.randomUUID().toString, Secrets.digest(code), username, kind, by, at, at.plus(active.enrollmentTtl))
    repository.putEnrollment(row)
    IssuedEnrollment(listed(row), code)
  }

  private def emailFits(kind: EnrollmentKind, email: Option[String]): Boolean = kind match {
    case EnrollmentKind.Invite => email.exists(validEmail)
    case EnrollmentKind.Reset => email.isEmpty
  }

  def inspectEnrollment(code: String): AccountOutcome[EnrollmentInfo] = whenOn { active =>
    acquire(directory = true, None, None, Vector.empty)
    val at = now
    repository.deleteExpiredEnrollments(at)
    enrollment(active, code, at).fold[AccountOutcome[EnrollmentInfo]](refuse(NotFound))(row => Completed(EnrollmentInfo(row.username, row.kind, row.expiresAt)))
  }

  /** `email` is required for an invitation and forbidden for a reset. The account is active at once. */
  def redeemEnrollment(code: String, email: Option[String], credentials: NewCredentials, previous: Option[String]): AccountOutcome[SignedIn] = whenOn { active =>
    repository.lockDirectory()
    val at = now
    repository.deleteExpiredEnrollments(at)
    enrollment(active, code, at) match {
      case None => refuse(NotFound)
      case Some(row) if !emailFits(row.kind, email) => refuse(Invalid)
      case Some(row) => newCredentials(credentials, row.username, email, at) match {
        case Left(rejected) => rejected
        case Right((secret, step)) =>
          // The hash is asked for under the directory's exclusion, once a live code was found: only the holder of a live
          // code causes the derivation.
          val hash = hashPassword(credentials.password)
          acquireOwners(None, previous, Vector(row.username))
          email match {
            case Some(address) => redeemInvitation(active, row, address, hash, secret, step, credentials.requireTotp, previous, at)
            case None => redeemReset(active, row, credentials, hash, secret, step, previous, at)
          }
      }
    }
  }
  private def redeemInvitation(active: ImperativeSettings, invitation: StoredEnrollment, email: String, hash: String, secret: Array[Byte],
    step: Long, requireTotp: Boolean, previous: Option[String], at: Instant): AccountOutcome[SignedIn] =
    if (claimed(invitation.username) || repository.user(invitation.username).nonEmpty) refuse(UsernameUnavailable)
    else if (repository.users.size >= HardUserCeiling) refuse(Forbidden)
    else {
      val row = created(active, invitation.username, email, hash, secret, step, requireTotp, AccountStatus.Active,
        CreatedVia.Enrollment, Some(invitation.createdBy), at)
      repository.insertUser(row)
      repository.deleteEnrollment(invitation.id)
      sessions.activated(accountUser(row))
      Completed(establish(row, previous))
    }
  /** Replaces password and TOTP secret; keeps e-mail, admin flag and issued tokens. */
  private def redeemReset(active: ImperativeSettings, reset: StoredEnrollment, credentials: NewCredentials, hash: String, secret: Array[Byte],
    step: Long, previous: Option[String], at: Instant): AccountOutcome[SignedIn] =
    // A reset of an account without credentials of its own (one that a release before issued) is not redeemed.
    repository.user(reset.username).filter(row => row.status == AccountStatus.Active && row.ownCredentials) match {
      case None => refuse(NotFound)
      case Some(row) if credentials.password.equalsIgnoreCase(row.email) => refuse(WeakPassword)
      case Some(row) =>
        val replaced = store(row.copy(passwordHash = hash, totp = active.vault.seal(row.id, secret), totpLastStep = math.max(row.totpLastStep, step),
          totpRequired = credentials.requireTotp, passwordFailures = FailureCounter.Clear, totpFailures = FailureCounter.Clear,
          recoveryFailures = FailureCounter.Clear, credentialsAt = at), at)
        repository.deleteEnrollment(reset.id)
        sessions.revokeSessions(row.id, None)
        sessions.updated(accountUser(replaced))
        Completed(establish(replaced, previous))
    }

  // ---- authenticated operations: a live browser session, revalidated under its owner's lock ----

  private def withLiveActor[A](session: AccountCredential, directory: Boolean, targets: => Vector[String])(
    body: (Actor, Instant) => AccountOutcome[A]): AccountOutcome[A] = {
    if (!session.browser) refuse(Forbidden)
    else {
      acquire(directory, Some(session.userId), None, targets)
      val actor = if (!sessions.live(session)) None else enabledActor(session.userId)
      actor.fold[AccountOutcome[A]](refuse(Unauthorized))(found => body(found, now))
    }
  }
  /** An enabled declared user, or an active imperative user while the master switch is on, with its effective admin flag. */
  private def enabledActor(userId: String): Option[Actor] = declared.user(userId) match {
    case Some(user) => Option.when(user.enabled)(Actor(user, None, declared.admins(user.id)))
    case None => settings.flatMap(_ => repository.user(userId)).filter(_.status == AccountStatus.Active)
      .map(row => Actor(accountUser(row), Some(row), row.admin))
  }
  /** The effective admin flag of an account, by the rule of the authenticated operations: the declared flag of an
    * enabled declared user, or the flag of an active imperative user while the master switch is on; false for anyone
    * else. A read in the caller's transaction, without locks; whether a session of the account is live is the caller's. */
  def administrator(userId: String): Boolean = enabledActor(userId).exists(_.admin)
  private def authenticated[A](session: AccountCredential, directory: Boolean, targets: => Vector[String])(
    body: (ImperativeSettings, Actor, Instant) => AccountOutcome[A]): AccountOutcome[A] = whenOn { active =>
    withLiveActor(session, directory, targets)((actor, at) => body(active, actor, at))
  }
  /** Self-service applies to active imperative users only; a declarative session is `forbidden`. */
  private def selfService[A](session: AccountCredential)(body: (ImperativeSettings, StoredImperativeUser, Instant) => AccountOutcome[A]): AccountOutcome[A] =
    authenticated(session, directory = false, Vector.empty)((active, actor, at) => actor.row.fold[AccountOutcome[A]](refuse(Forbidden))(row => body(active, row, at)))
  /** Effective admin = declarative flag or the flag of an active imperative row, read inside this transaction. */
  private def administered[A](session: AccountCredential, directory: Boolean, targets: => Vector[String])(
    body: (ImperativeSettings, Actor, Instant) => AccountOutcome[A]): AccountOutcome[A] =
    authenticated(session, directory, targets) { (active, actor, at) =>
      if (!actor.admin) refuse(Forbidden)
      else {
        if (directory) repository.deleteExpiredEnrollments(at)
        body(active, actor, at)
      }
    }
  private def totpState(active: ImperativeSettings, row: StoredImperativeUser): TotpState = opened(active, row) match {
    case Some(secret) => java.util.Arrays.fill(secret, 0.toByte); TotpState.Ok
    case None => TotpState.Unavailable
  }

  def profile(session: AccountCredential): AccountOutcome[AccountProfile] = authenticated(session, directory = false, Vector.empty) { (active, actor, _) =>
    val rows = repository.identities
    val identities = actor.row.fold(assigned(active, actor.user.id, rows))(row => rows.filter(ImperativeAccounts.binds(_, row)).map(listedIdentity(active, _)))
    Completed(AccountProfile(actor.user, actor.admin, actor.row.map(row => ProfileDetails(row.email, row.ownCredentials && row.totpRequired,
      if (row.ownCredentials) totpState(active, row) else TotpState.Absent, row.ownCredentials)), identities))
  }

  def changeEmail(session: AccountCredential, email: String): AccountOutcome[Unit] = selfService(session) { (_, row, at) =>
    if (!validEmail(email)) refuse(Invalid)
    else {
      store(row.copy(email = email), at)
      Completed(())
    }
  }

  /** Deletes every session of the account and answers with a fresh one for the caller. */
  def changePassword(session: AccountCredential, currentPassword: String, newPassword: String): AccountOutcome[SignedIn] = selfService(session) { (_, row, at) =>
    if (!row.ownCredentials) refuse(ProofRejected)
    else if (!validPassword(newPassword, row.id, Some(row.email))) refuse(WeakPassword)
    else passwordProof(row, verifyPassword(currentPassword, row.passwordHash), ProofRejected, at) match {
      case Left(rejected) => rejected
      case Right(proven) =>
        val changed = store(proven.copy(passwordHash = hashPassword(newPassword), credentialsAt = at), at)
        sessions.revokeSessions(row.id, None)
        sessions.updated(accountUser(changed))
        Completed(establish(changed, None))
    }
  }

  /** `currentTotp` is given exactly when mandatory TOTP is on (design D23): then the secret can be replaced
    * only with a code from the current authenticator.
    */
  def replaceTotp(session: AccountCredential, currentPassword: String, totpSecret: String, totpCode: String,
    currentTotp: Option[String]): AccountOutcome[Unit] = selfService(session) { (active, row, at) =>
    if (!row.ownCredentials) refuse(ProofRejected)
    else if (row.totpRequired != currentTotp.nonEmpty) refuse(Invalid)
    else outcome(for {
      replacement <- secretProof(totpSecret, totpCode, at)
      proven <- passwordProof(row, verifyPassword(currentPassword, row.passwordHash), ProofRejected, at)
      consumed <- currentTotp.fold[Checked[Long]](Right(proven.totpLastStep))(code => codeProof(active, proven, code, FailurePath.Totp, ProofRejected, at))
    } yield {
      // Every step accepted here is spent, whichever secret it was for: the new secret may equal the old one.
      store(proven.copy(totp = active.vault.seal(row.id, replacement._1), totpLastStep = Vector(proven.totpLastStep, replacement._2, consumed).max,
        totpFailures = FailureCounter.Clear, recoveryFailures = FailureCounter.Clear, credentialsAt = at), at)
      ()
    })
  }

  /** Both directions need a current code. Turning it on deletes every other session of the account. */
  def setTotpRequired(session: AccountCredential, required: Boolean, totp: String): AccountOutcome[Unit] = selfService(session) { (active, row, at) =>
    (if (row.ownCredentials) codeProof(active, row, totp, FailurePath.Totp, ProofRejected, at) else Left(refuse(ProofRejected))) match {
      case Left(rejected) => rejected
      case Right(step) =>
        store(row.copy(totpLastStep = step, totpRequired = required), at)
        if (required) sessions.revokeSessions(row.id, Some(session))
        Completed(())
    }
  }

  // ---- indexing preferences, independent of the imperative-accounts lifecycle controls ----

  private[auth] def indexingProfile(session: AccountCredential, preferences: IndexingPreferences): AccountOutcome[IndexingAccountProfile] =
    withLiveActor(session, directory = false, Vector.empty) { (actor, _) =>
      Completed(IndexingAccountProfile(actor.user.id, actor.admin, preferences.get(actor.user.id)))
    }

  private[auth] def setIndexingChoice(session: AccountCredential, choice: IndexingChoice, policy: IndexingPolicy,
    preferences: IndexingPreferences): AccountOutcome[(IndexingAccountProfile, Boolean)] =
    withLiveActor(session, directory = false, Vector.empty) { (actor, _) =>
      val owner = actor.user.id
      preferences.lock(owner)
      val current = preferences.get(owner)
      // Inherit clears the user's exception to the operator default, not an explicit opt-in or opt-out.
      val allowed = choice.setting.fold(current.overrideChoice == IndexingChoice.Inherit)(policy.permitsOpt(_, current.overrideChoice))
      if (!allowed) refuse(Forbidden)
      else {
        val changed = current.choice != choice
        val saved = if (changed) preferences.setChoice(owner, choice) else current
        Completed((IndexingAccountProfile(owner, actor.admin, saved), changed))
      }
    }

  /** Configured humans and agents and all imperative owners that have ever been active. Neither opting out
    * nor suspending/disabling an imperative account removes it from indexing administration. */
  private[auth] def indexingUsers(session: AccountCredential, preferences: IndexingPreferences): AccountOutcome[Vector[IndexingAccountUser]] =
    withLiveActor(session, directory = true, Vector.empty) { (actor, _) =>
      if (!actor.admin) refuse(Forbidden)
      else {
        val stored = repository.users.filter(_.status != AccountStatus.Pending).sortBy(_.id).map(accountUser)
        Completed((declared.users ++ stored).map(user => IndexingAccountUser(user.id, user.displayName, preferences.get(user.id))))
      }
    }

  private[auth] def setIndexingOverride(session: AccountCredential, id: String, choice: IndexingChoice, currentPassword: String,
    preferences: IndexingPreferences): AccountOutcome[Boolean] = {
    // The exact public ID may be wider than a username (or a PostgreSQL text key for Manure). Only a
    // configured ID or an imperative username may be passed to an account lock or storage lookup.
    val targets = Vector(id).filter(target => declared.contains(target) || validUsername(target))
    withLiveActor(session, directory = true, targets) { (actor, at) =>
      if (!actor.admin) refuse(Forbidden)
      else {
        val targetExists = declared.contains(id) || (validUsername(id) && repository.user(id).exists(_.status != AccountStatus.Pending))
        if (!targetExists) refuse(NotFound)
        else outcome(freshProof(actor, currentPassword, at).map { _ =>
          preferences.lock(id)
          val changed = preferences.get(id).overrideChoice != choice
          if (changed) preferences.setOverride(id, choice)
          changed
        })
      }
    }
  }

  // ---- administration ----

  /** Design §4.6.3: the acting admin's current password, against the configured hash or the admin's own row. An
    * administrator without credentials of its own has no password to prove by, whatever its row's hash. */
  private def freshProof(actor: Actor, currentPassword: String, at: Instant): Checked[Unit] = actor.row match {
    case Some(row) if !row.ownCredentials => Left(refuse(ProofRejected))
    case Some(row) => passwordProof(row, verifyPassword(currentPassword, row.passwordHash), ProofRejected, at).map(_ => ())
    case None => Either.cond(actor.user.passwordHash.exists(verifyPassword(currentPassword, _)), (), refuse(ProofRejected))
  }
  /** Declarative accounts are immutable through the API. */
  private def target(id: String): Checked[StoredImperativeUser] =
    if (declared.contains(id)) Left(refuse(Forbidden)) else repository.user(id).toRight(refuse(NotFound))
  private def applicant(id: String): Checked[StoredImperativeUser] = target(id).filterOrElse(_.status == AccountStatus.Pending, refuse(NotFound))
  /** Flag and enabled changes: an imperative account that has been active, other than the actor. */
  private def managed(actor: Actor, id: String): Checked[StoredImperativeUser] =
    target(id).filterOrElse(row => row.id != actor.user.id && row.status != AccountStatus.Pending, refuse(Forbidden))

  /** The list, after one unit of the whole reconciliation: its accounts are found under the directory's exclusion
    * and their owners taken with the actor in the one call; it runs once the actor is found to be a live
    * administrator. A caller whose own account it ended is `unauthorized`, and the unit keeps what it did. What the
    * unit did not reach is listed as superseded with the status it has. */
  def listUsers(session: AccountCredential): AccountOutcome[Vector[ListedAccount]] = whenOn { active =>
    lazy val rows = new Rows(active)
    lazy val found = rows.targets.take(ImperativeAccounts.ReconciledPerUnit)
    administered(session, directory = true, found.map(_._1.id)) { (_, actor, at) =>
      if (reconcile(found, rows, at).exists(_.account == actor.user.id)) refuse(Unauthorized)
      else Completed(listed(active, if (found.isEmpty) rows else new Rows(active), at))
    }
  }
  private def listed(active: ImperativeSettings, rows: Rows, at: Instant): Vector[ListedAccount] = {
    val pending = rows.enrollments.map(row => row.username -> row.kind).toMap
    val identities = rows.identities
    /** The part of provider sign-in: of every account while it is configured or a row of it is stored, of none otherwise. */
    def signIn(listed: => ListedSignIn): Option[ListedSignIn] = Option.when(active.sso.nonEmpty || identities.nonEmpty)(listed)
    val configured = declared.users.map(user => ListedAccount(user.id, user.login, user.displayName, user.userType, user.origin,
      if (user.enabled) AccountStatus.Active else AccountStatus.Disabled, declared.admins(user.id), None, signIn {
        // A declared user stands admitted by a stored row of one of its identities, whatever account that row names.
        val admitted = identities.exists(row => active.sso.exists(_.declared.get(row.key).contains(user.id)))
        ListedSignIn(assigned(active, user.id, identities), Option.when(admitted)(SignInStanding.Admitted), None, None, None)
      }))
    val stored = rows.users.map { row =>
      val own = row.ownCredentials
      val locked = own && FailurePath.values.exists(path => LockSchedule.of(path).lockedUntil(row.counter(path), at).nonEmpty)
      ListedAccount(row.id, Some(row.id), row.id, "human", AccountOrigin.Imperative, row.status, row.admin, Some(ListedDetails(row.email,
        row.createdAt, row.createdVia, row.createdBy, row.approvedBy, own && row.totpRequired, if (own) totpState(active, row) else TotpState.Absent, locked,
        pending.get(row.id), own)), signIn {
        val binding = rows.binding(row)
        val superseded = rows.superseded(row)
        ListedSignIn(binding.map(listedIdentity(active, _)), if (superseded.isEmpty) standing(binding, row.approvedBy.nonEmpty) else None,
          superseded.map(why => ListedSuperseded(why.by.map(_._2))), if (superseded.isEmpty) namesake(row) else None,
          Option.when(!own && row.status == AccountStatus.Disabled)(rows.unused(row)))
      })
    }
    configured ++ stored
  }

  /** Re-checks the namespace: configuration or data may have claimed the name since the signup. It also takes an
    * active account without credentials of its own that no administrator has approved, which the rules of provider
    * sign-in send to review: the approval is stored on it and nothing else of it changes. */
  def approve(session: AccountCredential, id: String): AccountOutcome[Unit] = approve(session, id, None)
  /** `approve` with the administrator's confirmation that the applicant is another person than a declared user.
    * `distinctFrom` must be the id of the target's namesake (`namesake`) when it has one and absent when it has none:
    * otherwise `invalid`, and nothing is written. A superseded or stranded target is reconciled and not approved:
    * `not-found` when that deleted it or it was disabled before, `forbidden` when that disabled it; the unit keeps
    * what was done. */
  def approve(session: AccountCredential, id: String, distinctFrom: Option[String]): AccountOutcome[Unit] =
    administered(session, directory = true, Vector(id)) { (active, actor, at) =>
      val rows = new Rows(active)
      target(id) match {
        case Left(rejected) => rejected
        case Right(row) => rows.superseded(row) match {
          case Some(why) => refuse(if (reconcile(row.id, why, rows, at).nonEmpty && row.status == AccountStatus.Active) Forbidden else NotFound)
          case None if row.status == AccountStatus.Active && !row.ownCredentials && row.approvedBy.isEmpty =>
            if (namesake(row) != distinctFrom) refuse(Invalid)
            else {
              store(row.copy(approvedBy = Some(actor.user.id), approvedAt = Some(at)), at)
              Completed(())
            }
          case None if row.status != AccountStatus.Pending => refuse(NotFound)
          case None if namesake(row) != distinctFrom => refuse(Invalid)
          case None if claimed(row.id) => refuse(UsernameUnavailable)
          case None =>
            sessions.activated(accountUser(store(row.copy(status = AccountStatus.Active, approvedBy = Some(actor.user.id), approvedAt = Some(at)), at)))
            Completed(())
        }
      }
    }

  /** Deletes the application: it never held authority, so its name is free again. */
  def reject(session: AccountCredential, id: String): AccountOutcome[Unit] = administered(session, directory = true, Vector(id)) { (_, _, _) =>
    outcome(applicant(id).map(discard))
  }
  /** Deletes an application and, under the directory's exclusion its caller holds, every identity row that names it,
    * whether the row binds it or not: no row is left behind that names a name which is free again. */
  private def discard(application: StoredImperativeUser): Unit = {
    repository.identities.filter(_.account.contains(application.id)).foreach(row => repository.deleteIdentity(row.key))
    repository.deleteUser(application.id)
  }

  /** Disabling deletes the sessions, revokes the tokens and deletes the pending reset; name and data stay. Enabling a
    * superseded or a stranded account is `forbidden`, and nothing is written. */
  def setEnabled(session: AccountCredential, id: String, enabled: Boolean): AccountOutcome[Unit] = administered(session, directory = true, Vector(id)) { (active, actor, at) =>
    managed(actor, id) match {
      case Left(rejected) => rejected
      case Right(row) if enabled && new Rows(active).superseded(row).nonEmpty => refuse(Forbidden)
      case Right(row) if (row.status == AccountStatus.Active) == enabled => Completed(())
      case Right(row) if enabled =>
        sessions.updated(accountUser(store(row.copy(status = AccountStatus.Active), at)))
        Completed(())
      case Right(row) =>
        disable(row, repository.enrollments, at)
        Completed(())
    }
  }

  /** Removes a disabled account without credentials of its own, other than the actor's, that is unused
    * (`Rows.unused`), with its enrollments and every identity row that names it; its name is free again where the
    * service retains nothing under it. Any other account is `forbidden`, a declared user too; no row, `not-found`.
    * The actor's password is not asked: the account cannot act and holds nothing. */
  def delete(session: AccountCredential, id: String): AccountOutcome[Unit] = administered(session, directory = true, Vector(id)) { (active, actor, _) =>
    val rows = new Rows(active)
    outcome(target(id).filterOrElse(row => row.id != actor.user.id && !row.ownCredentials && row.status == AccountStatus.Disabled && rows.unused(row), refuse(Forbidden))
      .map(remove(_, rows)))
  }

  def setAdmin(session: AccountCredential, id: String, admin: Boolean, currentPassword: String): AccountOutcome[Unit] =
    administered(session, directory = false, Vector(id)) { (_, actor, at) =>
      outcome(for {
        _ <- freshProof(actor, currentPassword, at)
        row <- managed(actor, id)
      } yield {
        store(row.copy(admin = admin), at)
        sessions.adminChanged(row.id)
      })
    }

  /** The target's credentials stay valid until the code is redeemed. A self-reset is refused: it would
    * bypass the current-authenticator requirement of `replaceTotp`. So is the reset of an account without credentials
    * of its own: redeemed, it would be a way in beside the provider that no rule judges.
    */
  def issueReset(session: AccountCredential, id: String, currentPassword: String): AccountOutcome[IssuedEnrollment] =
    administered(session, directory = true, Vector(id)) { (active, actor, at) =>
      outcome(for {
        _ <- freshProof(actor, currentPassword, at)
        row <- managed(actor, id).filterOrElse(row => row.status == AccountStatus.Active && row.ownCredentials, refuse(Forbidden))
      } yield issue(active, row.id, EnrollmentKind.Reset, actor.user.id, at))
    }

  def issueInvitation(session: AccountCredential, username: String): AccountOutcome[IssuedEnrollment] = whenOn { enrolling =>
    if (!enrolling.enrollment) refuse(NotFound)
    else if (!validUsername(username)) refuse(Invalid)
    else administered(session, directory = true, Vector.empty) { (active, actor, at) =>
      if (reserved(active, username) || claimed(username) || repository.user(username).nonEmpty) refuse(UsernameUnavailable)
      else Completed(issue(active, username, EnrollmentKind.Invite, actor.user.id, at))
    }
  }

  def listEnrollments(session: AccountCredential): AccountOutcome[Vector[ListedEnrollment]] = administered(session, directory = true, Vector.empty) { (active, _, _) =>
    Completed(repository.enrollments.filter(offered(active, _)).sortBy(row => (row.createdAt, row.id)).map(listed))
  }

  def revokeEnrollment(session: AccountCredential, id: String): AccountOutcome[Unit] = administered(session, directory = true, Vector.empty) { (active, _, _) =>
    repository.enrollments.find(row => row.id == id && offered(active, row)).fold[AccountOutcome[Unit]](refuse(NotFound)) { row =>
      repository.deleteEnrollment(row.id)
      Completed(())
    }
  }
}
private[auth] object ImperativeAccounts {
  /** The accounts one unit of a whole reconciliation changes at most: a store may bound what a unit writes. */
  val ReconciledPerUnit = 64
  /** `totp_last_step` of a secret that has accepted no step yet. */
  val NoStep: Long = -1L
  /** `totp_last_step` of an account without credentials of its own: every step counts as spent, so no code is ever
    * accepted for it, and the value is how the library knows such an account (`StoredImperativeUser.ownCredentials`). */
  val NoAuthenticator: Long = Long.MaxValue
  /** Whether the identity row binds the imperative row: the row it names, when that row has no credentials of its
    * own and was created at the instant the identity row carries. A row binds the account it was written for and not
    * a name: one that an application left behind binds nobody, also once the name is taken again. */
  def binds(identity: StoredIdentity, row: StoredImperativeUser): Boolean =
    identity.account.contains(row.id) && !row.ownCredentials && row.createdAt == identity.createdAt
  private def accountUser(row: StoredImperativeUser): AccountUser =
    AccountUser(row.id, "human", row.id, Some(row.id), Some(row.passwordHash), row.status == AccountStatus.Active, AccountOrigin.Imperative)
  /** The core's `directory` over the imperative users of `repository`, read once, given whether the imperative
    * accounts are on: the switch is all the directory asks of their settings. For a caller that knows the switch and
    * holds no settings: an installation of the declared directory (`AccountStore.install`), which is made without
    * the key file of the second factors. */
  def directory(repository: ImperativeUserRepository, imperativeAccountsOn: Boolean, declared: DeclaredDirectory): Vector[AccountUser] = {
    val rows = repository.users
    if (rows.exists(row => row.status != AccountStatus.Pending && declared.claims(row.id))) throw AccountFailure("config")
    if (imperativeAccountsOn) declared.users ++ rows.filter(_.status == AccountStatus.Active).map(accountUser) else declared.users
  }
}
