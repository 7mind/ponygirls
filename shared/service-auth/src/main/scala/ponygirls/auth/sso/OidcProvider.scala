package ponygirls.auth.sso

import cats.syntax.all.*
import io.circe.{Json, JsonObject}
import izumi.functional.bio.{Error2, F}
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.security.PublicKey
import java.time.{Clock, Duration, Instant}
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.DigestReader

/** How long an `oidc` provider keeps what it fetched, how soon it asks again for a key it does not know, and how far
  * the issuer's clock may be from this one. */
final case class OidcTiming(metadataLifetime: Duration, keysLifetime: Duration, keyRefreshPause: Duration, skew: Duration)
object OidcTiming {
  val Production: OidcTiming = OidcTiming(OidcProvider.MetadataLifetime, OidcProvider.KeysLifetime, OidcProvider.KeyRefreshPause, OidcProvider.Skew)
}

/** The kind `oidc`: an OpenID Connect issuer, by the authorization code flow with PKCE and an ID token signed with RS256. */
final class OidcKind[F[+_, +_]: Error2](transport: ProviderTransport[F], clock: Clock, timing: OidcTiming) extends IdentityProviderKind[F] {
  val kind: ProviderKindName = OidcKind.Name
  def provider(name: ProviderName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]] =
    OidcSettings.parse(settings, secrets).map { parsed =>
      new OidcProvider[F](name, ProviderFingerprint.of(kind, settings, parsed.read), parsed, secrets, transport, clock, timing)
    }
}
object OidcKind {
  val Name: ProviderKindName = ProviderKindName.parse("oidc").get
}

private[sso] enum ClientAuthentication(val text: String) {
  case Basic extends ClientAuthentication("basic")
  case Post extends ClientAuthentication("post")
  case Assertion extends ClientAuthentication("assertion")
}
/** No case class: it must not print what it holds. */
private[sso] final class ClientSecret(val value: String)
private[sso] enum ClientCredential(val method: ClientAuthentication) {
  case Basic(secret: ClientSecret) extends ClientCredential(ClientAuthentication.Basic)
  case Post(secret: ClientSecret) extends ClientCredential(ClientAuthentication.Post)
  case Assertion(file: Path, audience: String) extends ClientCredential(ClientAuthentication.Assertion)
}
private[sso] final case class OidcEndpoints(authorization: URI, token: URI, jwks: URI)
private[sso] final case class OidcClaims(subject: String, scope: Option[String], login: String, name: String, email: String)
private[sso] final case class OidcDefaults(authentication: ClientAuthentication, claims: OidcClaims, asserted: Vector[(String, String)])
private[sso] enum OidcPreset(val text: String, val defaults: OidcDefaults) {
  case Microsoft extends OidcPreset("microsoft", OidcDefaults(ClientAuthentication.Post,
    OidcClaims("oid", Some("tid"), "preferred_username", "name", "email"), Vector("tenant" -> "tid", "groups" -> "groups", "roles" -> "roles")))
  case Google extends OidcPreset("google", OidcDefaults(ClientAuthentication.Post,
    OidcClaims("sub", None, "email", "name", "email"), Vector("hostedDomain" -> "hd")))
}

/** `read`: the contents of the secret file and of the trust file as they were read, each empty when there is none. */
private[sso] final class OidcSettings(val preset: Option[OidcPreset], val issuer: String, val tenant: Option[String], val clientId: String,
  val credential: ClientCredential, val endpoints: Option[OidcEndpoints], val scopes: Vector[String], val parameters: Vector[(String, String)],
  val claims: OidcClaims, val asserted: Vector[(AttributeName, String)], val trust: Trust, val read: Vector[String])
