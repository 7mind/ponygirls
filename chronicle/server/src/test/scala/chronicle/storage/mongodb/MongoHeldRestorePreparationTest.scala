package chronicle.storage.mongodb

import chronicle.*
import java.util.concurrent.FutureTask
import ponygirls.auth.IndexingChoice
import ponygirls.mongodb.Doc
import ponygirls.retrieval.*

final class MongoHeldRestorePreparationTest extends munit.FunSuite {
  import MongoHeldFixture.*
  import HeldRestorePreparation.{Cursor, Outcome}
  import HeldRestoreJournal.Phase

  private def more(out: Outcome): Cursor = out match {
    case Outcome.More(at) => at
    case other => fail(s"expected restore checkpoint, got $other")
  }
  private def point(c: Case): (Incarnation, Option[ManifestHead]) = c.index(i => (i.incarnation(c.id.toString), i.manifestHead(c.id.toString)))
  private def uninstalled(c: Case, r: HeldRestoreJournal.Row): StageStatus = {
    val stage = r.stage.get.stage
    assertEquals(point(c), (stage.incarnation, None))
    assertEquals(r.receipt, None)
    val actual = c.index(_.stageStatus(stage))
    assertEquals(actual, StageStatus(r.appended, r.verification, None))
    actual
  }
  private def row(c: Case): Option[HeldRestoreJournal.Row] = c.preparation.unit(c.id, false)(_.journal.current)
  private def drive(c: Case, start: Outcome, stop: => Boolean): Outcome = {
    var result = start
    var steps = 0
    while (result.isInstanceOf[Outcome.More] && steps < 80 && !stop) {
      result = c.preparation.writer.advance(more(result), width)
      steps += 1
    }
    result
  }
  private def toAppend(c: Case): Cursor = more(drive(c, c.preparation.writer.open(c.id), row(c).exists(_.phase == Phase.Append)))
  private def prepared(out: Outcome): Outcome.Prepared = out match {
    case value: Outcome.Prepared => value
    case other => fail(s"expected prepared, got $other")
  }

  test("real append with a lost reply reopens on the exact prefix and borrows only in the successor scope") {
    timed("restore lost append", inherited = true) { c =>
      val source = c.id.toString
      val consent = c.storage.indexing()
      val before = point(c)
      val start = c.preparation.writer.open(c.id)
      assert(!before._1.live)
      assertEquals(c.journal(), None)
      val created = c.preparation.writer.advance(more(start), width)
      assertEquals(point(c), (before._1.copy(live = true), None))
      assertEquals(c.journal(), None)
      val append = more(drive(c, created, row(c).exists(_.phase == Phase.Append)))
      val prior = row(c).get
      assertEquals(uninstalled(c, prior).appended, StageProgress.Empty)
      c.seam.after = Some(() => ())
      val after = c.preparation.writer.advance(append, width)
      val committed = row(c).get
      assert(committed.appended.next > prior.appended.next)
      assertEquals(uninstalled(c, committed).appended, committed.appended)
      c.reopen { fresh =>
        assertEquals(fresh.writer.open(c.id), after)
        fresh.unit(c.id, false) { joined =>
          assertEquals(joined.journal.current, Some(committed))
          assertEquals(joined.index.stageStatus(committed.stage.get.stage).appended, committed.appended)
        }
      }
      val handoff = prepared(drive(c, after, false))
      assertEquals(handoff.row.appended.next, c.scope.runs.map(r => r.hi - r.lo).sum)
      assert(uninstalled(c, handoff.row).verification.exists(_.sealedVersion))
      val search = c.storage.searchUnits.get
      val (escaped, authority) = c.storage.writing { unit =>
        search.jointOn(unit, MongoSearchUnits.Switches(1, 0)) { (scope, pieces, _) =>
          val lane = c.preparation
          lane.joined(unit, c.id, pieces, scope, false) { joined =>
            lane.writer.withPrepared(joined, handoff) { (proof, authorize) =>
              assert(proof.verify(HeldAccess.Import(handoff.row.effective)))
              assertEquals(authorize(), Some(handoff.row.effective.target.authority))
              val foreign = new FutureTask[Boolean](() => {
                intercept[IllegalStateException](proof.verify(HeldAccess.Import(handoff.row.effective)))
                true
              })
              val thread = new Thread(foreign, "foreign-held-proof")
              thread.start()
              assert(foreign.get())
              proof -> authorize
            }
          }
        }
      }
      intercept[IllegalStateException](escaped.verify(HeldAccess.Import(handoff.row.effective)))
      intercept[IllegalStateException](authority())
      assertEquals(c.index(_.manifestHead(source)), None)
      assertEquals(c.storage.indexing(), consent)
    }
  }

