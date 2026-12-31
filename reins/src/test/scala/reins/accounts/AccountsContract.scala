package reins.accounts

import cats.effect.{IO, Ref, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import distage.{Activation, DIKey, Lifecycle, ModuleDef}
import distage.StandardAxis.Repo
import io.circe.Json
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.Spec2
import java.net.URI
import java.nio.file.Files
import java.time.Instant
import org.http4s.{Header, Headers, Method, Request, Response, SameSite, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountEvent, AccountEventKind, AccountJson, AccountSql, ImperativeAccountSql, IndexingAccountEndpoint, Secrets, Totp}
import ponygirls.auth.http4s.AccountPlane
import scala.util.Using
import zio.{Task, ZIO}

private object Fixtures {
  val demo = AccountsConfig("http://127.0.0.1:8123", Vector.empty,
    DynamicAccounts(true, "", Signup(true, true, 20), Enrollment(true, 400), "Contract", Vector("excluded")), "", "", "")

  def fromCats[A](body: IO[A]): Task[A] = ZIO.async { done =>
    body.unsafeRunAsync(result => done(ZIO.fromEither(result)))
  }

  def lifecycle[A](resource: Resource[IO, A]): Lifecycle[Task, A] =
    Lifecycle.make[Task, (A, IO[Unit])](fromCats(resource.allocated))(pair => fromCats(pair._2).orDie).map(_._1)

  def running(start: (String => IO[Unit]) => Resource[IO, Accounts]): Resource[IO, Running] = for {
    events <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
    accounts <- start(line => events.update(_ :+ line))
  } yield new Running(accounts, events.get)

  def managed(start: (String => IO[Unit]) => Resource[IO, Accounts]): Lifecycle[Task, Running] = lifecycle(running(start))

  /** `events`: what the service gave its writer of account events, one text for each event. */
  final class Running(val accounts: Accounts, val events: IO[Vector[String]])
  /** The fields of an event that was written with them; none for an event of which the kind alone was written. */
  def fields(written: String): Option[Map[String, String]] = io.circe.parser.decode[Map[String, String]](written).toOption
  def header(name: String, value: String): Header.Raw = Header.Raw(CIString(name), value)
  def bearer(secret: String): Header.Raw = header("Authorization", "Bearer " + secret)
  def actor(value: String): Header.Raw = header(AccountPlane.ActorHeader, value)
  val empty: Json = Json.obj()
  val credentials: Json = Json.obj("login" -> Json.fromString(Snapshot.DemoLogin), "password" -> Json.fromString(Snapshot.DemoPassword))
  val issue: Json = Json.obj("name" -> Json.fromString("test bridge"), "scopes" -> Json.arr(Json.fromString("api")))

  final class Session(val name: String, val secret: String, val owner: String) {
    def cookie: Header.Raw = header("Cookie", s"$name=$secret")
    def binding: Header.Raw = actor(owner)
  }

  final class Client(accounts: Accounts) {
    val origin = header("Origin", accounts.origin)
    val host = header("Host", URI.create(accounts.origin).getRawAuthority)
    val sameSite = header("Sec-Fetch-Site", "same-origin")
    def request(method: Method, path: String, extra: Header.Raw*): Request[IO] =
      Request[IO](method, Uri.unsafeFromString(path), headers = Headers(host :: extra.toList))
    def browser(session: Session): Request[IO] = request(Method.GET, "/api/v1/browser", origin, session.cookie)
    def bridge(secret: String): Request[IO] = request(Method.GET, "/api/v1/bridge", bearer(secret))
    def post(path: String, body: Json, extra: Header.Raw*): Request[IO] =
      request(Method.POST, AccountPlane.AccountRoot + path, (origin +: extra)*).withEntity(body.noSpaces)
        .putHeaders(header("Content-Type", "application/json"))
    def get(path: String, extra: Header.Raw*): Request[IO] =
      request(Method.GET, AccountPlane.AccountRoot + path, (sameSite +: extra)*)

    def reply(request: Request[IO], expected: Status): IO[Response[IO]] = accounts.account(request).flatTap { response => IO {
      assert(response.status == expected, s"${request.method} ${request.uri.path}: ${response.status} instead of $expected")
      assert(response.headers.headers.filter(_.name == CIString("Cache-Control")).map(_.value) == List("no-store"))
    }}
    def json(request: Request[IO], expected: Status): IO[Json] = reply(request, expected).flatMap(_.as[String]).map(AccountJson.parse)
    def signedIn(request: Request[IO]): IO[Session] = reply(request, Status.Ok).flatMap { response =>
      response.as[String].map { raw =>
        val user = AccountJson.parse(raw).hcursor.downField("user")
        val owner = user.get[String]("actor").toOption.get
        assert(owner == AccountJson.actor(user.get[String]("id").toOption.get))
        assert(response.cookies.size == 1)
        val cookie = response.cookies.head
        assert(cookie.httpOnly && cookie.domain.isEmpty && cookie.path.contains("/") && cookie.sameSite.contains(SameSite.Strict))
        assert(cookie.secure == accounts.origin.startsWith("https://") && cookie.name.startsWith("__Host-") == cookie.secure)
        new Session(cookie.name, cookie.content, owner)
      }
    }
    def login: IO[Session] = signedIn(post("/login", credentials))
    /** The id of the account that the session is of. */
    def id(session: Session): IO[String] = json(get("", session.cookie), Status.Ok).map(_.hcursor.downField("user").get[String]("id").toOption.get)
    /** The users list as `admin` is shown it: of each account, by its id, the status, the declared user that superseded
      * it, and whether its deletion is offered. */
    def listed(admin: Session): IO[Map[String, (Option[String], Option[String], Option[Boolean])]] =
      json(get("/admin/users", admin.cookie), Status.Ok).map(_.hcursor.downField("users").values.toVector.flatten.map(_.hcursor).map(user =>
        user.get[String]("id").toOption.get -> (user.get[String]("status").toOption, user.downField("superseded").get[String]("by").toOption,
          user.get[Boolean]("deletable").toOption)).toMap)
    def issued(session: Session): IO[(String, String)] = json(post("/tokens", issue, session.cookie, session.binding), Status.Ok).map { body =>
      body.hcursor.downField("token").get[String]("id").toOption.get -> body.hcursor.get[String]("secret").toOption.get
    }
    def admitted(request: Request[IO], use: Use): IO[Access] = accounts.authorize(request, use).flatMap {
      case Left(status) => IO.raiseError(new AssertionError(s"$use rejected: $status"))
      case Right(access) => IO.pure(access)
    }
    def denied(request: Request[IO], use: Use, expected: Status): IO[Unit] = accounts.authorize(request, use).map { outcome =>
      assert(outcome.left.toOption.contains(expected), s"$use: ${outcome.left.toOption} instead of $expected")
    }
  }
}

abstract class AccountsContract extends Spec2[zio.IO] {
  import Fixtures.*

  protected def repo: Activation
  override protected def config: TestConfig = super.config.copy(
    activation = super.config.activation ++ repo,
    memoizationRoots = Set(DIKey[Running]),
    moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
      make[Running].tagged(Repo.Dummy).fromResource(managed(audit => Accounts.memory(demo, audit)))
      make[AccountsConfig].tagged(Repo.Prod).fromResource(lifecycle(OwnedPostgres.cluster(demo)))
      make[Running].tagged(Repo.Prod).fromResource((settings: AccountsConfig) => managed(audit => Accounts.postgres(settings, audit)))
      make[Accounts].from((scene: Running) => scene.accounts)
      make[SignIn.Scene].tagged(Repo.Dummy).fromResource(
        managed(audit => SignIn.registry.flatMap(Accounts.memory(SignIn.on(demo, SignIn.Block), audit, _))).map(new SignIn.Scene(_)))
      make[SignIn.Scene].tagged(Repo.Prod).fromResource((settings: AccountsConfig) => managed { audit =>
        val declared = SignIn.on(settings, SignIn.Block).copy(identities = SignIn.decode(SignIn.declared(settings.users.head.id, "dana")).identities)
        SignIn.registry.flatMap(Accounts.postgres(declared, audit, _))
      }.map(new SignIn.Scene(_)))
      make[SignIn.Ground].tagged(Repo.Dummy).from { () =>
        val rows = new Accounts.MemoryRows
        new SignIn.Ground(Snapshot.DemoLogin, demo, Accounts.memory(_, _, _, rows))
      }
      make[SignIn.Ground].tagged(Repo.Prod).from((settings: AccountsConfig) =>
        new SignIn.Ground(settings.users.head.id, settings, Accounts.postgres(_, _, _)))
    })

  "The shared account boundary" should {
    "require the exact authority and same-origin proof without breaking a browser GET" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      val attempts = c.post("/login", credentials)
      val elsewhere = header("Origin", "https://elsewhere.invalid")
      fromCats(for {
        _ <- c.reply(attempts.putHeaders(elsewhere), Status.Forbidden)
        _ <- c.reply(attempts.removeHeader(CIString("Origin")).putHeaders(c.sameSite), Status.Forbidden)
        _ <- c.reply(attempts.putHeaders(header("Host", URI.create(accounts.origin).getHost + ":5911")), Status.Forbidden)
        _ <- c.reply(c.post("/login", credentials.mapObject(_.add("password", Json.fromString("invalid")))), Status.Unauthorized)
        session <- c.login
        profile <- c.json(c.get("", session.cookie), Status.Ok)
        _ <- IO(assert(profile.hcursor.downField("user").get[String]("actor").contains(session.owner)))
        _ <- c.reply(c.get("", session.cookie).removeHeader(CIString("Sec-Fetch-Site")), Status.Forbidden)
        _ <- c.reply(c.get("", session.cookie, elsewhere), Status.Forbidden)
        _ <- c.reply(c.get("", session.cookie, c.host), Status.Forbidden)
        _ <- c.reply(c.get("", session.cookie, session.cookie), Status.Unauthorized)
        _ <- c.reply(c.post("/tokens", issue, session.cookie), Status.BadRequest)
        _ <- c.reply(c.post("/tokens", issue, session.cookie, actor(AccountJson.actor("other"))), Status.Conflict)
      } yield ())
    }

    "bind network writes to the offered actor and never substitute an Origin, path or method" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(for {
        session <- c.login
        request = c.request(Method.POST, "/api/v1/network", session.cookie, c.origin, session.binding)
        granted <- c.admitted(request, Use.Network)
        _ <- IO(assert(granted.actor == session.owner))
        _ <- c.denied(request.removeHeader(CIString(AccountPlane.ActorHeader)), Use.Network, Status.BadRequest)
        _ <- c.denied(request.putHeaders(actor(AccountJson.actor("other"))), Use.Network, Status.Conflict)
        _ <- c.denied(c.request(Method.POST, "/api/v1/network", session.cookie, c.origin, session.binding, session.binding), Use.Network, Status.BadRequest)
        _ <- c.denied(request.removeHeader(CIString("Origin")).putHeaders(c.sameSite), Use.Network, Status.Forbidden)
        _ <- c.denied(request.withMethod(Method.GET), Use.Network, Status.NotFound)
        _ <- c.denied(request, Use.Browser, Status.NotFound)
        _ <- c.denied(c.browser(session).removeHeader(CIString("Origin")), Use.Browser, Status.Forbidden)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", session.cookie, c.origin, c.origin), Use.Browser, Status.Forbidden)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", session.cookie, c.origin, c.host), Use.Browser, Status.Forbidden)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser?owner=x", session.cookie, c.origin), Use.Browser, Status.BadRequest)
      } yield ())
    }

    "separate browser sessions from bridge tokens, including ambiguous credentials" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(for {
        session <- c.login
        issued <- c.issued(session)
        token = issued._2
        _ <- c.denied(c.bridge(session.secret), Use.Bridge, Status.Unauthorized)
        _ <- c.denied(c.bridge(token).putHeaders(c.origin), Use.Bridge, Status.Forbidden)
        _ <- c.denied(c.bridge(token).putHeaders(header("Cookie", "unrelated=value")), Use.Bridge, Status.Unauthorized)
        _ <- c.denied(c.bridge(token).putHeaders(session.cookie), Use.Bridge, Status.Unauthorized)
        _ <- c.denied(c.request(Method.GET, "/api/v1/bridge", bearer(token), bearer(token)), Use.Bridge, Status.Unauthorized)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", c.origin, bearer(token)), Use.Browser, Status.Unauthorized)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", c.origin, header("Cookie", s"${session.name}=$token")), Use.Browser, Status.Unauthorized)
        _ <- c.denied(c.browser(session).putHeaders(bearer(token)), Use.Browser, Status.Unauthorized)
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", c.origin, session.cookie, session.cookie), Use.Browser, Status.Unauthorized)
        _ <- c.denied(c.request(Method.POST, "/api/v1/network", c.origin, bearer(token), session.binding), Use.Network, Status.Unauthorized)
        _ <- c.reply(c.get("", bearer(token)), Status.Unauthorized)
      } yield ())
    }

    "recheck the exact credential on a live connection after revocation, session replacement and logout" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(for {
        session <- c.login
        browser <- c.admitted(c.browser(session), Use.Browser)
        issued <- c.issued(session)
        bridge <- c.admitted(c.bridge(issued._2), Use.Bridge)
        _ <- IO(assert(browser.actor == session.owner && bridge.actor == session.owner))
        _ <- bridge.current.map(value => assert(value))
        _ <- c.reply(c.post(s"/tokens/${issued._1}/revoke", empty, session.cookie, session.binding), Status.Ok)
        _ <- bridge.current.map(value => assert(!value))
        _ <- c.denied(c.bridge(issued._2), Use.Bridge, Status.Unauthorized)
        _ <- browser.current.map(value => assert(value))
        replacement <- c.signedIn(c.post("/login", credentials, session.cookie))
        _ <- browser.current.map(value => assert(!value))
        next <- c.admitted(c.browser(replacement), Use.Browser)
        _ <- next.current.map(value => assert(value))
        _ <- c.reply(c.post("/logout", empty, replacement.cookie, replacement.binding), Status.Ok)
        _ <- next.current.map(value => assert(!value))
        _ <- c.denied(c.browser(replacement), Use.Browser, Status.Unauthorized)
      } yield ())
    }

    "require approval and TOTP, isolate owners and stop both grants after deactivation" in { (scene: Running) =>
      val c = new Client(scene.accounts)
      val login = "candidate"
      val password = Json.fromString("test-password-for-candidate")
      val identity = Json.obj("login" -> Json.fromString(login), "password" -> password)
      val encoded = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
      val secret = Totp.decodeSecret(encoded).get
      def proof(step: Long): Json = Json.fromString(Totp.code(secret, step))
      fromCats(for {
        admin <- c.login
        step <- IO(Totp.stepAt(Instant.now()))
        signup = Json.obj("username" -> Json.fromString(login), "email" -> Json.fromString("test@example.invalid"), "password" -> password,
          "totpSecret" -> Json.fromString(encoded), "totpCode" -> proof(step), "requireTotp" -> Json.True)
        pending <- c.reply(c.post("/signup", signup), Status.Accepted)
        _ <- IO(assert(pending.cookies.isEmpty))
        _ <- c.reply(c.post(s"/admin/users/$login/approve", empty, admin.cookie, admin.binding), Status.Ok)
        missing <- c.json(c.post("/login", identity), Status.Unauthorized)
        _ <- IO(assert(missing.hcursor.downField("error").get[String]("code").contains("totp-required")))
        next <- IO(Totp.stepAt(Instant.now()).max(step + 1))
        member <- c.signedIn(c.post("/login", identity.mapObject(_.add("totp", proof(next)))))
        browser <- c.admitted(c.browser(member), Use.Browser)
        token <- c.issued(member)
        bridge <- c.admitted(c.bridge(token._2), Use.Bridge)
        _ <- IO(assert(browser.actor == member.owner && bridge.actor == member.owner && member.owner != admin.owner))
        _ <- c.reply(c.post(s"/tokens/${token._1}/revoke", empty, admin.cookie, admin.binding), Status.NotFound)
        _ <- c.reply(c.get("/admin/users", member.cookie), Status.Forbidden)
        _ <- bridge.current.map(value => assert(value))
        _ <- browser.current.map(value => assert(value))
        _ <- c.reply(c.post(s"/admin/users/$login/enabled", Json.obj("enabled" -> Json.False), admin.cookie, admin.binding), Status.Ok)
        _ <- bridge.current.map(value => assert(!value))
        _ <- browser.current.map(value => assert(!value))
        _ <- c.denied(c.browser(member), Use.Browser, Status.Unauthorized)
        _ <- c.denied(c.bridge(token._2), Use.Bridge, Status.Unauthorized)
        events <- scene.events
        _ <- IO {
          assert(events.contains(AccountEventKind.Disabled.text))
          assert(events.forall(event => AccountEventKind.values.exists(_.text == event)))
        }
      } yield ())
    }

    "issue an invitation and invalidate its code on revocation" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(for {
        admin <- c.login
        invited = Json.obj("username" -> Json.fromString("invitee"))
        created <- c.json(c.post("/admin/enrollments", invited, admin.cookie, admin.binding), Status.Ok)
        id = created.hcursor.downField("enrollment").get[String]("id").toOption.get
        inspect = c.post("/enrollments/inspect", Json.obj("code" -> created.hcursor.downField("code").focus.get))
        available <- c.json(inspect, Status.Ok)
        _ <- IO(assert(available.hcursor.get[String]("username").contains("invitee")))
        _ <- c.reply(c.post(s"/admin/enrollments/$id/revoke", empty, admin.cookie, admin.binding), Status.Ok)
        _ <- c.reply(inspect, Status.NotFound)
      } yield ())
    }

    "keep indexing outside the account plane even for an authenticated administrator" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(c.login.flatMap { admin =>
        IndexingAccountEndpoint.values.toList.traverse_ { endpoint =>
          val req = if (endpoint.method == Method.GET.name) c.get(endpoint.path, admin.cookie) else c.post(endpoint.path, empty, admin.cookie, admin.binding)
          c.reply(req, Status.NotFound).void
        }
      })
    }
  }

  "Provider sign-in" should {
    "sign an admitted person in at the callback and serve that account at the browser door" in { (scene: SignIn.Scene) =>
      val c = new Client(scene.running.accounts)
      val visit = new SignIn.Visit(c)
      fromCats(for {
        admin <- c.login
        session <- visit.arrive("stan").flatMap(visit.session)
        access <- c.admitted(c.browser(session), Use.Browser)
        _ <- IO(assert(access.actor == session.owner && session.owner != admin.owner))
        _ <- c.reply(c.get("/admin/users", session.cookie), Status.Forbidden)
        events <- scene.running.events
        _ <- IO(assert(events.contains(AccountEventKind.SsoSignedIn.text)))
      } yield ())
    }

    "leave a person for review without a session and waiting in the users list" in { (scene: SignIn.Scene) =>
      val c = new Client(scene.running.accounts)
      val visit = new SignIn.Visit(c)
      fromCats(for {
        outcome <- visit.arrive("gail")
        _ <- IO(assert(outcome.word == "pending" && outcome.cookie.isEmpty))
        admin <- c.login
        listed <- c.json(c.get("/admin/users", admin.cookie), Status.Ok)
        standing = listed.hcursor.downField("users").values.toVector.flatten.filter(
          _.hcursor.downField("identities").values.exists(_.exists(_.hcursor.get[String]("subject").contains("subject-of-gail"))))
          .map(_.hcursor.get[String]("standing").toOption)
        _ <- IO(assert(standing == Vector(Some("waiting"))))
      } yield ())
    }

    "let the provider's return past the same-origin rule, and nothing else" in { (scene: SignIn.Scene) =>
      val c = new Client(scene.running.accounts)
      val visit = new SignIn.Visit(c)
      fromCats(for {
        back <- visit.returning("ruth")
        elsewhere = Vector("", "/policy", "/admin/sign-in", "/sso/people/start", "/sso/people/callback/again", "/sso/callback")
        _ <- elsewhere.traverse_(path => c.reply(back.withUri(back.uri.withPath(Uri.Path.unsafeFromString(AccountPlane.AccountRoot + path))), Status.Forbidden))
        _ <- c.reply(back.withMethod(Method.POST).putHeaders(c.origin), Status.Forbidden)
        _ <- c.reply(back.putHeaders(header("Host", URI.create(scene.running.accounts.origin).getHost + ":5911")), Status.Forbidden)
        _ <- c.reply(c.get("/policy"), Status.Ok)
        session <- c.reply(back, Status.SeeOther).map(visit.outcome).flatMap(visit.session)
        _ <- c.admitted(c.browser(session), Use.Browser)
      } yield ())
    }
  }

  "A start on the rows that an earlier one left" should {
    "end what an identity signed in to before configuration assigned it, before a request is served, and write each ending" in { (ground: SignIn.Ground) =>
      val (applicant, approved, used) = ("gwen", "greg", "seth")
      def ended(account: String, outcome: String): Map[String, String] = Map("event" -> AccountEventKind.SsoSuperseded.text, "target" -> account,
        "outcome" -> outcome, "clientAddress" -> AccountEvent.Installation, "provider" -> "people", "declared" -> ground.admin)
      fromCats(for {
        left <- ground.started().use { service =>
          val c = new Client(service.accounts)
          val visit = new SignIn.Visit(c)
          for {
            waiting <- Vector(applicant, approved).traverse(visit.arrive)
            _ <- IO(assert(waiting.forall(_.word == "pending")))
            admin <- c.login
            _ <- c.reply(c.post(s"/admin/users/$approved/approve", empty, admin.cookie, admin.binding), Status.Ok)
            session <- visit.arrive(used).flatMap(visit.session)
            token <- c.issued(session).map(_._2)
            _ <- c.admitted(c.browser(session), Use.Browser)
            _ <- c.admitted(c.bridge(token), Use.Bridge)
          } yield session -> token
        }
        (session, token) = left
        _ <- ground.started(applicant, approved, used).use { service =>
          val c = new Client(service.accounts)
          for {
            _ <- c.denied(c.browser(session), Use.Browser, Status.Unauthorized)
            _ <- c.denied(c.bridge(token), Use.Bridge, Status.Unauthorized)
            _ <- c.reply(c.get("", session.cookie), Status.Unauthorized)
            written <- service.events
            _ <- IO(assert(written.size == 3 && written.flatMap(fields).toSet == Set(ended(applicant, "deleted"), ended(approved, "disabled"),
              ended(used, "disabled")), s"written at the start: $written"))
            admin <- c.login
            users <- c.listed(admin)
            _ <- IO(assert(!users.contains(applicant) && Vector(approved, used).map(users.get) == Vector.fill(2)(Some((Some("disabled"),
              Some(ground.admin), Some(false)))), s"listed after the start: $users"))
          } yield ()
        }
      } yield ())
    }

    "disable and never delete an account that holds nothing, whether somebody signed in to it or not, and give its id to no other account" in { (ground: SignIn.Ground) =>
      val (person, another) = ("saul", "saul-again")
      val (approved, anotherApproved) = ("gary", "gary-again")
      fromCats(for {
        first <- ground.started().use { service =>
          val c = new Client(service.accounts)
          val visit = new SignIn.Visit(c)
          for {
            session <- visit.arrive(person).flatMap(visit.session)
            id <- c.id(session)
            owner <- c.admitted(c.browser(session), Use.Browser).map(_.actor)
            _ <- c.reply(c.post("/logout", empty, session.cookie, session.binding), Status.Ok)
            waiting <- visit.arrive(approved)
            _ <- IO(assert(waiting.word == "pending"))
            admin <- c.login
            _ <- c.reply(c.post(s"/admin/users/$approved/approve", empty, admin.cookie, admin.binding), Status.Ok)
          } yield id -> owner
        }
        (id, owner) = first
        _ <- ground.started(person, approved).use { service =>
          val c = new Client(service.accounts)
          val visit = new SignIn.Visit(c)
          for {
            written <- service.events
            _ <- IO(assert(written.size == 2 && written.flatMap(fields).map(line => line.get("target") -> line.get("outcome")).toSet ==
              Set(id, approved).map(account => Option(account) -> Option("disabled")), s"written at the start: $written"))
            admin <- c.login
            users <- c.listed(admin)
            _ <- IO(assert(Vector(id, approved).map(users.get) == Vector.fill(2)(Some((Some("disabled"), Some(ground.admin), Some(false)))),
              s"listed after the start: $users"))
            before <- service.events
            _ <- Vector(id, approved).traverse_(account => c.reply(c.post(s"/admin/users/$account/delete", empty, admin.cookie, admin.binding), Status.Forbidden))
            refused <- service.events
            _ <- IO(assert(refused == before, s"written at a refused deletion: ${refused.drop(before.size)}"))
            next <- visit.arrive(another).flatMap(visit.session)
            nextId <- c.id(next)
            nextOwner <- c.admitted(c.browser(next), Use.Browser).map(_.actor)
            nextApproved <- visit.arrive(anotherApproved).flatMap(visit.session).flatMap(c.id)
            _ <- IO(assert(nextId != id && nextOwner != owner && nextApproved != approved, s"the next accounts: $nextId after $id, $nextApproved after $approved"))
          } yield ()
        }
      } yield ())
    }

    "refuse an administrator's deletion of an account that was disabled before it, although nobody signed in to it, and write nothing" in { (ground: SignIn.Ground) =>
      val applicant = "glen"
      fromCats(for {
        _ <- ground.started().use { service =>
          val c = new Client(service.accounts)
          for {
            applied <- new SignIn.Visit(c).arrive(applicant)
            _ <- IO(assert(applied.word == "pending"))
            admin <- c.login
            _ <- c.reply(c.post(s"/admin/users/$applicant/approve", empty, admin.cookie, admin.binding), Status.Ok)
            _ <- c.reply(c.post(s"/admin/users/$applicant/enabled", Json.obj("enabled" -> Json.False), admin.cookie, admin.binding), Status.Ok)
          } yield ()
        }
        _ <- ground.started().use { service =>
          val c = new Client(service.accounts)
          for {
            admin <- c.login
            users <- c.listed(admin)
            _ <- IO(assert(users.get(applicant).contains((Some("disabled"), None, Some(false))), s"listed after the start: $users"))
            before <- service.events
            _ <- c.reply(c.post(s"/admin/users/$applicant/delete", empty, admin.cookie, admin.binding), Status.Forbidden)
            refused <- service.events
            _ <- IO(assert(refused == before, s"written at a refused deletion: ${refused.drop(before.size)}"))
          } yield ()
        }
      } yield ())
    }

    "write a deletion as one line that names the account and its declared user" in { (ground: SignIn.Ground) =>
      val applicant = "gina"
      fromCats(for {
        _ <- ground.started().use(service => new SignIn.Visit(new Client(service.accounts)).arrive(applicant).map(outcome => assert(outcome.word == "pending")))
        written <- ground.started(applicant).use(_.events)
        _ <- IO {
          assert(written.size == 1 && !written.exists(_.exists(_.isControl)), s"written at the start: $written")
          val line = fields(written.head).getOrElse(Map.empty)
          assert(line.get("target").contains(applicant) && line.get("declared").contains(ground.admin), s"written at the start: $written")
        }
      } yield ())
    }
  }
}

