package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.PiecesPreparationContract.{Owner, request, rows}
import chronicle.PiecesPreparationJournal.*
import chronicle.api.JobState
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.{DescriptionSpec, DescriptionTarget, ManifestDescription, ManifestPin, ManifestVectorForm, RetrievalError, StageProgress}

final class MongoPiecesSweepTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val vector = PiecesCarryFixture.OrdinaryVector
  private val clock = Clock.systemUTC()
  private val count = PiecesPreparation.WorkingRows + 23
  private enum Stop {
    case Draft, Leaf, Seal
    def reached(a: Attempt): Boolean = this match {
      case Draft => a.description.nonEmpty && a.stage.isEmpty
      case Leaf => a.stage.nonEmpty && a.appended.next > 0 && a.state == State.Preparing
      case Seal => a.state == State.Sealed
    }
  }
  private def hold(f: MongoPiecesUpkeepFixture, c: Claim, supplied: ProblemRows, stop: Stop): Attempt = {
    val stopped = new IllegalStateException("checkpoint committed")
    var observed = Option.empty[Attempt]
    val failure = intercept[IllegalStateException] {
      f.afterCommit(() => f.latest(Key(c.sessionId, f.staged(c))).filter(stop.reached).foreach { a =>
        observed = Some(a)
        throw stopped
      })(f.archive.publishProblems(c, supplied))
    }
    assert(failure eq stopped)
    observed.get
  }
  private def started(f: MongoPiecesUpkeepFixture, n: Int): Claim = {
    val id = f.archive.ingest(Owner, request(n, None, 0)).sessionId
    val claim = f.claim()
    assertEquals(claim.sessionId, id)
    claim
  }
  private def job(f: MongoPiecesUpkeepFixture, c: Claim): StoredJob = f.archive.reading(JobDocs.get(_, c.jobId)).get
  private def expire(f: MongoPiecesUpkeepFixture, c: Claim): Unit = f.archive.writing { unit =>
    JobDocs.put(unit, JobDocs.get(unit, c.jobId).get.copy(until = Some(unit.now.minusSeconds(1L))))
  }
  private def failJob(f: MongoPiecesUpkeepFixture, c: Claim): Unit =
    f.archive.fail(c, IndexingBudget.exceededCode, IndexingStage.Publication)
  private def pass(f: MongoPiecesUpkeepFixture): Unit = f.upkeep.run(f.log.logger, clock).unsafeRunSync()
  private def gone(f: MongoPiecesUpkeepFixture, a: Attempt): Unit = {
    val error = intercept[RetrievalError] {
      a.stage match {
        case Some(t) => f.readIndex((p, _) => p.stageStatus(t))
        case None => f.joined((_, p) => p.applyDescription(a.description.get))
      }
    }
    assertEquals(error.code, "stale-claim")
  }

  for (stop <- Stop.values) test(s"ended $stop is settled in the journal and its staged payload reclaimed") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val c = started(f, count)
    val a = hold(f, c, rows(c, count, vector), stop)
    val life = f.readIndex((p, _) => p.incarnation(c.sessionId.toString))
    if (stop == Stop.Leaf) {
      expire(f, c)
      val next = f.claim()
      assertEquals(next.runId, c.runId)
      assertNotEquals(next.fence, c.fence)
    } else {
      failJob(f, c)
      assertEquals(job(f, c).state, JobState.Failed)
    }
    pass(f)
    assertEquals(f.latest(a.key), Some(a.retired(a.stage.nonEmpty)))
    gone(f, a)
    assertEquals(f.readIndex((p, _) => p.incarnation(c.sessionId.toString)), life)
    assertEquals(f.search.collectionBacklogs(Pieces).items, 0L)
    assert(!f.indexRows.exists(_.getString("_id").getValue.startsWith(f.piecePrefix(Pieces))),
      "no piece payload should remain in this headless pieces incarnation")
    if (stop == Stop.Seal) {
      f.archive.mutations.mutate(Owner)(_.retryJob(c.jobId))
      val next = f.claim()
      assertEquals(next.runId, c.runId)
      val trace = new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      assert(f.traceCarry(trace)(f.archive.publishProblems(next, rows(next, count, vector))))
      assertEquals(trace.begins.head.replaces, a.stage)
      val installed = f.latest(a.key).get
      assertEquals(installed.number, a.number + 1)
      assert(installed.receipt.exists(_.isInstanceOf[Receipt.Installed]))
      assertEquals(f.joined((j, _) => j.history(a.key)), Vector(installed))
    }
  }}

  test("a live seal survives a newer archive head and lease expiry alone, then resumes its exact checkpoint") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val original = request(2, None, 0)
    f.archive.ingest(Owner, original)
    val c = f.claim()
    val supplied = rows(c, 1, vector)
    val a = hold(f, c, supplied, Stop.Seal)
    val saved = job(f, c)
    val before = f.readIndex((p, _) => p.stageStatus(a.stage.get))
    f.archive.ingest(Owner, request(3, Some(original.source), 1))
    assertEquals(job(f, c), saved)
    pass(f)
    assertEquals(f.latest(a.key), Some(a))
    expire(f, c)
    pass(f)
    assertEquals(f.latest(a.key), Some(a))
    assertEquals(f.readIndex((p, _) => p.stageStatus(a.stage.get)), before)
    f.archive.writing(unit => JobDocs.put(unit, saved))
    assert(f.archive.publishProblems(c, supplied))
    assertEquals(f.latest(a.key).flatMap(_.receipt), a.stage.map(t => Receipt.Installed(ManifestPin(t.version, t.id))))
  }}

  test("a jobless draft follows the published pointer, not the newer archive head") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val original = request(2, None, 0)
    val id = f.archive.ingest(Owner, original).sessionId
    val c = f.claim()
    assert(f.legacyPublication(f.archive.publishProblems(c, rows(c, 1, vector))))
    val key = Key(id, f.archive.session(Owner, id).view.generationId.get)
    val a = f.joined { (j, p) =>
      val source = id.toString
      val life = p.createIncarnation(source, p.incarnation(source))(true)
      val progress = StageProgress.Empty
      val indexed = Indexed(life, None, ManifestVectorForm.Float32, progress.digest, 0, progress.digest, None)
      val binding = Binding(Origin.PublishedFill, c.owner, c.targetEpoch, c.indexingEpoch, c.profile, c.revision,
        c.revisionBinding.id, Some(key.candidate), 2, Some(indexed))
      val fresh = pending(key, 1, binding)
      val description = p.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(fresh.version.get, None, Set(Owner)),
        fresh.request, ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None), 0))
      val draft = fresh.copy(description = Some(description))
      j.record(draft, None)
      draft
    }
    f.archive.ingest(Owner, request(3, Some(original.source), 1))
    pass(f)
    assertEquals(f.latest(key), Some(a))
    val next = f.claim()
    assert(f.legacyPublication(f.archive.publishProblems(next, rows(next, 1, vector))))
    pass(f)
    assertEquals(f.latest(key), Some(a.retired(false)))
    gone(f, a)
  }}

  test("an open checkpoint for the old incarnation does not abandon the successor's exact token") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val c = started(f, 2)
    val supplied = rows(c, 1, vector)
    val old = hold(f, c, supplied, Stop.Seal)
    val oldToken = old.stage.get
    // Detach only the pieces incarnation, keeping the real archive authority so preparation can open a successor.
    f.search.writeJoined(MongoSearchUnits.Switches(1, 0)) { (_, _, p, _) => p.purgeManifest(oldToken.source, oldToken.incarnation) }
    val next = hold(f, c, supplied, Stop.Seal)
    assertEquals(next.key, old.key)
    assert(next.number > old.number)
    assert(next.stage.get.incarnation.epoch > oldToken.incarnation.epoch)
    val abandons = Vector.newBuilder[String]
    f.afterMutation = (_, op) => if (op == "abandonStage" || op == "abandonDescription") abandons += op
    pass(f)
    assertEquals(abandons.result(), Vector.empty[String])
    assertEquals(f.joined((j, _) => j.history(old.key)), Vector(next))
    assert(f.readIndex((p, _) => p.stageStatus(next.stage.get)).verification.exists(_.sealedVersion))
    gone(f, old)
    assert(f.archive.publishProblems(c, supplied))
  }}

  test("a native abandonment refusal rolls back without advancing, and still gives both queues a turn") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config, sweepBudget = 1)
    val pending = Vector.fill(2) {
      val c = started(f, 2)
      c -> hold(f, c, rows(c, 1, vector), Stop.Seal)
    }.sortBy(_._2.key.session.toString)
    pending.foreach((c, _) => failJob(f, c))
    val a = pending.head._2
    val later = pending.last._2
    val other = started(f, 2)
    assert(f.archive.publishProblems(other, rows(other, 1, vector)))
    f.purge(other.sessionId)
    val before = f.cursors
    val status = f.readIndex((p, _) => p.stageStatus(a.stage.get))
    val refusal = RetrievalError("conflict", "refused after native abandonment")
    f.afterMutation = (ns, op) => if (ns == Pieces.label && op == "abandonStage") throw refusal
    assert(intercept[RetrievalError](pass(f)) eq refusal)
    assertEquals(f.latest(a.key), Some(a))
    assertEquals(f.readIndex((p, _) => p.stageStatus(a.stage.get)), status)
    val after = f.cursors
    assert(after._1 > before._1 && after._2 > before._2)
    assertEquals(f.search.collectionBacklogs(Heads).items, 0L)
    assertEquals(f.search.collectionBacklogs(Pieces).items, 0L)
    f.afterMutation = (_, _) => ()
    pass(f)
    gone(f, a)
    assertEquals(f.latest(later.key), Some(later))
    pass(f)
    gone(f, later)
  }}

  test("a two-position pass takes a bounded wrap; reopening starts at the beginning") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val batch = Vector.fill(5) {
      val c = started(f, 2)
      c -> hold(f, c, rows(c, 1, vector), Stop.Seal)
    }.sortBy(_._2.key.session.toString)
    def dead(i: Int): Unit = failJob(f, batch(i)._1)
    def retired: Set[Int] = batch.indices.filter(i => f.latest(batch(i)._2.key).exists(_.state == State.Abandoned)).toSet
    var sweep = new MongoPiecesSweep(f.archive, 2)
    dead(1); dead(4)
    sweep.pass(f.log.logger)
    assertEquals(retired, Set(1))
    dead(0)
    f.restart()
    sweep = new MongoPiecesSweep(f.archive, 2)
    sweep.pass(f.log.logger)
    assertEquals(retired, Set(0, 1))
    dead(2)
    sweep.pass(f.log.logger)
    assertEquals(retired, Set(0, 1, 4))
    dead(3)
    sweep.pass(f.log.logger)
    assertEquals(retired, batch.indices.toSet)
    batch.foreach((_, a) => gone(f, a))
  }}

  test("a full default page settles at most its examination budget, and a sealed row refuses whole above the unit debit") { MongoFixture { database =>
    val f = new MongoPiecesUpkeepFixture(database, config)
    val c = started(f, 2)
    val a = hold(f, c, rows(c, 1, vector), Stop.Seal)
    failJob(f, c)
    val other = Vector.tabulate(PiecesSweep.attemptsPerPass) { i =>
      // Ended, tokenless historical rows isolate the page bound from the cost of staging product payloads.
      pending(Key(new UUID(-1L, -1L), new UUID(0L, i.toLong)), 1, a.binding.copy(indexed = None))
    }
    f.joined((j, _) => other.foreach(j.record(_, None)))
    val before = f.journalRows -> f.indexRows
    // The sealed path writes the life guard, stage and description retirement, two work rows and the journal.
    val documents = 6
    val entries = 5 + MongoPiecesJournalDocs.collection.entries + 2 // five adapter _ids, journal _id plus secondary keys, two changed keys
    val bounds = UnitBounds(documents, entries)
    f.restart(bounds.copy(documents = documents - 1))
    val low = new MongoPiecesSweep(f.archive)
    val failure = intercept[Throwable](low.pass(f.log.logger))
    assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(f.journalRows -> f.indexRows, before)

    f.restart(bounds)
    val sweep = new MongoPiecesSweep(f.archive)
    val start = System.nanoTime()
    sweep.pass(f.log.logger)
    val elapsed = (System.nanoTime() - start) / 1e6
    gone(f, a)
    assertEquals(f.latest(a.key), Some(a.retired(true)))
    assertEquals(other.count(p => f.latest(p.key).exists(_.open)), 1)
    assertEquals(f.latest(other.last.key), Some(other.last))
    sweep.pass(f.log.logger)
    assert(!other.exists(p => f.latest(p.key).exists(_.open)))
    println(f"MongoDB sweep envelope: ${PiecesSweep.attemptsPerPass}%d joined examinations ($documents%d documents / $entries%d index entries for the sealed unit) in $elapsed%.2f ms; ${documents - 1}%d-document refusal rolled back")
  }}
}
