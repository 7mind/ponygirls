package chronicle

import cats.effect.{IO,Ref}
import ponygirls.runtime.CheckedIO
import cats.effect.unsafe.IORuntime
import distage.ModuleDef
import izumi.distage.testkit.model.TestConfig
import ponygirls.storage.Store
import cats.syntax.all.*
import scala.concurrent.duration.*
import chronicle.api.*
import java.util.UUID

trait RunAuthorizationFixture {
  def authorization: RunAuthorization
  def identity: Identity
  def revokeSession(): IO[Unit]
  def revokeSharing(): IO[Unit]
  def restoreSharing(): IO[Unit]
  def truncateSharing(): IO[Unit]
  def disableReader(): IO[Unit]
  def purgeSource(): IO[Unit]
  def updateSource(): IO[Unit]
}

private[chronicle] trait RunAuthorizationCases {
  def run(f: RunAuthorizationFixture => IO[Unit]): Unit
}

abstract class RunAuthorizationContract(choice: Store.AxisChoiceDef) extends ChronicleStoreSpec(choice) {
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[MemoryAuthorizationCases].tagged(Store.Memory)
      make[PostgresAuthorizationCases].tagged(Store.Postgres)
      make[RunAuthorizationCases].tagged(Store.Memory).from((cases: MemoryAuthorizationCases) => cases)
      make[RunAuthorizationCases].tagged(Store.Postgres).from((cases: PostgresAuthorizationCases) => cases)
      make[RunAuthorizationCases].tagged(Store.Mongo).from[storage.mongodb.MongoAuthorizationCases]
      make[RunAuthorizationCases].tagged(Store.ClickHouse).from[storage.clickhouse.ClickHouseAuthorizationCases]
    })
  }
  private def authorizationCase(name: String)(body: RunAuthorizationFixture => IO[Unit]): Unit = name in {
    (cases: RunAuthorizationCases) => scoped(defaultBound)(cases.run(body))
  }

  authorizationCase("BG/GoodCommunication: captured authority is rechecked without retaining an original browser secret") { f =>
    for {
      stamp <- f.authorization.capture(f.identity)
      current <- f.authorization.verify(stamp)
      _ <- IO {
        assertEquals(current.user.id,f.identity.user.id)
        assert(!stamp.toString.contains(f.identity.credentialHash))
      }
    } yield ()
  }
  authorizationCase("BG/GoodCommunication: new source data does not revoke immutable prior views") { f =>
    for {
      stamp <- f.authorization.capture(f.identity)
      _ <- f.updateSource()
      current <- f.authorization.verify(stamp)
      _ <- IO(assertEquals(current.user.id,f.identity.user.id))
    } yield ()
  }
  List[(String,RunAuthorizationFixture => IO[Unit])](
    "session revocation" -> (_.revokeSession()),
    "sharing revocation" -> (_.revokeSharing()),
    "sharing truncation" -> (_.truncateSharing()),
    "disabled reader" -> (_.disableReader()),
    "source purge" -> (_.purgeSource())
  ).foreach { case (label,change) =>
    authorizationCase(s"BG/GoodCommunication: $label invalidates previously captured run authority") { f =>
      for {
        stamp <- f.authorization.capture(f.identity)
        _ <- change(f)
        outcome <- f.authorization.verify(stamp).attempt
        _ <- IO(outcome match {
          case Left(error: DomainError) => assert(Set("unauthorized","authorization-changed").contains(error.code))
          case other => fail(s"expected authority invalidation, obtained ${other.map(_ => "accepted").left.map(_.getClass.getName)}")
        })
      } yield ()
    }
  }
  authorizationCase("BG/GoodCommunication: restoring sharing cannot revive a superseded authority stamp") { f =>
    for {
      stamp <- f.authorization.capture(f.identity)
      _ <- f.revokeSharing()
      _ <- f.restoreSharing()
      fresh <- f.authorization.capture(f.identity)
      _ <- f.authorization.verify(fresh)
      old <- f.authorization.verify(stamp).attempt
      _ <- IO(old match {
        case Left(error: DomainError) => assertEquals(error.code,"authorization-changed")
        case _ => fail("obsolete authority revived after sharing returned to its prior state")
      })
    } yield ()
  }
  authorizationCase("BG/GoodCommunication: a superseded snapshot invalidates both an awaited read and a maintenance check, but a fresh snapshot does not") { f =>
    val graph=McpRunModule ++ new ModuleDef { make[RunAuthorization].fromValue(f.authorization) }
    ChronicleInjector().produceGet[McpRunAuthorization[CheckedIO]](graph).use { service =>
      for {
        erased <- Ref.of[IO,Set[String]](Set.empty)
        captured <- service.capture(f.identity).flatMap(IO.fromEither)
        _ <- f.revokeSharing()
        _ <- f.restoreSharing()
        fresh <- service.capture(f.identity).flatMap(IO.fromEither)
        accepted <- service.verify(fresh)(erased.update(_ + "fresh read").as(Right(())))
        _ <- service.retain(fresh)(erased.update(_ + "fresh maintenance").as(Right(())))
        denied <- service.verify(captured)(erased.update(_ + "old read").as(Right(())))
        _ <- service.retain(captured)(erased.update(_ + "old maintenance").as(Right(())))
        invalidated <- erased.get
        _ <- IO {
          assertEquals(accepted.map(_.user.id),Right(f.identity.user.id))
          assert(denied.left.exists { case refusal: DomainError => refusal.code=="authorization-changed"; case _ => false })
          assertEquals(invalidated,Set("old read","old maintenance"))
        }
      } yield ()
    }
  }
  authorizationCase("BG/GoodCommunication: browser and Read scopes are prerequisites") { f =>
    val identities=List(f.identity.copy(browser=false),f.identity.copy(user=f.identity.user.copy(scopes=Nil)))
    IO.traverse(identities)(i => f.authorization.capture(i).attempt).flatMap { outcomes => IO {
      outcomes.foreach {
        case Left(error: DomainError) => assertEquals(error.code,"forbidden")
        case _ => fail("unauthorized capture accepted")
      }
    }}
  }
}

