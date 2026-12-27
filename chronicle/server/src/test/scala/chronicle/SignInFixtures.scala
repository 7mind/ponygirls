package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import ponygirls.auth.CookieEffect
import ponygirls.auth.boundary.{ProviderConfig,RuleConfig,SignInConfig}
import ponygirls.auth.sso.{IdentityProviders,MemoryHosts,SignInAnswer,SignInDispatch,SignInProviders,SignInReturn,SignInStart}
import ponygirls.runtime.{CatsIOInjector,CheckedIO}

/** What the cases of provider sign-in arrange: the registry of a mock world, whose `dummy` kind calls nobody, a
  * configuration with the block, and a sign-in through the dispatcher of a process's account plane. */
object SignInFixtures {
  private val client = "192.0.2.240"
  /** The scope of every person these cases configure, so that a `dummy` provider has one scope. */
  val scope = "example.org"
  /** A registry of the mock world (`IdentityProviders.module`): the kinds of production and `dummy`. No host answers. */
  def providers: Resource[IO,SignInProviders[CheckedIO]] =
    CatsIOInjector().produceGet[SignInProviders[CheckedIO]](IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) },
      Activation(World -> World.Mock)).toCats[IO]
  /** A person of a `dummy` provider; `id` is the code that signs the person in. */
  def person(id: String,subject: String,login: String): Json =
    Json.obj("id"->Json.fromString(id),"scope"->Json.fromString(scope),"subject"->Json.fromString(subject),"login"->Json.fromString(login))
  /** A `dummy` provider, switched on; following its authorization address signs its first person in. */
  def provider(name: String,people: Json*): ProviderConfig = ProviderConfig(name,"dummy",true,name,Json.obj("people"->Json.fromValues(people)))
  /** A rule for everybody of `provider`. */
  def everyone(provider: String,outcome: String): RuleConfig = RuleConfig(s"all-of-$provider",provider,true,Vector.empty,None,outcome)
  /** `config`, whose imperative accounts are on, with provider sign-in: the standard values but for what is given. */
  def withSignIn(config: Config,providers: Vector[ProviderConfig],rules: Vector[RuleConfig],sessionDays: Int = SignInConfig.StandardSessionDays): Config =
    config.copy(accounts=config.accounts.map(_.copy(sso=Some(SignInConfig(None,sessionDays,SignInConfig.StandardOtherwise,SignInConfig.StandardPasswordForm,providers,rules)))))
  /** The value of `name` in the query of an address. */
  def parameter(address: String,name: String): Option[String] = org.http4s.Uri.unsafeFromString(address).query.params.get(name)
  /** One provider sign-in of the person whose code is `code`, through the dispatcher of the account plane of `auth` as
    * the two routes call it: a start, then the callback with the flow the start sealed and the state it made. */
  def signIn(auth: Auth,provider: String,code: String): SignInAnswer = AccountPlane.resource(auth).use { plane =>
    val access=auth.accounts.getOrElse(throw DomainError("test","provider sign-in needs the imperative accounts switched on"))
    for {
      started <- plane.signIn.start(Some(access.settings),SignInStart(provider,Some(Json.obj("returnTo"->Json.fromString("/"))),client))
      location = started.reply.body.hcursor.get[String]("location").getOrElse(throw DomainError("test",s"a start was to be taken: ${started.reply.status}"))
      answer <- plane.signIn.complete(Some(access.settings),auth.imperative(access),SignInReturn(provider,Some(code),parameter(location,"state"),None,None,started.flow,None,client))
    } yield answer
  }.unsafeRunSync()
  /** The outcome's word of a callback's answer, and the account its fragment names. */
  def outcome(answer: SignInAnswer): String = fragment(answer).takeWhile(_!='&')
  def user(answer: SignInAnswer): Option[String] = fragment(answer).split('&').collectFirst { case part if part.startsWith("user=") => part.stripPrefix("user=") }
  private def fragment(answer: SignInAnswer): String = answer.location.drop(answer.location.indexOf(SignInDispatch.Fragment)+SignInDispatch.Fragment.length)
  /** The secret of the session a sign-in established. */
  def session(answer: SignInAnswer): String = answer.session match {
    case CookieEffect.Set(secret) => secret
    case CookieEffect.Keep => throw DomainError("test",s"a sign-in was to establish a session: ${outcome(answer)}")
  }
}
