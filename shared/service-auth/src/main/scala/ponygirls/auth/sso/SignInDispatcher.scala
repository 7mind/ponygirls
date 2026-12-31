package ponygirls.auth.sso

import io.circe.Json
import izumi.functional.bio.{Error2, F}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.Locale
import ponygirls.auth.{AccountAbort, AccountEvent, AccountEventKind, AccountFailure, AccountOutcome, AccountProblem, AccountRejection, AccountReply,
  AccountRequest, AttemptHold, CookieEffect, CredentialEndpoint, CredentialLimits, DerivationRequired, Derived, ImperativeAccountApi, ImperativeAccountJson,
  ImperativeSettings, ImperativeUnit, Reconciled, Secrets}

/** `SignInDispatch` over the registry of providers and the limits of the credential runtime. Long-lived.
  *
  * No unit of work of the account storage is open while a provider is asked. `start` opens none. `complete` judges the
  * flow, takes the client's window, asks the provider and checks what it answered inside the bound of provider operations
  * (`CredentialLimits.provider`), and only then runs the one unit that decides (`ImperativeAccounts.providerSignIn`),
  * which derives nothing and calls nobody. A provider is taken from the registry by the name and the fingerprint of
  * the settings the request runs under; one that a reload replaced meanwhile is not there, and the answer is
  * `unavailable`.
  *
  * What a stranger can cause at will writes no event: a window that is full, a flow that is absent or not this
  * browser's, an `error` of the provider, a code the provider does not take, a provider that is not reached. */
final class SignInDispatcher[F[+_, +_]: Error2](limits: CredentialLimits[F], providers: SignInProviders[F], clock: Clock) extends SignInDispatch[F] {
  import AccountOutcome.{Completed, Rejected}
  import ImperativeAccountApi.{NotFoundCode, UnauthorizedCode, failure, ok, rateLimited, unavailable}
  import SignInDispatch.Served
  import SignInDispatcher.*

  def start(settings: Option[ImperativeSettings], request: SignInStart): F[AccountProblem, SignInStarted] = SignInDispatch.served(settings, request.provider) match {
    case None => F.pure(SignInStarted(failure(NotFoundCode, None, Vector.empty), None))
    case Some(Served(active, signIn, configured)) => limits.request(request.clientAddress, CredentialEndpoint.SsoStart).flatMap {
      case Some(wait) => F.pure(SignInStarted(rateLimited(wait), None))
      case None => (returnPath(request.body), providers.held(configured.name, configured.fingerprint)) match {
        case (None, _) => F.pure(SignInStarted(failure(Invalid, None, Vector.empty), None))
        case (_, None) => F.pure(SignInStarted(unavailable, None))
        case (Some(returnTo), Some(provider)) =>
          val flow = Flow(configured.name, Secrets.generate(), Secrets.generate(), Secrets.generate(), returnTo, clock.instant().plus(SignInDispatch.FlowLifetime))
          val address = provider.authorization(flow, SignInDispatch.redirect(signIn.origin, configured.name)).map(Option(_)).catchAll(_ => F.pure(None))
          limits.provider(address).map(_.flatten.map(_.toString).filter(sendable(signIn, _)) match {
            case Some(location) => SignInStarted(ok(Json.obj("location" -> Json.fromString(location))), Some(active.vault.flows.seal(flow)))
            case None => SignInStarted(unavailable, None)
          })
      }
    }
  }

