package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, ClaimScope, DomainError, IndexProfileCatalog, PublicationFixtures, SearchWords, Uploads, Wire}
import chronicle.api.{Chunk, Message, PassageFormat, PassageInfo, PassagePoint, PassageSourceSpan, Span}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import java.util.UUID
import ponygirls.mongodb.{ServerSuite, TestDatabase}

final class MongoTransferPublicationImportTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{Wide, frames, pages, preflight, refused, run, until}

  private val config = MongoTransferRegistryImportFixtures.config
  private val session = F.id(410)
  private val root = F.id(499)
  private val child = F.id(411) // UUID order is deliberately not the order of lineage switches.
  private val flat = F.id(413)
  private val retiredLineage = F.id(414)
  private val passId = F.id(430)
  private val transcript = List(PublicationFixtures.message("body", 0, "two bytes"), PublicationFixtures.context(1))
  private val request = PublicationFixtures.request(transcript).copy(files = Nil)
  private val passage = PassageInfo(passId, 0, "final", List("final tag"), PassagePoint("body", 0, 0), PassagePoint("body", 0, 2), 2L, 1L, 1L)
  private val chunk = Chunk(F.id(432), session, "two", "final", List("piece-only", "final tag"), List(Span("body", 0, 2)), 0.0)
  private val window = SpanBytes("body", 0, 0, 2)
  private val suffix = SpanBytes(transcript(1).id, 1, 0, 4)
  private val end = Position(chronicle.GenerationRows.openMajor, chronicle.GenerationRows.openEnd)

  private def fixture(liveFlat: Boolean, blockedSummary: Boolean = false, tokenHeavyCut: Boolean = false): F.Seed = {
    val base = MongoTransferRegistryImportFixtures.basic(config)
    val registered = MongoTransferRegistryImportFixtures.profile(config)
    val profile = registered.profile
    val revision = RevisionId(session, 1)
    val origin = ArchiveOrigin.Legacy(revision)
    val owner = config.users.head.id
    val envelope = Value.SemanticJson(Wire.parse(Revisions.envelope(request)))
    val source = Record.Source(session, owner, Uploads.sourceKey(request.source), 1, Some(child), tombstone = false)
    def generation(id: UUID, l: Option[Lineage], retired: Boolean, passages: Long = 1L): Record.Generation =
      Record.Generation(GenerationId(session, id), 1, profile, Some(PassageFormat.ContextAwareProblems.toString), passages, retired, None, l)
    val live = Vector(generation(root, Some(Lineage(root, 0, None, None, None, 1L)), retired = false),
      generation(child, Some(Lineage(root, 1, Some(root), Some(5), None, 1L)), retired = false))
    val old = generation(flat, None, retired = !liveFlat, passages = 0L).copy(format = None)
    val rebuilt = generation(retiredLineage, Some(Lineage(retiredLineage, 0, None, None, None, 7L)), retired = true, passages = 3L)
    val history = if (tokenHeavyCut) MongoTransferPublicationImportCut.retired(rebuilt, config.indexing.metadataHorizonWindows) else Vector(rebuilt)
    def member(lane: SegmentKind, since: Int, by: UUID, lo: Position, held: UUID, until: Option[Int], hi: Position) =
      Record.Interval(root, lane, Some(since), Some(by), lo, held, until, hi)
    val intervals = SegmentKind.values.toVector.map { lane =>
      member(lane, 0, root, Position(0, 0), root, Option.when(lane == SegmentKind.Context)(1), end)
    } ++ Vector(member(SegmentKind.Context, 1, root, Position(0, 0), root, None, Position(0, 1)),
      member(SegmentKind.Context, 1, child, Position(0, 1), child, None, end))
    val width = registered.embedding.dimensions
    def bits(a: Float, b: Float): VectorBits = VectorBits.Present(width, Vector.tabulate(width)(i => java.lang.Float.floatToRawIntBits(if (i == 0) a else b)))
    val words = SearchWords.of(SearchWords.document(chunk)).groupMapReduce(identity)(_ => 1L)(_ + _).iterator.map((word, count) => CountedWord(word, count)).toVector
    val postings = PostingEvidence.fromWords(owner, session, IndexSubject.Publication(root), chunk.id.toString, words)
    val piece = Record.Piece(PieceId(root, 0, chunk.id), Value.SemanticJson(Wire.encode(Chunk.codecJson, chunk)),
      bits(-0.0f, 0.125f), Some(LegacySearch(None, bits(0.5f, 0.25f), postings)))
    // The historical original summary is opaque text, independently of the final PassageInfo.
    val initial = utf8(if (blockedSummary) "x" * (BlockBytes + 128) + " λ" else "first summary λ")
    val summary = if (blockedSummary) Value.Blocked(ValueForm.Opaque, ValueRef(initial.size.toLong, Digest.hash(initial))) else Value.Opaque(initial)
    val pass = Record.Passage(root, 0, passId, summary, Value.SemanticJson(Wire.encode(PassageInfo.codecJson, passage)), 1L)
    val summaryBlocks = if (!blockedSummary) Vector.empty else initial.grouped(BlockBytes).zipWithIndex.map { (bytes, i) =>
      Record.ValueBlock(key(pass), ValueField.Summary, i.toLong * BlockBytes, bytes)
    }.toVector
    base.copy(records = base.records ++ Vector(source, Record.Revision(revision, F.id(431), origin, Some(request.digest), envelope, None, transcript.size, 0),
      Record.Origin(origin, session, None, transcript.size, 0)) ++
      transcript.map(m => Record.Message(origin, m.recordIndex, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))) ++
      live ++ Vector(old) ++ history ++ intervals ++ Vector(pass, Record.Span(root, passId, 0L, window),
        Record.Context(root, 0L, window), Record.Context(child, 1L, suffix), piece, Record.PieceLink(root, chunk.id, 0, 0)) ++
      summaryBlocks ++ chunk.tags.flatMap(tag => Vector(Record.PublicationTag(root, tag), Record.LineageTag(root, tag, 1L))))
  }
  private def open(db: TestDatabase, seed: F.Seed, bounds: Bounds = Wide) = MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), bounds,
    Vector(new MongoTransferRegistryImport(bounds), new MongoTransferPublicationImportFixture, new MongoTransferPublicationImport(bounds)))

  database.test("publication membership and payload reappear from products across a stopped import") { db =>
    val seed = fixture(liveFlat = false, blockedSummary = true)
    F.memory(seed, F.Options()).use { pair =>
      def at(t: MongoTransfer, r: Reservation, start: Progress)(stop: Progress => Boolean): IO[Progress] = until(t, pair.source, r, Wide, start)(stop)
      def promoting(p: Progress): Boolean = p.phase match {
        case Phase.Link(raw) => MongoTransferControl.position(raw).promoting
        case _ => false
      }
      for {
        reserved <- open(db, seed).use { t => preflight(pair.source, t, seed, Wide).flatMap { (a, m) =>
          t.reserve(a) *> at(t, a.reservation, Progress.Initial)(_.phase.isInstanceOf[Phase.Link]).map(p => (a.reservation, m, p))
        } }
        (r, manifest, staged) = reserved
        checked <- open(db, seed).use { t => for {
          standing <- t.standing()
          _ <- IO(assertEquals(standing, TargetStanding.Reserved(r, staged)))
          validated <- at(t, r, staged)(promoting)
          _ <- IO(assertEquals(db.rows(GenerationDocs.collection.name), Vector.empty))
        } yield validated }
        partial <- open(db, seed).use { t => at(t, r, checked) { p =>
          p.phase match {
            case Phase.Link(raw) => promoting(p) && MongoTransferControl.position(raw).last == MongoTransferStage.id(Key(Kind.Generation, Vector(Part.Id(session), Part.Id(child))))
            case _ => false
          }
        } }
        _ <- IO.blocking {
          assertEquals(db.rows(GenerationDocs.collection.name).size, 1)
          val catalog = IndexProfileCatalog.current(config)
          val storage = new MongoStorage(db.store(), config, catalog, Limits.production, UnitSeam.none)
          assertEquals(intercept[DomainError](storage.start(ArchiveDeclaration.of(config, catalog), _ => ())).code, "transfer-reserved")
        }
        _ <- open(db, seed).use(t => at(t, r, partial)(_.phase == Phase.Ready)).void
        one = Bounds(1, Wide.bytes)
        _ <- Vector(Kind.Generation, Kind.Interval).traverse_ { kind =>
          val expected = frames(seed.records.filter(_.kind == kind))
          for {
            first <- open(db, seed).use(_.exporting(one)(_.page(kind, None)))
            _ <- IO(assertEquals(first.records.map(encode), expected.take(1)))
            next <- open(db, seed).use(_.exporting(one)(_.page(kind, Some(first.next.get))))
            _ <- IO(assertEquals(next.records.map(encode), expected.slice(1, 2)))
          } yield ()
        }
        _ <- open(db, seed).use(_.exporting(Wide)(pages(_, Kind.PublicationTag))).map { rows =>
          assertEquals(frames(rows), frames(seed.records.filter(_.kind == Kind.PublicationTag)))
        }
        complete <- open(db, seed).use(t => run(pair.source, t, seed, Wide, _ => IO.unit))
        _ <- IO(assert(complete.isInstanceOf[StoreMigration.Result.Finished]))
        _ <- open(db, seed).use(_.exporting(Wide) { view => for {
          observed <- ExportView.scan(view, Wide)
          _ <- IO(manifest.requireSame(observed))
          kinds = Vector(Kind.Generation, Kind.Interval, Kind.Passage, Kind.Span, Kind.Context, Kind.Piece, Kind.PieceLink, Kind.PublicationTag, Kind.LineageTag, Kind.ValueBlock)
          read <- kinds.traverse(pages(view, _))
          _ <- IO(assertEquals(frames(read.flatten), frames(seed.records.filter(r => kinds.contains(r.kind)))))
        } yield () })
        _ <- IO.blocking {
          db.store().read { unit =>
            val viewed = PublicationPorts.forView(unit, session, child, 1, None)
            assertEquals(Generations.passages(unit, viewed, 0, 1, None), Vector(passage))
            assertEquals(Generations.spans(unit, viewed, passage, 0, 1, None), Vector(PassageSourceSpan(window.messageId, window.position, window.start, window.end)))
            val (_, total, pieces) = Generations.chunkPage(unit, viewed, 0, 1, None)
            assertEquals((total, pieces()), (1, List(chunk)))
            assertEquals(Published.get(unit, session).map(s => (s.generation, s.lineage, s.version, s.generated)), Some((child, root, 1, chunk.tags.sorted.toVector)))
            assertEquals(TagCounts.counts.under(unit, root, 3).toMap, chunk.tags.map(_ -> 1L).toMap)
          }
          val native = Vector(GenerationDocs.collection, Published.collection, PassageDocs.collection, SpanDocs.collection,
            PieceDocs.collection, SearchDocs.words, SearchDocs.vectors, TagCounts.counts.collection).map { collection =>
            val docs = db.rows(collection.name)
            s"${collection.name}:${docs.size}/${docs.map(ContentRows.size).sum}"
          }
          val blocked = seed.records.collect { case b: Record.ValueBlock => b.bytes.size }.sum
          println(s"Publication round trip: $blocked blocked bytes; native documents/BSON bytes ${native.mkString(" ")}")
          val active = config.copy(users = config.users.map(_.copy(enabled = true)))
          val catalogue = IndexProfileCatalog.current(active)
          val storage = new MongoStorage(db.store(), active, catalogue, Limits.production, UnitSeam.none)
          storage.start(ArchiveDeclaration.of(active, catalogue), _ => ())
          val owner = active.users.head.id
          val replacement = PublicationFixtures.request(List(PublicationFixtures.message("m0", 0, "replacement text")), Some(request.source), 1)
          val receipt = storage.ingest(owner, replacement)
          val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).get
          assertEquals((claim.sessionId, claim.revision), (session, receipt.revision))
          assertEquals(storage.publicationParent(claim), None)
          val outline = Outline.root(session, 1, 1, 1, "replacement")
          assert(storage.publishProblems(claim, new OutlinedRows(outline, claim.runId, active.embedding.dimensions,
            active.indexing.metadataHorizonWindows, None, None)))
          storage.retire(claim)
          db.store().read { unit =>
            val pinned = PublicationPorts.forView(unit, session, child, 1, None)
            assertEquals(Generations.passages(unit, pinned, 0, 1, None), Vector(passage))
            val published = Published.get(unit, session).get
            assertNotEquals(published.generation, child)
            assertEquals((published.revision, published.generated.toList), (receipt.revision, outline.tagCounts.keys.toList.sorted))
          }
        }
      } yield ()
    }.unsafeRunSync()
  }

  database.test("two large inline link parents fit the staged validation budget without a duplicate piece read") { db =>
    val base = fixture(liveFlat = false)
    val summary = "s" * (48 * 1024)
    val bounds = Bounds(256, 128 * 1024)
    val seed = base.copy(records = base.records.map {
      case r: Record.Passage => r.copy(payload = Value.SemanticJson(Wire.encode(PassageInfo.codecJson, passage.copy(summary = summary))))
      case r: Record.Piece => r.copy(payload = Value.SemanticJson(Wire.encode(Chunk.codecJson, chunk.copy(summary = summary))), legacySearch = None)
      case r => r
    })
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds).use { t =>
      run(pair.source, t, seed, bounds, _ => IO.unit).map(result => assert(result.isInstanceOf[StoreMigration.Result.Finished]))
    } }.unsafeRunSync()
  }

  database.test("a versioned pin whose frozen tags disagree with its closed payload refuses before reserve") { db =>
    val base = fixture(liveFlat = false)
    val seed = base.copy(records = base.records :+ Record.PublicationTag(root, "stale tag"))
    F.memory(seed, F.Options()).use { pair => open(db, seed).use { t => for {
      e <- refused(run(pair.source, t, seed, Wide, _ => IO.unit), Refusal.ManifestMismatch)
      standing <- t.standing()
      _ <- IO {
        assertEquals((e.kind, e.range), (Some(Kind.PublicationTag), Some(rangeOf(Key(Kind.PublicationTag, Vector(Part.Id(root)))))))
        assert(standing.isInstanceOf[TargetStanding.Empty])
      }
    } yield () } }.unsafeRunSync()
  }

  database.test("a token-heavy cut over the shared parsing budget refuses before reserve") { db =>
    val seed = fixture(liveFlat = false, tokenHeavyCut = true)
    F.memory(seed, F.Options()).use { pair => open(db, seed).use { t => for {
      e <- refused(run(pair.source, t, seed, Wide, _ => IO.unit), Refusal.Limit)
      standing <- t.standing()
      _ <- IO {
        val cut = seed.records.collectFirst { case r: Record.Generation if r.id.id == retiredLineage => r }.get
        assertEquals((e.kind, e.range), (Some(Kind.Generation), Some(rangeOf(key(cut)))))
        assert(standing.isInstanceOf[TargetStanding.Empty])
        val bytes = seed.records.collect { case b: Record.ValueBlock if b.parent == key(cut) => b.bytes.size }.sum
        println(s"Publication cut refusal: $bytes canonical bytes, shared lexical budget")
      }
    } yield () } }.unsafeRunSync()
  }

  database.test("legacy posting evidence not produced by the carried piece refuses before reserve") { db =>
    val base = fixture(liveFlat = false)
    val piece = base.records.collectFirst { case p: Record.Piece => p }.get
    val legacy = piece.legacySearch.get
    val changed = piece.copy(legacySearch = Some(legacy.copy(postings = legacy.postings.copy(digest = F.hash))))
    val seed = base.copy(records = base.records.map { case _: Record.Piece => changed; case r => r })
    F.memory(seed, F.Options()).use { pair => open(db, seed).use { t => for {
      e <- refused(run(pair.source, t, seed, Wide, _ => IO.unit), Refusal.InvalidPosting)
      standing <- t.standing()
      _ <- IO {
        assertEquals((e.kind, e.range), (Some(Kind.Piece), Some(rangeOf(key(piece)))))
        assert(standing.isInstanceOf[TargetStanding.Empty])
      }
    } yield () } }.unsafeRunSync()
  }

  database.test("a live flat pin refuses without a reservation while the rebuild selector excludes it") { db =>
    val seed = fixture(liveFlat = true)
    F.memory(seed, F.Options()).use { pair => open(db, seed).use { t => for {
      e <- refused(run(pair.source, t, seed, Wide, _ => IO.unit), Refusal.UnrepresentableStaging)
      standing <- t.standing()
      _ <- IO {
        assertEquals((e.kind, e.range), (Some(Kind.Generation), Some(rangeOf(Key(Kind.Generation, Vector(Part.Id(session), Part.Id(flat)))))))
        assert(standing.isInstanceOf[TargetStanding.Empty])
      }
    } yield () } }.unsafeRunSync()
  }
}
