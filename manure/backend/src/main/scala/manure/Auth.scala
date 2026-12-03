package manure

import java.nio.file.Path
import ponygirls.runtime.BoundedSecretFile
import java.security.{MessageDigest, SecureRandom}
import java.sql.Connection
import cats.effect.IO
import cats.syntax.all.*
import ponygirls.auth.boundary.{ConfiguredTokens,DeclaredTokenConfig,DeclaredUserConfig,DigestReader}
import ponygirls.auth.{AccountCredential,AccountEffects,AccountIssued,AccountJson,AccountLogin,AccountOrigin,AccountReads,AccountReply,AccountRequest,AccountRules,AccountSession,AccountSql,AccountStore,AccountToken,AccountUser,AttemptLimiter,CredentialGate,DeclarativeLogin,DeclaredDirectory,Derived,IdentityHistory,IndexingAccountTransactions,IndexingPolicy,IndexingPreferences,IndexingService,ImperativeAccountApi,ImperativeAccountSql,ImperativeAccounts,ImperativeSettings,ImperativeTransactions,LoginAttempt,Password,PasswordDerivations,PasswordHasher,Secrets,SharedAccountStorage,SignedIn,TotpVault}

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
  def verify(candidate: String, digest: String): Boolean = equal(sha256(candidate), digest)
  def readHash(path: Path): String =
    // Trusted operator credential references may be managed symlinks, never
    // payload paths. Reject special leaves before opening and bound the actual
    // read. Keep the old codec EXACT: one optional LF, never trim/CRLF/casefold.
    val text = BoundedSecretFile.read(path.toAbsolutePath,65).stripSuffix("\n")
    Require(text.matches("[0-9a-f]{64}"), "bad-envelope"); text
  def readToken(path: Path): String =
    val text = BoundedSecretFile.read(path.toAbsolutePath,44).stripSuffix("\n")
    Require(canonical(text), "bad-envelope"); text

final case class TokenRef(id: String, hashFile: Path)
final case class UserConfig(id: String, userType: String, tokens: Vector[TokenRef], displayName: String,
  enabled: Boolean = true, login: Option[String] = None, passwordHashFile: Option[Path] = None, admin: Boolean = false)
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

/** Reads provisioned hashes for each authentication and grant authorization (the shared per-check configured tokens).
  * Runtime file revocation/rotation therefore cannot leave cached grants live.
  * Plain tokens never enter object identity, logs, exception messages or storage.
  */
