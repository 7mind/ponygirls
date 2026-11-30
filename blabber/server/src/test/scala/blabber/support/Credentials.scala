package blabber.support

import java.nio.file.{Files, Path}

/** Synthetic tokens and credential files in a directory of the test's own. */
final class Credentials private (val directory: Path) {
  /** A canonical bearer secret of the shared account module: 32 random bytes, base64url without padding. */
  def token(): String = Credentials.token()
  /** The SHA-256 hex digest of a token's 43 ASCII characters, as a configured token's digest file holds it. */
  def digestHex(token: String): String = ponygirls.auth.Secrets.digest(token)
  /** Writes `content` and returns the absolute path. */
  def file(name: String, content: String): String = Files.writeString(directory.resolve(name), content).toString
}
object Credentials {
  /** A directory of `temp`'s, deleted when its owner releases it. */
  def create(temp: TempPaths): Credentials = new Credentials(temp.directory("blabber-test-credentials"))
  /** A canonical bearer secret of the shared account module: 32 random bytes, base64url without padding. */
  def token(): String = ponygirls.auth.Secrets.generate()
}
