package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.collection.mutable

/** Sparse, witness-local logical locators for frozen joins. No JSON or block bytes are retained. */
private[mongodb] object MongoTransferPublicationImportFrozen {
  import MongoTransferPublicationImportValues.*

  final case class Version(generation: UUID, source: UUID, lineage: UUID, number: Int, retired: Boolean, parent: Option[UUID])
  final case class SourceHead(id: UUID, owner: String, stageBytes: Long)
  final case class Intervals(byParent: Map[UUID, Vector[Record.Interval]], stageBytes: Map[UUID, Long],
    heads: Map[UUID, SourceHead], pointers: Map[UUID, PublishedGeneration], revisions: Map[RevisionId, Option[Key]], firstBlock: Map[(Key, ValueField), Option[Key]]) {
    def materialize(input: ExportView, row: Record, bounds: Bounds): IO[Resolved] = {
      val windows = new MongoTransferKindSeam.FrozenRecord {
        val source: ExportView = input
        def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = {
          val parent = key(row)
          val before = if (offset == 0L) firstBlock.getOrElse(parent -> field, fail(row, Refusal.InvalidBytes))
            else Some(MongoTransferStage.blockKey(parent, field, offset - BlockBytes))
          first(input, Kind.ValueBlock, before, bounds).map {
            case b: Record.ValueBlock if b.parent == parent && b.field == field && b.offset == offset => b
            case _ => fail(row, Refusal.InvalidBytes)
          }
        }
      }
      frozen(row, windows, bounds)
    }
    def described(input: ExportView, r: Record.Generation, bounds: Bounds): IO[chronicle.api.IngestRequest] = {
      val rev = RevisionId(r.id.session, r.revision)
      val predecessor = revisions.getOrElse(rev, fail(r, Refusal.MissingLink))
      first(input, Kind.Revision, predecessor, bounds).flatMap {
        case row: Record.Revision if row.id == rev =>
          materialize(input, row, bounds).map(data => Revisions.request(data(ValueField.Envelope)))
        case _ => IO(fail(r, Refusal.MissingLink))
      }
    }
  }
  private def first(view: ExportView, kind: Kind, before: Option[Key], bounds: Bounds): IO[Record] = {
    val after = before.map(k => Cursor(kind, view.witness.snapshot, CursorPosition.Keyset(k)))
    view.page(kind, after).map { page =>
      page.check(kind, after, view.witness.snapshot, bounds)
      page.records.headOption.getOrElse(MongoTransferPublicationCore.refuse(Refusal.MissingLink, kind, before))
    }
  }

  def walk(view: ExportView, kind: Kind, bounds: Bounds)(consume: Record => Unit): IO[Unit] =
    walkIO(view, kind, bounds)(r => IO(consume(r)))

  def walkIO(view: ExportView, kind: Kind, bounds: Bounds)(consume: Record => IO[Unit]): IO[Unit] = {
    def loop(after: Option[Cursor]): IO[Unit] = view.page(kind, after).flatMap { page =>
      IO(page.check(kind, after, view.witness.snapshot, bounds)) *> page.records.traverse_(consume) *>
        page.next.fold(IO.unit)(at => IO.defer(loop(Some(at))))
    }
    loop(None)
  }

  def intervals(view: ExportView, bounds: Bounds, stageBytes: Record => Long): IO[Intervals] = IO.defer {
    val origins = mutable.HashMap.empty[UUID, Version]
    val byVersion = mutable.HashMap.empty[(UUID, Int), Version]
    val alive = mutable.HashMap.empty[UUID, mutable.ArrayBuffer[Record.Interval]]
    val bytesByParent = mutable.HashMap.empty[UUID, Long]
    val lanes = mutable.HashMap.empty[(UUID, SegmentKind), Int]
    var priorSpan = Option.empty[(UUID, UUID)]
    var priorContext = Option.empty[UUID]
    val heads = mutable.HashMap.empty[UUID, SourceHead]
    val pointers = mutable.HashMap.empty[UUID, PublishedGeneration]
    val wanted = mutable.HashSet.empty[RevisionId]
    val revisions = mutable.HashMap.empty[RevisionId, Option[Key]]
    val blocked = mutable.HashSet.empty[Key]
    val firstBlock = mutable.HashMap.empty[(Key, ValueField), Option[Key]]
    var priorRevision = Option.empty[Key]
    var priorBlock = Option.empty[Key]
    var charged = 0L
    var directory = 0L
    def allocate(r: Record, bytes: Long): Unit = {
      charged += bytes
      need(charged <= MongoTransferPublicationCoreOrder.DirectoryBytes, r, Refusal.Limit)
    }
    def readback(r: Record, address: Key, locationBytes: Long): Unit = {
      directory += encodeKey(address).size + locationBytes
      need(directory <= MongoTransferPublicationCoreOrder.DirectoryBytes, r, Refusal.Limit)
    }
    def rememberBlocks(row: Record): Unit = if (hasBlocks(row)) {
      allocate(row, 32L + encodeKey(key(row)).size)
      blocked += key(row)
    }
    walk(view, Kind.Source, bounds) {
      case r: Record.Source => r.published.filter(_ => !r.tombstone).foreach { id =>
        allocate(r, 48L + utf8(r.owner).size)
        heads(r.session) = SourceHead(id, r.owner, stageBytes(r))
      }
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Generation, bounds) {
      case r: Record.Generation =>
        val pointed = heads.get(r.id.session).exists(_.id == r.id.id)
        need(r.retired || r.lineage.nonEmpty || pointed, r, Refusal.UnrepresentableStaging)
        if (pointed) {
          need(!r.retired, r, Refusal.InvalidRecord)
          pointers(r.id.session) = MongoTransferPublicationImportScope.pointer(r)
          wanted += RevisionId(r.id.session, r.revision)
        }
        val bson = encodeKey(key(r)).size + 48L
        allocate(r, bson)
        readback(r, key(r), 48L)
        r.lineage.foreach { l =>
          val v = Version(r.id.id, r.id.session, l.id, l.version, r.retired, l.parent)
          need(origins.put(r.id.id, v).isEmpty && byVersion.put(l.id -> l.version, v).isEmpty, r, Refusal.Duplicate)
        }
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Interval, bounds) {
      case r: Record.Interval =>
        MongoTransferPublicationImportCore.interval(r)
        val n = lanes.getOrElseUpdate(r.lineage -> r.segment, 0) + 1
        need(n <= MongoTransferPublicationCoreOrder.IntervalGroup, r, Refusal.Limit)
        lanes(r.lineage -> r.segment) = n
        allocate(r, encodeKey(key(r)).size + 48L)
        readback(r, key(r), 48L)
        val at = byVersion.getOrElse(r.lineage -> r.since.get, fail(r, Refusal.InvalidInterval))
        val root = byVersion.getOrElse(r.lineage -> 0, fail(r, Refusal.InvalidInterval))
        def owns(id: UUID): Boolean = origins.get(id).exists(v => !v.retired && v.lineage == r.lineage && v.number <= at.number && v.source == at.source)
        need(root.generation == r.lineage && root.source == at.source && !root.retired && !at.retired && owns(r.origin) && r.stagedBy.forall(owns) &&
          r.until.forall(u => byVersion.get(r.lineage -> u).exists(v => !v.retired && v.source == at.source)), r, Refusal.InvalidInterval)
        val bytes = bytesByParent.getOrElse(r.lineage, 0L) + stageBytes(r)
        need(bytes <= bounds.bytes, r, Refusal.Limit)
        bytesByParent(r.lineage) = bytes
        alive.getOrElseUpdate(r.lineage, mutable.ArrayBuffer.empty) += r
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Passage, bounds) {
      case r: Record.Passage =>
        readback(r, key(r), 40L)
        rememberBlocks(r)
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Span, bounds) {
      case r: Record.Span =>
        if (!priorSpan.contains(r.origin -> r.passage)) {
          readback(r, Key(Kind.Span, Vector(Part.Id(r.origin), Part.Id(r.passage), Part.Num(0L))), 4L)
          priorSpan = Some(r.origin -> r.passage)
        }
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Context, bounds) {
      case r: Record.Context =>
        if (!priorContext.contains(r.origin)) {
          readback(r, Key(Kind.Context, Vector(Part.Id(r.origin), Part.Num(0L))), 16L)
          priorContext = Some(r.origin)
        }
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Piece, bounds) {
      case r: Record.Piece => rememberBlocks(r)
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(view, Kind.Revision, bounds) {
      case r: Record.Revision =>
        if (wanted(r.id)) {
          allocate(r, 48L + priorRevision.iterator.map(encodeKey(_).size).sum)
          revisions(r.id) = priorRevision
        }
        rememberBlocks(r)
        priorRevision = Some(key(r))
      case other => fail(other, Refusal.InvalidRecord)
    } *> IO.defer {
      if (blocked.isEmpty) IO.unit else walk(view, Kind.ValueBlock, bounds) {
        case b: Record.ValueBlock =>
          if (b.offset == 0L && blocked(b.parent)) {
            allocate(b, 48L + priorBlock.iterator.map(encodeKey(_).size).sum)
            firstBlock(b.parent -> b.field) = priorBlock
          }
          priorBlock = Some(key(b))
        case other => fail(other, Refusal.InvalidRecord)
      }
    } *> IO {
      val grouped = alive.iterator.map((lineage, rows) => lineage -> rows.toVector).toMap
      grouped.valuesIterator.foreach(rows => checked(rows.head)(validateIntervals(rows)))
      // Validate the chain's actual consecutive predecessor, not UUID sort order.
      byVersion.valuesIterator.foreach { v =>
        val root = byVersion.get(v.lineage -> 0)
        val parent = if (v.number > 0) byVersion.get(v.lineage -> (v.number - 1)) else None
        val k = Key(Kind.Generation, Vector(Part.Id(v.source), Part.Id(v.generation)))
        MongoTransferPublicationCore.ensure(root.exists(r => r.generation == v.lineage && r.source == v.source && r.retired == v.retired) &&
          (if (v.number == 0) v.parent.isEmpty else parent.exists(p => v.parent.contains(p.generation) && p.source == v.source)),
          Refusal.InvalidInterval, Kind.Generation, Some(k))
        val own = grouped.getOrElse(v.lineage, Vector.empty).count(r => r.origin == v.generation && r.since.exists(_ <= v.number) && r.until.forall(_ > v.number))
        directory += 40L * own
        MongoTransferPublicationCore.ensure(directory <= MongoTransferPublicationCoreOrder.DirectoryBytes, Refusal.Limit, Kind.Generation, Some(k))
      }
      Intervals(grouped, bytesByParent.toMap, heads.toMap, pointers.toMap, revisions.toMap, firstBlock.toMap)
    }
  }
}