final class Auth(users: Vector[UserConfig], accounts: Option[AccountsConfig]):
  /** Declarative users only, imperative accounts switched off. */
  def this(users: Vector[UserConfig]) = this(users,None)
  UserConfig.validate(users)
  users.foreach(_.passwordHashFile.foreach(Password.readHash))
  /** Present exactly while the master switch is on; acquisition reads the key file, like the hash files above. */
  val imperative: Option[ImperativeSettings] = accounts.filter(_.enabled).map { a =>
    val key = a.keyFile.getOrElse(throw DomainError("bad-envelope"))
    ImperativeSettings(Auth.Service,a.signup.enabled,a.signup.requireApproval,a.enrollment.enabled,a.signup.maxUsers,
      java.time.Duration.ofSeconds(a.enrollment.ttlSeconds),a.issuer,a.reservedUsernames.toSet,TotpVault.load(key,Auth.Service))
  }
  private val admins = users.filter(_.admin).map(_.id).toSet
  // Startup validation includes duplicate digest ambiguity.
  private val initial = users.flatMap(u => u.tokens.map(t => SecretCodec.readHash(t.hashFile)))
  Require(initial.distinct.size == initial.size, "bad-envelope")
  /** Removed, unreadable or malformed digest files fail closed for their token alone; a digest that several tokens share
    * after start-up matches none of them. */
  val configured: ConfiguredTokens = ConfiguredTokens.perCheck(UserConfigs.declared(users),DigestReader.Bounded)
  def authenticate(token: String): Option[Identity] =
    configured.authenticate(token).map(t => Identity(t.userId,t.userType,t.tokenId,SecretCodec.sha256(token)))
  def accountUsers: Vector[AccountUser] = users.map { u =>
    val hash = u.passwordHashFile.map { path =>
      try Password.readHash(path)
      catch case _: Exception => throw DomainError("unavailable")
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
    * work again as a unit that may write when it meets the refusal ([[Reconciled]]). */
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
  * a caller: the unit's work is run again as a unit that may write, which reconciles first ([[Reconciled]]). */
final class DirectoryChanged extends RuntimeException("declared-directory-changed",null,false,false)

/** How a caller runs work that judges a credential and writes nothing: as a unit of work that only reads, and, when
  * that unit finds the declared directory changed ([[DirectoryChanged]]), once more as a unit that may write, where
  * the directory is reconciled first and the question is never answered no. `work` runs once in each unit; the first
  * one wrote nothing, and a credential is judged before anything else is acquired, so nothing is left of it. */
private[manure] object Reconciled:
  def read[A](metadata: Metadata)(work: MetadataReads => A): IO[A] =
    metadata.read(work).recoverWith { case _: DirectoryChanged => metadata.transaction(work) }
  def query[A](store: SearchStore)(work: SearchReads => A): IO[A] =
    store.read(work).recoverWith { case _: DirectoryChanged => store.transaction(work) }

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
  * the shared tables; nothing where the rows need none), and `creator`, Manure's part of the identity history: whether
  * an artifact records the name as its creator, read in the same unit of work.
  *
  * The declared path maps ids to keys itself, call by call. The imperative core's sessions are the library's under
  * the same mapping (`AccountStore.sessions(directory,ownerKey)`): their own reads name the key and the name
  * together.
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

private[manure] final class StoreAuthTxn(store: AccountStore,bringUp: () => Unit,creator: String => Boolean) extends StoreAuthReads(store),AuthTxn:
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
      def retained(username: String): Boolean = sessions.retained(username) || creator(username)
    store.imperativeOver(settings,declared,sessions,history,derived,clock)
  def indexingPreferences(policy: IndexingPolicy): IndexingPreferences = store.indexing(IndexingService.Manure,policy)
  def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin =
    val result = store.loginReplacing(keyed(users),login,password,derived,previous)
    result.copy(session=result.session.copy(credential=exposed(users,result.session.credential)),
      replaced=result.replaced.map(exposed(users,_)))
  def logout(users: Vector[AccountUser],secret: String): Unit = store.logout(keyed(users),secret)
  def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued = store.issue(keyed(users),stored(session),name)
  def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit = store.revoke(keyed(users),stored(session),id)

/** [[AuthTxn]] on PostgreSQL: [[StoreAuthTxn]] over the account library's store of the transaction's connection (the
  * shared tables, under the standard rules), with the schema of those tables as its start-up and the artifacts' table
  * as the creators' history. */
private[manure] object PostgresAuthTxn:
  def apply(c: Connection): AuthTxn = new StoreAuthTxn(
    SharedAccountStorage.store(c,fingerprints => fingerprints,AccountRules.standard,AccountEffects.none),
    () => { AccountSql.initialize(c); ImperativeAccountSql.initialize(c) },
    username => Jdbc.rows(c,"SELECT EXISTS(SELECT 1 FROM manure.artifacts WHERE created_by_user=?)",Exact.utf8(username))(_.getBoolean(1)).head)

/** [[AuthReads]] on PostgreSQL, for the view of a unit of work that only reads: the reads of the account library's
  * store of the transaction's connection, which send the statements they sent inside [[PostgresAuthTxn]], and no call
  * that writes. `reconciled` is the one read of the fingerprints that the reconciliation begins with. */
private[manure] object PostgresAuthReads:
  def apply(c: Connection): AuthReads =
    new StoreAuthReads(SharedAccountStorage.store(c,fingerprints => fingerprints,AccountRules.standard,AccountEffects.none))

/** All browser/account mutations share the root-protected metadata transaction;
  * grant revocation and credential invalidation commit together.
  *
  * No password is verified while a metadata transaction is open (owner decision Q266): the declared sign-in runs through
  * `derivations`, which verify between two of its transactions.
  */
final class Accounts(metadata: Metadata,auth: Auth,later: LaterParts):
  /** The accounts where no wiring names its store's own failure type ([[LaterParts.classified]]). */
  def this(metadata: Metadata,auth: Auth) = this(metadata,auth,LaterParts.classified)
  /** A declared sign-in is always checked by PBKDF2 (`Derivation.SignIn`), whatever hasher the imperative core has. */
  private val derivations = new PasswordDerivations(PasswordHasher.Pbkdf2)
  def initialize(): IO[Unit] = metadata.transaction { tx => tx.accounts.initialize(); auth.install(tx.accounts) }
  /** A unit of work that judges a credential and writes nothing: one that only reads, and again as one that may
    * write when it finds the declared directory changed ([[Reconciled]]). */
  private def reading[A](work: MetadataReads => A): IO[A] = Reconciled.read(metadata)(work)
  def bearer(secret: String): IO[Option[Identity]] = reading(tx => auth.bearer(tx.accounts,secret))
  def browser(secret: String): IO[Option[Identity]] = reading(tx => auth.browser(tx.accounts,secret))
  /** The live browser session of the merged directory that `secret` names. */
  def session(secret: String): IO[Option[AccountCredential]] = reading(tx => tx.accounts.browser(auth.current(tx.accounts),secret))
  /** The declared password sign-in of an admitted attempt, which it uses first. */
  def login(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): IO[(AccountUser,AccountSession)] =
    IO(attempt.use()) *> signIn(login,password,previous)
  /** `POST /login` while the master switch is on: `api.login`, which uses `attempt` first, with the declared path as its
    * fallback. That fallback is handed to nobody else. */
  def imperativeLogin(attempt: LoginAttempt,api: ImperativeAccountApi,settings: ImperativeSettings,declared: DeclaredDirectory,
    transactions: ImperativeTransactions,request: AccountRequest): IO[AccountReply] =
    api.login(attempt,settings,declared,transactions,declarativeLogin,request)
  private val declarativeLogin: DeclarativeLogin = (login,password,previous) => signIn(login,password,previous).map((user,session) => SignedIn(user,session))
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
  private def signIn(login: String,password: String,previous: Option[String]): IO[(AccountUser,AccountSession)] = derivations.deriving { derived =>
    metadata.transaction { tx =>
      val users = if derived.isEmpty then auth.named(tx.accounts) else auth.current(tx.accounts)
      val result = tx.accounts.loginReplacing(users,login,password,derived,previous)
      val left = result.replaced.filter(prior => tx.revokeCredential(prior.userId,prior.tokenId))
      (users.find(_.id == result.session.credential.userId).getOrElse(throw DomainError("unavailable")),result.session,left)
    }
  }.flatMap((user,session,left) => left.traverse_(prior => remaining("sign-in",true,prior.userId,prior.tokenId)).as((user,session)))
  /** The grants of a credential that a unit of work ended, where that unit's store removed a part of them and said
    * that more is left ([[MetadataTxn.revokeCredential]]): asked for again, a unit of work each, until none is left.
    * The credential is ended whatever happens here, and none of its grants is honoured: a failure of the store ends
    * the asking with one line ([[LaterParts]]), and what is left leaves with the grants' sweep when it expires; any
    * other failure is raised. */
  private def remaining(operation: String,more: Boolean,user: String,token: String): IO[Unit] =
    if !more then IO.unit
    else metadata.transaction(_.revokeCredential(user,token)).attempt.flatMap {
      case Right(again) => remaining(operation,again,user,token)
      case Left(error) => later.failed(operation,error)
    }
  /** The session `secret` names among `users`, the directory the unit judges by. */
  private def session(accounts: AuthReads,users: Vector[AccountUser],secret: String): (Vector[AccountUser],AccountCredential,AccountUser) =
    val principal = accounts.browser(users,secret).getOrElse(throw DomainError("unauthorized"))
    val user = users.find(_.id == principal.userId).getOrElse(throw DomainError("unauthorized"))
    (users,principal,user)
  private def session(tx: MetadataTxn,secret: String): (Vector[AccountUser],AccountCredential,AccountUser) =
    session(tx.accounts,auth.current(tx.accounts),secret)
  def read(secret: String): IO[(AccountUser,Vector[AccountToken])] = reading { tx =>
    val (_,principal,user) = session(tx.accounts,auth.current(tx.accounts),secret)
    (user,auth.configuredTokens(principal.userId) ++ tx.accounts.tokens(principal.userId))
  }
  def issue(secret: String,name: String,actor: Vector[String]): IO[AccountIssued] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    AccountJson.requireActor(actor,principal.userId)
    tx.accounts.issue(users,principal,name)
  }
  def revoke(secret: String,id: String,actor: Vector[String]): IO[Unit] = metadata.transaction { tx =>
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
  def logout(secret: String): IO[Unit] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    (principal,endSession(tx,users,principal,secret))
  }.flatMap((principal,more) => remaining("sign-out",more,principal.userId,principal.tokenId))
  def logoutAccount(secret: String,actor: Vector[String]): IO[Unit] = metadata.transaction { tx =>
    val (users,principal,_) = session(tx,secret)
    AccountJson.requireActor(actor,principal.userId)
    (principal,endSession(tx,users,principal,secret))
  }.flatMap((principal,more) => remaining("sign-out",more,principal.userId,principal.tokenId))

