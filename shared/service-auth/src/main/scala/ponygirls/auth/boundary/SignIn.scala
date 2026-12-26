package ponygirls.auth.boundary

import cats.syntax.all.*
import io.circe.Json
import java.net.URI
import java.time.Duration
import ponygirls.auth.{DeclaredDirectory, ImperativeSettings}
import ponygirls.auth.sso.*
import ponygirls.runtime.CheckedIO

/** The `sso` block of a service's configuration as its parser read it: texts and numbers, not yet judged. An absent
  * `sessionDays`, `otherwise` or `passwordForm` is the standard value of the companion. */
final case class SignInConfig(origin: Option[String], sessionDays: Int, otherwise: String, passwordForm: String,
  providers: Vector[ProviderConfig], rules: Vector[RuleConfig])
object SignInConfig {
  val StandardSessionDays = 7
  val StandardOtherwise: String = RuleOutcome.Deny.text
  val StandardPasswordForm: String = PasswordForm.Shown.text
}
/** `settings`: the kind's own, read by the kind. They name the files of its secrets, so it prints without them. */
final case class ProviderConfig(name: String, kind: String, enabled: Boolean, label: String, settings: Json) {
  override def toString: String = s"ProviderConfig($name,$kind,$enabled,<settings redacted>)"
}
/** Exactly one of `everyone` (true), `asserted` (an attribute to its values; not empty) and `identity`. */
final case class RuleConfig(name: String, provider: String, everyone: Boolean, asserted: Vector[(String, Vector[String])],
  identity: Option[IdentityConfig], outcome: String)
final case class IdentityConfig(scope: Option[String], subject: String)
/** One element of `identities` of the declared user `user`, in the order the user's list has them. */
final case class DeclaredIdentityConfig(user: String, provider: String, identity: IdentityConfig)

/** The loader of provider sign-in. A fault names the member it concerns as the configuration spells it in camel case
  * (`sso.providers[1].settings.clientId`, `sso.rules[0].asserted.groups`, `users.<id>.identities[0].scope`) and why,
  * and never a value. */
object SignInSettings {
  import SignInConfigReason.*
  val MaximumProviders = 8
  val MaximumRules = 64
  val MaximumIdentitiesOfUser = 8
  val MinimumSessionDays = 1
  val MaximumSessionDays = 90
  val MaximumLabelLength = 32
  val MaximumValuesOfAttribute = 32
  private val MaximumTextLength = 255

  private type Checked[A] = Either[SignInConfigFault, A]
  private def fault(member: String, reason: SignInConfigReason): SignInConfigFault = SignInConfigFault(member, reason)
  private def need(holds: Boolean, member: => String, reason: => SignInConfigReason): Checked[Unit] = Either.cond(holds, (), fault(member, reason))
  private def unique(names: Vector[String], member: Int => String): Checked[Unit] =
    names.indices.find(index => names.take(index).contains(names(index))).map(index => fault(member(index), Duplicate)).toLeft(())

  /** A scope, a subject or a value of an attribute: 1 to 255 UTF-16 units of well-formed text without a control
    * character, which is what a kind lets into an identity. */
  private def plain(text: String): Boolean = text.nonEmpty && text.length <= MaximumTextLength && !text.exists(_.isControl) &&
    text.codePoints().noneMatch(point => point >= 0xd800 && point <= 0xdfff)
  private def printable(point: Int): Boolean = Character.getType(point) match {
    case Character.CONTROL | Character.FORMAT | Character.SURROGATE | Character.PRIVATE_USE | Character.UNASSIGNED |
         Character.LINE_SEPARATOR | Character.PARAGRAPH_SEPARATOR => false
    case _ => true
  }
  private def label(text: String): Boolean = text.nonEmpty && text.codePointCount(0, text.length) <= MaximumLabelLength && text.codePoints().allMatch(printable(_))

  private enum Subject {
    case Everyone
    case Asserting(requirements: Vector[Requirement])
    case Identity(identity: IdentityConfig)
  }
  private final case class Rule(member: String, name: RuleName, provider: ProviderName, subject: Subject, outcome: RuleOutcome)
  private final case class Provider(member: String, name: ProviderName, kind: ProviderKindName, entry: ProviderConfig)
  private final case class Assigned(member: String, user: String, provider: ProviderName, identity: IdentityConfig)
  private final case class Block(sessionLifetime: Duration, otherwise: RuleOutcome, passwordForm: PasswordForm, providers: Vector[Provider], rules: Vector[Rule])

  private def identityText(member: String, identity: IdentityConfig): Checked[Unit] =
    need(plain(identity.subject), s"$member.subject", Malformed) *> need(identity.scope.forall(plain), s"$member.scope", Malformed)

