package reins.accounts

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.typesafe.config.{ConfigList, ConfigObject, ConfigValue}
import io.circe.{Json, JsonObject}
import izumi.distage.config.codec.{ConfigMetaBasicType, DIConfigMeta, DIConfigReader}
import java.net.URI
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import ponygirls.auth.{AccountFailure, AccountOrigin, AccountSnapshot, AccountUser, DeclaredDirectory, ImperativeSettings, Password, Secrets}
import ponygirls.auth.boundary.{CanonicalOrigin, ConfigRefusal, ConfigRefused, ConfiguredTokens, Declared, DeclaredIdRules, DeclaredIdentityConfig,
  DeclaredTokenConfig, DeclaredUserConfig, DeclaredUsers, DigestRead, DigestReader, IdentityConfig, ImperativeAccountsConfig, ImperativeConfig,
  KeyFilePolicy, OriginPolicy, ProviderConfig, RuleConfig, SignInConfig, SignInSettings}
import ponygirls.auth.sso.{SignInConfigFault, SignInConfigReason, SignInProviders}
import ponygirls.runtime.CheckedIO
import pureconfig.ConfigReader
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** `identities`: what `auth.users[].identities` gives, each with its user's id, in the order of the configuration. */
final case class AccountsConfig(allowedOrigin: String, users: Vector[DeclaredUserConfig], accounts: DynamicAccounts,
  jdbcUrl: String, databaseUser: String, databasePasswordFile: String, identities: Vector[DeclaredIdentityConfig]) {
  override def toString: String = "AccountsConfig(<redacted>)"
}
object AccountsConfig {
  /** A configuration whose users have no provider identity. */
  def apply(allowedOrigin: String, users: Vector[DeclaredUserConfig], accounts: DynamicAccounts, jdbcUrl: String, databaseUser: String,
      databasePasswordFile: String): AccountsConfig = AccountsConfig(allowedOrigin, users, accounts, jdbcUrl, databaseUser, databasePasswordFile, Vector.empty)

  // The library's user has no `identities` and does not change: the block is read as these and converted.
  private final case class Identity(provider: String, subject: String, scope: Option[String])
  private final case class User(id: String, userType: String, displayName: String, tokens: Vector[DeclaredTokenConfig], login: Option[String],
    passwordHashFile: Option[String], enabled: Boolean, admin: Boolean, identities: Option[Vector[Identity]])
  private final case class Block(allowedOrigin: String, users: Vector[User], accounts: DynamicAccounts, jdbcUrl: String, databaseUser: String,
    databasePasswordFile: String)

  given DIConfigMeta[AccountsConfig] = DIConfigMeta(summon[DIConfigMeta[Block]].tpe)
  given DIConfigReader[AccountsConfig] = DIConfigReader.derived[Block].map { block =>
    AccountsConfig(block.allowedOrigin,
      block.users.map(user => DeclaredUserConfig(user.id, user.userType, user.displayName, user.tokens, user.login, user.passwordHashFile, user.enabled, user.admin)),
      block.accounts, block.jdbcUrl, block.databaseUser, block.databasePasswordFile,
      block.users.flatMap(user => user.identities.toVector.flatten.map(identity =>
        DeclaredIdentityConfig(user.id, identity.provider, IdentityConfig(identity.scope, identity.subject)))))
  }
}
/** `sso`: the block of provider sign-in; absent, provider sign-in is off. */
final case class DynamicAccounts(enabled: Boolean, keyFile: String, signup: Signup, enrollment: Enrollment, issuer: String, reservedUsernames: Vector[String],
  sso: Option[SignInBlock])
object DynamicAccounts {
  /** Accounts without provider sign-in. */
  def apply(enabled: Boolean, keyFile: String, signup: Signup, enrollment: Enrollment, issuer: String, reservedUsernames: Vector[String]): DynamicAccounts =
    DynamicAccounts(enabled, keyFile, signup, enrollment, issuer, reservedUsernames, None)
}
final case class Signup(enabled: Boolean, requireApproval: Boolean, maxUsers: Int)
final case class Enrollment(enabled: Boolean, ttlSeconds: Long)

