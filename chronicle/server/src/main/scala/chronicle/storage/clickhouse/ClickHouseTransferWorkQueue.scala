package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Row}

/** Unwired WORK-A reader. Control supplies the raw, checked engine snapshot (not the serving
  * LiveSources filter), checks the reservation/database/commit id, and owns every promotion. */
private[clickhouse] object ClickHouseTransferWorkQueue extends ClickHouseTransferWorkQueueCodec {
  import ChronicleKinds.{Job,JobBy,JobSrc,JobKey,JobQ,Collector,Src,SrcBy,Source,Rev,Tombstone,PurgeQ,User}
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferWorkQueueScan as scan
  export scan.{CollectorOrderCost, admitOrder, jobsCensus}

  private def fixed(v: ReadView, at: ExportWitness.Target): Unit = {
    if (v.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
    if (at.reservation.placement != Placement.Store) throw TransferFailure(Refusal.Placement)
  }
  /** The Files entrances: a directory reservation and the parents built for exactly it; nothing else gets in. */
  private def fixedFiles(v: ReadView, at: ExportWitness.Target, parents: ClickHouseTransferArchiveParents): Unit = {
    if (v.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
    ClickHouseTransferUploadsChecks.filesScope(at.reservation.placement, parents, None, None)
  }
  private def jobId(id: UUID): Key = Key(Logical.Job, Vector(Component.Id(id)))
  private def keyOf(native: String): Key = checked(scan.focus(Job),Refusal.InvalidRecord)(jobId(Stored.id(Job,native)))
  private def required(v: ReadView,k: Key,t: Kind,native: String): Row = scan.row(v,k,t,native).getOrElse(refuse(k,Refusal.MissingLink))
  private def purging(v: ReadView,k: Key,j: StoredJob): Boolean = {
    val source = Src.key(j.source)
    val ticket = scan.row(v,k,PurgeQ,source)
    ticket.exists(r => r.body == j.owner && r.columns.s1.nonEmpty &&
      scan.row(v,k,Tombstone,source).exists(_.body == j.owner) && !scan.exists(v,k,SrcBy.name,SrcBy.key(j.owner,j.source)) &&
      scan.row(v,k,Source,SourceRow.key(j.owner,r.columns.s1)).exists(_.body == source))
  }
  /** Validate all projections against the canonical job, by exact native keys. An unfinished purge
    * erases JobKey first, then JobQ/JobBy/Job and finally JobSrc. Only missing rows in this order
    * can be excused by the matching purge ticket and permanent tombstone. */
  private def inspect(v: ReadView,k: Key,j: StoredJob,files: Option[ClickHouseTransferArchiveParents]): Option[Record.Job] = {
    check(k,j.id == k.parts.head.asInstanceOf[Component.Id].value)
    check(k, Keys.fits(j.owner) && Keys.fits(j.profile) && j.revision > 0)
    val live = scan.row(v,k,Src,Src.key(j.source))
    val absent = live.isEmpty
    if (absent) check(k,purging(v,k,j),Refusal.MissingLink) else {
      val source = checked(k,Refusal.InvalidRecord)(SrcRow.value(live.get))
      check(k,source.owner == j.owner && !source.tombstone && source.head >= j.revision && source.id == j.source && SrcRow.row(source) == live.get,Refusal.MissingLink)
      check(k,Keys.fits(source.key) && scan.row(v,k,Source,SourceRow.key(source.owner,source.key)).contains(SourceRow.row(source.owner,source.key,j.source)),Refusal.MissingLink)
      val head=required(v,k,SrcBy,SrcBy.key(source.owner,source.id))
      val description=checked(k,Refusal.InvalidRecord)(SrcByRow.value(head))
      check(k,description.revision == source.head && head == SrcByRow.row(description),Refusal.MissingLink)
      // A revision is immutable and keyed by its source and revision, not by the current target.
      // Need only its checked extent here, never a (possibly enormous) ingest envelope.
      val rev=Rev.key(j.source,j.revision)
      val extent=scan.select(v,k,Rev,List(rev),"SELECT if(length(s1)=36,s1,'') AS epoch,if(length(s2)<=10,s2,'') AS segments,n1 FROM items WHERE key={wanted:String}",
        List("wanted" -> Parameter.Text(rev)))(r => checked(k,Refusal.InvalidRecord)(RevRow.extent(rev,r.text("epoch"),r.text("segments"),r.whole("n1")))).headOption
      check(k,extent.exists(_.source == source.id),Refusal.MissingLink)
      // A directory archive: the revision the job names is also the one its Files parent says it is, not another one
      // that happens to have the same extent. The native extent above stays the authority for the job's own coordinates.
      for (p <- files; e <- extent) ClickHouseTransferUploadsChecks.identify(v,p,RevisionId(j.source,j.revision),e,k)
    }
    val result = Option.unless(absent)(record(j))
    val rows = checked(k,Refusal.InvalidRecord)(jobRows(j))
    val q = scan.row(v,k,JobQ,JobQ.key(j.id))
    val expectedQueue = Option.when(j.unfinished)(JobRows.queue(j))
    check(k,q == expectedQueue || (absent && q.isEmpty))
    val Vector(id,by,src,unique) = rows: @unchecked
    val actual = Vector(unique,by,id,src).map(r => scan.row(v,k,scan.jobTables.find(_.name == r.kind).get,r.key))
    val expected = Vector(unique,by,id,src)
    if (absent) {
      val present = actual.zip(expected).dropWhile(_._1.isEmpty)
      check(k,present.nonEmpty && present.forall((a,e) => a.contains(e)) && (actual.head.isEmpty || q == expectedQueue) && (actual(1).nonEmpty || q.isEmpty))
      None
    } else {
      check(k,actual.zip(expected).forall((a,e) => a.contains(e)),Refusal.MissingLink)
      result
    }
  }
  private def decoded(k: Key,t: Kind,row: Row): StoredJob = {
    ClickHouseTransferRegistryBlocks.syntax(row.body,k)
    checked(k,Refusal.InvalidRecord)(JobRows.value(t,row.body))
  }
  private def jobAt(v: ReadView,native: String,files: Option[ClickHouseTransferArchiveParents]): Option[Record.Job] = {
    val k = keyOf(native)
    inspect(v,k,decoded(k,Job,required(v,k,Job,native)),files)
  }
  private def reportAt(v: ReadView,k: Key,native: String): Record.Collector = {
    val owner = k.parts.head.asInstanceOf[Component.Text].value
    check(k,scan.exists(v,k,User.name,User.key(owner)),Refusal.MissingLink)
    val row = scan.row(v,k,Collector,native,ReportBodyBytes).getOrElse(refuse(k,Refusal.MissingLink))
    collector(k,row)
  }
  /** Jobs: fixed-width whole-Job census, then ordered two-hex prefixes and exact product
    * addresses. Collectors: survey the empty prefix, then sort its admitted keys, never bodies.
    * At most Lookahead report bodies can be parsed/compared/framed per call. Each canonical
    * rendering is bounded by ReportBytes; Page.check reuses the already validated frame. */
  def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    fixed(v,at)
    pageIn(v,at,kind,after,bounds,None)
  }
  def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds, parents: ClickHouseTransferArchiveParents): Page = {
    fixedFiles(v,at,parents)
    pageIn(v,at,kind,after,bounds,Some(parents))
  }
  private def pageIn(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds,
    files: Option[ClickHouseTransferArchiveParents]): Page = {
    val previous = after.map { c =>
      try c.check(kind,at.snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor,Some(kind)) }
      c.position match {
      case CursorPosition.Keyset(last) => last
      case _ => throw TransferFailure(Refusal.InvalidCursor,Some(kind))
    }}
    val limit = bounds.records.min(scan.Lookahead)
    val found: Iterator[Record] = kind match {
      case Logical.Job =>
        scan.census(v,Job)
        val raw = scan.jobIds(v,previous.map(_.parts.head.asInstanceOf[Component.Id].value.toString),scan.InspectPerPage + 1)
        raw.iterator.zipWithIndex.flatMap { (id,i) =>
          check(keyOf(id),i < scan.InspectPerPage,Refusal.Limit); jobAt(v,id,files)
        }
      case Logical.Collector => scan.collectorOrder(v).iterator.filter((k,_) => previous.forall(M.keyOrder.lt(_,k))).map((k,id) => reportAt(v,k,id))
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
    var room = bounds.bytes
    var emitted = Vector.empty[Record]
    var cut = false
    while (!cut && emitted.size < limit && found.hasNext) {
      val r = found.next(); val n = M.encode(r).size
      if (n > room) { check(key(r),emitted.nonEmpty,Refusal.Limit); cut = true }
      else { emitted :+= r; room -= n }
    }
    val more = cut || found.hasNext
    val page = Page(emitted,Option.when(more)(Cursor(kind,at.snapshot,CursorPosition.Keyset(key(emitted.last)))))
    page.check(kind,after,at.snapshot,bounds); page
  }

  private val tables = scan.jobTables :+ Collector
  private def reverse(v: ReadView,t: Kind,native: String,files: Option[ClickHouseTransferArchiveParents]): Unit = {
    val at = scan.focus(t)
    val row = required(v,at,t,native)
    val id = checked(at,Refusal.InvalidRecord) {
      if (t == JobKey) Stored.id(Job,row.body)
      else if (t == Job || t == JobQ) Stored.id(Job,native)
      else Stored.id(Job,Stored.parts(t,native).last)
    }
    val k = jobId(id)
    val canonical = scan.row(v,k,Job,Job.key(id))
    val j = canonical.map(decoded(k,Job,_)).getOrElse {
      check(k,t == JobSrc,Refusal.MissingLink); decoded(k,JobSrc,row)
    }
    val expected = if (t == JobQ) Option.when(j.unfinished)(JobRows.queue(j)) else checked(k,Refusal.InvalidRecord)(jobRows(j)).find(_.kind == t.name)
    check(k,expected.contains(row),Refusal.MissingLink)
    inspect(v,k,j,files); ()
  }
  // The verifier's position is private to this fixed head and family, never a cached row or an order.
  private def position(at: ExportWitness.Target,index: Int,native: String): Bytes = at.snapshot.bytes ++ Vector(Logical.Job.id.toByte,index.toByte) ++ M.utf8(native)
  def checkProducts(v: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    fixed(v,at)
    audit(v,at,after,bounds,None)
  }
  def checkProducts(v: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, parents: ClickHouseTransferArchiveParents): Option[Bytes] = {
    fixedFiles(v,at,parents)
    audit(v,at,after,bounds,Some(parents))
  }
  private def audit(v: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, files: Option[ClickHouseTransferArchiveParents]): Option[Bytes] = {
    val (stage,last) = after.fold(0 -> Option.empty[String]) { bytes =>
      def bad(): Nothing = throw TransferFailure(Refusal.InvalidCursor,Some(Logical.Job))
      val n = at.snapshot.bytes.length
      if (bytes.length <= n + 2 || bytes.length > n + 2 + scan.LocatorBytes || !bytes.startsWith(at.snapshot.bytes) || bytes(n) != Logical.Job.id.toByte) bad()
      val i = bytes(n + 1).toInt; if (!tables.indices.contains(i)) bad()
      val raw = new String(bytes.drop(n+2).toArray, UTF_8); if (position(at,i,raw) != bytes) bad()
      if (!scan.exists(v,scan.focus(tables(i)),tables(i).name,raw)) bad()
      i -> Some(raw)
    }
    var i = stage
    while (i < tables.size) {
      val t = tables(i); val beyond = if (i == stage) last else None
      val width = bounds.records.min(scan.Lookahead)
      val rows = if (t == Collector) {
        val locators = scan.collectorOrder(v)
        val start = beyond.fold(0)(raw => locators.indexWhere(_._2 == raw) + 1)
        locators.slice(start,start+width).map { (k,native) => reportAt(v,k,native); native }
      } else {
        scan.census(v,t)
        val keys = scan.keys(v,t,List(""),beyond,width); keys.foreach(reverse(v,t,_,files)); keys
      }
      if (rows.nonEmpty) return Some(position(at,i,rows.last))
      i += 1
    }
    None
  }
}
