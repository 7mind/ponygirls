package blabber.auth

import blabber.domain.{AccountType, Caller, ConfigFault, CredentialKind, Fault, FaultCode}
import blabber.support.Credentials
import java.util.HexFormat

final class AuthSuite extends munit.FunSuite {
  private val credentials = Credentials.create()
  private val aliceToken = credentials.token()
  private val secondToken = credentials.token()
  private val disabledToken = credentials.token()
  private val rootToken = credentials.token()
  private def user(id: String, tokens: Vector[TokenConfig], enabled: Boolean = true, admin: Boolean = false, accountType: AccountType = AccountType.Agent, name: String = "A user"): UserConfig =
    UserConfig(id, accountType, name, admin, enabled, tokens)
  private lazy val auth = Auth.load(AuthConfig(Vector(
    user("alice", Vector(credentials.tokenConfig("laptop", aliceToken), credentials.tokenConfig("desktop", secondToken)), accountType = AccountType.Human, name = "Alice"),
    user("mallory", Vector(credentials.tokenConfig("old", disabledToken)), enabled = false),
    user("root", Vector(credentials.tokenConfig("cli", rootToken)), admin = true))))

  private def unauthorized(headers: String*): Unit = {
    val fault = intercept[Fault](auth.authenticate(headers.toVector))
    assertEquals((fault.code, fault.message), (FaultCode.Unauthorized, "invalid credentials"))
  }
  private def refused(message: String)(config: => AuthConfig): Unit = assertEquals(intercept[ConfigFault](Auth.load(config)).message, message)

  test("a token is the canonical unpadded base64url form of 32 bytes") {
    assert(Tokens.canonical(aliceToken))
    assert(Tokens.canonical("A" * 43))
    assert(Tokens.canonical("_" * 42 + "8"))
    // The last character carries four bits; two set low bits decode to the same bytes as another spelling.
    assert(!Tokens.canonical("A" * 42 + "B"))
    assert(!Tokens.canonical("A" * 42))
    assert(!Tokens.canonical("A" * 44))
    assert(!Tokens.canonical("A" * 42 + "="))
    assert(!Tokens.canonical("+" * 43))
    assert(!Tokens.canonical("A" * 43 + "\n"))
  }

  test("the digest is the SHA-256 of the 43 ASCII characters, as sha256sum prints it") {
    assertEquals(HexFormat.of().formatHex(Tokens.digest("A" * 43)), "0f007385b6f9d4b7eeb2748605afe1a984a0a3bfa3f014d09e2a784ce9e5cd1a")
  }

  test("a bearer token of an enabled user authenticates as that user, with the id of the token and the credential kind bearer") {
    assertEquals(auth.authenticate(Vector("Bearer " + aliceToken)), Caller("alice", AccountType.Human, "Alice", CredentialKind.Bearer, "laptop", accountAdministrator = false))
    assertEquals(auth.authenticate(Vector("bearer " + secondToken)).credentialId, "desktop")
  }

  test("a token of an administrator's account carries the account's flag and no administrator power") {
    val root = auth.authenticate(Vector("Bearer " + rootToken))
    assertEquals((root.accountId, root.credential, root.accountAdministrator, root.administrator), ("root", CredentialKind.Bearer, true, false))
    assertEquals(root.copy(credential = CredentialKind.BrowserSession).administrator, true)
  }

  test("an unknown token, a disabled user's token and every malformed credential are unauthorized alike") {
    unauthorized()
    unauthorized("Bearer " + credentials.token())
    unauthorized("Bearer " + disabledToken)
    unauthorized("Bearer " + aliceToken, "Bearer " + aliceToken)
    unauthorized("Basic " + aliceToken)
    unauthorized(aliceToken)
    unauthorized("Bearer  " + aliceToken)
    unauthorized("Bearer " + aliceToken + " ")
    unauthorized("Bearer " + aliceToken.dropRight(1))
    unauthorized("Bearer " + credentials.digestHex(aliceToken))
    unauthorized("Bearer ")
  }