/** `auth.accounts.sso` as JSON, which is what the loader and the provider kinds read; not yet judged. Its settings name
  * the files of secrets, so it prints without its content. */
final class SignInBlock(val json: Json) {
  override def toString: String = "SignInBlock(<redacted>)"
}
object SignInBlock {
  import SignInConfigReason.*
  private def json(value: ConfigValue): Json = value match {
    case members: ConfigObject => Json.fromFields(members.asScala.view.mapValues(json).toVector)
    case elements: ConfigList => Json.fromValues(elements.asScala.map(json))
    case scalar => scalar.unwrapped() match {
      case text: String => Json.fromString(text)
      case flag: java.lang.Boolean => Json.fromBoolean(flag)
      case whole: (java.lang.Integer | java.lang.Long) => Json.fromLong(whole.longValue)
      case number: java.lang.Number => Json.fromDoubleOrNull(number.doubleValue)
      case _ => Json.Null
    }
  }
  given DIConfigMeta[SignInBlock] = DIConfigMeta.fromBasic(ConfigMetaBasicType.TConfigValue)
  given ConfigReader[SignInBlock] = ConfigReader[ConfigValue].map(value => new SignInBlock(json(value)))

  private type Read[A] = Either[SignInConfigFault, A]
  /** The members of an object, none outside `known`; `at` is its path from `sso`. */
  private final class Members(at: String, values: JsonObject) {
    def required[A](name: String)(read: Json => Option[A]): Read[A] =
      optional(name)(read).flatMap(_.toRight(SignInConfigFault(s"$at.$name", Required)))
    def optional[A](name: String)(read: Json => Option[A]): Read[Option[A]] =
      values(name).traverse(value => read(value).toRight(SignInConfigFault(s"$at.$name", Malformed)))
    def objects[A](name: String)(read: (String, Json) => Read[A]): Read[Vector[A]] = optional(name)(_.asArray).flatMap(
      _.toVector.flatten.zipWithIndex.traverse((value, index) => read(s"$at.$name[$index]", value)))
  }
  private def members(at: String, value: Json, known: String*): Read[Members] = value.asObject.toRight(SignInConfigFault(at, Malformed)).flatMap { values =>
    values.keys.find(!known.contains(_)).map(unknown => SignInConfigFault(s"$at.$unknown", Unknown(known.toVector))).toLeft(new Members(at, values))
  }
  private def whole(value: Json): Option[Int] = value.asNumber.flatMap(_.toInt)
  private def texts(value: Json): Option[Vector[String]] = value.asString.map(Vector(_)).orElse(value.asArray.flatMap(_.traverse(_.asString)))

  private def identity(at: String, value: Json): Read[IdentityConfig] = for {
    read <- members(at, value, "subject", "scope")
    subject <- read.required("subject")(_.asString)
    scope <- read.optional("scope")(_.asString)
  } yield IdentityConfig(scope, subject)
  private def provider(at: String, value: Json): Read[ProviderConfig] = for {
    read <- members(at, value, "name", "kind", "enabled", "label", "settings")
    name <- read.required("name")(_.asString)
    kind <- read.required("kind")(_.asString)
    enabled <- read.required("enabled")(_.asBoolean)
    label <- read.required("label")(_.asString)
    settings <- read.required("settings")(Some(_).filter(_.isObject))
  } yield ProviderConfig(name, kind, enabled, label, settings)
  private def rule(at: String, value: Json): Read[RuleConfig] = for {
    read <- members(at, value, "name", "provider", "outcome", "everyone", "asserted", "identity")
    name <- read.required("name")(_.asString)
    provider <- read.required("provider")(_.asString)
    outcome <- read.required("outcome")(_.asString)
    everyone <- read.optional("everyone")(_.asBoolean)
    asserted <- read.optional("asserted")(_.asObject.flatMap(_.toVector.traverse((attribute, values) => texts(values).map(attribute -> _))))
    chosen <- read.optional("identity")(Some(_)).flatMap(_.traverse(identity(s"$at.identity", _)))
  } yield RuleConfig(name, provider, everyone.contains(true), asserted.toVector.flatten, chosen, outcome)

