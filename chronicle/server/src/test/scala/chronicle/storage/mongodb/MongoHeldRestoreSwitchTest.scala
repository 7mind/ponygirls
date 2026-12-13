package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import ponygirls.auth.IndexingChoice
import ponygirls.mongodb.Stored
import ponygirls.retrieval.*

final class MongoHeldRestoreSwitchTest extends munit.FunSuite {
  import HeldRestoreJournal.Receipt
  import HeldRestorePreparation.Outcome
  import MongoHeldFixture.*
  import MongoHeldSwitchFixture.*
  import PiecesPreparationContract.{Owner, rows}

  private def bits(values: Iterable[Float]): Vector[Int] = values.iterator.map(java.lang.Float.floatToRawIntBits).toVector
  private def unknown = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new RuntimeException("disconnected"))
  private def exported(c: Case, receipt: Receipt, count: Int): PublishedVectors = c.index { index =>
    index.publishedVectors(c.id.toString, receipt.head.pin, 0, count, ReadDeadline.StoreDefault)(new HeldProof {
      def verify(a: HeldAccess): Boolean = a match {
        case HeldAccess.Export(held) => held.pin == receipt.head.pin && held.incarnation == receipt.life
        case _ => false
      }
    })
  }
  private def stored(c: Case, key: String): (Stored, Stored) = c.storage.reading { unit =>
    Stored(PieceDocs.collection.name, PieceDocs.collection.in(unit).get(key).get) ->
      Stored(SearchDocs.vectors.name, SearchDocs.vectors.in(unit).get(key).get)
  }

  test("an installation writes the restored index and one receipt, keeps the Float32 bits, and replays without a writer") {
    planted("install", 3) { (c, _) =>
      val l = lane(c)
      val h = prepared(l, c.id)
      val before = unaffected(c)
      assertEquals(head(c), None)
      val receipt = new HeldRestoreSwitch(l).install(h)
      assertEquals(unaffected(c), before)
      assertEquals(head(c), Some(receipt.head))
      assertEquals(row(l, c.id), Some(h.row.copy(receipt = Some(receipt))))
      assertEquals(stage(c, h.token.stage), StageStatus(h.row.appended, h.row.verification, Some(receipt.head.pin)))
      val run = c.scope.runs.head
      val page = exported(c, receipt, h.row.seal.binding.count)
      assertEquals(page.pieces.size, h.row.seal.binding.count)
      page.pieces.zipWithIndex.foreach { (piece, slot) =>
        val (body, vectorRow) = stored(c, PieceDocs.key(run.origin, run.lo + slot))
        assertEquals(piece.chunkId, PieceDocs.chunk(body).id.toString)
        assertEquals(bits(piece.components.map(_.toFloat)), bits(vectorRow.vector(SearchDocs.Embedding)))
      }
      assertEquals(readonly(l).install(h), receipt)
      assertEquals(unaffected(c), before)
      // The proof that sealed it is not what recognizes it, here or after the deployment returns to its first space.
      l.preparation.unit(c.id, true)(_.source.erase())
      assertEquals(l.preparation.unit(c.id, false)(_.source.checkpoint()), None)
      assertEquals(readonly(l).install(h), receipt)
      original(c) { back =>
        assertEquals(readonly(back).install(h), receipt)
        assertEquals(head(c), Some(receipt.head))
      }
    }
  }

  test("an installed child keeps its inherited slots at their original IDs") {
    timed("install inherited", inherited = true) { c =>
      val l = lane(c)
      val h = prepared(l, c.id)
      val receipt = new HeldRestoreSwitch(l).install(h)
      val page = exported(c, receipt, h.row.seal.binding.count)
      val ids = c.scope.runs.flatMap { run =>
        (run.lo until run.hi).map(slot => PieceDocs.chunk(stored(c, PieceDocs.key(run.origin, slot))._1).id.toString)
      }
      assertEquals(page.pieces.map(_.chunkId), ids)
    }
  }

  test("a forged mapping, a cycled consent or a replaced stage cannot install an earlier handoff") {
    planted("stale handoffs", 2) { (c, _) =>
      val l = lane(c)
      val h = prepared(l, c.id)
      val s = new HeldRestoreSwitch(l)
      val forged = h.row.seal.request.copy(checkpoint = java.util.UUID.randomUUID.toString)
      assertEquals(intercept[DomainError](s.install(new Outcome.Prepared(h.row.copy(seal = h.row.seal.copy(request = forged), effective = forged), h.token))).code, "conflict")
      assertEquals(intercept[DomainError](s.install(new Outcome.Prepared(h.row, RestoreToken(h.token.stage.copy(id = java.util.UUID.randomUUID.toString))))).code, "conflict")
      assertEquals(head(c), None)
      c.preference(IndexingChoice.Disable)
      c.preference(IndexingChoice.Enable)
      assertEquals(intercept[DomainError](s.install(h)).code, "stale-publication")
      assertEquals(head(c), None)
      val fresh = prepared(l, c.id)
      assertNotEquals(fresh.token, h.token)
      assertEquals(fresh.token.stage.version, h.token.stage.version)
      val swapped = new Outcome.Prepared(fresh.row.copy(stage = Some(h.token)), h.token)
      assertEquals(intercept[DomainError](s.install(swapped)).code, "conflict")
      assertEquals(intercept[DomainError](s.install(h)).code, "stale-publication")
      assertEquals(s.install(fresh).at, fresh.row.cursor)
      assertEquals(intercept[DomainError](s.install(h)).code, "stale-publication")
    }
  }

  for (commit <- List(false, true)) test(s"a lost install reply (commit=$commit) is observed outside the writer and never repeated") {
    planted(s"lost reply $commit", 2) { (c, _) =>
      val base = lane(c)
      val h = prepared(base, c.id)
      val failure = unknown
      val s = new HeldRestoreSwitch(lost(base, commit, failure))
      if (commit) {
        val receipt = s.install(h)
        assertEquals(head(c), Some(receipt.head))
        assertEquals(readonly(base).install(h), receipt)
      } else {
        val retry = intercept[StorageFailure](s.install(h))
        assertEquals(retry.failureClass, StorageFailureClass.ConflictWithWriter)
        assert(retry.origin eq failure)
        assertEquals(row(base, c.id), Some(h.row))
        assertEquals(head(c), None)
        assertEquals(stage(c, h.token.stage).installed, None)
        val _ = new HeldRestoreSwitch(base).install(h)
      }
    }
  }

  test("the receipt alone, over the original life and the sealed token, is neither a commit nor a clean retry") {
    planted("receipt alone", 2) { (c, _) =>
      val base = lane(c)
      val h = prepared(base, c.id)
      var written = Option.empty[HeldRestoreJournal.Row]
      val broken = new Forward(base) {
        override def write[A](id: java.util.UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = {
          val rollback = new IllegalStateException("roll back this switch")
          try real.write(id) { (s, x) => work(s, x); written = s.journal.current; throw rollback }
          catch { case e: IllegalStateException if e eq rollback => () }
          real.preparation.unit(id, false)(_.journal.save(written.get))
          throw unknown
        }
      }
      val error = intercept[StorageFailure](new HeldRestoreSwitch(broken).install(h))
      assertEquals(error.failureClass, StorageFailureClass.OutcomeUnknown)
      assertEquals(row(base, c.id).flatMap(_.receipt), written.flatMap(_.receipt))
      assertEquals(head(c), None)
      assertEquals(stage(c, h.token.stage).installed, None)
      assertEquals(intercept[DomainError](readonly(base).install(h)).code, "stale-publication")
    }
  }

  test("a writer that was still in flight cannot commit after the fenced observation of another handle") {
    planted("fenced observation", 2) { (c, _) =>
      val base = lane(c)
      val h = prepared(base, c.id)
      handle(c) { other =>
        val racing = new Forward(base) {
          override def write[A](id: java.util.UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = real.write(id) { (s, x) =>
            val answer = work(s, x)
            // Another handle observes and commits its fence while this unit holds an older snapshot.
            other.lane.read(id, Some("observer"))(_ => ())
            answer
          }
        }
        val error = intercept[Throwable](new HeldRestoreSwitch(racing).install(h))
        assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
        assertEquals(head(c), None)
        assertEquals(row(base, c.id), Some(h.row))
        assertEquals(new HeldRestoreSwitch(other.lane).install(h).at, h.row.cursor)
      }
    }
  }

  test("an ordinary fitting successor installs against the restored predecessor and the earlier handoff is stale") {
    planted("successor", 3) { (c, first) =>
      val l = lane(c)
      val h = prepared(l, c.id)
      val receipt = new HeldRestoreSwitch(l).install(h)
      val heads = unaffected(c)._4
      val next = successor(c.storage, first, 3, 1)
      assert(publish(c.storage, next, rows(next, 2, successorVector)))
      val generation = pointer(c.storage, c.id)
      assertNotEquals(generation, c.key)
      val after = head(c)
      assertNotEquals(after, Some(receipt.head))
      val journal = c.storage.searchUnits.get.readForVerify { (_, native, _, _) => MongoPiecesJournal.read(native).latest(PiecesPreparationJournal.Key(c.id, generation)) }
      assertEquals(journal.flatMap(_.receipt), after.map(x => PiecesPreparationJournal.Receipt.Installed(x.pin)))
      assertEquals(c.storage.reading(unit => JobDocs.get(unit, next.jobId).get.state), JobState.Complete)
      assertEquals(unaffected(c)._4, heads)
      assertEquals(intercept[DomainError](new HeldRestoreSwitch(l).install(h)).code, "stale-publication")
      assertEquals(head(c), after)
      assertEquals(row(l, c.id).flatMap(_.receipt), Some(receipt))
    }
  }
}
