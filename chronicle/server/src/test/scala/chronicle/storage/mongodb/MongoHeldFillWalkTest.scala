package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import com.mongodb.WriteConcern
import com.mongodb.client.MongoClients
import com.mongodb.client.model.{Filters, Updates}
import java.util.UUID
import org.bson.{BsonDocument, BsonNull}
import ponygirls.auth.IndexingChoice
import ponygirls.mongodb.{ServerSuite, WriteUnit}
import ponygirls.retrieval.*
import scala.util.Using

final class MongoHeldFillWalkTest extends munit.FunSuite {
  import HeldFillWalk.Result
  import MongoHeldFillFixture.{Header, script}
  import MongoHeldFixture.{Case, catalog}

  private def source(c: Case): Option[SearchFill.Source] =
    c.storage.reading(unit => Sources.get(unit, c.id).map(MongoHeldFillWalk.walked))

  private def seen(c: Case, lane: HeldRestoreSwitch.Lane): HeldFillWalk.Seen = {
    val sourceRow = source(c)
    lane.read(c.id, None)(s => HeldFillWalk.Seen(sourceRow, PiecesSwitch.point(s.index, c.id.toString),
      s.source.checkpoint(), s.journal.current))
  }

  private def header(c: Case, restore: HeldRestoreSwitch.Lane, subject: HeldPiecesWork.Subject): MongoHeldReading = {
    val sourceRow = source(c)
    script(() => restore.read(c.id, None) { view =>
      val current = view.journal.current
      val anchor = current.flatMap(_.stage).flatMap(t => view.journal.anchor(t.stage.incarnation, t.stage.version))
      Map(c.id -> Header(sourceRow, subject, view.source.checkpoint(), current, anchor,
        view.ordinary(PiecesPreparationJournal.Key(c.id, c.key))))
    })
  }

  private def scan(lane: HeldFillWalk.Lane, steps: Int = 128): Vector[(UUID, Result)] = {
    val results = Vector.newBuilder[(UUID, Result)]
    HeldFillWalk.run(lane, 1, steps, 0)((id, result) => { results += id -> result; () }).unsafeRunSync()
    results.result()
  }

  test("cold turns resume a carried append checkpoint, install that attempt and replay without writes") {
    MongoHeldFillFixture.carriedAppend { c =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val writer = new HeldRestoreWriter(restore.preparation)
      var out = writer.open(c.id)
      var left = 64
      def interrupted: Boolean = restore.read(c.id, None)(_.journal.current.exists(r =>
        r.stage.nonEmpty && r.appended.next > 0 && r.appended.next < r.seal.binding.count))
      while (left > 0 && !interrupted) {
        val HeldRestorePreparation.Outcome.More(at) = out: @unchecked
        out = writer.advance(at, 128)
        left -= 1
      }
      assert(interrupted)
      val (attempt, startSubject) = restore.read(c.id, None)(s => s.journal.current.get.cursor.attempt -> s.source.subject())
      val expected = header(c, restore, startSubject)
      def coldScan() = MongoHeldSwitchFixture.handle(c)(h => scan(new MongoHeldFillWalk(h.storage, catalog, c.resolved, expected)))
      // Neither the reopened lane nor the second walk receives a process cursor.
      assertEquals(coldScan(), Vector(c.id -> Result.Installed))
      val receipt = restore.read(c.id, None)(_.journal.current.get.receipt.get)
      assertEquals(receipt.at.attempt, attempt)
      val runs = c.scope.runs
      assert(runs.exists(_.origin != c.key))
      val ids = c.storage.reading { unit =>
        runs.flatMap(run => (run.lo until run.hi).map(slot =>
          PieceDocs.chunk(ponygirls.mongodb.Stored(PieceDocs.collection.name,
            PieceDocs.collection.in(unit).get(PieceDocs.key(run.origin, slot)).get)).id.toString))
      }
      val access = new HeldProof {
        def verify(a: HeldAccess): Boolean = a match {
          case HeldAccess.Export(h) => h.pin == receipt.head.pin && h.incarnation == receipt.life
          case _ => false
        }
      }
      val actual = (0 until ids.size by 128).toVector.flatMap { at =>
        c.index(_.publishedVectors(c.id.toString, receipt.head.pin, at, math.min(128, ids.size - at), ReadDeadline.StoreDefault)(access)).pieces
      }
      assertEquals(actual.map(_.chunkId), ids)
      val committed = c.storage.reading(_.head) -> seen(c, restore)
      assertEquals(coldScan(), Vector(c.id -> Result.RestoredCurrent))
      assertEquals(c.storage.reading(_.head) -> seen(c, restore), committed)
    }
  }

