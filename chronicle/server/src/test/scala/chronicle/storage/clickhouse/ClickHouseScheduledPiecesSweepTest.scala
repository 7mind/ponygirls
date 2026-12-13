package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

final class ClickHouseScheduledPiecesSweepTest extends munit.FunSuite {
  import ClickHouseSweepFixture.*
  private val interval = 7.seconds
  private final case class Tick(elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])

  private def waitForTick(sleeps: Queue[IO, Tick])(delay: FiniteDuration): IO[Unit] =
    IO.uncancelable { poll =>
      for {
        _ <- IO(assertEquals(delay, interval))
        elapsed <- Deferred[IO, Unit]
        cancelled <- Deferred[IO, Unit]
        _ <- sleeps.offer(Tick(elapsed, cancelled))
        _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
      } yield ()
    }

  test("joined epoch maintenance advances the durable heads checkpoint") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val first = PiecesPreparationContract.request(1, None, 0)
    store.ingest(owner, first)
    store.ingest(owner, PiecesPreparationContract.request(2, Some(first.source), 1))
    def checkpoint = store.searchUnits.get.readSnapshot((_, _, _, heads) => heads.collectionCheckpoint)
    val before = checkpoint
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(store.maintenance, silent, interval, waitForTick(sleeps)).use { _ =>
        for {
          tick <- sleeps.take
          _ <- IO.blocking(assertEquals(checkpoint, before))
          _ <- tick.elapsed.complete(())
          _ <- sleeps.take
          _ <- IO.blocking(assert(checkpoint > before, "the joined tick did not advance the queued head"))
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}

  test("dark maintenance settles only on a tick and stops on release") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val plain = fixture.storage(engine, config)
    val first = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    val next = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    seed(store, first)
    plain.maintenance.collectIndex.unsafeRunSync()
    assertEquals(latest(store, first.key), Some(first))
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      waiting <- EpochMaintenance.resource(store.maintenance, silent, interval, waitForTick(sleeps)).use { _ =>
        for {
          tick <- sleeps.take
          _ <- IO.blocking(assertEquals(latest(store, first.key), Some(first)))
          _ <- tick.elapsed.complete(())
          waiting <- sleeps.take
          _ <- IO.blocking {
            assertEquals(latest(store, first.key), Some(first.retired(false)))
            seed(store, next)
          }
        } yield waiting
      }
      cancelled <- waiting.cancelled.tryGet
      _ <- waiting.elapsed.complete(())
      extra <- sleeps.tryTake
      _ <- IO.blocking {
        assertEquals(cancelled, Some(()))
        assert(extra.isEmpty)
        assertEquals(latest(store, next.key), Some(next))
      }
    } yield ()).unsafeRunSync()
  }}

  test("a refused sweep row is logged, does not suppress deferred collection, and does not pin the next tick") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val gate = new Gate
    val store = opened(fixture, engine, gate)
    initialize(store, engine)
    val one = sealedFill(store, Key(new UUID(0L, 1L), UUID.randomUUID()))
    val two = sealedFill(store, Key(new UUID(0L, 2L), UUID.randomUUID()))
    val refusal = new IllegalStateException("injected before the sweep writes")
    val armed = new AtomicBoolean(true)
    gate.before = name => if (name == ClickHousePiecesSweep.SettleUnit && armed.getAndSet(false))
      throw StorageFailure(StorageFailureClass.UnitTooLarge, None, refusal)
    val reported = new ConcurrentLinkedQueue[Throwable]()
    val logger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
      def flush(entry: Log.Entry): Unit = entry.message.args.foreach { arg => arg.value match {
        case error: Throwable => reported.add(error); ()
        case _ => ()
      }}
    }))
    val observations = new ConcurrentLinkedQueue[(Option[Attempt], Option[Attempt])]()
    val sweep = new ClickHousePiecesSweep(store, store.searchUnits.get)
    val purged = new PurgedSources(fixture.limits, step => store.unit(Units.DeletePurged)(step), None)
    val maintenance = new ClickHouseMaintenance(store.retiring, purged, sweep.run, () => IO.blocking {
      observations.add(latest(store, one.key) -> latest(store, two.key)); ()
    }).withUploadSweep(ClickHouseUploadMaintenance.sweep(store))
    val stage = readPieces(store)(_.stageStatus(one.stage.get))
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(maintenance, logger, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- IO(assert(observations.isEmpty))
          _ <- first.elapsed.complete(())
          second <- sleeps.take
          _ <- IO.blocking {
            assert(reported.contains(refusal))
            assertEquals(Option(observations.poll()), Some(Some(one) -> Some(two)))
            assertEquals(readPieces(store)(_.stageStatus(one.stage.get)), stage)
          }
          _ <- second.elapsed.complete(())
          _ <- sleeps.take
          _ <- IO {
            assertEquals(Option(observations.poll()), Some(Some(one.retired(true)) -> Some(two.retired(true))))
            assert(observations.isEmpty)
          }
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}
}

