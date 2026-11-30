package ponygirls.auth

import java.nio.charset.StandardCharsets.UTF_8
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64

/** Test-only hasher: one salted SHA-256 in the `Password` text format, so the stored value passes the
  * directory's hash-shape validation without the PBKDF2 cost. Never a production hasher, which is why it stays in the
  * test sources: it depends on nothing else in them, so a service's suites reach it alone (sbt `test->test`).
  */
object FastPasswordHasher extends PasswordHasher {
  private val SaltBytes = 16
  private val random = new SecureRandom()
  private def derive(chars: Array[Char], salt: Array[Byte]): Array[Byte] = {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(salt)
    digest.digest(new String(chars).getBytes(UTF_8))
  }
  private def encode(bytes: Array[Byte]): String = Base64.getEncoder.encodeToString(bytes)
  def hash(chars: Array[Char]): String = {
    val salt = new Array[Byte](SaltBytes)
    random.nextBytes(salt)
    s"pbkdf2-sha256$$${Password.iterations}$$${encode(salt)}$$${encode(derive(chars, salt))}"
  }
  def verify(chars: Array[Char], encoded: String): Boolean = encoded.split("\\$", -1) match {
    case Array(_, _, salt, key) => MessageDigest.isEqual(derive(chars, Base64.getDecoder.decode(salt)), Base64.getDecoder.decode(key))
    case _ => false
  }
}
