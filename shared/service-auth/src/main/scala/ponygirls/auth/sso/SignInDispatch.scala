package ponygirls.auth.sso

import io.circe.Json
import java.net.URI
import java.time.Duration
import ponygirls.auth.{AccountEvent, AccountProblem, AccountReply, AccountRequest, CookieEffect, ImperativeSettings, ImperativeUnit}

/** `start`, through the boundary of an account `POST`. `provider`: the path's segment as it arrived. */
final case class SignInStart(provider: String, body: Option[Json], clientAddress: String) {
  override def toString: String = s"SignInStart($provider,<redacted>)"
}
/** `callback`, through its own boundary. `code`, `state`, `error`, `issuer`: the query's `code`, `state`, `error` and
  * `iss`. `flow`: the value of the flow cookie. `previous`: the session secret presented. */
final case class SignInReturn(provider: String, code: Option[String], state: Option[String], error: Option[String], issuer: Option[String],
  flow: Option[String], previous: Option[String], clientAddress: String) {
  override def toString: String = s"SignInReturn($provider,<redacted>)"
}
/** `flow`: the value of the flow cookie to set; present exactly with a `200`. */
final case class SignInStarted(reply: AccountReply, flow: Option[String]) {
  override def toString: String = s"SignInStarted($reply,<${flow.size} flow redacted>)"
}
/** Always a redirect. `location`: a path of the origin with the outcome's fragment. `session`: `Set` exactly for the
  * outcome `ok`. The flow cookie is cleared with every answer. */
final case class SignInAnswer(location: String, session: CookieEffect, events: Vector[AccountEvent])

/** Provider sign-in between a browser and the deciding operation of the imperative core. `settings` and
  * `transactions` are passed per request, as to `ImperativeDispatch`: a service may reload them. */
trait SignInDispatch[F[+_, +_]] {
  /** `POST /sso/{provider}/start`. The caller has checked that the request's origin is the sign-in origin. */
  def start(settings: Option[ImperativeSettings], request: SignInStart): F[AccountProblem, SignInStarted]
  /** `GET /sso/{provider}/callback`. Never fails with a refusal: a failure of the store is the outcome `unavailable`. */
  def complete(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F], request: SignInReturn): F[Nothing, SignInAnswer]
  /** `GET /admin/sign-in`. */
  def methods(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F], request: AccountRequest): F[AccountProblem, AccountReply]
}
object SignInDispatch {
  /** A flow ends this long after its start; the flow cookie lives as long. */
  val FlowLifetime: Duration = Duration.ofMinutes(10)
  /** The fragment of a callback's `Location` begins with it; the outcome's word follows. */
  val Fragment = "#account-sso="

  /** A configured provider that is switched on, with the settings it is part of: what `start` and `callback` exist
    * for. None with the master switch off, without provider sign-in, for a text that is no provider's name and for a
    * provider that is absent or switched off. */
  final case class Served(settings: ImperativeSettings, signIn: ExternalSignIn, provider: ConfiguredProvider)
  def served(settings: Option[ImperativeSettings], provider: String): Option[Served] = for {
    active <- settings
    signIn <- active.sso
    name <- ProviderName.parse(provider)
    configured <- signIn.providers.find(found => found.name == name && found.enabled)
  } yield Served(active, signIn, configured)

  /** What is registered at the provider: `<origin>/api/account/v1/sso/<provider>/callback`. */
  def redirect(origin: URI, provider: ProviderName): RedirectAddress = RedirectAddress(s"$origin/api/account/v1/sso/${provider.value}/callback")

  /** The answer of a callback whose work failed outside every declared refusal, for the boundary that turns such a
    * failure into the outcome `unavailable`: no flow is known there, so it sends the browser to `/`. */
  val unavailable: SignInAnswer = SignInAnswer("/" + Fragment + "unavailable", CookieEffect.Keep, Vector.empty)
}
