package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{DomainError, GenerationRows, ModelFixtures, PostgresArchive, PostgresTransferFence, PostgresTransferPreparation, PublicationFixtures, PublicationPieces, ReadBudget, SessionProjection, SessionScope, Sql, Wire}
import chronicle.api.{Chunk, ContentView, SearchFilter, SearchMode, SearchQuery}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.{EngineConfig, Engines, Fault, FaultProxy}

final class PostgresToClickHousePublicationPiecesTest extends munit.FunSuite {
  // Completed measurements of the suite's largest case (six authored pieces through a lost INSERT reply and a
  // reopen), seconds: 206.00 at a host load of about 40 to 60, 217.10, and 280.79 at a load of 69 to 98, within a
  // tenth of the leg's 5 minutes. About three times the largest completed time: 15 minutes (owner decision Q604;
  // set by the coordinator, not by the unit). The second case completed in 149.43.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(15, java.util.concurrent.TimeUnit.MINUTES)
  private val transferred = Logical.values.iterator.filterNot(k => k.family == Family.Search && k != Logical.ValueBlock).toSet
  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-pieces-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def captured(read: PostgresTransferPreparation): IO[Slice] = {
    def view(bounds: Bounds): ExportView = new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      // Shared-index import is a separate leg; no archive, work or publication stream is masked.
      def page(k: Logical, after: Option[Cursor]): IO[Page] =
        if (transferred(k)) read.page(k, after, bounds) else IO.pure(Page(Vector.empty, None))
    }
    val source = new StoreExport {
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(view(bounds))
    }
    def drain(k: Logical, a: Option[Cursor], seen: Int): IO[Vector[Record]] = {
      require(seen < 128)
      view(Wide).page(k, a).flatMap { p =>
        p.check(k, a, view(Wide).witness.snapshot, Wide)
        p.next.fold(IO.pure(p.records))(c => drain(k, Some(c), seen + 1).map(p.records ++ _))
      }
    }
    for {
      rows <- transferred.toVector.sortBy(_.id).traverse(k => drain(k, None, 0).map(k -> _)).map(_.toMap)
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
  private def charges(f: ClickHouseFixture): IO[String] = f.engine().read { view =>
    import ClickHouseTransferRows.{given, *}
    val priced = unpack[Map[String, Peak]](lookup(view, State, Capacity).body)
    val step = priced.maxBy(_._2.bytes)
    val read = priced.maxBy(_._2.readBytes)
    s"frozen charges: ${step._1} ${step._2.bytes} bytes/step, ${read._1} ${read._2.readBytes} bytes/restored read"
  }

  test("a product root and carried child preserve both posting evidence and raw vector bits across a lost INSERT reply and reopen") {
    roundTrip(continuedPassage = false)
  }

  test("an appended piece resolves its open passage's carried span before promotion and at readback") {
    roundTrip(continuedPassage = true)
  }

  private def projection(storage: ClickHouseStorage, session: UUID, root: ContentView, child: ContentView, source: Slice): Unit = {
    import PublicationPieces.{Identity, Piece, RangeKind, Selection, Target, VectorBits as NativeBits}
    import SessionProjection.{LineagePin, PieceLocation, PiecePin}
    import scala.math.Ordering.Implicits.*

    def one[A](rows: Vector[A], at: String): A = {
      assertEquals(rows.size, 1, at)
      rows.head
    }
    val head = one(source.rows(Logical.Source).collect { case s: Record.Source if s.session == session => s }, "source")
    assertEquals(head.published, child.generationId)
    def generation(id: UUID): Record.Generation = one(source.rows(Logical.Generation).collect {
      case g: Record.Generation if g.id == GenerationId(session, id) => g
    }, s"generation $id")
    def identity(g: Record.Generation): Identity = Identity(g.id.id, g.revision, g.lineage.map(l => LineagePin(l.id, l.version)))
    val current = generation(child.generationId.get)
    val lineage = current.lineage.get
    assertEquals(lineage.parent, root.generationId)
    def origin(at: Position, l: Lineage, lane: SegmentKind): UUID = one(source.rows(Logical.Interval).collect {
      case i: Record.Interval if i.lineage == l.id && i.segment == lane && i.since.exists(_ <= l.version) &&
        i.until.forall(_ > l.version) && i.lo <= at && at < i.hi => i.origin
    }, s"$lane at $at in version ${l.version}")

    // pin() has already matched the sealed Piece and PieceLink streams, including their inverse, before Complete.
    // Resolve slots from that same source seal, not from either ClickHouse projection or a target-side ordering.
    val expected = Vector.tabulate(Math.toIntExact(lineage.pieces)) { slot =>
      val author = origin(Position(0, slot.toLong), lineage, SegmentKind.Piece)
      val p = one(source.rows(Logical.Piece).collect { case p: Record.Piece if p.id.origin == author && p.id.ordinal == slot => p }, s"piece $author/$slot")
      val link = one(source.rows(Logical.PieceLink).collect { case l: Record.PieceLink if l.origin == author && l.id == p.id.id => l }, s"link ${p.id}")
      assertEquals(link.position, p.id.ordinal)
      val chunk = p.payload match {
        case Value.SemanticJson(json) => Wire.decode(Chunk.codecJson, json)
        case _ => fail(s"fixture piece ${p.id} must have an inline payload")
      }
      assertEquals((chunk.id, chunk.sessionId), (p.id.id, session))
      val passage = one(source.rows(Logical.Passage).collect {
        case p: Record.Passage if p.origin == author && p.position == link.passageOrdinal => p
      }, s"passage for ${p.id}")
      val excerpt = one(chunk.spans.toVector, s"source span of ${p.id}")
      val authored = generation(author)
      val span = one(source.rows(Logical.Span).collect {
        case s: Record.Span if s.passage == passage.id && s.bytes.messageId == excerpt.messageId &&
          s.bytes.start <= excerpt.start && excerpt.end <= s.bytes.end &&
          origin(Position(passage.position, s.position), authored.lineage.get, SegmentKind.Span) == s.origin => s
      }, s"passage span for ${p.id}")
      val revision = one(source.rows(Logical.Revision).collect {
        case r: Record.Revision if r.id == RevisionId(session, authored.revision) => r
      }, s"authoring revision of ${p.id}")
      val message = one(source.rows(Logical.Message).collect {
        case m: Record.Message if m.origin == revision.origin && m.position < revision.messages && m.id == excerpt.messageId => m
      }, s"authoring message of ${p.id}")
      assertEquals(span.bytes.position, message.position)
      val bits = p.vector match {
        case VectorBits.Present(width, words) => assertEquals(words.size, width); NativeBits.Piece(words)
        case VectorBits.Absent => NativeBits.Absent
      }
      val pin = PiecePin(PieceLocation(author, p.id.ordinal), p.legacySearch.flatMap(_.rank))
      Piece(slot, p.id.id, SessionProjection.Piece(pin, chunk), bits) -> (link.passageOrdinal, message.position)
    }
    val pieces = expected.map(_._1)
    val fresh = pieces.filter(_.value.pin.location.origin == current.id.id)
    assert(fresh.nonEmpty && fresh.size < pieces.size)
    assert(expected.exists((piece, link) => link._2 != piece.slot), "the link fixture must distinguish message position from piece position")

    storage.reading { view => ClickHousePublicationPieces.read(view, storage) { reader =>
      val plan = reader.plan(Target.Published(session, current.id.id))
      assertEquals((plan.publication, plan.parent, plan.count), (identity(current), lineage.parent.map(id => identity(generation(id))), pieces.size))
      assertEquals(plan.ranges.flatMap(r => (r.first until r.end).map(i => i -> (r.kind == RangeKind.Fresh))),
        pieces.map(p => p.slot -> (p.value.pin.location.origin == current.id.id)))
      def pages(size: Int, selection: Selection): Vector[Piece] =
        pieces.indices.by(size).toVector.flatMap(i => reader.pieces(plan, i, size, selection))
      assertEquals(pages(2, Selection.Whole), pieces)
      assertEquals(pages(3, Selection.Whole), pieces)
      assertEquals(pages(2, Selection.Fresh), fresh)
      val expectedZero = pieces.count(_.vector match {
        case NativeBits.Piece(words) => words.forall(word => (word & Int.MaxValue) == 0)
        case _ => false
      })
      val facts = reader.facts(plan)
      assertEquals((facts.absent, facts.zero), (pieces.count(_.vector == NativeBits.Absent), expectedZero))
      assertEquals(intercept[DomainError](reader.plan(Target.Published(session, root.generationId.get))).code, "stale-publication")

      // PublicationPieces does not expose the link column. Inspect its native encoding at the same head: it stores
      // passage ordinal and message position, not the PieceLink's transfer position (the authored piece ordinal).
      val held = Generations.Held(head.owner, session, lineage.id, GenerationRows.Kind.Piece, Some(lineage.version), None)
      val links = held.query("r.ordinal AS slot, h.origin AS origin, JSONExtractString(r.value,'id') AS id, r.link AS relation",
        (0, 0L), (0, lineage.pieces), lineage.pieces + 1L, "slot")
      val guarded = links.copy(text = links.text + " SETTINGS max_threads=1, read_overflow_mode='throw', " +
        s"max_rows_to_read=${ClickHousePublicationPiecesRows.ScanRows}, max_bytes_to_read=${32L * BlockBytes}, max_memory_usage=${64L * BlockBytes}")
      val native = view.select(guarded)(r => (r.whole("slot"), r.text("origin"), r.text("id"), r.text("relation")))
      assertEquals(native, expected.map { case (p, (passage, message)) =>
        (p.slot.toLong, p.value.pin.location.origin.toString, p.id.toString, s"$passage $message")
      })
    }}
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
      db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since)"))
      val in = inputs(config, db)
      val later = config.copy(embedding = config.embedding.copy(revision = "later space of the same width"))
      val declaration = chronicle.ArchiveDeclaration.of(later, chronicle.IndexProfileCatalog.current(later))
      val binding = in.binding.copy(deployment = ClickHouseTransfer.deploymentWitness(declaration))
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def enter(of: EngineConfig) = ClickHouseTransfer.resource(of, declaration, binding.placement, binding.accountKeyIdentity,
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
        val sealedSource = (for {
          temp <- folder
          empty <- Resource.eval(enter(cfg).use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, temp, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read).use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          slice <- captured(read)
          jobs = slice.rows(Logical.Job).collect { case j: Record.Job => j.revision -> j }.toMap
          pieces = slice.rows(Logical.Piece).collect { case p: Record.Piece => p }
          links = slice.rows(Logical.PieceLink).collect { case l: Record.PieceLink => l }
          equal = links.filter(l => l.origin == root.generationId.get && l.position < 2).sortBy(_.position)
          _ <- IO {
            val published = slice.rows(Logical.Generation).collect { case g: Record.Generation if !g.retired => g }
            assertEquals(published.map(_.id.id).toSet, Set(root.generationId.get, child.generationId.get))
            published.foreach { g =>
              val job = jobs(RevisionId(g.id.session, g.revision))
              assertEquals((job.state, Some(job.run)), (JobState.Complete, g.run))
            }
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
          charge <- charges(f)
          fault <- Resource.fromAutoCloseable(IO(new FaultProxy(f.db.server.uri))).use { proxy =>
            val routed = cfg.copy(endpoint = cfg.endpoint.copy(uri = proxy.uri))
            enter(routed).use(target => IO.blocking {
              val table = ChronicleTables.vectors(config.embedding.dimensions).name
              def vectorInsert(call: ponygirls.clickhouse.WireCall): Boolean =
                call.parameter("query").exists(_.startsWith(s"INSERT INTO $table "))
              proxy.arm(vectorInsert, Fault.DropAnswer(() => ()))
              var at = staged
              var lost = false
              while (!lost && at.phase != Phase.Ready) target.fill(slice.reservation, at, Wide).attempt.unsafeRunSync() match {
                case Right(step) => at = step.next
                case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => lost = true
                case Left(e) => throw e
              }
              assert(lost)
              val call = proxy.calls.find(vectorInsert).get
              val stage = io.circe.parser.parse(call.text.linesIterator.next()).toOption.get.hcursor.get[String]("stage").toOption.get
              assert(ClickHouseTransferSources.stageName(stage))
              at -> stage
            })
          }
          (interrupted, unnamed) = fault
          failedBytes <- IO(disk(f))
          _ <- enter(cfg).use { target => for {
            absent <- target.committed(slice.reservation, interrupted.sequence)
            _ <- IO(assertEquals(absent, None))
            recovered <- target.fill(slice.reservation, interrupted, Wide)
            saved <- target.committed(slice.reservation, interrupted.sequence)
            _ <- IO {
              assertEquals(saved, Some(recovered))
              assertEquals(recovered.expected, interrupted)
              val evidence = recovered.evidence.asInstanceOf[CommitEvidence.ClickHouse]
              assertEquals(evidence.stages.size, 2)
              assert(!evidence.stages.exists(_.stage == utf8(unnamed)))
              val count = f.db.rows(s"SELECT count() AS n FROM ${ChronicleTables.vectors(config.embedding.dimensions).name} " +
                s"WHERE namespace='a' AND source='$id' AND stage='$unnamed'").head.whole("n")
              assertEquals(count, 1L) // the lost stage really was delivered; only the new one can be named
              println(s"pieces recovery: sequence ${interrupted.sequence.value}, charged ${evidence.cost.chargedBytes} bytes")
            }
            _ <- fill(target, slice.reservation, Wide, recovered.next)
          } yield () }
          fillTime <- IO.monotonic
          filledBytes <- IO(disk(f))
          first <- enter(cfg).use(_.exporting(Single)(_.page(Logical.Piece, None)))
          second <- enter(cfg).use(_.exporting(Single)(_.page(Logical.Piece, first.next)))
          _ <- IO(assertEquals((first.records ++ second.records).map(encode), slice.rows(Logical.Piece).take(2).map(encode)))
          _ <- enter(cfg).use { target =>
            val p = pieces.find(_.legacySearch.exists(_.postings.terms > 1)).get
            val g = slice.rows(Logical.Generation).collectFirst { case g: Record.Generation if g.id.id == p.id.origin => g }.get
            val batch = BatchRow.kind.key(g.lineage.get.id, GenerationRows.Kind.Piece.sql, p.id.origin, p.id.ordinal)
            val named = f.engine().read(v => BatchRow.value(v.get(BatchRow.kind.name, batch).get)).unsafeRunSync()
            val pieceStage = named.stage
            val vectorStage = named.second
            require(Vector(pieceStage, vectorStage).forall(ClickHouseTransferSources.stageName))
            val pieceTable = ChronicleTables.Pieces.name
            val vectorTable = ChronicleTables.vectors(config.embedding.dimensions).name
            val original = f.db.rows(s"SELECT hex(words) AS words FROM $pieceTable WHERE namespace='a' AND source='$id' AND stage='$pieceStage'").head.text("words")
            require(original.forall(c => c >= '0' && c <= '9' || c >= 'A' && c <= 'F'))
            def set(table: String, stage: String, assignment: String): IO[Unit] = IO.blocking {
              f.db.command(s"ALTER TABLE $table UPDATE $assignment WHERE namespace='a' AND source='$id' AND stage='$stage' SETTINGS mutations_sync=2")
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
            val keys = slice.rows(Logical.RecordKey).size
            val raw = slice.rows(Logical.File).collect { case f: Record.File => f.length.length }.sum
            println(s"pieces archive: $keys keyed rows, $raw raw bytes, ${jobs.size} transferred jobs; $charge")
            val stageSeconds = (afterCopy - start).toMillis / 1000.0
            val fillSeconds = (fillTime - afterCopy).toMillis / 1000.0
            println(f"publication pieces pair: ${pieces.size}%d pieces, ${links.size}%d links, $copied%d data rows; copy ${copied / stageSeconds}%.2f rows/s, validate/promote ${copied / fillSeconds}%.2f rows/s; sampled active scratch+products ${stagedBytes.max(failedBytes).max(filledBytes)}%d bytes")
          }
        } yield slice }.unsafeRunSync()
        val reopened = f.storage(f.engine(), later)
        assertEquals(reopened.pageChunks("a", id, 0, 100, Some(root)), beforeRoot)
        assertEquals(reopened.pageChunks("a", id, 0, 100, Some(child)), beforeChild)
        val search = SearchQuery("appended finding", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 3, 0)
        val visible = reopened.search("a", search, SessionScope(List(id), Nil), None, ReadBudget.unrestricted)
        assertEquals(visible.hits.map(_.session.id), List(id))
        projection(reopened, id, root, child, sealedSource)
      }
    }}
  }
}
