package ponygirls.auth.sso

import java.net.URI
import java.time.Duration

/** Provider sign-in as configured: present exactly while it is on. Pure data; no provider instance. `declared`: an
  * identity to the id of the declared user that configuration assigns it to. */
final case class ExternalSignIn(origin: URI, providers: Vector[ConfiguredProvider], rules: Vector[AdmissionRule],
  otherwise: RuleOutcome, sessionLifetime: Duration, passwordForm: PasswordForm, declared: Map[IdentityKey, String])

enum PasswordForm(val text: String) {
  case Shown extends PasswordForm("shown")
  case Folded extends PasswordForm("folded")
}

/** `fingerprint`: what the provider was built from. `scope`: the one issuer scope of every identity of this provider,
  * as its descriptor stated it when the provider was built; none for a provider that has no one scope. */
final case class ConfiguredProvider(name: ProviderName, kind: ProviderKindName, enabled: Boolean, label: String,
  fingerprint: ProviderFingerprint, scope: Option[String])

/** Where in the configuration, and why; rendered as fixed text without a value. */
final case class SignInConfigFault(member: String, reason: SignInConfigReason)
enum SignInConfigReason {
  case Required, Forbidden, Malformed, OutOfRange, Duplicate, Unreadable, NotAssertable
  case Unknown(known: Vector[String])
}
