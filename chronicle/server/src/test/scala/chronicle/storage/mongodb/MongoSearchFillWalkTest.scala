package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.mongodb.{Doc, ServerSuite, WriteUnit}
import ponygirls.retrieval.{RetrievalError, UnavailableReason}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

final class MongoSearchFillWalkTest extends munit.FunSuite {
  import PiecesCarryFixture.{OrdinaryVector, config}
  import PiecesPreparationContract.{Owner, request, rows}
  import PiecesPreparationJournal.{Key, Receipt, State}
  import SearchFillWalk.{HeadOutcome, PieceDecision}

  private val catalog = IndexProfileCatalog.current(config)
  private def resolution(start: MongoSearchStartup): MongoSearchStartup.Resolved = {
    val saved = start.saved()
    saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
  }
  private def bare(db: MongoFixture): MongoStorage = {
    val storage = db.storage(config)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    storage
  }
  private def prepared[A](db: MongoFixture, seam: UnitSeam = UnitSeam.none)(work: (MongoSearchStartup, MongoSearchStartup.Resolved) => A): A =
    Using.resource(MongoSearchStartup.open(db.db.endpoint, config, ServerSuite.Limits, seam = seam)) { start =>
      start.start(resolution(start), _ => ())
      work(start, resolution(start))
    }
  private def timed(name: String)(work: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(work) finally
      println(f"MongoDB search fill walk $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  private def run(lane: MongoSearchFillWalk, beforeHead: UUID => Unit = _ => (), beforePieces: UUID => Unit = _ => (),
      paced: () => Unit = () => ()): Boolean =
    SearchFillWalk.run(lane, 0, Duration.Zero, 1.millis, _ => (), id => IO.blocking(beforeHead(id)),
      id => IO.blocking(beforePieces(id)), _ => IO(paced())).unsafeRunSync()

  test("bare layout cannot authorize a fill; prepared reopen does not write") { timed("preflight") { db =>
    val legacy = bare(db)
    val received = legacy.ingest(Owner, request(1, None, 0))
    Using.resource(MongoSearchStartup.open(db.db.endpoint, config, ServerSuite.Limits)) { start =>
      val denied = new MongoSearchFillWalk(start.storage, catalog, resolution(start))
      val version = legacy.reading(_.head)
      val names = db.collections
      assertEquals(intercept[DomainError](run(denied, _ => fail("repair before preflight"))).code, "migration-required")
      assertEquals(legacy.reading(_.head), version)
      assertEquals(db.collections, names)
      val oldChoice = resolution(start)
      start.start(oldChoice, _ => ())
      val before = legacy.reading(_.head)
      assertEquals(intercept[DomainError](new MongoSearchFillWalk(start.storage, catalog, oldChoice).preflight()).code, "config")
      val lane = new MongoSearchFillWalk(start.storage, catalog, resolution(start))
      lane.preflight()
      assertEquals(legacy.reading(_.head), before)
      assertEquals(lane.heads(None, 1).map((s, differs) => s.id -> differs), List(received.sessionId -> true))
      intercept[IllegalArgumentException](lane.heads(None, SearchFillWalk.PageSize + 1))
    }
  }}

  test("canonical seek crosses the UUID sign boundary; newer ingest and purge win; stale fill revisits once") { timed("page and races") { db =>
    val legacy = bare(db)
    val first = request(1, None, 0)
    val stale = legacy.ingest(Owner, first).sessionId
    val c = legacy.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
    assert(legacy.publishProblems(c, rows(c, 2, OrdinaryVector)))
    val former = Key(stale, legacy.session(Owner, stale).view.generationId.get)
    val doomed = legacy.ingest(Owner, request(1, None, 0)).sessionId
    assertEquals(legacy.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get.sessionId, doomed)
    val newer = request(2, Some(first.source), 1)
    val low = Vector.tabulate(SearchFillWalk.PageSize)(n => new UUID(Long.MaxValue, n.toLong))
    val high = new UUID(Long.MinValue, 0L)
    legacy.writing { unit =>
      val planted = (low :+ high).map(id => Sources.document(StoredSource(id, Owner, id.toString, 1,
        tombstone = true, "retired", None, None)))
      unit.admit(planted.size.toLong, planted.size.toLong * Sources.collection.entries)
      Sources.collection.in(unit).insertAll(planted)
    }
    var switched = false
    var successor = Option.empty[Claim]
    final class FillSeam extends UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == MongoPiecesFill.Checkpoint && !switched) {
        val claim = successor.get
        val latest = joined.searchUnits.get.readForFill { (native, _, _, _) => MongoPiecesJournal.read(native).history(former).lastOption }
        if (latest.exists(_.state == State.Sealed)) {
          switched = true
          assert(legacy.publishProblems(claim, rows(claim, 2, OrdinaryVector)))
        }
      }
      var joined: MongoStorage = legacy
    }
    // Use a holder for the seam's side reader; it needs the prepared views, not another writer in the open unit.
    val seam = new FillSeam
    prepared(db, seam) { (start, keep) =>
      val storage = start.storage
      seam.joined = storage
      val lane = new MongoSearchFillWalk(storage, catalog, keep)
      val indexes = storage.searchUnits.get
      indexes.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
        for (index <- List(pieces, heads)) index.createIncarnation(doomed.toString, index.incarnation(doomed.toString))(true)
      }
      assertEquals(lane.heads(Some(low.last), SearchFillWalk.PageSize).map(_._1.id).filter((low :+ high).contains), List(high))
      val visited = ListBuffer.empty[UUID]
      var pacing = 0
      val complete = run(lane, id => {
        if (id == stale) {
          legacy.ingest(Owner, newer)
          successor = legacy.claim(Set(config.profile), ClaimScope.Owner(Owner), 300)
          assertEquals(successor.map(_.sessionId), Some(stale))
        } else if (id == doomed) MongoAccountHooks.purge(legacy, doomed)
      }, id => { visited += id; () }, () => pacing += 1)
      assert(complete)
      assert(switched)
      assertEquals(visited.toList, List(stale, stale))
      assertEquals(pacing, 1)
      val current = Key(stale, legacy.session(Owner, stale).view.generationId.get)
      indexes.readForFill { (native, _, pieces, heads) =>
        assertEquals(heads.manifestHead(stale.toString).map(_.pin.version), Some("2"))
        assert(!pieces.incarnation(doomed.toString).live && !heads.incarnation(doomed.toString).live)
        assertEquals(MongoPiecesJournal.read(native).history(former).last.receipt, None)
        assertEquals(MongoPiecesJournal.read(native).history(current).last.receipt,
          pieces.manifestHead(stale.toString).map(h => Receipt.Installed(h.pin)))
      }
      val visible = (low ++ Vector(high, doomed, stale)).map(_.toString).sorted
      val firstPage = lane.pieces(None, SearchFillWalk.PageSize)
      assertEquals(firstPage.map(_._1.toString), visible.take(SearchFillWalk.PageSize).toList)
      assertEquals(lane.pieces(firstPage.lastOption.map(_._1), SearchFillWalk.PageSize).map(_._1.toString), visible.drop(SearchFillWalk.PageSize).toList)
      val before = legacy.reading(_.head)
      val replay = run(lane, _ => fail("repair on replay"), _ => fail("fill on replay"), () => fail("pace on replay"))
      assert(replay)
      assertEquals(legacy.reading(_.head), before)
      val journal = MongoPiecesJournalDocs.collection
      val last = indexes.readForFill { (native, _, _, _) => MongoPiecesJournal.read(native).latest(current).get }
      val pin = indexes.readForFill((_, _, pieces, _) => pieces.manifestHead(stale.toString))
      legacy.writing { unit =>
        unit.admit(1, journal.entries.toLong)
        assert(journal.in(unit).delete(MongoPiecesJournalDocs.id(current, last.number)))
      }
      // The exact same generation-name prefix survives, but its durable receipt no longer vouches for it.
      assertEquals(lane.piece(stale), PieceDecision.Fill)
      assertEquals(lane.installPieces(stale), PiecesFill.Outcome.Stale)
      assertEquals(indexes.readForFill((_, _, pieces, _) => pieces.manifestHead(stale.toString)), pin)
    }
  }}

  test("a resolved inherited lineage is filled without treating its earlier origins as future intervals") { timed("inherited lineage") { db =>
    val fixture = new MongoPiecesFixture.Case(db, config, catalog)
    val line = new PiecesCarryFixture.Line(fixture, config, OrdinaryVector, Vector(12, 15), faithful = true)
    val root = line.next(1)
    assert(fixture.withoutPreparation(fixture.archive.publishProblems(root, line.root(root, 12, Vector(0, 10)))))
    val child = line.next(2)
    assert(fixture.withoutPreparation(fixture.archive.publishProblems(child, line.child(child, 15, Vector(0, 13), Vector.empty))))
    val key = line.key
    val expected = fixture.read { reader =>
      val plan = reader.plan(PublicationPieces.Target.Published(key.session, key.candidate))
      reader.pieces(plan, 0, 15, PublicationPieces.Selection.Whole).map(_.id.toString)
    }
    prepared(db) { (start, keep) =>
      val lane = new MongoSearchFillWalk(start.storage, catalog, keep)
      val filled = run(lane)
      assert(filled)
      start.storage.searchUnits.get.readForFill { (_, _, pieces, _) =>
        val id = key.session.toString
        val pin = pieces.manifestHead(id).get.pin
        assertEquals(pieces.manifestPieces(id, pin, 0, 15).map(_.chunkId), expected)
      }
    }
  }}

  test("a future version refuses the pieces phase after the head repair") { timed("unsafe lineage") { db =>
    val legacy = bare(db)
    val id = legacy.ingest(Owner, request(1, None, 0)).sessionId
    val claim = legacy.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
    assert(legacy.publishProblems(claim, rows(claim, 2, OrdinaryVector)))
    val current = legacy.session(Owner, id).view.generationId.get
    prepared(db) { (start, keep) =>
      val lane = new MongoSearchFillWalk(start.storage, catalog, keep)
      legacy.writing { unit =>
        val now = Generations.get(unit, current).get
        val future = UUID.randomUUID()
        unit.admit(1, GenerationDocs.collection.entries.toLong)
        GenerationDocs.insert(unit, now.copy(id = future, parent = Some(now.id), version = now.version.map(_ + 1)), None)
      }
      val refusal = intercept[DomainError](run(lane, beforePieces = _ => fail("pieces started on unsafe lineage")))
      assertEquals(refusal.code, "invalid-published-lineage")
      start.storage.searchUnits.get.readForFill { (native, _, pieces, heads) =>
        assertEquals(heads.manifestHead(id.toString).map(_.pin.version), Some("1"))
        assertEquals(pieces.manifestHead(id.toString), None)
        assertEquals(MongoPiecesJournal.read(native).history(Key(id, current)), Vector.empty)
      }
    }
  }}

  test("capacity after a head stage mutation rolls back before being reported unrepresentable") { timed("head rollback") { db =>
    val legacy = bare(db)
    val id = legacy.ingest(Owner, request(1, None, 0)).sessionId
    prepared(db) { (start, keep) =>
      val phase = new java.util.concurrent.atomic.AtomicBoolean(false)
      val hooks = MongoSearchUnits.Hooks((ns, op) => if (ns == SessionProjection.headsNamespace && op == "stagePart") {
        phase.set(true)
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      }, () => ())
      val storage = MongoStorage.withSearchUnits(db.store(), config, catalog, Limits.production, UnitSeam.none, hooks, MongoFilePlacement.Native)
      val refusing = new MongoSearchFillWalk(storage, catalog, keep)
      val snapshot = db.collections.iterator.map(name => name -> db.db.rows(name).toSet).toMap
      val row = refusing.heads(None, 1).head._1
      assertEquals(refusing.repairHead(row), HeadOutcome.Unrepresentable)
      assert(phase.get())
      assertEquals(db.collections.iterator.map(name => name -> db.db.rows(name).toSet).toMap, snapshot)
      new MongoContractStore(config, db).chooseIndexing(Owner, false)
      val healthy = new MongoSearchFillWalk(start.storage, catalog, keep)
      assertEquals(healthy.repairHead(row), HeadOutcome.Installed)
      assertEquals(healthy.piece(id), PieceDecision.Absent)
    }
  }}
}
