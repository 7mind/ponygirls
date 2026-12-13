package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestRequest, RawFile}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}

/** Test-only archive prerequisites (ruling F). Each source is one empty epoch revision with one
  * empty file, no messages and no publication. No file or message rows need to be written. Replace
  * this seam with the real Archive importer when the full transfer is exercised. */
private[mongodb] final class MongoTransferWorkImportParents extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  import MongoTransferWorkImportParents.*
  val family = FamilyOrder.Archive
  val kinds = Kinds
  val collections = Vector(Sources.collection, Revisions.collection, PurgedSources.queue)

  def stage(row: Record): NativeRow = {
    val doc = row match {
      case r: Record.Source =>
        require(r.published.isEmpty && !r.tombstone)
        Doc("source" -> Doc.text(r.session.toString), "owner" -> Doc.text(r.owner), "key" -> Doc.text(r.sourceKey), "head" -> Doc.int(r.revision))
      case r: Record.Revision =>
        require(r.prefix.contains(EmptyPrefix) && r.messages == 0 && r.files == 1 && r.digest.contains(EmptyHash.hex))
        val ArchiveOrigin.Epoch(epoch) = r.origin: @unchecked
        val Value.SemanticJson(json) = r.envelope: @unchecked
        Doc("source" -> Doc.text(r.id.session.toString), "head" -> Doc.int(r.id.revision), "binding" -> Doc.text(r.binding.toString),
          "epoch" -> Doc.text(epoch.toString), "envelope" -> Doc.text(json.noSpaces))
      case r: Record.Origin =>
        require(r.messageEnd == 0 && r.recordEnd == 0)
        val ArchiveOrigin.Epoch(epoch) = r.id: @unchecked
        Doc("source" -> Doc.text(r.session.toString), "epoch" -> Doc.text(epoch.toString), "path" -> Doc.text(r.rawPath.get))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind))
    }
    NativeRow(doc, Vector.empty)
  }
  def restore(kind: Kind, doc: BsonDocument): Record = {
    val s = Stored("test archive parent", doc)
    val source = UUID.fromString(s.text("source"))
    def origin = ArchiveOrigin.Epoch(UUID.fromString(s.text("epoch")))
    kind match {
      case Kind.Source => Record.Source(source, s.text("owner"), s.text("key"), s.int("head"), None, false)
      case Kind.Revision => Record.Revision(RevisionId(source, s.int("head")), UUID.fromString(s.text("binding")), origin,
        Some(EmptyHash.hex), Value.SemanticJson(Wire.parse(s.text("envelope"))), Some(EmptyPrefix), 0, 1)
      case Kind.Origin => Record.Origin(origin, source, Some(s.text("path")), 0, 0)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
  }
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
    val bytes = ContentRows.size(stage(row).document) + 1024L // fixed fixture fields and one empty file descriptor
    if (row.kind == Kind.Source) Cost(1, Sources.collection.entries, bytes, bytes)
    else if (row.kind == Kind.Revision) Cost(1, Revisions.collection.entries, bytes, bytes)
    else Cost(0, 0, 0, 0)
  }
  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = None
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = None
  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = {
    row match {
      case r: Record.Source =>
        val rev = view.get(links(r).find { case Link.Exact(k) => k.kind == Kind.Revision; case _ => false }.get).get.asInstanceOf[Record.Revision]
        Sources.insert(unit, MongoTransferArchiveAdmission.source(r, Some(request(rev).source), None))
      case r: Record.Revision =>
        val origin = view.get(Link.Exact(Key(Kind.Origin, Vector(Part.Archive(r.origin))))).get.asInstanceOf[Record.Origin]
        val file: Record.RevisionFile = Record.RevisionFile(r.id, 0, FileId(r.origin, 0), origin.rawPath.get, ValueRef(0L, EmptyHash))
        val Value.SemanticJson(envelope) = r.envelope: @unchecked
        val evidence = MongoTransferArchiveAdmission.CutEvidence(EmptyPrefix.messageChain, None, Some(EmptyPrefix))
        Revisions.insert(unit, MongoTransferArchiveAdmission.revision(r, canonicalJson(envelope), origin, r.id.revision, Vector(file), evidence))
      case _: Record.Origin => () // Portable epoch identity is in the native revision's epoch metadata.
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind))
    }
    Promotion(None, Vector.empty)
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    after.foreach(_.check(kind, at.snapshot))
    val rows = kind match {
      case Kind.Source =>
        Sources.collection.in(unit).all(Query.all.limited(MaxSources + 1)).map(Sources.source).map { source =>
          val k = Key(Kind.Source, Vector(Part.Id(source.id)))
          MongoTransferArchiveNative.sourceRecord(unit, source, new MongoTransferArchiveNative.Meter(k, MongoTransferArchiveNative.production))
        }
      case Kind.Revision | Kind.Origin =>
        Revisions.collection.in(unit).all(Query.all.limited(MaxSources + 1)).map(Revisions.revision).map { r =>
          val id = RevisionId(r.source, r.revision)
          val origin = ArchiveOrigin.Epoch(r.epochIdentity.get)
          require(r.messages == 0 && r.files.size == 1 && r.files.head.bytes == 0)
          if (kind == Kind.Origin) Record.Origin(origin, r.source, Some(r.files.head.path), r.messages, 0)
          else Record.Revision(id, r.binding, origin, Some(r.request.digest), Value.SemanticJson(Wire.parse(r.envelope)),
            Some(EmptyPrefix.copy(messageChain = Digest(r.chain), messageTime = r.last.map(java.time.Instant.parse))), r.messages, r.files.size)
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    require(rows.size <= MaxSources)
    val prior = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
    val remaining = rows.sortBy(key)(using keyOrder).filter(r => prior.forall(keyOrder.lt(_, key(r))))
    val slice = remaining.take(bounds.records)
    val out = Page(slice, Option.when(slice.size < remaining.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(slice.last)))))
    out.check(kind, after, at.snapshot, bounds)
    out
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    throw TransferFailure(Refusal.InvalidBytes, Some(Kind.ValueBlock))
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = None
}

private[mongodb] object MongoTransferWorkImportParents {
  val Kinds: Set[Kind] = Set(Kind.Source, Kind.Revision, Kind.Origin)
  private val MaxSources = 8
  private val EmptyHash = Digest.hash(Vector.empty)
  private val EmptyPrefix = Prefix(0, 0, 0L, 0L, 0L, ResumableSha256().state.toVector, Digest(MessageChain.initial.toVector), None)
  def empty(r: IngestRequest): IngestRequest = r.copy(messages = Nil, digest = EmptyHash.hex, files = List(RawFile("empty.jsonl", EmptyHash.hex, "")))
  def parents(owner: String, request: IngestRequest, source: UUID): Vector[Record] = {
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    Vector(Record.Source(source, owner, Uploads.sourceKey(request.source), 1, None, false),
      Record.Revision(RevisionId(source, 1), UUID.randomUUID(), origin, Some(EmptyHash.hex),
        Value.SemanticJson(Wire.parse(Revisions.envelope(request))), Some(EmptyPrefix), 0, 1),
      Record.Origin(origin, source, Some(request.files.head.path), 0, 0))
  }
  private def request(r: Record.Revision): IngestRequest = {
    val Value.SemanticJson(json) = r.envelope: @unchecked
    Revisions.request(json.noSpaces)
  }
}
