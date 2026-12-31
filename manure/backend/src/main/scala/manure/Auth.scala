package manure

import java.nio.file.Path
import ponygirls.runtime.{BoundedSecretFile,RuntimeFailure}
import java.security.{MessageDigest, SecureRandom}
import izumi.functional.bio.{Error2,F}
import ponygirls.storage.StorageFailure
import ponygirls.auth.boundary.{ConfigRefusal,ConfiguredTokens,DeclaredIdentityConfig,DeclaredTokenConfig,DeclaredUserConfig,DigestReader,IdentityConfig,KeyFilePolicy,SignInSettings}
import ponygirls.auth.sso.{SignInAnswer,SignInDispatch,SignInProviderRegistry,SignInProviders,SignInReturn,SignInStart,SignInStarted}
import ponygirls.runtime.CheckedIO
import ponygirls.auth.{AccountCredential,AccountFailure,AccountIssued,AccountJson,AccountLogin,AccountOrigin,AccountReads,AccountReply,AccountRequest,AccountSession,AccountSessions,AccountStore,AccountToken,AccountUser,DeclaredDirectory,Derived,IdentityHistory,IndexingPolicy,IndexingPreferences,IndexingService,ImperativeAccounts,ImperativeSettings,LoginAttempt,Secrets}

object SecretCodec:
  private val random = new SecureRandom()
  def token(): String = Secrets.generate()
  def artifactId(): String =
    val bytes = new Array[Byte](16); random.nextBytes(bytes); hex(bytes)
  def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString
  def sha256(bytes: Array[Byte]): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
  def sha256(value: String): String = sha256(Exact.utf8(value))
  def canonical(value: String): Boolean = Secrets.canonical(value)
  def equal(a: String, b: String): Boolean = MessageDigest.isEqual(Exact.utf8(a), Exact.utf8(b))
  /** Whether `candidate` is the secret of `digest`. A candidate that has no UTF-8 form is the secret of none. */
  def verify(candidate: String, digest: String): Boolean =
    try equal(sha256(candidate), digest) catch case _: java.nio.charset.CharacterCodingException => false
  def readHash(path: Path): String = readHash(path,DigestReader.Bounded)
  private[manure] def readHash(path: Path,digests: DigestReader): String =
    // The shared codec permits one terminal LF. Preserve the two startup diagnostics.
    digests.read(path.toString) match
      case Right(digest) => digest
      case Left(ConfigRefusal.UnreadableCredentialFile) => throw RuntimeFailure("credential-file")
      case Left(ConfigRefusal.MalformedCredentialFile) => throw DomainError("bad-envelope")
      case Left(other) => throw new IllegalStateException(other.toString)
  def readToken(path: Path): String =
    val text = BoundedSecretFile.read(path.toAbsolutePath,44).stripSuffix("\n")
    Require(canonical(text), "bad-envelope"); text

final case class TokenRef(id: String, hashFile: Path)
/** An identity of the provider `provider` that signs a declared user in. */
final case class UserIdentity(provider: String, identity: IdentityConfig)
final case class UserConfig(id: String, userType: String, tokens: Vector[TokenRef], displayName: String,
  enabled: Boolean = true, login: Option[String] = None, passwordHashFile: Option[Path] = None, admin: Boolean = false,
  identities: Vector[UserIdentity] = Vector.empty)
object UserConfig:
  def validate(users: Vector[UserConfig]): Unit =
    Require(users.nonEmpty && users.map(_.id).distinct.size == users.size, "bad-envelope")
    Require(users.flatMap(_.login).distinct.size == users.count(_.login.nonEmpty), "bad-envelope")
    users.foreach { user =>
      Require(user.id.nonEmpty && Set("human","agent")(user.userType) &&
        user.login.nonEmpty == user.passwordHashFile.nonEmpty &&
        (user.login.isEmpty || user.userType == "human" && user.login.exists(v => v.nonEmpty && v.length <= 128 && !v.exists(_.isControl))) &&
        (user.tokens.nonEmpty || user.login.nonEmpty) &&
        // Admin ids are recorded in the text provenance columns of imperative accounts, which cannot hold NUL.
        (!user.admin || user.login.nonEmpty && !user.id.contains('\u0000')) &&
        user.tokens.map(_.id).distinct.size == user.tokens.size && user.tokens.forall(t => t.id.nonEmpty && t.hashFile.toString.nonEmpty), "bad-envelope")
    }
object UserConfigs:
  /** The users as the shared module's declared-user configuration. */
  def declared(users: Vector[UserConfig]): Vector[DeclaredUserConfig] = users.map(u => DeclaredUserConfig(u.id,u.userType,u.displayName,
    u.tokens.map(t => DeclaredTokenConfig(t.id,t.hashFile.toString)),u.login,u.passwordHashFile.map(_.toString),u.enabled,u.admin))
  /** The users' identities as the loader of provider sign-in takes them, each user's in the order of its list. */
  def identities(users: Vector[UserConfig]): Vector[DeclaredIdentityConfig] =
    users.flatMap(u => u.identities.map(i => DeclaredIdentityConfig(u.id,i.provider,i.identity)))

