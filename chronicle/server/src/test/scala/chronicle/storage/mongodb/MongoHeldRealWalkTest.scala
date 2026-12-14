package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import scala.util.Using

/** The held walk on the real reader (`MongoHeldReading`, whose binding is read where preparation would say SameSpace)
  * and the real verifier, both as merged. Nothing here is a header assembled by a fixture. A verdict the verifier
  * reports as `Unproved` today is asserted as `Unproved` (`unproved`): the unit that proves it makes it clean, and
  * that change is made in that one place. */
final class MongoHeldRealWalkTest extends munit.FunSuite {
  import HeldFillWalk.Result as Walk
  import HeldSearchVerify.{Address, Failure, Finding, Step}
  import HeldSearchVerify.Result as Verdict
  import MongoHeldVerifyFixture.*
  import PiecesPreparationContract.Owner
  import PiecesPreparationJournal.{Key, Receipt}

  private def lane(storage: MongoStorage, catalog: IndexProfileCatalog, resolved: MongoSearchStartup.Resolved): MongoHeldFillWalk =
    new MongoHeldFillWalk(storage, catalog, resolved, MongoHeldReading)
  private def lane(on: Started): MongoHeldFillWalk = lane(on.storage, on.catalog, on.resolved)

  /** One pass of the walk: whether it completed, and what it reported for each source. */
  private def scan(walk: HeldFillWalk.Lane, steps: Int = 128): (Boolean, Vector[(UUID, Walk)]) = {
    val results = Vector.newBuilder[(UUID, Walk)]
    val complete = HeldFillWalk.run(walk, 4, steps, 0)((id, result) => { results += id -> result; () }).unsafeRunSync()
    complete -> results.result()
  }

  /** The head and the ordinary journal's receipt for the current publication, read through the port, not the walk. */
  private def ordinaryPoint(on: Started, id: UUID) = on.storage.searchUnits.get.readForVerify { (unit, native, pieces, _) =>
    val generation = Sources.get(unit, id).flatMap(_.published).get.generation
    pieces.manifestHead(id.toString) -> MongoPiecesJournal.read(native).latest(Key(id, generation)).flatMap(_.receipt)
  }

  private def cold[A](db: MongoFixture, config: Config)(work: (MongoStorage, MongoSearchStartup.Resolved, IndexProfileCatalog) => A): A =
    Using.resource(MongoSearchStartup.open(db.db.endpoint, config, ServerSuite.Limits)) { startup =>
      val saved = startup.saved()
      val resolved = saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
      val _ = startup.reopen(resolved)
      work(startup.storage, resolved, startup.catalog)
    }

  private def consent(on: Started) = {
    val documents = ponygirls.auth.mongodb.MongoAccounts.preferenceDocuments(ponygirls.auth.IndexingService.Chronicle, on.config.indexingPolicy)
    on.storage.reading(unit => on.storage.ownerIndexing(unit, Owner, None)) -> on.db.db.rows(documents.collection)
  }

  private def about(findings: Vector[Finding], id: UUID): Vector[Finding] = findings.filter(_.address match {
    case Address.Publication(source, _, _) => source == id.toString
    case _ => false
  })

  /** What the verifier says today of one resolved publication: the resolved finding itself, and the two facts the
    * MongoDB port cannot show yet, each as a typed `Unproved`. Nothing else, and the run is not clean. */
  private def unproved(clean: Boolean, findings: Vector[Finding], id: UUID): Unit = {
    assert(!clean, findings.toString)
    val resolved = about(findings, id).filter(f => f.result == Verdict.HeldResolvedPrefix || f.result == Verdict.OrdinaryInstalled)
    assertEquals(resolved.size, 1, findings.toString)
    val at = resolved.head.address
    assertEquals(findings.toSet, Set(resolved.head,
      Finding(at, Verdict.Unproved(Step.Ranges, Failure.Domain(MongoHeldSearchVerify.Unproved.Ranges))),
      Finding(Address.Manifest(None), Verdict.Unproved(Step.ManifestSeek, Failure.Domain(MongoHeldSearchVerify.Unproved.SeekKeys)))), findings.toString)
    assertEquals(findings.size, 3, findings.toString)
  }

