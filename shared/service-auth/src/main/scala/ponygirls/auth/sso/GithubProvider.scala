package ponygirls.auth.sso

import cats.syntax.all.*
import io.circe.{Json, JsonObject}
import izumi.functional.bio.{Error2, F}
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.boundary.DigestReader

/** Where GitHub is: the site of the authorization page and of the code exchange, the API, and what is trusted there. */
final case class GithubEndpoints(web: URI, api: URI, trust: Trust)
object GithubEndpoints {
  val Public: GithubEndpoints = GithubEndpoints(URI.create("https://github.com"), URI.create("https://api.github.com"), Trust.System)
}

/** The kind `github`: an OAuth app of github.com. It asserts `organisation` for the configured organisations of which
  * the person is an active member, each counted by its numeric id. */
final class GithubKind[F[+_, +_]: Error2](transport: ProviderTransport[F], endpoints: GithubEndpoints) extends IdentityProviderKind[F] {
  val kind: ProviderKindName = GithubKind.Name
  def provider(name: ProviderName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]] =
    GithubSettings.parse(settings, secrets).map { parsed =>
      new GithubProvider[F](name, ProviderFingerprint.of(kind, settings, Vector(parsed.secret.value)), parsed, transport, endpoints)
    }
}
object GithubKind {
  val Name: ProviderKindName = ProviderKindName.parse("github").get
  val Scope = "github.com"
  val Organisation: AttributeName = AttributeName.parse("organisation").get
}

private[sso] final case class GithubOrganisation(login: String, id: Long)
private[sso] final class GithubSettings(val clientId: String, val secret: ClientSecret, val organisations: Vector[GithubOrganisation])
private[sso] object GithubSettings {
  import SignInConfigReason.*
  private val MaximumOrganisations = 8
  private val Login = "[A-Za-z0-9][A-Za-z0-9-]{0,38}"

  def parse(json: Json, files: DigestReader): Either[SignInConfigFault, GithubSettings] = for {
    settings <- SettingsObject.of(json, Vector("clientId", "clientSecretFile", "organisations"), "")
    clientId <- settings.plain("clientId").flatMap(_.toRight(settings.fault("clientId", Required)))
    file <- settings.file("clientSecretFile", files).flatMap(_.toRight(settings.fault("clientSecretFile", Required)))
    secret <- files.clientSecret(file).toRight(settings.fault("clientSecretFile", Unreadable))
    listed <- settings.objects("organisations", Vector("login", "id")).map(_.getOrElse(Vector.empty))
    _ <- Either.cond(listed.size <= MaximumOrganisations, (), settings.fault("organisations", OutOfRange))
    organisations <- listed.traverse { entry =>
      for {
        login <- entry.required("login").filterOrElse(_.matches(Login), entry.fault("login", Malformed))
        id <- entry.positive("id").flatMap(_.toRight(entry.fault("id", Required)))
      } yield GithubOrganisation(login, id)
    }
    // GitHub compares logins without regard to case.
    _ <- Either.cond(organisations.map(_.login.toLowerCase).distinct.size == organisations.size, (), settings.fault("organisations", Duplicate))
  } yield new GithubSettings(clientId, new ClientSecret(secret), organisations)
}

