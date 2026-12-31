package ponygirls.auth

import cats.effect.{IO, Resource}
import distage.{Lifecycle, ModuleDef, Tag}
import io.circe.Json
import izumi.functional.bio.{Error2, F}
import java.sql.Connection
import java.time.{Clock, Duration}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import ponygirls.auth.boundary.{ConfiguredTokens, Presented}
import ponygirls.auth.sso.{IdentityKey, SignInAnswer, SignInDispatch, SignInProviders, SignInReturn, SignInStart, SignInStarted}
import ponygirls.runtime.{CatsIOInjector, CheckedIO, JdbcDatabase, JdbcFailure}
import scala.util.Using

/** Long-lived parts of the accounts: the in-memory windows (the per-client sign-in window among them) and the
  * credential gate, which every password sign-in passes with imperative accounts on or off and whose second bound the
  * derivations of signed-in callers pass (`CredentialGate`: one object, so a service that has the one has the other);
  * the shared dispatcher over them; the clock of the imperative core; and the password derivations, which hold the
  * service's hasher and make every derivation outside the units of work of the account storage
  * (`PasswordDerivations`). `signIn`: the dispatcher of provider sign-in over the same windows and gate, in a runtime
  * that was given the registry of providers; a runtime without it has none, and the service then has no route of
  * provider sign-in. */
final class ImperativeRuntime private (val api: ImperativeAccountApi, private[auth] val limiter: AttemptLimiter, private[auth] val gate: CredentialGate,
  val clock: Clock, private[auth] val derivations: PasswordDerivations, private[auth] val signIn: Option[SignInDispatch[CheckedIO]])
object ImperativeRuntime {
  def resource(clock: Clock, hasher: PasswordHasher): Resource[IO, ImperativeRuntime] = resource(clock, hasher, CredentialGate.resource)
  /** With provider sign-in: `providers` is the registry of the process (`IdentityProviders.resource`), the one every
    * load of the configuration is given (`SignInSettings.load`). */
  def resource(clock: Clock, hasher: PasswordHasher, providers: SignInProviders[CheckedIO]): Resource[IO, ImperativeRuntime] =
    resource(clock, new PasswordDerivations(hasher), CredentialGate.resource, Some(providers))
  /** With the gate `gate` builds, for tests of a saturated gate. */
  private[auth] def resource(clock: Clock, hasher: PasswordHasher, gate: Resource[IO, CredentialGate]): Resource[IO, ImperativeRuntime] =
    resource(clock, new PasswordDerivations(hasher), gate)
  /** With the derivations given, for tests that observe them. */
  private[auth] def resource(clock: Clock, derivations: PasswordDerivations, gate: Resource[IO, CredentialGate]): Resource[IO, ImperativeRuntime] =
    resource(clock, derivations, gate, None)
  /** With or without the registry of providers. */
  private[auth] def resource(clock: Clock, derivations: PasswordDerivations, gate: Resource[IO, CredentialGate],
      providers: Option[SignInProviders[CheckedIO]]): Resource[IO, ImperativeRuntime] = {
    val signIn = providers.fold(new ModuleDef {
      make[Option[SignInDispatch[CheckedIO]]].fromValue(None)
    })(registry => AccountModule.signIn[CheckedIO] ++ new ModuleDef {
      make[SignInProviders[CheckedIO]].fromValue(registry)
      make[Option[SignInDispatch[CheckedIO]]].from((dispatch: SignInDispatch[CheckedIO]) => Option(dispatch))
    })
    val graph = AccountModule.checkedCredentials ++ signIn ++ new ModuleDef {
      make[Clock].fromValue(clock)
      make[AttemptLimiter].from((now: Clock) => new AttemptLimiter(AttemptLimiter.Capacity, AttemptLimiter.RequestsPerAddress, now))
      make[PasswordDerivations].fromValue(derivations)
      make[CredentialGate].fromResource(Lifecycle.makePair(gate.allocated))
      make[ImperativeAccountApi]
      make[ImperativeRuntime]
    }
    CatsIOInjector().produceGet[ImperativeRuntime](graph).toCats[IO]
  }
}

/** The configuration one account decision uses. A service reads it from its own supplier, which a reload replaces. */
trait AccountSnapshot[S] {
  /** The declared users, reconciled into the shared tables at install. */
  def users: Vector[AccountUser]
  def declared: DeclaredDirectory
  /** Present exactly while the master switch of imperative accounts is on. */
  def imperative: Option[ImperativeSettings]
  def configured: ConfiguredTokens
  /** Whether a decision admitted under this snapshot still holds under `current`, a later one. */
  def unchangedIn(current: S): Boolean
}

/** The scopes of tokens. A token carries the list of scopes it was given: the store keeps the list in its order and
  * answers it unchanged, compares no scope and derives no right from one. Which lists a service admits, and what each
  * grants, is the service's (`AccountRules.scopes`). `Api` is the list of a service with one authority, whose issued
  * and configured tokens carry the owner's whole API authority: the standard rules admit it and no other. */
object AccountScopes {
  val Api: Vector[String] = Vector("api")
  /** The most scopes one token carries. */
  val Maximum = 16
  /** What a list of scopes is, whatever a service admits: one to sixteen distinct non-empty texts without control
    * characters. */
  def wellFormed(scopes: Vector[String]): Boolean =
    scopes.nonEmpty && scopes.size <= Maximum && scopes.distinct.size == scopes.size && scopes.forall(scope => scope.nonEmpty && !scope.exists(_.isControl))
}

/** Who a credential authenticates: the user and the token (configured, issued or session) it presents. */
final case class Authority(userId: String, userType: String, tokenId: String)
/** A credential the boundary selected and the authority it resolved to. */
final case class Captured(authority: Authority, presented: Presented)
final case class AccountView(user: AccountUser, tokens: Vector[AccountToken])
/** A credential's authority with what a service's own routes need of its account, read with it: the display name of
  * its directory entry and whether it acts as an administrator. `administrator` is the account's effective
  * administrator flag (declared, or of an active imperative account while the master switch is on) on a browser
  * session, and never true for a bearer token. */
final case class Identified(captured: Captured, displayName: String, administrator: Boolean)

/** Why the account service refused. Each service maps a refusal to its own failure. */
enum AccountRefusal {
  case InvalidCredentials, BrowserSessionRequired, AuthorityChanged, InvalidTokenScopes, ConfiguredTokenImmutable
}
final case class AccountRefused(refusal: AccountRefusal) extends RuntimeException(refusal.toString)

/** Why a service's own route refused an authenticated caller. Each service maps a refusal to its own failure. */
enum CallerRefusal {
  /** The route serves the other kind of credential (bearer token or browser session). */
  case CredentialKindNotServed
  /** A browser-session request without exactly one well-formed `X-Account-Actor`. */
  case ActorRequired
  /** A browser-session request whose `X-Account-Actor` names another account. */
  case ActorMismatch
}
final case class CallerRefused(refusal: CallerRefusal) extends RuntimeException(refusal.toString)

/** Whether a password that is a bearer secret signs in: the secret of a configured token or of a live issued token.
  * There is no default: each service states its choice. */
enum BearerSecretPasswords {
  /** It signs in like any other password that verifies. */
  case Accepted
  /** It is refused exactly as a wrong password is, after the same verification: on a declared user's login, and on
    * every verification of the imperative core (an imperative login, a password proof). */
  case Refused
}

/** What a service learns of a caller of its own routes beyond the credential. Each value names the reads it costs; there
  * is no default. */
sealed trait CallerReads[C] {
  def read[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], select: S => Presented): IO[C]
  def captured(caller: C): Captured
}
object CallerReads {
  /** The credential's authority: exactly the reads of `DeclarativeAccountService.resolve`, nothing more. */
  case object CredentialOnly extends CallerReads[Captured] {
    def read[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], select: S => Presented): IO[Captured] = service.resolve(select)
    def captured(caller: Captured): Captured = caller
  }
  /** `DeclarativeAccountService.identify`: the authority, the display name and, for a browser session, the administrator
    * flag (for an imperative account one more read of its row, in the same transaction). */
  case object WithAdministrator extends CallerReads[Identified] {
    def read[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], select: S => Presented): IO[Identified] = service.identify(select)
    def captured(caller: Identified): Captured = caller.captured
  }
}

/** What the account service tells its consumer, with identifiers that are not secrets. There is no default: each service
  * states its choice. */
