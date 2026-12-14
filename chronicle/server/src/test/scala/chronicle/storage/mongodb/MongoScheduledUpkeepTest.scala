package chronicle.storage.mongodb

import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.PiecesPreparationContract.{Owner, request, rows}
import chronicle.PiecesPreparationJournal.{Attempt, Key, Receipt, State}
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.WriteUnit
import ponygirls.retrieval.{EpochSeconds, ManifestHead, ManifestPiece, RetrievalError, RetrievalMode, RetrievalQuery, RetrievalReads, SourceAdmission, SourceIds}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

final class MongoScheduledUpkeepTest extends munit.FunSuite {
  private val interval = 7.seconds
  private final case class Tick(delay: FiniteDuration, elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])

  private def waitForTick(sleeps: Queue[IO, Tick])(delay: FiniteDuration): IO[Unit] =
    IO.uncancelable { poll =>
      for {
        elapsed <- Deferred[IO, Unit]
        cancelled <- Deferred[IO, Unit]
        _ <- sleeps.offer(Tick(delay, elapsed, cancelled))
        _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
      } yield ()
    }

  private final class Joined(database: MongoFixture, logger: logstage.IzLogger, afterMutation: (String, String) => Unit) {
    private val config = Fixtures.config()
    private val catalog = IndexProfileCatalog.current(config)
    private val runtime = database.store()
    runtime.direct.prepare()
    MongoRetrieval.initialize(runtime)
    private val journal = MongoPiecesJournalDocs.collection
    runtime.direct.ensure(journal.name, journal.indexes)
    private val stopped = new IllegalStateException("sealed checkpoint committed")
    private var afterCheckpoint = () => ()
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def left(name: String): Unit = if (name == MongoPiecesPreparation.Checkpoint) afterCheckpoint()
      def part(part: StagedPart): Unit = ()
    }
    private val hooks = MongoSearchUnits.Hooks(afterMutation, () => ())
    val archive = MongoStorage.withSearchUnits(runtime, config, catalog, Limits.production, seam, hooks, MongoFilePlacement.Native,
      upkeepLogger = logger, upkeepClock = Clock.systemUTC())
    archive.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val search = archive.searchUnits.get

    def start(): Claim = {
      val id = archive.ingest(Owner, request(2, None, 0)).sessionId
      val claim = archive.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
      assertEquals(claim.sessionId, id)
      claim
    }
    def publish(claim: Claim): Unit = assert(archive.publishProblems(claim, rows(claim, 1, PiecesCarryFixture.OrdinaryVector)))
    def key(claim: Claim): Key = Key(claim.sessionId, archive.session(Owner, claim.sessionId).view.generationId.get)
    def latest(key: Key): Option[Attempt] = search.readForFill((native, _, _, _) => MongoPiecesJournal.read(native).latest(key))
    def endedStage(claim: Claim): Attempt = {
      var sealedStage = Option.empty[Attempt]
      afterCheckpoint = () => archive.reading(StagedDocs.get(_, claim.jobId, claim.runId)).flatMap { staging =>
        latest(Key(claim.sessionId, staging.generation)).filter(_.state == State.Sealed)
      }.foreach { a => sealedStage = Some(a); throw stopped }
      try assert(intercept[IllegalStateException](publish(claim)) eq stopped)
      finally afterCheckpoint = () => ()
      archive.fail(claim, IndexingBudget.exceededCode, IndexingStage.Publication)
      sealedStage.get
    }
    def readIndex[A](read: (RetrievalReads, RetrievalReads) => A): A = search.readForFill((_, _, pieces, heads) => read(pieces, heads))
    def cursors: (Long, Long) = readIndex((p, h) => p.collectionCheckpoint -> h.collectionCheckpoint)
    def heads(id: UUID): (Option[ManifestHead], Option[ManifestHead]) = readIndex((p, h) => p.manifestHead(id.toString) -> h.manifestHead(id.toString))
    def live(id: UUID): ((ManifestHead, Vector[ManifestPiece]), (ManifestHead, Vector[ManifestPiece])) = readIndex { (p, h) =>
      def resolve(view: RetrievalReads) = {
        val head = view.manifestHead(id.toString).get
        head -> view.manifestPieces(id.toString, head.pin, 0, 1)
      }
      resolve(p) -> resolve(h)
    }
    def found(id: UUID): (Set[String], Set[String]) = search.read { (_, p, h) =>
      def lookup(index: RetrievalReads, word: String): Set[String] = index.search(RetrievalQuery(SourceAdmission.Reader(Owner),
        word, RetrievalMode.Lexical, Vector.empty, false, 0, 10, EpochSeconds.fromInstant(MemoryStore.start), None,
        Some(SourceIds.of(Set(id.toString)))), None).hits.map(_.id).toSet
      lookup(p, "finding") -> lookup(h, "project")
    }
    def purge(id: UUID): Unit = MongoAccountHooks.purge(archive, id)
  }

  for (fault <- List(false, true)) test(s"scheduled upkeep waits, turns both queues, and stops on release (sweep failure=$fault)") { MongoFixture { database =>
    val refusal = RetrievalError("conflict", "native stage abandonment refused")
    val armed = new AtomicBoolean(fault)
    val warnings = new ConcurrentLinkedQueue[Throwable]
    val logger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
      def flush(entry: Log.Entry): Unit = entry.message.args.foreach { arg => arg.value match {
        case error: Throwable => warnings.add(error); ()
        case _ => ()
      }}
    }))
    val f = new Joined(database, logger, (ns, op) => if (ns == Pieces.label && op == "abandonStage" && armed.get()) throw refusal)
    val ended = f.endedStage(f.start())
    val token = ended.stage.get
    val stageBefore = f.readIndex((p, _) => p.stageStatus(token))
    val survivor = f.start()
    f.publish(survivor)
    val kept = f.live(survivor.sessionId)
    assert(kept._1._2.nonEmpty && kept._2._2.nonEmpty)
    val installed = f.latest(f.key(survivor)).get
    assertEquals(installed.receipt, Some(Receipt.Installed(kept._1._1.pin)))
    val removed = f.start()
    f.publish(removed)
    val id = removed.sessionId
    val attached = f.heads(id)
    assert(attached._1.isDefined && attached._2.isDefined)
    assertEquals(f.found(id), Set(id.toString) -> Set(id.toString))
    f.purge(id)
    val before = f.cursors
    val queued = f.search.collectionBacklogs
    assert(List(Pieces, Heads).forall(ns => queued(ns).items > 0L && queued(ns).oldestPurge.nonEmpty))

    def invisible(): Unit = {
      assertEquals(intercept[DomainError](f.archive.session(Owner, id)).code, "not-found")
      assertEquals(f.heads(id), (None, None))
      assertEquals(f.found(id), Set.empty[String] -> Set.empty[String])
    }
    def swept(): Unit = {
      assertEquals(f.latest(ended.key), Some(ended.retired(true)))
      assertEquals(intercept[RetrievalError](f.readIndex((p, _) => p.stageStatus(token))).code, "stale-claim")
    }

    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      released <- EpochMaintenance.resource(f.archive.maintenance, logger, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- IO.blocking {
            assertEquals(first.delay, interval)
            invisible()
            assertEquals(f.latest(ended.key), Some(ended))
            assertEquals(f.cursors, before)
            assertEquals(f.search.collectionBacklogs, queued)
          }
          began <- IO.monotonic
          _ <- first.elapsed.complete(())
          second <- sleeps.take // The next sleep acknowledges the whole preceding pass.
          finished <- IO.monotonic
          _ <- IO.blocking {
            val after = f.cursors
            assert(after._1 > before._1 && after._2 > before._2, s"neither queue may miss its turn: $before -> $after")
            assert(f.search.collectionBacklogs.values.forall(_.items == 0L))
            println(s"scheduled MongoDB upkeep: 1 ended seal, 1 purged source, committed checkpoint deltas ${after._1 - before._1}/${after._2 - before._2} (pieces/heads), ${(finished - began).toMillis} ms, injected refusal=$fault")
            invisible()
            if (fault) {
              assert(warnings.iterator().asScala.exists(_ eq refusal))
              assertEquals(f.latest(ended.key), Some(ended))
              assertEquals(f.readIndex((p, _) => p.stageStatus(token)), stageBefore)
              armed.set(false)
            }
          }
          last <- if (fault) second.elapsed.complete(()) *> sleeps.take else IO.pure(second)
          pending <- IO.blocking {
            swept()
            assertEquals(f.live(survivor.sessionId), kept)
            assertEquals(f.latest(installed.key), Some(installed))
            // Supply real work for the tick that will not run.
            f.purge(survivor.sessionId)
            val backlog = f.search.collectionBacklogs
            assert(backlog.values.forall(_.items > 0L))
            f.cursors -> backlog
          }
        } yield last -> pending
      }
      (last, pending) = released
      cancelled <- last.cancelled.tryGet
      _ <- last.elapsed.complete(())
      next <- sleeps.tryTake
      _ <- IO.blocking {
        assertEquals(cancelled, Some(()))
        assert(next.isEmpty)
        assertEquals(f.cursors -> f.search.collectionBacklogs, pending)
      }
    } yield ()).unsafeRunSync()
  }}

  test("the scheduled turn keeps a typed account of what each queue did and the empty backlog it left") { MongoFixture { database =>
    val quiet = logstage.IzLogger(Log.Level.Warn, Nil)
    val f = new Joined(database, quiet, (_, _) => ())
    val kept = f.start()
    f.publish(kept)
    val removed = f.start()
    f.publish(removed)
    f.purge(removed.sessionId)
    val before = f.cursors
    val queued = f.search.collectionBacklogs
    assert(List(Pieces, Heads).forall(ns => queued(ns).items > 0L && queued(ns).oldestPurge.nonEmpty))
    val upkeep = f.archive.upkeep.get
    assertEquals(upkeep.last, None)
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(f.archive.maintenance, quiet, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- first.elapsed.complete(())
          _ <- sleeps.take // The next sleep acknowledges the whole preceding pass.
        } yield ()
      }
    } yield ()).unsafeRunSync()
    val after = f.cursors
    upkeep.last match {
      case Some(MongoCollectionControl.Outcome.Ran(None, MongoCollectionControl.Collection.Turn(_, pieces, heads))) =>
        assertEquals((pieces.advanced.toLong, heads.advanced.toLong), (after._1 - before._1, after._2 - before._2))
        assert(pieces.advanced > 0 && heads.advanced > 0)
        assertEquals((pieces.end, heads.end), (MongoCollectionControl.End.Idle, MongoCollectionControl.End.Idle))
        assertEquals((pieces.queued, heads.queued), (Right(MongoCollectionControl.Queued(0L, None, None)), Right(MongoCollectionControl.Queued(0L, None, None))))
      case other => fail(s"the scheduled turn left no typed account of a pass: $other")
    }
    assertEquals(upkeep.last.map(_.state), Some(MongoCollectionControl.State.Idle))
    assertEquals(f.search.collectionBacklogs, Map(Pieces -> ponygirls.retrieval.CollectionBacklog(0L, None, None), Heads -> ponygirls.retrieval.CollectionBacklog(0L, None, None)))
  }}

  test("a refused sweep is told typed beside a collection that still ran, and the failure the schedule reports is still the sweep's own") { MongoFixture { database =>
    val refusal = RetrievalError("conflict", "native stage abandonment refused")
    val warnings = new ConcurrentLinkedQueue[Throwable]
    val logger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
      def flush(entry: Log.Entry): Unit = entry.message.args.foreach { arg => arg.value match {
        case error: Throwable => warnings.add(error); ()
        case _ => ()
      }}
    }))
    val f = new Joined(database, logger, (ns, op) => if (ns == Pieces.label && op == "abandonStage") throw refusal)
    val ended = f.endedStage(f.start())
    val removed = f.start()
    f.publish(removed)
    f.purge(removed.sessionId)
    val before = f.cursors
    val upkeep = f.archive.upkeep.get
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(f.archive.maintenance, logger, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- first.elapsed.complete(())
          _ <- sleeps.take // The next sleep acknowledges the whole preceding pass.
        } yield ()
      }
    } yield ()).unsafeRunSync()
    val after = f.cursors
    assert(warnings.iterator().asScala.exists(_ eq refusal))
    assertEquals(f.latest(ended.key), Some(ended)) // the refused abandonment retired nothing
    upkeep.last match {
      case Some(MongoCollectionControl.Outcome.Ran(Some(sweep), MongoCollectionControl.Collection.Turn(_, pieces, heads))) =>
        assertEquals((sweep.unit, sweep.cause), ("sweep", MongoCollectionControl.Cause.Fault))
        assertEquals((pieces.advanced.toLong, heads.advanced.toLong), (after._1 - before._1, after._2 - before._2))
        assert(pieces.advanced > 0 && heads.advanced > 0)
        assertEquals((pieces.failure, heads.failure), (None, None))
      case other => fail(s"the scheduled turn did not account for its refused sweep: $other")
    }
    assertEquals(upkeep.last.map(_.state), Some(MongoCollectionControl.State.Failed))
  }}
}
