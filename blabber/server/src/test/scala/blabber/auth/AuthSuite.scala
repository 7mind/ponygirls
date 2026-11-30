package blabber.auth

import blabber.domain.ConfigFault
import blabber.http.Accounts
import blabber.support.{Credentials, Fifo, TempPaths}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.nio.file.{Files, Path}
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig}

/** The accounts of the configuration (design 4.2) as `BlabberAuth.load` takes them: the shared loaders with Blabber's
  * choices (its id rule, digests read once from regular files, the strict origin policy), each refusal naming the member
  * and never a value. */
final class AuthSuite extends munit.FunSuite {
  private val temp = new TempPaths
  private lazy val credentials = Credentials.create(temp)
  override def afterAll(): Unit = try temp.release() finally super.afterAll()
  private def refused(member: String)(config: => AuthConfig): Unit = {
    val fault = intercept[ConfigFault](BlabberAuth.load(config))
    assert(fault.message.startsWith("invalid configuration: " + member), fault.message)
    Accounts.secrets.foreach(secret => assert(!fault.message.contains(secret), "a refusal shows a secret"))
  }
  private def users(change: DeclaredUserConfig => DeclaredUserConfig): Vector[DeclaredUserConfig] =
    Accounts.users.map(user => if (user.id == "alice") change(user) else user)

  test("the fixture's configuration loads: people with a login, an administrator, a service account, a disabled account") {
    val auth = BlabberAuth.load(Accounts.config(Accounts.users))
    assertEquals(auth.users.map(user => (user.id, user.userType, user.login, user.enabled)), Vector(("alice", "human", Some("alice"), true),
      ("bob", "human", Some("bob"), true), ("root", "human", Some("root"), true), ("ci", "agent", None, true), ("mallory", "agent", None, false)))
    assertEquals((auth.declared.admins, auth.imperative, auth.reinstated), (Set("root"), None, Set.empty[String]))
    assertEquals(auth.configured.authenticate(Accounts.Alice).map(t => (t.userId, t.tokenId)), Some(("alice", "alice")))
    // A disabled account's token authenticates nobody.
    assertEquals(auth.configured.authenticate(Accounts.Mallory), None)
  }

  test("a declared id follows Blabber's rule, the owner part of a handle: [a-z0-9][a-z0-9._-]{0,31}") {
    refused("auth.users (invalid id or type)")(Accounts.config(users(_.copy(id = "Alice"))))
    refused("auth.users (invalid id or type)")(Accounts.config(users(_.copy(id = "a" * 33))))
    refused("auth.users (invalid id or type)")(Accounts.config(users(_.copy(id = "al:ce"))))
    refused("auth.users (invalid id or type)")(Accounts.config(Accounts.users.map(user => if (user.id == "ci") user.copy(userType = "robot") else user)))
    BlabberAuth.load(Accounts.config(users(_.copy(id = "a" * 32))))
  }

  test("the members of a user: at least one user, unique ids and logins, login with password, a credential, a display name") {
    refused("auth.users (at least one user required)")(Accounts.config(Vector.empty))
    refused("auth.users.id")(Accounts.config(Accounts.users :+ Accounts.users.head))
    refused("auth.users.login")(Accounts.config(users(_.copy(login = Some("bob")))))
    refused("auth.users.login")(Accounts.config(users(_.copy(passwordHashFile = None))))
    refused("auth.users.login")(Accounts.config(Accounts.users.map(user => if (user.id == "ci") user.copy(login = Some("ci"), passwordHashFile = Accounts.users.head.passwordHashFile) else user)))
    refused("auth.users (a user without a token or a login)")(Accounts.config(users(_.copy(tokens = Vector.empty, login = None, passwordHashFile = None))))
    refused("auth.users.displayName")(Accounts.config(users(_.copy(displayName = ""))))
    refused("auth.users.displayName")(Accounts.config(users(_.copy(displayName = "a\u0007"))))
    refused("auth.users.displayName")(Accounts.config(users(_.copy(displayName = "a" * 65))))
    refused("auth.users.admin")(Accounts.config(Accounts.users.map(user => if (user.id == "ci") user.copy(admin = true) else user)))
  }

