package ponygirls.auth

import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import izumi.functional.bio.{Error2, F}
import java.time.Duration
import ponygirls.auth.sso.{SignInAnswer, SignInDispatch, SignInReturn, SignInStart, SignInStarted}
import ponygirls.runtime.CheckedIO
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A request to the account plane, already through the service boundary (exact Host/Origin, no query string,
  * no bearer credential, body parsed by `AccountJson.parseUtf8`). `path` is relative to `/api/account/v1`
  * (for example `/profile`); `body` is empty exactly when the request had none; `actor` holds every
  * `X-Account-Actor` value; `session` is the live browser session the presented cookie resolved to under the
  * merged directory, and `sessionSecret` the presented cookie value itself, valid or not.
  */
final case class AccountRequest(method: String, path: String, body: Option[Json], actor: Vector[String],
  session: Option[AccountCredential], sessionSecret: Option[String], clientAddress: String) {
  override def toString: String = s"AccountRequest($method,$path,<redacted>)"
}

/** What to do with the session cookie. No new endpoint ends a session without replacing it, so there is no
  * clearing effect: clearing on a refusal would race a login in another tab that already replaced the cookie.
  */
sealed trait CookieEffect
object CookieEffect {
  case object Keep extends CookieEffect
  /** Set the session cookie to this new secret. */
  final case class Set(secret: String) extends CookieEffect {
    override def toString: String = "Set(<redacted>)"
  }
}

/** Security events of design §4.6.4. */
enum AccountEventKind(val text: String) {
  case Signup extends AccountEventKind("account.signup")
  case Approved extends AccountEventKind("account.approved")
  case ApplicationRejected extends AccountEventKind("account.rejected")
  case EnrollmentCreated extends AccountEventKind("account.enrollment.created")
  case EnrollmentRevoked extends AccountEventKind("account.enrollment.revoked")
  case EnrollmentRedeemed extends AccountEventKind("account.enrollment.redeemed")
  case ResetIssued extends AccountEventKind("account.reset.issued")
  case ResetRedeemed extends AccountEventKind("account.reset.redeemed")
  case RecoverySucceeded extends AccountEventKind("account.recovery.succeeded")
  case RecoveryRejected extends AccountEventKind("account.recovery.rejected")
  case Locked extends AccountEventKind("account.locked")
  case PasswordChanged extends AccountEventKind("account.password.changed")
  case TotpReplaced extends AccountEventKind("account.totp.replaced")
  case TotpRequiredChanged extends AccountEventKind("account.totp.required-changed")
  case EmailChanged extends AccountEventKind("account.email.changed")
  case AdminGranted extends AccountEventKind("account.admin.granted")
  case AdminRevoked extends AccountEventKind("account.admin.revoked")
  case Enabled extends AccountEventKind("account.enabled")
  case Disabled extends AccountEventKind("account.disabled")
  case ProofRejected extends AccountEventKind("account.proof.rejected")
  case IndexingChoiceChanged extends AccountEventKind("account.indexing.choice-changed")
  case IndexingOverrideChanged extends AccountEventKind("account.indexing.override-changed")
  /** A provider sign-in gave a session; `outcome`: `created` when it made the account. */
  case SsoSignedIn extends AccountEventKind("account.sso.signed-in")
  /** A provider sign-in left or made an application that waits for an administrator; `outcome`: `created` when it made it. */
  case SsoApplied extends AccountEventKind("account.sso.applied")
  /** A provider sign-in that reached the rows was refused; `outcome`: `denied`, `disabled`, `full` or `no-name`. */
  case SsoRefused extends AccountEventKind("account.sso.refused")
  /** A provider took the code and what it answered failed a check; `outcome`: the check, in lower case. */
  case SsoFailed extends AccountEventKind("account.sso.failed")
  /** A reconciliation changed an account that nobody can sign in to: one whose identity configuration assigns to a
    * declared user, or one that no identity signs in to. `outcome`: `deleted`, `disabled`, or `admin-revoked` for a
    * disabled account that lost the administrator flag. Nobody acted: there is no `actor`. */
  case SsoSuperseded extends AccountEventKind("account.sso.superseded")
  /** An administrator deleted an account. */
  case Deleted extends AccountEventKind("account.deleted")
}
/** An audit event; by construction it holds only the allowlisted fields, never a secret, e-mail, code or body.
  * `actor` and `target` are account ids, usernames or enrollment ids; `outcome` is a fixed word; `provider` is the
  * configured name of the identity provider of a provider sign-in, and nothing a provider reported; `declared` is the
  * id of the declared user that configuration assigns an identity to, in `account.sso.superseded` alone: a deleted
  * account leaves no other record of the user it was superseded by. `clientAddress` is the client of the request in
  * whose unit of work the event's action was taken, and `AccountEvent.Installation` for a unit that no request made.
  */