private object MemoryAuthorizationCases {
  /** What this leg arranges for a case: the contract's fixture and, for the cases of this leg alone, what the fixture
    * is over: the store, the `Auth` of the process, and the source of `a` that `b` reads. */
  final case class Arranged(fixture: RunAuthorizationFixture,store: MemoryStore,auth: Auth,source: UUID)
}

/** The in-memory leg: the contract's cases on the in-memory store (MemoryStore) with its own run authority
  * (MemoryRunAuthorization), arranged as PostgreSQL's leg arranges them, by the store's ports and hooks: the reader's
  * session is made by a sign-in of a process's `Auth` over the store and ended by its sign-out; sharing is the store's;
  * the purge of the source is the owner's mutation, made through that `Auth` by a session of the owner's that the
  * purge itself signs in (Auth.mutate, Operation.Purge; [[OwnerMutations]]). One change is arranged otherwise than
  * on PostgreSQL, by a hook of the store: a sharing emptied whole (MemoryStore.revokeAllSharing; PostgreSQL's leg
  * truncates its table of members).
  *
  * Three cases are this leg's alone, for what the shared contract cannot tell on this store.
  *
  *  - One state. The shared cases run on one thread: nothing can take effect between a capture's re-check and its reading of
  *    the epoch, so they pass as well for a capture that reads the epoch outside the lock of its re-check. The first
  *    case lets a sign-out of the captured session arrive exactly there.
  *  - The session, judged at a verification. Whatever ends a session through this store's ports advances the security
  *    epoch in the same unit, and so does a user's disabling; no port sets a session's end, so no session ends here
  *    by time alone (PostgreSQL's leg plants such an end). So every stamp that the shared cases expect refused has a moved
  *    epoch, and they take either refusal: they pass as well for a verification that compares the epochs and judges
  *    no session. The second case names the refusal, and verifies a stamp of the ended session that carries the
  *    epoch as it stands.
  *  - Every membership. The shared cases arrange one, so their case of a sharing emptied whole passes as well when one
  *    membership goes and the others stay. The third case shares the source with two readers, and holds that a
  *    sharing which holds nothing, emptied again, supersedes no stamp. */
