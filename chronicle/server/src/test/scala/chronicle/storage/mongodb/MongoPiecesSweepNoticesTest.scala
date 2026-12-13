package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.PiecesPreparationContract.{Owner, request, rows}
import chronicle.PiecesPreparationJournal.{Attempt, Key, Origin, State, pending}
import chronicle.api.JobState
import java.lang.management.ManagementFactory
import java.time.Clock

final class MongoPiecesSweepNoticesTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val vector = PiecesCarryFixture.OrdinaryVector

  private def claim(f: MongoPiecesFixture.Case): Claim = f.archive.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get

  test("only the committed legacy-only successor makes a predecessor receipt collectible, without changing its pin") { timed("switch") { database =>
    val f = new MongoPiecesFixture.Case(database, config, IndexProfileCatalog.current(config))
    val log = new WorkerLog
    def latest(key: Key) = f.archive.searchUnits.get.readForFill((native, _, _, _) => MongoPiecesJournal.read(native).latest(key))
    val original = request(2, None, 0)
    val id = f.archive.ingest(Owner, original).sessionId
    val first = claim(f)
    assert(f.archive.publishProblems(first, rows(first, 1, vector)))
    def pointer = f.archive.session(Owner, id).view.generationId
    val old = Key(id, pointer.get)
    val receipt = latest(old).get
    assert(receipt.receipt.nonEmpty)
    val pin = f.readIndex((p, _) => p.manifestHead(id.toString))
    assert(pin.nonEmpty)
    assertEquals(notices(database).size, 0)
    val sweep = new MongoPiecesSweep(f.archive)

    f.archive.ingest(Owner, request(3, Some(original.source), 1))
    sweep.pass(log.logger)
    assertEquals(latest(old), Some(receipt))
    assertEquals(notices(database).size, 0)
    val next = claim(f)
    assert(!f.withoutPreparation(f.expireAtCompletion(next)(f.archive.publishProblems(next, rows(next, 1, vector)))))
    def state = f.archive.reading(JobDocs.get(_, next.jobId)).get.state
    assertEquals((pointer, state, latest(old)), (Some(old.candidate), JobState.Running, Some(receipt)))
    assertEquals(notices(database).size, 0)
    sweep.pass(log.logger)
    assertEquals(latest(old), Some(receipt))

    assert(f.withoutPreparation(f.archive.publishProblems(next, rows(next, 1, vector))))
    assertNotEquals(pointer, Some(old.candidate))
    assertEquals(state, JobState.Complete)
    assertEquals(noticeIds(database), Set(old.session.toString + "/" + old.candidate.toString))
    sweep.pass(log.logger)
    assertEquals(latest(old), None)
    assertEquals(f.readIndex((p, _) => p.manifestHead(id.toString)), pin)
  }}

  private def timed(name: String)(work: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(work) finally
      println(f"MongoDB sweep notices $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  private def notices(db: MongoFixture) = db.db.rows(MongoPiecesSweepNotices.collection.name)
  private def noticeIds(db: MongoFixture): Set[String] = notices(db).iterator.map(_.getString("_id").getValue).toSet

  private def start(f: MongoPiecesUpkeepFixture): Claim = {
    val made = f.archive.ingest(Owner, request(2, None, 0))
    val claim = f.claim()
    assertEquals(claim.sessionId, made.sessionId)
    claim
  }
  private def seal(f: MongoPiecesUpkeepFixture, c: Claim): Attempt = {
    val stopped = new IllegalStateException("sealed checkpoint committed")
    var saved = Option.empty[Attempt]
    val error = intercept[IllegalStateException] {
      f.afterCommit(() => f.latest(Key(c.sessionId, f.staged(c))).filter(_.state == State.Sealed).foreach { a =>
        saved = Some(a)
        throw stopped
      })(f.archive.publishProblems(c, rows(c, 1, vector)))
    }
    assert(error eq stopped)
    saved.get
  }
  private def publishAndReplace(f: MongoPiecesUpkeepFixture): Attempt = {
    val original = request(2, None, 0)
    val id = f.archive.ingest(Owner, original).sessionId
    val first = f.claim()
    assertEquals(first.sessionId, id)
    assert(f.archive.publishProblems(first, rows(first, 1, vector)))
    val old = f.latest(Key(id, f.archive.session(Owner, id).view.generationId.get)).get
    f.archive.ingest(Owner, request(3, Some(original.source), 1))
    val next = f.claim()
    assertEquals(next.sessionId, id)
    assert(f.legacyPublication(f.archive.publishProblems(next, rows(next, 1, vector))))
    old
  }

  test("a discarded purge intent leaves no notice; committed headless purge drains only the detached journal") {
    timed("headless purge") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val c = start(f)
      val neighbor = start(f)
      assert(f.archive.publishProblems(neighbor, rows(neighbor, 1, vector)))
      val other = f.archive.session(Owner, neighbor.sessionId).view.generationId.get
      val otherReceipt = f.latest(Key(neighbor.sessionId, other)).get
      val a = seal(f, c)
      val source = c.sessionId.toString
      val original = f.readIndex((p, _) => p.incarnation(source))
      assert(original.live)
      assertEquals(f.readIndex((p, _) => p.manifestHead(source)), None)
      f.archive.fail(c, IndexingBudget.exceededCode, IndexingStage.Publication)
      new MongoPiecesSweep(f.archive).pass(f.log.logger)
      assertEquals(f.latest(a.key), Some(a.retired(true)))

      val cancel = DomainError("fixture", "cancel purge intent")
      f.archive.mutations.mutate(Owner) { owner =>
        owner.attempt[Unit] { assert(owner.purge(c.sessionId)); throw cancel } { case e if e eq cancel => () }
      }
      assertEquals(f.archive.session(Owner, c.sessionId).id, c.sessionId)
      assertEquals(f.readIndex((p, _) => p.incarnation(source)), original)
      assertEquals(notices(database).size, 0)
      f.purge(c.sessionId)
      assertEquals(intercept[DomainError](f.archive.session(Owner, c.sessionId)).code, "not-found")
      assertEquals(noticeIds(database), Set(source))
      f.restart()
      val later = f.joined((_, p) => p.createIncarnation(source, p.incarnation(source))(true))
      assert(later.epoch > original.epoch)
      val before = f.indexRows
      val sweep = new MongoPiecesSweep(f.archive, 1)
      sweep.pass(f.log.logger)
      assertEquals(f.latest(a.key), None)
      sweep.pass(f.log.logger)
      assertEquals(notices(database).size, 0)
      assertEquals(f.indexRows, before)
      assertEquals(f.readIndex((p, _) => p.incarnation(source)), later)
      assertEquals(f.latest(otherReceipt.key), Some(otherReceipt))
    }
  }

  private def busyFirstNotice(f: MongoPiecesUpkeepFixture): (MongoPiecesSweep, Attempt, Attempt) = {
    val ordered = Vector.fill(2)(publishAndReplace(f)).sortBy(_.key.session.toString)
    val first = ordered.head
    val second = ordered.last
    f.restart()
    val sweep = new MongoPiecesSweep(f.archive, 1)
    val busy = StorageFailure(StorageFailureClass.ConflictWithWriter, None, new IllegalStateException("notice writer busy"))
    f.beforeCommit = (name, _) => if (name == MongoPiecesSweepNotices.PruneUnit) throw busy
    try sweep.pass(f.log.logger) finally f.beforeCommit = (_, _) => ()
    assertEquals(f.latest(first.key), Some(first))
    assertEquals(f.latest(second.key), Some(second))
    sweep.pass(f.log.logger)
    assertEquals(f.latest(first.key), Some(first))
    assertEquals(f.latest(second.key), None)
    (sweep, first, second)
  }

  test("a busy first notice after reopen gives its neighbor a turn, and late retirement requeues its marker") {
    timed("fairness and late retirement") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val (sweep, first, _) = busyFirstNotice(f)
      sweep.pass(f.log.logger)
      assertEquals(f.latest(first.key), None)
      sweep.pass(f.log.logger)
      sweep.pass(f.log.logger)
      assertEquals(notices(database).size, 0)

      val late = pending(first.key, 1, first.binding.copy(origin = Origin.PublishedFill, indexed = None))
      f.joined((journal, _) => journal.record(late, None))
      sweep.pass(f.log.logger)
      assertEquals(f.latest(late.key), Some(late.retired(false)))
      assertEquals(notices(database).size, 1)
      sweep.pass(f.log.logger)
      assertEquals(f.latest(late.key), None)
      sweep.pass(f.log.logger)
      assertEquals(notices(database).size, 0)
    }
  }

  private def pendingAnchor(f: MongoPiecesUpkeepFixture): (Claim, Attempt) = {
    val original = request(2, None, 0)
    f.archive.ingest(Owner, original)
    val first = f.claim()
    assert(f.archive.publishProblems(first, rows(first, 1, vector)))
    f.archive.ingest(Owner, request(3, Some(original.source), 1))
    val second = f.claim()
    assert(f.legacyPublication(f.archive.publishProblems(second, rows(second, 1, vector))))
    f.archive.ingest(Owner, request(4, Some(original.source), 2))
    val third = f.claim()
    val a = seal(f, third)
    f.archive.fail(third, IndexingBudget.exceededCode, IndexingStage.Publication)
    new MongoPiecesSweep(f.archive, 1).pass(f.log.logger)
    assertEquals(f.latest(a.key), Some(a.retired(true)))
    (third, a)
  }

  test("a moved anchor walk strips only older incarnations and keeps the retry's latest ordinal") {
    timed("detached retry anchor") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val (third, a) = pendingAnchor(f)
      val id = third.sessionId
      val token = a.stage.get
      val nextLife = f.search.writeJoined(MongoSearchUnits.Switches(1, 0)) { (_, _, p, _) =>
        p.purgeManifest(token.source, token.incarnation)
        p.createIncarnation(token.source, p.incarnation(token.source))(true)
      }
      val before = f.indexRows
      f.restart()
      new MongoPiecesSweep(f.archive, 1).pass(f.log.logger)
      assertEquals(f.latest(a.key), Some(a.retired(false)))
      assertEquals(f.indexRows, before)
      assertEquals(f.readIndex((p, _) => p.incarnation(id.toString)), nextLife)
      f.archive.mutations.mutate(Owner)(_.retryJob(third.jobId))
      val again = f.claim()
      assert(f.archive.publishProblems(again, rows(again, 1, vector)))
      val installed = f.latest(a.key).get
      assertEquals(installed.number, a.number + 1)
      assert(installed.receipt.nonEmpty)
    }
  }

  test("a persistently over-budget receipt does not starve a later one-document acknowledgement") {
    timed("persistent notice refusal") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val (_, first, second) = busyFirstNotice(f)
      def saved = (notices(database), f.journalRows, f.indexRows)
      val firstId = first.key.session.toString + "/" + first.key.candidate.toString
      val secondId = second.key.session.toString + "/" + second.key.candidate.toString
      assertEquals(noticeIds(database), Set(firstId, secondId))
      val entries = MongoPiecesJournalDocs.collection.entries + MongoPiecesSweepNotices.collection.entries
      f.restart(UnitBounds(1, entries))
      val sweep = new MongoPiecesSweep(f.archive, 1)
      def refuse(): Unit = {
        val before = saved
        val error = intercept[Throwable](sweep.pass(f.log.logger))
        assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
        assertEquals(saved, before)
      }
      refuse()
      sweep.pass(f.log.logger)
      assertEquals(noticeIds(database), Set(firstId))
      assertEquals(f.latest(first.key), Some(first))
      refuse()
    }
  }

  test("a receipt refusal cannot take the anchor walk's turn even when both notices fit the pass budget") {
    timed("independent anchor turn") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val ordered = Vector.fill(2)(publishAndReplace(f)).sortBy(_.key.session.toString)
      val first = ordered.head
      val second = ordered.last
      f.restart()
      val setup = new MongoPiecesSweep(f.archive, 1)
      val busy = StorageFailure(StorageFailureClass.ConflictWithWriter, None, new IllegalStateException("notice writer busy"))
      def busyOn(unit: String): Unit = {
        f.beforeCommit = (name, _) => if (name == unit) throw busy
        try setup.pass(f.log.logger) finally f.beforeCommit = (_, _) => ()
      }
      busyOn(MongoPiecesSweepNotices.PruneUnit)
      assertEquals(f.latest(first.key), Some(first))
      assertEquals(f.latest(second.key), Some(second))
      busyOn(MongoPiecesSweepNotices.AnchorUnit)
      assertEquals(f.latest(first.key), Some(first))
      assertEquals(f.latest(second.key), None)
      assertEquals(notices(database).size, 2)

      val entries = MongoPiecesJournalDocs.collection.entries + MongoPiecesSweepNotices.collection.entries
      f.restart(UnitBounds(1, entries))
      val sweep = new MongoPiecesSweep(f.archive, 2)
      (1 to 4).foreach { _ =>
        val error = intercept[Throwable](sweep.pass(f.log.logger))
        assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
      }
      assertEquals(noticeIds(database), Set(first.key.session.toString + "/" + first.key.candidate.toString))
      assertEquals(f.latest(first.key), Some(first))
    }
  }

  test("receipt and anchor refusals give later notices and open attempts a turn before returning the first error") {
    timed("independent open turn") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val ordered = Vector.fill(2)(publishAndReplace(f)).sortBy(_.key.session.toString)
      val first = ordered.head
      val second = ordered.last
      val claim = start(f)
      val a = seal(f, claim)
      f.archive.fail(claim, IndexingBudget.exceededCode, IndexingStage.Publication)
      val receiptError = StorageFailure(StorageFailureClass.UnitTooLarge, None, new IllegalStateException("receipt refused"))
      val anchorError = StorageFailure(StorageFailureClass.Fault, None, new IllegalStateException("anchor refused"))
      val firstRow = MongoPiecesJournalDocs.id(first.key, first.number)
      f.beforeCommit = (name, unit) => {
        if (name == MongoPiecesSweepNotices.PruneUnit && MongoPiecesJournalDocs.collection.in(unit).get(firstRow).isEmpty)
          throw receiptError
        if (name == MongoPiecesSweepNotices.AnchorUnit) throw anchorError
      }
      val sweep = new MongoPiecesSweep(f.archive, 2)
      val error = try intercept[StorageFailure](sweep.pass(f.log.logger)) finally f.beforeCommit = (_, _) => ()
      assert(error eq receiptError)
      assert(error.getSuppressed.contains(anchorError))
      assertEquals(f.latest(first.key), Some(first))
      assertEquals(f.latest(second.key), None)
      assertEquals(f.latest(a.key), Some(a.retired(true)))
    }
  }

  test("overlapping purge and switch notices do not strand a marker behind the purge frontier") {
    timed("overlapping purge notices") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val (third, a) = pendingAnchor(f)
      f.purge(third.sessionId)
      assertEquals(notices(database).size, 2)
      f.restart()
      val before = f.indexRows
      val sweep = new MongoPiecesSweep(f.archive, 1)
      val busy = StorageFailure(StorageFailureClass.ConflictWithWriter, None, new IllegalStateException("anchor writer busy"))
      f.beforeCommit = (name, _) => if (name == MongoPiecesSweepNotices.AnchorUnit) throw busy
      try sweep.pass(f.log.logger) finally f.beforeCommit = (_, _) => ()
      assertEquals(f.latest(a.key), Some(a.retired(true)))
      // Each walk visits the narrow notice before wrapping, then checks the ends of the two walks.
      (1 to 4).foreach(_ => sweep.pass(f.log.logger))
      assertEquals(notices(database).size, 0)
      assertEquals(f.latest(a.key), None)
      assertEquals(f.indexRows, before)
    }
  }

  test("one fewer document credit refuses the combined receipt and notice write without advancing the durable frontier") {
    timed("envelope") { database =>
      val f = new MongoPiecesUpkeepFixture(database, config)
      val a = publishAndReplace(f)
      val clock = Clock.systemUTC()
      // Leave both collection turns empty, so a change in the index image could only be from the failed sweep.
      f.search.piecesCollection.run(f.log.logger, clock).unsafeRunSync()
      val before = (notices(database), f.journalRows, f.indexRows)
      val documents = 2 // One erased journal row and the notice frontier change.
      val entries = MongoPiecesJournalDocs.collection.entries + MongoPiecesSweepNotices.collection.entries
      val fits = UnitBounds(documents, entries)
      f.restart(fits.copy(documents = documents - 1))
      val turns = Set(Pieces, Heads).map(MongoPiecesCollection.stepName)
      val visited = scala.collection.mutable.Set.empty[String]
      f.beforeCommit = (name, _) => if (turns(name)) { visited += name; () }
      val error = try intercept[Throwable](f.upkeep.run(f.log.logger, clock).unsafeRunSync())
      finally f.beforeCommit = (_, _) => ()
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
      assertEquals(visited.toSet, turns)
      assertEquals((notices(database), f.journalRows, f.indexRows), before)

      f.restart(fits)
      val sweep = new MongoPiecesSweep(f.archive, 1)
      val start = System.nanoTime()
      sweep.pass(f.log.logger)
      val elapsed = (System.nanoTime() - start) / 1e6
      assertEquals(f.latest(a.key), None)
      assertEquals(f.indexRows, before._3)
      sweep.pass(f.log.logger)
      assertEquals(notices(database).size, 0)
      val anchorNotice = MongoPiecesSweepNotices.collection.entries
      println(f"MongoDB notice pass: one journal row examined, ${documents + 1}%d documents / ${entries + anchorNotice}%d entries in $elapsed%.2f ms; indivisible unit $documents%d / $entries%d; ${documents - 1}%d-document refusal rolled back")
    }
  }
}
