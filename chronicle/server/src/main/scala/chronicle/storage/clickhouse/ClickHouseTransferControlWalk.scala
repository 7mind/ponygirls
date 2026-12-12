package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical,*}
import ponygirls.clickhouse.{KeyRange,ReadView,Row}

/** A bounded native prefix matters even for LIMIT 1: the snapshot range reads the rest of that prefix.
  * Follow the existing Copy sequence, never range the entire naming kind. A decimal bucket is at most
  * ten Copy units (so at most ten wire pages of frames). Empty buckets can yield a maintenance cursor. */
private[clickhouse] object ClickHouseTransferControlWalk {
  import ClickHouseTransferRows.{given,*}
  final case class Span(first: Long,last: Long)
  sealed trait Step
  final case class Found(row: Row) extends Step
  final case class Skipped(last: String) extends Step
  case object End extends Step
  def span(row: Row): Span = Span(row.columns.n1,row.columns.n2)
  private def sequence(n: String) = n.takeWhile(_ != '/').toLongOption.getOrElse(throw TransferFailure(Refusal.InvalidCursor))
  def next(v: ReadView,spans: Vector[Span],after: Option[String]): Step = {
    var reads = 0
    val ranges = spans.iterator.filter(s => after.forall(a => sequence(a) <= s.last))
    while (ranges.hasNext) {
      val s = ranges.next(); var lo = s.first.max(after.fold(0L)(sequence))
      while (lo <= s.last) {
        val first = slot(Sequence(lo)); val pfx = first.dropRight(1)
        val lower = Some(after.filter(_ >= first).getOrElse(first))
        val candidate = v.range(KeyRange(Named,pfx,lower,1,false)).headOption
        if (candidate.exists(n => sequence(n.key) <= s.last)) return Found(candidate.get)
        val through = (lo-lo%10+9).min(s.last); lo = through+1; reads += 1
        if (reads == 8 && (lo <= s.last || ranges.hasNext)) return Skipped(slot(Sequence(through))+"/~")
      }
    }
    End
  }
  def all(v: ReadView): Vector[Span] = v.getAll(Logical.values.toVector.map(k => KindSpan -> k.toString),Nil).rows.flatten.map(span)

  /** Seek an ordered kind in the existing journal by its logical page boundary, then under an exact
    * page/frame. Keys in one accepted naming proof are in wire order and bounded by one Copy. Exact
    * locators distinguish a live frame member from a sibling already consumed. No second order index. */
  def ordered(v: ReadView,kind: Logical,parts: Vector[Part],after: Option[Key],bounds: Bounds): Option[Row] = {
    import ClickHouseTransferStage.id
    val s = v.get(KindSpan,kind.toString).map(span); if (s.isEmpty) return None
    val stem = id(Key(kind,parts)); val lower = after.map(id).getOrElse(stem)
    var left = s.get.first; var right = s.get.last
    while (left < right) {
      val mid = left+(right-left)/2
      val rec = unpack[Receipt](lookup(v,Journal,slot(Sequence(mid))).body)
      val behind = rec.next.phase match {
        case Phase.Copy(k,Some(Cursor(_,_,CursorPosition.Keyset(last)))) if k == kind =>
          val hi = id(last); hi < lower || (after.nonEmpty && hi == lower)
        case _ => false
      }
      if (behind) left = mid+1 else right = mid
    }
    var name = Option.empty[String]; var inspected = 0
    val ranges = Vector(Span(left,s.get.last))
    while (inspected <= bounds.records) {
      next(v,ranges,name) match {
        case End => return None
        case Skipped(at) => name = Some(at)
        case Found(n) =>
          val proof = unpack[StageProof](n.body); check(proof.kind == kind && n.columns.s1 == proof.at.id && proof.keys.size == proof.frames.size,Refusal.InvalidBytes,Some(kind))
          val candidates = proof.keys.zipWithIndex.dropWhile((k,_) => k < lower || (after.nonEmpty && k == lower))
          val possible = candidates.takeWhile((k,_) => k == stem || k.startsWith(stem+"!"))
          val batches = ClickHouseTransferStage.keyPages(possible)(x => Index -> x._1).iterator
          while (batches.hasNext) {
            val page = batches.next(); val rows = v.getAll(page.map(x => Index -> x._1),Nil).rows
            val i = rows.indexWhere(_.nonEmpty)
            if (i >= 0) {
              val loc = rows(i).get; val ord = page(i)._2
              check(loc.columns.s1 == n.key && loc.columns.n1 == ord && loc.columns.s2 == proof.frames(ord).digest.hex,Refusal.InvalidBytes,Some(kind)); return Some(loc)
            }
          }
          if (candidates.size > possible.size) return None
          name = Some(n.key)
      }; inspected += 1
    }
    throw TransferFailure(Refusal.Limit,Some(kind),after.map(rangeOf))
  }
}
