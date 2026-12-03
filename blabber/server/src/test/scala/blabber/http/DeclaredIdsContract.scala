package blabber.http

import blabber.auth.{BlabberAuth, DeclaredIdRecords}
import blabber.domain.ConfigFault
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.Method
import ponygirls.auth.{AccountFailure, DeclaredInstallation, Totp}
import ponygirls.auth.boundary.DeclaredTokenConfig

/** A declared id names one principal for the life of the instance (design 4.3): the record of declared ids in the
  * installing unit of work of every start and reload, through the storage composition `Main` builds
  * (`blabber.storage.BlabberStorage.declared`) and the product's rule (`blabber.auth.DeclaredIds`), written once and
  * run on the in-memory composition and on PostgreSQL. The record is read through the storage, in a unit of work that
  * only reads; chat data that names an id is made through the chat store. */
abstract class DeclaredIdsContract(leg: StorageLeg) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = leg.bound
  private def check(name: String)(body: Routes => IO[Unit]): Unit =
    test(s"$name [${leg.label}]") { run(leg.backend.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).use(body)) }

  private def recorded(routes: Routes): IO[Map[String, Boolean]] = routes.storage.declaredIds
  private def refusal(result: Either[Throwable, ?]): String = result match {
    case Left(fault: ConfigFault) => fault.message
    case other => fail(s"expected a refused installation, got ${other.map(_ => "an installed one")}")
  }
  /** The start's record: every declared id, none removed. */
  private val Started = Map("alice" -> false, "bob" -> false, "root" -> false, "ci" -> false, "mallory" -> false)
  private def newcomer = Accounts.agent("newcomer", "Newcomer", Accounts.Unknown, enabled = true)
  private def ok(what: String)(reply: Reply): Reply = { assert(reply.status == 200, s"$what: ${reply.status} ${reply.code}"); reply }

  check("the start records every declared id; a reload that drops one records it as removed and its credentials end") { routes =>
    for {
      started <- recorded(routes)
      _ = assertEquals(started, Started)
      dropped <- routes.reload(Accounts.config(Accounts.users.filterNot(_.id == "alice")))
      _ = assert(dropped.isRight)
      after <- recorded(routes)
      _ = assertEquals(after("alice"), true)
      token <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
      _ = assertEquals(token.status, 401)
    } yield ()
  }

  check("a removed id declared again is refused, every request refused until repaired, and nothing written; with reinstatedIds it returns, and that is logged") { routes =>
    for {
      _ <- routes.reload(Accounts.config(Accounts.users.filterNot(_.id == "alice"))).map(r => assert(r.isRight))
      before <- recorded(routes)
      back <- routes.reload(Accounts.config(Accounts.users))
      _ = assertEquals(refusal(back), "invalid configuration: auth.users (declared ids that were removed or own chat data return only through auth.reinstatedIds: alice)")
      unchanged <- recorded(routes)
      _ = assertEquals(unchanged, before)
      refused <- routes.get("/api/v1/whoami", Some(Accounts.Bob))
      _ = assertEquals((refused.status, refused.failure.code), (503, "unavailable"))
      reinstated <- routes.reload(Accounts.config(Accounts.users, reinstated = Vector("alice")))
      _ = assert(reinstated.isRight)
      now <- recorded(routes)
      _ = assertEquals(now("alice"), false)
      token <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
      _ = assertEquals(token.status, 200)
      notices <- routes.lines.get
      _ = assertEquals(notices.filter(_.contains("reinstated")), Vector("accounts: declared id alice reinstated (auth.reinstatedIds)"))
      // Listed again with the id present, nothing more is reinstated or logged.
      _ <- routes.reload(Accounts.config(Accounts.users, reinstated = Vector("alice"))).map(r => assert(r.isRight))
      again <- routes.lines.get
      _ = assertEquals(again.count(_.contains("reinstated")), 1)
    } yield ()
  }

  check("an id new to the record that already owns chat data is refused unless reinstated; a rotation of a present id is free") { routes =>
    for {
      // Chat data of an id the record does not hold: a room it created, made through the chat store.
      _ <- routes.storage.chat.transaction(_.lockOrCreateRoom("left-behind", 30, "newcomer", Fixtures.Start)).void
      refused <- routes.reload(Accounts.config(Accounts.users :+ newcomer))
      _ = assert(refusal(refused).endsWith("newcomer)"), refusal(refused))
      _ <- routes.reload(Accounts.config(Accounts.users :+ newcomer, reinstated = Vector("newcomer"))).map(r => assert(r.isRight))
      // A new token and another display name keep the id and the principal.
      fresh = blabber.support.Credentials.token()
      rotated = Accounts.users.map(user => if (user.id == "bob")
        user.copy(displayName = "Robert", tokens = Vector(DeclaredTokenConfig("bob-2", Accounts.tokenFile("bob-rotated", fresh)))) else user)
      _ <- routes.reload(Accounts.config(rotated :+ newcomer, reinstated = Vector("newcomer"))).map(r => assert(r.isRight, r.left.toOption.map(_.getMessage)))
      ids <- recorded(routes)
      _ = assertEquals((ids("bob"), ids("newcomer")), (false, false))
      old <- routes.get("/api/v1/whoami", Some(Accounts.Bob))
      renewed <- routes.get("/api/v1/whoami", Some(fresh))
      _ = assertEquals((old.status, renewed.status, renewed.as(blabber.api.Identity.codecJson).displayName), (401, 200, "Robert"))
    } yield ()
  }

  /** What a refused installation could have ended of Bob's: his browser session and a token issued to it. */
  private final class Held(val session: Session, val issued: String)
  private def held(routes: Routes): IO[Held] = for {
    session <- routes.signIn("bob")
    issued <- routes.account(Method.POST, "/tokens", Some(session.cookie), Some(Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api")))),
      Routes.ActorHeader -> session.actor).map(reply => ok("token issue")(reply).json.hcursor.get[String]("secret").fold(_ => fail("an issued token without a secret"), identity))
  } yield new Held(session, issued)
  /** Bob's credentials as the directory has them: his configured token, his issued token and his session all answer. */
  private def stands(routes: Routes, bob: Held): IO[Unit] = for {
    configured <- routes.get("/api/v1/whoami", Some(Accounts.Bob))
    issued <- routes.get("/api/v1/whoami", Some(bob.issued))
    session <- routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob.session))
    _ = assertEquals((configured.status, issued.status, session.status), (200, 200, 200), "Bob's credentials after a refused installation")
  } yield ()

  check("a refused installation leaves the record and the directory as they were: refused by the rule (a removed id returns), and by the shared check (a declared id that an imperative account holds), each beside an id that is new and one that leaves") { routes =>
    val totpSecret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
    val keyFile = Accounts.file("declared-ids-totp.key", ponygirls.auth.Secrets.generate() + "\n")
    def imperative(config: blabber.auth.AuthConfig): blabber.auth.AuthConfig = config.copy(accounts = Accounts.NoImperative.copy(enabled = true, keyFile = Some(keyFile),
      signupEnabled = true, requireApproval = false, issuer = Some("Blabber")))
    val withoutAlice = Accounts.users.filterNot(_.id == "alice")
    val erin = Accounts.person("erin", "Erin", blabber.support.Credentials.token(), admin = false)
    for {
      _ <- routes.reload(imperative(Accounts.config(withoutAlice))).map(r => assert(r.isRight, "alice leaves, imperative accounts on"))
      code = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(routes.clock.instant()))
      _ <- routes.account(Method.POST, "/signup", None, Some(Json.obj("username" -> Json.fromString("erin"), "email" -> Json.fromString("erin@example.test"),
        "password" -> Json.fromString("a synthetic password for erin"), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(code),
        "requireTotp" -> Json.False))).map(ok("sign-up"))
      bob <- held(routes)
      before <- recorded(routes)
      _ = assertEquals(before, Started.updated("alice", true))
      // Refused by the rule: alice returns; the same configuration would record the newcomer and remove bob.
      byRule <- routes.reload(imperative(Accounts.config((Accounts.users :+ newcomer).filterNot(_.id == "bob"))))
      _ = assert(refusal(byRule).endsWith("alice)"), refusal(byRule))
      afterRule <- recorded(routes)
      // Refused by the shared check, which precedes the rule in the installing unit: erin is an imperative account.
      byShared <- routes.reload(imperative(Accounts.config((withoutAlice :+ newcomer :+ erin).filterNot(_.id == "bob"))))
      _ = assertEquals(byShared.left.toOption, Some(AccountFailure("config")))
      afterShared <- recorded(routes)
      _ = assertEquals((afterRule, afterShared), (before, before))
      // Repaired with the configuration that was installed last: nothing of Bob's ended meanwhile.
      _ <- routes.reload(imperative(Accounts.config(withoutAlice))).map(r => assert(r.isRight, "repaired"))
      _ <- stands(routes, bob)
      repaired <- recorded(routes)
      _ = assertEquals(repaired, before)
    } yield ()
  }

  check("what a refused step wrote of the record is not kept, nor anything of the directory; the same step that does not refuse takes effect whole, and reads in its unit what it wrote") { routes =>
    val refused = ConfigFault("invalid configuration: synthetic refusal after the record was written")
    val written = Started.updated("alice", true).updated("bob", true).updated("newcomer", false).updated("root", false)
    /** Writes each kind of change of the record, then answers what the unit reads of it. */
    def step(seen: java.util.concurrent.atomic.AtomicReference[Map[String, Boolean]], refuse: Boolean)(records: DeclaredIdRecords, installing: BlabberAuth): Unit = {
      records.install("newcomer")
      records.remove("alice")
      records.remove("bob")
      records.remove("root")
      records.reinstate("root")
      seen.set(records.recorded)
      if (refuse) throw refused
    }
    def install(installation: DeclaredInstallation[BlabberAuth], auth: BlabberAuth): IO[Unit] = installation match {
      case DeclaredInstallation.Own(install) => install(auth)
      case DeclaredInstallation.Reconciled => fail("a storage's installation of declared ids is its own")
    }
    // A directory in which Bob is disabled: installed, it ends his session and his issued token.
    val next = BlabberAuth.load(Accounts.config(Accounts.users.map(user => if (user.id == "bob") user.copy(enabled = false) else user)))
    for {
      bob <- held(routes)
      before <- recorded(routes)
      inRefused = new java.util.concurrent.atomic.AtomicReference(Map.empty[String, Boolean])
      result <- install(routes.storage.declared(step(inRefused, refuse = true)), next).attempt
      _ = assertEquals((result, inRefused.get), (Left(refused), written))
      after <- recorded(routes)
      _ = assertEquals((before, after), (Started, Started))
      _ <- stands(routes, bob)
      // The control: without the refusal the same writes take effect, with the directory.
      inInstalled = new java.util.concurrent.atomic.AtomicReference(Map.empty[String, Boolean])
      _ <- install(routes.storage.declared(step(inInstalled, refuse = false)), next)
      installed <- recorded(routes)
      _ = assertEquals((inInstalled.get, installed), (written, written))
      ended <- (routes.get("/api/v1/whoami", Some(bob.issued)), routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob.session))).tupled
      _ = assertEquals((ended._1.status, ended._2.status), (401, 401))
    } yield ()
  }

  /** How many times the two installations race. */
  private val Rounds = 25
  check("two installations at once take effect one after the other: the later one's rule reads the record the earlier one left") { routes =>
    def install(auth: BlabberAuth): IO[Either[Throwable, Unit]] = new blabber.auth.DeclaredIds(_ => IO.unit).installation(routes.storage.declared) match {
      case DeclaredInstallation.Own(install) => install(auth).attempt
      case DeclaredInstallation.Reconciled => fail("a storage's installation of declared ids is its own")
    }
    def agent(id: String) = Accounts.agent(id, id, blabber.support.Credentials.token(), enabled = true)
    /** One round with ids of its own: `leaving` is installed; then one installation drops it, and another, at once,
      * keeps it and adds `arriving`. In either order the first leaves `leaving` removed. Dropping first, the other
      * declares a removed id and is refused, and `arriving` is never recorded; dropping second, both are installed and
      * `arriving` is recorded as removed too. An installation that read the record before the other wrote it leaves
      * `arriving` present beside a removed `leaving`, or installs both although one was to be refused. */
    def round(n: Int): IO[Unit] = {
      val (leaving, arriving) = (s"leaving-$n", s"arriving-$n")
      val dropping = BlabberAuth.load(Accounts.config(Accounts.users))
      val keeping = BlabberAuth.load(Accounts.config(Accounts.users :+ agent(leaving) :+ agent(arriving)))
      for {
        _ <- install(BlabberAuth.load(Accounts.config(Accounts.users :+ agent(leaving)))).map(r => assert(r.isRight, s"round $n: the installation before the race"))
        go <- IO.deferred[Unit]
        both <- (go.get *> install(dropping), go.get *> install(keeping)).parTupled.start
        _ <- go.complete(())
        (dropped, kept) <- both.joinWithNever
        record <- recorded(routes)
        outcome = (dropped.isRight, kept.left.toOption.map(refusal => refusal.getClass.getSimpleName), record.get(leaving), record.get(arriving))
        droppedFirst = (true, Some("ConfigFault"), Some(true), None)
        droppedSecond = (true, None, Some(true), Some(true))
        _ = assert(outcome == droppedFirst || outcome == droppedSecond, s"round $n: $outcome is the outcome of neither order")
        // The record of the other rounds' ids is as those rounds left it.
        _ = assertEquals(record.count((id, _) => id.startsWith("leaving-")), n)
      } yield ()
    }
    (1 to Rounds).toList.traverse_(round) *> routes.reload(Accounts.config(Accounts.users)).map(r => assert(r.isRight, "an installation after the races"))
  }
}

final class MemoryDeclaredIdsSuite extends DeclaredIdsContract(MemoryLeg)
final class PostgresDeclaredIdsSuite extends DeclaredIdsContract(PostgresLeg)
final class ClickHouseDeclaredIdsSuite extends DeclaredIdsContract(blabber.support.ClickHouseLeg)