enum AccountLifecycle {
  /** Nothing is told, and nothing is read to tell it. */
  case Unobserved
  /** `credentialEnded`: a browser session (`session-<uuid>`) that a sign-out deleted or a sign-in, sign-up, redemption or
    * recovery replaced, or an issued token (`issued-<uuid>`) revoked; the id is the one the committing operation
    * deleted or replaced. `accountChanged`: an account whose rights ended or changed (sessions or tokens revoked in
    * bulk, disabled or enabled, disabled or deleted by a reconciliation of the accounts that nobody can sign in to,
    * activated by sign-up, redemption or approval, its password or administrator role
    * changed, its declared entry, administrator flag or configured tokens changed or removed by a reload, its
    * imperative accounts suspended or restored by the master switch). Told once the commit succeeded, never after a
    * rollback, in a region that cannot be cancelled and whether or not releasing the connection afterwards fails; each
    * callback on its own: one that fails is reported to `log` (one line, kind and id, no secret) and changes neither
    * the operation's result nor the other notifications. A reload tells after its consumer published the configuration,
    * and tells what differs from the configuration of the last installation that ended without a failure: one whose
    * installation failed tells nothing, and the reload after it tells the changes of both. What the reconciliation of
    * its installation ended is told before, when the unit of work that ended it committed.
    * The callbacks run on the operation's fiber: they must be quick and must not block. */
  case Observed(credentialEnded: String => IO[Unit], accountChanged: String => IO[Unit], log: String => IO[Unit])
}

/** How startup and every reload install the declared directory. There is no default: each service states its choice. */
sealed trait DeclaredInstallation[-S]
object DeclaredInstallation {
  /** The shared check against imperative accounts and the reconciliation, in one transaction of the account storage. */
  case object Reconciled extends DeclaredInstallation[Any]
  /** The service's own installation. It must make the shared check and the reconciliation in the transaction of its own
    * rule: `SharedAccountStorage.checked` does so over the shared tables. */
  final case class Own[S](install: S => IO[Unit]) extends DeclaredInstallation[S]
}

/** What a unit of work that only reads may ask of the account storage: the calls of [[AccountStore]] that write
  * nothing and exclude nothing. Each reads what units of work that ended wrote, in a transaction also what the
  * transaction itself wrote before, and nothing of any other unit.
  * `directory`, `activeImperativeUsers`, `tokens` and `administrator` each answer from one state of the store.
  * `browser` and `bearer` read the credential and then the fingerprint of its owner: a store may read the two at
  * different states, so that a unit that ended between them is seen by the second read alone. */
trait AccountReads {
  /** The declared users plus, while the master switch is on, the active imperative users. */
  def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser]
  def activeImperativeUsers(): Int
  def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential]
  def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential]
  def tokens(owner: String): Vector[AccountToken]
  /** The effective administrator flag of an account, as `ImperativeAccounts.administrator` states it: the declared
    * flag of an enabled declared user, or the flag of an active imperative user while the master switch is on; false
    * for anyone else. Whether a session of the account is live is the caller's. */
  def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean
  /** Whether the credential is live, judged by its kind: a session's credential by the session stored under its
    * digest, with its id and its owner, as `browser` judges one; a bearer's by the token so stored, not revoked and
    * with an owner whose state lets it authenticate, as `bearer` judges one. A re-check of a credential that a unit
    * resolved before. The members below `administrator` are stated by every store of the library; a view that wraps
    * a store and states nothing of one refuses it ([[AccountReads.unstated]]): it must pass the call on. */
  def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = AccountReads.unstated("live")
  /** `bearer`, with what the token's row says of the right it acts by: the scopes it was given, in their order, and
    * whether configuration manages it. The one read of the one row that `bearer` makes. */
  def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = AccountReads.unstated("grant")
  /** The grant of a bearer's credential, read again from its row, for a unit that acts by a token it has pinned:
    * none for a session's credential, and none unless `live` holds of the bearer's. */
  def grant(users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = AccountReads.unstated("grant")

  // ---- for a service whose own account port runs the units and reconciles the declared directory in each (Manure's
  // `AuthTxn`, slice G3+). Every store of the library states each; a view that states nothing of one refuses it. ----

  /** Whether the credential stored under `digest` with this id and this owner is live, for a caller that holds the
    * three and not the credential's kind: a session so stored, as `browser` judges one, or else a token so stored,
    * as `bearer` judges one. The session is read first, and the token only when no live session is stored so: one or
    * two reads of the rows, and the owner's fingerprint where the rules ask it. */
  def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = AccountReads.unstated("live")
  /** Whether the stored fingerprints of the declared directory are those of `users`: every declared user's
    * fingerprint is current and every other one is disabled, which is exactly when `AccountStore.reconcile(users)`
    * would take no lock and write nothing. One read of the fingerprints, the one `reconcile` begins with, compared
    * in the process: no lock, no write, and the service's effects are told nothing. For a service that reconciles
    * before it judges a credential: a unit that only reads asks this, and the service runs the work in a unit that
    * may write when the answer is no. What `reconcile` refuses of `users` this refuses (`config`). */
  def reconciled(users: Vector[AccountUser]): Boolean = AccountReads.unstated("reconciled")
}
object AccountReads {
  /** The refusal of a view of the account storage that states nothing of an operation: a fault of the wiring, which
    * ends the unit of work. */
  private[auth] def unstated(operation: String): Nothing =
    throw new UnsupportedOperationException(s"account storage: this view of the store does not state `$operation`")
}
/** One transaction's account storage: the shared tables of sessions, issued tokens, declared-directory fingerprints
  * and imperative users, and the indexing preferences. Every method runs in the caller's transaction. Its reads are
  * [[AccountReads]]; what it adds writes, or excludes other units of work.
  *
  * '''No password derivation in a unit of work''' (owner decision Q266). No call here verifies or hashes a password,
  * and none takes a hasher: a password check costs a tenth of a second and more, and a unit of work that made one would
  * hold the store's exclusion for it (on a store whose writing units run one at a time, every other write of the
  * service). The two calls that depend on a derivation, `loginReplacing` and `imperative`, take [[Derived]] instead:
  * the results of the derivations made before the unit began, each bound to the material it was computed against.
  * They name the material themselves, from the rows as the unit reads them, and use a yes or no only for exactly that
  * material; an operation that lacks the derivation it needs raises [[DerivationRequired]], which the caller must let
  * end the unit, so that nothing of it is written ([[PasswordDerivations]] makes the derivation with no unit open and
  * runs the operation in a new unit). A sign-in costs one derivation, whatever lock starts or ends, whichever account
  * comes or goes and whether or not its password ceases or comes to be one the service refuses between its two units;
  * each of the two calls asks for a second one only when the hash it is judged against was replaced ([[Derived]]
  * states the rules). Every decision other than the derivation's yes or no is taken inside the unit that completes,
  * under its exclusion: the standing of the user, the lock schedules and their counters, the second factor's step, the
  * sessions. */
trait AccountStore extends AccountReads {
  /** Refuses a declared id or login of an existing imperative account, then reconciles `users`. It excludes every
    * other installation and every operation of the imperative core that takes the directory's exclusion
    * (`AccountRepository.lockDirectory`: the directory lock, where the store excludes by a lock): of two of them one
    * takes effect after the other, or one fails with the store's `conflict-with-writer`. */
  def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit
  /** The declared sign-in: a session for the declared user `login` selects among `users`, when `derived` holds that
    * `password` is the password of that user's hash, and the end of the presented session `previous` when it is valid.
    * The material is the hash of the selected user in `users`, and only a result made against exactly it signs in. A
    * login that selects none is `unauthorized` whatever the password: the check this sign-in already made stands for
    * it, and a sign-in that made none needs one against the dummy hash. A sign-in that was verified against the dummy
    * hash and whose login now selects a user, and one whose password ceased or came to be one the service refuses
    * since it was verified against that user's hash, is `unauthorized` without a second derivation; one verified
    * against a hash that was replaced since needs the derivation against the new one ([[Derived.signInDiscarded]],
    * [[Derived.signInAttempted]]). A login that selects none, a wrong password and a missing derivation are decided
    * before any lock and any write, the first two as `unauthorized`, the last as [[DerivationRequired]]. The user's
    * standing is judged afterwards, under the owner's exclusion, against the fingerprint row. */
  def loginReplacing(users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin
  def logout(users: Vector[AccountUser], secret: String): Unit
  /** A token of the session's user with the scopes of a service with one authority (`AccountScopes.Api`). */
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued
  /** A token with the list of scopes it is given: one to sixteen distinct non-empty texts without control characters,
    * which the service's rule admits (`AccountRules.scopes`), kept in their order and answered unchanged by `tokens`
    * and by this call. A list that is not such a list, or that the rule refuses, is `invalid` before any lock and
    * any write. A view that states no rule of its own has the standard one, which admits `AccountScopes.Api` alone:
    * that is what this default says, and what a view that wraps another must pass on to keep the wrapped store's
    * rule. */
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued =
    if (scopes == AccountScopes.Api) issue(users, session, name) else throw AccountFailure("invalid")
  /** Revokes an issued token of the session's user. Another owner's token is `not-found`; a token that configuration
    * manages is `forbidden`. */
  def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit
  /** The imperative core in this transaction; `directory` reads the merged directory again on every call. What its
    * operations end and change goes into `record`. `derived` is all the core knows of password derivations: an
    * operation that needs one it does not hold raises [[DerivationRequired]] (a sign-in before its first write). */
  def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
    derived: Derived, clock: Clock, record: LifecycleRecord): ImperativeAccounts
  def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences

