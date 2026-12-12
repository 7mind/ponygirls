package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, DomainError, IndexProfileCatalog, PublicationFixtures, Uploads, Wire}
import chronicle.api.{Message, PassageFormat, PassageInfo, PassagePoint, PassageSourceSpan}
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
  private val passage = PassageInfo(passId, 0, "final", List("final tag"), PassagePoint("body", 0, 0), PassagePoint("body", 0, 2), 2L, 1L, 0L)
  private val window = SpanBytes("body", 0, 0, 2)
  private val suffix = SpanBytes(transcript(1).id, 1, 0, 4)
  private val end = Position(chronicle.GenerationRows.openMajor, chronicle.GenerationRows.openEnd)

  private def fixture(liveFlat: Boolean): F.Seed = {
    val base = MongoTransferRegistryImportFixtures.basic(config)
    val profile = MongoTransferRegistryImportFixtures.profile(config).profile
    val revision = RevisionId(session, 1)
    val origin = ArchiveOrigin.Legacy(revision)
    val owner = config.users.head.id
    val envelope = Value.SemanticJson(Wire.parse(Revisions.envelope(request)))
    val source = Record.Source(session, owner, Uploads.sourceKey(request.source), 1, Some(child), tombstone = false)
    def generation(id: UUID, l: Option[Lineage], retired: Boolean, passages: Long = 1L): Record.Generation =
      Record.Generation(GenerationId(session, id), 1, profile, Some(PassageFormat.ContextAwareProblems.toString), passages, retired, None, l)
    val live = Vector(generation(root, Some(Lineage(root, 0, None, None, None, 0L)), retired = false),
      generation(child, Some(Lineage(root, 1, Some(root), Some(5), None, 0L)), retired = false))
    val old = generation(flat, None, retired = !liveFlat, passages = 0L).copy(format = None)
    val rebuilt = generation(retiredLineage, Some(Lineage(retiredLineage, 0, None, None, None, 7L)), retired = true, passages = 3L)
    def member(lane: SegmentKind, since: Int, by: UUID, lo: Position, held: UUID, until: Option[Int], hi: Position) =
      Record.Interval(root, lane, Some(since), Some(by), lo, held, until, hi)
    val intervals = SegmentKind.values.toVector.map { lane =>
      member(lane, 0, root, Position(0, 0), root, Option.when(lane == SegmentKind.Context)(1), end)
    } ++ Vector(member(SegmentKind.Context, 1, root, Position(0, 0), root, None, Position(0, 1)),
      member(SegmentKind.Context, 1, child, Position(0, 1), child, None, end))
    base.copy(records = base.records ++ Vector(source, Record.Revision(revision, F.id(431), origin, Some(request.digest), envelope, None, transcript.size, 0),
      Record.Origin(origin, session, None, transcript.size, 0)) ++
      transcript.map(m => Record.Message(origin, m.recordIndex, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))) ++
      live ++ Vector(old, rebuilt) ++ intervals ++ Vector(Record.Passage(root, 0, passId, Value.Opaque(utf8("first summary λ")),
        Value.SemanticJson(Wire.encode(PassageInfo.codecJson, passage)), 1L), Record.Span(root, passId, 0L, window),
        Record.Context(root, 0L, window), Record.Context(child, 1L, suffix), Record.PublicationTag(root, "final tag")))
  }
  private def open(db: TestDatabase, seed: F.Seed) = MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), Wide,
    Vector(new MongoTransferRegistryImport(Wide), new MongoTransferPublicationImportFixture, new MongoTransferPublicationImport(Wide)))

  database.test("publication membership and payload reappear from products across a stopped import") { db =>
    val seed = fixture(liveFlat = false)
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
        complete <- open(db, seed).use(t => run(pair.source, t, seed, Wide, _ => IO.unit))
        _ <- IO(assert(complete.isInstanceOf[StoreMigration.Result.Finished]))
        _ <- open(db, seed).use(_.exporting(Wide) { view => for {
          observed <- ExportView.scan(view, Wide)
          _ <- IO(manifest.requireSame(observed))
          kinds = Vector(Kind.Generation, Kind.Interval, Kind.Passage, Kind.Span, Kind.Context, Kind.PublicationTag, Kind.LineageTag)
          read <- kinds.traverse(pages(view, _))
          _ <- IO(assertEquals(frames(read.flatten), frames(seed.records.filter(r => kinds.contains(r.kind)))))
        } yield () })
        _ <- IO.blocking {
          db.store().read { unit =>
            val viewed = PublicationPorts.forView(unit, session, child, 1, None)
            assertEquals(Generations.passages(unit, viewed, 0, 1, None), Vector(passage))
            assertEquals(Generations.spans(unit, viewed, passage, 0, 1, None), Vector(PassageSourceSpan(window.messageId, window.position, window.start, window.end)))
            assertEquals(Published.get(unit, session).map(s => (s.generation, s.lineage, s.version)), Some((child, root, 1)))
          }
        }
      } yield ()
    }.unsafeRunSync()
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
