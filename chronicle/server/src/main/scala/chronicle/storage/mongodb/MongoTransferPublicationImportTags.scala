package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.WriteUnit
import scala.collection.mutable

private[mongodb] object MongoTransferPublicationImportTags {
  import MongoTransferPublicationImportValues.*
  import MongoTransferKindSeam.{Cost, StageView}
  import MongoTransferPublicationImportFrozen.walk

  final case class Parent(r: Record.Generation) {
    def live: Boolean = !r.retired
    def root: Boolean = r.lineage.exists(l => l.version == 0 && l.id == r.id.id)
    def derivesPieces: Boolean = r.lineage.forall(_.parent.isEmpty)
  }
  final case class Census(counts: Map[UUID, Vector[Record.LineageTag]], countStageBytes: Map[UUID, Long]) {
    def scopeTags(r: Record.Generation): Vector[String] = r.lineage.toVector.flatMap(l => counts.getOrElse(l.id, Vector.empty)).map(_.tag)
  }
  def census(source: ExportView, bounds: Bounds, stageBytes: Record => Long,
    read: Record => IO[Resolved]): IO[Census] = IO.defer {
    val parents = mutable.HashMap.empty[UUID, Parent]
    val expected = mutable.HashMap.empty[UUID, mutable.HashMap[String, Boolean]]
    val counts = mutable.HashMap.empty[UUID, mutable.ArrayBuffer[Record.LineageTag]]
    val countStageBytes = mutable.HashMap.empty[UUID, Long]
    var bytes = 0L
    def charge(kind: Kind, id: UUID, n: Long): Unit =
      bytes = MongoTransferPublicationTagsOrder.admitDirectory(bytes, n, MongoTransferPublicationTagsOrder.DirectoryBytes, kind, id)
    def derive(id: UUID, r: Record, tags: Iterable[String]): Unit = {
      val p = parent(id, r)
      if (p.r.lineage.nonEmpty) tags.foreach { tag =>
        MongoTransferPublicationTags.check(TagCounts.valid(tag), Refusal.InvalidRecord, Kind.PublicationTag, id)
        val group = expected.getOrElse(id, MongoTransferPublicationCore.refuse(Refusal.ManifestMismatch,
          Kind.PublicationTag, Some(MongoTransferPublicationTags.tagKey(Kind.PublicationTag, id, tag))))
        MongoTransferPublicationTags.check(group.contains(tag), Refusal.ManifestMismatch, Kind.PublicationTag, id)
        group(tag) = true
      }
    }
    def parent(id: UUID, row: Record): Parent = {
      val p = parents.getOrElse(id, fail(row, Refusal.MissingLink))
      need(p.live, row, Refusal.InvalidRecord)
      p
    }
    def payload(kind: Kind)(one: Record => IO[Unit]): IO[Unit] = {
      def loop(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page =>
        IO(page.check(kind, after, source.witness.snapshot, bounds)) *> page.records.traverse_(one) *>
          page.next.fold(IO.unit)(at => IO.defer(loop(Some(at))))
      }
      loop(None)
    }
    walk(source, Kind.Generation, bounds) {
      case r: Record.Generation =>
        charge(Kind.PublicationTag, r.id.id, MongoTransferPublicationTagsOrder.parentBytes(0, 0))
        parents(r.id.id) = Parent(r.copy(lineage = r.lineage.map(_.copy(cut = None))))
      case r => fail(r, Refusal.InvalidRecord)
    } *> walk(source, Kind.PublicationTag, bounds) {
      case r: Record.PublicationTag =>
        parent(r.generation, r)
        need(TagCounts.valid(r.tag), r, Refusal.InvalidRecord)
        val group = expected.getOrElseUpdate(r.generation, mutable.HashMap.empty)
        need(group.put(r.tag, false).isEmpty, r, Refusal.Duplicate)
        need(group.size <= MongoTransferPublicationTags.GroupRows, r, Refusal.Limit)
        charge(r.kind, r.generation, MongoTransferPublicationTagsOrder.keyBytes(r.tag))
      case r => fail(r, Refusal.InvalidRecord)
    } *> walk(source, Kind.LineageTag, bounds) {
      case r: Record.LineageTag =>
        need(parent(r.lineage, r).root, r, Refusal.InvalidRecord)
        MongoTransferPublicationTags.sourceLineageTag(r, bounds)
        val group = counts.getOrElseUpdate(r.lineage, mutable.ArrayBuffer.empty)
        group += r
        need(group.size <= MongoTransferPublicationTags.GroupRows, r, Refusal.Limit)
        charge(r.kind, r.lineage, MongoTransferPublicationTagsOrder.keyBytes(r.tag))
        val bytes = countStageBytes.getOrElse(r.lineage, 0L) + stageBytes(r)
        need(bytes <= bounds.bytes, r, Refusal.Limit)
        countStageBytes(r.lineage) = bytes
      case r => fail(r, Refusal.InvalidRecord)
    } *> payload(Kind.Passage) {
      case r: Record.Passage => read(r).map(data => derive(r.origin, r, PassageDocs.checked(MongoTransferPublicationImportCore.passage(r, data)).info.tags))
      case r => IO(fail(r, Refusal.InvalidRecord))
    } *> payload(Kind.Piece) {
      case r: Record.Piece =>
        if (!parent(r.id.origin, r).derivesPieces) IO.unit
        else read(r).map { data =>
          val chunk = chronicle.api.Chunk.codecJson.decode(chronicle.Wire.ctx, json(r, data(ValueField.Payload))).toOption
            .getOrElse(fail(r, Refusal.InvalidRecord))
          derive(r.id.origin, r, chunk.tags)
        }
      case r => IO(fail(r, Refusal.InvalidRecord))
    } *> IO {
      parents.valuesIterator.filter(p => p.live && p.r.lineage.nonEmpty).foreach { p =>
        val id = p.r.id.id
        MongoTransferPublicationTags.check(expected.get(id).forall(_.valuesIterator.forall(identity)), Refusal.ManifestMismatch, Kind.PublicationTag, id)
      }
      Census(counts.iterator.map((id, group) => id -> group.toVector).toMap, countStageBytes.toMap)
    }
  }

  def scopeTags(view: StageView, row: Record.Generation): Vector[String] = row.lineage.toVector.flatMap { l =>
    view.group(Kind.LineageTag, Vector(Part.Id(l.id))).map {
      case r: Record.LineageTag => r.tag
      case other => fail(other, Refusal.InvalidRecord)
    }
  }
  private def count(row: Record.LineageTag, bounds: Bounds): BsonDocument = MongoTransferPublicationTags.sourceLineageTag(row, bounds)
  def cost(r: Record.LineageTag, bounds: Bounds): Cost = {
    val size = ContentRows.size(count(r, bounds))
    need(size + encode(r).size <= bounds.bytes, r, Refusal.Limit)
    Cost(1L, TagCounts.counts.collection.entries, size, size)
  }
  def write(unit: WriteUnit, row: Record.LineageTag, bounds: Bounds): Unit =
    TagCounts.counts.collection.in(unit).insert(count(row, bounds))
}