  test("a missing carried posting cannot become current or install a held stage") {
    MongoHeldFixture.timed("missing carried posting", inherited = true) { c =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val input = header(c, restore, restore.read(c.id, None)(_.source.subject()))
      val inherited = c.scope.runs.find(_.origin != c.key).get
      Using.resource(MongoClients.create(c.location.uri)) { client =>
        val words = client.getDatabase(c.location.database).getCollection(SearchDocs.words.name, classOf[BsonDocument])
          .withWriteConcern(WriteConcern.MAJORITY)
        assertEquals(words.deleteOne(Filters.eq("_id", PieceDocs.key(inherited.origin, inherited.lo))).getDeletedCount, 1L)
      }
      val lane = new MongoHeldFillWalk(c.storage, catalog, c.resolved, input)
      assertEquals(scan(lane), Vector(c.id -> Result.HeldOmission(HeldPiecesProof.Reason.Posting)))
      val evidence = seen(c, restore)
      assertEquals(evidence.point.head, None)
      assertEquals(evidence.restore, None)
      assertEquals(evidence.proof.flatMap(_.omission), Some(HeldPiecesProof.Reason.Posting))
    }
  }

  for (stop <- Vector("proof", "description", "seal")) test(s"a new handle resumes $stop at the same durable attempt") {
    MongoHeldSwitchFixture.planted(s"resumed $stop") { (c, _) =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val writer = new HeldRestoreWriter(restore.preparation)
      var out = writer.open(c.id)
      def reached: Boolean = out match {
        case HeldRestorePreparation.Outcome.More(HeldRestorePreparation.Cursor.Proof(at)) => stop == "proof" && at.sequence > 0L
        case HeldRestorePreparation.Outcome.More(HeldRestorePreparation.Cursor.Preparing(_)) =>
          stop == "description" && restore.read(c.id, None)(_.journal.current.exists(r => r.description.nonEmpty && r.stage.isEmpty))
        case _: HeldRestorePreparation.Outcome.Prepared => stop == "seal"
        case _ => false
      }
      var left = 64
      while (left > 0 && !reached) {
        val HeldRestorePreparation.Outcome.More(at) = out: @unchecked
        out = writer.advance(at, 2)
        left -= 1
      }
      assert(reached)
      val (attempt, subject) = restore.read(c.id, None)(s => s.source.checkpoint().get.cursor.attempt -> s.source.subject())
      val input = header(c, restore, subject)
      MongoHeldSwitchFixture.handle(c) { h =>
        assertEquals(scan(new MongoHeldFillWalk(h.storage, catalog, c.resolved, input)), Vector(c.id -> Result.Installed))
      }
      val point = seen(c, restore)
      assertEquals(point.restore.flatMap(_.receipt).map(_.at.attempt), Some(attempt))
      assertEquals(point.restore.flatMap(_.receipt).map(_.head), point.point.head)
    }
  }