private final class MemoryAuthorizationCases(runtime: IORuntime) extends RunAuthorizationCases with org.scalatest.Assertions {
  import MemoryAuthorizationCases.Arranged
  def run(f: RunAuthorizationFixture => IO[Unit]): Unit = arranged(leg => f(leg.fixture))
  def arranged(f: Arranged => IO[Unit]): Unit = {
    val store=new MemoryStore(Fixtures.config())
    val auth=store.auth(store.config)
    val archive=store.archive
    val original=Fixtures.snapshot()
    val source=archive.ingest("a",original)
    assert(archive.publish(archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get,Nil))
    store.share("a","b")
    val reader=auth.browser(Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2)
    assertResult("a")(archive.session("b",source.sessionId).ownerId)
    val authority=store.authorization(auth)
    val fixture=new RunAuthorizationFixture {
      def authorization: RunAuthorization = authority
      def identity: Identity = reader
      def revokeSession(): IO[Unit] = IO.blocking(auth.logout(reader))
      def revokeSharing(): IO[Unit] = IO.blocking(store.revokeSharing("a","b"))
      def restoreSharing(): IO[Unit] = IO.blocking(store.share("a","b"))
      // Every membership at once, by the store's hook: no port removes them so.
      def truncateSharing(): IO[Unit] = IO.blocking(store.revokeAllSharing())
      def disableReader(): IO[Unit] = IO.blocking(store.disable("b"))
      // The owner's session is made here, where the mutation needs it: no other case of this leg has one.
      def purgeSource(): IO[Unit] = IO.blocking {
        val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
        auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.Purge(source.sessionId))); ()
      }
      def updateSource(): IO[Unit] = IO.blocking {
        archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(title="new synthetic head"))); ()
      }
    }
    f(Arranged(fixture,store,auth,source.sessionId)).unsafeRunSync()(using runtime)
  }
}

final class DummyRunAuthorizationTest extends RunAuthorizationContract(Store.Memory) {
  private def arranged(name: String)(body: MemoryAuthorizationCases.Arranged => IO[Unit]): Unit = name in {
    (cases: MemoryAuthorizationCases) => scoped(defaultBound)(cases.arranged(body))
  }
  private def outcome(verified: Either[Throwable,Identity]): String = verified match { case Right(identity) => s"accepted ${identity.user.id}"; case Left(refusal: DomainError) => refusal.code; case Left(other) => other.getClass.getName }