  test("a digest file is 64 lowercase hex characters and at most one line feed; a refusal never shows its content") {
    val digest = credentials.digestHex(aliceToken)
    def withFile(name: String, content: String) = AuthConfig(Vector(user("alice", Vector(TokenConfig("t", credentials.file(name, content))))))
    Auth.load(withFile("bare", digest))
    Auth.load(withFile("newline", digest + "\n"))
    refused("malformed credential file")(withFile("upper", digest.toUpperCase))
    refused("malformed credential file")(withFile("short", digest.dropRight(1)))
    refused("malformed credential file")(withFile("crlf", digest + "\r\n"))
    refused("malformed credential file")(withFile("two-lines", digest + "\n\n"))
    refused("malformed credential file")(withFile("token", aliceToken + "\n"))
    refused("malformed credential file")(withFile("empty", ""))
    refused("unreadable credential file")(AuthConfig(Vector(user("alice", Vector(TokenConfig("t", credentials.directory.resolve("absent").toString))))))
  }

  test("a digest file is a regular file: a FIFO, a directory and an oversized file are refused without being read, a symbolic link to a digest is followed") {
    val digest = credentials.digestHex(aliceToken)
    def configured(path: String) = AuthConfig(Vector(user("alice", Vector(TokenConfig("t", path)))))
    val fifo = credentials.directory.resolve("fifo")
    assertEquals(new ProcessBuilder("mkfifo", fifo.toString).inheritIO().start().waitFor(), 0)
    // Opening a FIFO that nobody writes to blocks: the refusal has to come before the open. Should it not, the reader
    // is released by the writer opened below and the case fails on the missing refusal.
    val outcome = scala.concurrent.Future(scala.util.Try(Auth.load(configured(fifo.toString))))(scala.concurrent.ExecutionContext.global)
    val refusal = try scala.concurrent.Await.result(outcome, scala.concurrent.duration.Duration(10, "s")) finally new java.io.RandomAccessFile(fifo.toFile, "rw").close()
    assertEquals(refusal.failed.toOption.collect { case fault: ConfigFault => fault.message }, Some("unreadable credential file"))
    refused("unreadable credential file")(configured(credentials.directory.toString))
    refused("unreadable credential file")(configured(credentials.file("oversized", digest + "\n" + " " * Tokens.MaxDigestFileBytes)))
    refused("unreadable credential file")(configured("relative/path.sha256"))
    val target = credentials.file("linked-target", digest + "\n")
    val link = java.nio.file.Files.createSymbolicLink(credentials.directory.resolve("link.sha256"), java.nio.file.Path.of(target))
    assertEquals(Auth.load(configured(link.toString)).authenticate(Vector("Bearer " + aliceToken)).accountId, "alice")
  }

  test("user ids are owner parts of handles; ids, token ids and tokens are unique") {
    val token = credentials.tokenConfig("shared", credentials.token())
    List("Alice", "", "a/b", "-a", "a" * 33, "a b").foreach(id => refused("invalid user id")(AuthConfig(Vector(user(id, Vector.empty)))))
    Auth.load(AuthConfig(Vector(user("a" * 32, Vector.empty), user("0.a_b-c", Vector.empty))))
    refused("duplicate user id")(AuthConfig(Vector(user("alice", Vector.empty), user("alice", Vector.empty))))
    refused("duplicate token id")(AuthConfig(Vector(user("alice", Vector(token, token)))))
    refused("duplicate token")(AuthConfig(Vector(user("alice", Vector(token)), user("bob", Vector(token.copy(id = "other"))))))
    refused("duplicate token")(AuthConfig(Vector(user("alice", Vector(token)), user("bob", Vector(token), enabled = false))))
    refused("invalid token id")(AuthConfig(Vector(user("alice", Vector(token.copy(id = "Bad Id"))))))
    refused("invalid displayName")(AuthConfig(Vector(user("alice", Vector.empty, name = ""))))
    refused("invalid displayName")(AuthConfig(Vector(user("alice", Vector.empty, name = "line\nbreak"))))
  }
}
