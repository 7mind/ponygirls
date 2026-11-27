package blabber.auth

import blabber.domain.{AccountType, Caller, ConfigFault, CredentialKind, Fault, Syntax}
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import ponygirls.runtime.{BoundedSecretFile, RuntimeFailure}
import java.security.MessageDigest
import java.util.Base64

final case class TokenConfig(id: String, hashFile: String)
final case class UserConfig(id: String, accountType: AccountType, displayName: String, admin: Boolean, enabled: Boolean, tokens: Vector[TokenConfig])
final case class AuthConfig(users: Vector[UserConfig])

/** The token codec of `haystack.auth.Tokens`: a token is the unpadded base64url form of 32 random bytes (43
  * characters); the server holds only the SHA-256 hex digest of those 43 ASCII characters. */
object Tokens {
  val TokenChars = 43
  val DigestChars = 64
  /** A larger file is unreadable; a file up to this size with other content is malformed. */
  val MaxDigestFileBytes = 1024
  private val encoder = Base64.getUrlEncoder.withoutPadding()
  def canonical(token: String): Boolean = token.matches("[A-Za-z0-9_-]{43}") && (try {
    val bytes = Base64.getUrlDecoder.decode(token)
    bytes.length == 32 && encoder.encodeToString(bytes) == token
  } catch { case _: IllegalArgumentException => false })
  def digest(token: String): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII))
  /** The digest file: 64 lowercase hex characters and at most one line feed. Read by the shared runtime's bounded
    * secret reader: an absolute path, managed symbolic links resolved, a regular file only (a FIFO or a device is
    * refused before it is opened), a bounded number of bytes. */
  def readDigest(path: String): Array[Byte] = {
    val raw = try BoundedSecretFile.read(Path.of(path), MaxDigestFileBytes) catch { case _: RuntimeFailure => throw ConfigFault("unreadable credential file") }
    val text = raw.stripSuffix("\n")
    if (!text.matches("[0-9a-f]{64}")) throw ConfigFault("malformed credential file")
    java.util.HexFormat.of().parseHex(text)
  }
}

/** The accounts of the configuration. A token of a disabled user is as unknown as any other. Every caller it yields
  * holds a bearer credential, so none of them is an administrator ([[Caller.administrator]]), whatever its account's
  * flag. */
final class Auth private (digests: Vector[(Array[Byte], Caller)]) {
  /** The caller of the one `Authorization: Bearer <token>` header. The digest is compared with every known one in
    * constant time, whether or not an earlier one matched. */
  def authenticate(authorization: Vector[String]): Caller = {
    val token = authorization match {
      case Vector(value) if value.regionMatches(true, 0, Auth.Scheme, 0, Auth.Scheme.length) => value.substring(Auth.Scheme.length)
      case _ => throw Fault.unauthorized
    }
    if (!Tokens.canonical(token)) throw Fault.unauthorized
    val offered = Tokens.digest(token)
    var found = Option.empty[Caller]
    digests.foreach { case (known, principal) => if (MessageDigest.isEqual(known, offered)) found = Some(principal) }
    found.getOrElse(throw Fault.unauthorized)
  }
}
object Auth {
  private val Scheme = "Bearer "
  private val TokenId = "[a-z0-9][a-z0-9._-]{0,31}"
  private val MaxDisplayNameChars = 64

  def load(config: AuthConfig): Auth = {
    def unique(values: Vector[String], what: String): Unit = if (values.distinct.size != values.size) throw ConfigFault("duplicate " + what)
    unique(config.users.map(_.id), "user id")
    config.users.foreach { user =>
      if (!user.id.matches(Syntax.UserId)) throw ConfigFault("invalid user id")
      if (user.displayName.isEmpty || !Syntax.plainText(user.displayName, MaxDisplayNameChars)) throw ConfigFault("invalid displayName")
      if (!user.tokens.forall(_.id.matches(TokenId))) throw ConfigFault("invalid token id")
      unique(user.tokens.map(_.id), "token id")
    }
    val all = config.users.flatMap(user => user.tokens.map(token => (Tokens.readDigest(token.hashFile), user, token.id)))
    unique(all.map((digest, _, _) => java.util.HexFormat.of().formatHex(digest)), "token")
    new Auth(all.collect { case (digest, user, tokenId) if user.enabled => digest -> Caller(user.id, user.accountType, user.displayName, CredentialKind.Bearer, tokenId, user.admin) })
  }
}