  // ---- for a service that keeps its own credential boundary and runs the units itself (design `20261201-1843`,
  // 2.5, 2.8, 2.9). Every store of the library states each; a view that wraps a store and states nothing of one
  // refuses it (`AccountReads.unstated`). ----

  /** `installDeclared`, with what a service states beyond the standard installation, in the one unit of work.
    * `imperativeAccountsOn`: whether imperative accounts are on: under `AccountInstallation.Sweeping` the merged
    * directory holds the active imperative accounts exactly then, and an installation that does not sweep does not
    * ask it ([[AccountInstallation]]). It is the switch, not the accounts' settings: `ImperativeSettings` hold the
    * vault of the second factors and exist only once its key file is read, and an installation is made without it.
    * `managed`: the tokens that configuration manages, all of them, or `None` for a service that manages none in the
    * store, whose installation reads and writes no token for it.
    *
    * The managed part runs under the directory's exclusion and, in the installation's one call of the lock order,
    * the exclusion of every owner whose rows it writes. Refused `config`, each judged on the rows as the unit finds
    * them and before any write: a listed id that a row of another owner holds, managed or issued; a listed id that
    * an issued token holds; a listed digest that a row of another id holds, issued or managed, a row that the same
    * installation would remove or write again included; two of the list with one id or one digest; an owner whose
    * issued tokens that are not revoked and listed tokens together exceed the limit of 100. Then each token of the
    * list is added, or its row written again with its digest, name and scopes, its creation time kept, and is
    * active; a managed token that the list no longer has is removed; issued tokens stay. An installation never
    * changes a row's owner, and applies no rule to a listed name. `revoke` refuses a managed token (`forbidden`).
    *
    * Without managed tokens and under the standard rules it is `installDeclared(declared, users)`. */
  def install(imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]]): Unit =
    AccountReads.unstated("install")
  /** The owners' exclusion of the lock order (`AccountSessions.lockOwners` states it), for a unit that will call an
    * operation that takes an owner's exclusion (a sign-in, `issue`, `revoke`, an operation of the core) after it has
    * taken a credential's: it takes the owners' first, by this call, once, with its complete set of owners. */
  def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = AccountReads.unstated("lockOwners")
  /** Takes the credential's own exclusion and answers whether the credential is live, as `live` judges it. While
    * the unit lasts no other unit ends that credential: of two units that pin or end one credential, one takes
    * effect after the other, or one fails with the store's `conflict-with-writer`. It excludes no other credential
    * and no other unit of the owner, and takes no owner's exclusion. PostgreSQL: a lock on the credential's row in
    * the library's table, for writing on a session and shared on a token; every removal of a session and every
    * revocation, rewrite or removal of a token writes that row and so waits for it. In memory: one unit at a time.
    * ClickHouse: nothing to take; of two units that write, the one that commits second is refused. */
  def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = AccountReads.unstated("pin")
  /** A sign-out by the credential, under the session's pin alone: it pins, judges and removes, for a caller that
    * holds no secret. A bearer's credential is `forbidden`; a session that is not live is `unauthorized`, and
    * nothing is removed. It neither takes the owner's exclusion nor waits for a unit that holds it; `logout`, by the
    * secret and under the owner's exclusion, is what the account plane calls. */
  def endSession(users: Vector[AccountUser], session: AccountCredential): Unit = AccountReads.unstated("endSession")
  /** The library's own sessions of this unit, as an object to pass calls on to: for a service that puts sessions of
    * its own between the imperative core and the library's (`imperativeOver`), and adds its part to each call. It
    * is also the library's part of the identity history (`retained`: a fingerprint row under the name). `directory`
    * reads the merged directory and is asked again on every call. What these sessions remove, the service's effects
    * are told of ([[AccountEffects]]). */
  def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = AccountReads.unstated("sessions")
  /** The imperative core in this unit over the sessions a service gives: `imperative` builds it over the library's
    * own. `history` is the whole identity history the core asks: the service's own beside the library's, which
    * `sessions` answers. Nothing is recorded for a lifecycle: the service's sessions see every call. */
  def imperativeOver(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
    derived: Derived, clock: Clock): ImperativeAccounts = AccountReads.unstated("imperativeOver")

  // ---- for a service whose own account port runs the units and reconciles the declared directory in each (Manure's
  // `AuthTxn`, slice G3+). ----

  /** The reconciliation of the declared directory with `users`, the second step of `installDeclared` by itself: for a
    * service that reads its declared users again for every unit of work and reconciles before it judges a credential
    * (a password file that was replaced ends its sessions before one of them is honoured). When the stored
    * fingerprints are those of `users` (`reconciled`) it is that one read, without a lock and without a write.
    * Otherwise it takes the directory's exclusion and then, in one call of the lock order, its scope's owners (the
    * declared owners and the owners with a fingerprint); it writes the fingerprints, removes the sessions of its scope
    * that are not live and, under `OwnerTokens.Revoked`, revokes the issued tokens of every owner of its scope that is
    * not eligible. The service is told as by an installation (`AccountEffects.installing`, `sessionEnded`).
    *
    * It does not make the shared check of the declared ids and logins against the imperative accounts: a start or a
    * reload makes it (`installDeclared`, `install`), and every read of the directory makes it again (`directory`
    * raises a declared id or login that an imperative account holds), so a unit that reconciles and then reads the
    * directory ends without a write when the two collide. Refused `config` under `AccountInstallation.Sweeping`,
    * which is not given here whether the imperative accounts are on. */
  def reconcile(users: Vector[AccountUser]): Unit = AccountReads.unstated("reconcile")
  /** `sessions(directory)` for a boundary whose rows are kept under owner keys of its own. `ownerKey` maps a user id
    * of the service to the owner its rows are kept under (`SharedAccountSessions` states the same over the shared
    * tables: Haystack's is the identity, Manure's a digest of the id); the directory, the users and the credentials
    * these sessions are given and answer have the service's ids, the rows and the exclusions the keys. `retained`
    * answers for a fingerprint row under the name's owner key or, compared without ASCII case, under the name itself.
    * `sessionEnded` is told with the owner as the rows have it, the key. The mapping must be one to one over the
    * directory: two users under one key are refused `config` by every operation that is given them. */
  def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions & IdentityHistory = AccountReads.unstated("sessions")
  /** `installDeclared(declared, users)` with the users it reconciles given by name: for a boundary that derives them
    * from its own (each under its owner key) by a mapping that can fail. `users` is asked for once, after the
    * directory's exclusion is taken and the shared check against the imperative accounts is made, where the
    * reconciliation judges them: a declaration that an imperative account collides with is `config` and `users` is
    * not asked for; a failure of `users` ends the unit after the exclusion and the check, as a refusal of the
    * reconciliation does, and nothing of the installation is written. */
  def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = AccountReads.unstated("installDeclared")
}
/** The account storage as units of work, one per call.
  *
  * '''Failures of the store.''' A unit fails with what `work` threw, and then nothing of it exists. Every other failure
  * is the store's own. A store may bound how long one unit lasts and how much it changes (`unit-too-long`,
  * `unit-too-large`) and may fail a unit because another writer committed first (`conflict-with-writer`, after which the
  * unit may be run again): nothing of such a unit exists. Any other failure of the store leaves the outcome unknown,
  * the whole unit or nothing, unless `afterCommit` says that it committed; a store that knows it could not learn the
  * outcome says `outcome-unknown`. The four codes are those of [[ponygirls.storage.StorageFailureClass]]. */
