package ponygirls.auth

import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.URI
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant, ZoneId, ZoneOffset}
import ponygirls.auth.sso.*

/** What the cases of an account migration share, for this module's suites and for a service's (sbt `test->test`): a
  * corpus of account rows written through the storage port, and every answer of the port about it that two stores
  * holding the same rows give alike. Synthetic names, passwords and keys only. */
object AccountTransferSupport {
  /** Every call of the sign-in path that the corpus and the answers make, in this one place: a declared sign-in, an
    * operation of the imperative core, the check of a browser session and of a bearer token, and a code of a second
    * factor. A change of those signatures is a change here.
    *
    * The two that may need a password derivation are whole operations of a storage and open their units of work
    * themselves (owner decision Q266: nothing is derived while a unit of work is open). The hasher is here alone, with
    * the account module's `PasswordDerivations`: a unit gets the results made before it began and holds no hasher.
    * Their units and the hasher's calls are told to the guard (`UnitsOpen`), so a suite that runs its cases under it
    * (`DerivationsOutsideUnits`) fails a case in which one of them derived inside a unit. */
  object Ports {
    /** The imperative core's test hasher; a declared sign-in is checked by PBKDF2 whatever this is. */
    private val derivations = new PasswordDerivations(UnitsOpen.hasher(FastPasswordHasher))
    /** One operation: `work` in a unit of work of `storage`, and again in a new unit for each derivation it asks for
      * (`DerivationRequired`: that unit wrote nothing), which is made between them, while none is open. */
    private def operation[A](storage: AccountStorage)(work: (AccountStore, Derived) => A): A =
      derivations.blocking(derived => UnitsOpen.counted(storage).transaction(store => work(store, derived)).unsafeRunSync())
    def signIn(storage: AccountStorage, users: Vector[AccountUser], login: String, password: String): AccountSession =
      operation(storage)((store, derived) => store.loginReplacing(users, login, password, derived, None).session)
    def imperative[A](storage: AccountStorage, settings: ImperativeSettings, declared: DeclaredDirectory, clock: Clock)(work: ImperativeAccounts => A): A =
      operation(storage)((store, derived) => work(store.imperative(Some(settings), declared, () => store.directory(Some(settings), declared), derived, clock, new LifecycleRecord)))
    /** The imperative core over sessions of the caller's own, which `front` puts in front of the library's own of the
      * unit (`AccountStore.sessions`, `AccountStore.imperativeOver`); the history is the library's. */
    def over[A](storage: AccountStorage, settings: ImperativeSettings, declared: DeclaredDirectory, clock: Clock, front: AccountSessions => AccountSessions)(
        work: ImperativeAccounts => A): A = operation(storage) { (store, derived) =>
      val library = store.sessions(() => store.directory(Some(settings), declared))
      work(store.imperativeOver(Some(settings), declared, front(library), library, derived, clock))
    }
    def browser(reads: AccountReads, users: Vector[AccountUser], secret: String): Option[AccountCredential] = reads.browser(users, secret)
    def bearer(reads: AccountReads, users: Vector[AccountUser], secret: String): Option[AccountCredential] = reads.bearer(users, secret)
    def code(secret: String, at: Instant): String = Totp.code(Totp.decodeSecret(secret).get, Totp.stepAt(at))
  }

  final class MovableClock(var now: Instant) extends Clock {
    def getZone: ZoneId = ZoneOffset.UTC
    override def withZone(zone: ZoneId): Clock = this
    def instant(): Instant = now
    def advance(seconds: Long): Unit = now = now.plusSeconds(seconds)
  }
  val Start: Instant = Instant.parse("2026-01-01T00:00:00Z")
  val Password = "synthetic transfer password"
  private val Wrong = "synthetic wrong password"
  private val SecondFactor = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  val Policy: IndexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  /** The names of two answers a case looks into: the accounts listed while a counter locks one, and a minute later. */
  val LockedListing = "accounts listed while the password counter locks"
  val OpenListing = "accounts listed a minute on"
  /** The names of the answers of provider sign-in: of the corpus's four identities, and of one the store never saw. */
  val AdmittedSignIn = "a provider sign-in of the account a rule admitted"
  val WaitingSignIn = "a provider sign-in of the application"
  val AssignedSignIn = "a provider sign-in of the identity configuration assigns"
  val DeniedSignIn = "a provider sign-in of the account the rules deny"
  val FirstSignIn = "a first provider sign-in under a name that is taken"
  /** A declared sign-in is verified with PBKDF2 at its full cost on every store: derived once. */
  private lazy val Hash: String = ponygirls.auth.Password.hash(Password.toCharArray)
  private def human(id: String): AccountUser = AccountUser(id, "human", id.capitalize, Some(id), Some(Hash), true, AccountOrigin.Declarative)
  private val Agent = AccountUser("bot", "agent", "Bot", None, None, true, AccountOrigin.Declarative)

