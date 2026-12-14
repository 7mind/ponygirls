package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.api.{Chunk, ContentView, IngestRequest, PassageFormat, PassageInfo, PassagePoint, PassageSourceSpan, SearchFilter, Span}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, Path}
import java.sql.Connection
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.Engines

final class PostgresToClickHousePublicationJoinTest extends munit.FunSuite {
  // A limit of this suite's own, from its first measurements (owner decision Q600): the flat pin with 38 records
  // completed in 186.628 s at a host load of 66 to 123, the blocked cut with 29 records in 125.307 s at 65 to 85,
  // the exceptional tag in 10.699 s. About three times the largest; the leg's five minutes left a margin of 1.6.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(10, java.util.concurrent.TimeUnit.MINUTES)
  private val Owner = "a"
  private val FirstRevision = 1
  private val HeadRevision = FirstRevision + 1
  private val PassageTag = "old passage"
  private val PieceTag = "old piece"
  private val RevisionTag = "old metadata"
  private val Context = PublicationFixtures.context(0)

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-joined-publication"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def load: String = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_ != ' '))
  private def disk(f: ClickHouseFixture): Long = f.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  private def view(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      // The separate shared-index transfer is not part of this legacy publication case. No work stream is masked.
      def page(kind: Logical, after: Option[Cursor]): IO[Page] =
        if (kind.family == Family.Search && kind != Logical.ValueBlock) IO.pure(Page(Vector.empty, None))
        else read.page(kind, after, bounds)
    })
  }
  private def collect(view: ExportView, kind: Logical, bounds: Bounds): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
      page.check(kind, after, view.witness.snapshot, bounds)
      val rows = acc ++ page.records
      assert(rows.size <= Pair.Wide.records)
      page.next.fold(IO.pure(rows))(next => IO.defer(loop(Some(next), rows)))
    }
    loop(None, Vector.empty)
  }

  // Historical compatibility input: use the real revision writer, not a worker or a queued job which a fixture
  // later deletes. The publication is installed as the earlier PostgreSQL release's native rows.
  private def archive(c: Connection, pg: PostgresArchive, source: UUID, request: IngestRequest, revision: Int): Unit = {
    if (revision == FirstRevision) Sql.exec(c, "INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?)",
      source, Owner, pg.sourceKey(request))
    val written = EpochWriter.write(c, RevisionLayoutPolicy.production, source, revision - 1, revision,
      SnapshotProjection(request), () => (), None)
    Sql.exec(c, "UPDATE ch_sources SET revision=? WHERE id=?", revision, source)
    EpochWriter.switched(c, written)
    written.finishFiles()
  }
  private def generation(c: Connection, db: Database, source: UUID, id: UUID, passages: Int, lineage: Boolean): Unit = {
    Sql.exec(c, """INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,lineage,lineage_version)
      VALUES(?,?,?,?,?,?,NULLIF(?,'')::uuid,NULLIF(?,-1))""", id, source, FirstRevision, db.profiles.preferred.profile,
      PassageFormat.ContextAwareProblems.toString, passages, if (lineage) id.toString else "", if (lineage) 0 else -1)
    Sql.exec(c, "UPDATE ch_sources SET published=? WHERE id=?", id, source)
    Sql.exec(c, "INSERT INTO ch_context_spans VALUES(?,?,?,?,?,?)", id, 0L, Context.id, 0, 0, utf8(Context.text).size)
  }

  private def prepared(config: Config, db: Database, target: Resource[IO, StoreImport],
    fence: PostgresTransferFence): Resource[IO, PostgresTransferPreparation] = for {
    directory <- folder
    empty <- Resource.eval(target.use(Pair.pristine))
    frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
    read <- PostgresTransferPreparation.open(fence, frozen, directory, db.profiles, config.indexingPolicy.defaultEnabled, None)
  } yield read

  private def paired(label: String)(plant: (Config, Database) => (Pair.Slice => Unit, (StoreImport, Pair.Slice) => IO[Unit], ClickHouseStorage => Unit)): Unit = {
    println(s"joined $label setup load=$load")
    Pair.postgres { config => Pair.started(config) { db =>
      val (frozenFacts, readProducts, serve) = plant(config, db)
      val input = Pair.inputs(config, db)
      val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val open = ClickHouseTransferSliceOpen.resource(cfg, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, Pair.Wide)
        val fence = new PostgresTransferFence(db, binding)
        prepared(config, db, open, fence).use { read => for {
          _ <- read.prepareForSeal(Pair.Wide, Pair.Wide)
          source = view(read)
          slice <- source.exporting(Pair.Wide) { v => for {
            manifest <- ExportView.scan(v, Pair.Wide)
            rows <- Vector(Logical.Source, Logical.Generation, Logical.Job, Logical.StagedGeneration, Logical.Interval,
              Logical.Piece, Logical.PieceLink, Logical.PublicationTag, Logical.LineageTag, Logical.ValueBlock).traverse(k =>
              collect(v, k, Pair.Wide).map(k -> _)).map(_.toMap)
          } yield Pair.Slice(source, manifest, Reservation(read.frozen, manifest.root), rows) }
          _ <- IO {
            assertEquals(slice.rows(Logical.Job), Vector.empty)
            assertEquals(slice.rows(Logical.StagedGeneration), Vector.empty)
            frozenFacts(slice)
            println(s"joined $label copy starts load=$load")
          }
          start <- IO.monotonic
          copied <- open.use(Pair.copy(_, slice, Pair.Wide))
          staged <- IO.monotonic
          scratch <- IO(disk(f))
          _ <- open.use { t => t.journal(slice.reservation).map(assertEquals(_, copied)) *> Pair.fill(t, slice.reservation, Pair.Wide, copied) }
          filled <- IO.monotonic
          overlap <- IO(disk(f))
          verified <- open.use { t =>
            readProducts(t, slice) *> t.exporting(Pair.Wide)(ReadbackWitness.scan(slice.manifest, _, Pair.Wide)).flatMap(t.verifyAt(slice.reservation, _))
          }
          checked <- IO.monotonic
          _ <- IO {
            val n = slice.manifest.kinds.iterator.map(_.count).sum
            println(f"joined $label: $n%d records; copy ${n / ((staged - start).toMillis / 1000.0)}%.2f rows/s; " +
              f"validate/fill ${n / ((filled - staged).toMillis / 1000.0)}%.2f rows/s; " +
              f"readback ${n / ((checked - filled).toMillis / 1000.0)}%.2f rows/s; sampled active bytes ${scratch.max(overlap)}%d; load=$load")
          }
          retired <- fence.retire(slice.reservation, verified)
          _ <- open.use(_.complete(verified, retired, None))
        } yield () }.unsafeRunSync()
        serve(f.storage(f.engine(), config))
        println(s"joined $label completed load=$load")
      }
    }}
  }

  test("the default entrance serves a historical flat's own scope, tags and linked piece after Complete") {
    paired("flat") { (config, db) =>
      val pg = new PostgresArchive(db, config)
      val source = UUID.randomUUID(); val id = UUID.randomUUID(); val passId = UUID.randomUUID()
      val found = PublicationFixtures.message("historical-finding", 1, "A retained historical finding")
      val requested = PublicationFixtures.request(List(Context, found))
      val old = requested.copy(metadata = requested.metadata.copy(project = Some("old project"), gitBranch = Some("old branch"),
        startedAt = Some("2026-01-02T03:04:05.123456Z"), tags = List(RevisionTag)))
      val continued = PublicationFixtures.request(List(Context), Some(old.source), FirstRevision)
      val head = continued.copy(metadata = continued.metadata.copy(project = Some("head project"), gitBranch = Some("head branch"),
        startedAt = Some("2026-01-03T03:04:05Z"), tags = List("head only")))
      val end = utf8(found.text).size
      val info = PassageInfo(passId, 0, "An archived finding", List(PassageTag), PassagePoint(found.id, 1, 0),
        PassagePoint(found.id, 1, end), end.toLong, 1L, 1L)
      val chunk = Chunk(UUID.randomUUID(), source, found.text, info.summary, List(PieceTag), List(Span(found.id, 0, end)), 0.0)
      val stored = Vector(0.75f, -0.5f, 0.25f)
      db.transaction { c =>
        Sql.exec(c, "UPDATE ch_embedding_spaces SET vector_form=? WHERE id=?", StoredVector.Piece.form, db.profiles.preferred.embedding.id)
        archive(c, pg, source, old, FirstRevision)
        archive(c, pg, source, head, HeadRevision)
        generation(c, db, source, id, 1, lineage = false)
        Sql.exec(c, "INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,?,?,?::jsonb,?)",
          id, passId, 0, info.summary, Wire.encode(PassageInfo.codecJson, info).noSpaces, info.spanCount)
        Sql.exec(c, "INSERT INTO ch_problem_spans VALUES(?,?,?,?,?,?,?)", id, passId, 0L, found.id, 1, 0, end)
        Sql.exec(c, "INSERT INTO ch_chunks(id,generation,value,embedding,ordinal) VALUES(?,?,?::jsonb,?::vector,?)",
          chunk.id, id, Wire.encode(Chunk.codecJson, chunk).noSpaces, stored.mkString("[", ",", "]"), 0)
        Sql.exec(c, "INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?)", id, chunk.id, 0, 0)
        List(PassageTag, PieceTag).foreach(tag => Sql.exec(c, "INSERT INTO ch_generation_tags VALUES(?,?)", id, tag))
        PassageStorage.writeSearchRows(c, id, 0, 1)
      }
      val pinned = ContentView(FirstRevision, Some(id))
      val expectedCurrent = pg.pageChunks(Owner, source, 0, 2, None, ReadBudget.unrestricted)
      val expectedPinned = pg.pageChunks(Owner, source, 0, 2, Some(pinned), ReadBudget.unrestricted)
      assertEquals((expectedCurrent, expectedPinned), (expectedPinned, expectedPinned))
      assertEquals(expectedPinned.chunks, List(chunk))
      val frozenFacts = (slice: Pair.Slice) => {
        val g = slice.rows(Logical.Generation).collect { case g: Record.Generation => g }.head
        val s = slice.rows(Logical.Source).collect { case s: Record.Source => s }.head
        assertEquals((s.published, g.id, g.revision, g.run, g.lineage), (Some(id), GenerationId(source, id), FirstRevision, None, None))
        assertEquals(s.revision, HeadRevision)
        assertEquals(slice.rows(Logical.Piece).collect { case p: Record.Piece => p.id -> p.vector },
          Vector(PieceId(id, 0, chunk.id) -> VectorBits.Present(stored.size, stored.map(java.lang.Float.floatToRawIntBits))))
        assertEquals(slice.rows(Logical.PieceLink), Vector(Record.PieceLink(id, chunk.id, 0, 0)))
        assertEquals(slice.rows(Logical.PublicationTag).toSet, Set[Record](Record.PublicationTag(id, PassageTag), Record.PublicationTag(id, PieceTag)))
        assertEquals(slice.rows(Logical.LineageTag), Vector.empty)
      }
      val serve = (product: ClickHouseStorage) => {
        product.reading { v =>
          val s = SrcRow.value(v.get(SrcRow.kind.name, SrcRow.kind.key(source)).get)
          val g = GenRow.value(v.get(GenRow.kind.name, GenRow.key(source, id)).get)
          val scope = PubRow.value(v.get(PubRow.kind.name, PubRow.key(Owner, source)).get)
          val tags = PubTagRow.value(v.get(PubTagRow.kind.name, PubTagRow.key(Owner, source)).get)
          assertEquals(s.published, Some(PublishedGeneration.Flat(id, FirstRevision)))
          assertEquals((s.head, g.pointer, g.version, g.publishingRun), (HeadRevision, s.published.get, None, None))
          assertEquals((scope.generation, scope.revision, scope.project, scope.branch, scope.start),
            (id, FirstRevision, old.metadata.project, old.metadata.gitBranch, old.metadata.startedAt.flatMap(SearchPolicy.microsecond)))
          assertEquals(scope.runs.map(r => (r.lo, r.hi, r.vectors.nonEmpty)), Vector((0L, 1L, true)))
          assertEquals((tags.generated.toSet, tags.metadata), (Set(PassageTag, PieceTag), Vector(RevisionTag)))
        }
        assertEquals(product.pageChunks(Owner, source, 0, 2, None, ReadBudget.unrestricted), expectedCurrent)
        assertEquals(product.pageChunks(Owner, source, 0, 2, Some(pinned), ReadBudget.unrestricted), expectedPinned)
        assertEquals(product.passages(Owner, source, 0, 2, Some(pinned)).passages, List(info))
        assertEquals(product.passageSpans(Owner, source, passId, 0, 2, Some(pinned)).spans, List(PassageSourceSpan(found.id, 1, 0, end)))
        def tags(project: Option[String]) = product.tags(Owner,
          TagSearchQuery("", SearchFilter(project, None, None, None, Nil), None, 10, SessionScope.none), ReadBudget.unrestricted).map(_.value).toSet
        assertEquals(tags(None), Set(PassageTag, PieceTag, RevisionTag))
        assertEquals(tags(old.metadata.project), tags(None))
        assertEquals(tags(head.metadata.project), Set.empty[String])
      }
      (frozenFacts, (_, _) => IO.unit, serve)
    }
  }

  test("an exceptional generation-owned flat tag refuses before a target reservation") {
    println(s"joined exceptional tag setup load=$load")
    Pair.postgres { config => Pair.started(config) { db =>
      val source = UUID.randomUUID(); val id = UUID.randomUUID()
      val request = PublicationFixtures.request(List(Context))
      val tail = "only in the old tail"
      val tag = Record.PublicationTag(id, tail)
      db.transaction { c =>
        archive(c, new PostgresArchive(db, config), source, request, FirstRevision)
        generation(c, db, source, id, 0, lineage = false)
        // The historical flattening can retain membership no longer present in its own payload.
        Sql.exec(c, "INSERT INTO ch_generation_tags VALUES(?,?)", id, tail)
      }
      val input = Pair.inputs(config, db)
      val b = input.binding
      val fence = new PostgresTransferFence(db, b)
      ClickHouseFixture { f =>
        val open = ClickHouseTransferSliceOpen.resource(Engines.config(f.db, Engines.Units), input.declaration, b.placement,
          b.accountKeyIdentity, b.adoption, b.policy, Pair.Wide)
        prepared(config, db, open, fence).use { read =>
          read.prepareForSeal(Pair.Wide, Pair.Wide) *> view(read).exporting(Pair.Wide) { v => for {
            rows <- collect(v, Logical.PublicationTag, Pair.Wide)
            _ <- IO(assertEquals(rows, Vector(tag)))
            manifest <- ExportView.scan(v, Pair.Wide)
            _ <- open.use { t => for {
              before <- Pair.pristine(t)
              attempt <- t.preflight(Reservation(read.frozen, manifest.root), manifest, v).attempt
              _ <- IO(attempt match {
                case Left(e: TransferFailure) => assertEquals(e, TransferFailure(Refusal.ManifestMismatch,
                  Some(Logical.PublicationTag), Some(rangeOf(key(tag)))))
                case Left(e) => throw e
                case Right(_) => fail("the unsupported flat membership was admitted")
              })
              after <- Pair.pristine(t)
              _ <- IO(assertEquals(after, before))
            } yield () }
          } yield () }
        }.unsafeRunSync()
      }
    }}
    println(s"joined exceptional tag refused load=$load")
  }

  test("the default entrance reopens a checked blocked lineage cut as its exact canonical windows") {
    paired("cut") { (config, db) =>
      val source = UUID.randomUUID(); val id = UUID.randomUUID()
      val request = PublicationFixtures.request(List(Context))
      val cut = ProblemRows.Cut(0, config.indexing.metadataHorizonWindows, ProblemPassages.State.start(source, id), 0L,
        new ProblemRows.Validation(source).snapshot, Vector(0L))
      val base = ProblemRows.Cut.json(cut).mapObject(_.add("opaque", Json.fromString("")))
      val padded = base.mapObject(_.add("opaque", Json.fromString("z" * (BlockBytes + 1 - canonicalJson(base).size))))
      val body = canonicalJson(padded)
      db.transaction { c =>
        archive(c, new PostgresArchive(db, config), source, request, FirstRevision)
        generation(c, db, source, id, 0, lineage = true)
        Sql.exec(c, "INSERT INTO ch_generation_lineage(generation,last_window,cut,pieces) VALUES(?,?,?::jsonb,?)", id, cut.window, padded.noSpaces, 0L)
        GenerationRows.Kind.values.foreach { lane =>
          Sql.exec(c, """INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi,staged_by)
            VALUES(?,?,?,?,?,?,?,?,?)""", id, id, lane.sql, 0, 0, 0L, GenerationRows.openMajor, GenerationRows.openEnd, id)
        }
      }
      val keyOf = Key(Logical.Generation, Vector(Part.Id(source), Part.Id(id)))
      val windows: Vector[Record] = Vector(Record.ValueBlock(keyOf, ValueField.Cut, 0L, body.take(BlockBytes)),
        Record.ValueBlock(keyOf, ValueField.Cut, BlockBytes.toLong, body.drop(BlockBytes)))
      val frozenFacts = (slice: Pair.Slice) => {
        val g = slice.rows(Logical.Generation).collect { case g: Record.Generation => g }.head
        assertEquals((g.run, g.lineage.flatMap(_.cut)),
          (None, Some(Value.Blocked(ValueForm.SemanticJson, ValueRef(body.size.toLong, Digest.hash(body))))))
        assertEquals(slice.rows(Logical.ValueBlock), windows)
      }
      val readProducts = (t: StoreImport, _: Pair.Slice) => t.exporting(Pair.Single) { v =>
        collect(v, Logical.ValueBlock, Pair.Single).map(rows => assertEquals(rows, windows))
      }
      val serve = (product: ClickHouseStorage) => {
        val (g, tags) = product.reading(v => (GenRow.value(v.get(GenRow.kind.name, GenRow.key(source, id)).get),
          PubTagRow.value(v.get(PubTagRow.kind.name, PubTagRow.key(Owner, source)).get)))
        assertEquals(g.cut.map(canonicalJson), Some(body))
        assertEquals(tags.generated, Vector.empty[String])
        assertEquals(tags.metadata, request.metadata.tags.toVector)
      }
      (frozenFacts, readProducts, serve)
    }
  }
}
