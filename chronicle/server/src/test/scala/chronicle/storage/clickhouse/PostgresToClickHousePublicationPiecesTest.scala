package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ModelFixtures, PostgresArchive, PostgresTransferFence, PostgresTransferPreparation, PublicationFixtures, ReadBudget, SessionScope}
import chronicle.api.{SearchFilter, SearchMode, SearchQuery}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.{Engines, Fault, FaultProxy}

final class PostgresToClickHousePublicationPiecesTest extends munit.FunSuite {
  // Completed measurements of the suite's largest case (six authored pieces through a lost INSERT reply and a
  // reopen), seconds: 206.00 at a host load of about 40 to 60, 217.10, and 280.79 at a load of 69 to 98, within a
  // tenth of the leg's 5 minutes. About three times the largest completed time: 15 minutes (owner decision Q604;
  // set by the coordinator, not by the unit). The second case completed in 149.43.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(15, java.util.concurrent.TimeUnit.MINUTES)
  private val registry = Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget)
  private val transferred = Authority.toSet ++ registry ++ ClickHouseTransferPublicationPiecesParents.archiveKinds ++ ClickHouseTransferPublicationPiecesParents.kinds ++
    ClickHouseTransferPublicationPayloadRows.kinds ++ ClickHouseTransferPublicationPiecesRows.kinds
  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-pieces-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def captured(read: PostgresTransferPreparation): IO[Slice] = {
    def view(bounds: Bounds): ExportView = new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      def page(k: Logical, after: Option[Cursor]): IO[Page] =
        if (transferred(k)) read.page(k, after, bounds) else IO.pure(Page(Vector.empty, None))
    }
    val source = new StoreExport {
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(view(bounds))
    }
    def drain(k: Logical, a: Option[Cursor], seen: Int): IO[Vector[Record]] = {
      require(seen < 128)
      val page = if (k == Logical.Job) read.page(k, a, Wide) else view(Wide).page(k, a)
      page.flatMap { p =>
        p.check(k, a, view(Wide).witness.snapshot, Wide)
        p.next.fold(IO.pure(p.records))(c => drain(k, Some(c), seen + 1).map(p.records ++ _))
      }
    }
    for {
      rows <- (transferred + Logical.Job).toVector.sortBy(_.id).traverse(k => drain(k, None, 0).map(k -> _)).map(_.toMap)
      m <- source.exporting(Wide)(ExportView.scan(_, Wide))
    } yield Slice(source, m, Reservation(read.frozen, m.root), rows)
  }
  private def substitute(slice: Slice, kind: Logical, records: Vector[Record]): Slice = {
    val changed = records.sortBy(key)(using keyOrder)
    val accumulator = new KindAccumulator(kind)
    changed.foreach(accumulator.add)
    val manifest = seal(slice.manifest.header, slice.manifest.kinds.updated(kind.ordinal, accumulator.finish()))
    val source = new StoreExport {
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = slice.source.exporting(bounds)(other => work(new ExportView {
        export other.{witness, requireUnchanged, validateClosure, fileWindow}
        def page(k: Logical, a: Option[Cursor]): IO[Page] = if (kind != k) other.page(k, a) else IO {
          val last = a.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
          val tail = changed.filter(r => last.forall(keyOrder.lt(_, key(r))))
          val page = tail.take(bounds.records)
          Page(page, Option.when(page.size < tail.size)(Cursor(k, witness.snapshot, CursorPosition.Keyset(key(page.last)))))
        }
      }))
    }
    Slice(source, manifest, slice.reservation.copy(root = manifest.root), slice.rows.updated(kind, changed))
  }
  private def disk(f: ClickHouseFixture): Long = f.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  test("a product root and carried child preserve both posting evidence and raw vector bits across a lost INSERT reply and reopen") {
    roundTrip(continuedPassage = false)
  }

  test("an appended piece resolves its open passage's carried span before promotion and at readback") {
    roundTrip(continuedPassage = true)
  }

  private def roundTrip(continuedPassage: Boolean): Unit = {
    postgres { config => started(config) { db =>
      import PublicationFixtures.*
      val pg = new PostgresArchive(db, config)
      val worker = ModelFixtures.worker(pg, new Scripted, new Vectors, config, logstage.IzLogger())
      // JSON expansion, not 64 separate messages, fills the first window. Three pieces (two with
      // equal text) are carried; one old tail piece is superseded and the child authors two.
      val padding = "\u0001" * (11 * chronicle.ProblemPassages.maximumFragmentBytes)
      def messageId(standalone: String, continuation: String): String = if (continuedPassage) continuation else standalone
      val messages = List(message("n0-first", 0, "single finding"), message("n1-second", 1, "single finding"),
        message(messageId("n2-third", "k2-second"), 2, "third finding"), message("c3-padding", 3, padding), message(messageId("n4-tail", "k4-second"), 4, "a finding in the final window"))
      val base = request(messages)
      val receipt = pg.ingest("a", base)
      assert(worker.once.unsafeRunSync())
      val id = receipt.sessionId
      val root = pg.session("a", id).view
      pg.ingest("a", request(messages :+ message(messageId("n5-next", "k5-second"), 5, "an appended finding"), Some(base.source), root.revision))
      assert(worker.once.unsafeRunSync())
      val child = pg.session("a", id).view
      val beforeRoot = pg.pageChunks("a", id, 0, 100, Some(root))
      val beforeChild = pg.pageChunks("a", id, 0, 100, Some(child))
      assert(beforeRoot.chunks.map(_.id).toSet.intersect(beforeChild.chunks.map(_.id).toSet).nonEmpty)
      val in = inputs(config, db)
      val later = config.copy(embedding = config.embedding.copy(revision = "later space of the same width"))
      val declaration = chronicle.ArchiveDeclaration.of(later, chronicle.IndexProfileCatalog.current(later))
      val binding = in.binding.copy(deployment = ClickHouseTransfer.deploymentWitness(declaration))
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val default = ClickHouseTransfer.resource(cfg, declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, Wide)
        val fence = new PostgresTransferFence(db, binding)
        def pin(target: StoreImport, slice: Slice) = target.exporting(Wide)(ReadbackWitness.scan(slice.manifest, _, Wide))
        def refused(target: StoreImport, slice: Slice, code: Refusal, keyOf: Key): IO[Unit] =
          pristine(target).flatMap { before => slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)).attempt.flatMap { out =>
            IO(out match {
              case Left(e: TransferFailure) => assertEquals((e.code, e.kind, e.range), (code, Some(keyOf.kind), Some(rangeOf(keyOf))))
              case Left(e) => throw e
              case Right(_) => fail("the invalid frozen slice was admitted")
            }) *> pristine(target).map(after => assertEquals(after, before))
          }}
        (for {
          temp <- folder
          empty <- Resource.eval(default.use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, temp, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read).use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          got <- captured(read)
          jobs = got.rows(Logical.Job).collect { case j: Record.Job => j.revision -> j }.toMap
          slice = got.copy(rows = got.rows - Logical.Job)
          parents = (ClickHouseTransferPublicationPiecesParents.kinds ++ ClickHouseTransferPublicationPiecesParents.archiveKinds).toVector.flatMap(slice.rows)
          enter = (of: ponygirls.clickhouse.EngineConfig) =>
            ClickHouseTransferPublicationPiecesParents.entrance(f, of, declaration, binding, Wide, parents, jobs)
          pieces = slice.rows(Logical.Piece).collect { case p: Record.Piece => p }
          links = slice.rows(Logical.PieceLink).collect { case l: Record.PieceLink => l }
          equal = links.filter(l => l.origin == root.generationId.get && l.position < 2).sortBy(_.position)
          _ <- IO {
            assertEquals(pieces.size, ClickHouseTransferPublicationPiecesProof.MaxPieces)
            assertEquals(equal.size, 2)
            assert(pieces.exists(p => p.id.origin == root.generationId.get && p.vector == VectorBits.Absent))
            assert(pieces.exists(p => p.id.origin == root.generationId.get && p.vector != VectorBits.Absent))
            if (continuedPassage) {
              import scala.math.Ordering.Implicits.*
              val author = child.generationId.get
              val pass = slice.rows(Logical.Passage).collectFirst { case p: Record.Passage if p.origin == author && p.position == 1 => p }.get
              val own = slice.rows(Logical.Span).collect { case s: Record.Span if s.origin == author && s.passage == pass.id => s.position }.sorted
              assert(own.nonEmpty && own.head > 0L)
              val lineage = slice.rows(Logical.Generation).collectFirst { case g: Record.Generation if g.id.id == author => g.lineage.get }.get
              val first = Position(pass.position, 0L)
              val carried = slice.rows(Logical.Interval).collect {
                case i: Record.Interval if i.lineage == lineage.id && i.segment == SegmentKind.Span &&
                  i.since.exists(_ <= lineage.version) && i.until.forall(_ > lineage.version) && i.lo <= first && first < i.hi => i.origin
              }
              assertEquals(carried, Vector(root.generationId.get))
            }
          }
          swapped = substitute(slice, Logical.PieceLink, links.map { l =>
            if (l == equal.head) l.copy(passageOrdinal = equal.last.passageOrdinal)
            else if (l == equal.last) l.copy(passageOrdinal = equal.head.passageOrdinal)
            else l
          })
          _ <- enter(cfg).use(refused(_, swapped, Refusal.MissingLink, key(equal.head)))
          orphan = Record.PieceLink(equal.head.origin, UUID.randomUUID(), equal.head.position, equal.head.passageOrdinal)
          extra = substitute(slice, Logical.PieceLink, links :+ orphan)
          _ <- enter(cfg).use(refused(_, extra, Refusal.MissingLink, key(orphan)))
          coupled = pieces.find(_.legacySearch.nonEmpty).get
          uncoupled = substitute(slice, Logical.Piece, pieces.map(p => if (p == coupled) p.copy(legacySearch = None) else p))
          _ <- enter(cfg).use(refused(_, uncoupled, Refusal.InvalidPosting, key(coupled)))
          start <- IO.monotonic
          staged <- enter(cfg).use(copy(_, slice, Wide))
          afterCopy <- IO.monotonic
          stagedBytes <- IO(disk(f))
          interrupted <- Resource.fromAutoCloseable(IO(new FaultProxy(f.db.server.uri))).use { proxy =>
            val routed = cfg.copy(endpoint = cfg.endpoint.copy(uri = proxy.uri))
            enter(routed).use(target => IO.blocking {
              val table = ChronicleTables.vectors(config.embedding.dimensions).name
              proxy.arm(call => call.parameter("query").exists(_.startsWith(s"INSERT INTO $table ")), Fault.DropAnswer(() => ()))
              var at = staged
              var lost = false
              while (!lost && at.phase != Phase.Ready) target.fill(slice.reservation, at, Wide).attempt.unsafeRunSync() match {
                case Right(step) => at = step.next
                case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => lost = true
                case Left(e) => throw e
              }
              assert(lost)
              at
            })
          }
          failedBytes <- IO(disk(f))
          _ <- enter(cfg).use(t => t.committed(slice.reservation, interrupted.sequence).flatMap { receipt =>
            IO(assertEquals(receipt, None)) *> fill(t, slice.reservation, Wide, interrupted)
          })
          fillTime <- IO.monotonic
          filledBytes <- IO(disk(f))
          first <- enter(cfg).use(_.exporting(Single)(_.page(Logical.Piece, None)))
          second <- enter(cfg).use(_.exporting(Single)(_.page(Logical.Piece, first.next)))
          _ <- IO(assertEquals((first.records ++ second.records).map(encode), slice.rows(Logical.Piece).take(2).map(encode)))
          _ <- enter(cfg).use { target =>
            val p = pieces.find(_.legacySearch.exists(_.postings.terms > 1)).get
            val origin = p.id.origin.toString
            val ordinal = p.id.ordinal
            val named = f.db.rows(s"SELECT s1,s2 FROM control WHERE kind='${ChronicleKinds.Batch.name}' AND a2[1]='$origin' " +
              s"AND a1[2]='$ordinal' AND s2!='' ORDER BY seq DESC LIMIT 1").head
            val pieceStage = named.text("s1")
            val vectorStage = named.text("s2")
            require(Vector(pieceStage, vectorStage).forall(ClickHouseTransferSources.stageName))
            val pieceTable = ChronicleTables.Pieces.name
            val vectorTable = ChronicleTables.vectors(config.embedding.dimensions).name
            val original = f.db.rows(s"SELECT hex(words) AS words FROM $pieceTable WHERE stage='$pieceStage'").head.text("words")
            require(original.forall(c => c >= '0' && c <= '9' || c >= 'A' && c <= 'F'))
            def set(table: String, stage: String, assignment: String): IO[Unit] = IO.blocking {
              f.db.command(s"ALTER TABLE $table UPDATE $assignment WHERE stage='$stage' SETTINGS mutations_sync=2")
            }
            def contradicted: IO[Unit] = pin(target, slice).attempt.map {
              case Left(e: TransferFailure) => assertEquals((e.code, e.kind), (Refusal.ManifestMismatch, Some(Logical.Piece)))
              case Left(e) => throw e
              case Right(_) => fail("the modified product verified")
            }
            val words = new String(java.util.HexFormat.of().parseHex(original), java.nio.charset.StandardCharsets.UTF_8).split(' ').toVector
            val single = words.find(w => words.count(_ == w) == 1).get
            val withSameCounts = words.map(w => if (w == single) "substituted" else w).mkString(" ")
            val replacement = java.util.HexFormat.of().formatHex(withSameCounts.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            val word = s"words=unhex('$replacement')"
            val bit = "embedding=arrayMap((e,i) -> if(i=1,reinterpretAsFloat32(bitXor(reinterpretAsUInt32(e),toUInt32(1))),e),embedding,arrayEnumerate(embedding))"
            set(pieceTable, pieceStage, word) *> contradicted *> set(pieceTable, pieceStage, s"words=unhex('$original')") *>
              set(vectorTable, vectorStage, bit) *> contradicted *> set(vectorTable, vectorStage, bit)
          }
          readback <- enter(cfg).use(pin(_, slice))
          verified <- enter(cfg).use(target => target.verifyAt(slice.reservation, readback))
          _ <- enter(cfg).use { target => for {
            state <- target.standing(Some(slice.reservation.id))
            _ <- IO(assertEquals(state, TargetStanding.Verified(verified)))
            _ <- target.complete(verified, Retirement(slice.reservation, verified, UUID.randomUUID()), None)
          } yield () }
          _ <- IO {
            val copied = slice.rows.valuesIterator.map(_.size).sum
            val stageSeconds = (afterCopy - start).toMillis / 1000.0
            val fillSeconds = (fillTime - afterCopy).toMillis / 1000.0
            println(f"publication pieces pair: ${pieces.size}%d pieces, ${links.size}%d links, $copied%d data rows; copy ${copied / stageSeconds}%.2f rows/s, validate/promote ${copied / fillSeconds}%.2f rows/s; sampled active scratch+products ${stagedBytes.max(failedBytes).max(filledBytes)}%d bytes")
          }
        } yield () }.unsafeRunSync()
        val reopened = f.storage(f.engine(), later)
        assertEquals(reopened.pageChunks("a", id, 0, 100, Some(root)), beforeRoot)
        assertEquals(reopened.pageChunks("a", id, 0, 100, Some(child)), beforeChild)
        val search = SearchQuery("appended finding", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 3, 0)
        val visible = reopened.search("a", search, SessionScope(List(id), Nil), None, ReadBudget.unrestricted)
        assertEquals(visible.hits.map(_.session.id), List(id))
      }
    }}
  }
}
