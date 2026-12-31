package blabber.http

import blabber.api
import blabber.auth.AuthConfig
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Header, Method, Request, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.boundary.{ProviderConfig, RuleConfig, SignInConfig}
import scala.concurrent.duration.*

/** Provider sign-in through Blabber's own routes, written once and run on each storage composition: the account
  * plane's `start` and `callback` as `Http` mounts them, and then the routes of the chat for the account that signed
  * in. The provider is of the kind `dummy` of a mock world, which asks nobody: a callback whose `code` is a person's
  * id signs that person in. Stan's team is admitted by a rule, Gail's is for review, Lee's is named by no rule. No
  * assertion shows a cookie: replies print their status only. */
abstract class ProviderSignInContract(leg: StorageLeg) extends ChatSuite {
  override protected def bound: FiniteDuration = leg.bound
  private def check(name: String)(body: Routes => IO[Unit]): Unit =
    test(s"$name [${leg.label}]") { run(leg.backend.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).use(body)) }

  private val SessionDays = 2
  private val Room = "r-provider"
  private def text(value: String): Json = Json.fromString(value)
  private def person(id: String, team: String): Json = Json.obj("id" -> text(id), "scope" -> text("people.test"), "subject" -> text(s"subject-of-$id"),
    "login" -> text(id), "name" -> text(s"Person $id"), "asserted" -> Json.obj("team" -> Json.arr(text(team))))
  private def team(name: String, outcome: String): RuleConfig = RuleConfig(name, "people", false, Vector("team" -> Vector(name)), None, outcome)
  private val signIn = SignInConfig(None, SessionDays, "deny", "shown",
    Vector(ProviderConfig("people", "dummy", true, "People", Json.obj("people" -> Json.arr(person("stan", "staff"), person("gail", "guests"), person("lee", "leavers"))))),
    Vector(team("staff", "admit"), team("guests", "review")))
  /** The fixture's accounts with imperative accounts on and provider sign-in as [[signIn]] states it. */
  private val configured: AuthConfig = Accounts.imperative(Accounts.config(Accounts.users)).copy(sso = Some(signIn))
  private def reloaded(routes: Routes, config: AuthConfig): IO[Unit] =
    routes.reload(config).map(result => assert(result.isRight, s"a reload refused: ${result.left.toOption.map(_.getMessage)}"))

  private val FlowCookie = Routes.Cookie + "-sso"
  private def cookie(reply: Reply, name: String): Option[String] =
    reply.all("Set-Cookie").find(_.startsWith(name + "=")).map(_.takeWhile(_ != ';')).filter(_ != name + "=")
  /** What the callback of a provider sign-in of the person `id` answered: where it sent the browser, and the session
    * cookie it set. The browser arrives from the provider's site: no `Origin`, no session cookie, a query. */
  private def arrive(routes: Routes, id: String): IO[(Option[String], Option[String])] = for {
    start <- routes.account(Method.POST, "/sso/people/start", None, Some(Json.obj("returnTo" -> text("/"))))
    _ = assertEquals(start.status, 200, s"start: ${start.code}")
    location = start.json.hcursor.get[String]("location").fold(_ => fail("a start without a location"), Uri.unsafeFromString)
    flow = cookie(start, FlowCookie).getOrElse(fail("a start without the flow cookie"))
    _ = assertEquals(location.copy(query = org.http4s.Query.empty).renderString, Accounts.Origin + "/api/account/v1/sso/people/callback",
      "the provider is sent the callback of the service's one origin")
    back = location.withQueryParam("code", id)
    done <- routes.send(Request[IO](Method.GET, Uri(path = back.path, query = back.query)).putHeaders(Header.Raw(CIString("Host"), Accounts.Host),
      Header.Raw(CIString("Sec-Fetch-Site"), "cross-site"), Header.Raw(CIString("Cookie"), flow)))
    _ = assertEquals((done.status, done.bytes.length, done.header("Referrer-Policy")), (303, 0, Some("no-referrer")), s"callback: ${done.code}")
  } yield (done.header("Location"), cookie(done, Routes.Cookie))
  private def whoami(routes: Routes, cookie: String): IO[Reply] = routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None)
    .putHeaders(Header.Raw(CIString("Cookie"), cookie), Header.Raw(CIString("Origin"), Accounts.Origin)))
  private def session(routes: Routes, cookie: String): IO[Session] = whoami(routes, cookie).map { reply =>
    assertEquals(reply.status, 200, s"whoami: ${reply.code}")
    val identity = reply.as(api.Identity.codecUeba)
    Session(cookie, identity.actor, identity.tokenId)
  }
  /** The rooms of the account, asked as a tab of `session` asks: a read of the chat store, which judges its caller. */
  private def rooms(routes: Routes, session: Session): IO[Reply] = routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/rooms", None, None), session))

  check("a provider sign-in through the service's routes: the callback of a navigation from another site sets a session of the account a rule admits, and the routes of the chat answer for that account; a person for review and a person no rule names get no session") { routes =>
    for {
      _ <- reloaded(routes, configured)
      stan <- arrive(routes, "stan")
      _ = assertEquals(stan._1, Some("/#account-sso=ok&provider=people&user=stan"))
      held <- session(routes, stan._2.getOrElse(fail("an admitted sign-in set no session cookie")))
      identity <- whoami(routes, held.cookie).map(_.as(api.Identity.codecUeba))
      _ = assertEquals((identity.userId, identity.userType, identity.browser, identity.admin), ("stan", "human", true, false))
      _ <- routes.attach(Accounts.Ci, "pi:c1", "ci", room = Room).map(reply => assertEquals(reply.status, 200, s"attach: ${reply.code}"))
      // A write of the chat store, whose unit of work judges its caller again.
      joined <- routes.send(routes.asBrowser(routes.request(Method.POST, "/api/v1/join", None,
        Some(ponygirls.wire.Ueba.encode(api.JoinRequest.codecUeba, api.JoinRequest(Room, "", None)))), held))
      _ = assertEquals(joined.status, 200, s"join: ${joined.code}")
      listed <- rooms(routes, held)
      _ = assertEquals(listed.as(api.RoomsResult.codecUeba).rooms.map(entry => (entry.room.id, entry.joined)), List((Room, true)))
      gail <- arrive(routes, "gail")
      lee <- arrive(routes, "lee")
      _ = assertEquals((gail, lee), ((Some("/#account-sso=pending&provider=people&user=gail"), None), (Some("/#account-sso=refused&provider=people"), None)))
    } yield ()
  }

  check("a person for review waits in the administrator's users list, beside the person a rule admitted; the administrator's sign-in methods name the provider and its redirect address") { routes =>
    for {
      _ <- reloaded(routes, configured)
      _ <- arrive(routes, "stan")
      _ <- arrive(routes, "gail")
      root <- routes.signIn("root")
      users <- routes.account(Method.GET, "/admin/users", Some(root.cookie), None, Routes.ActorHeader -> root.actor)
      _ = assertEquals(users.status, 200, s"users: ${users.code}")
      standings = users.json.hcursor.downField("users").as[Vector[Json]].fold(_ => fail("no users"), identity)
        .flatMap(user => (user.hcursor.get[String]("id").toOption, user.hcursor.get[String]("standing").toOption).tupled).toMap
      _ = assertEquals(standings, Map("stan" -> "admitted", "gail" -> "waiting"))
      methods <- routes.account(Method.GET, "/admin/sign-in", Some(root.cookie), None, Routes.ActorHeader -> root.actor)
      _ = assertEquals(methods.json.hcursor.downField("providers").downArray.get[String]("redirect").toOption,
        Some(Accounts.Origin + "/api/account/v1/sso/people/callback"))
    } yield ()
  }

  check("the three routes of provider sign-in without the block, with it and with its provider switched off: start and callback exist only for a provider that is switched on, and the administrator's sign-in methods ask for a session in all three") { routes =>
    val start: IO[Int] = routes.account(Method.POST, "/sso/people/start", None, Some(Json.obj("returnTo" -> text("/")))).map(_.status)
    // A return from the provider's site that no start preceded: no flow cookie.
    val callback: IO[Int] = routes.send(Request[IO](Method.GET, Uri.unsafeFromString(s"/api/account/v1/sso/people/callback?code=stan&state=${ponygirls.auth.Secrets.generate()}"))
      .putHeaders(Header.Raw(CIString("Host"), Accounts.Host), Header.Raw(CIString("Sec-Fetch-Site"), "cross-site"))).map(_.status)
    val methods: IO[Int] = routes.account(Method.GET, "/admin/sign-in", None, None).map(_.status)
    val answers: IO[(Int, Int, Int)] = (start, callback, methods).tupled
    for {
      _ <- reloaded(routes, Accounts.imperative(Accounts.config(Accounts.users)))
      absent <- answers
      _ <- reloaded(routes, configured)
      present <- answers
      _ <- reloaded(routes, configured.copy(sso = Some(signIn.copy(providers = signIn.providers.map(_.copy(enabled = false))))))
      off <- answers
    } yield assertEquals((absent, present, off), ((404, 404, 401), (200, 303, 401), (404, 404, 401)))
  }

  if (leg.movesStoreClock) check("a session of a provider sign-in ends after sso.sessionDays by the store's clock: the routes of the chat refuse it from then on, while a password session of the same hour goes on") { routes =>
    for {
      _ <- reloaded(routes, configured)
      stan <- arrive(routes, "stan").flatMap(found => session(routes, found._2.getOrElse(fail("no session cookie"))))
      alice <- routes.signIn("alice")
      _ = routes.clock.advance(SessionDays.days - 1.minute)
      before <- (rooms(routes, stan), rooms(routes, alice)).tupled
      _ = routes.clock.advance(2.minutes)
      after <- (rooms(routes, stan), whoami(routes, stan.cookie), rooms(routes, alice)).tupled
    } yield {
      assertEquals((before._1.status, before._2.status), (200, 200))
      assertEquals((after._1.status, after._1.code, after._2.status, after._3.status), (401, Some("unauthorized"), 401, 200))
    }
  }
}

final class MemoryProviderSignInSuite extends ProviderSignInContract(MemoryLeg)
final class PostgresProviderSignInSuite extends ProviderSignInContract(PostgresLeg)
final class ClickHouseProviderSignInSuite extends ProviderSignInContract(blabber.support.ClickHouseLeg)
