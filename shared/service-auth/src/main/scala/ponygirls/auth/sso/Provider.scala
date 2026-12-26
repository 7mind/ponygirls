package ponygirls.auth.sso

import io.circe.Json
import java.net.URI
import java.time.Instant
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.DigestReader

final case class ProviderKindName private (value: String)
object ProviderKindName {
  def parse(text: String): Option[ProviderKindName] = Option.when(text.matches("[a-z][a-z0-9-]{0,31}"))(new ProviderKindName(text))
}

final case class AttributeName private (value: String)
object AttributeName {
  def parse(text: String): Option[AttributeName] = Option.when(text.matches("[a-z][A-Za-z0-9]{0,31}"))(new AttributeName(text))
}

/** What a provider vouches for besides the identity. The library gives the attributes no meaning; rules compare them.
  * At most 16 attributes (a kind's settings name them), each with at most 256 values of at most 255 characters. An
  * answer of the provider that does not fit is no `Asserted`: the kind ends the sign-in. */
final case class Asserted(values: Map[AttributeName, Set[String]])
/** What the provider reported about the person, for display and for the first username. Never compared. */
final case class IdentityDisplay(login: Option[String], name: Option[String], email: Option[String])
final case class ExternalIdentity(key: IdentityKey, display: IdentityDisplay, asserted: Asserted)

/** A path of the service's own origin, the only place the server sends a browser after a sign-in. */
final case class ReturnPath private (value: String)
object ReturnPath {
  /** A text that starts with `/`, whose second character is neither `/` nor `\`, with no `\`, no `#` and no control
    * character, of at most 512 characters: a browser reads anything else as another origin, or may. */
  def parse(text: String): Option[ReturnPath] = {
    val ownOrigin = text.startsWith("/") && !text.startsWith("//") && !text.exists(c => c == '\\' || c == '#' || c.isControl)
    Option.when(ownOrigin && text.codePointCount(0, text.length) <= 512)(new ReturnPath(text))
  }
}

/** One sign-in attempt from its start to its callback: what the flow cookie seals. `state`, `nonce` and `verifier` are
  * its secrets, so it prints the provider's name and no more. */
final case class Flow(provider: ProviderName, state: String, nonce: String, verifier: String, returnTo: ReturnPath, expires: Instant) {
  override def toString: String = s"Flow(${provider.value},<redacted>)"
}
/** `<origin>/api/account/v1/sso/<provider>/callback`: what is registered at the provider, and sent to it twice. */
final case class RedirectAddress(value: String)

/** Which check of a provider's answer failed. For the audit line and for tests; never sent to a browser. */
enum ProviderCheck { case Discovery, Exchange, TokenShape, Algorithm, KeyUnknown, Signature, Issuer, Audience, Expiry, Nonce, Subject, Tenant, Profile }
enum ProviderRefusal {
  /** The provider, or the person at the provider, refused. */
  case Denied
  /** The provider answered, and the answer failed a check. */
  case Rejected(check: ProviderCheck)
  /** The provider was not reached, or answered outside the transport's bounds. */
  case Unavailable
}

/** What a provider can assert, for the validation of rules at start. */
enum Assertable {
  case Attributes(names: Set[AttributeName])
  case Values(values: Map[AttributeName, Set[String]])
}
final case class PublicSetting(name: String, value: String)
/** `scope`: the one issuer scope of every identity of this provider, when it has one. `keysFetchedAt`: `oidc` only. */
final case class ProviderDescriptor(kind: ProviderKindName, settings: Vector[PublicSetting], scope: Option[String],
  assertable: Assertable, keysFetchedAt: Option[Instant])

/** What a provider was built from. It is a digest of secrets among other things: never rendered, and printed redacted. */
final case class ProviderFingerprint private (value: String) {
  override def toString: String = "ProviderFingerprint(<redacted>)"
}
object ProviderFingerprint {
  /** SHA-256 of the kind, the settings as they were given and `secrets`: the contents of the secret files read at
    * load, in an order the kind fixes. */
  def of(kind: ProviderKindName, settings: Json, secrets: Vector[String]): ProviderFingerprint =
    new ProviderFingerprint(Secrets.digest(Json.arr(Json.fromString(kind.value), settings, Json.fromValues(secrets.map(Json.fromString))).noSpaces))
}

trait IdentityProvider[F[+_, +_]] {
  def fingerprint: ProviderFingerprint
  def descriptor: ProviderDescriptor
  /** Where the browser goes. May ask the provider for its metadata. */
  def authorization(flow: Flow, redirect: RedirectAddress): F[ProviderRefusal, URI]
  /** The provider's calls and every check of its answers. Keeps nothing it received. */
  def identify(flow: Flow, redirect: RedirectAddress, code: String, issuer: Option[String]): F[ProviderRefusal, ExternalIdentity]
}

/** One kind of provider: built in, or linked by a deployment. `provider` parses and validates `settings`, reads the
  * secret files they name through `secrets`, and calls nobody. */
trait IdentityProviderKind[F[+_, +_]] {
  def kind: ProviderKindName
  def provider(name: ProviderName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]]
}

/** The kinds of a process and the providers made from configuration. Long-lived: it keeps one instance for each
  * provider name and replaces it only when a newly built one has another fingerprint, so caches outlive a reload. */
trait SignInProviders[F[+_, +_]] {
  def kinds: Vector[ProviderKindName]
  def provider(name: ProviderName, kind: ProviderKindName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]]
  def held(name: ProviderName, fingerprint: ProviderFingerprint): Option[IdentityProvider[F]]
}

enum ProviderMethod { case Get, PostForm }
/** Headers and form hold the client's secret or assertion, the code and the verifier: it prints the method and the
  * host, and no more. */
final case class ProviderRequest(method: ProviderMethod, url: URI, headers: Vector[(String, String)],
  form: Vector[(String, String)], trust: Trust) {
  override def toString: String = s"ProviderRequest($method,${url.getHost},<redacted>)"
}
enum Trust {
  case System
  case Anchors(pem: String)
}
final case class ProviderResponse(status: Int, contentType: Option[String], body: Array[Byte])
enum TransportFailure { case Refused, Unreachable, TimedOut, TooLarge }
trait ProviderTransport[F[+_, +_]] {
  def exchange(request: ProviderRequest): F[TransportFailure, ProviderResponse]
}