  arranged("in memory a capture answers its identity and the epoch of one state: a sign-out of the session that arrives when the capture has judged the session and has not yet read the epoch waits for the capture, which answers the epoch of the state it judged the session in; then the sign-out takes effect and the stamp is refused unauthorized") { leg =>
    import leg.{auth,store}
    val reader=leg.fixture.identity
    val arrived=new java.util.concurrent.atomic.AtomicReference(Option.empty[scala.util.Try[Arrival[Unit]]])
    // The store's epochs, with the first reading of the security epoch observed: it is the capture's, which reads the
    // epoch after its re-check. There the sign-out is started on a thread of its own, and seen to wait or not.
    val observed=new AccessEpochs {
      def security(): Long = {
        if(arrived.get.isEmpty) arrived.set(Some(scala.util.Try(store.arriving(auth.logout(reader)))))
        store.epochs.security()
      }
      def indexing(): Long = store.epochs.indexing()
    }
    val authority=store.authorization(auth,observed)
    for {
      judged <- IO.blocking(store.epochs.security())
      stamp <- authority.capture(reader)
      arrival <- IO(arrived.get.getOrElse(fail("the capture read no security epoch")))
      _ <- IO {
        assertEquals(stamp.revision,judged,"the epoch of the stamp is the epoch of the state in which the capture judged the session live")
        assert(arrival.isSuccess,s"the sign-out waits for the capture: ${arrival.failed.map(_.getMessage).getOrElse("")}")
      }
      _ <- IO.blocking(arrival.get.outcome)
      after <- IO.blocking(store.epochs.security())
      refused <- authority.verify(stamp).attempt
      _ <- IO {
        assert(after>judged,"the sign-out took effect once the capture had answered")
        assertEquals(outcome(refused),"unauthorized")
      }
    } yield ()
  }
  arranged("in memory a stamp whose session has ended is refused unauthorized whatever its epoch: the stamp captured before the sign-out, whose epoch the sign-out moved, and a stamp of that session with the epoch as it stands; a stamp of another session captured before that sign-out is refused authorization-changed, and a fresh one is accepted") { leg =>
    import leg.{auth,fixture as f,store}
    val another=auth.browser(Fixtures.signIn(auth,LoginRequest("c","synthetic"))._2)
    for {
      stamp <- f.authorization.capture(f.identity)
      live <- f.authorization.capture(another)
      _ <- f.revokeSession()
      ended <- f.authorization.verify(stamp).attempt
      standing <- IO.blocking(store.epochs.security())
      current <- f.authorization.verify(RunAuthority(stamp.identity,standing)).attempt
      superseded <- f.authorization.verify(live).attempt
      fresh <- f.authorization.capture(another)
      accepted <- f.authorization.verify(fresh).attempt
      _ <- IO {
        assert(standing>stamp.revision,"the sign-out moved the security epoch")
        assertEquals(outcome(ended),"unauthorized","the stamp captured before the sign-out")
        assertEquals(outcome(current),"unauthorized","a stamp of the ended session with the epoch as it stands")
        assertEquals((fresh.revision,outcome(superseded),outcome(accepted)),(standing,"authorization-changed","accepted c"))
      }
    } yield ()
  }
  arranged("in memory a sharing emptied whole ends the read of every reader and supersedes each reader's stamp; emptied again, when it holds nothing, it supersedes no stamp") { leg =>
    import leg.{auth,fixture as f,source,store}
    // The fixture shares the source of `a` with `b`; here with `c` as well.
    store.share("a","c")
    val second=auth.browser(Fixtures.signIn(auth,LoginRequest("c","synthetic"))._2)
    def reads: IO[List[Boolean]] = IO.blocking(List("b","c").map(reader => AccountFixtures.refusal(store.archive.session(reader,source)).isEmpty))
    for {
      stamps <- List(f.identity,second).traverse(f.authorization.capture)
      before <- reads
      _ <- f.truncateSharing()
      after <- reads
      superseded <- stamps.traverse(stamp => f.authorization.verify(stamp).attempt)
      fresh <- f.authorization.capture(f.identity)
      _ <- f.truncateSharing()
      kept <- f.authorization.verify(fresh).attempt
      _ <- IO {
        assertEquals((before,after),(List(true,true),List(false,false)),"each reader's read of the source, before and after")
        assertEquals(superseded.map(outcome),List("authorization-changed","authorization-changed"))
        assertEquals(outcome(kept),"accepted b","a stamp captured before a sharing that holds nothing is emptied")
      }
    } yield ()
  }
}

