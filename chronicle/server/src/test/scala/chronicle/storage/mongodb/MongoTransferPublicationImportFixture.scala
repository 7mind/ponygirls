package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{Uploads, Wire}
import chronicle.api.Message
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}

/** A test-only legacy content origin. Its reads come from native source, revision and message codecs;
  * the publication family still resolves and promotes every one of its references itself. */
private[mongodb] final class MongoTransferPublicationImportFixture extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  val family = FamilyOrder.Archive
  val kinds: Set[Kind] = Set(Kind.Source, Kind.Revision, Kind.Origin, Kind.Message)
  val collections = Vector(Sources.collection, Revisions.collection, Heads.collection, Pieces.collection)
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def revision(r: RevisionId): Vector[(String, org.bson.BsonValue)] = Vector("source" -> Doc.text(r.session.toString), "revision" -> Doc.int(r.revision))
  private def text(v: Value): org.bson.BsonValue = v match {
    case Value.SemanticJson(json) => Doc.text(json.noSpaces)
    case _ => throw TransferFailure(Refusal.InvalidBytes)
  }
  def stage(row: Record): NativeRow = NativeRow(row match {
    case r: Record.Source => Doc((revision(RevisionId(r.session, r.revision)) ++ Vector("owner" -> Doc.text(r.owner),
      "key" -> Doc.text(r.sourceKey), "published" -> Doc.optional(r.published)(id => Doc.text(id.toString)), "tombstone" -> Doc.flag(r.tombstone)))*)
    case r: Record.Revision => Doc((revision(r.id) ++ Vector("binding" -> Doc.text(r.binding.toString), "envelope" -> text(r.envelope),
      "digest" -> Doc.optional(r.digest)(Doc.text), "messages" -> Doc.int(r.messages)))*)
    case r: Record.Origin => r.id match {
      case ArchiveOrigin.Legacy(rev) => Doc((revision(rev) :+ ("messages" -> Doc.int(r.messageEnd)))*)
      case _ => bad(r.kind)
    }
    case r: Record.Message => r.origin match {
      case ArchiveOrigin.Legacy(rev) => Doc((revision(rev) ++ Vector("position" -> Doc.int(r.position), "id" -> Doc.text(r.id), "value" -> text(r.message)))*)
      case _ => bad(r.kind)
    }
    case _ => bad(row.kind)
  }, Vector.empty)
  def restore(kind: Kind, doc: BsonDocument): Record = {
    val in = Stored("test publication content", doc); val id = RevisionId(UUID.fromString(in.text("source")), in.int("revision"))
    val origin = ArchiveOrigin.Legacy(id)
    kind match {
      case Kind.Source => Record.Source(id.session, in.text("owner"), in.text("key"), id.revision, in.textOption("published").map(UUID.fromString), in.flag("tombstone"))
      case Kind.Revision => Record.Revision(id, UUID.fromString(in.text("binding")), origin, in.textOption("digest"), Value.SemanticJson(Wire.parse(in.text("envelope"))), None, in.int("messages"), 0)
      case Kind.Origin => Record.Origin(origin, id.session, None, in.int("messages"), 0)
      case Kind.Message => Record.Message(origin, in.int("position"), in.text("id"), Value.SemanticJson(Wire.parse(in.text("value"))))
      case _ => bad(kind)
    }
  }
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.pure(Cost(4, 6, 4096, 4096))
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = None
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = None

  private def json(value: Value) = value.asInstanceOf[Value.SemanticJson].json
  def promote(unit: WriteUnit, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    row match {
      case r: Record.Source =>
        val publication = r.published.map { id =>
          val g = stage.get(Link.Generation(id)).get.asInstanceOf[Record.Generation]
          g.lineage.fold[PublishedGeneration](PublishedGeneration.Flat(id, g.revision))(l => PublishedGeneration.Lineage(id, g.revision, l.id, l.version))
        }
        val revision = stage.get(Link.Exact(Key(Kind.Revision, Vector(Part.Id(r.session), Part.Num(r.revision))))).get.asInstanceOf[Record.Revision]
        val request = Revisions.request(json(revision.envelope).noSpaces)
        Sources.collection.in(unit).insert(Sources.document(StoredSource(r.session, r.owner, Uploads.sourceKey(request.source), r.revision,
          r.tombstone, request.source.producerSessionId, request.source.subagentId, publication)))
      case r: Record.Revision =>
        val request = Revisions.request(json(r.envelope).noSpaces)
        val rs = Cut.revision(r.id.session, r.id.revision, None, request, Limits.production.content).revision
        Revisions.collection.in(unit).insert(Revisions.document(rs.copy(binding = r.binding, messages = r.messages)))
      case _: Record.Origin => ()
      case r: Record.Message =>
        val rev = r.origin.asInstanceOf[ArchiveOrigin.Legacy].revision
        val epoch = ContentEpoch(rev.session, rev.revision)
        val (head, pieces) = Cut.message(r.position, Wire.decode(Message.codecJson, json(r.message)), Limits.production.content)
        Heads.collection.in(unit).insert(Heads.document(epoch, head))
        Pieces.collection.in(unit).insertAll(pieces.map(Pieces.document(epoch, _)))
      case _ => bad(row.kind)
    }
    Promotion(None, Vector.empty)
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    val revisions = if (kind == Kind.Source) Vector.empty else Revisions.collection.in(unit).all(Query.all).map(Revisions.revision)
    val rows = kind match {
      case Kind.Source => Sources.collection.in(unit).all(Query.all).map(Sources.source).map(s => Record.Source(s.id, s.owner, s.key, s.head, s.published.map(_.generation), s.tombstone))
      case Kind.Revision => revisions.map { r =>
        val id = RevisionId(r.source, r.revision)
        val value = Wire.parse(r.envelope)
        Record.Revision(id, r.binding, ArchiveOrigin.Legacy(id), value.hcursor.get[String]("digest").toOption, Value.SemanticJson(value), None, r.messages, 0)
      }
      case Kind.Origin => revisions.map { r => Record.Origin(ArchiveOrigin.Legacy(RevisionId(r.source, r.revision)), r.source, None, r.messages, 0) }
      case Kind.Message => revisions.flatMap { r =>
        val sizes = Content.sizes(unit, r.extent, 0, r.messages, None)
        sizes.zip(Content.values(unit, r.extent, sizes, None)).map { (size, m) =>
          Record.Message(ArchiveOrigin.Legacy(RevisionId(r.source, r.revision)), size.position, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))
        }
      }
      case _ => bad(kind)
    }
    val k = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
    val left = rows.sortBy(key)(using keyOrder).filter(r => k.forall(keyOrder.lt(_, key(r))))
    val result = left.take(bounds.records)
    Page(result, Option.when(left.size > result.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(result.last)))))
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = bad(obligation.parent.kind)
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = None
}