  def complete(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F], request: SignInReturn): F[Nothing, SignInAnswer] =
    SignInDispatch.served(settings, request.provider) match {
      // The boundary answers `404` for a route that does not exist; a caller that came here all the same is told this.
      case None => F.pure(answer(None, Unavailable, None, None))
      // The flow first, the client's window after it: a request that is not the callback of a start made here is
      // counted in no window, so a page of another site cannot spend a person's callbacks from that person's address.
      // Such a request reaches neither a provider nor the store, and a flow comes only from `start`, which is counted.
      case Some(served) => opened(served, request) match {
        case None => F.pure(answer(None, Failed, None, None))
        case Some(flow) => limits.request(request.clientAddress, CredentialEndpoint.SsoCallback).flatMap {
          case Some(_) => F.pure(answer(Some(flow), RateLimited, None, None))
          case None =>
            val name = Some(flow.provider)
            (request.error, request.code.filter(_.nonEmpty)) match {
              case (Some(AccessDenied), _) => F.pure(answer(Some(flow), Cancelled, name, None))
              case (Some(_), _) | (None, None) => F.pure(answer(Some(flow), Failed, name, None))
              case (None, Some(code)) => identified(served, transactions, request, flow, code)
            }
        }
      }
    }
  /** The flow this browser started for this provider, when the callback is its own: the cookie opens under this
    * service and provider, has not ended, and holds the `state` of the query. */
  private def opened(served: Served, request: SignInReturn): Option[Flow] = for {
    value <- request.flow
    state <- request.state
    flow <- served.settings.vault.flows.open(served.provider.name, value, clock.instant())
    if Secrets.equal(flow.state, state)
  } yield flow

  private def identified(served: Served, transactions: ImperativeUnit[F], request: SignInReturn, flow: Flow, code: String): F[Nothing, SignInAnswer] = {
    val configured = served.provider
    val name = Some(configured.name)
    providers.held(configured.name, configured.fingerprint) match {
      case None => F.pure(answer(Some(flow), Unavailable, None, None))
      // An `iss` of the query that is not the provider's issuer: nobody is asked. A stranger can send it at will.
      case Some(provider) if request.issuer.exists(issuer => provider.descriptor.settings.exists(setting => setting.name == IssuerSetting && setting.value != issuer)) =>
        F.pure(answer(Some(flow), Failed, name, None))
      case Some(provider) =>
        val asked = provider.identify(flow, SignInDispatch.redirect(served.signIn.origin, configured.name), code, request.issuer)
          .map(Right(_)).catchAll(refusal => F.pure(Left(refusal)))
        limits.provider(asked).flatMap {
          case None | Some(Left(ProviderRefusal.Unavailable)) => F.pure(answer(Some(flow), Unavailable, None, None))
          case Some(Left(ProviderRefusal.Denied)) => F.pure(answer(Some(flow), Failed, name, None))
          case Some(Left(ProviderRefusal.Rejected(check))) =>
            // The provider took the code, and what it answered failed a check: that is worth an administrator's look.
            val events = Option.unless(BeforeTheExchange(check))(AccountEvent(AccountEventKind.SsoFailed, None, None,
              Some(check.toString.toLowerCase(Locale.ROOT)), request.clientAddress, Some(configured.name.value))).toVector
            F.pure(answer(Some(flow), Failed, name, None).copy(events = events))
          case Some(Right(identity)) if identity.key.provider != configured.name => F.pure(answer(Some(flow), Failed, name, None))
          case Some(Right(identity)) => decided(transactions, request, configured, identity).map(outcome(request, flow, configured.name, _))
        }
    }
  }

  /** The deciding unit, with the window of new applications taken before it: the slot is kept only by an application
    * that no rule names. With the window full the unit runs all the same and is told so, and makes no such
    * application. The decision comes with what the unit reconciled (`ImperativeAccounts.reconciled`). None: the unit
    * failed, and nothing is known to be written. */
  private def decided(transactions: ImperativeUnit[F], request: SignInReturn, configured: ConfiguredProvider,
      identity: ExternalIdentity): F[Nothing, Option[(AccountOutcome[ProviderSignIn], Vector[Reconciled])]] = {
    def unit(hold: Option[AttemptHold]): F[Nothing, Option[(AccountOutcome[ProviderSignIn], Vector[Reconciled])]] = transactions.run(Derived.none) { core =>
      val decision = core.providerSignIn(identity, configured.fingerprint, request.previous.filter(Secrets.canonical), applications = hold.nonEmpty)
      (hold.fold(decision)(_.keepWhen(decision) {
        case Completed(ProviderSignIn.Waiting(_, true, false)) => true
        case _ => false
      }), core.reconciled)
    }.map(Option(_)).catchAll((_: AccountAbort) => F.pure(None))
    limits.signup(request.clientAddress)(hold => unit(Some(hold))).flatMap(_.fold(_ => unit(None), F.pure(_)))
  }
  /** The answer of a unit that decided, with the events of what it reconciled before the event of the sign-in. */
  private def outcome(request: SignInReturn, flow: Flow, provider: ProviderName, decision: Option[(AccountOutcome[ProviderSignIn], Vector[Reconciled])]): SignInAnswer = {
    val answered = signedIn(request, flow, provider, decision.map(_._1))
    answered.copy(events = decision.toVector.flatMap(_._2).map(AccountEvent.superseded(_, request.clientAddress)) ++ answered.events)
  }
  private def signedIn(request: SignInReturn, flow: Flow, provider: ProviderName, decision: Option[AccountOutcome[ProviderSignIn]]): SignInAnswer = {
    def event(kind: AccountEventKind, target: Option[String], word: Option[String]): Vector[AccountEvent] =
      Vector(AccountEvent(kind, None, target, word, request.clientAddress, Some(provider.value)))
    def created(made: Boolean): Option[String] = Option.when(made)(Created)
    decision match {
      case Some(Completed(ProviderSignIn.Established(signedIn, made))) =>
        SignInAnswer(location(Some(flow), Ok, Some(provider), Some(signedIn.user.id)), CookieEffect.Set(signedIn.session.secret),
          event(AccountEventKind.SsoSignedIn, Some(signedIn.user.id), created(made)))
      case Some(Completed(ProviderSignIn.Waiting(username, made, _))) =>
        answer(Some(flow), Pending, Some(provider), Some(username)).copy(events = event(AccountEventKind.SsoApplied, Some(username), created(made)))
      case Some(Completed(ProviderSignIn.Refused(refusal, account))) =>
        answer(Some(flow), Refused, Some(provider), None).copy(events = event(AccountEventKind.SsoRefused, account, Some(refusal.word)))
      case Some(Completed(ProviderSignIn.Deferred)) => answer(Some(flow), RateLimited, None, None)
      // The master switch or the provider gone in the unit, a name taken from a waiting application, a store that failed.
      case Some(Completed(ProviderSignIn.Superseded)) | Some(_: Rejected) | None => answer(Some(flow), Unavailable, None, None)
    }
  }

  def methods(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F], request: AccountRequest): F[AccountProblem, AccountReply] =
    (settings, request.session) match {
      case (None, _) => F.pure(failure(NotFoundCode, None, Vector.empty))
      case (Some(_), None) => F.pure(failure(UnauthorizedCode, None, Vector.empty))
      case (Some(_), _) if request.body.nonEmpty => F.pure(failure(Invalid, None, Vector.empty))
      // An administrator is proven as the users list proves one: by its unit, under the configuration that unit reads.
      // That unit reconciles as the list's does, and the reply carries its events, a refusal too.
      case (Some(active), Some(session)) => transactions.run(Derived.none)(core => (core.listUsers(session), core.reconciled)).map { (proven, changed) =>
        val reply = proven match {
          case Completed(_) => ok(ImperativeAccountJson.signInMethods(active, provider => providers.held(provider.name, provider.fingerprint).map(_.descriptor)))
          case Rejected(AccountRejection.RateLimited(wait), _) => rateLimited(wait)
          case Rejected(reason, _) => failure(reason.code, None, Vector.empty)
        }
        reply.copy(events = changed.map(AccountEvent.superseded(_, request.clientAddress)))
      }.catchAll {
        case AccountFailure(code) => F.pure(failure(code, None, Vector.empty))
        case _: DerivationRequired => F.pure(unavailable)
        case other: AccountProblem => F.fail(other)
      }
    }
}
object SignInDispatcher {
  private val Invalid = "invalid"
  private val AccessDenied = "access_denied"
  private val Created = "created"
  /** The public setting by which a kind that has an issuer states it (`oidc`). */
  private val IssuerSetting = "issuer"
  /** The checks a provider's answer fails before the provider has taken the code. */
  private val BeforeTheExchange: Set[ProviderCheck] = Set(ProviderCheck.Discovery, ProviderCheck.Exchange)
  /** A return path has at most 512 characters, each at most two UTF-16 units. */
  private val MaximumReturnLength = 1024