  /** Provider sign-in as the corpus and its questions configure it: one provider; a rule that denies, before one that
    * admits and one that sends to review; and an identity that configuration assigns to the declared administrator. */
  private val Provider = ProviderName.parse("acme").get
  private val ProviderKind = ProviderKindName.parse("oidc").get
  private val MemberOf = AttributeName.parse("memberOf").get
  private val Built = ProviderFingerprint.of(ProviderKind, Json.obj(), Vector.empty)
  /** An identity of the corpus's provider, as the provider reports and asserts it at a sign-in. */
  private def identity(subject: String, login: String, groups: String*): ExternalIdentity = ExternalIdentity(IdentityKey(Provider, "tenant-transfer", subject),
    IdentityDisplay(Some(login), Some(s"$login of Acme"), Some(s"$login@example.org")), Asserted(Map(MemberOf -> groups.toSet)))
  private val Assigned = identity("subject-alice", "alice.at.acme")
  private def rule(name: String, outcome: RuleOutcome): AdmissionRule =
    AdmissionRule(RuleName.parse(name).get, Provider, RuleSubject.Asserting(Vector(Requirement(MemberOf, Set(name)))), outcome)
  private val SignIn = ExternalSignIn(URI.create("https://transfer.example.org"), Vector(ConfiguredProvider(Provider, ProviderKind, true, "Acme", Built, None)),
    Vector(rule("leavers", RuleOutcome.Deny), rule("staff", RuleOutcome.Admit), rule("guests", RuleOutcome.Review)), RuleOutcome.Deny, Duration.ofDays(7), PasswordForm.Shown,
    Map(Assigned.key -> "alice"))

  /** What a corpus was written with and what it gave out: the configuration two stores are asked under, the secrets of
    * the sessions and the tokens by a name of the case, the code of the pending invitation, and when the corpus ended. */
  final class Corpus(val users: Vector[AccountUser], val declared: DeclaredDirectory, val settings: ImperativeSettings, val sessions: Map[String, String],
    val tokens: Map[String, String], val invitation: String, val ended: Instant) {
    override def toString: String = "Corpus(<redacted>)"
  }
  /** The key file of the second factors: both stores of a case open the sealed secrets with it. */
  def vault(directory: Path): TotpVault = {
    val file = directory.resolve("totp.key")
    if (!Files.exists(file)) Files.writeString(file, Secrets.generate())
    TotpVault.load(file, "transfer")
  }

  /** The imperative accounts as the corpus and its questions configure them. */
  private def settings(vault: TotpVault): ImperativeSettings = ImperativeSettings("transfer", signup = true, requireApproval = false, enrollment = true, maxUsers = 10,
    enrollmentTtl = Duration.ofDays(1), issuer = "Transfer", reservedUsernames = Set.empty, vault = vault, sso = Some(SignIn))
  /** What [[signUp]] asks under on a store whose account rows no corpus wrote: the corpus's configuration of the
    * imperative accounts, no declared user, no secret, and the corpus's first instant as its end. */
  def unwritten(vault: TotpVault): Corpus = new Corpus(Vector.empty, DeclaredDirectory(Vector.empty, Set.empty), settings(vault), Map.empty, Map.empty, "", Start)