/** Synchronous checks against the files and the account rows of the current unit. */
private[manure] trait AccountDirectory:
  def imperative: Option[ImperativeSettings]
  def declared: DeclaredDirectory
  def install(tx: AuthTxn): Unit
  def named(tx: AuthReads): Vector[AccountUser]
  def current(tx: AuthReads): Vector[AccountUser]
  def current(tx: AuthTxn): Vector[AccountUser]
  def bearer(tx: AuthReads,secret: String): Option[Identity]
  def browser(tx: AuthReads,secret: String): Option[Identity]
  def configuredTokens(owner: String): Vector[AccountToken]

/** Reads provisioned hashes for each authentication and grant authorization (the shared per-check configured tokens).
  * Runtime file revocation/rotation therefore cannot leave cached grants live.
  * Plain tokens never enter object identity, logs, exception messages or storage.
  *
  * `providers` is the registry of the kinds of identity providers the process has, and `origins` the service's
  * origins, the API origin first: provider sign-in is loaded from the `sso` block over them at acquisition, and
  * what the loader refuses fails the acquisition ([[SignInConfigurationFailure]]). The shorter constructions have
  * neither a kind nor an origin, so they refuse a configuration with the block.
  */
final class Auth(users: Vector[UserConfig], accounts: Option[AccountsConfig],digests: DigestReader,
  providers: SignInProviders[CheckedIO],origins: Vector[ApiOrigin]) extends AccountDirectory:
  def this(users: Vector[UserConfig],accounts: Option[AccountsConfig],digests: DigestReader) =
    this(users,accounts,digests,new SignInProviderRegistry[CheckedIO](Set.empty),Vector.empty)
  def this(users: Vector[UserConfig],accounts: Option[AccountsConfig]) = this(users,accounts,DigestReader.Bounded)
  /** Declarative users only, imperative accounts switched off. */
  def this(users: Vector[UserConfig]) = this(users,None)
  UserConfig.validate(users)
  users.foreach(_.passwordHashFile.foreach(path => digests.passwordHash(path).fold(throw _,_ => ())))
  private val admins = users.filter(_.admin).map(_.id).toSet
  /** Present exactly while the master switch is on; acquisition reads the key file, like the hash files above, and
    * with the `sso` block the files of the providers' secrets, through the same reader and only at run-time paths
    * outside the Nix store. The sign-in origin is the API origin unless the block names another of the origins. */
  val imperative: Option[ImperativeSettings] =
    val passwords = accounts.filter(_.enabled).map { a =>
      val key = a.keyFile.getOrElse(throw DomainError("bad-envelope"))
      ImperativeSettings(Auth.Service,a.signup.enabled,a.signup.requireApproval,a.enrollment.enabled,a.signup.maxUsers,
        java.time.Duration.ofSeconds(a.enrollment.ttlSeconds),a.issuer,a.reservedUsernames.toSet,digests.vault(key,Auth.Service).fold(throw _,v => v))
    }
    val block = accounts.flatMap(_.sso).map(sso => sso.copy(origin=sso.origin.orElse(origins.headOption.map(_.value))))
    val identities = UserConfigs.identities(users)
    // Without the block and without an identity the loader has nothing to judge: the hash files are not read for it.
    if block.isEmpty && identities.isEmpty then passwords
    else SignInSettings.load(passwords,block,identities,declared,origins.map(_.value),KeyFilePolicy.NormalizedPath,digests,providers)
      .fold(fault => throw SignInFaults.failure(fault,users),loaded => loaded)
  // Startup validation includes duplicate digest ambiguity.
  private val initial = users.flatMap(u => u.tokens.map(t => SecretCodec.readHash(t.hashFile,digests)))
  Require(initial.distinct.size == initial.size, "bad-envelope")
  /** Removed, unreadable or malformed digest files fail closed for their token alone; a digest that several tokens share
    * after start-up matches none of them. */
  val configured: ConfiguredTokens = ConfiguredTokens.perCheck(UserConfigs.declared(users),digests)
  def authenticate(token: String): Option[Identity] =
    configured.authenticate(token).map(t => Identity(t.userId,t.userType,t.tokenId,SecretCodec.sha256(token)))
  def accountUsers: Vector[AccountUser] = users.map { u =>
    val hash = u.passwordHashFile.map { path =>
      digests.passwordHash(path).getOrElse(throw DomainError("unavailable"))
    }
    AccountUser(u.id,u.userType,u.displayName,u.login,hash,u.enabled,AccountOrigin.Declarative)
  }
  def declared(snapshot: Vector[AccountUser]): DeclaredDirectory = DeclaredDirectory(snapshot,admins)
  def declared: DeclaredDirectory = declared(accountUsers)
  /** Startup: the declarative directory is installed under the directory lock after the collision check. */
  def install(tx: AuthTxn): Unit =
    val snapshot = accountUsers
    tx.installDeclared(declared(snapshot),snapshot)
  /** Reconciles the declarative snapshot (a lock-free read when it is unchanged) and returns the merged directory:
    * the declarative users plus, while the master switch is on, the active imperative users (one more read, no lock).
    */
  def current(tx: AuthTxn): Vector[AccountUser] =
    val snapshot = accountUsers
    tx.reconcile(snapshot)
    tx.directory(imperative,declared(snapshot))
  /** The same directory for a view that may be of a unit of work that only reads: it asks whether the stored
    * fingerprints are those of the files as they are now ([[AuthReads.reconciled]]) and raises [[DirectoryChanged]]
    * when they are not, before anything is judged by them. The view of a unit that may write brings them there and
    * answers yes, so there this is the reconciliation above. A caller that runs a unit that only reads runs the same
    * work again as a unit that may write when it meets the refusal ([[DirectoryRetry]]). */
  def current(tx: AuthReads): Vector[AccountUser] =
    val snapshot = accountUsers
    if !tx.reconciled(snapshot) then throw new DirectoryChanged
    tx.directory(imperative,declared(snapshot))
  /** The merged directory as the files and the store give it now, without the reconciliation: what names the hash a
    * declared sign-in is checked against, and nothing a credential is judged by (owner decision Q304). */
  def named(tx: AuthReads): Vector[AccountUser] = tx.directory(imperative,declared(accountUsers))
  def identity(credential: AccountCredential): Identity =
    Identity(credential.userId,credential.userType,credential.tokenId,credential.digest)
  def bearer(tx: AuthReads,secret: String): Option[Identity] =
    val snapshot = current(tx)
    val configured = authenticate(secret)
    val issued = tx.bearer(snapshot,secret).map(identity)
    Require(!(configured.nonEmpty && issued.nonEmpty), "ambiguous-credentials")
    configured.orElse(issued)
  def browser(tx: AuthReads,secret: String): Option[Identity] = tx.browser(current(tx),secret).map(identity)
  def credentialLive(tx: AuthReads,user: String,token: String,digest: String): Boolean =
    val snapshot = current(tx)
    configured.live(user,token,digest) || tx.live(snapshot,user,token,digest)
  def live(tx: MetadataReads,identity: Identity): Boolean = live(tx.accounts,identity)
  def live(tx: AuthReads,identity: Identity): Boolean = credentialLive(tx,identity.userId,identity.tokenId,identity.tokenDigest)
  def human(identity: Identity): Unit = Require(identity.userType == "human", "forbidden")
  def configuredTokens(owner: String): Vector[AccountToken] = configured.listed(owner)