trait AccountStorage {
  /** One unit of work that may write: committed when `work` returns, rolled back when it throws. */
  def transaction[A](work: AccountStore => A): IO[A]
  /** One unit of work that only reads: its view has no call that writes. It reads what units of work that ended wrote
    * and nothing of any other unit, each call as [[AccountReads]] states. A store may answer every call of the unit
    * from the same state and need not: where it does not, a later call can see a unit that ended after an earlier
    * call. Where the store can run it so, it does not wait for units that write, nor they for it. It leaves nothing
    * behind, so after any failure it may be run again. */
  def read[A](work: AccountReads => A): IO[A]
  /** Whether `failure`, raised by `transaction` after its work returned, came after the commit (releasing the
    * connection failed): what the work did is committed. */
  def afterCommit(failure: Throwable): Boolean
}

/** The service's transaction owner over the database of the shared tables. A unit of work that only reads is a
  * transaction of it as any other. */
trait ConnectionTransactions {
  def transaction[A](work: Connection => A): IO[A]
  /** Whether `failure`, raised by `transaction` after its work returned, came after the commit. */
  def afterCommit(failure: Throwable): Boolean
}
object ConnectionTransactions {
  /** `JdbcTransactionEngine`'s failure for a connection whose close failed after the commit. */
  private val CloseFailed = "database-close-failed"
  /** Over a `JdbcDatabase`: its transactions, and its close failure after a commit. */
  def jdbc(database: JdbcDatabase): ConnectionTransactions = new ConnectionTransactions {
    def transaction[A](work: Connection => A): IO[A] = database.transaction(work)
    def afterCommit(failure: Throwable): Boolean = failure match {
      case JdbcFailure(code, _) => code == CloseFailed
      case _ => false
    }
  }
}

/** `AccountStore` over the shared tables (`AccountSql`, `ImperativeAccountSql`, `IndexingPreferenceSql`). Owner keys
  * are the user ids. `history` adds the service's own retained identities to the fingerprint rows. `rules` are the
  * service's choices about its tokens ([[AccountRules]]); without them the standard ones. `effects` gives, for the
  * connection of a unit, what the service changes with the account rows in that unit ([[AccountEffects]]); without
  * it none. */
final class SharedAccountStorage(transactions: ConnectionTransactions, history: (Connection, IdentityHistory) => IdentityHistory, rules: AccountRules,
    effects: Connection => AccountEffects) extends AccountStorage {
  def this(transactions: ConnectionTransactions, history: (Connection, IdentityHistory) => IdentityHistory, rules: AccountRules) =
    this(transactions, history, rules, _ => AccountEffects.none)
  def this(transactions: ConnectionTransactions, history: (Connection, IdentityHistory) => IdentityHistory) = this(transactions, history, AccountRules.standard)
  def transaction[A](work: AccountStore => A): IO[A] =
    transactions.transaction(c => work(new ConnectionAccountStore(c, fingerprints => history(c, fingerprints), rules, effects(c))))
  /** A transaction as `transaction`'s, under read committed: each statement reads the state at its own start. */
  def read[A](work: AccountReads => A): IO[A] = transactions.transaction(c => work(new ConnectionAccountReads(c, reading)))
  def afterCommit(failure: Throwable): Boolean = transactions.afterCommit(failure)
  /** The installation of a declared directory with the service's own rule on its declared ids. In one transaction, under
    * the directory lock: the shared check against imperative accounts, then `check` on the same connection with the
    * configuration being installed, then the reconciliation. An error `check` raises refuses the installation, and
    * nothing of it is written. */
  def checked[S <: AccountSnapshot[S]](check: (Connection, S) => Unit): DeclaredInstallation[S] = DeclaredInstallation.Own(s =>
    transactions.transaction(c => AccountSql.under(rules, effects(c)).installChecked(c, s.imperative.isDefined, s.declared, s.users, None)(check(c, s))))
  /** [[AccountReads]] on `connection`, in the transaction its owner runs: for a transaction of the service's own on the
    * database of the shared tables that reads the accounts beside its own rows (a unit of the service that judges its
    * caller), with the statements of a unit of work that only reads. Nothing is committed, rolled back or closed here:
    * the transaction is the caller's, and under read committed each statement reads the state at its own start. */
  def reads(connection: Connection): AccountReads = new ConnectionAccountReads(connection, reading)
  /** The operations of a unit that only reads: no effect is ever told by one. */
  private val reading = AccountSql.under(rules)
}
object SharedAccountStorage {
  /** [[AccountStore]] on `connection`, in the transaction its owner runs: the view `transaction` gives its own units,
    * for a service that runs the units itself and keeps rows of its own beside the account rows on the one
    * connection. It is what `MemoryAccountRows.store` is over the in-memory rows of a caller's unit and
    * `ClickHouseAccounts.writing` over the view of a unit of the engine: one shape, [[AccountStore]], whatever keeps
    * the rows. Nothing is committed, rolled back or closed here, and the schema is the caller's to bring up
    * (`AccountSql.initialize`, `ImperativeAccountSql.initialize`, `IndexingPreferenceSql.initialize`). `history` adds
    * the service's own retained identities to the fingerprint rows for `imperative`; `rules` are the service's
    * ([[AccountRules]]); `effects` is what the service changes with the account rows in this unit
    * ([[AccountEffects]]), built over the same connection. */
  def store(connection: Connection, history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects): AccountStore =
    new ConnectionAccountStore(connection, history, rules, effects)
}

/** [[AccountReads]] on a connection whose transaction the caller runs, over the shared tables: `sql` are the account
  * operations of the unit, under the service's rules. */
private[auth] class ConnectionAccountReads(c: Connection, sql: AccountSqlOperations) extends AccountReads {
  def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser] = ImperativeAccountSql.directory(c, settings, declared)
  def activeImperativeUsers(): Int = Using.resource(c.prepareStatement("SELECT count(*) FROM ponygirls_imperative_users WHERE status='active'")) { statement =>
    Using.resource(statement.executeQuery()) { result => result.next(); result.getInt(1) }
  }
  def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = sql.browser(c, users, secret)
  def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = sql.bearer(c, users, secret)
  def tokens(owner: String): Vector[AccountToken] = sql.tokens(c, owner)
  def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
    ImperativeAccountSql.administrator(c, settings, declared, userId)
  override def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = sql.live(c, users, credential)
  override def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = sql.grant(c, users, secret)
  override def grant(users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = sql.grant(c, users, bearer)
  override def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = sql.live(c, users, owner, id, digest)
  override def reconciled(users: Vector[AccountUser]): Boolean = sql.reconciled(c, users)
}
/** [[AccountStore]] on a connection whose transaction the caller runs, over the shared tables (`AccountSql`,
  * `ImperativeAccountSql`, `IndexingPreferenceSql`, `SharedAccountSessions`): every operation tells `effects`, the
  * service's over this unit's connection. */
private[auth] final class ConnectionAccountStore private (c: Connection, history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects,
    sql: AccountSqlOperations) extends ConnectionAccountReads(c, sql) with AccountStore {
  def this(c: Connection, history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects) =
    this(c, history, rules, effects, AccountSql.under(rules, effects))
  override def install(imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]]): Unit =
    sql.install(c, imperativeAccountsOn, declared, users, managed)
  override def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = sql.lockOwners(c, declarative, imperative)
  override def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = sql.pin(c, users, credential)
  override def endSession(users: Vector[AccountUser], session: AccountCredential): Unit = sql.endSession(c, users, session)
  override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = sessions(directory, identity)
  override def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions & IdentityHistory =
    new SharedAccountSessions(c, ownerKey, directory, rules, effects)
  override def imperativeOver(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
      derived: Derived, clock: Clock): ImperativeAccounts = ImperativeAccountSql.accounts(c, settings, declared, sessions, history, derived, clock)
  override def reconcile(users: Vector[AccountUser]): Unit = sql.reconcile(c, users)
  def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = ImperativeAccountSql.installDeclared(c, declared)(sql.reconcile(c, users))
  override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = ImperativeAccountSql.installDeclared(c, declared)(sql.reconcile(c, users))
  def loginReplacing(users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin =
    sql.loginReplacing(c, users, login, password, derived, previous)
  def logout(users: Vector[AccountUser], secret: String): Unit = sql.logout(c, users, secret)
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = sql.issue(c, users, session, name)
  override def issue(users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued = sql.issue(c, users, session, name, scopes)
  def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = sql.revoke(c, users, session, id)
  def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
      derived: Derived, clock: Clock, record: LifecycleRecord): ImperativeAccounts = {
    val sessions = new SharedAccountSessions(c, identity, directory, rules, effects)
    ImperativeAccountSql.accounts(c, settings, declared, new RecordingSessions(sessions, sessions.establishing, record), history(sessions), derived, clock)
  }
  def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = IndexingPreferenceSql.store(c, service, policy)
}