  test("a same-space fill writes the ordinary receipt and the verifying binding recognizes it on replay") {
    MongoHeldFillFixture.timed("same-space ordinary") { MongoFixture { db =>
      import PiecesPreparationContract.{Owner, claim, request, rows}
      val config = MongoHeldFixture.config
      val old = new MongoPiecesFixture.Case(db, config, IndexProfileCatalog.current(config))
      val id = old.archive.ingest(Owner, request(2, None, 0)).sessionId
      val claimed = claim(old, config)
      assert(old.withoutPreparation(old.archive.publishProblems(claimed, rows(claimed, 1, MongoHeldFixture.vector))))
      MongoHeldFillFixture.joined(db, config) { (startup, kept) =>
        val storage = startup.storage
        val search = storage.searchUnits.get
        val scriptInput = script(() => search.readForVerify { (unit, native, pieces, _) =>
          val source = Sources.get(unit, id).map(MongoHeldFillWalk.walked)
          val published = MongoHeldOmissionReconcile.publication(unit, id).get
          val indexing = storage.ownerIndexing(unit, Owner, None)
          val fence = HeldPiecesProof.Fence(true, Targets.get(unit, Owner), ChronicleIndexing.Eligibility(indexing.allowed, indexing.epoch),
            config.profile, pieces.incarnation(id.toString), pieces.manifestHead(id.toString))
          val binding = HeldPiecesProof.Binding(published.source, published.profile, published.form,
            ponygirls.retrieval.lexical.LexicalRule.id, published.count, fence)
          val key = PiecesPreparationJournal.Key(id, published.source.generation)
          val history = MongoPiecesJournal.read(native).history(key)
          Map(id -> Header(source, HeldPiecesWork.Subject.Ready(binding, Vector.empty, "same-space script"), None, None, None, history))
        })
        def nativePoint = search.readForVerify { (unit, native, pieces, _) =>
          val published = Sources.get(unit, id).flatMap(_.published).get
          val receipt = MongoPiecesJournal.read(native).latest(PiecesPreparationJournal.Key(id, published.generation)).flatMap(_.receipt)
          PiecesSwitch.point(pieces, id.toString) -> receipt
        }
        val before = nativePoint
        assertEquals(before._1.head, None)
        assertEquals(before._2, None)
        val lane = new MongoHeldFillWalk(storage, startup.catalog, kept, scriptInput)
        assertEquals(scan(lane), Vector(id -> Result.Installed))
        val installed = nativePoint
        assert(installed._1.head.nonEmpty)
        assertEquals(installed._2, installed._1.head.map(h => PiecesPreparationJournal.Receipt.Installed(h.pin)))
        val committed = storage.reading(_.head) -> installed
        assertEquals(scan(lane), Vector(id -> Result.OrdinaryCurrent))
        assertEquals(storage.reading(_.head) -> nativePoint, committed)
      }
    }}
  }

  // The held entrance enables and relabels nothing: consent is enforced where a publication is served, and the walk
  // restores under the consent epoch it read. The test reads the owner's preference document raw, beside the epoch.
  test("with the owner's indexing off the walk restores the earlier-space publication and changes no consent fact") {
    MongoHeldSwitchFixture.planted("held fill indexing off") { (c, _) =>
      c.preference(IndexingChoice.Disable)
      val documents = ponygirls.auth.mongodb.MongoAccounts.preferenceDocuments(ponygirls.auth.IndexingService.Chronicle, MongoHeldFixture.newer.indexingPolicy)
      def consent: (Indexing, Option[BsonDocument]) = (
        c.storage.reading(unit => c.storage.ownerIndexing(unit, PiecesPreparationContract.Owner, None)),
        Using.resource(MongoClients.create(c.location.uri)) { client =>
          Option(client.getDatabase(c.location.database).getCollection(documents.collection, classOf[BsonDocument])
            .find(Filters.eq("_id", documents.prefix + documents.key(PiecesPreparationContract.Owner))).first())
        })
      val before = consent
      assert(!before._1.allowed)
      assert(before._2.nonEmpty)
      val restore = MongoHeldSwitchFixture.lane(c)
      val lane = new MongoHeldFillWalk(c.storage, catalog, c.resolved, header(c, restore, restore.read(c.id, None)(_.source.subject())))
      assertEquals(seen(c, restore).point.head, None)
      assertEquals(scan(lane), Vector(c.id -> Result.Installed))
      val installed = seen(c, restore)
      assert(installed.point.head.nonEmpty)
      assertEquals(installed.restore.flatMap(_.receipt).map(_.head), installed.point.head)
      assertEquals(consent, before)
    }
  }

