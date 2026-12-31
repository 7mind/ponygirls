package haystack.auth

import cats.effect.IO
import haystack.http.{ApiClient, ServerUnderTest}
import ponygirls.auth.http4s.AccountFrames
import ponygirls.wire.Ueba
import haystack.storage.{ClickHouseStorageAdapter, ContractSuite, MemoryStorageAdapter, PostgresStorageAdapter, StorageAdapter}
import io.circe.Json
import java.nio.file.Path
import java.time.Clock
import org.http4s.{Header, Method, Request, Response, Status, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountJson, Password, PasswordHasher, Secrets}
import ponygirls.auth.boundary.{DigestReader, ProviderConfig, RuleConfig, SignInConfig}
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO

/** Provider sign-in through Haystack's own routes, over each storage: the configuration loaded as a command loads it,
  * the account runtime built with the registry as `Main` builds it, and the shared plane behind Haystack's settings
  * of it. The providers are of the kind `dummy` of a mock world, whose start answers the service's own callback and
  * whose callback signs in the person the code names. What the flow decides is the shared contract's
  * (`AccountPlaneLegContract`); here is what is Haystack's: that the routes are reached, that a session a provider
  * sign-in made is a caller of Haystack's API, and that the users list shows who waits. */
abstract class ProviderSignInHttpContract(adapter: StorageAdapter) extends ContractSuite {
  import AuthFixtures.*
  import ProviderSignInFixtures.{people, person, registry}
  private def check(name: String)(body: => Any)(implicit location: munit.Location): Unit = test(name + " [" + adapter.label + "]")(body)
  private val Root = "/api/account/v1"
  private lazy val adminHash = Password.hash(AlicePassword.toCharArray)