private[sso] object OidcSettings {
  import SignInConfigReason.*
  private val Members = Vector("preset", "issuer", "tenant", "clientId", "clientAuthentication", "clientSecretFile", "clientAssertionFile",
    "clientAssertionAudience", "endpoints", "scopes", "authorizationParameters", "claims", "asserted", "caFile")
  private val Reserved = Set("client_id", "redirect_uri", "response_type", "scope", "state", "nonce", "code_challenge", "code_challenge_method")
  private val Generic = OidcDefaults(ClientAuthentication.Basic, OidcClaims("sub", None, "preferred_username", "name", "email"), Vector.empty)
  private val Uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  // RFC 6749, section 3.3.
  private val ScopeToken = "[\\x21\\x23-\\x5b\\x5d-\\x7e]+"
  private val MaximumAsserted = 16

  def parse(json: Json, files: DigestReader): Either[SignInConfigFault, OidcSettings] = for {
    settings <- SettingsObject.of(json, Members, "")
    preset <- settings.string("preset").flatMap(_.traverse(text =>
      OidcPreset.values.find(_.text == text).toRight(settings.fault("preset", Unknown(OidcPreset.values.toVector.map(_.text))))))
    defaults = preset.fold(Generic)(_.defaults)
    tenant <- preset match {
      case Some(OidcPreset.Microsoft) => settings.required("tenant").filterOrElse(_.matches(Uuid), settings.fault("tenant", Malformed)).map(Some(_))
      case _ => settings.forbidden("tenant").as(None)
    }
    issuer <- (preset, tenant) match {
      case (Some(OidcPreset.Microsoft), Some(id)) => settings.forbidden("issuer", "endpoints", "caFile").as(s"https://login.microsoftonline.com/$id/v2.0")
      case (Some(_), _) => settings.forbidden("issuer", "endpoints", "caFile").as("https://accounts.google.com")
      case (None, _) => settings.required("issuer")
        .filterOrElse(text => SettingsObject.url(text).nonEmpty && !text.endsWith("/") && text.length <= 255, settings.fault("issuer", Malformed))
    }
    clientId <- settings.plain("clientId").flatMap(_.toRight(settings.fault("clientId", Required)))
    method <- settings.string("clientAuthentication").flatMap(_.fold(Right(defaults.authentication))(text =>
      ClientAuthentication.values.find(_.text == text).toRight(settings.fault("clientAuthentication", Unknown(ClientAuthentication.values.toVector.map(_.text))))))
    _ <- Either.cond(!(preset.contains(OidcPreset.Google) && method == ClientAuthentication.Assertion), (), settings.fault("clientAuthentication", Forbidden))
    credential <- method match {
      case ClientAuthentication.Assertion => for {
        _ <- settings.forbidden("clientSecretFile")
        file <- settings.file("clientAssertionFile", files).flatMap(_.toRight(settings.fault("clientAssertionFile", Required)))
        audience <- settings.plain("clientAssertionAudience").flatMap(_.toRight(settings.fault("clientAssertionAudience", Required)))
      } yield ClientCredential.Assertion(file, audience)
      case secret => for {
        _ <- settings.forbidden("clientAssertionFile", "clientAssertionAudience")
        file <- settings.file("clientSecretFile", files).flatMap(_.toRight(settings.fault("clientSecretFile", Required)))
        read <- files.clientSecret(file).toRight(settings.fault("clientSecretFile", Unreadable))
      } yield if (secret == ClientAuthentication.Basic) ClientCredential.Basic(new ClientSecret(read)) else ClientCredential.Post(new ClientSecret(read))
    }
    endpoints <- settings.obj("endpoints", Vector("authorization", "token", "jwks")).flatMap(_.traverse { inner =>
      def endpoint(name: String) = inner.url(name).flatMap(_.toRight(inner.fault(name, Required)))
      (endpoint("authorization"), endpoint("token"), endpoint("jwks")).mapN(OidcEndpoints.apply)
    })
    scopes <- settings.strings("scopes").map(_.getOrElse(Vector("openid", "profile", "email"))).flatMap { scopes =>
      if (!scopes.forall(_.matches(ScopeToken)) || !scopes.contains("openid")) Left(settings.fault("scopes", Malformed))
      else Either.cond(scopes.distinct.size == scopes.size, scopes, settings.fault("scopes", Duplicate))
    }
    parameters <- settings.texts("authorizationParameters").map(_.getOrElse(Vector.empty)).flatMap { parameters =>
      parameters.map(_._1).find(Reserved).map(name => settings.fault("authorizationParameters." + name, Forbidden)).toLeft(parameters)
        .filterOrElse(_.forall(_._1.nonEmpty), settings.fault("authorizationParameters", Malformed))
    }
    claims <- settings.obj("claims", Vector("subject", "scope", "login", "name", "email")).flatMap(_.fold(Right(defaults.claims)) { inner =>
      for {
        // A preset states what identifies a person at its issuer: an identity's key is not a setting there.
        _ <- if (preset.nonEmpty) inner.forbidden("subject", "scope") else Right(())
        subject <- inner.plain("subject")
        scope <- inner.plain("scope")
        login <- inner.plain("login")
        name <- inner.plain("name")
        email <- inner.plain("email")
      } yield OidcClaims(subject.getOrElse(defaults.claims.subject), scope.orElse(defaults.claims.scope), login.getOrElse(defaults.claims.login),
        name.getOrElse(defaults.claims.name), email.getOrElse(defaults.claims.email))
    })
    // What the settings name is merged into what the preset asserts, by attribute: a named attribute takes the place of the preset's of
    // that name and the others stay, so that a rule on a preset's attribute keeps matching when another attribute is added. An empty
    // object names nothing, as the configuration modules render an absent member.
    asserted <- settings.texts("asserted").map(_.getOrElse(Vector.empty)).flatMap { named =>
      val merged = defaults.asserted.map((attribute, claim) => attribute -> named.toMap.getOrElse(attribute, claim)) ++
        named.filterNot((attribute, _) => defaults.asserted.exists(_._1 == attribute))
      merged.traverse((attribute, claim) => AttributeName.parse(attribute).filter(_ => SettingsObject.plain(claim)).map(_ -> claim))
        .toRight(settings.fault("asserted", Malformed)).filterOrElse(_.size <= MaximumAsserted, settings.fault("asserted", OutOfRange))
    }
    anchors <- settings.file("caFile", files).flatMap(_.traverse(file => files.trustAnchors(file).toRight(settings.fault("caFile", Unreadable))))
  } yield {
    val secret = credential match {
      case ClientCredential.Basic(secret) => secret.value
      case ClientCredential.Post(secret) => secret.value
      case _: ClientCredential.Assertion => ""
    }
    new OidcSettings(preset, issuer, tenant, clientId, credential, endpoints, scopes, parameters, claims, asserted,
      anchors.fold(Trust.System)(Trust.Anchors(_)), Vector(secret, anchors.getOrElse("")))
  }
}

