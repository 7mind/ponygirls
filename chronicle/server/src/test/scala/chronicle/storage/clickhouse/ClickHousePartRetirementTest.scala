package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.JobState
import io.circe.Json
import java.util.UUID

final class ClickHousePartRetirementTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val embedding = IndexingStage.Embedding
  private val annotation = IndexingStage.Annotation
  private val value = Json.arr(Json.arr(Json.fromDoubleOrNull(1.0)))
  private val hash = Some(IndexCheckpoints.hash(value))
  private def claimed(storage: ClickHouseStorage): Claim = {
    val receipt = storage.ingest("a", revision(identity(), 0, List("m0" -> "piece")))
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).getOrElse(fail("no claim"))
    assertEquals(claim.jobId, receipt.jobId)
    claim
  }
  private def checkpointKey(of: Claim, stage: IndexingStage, part: Int): CheckpointKey =
    IndexCheckpoints.key(of, stage, 0, part, "native retirement fixture", Json.fromInt(part)).copy(contentHash = hash)
  private def checkpoint(storage: ClickHouseStorage, of: Claim, stage: IndexingStage, part: Int): StoredCheckpoint = {
    storage.checkpoint(of, checkpointKey(of, stage, part), value)
    storage.reading(view => CkptRow.value(view.get(Ckpt.name, CkptRow.key(of.jobId, of.runId, stage, 0, part)).get))
  }
  private def edge(holder: Claim, part: Int, to: StoredCheckpoint): StoredReference =
    StoredReference(holder.jobId, holder.runId, to.stage, 0, part, to.input, to.job, to.run, to.stage, to.window, to.part, to.output)
  private def setJob(storage: ClickHouseStorage, holder: UUID)(change: StoredJob => StoredJob): Unit = storage.writing { view =>
    JobRows.put(view, change(JobRows.value(Job, view.get(Job.name, Job.key(holder)).get.body)))
  }

  private def partKeys(claim: Claim, part: StoredCheckpoint): Set[(String, String)] =
    Set(Ckpt.name -> CkptRow.key(part.job, part.run, part.stage, part.window, part.part),
      CkHash.name -> CkHashRow.key(claim.sessionId, claim.profile, part, part.content.get))

  for (large <- List(false, true))
  test(if (large) "a pinned fan-in does not consume deletion capacity; after rotation it can be refused whole"
    else "an expired Running holder pins its exact part; after it ends only the part, posting and inbound embedding edge go") {
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val donor = claimed(storage)
      val pinned = checkpoint(storage, donor, embedding, 0)
      val free = checkpoint(storage, donor, embedding, 1)
      val decision = checkpoint(storage, donor, annotation, 0)
      assert(storage.publishProblems(donor, new SyntheticRows(donor, 1, 1, 3)))
      val held = storage.ingest("a", revision(store(storage).headSnapshot("a", donor.sessionId).source, 1, List("m0" -> "piece", "m1" -> "append")))
      val holder = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).getOrElse(fail("no holder claim"))
      assertEquals(holder.jobId, held.jobId)
      val edges = Vector.tabulate(if (large) StorageLimits.MaintenanceRows - 1 else 1)(i => CkRefRow.row(edge(holder, i, pinned)))
      val ann = CkRefRow.row(edge(holder, 0, decision))
      storage.writing { view => edges.foreach(view.put); view.put(ann) }
      setJob(storage, holder.jobId)(_.copy(until = Some(0L)))
      val pinnedRows = partKeys(donor, pinned) ++ edges.map(row => row.kind -> row.key)
      val decisionRows = partKeys(donor, decision) + (ann.kind -> ann.key)
      val before = state(fixture)
      val reader = store(storage)
      val publication = PublicationFixtures.content(reader, "a", donor.sessionId, storage.session("a", donor.sessionId).view)
      val epochs = storage.security() -> storage.indexing()
      assert((pinnedRows ++ decisionRows ++ partKeys(donor, free)).subsetOf(before.keySet))
      storage.retire(donor)
      assertEquals(state(fixture), before -- partKeys(donor, free))
      setJob(storage, holder.jobId)(_.copy(run = UUID.randomUUID(), state = JobState.Queued, until = None))
      storage.retire(holder)
      val afterHolder = state(fixture)
      assert(pinnedRows.subsetOf(afterHolder.keySet))
      if (large) {
        assertEquals(failure(storage.retire(donor)), (Some(StorageFailureClass.UnitTooLarge), Some("part-delete-rows")))
        assertEquals(state(fixture), afterHolder)
      } else {
        storage.retire(donor)
        assertEquals(state(fixture), afterHolder -- pinnedRows)
      }
      assertEquals(PublicationFixtures.content(reader, "a", donor.sessionId, storage.session("a", donor.sessionId).view), publication)
      assertEquals(storage.security() -> storage.indexing(), epochs)
    }
  }

  private def epochPass(storage: ClickHouseStorage): Unit = {
    import cats.effect.{Deferred, IO}
    import cats.effect.std.Queue
    val own = storage.maintenance
    (for {
      turns <- Queue.bounded[IO, Unit](1)
      reached <- Deferred[IO, Unit]
      steps = new StorageMaintenance {
        export own.{pruneCandidates, deletePurged, sweepUploads, tune, sweepStaged, retire}
        def collectIndex: IO[Unit] = own.collectIndex *> reached.complete(()).void
      }
      _ <- EpochMaintenance.resource(steps, new WorkerLog().logger, EpochMaintenance.interval, _ => turns.take).use { _ =>
        turns.offer(()) *> reached.get.timeout(ClickHouseAdapter.LegBound)
      }
    } yield ()).unsafeRunSync()
  }

  test("an oversized legacy group stays whole while later work and collection finish") {
    ClickHouseFixture { fixture =>
      import scala.jdk.CollectionConverters.*
      val (engine, wire) = fixture.recorded()
      val seam = new RecordedUnits(wire)
      val storage = fixture.storage(engine, config, fixture.limits, seam)
      storage.start(declared(), _ => ())
      val donor = claimed(storage)
      val large = checkpoint(storage, donor, embedding, 0)
      val fit = checkpoint(storage, donor, embedding, 1)
      val holder = donor.copy(runId = UUID.randomUUID())
      val fanIn = StorageLimits.MaintenanceRows - 2 // the checkpoint and its posting occupy two tombstones
      val excess = Vector.tabulate(fanIn + 1)(i => CkRefRow.row(edge(holder, i, large)))
      val fitting = Vector.tabulate(fanIn)(i => CkRefRow.row(edge(holder, excess.size + i, fit)))
      storage.writing { view => (excess ++ fitting).foreach(view.put) }
      assert(storage.publishProblems(donor, new SyntheticRows(donor, 1, 1, 3)))
      val at = load
      val before = state(fixture)
      val beforeSlot = slots(fixture)
      val (refusal, refusedMs) = timed(failure(storage.retire(donor)))
      assertEquals(refusal, (Some(StorageFailureClass.UnitTooLarge), Some("part-delete-rows")))
      assertEquals((state(fixture), slots(fixture)), (before, beforeSlot))
      seam.units.clear()
      val sentBefore = wire.requests.size
      epochPass(storage)
      val gone = partKeys(donor, fit) ++ fitting.map(row => row.kind -> row.key)
      val after = state(fixture)
      assertEquals(after, before -- gone)
      val blocks = wire.requests.drop(sentBefore).filter(ClickHouseFixture.named(_) == "block")
      val fitUnit = seam.units.asScala.find(unit => unit._1 == ClickHousePartRetiring.RetireUnit && unit._2.contains("block")).get
      val fitBlock = blocks.last.body
      val versions = new String(fitBlock, java.nio.charset.StandardCharsets.UTF_8).linesIterator.size
      val measure = Measure.HeaderBytes + gone.iterator.map((kind, key) => Measure.deletion(kind, key)).sum + Measure.deletion(PartPosition.name, PartPosition.key("parts"))
      val referenceBytes = (excess ++ fitting).iterator.map(Measure.of).sum
      println(s"embedding part retirement: fit edges=${fitting.size}, refusal edges=${excess.size}, reference census ${excess.size + fitting.size} rows/$referenceBytes bytes; " +
        s"fit $versions versions/$measure measured bytes/${fitBlock.length} wire bytes/${fitUnit._3} ms; refusal $refusedMs ms; load $at -> $load")
      val afterSlot = slots(fixture)
      started(fixture).maintenance.retire.unsafeRunSync()
      assertEquals((state(fixture), slots(fixture)), (after, afterSlot))
    }
  }

  test("a donor over the reference result limit does not starve a donor with no references") {
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val donor = claimed(storage)
      val large = checkpoint(storage, donor, embedding, 0)
      val fit = checkpoint(storage, donor, embedding, 1)
      val holder = donor.copy(runId = UUID.randomUUID())
      val planted = Vector.tabulate(4097)(i => CkRefRow.row(edge(holder, i, large)))
      storage.writing(view => planted.foreach(view.put))
      assert(storage.publishProblems(donor, new SyntheticRows(donor, 1, 1, 3)))
      val before = state(fixture)
      val beforeSlot = slots(fixture)
      assertEquals(failure(storage.retire(donor)), (Some(StorageFailureClass.UnitTooLarge), Some("part-reference-rows")))
      assertEquals((state(fixture), slots(fixture)), (before, beforeSlot))
      epochPass(storage)
      epochPass(storage)
      assertEquals(state(fixture), before -- partKeys(donor, fit))
    }
  }

  test("after interruption and server restart, maintenance retires the live source's part but leaves purge-owned work to erasure") {
    ClickHouseFixture { fixture =>
      val interrupt = new java.util.concurrent.atomic.AtomicBoolean(true)
      val seam = new UnitSeam {
        def unit[A](name: String, work: ponygirls.clickhouse.WriteView => A): ponygirls.clickhouse.WriteView => A = view => {
          val answer = work(view)
          if (name == ClickHousePartRetiring.RetireUnit && interrupt.getAndSet(false))
            throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("interrupted retirement"))
          answer
        }
        def left(name: String): Unit = ()
      }
      val storage = fixture.storage(fixture.engine(), config, fixture.limits, seam)
      storage.start(declared(), _ => ())
      val live = claimed(storage)
      val reclaimable = checkpoint(storage, live, embedding, 0)
      assert(storage.publishProblems(live, new SyntheticRows(live, 1, 1, 3)))
      val purged = claimed(storage)
      val retained = checkpoint(storage, purged, embedding, 0)
      assert(storage.publishProblems(purged, new SyntheticRows(purged, 1, 1, 3)))
      val pinned = storage.session("a", live.sessionId).view
      val read = PublicationFixtures.content(store(storage), "a", live.sessionId, pinned)
      val before = state(fixture)
      assertEquals(failure(storage.retire(live))._1, Some(StorageFailureClass.Unavailable))
      assertEquals((store(storage).job(live.jobId).state, state(fixture)), (JobState.Complete, before))

      fixture.db.server.kill()
      fixture.db.server.start()
      val reopened = started(fixture)
      assert(reopened.mutations.mutate("a")(_.purge(purged.sessionId)))
      assertEquals(store(reopened).acceptedParts(purged.jobId, embedding), 0)
      val marked = state(fixture)
      assert(partKeys(purged, retained).subsetOf(marked.keySet))
      reopened.retire(purged)
      assertEquals(state(fixture), marked)
      val beforeRetirement = slots(fixture)
      reopened.maintenance.retire.unsafeRunSync()
      assertEquals((state(fixture), slots(fixture)), (marked -- partKeys(live, reclaimable), beforeRetirement + 1L))
      assertEquals(PublicationFixtures.content(store(reopened), "a", live.sessionId, pinned), read)
      val settled = slots(fixture)
      reopened.maintenance.retire.unsafeRunSync()
      assertEquals(slots(fixture), settled)
      reopened.maintenance.deletePurged.unsafeRunSync()
      assert(partKeys(purged, retained).intersect(state(fixture).keySet).isEmpty)
    }
  }

  test("retrying a Failed head resumes its part; advancing the source head leaves only the new run's part") {
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val original = claimed(storage)
      val retained = checkpoint(storage, original, embedding, 0)
      storage.fail(original, IndexingBudget.exceededCode)
      val before = state(fixture)
      storage.retire(original)
      storage.maintenance.retire.unsafeRunSync()
      assertEquals(state(fixture), before)
      store(storage).retry(original.jobId)
      val resumed = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).getOrElse(fail("no retry"))
      assertEquals((resumed.jobId, resumed.runId, storage.checkpoint(resumed, checkpointKey(resumed, embedding, 0))),
        (original.jobId, original.runId, Some(value)))
      storage.fail(resumed, IndexingBudget.exceededCode)
      val head = store(storage).headSnapshot("a", original.sessionId).source
      val appended = storage.ingest("a", revision(head, 1, List("m0" -> "piece", "m1" -> "append")))
      val newer = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).getOrElse(fail("no new head claim"))
      assertEquals(newer.jobId, appended.jobId)
      val current = checkpoint(storage, newer, embedding, 0)
      val advanced = state(fixture)
      storage.maintenance.retire.unsafeRunSync()
      assert(partKeys(newer, current).subsetOf(state(fixture).keySet))
      assertEquals(state(fixture), advanced -- partKeys(original, retained))
    }
  }
}