  test("an aborted native append resumes from the exact before observation") { timed("aborted append") { c =>
    val append = toAppend(c)
    val before = row(c).get
    c.seam.abort = true
    val advanced = c.preparation.writer.advance(append, width)
    val after = row(c).get
    assertEquals(after.cursor.sequence, before.cursor.sequence + 1)
    assertEquals(uninstalled(c, after).appended, StageProgress(after.seal.binding.count, after.seal.request.held.contentDigest))
    assertEquals(c.preparation.writer.open(c.id), advanced)
  }}

  test("a purge after the append commit cannot certify a mixed observation") { timed("mixed append") { c =>
    val append = toAppend(c)
    val prior = row(c).get
    c.seam.after = Some(() => MongoAccountHooks.purge(c.storage, c.id))
    val error = intercept[StorageFailure](c.preparation.writer.advance(append, width))
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.OutcomeUnknown))
    val committed = row(c).get
    assert(committed.appended.next > prior.appended.next)
    assertEquals(c.preparation.writer.open(c.id), Outcome.Absent)
    assertEquals(c.index(_.manifestHead(c.id.toString)), None)
  }}

  test("restoring changed source bytes cannot repair the accepted append fold") { timed("substituted append") { c =>
    val append = toAppend(c)
    val run = c.scope.runs.head
    val key = PieceDocs.key(run.origin, run.lo)
    val old = c.edit(SearchDocs.vectors, key)(_.put(SearchDocs.Embedding, Doc.vector(Array(0.5f, -0.5f, 0.125f))))
    val verifying = c.preparation.writer.advance(append, width)
    val staged = row(c).get
    assertEquals(staged.phase, Phase.Verify)
    assertEquals(staged.appended.next, staged.seal.binding.count)
    assertNotEquals(staged.appended.digest, staged.seal.request.held.contentDigest)
    c.put(SearchDocs.vectors, old)
    assertEquals(c.preparation.writer.advance(more(verifying), width),
      Outcome.Rejected(staged.cursor.copy(sequence = staged.cursor.sequence + 1), HeldRestoreJournal.Refusal.ContentChanged))
    assertEquals(c.journal(), None)
    assertEquals(row(c).map(_.phase), Some(Phase.ContentChanged))
    assertEquals(c.index(_.manifestHead(c.id.toString)), None)
    val reopened = prepared(drive(c, c.preparation.writer.open(c.id), false))
    assertNotEquals(reopened.token, staged.stage.get)
    assertEquals(reopened.row.appended.digest, staged.seal.request.held.contentDigest)
    assertEquals(reopened.row.effective.target.replaces, staged.stage.map(_.stage))
  }}

  test("cycling consent invalidates a sealed proof even though the new proof digests the same content") { timed("consent cycle") { c =>
    val append = toAppend(c)
    val prior = row(c).get
    c.preference(IndexingChoice.Disable)
    c.preference(IndexingChoice.Enable)
    assertEquals(c.preparation.writer.advance(append, width), Outcome.Stale)
    assertEquals(row(c), Some(prior))
    val after = prepared(drive(c, c.preparation.writer.open(c.id), false))
    assertNotEquals(after.row.cursor.attempt, prior.cursor.attempt)
    assertEquals(after.row.seal.request.held, prior.seal.request.held)
    assert(uninstalled(c, after.row).verification.exists(_.sealedVersion))
  }}

  test("an ordinary omission must be reconciled before the creation or proof of a target life") {
    timed("ordinary omission", size = 2, omission = true) { c =>
      val before = point(c)
      assertEquals(c.preparation.writer.open(c.id), Outcome.Reconcile(PiecesPreparationJournal.Key(c.id, c.key)))
      assertEquals(point(c), before)
      assertEquals(c.journal(), None)
      assertEquals(row(c), None)
    }
  }
}
