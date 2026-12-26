package ponygirls.auth.sso

import cats.syntax.all.*
import io.circe.Json
import izumi.functional.bio.{Error2, F}
import java.net.URI
import ponygirls.auth.boundary.DigestReader

/** The kind `dummy`, of a mock world: the people of its settings, and no call to anybody. The authorization address
  * is the provider's own redirect address with the first person's id as the code, so following it signs that person
  * in; a callback with another person's id as the code signs that person in. */
final class DummyKind[F[+_, +_]: Error2] extends IdentityProviderKind[F] {
  val kind: ProviderKindName = DummyKind.Name
  def provider(name: ProviderName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]] =
    DummyKind.people(name, settings).map(people => new DummyProvider[F](ProviderFingerprint.of(kind, settings, Vector.empty), people))
}
object DummyKind {
  import SignInConfigReason.*
  val Name: ProviderKindName = ProviderKindName.parse("dummy").get

  private def people(name: ProviderName, json: Json): Either[SignInConfigFault, Vector[(String, ExternalIdentity)]] = for {
    settings <- SettingsObject.of(json, Vector("people"), "")
    listed <- settings.objects("people", Vector("id", "scope", "subject", "login", "name", "email", "asserted"))
      .flatMap(_.filter(_.nonEmpty).toRight(settings.fault("people", Required)))
    people <- listed.traverse { person =>
      def keyPart(member: String) = person.required(member).filterOrElse(IdentityText.keyPart, person.fault(member, Malformed))
      for {
        id <- person.plain("id").flatMap(_.toRight(person.fault("id", Required)))
        scope <- keyPart("scope")
        subject <- keyPart("subject")
        login <- person.string("login")
        fullName <- person.string("name")
        email <- person.string("email")
        asserted <- person.json("asserted").flatMap(_.asObject).fold(Either.cond(!person.has("asserted"), Vector.empty, person.fault("asserted", Malformed))) {
          _.toVector.traverse((attribute, values) => AttributeName.parse(attribute)
            .product(values.asString.map(Vector(_)).orElse(values.asArray.flatMap(_.traverse(_.asString)))).map((parsed, all) => parsed -> all.toSet))
            .toRight(person.fault("asserted", Malformed))
        }
      } yield id -> ExternalIdentity(IdentityKey(name, scope, subject), IdentityDisplay(login, fullName, email), Asserted(asserted.toMap))
    }
    _ <- Either.cond(people.map(_._1).distinct.size == people.size, (), settings.fault("people", Duplicate))
  } yield people
}

private[sso] final class DummyProvider[F[+_, +_]: Error2](val fingerprint: ProviderFingerprint, people: Vector[(String, ExternalIdentity)]) extends IdentityProvider[F] {
  val descriptor: ProviderDescriptor = {
    val identities = people.map(_._2)
    val asserted = identities.flatMap(_.asserted.values.toVector).groupMapReduce(_._1)(_._2)(_ ++ _)
    ProviderDescriptor(DummyKind.Name, Vector(PublicSetting("people", people.map(_._1).mkString(" "))),
      Some(identities.map(_.key.scope).distinct).collect { case Vector(scope) => scope }, Assertable.Values(asserted), None)
  }
  def authorization(flow: Flow, redirect: RedirectAddress): F[ProviderRefusal, URI] =
    F.pure(URI.create(redirect.value + "?" + ProviderUrls.form(Vector("code" -> people.head._1, "state" -> flow.state))))
  def identify(flow: Flow, redirect: RedirectAddress, code: String, issuer: Option[String]): F[ProviderRefusal, ExternalIdentity] =
    F.fromOption(ProviderRefusal.Rejected(ProviderCheck.Profile))(people.collectFirst { case (id, identity) if id == code => identity })
}