  private def provider(entry: ProviderConfig, index: Int): Checked[Provider] = {
    val member = s"sso.providers[$index]"
    for {
      name <- ProviderName.parse(entry.name).toRight(fault(s"$member.name", Malformed))
      kind <- ProviderKindName.parse(entry.kind).toRight(fault(s"$member.kind", Malformed))
      _ <- need(label(entry.label), s"$member.label", Malformed)
    } yield Provider(member, name, kind, entry)
  }
  private def requirement(member: String, attribute: String, values: Vector[String]): Checked[Requirement] = for {
    name <- AttributeName.parse(attribute).toRight(fault(member, Malformed))
    _ <- need(values.nonEmpty && values.size <= MaximumValuesOfAttribute && values.forall(plain), s"$member.${name.value}", OutOfRange)
  } yield Requirement(name, values.toSet)
  private def rule(entry: RuleConfig, index: Int, configured: Vector[ProviderName]): Checked[Rule] = {
    val member = s"sso.rules[$index]"
    for {
      name <- RuleName.parse(entry.name).toRight(fault(s"$member.name", Malformed))
      provider <- ProviderName.parse(entry.provider).toRight(fault(s"$member.provider", Malformed))
      _ <- need(configured.contains(provider), s"$member.provider", Unknown(configured.map(_.value)))
      outcome <- RuleOutcome.values.find(_.text == entry.outcome).toRight(fault(s"$member.outcome", OutOfRange))
      // Exactly one subject: a rule with none would match every identity of its provider without saying so.
      _ <- need(entry.everyone || entry.asserted.nonEmpty || entry.identity.nonEmpty, member, Required)
      _ <- need(!entry.everyone || (entry.asserted.isEmpty && entry.identity.isEmpty), s"$member.everyone", Forbidden)
      _ <- need(entry.asserted.isEmpty || entry.identity.isEmpty, s"$member.identity", Forbidden)
      _ <- unique(entry.asserted.map(_._1), _ => s"$member.asserted")
      requirements <- entry.asserted.traverse((attribute, values) => requirement(s"$member.asserted", attribute, values))
      _ <- entry.identity.traverse_(identityText(s"$member.identity", _))
    } yield Rule(member, name, provider, entry.identity.fold(if (entry.everyone) Subject.Everyone else Subject.Asserting(requirements))(Subject.Identity(_)), outcome)
  }
  private def block(config: SignInConfig): Checked[Block] = for {
    _ <- need(config.sessionDays >= MinimumSessionDays && config.sessionDays <= MaximumSessionDays, "sso.sessionDays", OutOfRange)
    otherwise <- RuleOutcome.values.find(_.text == config.otherwise).toRight(fault("sso.otherwise", OutOfRange))
    passwordForm <- PasswordForm.values.find(_.text == config.passwordForm).toRight(fault("sso.passwordForm", OutOfRange))
    _ <- need(config.providers.size <= MaximumProviders, "sso.providers", OutOfRange)
    providers <- config.providers.zipWithIndex.traverse(provider(_, _))
    _ <- unique(providers.map(_.name.value), index => s"sso.providers[$index].name")
    _ <- need(config.rules.size <= MaximumRules, "sso.rules", OutOfRange)
    rules <- config.rules.zipWithIndex.traverse(rule(_, _, providers.map(_.name)))
    _ <- unique(rules.map(_.name.value), index => s"sso.rules[$index].name")
  } yield Block(Duration.ofDays(config.sessionDays.toLong), otherwise, passwordForm, providers, rules)

  /** The declared identities, each with its member: the place in its own user's list. */
  private def assigned(identities: Vector[DeclaredIdentityConfig], configured: Vector[ProviderName]): Checked[Vector[Assigned]] = {
    val placed = identities.zipWithIndex.map((entry, index) => entry -> s"users.${entry.user}.identities[${identities.take(index).count(_.user == entry.user)}]")
    for {
      _ <- identities.map(_.user).distinct.traverse_(user => need(identities.count(_.user == user) <= MaximumIdentitiesOfUser, s"users.$user.identities", OutOfRange))
      found <- placed.traverse { (entry, member) =>
        for {
          provider <- ProviderName.parse(entry.provider).toRight(fault(s"$member.provider", Malformed))
          _ <- need(configured.contains(provider), s"$member.provider", Unknown(configured.map(_.value)))
          _ <- identityText(member, entry.identity)
        } yield Assigned(member, entry.user, provider, entry.identity)
      }
      // One identity is one user's, once: given twice, the second is the fault.
      _ <- found.indices.find(index => found.take(index).exists(other => other.provider == found(index).provider && other.identity == found(index).identity))
        .map(index => fault(found(index).member, Duplicate)).toLeft(())
    } yield found
  }
  private def judged(config: Option[SignInConfig], identities: Vector[DeclaredIdentityConfig]): Checked[Option[(Block, Vector[Assigned])]] = for {
    read <- config.traverse(block)
    found <- assigned(identities, read.toVector.flatMap(_.providers.map(_.name)))
  } yield read.map(_ -> found)