private[clickhouse] object ClickHouseSweepFixture {
  val config = Fixtures.config()
  val catalog = IndexProfileCatalog.current(config)
  val owner = "a"
  val silent = logstage.IzLogger(Log.Level.Warn, List(new LogSink { def flush(entry: Log.Entry): Unit = () }))
  def opened(fixture: ClickHouseFixture, engine: ClickHouseEngine, seam: UnitSeam): ClickHouseStorage =
    opened(engine, seam, fixture.limits)
  def opened(engine: ClickHouseEngine, seam: UnitSeam, limits: StorageLimits): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, config, catalog, global, limits, seam, None, () => ())
  def initialize(store: ClickHouseStorage, engine: ClickHouseEngine): Unit = {
    store.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val units = store.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    store.writing(units.initialize)
  }
  def pendingFill(key: Key, number: Int): Attempt = pending(key, number,
    Binding(Origin.PublishedFill, owner, 0L, 0L, config.profile, 1, UUID.randomUUID(), Some(key.candidate), 0, None))
  def seed(store: ClickHouseStorage, a: Attempt): Unit =
    store.searchUnits.get.writeJoined((view, _, _, _) => ClickHousePiecesJournal.write(view).record(a, None))
  def latest(store: ClickHouseStorage, key: Key): Option[Attempt] = store.reading(ClickHousePiecesJournal.read(_).latest(key))

  def readPieces[A](store: ClickHouseStorage)(read: RetrievalReads => A): A =
    store.searchUnits.get.readSnapshot((_, _, pieces, _) => read(pieces))

  def source(k: Key, publication: Option[UUID]): ponygirls.clickhouse.Row =
    SrcRow.row(StoredSource(k.session, owner, k.session.toString, 1, k.session, publication.map(PublishedGeneration.Flat(_, 1)), false))

  def sealedFill(store: ClickHouseStorage, k: Key): Attempt = {
    val a = pendingFill(k, 1)
    sealedAttempt(store, k, 1, i => a.binding.copy(count = 1, indexed = Some(i)), None)
  }

  def sealedAttempt(store: ClickHouseStorage, k: Key, number: Int, binding: Indexed => Binding, replaces: Option[Attempt]): Attempt = {
    val chunk = InputChunk("p", "pineapple", ChunkProvenance("text", None, None, None))
    val progress = StageProgress.append(StageProgress.Empty, chunk, None)
    val first = store.searchUnits.get.writeJoined { (view, _, pieces, _) =>
      val source = k.session.toString
      val current = pieces.incarnation(source)
      val life = if (current.live) current else pieces.createIncarnation(source, current)(true)
      val expected = pieces.manifestHead(source)
      val i = Indexed(life, expected, ManifestVectorForm.Float32, progress.digest, 0, Wire.hash(""), None)
      val a = pending(k, number, binding(i))
      val version = a.version.get
      val owners = Set(owner)
      val description = pieces.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, owners), a.request,
        ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
      val stage = pieces.beginStage(StageSpec(source, life, version, expected, a.authority, LexicalRule.id, ManifestMode.WordsOnly, 1,
        description, owners, Some(owner), None, progress.digest, replaces.flatMap(_.stage)))(Some(a.authority))
      val saved = a.copy(description = Some(description), stage = Some(stage))
      ClickHousePiecesJournal.write(view).record(saved, replaces)
      saved
    }
    store.searchUnits.get.writeJoined { (view, _, pieces, _) =>
      val t = first.stage.get
      val appended = pieces.stagePart(t, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(first.authority))
      val sealedVersion = pieces.sealStage(t, appended, 0)(Some(first.authority))
      require(sealedVersion.sealedVersion)
      val saved = first.copy(state = State.Sealed, appended = appended, checked = sealedVersion.checked)
      ClickHousePiecesJournal.write(view).record(saved, None)
      saved
    }
  }

  final class Gate extends UnitSeam {
    var before: String => Unit = _ => ()
    def unit[A](name: String, work: WriteView => A): WriteView => A = { before(name); work }
    def left(name: String): Unit = ()
  }
}