  /** The block as the loader takes it; a member the block does not have, or one of another type, is a fault. */
  def config(block: SignInBlock): Either[SignInConfigFault, SignInConfig] = for {
    read <- members("sso", block.json, "origin", "sessionDays", "otherwise", "passwordForm", "providers", "rules")
    origin <- read.optional("origin")(_.asString)
    sessionDays <- read.optional("sessionDays")(whole)
    otherwise <- read.optional("otherwise")(_.asString)
    passwordForm <- read.optional("passwordForm")(_.asString)
    providers <- read.objects("providers")(provider)
    rules <- read.objects("rules")(rule)
  } yield SignInConfig(origin, sessionDays.getOrElse(SignInConfig.StandardSessionDays), otherwise.getOrElse(SignInConfig.StandardOtherwise),
    passwordForm.getOrElse(SignInConfig.StandardPasswordForm), providers, rules)

  /** A fault of provider sign-in as Reins reports a fault of its configuration: the member and why, never a value. */
  def refused(fault: SignInConfigFault): IllegalArgumentException = {
    val member = (if (fault.member.startsWith("users")) "auth." else "auth.accounts.") + fault.member
    val why = fault.reason match {
      case Required => "is required"
      case Forbidden => "is not allowed here"
      case Malformed => "is malformed"
      case OutOfRange => "is out of range"
      case Duplicate => "is given twice"
      case Unreadable => "names a file that cannot be read"
      case NotAssertable => "is not something its provider asserts"
      case Unknown(known) => known.mkString("is unknown; known: ", ", ", "")
    }
    new IllegalArgumentException(s"invalid $member: $why")
  }
}

private final class Snapshot(val origin: URI, val policy: OriginPolicy, directory: Declared, val imperative: Option[ImperativeSettings])
    extends AccountSnapshot[Snapshot] {
  override val declared: DeclaredDirectory = directory.directory
  override val users: Vector[AccountUser] = directory.users
  override val configured: ConfiguredTokens = directory.tokens
  override def unchangedIn(current: Snapshot): Boolean = current eq this
}

private object Snapshot {
  val DemoLogin = "demo"
  val DemoPassword = "reins-demo-only"
  private val MaxDisplayName = 64

  private def checked[A](result: Either[ConfigRefusal, A]): IO[A] = IO.fromEither(result.left.map(ConfigRefused.apply))

  private def parseOrigin(value: String): IO[URI] = checked(CanonicalOrigin.parse(value)).flatMap { uri =>
    val authority = uri.getHost + (if (uri.getPort < 0) "" else ":" + uri.getPort)
    IO.raiseUnless(uri.getRawAuthority == authority && uri.getPort != 0)(ConfigRefused(ConfigRefusal.NonCanonicalOrigin)).as(uri)
  }

  private def load(origin: URI, directory: Declared, settings: DynamicAccounts, identities: Vector[DeclaredIdentityConfig],
      providers: SignInProviders[CheckedIO]): IO[Snapshot] = {
    val allowed = Vector(origin.toString)
    val plain = allowed.filter(_ => origin.getScheme == "http")
    val dynamic = ImperativeAccountsConfig(settings.enabled, Option.when(settings.keyFile.nonEmpty)(settings.keyFile), settings.signup.enabled,
      settings.signup.requireApproval, settings.signup.maxUsers, settings.enrollment.enabled, settings.enrollment.ttlSeconds,
      Option.when(settings.issuer.nonEmpty)(settings.issuer), settings.reservedUsernames)
    def signIn[A](result: Either[SignInConfigFault, A]): IO[A] = IO.fromEither(result.left.map(SignInBlock.refused))
    for {
      policy <- checked(OriginPolicy.load(Vector(origin.getHost), allowed, plain, cookieSecure = true))
      block <- signIn(settings.sso.traverse(SignInBlock.config))
      accounts <- IO.blocking(ImperativeConfig.settings("reins", Some(dynamic), directory.directory, KeyFilePolicy.NormalizedPath))
        .adaptError { case _: AccountFailure => new IllegalArgumentException("invalid auth.accounts settings or key file") }.flatMap(checked)
      // The loader reads the files of the providers' secrets.
      imperative <- IO.blocking(SignInSettings.load(accounts, block, identities, directory.directory, allowed, KeyFilePolicy.NormalizedPath,
        DigestReader.Bounded, providers)).flatMap(signIn)
    } yield new Snapshot(origin, policy, directory, imperative)
  }

