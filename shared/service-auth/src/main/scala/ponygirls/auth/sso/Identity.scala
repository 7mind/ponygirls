package ponygirls.auth.sso

import java.nio.CharBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.HexFormat

/** A provider's name in configuration: a path segment, and part of an identity's key. */
final case class ProviderName private (value: String)
object ProviderName {
  def parse(text: String): Option[ProviderName] = Option.when(text.matches("[a-z][a-z0-9-]{0,31}"))(new ProviderName(text))
}

/** The key of an identity. `scope` and `subject` are 1 to 255 characters without control characters. */
final case class IdentityKey(provider: ProviderName, scope: String, subject: String) {
  /** The key as one text of a store: SHA-256 of "identity-v1", provider, scope, subject joined by U+0000, as UTF-8, in
    * 64 lower-case hexadecimal digits. A text with an unpaired surrogate has no UTF-8 form and no digest (the encoder's
    * `CharacterCodingException`): encoded leniently it would share the digest of the key that holds `?` in its place. */
  def digest: String = {
    val text = Vector("identity-v1", provider.value, scope, subject).mkString("\u0000")
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update(UTF_8.newEncoder().encode(CharBuffer.wrap(text)))
    HexFormat.of().formatHex(hash.digest())
  }
}
