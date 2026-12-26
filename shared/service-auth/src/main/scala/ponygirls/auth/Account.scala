package ponygirls.auth

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import ponygirls.auth.boundary.DigestReader

final case class AccountFailure(code: String) extends RuntimeException(code)

/** Declarative users come from service configuration and are reconciled; imperative users are
  * created at runtime, have no fingerprint row and are never reconciled.
  */
enum AccountOrigin { case Declarative, Imperative }

final case class AccountUser(id: String, userType: String, displayName: String,
  login: Option[String], passwordHash: Option[String], enabled: Boolean, origin: AccountOrigin) {
  override def toString: String = s"AccountUser($id,$userType,<credentials redacted>,$enabled,$origin)"
}
final case class AccountCredential(userId: String, userType: String, tokenId: String, digest: String, browser: Boolean)
final case class AccountToken(id: String, name: String, source: String, createdAt: Option[String], revoked: Boolean, scopes: Vector[String])
/** A bearer's credential with what its token's row says of the right it acts by: the scopes the token was given, in
  * their order, and whether configuration manages it. The library compares no scope and derives no right from one. */
final case class AccountGrant(credential: AccountCredential, scopes: Vector[String], managed: Boolean)
/** A token that configuration manages, as an installation is given it: the id and the owner the configuration names,
  * the SHA-256 digest of its secret (`Secrets.digest`; the secret itself never reaches the store), its name as the
  * configuration gives it and its scopes. */
final case class ManagedToken(id: String, owner: String, digest: String, name: String, scopes: Vector[String]) {
  override def toString: String = s"ManagedToken($id,$owner,<digest redacted>)"
}
final case class AccountIssued(token: AccountToken, secret: String) {
  override def toString: String = s"AccountIssued(${token.id},<redacted>)"
}
final case class AccountSession(credential: AccountCredential, secret: String) {
  override def toString: String = s"AccountSession(${credential.tokenId},<redacted>)"
}

final case class AccountLogin(session: AccountSession, replaced: Option[AccountCredential]) {
  override def toString: String = s"AccountLogin(${session.credential.tokenId},<credentials redacted>)"
}

object PersistentCookie {
  // Chromium caps persistent cookies at 400 days. Refreshing the cookie is a
  // browser-retention policy, never a server-side session-expiration policy.
  val maxAgeSeconds: Long = 400L * 24 * 60 * 60
}

object Secrets {
  private val encoder = Base64.getUrlEncoder.withoutPadding()
  /** Generate a secret without a leading dash, which a command-line parser could mistake for an option. */
  def generate(): String = generate(new SecureRandom())
  private[auth] def generate(random: SecureRandom): String = {
    val bytes = new Array[Byte](32)
    @scala.annotation.tailrec
    def draw(): String = {
      random.nextBytes(bytes)
      val secret = encoder.encodeToString(bytes)
      if (secret.startsWith("-")) draw() else secret
    }
    draw()
  }
  def canonical(value: String): Boolean = value.matches("[A-Za-z0-9_-]{43}") && scala.util.Try {
    val bytes = Base64.getUrlDecoder.decode(value)
    bytes.length == 32 && encoder.encodeToString(bytes) == value
  }.getOrElse(false)
  def digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  def equal(first: String, second: String): Boolean = MessageDigest.isEqual(first.getBytes(UTF_8), second.getBytes(UTF_8))
}

object Password {
  val iterations = 600000
  private val maximumIterations = 2000000
  private val saltBytes = 16
  private val derivedBytes = 32
  private final case class Encoded(rounds: Int, salt: Array[Byte], hash: Array[Byte])
  private def decode(value: String): Option[Encoded] = scala.util.Try {
    val fields = value.split("\\$", -1)
    if (fields.length != 4 || fields(0) != "pbkdf2-sha256") None
    else {
      val rounds = fields(1).toInt
      val salt = Base64.getDecoder.decode(fields(2))
      val hash = Base64.getDecoder.decode(fields(3))
      if (rounds < iterations || rounds > maximumIterations || fields(1) != rounds.toString || salt.length != saltBytes || hash.length != derivedBytes ||
          Base64.getEncoder.encodeToString(salt) != fields(2) || Base64.getEncoder.encodeToString(hash) != fields(3)) None
      else Some(Encoded(rounds, salt, hash))
    }
  }.toOption.flatten
  private def derive(chars: Array[Char], salt: Array[Byte], rounds: Int): Array[Byte] = {
    val spec = new PBEKeySpec(chars, salt, rounds, derivedBytes * 8)
    try SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded
    finally spec.clearPassword()
  }
  def hash(chars: Array[Char]): String = {
    val salt = new Array[Byte](saltBytes)
    new SecureRandom().nextBytes(salt)
    val encodedSalt = Base64.getEncoder.encodeToString(salt)
    val encodedHash = Base64.getEncoder.encodeToString(derive(chars, salt, iterations))
    s"pbkdf2-sha256$$$iterations$$$encodedSalt$$$encodedHash"
  }
  def verify(chars: Array[Char], encoded: String): Boolean = decode(encoded).exists { parsed =>
    MessageDigest.isEqual(derive(chars, parsed.salt, parsed.rounds), parsed.hash)
  }
  /** A hash in the stored format that no known password matches: random salt, and random bytes in the place of the
    * derived key. Nothing is derived. `validHash` holds of it. */
  def unmatchable(): String = {
    val (salt, key) = (new Array[Byte](saltBytes), new Array[Byte](derivedBytes))
    val random = new SecureRandom()
    random.nextBytes(salt)
    random.nextBytes(key)
    s"pbkdf2-sha256$$$iterations$$${Base64.getEncoder.encodeToString(salt)}$$${Base64.getEncoder.encodeToString(key)}"
  }
  private val MaxHashLength = 256
  private[auth] val HashFileMaxBytes = MaxHashLength + 1
  def validHash(value: String): Boolean = value.length <= MaxHashLength && decode(value).nonEmpty
  def readHash(path: Path): String = DigestReader.Bounded.passwordHash(path).fold(throw _, identity)
  private[auth] val dummyHash = "pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA==$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
}
