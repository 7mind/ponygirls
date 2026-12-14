package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{MessageChain, ResumableSha256, SearchPolicy, SessionProjection, UploadFixtures, UploadValidation, Uploads, Wire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import ponygirls.retrieval.{Incarnation, RetrievalLayout}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval, RetrievalLimits}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit}

/** A purged session beside a kept one: the importer carries the search-index lives that PostgreSQL's purge left, in
  * both namespaces, and the readback compares every stored life with the sealed record. The archive is the standard
  * one of the importer's native suites: one kept live source with its installed head, and tombstoned sources whose
  * sealed expectations are `Absent` with a dead life (a purge detaches each live life by one epoch). Imports of a real
  * PostgreSQL archive are `PostgresToMongoPurgedLifeCommandTest`. */
final class MongoTransferSearchLivesTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{basic, config, One, Wide}

  private val Heads = SessionProjection.headsNamespace
  private val Pieces = SessionProjection.piecesNamespace
  private val owner = "a"
  private val kept = F.id(801)
  private val Request = PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))
  private def namespace(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
  private val headsIndex = namespace(Heads)
  private val piecesIndex = namespace(Pieces)

  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"search lives $name%s ${(System.nanoTime() - start) / 1000000.0}%.1f ms at load $load%s")
  }

  /** A tombstoned source and the epoch of the dead life PostgreSQL's purge left in each namespace (none: no life). */
  private final case class Purged(id: UUID, heads: Option[Long], pieces: Option[Long])

  /** One kept live source with its installed head (the importer's own projection of the archived revision) and the
    * tombstoned sources with their sealed `Absent` expectations. */
  private def seed(purged: Vector[Purged]): F.Seed = {
    val source = UploadFixtures.source()
    val content = UploadFixtures.Content(List("""{"id":"parent","uuid":"other"}"""), List(Message("m", Some("parent"), "user", "alpha beta", None, 0)))
    val plain = UploadFixtures.request(source, 0, content)
    val request: IngestRequest = plain.copy(metadata = plain.metadata.copy(title = "needle", tags = List.tabulate(3)(i => s"t$i")))
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    val id = RevisionId(kept, 1)
    val bytes = utf8(content.raw)
    val width = chronicle.EpochWriter.fragmentTextBytes.toLong
    val messages = content.messages
    val prefix = Prefix(messages.size, UploadValidation.recordLines(content.raw).size, bytes.size.toLong,
      messages.map(m => utf8(Wire.encode(Message.codecJson, m).noSpaces).size.toLong).sum,
      messages.map(m => (utf8(m.text).size + width - 1L) / width).sum,
      ResumableSha256().update(bytes.toArray).state.toVector, Digest(MessageChain.extend(MessageChain.initial, messages).toVector),
      messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
    val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
    val file = FileId(origin, 0)
    val archive: Vector[Record] = Vector(
      Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest), Value.SemanticJson(json), Some(prefix), messages.size, 1),
      Record.RevisionFile(id, 0, file, request.files.head.path, F.ref(bytes)),
      Record.Source(kept, owner, Uploads.sourceKey(source), 1, None, false),
      Record.Origin(origin, kept, Some("session.jsonl"), messages.size, content.lines.size),
      Record.RecordKey(origin, 0, Digest.hash(utf8("parent"))), Record.RecordKey(origin, 0, Digest.hash(utf8("other"))),
      Record.File(file, F.ref(bytes))) ++
      purged.map(p => Record.Source(p.id, owner, Uploads.sourceKey(UploadFixtures.source()), 4, None, true)) ++
      messages.zipWithIndex.map((m, i) => Record.Message(origin, i, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))) ++
      bytes.grouped(BlockBytes).zipWithIndex.map((part, i) => Record.FileBlock(file, i.toLong * BlockBytes, part))
    val projected = MongoTransferSearchHeadsRows.projection(kept, 1, owner, request, prefix.messageTime)
    val named = MongoTransferSearchHeadsRows.index(kept, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    def dead(ns: String, p: Purged, epoch: Long): Record =
      Record.IndexExpectation(ns, p.id, epoch, false, Some(owner), None, None, IndexPolicy.Absent, None, None)
    val search: Vector[Record] = Vector(
      Record.IndexExpectation(Heads, kept, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(named), Some(described)),
      Record.IndexInstallation(named, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(named, slot, c, owner)) ++
      purged.flatMap(p => p.heads.map(dead(Heads, p, _)) ++ p.pieces.map(dead(Pieces, p, _)))
    val base = basic(config)
    base.copy(records = base.records ++ archive ++ search)
  }

  private final class Imported(val target: MongoTransfer, val slice: Pair.Slice) {
    def readback(bounds: Bounds = One): IO[ReadbackWitness] = target.exporting(bounds)(ReadbackWitness.scan(slice.manifest, _, bounds))
    def verify: IO[Verified] = for {
      read <- readback()
      verified <- target.verifyAt(slice.reservation, read)
      standing <- target.standing(Some(slice.reservation.id))
      _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
    } yield verified
  }

  private def fill(target: MongoTransfer, r: Reservation, progress: Progress): IO[Unit] = progress.phase match {
    case Phase.Ready => IO.unit
    case _ => target.fill(r, progress, Wide).flatMap(entry => IO.defer(fill(target, r, entry.next)))
  }

  /** Imports the seed through the importer's own preflight, copy and fill, to Ready. */
  private def imported(db: TestDatabase, input: F.Seed)(work: Imported => IO[Unit]): Unit =
    MongoTransferProtocolTest.open(db, input, bounds = Wide).use { target => for {
      id <- target.targetId
      frozen = Frozen(FreezeRequest(FreezeId(input.header.freeze), id, Placement.Store), input.header)
      rows = input.records.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
      read = F.frozenSlice(frozen, rows, (kind, after, bounds) => IO {
        val rest = rows(kind).dropWhile(r => after.exists(_.position match {
          case CursorPosition.Keyset(k) => keyOrder.lteq(key(r), k)
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
        }))
        val taken = rest.take(bounds.records)
        Page(taken, Option.when(rest.size > taken.size)(Cursor(kind, ExportWitness.Source(frozen).snapshot, CursorPosition.Keyset(key(taken.last)))))
      }, IO.unit)
      manifest <- read.exporting(Wide)(ExportView.scan(_, Wide))
      slice = Pair.Slice(read, manifest, Reservation(frozen, manifest.root), rows)
      copied <- Pair.copy(target, slice, Wide)
      _ <- fill(target, slice.reservation, copied)
      _ <- work(new Imported(target, slice))
    } yield () }.unsafeRunSync()

  /** The stored life rows of a namespace, read through the shared evidence reader on a store opened afresh. */
  private def lives(db: TestDatabase, index: MongoRetrieval): Map[UUID, Incarnation] =
    db.store().read(Evidence.reader.lives(_, index, None, Request)).map(l => UUID.fromString(l.source) -> l.incarnation).toMap

  database.test("a purged session beside a kept one is imported with its dead heads life, in both namespaces") { db =>
    timed("purged beside kept") {
      imported(db, seed(Vector(Purged(F.id(802), Some(1L), Some(1L))))) { in => for {
        _ <- in.verify
        _ <- IO {
          assertEquals(lives(db, headsIndex), Map(kept -> Incarnation(0L, true), F.id(802) -> Incarnation(1L, false)))
          assertEquals(lives(db, piecesIndex), Map(F.id(802) -> Incarnation(1L, false)))
        }
      } yield () }
    }
  }

  database.test("a purged session whose only life is a pieces life is imported: pieces is tested, not inferred from heads") { db =>
    timed("pieces only") {
      imported(db, seed(Vector(Purged(F.id(803), None, Some(1L))))) { in => for {
        _ <- in.verify
        _ <- IO {
          assertEquals(lives(db, headsIndex), Map(kept -> Incarnation(0L, true)))
          assertEquals(lives(db, piecesIndex), Map(F.id(803) -> Incarnation(1L, false)))
        }
      } yield () }
    }
  }
}
