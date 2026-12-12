package chronicle.storage.mongodb

import chronicle.GenerationRows
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Run as _, *}
import java.nio.ByteBuffer
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit}

/** A second walk checks logical density at each published pin, not the physical suffix that happened to
  * be written by a particular origin. The continuation carries only a generation and logical coordinates. */
private[mongodb] object MongoTransferPublicationCoreCoverage {
  import MongoTransferPublicationCore.*
  import scala.math.Ordering.Implicits.*

  private final case class Progress(id: UUID, passage: Int, span: Long, contextRun: Int, context: Long)
  private val Size = 32 + 16 + 4 + 8 + 4 + 8
  private def encode(snapshot: Digest, p: Progress): Bytes = ByteBuffer.allocate(Size).put(snapshot.bytes.toArray)
    .putLong(p.id.getMostSignificantBits).putLong(p.id.getLeastSignificantBits).putInt(p.passage).putLong(p.span).putInt(p.contextRun).putLong(p.context).array().toVector
  private def decode(snapshot: Digest, bytes: Bytes): Progress = {
    ensure(bytes.size == Size && bytes.startsWith(snapshot.bytes), Refusal.InvalidCursor, Kind.Generation)
    val in = ByteBuffer.wrap(bytes.drop(32).toArray)
    val row = Progress(new UUID(in.getLong(), in.getLong()), in.getInt(), in.getLong(), in.getInt(), in.getLong())
    ensure(row.passage >= 0 && row.span >= 0 && row.contextRun >= 0 && row.context >= 0, Refusal.InvalidCursor, Kind.Generation)
    row
  }
  private def start(id: UUID): Progress = Progress(id, 0, 0L, 0, 0L)
  private def next(unit: ReadUnit, after: Option[UUID]): Option[Progress] =
    native(unit, GenerationDocs.collection, after.map(_.toString), 1, Some(ContentRows.only("_id")))
      .headOption.map(row => start(ContentRows.uuid(GenerationDocs.collection, "_id", row.getString("_id").getValue)))

  def step(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = checked(Kind.Generation) {
    witness(unit, at, Kind.Generation)
    if (after.isEmpty) noStage(unit)
    val position = after.map(decode(at.snapshot, _)).orElse(next(unit, None))
    position.flatMap { p =>
      val (gen, membership) = GenerationDocs.forSwitch(unit, p.id).getOrElse(refuse(Refusal.MissingLink, Kind.Generation))
      val gKey = Key(Kind.Generation, Vector(Part.Id(gen.source), Part.Id(gen.id)))
      ensure(gen.published, Refusal.UnrepresentableStaging, Kind.Generation, Some(gKey))
      val resolved = if (gen.flat) {
        ensure(gen.holds == Runs.root(gen.id), Refusal.InvalidInterval, Kind.Generation, Some(gKey))
        PublicationMembership.root(gen.id)
      } else membership.getOrElse(refuse(Refusal.InvalidInterval, Kind.Interval, Some(gKey)))
      // A retired pin keeps identity/membership, but does not promise that its old payload was not erased.
      val more = if (gen.retired) next(unit, Some(p.id))
      else if (p.passage < gen.passages) Some(passage(unit, gen, p, bounds))
      else {
        ensure(p.passage == gen.passages && p.span == 0L, Refusal.InvalidCursor, Kind.Generation, Some(gKey))
        val contexts = resolved.of(GenerationRows.Kind.Context)
        if (p.contextRun < contexts.size) Some(context(unit, contexts(p.contextRun).run, p, bounds))
        else {
          ensure(p.contextRun == contexts.size, Refusal.InvalidCursor, Kind.Context, Some(gKey))
          val atCut = GenerationDocs.cut(unit, gen.id).map(GenerationDocs.restored(_, gen.source, gen.id).context)
          ensure(atCut.forall(_ <= p.context), Refusal.InvalidDensity, Kind.Context, Some(gKey))
          next(unit, Some(p.id))
        }
      }
      more.map(encode(at.snapshot, _))
    }
  }

  private def passage(unit: ReadUnit, gen: StoredGeneration, p: Progress, bounds: Bounds): Progress = {
    val key = Key(Kind.Passage, Vector(Part.Id(gen.id), Part.Num(p.passage)))
    val owns = Runs.ordinals(gen.holds.passage, p.passage.toLong, p.passage.toLong + 1L)
    ensure(owns.size == 1, Refusal.InvalidDensity, Kind.Passage, Some(key))
    val doc = PassageDocs.collection.in(unit).get(PassageDocs.key(owns.head.origin, p.passage)).getOrElse(refuse(Refusal.InvalidDensity, Kind.Passage, Some(key)))
    val pass = PassageDocs.checked(doc).info
    val sKey = Key(Kind.Span, Vector(Part.Id(gen.id), Part.Id(pass.id), Part.Num(p.span)))
    ensure(p.span < pass.spanCount, Refusal.InvalidCursor, Kind.Span, Some(sKey))
    val until = p.span + math.min(bounds.records.toLong, pass.spanCount - p.span)
    val ranges = Runs.cut(gen.holds.span, (p.passage, p.span), (p.passage, until))
    var expected = p.span
    ranges.foreach { part =>
      ensure(part.lo._2 == expected, Refusal.InvalidDensity, Kind.Span, Some(sKey))
      val origin = PassageDocs.collection.in(unit).first(Query.id(PassageDocs.key(part.origin, p.passage)).projected(PassageDocs.identityFields))
      ensure(origin.exists(PassageDocs.identity(_) == pass.id), Refusal.MissingLink, Kind.Span, Some(sKey))
      val filter = ContentRows.between(SpanDocs.key(part.origin, p.passage, part.lo._2), SpanDocs.key(part.origin, p.passage, part.hi._2))
      val keys = SpanDocs.collection.in(unit).all(Query(filter).sorted(ContentRows.ascending).projected(ContentRows.only("_id")).limited(bounds.records))
      keys.foreach { found =>
        val at = SpanDocs.position(found)
        ensure(at.origin == part.origin && at.passage.contains(p.passage) && at.ordinal == expected, Refusal.InvalidDensity, Kind.Span, Some(sKey))
        expected += 1L
      }
      ensure(expected == part.hi._2, Refusal.InvalidDensity, Kind.Span, Some(sKey))
    }
    ensure(expected == until, Refusal.InvalidDensity, Kind.Span, Some(sKey))
    if (until == pass.spanCount) p.copy(passage = p.passage + 1, span = 0L) else p.copy(span = until)
  }

  private def context(unit: ReadUnit, run: Run, p: Progress, bounds: Bounds): Progress = {
    val key = Key(Kind.Context, Vector(Part.Id(p.id), Part.Num(p.context)))
    val start = math.max(run.lo._2, p.context)
    val filter = ContentRows.between(SpanDocs.contextKey(run.origin, start), SpanDocs.contextKey(run.origin, run.hi._2))
    val keys = SpanDocs.collection.in(unit).all(Query(filter).sorted(ContentRows.ascending).projected(ContentRows.only("_id")).limited(bounds.records))
    var expected = p.context
    keys.foreach { found =>
      val at = SpanDocs.position(found)
      ensure(at.origin == run.origin && at.passage.isEmpty && at.ordinal == expected, Refusal.InvalidDensity, Kind.Context, Some(key))
      expected += 1L
    }
    p.copy(context = expected, contextRun = if (keys.size < bounds.records || expected == run.hi._2) p.contextRun + 1 else p.contextRun)
  }
}
