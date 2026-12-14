package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, Wire as ProductWire, *}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate, JobState as ProductState}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import io.circe.Json
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.mongodb.{ServerSuite, TestDatabase}

final class MongoTransferWorkImportTest extends ServerSuite {
  import MongoTransfer.Step
  import MongoTransferWorkImportFixtures.*
  import MongoTransferRegistryImportFixtures.{refused, timed, until}

  private class Cut extends MongoTransfer.Seam {
    private val armed = new AtomicReference[Option[Step]](None)
    def arm(s: Step): IO[Unit] = IO(armed.set(Some(s)))
    override def after(s: Step): Unit = {
      val next = armed.get()
      if (next.contains(s) && armed.compareAndSet(next, None)) throw TransferFailure(Refusal.Interrupted)
    }
  }

  database.test("work resumes across staging, validation, product rollback, lost reply and Ready; then serving reuses imported work") { db =>
    timed("work recovery and worker") {
      val fixture = work
      val seed = fixture.seed
      val cut = new Cut
      val native = db.store()
      val catalog = IndexProfileCatalog.current(fixture.config)
      val ordinary = new MongoStorage(native, fixture.config, catalog, Limits.production, UnitSeam.none)
      val serving = ArchiveDeclaration.of(fixture.config, catalog)
      val waiting = fixture.first
      val second = fixture.second
      val stopping = MongoTransferStage.id(key(waiting))
      val jobs = JobDocs.collection.name
      val stage = MongoTransferStage.collection.name
      F.memory(seed, F.Options()).use { pair =>
        Hotswap.create[IO, MongoTransfer].use { handles =>
          val reopen = handles.swap(open(db, seed, cut))
          for {
            initial <- reopen
            slice <- capture(pair.source, initial, seed)
            staged <- Pair.copy(initial, slice, Wide)
            _ <- IO {
              assertEquals(db.rows(jobs), Vector.empty)
              assert(db.rows(stage).exists(_.getString("_id").getValue == stopping))
            }
            validating <- reopen
            _ <- validating.journal(slice.reservation).map(p => assertEquals(p, staged))
            _ <- cut.arm(Step.Validated)
            _ <- refused(until(validating, pair.source, slice.reservation, Wide, staged)(_ => false), Refusal.Interrupted)
            promoting <- reopen
            validated <- promoting.journal(slice.reservation)
            _ <- IO {
              assert(position(validated).exists(p => p.promoting && p.last.isEmpty))
              assertEquals(db.rows(jobs), Vector.empty)
            }
            beforeJob <- until(promoting, pair.source, slice.reservation, Wide, validated)(p =>
              position(p).exists(_.last == MongoTransferStage.id(key(second))))
            _ <- IO {
              assertEquals(db.rows(jobs).map(JobDocs.job).map(_.id), Vector(second.job))
              assertEquals(intercept[DomainError](ordinary.start(serving, _ => ())).code, "transfer-reserved")
            }
            _ <- cut.arm(Step.Products)
            _ <- refused(promoting.fill(slice.reservation, beforeJob, Wide), Refusal.Interrupted)
            rolledBack <- reopen
            _ <- rolledBack.journal(slice.reservation).map(p => assertEquals(p, beforeJob))
            _ <- IO(assertEquals(db.rows(jobs).map(JobDocs.job).map(_.id), Vector(second.job)))
            _ <- cut.arm(Step.Link)
            _ <- refused(rolledBack.fill(slice.reservation, beforeJob, Wide), Refusal.Interrupted)
            committed <- reopen
            midway <- committed.journal(slice.reservation)
            head <- IO(native.read(_.head))
            replay <- committed.fill(slice.reservation, beforeJob, Wide)
            _ <- IO {
              assertEquals(replay.next, midway)
              assert(position(midway).exists(_.last == stopping))
              assertEquals(native.read(_.head), head)
              assertEquals(db.rows(jobs).map(JobDocs.job).map(_.id).toSet, Set(waiting.job, second.job))
              assertEquals(intercept[DomainError](ordinary.start(serving, _ => ())).code, "transfer-reserved")
            }
            ready <- until(committed, pair.source, slice.reservation, Wide, midway)(_ => false)
            finalHandle <- reopen
            _ <- finalHandle.journal(slice.reservation).map(p => assertEquals(p, ready))
            _ <- finalHandle.exporting(Single)(_.validateClosure)
            verified <- Pair.verify(finalHandle, slice, Single)
            _ <- IO {
              assertEquals(db.rows(stage), Vector.empty)
              val copied = native.read(unit => Values.collection.in(unit).all(ponygirls.mongodb.Query(Values.ofWork(fixture.blockedCoordinate).all)))
              val workRow = db.rows(Work.collection.name).find(_.getString("_id").getValue == fixture.blockedCoordinate.key).get
              println(s"work import blocked checkpoint: ${copied.size + 1} documents, ${copied.size + Work.collection.entries} index entries, ${copied.map(ContentRows.size).sum + ContentRows.size(workRow)} BSON bytes")
            }
            retired <- pair.source.retire(slice.reservation, verified)
            _ <- finalHandle.complete(verified, retired, None)
            _ <- IO.blocking {
              ordinary.start(serving, _ => ())
              def claim() = ordinary.claim(ordinary.knownProfiles, ClaimScope.Owner(fixture.owner), 300, LargeJobs.Admitted).get
              val next = claim()
              assertEquals((next.jobId, next.runId, next.fence), (waiting.job, waiting.run, waiting.fence + 1L))
              assertNotEquals(next.runId, fixture.donor.run)
              val fingerprint = IndexCheckpoints.annotation(next, 0, Input).copy(contentHash = Some(ContentHash))
              assertEquals(ordinary.windowWork(next, fingerprint), Some(WindowWork.Reused(Accepted)))
              assertEquals(ordinary.checkpoint(next, fingerprint), Some(Accepted))
              assert(ordinary.publishProblems(next, EmptyPublication))
              assertEquals(native.read(JobDocs.get(_, next.jobId)).map(_.state), Some(ProductState.Complete))
              assertEquals(claim().jobId, second.job)
            }
          } yield ()
        }
      }.unsafeRunSync()
    }
  }
  private def position(p: Progress): Option[MongoTransferControl.Position] = p.phase match {
    case Phase.Link(raw) => Some(MongoTransferControl.position(raw))
    case _ => None
  }