  // The ordinary route fills the session's CURRENT publication under its own authority. The walk reports a clean
  // result only after its own confirming header read, so a refused second read surfaces as the refusal.
  for (allowed <- Vector(false, true)) test(
      s"a same-space publication that moves after the header read is filled as the current one and ${if (allowed) "reported after the confirming read saw it" else "not reported when the confirming read is refused"}") {
    MongoHeldFillFixture.timed(s"moved same-space ${if (allowed) "confirmed" else "refused"}") { MongoFixture { db =>
      import PiecesPreparationContract.{Owner, claim, request, rows}
      val config = MongoHeldFixture.config
      val old = new MongoPiecesFixture.Case(db, config, IndexProfileCatalog.current(config))
      val id = old.archive.ingest(Owner, request(2, None, 0)).sessionId
      val claimed = claim(old, config)
      assert(old.withoutPreparation(old.archive.publishProblems(claimed, rows(claimed, 1, MongoHeldFixture.vector))))
      MongoHeldFillFixture.joined(db, config) { (startup, kept) =>
        val storage = startup.storage
        val search = storage.searchUnits.get
        val scriptInput = script(() => search.readForVerify { (unit, native, pieces, _) =>
          val source = Sources.get(unit, id).map(MongoHeldFillWalk.walked)
          val published = MongoHeldOmissionReconcile.publication(unit, id).get
          val indexing = storage.ownerIndexing(unit, Owner, None)
          val fence = HeldPiecesProof.Fence(true, Targets.get(unit, Owner), ChronicleIndexing.Eligibility(indexing.allowed, indexing.epoch),
            config.profile, pieces.incarnation(id.toString), pieces.manifestHead(id.toString))
          val binding = HeldPiecesProof.Binding(published.source, published.profile, published.form,
            ponygirls.retrieval.lexical.LexicalRule.id, published.count, fence)
          val history = MongoPiecesJournal.read(native).history(PiecesPreparationJournal.Key(id, published.source.generation))
          Map(id -> Header(source, HeldPiecesWork.Subject.Ready(binding, Vector.empty, "same-space script"), None, None, None, history))
        })
        def published = storage.reading(unit => Sources.get(unit, id).flatMap(_.published).get.generation)
        def installedAt(generation: UUID) = search.readForVerify { (_, native, pieces, _) =>
          (PiecesSwitch.point(pieces, id.toString).head, MongoPiecesJournal.read(native).latest(PiecesPreparationJournal.Key(id, generation)).flatMap(_.receipt))
        }
        val initial = published
        // Header reads the walk's reader delivered, as the publication generation each one read.
        val observed = Vector.newBuilder[Option[UUID]]
        var delivered = 0
        val moving = new MongoHeldReading {
          def open(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved): HeldSearchVerify.Lane =
            new HeldSearchVerify.Lane {
              private val underlying = scriptInput.open(storage, catalog, resolution)
              def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = {
                if (delivered == 1 && !allowed) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
                val answer = underlying.read(step) { reading =>
                  observed += reading.source(id).flatMap(_.published)
                  work(reading)
                }
                delivered += 1
                if (delivered == 1) {
                  val _ = old.archive.ingest(Owner, request(3, Some(claimed.snapshot.source), 1))
                  val successor = claim(old, config)
                  // Plain requirements: this runs inside the walk's IO, while the caller may hold munit's assertion lock.
                  require(successor.revision == 2)
                  require(old.withoutPreparation(old.archive.publishProblems(successor, rows(successor, 1, MongoHeldFixture.vector))))
                }
                answer
              }
            }
        }
        val reported = Vector.newBuilder[(UUID, Result)]
        val run = HeldFillWalk.run(new MongoHeldFillWalk(storage, startup.catalog, kept, moving), 1, 128, 0)((i, r) => { reported += i -> r; () })
        if (allowed) { val clean = run.unsafeRunSync(); assert(clean) }
        else assertEquals(intercept[RetrievalError](run.unsafeRunSync()).reason, Some(UnavailableReason.CapacityExceeded))
        val current = published
        assertNotEquals(current, initial)
        // Whatever the walk reported, the installation is of the publication that was current when the route ran.
        val (head, receipt) = installedAt(current)
        assert(head.nonEmpty)
        assertEquals(receipt, head.map(h => PiecesPreparationJournal.Receipt.Installed(h.pin)))
        assertEquals(installedAt(initial)._2, None)
        if (allowed) {
          assertEquals(reported.result(), Vector(id -> Result.Installed))
          assertEquals(observed.result(), Vector(Some(initial), Some(current)))
        } else {
          assertEquals(reported.result(), Vector.empty)
          assertEquals(observed.result(), Vector(Some(initial)))
        }
      }
    }}
  }

