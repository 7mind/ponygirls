package blabber.http

import blabber.api
import blabber.auth.{ChatIdentityHistory, DeclaredIds, SqlStanding}
import blabber.retrieval.SearchIndex
import blabber.storage.PostgresChatStore
import blabber.domain.{Caller, Participant}
import blabber.support.{ChatSuite, Fixtures, HeldLock, HookedStore, PostgresAdapter, ScriptedEmbedding, SearchSetup}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import ponygirls.auth.{ConnectionTransactions, IndexingPolicy, SharedAccountStorage}
import ponygirls.retrieval.CandidatePolicy
import ponygirls.runtime.JdbcDatabase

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

  /** `operation` started while another transaction holds `lock`, `meanwhile` run once the operation is about to wait for
    * it (`reached`, armed before the operation starts), then the lock released; the operation's outcome. An operation
    * that ends without reaching the lock fails the case; the holder is released on every way out. */
  private def whileHeld[A](r: Raced, lock: java.sql.Connection => Unit, reached: IO[IO[Unit]], meanwhile: IO[Unit])(operation: IO[A]): IO[A] =
    reached.flatMap { atTheLock =>
      HeldLock.resource(r.database)(lock).use(_ => operation.start.flatTap { running =>
        IO.race(atTheLock, running.join).flatMap {
          case Left(_) => meanwhile
          case Right(_) => IO.raiseError(new AssertionError("the operation ended before it waited for the held lock"))
        }.onError { case _ => running.cancel }
      }).flatMap(_.joinWithNever)
    }
  /** An archive of `room` by Root's browser session that waits for the room's lock while `meanwhile` runs. */
  private def archiveAtTheLock(r: Raced, room: String, meanwhile: IO[Unit]): IO[Reply] =
    whileHeld(r, HeldLock.row("rooms", "id", room), r.hooks.beforeLock, meanwhile)(
      r.routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest(room, true)))
  /** `operation` while the row of participant `id` is held: it reaches the row after the room's lock (when it takes one). */
  private def atTheRow[A](r: Raced, id: Long, meanwhile: IO[Unit])(operation: IO[A]): IO[A] =
    whileHeld(r, HeldLock.row("participants", "id", id), r.hooks.beforeParticipantLock, meanwhile)(operation)
  private def participants(r: Raced, room: String): IO[Vector[Participant]] = r.routes.world.store.transaction(_.participants(room))
  private def participant(r: Raced, room: String, handle: String): IO[Participant] =
    participants(r, room).map(_.find(_.handle.text == handle).getOrElse(fail(s"no participant $handle")))
  /** Every column a refused operation could have written: state, acknowledgement or read mark, last sight, activity, report. */
  private def written(p: Participant): String = s"${p.state} ${p.ackedSeq} ${p.lastSeenAt} ${p.activity} ${p.reportedAt} ${p.leftAt}"
  /** Alice's configured token removed by a reload: her token no longer authenticates. */
  private def tokenRemoved(routes: Routes): IO[Unit] =
    routes.reload(Accounts.config(Accounts.users.map(user => if (user.id == "alice") user.copy(tokens = Vector.empty) else user))).map(r => assert(r.isRight, "removed"))
  private def signedOutOf(routes: Routes, account: String): IO[Unit] =
    routes.session(account).flatMap(routes.signOut).map(reply => assert(reply.status == 200, "signed out")) *> routes.forget(account)
  /** The caller of `account`'s browser session as the live route admits it (for the socket's own effects). */
  private def browserCaller(routes: Routes, account: String): IO[Caller] =
    routes.session(account).flatMap(session => routes.accounts.callers.admit(routes.asBrowser(routes.liveRequest, session), Admission.Live)).map(_.caller)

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

  // No protected effect after a refusal: the participant's row is locked before the standing is judged, so a revocation
  // or demotion while the operation waited for that row leaves nothing behind.

  check("a pull waiting for its participant's row when its token is removed is unauthorized and writes no acknowledgement, activity or sight") { r =>
    val routes = r.routes
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.post(Accounts.Bob, "pi:b1", "for the room", room = "held").map(reply => assert(reply.status == 200, "post"))
      _ <- routes.world.time.advance(scala.concurrent.duration.FiniteDuration(1, "minute"))
      before <- participant(r, "held", "alice/api")
      reply <- atTheRow(r, before.id, tokenRemoved(routes))(routes.call("pull", Accounts.Alice, api.PullRequest.codecJson, api.PullRequest("held", "pi:a1", 1, 10, 0, api.Activity.Busy)))
      _ = assertEquals((reply.status, reply.code), (401, Some("unauthorized")))
      after <- participant(r, "held", "alice/api")
      _ = assert(written(after) == written(before), "the refused pull wrote its participant's row")
    } yield ()
  }

  check("a read mark, a sight and a leave waiting for the person's row when the session signs out are refused and write nothing") { r =>
    val routes = r.routes
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.browser("join", "alice", api.JoinRequest.codecJson, api.JoinRequest("held", "", None)).map(reply => assert(reply.status == 200, "join"))
      _ <- routes.post(Accounts.Bob, "pi:b1", "for the room", room = "held").map(reply => assert(reply.status == 200, "post"))
      _ <- routes.world.time.advance(scala.concurrent.duration.FiniteDuration(1, "minute"))
      person <- participant(r, "held", "alice/human")
      marked <- atTheRow(r, person.id, signedOutOf(routes, "alice"))(routes.browser("read-mark", "alice", api.MarkReadRequest.codecJson, api.MarkReadRequest("held", 1)))
      _ = assertEquals((marked.status, marked.code), (401, Some("unauthorized")))
      afterMark <- participant(r, "held", "alice/human")
      _ = assert(written(afterMark) == written(person), "the refused read mark wrote the person's row")
      caller <- browserCaller(routes, "alice")
      shown <- atTheRow(r, person.id, signedOutOf(routes, "alice"))(routes.world.service.shows(caller, "held").attempt)
      _ = assertEquals(shown.left.toOption.collect { case fault: blabber.domain.Fault => fault.code }, Some(blabber.domain.FaultCode.Unauthorized))
      afterSight <- participant(r, "held", "alice/human")
      _ = assert(written(afterSight) == written(person), "the refused sight wrote the person's row")
      left <- atTheRow(r, person.id, signedOutOf(routes, "alice"))(routes.browser("leave", "alice", api.LeaveRequest.codecJson, api.LeaveRequest("held")))
      _ = assertEquals((left.status, left.code), (401, Some("unauthorized")))
      afterLeave <- participant(r, "held", "alice/human")
      _ = assert(written(afterLeave) == written(person), "the refused leave wrote the person's row")
    } yield ()
  }

  check("an archive and a moderation waiting for a participant's row when the administrator is demoted are forbidden and leave nothing") { r =>
    val routes = r.routes
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "held").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.session("root")
      before <- participants(r, "held")
      bob = before.find(_.handle.text == "bob/reviewer").get
      archive <- atTheRow(r, bob.id, demoted(routes))(routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest("held", true)))
      _ = assertEquals((archive.status, archive.code), (403, Some("forbidden")))
      still <- archived(r, "held")
      _ = assertEquals(still, false)
      _ <- restored(routes)
      detach <- atTheRow(r, bob.id, demoted(routes))(routes.browser("detach", "root", api.DetachRequest.codecJson, api.DetachRequest("held", None, Some("bob/reviewer"))))
      _ = assertEquals((detach.status, detach.code), (403, Some("forbidden")))
      after <- participants(r, "held")
      _ = assert(after.map(written) == before.map(written), "the refused moderation wrote a participant's row")
    } yield ()
  }

  check("privilege before lookup after a wait: an archive or a moderation whose administrator is demoted before its transaction is forbidden for an absent room as for an existing one") { r =>
    val routes = r.routes
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "present").map(reply => assert(reply.status == 200, "attach"))
      _ <- routes.session("root")
      answers <- Vector("present", "absent").flatTraverse { room =>
        Vector(
          r.hooks.beforeTransaction(demoted(routes)) *> routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest(room, true)) <* restored(routes),
          r.hooks.beforeTransaction(demoted(routes)) *> routes.browser("detach", "root", api.DetachRequest.codecJson, api.DetachRequest(room, None, Some("bob/reviewer"))) <*
            restored(routes)
        ).sequence.map(_.map(reply => (room, reply.status, reply.code)))
      }
      _ = assertEquals(answers.map((_, status, code) => (status, code)), Vector.fill(4)((403, Some("forbidden"))))
    } yield ()
  }
}
