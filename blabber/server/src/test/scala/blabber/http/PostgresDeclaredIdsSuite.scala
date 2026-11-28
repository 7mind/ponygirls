package blabber.http

import blabber.auth.{ChatIdentityHistory, DeclaredIds, SqlStanding}
import blabber.domain.ConfigFault
import blabber.support.{ChatSuite, Fixtures, PostgresAdapter}
import cats.effect.{IO, Ref, Resource}
import java.sql.Connection
import ponygirls.auth.{ConnectionTransactions, SharedAccountStorage}
import ponygirls.auth.boundary.DeclaredTokenConfig
import ponygirls.runtime.JdbcDatabase
import scala.util.Using

/** A declared id names one principal for the life of the instance (design 4.3): the table `declared_ids` in the
  * installing transaction of every start and reload, on the owned database. */
final class PostgresDeclaredIdsSuite extends ChatSuite {
  private final class Installed(val routes: Routes, val database: JdbcDatabase, val notices: Ref[IO, Vector[String]])
  private def check(name: String)(body: Installed => IO[Unit]): Unit = test(name)(run((for {
    database <- PostgresAdapter.database(PostgresAdapter.config)
    notices <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
    storage = new SharedAccountStorage(ConnectionTransactions.jdbc(database), (c, fingerprints) => new ChatIdentityHistory(c, fingerprints))
    routes <- Routes.create(Fixtures.limits, PostgresAdapter.chatStore(database), Fixtures.live,
      _ => AccountBackend(storage, new DeclaredIds(line => notices.update(_ :+ line)).installation(storage), (_, current) => new SqlStanding(current)), told = true)
  } yield new Installed(routes, database, notices)).use(body)))

  private def recorded(database: JdbcDatabase): IO[Map[String, Boolean]] = database.transaction { c =>
    Using.resource(c.prepareStatement("SELECT id, removed_at IS NOT NULL FROM declared_ids")) { s =>
      Using.resource(s.executeQuery())(r => Iterator.continually(r).takeWhile(_.next()).map(row => row.getString(1) -> row.getBoolean(2)).toMap)
    }
  }
  private def sql(database: JdbcDatabase, statement: String): IO[Unit] = database.transaction((c: Connection) => Using.resource(c.createStatement())(_.execute(statement))).void
  private def refusal(result: Either[Throwable, ?]): String = result match {
    case Left(fault: ConfigFault) => fault.message
    case other => fail(s"expected a refused installation, got ${other.map(_ => "an installed one")}")
  }

  check("the start records every declared id; a reload that drops one records it as removed and its credentials end") { w =>
    for {
      started <- recorded(w.database)
      _ = assertEquals(started, Map("alice" -> false, "bob" -> false, "root" -> false, "ci" -> false, "mallory" -> false))
      dropped <- w.routes.reload(Accounts.config(Accounts.users.filterNot(_.id == "alice")))
      _ = assert(dropped.isRight)
      after <- recorded(w.database)
      _ = assertEquals(after("alice"), true)
      token <- w.routes.get("/api/v1/whoami", Some(Accounts.Alice))
      _ = assertEquals(token.status, 401)
    } yield ()
  }

  check("a removed id declared again is refused, every request refused until repaired, and nothing written; with reinstatedIds it returns, and that is logged") { w =>
    for {
      _ <- w.routes.reload(Accounts.config(Accounts.users.filterNot(_.id == "alice"))).map(r => assert(r.isRight))
      before <- recorded(w.database)
      back <- w.routes.reload(Accounts.config(Accounts.users))
      _ = assertEquals(refusal(back), "invalid configuration: auth.users (declared ids that were removed or own chat data return only through auth.reinstatedIds: alice)")
      unchanged <- recorded(w.database)
      _ = assertEquals(unchanged, before)
      refused <- w.routes.get("/api/v1/whoami", Some(Accounts.Bob))
      _ = assertEquals((refused.status, refused.failure.code), (503, "unavailable"))
      reinstated <- w.routes.reload(Accounts.config(Accounts.users, reinstated = Vector("alice")))
      _ = assert(reinstated.isRight)
      now <- recorded(w.database)
      _ = assertEquals(now("alice"), false)
      token <- w.routes.get("/api/v1/whoami", Some(Accounts.Alice))
      _ = assertEquals(token.status, 200)
      notices <- w.notices.get
      _ = assertEquals(notices.filter(_.contains("reinstated")), Vector("accounts: declared id alice reinstated (auth.reinstatedIds)"))
      // Listed again with the id present, nothing more is reinstated or logged.
      _ <- w.routes.reload(Accounts.config(Accounts.users, reinstated = Vector("alice"))).map(r => assert(r.isRight))
      again <- w.notices.get
      _ = assertEquals(again.count(_.contains("reinstated")), 1)
    } yield ()
  }

  check("an id new to the table that already owns chat data is refused unless reinstated; a rotation of a present id is free") { w =>
    val newcomer = Accounts.agent("newcomer", "Newcomer", Accounts.Unknown, enabled = true)
    for {
      _ <- sql(w.database, "INSERT INTO rooms(id, topic, retention_days, last_seq, created_by, created_at) VALUES ('left-behind', '', 30, 0, 'newcomer', now())")
      refused <- w.routes.reload(Accounts.config(Accounts.users :+ newcomer))
      _ = assert(refusal(refused).endsWith("newcomer)"), refusal(refused))
      _ <- w.routes.reload(Accounts.config(Accounts.users :+ newcomer, reinstated = Vector("newcomer"))).map(r => assert(r.isRight))
      // A new token and another display name keep the id and the principal.
      fresh = blabber.support.Credentials.create().token()
      rotated = Accounts.users.map(user => if (user.id == "bob")
        user.copy(displayName = "Robert", tokens = Vector(DeclaredTokenConfig("bob-2", Accounts.tokenFile("bob-rotated", fresh)))) else user)
      _ <- w.routes.reload(Accounts.config(rotated :+ newcomer, reinstated = Vector("newcomer"))).map(r => assert(r.isRight, r.left.toOption.map(_.getMessage)))
      ids <- recorded(w.database)
      _ = assertEquals((ids("bob"), ids("newcomer")), (false, false))
      old <- w.routes.get("/api/v1/whoami", Some(Accounts.Bob))
      renewed <- w.routes.get("/api/v1/whoami", Some(fresh))
      _ = assertEquals((old.status, renewed.status, renewed.as(blabber.api.Identity.codecJson).displayName), (401, 200, "Robert"))
    } yield ()
  }
}