  test("credential files: a password hash that is no PBKDF2 hash, a digest file that is malformed, absent or not a regular file, one digest for two tokens") {
    refused("auth.users.passwordHashFile")(Accounts.config(users(_.copy(passwordHashFile = Some(credentials.file("not-a-hash", "plain text\n"))))))
    refused("auth.users.tokens.hashFile")(Accounts.config(users(_.copy(tokens = Vector(DeclaredTokenConfig("alice", credentials.file("short.sha256", "abc\n")))))))
    refused("auth.users.tokens.hashFile")(Accounts.config(users(_.copy(tokens = Vector(DeclaredTokenConfig("alice", "/nonexistent/blabber-test.sha256"))))))
    val fifo = Fifo.make(Path.of(credentials.directory.toString, "digest.fifo"))
    // A FIFO is refused without being opened. A load that opened it is released by the probe's writer and the case fails.
    val outcome = Fifo.probe(fifo)(IO(BlabberAuth.load(Accounts.config(users(_.copy(tokens = Vector(DeclaredTokenConfig("alice", fifo.toString))))))).attempt)
      .unsafeRunSync()
    assertEquals(outcome.map(_.left.toOption.collect { case fault: ConfigFault => fault.message.startsWith("invalid configuration: auth.users.tokens.hashFile") }), Right(Some(true)))
    val shared = Accounts.users.find(_.id == "bob").get.tokens.head.hashFile
    refused("auth.users.tokens.hashFile (one digest for two tokens)")(Accounts.config(users(_.copy(tokens = Vector(DeclaredTokenConfig("alice", shared))))))
    refused("auth.users.tokens.id")(Accounts.config(users(user => user.copy(tokens = user.tokens ++ user.tokens.map(_.copy(hashFile = Accounts.tokenFile("again", credentials.token())))))))
  }

  test("reinstatedIds are unique account ids; origins are canonical and an insecure origin has an allowed authority of its own") {
    refused("auth.reinstatedIds")(Accounts.config(Accounts.users, Vector("gone", "gone")))
    refused("auth.reinstatedIds")(Accounts.config(Accounts.users, Vector("Gone")))
    assertEquals(BlabberAuth.load(Accounts.config(Accounts.users, Vector("gone"))).reinstated, Set("gone"))
    refused("auth.allowedOrigins")(Accounts.config(Accounts.users).copy(allowedOrigins = Vector("https://chat.example/")))
    refused("auth.allowedOrigins")(Accounts.config(Accounts.users).copy(allowedOrigins = Vector("https://chat.example:443")))
    refused("auth.insecureHttpOrigins")(Accounts.config(Accounts.users).copy(insecureHttpOrigins = Vector("http://elsewhere.test")))
  }

  test("imperative accounts: flags only with the switch; with it a key file outside the Nix store, an issuer and an enabled declared administrator") {
    val off = Accounts.NoImperative
    refused("auth.accounts (signup and enrollment require enabled)")(Accounts.config(Accounts.users).copy(accounts = off.copy(signupEnabled = true)))
    val key = credentials.file("totp.key", ponygirls.auth.Secrets.generate() + "\n")
    val on = off.copy(enabled = true, keyFile = Some(key), issuer = Some("Blabber"))
    assert(BlabberAuth.load(Accounts.config(Accounts.users).copy(accounts = on)).imperative.nonEmpty)
    refused("auth.accounts.keyFile")(Accounts.config(Accounts.users).copy(accounts = on.copy(keyFile = None)))
    refused("auth.accounts.keyFile")(Accounts.config(Accounts.users).copy(accounts = on.copy(keyFile = Some("/etc/../nix/store/x-key"))))
    refused("auth.accounts.issuer")(Accounts.config(Accounts.users).copy(accounts = on.copy(issuer = None)))
    refused("auth.accounts (requires an enabled declared administrator)")(
      Accounts.config(Accounts.users.map(user => if (user.id == "root") user.copy(enabled = false) else user)).copy(accounts = on))
    refused("auth.accounts (invalid imperative account settings or key file)")(
      Accounts.config(Accounts.users).copy(accounts = on.copy(keyFile = Some(credentials.file("bad.key", "not a key\n")))))
    assert(Files.exists(Path.of(key)))
  }
}
