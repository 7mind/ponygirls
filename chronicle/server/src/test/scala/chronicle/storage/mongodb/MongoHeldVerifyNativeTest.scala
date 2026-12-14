package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{Doc, Query}
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoHeldVerifyNativeTest extends munit.FunSuite {
  import HeldSearchVerify.{Address, Finding, Step}
  import HeldSearchVerify.Result.*
  import MongoHeldVerifyFixture.*
  import PiecesPreparationContract.{Owner, request}

  for (size <- List(0, 3)) test(s"restored $size slots are read independently after returning to the earlier space") {
    timed(s"returned $size") {
      planted(size) { (later, ids) =>
        val id = ids.head
        val receipt = install(later, id)
        started(later.db, earlier) { back =>
          assertEquals(new HeldRestoreWriter(back.switch.preparation).open(id), HeldRestorePreparation.Outcome.SameSpace)
          val before = back.snapshot
          val (_, findings) = verify(back)
          assert(findings.contains(Finding(Address.Publication(id.toString, None, Some(size)), HeldResolvedPrefix)), findings.toString)
          assertEquals(back.head(id), Some(receipt.head))
          assertEquals(back.snapshot, before)
        }
      }
    }
  }

  test("changing an installed Float32 component keeps the header but fails readback at its slot") {
    timed("installed vector") {
      planted(3) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val before = on.index(_.manifestRecords(None, 1))
        val first = on.index(_.manifestPieces(id.toString, receipt.head.pin, 0, 1).head.chunkId)
        val rows = on.db.db.rows(MongoRetrieval.Staged).filter(row =>
          row.containsKey("vector") && row.containsKey("chunk") && row.getString("chunk").getValue == first)
        assertEquals(rows.size, 1)
        val damaged = rows.head.clone()
        damaged.put("vector", Doc.vector(Array(0.5f, -0.0f, -0.625f)))
        on.storage.writing(unit => unit.in(MongoRetrieval.Staged).put(damaged))
        assertEquals(on.index(_.manifestRecords(None, 1)), before)
        val image = on.snapshot
        val (clean, findings) = verify(on)
        assert(!clean)
        assert(findings.contains(Finding(Address.Publication(id.toString, Some(0), Some(3)), IndexContent)), findings.toString)
        assertEquals(on.snapshot, image)
      }
    }
  }

  test("a source removed between looks is movement, then a stable orphan on a fresh walk") {
    timed("movement and orphan") {
      planted(1) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val removed = new AtomicBoolean(false)
        val remove = IO.blocking {
          if (removed.compareAndSet(false, true)) on.storage.writing { unit =>
            assert(Sources.collection.in(unit).delete(id.toString))
          }
        }
        val moved = verify(on, remove)
        assert(removed.get() && !moved._1)
        assert(moved._2.contains(Finding(Address.Publication(id.toString, None, Some(1)), Moved)), moved.toString)
        assertEquals(on.head(id), Some(receipt.head))
        val image = on.snapshot
        val orphan = verify(on)
        assert(!orphan._1)
        assert(orphan._2.contains(Finding(Address.Publication(id.toString, None, None), Orphan)), orphan.toString)
        assertEquals(on.snapshot, image)
      }
    }
  }

  test("missing receipt, missing anchor and a foreign binding at the current key are not certified") {
    timed("journal inverses") {
      planted(2) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val collection = MongoHeldRestoreJournal.collection
        val key = currentKey(id)
        val original = on.storage.reading(unit => collection.in(unit).get(key).get)
        def put(doc: org.bson.BsonDocument): Unit = on.storage.writing(unit => collection.in(unit).put(doc))
        def checkedProblem(expected: HeldSearchVerify.Result): Unit = {
          val before = on.snapshot
          val (clean, findings) = verify(on)
          assert(!clean)
          assert(findings.exists(f => f.result == expected && (f.address match {
            case Address.Publication(source, _, _) => source == id.toString
            case _ => false
          })), findings.toString)
          assertEquals(on.head(id), Some(receipt.head))
          assertEquals(on.snapshot, before)
        }
        val missing = original.clone()
        missing.put("receipt", org.bson.BsonNull.VALUE)
        put(missing)
        checkedProblem(Unexpected)
        put(original)

        val token = receipt.token.stage
        val anchor = Keys.of(Keys.id(id), Keys.text("anchor"), Keys.text(s"${token.incarnation.epoch}:${token.incarnation.live}:${Wire.hash(token.version)}"))
        val saved = on.storage.writing { unit =>
          val rows = collection.in(unit)
          val doc = rows.get(anchor).get
          assert(rows.delete(anchor))
          doc
        }
        checkedProblem(InconsistentReceipt)
        put(saved)

        val foreign = original.clone()
        foreign.getDocument("binding").put("source", Doc.text(UUID.randomUUID().toString))
        put(foreign)
        checkedProblem(InconsistentReceipt)
      }
    }
  }

  test("a held proof refusal is reported at its live publication; an absent source may be borrowed") {
    timed("omission and absence") {
      planted(1) { (on, ids) =>
        val id = ids.head
        val scope = on.storage.reading(Published.get(_, id).get)
        val run = scope.runs.head
        on.storage.writing { unit =>
          assert(SearchDocs.words.in(unit).delete(PieceDocs.key(run.origin, run.lo)))
        }
        val why = HeldPiecesProof.Reason.Posting
        assertEquals(prepare(on.switch, id, 128), HeldRestorePreparation.Outcome.Omitted(id, scope.generation, why))
        val absent = on.lane.read(Step.Header) { page =>
          page.borrow(UUID.randomUUID())((view, journal) => view.subject() -> journal.current)
        }
        assertEquals(absent, (HeldPiecesWork.Subject.Absent, None))
        val before = on.snapshot
        val (clean, findings) = verify(on)
        assert(!clean)
        assert(findings.contains(Finding(Address.Publication(id.toString, None, Some(1)), HeldOmission(why))), findings.toString)
        assertEquals(on.snapshot, before)
      }
    }
  }

  test("a source whose tags no longer match its pieces is a stable attribute finding, with the header unchanged") {
    timed("source tags") {
      planted(2) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val scope = on.storage.reading(Published.get(_, id).get)
        assert(scope.generated.contains("tag0"), scope.generated.toString)
        // The scope stays self-consistent (the metadata tags follow), only its generated set stops matching the pieces.
        val (own, others) = Published.tagged(scope.generated.filterNot(_ == "tag0"), request(2, None, 0).metadata.tags)
        on.storage.writing(unit => Published.put(unit, scope.copy(generated = own, metadata = others)))
        assertEquals(on.head(id), Some(receipt.head))
        val before = on.snapshot
        val (clean, findings) = verify(on)
        assert(!clean)
        assert(findings.contains(Finding(Address.Publication(id.toString, None, Some(2)), Legacy(HeldPiecesProof.Reason.Attributes))), findings.toString)
        assertEquals(on.snapshot, before)
      }
    }
  }

  test("inherited legacy postings are checked after installation, not read from the restore receipt") {
    MongoHeldFixture.timed("verify carried posting", inherited = true) { c =>
      val restore = MongoHeldSwitchFixture.lane(c)
      val receipt = new HeldRestoreSwitch(restore).install(MongoHeldSwitchFixture.prepared(restore, c.id))
      val lane = MongoHeldReading.open(c.storage, MongoHeldFixture.catalog, c.resolved)
      def verify() = checked(new MongoHeldSearchVerify(lane, IO.unit).run)
      val count = receipt.binding.count
      val where = Address.Publication(c.id.toString, None, Some(count))
      assert(verify()._2.contains(Finding(where, HeldResolvedPrefix)))
      val inherited = c.scope.runs.find(_.origin != c.key).get
      c.storage.writing { unit =>
        assert(SearchDocs.words.in(unit).delete(PieceDocs.key(inherited.origin, inherited.lo)))
      }
      assertEquals(c.index(_.manifestHead(c.id.toString)), Some(receipt.head))
      val (clean, findings) = verify()
      assert(!clean)
      assert(findings.contains(Finding(where, Legacy(HeldPiecesProof.Reason.Posting))), findings.toString)
    }
  }

  test("at the measured legacy census envelope prefix verification completes; one extra posting refuses whole") {
    timed("legacy envelope") {
      val size = MongoHeldPiecesInventory.PostingRows
      planted(size) { (on, ids) =>
        val id = ids.head
        val _ = install(on, id)
        val bytes = on.storage.reading { unit =>
          Vector(SearchDocs.words, SearchDocs.vectors, PieceDocs.collection).map(_.in(unit).all(Query.all.limited(size + 1)).map(MongoTransferAuthority.size).sum)
        }
        val where = Address.Publication(id.toString, None, Some(size))
        def measure(label: String): (Boolean, Vector[Finding]) = {
          val real = on.lane
          var longestNs = 0L
          val measured = new HeldSearchVerify.Lane {
            def read[A](step: Step)(use: HeldSearchVerify.Reading => A): A = {
              val begin = System.nanoTime()
              try real.read(step)(use) finally longestNs = longestNs.max(System.nanoTime() - begin)
            }
          }
          val before = on.snapshot
          val started = System.nanoTime()
          val verdict = checked(new MongoHeldSearchVerify(measured, IO.unit).run)
          println(f"MongoDB held verify $label: wall ${(System.nanoTime() - started) / 1e9}%.3f s; longest unit ${longestNs / 1e9}%.3f s")
          assertEquals(on.snapshot, before)
          verdict
        }
        println(s"MongoDB held verify envelope: $size pieces/vectors/words; BSON ${bytes.mkString("/")} bytes")
        val (clean, findings) = measure(s"$size words fit")
        assert(clean && findings.contains(Finding(where, HeldResolvedPrefix)), findings.toString)
        val another = SearchDocs.word(Owner, UUID.randomUUID(), UUID.randomUUID(), 0, SearchEntry(UUID.randomUUID(), Vector("unrelated" -> 1)))
        on.storage.writing(unit => SearchDocs.words.in(unit).insert(another))
        val words = on.db.db.rows(SearchDocs.words.name)
        assertEquals(words.size, size + 1)
        assert(words.contains(another))
        val (tooMany, refused) = measure(s"${size + 1} words refuse")
        assert(!tooMany && !refused.contains(Finding(where, HeldResolvedPrefix)))
        assert(refused.contains(Finding(where, Legacy(HeldPiecesProof.Reason.Count))), refused.toString)
      }
    }
  }
}