  // The words of the outcome, a vocabulary of the fragment and of nothing else.
  private val Ok = "ok"
  private val Pending = "pending"
  private val Refused = "refused"
  private val Cancelled = "cancelled"
  private val Failed = "failed"
  private val RateLimited = "rate-limited"
  private val Unavailable = "unavailable"

  private def returnPath(body: Option[Json]): Option[ReturnPath] =
    try ReturnPath.parse(ImperativeAccountJson.body(body, Set("returnTo"), Set.empty).text("returnTo", MaximumReturnLength))
    catch { case _: AccountFailure => None }
  /** Where `start` may send a browser: an `https` address, or one of the sign-in origin itself. */
  private def sendable(signIn: ExternalSignIn, location: String): Boolean =
    location.regionMatches(true, 0, "https://", 0, 8) || location.startsWith(signIn.origin.toString + "/")

  private def percent(byte: Byte): String = f"%%${byte & 0xff}%02X"
  /** A return path as the value of `Location`: every byte outside the visible ASCII characters, and each of those that
    * no address holds as it is, in percent encoding. A `%` stays: an escape the page sent is the page's. The path
    * begins with one `/`, which nothing here changes, so a browser reads the result as a path of the same origin. */
  private def path(returnTo: ReturnPath): String = returnTo.value.getBytes(UTF_8).map { byte =>
    if (byte > 0x20 && byte < 0x7f && !"\"<>\\^`{|}#".contains(byte.toChar)) byte.toChar.toString else percent(byte)
  }.mkString
  /** A member's value of the fragment: letters, digits, `-`, `.`, `_` and `~` as they are. */
  private def member(text: String): String = text.getBytes(UTF_8).map { byte =>
    val char = byte.toChar
    if (byte > 0 && (char.isLetterOrDigit || "-._~".contains(char))) char.toString else percent(byte)
  }.mkString
  /** `returnTo` of the flow, or `/` when no flow was opened, with the fragment: the outcome's word and, where the
    * outcome names them, the provider's name and the account's username. Nothing a provider reported is in it. */
  private def location(flow: Option[Flow], word: String, provider: Option[ProviderName], user: Option[String]): String =
    flow.fold("/")(started => path(started.returnTo)) + SignInDispatch.Fragment + word + provider.fold("")("&provider=" + _.value) + user.fold("")("&user=" + member(_))
  private def answer(flow: Option[Flow], word: String, provider: Option[ProviderName], user: Option[String]): SignInAnswer =
    SignInAnswer(location(flow, word, provider, user), CookieEffect.Keep, Vector.empty)
}