object Auth:
  /** Service name bound into the associated data of encrypted TOTP secrets. */
  val Service = "manure"

/** A unit of work that only reads found that the stored fingerprints of the declared directory are not those of the
  * files as they are now ([[Auth.current]]): nothing was judged by them, and nothing was written. It is no answer to
  * a caller: the unit's work is run again as a unit that may write, which reconciles first ([[DirectoryRetry]]). */
final class DirectoryChanged extends RuntimeException("declared-directory-changed",null,false,false)

/** How a caller runs work that judges a credential and writes nothing: as a unit of work that only reads, and, when
  * that unit finds the declared directory changed ([[DirectoryChanged]]), once more as a unit that may write, where
  * the directory is reconciled first and the question is never answered no. `work` runs once in each unit; the first
  * one wrote nothing, and a credential is judged before anything else is acquired, so nothing is left of it. */
private[manure] object DirectoryRetry:
  def read[F[+_,+_]: Error2,E,A](attempt: F[DirectoryChanged | E,A])(write: => F[E,A])(using scala.reflect.TypeTest[DirectoryChanged | E,E]): F[E,A] =
    attempt.catchAll {
      case _: DirectoryChanged => write
      case refused: E => F.fail(refused)
    }

/** What a unit of work reads of Manure's accounts: the view of a unit that only reads, and the reading half of
  * [[AuthTxn]]. It has one implementation, [[StoreAuthReads]], over the account library's reads of the unit. */
trait AuthReads:
  /** Whether the stored fingerprints of the declared directory are those of `users`. The view of a unit of work that
    * only reads compares and writes nothing: one read of the fingerprints. The view of a unit that may write brings
    * them there first and answers yes: there it is [[AuthTxn.reconcile]]. What the reconciliation refuses of `users`
    * this refuses. */
  def reconciled(users: Vector[AccountUser]): Boolean
  /** Declarative users plus, with `settings`, the active imperative ones; a declared/imperative collision is a fault. */
  def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser]
  def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential]
  def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential]
  def live(users: Vector[AccountUser],user: String,token: String,digest: String): Boolean
  def tokens(owner: String): Vector[AccountToken]

