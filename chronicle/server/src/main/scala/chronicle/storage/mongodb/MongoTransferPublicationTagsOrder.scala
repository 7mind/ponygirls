package chronicle.storage.mongodb

import chronicle.GenerationRows
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Run as _, *}
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoStore, Query, ReadUnit, Stored}
import scala.collection.mutable
import scala.util.control.NonFatal

/** Preparation follows generation parents and native prefixes. The reverse sweep instead starts from
  * the physical child collections, so a failed parent selector cannot hide its children's work. */
private[mongodb] final class MongoTransferPublicationTagsOrder(at: ExportWitness.Target, directoryLimit: Long) {
  import MongoTransferPublicationTags.*
  import MongoTransferPublicationTagsOrder.*
  import MongoTransferPublicationCore.{ensure, refuse, witness}

  private enum Phase { case Stages, Left, Parents, Passages, Pieces, Counts, Deltas, Done }
  private var phase = Phase.Stages
  private var last = Option.empty[String]
  private var generation = Option.empty[Parent]
  private var parentLast = Option.empty[String]
  private var parentRows = 0L
  private var publication = emptyGroups
  private var lineage = emptyGroups
  private val parents = mutable.HashMap.empty[UUID, Parent]
  private val stages = mutable.HashMap.empty[UUID, UUID]
  private var charged = 0L
  private var failed = false

  def bytes: Long = charged
  private def charge(kind: Kind, id: UUID, amount: Long): Unit =
    charged = admitDirectory(charged, amount, directoryLimit, kind, id)
  private def add(kind: Kind, id: UUID, tag: String): Unit = {
    val groups = if (kind == Kind.PublicationTag) publication else lineage
    val group = groups.getOrElse(id, emptyGroup)
    if (!group(tag)) {
      check(TagCounts.valid(tag), Refusal.InvalidRecord, kind, id)
      check(group.size < GroupRows, Refusal.Limit, kind, id)
      charge(kind, id, keyBytes(tag))
      val next = groups.updated(id, group + tag)
      if (kind == Kind.PublicationTag) publication = next else lineage = next
    } else if (kind == Kind.LineageTag) refuse(Refusal.Duplicate, kind, Some(parentKey(kind, id)))
  }
  private def next(of: Phase): Unit = { phase = of; last = None; parentRows = 0L }
  private def recordStage(id: UUID, source: UUID): Unit = stages.get(id) match {
    case Some(other) => check(other == source, Refusal.InvalidRecord, Kind.TagDelta, id)
    case None => charge(Kind.TagDelta, id, ParentBytes); stages(id) = source
  }
  private def keep(parent: Parent): Unit = {
    charge(Kind.PublicationTag, parent.id, parentBytes(parent.pieces.size, parent.passages.size))
    parents(parent.id) = parent
  }

  def step(unit: ReadUnit, expected: ExportWitness.Target, bounds: Bounds): Boolean = {
    val kind = phase match {
      case Phase.Stages | Phase.Left | Phase.Deltas => Kind.TagDelta
      case Phase.Counts => Kind.LineageTag
      case _ => Kind.PublicationTag
    }
    witness(unit, expected, kind)
    ensure(!failed, Refusal.NotReady, kind)
    ensure(expected.snapshot == at.snapshot, Refusal.TargetChanged, kind)
    try {
      phase match {
        case Phase.Stages =>
          val collection = StagedDocs.collection
          val batch = slice(unit, collection, last, None, bounds, kind, _ => true) { (_, doc) =>
            val row = Stored(collection.name, doc.get)
            val id = native(kind, None)(PublicationRows.id(collection, row, "generation"))
            native(kind, Some(id)) {
              check(PublicationRows.idOption(collection, row, "lineage").nonEmpty, Refusal.UnrepresentableStaging, kind, id)
              check(!stages.contains(id), Refusal.Duplicate, kind, id)
              recordStage(id, PublicationRows.id(collection, row, "source"))
            }
          }
          last = batch.last
          if (!batch.more) next(Phase.Left)
        case Phase.Left =>
          val batch = slice(unit, Leftovers.collection, last, None, bounds, kind, _ => true) { (_, doc) =>
            native(kind, None)(Leftovers.entry(doc.get)) match { case Leftover.Staged(source, id) => recordStage(id, source); case _ => () }
          }
          last = batch.last
          if (!batch.more) next(Phase.Parents)
        case Phase.Parents =>
          val collection = GenerationDocs.collection
          if (parentLast.isEmpty) stringTail(unit, collection, kind)
          sized(unit, collection, filter(parentLast, None), 1, kind, None).headOption match {
            case None => next(Phase.Deltas)
            case Some(row) =>
              val id = row.parent
              val doc = new Budget(PreparationBytes).take(unit, collection, row, kind, id)
              val gen = native(kind, Some(id))(GenerationDocs.generation(doc))
              val source = Sources.get(unit, gen.source).getOrElse(refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
              val staged = stages.get(id)
              check(staged.fold(gen.published)(_ == gen.source && !gen.published), Refusal.UnrepresentableStaging, kind, id)
              val retained = gen.published && !gen.retired && !source.tombstone
              val overrideTags = native(kind, Some(id))(GenerationDocs.publicationTags(doc))
              val p = Parent(gen, retained, overrideTags.nonEmpty)
              keep(p)
              overrideTags.filter(_ => retained).foreach(_.foreach(add(kind, id, _)))
              generation = Some(p)
              parentLast = Some(row.id)
              if (p.retained) next(if (p.overridden) Phase.Counts else Phase.Passages)
          }
        case Phase.Passages | Phase.Pieces =>
          val p = generation.get
          val passage = phase == Phase.Passages
          val collection = if (passage) PassageDocs.collection else PieceDocs.collection
          val batch = slice(unit, collection, last, Some(p.id), bounds, kind, _ => true) { (id, doc) =>
            native(kind, Some(p.id))(ownTags(p, collection, doc.get)).foreach(add(kind, id, _))
          }
          last = batch.last
          parentRows += batch.rows
          if (!batch.more) {
            val own = if (passage) p.passages else p.pieces
            check(parentRows == own.iterator.map((lo, hi) => hi.toLong - lo).sum, Refusal.InvalidDensity, kind, p.id)
            next(if (passage && p.parentless) Phase.Pieces else Phase.Counts)
          }
        case Phase.Counts =>
          val p = generation.get
          if (p.root) {
            val counted = TagCounts.counts
            val batch = slice(unit, counted.collection, last, Some(p.id), bounds, kind, _ => true) { (id, doc) =>
              val (tag, _) = native(kind, Some(id))(counted.checked(id, doc.get))
              add(kind, id, tag)
            }
            last = batch.last
            if (!batch.more) next(Phase.Parents)
          } else next(Phase.Parents)
        case Phase.Deltas =>
          val counted = TagCounts.deltas
          val batch = slice(unit, counted.collection, last, None, bounds, kind, _ => true) { (id, doc) =>
            delta(id, doc.get, parents.get(id), stages.contains(id))
          }
          last = batch.last
          if (!batch.more) next(Phase.Done)
        case Phase.Done => ()
      }
      phase == Phase.Done
    } catch { case NonFatal(error) => failed = true; throw error }
  }

  def result(): Result = {
    ensure(phase == Phase.Done && !failed, Refusal.NotReady, Kind.PublicationTag)
    new Result(at.snapshot, publication, lineage, parents, stages)
  }
}

private[mongodb] object MongoTransferPublicationTagsOrder {
  import MongoTransferPublicationTags.*
  import MongoTransferPublicationCore.{ensure, refuse, witness as checkWitness}

  val DirectoryBytes: Long = 512L * 1024 * 1024
  private val PreparationBytes = MongoStore.DocumentBytes.toLong
  private val KeyBytes = 160L
  private val ParentBytes = 256L
  private val RunBytes = 40L
  def keyBytes(tag: String): Long = KeyBytes + utf8(tag).size + tag.length.toLong * 2L
  def parentBytes(pieceRuns: Int, passageRuns: Int): Long = ParentBytes + RunBytes * (pieceRuns.toLong + passageRuns)
  def admitDirectory(used: Long, adding: Long, ceiling: Long, kind: Kind, id: UUID): Long = {
    check(used >= 0L && adding >= 0L && adding <= math.min(ceiling, DirectoryBytes) - used, Refusal.Limit, kind, id)
    used + adding
  }

  private final case class Parent(id: UUID, source: UUID, revision: Int, lineage: UUID, version: Option[Int], retained: Boolean,
    flat: Boolean, parentless: Boolean, overridden: Boolean, pieces: Vector[(Int, Int)], passages: Vector[(Int, Int)]) {
    def root: Boolean = version.contains(0) && parentless && lineage == id
  }
  private object Parent {
    def apply(gen: StoredGeneration, retained: Boolean, overrideTags: Boolean): Parent = {
      def own(lane: GenerationRows.Kind, limit: Int): Vector[(Int, Int)] = gen.held.toVector.flatMap(_.of(lane).collect {
        case run if run.origin == gen.id => math.min(limit.toLong, run.lo._2).toInt -> math.min(limit.toLong, run.hi._2).toInt
      })
      Parent(gen.id, gen.source, gen.revision, gen.lineage, gen.version, retained, gen.flat, gen.parent.isEmpty, overrideTags,
        own(GenerationRows.Kind.Piece, gen.pieces), own(GenerationRows.Kind.Passage, gen.passages))
    }
  }

  private def ownTags(parent: Parent, collection: Collection, doc: BsonDocument): List[String] = {
    val stored = Stored(collection.name, doc)
    val ordinal = PublicationRows.ordinal(collection, stored.id, 2)
    val passage = collection == PassageDocs.collection
    val runs = if (passage) parent.passages else parent.pieces
    var lo = 0
    var hi = runs.size
    while (lo < hi) {
      val mid = (lo + hi) >>> 1
      if (runs(mid)._2 <= ordinal) lo = mid + 1 else hi = mid
    }
    check(lo < runs.size && runs(lo)._1 <= ordinal, Refusal.InvalidInterval, Kind.PublicationTag, parent.id)
    if (passage) PassageDocs.checked(doc).info.tags else {
      val piece = PieceDocs.chunk(stored)
      check(piece.sessionId == parent.source, Refusal.InvalidRecord, Kind.PublicationTag, parent.id)
      piece.tags
    }
  }

  private final case class Batch(last: Option[String], rows: Int, more: Boolean)
  private def slice(unit: ReadUnit, collection: Collection, after: Option[String], prefix: Option[UUID], bounds: Bounds, kind: Kind,
    fetch: UUID => Boolean)(consume: (UUID, Option[BsonDocument]) => Unit): Batch = {
    if (after.isEmpty && prefix.isEmpty) stringTail(unit, collection, kind)
    val candidates = sized(unit, collection, filter(after, prefix), bounds.records + 1, kind, prefix)
    val planned = Vector.newBuilder[(UUID, String, Boolean)]
    var bytes = 0L
    var i = 0
    var cut = false
    while (!cut && i < math.min(candidates.size, bounds.records)) {
      val row = candidates(i)
      val id = row.parent
      val wanted = fetch(id)
      if (wanted && row.bytes > PreparationBytes - bytes) {
        check(i > 0, Refusal.Limit, kind, id)
        cut = true
      } else {
        if (wanted) bytes += row.bytes
        planned += ((id, row.id, wanted))
        i += 1
      }
    }
    val batch = planned.result()
    val addresses = batch.collect { case (_, id, true) => id }
    val documents = if (addresses.isEmpty) Map.empty[String, BsonDocument] else {
      val query = Query(Filters.in("_id", addresses*)).limited(addresses.size)
      val payload = if (collection == StagedDocs.collection) query.projected(ContentRows.only("generation", "source", "lineage"))
        else if (collection == GenerationDocs.collection) query.projected(GenerationDocs.membershipFields)
        else query
      collection.in(unit).all(payload).map(doc => Stored(collection.name, doc).id -> doc).toMap
    }
    batch.foreach { (id, address, wanted) =>
      val doc = documents.get(address)
      check(doc.nonEmpty == wanted, Refusal.MissingLink, kind, id)
      consume(id, doc)
    }
    Batch(candidates.lift(i - 1).map(_.id).orElse(after), i, i < candidates.size)
  }

  private def delta(id: UUID, doc: BsonDocument, parent: Option[Parent], stage: Boolean): Unit = {
    val kind = Kind.TagDelta
    check(stage && parent.forall(p => !p.retained), Refusal.MissingLink, kind, id)
    native(kind, Some(id))(TagCounts.deltas.checked(id, doc))
    ()
  }

  private enum Census(val kind: Kind, val collection: Collection) {
    case Generations extends Census(Kind.PublicationTag, GenerationDocs.collection)
    case Passages extends Census(Kind.PublicationTag, PassageDocs.collection)
    case Pieces extends Census(Kind.PublicationTag, PieceDocs.collection)
    case Counts extends Census(Kind.LineageTag, TagCounts.counts.collection)
    case Deltas extends Census(Kind.TagDelta, TagCounts.deltas.collection)
    case Scopes extends Census(Kind.PublicationTag, Published.collection)
    case SourceRows extends Census(Kind.PublicationTag, Sources.collection)
  }

  final class Result private[MongoTransferPublicationTagsOrder](snapshot: Digest, publication: Groups, lineage: Groups,
    parents: collection.Map[UUID, Parent], stages: collection.Map[UUID, UUID]) {
    def witness(unit: ReadUnit, at: ExportWitness.Target, kind: Kind): Unit = {
      checkWitness(unit, at, kind)
      ensure(snapshot == at.snapshot, Refusal.TargetChanged, kind)
    }
    def keys(kind: Kind): Groups = kind match {
      case Kind.PublicationTag => publication
      case Kind.LineageTag => lineage
      // Preparation has classified every delta as a native staging row that kind 40 will not expose.
      case Kind.TagDelta => emptyGroups
      case _ => refuse(Refusal.InvalidRecord, kind)
    }
    private def continuation(at: ExportWitness.Target, phase: Census, last: Option[String]): Bytes =
      utf8(encodeCursor(Cursor(Kind.PublicationTag, at.snapshot, CursorPosition.Keyset(tagKey(Kind.PublicationTag,
        new UUID(0L, phase.ordinal.toLong), last.getOrElse(""))))))

    def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, preparedTags: Groups): Option[Bytes] = {
      witness(unit, at, Kind.PublicationTag)
      val (phase, last) = after.fold(Census.Generations -> Option.empty[String]) { raw =>
        val cursor = decodeCursor(new String(raw.toArray, UTF_8))
        cursor.check(Kind.PublicationTag, snapshot)
        cursor.position match {
          case CursorPosition.Keyset(Key(_, Vector(Part.Id(id), Part.Text(last)))) if id.getMostSignificantBits == 0L &&
            id.getLeastSignificantBits >= 0L && id.getLeastSignificantBits < Census.values.length =>
            Census.fromOrdinal(id.getLeastSignificantBits.toInt) -> Option.when(last.nonEmpty)(last)
          case _ => refuse(Refusal.InvalidCursor, Kind.PublicationTag)
        }
      }
      val kind = phase.kind
      val collection = phase.collection
      last.foreach { cursor =>
        val id = try physicalParent(collection, cursor) catch { case _: ponygirls.mongodb.MongoFailure => refuse(Refusal.InvalidCursor, kind) }
        check(collection.in(unit).first(Query.id(cursor).projected(ContentRows.keyAlone)).nonEmpty, Refusal.InvalidCursor, kind, id)
      }
      val batch = phase match {
        case Census.Generations =>
          slice(unit, collection, last, None, bounds, kind, _ => true) { (id, raw) =>
            val exact = native(kind, Some(id))(GenerationDocs.publicationTags(raw.get))
            val p = parents.getOrElse(id, refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
            check(p.overridden == exact.isDefined, Refusal.ManifestMismatch, kind, id)
            exact.filter(_ => p.retained).foreach { tags =>
              check(preparedTags.getOrElse(id, emptyGroup).iterator.sameElements(tags), Refusal.ManifestMismatch, kind, id)
            }
          }
        case Census.Pieces | Census.Passages =>
          val isPassage = phase == Census.Passages
          def reads(id: UUID): Boolean = parents.get(id).exists(p => p.retained && !p.overridden && (isPassage || p.parentless))
          slice(unit, collection, last, None, bounds, kind, reads) { (id, raw) =>
            check(parents.contains(id) || stages.contains(id), Refusal.MissingLink, kind, id)
            raw.foreach { doc =>
              val seen = native(kind, Some(id))(ownTags(parents(id), collection, doc))
              check(seen.forall(tag => preparedTags.get(id).exists(_(tag))), Refusal.ManifestMismatch, kind, id)
            }
          }
        case Census.Counts =>
          val counted = TagCounts.counts
          slice(unit, counted.collection, last, None, bounds, kind, _ => true) { (id, doc) =>
            val parent = parents.getOrElse(id, refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
            check(parent.root, Refusal.InvalidRecord, kind, id)
            val (tag, _) = native(kind, Some(id))(counted.checked(id, doc.get))
            if (parent.retained) check(lineage.get(id).exists(_(tag)), Refusal.ManifestMismatch, kind, id)
          }
        case Census.Deltas =>
          val counted = TagCounts.deltas
          slice(unit, counted.collection, last, None, bounds, kind, _ => true) { (id, doc) =>
            delta(id, doc.get, parents.get(id), stages.contains(id))
          }
        case Census.Scopes | Census.SourceRows =>
          val scopes = phase == Census.Scopes
          // A scope also needs its revision envelope. Bound that second whole document separately.
          val ask = if (scopes) Bounds(1, bounds.bytes) else bounds
          slice(unit, collection, last, None, ask, kind, _ => true) { (id, doc) =>
            if (scopes) checkScope(unit, native(kind, Some(id))(Published.scope(doc.get)), preparedTags) else {
              val source = native(kind, Some(id))(Sources.source(doc.get))
              source.published.filter(_ => !source.tombstone).foreach(point =>
                check(Published.collection.in(unit).first(ponygirls.mongodb.Query.id(id.toString).projected(ContentRows.keyAlone)).nonEmpty,
                  Refusal.MissingLink, kind, point.generation))
            }
          }
      }
      if (batch.more) Some(continuation(at, phase, batch.last))
      else Census.values.lift(phase.ordinal + 1).map(continuation(at, _, None))
    }

    private def checkScope(unit: ReadUnit, scope: PublishedScope, preparedTags: Groups): Unit = {
      val kind = Kind.PublicationTag
      val id = scope.generation
      val p = parents.getOrElse(id, refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
      val source = Sources.get(unit, p.source).getOrElse(refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
      val matches = source.published.exists {
        case PublishedGeneration.Flat(g, r) => p.flat && g == id && r == p.revision
        case PublishedGeneration.Lineage(g, r, l, v) => g == id && r == p.revision && l == p.lineage && p.version.contains(v)
      }
      check(p.source == scope.source && p.revision == scope.revision && p.lineage == scope.lineage &&
        p.version.getOrElse(0) == scope.version && scope.owner == source.owner && p.retained && matches, Refusal.InvalidRecord, kind, id)
      val generated = if (p.flat) preparedTags.get(id) else lineage.get(p.lineage)
      val revisions = Revisions.collection
      val address = Revisions.key(p.source, p.revision)
      val located = sized(unit, revisions, Filters.eq("_id", address), 1, kind, Some(id)).headOption
        .getOrElse(refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
      val revision = native(kind, Some(id))(Revisions.described(new Budget(PreparationBytes).take(unit, revisions, located, kind, id)))
      val (own, metadata) = Published.tagged(generated.getOrElse(emptyGroup), revision.request.metadata.tags)
      check(scope.generated == own && scope.metadata == metadata, Refusal.ManifestMismatch,
        if (p.flat) Kind.PublicationTag else Kind.LineageTag, if (p.flat) id else p.lineage)
    }
  }
}
