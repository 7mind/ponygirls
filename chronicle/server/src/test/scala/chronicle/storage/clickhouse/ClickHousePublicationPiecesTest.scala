package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{message, request}
import chronicle.api.{Chunk, JobState, PassageFormat, Span}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.Try
import ponygirls.clickhouse.{ReadView, StagedRow, StagedValue}

final class ClickHousePublicationPiecesTest extends PublicationPiecesContract(ClickHousePublicationPiecesFixture) {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 200 completed case runs kept: 102.2 s on 12 December 23:55 UTC, host load not recorded.
  // Three times that, rounded up to 15 s: 315 s (before: the contract's 2 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(315, java.util.concurrent.TimeUnit.SECONDS)
  import ClickHousePublicationPiecesFixture.*
  import PublicationPieces.*

  test("native flat pieces retain raw signed and nonfinite bits without asserting a historical rank or tags") {
    ClickHouseFixture { f =>
      val storage = start(f, Fixtures.config(), UnitSeam.none)
      val config = Fixtures.config()
      val (g, batch, chunks) = seeded(storage, config, 2, flat = true)
      val table = ChronicleTables.vectors(config.embedding.dimensions).name
      val bits = Vector(0x80000000, 0x7fc00001, 0x7f800000)
      val raw = bits.map(n => s"reinterpretAsFloat32(toUInt32(${Integer.toUnsignedLong(n)}))").mkString("[", ",", "]")
      f.db.command(s"ALTER TABLE $table UPDATE embedding=$raw WHERE source='${g.source}' AND stage='${batch.second}' AND ordinal=0 SETTINGS mutations_sync=2")
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Fill(g.source, g.id))
        assertEquals(reader.fillSegments(plan, None, 1), None)
        val page = reader.pieces(plan, 0, 3, Selection.Whole)
        assertEquals(page.map(_.value.chunk), chunks)
        assertEquals(page.map(_.value.pin), chunks.indices.map(i => SessionProjection.PiecePin(SessionProjection.PieceLocation(g.id, i), None)).toVector)
        assertEquals(page.head.vector, VectorBits.Piece(bits))
        assertEquals(reader.facts(plan), Facts(page.map(_.encodedBytes).max, 0, 1, 0))
        assertEquals(intercept[DomainError](reader.tags(plan, None, 1)).code, "projection")
      }}
      val extra = foreignOverlap(storage, config, batch, chunks.head)
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Verify(g.source, g.id))
        intercept[NotDense](reader.pieces(plan, 0, 1, Selection.Whole))
      }}
      storage.writing(_.delete(extra.kind, extra.key))
      // A duplicate stored vector is not a map update, even with identical bits.
      f.db.command(s"INSERT INTO $table SELECT * FROM $table WHERE stage='${batch.second}' AND ordinal=1 SETTINGS insert_deduplicate=0")
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Verify(g.source, g.id))
        intercept[NotDense](reader.pieces(plan, 1, 1, Selection.Whole))
      }}
      val pieceTable = ChronicleTables.Pieces.name
      f.db.command(s"INSERT INTO $pieceTable SELECT * FROM $pieceTable WHERE stage='${batch.stage}' AND ordinal=0 SETTINGS insert_deduplicate=0")
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Verify(g.source, g.id))
        intercept[NotDense](reader.pieces(plan, 0, 1, Selection.Whole))
        val fill = reader.plan(Target.Fill(g.source, g.id))
        intercept[NotDense](reader.fillSegments(fill, None, 1))
      }}
    }
  }

  test("a lineage Verify plan opens but an overlapping foreign batch invalidates the affected window") {
    ClickHouseFixture { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, batch, chunks) = seeded(storage, config, 2, flat = false)
      foreignOverlap(storage, config, batch, chunks.head)
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Verify(g.source, g.id))
        intercept[NotDense](reader.pieces(plan, 0, 1, Selection.Whole))
        assertEquals(reader.pieces(plan, 1, 1, Selection.Whole).map(_.value.chunk), chunks.drop(1))
      }}
    }
  }

  test("a removed Unicode key advances the candidate cursor across an unrelated commit") {
    import ProblemPassages.{Decision, Part, Point}
    val base = Fixtures.config()
    val config = base.copy(indexing = base.indexing.copy(incrementalPublication = true, metadataHorizonWindows = 2))
    use(config, SpaceForm.Piece) { fixture =>
      val privateUse = "\ue000"; val supplementary = "𐀀"
      val annotate = new ScriptedAnnotator {
        def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
          Decision(window.fragments.indices.map { n =>
            val label = window.fragments(n).messagePosition match {
              case 0 => "a"
              case 1 if window.fragments.size == 3 => privateUse
              case 1 => "b"
              case _ => supplementary
            }
            Part(Point(n, 0), Point(n + 1, 0), false, label, List(label))
          }.toVector)
        }
      }
      val messages = List.tabulate(3)(i => message(s"m$i", i, s"piece $i"))
      val initial = request(messages)
      fixture.archive.ingest("a", initial)
      def run(archive: SessionArchive): Unit = {
        val processed = ModelFixtures.worker(archive, annotate, new PublicationFixtures.Vectors, config, new WorkerLog().logger).once.unsafeRunSync()
        assert(processed)
      }
      run(fixture.archive)
      fixture.archive.ingest("a", request(messages :+ message("m3", 3, "append"), Some(initial.source), 1))
      val outcome = new AtomicReference[Try[Boolean]]
      run(new ForwardingArchive(fixture.archive) {
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
          val result = Try {
            assert(!fixture.stop(claim, rows))
            val plan = fixture.read(_.plan(candidate(claim)))
            assert(plan.parent.nonEmpty)
            assertEquals(fixture.read(_.tags(plan, Some("a"), 1)), TagPage(Vector("b"), Some("b")))
            fixture.archive.ingest("a", request(List(message("other", 0, "an unrelated revision"))))
            val removed = fixture.read(_.tags(plan, Some("b"), 1))
            assertEquals(removed, TagPage(Vector.empty, Some(privateUse)))
            assertEquals(fixture.read(_.tags(plan, removed.next, 1)), TagPage(Vector(supplementary), None))
            fixture.archive.publishProblems(claim, rows)
          }
          outcome.set(result); result.get
        }
      })
      assert(outcome.get().get)
    }
  }

  private def tagLoad: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private def tagCase(name: String)(work: ClickHouseFixture => Unit): Unit = {
    val before = tagLoad
    try ClickHouseFixture(work) finally println(s"publication tag case $name: load $before -> $tagLoad")
  }

  private final class TagReader(f: ClickHouseFixture, config: Config) {
    private val wire = new MeasuredWire(f.db.wire())
    private val storage = f.storage(f.over(_ => wire), config)
    def read[A](work: PublicationPieces => A): A = storage.reading(view => ClickHousePublicationPieces.read(view, storage)(work))
    def measured[A](name: String)(work: => A): A = {
      wire.clear()
      val before = tagLoad
      val started = System.nanoTime()
      try work finally {
        val elapsed = (System.nanoTime() - started) / 1000000.0
        val sent = wire.sent
        println(f"publication tag read $name%s: $elapsed%.1f ms at load $before%s -> $tagLoad%s, ${sent.size}%d statements, " +
          s"${sent.map(_.readRows).sum} physical rows / ${sent.map(_.readBytes).sum} read bytes / ${sent.map(_.answered).sum} reply bytes")
        println(sent.map(s => s"${s.name}: ${s.readRows}/${s.readBytes}/${s.answered} (HTTP ${s.status})").mkString("  ", "; ", ""))
      }
    }
  }

  test("the widest tag seek exhausts a small published lineage") {
    tagCase("small exhausted page") { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, _, _) = seeded(storage, config, 1, flat = false)
      val reader = new TagReader(f, config)
      val plan = reader.read(_.plan(Target.Published(g.source, g.id)))
      assertEquals(reader.measured("1 counter, exhausted")(reader.read(_.tags(plan, None, Int.MaxValue))), TagPage(Vector("tag"), None))
      assertEquals(reader.read(_.tags(plan, Some("tag"), Int.MaxValue)), TagPage(Vector.empty, None))
    }
  }

  test("a wide tag seek refuses an actual row overflow without shortening its page") {
    tagCase("row overflow") { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, _, _) = seeded(storage, config, 1, flat = false)
      val rowCap = ClickHousePublicationPiecesRows.MaxPageRows
      val labels = Vector.tabulate(rowCap - 1)(i => f"counter-$i%05d")
      def put(label: String) = TagCounts.row(ChronicleKinds.LTag, g.lineage, label, 1L)
      storage.writing(v => labels.foreach(label => v.put(put(label))))
      val reader = new TagReader(f, config)
      val plan = reader.read(_.plan(Target.Published(g.source, g.id)))
      def tags(limit: Int): TagPage = reader.read(_.tags(plan, None, limit))
      assertEquals(reader.measured(s"$rowCap counters, exhausted")(tags(Int.MaxValue)), TagPage(labels :+ "tag", None))
      storage.writing(_.put(put("overflow")))
      val refused = intercept[DomainError](reader.measured(s"${rowCap + 1} counters, overflow")(tags(Int.MaxValue)))
      assertEquals(refused.code, "read-budget")
      assertEquals(tags(1), TagPage(Vector(labels.head), Some(labels.head)))
    }
  }

  test("a wide tag seek still validates a malformed counter before its cursor") {
    tagCase("malformed counter before cursor") { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, _, _) = seeded(storage, config, 1, flat = false)
      storage.writing(_.put(TagCounts.row(ChronicleKinds.LTag, g.lineage, "earlier", 0L)))
      storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
        val plan = reader.plan(Target.Published(g.source, g.id))
        assertEquals(intercept[DomainError](reader.tags(plan, Some("tag"), Int.MaxValue)).code, "projection")
      }}
    }
  }

  test("an oversized tag reply refuses by type even under a small wire envelope") {
    ClickHouseFixture { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, _, _) = seeded(storage, config, 1, flat = false)
      val offered = 2000
      storage.writing { v =>
        (0 until offered).foreach(i => v.put(TagCounts.row(ChronicleKinds.LTag, g.lineage, s"counter-$i", 1)))
      }
      val (engine, limits) = f.configured(_.copy(maxAnswerBytes = 16L * 1024))
      val handle = f.storage(engine, config, limits)
      handle.reading { view => ClickHousePublicationPieces.read(view, handle) { reader =>
        val plan = reader.plan(Target.Published(g.source, g.id))
        assertEquals(intercept[DomainError](reader.tags(plan, None, offered)).code, "read-budget")
      }}
    }
  }

  test("a counted prefix can exhaust the physical read envelope for a one-tag page") {
    ClickHouseFixture { f =>
      val config = Fixtures.config()
      val storage = start(f, config, UnitSeam.none)
      val (g, _, chunks) = seeded(storage, config, 256, flat = false)
      val handle = f.storage(f.engine(), config)
      val units = new ClickHouseSearchUnits(handle, IndexProfileCatalog.current(config).preferred)
      def read[A](work: PublicationPieces => A): A = units.readSnapshot((view, _, _, _) => ClickHousePublicationPieces.read(view, handle)(work))
      val target = Target.Published(g.source, g.id)
      val plan = read(_.plan(target))
      val begin = System.nanoTime()
      val page = read(_.pieces(plan, 0, chunks.size, Selection.Whole))
      val fitted = (System.nanoTime() - begin) / 1000000L
      assertEquals(page.map(_.value.chunk), chunks)
      assertEquals(read(_.tags(plan, None, 1)), TagPage(Vector("tag"), None))
      val fill = read(_.plan(Target.Fill(g.source, g.id)))
      assertEquals(read(_.fillSegments(fill, None, 2)), Some(Vector(FillSegment(0L, None))))
      // Counts alone have a digest-keyed prefix; SQL LIMIT cannot keep this read from touching it.
      val planted = 70000
      storage.writing { v =>
        (0 until planted).foreach(i => v.put(TagCounts.row(ChronicleKinds.LTag, g.lineage, s"counter-$i", 1)))
      }
      val clock = System.nanoTime()
      assertEquals(intercept[DomainError](read(_.tags(plan, None, 1))).code, "read-budget")
      val refused = (System.nanoTime() - clock) / 1000000L
      println(s"publication pieces fixture: ${chunks.size} chunks / ${page.map(_.encodedBytes).sum} encoded bytes, $fitted ms; $planted extra counters, limit 1 refused in $refused ms")
    }
  }
}