/** Manure's account port inside one unit of work that may write: the declared directory's reconciliation, the sessions
  * and the issued tokens, the imperative core and the indexing preferences, all under Manure's public ids. It has one
  * implementation, [[StoreAuthTxn]], over the account library's store of the unit, whatever store keeps the rows.
  */
trait AuthTxn extends AuthReads:
  def initialize(): Unit
  def reconcile(users: Vector[AccountUser]): Unit
  /** Start-up: under the directory's exclusion, the check of the declared ids and logins against the imperative
    * accounts, then the reconciliation of `users`; a collision is `config` before anything is written. */
  def installDeclared(declared: DeclaredDirectory,users: Vector[AccountUser]): Unit
  /** The imperative core in this transaction. Its identity history is every fingerprint row (live or tombstoned)
    * and every artifact creator: a name that ever owned data here is never registered again. `derived` holds the
    * password derivations made before the transaction began (`Derived`): the core derives nothing in it, and an
    * operation that needs one it was not given ends `DerivationRequired`, which must end the transaction.
    */
  def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,derived: Derived,clock: java.time.Clock): ImperativeAccounts
  def indexingPreferences(policy: IndexingPolicy): IndexingPreferences
  /** The declared sign-in. The password is not verified in the transaction: `derived` holds whether it is the password
    * of the hash of the user `login` selects among `users`, or the transaction ends `DerivationRequired`. */
  def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin
  def logout(users: Vector[AccountUser],secret: String): Unit
  def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued
  def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit

/** Manure's owner keys: the owner under which the account library keeps the rows of a Manure user, on every store.
  *
  * Public Manure IDs are arbitrary byte-exact UTF-8 (including NUL/wide IDs). The shared account store uses bounded
  * text keys, never public/audit IDs: its rows refuse U+0000 and an id of more than 128 characters, on every store.
  * The key is a digest of the id, so it cannot be mapped back: a credential the store answers is given its public id
  * from the directory it was judged against. An id that UTF-8 cannot encode has no key (the encoding's failure).
  *
  * The mapping lives here, in Manure, and is applied by [[StoreAuthTxn]] to whatever store keeps the rows: the rows of
  * a deployment are under the same keys on every store, so a migration carries them as they are.
  */
private[manure] object OwnerKeys:
  def key(owner: String): String = SecretCodec.sha256("manure-account-owner-v1\u0000" + owner)
  /** The directory under the keys; two users under one key are refused. */
  def keyed(users: Vector[AccountUser]): Vector[AccountUser] =
    val mapped = users.map(u => u.copy(id=key(u.id)))
    Require(mapped.map(_.id).distinct.size == mapped.size, "unavailable")
    mapped
  def stored(credential: AccountCredential): AccountCredential = credential.copy(userId=key(credential.userId))
  /** A credential of the store with the public id of its owner in `users`; an owner outside them is refused. */
  def exposed(users: Vector[AccountUser],credential: AccountCredential): AccountCredential =
    credential.copy(userId=users.find(u => key(u.id) == credential.userId).getOrElse(throw DomainError("unavailable")).id)

/** [[AuthTxn]] on every store: over the account library's store of the unit of work (`AccountStore`), under Manure's
  * owner keys. The store is the library's on the unit's connection (`SharedAccountStorage.store`), over its in-memory
  * rows (`MemoryAccountRows.store`) or over the rows of a unit of the ClickHouse engine
  * (`ClickHouseAccounts.writing`): the account rules exist once, in the library, and this class adds none.
  *
  * What is Manure's own here, beside the keys: `bringUp`, the store's start-up of the account rows (the schema of
  * the shared tables; nothing where the rows need none), and `creator` and `author`, Manure's part of the identity
  * history: whether an artifact records the name as its creator, and whether an edit records it as its author, each
  * read in the same unit of work.
  *
  * The declared path maps ids to keys itself, call by call. The imperative core's sessions are the library's under
  * the same mapping (`AccountStore.sessions(directory,ownerKey)`): their own reads name the key and the name
  * together. Manure's own stand in front of them ([[ManureSessions]]), by which the core deletes no account.
  */
/** [[AuthReads]] on every store: over the account library's reads of the unit of work (`AccountReads`), under
  * Manure's owner keys, as [[StoreAuthTxn]] is over its store. The reads are the library's on the unit's connection,
  * over its in-memory rows (`MemoryAccountRows.reads`) or over the view of a unit of the ClickHouse engine. */
