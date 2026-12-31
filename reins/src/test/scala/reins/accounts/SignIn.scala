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

  /** A person whose identity is their own and who reports `login`. */
  private def person(id: String, team: String, login: String): String =
    s"""{ id = $id, scope = "people.example.org", subject = "subject-of-$id", login = $login, asserted { team = [$team] } }"""
  private def person(id: String, team: String): String = person(id, team, id)
  /** `stan` and `ruth` are admitted, `gail` is for review, and no rule names `dana`. Of the people that one case
    * alone signs in, `seth` and `saul` are admitted, as are `saul-again` and `gary-again`, other persons who report
    * the logins `saul` and `gary`; `gwen`, `greg`, `gina`, `glen` and `gary` are for review. */
  val Block: String = s"""
    otherwise = deny
    providers = [{ name = people, kind = dummy, enabled = true, label = "People", settings { people = [
      ${person("stan", "staff")}, ${person("gail", "guests")}, ${person("ruth", "staff")}, ${person("dana", "nobody")},
      ${person("seth", "staff")}, ${person("saul", "staff")}, ${person("saul-again", "staff", "saul")},
      ${person("gwen", "guests")}, ${person("greg", "guests")}, ${person("gina", "guests")}, ${person("glen", "guests")},
      ${person("gary", "guests")}, ${person("gary-again", "staff", "gary")} ] } }]
    rules = [
      { name = staff, provider = people, asserted { team = staff }, outcome = admit }
      { name = guests, provider = people, asserted { team = [guests] }, outcome = review }
    ]"""
  /** Gives the identities of `people` to the declared user `user`, as an operator writes it. */
  def declared(user: String, people: String*): String =
    s"""auth.users = [{ id = $user, userType = human, displayName = Fixture, tokens = [], enabled = true, admin = true,
    identities = [${people.map(person => s"{ provider = people, subject = subject-of-$person }").mkString(", ")}] }]"""

  /** The example of `reins/accounts.md`, with `secret` for both of its secret files. */
  def documented(secret: String): String = s"""
    sessionDays = 7
    otherwise = "deny"
    passwordForm = "shown"
    providers = [
      { name = "work", kind = "oidc", enabled = true, label = "Work account",
        settings { issuer = "https://login.example.org", clientId = "reins",
                   clientSecretFile = "$secret" } },
      { name = "github", kind = "github", enabled = true, label = "GitHub",
        settings { clientId = "0123456789abcdef0123", clientSecretFile = "$secret",
                   organisations = [{ login = "acme", id = 1234567 }] } }
    ]
    rules = [
      { name = "acme", provider = "github", asserted { organisation = ["acme"] }, outcome = "review" },
      { name = "one-contractor", provider = "work", identity { subject = "7654321" }, outcome = "admit" }
    ]"""
  /** The members and shapes that the Nix module renders and `documented` does not have: the origin, the empty objects
    * and the empty list of options left alone, a list of texts, a nested object, a provider switched off, `everyone`. */
  def rendered(origin: String, secret: String): String = s"""
    origin = "$origin"
    sessionDays = 30
    otherwise = "review"
    passwordForm = "folded"
    providers = [
      { name = "work", kind = "oidc", enabled = false, label = "Work account",
        settings { issuer = "https://login.example.org", clientId = "reins", clientAuthentication = "post", clientSecretFile = "$secret",
                   endpoints { authorization = "https://login.example.org/authorize", token = "https://login.example.org/token",
                               jwks = "https://login.example.org/keys" },
                   scopes = ["openid", "email"], authorizationParameters {}, claims {}, asserted {} } },
      { name = "github", kind = "github", enabled = true, label = "GitHub",
        settings { clientId = "0123456789abcdef0123", clientSecretFile = "$secret", organisations = [] } }
    ]
    rules = [{ name = "all-at-work", provider = "work", everyone = true, outcome = "deny" }]"""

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

  /** A store that outlives the services started on it one after the other, and `admin`, the declared administrator
    * that each of them has. */
  final class Ground(val admin: String, base: AccountsConfig,
      open: (AccountsConfig, String => IO[Unit], SignInProviders[CheckedIO]) => Resource[IO, Accounts]) {
    /** A service on the store whose configuration gives the identities of `people` to the administrator: read as an
      * operator writes them and put on `base`, since the demo's own configuration declares no user to give one to. */
    def started(people: String*): Resource[IO, Running] = running(audit =>
      registry.flatMap(open(on(base, Block).copy(identities = decode(declared(admin, people*)).identities), audit, _)))
  }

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