final case class AccountEvent(kind: AccountEventKind, actor: Option[String], target: Option[String], outcome: Option[String],
  clientAddress: String, provider: Option[String], declared: Option[String]) {
  /** The fields to log, named as in the allowlist; absent ones are omitted. */
  def fields: Vector[(String, String)] = (Vector(AccountEvent.Event -> kind.text) ++ actor.map(AccountEvent.Actor -> _) ++
    target.map(AccountEvent.Target -> _) ++ outcome.map(AccountEvent.Outcome -> _) :+ (AccountEvent.ClientAddress -> clientAddress)) ++
    provider.map(AccountEvent.Provider -> _) ++ declared.map(AccountEvent.Declared -> _)
}
object AccountEvent {
  val Event = "event"
  val Actor = "actor"
  val Target = "target"
  val Outcome = "outcome"
  val ClientAddress = "clientAddress"
  val Provider = "provider"
  val Declared = "declared"
  val Allowlist: Vector[String] = Vector(Event, Actor, Target, Outcome, ClientAddress, Provider, Declared)
  /** The client of an event of a unit of work that no request made: a unit of an installation, at a start and at a
    * reload. */
  val Installation = "installation"
  /** An event that is not of a provider sign-in: the construction of before it. */
  def apply(kind: AccountEventKind, actor: Option[String], target: Option[String], outcome: Option[String], clientAddress: String): AccountEvent =
    AccountEvent(kind, actor, target, outcome, clientAddress, None, None)
  /** An event that names no declared user: the construction of before that field. */
  def apply(kind: AccountEventKind, actor: Option[String], target: Option[String], outcome: Option[String], clientAddress: String,
      provider: Option[String]): AccountEvent = AccountEvent(kind, actor, target, outcome, clientAddress, provider, None)
  /** `account.sso.superseded` of an account that a reconciliation changed in a unit of work of `clientAddress`. */
  private[auth] def superseded(changed: Reconciled, clientAddress: String): AccountEvent =
    AccountEvent(AccountEventKind.SsoSuperseded, None, Some(changed.account), Some(changed.action.text), clientAddress, changed.provider.map(_.value), changed.declared)
}

/** The adapter writes `status`, `body` (with `Cache-Control: no-store`), the cookie effect and `Retry-After`,
  * and logs `events` after the transaction committed. A non-2xx reply is a normal value (design D27).
  */
final case class AccountReply(status: Int, body: Json, cookie: CookieEffect, retryAfterSeconds: Option[Long], events: Vector[AccountEvent]) {
  override def toString: String = s"AccountReply($status,<redacted>,$cookie,$retryAfterSeconds,$events)"
}

/** One unit of work per call over the service's store: committed when `work` returns, whatever it
  * returns (a rejection may carry a failure counter), rolled back when it throws. The adapter builds the
  * `ImperativeAccounts` in that unit with the same settings and declared directory it passes to
  * `ImperativeAccountApi`. No call is known to only read before it runs: an operation that answers a read may still
  * exclude the other units of its owner or of the directory first and delete enrollments that have expired, and one
  * that is refused early does neither. A failure of the store itself is as the store's port states it
  * (`AccountStorage`: an unknown outcome, another writer, a unit too long or too large).
  *
  * No password is verified or hashed in the unit (owner decision Q266): the adapter has no hasher, and builds the core
  * with `derived`, the derivations made before the unit began. A core that needs another raises `DerivationRequired`
  * through `work`; the unit is then rolled back as for any other throw, and the failure reaches the caller unchanged
  * (`PasswordDerivations`, which makes the derivation and calls `run` again, in a new unit). So `work` may run in
  * several units for one operation, of which only the last commits.
  */
trait ImperativeTransactions {
  def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A]
}

/** The service's existing password login for a declared login; it signals a refusal by raising `AccountFailure`. */
trait DeclarativeLogin {
  def login(login: String, password: String, previous: Option[String]): IO[SignedIn]
}

/** The account endpoints added for imperative accounts; `path` is relative to `/api/account/v1`. */
enum AccountEndpoint(val method: String, val segments: Vector[String]) {
  case Policy extends AccountEndpoint(AccountEndpoint.Get, Vector("policy"))
  case Signup extends AccountEndpoint(AccountEndpoint.Post, Vector("signup"))
  case InspectEnrollment extends AccountEndpoint(AccountEndpoint.Post, Vector("enrollments", "inspect"))
  case RedeemEnrollment extends AccountEndpoint(AccountEndpoint.Post, Vector("enrollments", "redeem"))
  case Recover extends AccountEndpoint(AccountEndpoint.Post, Vector("recover"))
  case Profile extends AccountEndpoint(AccountEndpoint.Get, Vector("profile"))
  case ChangeEmail extends AccountEndpoint(AccountEndpoint.Post, Vector("profile", "email"))
  case ChangePassword extends AccountEndpoint(AccountEndpoint.Post, Vector("profile", "password"))
  case ReplaceTotp extends AccountEndpoint(AccountEndpoint.Post, Vector("profile", "totp"))
  case SetTotpRequired extends AccountEndpoint(AccountEndpoint.Post, Vector("profile", "totp-required"))
  case ListUsers extends AccountEndpoint(AccountEndpoint.Get, Vector("admin", "users"))
  case Approve extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "approve"))
  case Reject extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "reject"))
  case SetEnabled extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "enabled"))
  case SetAdmin extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "admin"))
  case IssueReset extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "reset"))
  case DeleteUser extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "users", AccountEndpoint.Username, "delete"))
  case ListEnrollments extends AccountEndpoint(AccountEndpoint.Get, Vector("admin", "enrollments"))
  case IssueInvitation extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "enrollments"))
  case RevokeEnrollment extends AccountEndpoint(AccountEndpoint.Post, Vector("admin", "enrollments", AccountEndpoint.Enrollment, "revoke"))

  /** A fixed route label, for example `/admin/users/{username}/approve`, usable as a telemetry label. */
  def label: String = segments.mkString("/", "/", "")
}
object AccountEndpoint {
  // Constant definitions (`final val`) are inlined: the cases above are initialized before this object's fields.
  final val Get = "GET"
  final val Post = "POST"
  /** Path segment holding an imperative username. */
  final val Username = "{username}"
  /** Path segment holding an enrollment id, `enrollment-<lower-case UUID>`. */
  final val Enrollment = "{enrollment}"
  private val EnrollmentId = "^enrollment-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
  /** Whether `segment` fills the route segment `expected`; ids are validated before they reach the core or an event. */
  private[auth] def fills(expected: String, segment: String): Boolean = expected match {
    case Username => ImperativePolicy.validUsername(segment)
    case Enrollment => segment.matches(EnrollmentId)
    case literal => literal == segment
  }
}
/** `id` is the validated path parameter: a username or an enrollment id. */
final case class AccountRoute(endpoint: AccountEndpoint, id: Option[String])