private[manure] class StoreAuthReads(reads: AccountReads) extends AuthReads:
  import OwnerKeys.{exposed,key,keyed}
  def reconciled(users: Vector[AccountUser]): Boolean = reads.reconciled(keyed(users))
  def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser] = reads.directory(settings,declared)
  def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential] = reads.browser(keyed(users),secret).map(exposed(users,_))
  def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential] = reads.bearer(keyed(users),secret).map(exposed(users,_))
  def live(users: Vector[AccountUser],user: String,token: String,digest: String): Boolean = reads.live(keyed(users),key(user),token,digest)
  def tokens(owner: String): Vector[AccountToken] = reads.tokens(key(owner))

/** The sessions Manure gives the imperative core: the library's own of the unit, every call passed on, but `holds`
  * is not stated. So it answers as the port has it for sessions that state nothing of it, and the core finds no
  * account unused: it deletes an application and no account, and a duplicate is disabled and stays listed. An
  * account's id outlives the account in two places that Manure cannot ask: the rows of the grants that its sessions
  * and tokens made, until they are swept, and the shared retrieval index, which keeps the creator and the owner
  * keys of a deleted artifact and has no member that answers for a removed source. */
private[manure] final class ManureSessions(library: AccountSessions) extends AccountSessions:
  def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = library.lockOwners(declarative,imperative)
  def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
  def live(session: AccountCredential): Boolean = library.live(session)
  def establish(user: AccountUser,replaced: Option[String]): AccountSession = library.establish(user,replaced)
  override def establishEnding(user: AccountUser,replaced: Option[String],lifetime: java.time.Duration): AccountSession =
    library.establishEnding(user,replaced,lifetime)
  def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = library.revokeSessions(userId,keep)
  def revokeTokens(userId: String): Unit = library.revokeTokens(userId)
  def activated(user: AccountUser): Unit = library.activated(user)
  def updated(user: AccountUser): Unit = library.updated(user)
  override def adminChanged(userId: String): Unit = library.adminChanged(userId)

private[manure] final class StoreAuthTxn(store: AccountStore,bringUp: () => Unit,creator: String => Boolean,author: String => Boolean)
    extends StoreAuthReads(store),AuthTxn:
  import OwnerKeys.{exposed,key,keyed,stored}
  def initialize(): Unit = bringUp()
  def reconcile(users: Vector[AccountUser]): Unit = store.reconcile(keyed(users))
  /** In a unit that may write the fingerprints are brought there: the answer is never no. */
  override def reconciled(users: Vector[AccountUser]): Boolean = { reconcile(users); true }
  /** The ids are given their keys where the reconciliation judges them, after the directory's exclusion and the check
    * against the imperative accounts: a declaration that collides with an account is `config` whatever its ids are,
    * and an id without a key fails the start after both, on every store. */
  def installDeclared(declared: DeclaredDirectory,users: Vector[AccountUser]): Unit = store.installDeclared(declared)(keyed(users))
  def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,derived: Derived,clock: java.time.Clock): ImperativeAccounts =
    val sessions = store.sessions(() => directory(settings,declared),key)
    val history = new IdentityHistory:
      def retained(username: String): Boolean = sessions.retained(username) || creator(username) || author(username)
    store.imperativeOver(settings,declared,new ManureSessions(sessions),history,derived,clock)
  def indexingPreferences(policy: IndexingPolicy): IndexingPreferences = store.indexing(IndexingService.Manure,policy)
  def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin =
    val result = store.loginReplacing(keyed(users),login,password,derived,previous)
    result.copy(session=result.session.copy(credential=exposed(users,result.session.credential)),
      replaced=result.replaced.map(exposed(users,_)))
  def logout(users: Vector[AccountUser],secret: String): Unit = store.logout(keyed(users),secret)
  def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued = store.issue(keyed(users),stored(session),name)
  def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit = store.revoke(keyed(users),stored(session),id)

private[manure] type AccountProblem = DomainError | AccountFailure | StorageFailure

/** Only a failure the store recognises can become a warning after a committed revocation. */
private[manure] final class FailedGrantPart[F[+_,+_]](val report: String => F[Nothing,Unit])

private[manure] trait AccountUnits[F[+_,+_]]:
  def read[A](work: MetadataReads => A): F[DirectoryChanged | AccountProblem,A]
  def transaction[A](work: MetadataTxn => A): F[AccountProblem,A]
  def laterPart[A](work: MetadataTxn => A): F[FailedGrantPart[F],A]

private[manure] trait DeclaredPasswords[F[+_,+_]]:
  def consume(attempt: LoginAttempt): F[Nothing,Unit]
  def deriving[A](unit: Derived => F[AccountProblem,A]): F[AccountProblem,A]

private[manure] type AccountCore = (MetadataTxn,Derived) => ImperativeAccounts
private[manure] type IndexingCore = (MetadataTxn,Derived) => (ImperativeAccounts,IndexingPreferences)