/** Cats boundary for the existing http4s and service callers. Build the policy once at service startup; the
  * service's credential runtime and transaction owner outlive it.
  *
  * `events`: the sink of the service's account events, the function it gives its account plane for the events of a
  * reply (`AccountPlaneSettings.audit`). A service built with it is reconciled at an installation (`install`): at the
  * first of the process, and at that of a reload whose configuration differs, in the master switch or in the
  * identities it assigns to declared users, from the one last reconciled. The accounts that nobody can sign in to are
  * then ended in units of work of their own, whose events no reply carries: the sink is given those of each unit
  * once it committed, and a sink that fails fails the installation. A service built without it, which is the
  * construction of before, is not reconciled at an installation, so that nothing is ended without its event; it is
  * reconciled by its requests, whose replies carry the events (the users list, the sign-in of an assigned identity,
  * an approval). */
final class DeclarativeAccountService[S <: AccountSnapshot[S]: Tag](storage: AccountStorage, current: () => S, runtime: ImperativeRuntime,
    indexing: IndexingService, indexingPolicy: IndexingPolicy, passwords: BearerSecretPasswords, installation: DeclaredInstallation[S],
    lifecycle: AccountLifecycle, events: Option[AccountEvent => IO[Unit]] = None) {
  val policy: AccountPolicy[CheckedIO, S] = AccountModule.declared(storage, current, runtime, indexing, indexingPolicy, passwords, installation, lifecycle, events)
  def install(s: S): IO[Unit] = policy.install(s).rethrow
  def reloaded(next: IO[S], publish: Either[Throwable, S] => IO[Unit]): IO[Either[Throwable, S]] =
    policy.reloaded(AccountIO.reload(next, publish)).map(_.left.map(_.cause))
  def suspended(s: S): IO[Int] = policy.suspended(s).rethrow
  def resolve(select: S => Presented): IO[Captured] = policy.resolve(select).rethrow
  def live(captured: Captured): IO[Boolean] = policy.live(captured).rethrow
  def identify(select: S => Presented): IO[Identified] = policy.identify(select).rethrow
  def standing(captured: Captured): IO[Option[Identified]] = policy.standing(captured).rethrow
  def admitting[A](clientAddress: String)(attempt: LoginAttempt => IO[A])(established: A => Boolean): IO[Either[Duration, A]] =
    policy.admitting(clientAddress)(a => AccountIO.checked(attempt(a)))(established).rethrow
  def login(attempt: LoginAttempt, login: String, password: String, previous: Option[String]): IO[Option[SignedIn]] =
    policy.login(attempt, login, password, previous).rethrow
  def imperativeLogin(attempt: LoginAttempt, s: S, settings: ImperativeSettings, body: Json, presented: Option[String], clientAddress: String): IO[AccountReply] =
    policy.imperativeLogin(attempt, s, settings, body, presented, clientAddress).rethrow
  def imperativeRequest(s: S, settings: ImperativeSettings, method: String, path: String, body: Option[Json], actor: Vector[String],
      presented: Option[String], clientAddress: String): IO[AccountReply] =
    policy.imperativeRequest(s, settings, method, path, body, actor, presented, clientAddress).rethrow
  def indexingRequest(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String], clientAddress: String): IO[AccountReply] =
    policy.indexingRequest(s, method, path, body, actor, presented, clientAddress).rethrow
  def signInStart(s: S, request: SignInStart): IO[SignInStarted] = policy.signInStart(s, request).rethrow
  /** An answer, or `AccountFailure("not-found")` in a service without the sign-in dispatcher. A failure outside every
    * declared refusal (a store that is not reached) is the outcome `unavailable`, sent to `/`. */
  def signInReturn(s: S, request: SignInReturn): IO[SignInAnswer] =
    policy.signInReturn(s, request).handleError(_ => Right(SignInDispatch.unavailable)).rethrow
  def signInMethods(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String], clientAddress: String): IO[AccountReply] =
    policy.signInMethods(s, method, path, body, actor, presented, clientAddress).rethrow
  def logout(captured: Captured, actor: Option[Vector[String]]): IO[Unit] = policy.logout(captured, actor).rethrow
  def account(captured: Captured): IO[AccountView] = policy.account(captured).rethrow
  def issue(captured: Captured, name: String, requested: Vector[String], actor: Vector[String]): IO[AccountIssued] =
    policy.issue(captured, name, requested, actor).rethrow
  def revoke(captured: Captured, id: String, actor: Vector[String]): IO[Unit] = policy.revoke(captured, id, actor).rethrow
}

/** The declared users' accounts over the shared tables: credential resolution (configured tokens first, then issued
  * tokens; browser sessions), password login, the five account endpoints' operations and the imperative and indexing
  * dispatch. Every account decision reads the configuration once through `current` (in the transaction where the
  * operation has one), so a reload published meanwhile decides it; every decision uses the merged directory. SQL
  * callbacks never acquire another connection or run an effect synchronously. Issued tokens carry `AccountScopes.Api`.
  *
  * The master switch of imperative accounts is so judged in the unit that writes (owner decision Q280): a session
  * whose account the switch suspended between the route's check and the unit is refused there, and the unit writes
  * nothing (`issue`, `revoke`, the units of a sign-in and of the imperative dispatcher; an indexing request whose
  * configuration is no longer the one it was admitted under is `conflict`). `issue` and `revoke`, whose route renews
  * the session after them, judge the switch a second time when their write returned (owner decision Q299), so that
  * a switch published off while the unit ran refuses it too. Two operations read the configuration
  * before their unit: `account`, which writes nothing, and `logout`, whose reply is its unit's own (the route does
  * not renew a session it ended), so that the reply and the rows agree either way.
  *
  * Units of work that only read are the storage's `read`: the resolution of a credential (`resolve`, `live`,
  * `identify`, `standing`), the presented session of an account request, `account`, `suspended` and the directory a
  * reload announces. Everything else is a `transaction`: it writes, or it is a request of the imperative or indexing
  * dispatcher, of which none is known to only read before it runs: it may exclude the other units of work of its
  * owner or of the directory and write, also when it answers a read, or be refused before either.
  *
  * No password is verified or hashed while a unit of work is open (owner decision Q266): the runtime's
  * `PasswordDerivations` make each derivation between the units of an operation. An operation that derives is
  * therefore more than one transaction: each one that lacks a derivation ends without writing, and the one that
  * lacks none decides and commits. The configuration is read in each of them, so the last reads it last.
  */
