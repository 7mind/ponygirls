package chronicle.storage.mongodb

import chronicle.*
import chronicle.PiecesPreparationJournal.{Detached, Key, Reason, Receipt}
import chronicle.api.JobState
import java.util.UUID
import ponygirls.mongodb.Doc
import ponygirls.retrieval.*

final class MongoHeldOmissionTest extends munit.FunSuite {
  import HeldOmissionReconcile.{Outcome, ReceiptProblem, Refusal}
  import MongoHeldFixture.*
  import MongoHeldSwitchFixture.*
  import PiecesPreparationContract.rows

  private val omitting = MongoPiecesPreparation.Hooks(countLimit = () => 0)

  private def attempt(c: Case, key: Key): PiecesPreparationJournal.Attempt =
    c.storage.searchUnits.get.readForVerify((_, native, _, _) => MongoPiecesJournal.read(native).latest(key).get)
  private def state(c: Case, claim: Claim) = (c.storage.reading(unit => JobDocs.get(unit, claim.jobId).get.state), pointer(c.storage, c.id))

  test("a successor that does not fit omits the restored pieces, keeps the metadata, and settles twice; the next fitting one installs") {
    planted("omission", 1) { (c, first) =>
      handle(c, prepare = omitting) { other =>
        val l = lane(c)
        val receipt = new HeldRestoreSwitch(l).install(prepared(l, c.id))
        val heads = unaffected(c)._4
        assert(heads.nonEmpty)
        val next = successor(other.storage, first, 1, 1)
        assert(publish(other.storage, next, rows(next, 1, successorVector)))
        val generation = pointer(c.storage, c.id)
        val key = Key(c.id, generation)
        assertNotEquals(generation, receipt.binding.source.generation)
        assertEquals(c.storage.reading(unit => JobDocs.get(unit, next.jobId).get.state), JobState.Complete)
        val recorded = attempt(c, key)
        assertEquals(recorded.binding.pointer, Some(receipt.binding.source.generation))
        assertEquals(recorded.reason, Some(Reason.Count))
        val point = c.index(i => i.incarnation(c.id.toString))
        assertEquals(recorded.receipt, Some(Receipt.NotIndexed(Some(Detached(receipt.life, Some(receipt.head.pin))), point)))
        assertEquals(head(c), None)
        assertEquals(unaffected(c)._4, heads)
        val settled = Outcome.Settled(key, Reason.Count, recorded.binding.pointer, recorded.receipt.get.asInstanceOf[Receipt.NotIndexed])
        assertEquals(other.reconcile.settle(key), settled)
        assertEquals(other.reconcile.settle(key), settled)
        val fitting = successor(c.storage, first, 1, 2)
        assert(publish(c.storage, fitting, rows(fitting, 1, successorVector)))
        assertEquals(other.reconcile.settle(key), Outcome.StalePublication)
        val last = pointer(c.storage, c.id)
        assertEquals(attempt(c, Key(c.id, last)).receipt, head(c).map(x => Receipt.Installed(x.pin)))
        assertEquals(c.storage.reading(unit => JobDocs.get(unit, fitting.jobId).get.state), JobState.Complete)
      }
    }
  }