private[manure] trait AccountService[F[+_,+_]]:
  def initialize(): F[AccountProblem,Unit]
  def bearer(secret: String): F[AccountProblem,Option[Identity]]
  def browser(secret: String): F[AccountProblem,Option[Identity]]
  def session(secret: String): F[AccountProblem,Option[AccountCredential]]
  def login(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): F[AccountProblem,(AccountUser,AccountSession)]
  def imperativeLogin(attempt: LoginAttempt,api: AccountDispatcher[F],settings: ImperativeSettings,declared: DeclaredDirectory,
    core: AccountCore,request: AccountRequest): F[AccountProblem,AccountReply]
  def read(secret: String): F[AccountProblem,(AccountUser,Vector[AccountToken])]
  def issue(secret: String,name: String,actor: Vector[String]): F[AccountProblem,AccountIssued]
  def revoke(secret: String,id: String,actor: Vector[String]): F[AccountProblem,Unit]
  def logout(secret: String): F[AccountProblem,Unit]
  def logoutAccount(secret: String,actor: Vector[String]): F[AccountProblem,Unit]

/** All browser/account mutations share the root-protected metadata transaction;
  * grant revocation and credential invalidation commit together.
  *
  * No password is verified while a metadata transaction is open (owner decision Q266): the declared sign-in runs through
  * `derivations`, which verify between two of its transactions.
  */
private[manure] final class AccountServiceImpl[F[+_,+_]: Error2](metadata: AccountUnits[F],auth: AccountDirectory,
  derivations: DeclaredPasswords[F],dispatcher: AccountDispatcher[F],instants: java.time.Clock) extends AccountService[F]:
  /** A start's part of the accounts, before the service accepts a request. The declared directory is installed.
    * Then the accounts that nobody can sign in to under the configuration just installed are ended, in units of
    * work of their own ([[AccountDispatcher.reconcile]]): what an identity signed in to before configuration
    * assigned it to a declared user, and what no identity signs in to. Each of those units reads the declared
    * directory as the files give it then; while imperative accounts are off there is none. A failure of the
    * reconciliation fails the start as a failure of the installation does. */
  def initialize(): F[AccountProblem,Unit] =
    metadata.transaction { tx => tx.accounts.initialize(); auth.install(tx.accounts) } *>
      dispatcher.reconcile(auth.imperative,(tx,derived) => tx.accounts.imperative(auth.imperative,auth.declared,derived,instants))
  /** A unit of work that judges a credential and writes nothing: one that only reads, and again as one that may
    * write when it finds the declared directory changed ([[DirectoryRetry]]). */
  private def reading[A](work: MetadataReads => A): F[AccountProblem,A] = DirectoryRetry.read[F,AccountProblem,A](metadata.read(work))(metadata.transaction(work))
  def bearer(secret: String): F[AccountProblem,Option[Identity]] = reading(tx => auth.bearer(tx.accounts,secret))
  def browser(secret: String): F[AccountProblem,Option[Identity]] = reading(tx => auth.browser(tx.accounts,secret))
  /** The live browser session of the merged directory that `secret` names. */
  def session(secret: String): F[AccountProblem,Option[AccountCredential]] = reading(tx => tx.accounts.browser(auth.current(tx.accounts),secret))
  /** The declared password sign-in of an admitted attempt, which it uses first. */
  def login(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): F[AccountProblem,(AccountUser,AccountSession)] =
    derivations.consume(attempt).flatMap(_ => signIn(login,password,previous))
  /** `POST /login` while the master switch is on: `api.login`, which uses `attempt` first, with the declared path as its
    * fallback. That fallback is handed to nobody else. */
  def imperativeLogin(attempt: LoginAttempt,api: AccountDispatcher[F],settings: ImperativeSettings,declared: DeclaredDirectory,
    core: AccountCore,request: AccountRequest): F[AccountProblem,AccountReply] =
    api.login(attempt,settings,declared,core,signIn,request)
  /** One transaction per unit of the sign-in (`PasswordDerivations.deriving`). The first names the hash to check, of the
    * user the login selects in the directory it reads or the dummy hash, and ends `DerivationRequired`, which rolls it
    * back; the password is then verified with no transaction open; the next one finds the result made for exactly that
    * hash and decides, on the directory and the sessions as they are then, and it alone commits.
    *
    * The unit that holds no derivation does not reconcile the declared directory (owner decision Q304): it reads what
    * names the hash and nothing else ([[Auth.named]]), and decides nothing, since a sign-in without a derivation ends
    * `DerivationRequired` or is refused for its form before any lock and any write. Every unit that holds a derivation
    * reconciles first, as every other unit of the accounts does: the one that decides, and one before it that asks for a
    * second derivation (the hash was replaced under the sign-in) and is rolled back. */
  private def signIn(login: String,password: String,previous: Option[String]): F[AccountProblem,(AccountUser,AccountSession)] = derivations.deriving { derived =>
    metadata.transaction { tx =>
      val users = if derived.isEmpty then auth.named(tx.accounts) else auth.current(tx.accounts)
      val result = tx.accounts.loginReplacing(users,login,password,derived,previous)
      val left = result.replaced.filter(prior => tx.revokeCredential(prior.userId,prior.tokenId))
      (users.find(_.id == result.session.credential.userId).getOrElse(throw DomainError("unavailable")),result.session,left)
    }
  }.flatMap { (user,session,left) =>
    left.fold(F.unit)(prior => remaining("sign-in",true,prior.userId,prior.tokenId)).as((user,session))
  }
  /** The grants of a credential that a unit of work ended, where that unit's store removed a part of them and said
    * that more is left ([[MetadataTxn.revokeCredential]]): asked for again, a unit of work each, until none is left.
    * The credential is ended whatever happens here, and none of its grants is honoured: a failure of the store ends
    * the asking with one line ([[LaterParts]]), and what is left leaves with the grants' sweep when it expires; any
    * other failure is raised. */
  private def remaining(operation: String,more: Boolean,user: String,token: String): F[Nothing,Unit] =
    if !more then F.unit
    else metadata.laterPart(_.revokeCredential(user,token)).redeem(_.report(operation),again => remaining(operation,again,user,token))
  /** The session `secret` names among `users`, the directory the unit judges by. */
  private def session(accounts: AuthReads,users: Vector[AccountUser],secret: String): (Vector[AccountUser],AccountCredential,AccountUser) =
    val principal = accounts.browser(users,secret).getOrElse(throw DomainError("unauthorized"))
    val user = users.find(_.id == principal.userId).getOrElse(throw DomainError("unauthorized"))
    (users,principal,user)
  private def session(tx: MetadataTxn,secret: String): (Vector[AccountUser],AccountCredential,AccountUser) =
    session(tx.accounts,auth.current(tx.accounts),secret)
  def read(secret: String): F[AccountProblem,(AccountUser,Vector[AccountToken])] = reading { tx =>
    val (_,principal,user) = session(tx.accounts,auth.current(tx.accounts),secret)
    (user,auth.configuredTokens(principal.userId) ++ tx.accounts.tokens(principal.userId))
  }
  def issue(secret: String,name: String,actor: Vector[String]): F[AccountProblem,AccountIssued] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    AccountJson.requireActor(actor,principal.userId)
    tx.accounts.issue(users,principal,name)
  }
  def revoke(secret: String,id: String,actor: Vector[String]): F[AccountProblem,Unit] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    AccountJson.requireActor(actor,principal.userId)
    Require(!auth.configuredTokens(principal.userId).exists(_.id == id), "forbidden")
    tx.accounts.revoke(users,principal,id)
    (principal.userId,tx.revokeCredential(principal.userId,id))
  }.flatMap((user,more) => remaining("token-revocation",more,user,id))
  /** Ends the session and removes the grants it made; whether the store left some of them to a later unit. */
  private def endSession(tx: MetadataTxn,users: Vector[AccountUser],principal: AccountCredential,secret: String): Boolean =
    tx.accounts.logout(users,secret)
    tx.revokeCredential(principal.userId,principal.tokenId)
  def logout(secret: String): F[AccountProblem,Unit] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    (principal,endSession(tx,users,principal,secret))
  }.flatMap((principal,more) => remaining("sign-out",more,principal.userId,principal.tokenId))
  def logoutAccount(secret: String,actor: Vector[String]): F[AccountProblem,Unit] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    AccountJson.requireActor(actor,principal.userId)
    (principal,endSession(tx,users,principal,secret))
  }.flatMap((principal,more) => remaining("sign-out",more,principal.userId,principal.tokenId))