private[auth] final class DeclarativeAccountPolicy[F[+_, +_]: Error2, S <: AccountSnapshot[S]](storage: AccountWork[F],
    snapshots: AccountDirectory[F, S], runtime: CredentialProgram[F], clock: Clock, indexing: IndexingService,
    indexingPolicy: IndexingPolicy, passwords: BearerSecretPasswords, observer: Option[AccountObserver[F]],
    signIn: Option[SignInDispatch[F]], events: Option[AccountEventSink[F]]) extends AccountPolicy[F, S] {
  import DeclarativeAccountPolicy.*
  import snapshots.current
  private def refuse(refusal: AccountRefusal): Nothing = throw AccountRefused(refusal)
  private def directory(store: AccountReads, s: S): Vector[AccountUser] = store.directory(s.imperative, s.declared)

  // ---- lifecycle ----

  /** Each notification on its own: a callback that fails is reported to `log` (kind and id, no secret) and changes
    * nothing else; a failing report changes nothing either. */
  private def tell(watch: AccountObserver[F], credentials: Vector[String], accounts: Vector[String]): F[Nothing, Unit] = {
    def one(kind: String, id: String, callback: String => F[NotificationFailure, Unit]): F[Nothing, Unit] =
      callback(id).catchAll(failure => watch.log(s"account lifecycle: $kind $id not delivered (${failure.kind})").catchAll(_ => F.unit))
    F.traverse_(credentials.distinct)(one(CredentialEnded, _, watch.credentialEnded)) *>
      F.traverse_(accounts.distinct)(one(AccountChanged, _, watch.accountChanged))
  }
  private val afterCommit: Option[LifecycleRecord => F[Nothing, Unit]] = observer.map(watch => record => tell(watch, record.credentials, record.accounts))

  /** Startup and every reload (design §4.8.5): under the directory lock, a declared id or login equal to an
    * active or disabled imperative account fails closed before the declared directory is reconciled; an `Own`
    * installation adds the service's rule in the same transaction. Then `s` is remembered as the configuration last
    * installed, and after that, in a service that gave the sink of its events, the imperative accounts are reconciled
    * under `s` (`reconcile`). An installation that ended so, without a failure, is the one a reload tells its changes
    * against (`AccountDirectory.completed`): after one whose reconciliation failed, the next reload still tells what
    * differs from the configuration before it. */
  def install(s: S): F[AccountProblem, Unit] = (snapshots.ownInstallation match {
    case None => storage.write((store, _) => store.installDeclared(s.declared, s.users), None)
    case Some(own) => own(s)
  }) *> snapshots.remember(s) *> F.traverse_(events.toList)(reconcile(s, _)) *> snapshots.complete(s)
  /** The whole reconciliation of the accounts that nobody can sign in to, under `s`, the configuration just installed:
    * when `s` differs, in the master switch of imperative accounts or in the identities it assigns to declared users,
    * from the configuration under which a reconciliation last committed in this process. There is none when the
    * process starts, and none from the moment a reconciliation begins until its last unit has committed: after one
    * that failed the next installation reconciles again, also of a configuration that is already installed. The
    * loop of units is the dispatcher's (`ImperativeDispatch.reconcile`), the units and their events `reconciling`'s.
    * With the master switch off there is no unit, and `s` is the configuration last reconciled all the same: the
    * switch going on is a difference. */
  private def reconcile(s: S, sink: AccountEventSink[F]): F[AccountProblem, Unit] = snapshots.reconciled.flatMap { last =>
    if (last.exists(before => before.imperative.isDefined == s.imperative.isDefined && assignments(before) == assignments(s))) F.unit
    else snapshots.reconciledUnder(None) *> runtime.api.reconcile(s.imperative, reconciling(s, sink)) *> snapshots.reconciledUnder(Some(s))
  }
  /** The units of the core at an installation: under `s`, the configuration being installed, which they are handed
    * and never ask the supplier for, since the service publishes it only afterwards. They are not units of
    * `transactions`: they are what its check waits for.
    *
    * What a unit reconciled is told where an observed lifecycle is told of a unit of the core, and as that is: once
    * the unit committed and never after a rollback, in a region that cannot be cancelled, and also when releasing
    * the connection failed after the commit. The lifecycle is told first, then the sink is given every account the
    * unit changed, as `account.sso.superseded` with the client `AccountEvent.Installation`. So the events of a unit
    * are written before the next unit begins and before a failure of a later one ends the installation: no other
    * record of them exists. */
  private def reconciling(s: S, sink: AccountEventSink[F]): ImperativeUnit[F] = new ImperativeUnit[F] {
    def run[A](derived: Derived)(work: ImperativeAccounts => A): F[AccountAbort, A] = F.unit.flatMap { _ =>
      val changed = new AtomicReference(Vector.empty[Reconciled])
      storage.password({ (store, record) =>
        val core = store.imperative(s.imperative, s.declared, () => directory(store, s), derived, clock, record)
        val result = work(core)
        changed.set(core.reconciled)
        result
      }, Some(record => F.traverse_(afterCommit.toList)(_(record)) *>
        F.traverse_(changed.get)(account => sink.write(AccountEvent.superseded(account, AccountEvent.Installation)))))
    }
  }
  /** One reload: the next configuration is installed and its result `publish`ed (a failure included: every request then
    * fails closed until the configuration is repaired); then, observed, the accounts it changed against the configuration
    * of the last installation that ended without a failure are told. Installing, publishing and telling cannot be
    * cancelled; a notification that fails does not change the result. */
  def reloaded(reload: AccountReload[F, S]): F[ReloadFailure, S] = {
    def publish(result: Either[ReloadFailure, S]): F[ReloadFailure, S] = reload.publish(result) *> F.fromEither(result)
    def installing(s: S): F[ReloadFailure, S] = reload.installing(install(s)).as(s)
    observer match {
      case None => reload.load.flatMap(installing).attempt.flatMap(publish)
      case Some(watch) => reload.load.attempt.flatMap {
        case Left(failure) => publish(Left(failure))
        case Right(s) => reload.uncancelable {
          snapshots.completed.flatMap { before =>
            installing(s).attempt.flatMap(publish).flatMap(installed => F.traverse_(before.toList)(announce(watch, _, installed)).as(installed))
          }
        }
      }
    }
  }
  /** The declared accounts whose entry, administrator flag or configured tokens differ, and, when the master switch went
    * off or on, the imperative accounts it suspends or restores (one more read, only when observed). */
  private def announce(watch: AccountObserver[F], before: S, after: S): F[Nothing, Unit] = {
    val declared = (before.users ++ after.users).map(_.id).distinct.filter(id =>
      before.users.find(_.id == id) != after.users.find(_.id == id) || before.declared.admins(id) != after.declared.admins(id) ||
        !after.configured.sameFor(before.configured, id))
    val switched = (before.imperative, after.imperative) match {
      case (Some(_), None) => Some(before)
      case (None, Some(_)) => Some(after)
      case _ => None
    }
    val imperative = switched.fold(F.pure(Vector.empty[String])) { on =>
      storage.advisoryRead(store => store.directory(on.imperative, on.declared).filter(_.origin == AccountOrigin.Imperative).map(_.id))
        .catchAll(failure => watch.log(s"account lifecycle: imperative accounts not read (${failure.kind})").catchAll(_ => F.unit).as(Vector.empty))
    }
    imperative.flatMap(ids => tell(watch, Vector.empty, declared ++ ids))
  }
  /** Active imperative accounts that the master switch being off suspends. */
  def suspended(s: S): F[AccountProblem, Int] = if (s.imperative.nonEmpty) F.pure(0) else storage.read(_.activeImperativeUsers())

  // ---- credentials ----

  private def authority(c: AccountCredential): Authority = Authority(c.userId, c.userType, c.tokenId)
  private def user(users: Vector[AccountUser], id: String): AccountUser = users.find(u => u.id == id && u.enabled).getOrElse(refuse(AccountRefusal.InvalidCredentials))
  private def authenticate(select: S => Presented): F[AccountProblem, Option[Captured]] = snapshots.inspect { s =>
    val presented = select(s)
    val configured = if (presented.cookie) None else s.configured.authenticate(presented.secret)
    (s, presented, configured)
  }.flatMap {
    case (_, presented, Some(token)) => F.pure(Some(Captured(Authority(token.userId, token.userType, token.tokenId), presented)))
    case (s, presented, None) => storage.read { store =>
      val users = directory(store, s)
      val credential = if (presented.cookie) store.browser(users, presented.secret) else store.bearer(users, presented.secret)
      credential.map(c => Captured(authority(c), presented))
    }
  }
  /** `select` chooses the presented credential under the configuration this decision reads. */
  def resolve(select: S => Presented): F[AccountProblem, Captured] = authenticate(select).fromOption(AccountRefused(AccountRefusal.InvalidCredentials))
  def live(captured: Captured): F[AccountProblem, Boolean] = authenticate(_ => captured.presented).map(_.exists(_.authority == captured.authority))
  private def configuredIdentity(s: S, presented: Presented): Option[Identified] =
    if (presented.cookie) None
    else s.configured.authenticate(presented.secret).map(token => Identified(Captured(Authority(token.userId, token.userType, token.tokenId), presented),
      user(s.users, token.userId).displayName, administrator = false))
  /** `authenticate` with the display name and, for a browser session, the administrator flag. The whole decision — the
    * transport rule and the credential `selection` makes, the precedence of configured tokens and the lookup — is taken
    * under one configuration: the current one for a configured token, decided without waiting; for a lookup, the one
    * read inside the callback of its unit of work, so that a reload published while it waited for a connection decides
    * all of it. */
  private def identified(selection: S => Presented): F[AccountProblem, Option[Identified]] =
    snapshots.inspect(s => configuredIdentity(s, selection(s))).flatMap {
      case found @ Some(_) => F.pure(found)
      case None => storage.read { store =>
        val now = current()
        val presented = selection(now)
        configuredIdentity(now, presented).orElse {
          val users = directory(store, now)
          val found = if (presented.cookie) store.browser(users, presented.secret) else store.bearer(users, presented.secret)
          found.map(c => Identified(Captured(authority(c), presented), user(users, c.userId).displayName,
            presented.cookie && store.administrator(now.imperative, now.declared, c.userId)))
        }
      }
    }
  /** `resolve` for a service's own routes: the credential `select` chooses, with its display name and administrator
    * flag. */
  def identify(select: S => Presented): F[AccountProblem, Identified] = identified(select).fromOption(AccountRefused(AccountRefusal.InvalidCredentials))
  /** The captured credential under the current configuration: empty once it no longer authenticates the same authority,
    * otherwise with the display name and administrator flag read now. */
  def standing(captured: Captured): F[AccountProblem, Option[Identified]] =
    identified(_ => captured.presented).map(_.filter(_.captured.authority == captured.authority))
  /** Whether `passwords` keeps `password` from being a password: with `Refused`, the secret of any configured token
    * (enabled owner or not, shared digest or not) or of a live issued token. Every canonical candidate is looked up,
    * whatever the outcome. */
  private def bearerSecret(store: AccountStore, s: S, users: => Vector[AccountUser], password: String): Boolean =
    passwords == BearerSecretPasswords.Refused && Secrets.canonical(password) &&
      (s.configured.configures(password) | store.bearer(users, password).nonEmpty)
  private def browser(store: AccountReads, s: S, captured: Captured): AccountCredential = {
    if (!captured.presented.cookie) refuse(AccountRefusal.BrowserSessionRequired)
    val found = store.browser(directory(store, s), captured.presented.secret).getOrElse(refuse(AccountRefusal.InvalidCredentials))
    if (authority(found) != captured.authority) refuse(AccountRefusal.AuthorityChanged)
    found
  }

  // ---- sign-in and the account operations ----

  /** The declarative password login; a refusal is raised, because it persists nothing (design D27). The session it
    * replaced is the one `loginReplacing` deleted. The password is verified between two transactions: the first names
    * the hash (of the declared user the login selects under the configuration it reads, or the dummy hash) and whether
    * the password is refused as a bearer secret, and ends without a lock or a write; the second finds the result made
    * for exactly that and decides. A refused password is checked as a fresh random secret in its place
    * (`Derivation.SignIn`), so that it fails on the path and with the failure of a wrong password, before any session
    * work. A sign-in whose password ceased or came to be a bearer secret between the two (a token revoked, a reload)
    * is `unauthorized` in the second, without a second derivation (`Derived`, rule 2). */
  private def signIn(login: String, password: String, previous: Option[String]): F[AccountProblem, SignedIn] = runtime.derivations.run { derived =>
    storage.password({ (store, record) =>
      val s = current()
      val users = directory(store, s)
      val refused = bearerSecret(store, s, users, password)
      val result = store.loginReplacing(users, login, password, derived.refusing(_ => refused), previous)
      result.replaced.foreach(replaced => record.ended(replaced.tokenId))
      SignedIn(user(users, result.session.credential.userId), result.session)
    }, afterCommit)
  }
  /** One sign-in attempt of `clientAddress` in the per-client sign-in window (`AttemptLimiter.signIn`). */
  def admitting[E, A](clientAddress: String)(attempt: LoginAttempt => F[E, A])(established: A => Boolean): F[E, Either[Duration, A]] =
    runtime.limits.signIn(clientAddress)(attempt)(established)
  /** The declared password login while imperative accounts are off, in the credential gate; `attempt` is used first. Empty
    * when the gate is full and nothing was verified; a refusal is raised. */
  def login(attempt: LoginAttempt, login: String, password: String, previous: Option[String]): F[AccountProblem, Option[SignedIn]] =
    runtime.limits.use(attempt) *> runtime.limits.run(signIn(login, password, previous))
  /** One database transaction per unit of an imperative operation; it commits whatever the operation returns, so
    * rejections keep their failure counters (design D27), and rolls back when the operation lacks a derivation
    * (`DerivationRequired`). The configuration is read inside the transaction, never taken from
    * the request: a reload published while the request waited (for its body, the credential gate or a derivation)
    * decides it — suspension, creation flags and admin flags take effect, and a failed reload fails it closed. With
    * `Refused`, an operation that completed with a bearer secret as its new password is `weak-password` and rolls back;
    * one refused for another reason keeps that reason (its checks that do not depend on the password come first).
    *
    * The unit's last act: when the identities that the configuration it read assigns to declared users are not those
    * of the configuration last installed, it ends `unavailable` and nothing of it is kept. An installation is
    * remembered before its reconciliation begins, so a unit that decided under other assignments either returned
    * before that, and the reconciliation reads what it left, or is refused here: no unit decides under the earlier
    * assignments once the accounts they left are ended. Until the service has published the configuration it
    * installed, the units that read the earlier one are refused; a reload that changes no assignment refuses none.
    * A service that has installed nothing has installed no assignment: under a configuration that assigns an
    * identity its units are refused until it installs one. */
  private val transactions: ImperativeUnit[F] = new ImperativeUnit[F] {
    def run[A](derived: Derived)(work: ImperativeAccounts => A): F[AccountAbort, A] = storage.password({ (store, record) =>
      val s = current()
      val bearerPassword = new AtomicBoolean(false)
      val result = work(accountCore(store, s, () => directory(store, s), record, derived, bearerPassword))
      if (assignments(s) != snapshots.lastInstalled().fold(Map.empty)(assignments)) throw AccountFailure(ImperativeAccountApi.UnavailableCode)
      (result: Any) match {
        case _: AccountOutcome.Completed[?] if bearerPassword.get => throw AccountFailure(WeakPassword)
        case _ => result
      }
    }, afterCommit)
  }
  private def accountCore(store: AccountStore, s: S, liveDirectory: () => Vector[AccountUser], record: LifecycleRecord, derived: Derived,
      bearerPassword: AtomicBoolean): ImperativeAccounts =
    store.imperative(s.imperative, s.declared, liveDirectory, refusing(store, s, liveDirectory, derived, bearerPassword), clock, record)
  /** The derivations the core may use. With bearer secrets refused, a bearer secret is one the core asks about as
    * refused: it verifies as a wrong password does (`Derivation.Check`), and one offered as a new password is marked
    * in `bearerPassword` (and hashed like any other). Whether a password is a bearer secret is read in the transaction,
    * each time the core asks. */
  private def refusing(store: AccountStore, s: S, liveDirectory: () => Vector[AccountUser], derived: Derived, bearerPassword: AtomicBoolean): Derived =
    passwords match {
      case BearerSecretPasswords.Accepted => derived
      case BearerSecretPasswords.Refused => derived.refusing(password => bearerSecret(store, s, liveDirectory(), password), () => bearerPassword.set(true))
    }
  /** `POST /login` while the master switch is on: declared logins take `signIn`, every other login
    * the imperative decision; the reply is decided after commit. `s` is the snapshot taken after the body
    * was read; it routes the request, and each transaction rereads the configuration. With `Refused`, the sign-in is
    * decided without the presented cookie, so that a wrong or refused password does no session work; once a sign-in
    * succeeded, the presented session, if still live, ends in a transaction of its own. */
  def imperativeLogin(attempt: LoginAttempt, s: S, settings: ImperativeSettings, body: Json, presented: Option[String], clientAddress: String): F[AccountProblem, AccountReply] = {
    def request(previous: Option[String]) =
      AccountRequest(AccountEndpoint.Post, LoginPath, Some(body), Vector.empty, None, previous, clientAddress)
    passwords match {
      case BearerSecretPasswords.Accepted => runtime.api.login(attempt, settings, s.declared, transactions, signIn, request(presented))
      case BearerSecretPasswords.Refused => runtime.api.login(attempt, settings, s.declared, transactions, signIn, request(None)).tap { reply =>
        reply.cookie match {
          case CookieEffect.Set(_) => replacing(presented)
          case CookieEffect.Keep => F.unit
        }
      }
    }
  }
  /** The presented session, when it is still live, ends: the one this transaction deletes. */
  private def replacing(presented: Option[String]): F[AccountProblem, Unit] = F.traverse_(presented.filter(Secrets.canonical).toList) { secret =>
    storage.write({ (store, record) =>
      val users = directory(store, current())
      store.browser(users, secret).foreach { previous =>
        store.logout(users, secret)
        record.ended(previous.tokenId)
      }
    }, afterCommit)
  }
  /** Every account path other than the five existing endpoints. The presented cookie is resolved under the
    * merged directory; the dispatcher revalidates it under its owner's lock before any effect. */
  def imperativeRequest(s: S, settings: ImperativeSettings, method: String, path: String, body: Option[Json], actor: Vector[String],
      presented: Option[String], clientAddress: String): F[AccountProblem, AccountReply] =
    presentedSession(s, presented).flatMap(found =>
      runtime.api.handle(Some(settings), s.declared, transactions, AccountRequest(method, path, body, actor, found, presented, clientAddress)))
  def indexingRequest(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String],
      clientAddress: String): F[AccountProblem, AccountReply] = {
    val transactions = new IndexingUnit[F] {
      def run[A](derived: Derived)(work: ((ImperativeAccounts, IndexingPreferences)) => A): F[AccountAbort, A] = storage.password({ (store, record) =>
        // Called with the account owner locks held, after any wait for a proof slot or those locks. A
        // role-only reload need not change a session fingerprint, so check the admitted snapshot too.
        def liveDirectory(): Vector[AccountUser] = {
          val now = current()
          if (!s.unchangedIn(now)) throw AccountFailure("conflict")
          directory(store, now)
        }
        work((accountCore(store, s, () => liveDirectory(), record, derived, new AtomicBoolean(false)), store.indexing(indexing, indexingPolicy)))
      }, None)
    }
    presentedSession(s, presented).flatMap(found =>
      runtime.api.handleIndexing(indexingPolicy, s.declared, transactions, AccountRequest(method, path, body, actor, found, presented, clientAddress)))
  }
  // ---- provider sign-in: the service's dispatcher, when its runtime has one ----

  private def noSuchRoute: AccountReply = ImperativeAccountApi.failure(ImperativeAccountApi.NotFoundCode, None, Vector.empty)
  def signInStart(s: S, request: SignInStart): F[AccountProblem, SignInStarted] =
    signIn.fold[F[AccountProblem, SignInStarted]](F.pure(SignInStarted(noSuchRoute, None)))(_.start(s.imperative, request))
  /** The deciding unit is a unit of the imperative core as every other: through the storage, on the configuration it
    * reads itself, with the lifecycle record, so that an observed service is told of the session a provider sign-in
    * replaced and of an account it activated. */
  def signInReturn(s: S, request: SignInReturn): F[AccountProblem, SignInAnswer] =
    signIn.fold[F[AccountProblem, SignInAnswer]](F.fail(AccountFailure(ImperativeAccountApi.NotFoundCode)))(_.complete(s.imperative, transactions, request))
  def signInMethods(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String],
      clientAddress: String): F[AccountProblem, AccountReply] = signIn.fold[F[AccountProblem, AccountReply]](F.pure(noSuchRoute))(dispatch =>
    presentedSession(s, presented).flatMap(found =>
      dispatch.methods(s.imperative, transactions, AccountRequest(method, path, body, actor, found, presented, clientAddress))))

  /** The presented cookie's session under the merged directory. */
  private def presentedSession(s: S, presented: Option[String]): F[AccountProblem, Option[AccountCredential]] = presented.filter(Secrets.canonical) match {
    case None => F.pure(None)
    case Some(secret) => storage.read(store => store.browser(directory(store, s), secret))
  }
  /** `actor` is the `X-Account-Actor` values of the request; `None` for a logout without the account protocol. The
    * configuration is the one read before the unit: a sign-out that was admitted ends its session also when the
    * master switch suspended the account meanwhile, and is answered so. */
  def logout(captured: Captured, actor: Option[Vector[String]]): F[AccountProblem, Unit] = snapshots.inspect(identity).flatMap { s =>
    storage.write({ (store, record) =>
      val session = browser(store, s, captured)
      actor.foreach(AccountJson.requireActor(_, session.userId))
      store.logout(directory(store, s), captured.presented.secret)
      record.ended(session.tokenId)
    }, afterCommit)
  }
  def account(captured: Captured): F[AccountProblem, AccountView] = snapshots.inspect(identity).flatMap { s =>
    storage.read { store =>
      val session = browser(store, s, captured)
      AccountView(user(directory(store, s), session.userId), s.configured.listed(session.userId) ++ store.tokens(session.userId))
    }
  }
  /** The master switch judged a second time (owner decision Q299), by a unit that wrote for the session of `owner`
    * after it had read the configuration: when the write has returned and before the unit ends. `users` is the
    * directory the unit read. The master switch has no row: an imperative account it suspends keeps every row as it
    * was, so nothing in the store tells a unit that the switch went off after its first read, while it waited for the
    * owner's exclusion or made its statements. The judgement is of the configuration published now, read from memory
    * (no statement of the store), and its refusal is the first judgement's, `InvalidCredentials`: raised through the
    * unit's work, so nothing of the unit stays. It is made where the unit holds what its store gives it for the owner
    * until its end: the owner's lock on PostgreSQL, the storage's monitor in memory (one unit at a time); on a store
    * without locks (ClickHouse) the unit has written into its own view only, and ends without a block. A declared
    * owner's standing has rows, the fingerprints, which the write judged under that exclusion. What stays: a switch
    * published off after this judgement, so also after the commit and before the route renews the session. */
  private def judgedAgain(users: Vector[AccountUser], owner: String): Unit =
    if (users.exists(user => user.id == owner && user.origin == AccountOrigin.Imperative) && current().imperative.isEmpty)
      refuse(AccountRefusal.InvalidCredentials)
  /** The configuration is read in the transaction, as the session's standing is (owner decision Q280): a reload
    * published while the request waited for it decides the issue. A session whose imperative account the master switch
    * suspended by then is `InvalidCredentials` there, and the unit ends without a row: read before the unit, the
    * earlier configuration let the token be committed for a request that the route, which renews the session under
    * the current one, then refused. The switch is judged again when the row was written (`judgedAgain`). */
  def issue(captured: Captured, name: String, requested: Vector[String], actor: Vector[String]): F[AccountProblem, AccountIssued] = storage.write({ (store, _) =>
    val s = current()
    // Before the scopes: after the request body this is the only lookup of the session, and one that ended is refused as such.
    val session = browser(store, s, captured)
    if (requested != AccountScopes.Api) refuse(AccountRefusal.InvalidTokenScopes)
    AccountJson.requireActor(actor, session.userId)
    val users = directory(store, s)
    val issued = store.issue(users, session, name)
    judgedAgain(users, session.userId)
    issued
  }, None)
  /** The configuration is read in the transaction, as for `issue` and for the same reason: a revocation that is refused
    * revokes nothing and tells the lifecycle nothing. The switch is judged again when the revocation was written. */
  def revoke(captured: Captured, id: String, actor: Vector[String]): F[AccountProblem, Unit] = storage.write({ (store, record) =>
    val s = current()
    val session = browser(store, s, captured)
    AccountJson.requireActor(actor, session.userId)
    if (s.configured.listed(session.userId).exists(_.id == id)) refuse(AccountRefusal.ConfiguredTokenImmutable)
    val users = directory(store, s)
    store.revoke(users, session, id)
    judgedAgain(users, session.userId)
    record.ended(id)
  }, afterCommit)
}
private object DeclarativeAccountPolicy {
  /** The identities that a configuration assigns to declared users: none with the master switch off or without
    * provider sign-in. */
  private def assignments[S <: AccountSnapshot[S]](s: S): Map[IdentityKey, String] = s.imperative.flatMap(_.sso).fold(Map.empty[IdentityKey, String])(_.declared)
  /** `POST /login` relative to `/api/account/v1`. */
  private val LoginPath = "/login"
  /** The account protocol's failure for an unacceptable new password. */
  private val WeakPassword = "weak-password"
  private val CredentialEnded = "credentialEnded"
  private val AccountChanged = "accountChanged"
}