private object ClickHousePublicationPiecesFixture extends PublicationPiecesContract.Backend {
  import PublicationPieces.*
  val forms = List(SpaceForm.Piece)
  private val owner = "a"
  private val lane = GenerationRows.Kind.Piece
  private final class SwitchStopped extends RuntimeException(null, null, false, false)
  def start(f: ClickHouseFixture, config: Config, seam: UnitSeam): ClickHouseStorage = {
    val storage = f.storage(f.engine(), config, f.limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  def use(config: Config, form: SpaceForm)(work: PublicationPiecesContract.Fixture => Unit): Unit = ClickHouseFixture { f =>
    println(s"publication pieces contract fixture start load=${java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')}")
    val gate = new UnitGate
    val storage = start(f, config, gate)
    val handle = f.storage(f.engine(), config)
    val joined = new ClickHouseSearchUnits(storage, IndexProfileCatalog.current(config).preferred)
    work(new PublicationPiecesContract.Fixture {
      def archive: ClickHouseStorage = handle
      def read[A](work: PublicationPieces => A): A = joined.readSnapshot((view, _, _, _) => ClickHousePublicationPieces.read(view, storage)(work))
      def stop(claim: Claim, rows: ProblemRows): Boolean = {
        gate.before = name => if (name == Units.PublishSwitch) throw new SwitchStopped
        try storage.publishProblems(claim, rows) catch { case _: SwitchStopped => false }
        finally gate.before = _ => ()
      }
      def sweep(): Unit = storage.maintenance.sweepStaged.unsafeRunSync()
      private def gen(v: ReadView, plan: Plan): StoredGeneration = v.get(GenRow.kind.name, GenRow.key(plan.target.session, plan.publication.generation)).map(GenRow.value).get
      def legacy(plan: Plan): Vector[Piece] = storage.reading { v =>
        val g = gen(v, plan)
        val held = Generations.Held.version(owner, g, lane)
        val seg = v.range(ChronicleKinds.LSeg.page(g.lineage, lane.sql)(None, 1000)).map(LSegRow.value)
          .filter(s => g.version.exists(ver => s.since <= ver && s.until > ver))
        (0 until g.pieces by 64).iterator.flatMap { first =>
          Generations.members(v, held, ChronicleTables.vectors(config.embedding.dimensions), first.toLong, (first + 64).min(g.pieces).toLong).map { r =>
            val slot = r.ordinal
            val origin = seg.find(s => s.lo._2 <= slot && slot < s.hi._2).get.origin
            val bits = r.vector.get.iterator.map(n => java.lang.Float.floatToRawIntBits(n.toFloat)).toVector
            piece(slot, origin, slot, Some(slot), r.chunk, VectorBits.Piece(bits))
          }
        }.toVector
      }
      def damaged[A](absent: UUID, zero: UUID)(work: PublicationPieces => A): A = {
        val (staged, batch, missing, zeroSlot, rest) = storage.reading { v =>
          val stage = SGenRow.value(v.range(ChronicleKinds.SGen.page()(None, 2)).head)
          val b = BatchRow.value(v.range(ChronicleKinds.Batch.page(stage.lineage, lane.sql, stage.generation)(None, 2)).head)
          val vectors = ChronicleTables.vectors(config.embedding.dimensions)
          val held = Generations.Held.own(owner, stage, lane)
          val rows = Generations.members(v, held, vectors, b.lo._2, b.hi._2)
          (stage, b, rows.find(_.chunk.id == absent).get.ordinal, rows.find(_.chunk.id == zero).get.ordinal, rows)
        }
        val stage = storage.staging { st =>
          val out = st.open(ChronicleTables.vectors(config.embedding.dimensions), owner, staged.source.toString)
          out.insert(rest.filterNot(_.ordinal == missing).map { p =>
            if (p.ordinal == zeroSlot) StagedRow(p.ordinal.toLong, List(StagedValue.Vector(Vector.fill(config.embedding.dimensions)(0.0f))))
            else Generations.vectorRow(p)
          }); out
        }
        val rollback = new RuntimeException(null, null, false, false) {}
        var answer = Option.empty[A]
        try storage.writing { v =>
          v.put(BatchRow.row(batch.copy(second = v.record(stage))))
          answer = Some(ClickHousePublicationPieces.read(v, storage)(work))
          throw rollback
        } catch { case e: RuntimeException if e eq rollback => answer.get }
      }
    })
  }

  /** The overlapping batch names real stages at a foreign namespace. The payload join alone would hide it. */
  def foreignOverlap(storage: ClickHouseStorage, config: Config, batch: StoredBatch, chunk: Chunk): ponygirls.clickhouse.Row = {
    val rogue = storage.staging { st =>
      val row = ProblemRows.Piece(0, 0, chunk, ProblemRows.Embedded.Accepted(List(1.0, 0.0, 0.0)),
        ProblemPassages.SourceSpan(chunk.spans.head.messageId, 0, 0, chunk.text.length))
      val content = st.open(ChronicleTables.Pieces, "foreign", chunk.sessionId.toString); content.insert(List(Generations.pieceRow(row)))
      val vectors = st.open(ChronicleTables.vectors(config.embedding.dimensions), "foreign", chunk.sessionId.toString); vectors.insert(List(Generations.vectorRow(row)))
      content -> vectors
    }
    storage.writing { v =>
      val row = BatchRow.row(batch.copy(n = 1, stage = v.record(rogue._1), second = v.record(rogue._2), hi = (0, 1L), rows = 1L))
      v.put(row); row
    }
  }

  def seeded(storage: ClickHouseStorage, config: Config, count: Int, flat: Boolean): (StoredGeneration, StoredBatch, Vector[Chunk]) = {
    val text = "native stored piece"
    val m = message("m0", 0, text)
    val session = storage.ingest(owner, request(List(m))).sessionId
    val claim = storage.claim(Set(config.profile), ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).get
    val id = UUID.randomUUID()
    val chunks = Vector.tabulate(count)(i => Chunk(UUID.randomUUID(), session, text, s"piece $i", List("tag"), List(Span(m.id, 0, text.length)), 0.0))
    val rows = chunks.zipWithIndex.map { (chunk, n) =>
      ProblemRows.Piece(0, n, chunk, ProblemRows.Embedded.Accepted(List(0.125, -0.5, 0.875)), ProblemPassages.SourceSpan(m.id, 0, 0, text.length))
    }
    val (content, vectors) = storage.staging { st =>
      val content = st.open(ChronicleTables.Pieces, owner, session.toString); content.insert(rows.map(Generations.pieceRow))
      val vectors = st.open(ChronicleTables.vectors(config.embedding.dimensions), owner, session.toString); vectors.insert(rows.map(Generations.vectorRow))
      content -> vectors
    }
    storage.writing { v =>
      val source = v.get(SrcRow.kind.name, SrcRow.kind.key(session)).map(SrcRow.value).get
      val job = v.get(JobRows.kind.name, JobRows.kind.key(claim.jobId)).map(r => JobRows.value(JobRows.kind, r.body)).get
      val g = StoredGeneration(session, id, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, id, Option.unless(flat)(0), claim.runId,
        claim.jobId, None, 0, count, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
      val batch = StoredBatch(id, lane, id, 0, v.record(content), v.record(vectors), (0, 0L), (0, count.toLong), 0, count.toLong)
      v.put(BatchRow.row(batch)); v.put(GenRow.row(g)); v.put(SrcRow.row(source.copy(published = Some(g.pointer))))
      JobRows.put(v, job.copy(state = JobState.Complete, until = None))
      if (!flat) {
        v.put(LSegRow.row(Segment(id, lane, 0, (0, 0L), Points.Open, id, Segment.Open)))
        v.put(LVerRow.row(StoredVersion(id, 0, id, claim.runId, claim.jobId)))
        v.put(TagCounts.row(ChronicleKinds.LTag, id, "tag", count.toLong))
        PublishedRows.publish(v, claim, g, Vector("tag"), 4)
      }
      (g, batch, chunks)
    }
  }
}
