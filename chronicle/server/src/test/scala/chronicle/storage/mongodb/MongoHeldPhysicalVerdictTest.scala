package chronicle.storage.mongodb

import cats.effect.IO
import com.mongodb.client.MongoClients
import chronicle.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.Doc
import ponygirls.retrieval.{ManifestHead, RestorePiece, RetrievalError, UnavailableReason}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class MongoHeldPhysicalVerdictTest extends munit.FunSuite {
  import HeldSearchVerify.{Address, Failure, Finding, Lane, Reading, Step}
  import HeldSearchVerify.Result.*
  import MongoHeldVerifyFixture.*

  private val staged = MongoRetrieval.Staged
  private def key(row: BsonDocument): String = row.getString("_id").getValue

  private def put(on: Started, row: BsonDocument): Unit = {
    on.storage.writing(unit => unit.in(staged).put(row))
    require(on.db.db.rows(staged).find(key(_) == key(row)).contains(row))
  }
  private def delete(on: Started, row: BsonDocument): Unit = {
    require(on.storage.writing(unit => unit.in(staged).delete(key(row))))
    require(!on.db.db.rows(staged).exists(key(_) == key(row)))
  }
  private def headRow(on: Started, id: UUID, head: ManifestHead): BsonDocument =
    on.db.db.rows(staged).find { row =>
      row.containsKey("head") && row.getString("source").getValue == id.toString &&
        row.getDocument("head").getDocument("pin").getString("id").getValue == head.pin.id
    }.get

  private def ranges(on: Started, head: ManifestHead): Map[Int, BsonDocument] =
    on.db.db.rows(staged).filter(row => row.containsKey("summary") && key(row).contains(head.pin.id))
      .map(row => row.getInt32("first").getValue -> row).toMap

  private def transplant(on: Started, row: BsonDocument, from: ManifestHead, to: ManifestHead): BsonDocument = {
    val changed = row.clone()
    changed.put("_id", Doc.text(key(row).replace(from.pin.id, to.pin.id)))
    put(on, changed)
    changed
  }

  /** The writer's replay width is fixed. Give the fixture's append borrow a shorter source page
    * so real restore writes make separate ranges without 129 postings. Proof and install are unchanged. */
  private def shortRestore(on: Started, id: UUID, width: Int): HeldRestoreJournal.Receipt = {
    import HeldRestorePreparation.Outcome
    val switch = on.switch
    val lane = new HeldRestoreWork.Lane {
      def unit[A](session: UUID, proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A =
        switch.preparation.unit(session, proofWrite) { scope =>
          if (proofWrite || !scope.journal.current.exists(_.phase == HeldRestoreJournal.Phase.Append)) work(scope)
          else work(new HeldRestoreWork.Scope {
            export scope.{source as _, *}
            private val original = scope.source
            val source: HeldPiecesWork.View = new HeldPiecesWork.View {
              export original.{pieces as _, *}
              def pieces(b: HeldPiecesProof.Binding, first: Int, limit: Int): Vector[RestorePiece] =
                original.pieces(b, first, limit.min(width))
            }
          })
        }
    }
    val writer = new HeldRestoreWriter(lane)
    @annotation.tailrec def next(at: Outcome): Outcome.Prepared = at match {
      case Outcome.More(cursor) => next(writer.advance(cursor, width))
      case prepared: Outcome.Prepared => prepared
      case other => fail(s"short restore did not prepare: $other")
    }
    new HeldRestoreSwitch(switch).install(next(writer.open(id)))
  }

  private def stable(on: Started)(run: => (Boolean, Vector[Finding])): (Boolean, Vector[Finding]) = {
    val before = on.snapshot
    val result = run
    assertEquals(on.snapshot, before)
    result
  }

  private val badSeek = Unproved(Step.ManifestSeek, Failure.Port("unavailable", Some(UnavailableReason.Incomplete)))

  test("physical EOF refuses a hidden tail or a sole misbound head, unlike an empty store") {
    timed("physical head and EOF") {
      MongoFixture { db =>
        MongoSelectedFixture.prepare(db, earlier)
        started(db, earlier) { empty =>
          assertEquals(stable(empty)(verify(empty)), true -> Vector.empty[Finding])
        }
      }
      planted(0) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val head = headRow(on, id, receipt.head)
        val hidden = head.clone()
        hidden.put("_id", Doc.text(key(head).take(key(head).lastIndexOf('/') + 1) + "~hidden"))
        put(on, hidden)
        assertEquals(on.index(_.manifestRecords(Some(id.toString), 1)), Nil)
        val tail = stable(on)(verify(on))
        delete(on, head)
        assert(on.storage.writing(unit => Sources.collection.in(unit).delete(id.toString)))
        assertEquals(on.lane.read(Step.Header)(_.source(id)), None)
        assertEquals(on.index(_.manifestRecords(None, 1)), Nil)
        val sole = stable(on)(verify(on))
        assertEquals(sole, false -> Vector(Finding(Address.Manifest(None), badSeek)))
        assertEquals(tail._1, false)
        assert(tail._2.contains(Finding(Address.Manifest(Some(id.toString)), badSeek)), tail.toString)
      }
    }
  }

  test("a physical range at the exact end invalidates both a zero-slot and an ordinary installation") {
    timed("exact-end ranges") {
      val count = 2
      planted(0, count + 1) { (on, ids) =>
        val Vector(held, donor) = ids: @unchecked
        val zero = install(on, held)
        val additional = shortRestore(on, donor, count)
        val rows = ranges(on, additional.head)
        assertEquals(rows.keySet, Set(0, count))
        started(on.db, earlier) { back =>
          back.preference(ponygirls.auth.IndexingChoice.Enable)
          val ordinary = publish(back.storage, earlier, count)(run => run())
          val normal = back.head(ordinary).get
          val headers = back.index(_.manifestRecords(None, 8))
          val heldTail = transplant(back, rows(0), additional.head, zero.head)
          val ordinaryTail = transplant(back, rows(count), additional.head, normal)
          assertEquals(back.index(_.manifestRecords(None, 8)), headers)
          val (clean, findings) = stable(back)(verify(back))
          val heldAt = Address.Publication(held.toString, None, Some(0))
          val ordinaryAt = Address.Publication(ordinary.toString, None, Some(count))
          assert(!clean)
          assertEquals(findings.filter(f => f.address == heldAt || f.address == ordinaryAt).toSet,
            Set(Finding(heldAt, RangeSurplus), Finding(ordinaryAt, RangeSurplus)))
          delete(back, heldTail)
          delete(back, ordinaryTail)
          assert(stable(back)(verify(back))._1)
        }
      }
    }
  }

  test("missing and overlapping physical ranges are diagnosed before held content is sampled") {
    timed("physical gap and overlap") {
      planted(3) { (on, ids) =>
        val id = ids.head
        val receipt = shortRestore(on, id, 2)
        val rows = ranges(on, receipt.head)
        assertEquals(rows.keySet, Set(0, 2))
        val where = Address.Publication(id.toString, None, Some(3))
        delete(on, rows(0))
        val gap = stable(on)(verify(on))
        val overlapping = rows(0).clone()
        overlapping.put("count", Doc.int(3))
        put(on, overlapping)
        val overlap = stable(on)(verify(on))
        assertEquals(gap, false -> Vector(Finding(where, RangeGap)))
        assertEquals(overlap, false -> Vector(Finding(where, RangeOverlap)))
      }
    }
  }

  test("installed attribute damage is reported without certifying the address or repairing it") {
    timed("installed attributes") {
      planted(1) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val original = on.index(_.manifestRecords(None, 1)).head
        val pairs = on.db.db.rows(staged).find(row => row.containsKey("pairs") &&
          row.get("pairs").isArray && Option(row.getString("root")).exists(_.getValue == receipt.head.metadataRevision)).get
        val damaged = pairs.clone()
        damaged.getArray("pairs").get(0).asDocument().put("v", Doc.text("damaged pair"))
        put(on, damaged)
        val changed = on.index(_.manifestRecords(None, 1)).head
        assertEquals(changed.copy(description = original.description), original)
        assertNotEquals(changed.description.attributes, original.description.attributes)
        assertEquals(stable(on)(verify(on)), false -> Vector(Finding(
          Address.Publication(id.toString, None, Some(1)), IndexAttributes)))
      }
    }
  }

  test("a pin replaced after a nonempty range page cannot certify its old continuation") {
    timed("range reopen movement") {
      planted(1) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val head = headRow(on, id, receipt.head)
        val pin = receipt.head.pin.copy(id = UUID.randomUUID().toString)
        val moved = head.clone()
        moved.getDocument("head").getDocument("pin").put("id", Doc.text(pin.id))
        val real = on.lane
        var pages = 0
        var image = Option.empty[Image]
        val lane = new Lane {
          def read[A](step: Step)(work: Reading => A): A = {
            if (step == Step.Ranges) pages += 1
            val answer = real.read(step)(work)
            if (step == Step.Ranges && pages == 1) {
              put(on, moved)
              require(on.head(id).contains(receipt.head.copy(pin = pin)))
              image = Some(on.snapshot)
            }
            answer
          }
        }
        val result = checked(new MongoHeldSearchVerify(lane, IO.unit).run)
        assertEquals(pages, 2)
        assertEquals(result, false -> Vector(Finding(Address.Publication(id.toString, None, Some(1)), Moved),
          Finding(Address.Manifest(Some(id.toString)), badSeek)))
        assertEquals(image, Some(on.snapshot))
      }
    }
  }

  test("the final seek does not certify EOF after its boundary head moves behind the cursor") {
    timed("moved head at EOF") {
      planted(0) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val head = headRow(on, id, receipt.head)
        val moved = head.clone()
        moved.put("_id", Doc.text(key(head).take(key(head).lastIndexOf('/') + 1) + "!moved"))
        var image = Option.empty[Image]
        val (clean, findings) = checked { report =>
          new MongoHeldSearchVerify(on.lane, IO.unit).run { finding =>
            if (finding.result == HeldResolvedPrefix) {
              on.storage.writing { unit =>
                val rows = unit.in(staged)
                require(rows.delete(key(head)))
                rows.insert(moved)
              }
              val stored = on.db.db.rows(staged)
              require(stored.contains(moved) && !stored.exists(key(_) == key(head)))
              image = Some(on.snapshot)
            }
            report(finding)
          }
        }
        assertEquals(image, Some(on.snapshot))
        assert(!clean)
        assert(findings.contains(Finding(Address.Manifest(Some(id.toString)), badSeek)), findings.toString)
      }
    }
  }

  test("an ordinary partition cannot use a second-look EOF after its boundary range is deleted") {
    timed("deleted ordinary range at EOF") {
      MongoFixture { db =>
        val _ = new MongoPiecesFixture.Case(db, earlier, IndexProfileCatalog.current(earlier))
        started(db, earlier) { on =>
          on.preference(ponygirls.auth.IndexingChoice.Enable)
          val id = publish(on.storage, earlier, 2)(run => run())
          val head = on.head(id).get
          val rows = ranges(on, head)
          assertEquals(rows.keySet, Set(0))
          val real = on.lane
          var pages = 0
          var image = Option.empty[Image]
          val lane = new Lane {
            def read[A](step: Step)(work: Reading => A): A = {
              val answer = real.read(step)(work)
              if (step == Step.Ranges) {
                pages += 1
                if (pages == 3) {
                  delete(on, rows(0))
                  require(on.head(id).contains(head))
                  image = Some(on.snapshot)
                }
              }
              answer
            }
          }
          val (clean, findings) = checked(new MongoHeldSearchVerify(lane, IO.unit).run)
          assertEquals(image, Some(on.snapshot))
          assert(!clean)
          val where = Address.Publication(id.toString, None, Some(2))
          assertEquals(findings, Vector(Finding(where, Unproved(Step.Ranges, Failure.Port("unavailable", Some(UnavailableReason.Incomplete))))))
        }
      }
    }
  }

  private val badRange = Unproved(Step.Ranges, Failure.Port("unavailable", Some(UnavailableReason.Incomplete)))

  private def singletonPartition(size: Int)(use: (Started, UUID, ManifestHead, Map[Int, BsonDocument]) => Unit): Unit = MongoFixture { db =>
    val fixture = new MongoPiecesFixture.Case(db, earlier, IndexProfileCatalog.current(earlier))
    // Each failed leaf is retried at half its actual width, down to one. Exercise the product's
    // writer and rollback path: no range or install receipt is built by the fixture.
    var refusals = Integer.SIZE - 1 - Integer.numberOfLeadingZeros(size)
    val id = fixture.observeTransitionWrites { (namespace, op) =>
      if (namespace == SessionProjection.piecesNamespace && op == "stagePart" && refusals > 0) {
        refusals -= 1
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      }
    }(publish(fixture.archive, earlier, size)(run => run()))
    started(db, earlier) { on =>
      val head = on.head(id).get
      val stored = ranges(on, head)
      assertEquals(stored.iterator.map((first, row) => first -> row.getInt32("count").getValue).toMap,
        (0 until size).iterator.map(_ -> 1).toMap)
      use(on, id, head, stored)
    }
  }

  private def deleteDuringSecondLook(size: Int, pageRows: Int, deleteAfter: Int): Unit =
    singletonPartition(size) { (on, id, head, stored) =>
      val where = Address.Publication(id.toString, None, Some(size))
      assertEquals(stable(on)(checked(new HeldSearchVerify(on.lane, IO.unit, pageRows).run)),
        true -> Vector(Finding(where, OrdinaryInstalled)))
      val real = on.lane
      var pages = 0
      var image = Option.empty[Image]
      val lane = new Lane {
        def read[A](step: Step)(work: Reading => A): A = {
          val answer = real.read(step)(work)
          if (step == Step.Ranges) {
            pages += 1
            if (pages == deleteAfter) {
              delete(on, stored(0))
              require(on.head(id).contains(head))
              require(ranges(on, head) == stored.removed(0))
              image = Some(on.snapshot)
            }
          }
          answer
        }
      }
      val (clean, findings) = checked(new HeldSearchVerify(lane, IO.unit, pageRows).run)
      assertEquals(image, Some(on.snapshot))
      assert(!clean)
      assertEquals(findings, Vector(Finding(where, badRange)))
    }

  test("second-look EOF refuses an earlier range deleted from the boundary page") {
    timed("same-page range loss")(deleteDuringSecondLook(size = 2, pageRows = 2, deleteAfter = 3))
  }

  test("second-look EOF refuses an earlier range deleted from a previous page") {
    timed("previous-page range loss")(deleteDuringSecondLook(size = 3, pageRows = 2, deleteAfter = 5))
  }

  private val RangeLimit = 128

  for (size <- List(RangeLimit, RangeLimit + 1)) test(s"the ordinary range prefix verdict is bounded at $size singleton ranges") {
    timed(s"range limit $size") {
      singletonPartition(size) { (on, id, _, _) =>
        val real = on.lane
        var pages = 0
        val profiled = new Lane {
          def read[A](step: Step)(work: Reading => A): A = {
            if (step == Step.Ranges) pages += 1
            if (step != Step.Ranges || pages != 2) real.read(step)(work)
            else Using.resource(MongoClients.create(on.db.db.server.uri)) { client =>
              val db = client.getDatabase(on.db.db.name)
              db.runCommand(Doc("profile" -> Doc.int(2)))
              val start = System.nanoTime()
              try real.read(step)(work) finally {
                val elapsed = (System.nanoTime() - start) / 1e9
                db.runCommand(Doc("profile" -> Doc.int(0)))
                val kept = db.getCollection("system.profile", classOf[BsonDocument]).find().iterator()
                val reads = try kept.asScala.toVector finally kept.close()
                def sum(field: String): Long = reads.flatMap(r => Option(r.get(field))).map(_.asNumber().longValue()).sum
                val docs = sum("docsExamined")
                val keys = sum("keysExamined")
                require(docs > 0 && keys > 0)
                println(f"MongoDB held range prefix $size: borrow $elapsed%.3f s; docs=$docs keys=$keys")
              }
            }
          }
        }
        val verdict = checked(new MongoHeldSearchVerify(profiled, IO.unit).run)
        val where = Address.Publication(id.toString, None, Some(size))
        if (size == RangeLimit) assertEquals(verdict, true -> Vector(Finding(where, OrdinaryInstalled)))
        else assertEquals(verdict, false -> Vector(Finding(where,
          Unproved(Step.Ranges, Failure.Port("unavailable", Some(UnavailableReason.CapacityExceeded))))))
      }
    }
  }

  test("a different second-look head cannot authorize advancing past its unseen successor") {
    timed("second seek intervening heads") {
      planted(0, 0, 0) { (on, ids) =>
        val Vector(first, between, last) = ids.sortBy(_.toString): @unchecked
        val restored = Vector(first, between).map(id => headRow(on, id, install(on, id).head))
        val _ = install(on, last)
        restored.foreach(delete(on, _))
        assertEquals(on.index(_.manifestRecords(None, 3)).map(_.source), List(last.toString))
        val journal = MongoHeldRestoreJournal.collection
        val foreign = on.storage.reading(unit => journal.in(unit).get(currentKey(first)).get).clone()
        foreign.getDocument("binding").put("source", Doc.text(between.toString))
        val real = on.lane
        var seeks = 0
        var image = Option.empty[Image]
        val lane = new Lane {
          def read[A](step: Step)(work: Reading => A): A = {
            if (step == Step.ManifestSeek) seeks += 1
            val answer = real.read(step)(work)
            if (step == Step.ManifestSeek && seeks == 1) {
              on.storage.writing { unit =>
                restored.foreach(unit.in(staged).insert)
                journal.in(unit).put(foreign)
              }
              require(restored.forall(on.db.db.rows(staged).contains))
              require(on.storage.reading(unit => journal.in(unit).get(currentKey(first))).contains(foreign))
              image = Some(on.snapshot)
            }
            answer
          }
        }
        val (clean, findings) = checked(new MongoHeldSearchVerify(lane, IO.unit).run)
        assertEquals(image, Some(on.snapshot))
        assert(!clean)
        assertEquals(seeks, 2)
        assert(findings.contains(Finding(Address.Manifest(None), Moved)), findings.toString)
        assert(!findings.exists(_.result == HeldResolvedPrefix), findings.toString)
      }
    }
  }

  test("a refusal on the second checked seek never emits the first look as success") {
    timed("second seek refusal") {
      planted(0) { (on, ids) =>
        val id = ids.head
        val receipt = install(on, id)
        val head = headRow(on, id, receipt.head)
        val damaged = head.clone()
        damaged.put("source", Doc.text(UUID.randomUUID().toString))
        var image = Option.empty[Image]
        val replace = IO.blocking {
          put(on, damaged)
          image = Some(on.snapshot)
        }
        assertEquals(verify(on, replace), false -> Vector(Finding(Address.Manifest(None), badSeek)))
        assertEquals(image, Some(on.snapshot))
      }
    }
  }

  /** A lane that runs `moved` once after the first content page was answered: the caller has seen a clean page. */
  private def movingAfterFirstContent(real: Lane)(moved: => Unit): Lane = new Lane {
    private var pages = 0
    def read[A](step: Step)(work: Reading => A): A = {
      val answer = real.read(step)(work)
      if (step == Step.Content) {
        pages += 1
        if (pages == 1) moved
      }
      answer
    }
  }

  test("a source reported moved at its content page is not reported again at the next seek") {
    timed("moved once") {
      planted(4) { (on, ids) =>
        val id = ids.head
        val head = headRow(on, id, install(on, id).head)
        var image = Option.empty[Image]
        val lane = movingAfterFirstContent(on.lane) {
          delete(on, head)
          require(on.head(id).isEmpty)
          image = Some(on.snapshot)
        }
        val result = checked(new HeldSearchVerify(lane, IO.unit, 2).run)
        assertEquals(image, Some(on.snapshot))
        assertEquals(result, false -> Vector(Finding(Address.Publication(id.toString, Some(2), Some(4)), Moved)))
      }
    }
  }

  test("a boundary that moved without any report to the caller is raised by the next seek") {
    timed("unreported moved boundary") {
      planted(2) { (on, ids) =>
        val id = ids.head
        val head = headRow(on, id, install(on, id).head)
        var image = Option.empty[Image]
        val (clean, findings) = checked { report =>
          new MongoHeldSearchVerify(on.lane, IO.unit).run { finding =>
            report(finding)
            if (finding.result == HeldResolvedPrefix) {
              delete(on, head)
              require(on.head(id).isEmpty)
              image = Some(on.snapshot)
            }
          }
        }
        assertEquals(image, Some(on.snapshot))
        assert(!clean)
        assertEquals(findings, Vector(Finding(Address.Publication(id.toString, None, Some(2)), HeldResolvedPrefix),
          Finding(Address.Manifest(Some(id.toString)), Moved)))
      }
    }
  }

  test("a reported movement of one source does not excuse the moved boundary of another") {
    timed("moved boundary of another source") {
      planted(4, 4) { (on, ids) =>
        val Vector(first, second) = ids.sortBy(_.toString): @unchecked
        val firstHead = headRow(on, first, install(on, first).head)
        val secondHead = headRow(on, second, install(on, second).head)
        var image = Option.empty[Image]
        val lane = movingAfterFirstContent(on.lane) {
          delete(on, firstHead)
          require(on.head(first).isEmpty)
        }
        val (clean, findings) = checked { report =>
          new HeldSearchVerify(lane, IO.unit, 2).run { finding =>
            report(finding)
            if (finding.result == HeldResolvedPrefix) {
              delete(on, secondHead)
              require(on.head(second).isEmpty)
              image = Some(on.snapshot)
            }
          }
        }
        assertEquals(image, Some(on.snapshot))
        assert(!clean)
        assertEquals(findings, Vector(
          Finding(Address.Publication(first.toString, Some(2), Some(4)), Moved),
          Finding(Address.Publication(second.toString, None, Some(4)), HeldResolvedPrefix),
          Finding(Address.Manifest(Some(second.toString)), Moved)))
      }
    }
  }
}