  /** Alice is the declared administrator; staff are admitted, guests wait for review, anybody else is denied. */
  private def signInConfig(dir: Path): AuthConfig = {
    val base = config(dir)
    val alice = base.users.head.copy(login = Some("alice"), passwordHashFile = Some(write(dir, "alice.password", adminHash)), admin = true)
    val signIn = SignInConfig(Some(Secure), 7, "deny", "shown",
      Vector(ProviderConfig("people", "dummy", true, "People", people(person("stan", "staff"), person("gail", "guests"), person("nora", "nobody")))),
      Vector(RuleConfig("staff", "people", false, Vector("team" -> Vector("staff")), None, "admit"), RuleConfig("guests", "people", false, Vector("team" -> Vector("guests")), None, "review")))
    base.copy(users = base.users.updated(0, alice), accounts = Some(AccountsConfig(true, Some(write(dir, "accounts.key", Secrets.generate())),
      SignupConfig(false, true, 100), EnrollmentConfig(false, 86400), Some("Haystack test"), Vector.empty, Some(signIn))))
  }
  private final class Browser(server: ServerUnderTest, ws: WebSocketBuilder2[IO]) {
    private def send(request: Request[IO], headers: (String, String)*): IO[(Response[IO], String)] =
      server.http.routes(ws).orNotFound(headers.foldLeft(request)((r, header) => r.putHeaders(Header.Raw(CIString(header._1), header._2))))
        .flatMap(response => AccountFrames.result(request, response).map(value => response -> value.noSpaces))
    /** A request of the page on the sign-in origin. */
    def page(method: Method, path: String, body: Option[String], more: (String, String)*): IO[(Response[IO], String)] = {
      val headers = Vector("Host" -> "ts.test:8445", "Origin" -> Secure) ++ body.map(_ => "Content-Type" -> Ueba.MediaType) ++ more
      send(AccountFrames.request(method, path, body, headers*))
    }
    def start(returnTo: String): IO[(Response[IO], String)] = page(Method.POST, s"$Root/sso/people/start", Some(Json.obj("returnTo" -> Json.fromString(returnTo)).noSpaces))
    /** The whole sign-in of the person `id`: the start, then the callback as the provider's site sends the browser to
      * it, a navigation that another site started, with the flow cookie and nothing else of the page. */
    def signIn(id: String, returnTo: String): IO[Response[IO]] = for {
      (started, body) <- start(returnTo)
      _ = assertEquals(started.status, Status.Ok)
      location = io.circe.parser.parse(body).flatMap(_.hcursor.get[String]("location")).fold(throw _, identity)
      _ = assert(location.startsWith(s"$Secure$Root/sso/people/callback?"), "the kind dummy sends the browser to the provider's callback at the sign-in origin")
      state = location.split("state=", 2)(1).takeWhile(_ != '&')
      flow = cookie(started, "__Host-haystack-sso").getOrElse(fail("no flow cookie"))
      (done, _) <- send(Request[IO](Method.GET, Uri.unsafeFromString(s"$Root/sso/people/callback?code=$id&state=$state")),
        "Host" -> "ts.test:8445", "Sec-Fetch-Site" -> "cross-site", "Cookie" -> s"__Host-haystack-sso=$flow")
    } yield done
    def whoami(session: Option[String]): IO[(Status, Option[String])] = {
      val path = "/api/v1/whoami"
      val request = Request[IO](Method.GET, Uri.unsafeFromString(path)).putHeaders(ApiClient.accept, Header.Raw(CIString("Host"), "ts.test:8445"), Header.Raw(CIString("Origin"), Secure))
      server.http.routes(ws).orNotFound(session.fold(request)(secret => request.putHeaders(Header.Raw(CIString("Cookie"), s"__Host-haystack=$secret"))))
        .flatMap(response => ApiClient.read(path, response).map(body => response.status -> body.hcursor.get[String]("userId").toOption))
    }
  }
  private def cookie(response: Response[IO], name: String): Option[String] =
    response.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value).find(_.startsWith(name + "=")).map(_.takeWhile(_ != ';').drop(name.length + 1))
  private def sentTo(response: Response[IO]): String = {
    assertEquals(response.status, Status.SeeOther)
    response.headers.get(CIString("Location")).map(_.head.value).getOrElse(fail("no Location"))
  }
  /** A server whose account runtime is built with `registry`, or without one. */
  private def server(auth: Auth, providers: Option[SignInProviders[CheckedIO]])(body: Browser => IO[Unit]): IO[Unit] = adapter.store.use { store =>
    providers.fold(ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2))(ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2, _)).use { runtime =>
      for {
        started <- ServerUnderTest.start(store, auth, runtime)
        ws <- WebSocketBuilder2[IO]
        _ <- body(new Browser(started, ws))
      } yield ()
    }
  }

  check("a person a rule admits starts at the provider, returns by a navigation of another site and is then a caller of the API under the session of the callback; a server whose runtime has no registry has no such route") { directory { dir =>
    run(registry.use { providers =>
      val auth = Auth.withDigests(signInConfig(dir), DigestReader.Bounded, providers)
      server(auth, Some(providers)) { browser => for {
        before <- browser.whoami(None)
        _ = assertEquals(before, (Status.Unauthorized, None))
        done <- browser.signIn("stan", "/items")
        _ = assertEquals(sentTo(done), "/items#account-sso=ok&provider=people&user=stan")
        session = cookie(done, "__Host-haystack").getOrElse(fail("no session cookie"))
        after <- browser.whoami(Some(session))
        _ = assertEquals(after, (Status.Ok, Some("stan")))
        (methods, _) <- browser.page(Method.GET, s"$Root/admin/sign-in", None, "Cookie" -> s"__Host-haystack=$session")
        _ = assertEquals(methods.status, Status.Forbidden, "the route of the sign-in methods is there, and not for one who is no administrator")
      } yield () } *> server(auth, None) { browser => for {
        (started, _) <- browser.start("/items")
        (methods, _) <- browser.page(Method.GET, s"$Root/admin/sign-in", None)
        _ = assertEquals((started.status, methods.status), (Status.NotFound, Status.NotFound))
      } yield () }
    })
  } }

  check("a person a rule puts under review gets no session and waits in the administrator's users list until approved; a person no rule names is refused and is not listed") { directory { dir =>
    run(registry.use { providers =>
      server(Auth.withDigests(signInConfig(dir), DigestReader.Bounded, providers), Some(providers)) { browser =>
        def standings(admin: String): IO[Map[String, Option[String]]] = browser.page(Method.GET, s"$Root/admin/users", None, "Cookie" -> s"__Host-haystack=$admin").map { (response, body) =>
          assertEquals(response.status, Status.Ok)
          io.circe.parser.parse(body).flatMap(_.hcursor.get[Vector[Json]]("users")).fold(throw _, identity)
            .map(user => user.hcursor.get[String]("id").fold(throw _, identity) -> user.hcursor.get[Option[String]]("standing").fold(throw _, identity)).toMap
        }
        for {
          waiting <- browser.signIn("gail", "/")
          _ = assertEquals((sentTo(waiting), cookie(waiting, "__Host-haystack")), ("/#account-sso=pending&provider=people&user=gail", None))
          refused <- browser.signIn("nora", "/")
          _ = assertEquals((sentTo(refused), cookie(refused, "__Host-haystack")), ("/#account-sso=refused&provider=people", None))
          (signed, _) <- browser.page(Method.POST, s"$Root/login", Some(Json.obj("login" -> Json.fromString("alice"), "password" -> Json.fromString(AlicePassword)).noSpaces))
          admin = cookie(signed, "__Host-haystack").getOrElse(fail("the administrator's session"))
          listed <- standings(admin)
          _ = assertEquals((listed.get("gail"), listed.get("nora")), (Some(Some("waiting")), None))
          (approved, _) <- browser.page(Method.POST, s"$Root/admin/users/gail/approve", Some("{}"), "Cookie" -> s"__Host-haystack=$admin", "X-Account-Actor" -> AccountJson.actor("alice"))
          _ = assertEquals(approved.status, Status.Ok)
          admitted <- browser.signIn("gail", "/")
          _ = assertEquals(sentTo(admitted), "/#account-sso=ok&provider=people&user=gail")
          caller <- browser.whoami(cookie(admitted, "__Host-haystack"))
          _ = assertEquals(caller, (Status.Ok, Some("gail")))
          relisted <- standings(admin)
          _ = assertEquals(relisted.get("gail"), Some(Some("approved")))
        } yield ()
      }
    })
  } }
}
final class MemoryProviderSignInHttpTest extends ProviderSignInHttpContract(MemoryStorageAdapter)
final class PostgresProviderSignInHttpTest extends ProviderSignInHttpContract(PostgresStorageAdapter)
final class ClickHouseProviderSignInHttpTest extends ProviderSignInHttpContract(ClickHouseStorageAdapter)