/** Cats boundary for services with their own transaction owner. The shared service uses `program.api` directly. */
final class ImperativeAccountApi private[auth] (private[auth] val program: CredentialProgram[CheckedIO]) {
  def this(limiter: AttemptLimiter, gate: CredentialGate, derivations: PasswordDerivations) = this(AccountModule.dispatch(limiter, gate, derivations))

  def handle(settings: Option[ImperativeSettings], declared: DeclaredDirectory, transactions: ImperativeTransactions,
      request: AccountRequest): IO[AccountReply] = program.api.handle(settings, declared, AccountIO.imperative(transactions), request).rethrow
  def handleIndexing(policy: IndexingPolicy, declared: DeclaredDirectory, transactions: IndexingAccountTransactions,
      request: AccountRequest): IO[AccountReply] = program.api.handleIndexing(policy, declared, AccountIO.indexing(transactions), request).rethrow
  def login(attempt: LoginAttempt, settings: ImperativeSettings, declared: DeclaredDirectory, transactions: ImperativeTransactions,
      declarative: DeclarativeLogin, request: AccountRequest): IO[AccountReply] =
    program.api.login(attempt, settings, declared, AccountIO.imperative(transactions),
      (name, password, previous) => AccountIO.checked(IO.defer(declarative.login(name, password, previous))), request).rethrow
  def admitLogin(clientAddress: String)(signIn: LoginAttempt => IO[AccountReply]): IO[AccountReply] =
    program.api.admitLogin(clientAddress)(attempt => AccountIO.checked(signIn(attempt))).rethrow
  /** The whole reconciliation of the accounts that nobody can sign in to, for a service that installs its
    * configuration itself: once at its start, after its own installation and before it accepts a request. It runs
    * units of `transactions`, whose core the service builds with `settings` as for `handle`, until one leaves nothing
    * to change; with the master switch off (`settings` empty), none.
    *
    * `write` is the service's sink of account events, the one it writes the events of a reply to. It is given what
    * each unit changed, every account as `account.sso.superseded` with the client `AccountEvent.Installation`, once
    * that unit's `run` has returned and before the next unit begins; a unit and the writing of its events are not
    * cancelled apart. Nothing else records these events, and a deleted account leaves no other trace. So a unit that
    * fails ends the reconciliation with its failure, and the events of the units that committed before it are
    * written by then; a `write` that fails ends it too, and is never taken for a failure of the unit
    * (`AccountIO.sink`). The call is made again at the next start, and finds what was left. Not written: the events
    * of a unit whose `run` failed although its changes are committed, a failure after the commit that this boundary
    * is told nothing of; and those that a failing `write` did not take. */
  def reconcile(settings: Option[ImperativeSettings], transactions: ImperativeTransactions, write: AccountEvent => IO[Unit]): IO[Unit] = {
    val written = AccountIO.sink(write)
    program.api.reconcile(settings, AccountIO.imperative(new ImperativeTransactions {
      def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = IO.uncancelable { _ =>
        transactions.run(derived) { core =>
          val result = work(core)
          (result, core.reconciled)
        }.flatMap((result, changed) => changed.traverse_(account => written(AccountEvent.superseded(account, AccountEvent.Installation))).as(result))
      }
    })).rethrow
  }
}

/** Cats boundary of provider sign-in for services with their own transaction owner, beside `ImperativeAccountApi`:
  * `dispatch` comes from a graph that includes `AccountModule.signIn`. The shared service uses the dispatcher directly. */
final class SignInApi(dispatch: SignInDispatch[CheckedIO]) {
  def start(settings: Option[ImperativeSettings], request: SignInStart): IO[SignInStarted] = dispatch.start(settings, request).rethrow
  /** Always an answer: a failure outside every declared refusal (a store that is not reached) is the outcome
    * `unavailable`, sent to `/`. */
  def complete(settings: Option[ImperativeSettings], transactions: ImperativeTransactions, request: SignInReturn): IO[SignInAnswer] =
    dispatch.complete(settings, AccountIO.imperative(transactions), request).map(_.merge).handleError(_ => SignInDispatch.unavailable)
  def methods(settings: Option[ImperativeSettings], transactions: ImperativeTransactions, request: AccountRequest): IO[AccountReply] =
    dispatch.methods(settings, AccountIO.imperative(transactions), request).rethrow
}

/** Transport-neutral dispatcher of the account endpoints added for imperative accounts (design §5.1 with the
  * amendments of §12) and of the imperative part of `POST /login`. It owns, per request: routing and
  * availability, the strict codec, the actor binding, the per-address and admin-proof windows, the credential
  * gate, the password derivations, the mapping of outcomes to replies after commit (D27) and the audit events.
  * Long-lived; `settings`, `declared` and `transactions` are passed per request because a service may reload them.
  *
  * Every operation runs through `derivations`: its units of work are `transactions.run`, and a password is verified
  * or hashed only between two of them, never inside one. The windows are taken before the first unit and settled by
  * the unit that completes. An operation that used up its derivations answers `503 unavailable`.
  *
  * The derivations are bounded by the credential gate, in one of its two ways (owner decision Q280), which share no
  * place. An operation of a caller without a session (`unit`: sign-in, sign-up, redemption, recovery) runs in the gate
  * as a whole (`gated`), its units and the derivations between them. An operation of a caller with a session
  * (`signedInUnit`: every authenticated endpoint, of which a password change, the replacement of the second factor's
  * secret, the administrator flag, a reset and the indexing override derive) makes each derivation in the gate of
  * signed-in callers, which brackets the derivation alone: no unit of work is open or waited for while the operation
  * holds a place or waits for one, and a full gate answers `503 unavailable` with nothing written.
  */
