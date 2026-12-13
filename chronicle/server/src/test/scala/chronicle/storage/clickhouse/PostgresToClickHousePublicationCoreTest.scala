package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHousePublicationCoreTest extends munit.FunSuite {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 4 completed case runs kept: 206.6 s on 12 December 23:48 UTC, host load not recorded.
  // Three times that, rounded up to 15 s: 630 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(630, java.util.concurrent.TimeUnit.SECONDS)
  private val kinds = Pair.Authority.toSet ++ Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.Job, Logical.Generation, Logical.Interval, Logical.Passage, Logical.Span, Logical.Context, Logical.ValueBlock) ++
    ClickHouseTransferArchiveImport.kinds

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-core-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def slice(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]) =
        if (kinds(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
  }

  private def load: String = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_ != ' '))
  private def bytes(f: ClickHouseFixture): Long =
    f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  private def readKind(view: ExportView, kind: Logical): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
      page.check(kind, after, view.witness.snapshot, Pair.Wide)
      val next = acc ++ page.records
      assert(next.size <= Pair.Wide.records)
      page.next.fold(IO.pure(next))(last => IO.defer(loop(Some(last), next)))
    }
    loop(None, Vector.empty)
  }

  private def overCap(view: ExportView, intervals: Vector[Record]): ExportView = {
    val source = intervals.collect { case i: Record.Interval if i.segment == SegmentKind.Context => i }.maxBy(_.hi)
    val count = ClickHouseTransferPublicationCoreImport.CoreRows + 1
    val split = Vector.tabulate(count) { n =>
      source.copy(lo = Position(0, n.toLong), hi = if (n + 1 == count) source.hi else Position(0, n.toLong + 1))
    }.sortBy(key)(using keyOrder)
    new ExportView {
      val witness = view.witness
      def requireUnchanged = view.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]) = if (kind != Logical.Interval) view.page(kind, after) else IO {
        val rest = split.filter(r => after.forall(c => keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
        Page(rest.take(1), Option.when(rest.size > 1)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(rest.head)))))
      }
    }
  }

  test("a frozen publication points to its assigned revision, not the later source head") {
    paired(split = false) { (db, held) =>
      val flatId = UUID.randomUUID()
      db.transaction(c => Sql.exec(c, """INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count)
        SELECT ?,session_id,revision,profile,'ContextAwareProblems',0 FROM ch_generations WHERE id=?""", flatId, held))
      Some(flatId)
    }
  }

  test("the joined importer preserves an adjacent equal-origin Context boundary") {
    paired(split = true) { (db, held) =>
      db.transaction(c => Sql.exec(c, """WITH r AS (DELETE FROM ch_lineage_segments WHERE lineage=? AND kind='context' AND since=0 RETURNING *)
        INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by)
        SELECT lineage,origin,kind,since,until,lo_major,lo,0,1,staged_by FROM r UNION ALL
        SELECT lineage,origin,kind,since,until,0,1,hi_major,hi,staged_by FROM r""", held))
      None
    }
  }

  private def paired(split: Boolean)(plant: (Database, UUID) => Option[UUID]): Unit = {
    println(s"publication core pair start load=$load")
    Pair.postgres { initial =>
      val cfg = initial.copy(indexing = initial.indexing.copy(incrementalPublication = true))
      Pair.started(cfg) { db =>
        val pg = new PostgresArchive(db, cfg)
        val worker = ModelFixtures.worker(pg, new Scripted, new Vectors, cfg, new WorkerLog().logger)
        val one = request(List(context(0)))
        val requestOne = one.copy(metadata = one.metadata.copy(project = Some("pin project"), tags = List("pin tag")))
        val first = pg.ingest("a", requestOne)
        assert(worker.once.unsafeRunSync())
        val old = pg.session("a", first.sessionId).view
        val two = request(List(context(0), context(1)), Some(requestOne.source), 1)
        pg.ingest("a", two.copy(metadata = two.metadata.copy(project = Some("new head project"), tags = List("head tag"))))
        // This fixture's job parent uses the base tree's millisecond codec. Only the owned database is changed.
        db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
        val flat = plant(db, old.generationId.get)
        val input = Pair.inputs(cfg, db)
        val binding = input.binding
        ClickHouseFixture { fixture =>
          val config = Engines.config(fixture.db, Engines.Units)
          val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
          val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
          val fence = new PostgresTransferFence(db, binding)
          val extensions = ClickHouseTransferParts.compose(Vector(
            new ClickHouseTransferWorkAccepted(config, Pair.Wide), new ClickHouseTransferWorkCohorts(input.declaration, config, Pair.Wide),
            new ClickHouseTransferPublicationCoreImportParents("a", config), new ClickHouseTransferRegistryImport(input.declaration, config, Pair.Wide),
            new ClickHouseTransferArchiveImport(physical, config, Pair.Wide), new ClickHouseTransferPublicationCoreImport(config, Pair.Wide),
            new ClickHouseTransferPublicationTags(config, Pair.Wide), new ClickHouseTransferPublicationPayload(config, Pair.Wide)))
          def opened(): StoreImport = new ClickHouseTransfer(fixture.engine(), physical, config, input.declaration, binding.placement,
            binding.accountKeyIdentity, binding.adoption, binding.policy, Pair.Wide, extensions)
          val withoutJobs = ClickHouseTransferParts.compose(extensions.flatMap(ClickHouseTransferParts.partsOf).filterNot(_.kinds(Logical.Job)))
          def noJobs(): StoreImport = new ClickHouseTransfer(fixture.engine(), physical, config, input.declaration, binding.placement,
            binding.accountKeyIdentity, binding.adoption, binding.policy, Pair.Wide, withoutJobs)
          val prep = for {
            path <- folder
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), id, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, cfg.indexingPolicy.defaultEnabled, None)
          } yield read
          prep.use { read =>
            read.prepareForSeal(Pair.Wide, Pair.Wide) *> slice(read).exporting(Pair.Wide) { view => for {
              manifest <- ExportView.scan(view, Pair.Wide)
              rows <- kinds.toVector.traverse(k => readKind(view, k).map(k -> _)).map(_.toMap)
              r = Reservation(read.frozen, manifest.root)
              data = Pair.Slice(slice(read), manifest, r, rows)
              _ <- IO {
                val s = rows(Logical.Source).collectFirst { case s: Record.Source if s.session == first.sessionId => s }.get
                val g = rows(Logical.Generation).collectFirst { case g: Record.Generation if s.published.contains(g.id.id) => g }.get
                assertEquals(g.revision, old.revision)
                assert(g.revision < s.revision)
                flat.foreach { id =>
                  val pin = rows(Logical.Generation).collectFirst { case p: Record.Generation if p.id.id == id => p }.get
                  assertEquals((pin.revision, pin.format, pin.run, pin.lineage),
                    (old.revision, Some(chronicle.api.PassageFormat.ContextAwareProblems.toString), None, None))
                }
                if (split) {
                  val lane = rows(Logical.Interval).collect { case i: Record.Interval if i.lineage == g.id.id && i.segment == SegmentKind.Context => i }
                  val boundary = Position(0, 1L)
                  assertEquals(lane.map(i => i.lo -> i.hi), Vector(Position(0, 0L) -> boundary, boundary -> Position(Points.Open._1, Points.Open._2)))
                }
              }
              unsupported <- noJobs().preflight(r, manifest, view).attempt
              _ <- IO(unsupported match {
                case Left(e: TransferFailure) => assertEquals((e.code, e.kind), (Refusal.InvalidRecord, Some(Logical.Job)))
                case other => fail(s"expected kind 30 refusal, got $other")
              })
              empty <- Pair.pristine(opened())
              tooMany = overCap(view, rows(Logical.Interval))
              over <- ExportView.scan(tooMany, Pair.Wide)
              cap <- opened().preflight(Reservation(read.frozen, over.root), over, tooMany).attempt
              _ <- IO(cap match {
                case Left(e: TransferFailure) =>
                  val lane = rows(Logical.Interval).collectFirst { case i: Record.Interval if i.segment == SegmentKind.Context => i }.get
                  assertEquals((e.code, e.kind, e.range), (Refusal.Limit, Some(Logical.Interval), Some(rangeOf(key(lane)))))
                case other => fail(s"expected kind 42 limit, got $other")
              })
              _ <- Pair.pristine(opened()).map(assertEquals(_, empty))
              start <- IO(System.nanoTime())
              copied <- Pair.copy(opened(), data, Pair.Wide)
              staged <- IO(System.nanoTime())
              scratch <- IO(bytes(fixture))
              // Reopen while a prefix of products is installed, not just after copying the frozen source.
              partial <- IO.defer {
                val t = opened()
                def loop(p: Progress): IO[Progress] = {
                  assert(p.sequence.value < 512L)
                  p.phase match {
                    case Phase.Link(Some(pos)) if !ClickHouseTransfer.Continue.unpack(pos).validating => t.fill(r, p, Pair.Wide).map(_.next)
                    case _ => t.fill(r, p, Pair.Wide).flatMap(e => loop(e.next))
                  }
                }
                loop(copied)
              }
              validated <- IO(System.nanoTime())
              reopened = opened()
              _ <- reopened.journal(r).map(assertEquals(_, partial))
              _ <- Pair.fill(reopened, r, Pair.Wide, partial)
              installed <- IO(System.nanoTime())
              verified <- Pair.verify(opened(), data, Pair.Single)
              _ <- IO {
                val end = System.nanoTime()
                val n = rows(Logical.Generation).size + rows(Logical.Interval).size
                val peak = bytes(fixture).max(scratch)
                println(f"publication core pair: $n rows; copy ${n / ((staged - start) / 1e9)}%.3f rows/s; validation ${n / ((validated - staged) / 1e9)}%.3f rows/s; promotion ${n / ((installed - validated) / 1e9)}%.3f rows/s; readback ${n / ((end - installed) / 1e9)}%.3f rows/s; sampled active bytes $peak; load=$load")
              }
              retired <- fence.retire(r, verified)
              _ <- opened().complete(verified, retired, None)
              _ <- IO {
                val serving = fixture.storage(fixture.engine(), cfg)
                val id = first.sessionId
                val c = chronicle.api.PassageSourceSpan(context(0).id, 0, 0, context(0).text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                def pinned = serving.reading { read =>
                  val held = GenRow.value(read.get(ChronicleKinds.Gen.name, GenRow.key(id, old.generationId.get)).get)
                  val ranges = Generations.Held.version("a", held, GenerationRows.Kind.Context)
                  read.select(ranges.query("r.value AS value", (0, 0L), Points.Open, 2L, "r.ordinal")) { r =>
                    Wire.decode(chronicle.api.PassageSourceSpan.codecJson, Wire.parse(r.text("value")))
                  }
                }
                serving.reading { read =>
                  val held = GenRow.value(read.get(ChronicleKinds.Gen.name, GenRow.key(id, old.generationId.get)).get)
                  val row = SrcRow.value(read.get(ChronicleKinds.Src.name, SrcRow.kind.key(id)).get)
                  assertEquals(row.published, Some(held.pointer))
                  assert(row.head > held.revision)
                  val scope = PubRow.value(read.get(ChronicleKinds.Pub.name, PubRow.key("a", id)).get)
                  val tags = PubTagRow.value(read.get(ChronicleKinds.PubTag.name, PubTagRow.key("a", id)).get)
                  assertEquals((scope.revision, scope.project, tags.metadata), (old.revision, requestOne.metadata.project, requestOne.metadata.tags.toVector))
                }
                assertEquals(pinned, Vector(c))
                val replacement = ModelFixtures.worker(serving, new Scripted, new Vectors, cfg, new WorkerLog().logger)
                assert(replacement.once.unsafeRunSync())
                val live = serving.session("a", id).view
                assert(live.generationId.exists(g => !old.generationId.contains(g)))
                assertEquals(pinned, Vector(c))
                flat.foreach { id =>
                  val pin = chronicle.api.ContentView(old.revision, Some(id))
                  val actual = serving.pageChunks("a", first.sessionId, 0, 1, Some(pin), ReadBudget.unrestricted)
                  assertEquals(actual.view, pin)
                  assertEquals(actual.chunks, Nil)
                }
              }
            } yield () }
          }.unsafeRunSync()
        }
      }
    }
  }
}