/** The account endpoints added for imperative accounts (shared `ImperativeAccountApi`), each unit of an operation in one
  * root-protected metadata transaction that commits whatever the operation returns (design D27). No password is
  * verified or hashed in such a transaction (owner decision Q266): the core is built with the derivations made before
  * it, and one that lacks a derivation ends `DerivationRequired` and is rolled back; the dispatcher makes the derivation
  * by `hasher` with no transaction open and runs the operation again, in a new transaction. `gate` is the one
  * credential gate of the process (`Main`): sign-ins pass its bound for callers without a session, and the dispatcher
  * makes the derivations of signed-in callers in its second bound (owner decision Q280). The service
  * boundary, cookie serialization and event logging stay in `Http`.
  */
final class AccountPlane(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,loginAttempts: Int):
  private val instants: java.time.Clock = new java.time.Clock:
    def getZone: java.time.ZoneId = java.time.ZoneOffset.UTC
    override def withZone(zone: java.time.ZoneId): java.time.Clock = this
    def instant(): java.time.Instant =
      val now = clock.now
      val seconds = math.floor(now)
      java.time.Instant.ofEpochSecond(seconds.toLong,((now-seconds)*AccountPlane.NanosPerSecond).toLong)
  private val limiter = new AttemptLimiter(AttemptLimiter.Capacity,loginAttempts,instants)
  private val api = new ImperativeAccountApi(limiter,gate,new PasswordDerivations(hasher))
  private def transactions(declared: DeclaredDirectory): ImperativeTransactions = new ImperativeTransactions:
    def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] =
      metadata.transaction(tx => work(tx.accounts.imperative(auth.imperative,declared,derived,instants)))
  def handle(request: AccountRequest): IO[AccountReply] =
    IO.blocking(auth.declared).flatMap(declared => api.handle(auth.imperative,declared,transactions(declared),request))
  def handleIndexing(policy: IndexingPolicy,request: AccountRequest): IO[AccountReply] =
    val indexing = new IndexingAccountTransactions:
      def run[A](derived: Derived)(work: (ImperativeAccounts,IndexingPreferences) => A): IO[A] = metadata.transaction { tx =>
        val core = tx.accounts.imperative(auth.imperative,auth.declared,derived,instants)
        work(core,tx.accounts.indexingPreferences(policy))
      }
    IO.blocking(auth.declared).flatMap(declared => api.handleIndexing(policy,declared,indexing,request))
  /** One password sign-in attempt of `clientAddress` in its window (`AttemptLimiter.signIn`): `Left` is the wait of a full
    * window, and `attempt` does not run; the slot is given back when `attempt` completed and `established` holds. */
  def signIn[A](clientAddress: String)(attempt: LoginAttempt => IO[A])(established: A => Boolean): IO[Either[java.time.Duration,A]] =
    limiter.signIn(clientAddress)(attempt)(established)
  /** `POST /login` while the master switch is on: declared logins take the declared path, others the imperative core, both
    * in the credential gate; the dispatcher uses `attempt` first. */
  def login(attempt: LoginAttempt,settings: ImperativeSettings,request: AccountRequest): IO[AccountReply] =
    IO.blocking(auth.declared).flatMap(declared => accounts.imperativeLogin(attempt,api,settings,declared,transactions(declared),request))
  /** `POST /login` with accounts from the configuration only: the declared sign-in in the credential gate; `None` when the
    * gate refused it, and nothing was verified. */
  def declaredLogin(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): IO[Option[(AccountUser,AccountSession)]] =
    gate.run(accounts.login(attempt,login,password,previous))
object AccountPlane:
  private val NanosPerSecond = 1e9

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