  /** The corpus, through the port alone: declared users of whom one is removed again (a tombstone, and her session
    * gone), sessions of which one is signed out, issued tokens of which one is revoked, imperative accounts active
    * (with a second factor that is required, failures on its counter and a password counter beyond its lock), disabled
    * and pending, a pending invitation, preferences changed more than once, and the identities of provider sign-in:
    * of an account that a rule admitted, of an application, of the declared administrator by configuration, and of
    * an account that the rules came to deny. */
  def corpus(storage: AccountStorage, vault: TotpVault): Corpus = {
    val clock = new MovableClock(Start)
    def unit[A](work: AccountStore => A): A = { clock.advance(1); storage.transaction(work).unsafeRunSync() }
    val first = Vector(human("alice"), human("carol"), Agent)
    val users = Vector(human("alice"), Agent)
    val declared = DeclaredDirectory(users, Set("alice"))
    val settings = AccountTransferSupport.settings(vault)
    def completed[A](outcome: AccountOutcome[A]): A = outcome match {
      case AccountOutcome.Completed(value) => value
      case AccountOutcome.Rejected(reason, _) => throw new AssertionError("the corpus was refused: " + reason)
    }
    /** A declared sign-in and an operation of the imperative core, each a second after what came before, as a unit is. */
    def signIn(login: String): AccountSession = { clock.advance(1); Ports.signIn(storage, first, login, Password) }
    def imperative[A](configured: ImperativeSettings)(work: ImperativeAccounts => A): A = { clock.advance(1); Ports.imperative(storage, configured, declared, clock)(work) }
    def credentials: NewCredentials = NewCredentials(Password, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = true)
    unit(_.installDeclared(DeclaredDirectory(first, Set("alice")), first))
    val carol = signIn("carol")
    val signedOut = signIn("alice")
    val alice = signIn("alice")
    val kept = unit(_.issue(first, alice.credential, "kept"))
    val revoked = unit(_.issue(first, alice.credential, "revoked"))
    unit(_.revoke(first, alice.credential, revoked.token.id))
    unit(_.logout(first, signedOut.secret))
    unit(_.installDeclared(declared, users))
    val ivan = completed(imperative(settings)(_.signup("ivan", "ivan@example.test", credentials, None))) match {
      case SignupResult.Active(signedIn) => signedIn.session
      case SignupResult.Pending => throw new AssertionError("the corpus's account was not activated")
    }
    clock.advance(60)
    completed(imperative(settings)(_.signup("dora", "dora@example.test", credentials, None)))
    completed(imperative(settings)(_.setEnabled(alice.credential, "dora", false)))
    clock.advance(60)
    completed(imperative(settings.copy(requireApproval = true))(_.signup("petra", "petra@example.test", credentials, None)))
    val invitation = completed(imperative(settings)(_.issueInvitation(alice.credential, "newbie"))).code
    // Provider sign-in, from an instant with a part of a second on: an account and its identity row are bound by an
    // instant that every store keeps to the microsecond.
    clock.now = clock.now.plusNanos(123456000)
    def provided(who: ExternalIdentity): ProviderSignIn = completed(imperative(settings)(_.providerSignIn(who, Built, None, applications = true)))
    provided(identity("subject-olga", "olga", "staff"))
    provided(identity("subject-quinn", "quinn", "guests"))
    provided(Assigned)
    provided(identity("subject-ruth", "ruth", "staff"))
    provided(identity("subject-ruth", "ruth", "staff", "leavers"))
    // Failures that stay on the counters: two wrong codes after the right password, then wrong passwords up to the lock.
    (1 to 2).foreach(_ => imperative(settings)(_.login("ivan", Password, Some("000000"), None)))
    (1 to 10).foreach(_ => imperative(settings)(_.login("ivan", Wrong, None, None)))
    unit { store =>
      val preferences = store.indexing(IndexingService.Haystack, Policy)
      preferences.setChoice("alice", IndexingChoice.Disable)
      preferences.setChoice("alice", IndexingChoice.Enable)
      preferences.setChoice("alice", IndexingChoice.Disable)
      preferences.setOverride("ivan", IndexingChoice.Disable)
      preferences.setChoice("bot", IndexingChoice.Enable)
    }
    new Corpus(users, declared, settings, Map("alice" -> alice.secret, "signed out" -> signedOut.secret, "carol" -> carol.secret, "ivan" -> ivan.secret),
      Map("kept" -> kept.secret, "revoked" -> revoked.secret), invitation, clock.now)
  }

  /** A sign-up under `name` on a store that holds the corpus, a minute after the corpus ended: whether the account was
    * made, or why not. A name the service retains (the accounts' own rows, or an identity the service's own data
    * names) is refused as unavailable. */
  def signUp(storage: AccountStorage, corpus: Corpus, name: String): Either[String, String] = {
    val clock = new MovableClock(corpus.ended.plusSeconds(60))
    val credentials = NewCredentials(Password, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false)
    told(Ports.imperative(storage, corpus.settings, corpus.declared, clock)(_.signup(name, name + "@example.test", credentials, None))).map {
      case SignupResult.Active(_) => "active"
      case SignupResult.Pending => "pending"
    }
  }