  test("settling an ordinary omission reads the actual receipt and leaves both namespaces unchanged") {
    MongoHeldFixture.timed("settled ordinary omission", size = 3, omission = true) { c =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val subject = restore.read(c.id, None)(_.source.subject())
      val before = c.storage.reading(_.head) -> MongoHeldSwitchFixture.unaffected(c)
      val lane = new MongoHeldFillWalk(c.storage, catalog, c.resolved, header(c, restore, subject))
      assertEquals(scan(lane), Vector(c.id -> Result.OrdinaryOmission(PiecesPreparationJournal.Reason.Count)))
      assertEquals(c.storage.reading(_.head) -> MongoHeldSwitchFixture.unaffected(c), before)
      assertEquals(seen(c, restore).restore, None)
    }
  }

  test("a lost reply from a committed installation is recognized once; an erased receipt does not authorize retirement") {
    MongoHeldSwitchFixture.planted("lost committed reply and erased receipt") { (c, _) =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val prepared = MongoHeldSwitchFixture.prepared(restore, c.id)
      val input = header(c, restore, restore.read(c.id, None)(_.source.subject()))
      var installs = 0
      val lose = new UnitSeam {
        def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
        def left(name: String): Unit = if (name == MongoHeldRestoreSwitch.Install) {
          installs += 1
          throw StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("test lost install reply"))
        }
        def part(part: StagedPart): Unit = ()
      }
      MongoHeldSwitchFixture.handle(c, seam = lose) { h =>
        val lane = new MongoHeldFillWalk(h.storage, catalog, c.resolved, input)
        assertEquals(scan(lane), Vector(c.id -> Result.Installed))
        assertEquals(installs, 1)
        val committed = seen(c, restore)
        val receipt = committed.restore.get.receipt.get
        assertEquals(receipt.token, prepared.token)
        assertEquals(committed.point.head, Some(receipt.head))
        // Bypass the product journal with this owned test database's raw driver handle.
        Using.resource(MongoClients.create(c.location.uri)) { client =>
          val rows = client.getDatabase(c.location.database).getCollection(MongoHeldRestoreJournal.collection.name, classOf[BsonDocument])
            .withWriteConcern(WriteConcern.MAJORITY)
          val update = rows.updateOne(Filters.eq("_id", MongoHeldRestoreJournal.currentKey(c.id)), Updates.set("receipt", BsonNull.VALUE))
          assertEquals(update.getModifiedCount, 1L)
        }
        assertEquals(scan(lane), Vector(c.id -> Result.ConflictingPoint))
        assertEquals(seen(c, restore), committed.copy(restore = committed.restore.map(_.copy(receipt = None))))
        assertEquals(MongoHeldSwitchFixture.stage(c, receipt.token.stage).installed, Some(receipt.head.pin))
        assertEquals(installs, 1)
      }
    }
  }

  test("the command leaves a live orphan and its anchor untouched while a later source installs") {
    MongoHeldFillFixture.timed("unfenced pointer with later source") { MongoHeldFillFixture.earlierPair { (c, later) =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val before = MongoHeldSwitchFixture.prepared(restore, c.id)
      val status = MongoHeldSwitchFixture.stage(c, before.token.stage)
      val saved = seen(c, restore)
      c.storage.writing { unit =>
        unit.admit(1, Sources.collection.entries)
        Sources.publish(unit, c.id, None)
      }
      val absent = source(c)
      val laterRow = source(later)
      val subject = restore.read(later.id, None)(_.source.subject())
      val expected = script(() => restore.read(later.id, None) { v =>
        val row = v.journal.current
        val anchor = row.flatMap(_.stage).flatMap(t => v.journal.anchor(t.stage.incarnation, t.stage.version))
        Map(c.id -> Header(absent, HeldPiecesWork.Subject.Absent, saved.proof, saved.restore, Some(before.token.stage)),
          later.id -> Header(laterRow, subject, v.source.checkpoint(), row, anchor))
      })
      val settings = MongoSearchReady.Settings(c.location, MongoHeldFixture.newer, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
      def turn(advances: Int) = {
        val results = Vector.newBuilder[(UUID, Result)]
        val complete = new MongoHeldFillCommands(settings, c.resolved, expected).fill(HeldFillWalk.Limits(1, advances, 0)) { (id, result) =>
          results += id -> result; ()
        }.unsafeRunSync()
        assert(!complete)
        results.result()
      }
      val orphan = c.id -> Result.UnfencedWork(c.id, HeldFillWalk.MissingAuthority.PublishedPointer)
      assertEquals(turn(1), Vector(orphan, later.id -> Result.MoreWork))
      val intermediate = seen(later, restore)
      assert(intermediate.point.life.live)
      assertEquals(intermediate.point.head, None)
      assertEquals(turn(128), Vector(orphan, later.id -> Result.Installed))
      assert(seen(later, restore).restore.exists(_.receipt.nonEmpty))
      assertEquals(seen(c, restore), saved.copy(row = absent))
      assertEquals(MongoHeldSwitchFixture.stage(c, before.token.stage), status)
      assertEquals(restore.read(c.id, None)(_.journal.anchor(before.token.stage.incarnation, before.token.stage.version)), Some(before.token.stage))
    }}
  }

  test("a stale sealed stage retires with its anchor, but a queued cleanup cannot retire a successor") {
    MongoHeldSwitchFixture.planted("guarded sealed retirement") { (c, first) =>
      val lane = new MongoHeldFillWalk(c.storage, catalog, c.resolved, script(() => fail("retirement is a native writer")))
      val stage = MongoHeldSwitchFixture.prepared(MongoHeldSwitchFixture.lane(c), c.id).token.stage
      val queued = seen(c, lane.switch)
      c.preference(IndexingChoice.Disable)
      c.preference(IndexingChoice.Enable)
      lane.cleanup(c.id, queued)
      val retired = seen(c, lane.switch)
      assertEquals(retired.point, queued.point)
      assertEquals(retired.proof, None)
      assertEquals(retired.restore.map(_.phase), Some(HeldRestoreJournal.Phase.Retired))
      assertEquals(intercept[RetrievalError](MongoHeldSwitchFixture.stage(c, stage)).code, "stale-claim")
      assertEquals(lane.switch.read(c.id, None)(_.journal.anchor(stage.incarnation, stage.version)), Some(stage))
      val successor = MongoHeldSwitchFixture.successor(c.storage, first, 3, 1)
      assert(MongoHeldSwitchFixture.publish(c.storage, successor,
        PiecesPreparationContract.rows(successor, 1, MongoHeldSwitchFixture.successorVector)))
      val committed = seen(c, lane.switch)
      assert(committed.point.head.nonEmpty)
      assertEquals(intercept[DomainError](lane.cleanup(c.id, queued)).code, "stale-publication")
      assertEquals(seen(c, lane.switch), committed)
    }
  }

  test("a refused combined tombstone detach preserves both namespaces and a walked point cannot detach a recreated life") {
    MongoHeldFillFixture.timed("atomic detach") { MongoFixture { db =>
      val seam = new UnitSeam {
        var refuse = true
        def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
          val answer = work(unit)
          if (name == MongoHeldFillWalk.Detach && refuse) {
            refuse = false
            unit.admit(Int.MaxValue.toLong, 0L)
          }
          answer
        }
        def left(name: String): Unit = ()
        def part(part: StagedPart): Unit = ()
      }
      MongoHeldFillFixture.joined(db, seam = seam) { (startup, resolution) =>
        val storage = startup.storage
        val search = storage.searchUnits.get
        val id = UUID.randomUUID()
        val row = StoredSource(id, "owner", "seed", 1, true, "producer", None, None)
        storage.writing { unit =>
          unit.admit(1, Sources.collection.entries)
          Sources.insert(unit, row)
        }
        def createLives(): Unit = search.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
          val _ = pieces.createIncarnation(id.toString, pieces.incarnation(id.toString))(true)
          val _ = heads.createIncarnation(id.toString, heads.incarnation(id.toString))(true)
        }
        def points = search.readForVerify { (_, _, pieces, heads) =>
          PiecesSwitch.point(pieces, id.toString) -> PiecesSwitch.point(heads, id.toString)
        }
        createLives()
        val before = points
        val walked = MongoHeldFillWalk.walked(row)
        val lane = new MongoHeldFillWalk(storage, startup.catalog, resolution, script(() => fail("detach is a native writer")))
        val error = intercept[Throwable](lane.detach(walked, before._1))
        assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
        assertEquals(points, before)
        lane.detach(walked, before._1)
        val detached = points
        assert(!detached._1.life.live && !detached._2.life.live)
        createLives()
        val recreated = points
        assert(recreated._1.life.live && recreated._2.life.live)
        assertEquals(intercept[DomainError](lane.detach(walked, before._1)).code, "stale-publication")
        assertEquals(points, recreated)
      }
    }}
  }
}