private final class PostgresAuthorizationCases(runtime: IORuntime) extends RunAuthorizationCases with org.scalatest.Assertions {
  def run(f: RunAuthorizationFixture => IO[Unit]): Unit = withDatabaseFixture((fixture,_) => f(fixture))
  def withDatabaseFixture(f: (RunAuthorizationFixture,Database) => IO[Unit]): Unit = PostgresAdapter.database(Fixtures.config()) { store =>
    val config=store.config; val db=store.db
    val auth=new Auth(db,config)
    val archive=store.postgres
    val original=Fixtures.snapshot()
    val source=archive.ingest("a",original)
    assert(archive.publish(archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get,Nil))
    store.share("a","b")
    val reader=auth.browser(Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2)
    val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    assertResult("a")(archive.session("b",source.sessionId).ownerId)
    val authority=new PostgresRunAuthorization(db,auth)
    val fixture=new RunAuthorizationFixture {
      def authorization: RunAuthorization = authority
      def identity: Identity = reader
      def revokeSession(): IO[Unit] = IO.blocking(auth.logout(reader))
      def revokeSharing(): IO[Unit] = IO.blocking(store.revokeSharing("a","b"))
      def restoreSharing(): IO[Unit] = IO.blocking(store.share("a","b"))
      // The statement trigger's path: PostgreSQL only.
      def truncateSharing(): IO[Unit] = IO.blocking(db.transaction { c =>
        Sql.exec(c,"TRUNCATE ch_members"); ()
      })
      def disableReader(): IO[Unit] = IO.blocking(store.disable("b"))
      def purgeSource(): IO[Unit] = IO.blocking {
        auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.Purge(source.sessionId))); ()
      }
      def updateSource(): IO[Unit] = IO.blocking {
        archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(title="new synthetic head"))); ()
      }
    }
    f(fixture,db).unsafeRunSync()(using runtime)
  }
}

final class PostgresRunAuthorizationTest extends RunAuthorizationContract(Store.Postgres) {
  private def withDatabaseFixture(name: String)(body: (RunAuthorizationFixture,Database) => IO[Unit]): Unit = name in {
    (cases: PostgresAuthorizationCases) => scoped(defaultBound)(cases.withDatabaseFixture(body))
  }

  withDatabaseFixture("GoodCommunication: ordinary database startup registers the authorization epoch migration") { (_,db) =>
    IO.blocking(db.transaction { c =>
      assert(SecurityEpoch.current(c)>=0L)
      List(9,14).foreach(version => assertEquals(Sql.one(c,"SELECT version FROM ch_schema_migrations WHERE version=?",version)(_.getInt(1)),Some(version)))
    })
  }

  List("hash change","owner change","expiry reduction","expired revival").foreach { change =>
    withDatabaseFixture(s"BG GoodCommunication specified: $change on an unrelated session invalidates captured authority") { (f,db) =>
      val hash=Wire.hash(Wire.secret())
      for {
        _ <- IO.blocking(db.transaction { c =>
          val lifetime=if(change=="expired revival") "-interval '1 second'" else "+interval '1 day'"
          Fixtures.plantSession(c,"a",hash,s"clock_timestamp()$lifetime")
        })
        stamp <- f.authorization.capture(f.identity)
        _ <- IO.blocking(db.transaction { c => change match {
          case "hash change" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET digest=? WHERE digest=?",Wire.hash(Wire.secret()),hash)
          case "owner change" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET owner=? WHERE digest=?","c",hash)
          case "expiry reduction" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '1 hour' WHERE digest=?",hash)
          case "expired revival" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '1 day' WHERE digest=?",hash)
        }})
        rejected <- f.authorization.verify(stamp).attempt
        _ <- IO(rejected match {
          case Left(error: DomainError) => assertEquals(error.code,"authorization-changed")
          case _ => fail("security-relevant session update failed to invalidate unrelated authority")
        })
        fresh <- f.authorization.capture(f.identity)
        _ <- f.authorization.verify(fresh)
      } yield ()
    }
  }

