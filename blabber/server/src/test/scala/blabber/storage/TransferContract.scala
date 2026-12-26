package blabber.storage

import blabber.application.PostLimiter
import blabber.domain.{Activity, ConfigFault}
import blabber.retrieval.SearchIndex
import blabber.support.{Fixtures, ManifestServer, PostgresAdapter, SearchSetup, World}
import cats.effect.{IO, Ref, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.concurrent.CountDownLatch
import ponygirls.auth.{AccountRecord, Secrets}
import ponygirls.auth.sso.{IdentityKey, ProviderName}
import ponygirls.retrieval.{ManifestSource,RetrievalUnit}
import ponygirls.retrieval.postgres.{BlabberLegacyCutoverCorpus as Historical, PostgresManifestLedger, RetrievalTables}
import ponygirls.runtime.{JdbcConfig, JdbcDatabase, JdbcFailure}
import scala.concurrent.duration.*

private[blabber] object TransferPostgres {
  /** Match the descriptor to the live, local and owned cluster before opening any JDBC connection. */
  private def descriptor: Json = {
    def refuse: Nothing = throw new IllegalStateException("Blabber transfer cases require the owned PostgreSQL fixture")
    val root = Path.of(sys.env.getOrElse("PONYGIRLS_OWNED_FIXTURE_ROOT", refuse))
    val binding = sys.env.getOrElse("PONYGIRLS_TEST_DATABASE_BLABBER", refuse)
    if (!root.isAbsolute || root.toRealPath() != root || !root.getFileName.toString.startsWith("ponygirls-owned-pg-") ||
      Files.readString(root.resolve(".owned-test-only")) != "ponygirls-owned-test-v1\n") refuse
    val provider = io.circe.parser.parse(Files.readString(root.resolve("provider.json"))).fold(_ => refuse, _.hcursor)
    val recorded = provider.downField("databases").downField("blabber")
    val port = provider.get[Int]("port").getOrElse(refuse)
    val pid = Files.readAllLines(root.resolve("cluster/data/postmaster.pid"))
    if (!provider.get[String]("stateDirectory").contains(root.resolve("cluster").toString) || pid.size() < 4 || pid.get(3) != port.toString ||
      !ProcessHandle.of(pid.get(0).toLong).isPresent) refuse
    val json = io.circe.parser.parse(binding).getOrElse(refuse)
    val database = json.hcursor
    val name = recorded.get[String]("name").getOrElse(refuse)
    val password = recorded.get[String]("passwordFile").getOrElse(refuse)
    if (!database.get[String]("jdbcUrl").contains(s"jdbc:postgresql://127.0.0.1:$port/$name") ||
      !recorded.get[String]("user").toOption.exists(database.get[String]("user").contains) ||
      !database.get[String]("passwordFile").contains(password) || !Path.of(password).toRealPath().startsWith(root)) refuse
    json
  }
  def section: Json = descriptor
  def source: Resource[IO, (JdbcDatabase, PostgresBlabberStorage)] = opened(None)
  def opened(history: Option[java.sql.Connection => Unit]): Resource[IO, (JdbcDatabase, PostgresBlabberStorage)] =
    empty.evalTap { case (db, storage) =>
      history.fold(storage.migrate)(install => PostgresBlabberStorage.schema(db) *> db.transaction(install))
    }
  def empty: Resource[IO, (JdbcDatabase, PostgresBlabberStorage)] = Resource.eval(IO.blocking(descriptor)).flatMap { section =>
    val c = section.hcursor
    val config = JdbcConfig(c.get[String]("jdbcUrl").toOption.get, c.get[String]("user").toOption.get,
      Path.of(c.get[String]("passwordFile").toOption.get), ponygirls.runtime.JdbcLimits(4, 8, 5.seconds, 5.seconds, 30.seconds, 5.seconds, 30.seconds, 40.seconds))
    JdbcDatabase.resource(config).flatMap { db =>
      val storage = PostgresAdapter.storage(db)
      val fresh = db.transaction { c =>
        if (Sql.rows(c, "SELECT to_regclass('ponygirls_runtime_migrations') IS NOT NULL OR to_regclass('rooms') IS NOT NULL")(_.getBoolean(1)).head)
          throw new IllegalStateException("the transfer case needs its own empty Blabber PostgreSQL fixture")
      }
      Resource.make(fresh)(_ => db.transaction { c =>
        val schema = Sql.rows(c, "SELECT quote_ident(current_schema())")(_.getString(1)).head
        def qualified(names: Iterable[String]): Vector[String] = names.toVector.sorted.map(name => s"$schema.$name")
        val tables = Sql.rows(c, """SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname=current_schema()
          AND (tablename IN ('rooms','participants','messages','message_recipients','declared_ids','blabber_store_retirement')
            OR starts_with(tablename, 'ponygirls_'))""")(_.getString(1)).map(name => s"$schema.$name")
        Sql.update(c, s"DROP VIEW IF EXISTS ${qualified(RetrievalTables.views).mkString(",")}")
        Sql.update(c, s"DROP TABLE IF EXISTS ${(tables ++ qualified(RetrievalTables.tables)).mkString(",")}")
        Sql.update(c, s"DROP FUNCTION IF EXISTS $schema.blabber_refuse_retired_write(),${qualified(RetrievalTables.functions).mkString(",")}")
        ()
      }).as(db -> storage)
    }
  }
}

object TransferContract {
  final case class Target(transfer: StoreImport & StoreExport, storage: BlabberStorage, bumpHead: IO[Unit], checkpoint: IO[String])
}
/** Exercise the cut-over protocol from a durable cursor, without opening any database. */
final class TransferCutoverSuite extends munit.FunSuite {
  import StoreMigration.Step

  private def check(changed: Boolean, stop: Boolean): IO[Unit] = {
    val nextId = 42L
    val identity = ImportSource("origin", TransferDigest.empty(nextId).id)
    val progress = ImportProgress(65L, Some(TransferKind.Manifest), None)
    val pending = ImportMarker(identity, progress, complete = false)
    val snapshotHead = 97L
    val retirement = Retirement("destination", identity)
    def snapshot(standing: Option[SourceStanding], next: Long): ExportView = new ExportView {
      def source = standing
      def nextParticipant = next
      def head = Option.when(standing.isEmpty)(snapshotHead)
      def page(kind: TransferKind, after: Option[String]) = IO.pure(ExportPiece(Vector.empty, None))
    }
    for {
      retired <- IO.ref(Option.empty[Retirement])
      marker <- IO.ref(pending)
      stopped <- IO.ref(false)
      source = new StoreExport with StoreRetirement {
        def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]) = retired.get.flatMap(held => work(snapshot(Some(SourceStanding(identity.origin, held)), nextId)))
        def retire(value: Retirement, bounds: TransferBounds) = retired.set(Some(value))
      }
      target = new StoreImport with StoreExport {
        def exporting[A](bounds: TransferBounds)(work: ExportView => IO[A]) = work(snapshot(None, if (changed) nextId + 1 else nextId))
        def importState = marker.get.map(ImportState.Present(_))
        def begin(from: ImportSource, nextParticipant: Long) = IO.raiseError(TransferRefused.TargetOccupied)
        def take(from: ImportProgress, piece: ExportPiece) = marker.update { held =>
          assertEquals(from, held.progress)
          held.copy(progress = TransferRows.advance(from, piece))
        }
        def complete(sequence: Long, verifiedHead: Long) = retired.get.flatMap { held =>
          assertEquals(held, Some(retirement))
          assertEquals(verifiedHead, snapshotHead)
          marker.update { value =>
            assertEquals(sequence, value.progress.sequence)
            assertEquals(value.progress.kind, None)
            value.copy(complete = true)
          }
        }
      }
      result <- new StoreMigration(source, target, retirement.successor, TransferBounds.Production, _ => IO.unit,
        step => IO.whenA(stop && step == Step.Retired)(stopped.set(true)), stopped.get).run.attempt
      after <- marker.get
      fence <- retired.get
      _ = assertEquals(after.progress.sequence, progress.sequence + 1)
      _ = assertEquals(after.complete, !changed && !stop)
      _ = assertEquals(fence, Option.unless(changed)(retirement))
      _ = assertEquals(result, if (changed) Left(TransferRefused.Verify) else if (stop) Left(TransferRefused.Interrupted) else Right(()))
    } yield ()
  }

  test("a resumed transfer fences only a matching snapshot, then completes at the verified head") {
    (check(changed = true, stop = false) *> check(changed = false, stop = false)).unsafeToFuture()
  }
  test("a stop after retirement leaves the verified target pending") {
    check(changed = false, stop = true).unsafeToFuture()
  }
}