object OidcProvider {
  val MetadataLifetime: Duration = Duration.ofHours(24)
  val KeysLifetime: Duration = Duration.ofHours(24)
  val KeyRefreshPause: Duration = Duration.ofSeconds(60)
  val Skew: Duration = Duration.ofSeconds(60)
  /** The oldest `iat` of an ID token, the skew apart. */
  val MaximumTokenAge: Duration = Duration.ofMinutes(10)
  private val AssertionType = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer"
  private val MaximumValues = 256
  private val MaximumValueLength = 255
}

/** One configured issuer. It holds the client's secret, the issuer's metadata and its keys, and nothing of a sign-in. */
private[sso] final class OidcProvider[F[+_, +_]: Error2](name: ProviderName, val fingerprint: ProviderFingerprint, settings: OidcSettings,
  files: DigestReader, transport: ProviderTransport[F], clock: Clock, timing: OidcTiming) extends IdentityProvider[F] {
  import OidcProvider.*
  import ProviderRefusal.{Rejected, Unavailable}

  private val metadata = new AtomicReference[Option[(OidcEndpoints, Instant)]](None)
  private val keys = new AtomicReference[Option[VerificationKeys]](None)
  private val refreshed = new AtomicReference[Option[Instant]](None)

  def descriptor: ProviderDescriptor = {
    val public = Vector(Some("issuer" -> settings.issuer), Some("clientId" -> settings.clientId),
      Some("clientAuthentication" -> settings.credential.method.text), settings.preset.map("preset" -> _.text), settings.tenant.map("tenant" -> _),
      Some("scopes" -> settings.scopes.mkString(" ")), Some("asserted" -> settings.asserted.map(_._1.value).mkString(" ")))
    val scope = settings.preset match {
      case Some(OidcPreset.Microsoft) => settings.tenant
      case Some(OidcPreset.Google) => Some(settings.issuer)
      case None => Option.when(settings.claims.scope.isEmpty)(settings.issuer)
    }
    ProviderDescriptor(OidcKind.Name, public.flatten.map(PublicSetting.apply), scope,
      Assertable.Attributes(settings.asserted.map(_._1).toSet), keys.get.map(_.fetchedAt))
  }

  private def effect[A](work: => A): F[Nothing, A] = F.fromEither(Right(work))
  private def check[A](found: Option[A], failed: ProviderCheck): F[ProviderRefusal, A] = F.fromOption(Rejected(failed))(found)
  private def get(url: URI): F[ProviderRefusal, ProviderResponse] =
    transport.exchange(ProviderRequest(ProviderMethod.Get, url, Vector("Accept" -> "application/json"), Vector.empty, settings.trust))
      .leftMap(_ => Unavailable)
  /** The body of a `200` as a JSON object; a `5xx` is the provider's failure, anything else fails `failed`. */
  private def document(response: ProviderResponse, failed: ProviderCheck): F[ProviderRefusal, JsonObject] =
    if (response.status >= 500) F.fail(Unavailable)
    else check(Option.when(response.status == 200)(response.body).flatMap(body => io.circe.parser.parse(new String(body, UTF_8)).toOption).flatMap(_.asObject), failed)

  private def endpoints: F[ProviderRefusal, OidcEndpoints] = settings.endpoints.fold(effect(clock.instant()).flatMap { now =>
    metadata.get.collect { case (kept, fetched) if now.isBefore(fetched.plus(timing.metadataLifetime)) => kept }.fold(discovered(now))(F.pure(_))
  })(F.pure(_))
  private def discovered(now: Instant): F[ProviderRefusal, OidcEndpoints] = for {
    response <- get(URI.create(settings.issuer + "/.well-known/openid-configuration"))
    found <- document(response, ProviderCheck.Discovery)
    read = for {
      _ <- found("issuer").flatMap(_.asString).filter(_ == settings.issuer)
      _ <- found("id_token_signing_alg_values_supported").filterNot(_.isNull)
        .fold(Option(()))(_.asArray.filter(_.contains(Json.fromString("RS256"))).void)
      authorization <- found("authorization_endpoint").flatMap(_.asString).flatMap(SettingsObject.url)
      token <- found("token_endpoint").flatMap(_.asString).flatMap(SettingsObject.url)
      jwks <- found("jwks_uri").flatMap(_.asString).flatMap(SettingsObject.url)
    } yield OidcEndpoints(authorization, token, jwks)
    kept <- check(read, ProviderCheck.Discovery)
    _ <- effect(metadata.set(Some(kept -> now)))
  } yield kept

  def authorization(flow: Flow, redirect: RedirectAddress): F[ProviderRefusal, URI] = endpoints.map { found =>
    val query = Vector("response_type" -> "code", "client_id" -> settings.clientId, "redirect_uri" -> redirect.value,
      "scope" -> settings.scopes.mkString(" "), "state" -> flow.state, "nonce" -> flow.nonce, "code_challenge" -> ProviderUrls.challenge(flow.verifier),
      "code_challenge_method" -> "S256") ++ settings.parameters
    URI.create(found.authorization.toString + "?" + ProviderUrls.form(query))
  }

  /** The client's part of the code exchange: headers, and members of the form. An assertion is read now, and one
    * that cannot be sent ends the sign-in before any request. */
  private def authentication: F[ProviderRefusal, (Vector[(String, String)], Vector[(String, String)])] = settings.credential match {
    case ClientCredential.Basic(secret) =>
      // RFC 6749, section 2.3.1: the id and the secret are form-encoded before they are joined.
      val pair = ProviderUrls.encoded(settings.clientId) + ":" + ProviderUrls.encoded(secret.value)
      F.pure(Vector("Authorization" -> ("Basic " + Base64.getEncoder.encodeToString(pair.getBytes(UTF_8)))) -> Vector.empty)
    case ClientCredential.Post(secret) => F.pure(Vector.empty -> Vector("client_id" -> settings.clientId, "client_secret" -> secret.value))
    case ClientCredential.Assertion(file, audience) => F.fromOption(Unavailable) {
      val now = NumericDate.seconds(clock.instant())
      files.clientAssertion(file).filter { assertion =>
        Base64Url.json(assertion.split('.')(1)).exists { claims =>
          claims("exp").flatMap(NumericDate.of).exists(_.compareTo(now) > 0) &&
            claims("aud").exists(named => named.asString.contains(audience) || named.asArray.exists(_.contains(Json.fromString(audience))))
        }
      }.map(assertion => Vector.empty -> Vector("client_id" -> settings.clientId, "client_assertion_type" -> AssertionType, "client_assertion" -> assertion))
    }
  }

  def identify(flow: Flow, redirect: RedirectAddress, code: String, issuer: Option[String]): F[ProviderRefusal, ExternalIdentity] = for {
    _ <- F.when(issuer.exists(_ != settings.issuer))(F.fail(Rejected(ProviderCheck.Issuer)))
    client <- authentication
    found <- endpoints
    form = Vector("grant_type" -> "authorization_code", "code" -> code, "redirect_uri" -> redirect.value, "code_verifier" -> flow.verifier)
    response <- transport.exchange(ProviderRequest(ProviderMethod.PostForm, found.token, ("Accept" -> "application/json") +: client._1, form ++ client._2, settings.trust))
      .leftMap(_ => Unavailable)
    answer <- document(response, ProviderCheck.Exchange)
    text <- check(answer("id_token").flatMap(_.asString), ProviderCheck.Exchange)
    token <- check(SignedToken.parse(text), ProviderCheck.TokenShape)
    _ <- check(Option.when(token.header("alg").flatMap(_.asString).contains("RS256") && !token.header.contains("crit"))(()), ProviderCheck.Algorithm)
    key <- key(token.header("kid"), found.jwks)
    _ <- check(Option.when(VerificationKeys.verifies(key, token))(()), ProviderCheck.Signature)
    now <- effect(clock.instant())
    identity <- F.fromEither(identity(token.claims, flow, now).leftMap(Rejected(_)))
  } yield identity

  /** The key a token names. A `kid` that the kept set does not hold makes one more fetch, at most one in the pause. */
  private def key(kid: Option[Json], jwks: URI): F[ProviderRefusal, PublicKey] = {
    val named = kid.map(_.asString)
    def among(set: VerificationKeys): Option[PublicKey] = if (named.contains(None)) None else set.key(named.flatten)
    def fetched(now: Instant): F[ProviderRefusal, VerificationKeys] = for {
      response <- get(jwks)
      _ <- F.when(response.status >= 500)(F.fail(Unavailable))
      set <- check(Option.when(response.status == 200)(response.body).flatMap(VerificationKeys.parse(_, now)), ProviderCheck.KeyUnknown)
      _ <- effect(keys.set(Some(set)))
    } yield set
    effect(clock.instant()).flatMap { now =>
      keys.get.filter(set => now.isBefore(set.fetchedAt.plus(timing.keysLifetime))) match {
        case None => fetched(now).flatMap(set => check(among(set), ProviderCheck.KeyUnknown))
        case Some(kept) => among(kept) match {
          case Some(key) => F.pure(key)
          case None if named.flatten.nonEmpty && pauseOver(now) => fetched(now).flatMap(set => check(among(set), ProviderCheck.KeyUnknown))
          case None => F.fail(Rejected(ProviderCheck.KeyUnknown))
        }
      }
    }
  }
  private def pauseOver(now: Instant): Boolean = {
    val last = refreshed.get
    last.forall(at => !now.isBefore(at.plus(timing.keyRefreshPause))) && refreshed.compareAndSet(last, Some(now))
  }

  /** Every check of a token whose signature holds, in the order of their names, and the identity it states. */
  private def identity(claims: JsonObject, flow: Flow, now: Instant): Either[ProviderCheck, ExternalIdentity] = {
    def text(claim: String): Option[String] = claims(claim).flatMap(_.asString)
    def holds(valid: Boolean, check: ProviderCheck): Either[ProviderCheck, Unit] = Either.cond(valid, (), check)
    val audiences = claims("aud").flatMap(named => named.asString.map(Vector(_)).orElse(named.asArray.flatMap(_.traverse(_.asString))))
    val current = NumericDate.seconds(now)
    val skew = java.math.BigDecimal.valueOf(timing.skew.toSeconds)
    val latest = current.add(skew)
    def date(claim: String): Option[java.math.BigDecimal] = claims(claim).flatMap(NumericDate.of)
    val timely = (date("exp"), date("iat")).mapN { (exp, iat) =>
      exp.compareTo(current.subtract(skew)) > 0 && iat.compareTo(latest) <= 0 &&
        iat.compareTo(current.subtract(skew).subtract(java.math.BigDecimal.valueOf(MaximumTokenAge.toSeconds))) >= 0 &&
        claims("nbf").forall(NumericDate.of(_).exists(_.compareTo(latest) <= 0))
    }.contains(true)
    for {
      _ <- holds(text("iss").contains(settings.issuer), ProviderCheck.Issuer)
      _ <- holds(audiences.exists(all => all.contains(settings.clientId) && (all.size == 1 || claims.contains("azp"))) &&
        claims("azp").forall(_.asString.contains(settings.clientId)), ProviderCheck.Audience)
      _ <- holds(timely, ProviderCheck.Expiry)
      _ <- holds(text("nonce").exists(Secrets.equal(_, flow.nonce)), ProviderCheck.Nonce)
      subject <- text(settings.claims.subject).filter(IdentityText.keyPart).toRight(ProviderCheck.Subject)
      scope <- settings.claims.scope.fold(Right(settings.issuer))(claim => text(claim).filter(IdentityText.keyPart).toRight(ProviderCheck.Subject))
      _ <- holds(settings.tenant.forall(text("tid").contains), ProviderCheck.Tenant)
      asserted <- settings.asserted.traverse((attribute, claim) => values(claims, claim).map(_.map(attribute -> _))).toRight(ProviderCheck.Profile)
    } yield ExternalIdentity(IdentityKey(name, scope, subject),
      IdentityDisplay(IdentityText.display(claims(settings.claims.login)), IdentityText.display(claims(settings.claims.name)),
        IdentityText.display(claims(settings.claims.email))), Asserted(asserted.flatten.filter(_._2.nonEmpty).toMap))
  }

  /** What the token asserts for a claim: nothing (inner none), or its values. Outer none: the answer cannot be read as
    * either, because the claim has another form or the token says that it is to be fetched elsewhere. */
  private def values(claims: JsonObject, claim: String): Option[Option[Set[String]]] = {
    val elsewhere = claims("_claim_names").exists(_.asObject.forall(_.contains(claim))) ||
      (claim == "groups" && claims("hasgroups").exists(_ != Json.False))
    if (elsewhere) None else claims(claim) match {
      case None => Some(None)
      case Some(value) => value.asString.map(Vector(_)).orElse(value.asArray.flatMap(_.traverse(_.asString)))
        .filter(all => all.size <= MaximumValues && all.forall(_.length <= MaximumValueLength)).map(all => Some(all.toSet))
    }
  }
}