  private def rejects(db: TestDatabase, seed: F.Seed, focus: Record, code: Refusal, default: Boolean = false): Unit = {
    val target = if (default) MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), Wide)
      else open(db, seed)
    F.memory(seed, F.Options()).use { pair => target.use { t => for {
      before <- Pair.pristine(t)
      slice <- capture(pair.source, t, seed)
      error <- refused(pair.source.exporting(Wide)(t.preflight(slice.reservation, slice.manifest, _)), code)
      after <- Pair.pristine(t)
      _ <- IO { assertEquals((error.kind, error.range), (Some(focus.kind), Some(rangeOf(key(focus))))); assertEquals(after, before) }
    } yield () }}.unsafeRunSync()
  }

  database.test("absolute holds one microsecond after a tick refuse before reservation") { db =>
    val f = work; val bad = f.first.copy(holdUntil = Some(Instant.EPOCH.plusNanos(1000L)))
    rejects(db, f.replace(bad), bad, Refusal.QueuePrecision)
  }
  database.test("a present transient range, including zero, is not lost") { db =>
    val f = work; val bad = f.first.copy(transientRange = Some(0))
    rejects(db, f.replace(bad), bad, Refusal.UnrepresentableStaging)
  }
  database.test("a reference and an owned checkpoint cannot use the same coordinate") { db =>
    val f = work; val own = f.checkpoint
    val extra = Record.CheckpointRef(own.id, own.id, own.inputHash, own.outputHash)
    rejects(db, f.seed.copy(records = f.seed.records :+ extra), own, Refusal.Duplicate)
  }
  database.test("invalid kept output fails its own product hash before reservation") { db =>
    val f = work; val bad = f.partial.copy(keptHash = F.hash.hex)
    rejects(db, f.replace(bad), bad, Refusal.InvalidBytes)
  }
  database.test("an accepted value one byte above the whole-value ceiling is refused") { db =>
    val f = work
    val (bad, windows) = blocked(f.donor, MongoTransferWorkAcceptedCodec.ValueBytes + 1)
    val seed = f.seed.copy(records = f.seed.records.filterNot(r => r.kind == Kind.ValueBlock || key(r) == key(bad)) ++ (bad +: windows))
    rejects(db, seed, bad, Refusal.Limit)
  }
  database.test("a window's historical parent still fixes its profile") { db =>
    val f = work; val bad = f.partial.copy(profile = "not this job's profile")
    rejects(db, f.replace(bad), bad, Refusal.MissingLink)
  }
  database.test("a collector envelope cannot substitute another sequence for its report") { db =>
    val f = work
    val report = f.seed.records.collectFirst { case r: Record.Collector => r }.get
    val bad = report.copy(sequence = report.sequence + 1L)
    rejects(db, f.replace(bad), bad, Refusal.InvalidRecord)
  }
  database.test("a later window-gap refusal identifies the obstructing range before reservation") { db =>
    val f = work
    // Keep an earlier valid pair in range 0. The obstructing pair follows a run of 512 marker-only windows
    // in the next UUID range, so a first-row diagnostic would send the operator to the wrong range.
    val job: Record.Job = f.second.copy(job = new UUID(1L << 56, f.second.job.getLeastSignificantBits))
    val later = Run(job.job, job.run)
    val pair: Record.Partial = f.partial.copy(window = AttemptWindow(later, job.retryEpoch, 512))
    val prefix = Vector.tabulate(512)(n => Record.ActiveChain(AttemptWindow(later, job.retryEpoch, n), None))
    val retained = f.seed.records.filter {
      case r: Record.Job => r.job != f.second.job
      case r: Record.ActiveChain => r.chain.nonEmpty
      case r: Record.Checkpoint => r.id.stage == Stage.Annotation
      case r => r.kind != Kind.ValueBlock
    }
    val seed = f.seed.copy(records = retained ++ prefix ++ Vector(job, pair, Record.ActiveChain(pair.window, Some(pair.chain))))
    rejects(db, seed, pair, Refusal.Limit)
  }

  database.test("the default entrance refuses an unrepresentable cohort result") { db =>
    val base = MongoTransferRegistryImportFixtures.basic(MongoTransferRegistryImportFixtures.config)
    val owner = base.records.collectFirst { case u: Record.User => u.id }.get
    val row = Record.CohortRequest(owner, UUID.randomUUID(), "profile", F.hash.hex, Value.SemanticJson(Json.obj()), F.now)
    rejects(db, base.copy(records = base.records :+ row), row, Refusal.UnrepresentableStaging, default = true)
  }
}