  // Pinned before the credential store's move (slice C1; row 9 of section 3 of its design). The deletion of a session, and of
  // what the account operations here do that alone, advances the security epoch: by one for each deleted row, inside the
  // deleting transaction (034_shared_sessions.sql: `CREATE TRIGGER ch_security_sessions AFTER DELETE ON
  // ponygirls_account_sessions FOR EACH ROW EXECUTE FUNCTION ch_advance_security_epoch()`; before the sessions moved, the
  // same trigger on ch_sessions). A sign-out is one deletion (Auth.logout: the library's `DELETE FROM
  // ponygirls_account_sessions WHERE digest=?`). A configured user's sign-in inserts a row, a renewal locks and reads one,
  // and a mint and a revocation write the tokens' table (`ponygirls_account_tokens` since the tokens moved), which has no
  // trigger.
  withDatabaseFixture("a session's deletion alone advances the security epoch: the sign-out of an unrelated session by one, which invalidates captured authority; a statement by one for each row it deletes, inside its transaction; a sign-in, a renewal, a mint, a revocation and a token list by nothing") { (f,db) =>
    val auth=new Auth(db,Fixtures.config())
    def epoch(): Long = db.transaction(SecurityEpoch.current)
    def outcome(verified: Either[Throwable,Identity]): String = verified match { case Right(identity) => s"accepted ${identity.user.id}"; case Left(refusal: DomainError) => refusal.code; case Left(other) => other.getClass.getName }
    for {
      start <- IO.blocking(epoch())
      secret <- IO.blocking(Fixtures.signIn(auth,LoginRequest("c","synthetic"))._2)
      unrelated <- IO.blocking(auth.browser(secret))
      _ <- IO.blocking {
        auth.refreshBrowser(secret)
        val minted=auth.mutate(unrelated,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))).asInstanceOf[Result.Token].result
        auth.mutate(unrelated,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(minted.token.id)))
        auth.tokens(unrelated)
      }
      quiet <- IO.blocking(epoch())
      stamp <- f.authorization.capture(f.identity)
      before <- f.authorization.verify(stamp).attempt
      _ <- IO.blocking(auth.logout(unrelated))
      after <- IO.blocking(epoch())
      rejected <- f.authorization.verify(stamp).attempt
      fresh <- f.authorization.capture(f.identity)
      accepted <- f.authorization.verify(fresh).attempt
      // Two more sessions of that user, deleted by one statement; then the same statement, which deletes none.
      rows <- IO.blocking {
        List.fill(2)(Fixtures.signIn(auth,LoginRequest("c","synthetic")))
        db.transaction { c =>
          val first=SecurityEpoch.current(c)
          val deleted=Sql.exec(c,"DELETE FROM ponygirls_account_sessions WHERE owner='c'")
          val second=SecurityEpoch.current(c)
          val none=Sql.exec(c,"DELETE FROM ponygirls_account_sessions WHERE owner='c'")
          (deleted,second-first,none,SecurityEpoch.current(c)-second)
        }
      }
      _ <- IO {
        assertEquals(quiet,start,"a sign-in, a renewal, a mint, a revocation and a token list")
        assertEquals(outcome(before),"accepted b")
        assertEquals(after,quiet+1,"the sign-out of an unrelated session")
        assertEquals(List(outcome(rejected),outcome(accepted)),List("authorization-changed","accepted b"))
        assertEquals(rows,(2,2L,0,0L),"rows deleted and the epoch's advance, for a statement that deletes two sessions and for one that deletes none")
      }
    } yield ()
  }

  withDatabaseFixture("GoodCommunication: natural session expiry is checked even when the security epoch is unchanged") { (f,db) =>
    for {
      _ <- IO.blocking(db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=now()+interval '500 milliseconds' WHERE digest=?",f.identity.credentialHash)))
      stamp <- f.authorization.capture(f.identity)
      _ <- IO.sleep(600.millis)
      unchanged <- IO.blocking(db.transaction(SecurityEpoch.current))
      expired <- f.authorization.verify(stamp).attempt
      _ <- IO {
        assertEquals(unchanged,stamp.revision)
        expired match {
          case Left(error: DomainError) => assertEquals(error.code,"unauthorized")
          case _ => fail("expired browser authority accepted")
        }
      }
    } yield ()
  }

  withDatabaseFixture("GoodCommunication: reassigning a stored session hash cannot change a run's principal") { (f,db) =>
    for {
      _ <- IO.blocking(db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET owner=? WHERE digest=?","c",f.identity.credentialHash)))
      result <- f.authorization.capture(f.identity).attempt
      _ <- IO(result match {
        case Left(error: DomainError) => assertEquals(error.code,"unauthorized")
        case _ => fail("session principal changed during authority refresh")
      })
    } yield ()
  }
}
