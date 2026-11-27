package blabber.auth

import blabber.domain.{ConfigFault, Fault, ParticipantKind, Principal, Syntax}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.Base64

final case class TokenConfig(id: String, hashFile: String)
final case class UserConfig(id: String, kind: ParticipantKind, displayName: String, admin: Boolean, enabled: Boolean, tokens: Vector[TokenConfig])
final case class AuthConfig(users: Vector[UserConfig])

/** The token codec of `haystack.auth.Tokens`: a token is the unpadded base64url form of 32 random bytes (43
  * characters); the server holds only the SHA-256 hex digest of those 43 ASCII characters. */
object Tokens {
  val TokenChars = 43
  val DigestChars = 64
  private val encoder = Base64.getUrlEncoder.withoutPadding()
  def canonical(token: String): Boolean = token.matches("[A-Za-z0-9_-]{43}") && (try {
    val bytes = Base64.getUrlDecoder.decode(token)
    bytes.length == 32 && encoder.encodeToString(bytes) == token
  } catch { case _: IllegalArgumentException => false })
  def digest(token: String): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII))
  /** The digest file: 64 lowercase hex characters and at most one line feed. Reads at most that plus one byte. */
  def readDigest(path: String): Array[Byte] = {
    val raw = try {
      val input = Files.newInputStream(Path.of(path))
      try input.readNBytes(DigestChars + 2) finally input.close()
    } catch { case _: Exception => throw ConfigFault("unreadable credential file") }
    val body = if (raw.lastOption.contains('\n'.toByte)) raw.dropRight(1) else raw
    val text = new String(body, StandardCharsets.US_ASCII)
    if (body.length != DigestChars || !text.matches("[0-9a-f]{64}")) throw ConfigFault("malformed credential file")
    java.util.HexFormat.of().parseHex(text)
  }
}

/** The accounts of the configuration. A token of a disabled user is as unknown as any other. */
final class Auth private (digests: Vector[(Array[Byte], Principal)]) {
  /** The account of the one `Authorization: Bearer <token>` header. The digest is compared with every known one in
    * constant time, whether or not an earlier one matched. */
  def authenticate(authorization: Vector[String]): Principal = {
    val token = authorization match {
      case Vector(value) if value.regionMatches(true, 0, Auth.Scheme, 0, Auth.Scheme.length) => value.substring(Auth.Scheme.length)
      case _ => throw Fault.unauthorized
    }
    if (!Tokens.canonical(token)) throw Fault.unauthorized
    val offered = Tokens.digest(token)
    var found = Option.empty[Principal]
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
    new Auth(all.collect { case (digest, user, tokenId) if user.enabled => digest -> Principal(user.id, user.kind, user.displayName, user.admin, tokenId) })
  }
}
