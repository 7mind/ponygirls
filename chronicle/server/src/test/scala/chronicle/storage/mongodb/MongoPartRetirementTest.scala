package chronicle.storage.mongodb

import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.JobState
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.{Query, WriteUnit}
import scala.concurrent.duration.*

final class MongoPartRetirementTest extends munit.FunSuite with MongoPublicationFixtures {
  private val embedding = IndexingStage.Embedding
  private val annotation = IndexingStage.Annotation
  private val output = Json.arr(Json.fromDoubleOrNull(1.0), Json.fromDoubleOrNull(0.0), Json.fromDoubleOrNull(0.0))

  private def keyFor(claim: Claim, stage: IndexingStage, ordinal: Int): CheckpointKey =
    IndexCheckpoints.key(claim, stage, 0, ordinal, "part-retirement-test", Json.fromInt(ordinal))
  private def checkpoint(storage: MongoStorage, claim: Claim, stage: IndexingStage, ordinal: Int): StoredCheckpoint = {
    val key = keyFor(claim, stage, ordinal)
    storage.checkpoint(claim, key, output)
    storage.reading(Work.get(_, Coordinates.of(claim, key))) match {
      case Some(own: StoredCheckpoint) => own
      case other => fail(s"the checkpoint was not accepted: $other")
    }
  }
  private def complete(storage: MongoStorage, claim: Claim): Unit =
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(claim.sessionId, 3, 3, 3, "root"))))

  private def rows(storage: MongoStorage, items: StoredWork*): Vector[(Boolean, Int)] = storage.reading { unit =>
    items.toVector.map { work =>
      val chunks = Values.collection.in(unit).all(Query(Values.ofWork(work.at).all).projected(ContentRows.only("_id"))).size
      Work.collection.in(unit).get(work.at.key).nonEmpty -> chunks
    }
  }
  private def reference(storage: MongoStorage, named: StoredCheckpoint, holder: Claim, run: UUID, ordinal: Int): StoredReference = {
    val key = keyFor(holder.copy(runId = run), named.at.stage, ordinal)
    val edge = StoredReference(Coordinates(holder.jobId, run, named.at.stage, named.at.window, ordinal), key.inputHash, named.output,
      holder.sessionId, holder.profile, holder.revision, named.at)
    storage.writing(unit => Work.inserting(edge).write(unit))
    edge
  }

  test("an exact live inbound edge keeps the named part, then ends and goes with the part; the holder's decisions and its other edge stay") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val part = checkpoint(storage, first, embedding, 0)
    val sibling = checkpoint(storage, first, embedding, 1)
    val decision = checkpoint(storage, first, annotation, 0)
    complete(storage, first)
    appended(storage, made, 4)
    val next = claimed(storage)
    val edge = reference(storage, part, next, next.runId, 0)
    val other = reference(storage, decision, next, next.runId, 0)
    val ended = reference(storage, part, next, UUID.randomUUID(), 0)
    val own = checkpoint(storage, next, embedding, 1)

    val log = new StatementLog(fixture)
    val statements = try log.during(storage.retire(first)) finally log.close()
    val probes = statements.filter(_.named == "ch_work query")
    val scanned = probes.filter(_.plan.exists(_.contains("stage: 1, kind: 1, _id: 1")))
    val reverse = probes.filter(_.plan.exists(_.contains("named: 1, _id: 1")))
    assert(scanned.nonEmpty && reverse.nonEmpty, probes.mkString("; "))
    assert(probes.forall(probe => !probe.scanned && probe.keys <= probe.answered + 1), probes.mkString("; "))
    assertEquals(rows(storage, part, sibling, decision, edge, other, ended, own),
      Vector(true -> 1, false -> 0, true -> 1, true -> 0, true -> 0, true -> 0, true -> 1))
    assertEquals(storage.checkpoint(next, keyFor(next, embedding, 0)), Some(output))
    complete(storage, next)
    // Completing a holder and retiring its own run does not take its outgoing references.
    storage.retire(next)
    assertEquals(rows(storage, part, edge, ended, own), Vector(true -> 1, true -> 0, true -> 0, false -> 0))
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, part, edge, ended, decision, other), Vector(false -> 0, false -> 0, false -> 0, true -> 1, true -> 0))
  }}

  test("the two retirement calls leave logically purged work to the physical eraser without touching an unrelated active run") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val purged = claimed(storage)
    val part = checkpoint(storage, purged, embedding, 0)
    val decision = checkpoint(storage, purged, annotation, 0)
    complete(storage, purged)
    source(storage, "b")
    val live = claimed(storage, "b")
    val held = checkpoint(storage, live, embedding, 0)
    assert(storage.mutations.mutate("a")(_.purge(purged.sessionId)))

    assertEquals(hooks(storage).acceptedParts(purged.jobId, embedding), 0)
    storage.retire(purged)
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, part, decision, held), Vector.fill(3)(true -> 1))
    assertEquals(jobOf(storage, live.jobId).state, JobState.Running)
    storage.maintenance.deletePurged.unsafeRunSync()
    storage.retire(purged)
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, part, decision, held), Vector(false -> 0, false -> 0, true -> 1))
  }}

  test("a failed head, an expired running job and a job without a source are not eligible; only moving the failed job below the head ends it") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val failed = claimed(storage)
    val part = checkpoint(storage, failed, embedding, 0)
    val pinned = checkpoint(storage, failed, embedding, 1)
    val missingHolder = reference(storage, pinned, failed.copy(jobId = UUID.randomUUID()), UUID.randomUUID(), 1)
    storage.fail(failed, IndexingBudget.exceededCode)
    source(storage, "b")
    val running = claimed(storage, "b")
    val leased = checkpoint(storage, running, embedding, 0)
    lapse(storage, running.jobId)
    source(storage, "a")
    val missing = claimed(storage)
    val orphan = checkpoint(storage, missing, embedding, 0)
    complete(storage, missing)
    storage.writing(unit => assert(Sources.collection.in(unit).delete(missing.sessionId.toString)))

    List(failed, running, missing).foreach(storage.retire)
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, part, pinned, leased, orphan), Vector.fill(4)(true -> 1))
    appended(storage, made, 4)
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, part, pinned, leased, orphan, missingHolder), Vector(false -> 0, true -> 1, true -> 1, true -> 1, true -> 0))
  }}


  private final class Around extends UnitSeam {
    var beforeCommit: () => Unit = () => ()
    var afterCommit: () => Unit = () => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      val answer = work(unit)
      if (name == Units.RetireParts && unit.wrote) beforeCommit()
      answer
    }
    def left(name: String): Unit = if (name == Units.RetireParts) afterCommit()
    def part(part: StagedPart): Unit = ()
  }
  private def scaled(fixture: MongoFixture, bounds: UnitBounds, seam: UnitSeam): MongoStorage =
    beside(fixture, Limits.production.copy(unit = bounds), seam)

  for ((meter, fitsOne, fitsNone) <- List(("documents", UnitBounds(3, 18), UnitBounds(2, 18)), ("entries", UnitBounds(6, 9), UnitBounds(6, 8))))
    test(s"claim retirement: $meter admits the exact group, not its first non-fitting neighbour; a non-fitting group alone stays whole") { MongoFixture { fixture =>
      val storage = started(fixture)
      source(storage)
      val claim = claimed(storage)
      val parts = (0 to 1).map(checkpoint(storage, claim, embedding, _)).toVector
      val edges = parts.map(own => reference(storage, own, claim, UUID.randomUUID(), own.at.part))
      complete(storage, claim)
      val held = parts.zip(edges).flatMap((own, edge) => Vector(own, edge))
      val before = rows(storage, held*)
      val refused = intercept[StorageFailure](scaled(fixture, fitsNone, UnitSeam.none).retire(claim))
      assertEquals((refused.failureClass, refused.state), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
      assertEquals(rows(storage, held*), before)
      val seam = new Around
      val observed = scala.collection.mutable.ListBuffer.empty[Vector[(Boolean, Int)]]
      seam.afterCommit = () => { observed += rows(storage, held*); () }
      val narrow = scaled(fixture, fitsOne, seam)
      narrow.retire(claim)
      val empty = Vector.fill(4)(false -> 0)
      assertEquals(observed.toList, List(Vector(false -> 0, false -> 0, true -> 1, true -> 0), empty))
      val settled = head(storage)
      narrow.retire(claim)
      assertEquals((head(storage), rows(storage, held*)), (settled, empty))
    }}

  test("maintenance removes an exact-fit group before a live candidate without writing a cursor") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val live = checkpoint(storage, claim, embedding, 0)
    val ended = live.copy(at = live.at.copy(run = new UUID(0L, 0L)))
    assert(Keys.textOrder.lt(ended.at.key, live.at.key))
    storage.writing(unit => Work.inserting(ended).and(Values.writing(ended.place, Vector(output.noSpaces))).write(unit))
    val edge = reference(storage, ended, claim, ended.at.run, 1)
    val narrow = scaled(fixture, UnitBounds(3, 18), UnitSeam.none)
    val before = head(storage)
    val log = new StatementLog(fixture)
    val statements = try log.during(narrow.maintenance.retire.unsafeRunSync()) finally log.close()
    val cursorWrites = statements.filter(s => s.collection == PartRetiring.cursorRows.name && s.operation != "query")
    assertEquals(cursorWrites, Vector.empty[Statement])
    assertEquals(rows(storage, ended, edge, live), Vector(false -> 0, false -> 0, true -> 1))
    assertEquals(head(storage), before + 1)
    narrow.maintenance.retire.unsafeRunSync()
    assertEquals(head(storage), before + 1)
  }}

  test("an exact-fit batch can leave the cursor unchanged and still make progress to another fitting group") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val parts = (0 to 1).map(checkpoint(storage, claim, embedding, _)).toVector
    val edges = parts.map(own => reference(storage, own, claim, UUID.randomUUID(), own.at.part))
    complete(storage, claim)
    val narrow = scaled(fixture, UnitBounds(3, 18), UnitSeam.none)
    val before = head(storage)
    narrow.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, (parts ++ edges)*), Vector.fill(4)(false -> 0))
    assertEquals(head(storage), before + 2)
  }}

  test("maintenance reports a whole oversized group and its next pass reaches an unrelated fitting group") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val large = checkpoint(storage, claim, embedding, 0)
    val later = checkpoint(storage, claim, embedding, 1)
    val edges = (0 to 1).map(i => reference(storage, large, claim, UUID.randomUUID(), i))
    complete(storage, claim)
    val narrow = scaled(fixture, UnitBounds(3, 20), UnitSeam.none)
    val maintenance = narrow.maintenance.retire
    val held = Vector(large, later) ++ edges
    val before = rows(storage, held*)
    val refused = intercept[StorageFailure](maintenance.unsafeRunSync())
    assertEquals((refused.failureClass, refused.state), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    assertEquals(rows(storage, held*), before)
    maintenance.unsafeRunSync()
    assertEquals(rows(storage, held*), Vector(true -> 1, false -> 0, true -> 0, true -> 0))
  }}

  test("a refusal on the last retirement step leaves the group whole and the next epoch pass reaches collection") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val a = claimed(storage)
    source(storage, "b")
    val b = claimed(storage, "b")
    val (first, last) = if (Keys.textOrder.lt(a.jobId.toString, b.jobId.toString)) (a, b) else (b, a)
    // Seven exact-fit removals use the earlier steps. None can charge a cursor write beside its deletion.
    val prefixParts = 7
    val prefix = Vector.tabulate(prefixParts) { i =>
      val part = checkpoint(storage, first, embedding, i)
      Vector(part, reference(storage, part, first, UUID.randomUUID(), i))
    }.flatten
    val large = checkpoint(storage, first, embedding, prefixParts)
    val held = Vector(large) ++ Vector.tabulate(2)(i => reference(storage, large, first, UUID.randomUUID(), i))
    val later = checkpoint(storage, last, embedding, 0)
    Vector(first, last).foreach(complete(storage, _))
    val before = rows(storage, held*)
    val own = scaled(fixture, UnitBounds(3, 20), UnitSeam.none).maintenance
    val log = new WorkerLog

    (for {
      gates <- Queue.unbounded[IO, Deferred[IO, Unit]]
      collected <- cats.effect.Ref.of[IO, Int](0)
      steps = new StorageMaintenance {
        def pruneCandidates: IO[Unit] = own.pruneCandidates
        def deletePurged: IO[Unit] = own.deletePurged
        def sweepUploads: IO[Unit] = own.sweepUploads
        def tune: IO[Unit] = own.tune
        def sweepStaged: IO[Unit] = own.sweepStaged
        def retire: IO[Unit] = own.retire
        def collectIndex: IO[Unit] = own.collectIndex *> collected.update(_ + 1)
      }
      _ <- EpochMaintenance.resource(steps, log.logger, EpochMaintenance.interval,
        _ => Deferred[IO, Unit].flatMap(gate => gates.offer(gate) *> gate.get)).use { _ =>
        def advance = gates.take.timeout(10.seconds)
        for {
          start <- advance
          _ <- start.complete(())
          next <- advance
          count <- collected.get
          _ <- IO.blocking {
            assertEquals(count, 0)
            assertEquals(log.lines.size, 1)
            assertEquals(rows(storage, prefix*), Vector.fill(prefix.size)(false -> 0))
            assertEquals(rows(storage, held*), before)
            assertEquals(rows(storage, later), Vector(true -> 1))
          }
          _ <- next.complete(())
          _ <- advance
          count <- collected.get
          _ <- IO.blocking {
            assertEquals(count, 1)
            assertEquals(rows(storage, held*), before)
            assertEquals(rows(storage, later), Vector(false -> 0))
            assertEquals(log.lines.size, 1)
            assert(log.lines.head.contains(large.at.key), log.lines.head)
          }
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}

  for (lost <- List(false, true)) test(s"reopen after ${if (lost) "a lost commit reply" else "a refusal before commit"} resumes after the committed prefix without removing part of a group") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val parts = (0 to 2).map(checkpoint(storage, claim, embedding, _)).toVector
    val edges = parts.map(own => reference(storage, own, claim, UUID.randomUUID(), own.at.part))
    complete(storage, claim)
    val view = viewOf(storage, claim.sessionId)
    val held = parts.zip(edges).flatMap((own, edge) => Vector(own, edge))
    val seam = new Around
    val failure = if (lost) StorageFailureClass.OutcomeUnknown else StorageFailureClass.Fault
    var attempted = 0
    var answered = 0
    def failSecond(number: Int): Unit = if (number == 2) throw StorageFailure(failure, None, new IllegalStateException("injected retirement fault"))
    seam.beforeCommit = () => { attempted += 1; if (!lost) failSecond(attempted) }
    seam.afterCommit = () => { answered += 1; if (lost) failSecond(answered) }
    val bounds = UnitBounds(4, 10)
    val narrow = scaled(fixture, bounds, seam)
    assertEquals(tried(narrow.maintenance.retire.unsafeRunSync()), Left(failure))
    assertEquals(attempted, 2)
    val present = Vector(true -> 1, true -> 0)
    val gone = Vector.fill(2)(false -> 0)
    assertEquals(rows(storage, held*), gone ++ (if (lost) gone else present) ++ present)
    val reopened = scaled(fixture, bounds, UnitSeam.none)
    reopened.maintenance.retire.unsafeRunSync()
    assertEquals(rows(reopened, held*), Vector.fill(6)(false -> 0))
    assertEquals((jobOf(reopened, claim.jobId).state, viewOf(reopened, claim.sessionId)), (JobState.Complete, view))
  }}

  test("another process's purge conflicts with a planned part removal and keeps the physical group for deletePurged") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val part = checkpoint(storage, claim, embedding, 0)
    val edge = reference(storage, part, claim, UUID.randomUUID(), 0)
    complete(storage, claim)
    val seam = new Around
    val other = beside(fixture)
    seam.beforeCommit = () => assert(other.mutations.mutate("a")(_.purge(claim.sessionId)))
    val racing = beside(fixture, seam = seam)
    assertEquals(tried(racing.retire(claim)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(rows(other, part, edge), Vector(true -> 1, true -> 0))
    other.retire(claim)
    other.maintenance.retire.unsafeRunSync()
    assertEquals(rows(other, part, edge), Vector(true -> 1, true -> 0))
    other.maintenance.deletePurged.unsafeRunSync()
    assertEquals(rows(other, part, edge), Vector(false -> 0, false -> 0))
  }}


  test("a cursor persists across a pass full of pinned candidates and wraps back to an earlier one when its run ends") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val first = checkpoint(storage, claim, embedding, 0)
    val late = first.copy(at = first.at.copy(run = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")))
    // A long prefix under the current run is still resumable; its old run sorts after that prefix.
    val pending = (1 to 2050).map(index => first.copy(at = first.at.copy(part = index))).toVector
    val staged = pending :+ late
    storage.writing { unit =>
      Work.collection.in(unit).insertAll(staged.map(Work.document))
      staged.foreach(own => Values.writing(own.place, Vector(output.noSpaces)).write(unit))
    }
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(rows(storage, first, late), Vector.fill(2)(true -> 1))
    val reopened = beside(fixture)
    reopened.maintenance.retire.unsafeRunSync()
    assertEquals(rows(reopened, first, late), Vector(true -> 1, false -> 0))
    complete(storage, claim)
    reopened.maintenance.retire.unsafeRunSync()
    assertEquals(rows(reopened, first, pending.last), Vector(false -> 0, true -> 1))
    reopened.maintenance.retire.unsafeRunSync()
    assertEquals(rows(reopened, pending.last), Vector(false -> 0))
  }}

  test("large chunks are measured by indexed probes and put fitting groups in separate commits") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val value = Json.fromString("界" * (11 * 1024 * 1024))
    val keys = (0 to 1).map(keyFor(claim, embedding, _))
    keys.foreach(storage.checkpoint(claim, _, value))
    val parts = storage.reading(unit => keys.map(key => Work.get(unit, Coordinates.of(claim, key)).get))
    complete(storage, claim)
    val seam = new Around
    val committed = scala.collection.mutable.ListBuffer.empty[Vector[Boolean]]
    seam.afterCommit = () => { committed += rows(storage, parts*).map(_._1); () }
    val log = new StatementLog(fixture)
    val sent = try log.during(beside(fixture, seam = seam).retire(claim)) finally log.close()
    assertEquals(committed.toList, List(Vector(false, true), Vector(false, false)))
    assertEquals(rows(storage, parts*), Vector.fill(2)(false -> 0))
    val measured = sent.filter(_.named == "ch_values aggregate")
    assert(measured.nonEmpty && measured.forall(statement => !statement.scanned && statement.keys <= statement.answered + 1), measured.mkString("; "))
  }}

}
