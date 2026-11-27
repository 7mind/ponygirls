package blabber.auth

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** The public actor value of an account (`Identity.actor`): the rule of the shared account code
  * (`ponygirls.auth.AccountJson.actor`), the SHA-256 hex digest of a fixed prefix and the account id. The account layer
  * takes it from the shared code once Blabber depends on it. */
object Actor {
  private val Prefix = "account-actor-v1:"
  def of(accountId: String): String =
    MessageDigest.getInstance("SHA-256").digest((Prefix + accountId).getBytes(StandardCharsets.UTF_8)).map(b => f"${b & 255}%02x").mkString
}