  test("same space: the real reader sees the ordinary installation, replays it, and the verifier finds it resolved") {
    MongoHeldFillFixture.timed("real walk same space") { MongoFixture { db =>
      val legacy = db.storage(earlier)
      legacy.start(ArchiveDeclaration.of(earlier, IndexProfileCatalog.current(earlier)), _ => ())
      val id = publish(legacy, earlier, 2)(run => run())
      started(db, earlier) { on =>
        val walk = lane(on)
        assertEquals(ordinaryPoint(on, id), (None, None))
        assertEquals(scan(walk), (true, Vector(id -> Walk.Installed)))
        val (head, receipt) = ordinaryPoint(on, id)
        assert(head.nonEmpty)
        assertEquals(receipt, head.map(h => Receipt.Installed(h.pin)))
        val committed = on.snapshot
        assertEquals(scan(walk), (true, Vector(id -> Walk.OrdinaryCurrent)))
        assertEquals(on.snapshot, committed)
        val (clean, findings) = verify(on)
        unproved(clean, findings, id)
        assertEquals(on.snapshot, committed)
      }
    }}
  }

  test("earlier space with indexing off: one installation, no consent change, then a cold turn is RestoredCurrent and writes nothing") {
    MongoHeldFillFixture.timed("real walk earlier space") {
      planted(3) { (on, ids) =>
        val id = ids.head
        val before = consent(on)
        assert(!before._1.allowed)
        assertEquals(on.head(id), None)
        assertEquals(scan(lane(on)), (true, Vector(id -> Walk.Installed)))
        val receipt = MongoHeldSwitchFixture.row(on.switch, id).get.receipt.get
        assertEquals(on.head(id), Some(receipt.head))
        assertEquals(consent(on), before)
        val committed = on.snapshot
        cold(on.db, later) { (storage, resolved, catalog) =>
          assertEquals(scan(lane(storage, catalog, resolved)), (true, Vector(id -> Walk.RestoredCurrent)))
        }
        assertEquals(on.snapshot, committed)
        assertEquals(on.head(id), Some(receipt.head))
        assertEquals(MongoHeldSwitchFixture.row(on.switch, id).get.receipt, Some(receipt))
        val (clean, findings) = verify(on)
        unproved(clean, findings, id)
        assertEquals(on.snapshot, committed)
      }
    }
  }