  /** The checks that need neither a file nor the registry: shapes, ranges, names, and the references between the
    * members of the block. `load` runs it first; a command that only checks a configuration can run it alone. */
  def checked(config: Option[SignInConfig], identities: Vector[DeclaredIdentityConfig]): Either[SignInConfigFault, Unit] = judged(config, identities).void

  private def origin(stated: Option[String], allowed: Vector[String]): Checked[URI] = for {
    text <- stated.orElse(Some(allowed).collect { case Vector(only) => only }).toRight(fault("sso.origin", Required))
    uri <- CanonicalOrigin.parse(text).left.map(_ => fault("sso.origin", Malformed))
    _ <- need(allowed.contains(text), "sso.origin", Unknown(allowed))
  } yield uri
  /** The scope of an identity that configuration names: the provider's one scope, which the configuration then leaves
    * out, or the one it gives for a provider that has none. */
  private def scope(member: String, descriptor: ProviderDescriptor, identity: IdentityConfig): Checked[String] = (descriptor.scope, identity.scope) match {
    case (Some(one), None) => Right(one)
    case (Some(_), Some(_)) => Left(fault(s"$member.scope", Forbidden))
    case (None, Some(own)) => Right(own)
    case (None, None) => Left(fault(s"$member.scope", Required))
  }
  private def assertable(member: String, descriptor: ProviderDescriptor, requirement: Requirement): Checked[Unit] = need(descriptor.assertable match {
    case Assertable.Attributes(names) => names(requirement.attribute)
    case Assertable.Values(values) => values.get(requirement.attribute).exists(known => requirement.values.subsetOf(known))
  }, s"$member.asserted.${requirement.attribute.value}", NotAssertable)

  /** `settings` with provider sign-in as configured; `settings` as given when `config` is absent. The one place that
    * makes settings with provider sign-in.
    *
    * In this order: `checked`; what needs neither a file nor a provider (the master switch, the origin, the declared
    * users); then every provider is built by the registry, which reads the files of its secrets through `secrets`
    * confined to the paths `keyFiles` admits; then what needs the providers (what a rule may assert, the scope of an
    * identity). So a block that the first two refuse builds no provider, and nothing is returned before every provider
    * is built. A provider that is switched off is built as the others are. */
  def load(settings: Option[ImperativeSettings], config: Option[SignInConfig], identities: Vector[DeclaredIdentityConfig],
    declared: DeclaredDirectory, allowedOrigins: Vector[String], keyFiles: KeyFilePolicy, secrets: DigestReader,
    providers: SignInProviders[CheckedIO]): Either[SignInConfigFault, Option[ImperativeSettings]] = judged(config, identities).flatMap {
    case None => Right(settings)
    case Some((block, assignments)) => for {
      active <- settings.toRight(fault("sso", Forbidden))
      at <- origin(config.flatMap(_.origin), allowedOrigins)
      _ <- assignments.traverse_ { identity =>
        declared.user(identity.user).toRight(fault(s"users.${identity.user}", Required)).flatMap(user =>
          need(user.userType == Human && user.login.nonEmpty && user.passwordHash.nonEmpty, s"users.${identity.user}.identities", Forbidden))
      }
      confined = secrets.within(keyFiles)
      built <- block.providers.traverse { provider =>
        providers.provider(provider.name, provider.kind, provider.entry.settings, confined)
          .bimap(refused => refused.copy(member = s"${provider.member}.${refused.member}"), provider -> _)
      }
      descriptors = built.map((provider, instance) => provider.name -> instance.descriptor).toMap
      rules <- block.rules.traverse { rule =>
        val descriptor = descriptors(rule.provider)
        (rule.subject match {
          case Subject.Everyone => Right(RuleSubject.Everyone)
          case Subject.Asserting(requirements) => requirements.traverse_(assertable(rule.member, descriptor, _)).as(RuleSubject.Asserting(requirements))
          case Subject.Identity(identity) => scope(s"${rule.member}.identity", descriptor, identity).map(RuleSubject.Exactly(_, identity.subject))
        }).map(AdmissionRule(rule.name, rule.provider, _, rule.outcome))
      }
      keys <- assignments.traverse(identity => scope(identity.member, descriptors(identity.provider), identity.identity)
        .map(found => IdentityKey(identity.provider, found, identity.identity.subject) -> identity.user))
    } yield Some(active.copy(sso = Some(ExternalSignIn(at, built.map((provider, instance) =>
      ConfiguredProvider(provider.name, provider.kind, provider.entry.enabled, provider.entry.label, instance.fingerprint, instance.descriptor.scope)),
      rules, block.otherwise, block.sessionLifetime, block.passwordForm, keys.toMap))))
  }
  private val Human = "human"
}