  private def told[A](outcome: AccountOutcome[A]): Either[String, A] = outcome match {
    case AccountOutcome.Completed(value) => Right(value)
    case AccountOutcome.Rejected(reason, locked) => Left(reason.toString + locked.fold("")(" locked " + _))
  }
  /** Every answer of the account port about the corpus, each under a name: what a store that holds the corpus's rows
    * answers, whichever store it is. The answers that write (a sign-in) are asked last, and of each store once: the
    * two stores of a case are asked the same, at the same instants of a clock of their own. */
  def answers(storage: AccountStorage, corpus: Corpus): Vector[(String, Any)] = {
    val clock = new MovableClock(corpus.ended.plusSeconds(30))
    def read[A](work: AccountReads => A): A = storage.read(work).unsafeRunSync()
    def unit[A](work: AccountStore => A): A = storage.transaction(work).unsafeRunSync()
    def imperative[A](work: ImperativeAccounts => A): A = Ports.imperative(storage, corpus.settings, corpus.declared, clock)(work)
    val directory = read(_.directory(Some(corpus.settings), corpus.declared))
    val admin = read(Ports.browser(_, directory, corpus.sessions("alice"))).getOrElse(throw new AssertionError("the corpus's administrator has no session on this store"))
    // Read before the units that use it: a unit of work is not opened inside another.
    val member = read(Ports.browser(_, directory, corpus.sessions("ivan"))).getOrElse(throw new AssertionError("the corpus's imperative account has no session on this store"))
    /** The accounts as an administrator lists them at the clock's instant: every stored value of an imperative row
      * that the port shows, and whether its counters lock it now. */
    def listed(): Any = told(imperative(_.listUsers(admin)))
    val reads = Vector[(String, Any)](
      "directory" -> directory.sortBy(_.id),
      "active imperative users" -> read(_.activeImperativeUsers()),
      "administrators" -> Vector("alice", "bot", "carol", "ivan", "dora", "petra", "nobody").map(id => id -> read(_.administrator(Some(corpus.settings), corpus.declared, id))),
      "sessions" -> corpus.sessions.toVector.sortBy(_._1).map((name, secret) => name -> read(Ports.browser(_, directory, secret))),
      "tokens as bearers" -> corpus.tokens.toVector.sortBy(_._1).map((name, secret) => name -> read(Ports.bearer(_, directory, secret))),
      "sessions are no bearers" -> read(Ports.bearer(_, directory, corpus.sessions("alice"))),
      "tokens listed" -> Vector("alice", "ivan", "carol").map(owner => owner -> read(_.tokens(owner))),
      "preferences" -> unit(store => Vector("alice", "ivan", "bot", "carol", "nobody").map(owner => owner -> store.indexing(IndexingService.Haystack, Policy).get(owner))),
      LockedListing -> listed(),
      "enrollments listed" -> told(imperative(_.listEnrollments(admin))),
      "the invitation" -> told(imperative(_.inspectEnrollment(corpus.invitation))),
      "a profile" -> told(imperative(_.profile(member))).map(profile => (profile.user, profile.admin, profile.imperative)))
    // Ten failures lock the password for a minute from the last of them: the lock is there thirty seconds after the
    // corpus ended and gone a minute later, on both stores at the same instants.
    val refused = "a sign-in while the lock lasts" -> told(imperative(_.login("ivan", Password, None, None) match {
      case LoginDecision.Imperative(outcome) => outcome
      case LoginDecision.NotImperative => throw new AssertionError("not an imperative login")
    })).map(_.user)
    clock.advance(60)
    val open = OpenListing -> listed()
    // The second factor: the sealed secret opens with the key file and a code of now is taken; the same code is not taken twice.
    def signIn(): Any = told(imperative(_.login("ivan", Password, Some(Ports.code(SecondFactor, clock.now)), None) match {
      case LoginDecision.Imperative(outcome) => outcome
      case LoginDecision.NotImperative => throw new AssertionError("not an imperative login")
    })).map(_.user)
    val factor = Vector("a sign-in with the second factor" -> signIn(), "the same code again" -> signIn())
    // The declared directory is the one the store holds: installing it again ends nothing, and a declared sign-in is taken.
    unit(_.installDeclared(corpus.declared, corpus.users))
    val declared = Vector[(String, Any)](
      "the session after the directory is installed again" -> read(Ports.browser(_, directory, corpus.sessions("alice"))),
      "a declared sign-in" -> Ports.signIn(storage, corpus.users, "alice", Password).credential.userId,
      "a removed user's sign-in" -> scala.util.Try(Ports.signIn(storage, corpus.users, "carol", Password)).failed.toOption.collect { case failure: AccountFailure => failure.code })
    // Provider sign-in decides on the rows the store holds: the account its identity row binds, the application that
    // waits, the declared user of configuration, the account the rules deny; and an identity that is new to the store,
    // which reports a name that is taken.
    def provided(who: ExternalIdentity): Any = told(imperative(_.providerSignIn(who, Built, None, applications = true))).map {
      case ProviderSignIn.Established(signedIn, created) => ("established", signedIn.user.id, created)
      case other => other
    }
    val provider = Vector[(String, Any)](
      AdmittedSignIn -> provided(identity("subject-olga", "olga", "staff")),
      WaitingSignIn -> provided(identity("subject-quinn", "quinn", "guests")),
      AssignedSignIn -> provided(Assigned),
      DeniedSignIn -> provided(identity("subject-ruth", "ruth", "staff", "leavers")),
      FirstSignIn -> provided(identity("subject-sven", "olga", "staff")))
    (reads :+ refused :+ open) ++ factor ++ declared ++ provider
  }
}