private[manure] trait AccountEndpoints[F[+_,+_]]:
  def handle(request: AccountRequest): F[AccountProblem,AccountReply]
  def handleIndexing(policy: IndexingPolicy,request: AccountRequest): F[AccountProblem,AccountReply]
  def login(attempt: LoginAttempt,settings: ImperativeSettings,request: AccountRequest): F[AccountProblem,AccountReply]
  def declaredLogin(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): F[AccountProblem,Option[(AccountUser,AccountSession)]]
  /** The three operations of provider sign-in (`POST /sso/{provider}/start`, `GET /sso/{provider}/callback`,
    * `GET /admin/sign-in`). `origin` is the sign-in origin as the listener serves it, of which the redirect address
    * registered with a provider is made; none while provider sign-in is off. The callback always has an answer: what
    * fails in it is the outcome `unavailable`. */
  def signInStart(origin: Option[ApiOrigin],request: SignInStart): F[AccountProblem,SignInStarted]
  def signInReturn(origin: Option[ApiOrigin],request: SignInReturn): F[Nothing,SignInAnswer]
  def signInMethods(origin: Option[ApiOrigin],request: AccountRequest): F[AccountProblem,AccountReply]

/** The account endpoints added for imperative accounts (shared `ImperativeAccountApi`), each unit of an operation in one
  * root-protected metadata transaction that commits whatever the operation returns (design D27). No password is
  * verified or hashed in such a transaction (owner decision Q266): the core is built with the derivations made before
  * it, and one that lacks a derivation ends `DerivationRequired` and is rolled back; the dispatcher makes the derivation
  * by `hasher` with no transaction open and runs the operation again, in a new transaction. `gate` is the one
  * credential gate of the process (`Main`): sign-ins pass its bound for callers without a session, and the dispatcher
  * makes the derivations of signed-in callers in its second bound (owner decision Q280). The service
  * boundary, cookie serialization and event logging stay in `Http`.
  */
