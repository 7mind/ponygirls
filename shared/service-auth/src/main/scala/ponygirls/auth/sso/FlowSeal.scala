package ponygirls.auth.sso

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.{Cipher, Mac}
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
import scala.util.Try

/** Seals what one sign-in attempt carries from its start to its callback into the value of the flow cookie:
  * AES-256-GCM under a key derived from the accounts key, bound to the service and to the provider through the
  * associated data. The value is `v1.` and the unpadded base64url of the 12-byte nonce and the ciphertext of the
  * JSON object `{p, s, n, v, r, e}` (provider, state, nonce, verifier, return path, expiry in epoch seconds). A
  * value opens only as a whole, under the key and for the service and the provider it was sealed for; nothing says
  * why one does not open. Only the vault makes one (`TotpVault.flows`). */
final class FlowSeal private (key: SecretKeySpec, service: String) {
  import FlowSeal.*
  private val random = new SecureRandom()

  def seal(flow: Flow): String = {
    val nonce = new Array[Byte](NonceBytes)
    random.nextBytes(nonce)
    val text = Json.obj("p" -> Json.fromString(flow.provider.value), "s" -> Json.fromString(flow.state), "n" -> Json.fromString(flow.nonce),
      "v" -> Json.fromString(flow.verifier), "r" -> Json.fromString(flow.returnTo.value), "e" -> Json.fromLong(flow.expires.getEpochSecond)).noSpaces
    Version + Base64.getUrlEncoder.withoutPadding().encodeToString(nonce ++ cipher(Cipher.ENCRYPT_MODE, nonce, flow.provider).doFinal(text.getBytes(UTF_8)))
  }

  /** The flow that `value` seals for this service and `provider`, while it has not ended: one whose expiry is after
    * `now`. None for any other text. */
  def open(provider: ProviderName, value: String, now: Instant): Option[Flow] = for {
    encoded <- Option.when(value.startsWith(Version) && value.length <= MaximumLength)(value.substring(Version.length))
    bytes <- Try(Base64.getUrlDecoder.decode(encoded)).toOption.filter(_.length > NonceBytes + TagBytes)
    (nonce, sealedText) = bytes.splitAt(NonceBytes)
    text <- Try(new String(cipher(Cipher.DECRYPT_MODE, nonce, provider).doFinal(sealedText), UTF_8)).toOption
    members <- io.circe.parser.parse(text).toOption.map(_.hcursor)
    named <- members.get[String]("p").toOption.flatMap(ProviderName.parse).filter(_ == provider)
    state <- members.get[String]("s").toOption
    flowNonce <- members.get[String]("n").toOption
    verifier <- members.get[String]("v").toOption
    returnTo <- members.get[String]("r").toOption.flatMap(ReturnPath.parse)
    expires <- members.get[Long]("e").toOption.flatMap(seconds => Try(Instant.ofEpochSecond(seconds)).toOption)
    if now.isBefore(expires)
  } yield Flow(named, state, flowNonce, verifier, returnTo, expires)

  private def cipher(mode: Int, nonce: Array[Byte], provider: ProviderName): Cipher = {
    val instance = Cipher.getInstance("AES/GCM/NoPadding")
    instance.init(mode, key, new GCMParameterSpec(TagBytes * 8, nonce))
    instance.updateAAD(s"$Label\u0000$service\u0000${provider.value}".getBytes(UTF_8))
    instance
  }
}
object FlowSeal {
  /** The label of the derived key and the first part of the associated data. */
  private val Label = "ponygirls-sso-flow-v1"
  private val Version = "v1."
  private val NonceBytes = 12
  private val TagBytes = 16
  /** A cookie's name and value have at most 4096 bytes; a longer text is no value of the flow cookie. */
  private val MaximumLength = 4096

  /** The seal of a service under the key derived from its accounts key: `HMAC-SHA256(key, "ponygirls-sso-flow-v1")`,
    * so that the key of the stored authenticator secrets seals nothing a stranger can ask for. */
  private[auth] def derived(accountsKey: Array[Byte], service: String): FlowSeal = {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(accountsKey, "HmacSHA256"))
    new FlowSeal(new SecretKeySpec(mac.doFinal(Label.getBytes(UTF_8)), "AES"), service)
  }
}
