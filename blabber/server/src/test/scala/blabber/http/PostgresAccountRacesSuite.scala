package blabber.http

import blabber.api
import blabber.auth.{ChatIdentityHistory, DeclaredIds, SqlStanding}
import blabber.retrieval.SearchIndex
import blabber.storage.PostgresChatStore
import blabber.support.{ChatSuite, Fixtures, HookedStore, PostgresAdapter, ScriptedEmbedding, SearchSetup}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import ponygirls.auth.{ConnectionTransactions, IndexingPolicy, SharedAccountStorage}
import ponygirls.retrieval.CandidatePolicy
import ponygirls.runtime.JdbcDatabase
import scala.util.Using

/** The caller's standing and role are read in the transaction that performs the protected effect or read, after its
  * waits (design 4.8, 8.3): with the real account wiring on the owned database, an administrator demoted or signed out
  * while an archive waits for the room's lock, or while a search waits for its query vector or between the vector and
  * the transaction that reads the page, is refused, and nothing is archived or read. Barriers, never polling: the store
  * says when the archive reached the lock, the scripted endpoint runs a step during the embedding wait. */
final class PostgresAccountRacesSuite extends ChatSuite {
  private val index = SearchIndex.create(Fixtures.Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults)
  private final class Raced(val routes: Routes, val hooks: HookedStore, val database: JdbcDatabase, val embedding: ScriptedEmbedding)
  private def check(name: String)(body: Raced => IO[Unit]): Unit = test(name)(run((for {
    database <- PostgresAdapter.database(PostgresAdapter.config).evalTap(SearchIndex.initialize(_, index))
    storage = new SharedAccountStorage(ConnectionTransactions.jdbc(database), (c, fingerprints) => new ChatIdentityHistory(c, fingerprints))
    hooks = new HookedStore(new PostgresChatStore(database, index))
    embedding = new ScriptedEmbedding
    routes <- Routes.create(Fixtures.limits, hooks, Fixtures.live,
      _ => AccountBackend(storage, new DeclaredIds(_ => IO.unit).installation(storage), (_, current) => new SqlStanding(current)), told = true,
      SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Fixtures.Projection))
  } yield new Raced(routes, hooks, database, embedding)).use(body)))

  private def demoted(routes: Routes): IO[Unit] =
    routes.reload(Accounts.config(Accounts.users.map(user => if (user.id == "root") user.copy(admin = false) else user))).map(r => assert(r.isRight, "demoted"))
  private def restored(routes: Routes): IO[Unit] = routes.reload(Accounts.config(Accounts.users)).map(r => assert(r.isRight, "restored"))
  private def signedOut(routes: Routes): IO[Unit] =
    routes.session("root").flatMap(routes.signOut).map(reply => assert(reply.status == 200, "signed out")) *> routes.forget("root")
  private def archived(r: Raced, room: String): IO[Boolean] = r.routes.world.store.transaction(_.room(room).exists(_.archived.nonEmpty))

  /** An archive of `room` by Root's browser session that waits for the room's lock, which another transaction holds,
    * while `meanwhile` runs; then the lock is released. The archive's answer. */
  private def archiveAtTheLock(r: Raced, room: String, meanwhile: IO[Unit]): IO[Reply] = {
    val held = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    for {
      holder <- r.database.transaction { c =>
        Using.resource(c.prepareStatement("SELECT id FROM rooms WHERE id = ? FOR UPDATE")) { s => s.setString(1, room); s.executeQuery().close() }
        held.countDown()
        release.await()
      }.start
      _ <- IO.blocking(held.await())
      atTheLock <- r.hooks.beforeLock
      archiving <- r.routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest(room, true)).start
      _ <- atTheLock
      _ <- meanwhile
      _ = release.countDown()
      _ <- holder.joinWithNever
      reply <- archiving.joinWithNever
    } yield reply
  }

  check("an administrator demoted while its archive waits for the room's lock is refused when it holds the lock; the room is not archived") { r =>
    for {
      _ <- r.routes.attach(Accounts.Alice, "pi:a1", "api", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- r.routes.session("root")
      reply <- archiveAtTheLock(r, "held", demoted(r.routes))
      _ = assertEquals((reply.status, reply.code), (403, Some("forbidden")))
      still <- archived(r, "held")
      _ = assertEquals(still, false)
      // The control: with the role in place the same archive goes through.
      _ <- restored(r.routes)
      done <- archiveAtTheLock(r, "held", IO.unit)
      _ = assertEquals(done.status, 200)
      now <- archived(r, "held")
      _ = assertEquals(now, true)
    } yield ()
  }

  check("an administrator signed out while its archive waits for the room's lock is unauthorized when it holds the lock; the room is not archived") { r =>
    for {
      _ <- r.routes.attach(Accounts.Alice, "pi:a1", "api", room = "held").map(reply => assert(reply.status == 200, "attach"))
      root <- r.routes.session("root")
      reply <- archiveAtTheLock(r, "held", r.routes.signOut(root).map(out => assert(out.status == 200, "signed out")))
      _ = assertEquals((reply.status, reply.code), (401, Some("unauthorized")))
      still <- archived(r, "held")
      _ = assertEquals(still, false)
    } yield ()
  }

  /** Root's browser asks a room it is no member of for others' direct messages by meaning. */
  private def search(r: Raced): IO[Reply] = r.routes.browser("search", "root", api.SearchRequest.codecJson,
    api.SearchRequest("kestrel", api.SearchMode.Semantic, Some("secret"), None, None, false, true, 0, 10))

  check("search: an administrator demoted or signed out during the embedding wait, or between the query vector and the page's transaction, reads nothing") { r =>
    val routes = r.routes
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "secret").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "secret").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.post(Accounts.Alice, "pi:a1", "kestrel between alice and bob", to = List("bob/reviewer"), room = "secret").map(reply => assert(reply.status == 200, "post"))
      control <- search(r)
      _ = assertEquals(control.status, 200)
      // During the embedding wait.
      _ = r.embedding.beforeQuery.set(demoted(routes))
      duringDemotion <- search(r)
      _ = r.embedding.beforeQuery.set(IO.unit)
      _ <- restored(routes)
      _ = r.embedding.beforeQuery.set(signedOut(routes))
      duringSignOut <- search(r)
      _ = r.embedding.beforeQuery.set(IO.unit)
      // Between the query vector and the transaction that reads the page: the step runs before that transaction starts.
      _ = r.embedding.beforeQuery.set(r.hooks.beforeTransaction(demoted(routes)))
      betweenDemotion <- search(r)
      _ = r.embedding.beforeQuery.set(IO.unit)
      _ <- restored(routes)
      _ = r.embedding.beforeQuery.set(r.hooks.beforeTransaction(signedOut(routes)))
      betweenSignOut <- search(r)
      _ = r.embedding.beforeQuery.set(IO.unit)
      _ = assertEquals(Vector(duringDemotion, duringSignOut, betweenDemotion, betweenSignOut).map(reply => (reply.status, reply.code)),
        Vector((404, Some("not-found")), (401, Some("unauthorized")), (404, Some("not-found")), (401, Some("unauthorized"))))
    } yield ()
  }
}