final class AccountsMemorySpec extends AccountsContract {
  import Fixtures.*
  override protected def repo: Activation = Activation(Repo -> Repo.Dummy)

  "The demo" should {
    "work without a key when dynamic accounts are disabled and refuse non-loopback origins" in { () =>
      val local = demo.copy(accounts = demo.accounts.copy(enabled = false, signup = demo.accounts.signup.copy(enabled = false),
        enrollment = demo.accounts.enrollment.copy(enabled = false)))
      fromCats(for {
        _ <- Accounts.memory(local, _ => IO.unit).use { accounts =>
          val c = new Client(accounts)
          for {
            session <- c.login
            _ <- c.reply(c.get("/policy"), Status.NotFound)
            _ <- c.admitted(c.browser(session), Use.Browser)
          } yield ()
        }
        remote <- Accounts.memory(local.copy(allowedOrigin = "http://remote.invalid:8723"), _ => IO.unit).use_.attempt
        _ <- IO(assert(remote.left.toOption.exists(_.isInstanceOf[IllegalArgumentException])))
      } yield ())
    }
  }

  "A block of provider sign-in" should {
    def refusal(start: Resource[IO, Accounts]): IO[String] = start.use_.attempt.map {
      case Left(refused: IllegalArgumentException) => refused.getMessage
      case other => fail(s"not refused as a configuration fault: $other")
    }
    def loaded(block: String): Resource[IO, Accounts] = SignIn.registry.flatMap(Accounts.memory(SignIn.on(demo, block), _ => IO.unit, _))

    "be refused with the member at fault and without its value" in { () =>
      val kind = "carrier-pigeon"
      val provider = "strangers"
      fromCats(for {
        member <- refusal(loaded(SignIn.Block + "\n colour = red"))
        unknownKind <- refusal(loaded(SignIn.Block.replace("kind = dummy", s"kind = $kind")))
        unknownProvider <- refusal(loaded(SignIn.Block.replace("name = staff, provider = people", s"name = staff, provider = $provider")))
        _ <- IO {
          assert(member.contains("auth.accounts.sso.colour"))
          assert(unknownKind.contains("auth.accounts.sso.providers[0].kind") && !unknownKind.contains(kind))
          assert(unknownProvider.contains("auth.accounts.sso.rules[0].provider") && !unknownProvider.contains(provider))
        }
      } yield ())
    }

    "be read from HOCON with its numbers, lists and objects, as an administrator is then shown it" in { () =>
      val secrets = Resource.make(IO.blocking(Files.createTempDirectory("reins-sso-")))(dir => IO.blocking {
        Files.deleteIfExists(dir.resolve("client-secret"))
        Files.delete(dir)
      }).evalMap(dir => IO.blocking(Files.writeString(dir.resolve("client-secret"), Secrets.generate()).toString))
      def shown(block: String): IO[Json] = loaded(block).use { accounts =>
        val c = new Client(accounts)
        c.login.flatMap(admin => c.json(c.get("/admin/sign-in", admin.cookie), Status.Ok))
      }
      def setting(methods: Json, provider: String, name: String): Vector[String] = for {
        found <- methods.hcursor.downField("providers").values.toVector.flatten if found.hcursor.get[String]("name").contains(provider)
        entry <- found.hcursor.downField("settings").values.toVector.flatten if entry.hcursor.get[String]("name").contains(name)
      } yield entry.hcursor.get[String]("value").toOption.get
      def rule(methods: Json, name: String): Json =
        methods.hcursor.downField("rules").values.toVector.flatten.filter(_.hcursor.get[String]("name").contains(name)).head
      fromCats(secrets.use { secret =>
        for {
          documented <- shown(SignIn.documented(secret))
          rendered <- shown(SignIn.rendered(demo.allowedOrigin, secret))
          // Settings that are an empty object reach the kind, which misses its first member.
          bare <- refusal(loaded("""providers = [{ name = "bare", kind = "github", enabled = true, label = "Bare", settings {} }]"""))
          _ <- IO {
            assert(bare.contains("auth.accounts.sso.providers[0].settings.clientId"))
            assert(documented.hcursor.get[Int]("sessionDays").contains(7) && rendered.hcursor.get[Int]("sessionDays").contains(30))
            assert(setting(documented, "github", "organisations") == Vector("acme") && setting(rendered, "github", "organisations") == Vector(""))
            assert(rule(documented, "acme").hcursor.downField("asserted").downArray.get[Vector[String]]("values").contains(Vector("acme")))
            assert(rule(documented, "one-contractor").hcursor.downField("identity").get[String]("subject").contains("7654321"))
            assert(setting(rendered, "work", "scopes") == Vector("openid email") && setting(rendered, "work", "asserted") == Vector(""))
            assert(rule(rendered, "all-at-work").hcursor.get[Boolean]("everyone").contains(true))
            assert(rule(documented, "acme").hcursor.get[Boolean]("everyone").contains(false))
          }
        } yield ()
      })
    }

    "refuse a provider's file in the Nix store, however the path is written, apart from a file that is missing" in { () =>
      def withSecret(path: String): IO[String] = refusal(loaded(SignIn.documented(path)))
      val stored = "/nix/store/00000000000000000000000000000000-credentials/client-secret"
      val detour = "/run/../nix/store/00000000000000000000000000000000-credentials/client-secret"
      val missing = "/run/reins-no-such-directory/client-secret"
      fromCats(for {
        direct <- withSecret(stored)
        indirect <- withSecret(detour)
        absent <- withSecret(missing)
        _ <- IO {
          assert(direct.contains("auth.accounts.sso.providers[0].settings.clientSecretFile") && direct == indirect && direct != absent)
          assert(Vector(direct -> stored, indirect -> detour, absent -> missing).forall((message, path) => !message.contains(path)))
        }
      } yield ())
    }

    "have no dummy kind in the registry that the service builds for itself" in { () =>
      fromCats(refusal(Accounts.memory(SignIn.on(demo, SignIn.Block), _ => IO.unit)).map(message =>
        assert(message.contains("auth.accounts.sso.providers[0].kind"))))
    }
  }
}