  private val faults = List("missing receipt", "birth", "life", "metadata", "origin pairs", "foreign anchor")
  for (fault <- faults) test(s"$fault cannot authorize the withdrawal of restored pieces") {
    planted(s"omission fault $fault", 1) { (c, first) =>
      handle(c, prepare = omitting) { other =>
        val l = lane(c)
        val receipt = new HeldRestoreSwitch(l).install(prepared(l, c.id))
        fault match {
          case "missing receipt" => damage(c)(_.copy(receipt = None))
          case "birth" => damage(c) { r =>
            val b = r.seal.binding
            val changed = rebound(r, b.copy(source = b.source.copy(firstRevision = UUID.randomUUID())))
            changed.copy(receipt = Some(changed.installed(receipt.life, receipt.head)))
          }
          case "life" => damage(c)(r => r.copy(receipt = Some(r.installed(receipt.life.copy(epoch = receipt.life.epoch + 1), receipt.head))))
          case "metadata" => damage(c)(r => r.copy(receipt = Some(r.installed(receipt.life, receipt.head.copy(metadataRevision = UUID.randomUUID().toString)))))
          case "origin pairs" => damage(c)(r => r.copy(pairs = r.pairs.copy(count = r.pairs.count + 1)))
          case _ => c.storage.writing { unit =>
            val anchors = MongoHeldRestoreJournal.collection.in(unit)
            val t = receipt.token.stage
            val id = Keys.of(Keys.id(c.id), Keys.text("anchor"), Keys.text(s"${t.incarnation.epoch}:${t.incarnation.live}:${Wire.hash(t.version)}"))
            anchors.put(Doc("_id" -> Doc.text(id), "source" -> Doc.text(t.source), "epoch" -> Doc.long(t.incarnation.epoch),
              "live" -> Doc.flag(t.incarnation.live), "version" -> Doc.text(t.version), "token" -> Doc.text(UUID.randomUUID().toString)))
          }
        }
        val damaged = row(l, c.id)
        val next = successor(other.storage, first, 1, 1)
        val error = intercept[Throwable](publish(other.storage, next, rows(next, 1, successorVector)))
        assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
        val refusal = StorageFailure.reported(error).asInstanceOf[Refusal]
        assertEquals(refusal.problem, if (fault == "missing receipt") ReceiptProblem.Missing else ReceiptProblem.Conflicting)
        assertEquals(row(l, c.id), damaged)
        assertEquals(head(c), Some(receipt.head))
        assertEquals(state(c, next), (JobState.Running, receipt.binding.source.generation))
      }
    }
  }

  test("an ordinary omission that wins before the installation leaves the earlier handoff stale") {
    planted("omission first", 1) { (c, first) =>
      handle(c, prepare = omitting) { other =>
        val l = lane(c)
        val h = prepared(l, c.id)
        val next = successor(other.storage, first, 1, 1)
        assert(publish(other.storage, next, rows(next, 1, successorVector)))
        assertEquals(intercept[DomainError](new HeldRestoreSwitch(l).install(h)).code, "stale-publication")
        val recorded = attempt(c, Key(c.id, pointer(c.storage, c.id)))
        assertEquals(recorded.receipt, Some(Receipt.NotIndexed(None, h.token.stage.incarnation)))
        assertEquals(head(c), None)
      }
    }
  }

  for (commit <- List(false, true)) test(s"a lost ordinary omission reply over restored pieces, committed=$commit, is observed through the fence") {
    planted(s"omission lost reply $commit", 1) { (c, first) =>
      val seam = new SwitchSeam
      handle(c, seam, omitting) { other =>
        val l = lane(c)
        val receipt = new HeldRestoreSwitch(l).install(prepared(l, c.id))
        val next = successor(other.storage, first, 1, 1)
        val before = (state(c, next), row(l, c.id), head(c))
        if (commit) {
          seam.lose = true
          assert(publish(other.storage, next, rows(next, 1, successorVector)))
          assertEquals(state(c, next)._1, JobState.Complete)
          assertNotEquals(state(c, next)._2, receipt.binding.source.generation)
          assertEquals(head(c), None)
          assertEquals(attempt(c, Key(c.id, pointer(c.storage, c.id))).receipt.collect { case n: Receipt.NotIndexed => n.detached },
            Some(Some(Detached(receipt.life, Some(receipt.head.pin)))))
        } else {
          seam.rollback = true
          val error = intercept[Throwable](publish(other.storage, next, rows(next, 1, successorVector)))
          assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
          assert(StorageFailure.reported(error) eq seam.failure)
          assertEquals((state(c, next), row(l, c.id), head(c)), before)
        }
      }
    }
  }

  test("a changed held receipt before the fresh observation does not confirm the omission") {
    planted("omission changed receipt", 1) { (c, first) =>
      val seam = new SwitchSeam
      handle(c, seam, omitting) { other =>
        val l = lane(c)
        new HeldRestoreSwitch(l).install(prepared(l, c.id))
        val next = successor(other.storage, first, 1, 1)
        seam.lose = true
        seam.after = () => damage(c)(_.copy(receipt = None))
        val error = intercept[Throwable](publish(other.storage, next, rows(next, 1, successorVector)))
        assert(error eq seam.failure)
        assertEquals(state(c, next)._1, JobState.Complete)
      }
    }
  }
}
