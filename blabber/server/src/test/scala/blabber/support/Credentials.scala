package blabber.support

import blabber.auth.{Tokens, TokenConfig}
import java.nio.file.{Files, Path}
import java.security.SecureRandom
import java.util.{Base64, HexFormat}

/** Synthetic tokens and their digest files in a directory of the test's own. */
final class Credentials private (val directory: Path) {
  def token(): String = {
    val bytes = new Array[Byte](32)
    new SecureRandom().nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)
  }
  def digestHex(token: String): String = HexFormat.of().formatHex(Tokens.digest(token))
  /** Writes `content` and returns the absolute path. */
  def file(name: String, content: String): String = Files.writeString(directory.resolve(name), content).toString
  /** A token configuration `name` whose digest file holds the digest of `token` and a line feed. */
  def tokenConfig(name: String, token: String): TokenConfig = TokenConfig(name, file(name + ".sha256", digestHex(token) + "\n"))
}
object Credentials {
  def create(): Credentials = new Credentials(Files.createTempDirectory("blabber-test-credentials"))
}
