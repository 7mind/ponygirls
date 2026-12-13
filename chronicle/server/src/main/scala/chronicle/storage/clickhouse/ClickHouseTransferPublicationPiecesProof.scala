package chronicle.storage.clickhouse

import chronicle.{SearchPolicy, Wire}
import chronicle.api.Chunk
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.math.Ordering.Implicits.*

private[clickhouse] object ClickHouseTransferPublicationPiecesProof {
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferPublicationPiecesRows as Rows

  val MaxPieces = 6
  val ParentRows = 128
  val BytesCap = 4L * BlockBytes
  val First = Key(Logical.Piece, Vector.empty)
  private val Zero = Position(0, 0L)
  private val Open = Position(Points.Open._1, Points.Open._2)

  final class Census(limit: Long) {
    private var retained = 0L
    private val counts = scala.collection.mutable.Map.empty[Logical, Int].withDefaultValue(0)
    def keep(r: Record): Unit = {
      val k = key(r)
      val n = counts(r.kind) + 1
      val max = r.kind match {
        case Logical.Piece => MaxPieces
        case Logical.PieceLink => MaxPieces + 1 // Read the first surplus linked address for a typed reverse-coverage refusal.
        case _ => ParentRows
      }
      check(k, n <= max, Refusal.Limit)
      val expanded = r match {
        case p: Record.Piece => Rows.weight(p) + p.legacySearch.fold(0L)(_ => Rows.weight(p))
        case _ => 0L
      }
      // Account for typed records, directory and sorted views, and both expanded/native encodings.
      val entryRoom = 768L
      val cost = entryRoom + encode(r).size.toLong * 2L + expanded * 3L
      check(k, cost <= BytesCap.min(limit) - retained, Refusal.Limit)
      retained += cost
      counts(r.kind) = n
    }
  }

  /** Work cap for the whole Generation sweep at empty child EOF. Charge canonical frames and
    * locators, but keep no generation or cut in the piece plan. */
  final class EmptyGenerationCensus(limit: Long) {
    private var room = BytesCap.min(limit)
    private var rows = 0

    def observe(row: Record): Unit = row match {
      case g: Record.Generation =>
        val k = key(g)
        check(k, rows < ParentRows, Refusal.Limit)
        val bytes = encode(g).size.toLong + encodeKey(k).size
        check(k, bytes <= room, Refusal.Limit)
        room -= bytes
        rows += 1
        // Retired pins need not have payload. Flat pins carry no count on the wire;
        // Core checks their own piece/link streams independently.
        check(k, g.retired || g.lineage.forall(_.pieces == 0L), Refusal.InvalidDensity)
      case other => refuse(key(other), Refusal.InvalidRecord)
    }
  }

  def binding(k: Key, chunk: Chunk, passage: Record.Passage, spans: Vector[Record.Span]): Int = {
    val source = chunk.spans.head
    val covering = spans.filter(s => s.passage == passage.id &&
      s.bytes.messageId == source.messageId && s.bytes.start <= source.start && source.end <= s.bytes.end)
    check(k, source.start >= 0 && source.end > source.start && covering.size == 1, Refusal.MissingLink)
    covering.head.bytes.position
  }

  final case class Parent(g: Record.Generation, source: Record.Source) {
    def owner = source.owner
    def session = g.id.session
    def origin = g.id.id
    def lineage = g.lineage.fold(origin)(_.id)
    def revision = RevisionId(session, g.revision)
  }
  def batch(p: Parent, ordinal: Int, stage: String, vectors: String): ponygirls.clickhouse.Row =
    BatchRow.row(StoredBatch(p.lineage, chronicle.GenerationRows.Kind.Piece, p.origin, ordinal, stage, vectors, (0, ordinal.toLong), (0, ordinal.toLong + 1L), 0, 1L))

  final class Directory(records: Vector[Record]) {
    private def index[A, K](rows: Vector[A])(address: A => K, at: A => Key): Map[K, A] = {
      val out = scala.collection.mutable.Map.empty[K, A]
      rows.foreach(r => check(at(r), out.put(address(r), r).isEmpty, Refusal.Duplicate))
      out.toMap
    }
    private val gens = records.collect { case g: Record.Generation => g }
    private val genById = index(gens)(_.id.id, key)
    private val sourceById = index(records.collect { case s: Record.Source => s })(_.session, key)
    private val revById = index(records.collect { case r: Record.Revision => r })(_.id, key)
    private val msgByKey = index(records.collect { case m: Record.Message => m })(m => (m.origin, m.position), key)
    private val spaces = index(records.collect { case s: Record.Space => s })(_.id, key)
    private val profiles = index(records.collect { case p: Record.Profile => p })(_.id, key)
    private val passages = index(records.collect { case p: Record.Passage => p })(p => (p.origin, p.position), key)
    private val spans = records.collect { case s: Record.Span => s }.groupBy(_.passage)
    private val pieces = records.collect { case p: Record.Piece => p }
    private val byOrdinal = index(pieces)(p => (p.id.origin, p.id.ordinal), key)
    private val byId = index(pieces)(p => (p.id.origin, p.id.id), key)
    private val links = index(records.collect { case l: Record.PieceLink => l })(l => (l.origin, l.id), key)
    private val intervals = records.collect { case i: Record.Interval => i }.groupBy(i => (i.lineage, i.segment))

    def parent(id: UUID, k: Key): Parent = {
      val g = genById.getOrElse(id, refuse(k, Refusal.MissingLink))
      // Frozen PostgreSQL excludes payload of explicitly retired generations, even before collector cleanup.
      check(k, !g.retired, Refusal.InvalidRecord)
      val s = sourceById.getOrElse(g.id.session, refuse(k, Refusal.MissingLink))
      check(k, !s.tombstone && s.revision >= g.revision, Refusal.MissingLink)
      Parent(g, s)
    }
    def revision(p: Parent, k: Key): Record.Revision = revById.getOrElse(p.revision, refuse(k, Refusal.MissingLink))
    def width(p: Parent, k: Key): Int = {
      val profile = profiles.getOrElse(p.g.profile, refuse(k, Refusal.MissingLink))
      spaces.getOrElse(profile.space, refuse(k, Refusal.MissingLink)).width
    }
    def link(p: Record.Piece): Record.PieceLink = links.getOrElse((p.id.origin, p.id.id), refuse(Rows.linkKey(p), Refusal.MissingLink))
    private def at(l: Record.PieceLink): Record.Passage = passages.getOrElse((l.origin, l.passageOrdinal), refuse(key(l), Refusal.MissingLink))
    def message(p: Record.Piece, l: Record.PieceLink, c: Chunk, g: Parent): Int = {
      val k = key(l)
      val pass = at(l)
      check(k, pass.spanCount > 0 && pass.spanCount <= ParentRows, Refusal.Limit)
      val candidates = spans.getOrElse(pass.id, Vector.empty)
      // A child can reauthor the passage (and a piece in it) without reauthoring its prefix spans.
      val resolved = g.g.lineage match {
        case None => candidates.filter(_.origin == g.origin)
        case Some(lineage) =>
          val ranges = active(g.g, lineage, SegmentKind.Span)
          candidates.filter { s =>
            val point = Position(pass.position, s.position)
            ranges.exists(i => s.origin == i.origin && point >= i.lo && point < i.hi)
          }
      }
      check(k, resolved.map(_.position).sorted == (0L until pass.spanCount).toVector, Refusal.MissingLink)
      val position = binding(k, c, pass, resolved)
      val r = revision(g, k)
      val in = msgByKey.getOrElse((r.origin, position), refuse(k, Refusal.MissingLink))
      val span = c.spans.head
      check(k, position >= 0 && position < r.messages && in.id == span.messageId, Refusal.MissingLink)
      in.message match {
        case Value.SemanticJson(j) =>
          val msg = checked(k, Refusal.InvalidBytes)(Wire.decode(chronicle.api.Message.codecJson, j))
          val bytes = utf8(msg.text)
          check(k, msg.id == in.id && span.end <= bytes.size && bytes.slice(span.start, span.end) == utf8(c.text), Refusal.MissingLink)
        case _ => refuse(k, Refusal.Limit)
      }
      position
    }

    private def active(g: Record.Generation, l: Lineage, lane: SegmentKind): Vector[Record.Interval] = {
      val ranges = intervals.getOrElse((l.id, lane), Vector.empty).filter(i => i.since.exists(_ <= l.version) && i.until.forall(_ > l.version)).sortBy(_.lo)
      var end = Zero
      ranges.foreach { i =>
        val author = genById.getOrElse(i.origin, refuse(key(i), Refusal.MissingLink))
        check(key(i), i.stagedBy.contains(i.origin) && author.id.session == g.id.session && !author.retired &&
          author.lineage.exists(a => a.id == l.id && i.since.exists(_ >= a.version)) && i.lo == end &&
          i.lo.major >= Zero.major && i.lo.minor >= Zero.minor && i.hi <= Open && i.lo < i.hi &&
          (lane == SegmentKind.Span || (i.lo.major == Zero.major && (i.hi.major == Zero.major || i.hi == Open))), Refusal.InvalidInterval)
        end = i.hi
      }
      check(Key(Logical.Interval, Vector(Part.Id(l.id))), end == Open, Refusal.InvalidInterval)
      ranges
    }

    def held(g: Record.Generation): Vector[Record.Piece] = g.lineage match {
      case None =>
        val own = pieces.filter(_.id.origin == g.id.id).sortBy(_.id.ordinal)
        check(key(g), own.indices.forall(i => own(i).id.ordinal == i), Refusal.InvalidDensity)
        own
      case Some(l) =>
        val k = Key(Logical.Generation, Vector(Part.Id(g.id.session), Part.Id(g.id.id)))
        val ranges = active(g, l, SegmentKind.Piece)
        val rows = pieces.filter(p => ranges.exists { r =>
          val point = Position(0, p.id.ordinal.toLong)
          p.id.origin == r.origin && point >= r.lo && point < r.hi
        }).sortBy(_.id.ordinal)
        check(k, l.pieces == rows.size && rows.indices.forall(i => rows(i).id.ordinal == i), Refusal.InvalidDensity)
        rows
    }

    def prove(): Unit = {
      pieces.foreach { p =>
        val k = key(p)
        parent(p.id.origin, k)
        check(k, p.id.ordinal >= 0 && p.id.ordinal < MaxPieces, Refusal.Limit)
        check(k, link(p).position == p.id.ordinal, Refusal.MissingLink)
      }
      links.values.foreach { l =>
        val p = byId.getOrElse((l.origin, l.id), refuse(key(l), Refusal.MissingLink))
        check(key(l), byOrdinal.get((l.origin, l.position)).contains(p), Refusal.MissingLink)
        at(l)
      }
      val named = gens.filterNot(_.retired).flatMap(held).map(_.id).toSet
      pieces.foreach(p => check(key(p), named(p.id), Refusal.MissingLink))
      sourceById.values.foreach { source => source.published.foreach { id =>
        val k = key(source)
        val g = parent(id, k)
        check(k, g.source == source, Refusal.MissingLink)
        held(g.g).foreach(p => check(key(p), p.vector != VectorBits.Absent, Refusal.MissingLink))
      }}
    }

    def scope(p: Parent): Option[PublishedScope] = p.source.published.map { id =>
      val current = parent(id, key(p.g))
      val r = revision(current, key(p.g))
      val j = r.envelope match { case Value.SemanticJson(j) => j; case _ => refuse(key(r), Refusal.Limit) }
      val request = ClickHouseTransferArchiveProducts.envelope(key(r), j)
      val metadata = request.metadata
      val sized = ClickHouseTransferRows.SizedStage
      val runs = held(current.g).map { q =>
        val at = q.id.ordinal.toLong
        PieceRun(sized, if (q.vector == VectorBits.Absent) "" else sized, at, at + 1L)
      }
      PublishedScope(current.owner, current.session, current.origin, current.g.revision, current.lineage,
        current.g.lineage.fold(0)(_.version), current.g.profile, current.g.format.exists(chronicle.GenerationRows.formats.contains),
        current.g.retired, RevRow.described(request), metadata.startedAt.flatMap(SearchPolicy.microsecond), metadata.project, metadata.gitBranch, runs)
    }
  }
}
