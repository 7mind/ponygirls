package ponygirls.auth.sso

import io.circe.{Json, JsonObject}
import java.math.BigInteger
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.security.{KeyFactory, PublicKey, Signature}
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import scala.util.Try

private[sso] object Base64Url {
  def decode(text: String): Option[Array[Byte]] =
    if (text.matches("[A-Za-z0-9_-]*")) Try(Base64.getUrlDecoder.decode(text)).toOption else None
  def encode(bytes: Array[Byte]): String = Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)
  /** A segment of a compact token that is a JSON object. */
  def json(segment: String): Option[JsonObject] =
    decode(segment).flatMap(bytes => io.circe.parser.parse(new String(bytes, UTF_8)).toOption).flatMap(_.asObject)
}

/** A compact token of three segments as it was sent: what was signed, and the two objects, read and trusted no further. */
private[sso] final class SignedToken private (val signed: Array[Byte], val header: JsonObject, val claims: JsonObject, val signature: Array[Byte])
private[sso] object SignedToken {
  val MaximumLength = 16 * 1024
  def parse(text: String): Option[SignedToken] = text.split("\\.", -1) match {
    case Array(header, claims, signature) if text.length <= MaximumLength =>
      for {
        head <- Base64Url.json(header)
        body <- Base64Url.json(claims)
        sign <- Base64Url.decode(signature)
      } yield new SignedToken((header + "." + claims).getBytes(US_ASCII), head, body, sign)
    case _ => None
  }
}

/** A NumericDate of a token, compared and never computed with: a numeral with a huge exponent costs nothing. */
private[sso] object NumericDate {
  def of(claim: Json): Option[java.math.BigDecimal] = claim.asNumber.flatMap(_.toBigDecimal).map(_.bigDecimal)
  def seconds(instant: Instant): java.math.BigDecimal =
    java.math.BigDecimal.valueOf(instant.getEpochSecond).add(java.math.BigDecimal.valueOf(instant.getNano.toLong, 9))
}

/** The keys of an issuer that verify RS256: RSA, for signatures, of at least 2048 bits. */
private[sso] final class VerificationKeys private (byId: Map[String, PublicKey], all: Vector[PublicKey], val fetchedAt: Instant) {
  /** By `kid`; without one, the one key of a set of one. */
  def key(kid: Option[String]): Option[PublicKey] = kid match {
    case Some(id) => byId.get(id)
    case None => Option.when(all.size == 1)(all.head)
  }
}
private[sso] object VerificationKeys {
  val MaximumKeys = 32
  private val MinimumBits = 2048

  /** None for a document that is no key set, or that holds more than 32 keys. A key of another type, use or algorithm
    * is not a key of the set; a key id that two different keys carry names no key. */
  def parse(document: Array[Byte], fetchedAt: Instant): Option[VerificationKeys] =
    io.circe.parser.parse(new String(document, UTF_8)).toOption.flatMap(_.asObject).flatMap(_("keys")).flatMap(_.asArray)
      .filter(_.size <= MaximumKeys).map { entries =>
        val usable = entries.flatMap(_.asObject).flatMap(entry => rsa(entry).map(entry("kid").flatMap(_.asString) -> _)).distinct
        val named = usable.collect { case (Some(id), key) => id -> key }.groupMap(_._1)(_._2).collect { case (id, Vector(key)) => id -> key }
        new VerificationKeys(named, usable.map(_._2).distinct, fetchedAt)
      }

  private def absentOr(entry: JsonObject, member: String, value: String): Boolean = entry(member).forall(_.asString.contains(value))
  private def rsa(entry: JsonObject): Option[PublicKey] =
    if (!entry("kty").flatMap(_.asString).contains("RSA") || !absentOr(entry, "use", "sig") || !absentOr(entry, "alg", "RS256")) None
    else for {
      modulus <- entry("n").flatMap(_.asString).filter(_.nonEmpty).flatMap(Base64Url.decode).map(new BigInteger(1, _))
      exponent <- entry("e").flatMap(_.asString).filter(_.nonEmpty).flatMap(Base64Url.decode).map(new BigInteger(1, _))
      if modulus.bitLength >= MinimumBits
      key <- Try(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent))).toOption
    } yield key

  /** `SHA256withRSA` over what was signed. A signature that the key cannot even read is no signature. */
  def verifies(key: PublicKey, token: SignedToken): Boolean = Try {
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(key)
    verifier.update(token.signed)
    verifier.verify(token.signature)
  }.getOrElse(false)
}