  test("with indexing off a bounded turn that stops partway is resumed by a reopened handle at the same durable attempt, then installs once") {
    MongoHeldFillFixture.carriedAppend { c =>
      c.preference(ponygirls.auth.IndexingChoice.Disable)
      def consent = c.storage.reading(unit => c.storage.ownerIndexing(unit, Owner, None))
      val before = consent
      assert(!before.allowed)
      val restore = MongoHeldSwitchFixture.lane(c)
      def turn(): (Boolean, Vector[(UUID, Walk)]) =
        MongoHeldSwitchFixture.handle(c)(h => scan(lane(h.storage, MongoHeldFixture.catalog, c.resolved), steps = 1))
      val untouched = c.storage.reading(_.head)
      val (first, firstResults) = turn()
      assertEquals(firstResults, Vector(c.id -> Walk.MoreWork))
      assert(!first)
      // The first durable progress is the target's live incarnation; then the proof checkpoint and the restore header
      // name the attempt. A turn that reports MoreWork has committed what it did, and a reopened handle continues it.
      assertNotEquals(c.storage.reading(_.head), untouched, "a bounded turn left no durable progress")
      def progress() = c.journal().map(_.cursor.attempt).orElse(MongoHeldSwitchFixture.row(restore, c.id).map(_.cursor.attempt))
      assertEquals(c.index(_.manifestHead(c.id.toString)), None)
      val attempts = Set.newBuilder[UUID]
      progress().foreach(attempts += _)
      var more = 1
      var last = firstResults
      while (last != Vector(c.id -> Walk.Installed) && more < 64) {
        assertEquals(last, Vector(c.id -> Walk.MoreWork))
        last = turn()._2
        if (last == Vector(c.id -> Walk.MoreWork)) { more += 1; progress().foreach(attempts += _) }
      }
      assertEquals(last, Vector(c.id -> Walk.Installed))
      assert(more >= 2, s"the restoration took $more bounded turns")
      val attempt = attempts.result()
      assertEquals(attempt.size, 1, "the turns did not continue one attempt")
      val receipt = MongoHeldSwitchFixture.row(restore, c.id).get.receipt.get
      assertEquals(Set(receipt.at.attempt), attempt)
      assertEquals(c.index(_.manifestHead(c.id.toString)), Some(receipt.head))
      val committed = c.storage.reading(_.head)
      assertEquals(MongoHeldSwitchFixture.handle(c)(h => scan(lane(h.storage, MongoHeldFixture.catalog, c.resolved))), (true, Vector(c.id -> Walk.RestoredCurrent)))
      assertEquals(c.storage.reading(_.head), committed)
      assertEquals(consent, before)
    }
  }

  test("a missing carried posting is a held omission on the real reader: no head, nothing current, and the verifier does not resolve it") {
    MongoHeldVerifyFixture.timed("real walk missing posting") {
      planted(2) { (on, ids) =>
        val id = ids.head
        val run = on.storage.reading(Published.get(_, id).get).runs.head
        val key = PieceDocs.key(run.origin, run.lo)
        on.storage.writing(unit => assert(SearchDocs.words.in(unit).delete(key)))
        assertEquals(on.storage.reading(unit => SearchDocs.words.in(unit).get(key)), None)
        val reason = HeldPiecesProof.Reason.Posting
        assertEquals(scan(lane(on)), (true, Vector(id -> Walk.HeldOmission(reason))))
        assertEquals(on.head(id), None)
        assertEquals(MongoHeldSwitchFixture.row(on.switch, id), None)
        val committed = on.snapshot
        assertEquals(scan(lane(on)), (true, Vector(id -> Walk.HeldOmission(reason))))
        assertEquals(on.snapshot, committed)
        val (clean, findings) = verify(on)
        assert(!clean, findings.toString)
        assert(about(findings, id).exists(_.result == Verdict.HeldOmission(reason)), findings.toString)
        assert(!findings.exists(f => f.result == Verdict.HeldResolvedPrefix || f.result == Verdict.OrdinaryInstalled), findings.toString)
        assertEquals(on.snapshot, committed)
      }
    }
  }

  test("legacy evidence removed after the walk: the walk's success does not certify it, the verifier names the source") {
    MongoHeldVerifyFixture.timed("real walk evidence removed") {
      planted(2) { (on, ids) =>
        val id = ids.head
        val run = on.storage.reading(Published.get(_, id).get).runs.head
        assertEquals(scan(lane(on)), (true, Vector(id -> Walk.Installed)))
        val key = PieceDocs.key(run.origin, run.lo)
        on.storage.writing(unit => assert(SearchDocs.words.in(unit).delete(key)))
        assertEquals(on.storage.reading(unit => SearchDocs.words.in(unit).get(key)), None)
        val committed = on.snapshot
        val (clean, findings) = verify(on)
        assert(!clean, findings.toString)
        assert(about(findings, id).exists(_.result.isInstanceOf[Verdict.Legacy]), findings.toString)
        assert(!about(findings, id).exists(f => f.result == Verdict.HeldResolvedPrefix), findings.toString)
        assertEquals(on.snapshot, committed)
      }
    }
  }
}
