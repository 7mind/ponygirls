package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID

final class ClickHouseTransferPublicationCoreTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*

  private def claimed(storage: ClickHouseStorage, owner: String): Claim =
    storage.claim(IndexProfileCatalog.current(config).knownProfiles, ClaimScope.Owner(owner), 300).get

  private def root(storage: ClickHouseStorage, owner: String): (StoredSource, StoredGeneration) = {
    val receipt = storage.ingest(owner, PublicationFixtures.request(PublicationFixtures.long(3)))
    val claim = claimed(storage, owner)
    assert(storage.publishProblems(claim, new SyntheticRows(claim, 1, 2, config.embedding.dimensions)))
    val src = source(storage, receipt.sessionId)
    val gen = storage.reading(_.get(Gen.name, GenRow.key(src.id, src.published.get.generation)).map(GenRow.value)).get
    src -> gen
  }

  test("a published flat pin round-trips through the source and still resolves its own batches after an append") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val (src, gen) = root(storage, "a")
    val before = storage.pageChunks("a", src.id, 0, 100, None)
    assert(before.chunks.nonEmpty)
    val flat = PublishedGeneration.Flat(gen.id, gen.revision)
    storage.writing { view =>
      view.delete(LVer.name, LVer.key(gen.lineage, gen.version.get))
      Points.kinds.foreach(k => view.delete(LSeg.name, LSegRow.key(Segment(gen.lineage, k, 0, (0, 0L), Points.Open, gen.id, Segment.Open))))
      view.put(GenRow.row(gen.copy(version = None)))
      view.put(SrcRow.row(src.copy(published = Some(flat))))
    }
    val reopened = started(fixture, fixture.engine())
    val request = store(reopened).headSnapshot("a", src.id)
    reopened.ingest("a", PublicationFixtures.request(request.messages :+ PublicationFixtures.context(request.messages.size), Some(request.source), gen.revision))
    val advanced = source(reopened, src.id)
    assert(advanced.head > gen.revision)
    assertEquals(advanced.published, Some(flat))
    assertEquals(reopened.pageChunks("a", src.id, 0, 100, None), before)
  }}

  // The format and publishing run are independent optional historical facts on 41. Try the
  // inverse on an actual published row, varying only the source facts and the repeated run column.
  for ((absentFormat, absentRun) <- Vector((true, false), (false, true)))
    test(s"a published history with absent format=$absentFormat and absent run=$absentRun survives the product codecs") { ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val (src, gen) = root(storage, "a")
      val chosen = gen.pointer
      val captured = storage.reading(_.get(Gen.name, GenRow.key(src.id, chosen.generation)).get)
      val version = storage.reading(_.get(LVer.name, LVer.key(chosen.lineage, chosen.version)).get)
      val body = Wire.parse(captured.body).mapObject { fields =>
        val f = if (absentFormat) fields.add("format", io.circe.Json.Null) else fields
        if (absentRun) f.add("run", io.circe.Json.Null) else f
      }
      val historical = captured.copy(body = body.noSpaces, columns = if (absentRun) captured.columns.copy(s2 = "") else captured.columns)
      val historicalVersion = if (absentRun) version.copy(columns = version.columns.copy(s1 = "")) else version
      storage.writing { view => view.put(historical); view.put(historicalVersion) }
      val reopened = started(fixture, fixture.engine())
      if (absentFormat) assertEquals(code(reopened.pageChunks("a", src.id, 0, 100, None))._1, "unavailable")
      else assertEquals(reopened.pageChunks("a", src.id, 0, 100, None).total, gen.pieces)
      val encoded = reopened.reading { view =>
        GenRow.row(GenRow.value(view.get(Gen.name, historical.key).get)) -> LVerRow.row(LVerRow.value(view.get(LVer.name, version.key).get))
      }
      assertEquals(encoded, historical -> historicalVersion)
    }}

  test("an interval cannot be moved by changing its columns while leaving its key behind") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val (_, gen) = root(storage, "a")
    val context = storage.reading(_.range(LSeg.page(gen.lineage, GenerationRows.Kind.Context.sql)(None, 1))).head
    val moved = context.copy(columns = context.columns.copy(a1 = Points.column((0, 1L), Points.Open)))
    storage.writing(_.put(moved))
    assertEquals(failure(storage.reading(_.get(LSeg.name, moved.key).map(LSegRow.value))), Some(StorageFailureClass.Fault) -> Some("stored-row"))
  }}

  private def outcome(work: => Boolean): Either[(StorageFailureClass, Option[String]), Boolean] = try Right(work) catch {
    case failure: StorageFailure => Left(failure.failureClass -> failure.state)
  }
  private val invalid = Left(StorageFailureClass.Fault -> Some("stored-row"))

  test("a root switch seeing another source's pointer cannot queue retirement of that source's vectors and tags") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val (foreign, gen) = root(storage, "b")
    val receipt = storage.ingest("a", Fixtures.snapshot())
    val claim = claimed(storage, "a")
    val a = source(storage, receipt.sessionId)
    val gate = new UnitGate
    val writer = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    var head = -1L
    gate.before = name => if (name == Units.PublishSwitch) {
      storage.writing(_.put(SrcRow.row(a.copy(published = foreign.published))))
      head = slots(fixture)
    }
    val job = jobOf(storage, claim.jobId)
    def holdings = storage.reading { view =>
      val pieces = view.range(Batch.page(gen.lineage, GenerationRows.Kind.Piece.sql)(None, 100)).map(BatchRow.value)
      val words = fixture.db.rows(s"SELECT stage,ordinal,value,words,link FROM ch_pieces WHERE source='${foreign.id}' ORDER BY stage,ordinal").map(r =>
        (r.text("stage"),r.whole("ordinal"),r.text("value"),r.text("words"),r.text("link")))
      val vectors = fixture.db.rows(s"SELECT stage,ordinal,arrayMap(x -> reinterpretAsUInt32(x),embedding) AS bits FROM ${ChronicleTables.vectors(config.embedding.dimensions).name} WHERE source='${foreign.id}' ORDER BY stage,ordinal")
        .map(r => (r.text("stage"),r.whole("ordinal"),r.wholes("bits")))
      (pieces,TagCounts.all(view,LTag,gen.lineage),words,vectors)
    }
    val held = holdings
    assert(held._1.exists(_.second.nonEmpty) && held._2.nonEmpty && held._3.nonEmpty && held._4.nonEmpty)
    val switched = outcome(writer.publishProblems(claim, new SyntheticRows(claim, 1, 2, config.embedding.dimensions)))
    val after = slots(fixture)
    val queued = storage.reading(_.range(Retire.page(a.id)(None, 10)))
    storage.maintenance.retire.unsafeRunSync()
    assertEquals((switched, after - head, queued.size, holdings == held), (invalid, 0L, 0, true))
    assertEquals(source(storage, a.id).published, foreign.published)
    assertEquals(jobOf(storage, job.id), job)
  }}

  for (what <- Vector("missing", "staged", "wrong revision", "wrong lineage", "wrong version", "wrong form"))
    test(s"a replacement cannot commit over a $what pointer target") { ClickHouseFixture { f =>
      val storage = started(f); val (src,gen) = root(storage,"a"); val job = jobOf(storage,gen.job)
      storage.writing(JobRows.put(_,job.copy(state=JobState.Queued,run=UUID.randomUUID(),fence=job.fence+1)))
      val c = claimed(storage,"a"); val leased = jobOf(storage,c.jobId); val gate = new UnitGate
      val other = f.storage(f.engine(),config,f.limits,gate)
      var before = -1L
      val bad: PublishedGeneration = what match {
        case "wrong revision" => PublishedGeneration.Lineage(gen.id,gen.revision+1,gen.lineage,gen.version.get)
        case "wrong lineage" => PublishedGeneration.Lineage(gen.id,gen.revision,UUID.randomUUID(),gen.version.get)
        case "wrong version" => PublishedGeneration.Lineage(gen.id,gen.revision,gen.lineage,gen.version.get+1)
        case "wrong form" => PublishedGeneration.Flat(gen.id,gen.revision)
        case _ => gen.pointer
      }
      gate.before = n => if (n==Units.PublishSwitch) {
        storage.writing { v => what match {
          case "missing" => v.delete(Gen.name,GenRow.key(src.id,gen.id))
          case "staged" => v.put(GenRow.row(gen.copy(published=false,version=None)))
          case _ => v.put(SrcRow.row(src.copy(published=Some(bad))))
        }}; before = slots(f)
      }
      assertEquals(outcome(other.publishProblems(c,new SyntheticRows(c,1,1,config.embedding.dimensions))),invalid)
      assertEquals(slots(f),before); assertEquals(jobOf(storage,c.jobId),leased)
      assertEquals(source(storage,src.id).published,Some(bad)); assert(storage.reading(_.range(Retire.page(src.id)(None,1))).isEmpty)
    }}

  for (state <- Vector("absent", "retired", "unformatted", "old-format")) test(s"an incremental switch rejects its $state parent even when its latest-version row and pointer survive") { ClickHouseFixture { fixture =>
    import PublicationFixtures.*
    val storage = started(fixture)
    def once(archive: SessionArchive) = ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync()
    val receipt = storage.ingest("a", request(long(150)))
    assert(once(storage))
    val prior = source(storage, receipt.sessionId).published.get
    val next = storage.ingest("a", request(long(260), Some(store(storage).headSnapshot("a", receipt.sessionId).source), prior.revision))
    val gate = new UnitGate
    val (engine, wire) = fixture.recorded()
    val writer = fixture.storage(engine, config, fixture.limits, gate)
    var from = 0
    var head = -1L
    gate.before = name => if (name == Units.PublishSwitch) {
      from = wire.requests.size
      val key = GenRow.key(receipt.sessionId, prior.generation)
      storage.writing { v =>
        state match {
          case "absent" => v.delete(Gen.name,key)
          case _ =>
            val parent = GenRow.value(v.get(Gen.name,key).get)
            val changed = state match {
              case "unformatted" => parent.copy(format=null)
              case "old-format" => parent.copy(format=PassageFormat.LegacyAnnotations.toString)
              case "retired" => parent.copy(retired=true)
              case _ => fail("unknown parent state")
            }
            v.put(GenRow.row(changed))
        }
      }
      head = slots(fixture)
    }
    var observed = Option.empty[(Option[UUID], Either[(StorageFailureClass, Option[String]), Boolean], Long, JobState)]
    assert(once(new ForwardingArchive(storage) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
        val result = outcome(writer.publishProblems(claim, rows))
        println(s"incremental switch: ${wire.requests.drop(from).map(ClickHouseFixture.named).mkString(", ")}")
        observed = Some((rows.parent.map(_.generation), result, slots(fixture) - head, jobOf(storage, next.jobId).state))
        false
      }
    }))
    assertEquals(observed, Some((Some(prior.generation), invalid, 0L, JobState.Running)))
    assertEquals(source(storage, receipt.sessionId).published, Some(prior))
  }}
}