private[mongodb] object MongoTransferWorkImportFixtures {
  val Wide: Bounds = TransferPairSupport.Wide
  val Single: Bounds = TransferPairSupport.Single
  val Input = Json.obj("window" -> Json.fromString("same input"))
  val ContentHash = IndexCheckpoints.hash(Json.fromString("same content"))
  val Accepted = CheckpointJson.decision(ProblemPassages.Decision(Vector.empty))
  val EmptyPublication: ProblemRows = new ProblemRows {
    def parent = None
    def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
      if (from == 0) write(0, ProblemRows.Passages(Vector.empty, Vector.empty, Vector.empty, Vector.empty))
      ProblemRows.Replayed(ProblemRows.Counts(1, 0, 0), None)
    }
    def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
      if (from == 0) write(0, Vector.empty)
  }
  def report: CollectorProgressUpdate = CollectorProgressUpdate("collector", (1L << 53) + 1L, UUID.randomUUID(), CollectorPhase.Uploading,
    F.now.toString, CollectorCounters(1, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, (1L << 53) + 1L), 431L, 213L, Some(300L), None)
  def families(bounds: Bounds): Vector[MongoTransferKindSeam] =
    Vector(new MongoTransferRegistryImport(bounds), new MongoTransferArchiveImport(bounds), new MongoTransferWorkImport(bounds))
  def open(db: TestDatabase, seed: F.Seed, seam: MongoTransfer.Seam = MongoTransfer.Seam.none): Resource[IO, MongoTransfer] =
    MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), Wide, seam, families(Wide))
  def capture(source: StoreRetirement, target: MongoTransfer, seed: F.Seed): IO[TransferPairSupport.Slice] =
    MongoTransferProtocolTest.prepare(source, target, seed).map { (r, seal) =>
      val framesInOrder = seed.records.sortBy(key)(using keyOrder).groupBy(_.kind)
      TransferPairSupport.Slice(source, seal, r, framesInOrder)
    }

  def blocked(run: Run, size: Int): (Record.Checkpoint, Vector[Record.ValueBlock]) = {
    val lexemes = "[[1e-10,-0.0,1.25]]"
    val raw = utf8(lexemes + " " * (size - lexemes.length))
    val value = chronicle.Wire.parse(lexemes)
    val row: Record.Checkpoint = Record.Checkpoint(CheckpointId(run, Stage.Embedding, 1, 0), F.hash.hex, IndexCheckpoints.hash(value), None,
      Value.Blocked(ValueForm.Opaque, F.ref(raw)))
    row -> raw.grouped(BlockBytes).zipWithIndex.map[Record.ValueBlock] { (b, i) => Record.ValueBlock(key(row), ValueField.Payload, i.toLong * BlockBytes, b) }.toVector
  }

  final case class WorkFixture(config: Config, seed: F.Seed, owner: String, first: Record.Job, second: Record.Job, donor: Run,
    checkpoint: Record.Checkpoint, partial: Record.Partial, blockedCoordinate: Coordinates) {
    def replace(r: Record): F.Seed = seed.copy(records = seed.records.map(old => if (key(old) == key(r)) r else old))
  }
  def work: WorkFixture = {
    val base = MongoTransferRegistryImportFixtures.config
    val enabled = base.copy(users = base.users.map(_.copy(enabled = true)))
    val registry = MongoTransferRegistryImportFixtures.basic(base)
    val owner = base.users.head.id
    val profile = MongoTransferRegistryImportFixtures.profile(base).profile
    val emptyParent = Digest.hash(Vector.empty)
    def make(session: Long, job: Long): (Record.Job, Vector[Record]) = {
      val source = new UUID(0L, session)
      val request = Product.snapshot().copy(messages = Nil, digest = emptyParent.hex,
        files = List(chronicle.api.RawFile("empty.jsonl", emptyParent.hex, "")))
      val sourceKey = Uploads.sourceKey(request.source)
      val revision = RevisionId(source, 1)
      val result = chronicle.api.IngestReceipt(request.requestId, source, revision.revision, F.id(job))
      val rows = Vector(Record.Source(source, owner, sourceKey, revision.revision, None, false),
        Record.IngestReceipt(owner, sourceKey, request.requestId, ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, request))),
          Value.SemanticJson(chronicle.Wire.encode(chronicle.api.IngestReceipt.codecJson, result)))) ++
        MongoTransferPublicationImportInput.legacy(revision, UUID.randomUUID(), request)
      Record.Job(new UUID(0L, job), RevisionId(source, 1), profile, UUID.randomUUID(), JobState.Queued, 1, 7L,
        Some(F.now.plusNanos(23000L)), None, None, 0, Some(2), 3L, 0, None, 3L, Some(F.now), Some(false)) -> rows
    }
    val (first, firstParents) = make(2L, 11L)
    val (second, secondParents) = make(3L, 10L)
    val donor = Run(first.job, UUID.randomUUID())
    val firstRun = Run(first.job, first.run)
    val own: Record.Checkpoint = Record.Checkpoint(CheckpointId(donor, Stage.Annotation, 0, 0), F.hash.hex, IndexCheckpoints.hash(Accepted), Some(ContentHash), Value.Opaque(utf8(Accepted.noSpaces)))
    val (large, blocks) = blocked(donor, MongoTransferWorkAcceptedCodec.ValueBytes)
    val coord = Coordinates(donor.job, donor.run, IndexingStage.Embedding, 1, 0)
    val ref = Record.CheckpointRef(CheckpointId(firstRun, Stage.Annotation, 1, 0), own.id, IndexCheckpoints.hash(Input), own.outputHash)
    val current = AttemptWindow(firstRun, first.retryEpoch, 3)
    val old = AttemptWindow(donor, 1L, 4)
    val chain = UUID.randomUUID()
    val kept = AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(
      ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "first part", Nil))), 3, 1, 1, Vector(1), chain)
    val part: Record.Partial = Record.Partial(current, profile, ContentHash, own.inputHash, 1, kept.windowFragments,
      kept.covered, kept.continuations, kept.stops, kept.chain, AnnotationPartials.format, Value.SemanticJson(kept.keptJson), kept.keptHash)
    val keeping = Record.Attempt(current, 1, own.inputHash, first.fence, Some(AnnotationAttempts.continuedReason), None, Some(kept.keptHash), Some(chain))
    val marker = Record.ActiveChain(current, Some(chain))
    val cleared = Record.ActiveChain(old, None)
    val attempt = Record.Attempt(old, 1, own.inputHash, 6L, None, Some(0), None, None)
    val progress = report
    val collector = Record.Collector(owner, progress.collectorId, progress.sequence, Value.SemanticJson(chronicle.Wire.encode(CollectorProgressUpdate.codecJson, progress)), F.now)
    val rows = Vector(first, second, own, large, ref, Record.Continuation(firstRun, donor), part, marker, cleared, attempt, keeping, collector)
    val seed = registry.copy(records = registry.records ++ firstParents ++ secondParents ++ rows ++ blocks)
    WorkFixture(enabled, seed, owner, first, second, donor, own, part, coord)
  }
}