private[auth] final class ImperativeDispatcher[F[+_, +_]: Error2](limits: CredentialLimits[F], derivations: PasswordWork[F]) extends ImperativeDispatch[F] {
  import AccountEndpoint as E
  import AccountOutcome.{Completed, Rejected}
  import ImperativeAccountApi.*
  import ImperativeAccountJson.{MaximumTextLength, body, credentials, noBody}
  import ImperativePolicy.*

  /** Imperative-account endpoints only. With the master switch off every request here is `404 not-found`
    * and nothing is read or counted; the independent indexing routes use `handleIndexing`.
    */
  def handle(settings: Option[ImperativeSettings], declared: DeclaredDirectory, transactions: ImperativeUnit[F],
    request: AccountRequest): F[AccountProblem, AccountReply] = settings.flatMap(active => route(request.method, request.path).filter(found => available(found.endpoint, active)).map(active -> _)) match {
    case None => F.pure(failure(NotFoundCode, None, Vector.empty))
    case Some((active, found)) => guarded(dispatch(active, declared, transactions, request, found))
  }

  /** Indexing preference routes are independent of imperative signup and share its session, proof and audit rules. */
  def handleIndexing(policy: IndexingPolicy, declared: DeclaredDirectory, transactions: IndexingUnit[F],
    request: AccountRequest): F[AccountProblem, AccountReply] = guarded {
    import IndexingAccountEndpoint.*
    IndexingAccountEndpoint.route(request.method, request.path) match {
      case Some(Profile) => authenticated(request, mutation = false) { session =>
        noBody(request.body)
        signedInUnit(transactions, session)((core, preferences) => core.indexingProfile(session, preferences))
          .map(reply(request, _, None, None, None)(profile => ok(IndexingAccountJson.profile(policy, profile))))
      }
      case Some(SetChoice) => authenticated(request, mutation = true) { session =>
        val choice = IndexingAccountJson.choice(body(request.body, Set("choice"), Set.empty).text("choice", MaximumTextLength))
        val self = Some(session.userId)
        signedInUnit(transactions, session)((core, preferences) => core.setIndexingChoice(session, choice, policy, preferences))
          .map(reply(request, _, self, self, self) { case (profile, changed) =>
            ok(IndexingAccountJson.profile(policy, profile)).copy(events = indexingEvent(request, changed, AccountEventKind.IndexingChoiceChanged, session, session.userId, choice))
          })
      }
      case Some(Users) => authenticated(request, mutation = false) { session =>
        noBody(request.body)
        signedInUnit(transactions, session)((core, preferences) => core.indexingUsers(session, preferences))
          .map(reply(request, _, None, None, None)(users => ok(IndexingAccountJson.users(policy, users))))
      }
      case Some(SetOverride) => authenticated(request, mutation = true) { session =>
        val fields = body(request.body, Set("userId", "override", "currentPassword"), Set.empty)
        // Public account IDs are not imperative usernames; bound this by the already bounded JSON body.
        val id = fields.text("userId", AccountJson.maxBodyBytes)
        val choice = IndexingAccountJson.choice(fields.text("override", MaximumTextLength))
        val password = fields.text("currentPassword", PasswordMaximumLength)
        val actor = Some(session.userId)
        proven(declared, session) { hold =>
          signedInUnit(transactions, session)((core, preferences) => hold.keepWhen(core.setIndexingOverride(session, id, choice, password, preferences))(proofFailed))
            .map(reply(request, _, actor, actor, Some(id)) { changed =>
              ok(ImperativeAccountJson.ok).copy(events = indexingEvent(request, changed, AccountEventKind.IndexingOverrideChanged, session, id, choice))
            })
        }
      }
      case None => F.pure(failure(NotFoundCode, None, Vector.empty))
    }
  }
  private def indexingEvent(request: AccountRequest, changed: Boolean, kind: AccountEventKind,
    session: AccountCredential, target: String, choice: IndexingChoice): Vector[AccountEvent] =
    Option.when(changed)(AccountEvent(kind, Some(session.userId), Some(target), Some(IndexingAccountJson.text(choice)), request.clientAddress)).toVector

  /** `POST /login` while the master switch is on; with it off the service keeps its existing login unchanged.
    * `{login,password}` or `{login,password,totp}`. A declared login takes the service's declarative path
    * (`totp` ignored); any other login is decided by the imperative core. Both run in the credential gate; `attempt`
    * is used first, once for both.
    */
  def login(attempt: LoginAttempt, settings: ImperativeSettings, declared: DeclaredDirectory, transactions: ImperativeUnit[F],
    declarative: DeclaredSignIn[F], request: AccountRequest): F[AccountProblem, AccountReply] = limits.use(attempt) *> guarded {
    val fields = body(request.body, Set("login", "password"), Set("totp"))
    val name = fields.text("login", LoginMaximumLength)
    val password = fields.text("password", PasswordMaximumLength)
    val totp = fields.optionalText("totp", Totp.Digits)
    def fallback: F[AccountProblem, AccountOutcome[SignedIn]] = declarative(name, password, request.sessionSecret).map(Completed(_))
    gated {
      val decided = if (declared.hasLogin(name)) fallback else unit(transactions)(_.login(name, password, totp, request.sessionSecret)).flatMap {
        case LoginDecision.NotImperative => fallback
        case LoginDecision.Imperative(outcome) => F.pure(outcome)
      }
      decided.map(reply(request, _, None, username(name), None)(signedIn => established(signedIn, Vector.empty)))
    }
  }
  /** The per-client sign-in window around `signIn`, for a service that consults it where its sign-in has read the body:
    * the slot is given back when the reply sets a session; a full window is the dispatcher's `429` with `Retry-After`. */
  def admitLogin(clientAddress: String)(signIn: LoginAttempt => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] =
    limits.signIn(clientAddress)(signIn)(_.cookie match {
      case CookieEffect.Set(_) => true
      case CookieEffect.Keep => false
    }).map(_.fold(rateLimited, identity))

  /** The whole reconciliation of the accounts that nobody can sign in to (`ImperativeAccounts.reconcileIdentities`)
    * for a caller that is nobody, at an installation: units of `transactions` until one leaves nothing to change; with
    * the master switch off, none. A unit that the store refused for another writer (`conflict-with-writer`) left
    * nothing and is run again, `ReconciliationRepeats` times at the most; any other failure ends the reconciliation,
    * and what the units before it changed stays. The events are not written here: who gives the units hands over what
    * each reconciled (`ImperativeAccounts.reconciled`) once it has committed, as its own storage lets it know that
    * (`ImperativeAccountApi.reconcile`, `DeclarativeAccountPolicy.install`). It derives nothing and takes no place of
    * the credential gate. */
  def reconcile(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F]): F[AccountProblem, Unit] = {
    def unit(refused: Int): F[AccountProblem, Boolean] = transactions.run(Derived.none)(_.reconcileIdentities()).catchAll {
      case StorageFailure(StorageFailureClass.ConflictWithWriter, _) if refused < ReconciliationRepeats => unit(refused + 1)
      case _: DerivationRequired => F.fail(AccountFailure(UnavailableCode))
      case failure: AccountProblem => F.fail(failure)
    }
    def units: F[AccountProblem, Unit] = unit(0).flatMap(more => if (more) units else F.unit)
    if (settings.isEmpty) F.unit else units
  }

  private def dispatch(active: ImperativeSettings, declared: DeclaredDirectory, transactions: ImperativeUnit[F],
    request: AccountRequest, found: AccountRoute): F[AccountProblem, AccountReply] = {
    val previous = request.sessionSecret
    def event(kind: AccountEventKind, actor: Option[String], target: Option[String], outcome: Option[String]): AccountEvent =
      AccountEvent(kind, actor, target, outcome, request.clientAddress)
    lazy val id = found.id.getOrElse(throw AccountFailure("invalid"))
    found.endpoint match {
      case E.Policy =>
        noBody(request.body)
        F.pure(ok(ImperativeAccountJson.policy(active)))
      case E.Signup =>
        val fields = body(request.body, Set("username", "email", "password", "totpSecret", "totpCode", "requireTotp"), Set.empty)
        val (name, email, offered) = (fields.text("username", MaximumTextLength), fields.text("email", EmailMaximumLength), credentials(fields))
        admitted(request, CredentialEndpoint.Signup) {
          limits.signup(request.clientAddress) { hold =>
            limits.run(unit(transactions)(core => hold.keepWhen(core.signup(name, email, offered, previous)) { case Completed(_) => true; case _ => false })).map {
              case Some(Completed(SignupResult.Pending)) =>
                AccountReply(Accepted, ImperativeAccountJson.signupPending, CookieEffect.Keep, None,
                  Vector(event(AccountEventKind.Signup, None, Some(name), Some(AccountStatus.Pending.text))))
              case Some(Completed(SignupResult.Active(signedIn))) =>
                AccountReply(Ok, ImperativeAccountJson.signupActive(signedIn.user), CookieEffect.Set(signedIn.session.secret), None,
                  Vector(event(AccountEventKind.Signup, None, Some(name), Some(AccountStatus.Active.text))))
              case Some(refused: Rejected) => rejection(request, refused, None, None, None)
              case None => unavailable
            }
          }.map(_.fold(rateLimited, identity))
        }
      case E.InspectEnrollment =>
        val code = body(request.body, Set("code"), Set.empty).text("code", MaximumTextLength)
        admitted(request, CredentialEndpoint.Inspect) {
          unit(transactions)(_.inspectEnrollment(code)).map(reply(request, _, None, None, None)(info => ok(ImperativeAccountJson.inspected(info))))
        }
      case E.RedeemEnrollment =>
        val fields = body(request.body, Set("code", "password", "totpSecret", "totpCode", "requireTotp"), Set("email"))
        val (code, email, offered) = (fields.text("code", MaximumTextLength), fields.optionalText("email", EmailMaximumLength), credentials(fields))
        val kind = if (email.nonEmpty) AccountEventKind.EnrollmentRedeemed else AccountEventKind.ResetRedeemed
        admitted(request, CredentialEndpoint.Redeem) {
          gated(unit(transactions)(_.redeemEnrollment(code, email, offered, previous)).map(reply(request, _, None, None, None) { signedIn =>
            established(signedIn, Vector(event(kind, None, Some(signedIn.user.id), None)))
          }))
        }
      case E.Recover =>
        val fields = body(request.body, Set("username", "totp", "password"), Set.empty)
        val (name, totp, password) = (fields.text("username", MaximumTextLength), fields.text("totp", Totp.Digits), fields.text("password", PasswordMaximumLength))
        admitted(request, CredentialEndpoint.Recover) {
          gated(unit(transactions)(_.recover(name, totp, password, previous)).map {
            case refused: Rejected =>
              val refusal = rejection(request, refused, None, username(name), None)
              refusal.copy(events = refusal.events :+ event(AccountEventKind.RecoveryRejected, None, username(name), Some(refused.reason.code)))
            case recovered => reply(request, recovered, None, None, None) { signedIn =>
              established(signedIn, Vector(event(AccountEventKind.RecoverySucceeded, None, Some(signedIn.user.id), None)))
            }
          })
        }
      case E.Profile => authenticated(request, mutation = false) { session =>
        noBody(request.body)
        signedInUnit(transactions, session)(_.profile(session)).map(reply(request, _, None, None, None)(found => ok(ImperativeAccountJson.profile(found, active))))
      }
      case E.ChangeEmail => authenticated(request, mutation = true) { session =>
        val email = body(request.body, Set("email"), Set.empty).text("email", EmailMaximumLength)
        selfService(request, session, signedInUnit(transactions, session)(_.changeEmail(session, email)), AccountEventKind.EmailChanged, None)
      }
      case E.ChangePassword => authenticated(request, mutation = true) { session =>
        val fields = body(request.body, Set("currentPassword", "newPassword"), Set.empty)
        val (current, replacement) = (fields.text("currentPassword", PasswordMaximumLength), fields.text("newPassword", PasswordMaximumLength))
        val self = Some(session.userId)
        signedInUnit(transactions, session)(_.changePassword(session, current, replacement)).map(reply(request, _, self, self, self) { signedIn =>
          AccountReply(Ok, ImperativeAccountJson.ok, CookieEffect.Set(signedIn.session.secret), None,
            Vector(event(AccountEventKind.PasswordChanged, self, self, None)))
        })
      }
      case E.ReplaceTotp => authenticated(request, mutation = true) { session =>
        val fields = body(request.body, Set("currentPassword", "totpSecret", "totpCode"), Set("currentTotp"))
        val (current, secret, code, currentTotp) = (fields.text("currentPassword", PasswordMaximumLength),
          fields.text("totpSecret", Totp.SecretTextLength), fields.text("totpCode", Totp.Digits), fields.optionalText("currentTotp", Totp.Digits))
        selfService(request, session, signedInUnit(transactions, session)(_.replaceTotp(session, current, secret, code, currentTotp)), AccountEventKind.TotpReplaced, None)
      }
      case E.SetTotpRequired => authenticated(request, mutation = true) { session =>
        val fields = body(request.body, Set("required", "totp"), Set.empty)
        val (required, totp) = (fields.flag("required"), fields.text("totp", Totp.Digits))
        selfService(request, session, signedInUnit(transactions, session)(_.setTotpRequired(session, required, totp)), AccountEventKind.TotpRequiredChanged,
          Some(if (required) RequiredOn else RequiredOff))
      }
      case E.ListUsers => authenticated(request, mutation = false) { session =>
        noBody(request.body)
        signedInUnit(transactions, session)(core => (core.listUsers(session), core.reconciled)).map((listed, changed) =>
          reconciling(request, changed, reply(request, listed, None, None, None)(users => ok(ImperativeAccountJson.users(users, active)))))
      }
      case E.Approve => authenticated(request, mutation = true) { session =>
        // The id of a declared user is no imperative username: bounded by the already bounded JSON body.
        val distinctFrom = body(request.body, Set.empty, Set("distinctFrom")).optionalText("distinctFrom", AccountJson.maxBodyBytes)
        signedInUnit(transactions, session)(core => (core.approve(session, id, distinctFrom), core.reconciled)).map((approved, changed) =>
          reconciling(request, changed, administration(request, session, AccountEventKind.Approved, Some(id), distinctFrom.map(_ => Distinct))(approved)))
      }
      case E.Reject => administered(request, transactions)(_.reject(_, id), AccountEventKind.ApplicationRejected, Some(id))
      case E.SetEnabled => authenticated(request, mutation = true) { session =>
        val enabled = body(request.body, Set("enabled"), Set.empty).flag("enabled")
        val kind = if (enabled) AccountEventKind.Enabled else AccountEventKind.Disabled
        signedInUnit(transactions, session)(_.setEnabled(session, id, enabled)).map(administration(request, session, kind, Some(id), None))
      }
      case E.SetAdmin => authenticated(request, mutation = true) { session =>
        val fields = body(request.body, Set("admin", "currentPassword"), Set.empty)
        val (admin, current) = (fields.flag("admin"), fields.text("currentPassword", PasswordMaximumLength))
        val kind = if (admin) AccountEventKind.AdminGranted else AccountEventKind.AdminRevoked
        proven(declared, session)(hold => signedInUnit(transactions, session)(core => hold.keepWhen(core.setAdmin(session, id, admin, current))(proofFailed))
          .map(administration(request, session, kind, Some(id), None)))
      }
      case E.DeleteUser => administered(request, transactions)(_.delete(_, id), AccountEventKind.Deleted, Some(id))
      case E.IssueReset => authenticated(request, mutation = true) { session =>
        val current = body(request.body, Set("currentPassword"), Set.empty).text("currentPassword", PasswordMaximumLength)
        val actor = Some(session.userId)
        proven(declared, session)(hold => signedInUnit(transactions, session)(core => hold.keepWhen(core.issueReset(session, id, current))(proofFailed))
          .map(reply(request, _, actor, actor, Some(id)) { issued =>
            AccountReply(Ok, ImperativeAccountJson.issued(issued), CookieEffect.Keep, None, Vector(event(AccountEventKind.ResetIssued, actor, Some(id), None)))
          }))
      }
      case E.ListEnrollments => authenticated(request, mutation = false) { session =>
        noBody(request.body)
        signedInUnit(transactions, session)(_.listEnrollments(session)).map(reply(request, _, None, None, None)(listed => ok(ImperativeAccountJson.enrollments(listed))))
      }
      case E.IssueInvitation => authenticated(request, mutation = true) { session =>
        val name = body(request.body, Set("username"), Set.empty).text("username", MaximumTextLength)
        val actor = Some(session.userId)
        signedInUnit(transactions, session)(_.issueInvitation(session, name)).map(reply(request, _, actor, None, Some(name).filter(validUsername)) { issued =>
          AccountReply(Ok, ImperativeAccountJson.issued(issued), CookieEffect.Keep, None,
            Vector(event(AccountEventKind.EnrollmentCreated, actor, Some(issued.enrollment.username), None)))
        })
      }
      case E.RevokeEnrollment => administered(request, transactions)(_.revokeEnrollment(_, id), AccountEventKind.EnrollmentRevoked, Some(id))
    }
  }

  // ---- building blocks ----

  /** One operation of the core for a caller without a session: `work` in units of work of `transactions`, with the
    * derivations it asks for made between them (`PasswordDerivations.deriving`). Where it derives, the credential gate
    * brackets the whole of it (`gated`). */
  private def unit[A](transactions: ImperativeUnit[F])(work: ImperativeAccounts => A): F[AccountProblem, A] =
    derivations.run(derived => transactions.run(derived)(work))
  /** One operation of the core for a caller with a session: as `unit`, with each derivation made in the gate of
    * signed-in callers (`CredentialGate.signedIn`, `PasswordDerivations.derivingWithin`). The gate is asked between two
    * units of work and gives its place back before the next begins; a derivation it turns away fails the operation
    * `AccountFailure("unavailable")`, which `guarded` answers `503` with `Retry-After`. The account whose share of the
    * gate the derivation takes is the session's owner (owner decision Q299): the caller who derives, also where the
    * operation is an administrator's on another account. */
  private def signedInUnit[C, A](transactions: PasswordUnit[F, C], session: AccountCredential)(work: C => A): F[AccountProblem, A] =
    derivations.runWithin(limits.signedIn(session.userId)(_))(derived => transactions.run(derived)(work))

  /** The synchronous request codec and actor binding precede the first unit. Only their declared refusals and
    * AccountFailure from an aborted unit become replies; other failures propagate to the service's own boundary. */
  private def guarded(work: => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] =
    F.fromEither(try Right(work) catch { case refused: AccountFailure => Left(refused) }).flatMap(identity).catchAll {
      case AccountFailure(code) => F.pure(failure(code, None, Vector.empty))
      case other => F.fail(other)
    }

  private def admitted(request: AccountRequest, endpoint: CredentialEndpoint)(next: => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] =
    limits.request(request.clientAddress, endpoint).flatMap(_.fold(next)(wait => F.pure(rateLimited(wait))))
  private def gated(work: F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] = limits.run(work).map(_.getOrElse(unavailable))

  /** A browser session is required; a mutation also requires exactly one `X-Account-Actor` naming its owner. */
  private def authenticated(request: AccountRequest, mutation: Boolean)(work: AccountCredential => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] =
    request.session match {
      case None => F.pure(failure(UnauthorizedCode, None, Vector.empty))
      case Some(session) =>
        if (mutation) AccountJson.requireActor(request.actor, session.userId)
        work(session)
    }
  private def selfService(request: AccountRequest, session: AccountCredential, run: F[AccountProblem, AccountOutcome[Unit]], kind: AccountEventKind,
    outcome: Option[String]): F[AccountProblem, AccountReply] = {
    val self = Some(session.userId)
    run.map(reply(request, _, self, self, self)(_ =>
      AccountReply(Ok, ImperativeAccountJson.ok, CookieEffect.Keep, None, Vector(AccountEvent(kind, self, self, outcome, request.clientAddress)))))
  }
  /** Admin actions with an empty request body and an `{ok:true}` answer. */
  private def administered(request: AccountRequest, transactions: ImperativeUnit[F])(
    work: (ImperativeAccounts, AccountCredential) => AccountOutcome[Unit], kind: AccountEventKind, target: Option[String]): F[AccountProblem, AccountReply] =
    authenticated(request, mutation = true) { session =>
      body(request.body, Set.empty, Set.empty)
      signedInUnit(transactions, session)(work(_, session)).map(administration(request, session, kind, target, None))
    }
  /** `word`: the outcome of the event of an action that was taken. */
  private def administration(request: AccountRequest, session: AccountCredential, kind: AccountEventKind, target: Option[String], word: Option[String])(
    outcome: AccountOutcome[Unit]): AccountReply = {
    val actor = Some(session.userId)
    reply(request, outcome, actor, actor, target)(_ =>
      AccountReply(Ok, ImperativeAccountJson.ok, CookieEffect.Keep, None, Vector(AccountEvent(kind, actor, target, word, request.clientAddress))))
  }
  /** `reply` with the events of what its unit of work reconciled (`ImperativeAccounts.reconciled`), before its own: a
    * refusal carries them as an answer does, since the unit committed either way. */
  private def reconciling(request: AccountRequest, changed: Vector[Reconciled], reply: AccountReply): AccountReply =
    reply.copy(events = changed.map(AccountEvent.superseded(_, request.clientAddress)) ++ reply.events)
  /** Fresh-proof operations: a declarative actor has no persistent password counter, so its proofs take a slot
    * of the in-memory window before the password is checked and keep it only when the proof failed (design
    * §4.6.3); an imperative actor's proofs count on its row.
    */
  private def proven(declared: DeclaredDirectory, session: AccountCredential)(work: AttemptHold => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply] =
    if (declared.contains(session.userId)) limits.proof(session.userId)(work).map(_.fold(rateLimited, identity)) else work(new AttemptHold(() => ()))
  private def proofFailed(outcome: AccountOutcome[?]): Boolean = outcome match {
    case Rejected(AccountRejection.ProofRejected, _) => true
    case _ => false
  }

  /** `owner` is the account whose counters the operation checks (for `account.locked`), `target` the account
    * a rejected fresh proof was meant for (for `account.proof.rejected`).
    */
  private def reply[A](request: AccountRequest, outcome: AccountOutcome[A], actor: Option[String], owner: Option[String],
    target: Option[String])(completed: A => AccountReply): AccountReply = outcome match {
    case Completed(value) => completed(value)
    case refused: Rejected => rejection(request, refused, actor, owner, target)
  }
  private def rejection(request: AccountRequest, refused: Rejected, actor: Option[String], owner: Option[String], target: Option[String]): AccountReply = {
    val locked = refused.locked.map(path => AccountEvent(AccountEventKind.Locked, actor, owner, Some(path.text), request.clientAddress))
    val proof = Option.when(refused.reason == AccountRejection.ProofRejected)(AccountEvent(AccountEventKind.ProofRejected, actor, target, None, request.clientAddress))
    val wait = refused.reason match {
      case AccountRejection.RateLimited(retryAfter) => Some(retryAfter)
      case _ => None
    }
    failure(refused.reason.code, wait, locked.toVector ++ proof)
  }
  private def established(signedIn: SignedIn, events: Vector[AccountEvent]): AccountReply =
    AccountReply(Ok, ImperativeAccountJson.signedIn(signedIn.user), CookieEffect.Set(signedIn.session.secret), None, events)

}
object ImperativeAccountApi {
  private[auth] val Ok = 200
  private[auth] val Accepted = 202
  private[auth] val NotFoundCode = "not-found"
  private[auth] val UnauthorizedCode = "unauthorized"
  private[auth] val UnavailableCode = "unavailable"
  private val RateLimitedCode = "rate-limited"
  private[auth] val RequiredOn = "on"
  private[auth] val RequiredOff = "off"
  /** The outcome of `account.approved` for an approval that carried the administrator's confirmation that the
    * applicant is another person than the declared user of the same name. */
  private[auth] val Distinct = "distinct"
  /** How often one unit of a reconciliation at an installation is run again after another writer's commit refused it:
    * twenty refusals in a row say that the other writer does not stop. */
  val ReconciliationRepeats = 20
  /** `Retry-After` of a `503`, whose cause (saturation, a fault) gives no better estimate. */
  val UnavailableRetryAfterSeconds = 5L
  private val PathSeparator = "/"

