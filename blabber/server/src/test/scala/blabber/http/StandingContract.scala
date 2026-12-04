package blabber.http

import blabber.api
import blabber.domain.ConfigFault
import blabber.storage.SessionPull
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.Method
import ponygirls.auth.{Captured, Identified}
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig}
import scala.concurrent.duration.*

/** The caller's standing as a unit of work of the chat store judges it ([[blabber.storage.ChatReads.standing]]),
  * through the storage composition `Main` builds and the product's rule (`blabber.auth.Standing`), written once and run
  * on the in-memory composition and on PostgreSQL: each kind of credential, each way it ends, the administrator's role
  * and the authority a secret names, asked of a unit that only reads, of one that may write and of a pull. The
  * credentials are made and ended through the routes; the judgements are asked of the chat store itself. No assertion
  * shows a secret: a judgement is shown as its account, its credential's id, its display name and its role. */
abstract class StandingContract(leg: StorageLeg) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = leg.bound
  private def check(name: String)(body: Routes => IO[Unit]): Unit =
    test(s"$name [${leg.label}]") { run(leg.backend.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).use(body)) }
  private def ok(what: String)(reply: Reply): Reply = { assert(reply.status == 200, s"$what: ${reply.status} ${reply.code}"); reply }

  /** What a judgement answers of a credential that stands. */
  private final case class Stands(account: String, credential: String, displayName: String, administrator: Boolean)
  private def shown(found: Option[Identified]): Option[Stands] =
    found.map(identified => Stands(identified.captured.authority.userId, identified.captured.authority.tokenId, identified.displayName, identified.administrator))

  /** The credential of a bearer token as the routes admit it now. */
  private def token(routes: Routes, secret: String): IO[Captured] =
    routes.accounts.callers.admit(routes.request(Method.GET, "/api/v1/whoami", Some(secret), None), Admission.Identity).map(_.credential)
  /** The credential of a browser session as the routes admit it now. */
  private def browser(routes: Routes, session: Session): IO[Captured] =
    routes.accounts.callers.admit(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), session), Admission.Identity).map(_.credential)
  private def acting(routes: Routes, session: Session, path: String, body: Json): IO[Reply] =
    routes.account(Method.POST, path, Some(session.cookie), Some(body), Routes.ActorHeader -> session.actor)
  /** A token issued to `session`'s account: its id and its secret. */
  private def issue(routes: Routes, session: Session): IO[(String, String)] =
    acting(routes, session, "/tokens", Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api")))).map { reply =>
      val issued = ok("token issue")(reply).json.hcursor
      (issued.downField("token").get[String]("id").fold(_ => fail("an issued token without an id"), identity),
        issued.get[String]("secret").fold(_ => fail("an issued token without a secret"), identity))
    }
  private def revoke(routes: Routes, session: Session, id: String): IO[Unit] = acting(routes, session, s"/tokens/$id/revoke", Json.obj()).map(ok("token revocation")).void
  private def reloaded(routes: Routes, users: Vector[DeclaredUserConfig]): IO[Unit] =
    routes.reload(Accounts.config(users)).map(result => assert(result.isRight, s"a reload refused: ${result.left.toOption.map(_.getClass.getSimpleName)}"))
  private def changed(id: String)(change: DeclaredUserConfig => DeclaredUserConfig): Vector[DeclaredUserConfig] =
    Accounts.users.map(user => if (user.id == id) change(user) else user)

  private val Room = "r-standing"
  private val Session = "pi:s1"
  /** A session of CI's in the room, whose pulls ask the judgements of a pull. */
  private def attached(routes: Routes): IO[Unit] = routes.attach(Accounts.Ci, Session, "judge", room = Room).map(ok("attach")).void
  /** The judgement of `captured` asked of the chat store in each of its entries: a unit of work that only reads, one
    * that may write, and a pull (of the session of [[attached]]). They are one answer. */
  private def judged(routes: Routes, captured: Captured): IO[Option[Stands]] = for {
    reading <- routes.world.store.read(view => shown(view.standing.of(captured)))
    writing <- routes.world.store.transaction(unit => shown(unit.standing.of(captured)))
    asked = new java.util.concurrent.atomic.AtomicReference(Option.empty[Option[Stands]])
    now <- routes.world.time.now
    pulled <- routes.world.store.pull(SessionPull(Room, "ci", Session, 0, 10, now, None), standing => asked.set(Some(shown(standing.of(captured)))))
    inPull = asked.get
    _ = assert(pulled.nonEmpty, "the pull of the attached session answered")
    _ = assertEquals((writing, inPull), (reading, Some(reading)), "a unit that may write and a pull judge as a unit that only reads")
  } yield reading

  check("a configured token stands with its account's display name and without the administrator's role; removed by a reload it stands no more, and neither does the token of an account the reload disables") { routes =>
    for {
      _ <- attached(routes)
      alice <- token(routes, Accounts.Alice)
      bob <- token(routes, Accounts.Bob)
      before <- (judged(routes, alice), judged(routes, bob)).tupled
      _ = assertEquals(before, (Some(Stands("alice", "alice", "Alice", false)), Some(Stands("bob", "bob", "Bob", false))))
      _ <- reloaded(routes, changed("alice")(_.copy(tokens = Vector.empty)).map(user => if (user.id == "bob") user.copy(enabled = false) else user))
      after <- (judged(routes, alice), judged(routes, bob)).tupled
      _ = assertEquals(after, (None, None))
    } yield ()
  }

  check("an issued token stands until it is revoked, and a disabled account's issued token stands no more") { routes =>
    for {
      _ <- attached(routes)
      alice <- routes.session("alice")
      bob <- routes.session("bob")
      (aliceId, aliceSecret) <- issue(routes, alice)
      (bobId, bobSecret) <- issue(routes, bob)
      ofAlice <- token(routes, aliceSecret)
      ofBob <- token(routes, bobSecret)
      before <- (judged(routes, ofAlice), judged(routes, ofBob)).tupled
      _ = assertEquals(before, (Some(Stands("alice", aliceId, "Alice", false)), Some(Stands("bob", bobId, "Bob", false))))
      _ <- revoke(routes, alice, aliceId)
      revoked <- (judged(routes, ofAlice), judged(routes, ofBob)).tupled
      _ = assertEquals(revoked, (None, Some(Stands("bob", bobId, "Bob", false))))
      _ <- reloaded(routes, changed("bob")(_.copy(enabled = false)))
      disabled <- judged(routes, ofBob)
      _ = assertEquals(disabled, None)
    } yield ()
  }

  check("a browser session stands with its account's display name; signed out, or replaced by the sign-in that presents it, it stands no more, and the session of a disabled account neither") { routes =>
    for {
      _ <- attached(routes)
      first <- routes.signIn("alice")
      second <- routes.signIn("alice")
      bob <- routes.signIn("bob")
      ofFirst <- browser(routes, first)
      ofSecond <- browser(routes, second)
      ofBob <- browser(routes, bob)
      before <- (judged(routes, ofFirst), judged(routes, ofSecond), judged(routes, ofBob)).tupled
      _ = assertEquals(before, (Some(Stands("alice", first.credentialId, "Alice", false)), Some(Stands("alice", second.credentialId, "Alice", false)),
        Some(Stands("bob", bob.credentialId, "Bob", false))))
      _ <- routes.signOut(first).map(ok("sign-out"))
      (replacing, cookie) <- routes.login("alice", Accounts.password("alice"), previous = Some(second.cookie))
      _ = assertEquals((replacing.status, cookie.nonEmpty), (200, true))
      _ <- reloaded(routes, changed("bob")(_.copy(enabled = false)))
      after <- (judged(routes, ofFirst), judged(routes, ofSecond), judged(routes, ofBob)).tupled
      _ = assertEquals(after, (None, None, None))
    } yield ()
  }

  check("the administrator's role is a browser session's only: the account's configured and issued tokens stand without it; demoted by a reload the session stands without it, and promoted again with it") { routes =>
    for {
      _ <- attached(routes)
      root <- routes.signIn("root")
      (issuedId, issuedSecret) <- issue(routes, root)
      session <- browser(routes, root)
      configured <- token(routes, Accounts.Root)
      issued <- token(routes, issuedSecret)
      before <- (judged(routes, session), judged(routes, configured), judged(routes, issued)).tupled
      _ = assertEquals(before, (Some(Stands("root", root.credentialId, "Root", true)), Some(Stands("root", "root", "Root", false)),
        Some(Stands("root", issuedId, "Root", false))))
      _ <- reloaded(routes, changed("root")(_.copy(admin = false)))
      demoted <- (judged(routes, session), judged(routes, configured), judged(routes, issued)).tupled
      _ = assertEquals(demoted, (Some(Stands("root", root.credentialId, "Root", false)), Some(Stands("root", "root", "Root", false)),
        Some(Stands("root", issuedId, "Root", false))))
      _ <- reloaded(routes, Accounts.users)
      promoted <- judged(routes, session)
      _ = assertEquals(promoted, Some(Stands("root", root.credentialId, "Root", true)))
    } yield ()
  }

  check("a captured credential stands only while its secret names the same account and credential: the token under another id, the secret as another account's token, an issued token's secret declared as a configured token") { routes =>
    for {
      _ <- attached(routes)
      alice <- routes.session("alice")
      (issuedId, issuedSecret) <- issue(routes, alice)
      configured <- token(routes, Accounts.Alice)
      issued <- token(routes, issuedSecret)
      before <- (judged(routes, configured), judged(routes, issued)).tupled
      _ = assertEquals(before, (Some(Stands("alice", "alice", "Alice", false)), Some(Stands("alice", issuedId, "Alice", false))))
      // The same secret under another token id of the same account.
      _ <- reloaded(routes, changed("alice")(_.copy(tokens = Vector(DeclaredTokenConfig("alice-2", Accounts.tokenFile("alice-renamed", Accounts.Alice))))))
      renamed <- judged(routes, configured)
      again <- token(routes, Accounts.Alice).flatMap(judged(routes, _))
      _ = assertEquals((renamed, again), (None, Some(Stands("alice", "alice-2", "Alice", false))))
      // The same secret as a token of another account; and the issued token's secret declared as that account's too.
      moved = Accounts.users.map { user =>
        if (user.id == "alice") user.copy(tokens = Vector.empty)
        else if (user.id == "ci") user.copy(tokens = user.tokens ++ Vector(DeclaredTokenConfig("from-alice", Accounts.tokenFile("ci-from-alice", Accounts.Alice)),
          DeclaredTokenConfig("from-issued", Accounts.tokenFile("ci-from-issued", issuedSecret))))
        else user
      }
      _ <- reloaded(routes, moved)
      after <- (judged(routes, configured), judged(routes, issued)).tupled
      _ = assertEquals(after, (None, None))
      asCi <- (token(routes, Accounts.Alice).flatMap(judged(routes, _)), token(routes, issuedSecret).flatMap(judged(routes, _))).tupled
      _ = assertEquals(asCi, (Some(Stands("ci", "from-alice", "CI service", false)), Some(Stands("ci", "from-issued", "CI service", false))))
    } yield ()
  }

  check("a judgement is made anew each time it is asked, under the configuration published then: a reload between two judgements decides the second, between two units of work and inside one") { routes =>
    val refusal = ConfigFault("invalid configuration: synthetic refusal of a reload")
    for {
      _ <- attached(routes)
      root <- routes.signIn("root")
      session <- browser(routes, root)
      first <- judged(routes, session)
      _ <- reloaded(routes, changed("root")(_.copy(admin = false, displayName = "Root the second")))
      second <- judged(routes, session)
      _ = assertEquals((first, second), (Some(Stands("root", root.credentialId, "Root", true)), Some(Stands("root", root.credentialId, "Root the second", false))))
      // Inside one unit of work: a reload that cannot be loaded is published without a unit of the store, and the
      // judgement asked after it is refused with its failure, whatever the unit's earlier judgement was.
      inside <- routes.world.store.transaction { unit =>
        import cats.effect.unsafe.implicits.global
        val before = shown(unit.standing.of(session))
        val published = routes.accounts.reload(IO.raiseError(refusal)).unsafeRunSync()
        val after = scala.util.Try(shown(unit.standing.of(session)))
        (before, published, after)
      }
      _ = assertEquals(inside, (second, Left(refusal), scala.util.Failure(refusal)))
      // Repaired, a later unit judges again.
      _ <- reloaded(routes, Accounts.users)
      repaired <- judged(routes, session)
      _ = assertEquals(repaired, first)
    } yield ()
  }

  test(s"a unit of work judges its caller in itself, with no second unit of work of the store: where none can begin while one is open, an issued token's attach, post and pull and a session's join and archive are served [${leg.label}]") {
    run(leg.exclusive.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).use { routes =>
      for {
        alice <- routes.session("alice")
        (_, secret) <- issue(routes, alice)
        _ <- routes.attach(secret, "pi:i1", "issued", room = Room).map(ok("attach"))
        _ <- routes.post(secret, "pi:i1", "judged in the unit that stores it", room = Room).map(ok("post"))
        pulled <- routes.pull(secret, "pi:i1", after = 0, room = Room).map(ok("pull"))
        _ = assertEquals(pulled.as(api.PullResult.codecJson).next, 1)
        _ <- routes.browser("join", "bob", api.JoinRequest.codecJson, api.JoinRequest(Room, "", None)).map(ok("join"))
        _ <- routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest(Room, true)).map(ok("archive"))
      } yield ()
    })
  }

  /** How many pulls and how many history reads have to end beside the sign-ups before the sign-ups end, and how many
    * sign-ups are made at the least. */
  private val SignUps = 12
  /** The most sign-ups this fixture answers as the case expects. The account library admits 20 successful sign-ups an
    * hour for the whole service (`AttemptLimiter.SignupsGlobal`), by the routes' clock, which this case does not move:
    * the 20th fresh name is the 39th sign-up; the 40th would be refused 429 `rate-limited` before any unit of work. */
  private val MostSignUps = 2 * ponygirls.auth.AttemptLimiter.SignupsGlobal - 1
  /** How long the sign-ups and the chat requests may take together before the case ends as failed. Units that wait
    * for each other never end, and neither does a pull that starves; requests that are all served, but too slowly for
    * [[SignUps]] of each kind beside the sign-ups in this time, end the case here too, and it says what was reached. */
  private val Together = 30.seconds

  // A chat unit reads account rows (it judges a caller whose credential is a row) and an account unit reads chat data
  // (a sign-up asks whether chat data names its name). Where each store had a lock of its own, the two would take the
  // locks in both orders. The routes are released behind the case when it fails: units that wait for each other would
  // keep a release waiting too.
  test(s"sign-ups and chat requests at once, many times, wait for no unit of each other: every sign-up is answered by what chat data names, every chat request is served [${leg.label}]") {
    run(leg.backend.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).allocated.flatMap { (routes, release) =>
      val history = routes.call("history", _: String, api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 10, false))
      /** Requests of one kind, one after the other, until the sign-ups are done: how many, and the statuses other than 200. */
      def requests(done: IO[Boolean], request: IO[Reply], count: Int, refused: Vector[Int]): IO[(Int, Vector[Int])] = done.flatMap {
        case true => IO.pure((count, refused))
        case false => request.flatMap(reply => requests(done, request, count + 1, if (reply.status == 200) refused else refused :+ reply.status))
      }
      /** Sign-ups from the `n`-th on, one after the other, a fresh name and the taken one in turn, until `last` gives
        * for the one just answered what ends them: `answers` with the name, the status and the code of each, and that. */
      def signUpsFrom[A](n: Int, answers: Vector[(String, Int, Option[String])], last: Int => IO[Option[A]]): IO[(Vector[(String, Int, Option[String])], A)] = {
        val name = if (n % 2 == 0) "taken" else s"fresh$n"
        routes.signUp(name, s"198.51.100.$n").map(reply => answers :+ (name, reply.status, reply.code))
          .flatMap(answered => last(n).flatMap(_.fold(signUpsFrom(n + 1, answered, last))(ended => IO.pure((answered, ended)))))
      }
      val together = for {
        _ <- routes.reload(Accounts.imperative(Accounts.config(Accounts.users))).map(result => assert(result.isRight, "the configuration with imperative accounts is installed"))
        // Chat data names `taken`: a room it created, made through the chat store.
        _ <- routes.storage.chat.transaction(_.lockOrCreateRoom("r-taken", 30, "taken", Fixtures.Start)).void
        alice <- routes.session("alice")
        (_, secret) <- issue(routes, alice)
        _ <- routes.attach(secret, "pi:i1", "issued", room = Room).map(ok("attach"))
        done <- IO.ref(false)
        // How many sign-ups, pulls and history reads have ended so far.
        (signedUp, pulled, read) <- (IO.ref(0), IO.ref(0), IO.ref(0)).tupled
        // Each sign-up is two units of work of the accounts; the second asks whether chat data names the name. They go
        // on until `SignUps` pulls and `SignUps` history reads have ended beside them, `SignUps` of them at the least
        // and `MostSignUps` at the most: up to there the case compares no speed of the chat requests with the sign-ups'.
        // What ends them is read once, and is what the case asserts of: the requests that had ended by then, and none
        // that was answered afterwards.
        signUps = signUpsFrom(1, Vector.empty, n => signedUp.set(n) *> (pulled.get, read.get).mapN((pulls, histories) =>
          Option.when(n == MostSignUps || (n >= SignUps && pulls >= SignUps && histories >= SignUps))((pulls, histories)))).guarantee(done.set(true))
        // Chat units that judge an issued token: one that writes (a pull) and one that only reads (history).
        running <- (signUps, requests(done.get, routes.pull(secret, "pi:i1", after = 0, room = Room).flatTap(_ => pulled.update(_ + 1)), 0, Vector.empty),
          requests(done.get, history(secret).flatTap(_ => read.update(_ + 1)), 0, Vector.empty)).parTupled.start
        ended <- IO.race(running.joinWithNever, IO.sleep(Together))
        ((answers, beside), pulls, histories) <- ended match {
          case Left(results) => IO.pure(results)
          case Right(_) => running.cancel.start *> (signedUp.get, pulled.get, read.get).flatMapN((made, pulls, histories) => IO.raiseError(new AssertionError(
            s"sign-ups beside chat requests did not end within $Together, at $made sign-ups, $pulls pulls and $histories history reads: a unit of the " +
              s"accounts and a unit of the chat wait for each other, or the requests are too slow for $SignUps of each kind in that time")))
        }
        expected = (1 to answers.size).toVector.map(n => if (n % 2 == 0) ("taken", 409, Some("username-unavailable")) else (s"fresh$n", 200, None))
        _ = assertEquals(answers, expected)
        _ = assert(answers.size >= SignUps, s"${answers.size} sign-ups were made, fewer than $SignUps")
        _ = assertEquals((pulls._2, histories._2), (Vector.empty[Int], Vector.empty[Int]), "every chat request beside the sign-ups was served")
        _ = assert(beside._1 >= SignUps && beside._2 >= SignUps,
          s"${beside._1} pulls and ${beside._2} history reads had ended beside ${answers.size} sign-ups, the most this fixture admits")
      } yield ()
      together.attempt.flatMap {
        case Right(_) => release
        case Left(failure) => release.start *> IO.raiseError(failure)
      }
    })
  }
}

final class MemoryStandingSuite extends StandingContract(MemoryLeg)
final class PostgresStandingSuite extends StandingContract(PostgresLeg)
final class ClickHouseStandingSuite extends StandingContract(blabber.support.ClickHouseLeg)