final class AccountsPostgresSpec extends AccountsContract {
  import Fixtures.*
  override protected def repo: Activation = Activation(Repo -> Repo.Prod)
  // One owned cluster, but a fresh service per case: the process has one pool and restart is part of the contract.
  override protected def config: TestConfig = super.config.copy(memoizationRoots = Set(DIKey[AccountsConfig]),
    parallelTests = TestConfig.Parallelism.Sequential)

  "The installed declaration" should {
    "refuse another service's directory without reconciling its users" in { () =>
      fromCats(OwnedPostgres.cluster(demo).use { settings =>
        for {
          _ <- OwnedPostgres.transaction(settings) { connection =>
            AccountSql.initialize(connection)
            ImperativeAccountSql.initialize(connection)
            Using.resource(connection.createStatement())(_.executeUpdate(
              "INSERT INTO ponygirls_account_users(id, identity, enabled) VALUES ('foreign-owner', repeat('0',64), true)"))
          }
          started <- Accounts.postgres(settings, _ => IO.unit).use_.attempt
          untouched <- OwnedPostgres.transaction(settings) { connection =>
            Using.resource(connection.createStatement()) { statement =>
              Using.resource(statement.executeQuery("SELECT id, enabled FROM ponygirls_account_users")) { result =>
                result.next() && result.getString(1) == "foreign-owner" && result.getBoolean(2) && !result.next()
              }
            }
          }
          _ <- IO(assert(untouched, s"foreign account directory changed; started=${started.isRight}"))
          _ <- IO(assert(started.left.toOption.exists(_.isInstanceOf[IllegalStateException])))
        } yield ()
      })
    }

    "reopen an owned directory without reviving access through the closed pool" in { (settings: AccountsConfig) =>
      val service = Accounts.postgres(settings, _ => IO.unit)
      fromCats(for {
        grant <- service.use { accounts =>
          val c = new Client(accounts)
          c.login.flatMap(session => c.admitted(c.browser(session), Use.Browser).map(session -> _))
        }
        _ <- grant._2.current.map(value => assert(!value))
        _ <- service.use { accounts =>
          val c = new Client(accounts)
          c.admitted(c.browser(grant._1), Use.Browser).map(fresh => assert(fresh.actor == grant._2.actor))
        }
      } yield ())
    }

    "accept a configured digest only for the bridge and refuse browser revocation of a configured token" in { (accounts: Accounts) =>
      val c = new Client(accounts)
      fromCats(for {
        admin <- c.login
        token = OwnedPostgres.configuredToken
        bridge <- c.admitted(c.bridge(token), Use.Bridge)
        _ <- IO(assert(bridge.actor == admin.owner))
        _ <- c.denied(c.request(Method.GET, "/api/v1/browser", c.origin, bearer(token)), Use.Browser, Status.Unauthorized)
        _ <- c.reply(c.post(s"/tokens/${OwnedPostgres.configuredId}/revoke", empty, admin.cookie, admin.binding), Status.Forbidden)
        _ <- bridge.current.map(value => assert(value))
      } yield ())
    }

    "sign a declared user in by the identity that its configuration gives" in { (scene: SignIn.Scene) =>
      val c = new Client(scene.running.accounts)
      val visit = new SignIn.Visit(c)
      fromCats(for {
        admin <- c.login
        session <- visit.arrive("dana").flatMap(visit.session)
        _ <- IO(assert(session.owner == admin.owner))
        _ <- c.reply(c.get("/admin/users", session.cookie), Status.Ok)
      } yield ())
    }

    "refuse a plain HTTP production origin before opening any database" in { () =>
      fromCats(Accounts.postgres(demo, _ => IO.unit).use_.attempt.map(result =>
        assert(result.left.toOption.exists(_.isInstanceOf[IllegalArgumentException]))))
    }
  }
}