  /** HTTP status of every error code the account plane answers with; anything else is `503 unavailable`. */
  val Statuses: Map[String, Int] = Map(
    "invalid" -> 400, "weak-password" -> 400, "totp-mismatch" -> 400,
    "unauthorized" -> 401, "totp-required" -> 401,
    "forbidden" -> 403, "pending-approval" -> 403, "proof-rejected" -> 403,
    "not-found" -> 404,
    "conflict" -> 409, "username-unavailable" -> 409,
    "too-large" -> 413,
    RateLimitedCode -> 429,
    UnavailableCode -> 503)

  private[auth] def ok(body: Json): AccountReply = AccountReply(Ok, body, CookieEffect.Keep, None, Vector.empty)
  /** `Retry-After` of a wait: whole seconds, rounded up, at least one. */
  def retryAfterSeconds(wait: Duration): Long = math.max(1L, wait.getSeconds + (if (wait.getNano > 0) 1L else 0L))
  /** Sanitized `{error:{code,message}}`; 429 and 503 carry `Retry-After`. */
  private[auth] def failure(code: String, wait: Option[Duration], events: Vector[AccountEvent]): AccountReply = {
    val safe = if (Statuses.contains(code)) code else UnavailableCode
    val retryAfter = safe match {
      case RateLimitedCode => Some(wait.fold(UnavailableRetryAfterSeconds)(retryAfterSeconds))
      case UnavailableCode => Some(UnavailableRetryAfterSeconds)
      case _ => None
    }
    AccountReply(Statuses(safe), AccountJson.failure(safe), CookieEffect.Keep, retryAfter, events)
  }
  private[auth] def rateLimited(wait: Duration): AccountReply = failure(RateLimitedCode, Some(wait), Vector.empty)
  private[auth] val unavailable: AccountReply = failure(UnavailableCode, None, Vector.empty)
  /** A submitted name, kept for an event only when it is a well-formed username. */
  private[auth] def username(value: String): Option[String] = Some(ImperativePolicy.fold(value)).filter(ImperativePolicy.validUsername)

