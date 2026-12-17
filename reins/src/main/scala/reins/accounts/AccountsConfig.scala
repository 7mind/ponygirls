package reins.accounts

import cats.effect.{IO, Resource}
import java.net.URI
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import ponygirls.auth.{AccountFailure, AccountOrigin, AccountSnapshot, AccountUser, DeclaredDirectory, ImperativeSettings, Password, Secrets}
import ponygirls.auth.boundary.{CanonicalOrigin, ConfigRefusal, ConfigRefused, ConfiguredTokens, Declared, DeclaredIdRules, DeclaredUserConfig,
  DeclaredUsers, DigestRead, DigestReader, ImperativeAccountsConfig, ImperativeConfig, KeyFilePolicy, OriginPolicy}
import scala.util.Try

final case class AccountsConfig(allowedOrigin: String, users: Vector[DeclaredUserConfig], accounts: DynamicAccounts,
  jdbcUrl: String, databaseUser: String, databasePasswordFile: String) {
  override def toString: String = "AccountsConfig(<redacted>)"
}
final case class DynamicAccounts(enabled: Boolean, keyFile: String, signup: Signup, enrollment: Enrollment, issuer: String, reservedUsernames: Vector[String])
final case class Signup(enabled: Boolean, requireApproval: Boolean, maxUsers: Int)
final case class Enrollment(enabled: Boolean, ttlSeconds: Long)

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

  private def load(origin: URI, directory: Declared, settings: DynamicAccounts): IO[Snapshot] = {
    val allowed = Vector(origin.toString)
    val plain = allowed.filter(_ => origin.getScheme == "http")
    val dynamic = ImperativeAccountsConfig(settings.enabled, Option.when(settings.keyFile.nonEmpty)(settings.keyFile), settings.signup.enabled,
      settings.signup.requireApproval, settings.signup.maxUsers, settings.enrollment.enabled, settings.enrollment.ttlSeconds,
      Option.when(settings.issuer.nonEmpty)(settings.issuer), settings.reservedUsernames)
    for {
      policy <- checked(OriginPolicy.load(Vector(origin.getHost), allowed, plain, cookieSecure = true))
      imperative <- IO.blocking(ImperativeConfig.settings("reins", Some(dynamic), directory.directory, KeyFilePolicy.NormalizedPath))
        .adaptError { case _: AccountFailure => new IllegalArgumentException("invalid auth.accounts settings or key file") }.flatMap(checked)
    } yield new Snapshot(origin, policy, directory, imperative)
  }

  def memory(config: AccountsConfig): IO[Snapshot] = for {
    origin <- parseOrigin(config.allowedOrigin)
    _ <- IO.raiseUnless(origin.getScheme == "http" && origin.getHost == "127.0.0.1" && origin.getPort > 0)(
      new IllegalArgumentException("dummy auth.allowedOrigin must be http://127.0.0.1:PORT"))
    _ <- IO.raiseUnless(config.users.isEmpty && config.jdbcUrl.isEmpty && config.databaseUser.isEmpty && config.databasePasswordFile.isEmpty &&
      config.accounts.keyFile.isEmpty)(new IllegalArgumentException("dummy auth accepts no configured users, key or database"))
    password <- IO.blocking(Password.hash(DemoPassword.toCharArray))
    users = Vector(AccountUser(DemoLogin, "human", "Reins demo", Some(DemoLogin), Some(password), enabled = true, AccountOrigin.Declarative))
    directory = Declared(users, DeclaredDirectory(users, Set(DemoLogin)), ConfiguredTokens.perCheck(Vector.empty, DigestReader.Bounded))
    snapshot <- if (!config.accounts.enabled) load(origin, directory, config.accounts) else {
      // TotpVault has only a file loader. Keep this synthetic key only until the vault is constructed.
      val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      Resource.make(IO.blocking(Files.createTempFile("reins-demo-", ".key", privateFile)))(path => IO.blocking(Files.delete(path))).use { key =>
        IO.blocking(Files.writeString(key, Secrets.generate())) *> load(origin, directory, config.accounts.copy(keyFile = key.toString))
      }
    }
  } yield snapshot

  private def runtimeFile(value: String): Boolean =
    KeyFilePolicy.NormalizedPath.admits(value) && Try(Path.of(value).toRealPath()).toOption.exists(path =>
      KeyFilePolicy.NormalizedPath.admits(path.toString) && Files.isRegularFile(path))

  def postgres(config: AccountsConfig): IO[Snapshot] = for {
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
    snapshot <- load(origin, directory, config.accounts)
  } yield snapshot
}
