package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.collection.mutable

/** Handoff to B's frozen-closure pass. The caller streams every source and generation, then the
  * canonical interval groups; it has not reserved a target. B owns the archive-wide exact joins
  * (jobs, revisions, other families' payload), file-placement check and seal comparison. */
private[clickhouse] final class ClickHouseTransferPublicationCorePreflight private (placement: Placement, limits: ClickHouseTransferPublicationCore.Limits,
    parents: Option[ClickHouseTransferArchiveParents]) {
  def this(placement: Placement, limits: ClickHouseTransferPublicationCore.Limits) = this(placement, limits, None)
  import ClickHouseTransferPublicationCoreIntervals as Intervals
  import ClickHouseTransferPublicationCoreValues.*
  parents.fold(effectivePlacement(placement))(filesPlacement(placement, _))
  private val pins = mutable.Map.empty[UUID,Intervals.Pin]
  private val pointers = mutable.Map.empty[UUID,(Int,Option[UUID],Boolean)]
  private var locators = 0L
  private var closed = Option.empty[Intervals.Pins]
  private val groups = mutable.Set.empty[(UUID,SegmentKind)]
  private val amounts = mutable.Map.empty[Kind,Long]
  private def hold(k: Key,count: Int): Unit = {
    locators += count
    need(locators <= limits.locators && locators * ClickHouseTransferPublicationCore.AddressCharge <= limits.locatorBytes,k,Refusal.Limit)
  }
  private val counts = mutable.Map.empty[Kind,Long]
  /** Charge the admitted product rows ALONE. The target's own physical caps include stale
    * row versions and granules; on a fresh import B must also charge its actual page plan. */
  private def physical(t: Kind, k: Key, n: Long): Unit = {
    val bytes = Math.addExact(amounts.getOrElse(t,0L),n); need(bytes <= limits.scan.physicalBytes,k,Refusal.Limit); amounts(t)=bytes
  }
  private def count(t: Kind,k: Key,n: Int): Unit = {
    val next = counts.getOrElse(t,0L)+n; need(next <= limits.scan.physicalRows,k,Refusal.Limit); counts(t)=next
  }
  def source(s: Record.Source): Unit = {
    val k=key(s); need(closed.isEmpty && !pointers.contains(s.session),k,Refusal.Duplicate)
    hold(k,1); count(SrcRow.kind,k,1); pointers(s.session)=(s.revision,s.published,s.tombstone)
    need(!s.tombstone || s.published.isEmpty,k,Refusal.InvalidRecord)
  }
  def stage(s: Record.StagedGeneration): Nothing = admitStage(s)
  def generation(a: Admitted): Unit = {
    val g=a.generation; val p=Intervals.Pin.native(g,g.retired); val k=p.key
    need(closed.isEmpty && !pins.contains(g.id),k,Refusal.Duplicate)
    need(a.pageRenderBytes <= limits.renderBytes,k,Refusal.Limit)
    need(!g.flat || g.pieces <= limits.flatPieces,k,Refusal.Limit)
    hold(k,a.rows.size); pins(g.id)=p
    a.rows.foreach { r => val t=if (r.kind == GenRow.kind.name) GenRow.kind else LVerRow.kind; count(t,k,1); physical(t,k,Measure.of(r)) }
    requireLiveSource(k, g.revision, pointers.get(g.source).map((head, _, tombstone) => head -> tombstone))
    if (pointers(g.source)._2.contains(g.id)) frozenHead(p.id,g.retired)
  }
  def closeIdentities(): Unit = {
    val all = Intervals.Pins(pins.valuesIterator.toVector)
    all.byId.valuesIterator.foreach(p => need(pointers.get(p.id.session).exists(!_._3),p.key,Refusal.MissingLink))
    pointers.foreach { case (source,(_,id,_)) => id.foreach { gen =>
      need(all.byId.get(gen).exists(_.id.session == source),Key(Logical.Source,Vector(Part.Id(source))),Refusal.MissingLink)
      val p=all.byId(gen); frozenHead(p.id,p.retired)
    }}; closed=Some(all)
  }
  def intervals(line: UUID,lane: SegmentKind,input: Iterator[Record.Interval]): Intervals.Group = {
    val k=Intervals.groupKey(line,lane); val ids=closed.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind),Some(rangeOf(k))))
    need(groups.size < limits.scan.groups,k,Refusal.Limit); need(groups.add(line->lane),k,Refusal.Duplicate); hold(k,1)
    val rows=Vector.newBuilder[Record.Interval]; var count=0; var bytes=0L
    input.foreach { r => need(count < limits.scan.groupRows,k,Refusal.Limit); val native=Intervals.intervalRow(r)
      bytes += Measure.of(native); need(bytes <= limits.scan.groupBytes,k,Refusal.Limit); rows+=r; count+=1 }
    this.count(LSegRow.kind,k,count); physical(LSegRow.kind,k,bytes)
    Intervals.admitIntervals(line,lane,rows.result(),ids,limits.scan.groupRows,native=false)
  }
  def finish(): Unit = {
    val ids=closed.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(Logical.Generation)))
    ids.lines.foreach { (line,ps) => if(ps.exists(!_.retired)) SegmentKind.values.foreach { lane =>
      need(groups(line->lane),Intervals.groupKey(line,lane),Refusal.MissingLink) } }
  }
}

private[clickhouse] object ClickHouseTransferPublicationCorePreflight {
  /** The Files entrance: the census of a directory reservation, with the parents built for exactly it. */
  def files(placement: Placement, limits: ClickHouseTransferPublicationCore.Limits, parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationCorePreflight =
    new ClickHouseTransferPublicationCorePreflight(placement, limits, Some(parents))
}