  def memory(config: AccountsConfig, providers: SignInProviders[CheckedIO]): IO[Snapshot] = for {
    origin <- parseOrigin(config.allowedOrigin)
    _ <- IO.raiseUnless(origin.getScheme == "http" && origin.getHost == "127.0.0.1" && origin.getPort > 0)(
      new IllegalArgumentException("dummy auth.allowedOrigin must be http://127.0.0.1:PORT"))
    _ <- IO.raiseUnless(config.users.isEmpty && config.jdbcUrl.isEmpty && config.databaseUser.isEmpty && config.databasePasswordFile.isEmpty &&
      config.accounts.keyFile.isEmpty)(new IllegalArgumentException("dummy auth accepts no configured users, key or database"))
    password <- IO.blocking(Password.hash(DemoPassword.toCharArray))
    users = Vector(AccountUser(DemoLogin, "human", "Reins demo", Some(DemoLogin), Some(password), enabled = true, AccountOrigin.Declarative))
    directory = Declared(users, DeclaredDirectory(users, Set(DemoLogin)), ConfiguredTokens.perCheck(Vector.empty, DigestReader.Bounded))
    snapshot <- if (!config.accounts.enabled) load(origin, directory, config.accounts, config.identities, providers) else {
      // TotpVault has only a file loader. Keep this synthetic key only until the vault is constructed.
      val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      Resource.make(IO.blocking(Files.createTempFile("reins-demo-", ".key", privateFile)))(path => IO.blocking(Files.delete(path))).use { key =>
        IO.blocking(Files.writeString(key, Secrets.generate())) *> load(origin, directory, config.accounts.copy(keyFile = key.toString), config.identities, providers)
      }
    }
  } yield snapshot

  private def runtimeFile(value: String): Boolean =
    KeyFilePolicy.NormalizedPath.admits(value) && Try(Path.of(value).toRealPath()).toOption.exists(path =>
      KeyFilePolicy.NormalizedPath.admits(path.toString) && Files.isRegularFile(path))

  def postgres(config: AccountsConfig, providers: SignInProviders[CheckedIO]): IO[Snapshot] = for {
    origin <- parseOrigin(config.allowedOrigin)
    _ <- IO.raiseUnless(origin.getScheme == "https")(new IllegalArgumentException("production auth.allowedOrigin must use HTTPS"))
    _ <- checked(DeclaredUsers.identities(config.users))
    _ <- IO.raiseUnless(config.users.forall(user => user.displayName.nonEmpty && user.displayName.length <= MaxDisplayName &&
      !user.displayName.exists(_.isControl)))(new IllegalArgumentException("invalid auth.users.displayName"))
    files = config.users.flatMap(user => user.passwordHashFile.toVector ++ user.tokens.map(_.hashFile)) ++
      Option.when(config.accounts.enabled)(config.accounts.keyFile) :+ config.databasePasswordFile
    valid <- IO.blocking(files.forall(runtimeFile))
    _ <- IO.raiseUnless(valid)(new IllegalArgumentException("auth requires existing absolute credential paths outside the Nix store"))
    directory <- IO.blocking(DeclaredUsers.load(config.users, DeclaredIdRules.Blabber, DigestRead.Snapshot, DigestReader.Bounded))
      .adaptError { case _: AccountFailure => new IllegalArgumentException("auth.users.admin requires a human with a login") }.flatMap(checked)
    snapshot <- load(origin, directory, config.accounts, config.identities, providers)
  } yield snapshot
}
