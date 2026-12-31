package ponygirls.auth

import io.circe.Json
import java.time.Instant
import ponygirls.auth.sso.{AdmissionRule, ConfiguredProvider, ProviderDescriptor, RuleSubject, SignInDispatch}

/** Strict codec of the account endpoints added for imperative accounts (design §5.1, §12). Requests follow the
  * `AccountJson` rules: exact member sets (an optional member is either absent or well-typed), non-empty bounded
  * strings, booleans as JSON booleans; any violation is `invalid`. Responses never carry a password, a TOTP
  * secret or a code digest; an enrollment code appears only in the one response that issues it.
  */
private[auth] object ImperativeAccountJson {
  import ImperativePolicy.*

  /** Bound of names, ids and enrollment codes; their policies are checked by the core. */
  val MaximumTextLength: Int = LoginMaximumLength
  private val TotpAlgorithm = "SHA1"

  /** The members of a request body whose member set has been checked. */
  final class Body private[ImperativeAccountJson] (json: Json) {
    private def member(key: String): Option[Json] = json.asObject.flatMap(_(key))
    def text(key: String, maximum: Int): String = optionalText(key, maximum).getOrElse(throw AccountFailure("invalid"))
    def optionalText(key: String, maximum: Int): Option[String] = member(key).map { value =>
      val result = value.asString.getOrElse(throw AccountFailure("invalid"))
      if (result.isEmpty || result.length > maximum) throw AccountFailure("invalid")
      result
    }
    def flag(key: String): Boolean = member(key).flatMap(_.asBoolean).getOrElse(throw AccountFailure("invalid"))
    override def toString: String = "Body(<redacted>)"
  }
  /** A JSON object whose members are exactly `required` plus any subset of `optional`. */
  def body(value: Option[Json], required: Set[String], optional: Set[String]): Body = {
    val keys = value.flatMap(_.asObject).map(_.keys.toSet).getOrElse(throw AccountFailure("invalid"))
    if (!required.subsetOf(keys) || !keys.subsetOf(required ++ optional)) throw AccountFailure("invalid")
    new Body(value.get)
  }
  def noBody(value: Option[Json]): Unit = if (value.nonEmpty) throw AccountFailure("invalid")

  def credentials(body: Body): NewCredentials = NewCredentials(body.text("password", PasswordMaximumLength),
    body.text("totpSecret", Totp.SecretTextLength), body.text("totpCode", Totp.Digits), body.flag("requireTotp"))

  private def text(value: String): Json = Json.fromString(value)
  private def nullable(value: Option[String]): Json = value.fold(Json.Null)(text)
  private def time(value: Instant): Json = text(value.toString)
  private def number(value: Int): Json = Json.fromInt(value)

  val ok: Json = Json.obj("ok" -> Json.True)
  def signedIn(user: AccountUser): Json = Json.obj("user" -> AccountJson.user(user))
  val signupPending: Json = Json.obj("status" -> text(AccountStatus.Pending.text))
  def signupActive(user: AccountUser): Json = Json.obj("status" -> text(AccountStatus.Active.text), "user" -> AccountJson.user(user))

  /** Credential resets follow the master switch (AM1), so `reset` is true wherever this endpoint exists. While provider
    * sign-in is configured the policy also names the providers that are switched on, in the order of the
    * configuration, and how the sign-in card shows its password form; without it neither member is there. */
  def policy(settings: ImperativeSettings): Json = Json.fromFields(policyOfAccounts(settings) ++ settings.sso.toVector.flatMap(signIn => Vector(
    "providers" -> Json.fromValues(signIn.providers.filter(_.enabled).map(provider => Json.obj("name" -> text(provider.name.value), "label" -> text(provider.label)))),
    "passwordForm" -> text(signIn.passwordForm.text))))
  private def policyOfAccounts(settings: ImperativeSettings): Vector[(String, Json)] = Vector(
    "signup" -> Json.fromBoolean(settings.signup),
    "approval" -> Json.fromBoolean(settings.requireApproval),
    "enrollment" -> Json.fromBoolean(settings.enrollment),
    "reset" -> Json.True,
    "issuer" -> text(settings.issuer),
    "username" -> Json.obj("pattern" -> text(UsernamePattern)),
    "password" -> Json.obj("minLength" -> number(PasswordMinimumLength), "maxLength" -> number(PasswordMaximumLength)),
    "totp" -> Json.obj("algorithm" -> text(TotpAlgorithm), "digits" -> number(Totp.Digits), "period" -> Json.fromLong(Totp.StepSeconds),
      "secretBytes" -> number(Totp.SecretBytes)))

  private def source(origin: AccountOrigin): Json = text(origin match {
    case AccountOrigin.Declarative => "declarative"
    case AccountOrigin.Imperative => "imperative"
  })
  private val NoTotp = "none"
  private val OwnCredentials = "own"
  private val NoCredentials = "none"

  /** An account without credentials of its own (one a provider sign-in made) manages neither a password nor an
    * authenticator, and cannot make the proof a credential reset asks of its administrator. An account that has an
    * identity of provider sign-in lists them; any other has no such member. */
  def profile(value: AccountProfile, settings: ImperativeSettings): Json = {
    val imperative = Json.fromBoolean(value.imperative.nonEmpty)
    val own = Json.fromBoolean(value.imperative.exists(_.ownCredentials))
    Json.fromFields(Vector(
      "user" -> AccountJson.user(value.user),
      "source" -> source(value.user.origin),
      "admin" -> Json.fromBoolean(value.admin),
      "email" -> nullable(value.imperative.map(_.email)),
      "totp" -> Json.obj("required" -> Json.fromBoolean(value.imperative.exists(_.totpRequired)),
        "state" -> text(value.imperative.fold(NoTotp)(_.totp.text))),
      "manage" -> Json.obj("email" -> imperative, "password" -> own, "totp" -> own, "users" -> Json.fromBoolean(value.admin),
        "enrollment" -> Json.fromBoolean(value.admin && settings.enrollment),
        "reset" -> Json.fromBoolean(value.admin && value.imperative.forall(_.ownCredentials)))) ++
      Option.when(value.identities.nonEmpty)("identities" -> Json.fromValues(value.identities.map(identity => Json.obj(
        "provider" -> text(identity.key.provider.value), "label" -> text(identity.label), "login" -> nullable(identity.login),
        "name" -> nullable(identity.name), "checkedAt" -> identity.checkedAt.fold(Json.Null)(time))))))
  }

  /** The object that, put into `identities` of a declared user in the configuration, assigns the identity to that
    * user: the provider and the subject, and the scope exactly for a provider that has no one scope. None for an
    * identity whose provider is not configured: no configuration can name it. */
  private def declaration(identity: ListedIdentity, settings: ImperativeSettings): Option[Json] =
    settings.sso.flatMap(_.providers.find(_.name == identity.key.provider)).map(provider => Json.fromFields(
      Vector("provider" -> text(identity.key.provider.value)) ++ Option.when(provider.scope.isEmpty)("scope" -> text(identity.key.scope)) :+
        ("subject" -> text(identity.key.subject))))
  /** What the users list says of an account's provider sign-in, where the list has it (`ListedAccount.signIn`). An
    * identity of a superseded account has no `declaration` when configuration assigns it already. `superseded`
    * (`by`: the declared user, `null` for an account that no identity signs in to), `namesake` and `deletable` are
    * members exactly where they apply (`ListedSignIn`), and never `null`: the page refuses one that is. */
  private def signIn(value: ListedAccount, settings: ImperativeSettings): Vector[(String, Json)] = value.signIn.toVector.flatMap { listed =>
    def assigned(identity: ListedIdentity): Boolean = listed.superseded.nonEmpty && settings.sso.exists(_.declared.contains(identity.key))
    Vector(
      "identities" -> Json.fromValues(listed.identities.map(identity => Json.fromFields(Vector(
        "provider" -> text(identity.key.provider.value), "scope" -> text(identity.key.scope), "subject" -> text(identity.key.subject),
        "login" -> nullable(identity.login), "name" -> nullable(identity.name), "email" -> nullable(identity.email),
        "checkedAt" -> identity.checkedAt.fold(Json.Null)(time), "outcome" -> nullable(identity.outcome.map(_.text)), "rule" -> nullable(identity.rule)) ++
        declaration(identity, settings).filterNot(_ => assigned(identity)).map("declaration" -> _)))),
      "standing" -> nullable(listed.standing.map(_.text)),
      "credentials" -> nullable(value.imperative.map(details => if (details.ownCredentials) OwnCredentials else NoCredentials))) ++
      listed.superseded.map(why => "superseded" -> Json.obj("by" -> nullable(why.by))) ++
      listed.namesake.map(user => "namesake" -> text(user)) ++
      listed.deletable.map(unused => "deletable" -> Json.fromBoolean(unused))
  }

  def users(values: Vector[ListedAccount], settings: ImperativeSettings): Json = Json.obj("users" -> Json.arr(values.map { value =>
    val details = value.imperative
    Json.fromFields(Vector(
      "id" -> text(value.id),
      "login" -> nullable(value.login),
      "displayName" -> text(value.displayName),
      "type" -> text(value.userType),
      "source" -> source(value.origin),
      "status" -> text(value.status.text),
      "admin" -> Json.fromBoolean(value.admin),
      "email" -> nullable(details.map(_.email)),
      "createdAt" -> details.fold(Json.Null)(listed => time(listed.createdAt)),
      "createdVia" -> nullable(details.map(_.createdVia.text)),
      "createdBy" -> nullable(details.flatMap(_.createdBy)),
      "approvedBy" -> nullable(details.flatMap(_.approvedBy)),
      "totpRequired" -> details.fold(Json.Null)(listed => Json.fromBoolean(listed.totpRequired)),
      "totpState" -> text(details.fold(NoTotp)(_.totp.text)),
      "locked" -> Json.fromBoolean(details.exists(_.locked)),
      "pendingEnrollment" -> nullable(details.flatMap(_.pendingEnrollment.map(_.text)))) ++ signIn(value, settings))
  }*))

  /** `GET /admin/sign-in`: provider sign-in as it is configured, read-only. Of a provider it shows what its descriptor
    * makes public (`descriptor`: none for a provider the registry does not hold as these settings name it), and so no
    * secret, no path of a secret's or an assertion's file and nothing read from one. Without provider sign-in the four
    * values are `null` and the lists empty. */
  def signInMethods(settings: ImperativeSettings, descriptor: ConfiguredProvider => Option[ProviderDescriptor]): Json = {
    val signIn = settings.sso
    def provider(configured: ConfiguredProvider, origin: java.net.URI): Json = {
      val described = descriptor(configured)
      Json.obj("name" -> text(configured.name.value), "kind" -> text(configured.kind.value), "enabled" -> Json.fromBoolean(configured.enabled),
        "label" -> text(configured.label), "redirect" -> text(SignInDispatch.redirect(origin, configured.name).value),
        "settings" -> Json.fromValues(described.toVector.flatMap(_.settings).map(setting => Json.obj("name" -> text(setting.name), "value" -> text(setting.value)))),
        "keysFetchedAt" -> described.flatMap(_.keysFetchedAt).fold(Json.Null)(time))
    }
    def rule(value: AdmissionRule, providers: Vector[ConfiguredProvider]): Json = {
      val (everyone, asserted, identity) = value.subject match {
        case RuleSubject.Everyone => (true, Vector.empty, Json.Null)
        case RuleSubject.Asserting(requirements) => (false, requirements, Json.Null)
        // As the configuration states it: the scope exactly for a provider that has no one scope.
        case RuleSubject.Exactly(scope, subject) => (false, Vector.empty, Json.fromFields(
          Option.when(providers.find(_.name == value.provider).forall(_.scope.isEmpty))("scope" -> text(scope)) ++ Vector("subject" -> text(subject))))
      }
      Json.obj("name" -> text(value.name.value), "provider" -> text(value.provider.value), "everyone" -> Json.fromBoolean(everyone),
        "asserted" -> Json.fromValues(asserted.map(requirement => Json.obj("attribute" -> text(requirement.attribute.value),
          "values" -> Json.fromValues(requirement.values.toVector.sorted.map(text))))),
        "identity" -> identity, "outcome" -> text(value.outcome.text))
    }
    Json.obj(
      "origin" -> nullable(signIn.map(_.origin.toString)),
      "sessionDays" -> signIn.fold(Json.Null)(found => Json.fromLong(found.sessionLifetime.toDays)),
      "otherwise" -> nullable(signIn.map(_.otherwise.text)),
      "passwordForm" -> nullable(signIn.map(_.passwordForm.text)),
      "providers" -> Json.fromValues(signIn.toVector.flatMap(found => found.providers.map(provider(_, found.origin)))),
      "rules" -> Json.fromValues(signIn.toVector.flatMap(found => found.rules.map(rule(_, found.providers)))),
      "switches" -> Json.obj("signup" -> Json.fromBoolean(settings.signup), "approval" -> Json.fromBoolean(settings.requireApproval),
        "enrollment" -> Json.fromBoolean(settings.enrollment), "reset" -> Json.True))
  }

  def enrollment(value: ListedEnrollment): Json = Json.obj("id" -> text(value.id), "username" -> text(value.username),
    "kind" -> text(value.kind.text), "createdBy" -> text(value.createdBy), "createdAt" -> time(value.createdAt), "expiresAt" -> time(value.expiresAt))
  def enrollments(values: Vector[ListedEnrollment]): Json = Json.obj("enrollments" -> Json.arr(values.map(enrollment)*))
  def issued(value: IssuedEnrollment): Json = Json.obj("enrollment" -> enrollment(value.enrollment), "code" -> text(value.code))
  def inspected(value: EnrollmentInfo): Json =
    Json.obj("username" -> text(value.username), "kind" -> text(value.kind.text), "expiresAt" -> time(value.expiresAt))
}