private[sso] final class GithubProvider[F[+_, +_]: Error2](name: ProviderName, val fingerprint: ProviderFingerprint, settings: GithubSettings,
  transport: ProviderTransport[F], endpoints: GithubEndpoints) extends IdentityProvider[F] {
  import ProviderRefusal.{Rejected, Unavailable}
  private val MembershipScope = "read:org"

  val descriptor: ProviderDescriptor = ProviderDescriptor(GithubKind.Name,
    Vector(PublicSetting("clientId", settings.clientId), PublicSetting("organisations", settings.organisations.map(_.login).mkString(" "))),
    Some(GithubKind.Scope), Assertable.Values(Map(GithubKind.Organisation -> settings.organisations.map(_.login).toSet)), None)

  def authorization(flow: Flow, redirect: RedirectAddress): F[ProviderRefusal, URI] = {
    val query = Vector("client_id" -> settings.clientId, "redirect_uri" -> redirect.value, "state" -> flow.state,
      "code_challenge" -> ProviderUrls.challenge(flow.verifier), "code_challenge_method" -> "S256") ++
      Option.when(settings.organisations.nonEmpty)("scope" -> MembershipScope)
    F.pure(URI.create(endpoints.web.toString + "/login/oauth/authorize?" + ProviderUrls.form(query)))
  }

  private def call(request: ProviderRequest): F[ProviderRefusal, ProviderResponse] =
    transport.exchange(request).leftMap(_ => Unavailable).flatMap(response => if (response.status >= 500) F.fail(Unavailable) else F.pure(response))
  private def json(response: ProviderResponse): Option[JsonObject] =
    Option.when(response.status == 200)(response.body).flatMap(body => io.circe.parser.parse(new String(body, UTF_8)).toOption).flatMap(_.asObject)
  private def asked(path: String, token: String): F[ProviderRefusal, ProviderResponse] = call(ProviderRequest(ProviderMethod.Get,
    URI.create(endpoints.api.toString + path), Vector("Authorization" -> ("Bearer " + token), "Accept" -> "application/vnd.github+json",
      "X-GitHub-Api-Version" -> "2022-11-28", "User-Agent" -> "ponygirls-account"), Vector.empty, endpoints.trust))

  /** Whether the person is an active member: yes, no, or an answer that is neither, which ends the sign-in. */
  private def member(organisation: GithubOrganisation, token: String): F[ProviderRefusal, Boolean] =
    asked("/user/memberships/orgs/" + organisation.login, token).flatMap { response =>
      val state = json(response).filter(_("organization").flatMap(_.asObject).flatMap(_("id")).flatMap(_.asNumber).flatMap(_.toLong).contains(organisation.id))
        .flatMap(_("state")).flatMap(_.asString)
      (response.status, state) match {
        case (200, Some("active")) => F.pure(true)
        case (200, Some("pending")) | (404, _) => F.pure(false)
        case _ => F.fail(Unavailable)
      }
    }

  def identify(flow: Flow, redirect: RedirectAddress, code: String, issuer: Option[String]): F[ProviderRefusal, ExternalIdentity] = for {
    exchanged <- call(ProviderRequest(ProviderMethod.PostForm, URI.create(endpoints.web.toString + "/login/oauth/access_token"),
      Vector("Accept" -> "application/json"), Vector("client_id" -> settings.clientId, "client_secret" -> settings.secret.value, "code" -> code,
        "redirect_uri" -> redirect.value, "code_verifier" -> flow.verifier), endpoints.trust))
    // GitHub answers a refused code with `200` and an object that has no token.
    answer <- F.fromOption(Rejected(ProviderCheck.Exchange))(json(exchanged))
    token <- F.fromOption(Rejected(ProviderCheck.Exchange))(answer("access_token").flatMap(_.asString))
    // A person can grant less than was asked, and a membership asked without the scope is no answer.
    granted = answer("scope").flatMap(_.asString).toVector.flatMap(_.split(',')).map(_.trim)
    _ <- F.when(settings.organisations.nonEmpty && !granted.contains(MembershipScope))(F.fail(Rejected(ProviderCheck.Profile)))
    profile <- asked("/user", token).flatMap(response => F.fromOption(Rejected(ProviderCheck.Profile))(json(response)))
    id <- F.fromOption(Rejected(ProviderCheck.Profile))(profile("id").flatMap(_.asNumber).flatMap(_.toLong).filter(_ > 0))
    _ <- F.fromOption(Rejected(ProviderCheck.Profile))(profile("login").flatMap(_.asString))
    memberships <- F.traverse(settings.organisations)(organisation => member(organisation, token).map(organisation.login -> _))
  } yield {
    val organisations = memberships.collect { case (login, true) => login }.toSet
    ExternalIdentity(IdentityKey(name, GithubKind.Scope, id.toString),
      IdentityDisplay(IdentityText.display(profile("login")), IdentityText.display(profile("name")), IdentityText.display(profile("email"))),
      Asserted(if (organisations.isEmpty) Map.empty else Map(GithubKind.Organisation -> organisations)))
  }
}