  private val Placeholders = Set(AccountEndpoint.Username, AccountEndpoint.Enrollment)

  /** The endpoint of `method` and `path`, or none; a path parameter that is not a well-formed id of its kind
    * (a username for user actions, an enrollment id for revocation) matches nothing.
    */
  def route(method: String, path: String): Option[AccountRoute] =
    if (!path.startsWith(PathSeparator)) None
    else {
      val segments = path.substring(PathSeparator.length).split(PathSeparator, -1).toVector
      AccountEndpoint.values.iterator.filter(endpoint => endpoint.method == method && endpoint.segments.size == segments.size).flatMap { endpoint =>
        val pairs = endpoint.segments.zip(segments)
        val ids = pairs.collect { case (expected, segment) if Placeholders(expected) => segment }
        val matches = pairs.forall { case (expected, actual) => AccountEndpoint.fills(expected, actual) }
        Option.when(matches)(AccountRoute(endpoint, ids.headOption))
      }.nextOption()
    }
  /** Every endpoint exists while the master switch is on, except signup (`signup.enable`) and invitation issuance
    * (`enrollment.enable`). Resets follow the master switch (AM1); invitation codes are filtered by the core.
    */
  def available(endpoint: AccountEndpoint, settings: ImperativeSettings): Boolean = endpoint match {
    case AccountEndpoint.Signup => settings.signup
    case AccountEndpoint.IssueInvitation => settings.enrollment
    case _ => true
  }
}