private[manure] final class AccountEndpointsImpl[F[+_,+_]: Error2](auth: AccountDirectory,accounts: AccountService[F],
  api: AccountDispatcher[F],instants: java.time.Clock,snapshot: F[DomainError | AccountFailure,DeclaredDirectory]) extends AccountEndpoints[F]:
  private def core(declared: DeclaredDirectory): AccountCore = (tx,derived) =>
    tx.accounts.imperative(auth.imperative,declared,derived,instants)
  /** The settings as the dispatcher of provider sign-in takes them: with the sign-in origin as the listener serves
    * it. The units of the core run under the settings as they were loaded, as every unit of the accounts does. */
  private def served(origin: Option[ApiOrigin]): Option[ImperativeSettings] = auth.imperative.map { active =>
    active.copy(sso = for signIn <- active.sso; at <- origin yield signIn.copy(origin = java.net.URI.create(at.value)))
  }
  def signInStart(origin: Option[ApiOrigin],request: SignInStart): F[AccountProblem,SignInStarted] = api.signInStart(served(origin),request)
  def signInReturn(origin: Option[ApiOrigin],request: SignInReturn): F[Nothing,SignInAnswer] =
    snapshot.flatMap(declared => api.signInReturn(served(origin),core(declared),request)).catchAll(_ => F.pure(SignInDispatch.unavailable))
  def signInMethods(origin: Option[ApiOrigin],request: AccountRequest): F[AccountProblem,AccountReply] =
    snapshot.flatMap(declared => api.signInMethods(served(origin),core(declared),request))
  def handle(request: AccountRequest): F[AccountProblem,AccountReply] =
    snapshot.flatMap(declared => api.handle(auth.imperative,declared,core(declared),request))
  def handleIndexing(policy: IndexingPolicy,request: AccountRequest): F[AccountProblem,AccountReply] =
    // Indexing re-reads the files in each unit as well as reading them for the request.
    val indexing: IndexingCore = (tx,derived) =>
      val account = tx.accounts.imperative(auth.imperative,auth.declared,derived,instants)
      (account,tx.accounts.indexingPreferences(policy))
    snapshot.flatMap(declared => api.handleIndexing(policy,declared,indexing,request))
  /** `POST /login` while the master switch is on: declared logins take the declared path, others the imperative core, both
    * in the credential gate; the dispatcher uses `attempt` first. */
  def login(attempt: LoginAttempt,settings: ImperativeSettings,request: AccountRequest): F[AccountProblem,AccountReply] =
    snapshot.flatMap(declared => accounts.imperativeLogin(attempt,api,settings,declared,core(declared),request))
  /** `POST /login` with accounts from the configuration only: the declared sign-in in the credential gate; `None` when the
    * gate refused it, and nothing was verified. */
  def declaredLogin(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): F[AccountProblem,Option[(AccountUser,AccountSession)]] =
    api.gated(accounts.login(attempt,login,password,previous))

object Cookies:
  /** First name wins; credential values are deliberately not trimmed/unquoted. */
  def parse(header: Option[String]): Map[String, String] = header.toVector.flatMap(_.split(";").toVector)
    .foldLeft(Map.empty[String, String]) { (out, part) =>
      val split = part.indexOf('=')
      if split < 0 then out
      else
        val key = part.substring(0, split).trim
        if key.isEmpty || out.contains(key) then out else out.updated(key, part.substring(split + 1))
    }
  def credential(header: Option[String],name: String): Option[String] =
    val values = header.toVector.flatMap(_.split(";").toVector).flatMap { part =>
      val split = part.indexOf('=')
      if split >= 0 && part.substring(0,split).trim == name then Some(part.substring(split+1)) else None
    }
    Require(values.size <= 1, "ambiguous-credentials")
    values.headOption
  def sessionName(loopbackDev: Boolean, insecure: Boolean): String =
    if loopbackDev then "manure-dev" else if insecure then "manure-http" else "__Host-manure"
  def grantName(loopbackDev: Boolean, insecure: Boolean, artifactId: String, pathMode: Boolean): String =
    if pathMode then
      (if loopbackDev then "mgrant-dev-" else if insecure then "mgrant-http-" else "__Secure-mgrant-") + artifactId
    else if loopbackDev then "mgrant-dev" else if insecure then "mgrant-http" else "__Host-mgrant"
