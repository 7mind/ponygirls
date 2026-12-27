package reins.accounts

import cats.effect.{IO, Resource}
import com.typesafe.config.ConfigFactory
import distage.{Activation, DIKey, ModuleDef, PlannerInput}
import distage.StandardAxis.World
import io.circe.Json
import izumi.distage.config.codec.DIConfigReader
import org.http4s.{Method, Request, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.AccountJson
import ponygirls.auth.sso.{IdentityProviders, MemoryHosts, SignInProviders}
import ponygirls.runtime.{CatsIOInjector, CheckedIO}

/** Provider sign-in for the account suites: a block in HOCON as an operator writes it, read by the service's own
  * reader, and the registry of a mock world, which has the `dummy` kind. */
private object SignIn {
  import Fixtures.*

  private def person(id: String, team: String): String =
    s"""{ id = $id, scope = "people.example.org", subject = "subject-of-$id", login = $id, asserted { team = [$team] } }"""
  /** `stan` and `ruth` are admitted, `gail` is for review, and no rule names `dana`. */
  val Block: String = s"""
    otherwise = deny
    providers = [{ name = people, kind = dummy, enabled = true, label = "People", settings { people = [
      ${person("stan", "staff")}, ${person("gail", "guests")}, ${person("ruth", "staff")}, ${person("dana", "nobody")} ] } }]
    rules = [
      { name = staff, provider = people, asserted { team = staff }, outcome = admit }
      { name = guests, provider = people, asserted { team = [guests] }, outcome = review }
    ]"""
  /** Gives `dana` to the administrator that `OwnedPostgres` declares. */
  val DeclaredIdentity: String = """auth.users = [{ id = fixture-admin, userType = human, displayName = Fixture, tokens = [], enabled = true, admin = true,
    identities = [{ provider = people, subject = subject-of-dana }] }]"""

  def decode(hocon: String): AccountsConfig = summon[DIConfigReader[AccountsConfig]]
    .decodeConfig(ConfigFactory.parseString(hocon).withFallback(ConfigFactory.parseResources("common-reference.conf")).resolve().getConfig("auth")).get
  /** `base` with provider sign-in as `block` states it. */
  def on(base: AccountsConfig, block: String): AccountsConfig =
    base.copy(accounts = base.accounts.copy(sso = decode(s"auth.accounts.sso { $block }").accounts.sso))

  val registry: Resource[IO, SignInProviders[CheckedIO]] = {
    val graph = IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) }
    CatsIOInjector().produce(PlannerInput(graph, Activation(World -> World.Mock), DIKey[SignInProviders[CheckedIO]])).toCats[IO]
      .map(_.get[SignInProviders[CheckedIO]])
  }

  final class Scene(val running: Running)

  /** What a callback answered: the outcome's word and the session cookie, if one was set. */
  final class Outcome(val word: String, val cookie: Option[(String, String)])

  /** A browser that the provider `people` sends back as the person it is told. */
  final class Visit(c: Client) {
    private val crossSite = header("Sec-Fetch-Site", "cross-site")

    /** `start` from the page, and then the request of the provider's return for `person`: a navigation that another
      * site started, with the flow cookie and no other. */
    def returning(person: String): IO[Request[IO]] =
      c.reply(c.post("/sso/people/start", Json.obj("returnTo" -> Json.fromString("/"))), Status.Ok).flatMap { response =>
        response.as[String].map { raw =>
          val location = Uri.unsafeFromString(AccountJson.parse(raw).hcursor.get[String]("location").toOption.get)
          val flow = response.cookies.find(_.name.endsWith("-sso")).get
          c.request(Method.GET, location.copy(scheme = None, authority = None).withQueryParam("code", person).renderString,
            crossSite, header("Cookie", s"${flow.name}=${flow.content}"))
        }
      }
    def outcome(response: Response[IO]): Outcome = {
      val location = response.headers.headers.filter(_.name == CIString("Location")).map(_.value)
      assert(location.size == 1 && location.head.startsWith("/#account-sso="), s"no outcome: $location")
      new Outcome(location.head.stripPrefix("/#account-sso=").takeWhile(_ != '&'),
        response.cookies.find(cookie => !cookie.name.endsWith("-sso")).map(cookie => cookie.name -> cookie.content))
    }
    def arrive(person: String): IO[Outcome] = returning(person).flatMap(c.reply(_, Status.SeeOther)).map(outcome)
    /** The session of a completed sign-in, with its owner as the account read states it. */
    def session(outcome: Outcome): IO[Session] = {
      assert(outcome.word == "ok" && outcome.cookie.nonEmpty, s"${outcome.word}, session cookie: ${outcome.cookie.nonEmpty}")
      val (name, secret) = outcome.cookie.get
      c.json(c.get("", header("Cookie", s"$name=$secret")), Status.Ok).map(profile =>
        new Session(name, secret, profile.hcursor.downField("user").get[String]("actor").toOption.get))
    }
  }
}
