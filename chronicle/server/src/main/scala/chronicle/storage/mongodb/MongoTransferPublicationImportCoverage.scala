package chronicle.storage.mongodb

import chronicle.GenerationRows
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Run as _, *}
import java.nio.ByteBuffer
import java.util.UUID

/** Same resolved coordinates used by the product, checked while all physical origins are still staged.
  * Continuations contain a generation key and positions, not membership or payload. */
private[mongodb] object MongoTransferPublicationImportCoverage {
  import MongoTransferKindSeam.StageView
  import MongoTransferPublicationImportValues.*
  import scala.math.Ordering.Implicits.*

  private final case class At(k: Key, passage: Int, span: Long, contextRun: Int, context: Long)
  val ContinuationBytes = 32 + 4 + 8 + 4 + 8
  private def token(at: At): Bytes = {
    val Vector(Part.Id(source), Part.Id(id)) = at.k.parts: @unchecked
    ByteBuffer.allocate(ContinuationBytes).putLong(source.getMostSignificantBits).putLong(source.getLeastSignificantBits)
      .putLong(id.getMostSignificantBits).putLong(id.getLeastSignificantBits).putInt(at.passage).putLong(at.span)
      .putInt(at.contextRun).putLong(at.context).array().toVector
  }
  private def position(bytes: Bytes): At = {
    MongoTransferPublicationCore.ensure(bytes.size == ContinuationBytes, Refusal.InvalidCursor, Kind.Generation)
    val in = ByteBuffer.wrap(bytes.toArray)
    val source = new UUID(in.getLong(), in.getLong()); val id = new UUID(in.getLong(), in.getLong())
    val at = At(Key(Kind.Generation, Vector(Part.Id(source), Part.Id(id))), in.getInt(), in.getLong(), in.getInt(), in.getLong())
    MongoTransferPublicationCore.ensure(at.passage >= 0 && at.span >= 0L && at.contextRun >= 0 && at.context >= 0L,
      Refusal.InvalidCursor, Kind.Generation, Some(at.k))
    at
  }

  def step(view: StageView, after: Option[Bytes], resolved: Record.Generation => PublicationMembership.Slice): Option[Bytes] = {
    def start(row: Record): At = At(key(row), 0, 0L, 0, 0L)
    def next(k: Option[Key]): Option[At] = view.next(Kind.Generation, Vector.empty, k).map(start)
    after.map(position).orElse(next(None)).flatMap { at =>
      val gen = view.get(Link.Exact(at.k)).collect { case r: Record.Generation => r }
        .getOrElse(MongoTransferPublicationCore.refuse(Refusal.MissingLink, Kind.Generation, Some(at.k)))
      val result = if (gen.retired) next(Some(at.k))
      else {
        val membership = resolved(gen)
        if (at.passage.toLong < gen.passageCount) Some(span(view, gen, membership.held, at))
        else {
          val runs = membership.of(GenerationRows.Kind.Context)
          if (at.contextRun < runs.size) Some(context(view, gen, runs(at.contextRun).run, at))
          else next(Some(at.k))
        }
      }
      result.map(token)
    }
  }

  private def owner(runs: Vector[Run], point: Points.Point, kind: Kind, gen: Record.Generation): UUID =
    runs.find(run => run.lo <= point && point < run.hi).map(_.origin)
      .getOrElse(MongoTransferPublicationCore.refuse(Refusal.InvalidDensity, kind, Some(Key(kind, Vector(Part.Id(gen.id.id))))))

  private def span(view: StageView, gen: Record.Generation, held: Held, at: At): At = {
    val pOrigin = owner(held.passage, (0, at.passage.toLong), Kind.Passage, gen)
    val passage = view.get(Link.PassageAt(pOrigin, at.passage)).collect { case p: Record.Passage => p }
      .getOrElse(MongoTransferPublicationCore.refuse(Refusal.InvalidDensity, Kind.Passage,
        Some(Key(Kind.Passage, Vector(Part.Id(pOrigin), Part.Num(at.passage))))))
    val sOrigin = owner(held.span, (at.passage, at.span), Kind.Span, gen)
    val k = Key(Kind.Span, Vector(Part.Id(sOrigin), Part.Id(passage.id), Part.Num(at.span)))
    MongoTransferPublicationCore.ensure(view.get(Link.Exact(k)).nonEmpty, Refusal.InvalidDensity, Kind.Span, Some(k))
    if (at.span + 1 == passage.spanCount) at.copy(passage = at.passage + 1, span = 0L) else at.copy(span = at.span + 1L)
  }

  private def context(view: StageView, gen: Record.Generation, run: Run, at: At): At = {
    val start = if (run.lo._1 == 0) math.max(run.lo._2, at.context) else at.context
    val end = Option.when(run.hi._1 == 0)(run.hi._2)
    if (run.lo._1 > 0 || end.exists(_ <= start)) at.copy(contextRun = at.contextRun + 1)
    else {
      val prefix = Vector(Part.Id(run.origin))
      val prev = Option.when(start > 0L)(Key(Kind.Context, prefix :+ Part.Num(start - 1L)))
      view.next(Kind.Context, prefix, prev).collect { case r: Record.Context if end.forall(r.position < _) => r } match {
        case None => at.copy(contextRun = at.contextRun + 1)
        case Some(r) =>
          need(r.position == at.context, r, Refusal.InvalidDensity)
          at.copy(context = at.context + 1L)
      }
    }
  }
}