abstract class TransferContract extends munit.FunSuite {
  import Fixtures.*
  import StoreMigration.Step
  import TransferContract.Target
  import TransferRecord.*

  override val munitTimeout = 5.minutes
  protected def target: Resource[IO, Target]
  private val Bounds = TransferBounds(2)
  private val To = "owned-target"
  private val Interrupted = new IllegalStateException("test interrupted")
  private val BobSession = "pi:bob"
  private val Pull = SessionPull(MainRoom, Bob.accountId, BobSession, 0, limits.pullMaxLimit, Start, Some(Activity.Busy))
  private val ManifestData = ManifestServer.manifest("transfer-model", 8)
  private val Replay = "retained-request"

  private def migration(source: PostgresTransfer, target: Target, step: Step => IO[Unit]): IO[Unit] =
    new StoreMigration(source, target.transfer, To, Bounds, _ => IO.unit, step, IO.pure(false)).run
  private def records(store: StoreExport): IO[(Long, Vector[TransferRecord])] = store.exporting(Bounds) { view =>
    def rows(kind: TransferKind, from: Option[String]): IO[Vector[TransferRecord]] = view.page(kind, from).flatMap(piece =>
      piece.next.fold(IO.pure(piece.records))(key => rows(kind, Some(key)).map(piece.records ++ _)))
    TransferKind.values.toVector.flatTraverse(rows(_, None)).map(view.nextParticipant -> _)
  }
  private def populate(db: JdbcDatabase, storage: PostgresBlabberStorage): IO[World] = for {
    _ <- PostgresAdapter.registered(PostgresBlabberStorage.index(Projection, Some(ManifestData.space), ponygirls.auth.IndexingPolicy.defaults))(db)
    world <- World.create(storage.chat, limits)
    _ <- world.attach(Alice, "pi:alice", "main", topic = Some("Release chat"))
    _ <- world.attach(Bob, BobSession, "build")
    _ <- world.join(AlicePerson)
    _ <- world.join(Root, room = "archive-me")
    _ <- world.archive(Root, true, room = "archive-me")
    first <- world.post(Alice, "pi:alice", "old release")
    _ <- world.store.transaction(_.expire(MainRoom, Start.plusNanos(1000)))
    _ <- world.time.advance(1.second)
    next <- world.post(Alice, "pi:alice", "new release", Vector("bob/build"), requestId = Replay)
    _ <- world.pull(Bob, BobSession, next.seq, activity = Activity.Busy)
    _ <- world.post(Alice, "pi:alice", "review notes", Vector("bob/build"), replyTo = Some(next.seq))
    _ <- world.post(Alice, "pi:alice", "run tests")
    human <- storage.chat.read(_.person(MainRoom, AlicePerson.accountId).get)
    seenAt = Start.plusNanos(456.microseconds.toNanos)
    _ <- storage.chat.transaction { chat => chat.touch(human.id, seenAt, Start); chat.markRead(human.id, next.seq) }
    recorded <- storage.chat.read(_.person(MainRoom, AlicePerson.accountId).flatMap(_.reportedAt))
    _ = assertEquals(recorded, Some(seenAt))
    _ <- db.transaction { c =>
      val digest = Secrets.digest("synthetic fixture only")
      Sql.update(c, "UPDATE rooms SET retention_days=72 WHERE id=?", MainRoom)
      Sql.update(c, "INSERT INTO declared_ids VALUES ('alice',?,NULL),('gone',?,?)", Start, Start, Start)
      Sql.update(c, "INSERT INTO ponygirls_account_users VALUES ('alice',?,true)", digest)
      Sql.update(c, "INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at) VALUES ('session-test','alice',?,?,?)", digest, digest, Start.plusSeconds(60))
      Sql.update(c, "INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES ('issued-test','alice',?,'test',?,true,ARRAY['api'],false)", digest, Start)
      Sql.update(c, """INSERT INTO ponygirls_imperative_users VALUES ('zed','pending','zed@example.test','synthetic-hash','key',
        decode(repeat('00',12),'hex'),decode(repeat('00',36),'hex'),0,false,false,0,NULL,0,NULL,0,NULL,?,'signup',NULL,NULL,NULL,?,?)""", Start, Start, Start)
      Sql.update(c, "INSERT INTO ponygirls_imperative_enrollments VALUES ('enrollment-test',?,'eve','invite','root',?,?)", digest, Start, Start.plusSeconds(60))
      Sql.update(c, "INSERT INTO ponygirls_indexing_preferences(service,owner_key,user_choice,admin_override,epoch) VALUES ('blabber',?,true,NULL,7)", digest)
      Sql.update(c, """INSERT INTO ponygirls_account_identities(key,provider,scope,subject,account,login,name,email,outcome,rule,created_at,checked_at)
        VALUES (?,'acme','tenant-test','subject-test',NULL,'test.login',NULL,NULL,'admit',NULL,?,?)""",
        IdentityKey(ProviderName.parse("acme").get, "tenant-test", "subject-test").digest, Start, Start.plusSeconds(60))
      new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, SearchIndex.Namespace).on(c).adopt(ManifestData, ManifestSource.Reported, Start)
      assert(next.seq > first.seq)
    }
  } yield world

  test("copy all records, resume after each committed step, and preserve the next pull and request replay") {
    (TransferPostgres.source, target).tupled.use { case ((db, storage), to) =>
      val source = new PostgresTransfer(db)
      for {
        world <- populate(db, storage)
        _ <- db.transaction { c =>
          for (table <- Vector("enabled_accounts", "memberships", "source_admission", "extra_attributes")) {
            assertEquals(Sql.rows(c, s"SELECT count(*) FROM pony_retrieval_$table")(_.getLong(1)).head, 0L, table)
          }
        }
        lexical <- world.find(Alice, "releases").map(_.hits.map(_.message.body))
        _ = assertEquals(lexical, Vector("new release"))
        wanted <- storage.chat.pull(Pull, _ => ())
        before <- records(source)
        _ = assertEquals(before._2.collect { case Account(value) => value.kind }.toSet, AccountRecord.Kinds.toSet)
        _ = assertEquals(before._2.collect { case TransferRecord.Manifest(a) => a.manifest }, Vector(ManifestData))
        _ = assert(wanted.exists(_.messages.nonEmpty))
        visited <- Ref.of[IO, Set[Step]](Set.empty)
        stopAt = (step: Step) => visited.modify(held => (held + step, !held(step))).flatMap(first => IO.raiseWhen(first)(Interrupted))
        _ <- {
          def resume: IO[Unit] = migration(source, to, stopAt).attempt.flatMap {
            case Left(`Interrupted`) => visited.get.flatMap { steps =>
              to.transfer.importState.flatMap {
                case ImportState.Present(marker) if marker.complete => IO(assert(steps(Step.Completed)))
                case ImportState.Present(_) => to.storage.migrate.attempt.map(result => assertEquals(result, Left(TransferRefused.Unfinished)))
                case other => IO(fail(s"missing checkpoint: $other"))
              }
            } *> IO.defer(resume)
            case other => IO.fromEither(other)
          }
          resume
        }
        steps <- visited.get
        _ = assert(steps(Step.Begun) && steps(Step.Verified) && steps(Step.Retired) && steps(Step.Completed))
        _ = assert(steps.count { case Step.Piece(_) => true; case _ => false } > TransferKind.values.length)
        after <- records(to.transfer)
        _ = assertEquals(after._1, before._1)
        _ = assertEquals(after._2.toSet, before._2.toSet)
        _ = assertEquals(after._2.size, before._2.size)
        head <- to.transfer.exporting(Bounds)(view => IO.pure(view.head))
        _ <- migration(source, to, _ => IO(fail("completed transfer took a step")))
        still <- to.transfer.exporting(Bounds)(view => IO.pure(view.head))
        _ = assertEquals(still, head)
        _ <- to.storage.migrate
        targetWorld <- World.create(to.storage.chat, to.storage.background, limits)
        _ <- targetWorld.time.advance(1.second) *> targetWorld.reproject
        found <- targetWorld.find(Alice, "releases").map(_.hits.map(_.message.body))
        _ = assertEquals(found, lexical)
        pulled <- to.storage.chat.pull(Pull, _ => ())
        _ = assertEquals(pulled, wanted)
        original <- world.store.read(r => r.participantBySession(MainRoom, "alice", "pi:alice").flatMap(p => r.postByRequest(p.id, Replay)))
        replayed <- to.storage.chat.read(r => r.participantBySession(MainRoom, "alice", "pi:alice").flatMap(p => r.postByRequest(p.id, Replay)))
        _ = assert(original.nonEmpty)
        _ = assertEquals(replayed, original)
        retired <- storage.chat.pull(Pull.copy(after = Int.MaxValue), _ => ()).attempt
        _ = assertEquals(retired, Left(TransferRefused.RetiredWrite))
        _ <- RetrievalTables.tables.toVector.sorted.traverse_ { table =>
          db.transaction(c => Sql.update(c, s"DELETE FROM $table WHERE false")).attempt.map { result =>
            assertEquals(result.left.toOption.collect { case failure: JdbcFailure => failure.sqlState }.flatten, Some("PGB01"), table)
          }
        }
        updatable <- db.transaction(c => Sql.rows(c, "SELECT table_name FROM information_schema.views WHERE table_schema=current_schema() AND is_updatable='YES'")(_.getString(1)).toSet)
        _ <- RetrievalTables.views.toVector.sorted.traverse_ { view =>
          db.transaction(c => Sql.update(c, s"DELETE FROM $view WHERE false")).attempt.map { result =>
            val state = if (updatable(view)) "PGB01" else "55000"
            assertEquals(result.left.toOption.collect { case failure: JdbcFailure => failure.sqlState }.flatten, Some(state), view)
          }
        }
        restart <- storage.migrate.attempt
        _ = assert(restart.left.toOption.exists { case ConfigFault(text) => text.contains("retired"); case _ => false })
      } yield ()
    }.unsafeToFuture()
  }

  private def checkHistoricalTransfer(historyName: String,install: java.sql.Connection => Unit): Unit = test(s"the $historyName retrieval schema exports, retires and resumes without an intervening serving start") {
    def move(history: Option[java.sql.Connection => Unit],start: Instant): IO[(Long, Set[TransferRecord], Int)] =
      (TransferPostgres.opened(history), target).tupled.use { case ((db, storage), to) =>
        val source = new PostgresTransfer(db)
        val ledger = db.transaction(c => Sql.rows(c, "SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1) -> r.getString(2)))
        val writer=PostgresBlabberStorage.index(Projection,Some(ManifestData.space),ponygirls.auth.IndexingPolicy.defaults)
        val active=if(history.isEmpty) PostgresAdapter.storage(db,writer) else storage
        val body="retained message"
        for {
          _ <- IO.whenA(history.isEmpty)(PostgresAdapter.registered(writer)(db))
          world <- World.create(active.chat,active.background,limits,PostLimiter.Capacity,true,SearchSetup.lexical,start)
          _ <- world.attach(Alice, "pi:alice", "main")
          posted <- world.post(Alice, "pi:alice", body, requestId = Replay)
          _ <- IO.whenA(history.isEmpty) {
            for {
              published <- active.index.get.unit { u =>
                val work=u.claim(RetrievalUnit.MaxLeaseSeconds,start).get
                assertEquals(work.sourceId,SearchSource.id(MainRoom,posted.seq))
                assertEquals(work.chunks.map(_.text).mkString,body)
                u.accept(work,0,List.fill(work.chunks.size)(List.fill(ManifestData.space.dimensions)(1.0)))
                u.publish(work) -> work.chunks.indices.toVector
              }
              (pin,expected)=published
              _ <- db.transaction(Historical.linkPublications)
              linked <- db.transaction(c => Sql.rows(c,"""SELECT ch.ordinal FROM pony_retrieval_chunks ch
                JOIN pony_retrieval_mf_ann_entries e ON e.namespace=ch.namespace AND e.id=ch.ann_entry_id
                WHERE ch.generation=? AND ch.profile=e.profile AND e.space=? AND vector_send(e.embedding)=vector_send(ch.embedding)
                ORDER BY ch.ordinal""",pin,ManifestData.space.id)(_.getInt(1)))
              _ = assertEquals(linked,expected)
            } yield ()
          }
          exported <- records(source)
          before <- ledger
          tables <- db.transaction(c => Sql.rows(c, """SELECT quote_ident(tablename) FROM pg_tables
            WHERE schemaname=current_schema() AND starts_with(tablename,'pony_retrieval_')""")(_.getString(1)))
          _ <- IO.whenA(history.nonEmpty) {
            migration(source, to, step => IO.raiseWhen(step == Step.Retired)(Interrupted)).attempt.flatMap { stopped =>
              IO(assertEquals(stopped, Left(Interrupted)))
            } *> storage.migrate.attempt.map { restarted =>
              assert(restarted.left.toOption.exists(_.isInstanceOf[ConfigFault]))
            } *> source.exporting(Bounds)(view => IO(assertEquals(view.source.flatMap(_.retirement).map(_.successor),Some(To))))
          }
          _ <- migration(source, to, _ => IO.unit)
          _ <- tables.traverse_ { table =>
            db.transaction(c => Sql.update(c, s"DELETE FROM $table WHERE false")).attempt.map { result =>
              assertEquals(result.left.toOption.collect { case failure: JdbcFailure => failure.sqlState }.flatten, Some("PGB01"), table)
            }
          }
          after <- ledger
          _ = assertEquals(after, before)
          imported <- records(to.transfer)
          _ = assertEquals((imported._1,imported._2.toSet,imported._2.size),(exported._1,exported._2.toSet,exported._2.size))
        } yield (exported._1,exported._2.toSet,exported._2.size)
      }
    (for {
      // A shared instant keeps the neutral records identical and the message live for publication.
      start <- IO.realTimeInstant.map(_.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
      current <- move(None,start)
      predecessor <- move(Some(install),start)
      _ = assertEquals(predecessor,current)
    } yield ()).unsafeToFuture()
  }
  checkHistoricalTransfer("backlog", Historical.backlogStore)
  checkHistoricalTransfer("manifest entries", Historical.manifestAnnStore)

  private val Namespace = PostgresBlabberStorage.Namespace
  private def serviceHistory(db: JdbcDatabase) = db.transaction(c => Sql.rows(c,
    "SELECT version,name,checksum,applied_at FROM ponygirls_runtime_migrations WHERE namespace=? ORDER BY version",Namespace)(
      r => (r.getInt(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant)))
  private def predecessor(db: JdbcDatabase): IO[Unit] =
    PostgresBlabberStorage.schema(db,PostgresBlabberStorage.preFenceMigrations) *> db.transaction(Historical.manifestAnnStore)

  test("a populated predecessor remains readable after the new start, but its startup declaration is refused") {
    TransferPostgres.empty.use { case (db,storage) =>
      import ponygirls.runtime.RuntimeFailure
      val source = new PostgresTransfer(db)
      def verifyOld = db.migrate(Namespace,PostgresBlabberStorage.preFenceMigrations)
      for {
        _ <- predecessor(db)
        world <- World.create(storage.chat,limits)
        _ <- world.attach(Alice, "pi:alice", "main")
        _ <- world.post(Alice, "pi:alice", "retained message", requestId = Replay)
        _ <- verifyOld
        before <- serviceHistory(db)
        original <- records(source)
        history <- world.history(Root)
        _ <- storage.migrate
        fenced <- serviceHistory(db)
        _ = assertEquals(fenced.filter(row => before.exists(_._1 == row._1)),before)
        refused <- verifyOld.attempt
        _ = assertEquals(refused,Left(RuntimeFailure("migration-history-mismatch")))
        stillFenced <- serviceHistory(db)
        _ = assertEquals(stillFenced,fenced)
        retained <- records(source)
        _ = assertEquals(retained,original)
        _ <- storage.migrate
        repeated <- serviceHistory(db)
        _ = assertEquals(repeated,fenced)
        reread <- world.history(Root)
        _ = assertEquals(reread,history)
      } yield ()
    }.unsafeToFuture()
  }

  test("a populated pre-fence service ledger resumes on the same target without upgrade; an altered retirement suffix cannot complete") {
    (TransferPostgres.empty,target).tupled.use { case ((db,storage),to) =>
      val source = new PostgresTransfer(db)
      val retrieval = db.transaction(c => Sql.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(
        r => r.getInt(1) -> r.getString(2)))
      for {
        _ <- predecessor(db)
        world <- World.create(storage.chat,limits)
        _ <- world.attach(Alice, "pi:alice", "main")
        _ <- world.post(Alice, "pi:alice", "before the fence", requestId = Replay)
        before <- serviceHistory(db)
        indexBefore <- retrieval
        original <- records(source)
        standing <- source.exporting(Bounds)(view => IO(view.source.get))
        stopped <- migration(source,to,step => IO.raiseWhen(step == Step.Retired)(Interrupted)).attempt
        _ = assertEquals(stopped,Left(Interrupted))
        reserved <- to.transfer.importState
        retired <- source.exporting(Bounds)(view => IO(view.source.get))
        _ = assertEquals(retired.origin,standing.origin)
        _ = assertEquals(retired.retirement.map(_.successor),Some(To))
        _ = assert(reserved match {
          case ImportState.Present(mark) if !mark.complete => retired.retirement.exists(_.source == mark.source)
          case _ => false
        })
        retiredHistory <- serviceHistory(db)
        suffix = retiredHistory.last
        _ = assertEquals(retiredHistory.dropRight(1),before)
        alter = (checksum: String) => db.transaction(c => Sql.update(c,
          "UPDATE ponygirls_runtime_migrations SET checksum=? WHERE namespace=? AND version=?",checksum,Namespace,suffix._1)).void
        _ <- Resource.make(alter("0" * 64))(_ => alter(suffix._3)).use { _ => for {
          refused <- migration(source,to,_ => IO(fail("invalid retirement reached a transfer step"))).attempt
          _ = assertEquals(refused,Left(TransferRefused.SourceLayout))
          state <- to.transfer.importState
          _ = assertEquals(state,reserved)
        } yield () }
        _ <- migration(source,to,_ => IO.unit)
        imported <- records(to.transfer)
        _ = assertEquals(imported,original)
        after <- serviceHistory(db)
        _ = assertEquals(after,retiredHistory)
        indexAfter <- retrieval
        _ = assertEquals(indexAfter,indexBefore)
      } yield ()
    }.unsafeToFuture()
  }

  test("an active fenced ledger with a gap, unknown tail, or altered checksum cannot authorize copying or retirement") {
    (TransferPostgres.source,target).tupled.use { case ((db,storage),to) =>
      val source = new PostgresTransfer(db)
      for {
        world <- World.create(storage.chat,limits)
        _ <- world.attach(Alice, "pi:alice", "main")
        before <- serviceHistory(db)
        first = before.head
        last = before.last
        changes = List(
          ("version",-first._1,first._1,first._1,-first._1),
          ("name",last._2 + "-foreign",last._1,last._2,last._1),
          ("checksum","0" * 64,last._1,last._3,last._1)
        )
        _ <- changes.traverse_ { case (column,next,at,original,restoreAt) =>
          def change(value: Any,version: Int): IO[Unit] = db.transaction(c => Sql.update(c,
            s"UPDATE ponygirls_runtime_migrations SET $column=? WHERE namespace=? AND version=?",value,Namespace,version)).void
          Resource.make(change(next,at))(_ => change(original,restoreAt)).use { _ => for {
            held <- serviceHistory(db)
            rejected <- migration(source,to,_ => IO(fail("invalid service history reached a transfer step"))).attempt
            _ = assertEquals(rejected,Left(TransferRefused.SourceLayout))
            targetState <- to.transfer.importState
            _ = assertEquals(targetState,ImportState.Empty)
            after <- serviceHistory(db)
            _ = assertEquals(after,held)
          } yield () }
        }
        restored <- serviceHistory(db)
        _ = assertEquals(restored,before)
        state <- source.exporting(Bounds)(view => IO(view.source.get))
        _ = assertEquals(state.retirement,None)
      } yield ()
    }.unsafeToFuture()
  }

  test("a fractional service fence cannot authorize copying or retirement") {
    (TransferPostgres.source,target).tupled.use { case ((db,storage),to) =>
      val source = new PostgresTransfer(db)
      for {
        world <- World.create(storage.chat,limits)
        _ <- world.attach(Alice, "pi:alice", "main")
        _ <- world.post(Alice, "pi:alice", "keep this message", requestId = Replay)
        history <- serviceHistory(db)
        before <- to.transfer.importState
        _ <- db.transaction { c =>
          Sql.update(c,"ALTER TABLE ponygirls_runtime_migrations ALTER COLUMN version TYPE numeric")
          Sql.update(c,"UPDATE ponygirls_runtime_migrations SET version=version+0.5 WHERE namespace=? AND version=?",Namespace,history.last._1)
        }
        rejected <- migration(source,to,_ => IO.unit).attempt
        after <- to.transfer.importState
        retired <- db.transaction(c => Sql.rows(c,"SELECT to_regclass('blabber_store_retirement') IS NOT NULL")(_.getBoolean(1)).head)
        _ = assertEquals(rejected,Left(TransferRefused.SourceLayout))
        _ = assertEquals(after,before)
        _ = assert(!retired)
      } yield ()
    }.unsafeToFuture()
  }

  test("an unsupported held-layout retrieval ledger prevents export") {
    TransferPostgres.opened(Some(Historical.unsupportedHeldStore)).use { (db, _) =>
      records(new PostgresTransfer(db)).attempt.map(refused => assertEquals(refused, Left(TransferRefused.SourceLayout)))
    }.unsafeToFuture()
  }

  private def missingRelation(kind: String, name: String): IO[Unit] =
    (TransferPostgres.source, target).tupled.use { case ((db, _), to) =>
      val missing = name + "_missing"
      def rename(from: String, into: String): IO[Unit] = db.transaction(c => Sql.update(c, s"ALTER $kind $from RENAME TO $into")).void
      Resource.make(rename(name, missing))(_ => rename(missing, name)).use { _ => for {
        refused <- migration(new PostgresTransfer(db), to, _ => IO.unit).attempt
        _ = assertEquals(refused, Left(TransferRefused.SourceLayout))
        state <- to.transfer.importState
        _ = assertEquals(state, ImportState.Empty)
      } yield () }
    }

  test("a missing PostgreSQL lexical rule table prevents export before any import") {
    missingRelation("TABLE", "pony_retrieval_lex_rules").unsafeToFuture()
  }

  test("the current retrieval ledger requires the ANN table before any import") {
    missingRelation("TABLE", "pony_retrieval_mf_ann_entries").unsafeToFuture()
  }

  test("a missing PostgreSQL retrieval view prevents export before any import") {
    missingRelation("VIEW", "pony_retrieval_mf_read_sources").unsafeToFuture()
  }

  test("a full session page resumes using a checkpoint without any session digest") {
    (TransferPostgres.source, target).tupled.use { case ((db, _), to) =>
      val source = new PostgresTransfer(db)
      val bounds = TransferBounds.Production
      val sessions = Vector.tabulate(bounds.records + 1)(n => s"session-$n" -> Secrets.digest(s"synthetic session $n"))
      val sessionPrefix = s"${AccountRecord.Kinds.indexOf(AccountRecord.Sessions)}:"
      def run(step: Step => IO[Unit]) = new StoreMigration(source, to.transfer, To, bounds, _ => IO.unit, step, IO.pure(false)).run
      for {
        _ <- db.transaction(c => sessions.foreach { (id, digest) =>
          Sql.update(c, "INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity) VALUES (?,'alice',?,?)", id, digest, digest)
        })
        stopped <- run {
          case Step.Piece(_) => to.transfer.importState.flatMap {
            case ImportState.Present(marker) if marker.progress.kind.contains(TransferKind.Accounts) && marker.progress.after.exists(p => p.startsWith(sessionPrefix) && p.length > sessionPrefix.length) =>
              IO.raiseError(Interrupted)
            case _ => IO.unit
          }
          case _ => IO.unit
        }.attempt
        _ = assertEquals(stopped, Left(Interrupted))
        checkpoint <- to.checkpoint
        _ = assert(!sessions.exists((_, digest) => checkpoint.contains(digest)), "checkpoint contains a session digest")
        _ = assert(sessions.exists((id, _) => checkpoint.contains(s"$sessionPrefix$id")), "checkpoint does not name a session id")
        _ <- run(_ => IO.unit)
        expected <- records(source)
        imported <- records(to.transfer)
        _ = assertEquals(imported._2.toSet, expected._2.toSet)
        _ = assertEquals(imported._2.collect { case Account(value) if value.kind == AccountRecord.Sessions => value }.size, sessions.size)
      } yield ()
    }.unsafeToFuture()
  }

  test("a write after read-back prevents completion at a stale head; the next run verifies again") {
    (TransferPostgres.source, target).tupled.use { case ((db, _), to) =>
      val source = new PostgresTransfer(db)
      for {
        refused <- migration(source, to, step => IO.whenA(step == Step.Retired)(to.bumpHead)).attempt
        _ = assertEquals(refused, Left(TransferRefused.TargetChanged))
        cannotServe <- to.storage.migrate.attempt
        _ = assertEquals(cannotServe, Left(TransferRefused.Unfinished))
        _ <- migration(source, to, _ => IO.unit)
        _ <- to.storage.migrate
      } yield ()
    }.unsafeToFuture()
  }

  test("a pull already in flight cannot record an acknowledgement after retirement") {
    (TransferPostgres.source, target).tupled.use { case ((db, storage), to) =>
      val source = new PostgresTransfer(db)
      val (judging, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val unpark = IO(release.countDown())
      for {
        world <- World.create(storage.chat, limits)
        _ <- world.attach(Bob, BobSession, "build")
        pull = storage.chat.pull(Pull, _ => { judging.countDown(); ponygirls.clickhouse.Engines.await(release) }).attempt
        _ <- Resource.make(pull.start)(fiber => unpark *> fiber.cancel).use { held =>
          IO.blocking(ponygirls.clickhouse.Engines.await(judging)) *>
            migration(source, to, step => IO.whenA(step == Step.Retired)(unpark)) *>
            held.joinWithNever.map(result => assertEquals(result, Left(TransferRefused.RetiredWrite)))
        }
        _ <- to.storage.migrate
      } yield ()
    }.unsafeToFuture()
  }

  test("a pull committed after the source export prevents retirement and completion") {
    (TransferPostgres.source, target).tupled.use { case ((db, storage), to) =>
      val source = new PostgresTransfer(db)
      for {
        world <- World.create(storage.chat, limits)
        _ <- world.attach(Bob, BobSession, "build")
        refused <- migration(source, to, step => IO.whenA(step == Step.Verified)(storage.chat.pull(Pull, _ => ()).void)).attempt
        _ = assertEquals(refused, Left(TransferRefused.SourceChanged))
        cannotServe <- to.storage.migrate.attempt
        _ = assertEquals(cannotServe, Left(TransferRefused.Unfinished))
        _ <- storage.chat.transaction(_.setTopic(MainRoom, "still writable"))
      } yield ()
    }.unsafeToFuture()
  }
}
