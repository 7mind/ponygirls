package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{Fixtures as Product, *}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.{Fixtures as Source}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, RuntimeInventory as Physical}

final class ClickHouseTransferWorkAcceptedTest extends ClickHouseTransferFixture {
  import ClickHouseTransferWorkAcceptedParents as Parents
  private val base = profile.preferred
  private val registry = Vector(Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json)),
    Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
    deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
  private val session = UUID.randomUUID()
  private val job = UUID.randomUUID()
  private val now = Run(job, UUID.randomUUID())
  private val ended = Run(job, UUID.randomUUID())
  private val cpInput = Digest.hash(utf8("input")).hex
  private val refInput = Digest.hash(utf8("receiving input")).hex
  private val content = Digest.hash(utf8("content shared by two stages")).hex
  private val parent: Record.Job = Record.Job(job, RevisionId(session, 1), base.profile, now.run, JobState.Queued, 0, 7L,
    None, None, None, 0, Some(10), 1L, 0, None, 0L, Some(Source.now), Some(false))
  private val parents = Parents.emptyArchive("owner", Product.snapshot(), session) :+ parent
  private def open(f: ClickHouseFixture, engine: ClickHouseEngine, b: Bounds): Target = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val parts = ClickHouseTransferParts.compose(Vector(new ClickHouseTransferRegistryImport(deployment, cfg, b),
      new ClickHouseTransferArchiveImport(physical, cfg, b), new ClickHouseTransferWorkQueueImport(deployment, cfg, b),
      new ClickHouseTransferWorkAccepted(cfg, b)))
    new Target(f, engine, Engines.Units, b, families = parts)
  }
  private def checkpoint(run: Run, stage: Stage, window: Int, text: String, hash: Option[String]): Vector[Record] = {
    val id = CheckpointId(run, stage, window, 0)
    val output = IndexCheckpoints.hash(chronicle.Wire.parse(text))
    val raw = utf8(text)
    val ref = ValueRef(raw.size.toLong, Digest.hash(raw))
    val value = if (raw.size > BlockBytes) Value.Blocked(ValueForm.Opaque, ref) else Value.Opaque(raw)
    val row = Record.Checkpoint(id, cpInput, output, hash, value)
    Vector(row) ++ (if (raw.size <= BlockBytes) Vector.empty else raw.grouped(BlockBytes).zipWithIndex.map { (b, i) =>
      Record.ValueBlock(key(row), ValueField.Payload, i.toLong * BlockBytes, b)
    }.toVector)
  }
  private val keptJson = CheckpointJson.decision(ProblemPassages.Decision(Vector.empty))
  private val keptHash = IndexCheckpoints.hash(keptJson)
  private val window = AttemptWindow(now, 1L, 2)
  private val active = UUID.randomUUID()
  private val held = Record.Partial(window, base.profile, content, cpInput, 2, 5, 3, 2, Vector(1, 3), active,
    AnnotationPartials.format, Value.SemanticJson(keptJson), keptHash)
  private def partials: Vector[Record] = Vector(
    Record.Attempt(window, 1, cpInput, 5L, Some(AnnotationAttempts.continuedReason), None, Some(Digest.hash(utf8("prior kept")).hex), Some(active)),
    Record.Attempt(window, 2, cpInput, 6L, Some(AnnotationAttempts.continuedReason), None, Some(keptHash), Some(active)),
    Record.Attempt(window, 3, cpInput, 7L, None, None, None, None), held, Record.ActiveChain(window, None),
    Record.ActiveChain(window.copy(window = 9), None))
  private def stood(t: StoreImport): TargetStanding = run(t.standing())

  test("the default entrance caps the complete marker census before attempting to open a job parent") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val id = target(f).id
    val markers = Vector.tabulate(ClickHouseTransferWorkAcceptedRead.CensusRows + 1)(i => Record.ActiveChain(window.copy(window = i), None))
    val rows = Vector(Record.Epochs(0L, 0L)) ++ markers
    val source = new FrozenMemory(id, rows)
    // Seal the offered rows without a source closure certificate. The census must run and refuse
    // before asking this deliberately incomplete source to validate its job links.
    val manifest = seal(source.frozen.header, Logical.values.toVector.map { k =>
      val acc = new KindAccumulator(k); rows.filter(_.kind == k).foreach(acc.add); acc.finish()
    })
    val reservation = Reservation(source.frozen, manifest.root)
    run(ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches).use { t => IO.blocking {
      val empty = stood(t)
      val start = System.nanoTime()
      val e = refused(Refusal.Limit, Some(Logical.ActiveChain))(run(t.preflight(reservation, manifest, source)))
      assertEquals(e.range, Some(rangeOf(key(markers.last))))
      assertEquals(stood(t), empty)
      println(f"work marker census ${markers.size} rows rejected in ${(System.nanoTime() - start) / 1e9}%.3f s")
    }})
  }}

  test("the complete checkpoint extent refuses before reservation, even when each window fits") { ClickHouseFixture { f =>
    val t = open(f, f.engine(), batches)
    val raw = "\"" + ("x" * (ClickHouseTransferWorkAcceptedValues.MaxBytes - 1)) + "\""
    val large = checkpoint(now, Stage.Embedding, 3, raw, None)
    val source = new FrozenMemory(t.id, authority ++ registry ++ parents ++ large)
    val empty = stood(t.importer)
    val start = System.nanoTime()
    val e = refused(Refusal.Limit, Some(Logical.Checkpoint))(source.admit(t.importer))
    assertEquals(e.range, Some(rangeOf(key(large.head))))
    assertEquals(stood(t.importer), empty)
    println(f"work value ${utf8(raw).size} bytes rejected in ${(System.nanoTime() - start) / 1e9}%.3f s")
  }}

  test("a missing marker refuses the partial at its range, before reserving") { ClickHouseFixture { f =>
    val target = open(f, f.engine(), batches)
    val source = new FrozenMemory(target.id, authority ++ registry ++ parents ++ partials.filter {
      case r: Record.ActiveChain => r.window != window
      case _ => true
    })
    val empty = stood(target.importer)
    val err = refused(Refusal.MissingLink, Some(Logical.Partial))(source.admit(target.importer))
    assertEquals(err.range, Some(rangeOf(key(held))))
    assertEquals(stood(target.importer), empty)
  }}

  test("one-record reads do not admit an oversized job/run ledger prefix") { ClickHouseFixture { f =>
    val b = Bounds(1, batches.bytes)
    val target = open(f, f.engine(), b)
    val planted = Vector.tabulate(ClickHouseTransferWorkAcceptedRead.PrefixRows + 1)(i =>
      Record.Attempt(window.copy(window = i), 1, cpInput, 5L, None, None, None, None))
    val source = new FrozenMemory(target.id, authority ++ registry ++ parents ++ planted, b)
    val empty = stood(target.importer)
    val start = System.nanoTime()
    val result = refused(Refusal.Limit, Some(Logical.Attempt))(source.admit(target.importer))
    assertEquals(result.range, Some(rangeOf(key(planted.last))))
    assertEquals(stood(target.importer), empty)
    println(f"work ledger prefix ${planted.size} rows rejected in ${(System.nanoTime() - start) / 1e9}%.3f s")
  }}

  test("ended-run attempts and retained windows survive the current run's retry reset") { ClickHouseFixture { f =>
    val target = open(f, f.engine(), batches)
    val returned = parent.copy(retryEpoch = 0L)
    val old = partials.map {
      case a: Record.Attempt => a.copy(window = a.window.copy(run = ended))
      case p: Record.Partial => p.copy(window = p.window.copy(run = ended))
      case m: Record.ActiveChain => m.copy(window = m.window.copy(run = ended))
      case _ => fail("not window evidence")
    }
    val source = new FrozenMemory(target.id, authority ++ registry ++ parents.dropRight(1) ++ Vector(returned) ++ old)
    run(target.importer.reserve(source.admit(target.importer)))
    verify(open(f, f.engine(), batches).importer, source)
  }}

  test("after an unacknowledged values insert, reopen installs only named work; the worker reads the run and its window") { ClickHouseFixture { f =>
    val (engine, fault) = f.proxied()
    val opened = open(f, engine, batches)
    val raw = "{ \"zero\": -0, \"coefficient\": 1e+1 }"
    val plain = "{\"now\":true}"
    val large = "\"" + ("x" * (BlockBytes + 117)) + "\""
    val reference = Record.CheckpointRef(CheckpointId(now, Stage.Annotation, 0, 0), CheckpointId(ended, Stage.Annotation, 0, 0),
      refInput, IndexCheckpoints.hash(chronicle.Wire.parse(raw)))
    val work = Vector(Record.Continuation(now, ended), Record.Continuation(ended, Run(UUID.randomUUID(), UUID.randomUUID())), reference) ++
      checkpoint(ended, Stage.Annotation, 0, raw, Some(content)) ++ checkpoint(ended, Stage.Embedding, 0, large, None) ++
      checkpoint(now, Stage.Annotation, 4, plain, Some(content)) ++ checkpoint(now, Stage.Embedding, 4, plain, Some(content)) ++ partials
    val source = new FrozenMemory(opened.id, authority ++ registry ++ parents ++ work)
    val r = source.reservation
    val count = work.count(_.kind != Logical.ValueBlock)
    val start = System.nanoTime()
    run(opened.importer.reserve(source.admit(opened.importer)))
    val copied = copyTo(opened.importer, source, !_.phase.isInstanceOf[Phase.Copy])
    val copyAt = System.nanoTime()
    val valueTable = ChronicleTables.Values.name
    val measured = Set("control", valueTable, ClickHouseTransferRows.FamilyTable.name, ClickHouseTransferRows.AuthorityTable.name)
    def footprint(): Map[String, Long] = f.db.rows(
      "SELECT `table`, sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database=currentDatabase() GROUP BY `table`")
      .filter(row => measured(row.text("table"))).map(r => r.text("table") -> r.whole("bytes")).toMap
    val atCopy = footprint()
    fault.arm(call => call.parameter("query").exists(_.startsWith(s"INSERT INTO ${ChronicleTables.Values.name} ")), Fault.DropAnswer(() => ()))
    var at = copied
    var interrupted = false
    while (!interrupted && at.phase != Phase.Ready) {
      run(opened.importer.fill(r, at, batches).attempt) match {
        case Right(entry) => at = entry.next
        case Left(e: TransferFailure) if e.code == Refusal.Interrupted => interrupted = true
        case Left(e) => throw e
      }
    }
    assert(interrupted && fault.unused == 0)
    assertEquals(run(opened.importer.committed(r, at.sequence)), None)
    val atFault = footprint()
    assertEquals(f.db.rows(s"SELECT uniqExact(stage) AS n FROM $valueTable").head.whole("n"), 1L)
    refused(Refusal.NotReady)(f.storage().writing(_ => ()))
    val reopened = open(f, f.engine(), batches).importer
    assertEquals(run(reopened.journal(r)), at)
    val first = run(reopened.fill(r, at, batches))
    assertEquals(run(reopened.fill(r, at, batches)), first)
    fill(reopened, source, first.next)
    val filled = System.nanoTime()
    val witnesses = run(reopened.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
    val readAt = System.nanoTime()
    val verified = run(reopened.verifyAt(r, witnesses))
    refused(Refusal.NotReady)(f.storage().writing(_ => ()))
    val atVerified = footprint()
    val peak = measured.toVector.sorted.map(table => s"$table=${Vector(atCopy, atFault, atVerified).map(_.getOrElse(table, 0L)).max}").mkString(" ")
    def rate(a: Long, b: Long): Double = count * 1e9 / (b - a)
    println(f"accepted work ($count products): ${rate(start, copyAt)}%.2f copy+admit, ${rate(copyAt, filled)}%.2f validate/install, ${rate(filled, readAt)}%.2f readback rows/s; sampled active-part peaks $peak")
    run(reopened.complete(verified, retire(verified), None))
    val ordinary = f.storage()
    val claim = ordinary.claim(ordinary.knownProfiles, ClaimScope.Owner("owner"), 300).get
    assertEquals((claim.jobId, claim.runId), now.job -> now.run)
    val ref = new CheckpointKey(IndexingStage.Annotation, 0, 0, refInput, Some(content), Json.Null)
    assertEquals(ordinary.checkpoint(claim, ref), Some(chronicle.Wire.parse(raw)))
    val kept = new CheckpointKey(IndexingStage.Annotation, window.window, 0, cpInput, Some(content), Json.Null)
    ordinary.loadPartial(claim, kept) match {
      case PartialLoad.Found(p, ledger, None) =>
        assertEquals(p.stops, Some("{1,3}")); assertEquals(ledger.last.attempt, 3)
      case _ => fail("the retained partial was not separate from activation")
    }
    ordinary.discardPartial(claim, kept)
    assertEquals(ordinary.loadPartial(claim, kept), PartialLoad.Missing(2))
    assertEquals(ordinary.discardCheckpoints(claim, IndexingStage.Embedding, 4), 1)
    val still = new CheckpointKey(IndexingStage.Annotation, 4, 0, cpInput, Some(content), Json.Null)
    assertEquals(ordinary.checkpoint(claim, still), Some(chronicle.Wire.parse(plain)))
    val postings = ordinary.reading(_.range(CkHashRow.kind.page(session, base.profile, content)(None, batches.records)))
      .map(CkHashRow.value).filter(p => p.job == claim.jobId && p.run == claim.runId && p.window == 4)
    assertEquals(postings.map(p => (p.stage, p.part, p.output)), Vector((IndexingStage.Annotation, 0, IndexCheckpoints.hash(chronicle.Wire.parse(plain)))))
  }}
}
