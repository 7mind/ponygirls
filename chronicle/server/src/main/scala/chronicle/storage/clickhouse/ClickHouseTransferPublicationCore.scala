package chronicle.storage.clickhouse

import cats.{Id, Monad}
import cats.effect.IO
import cats.syntax.all.*
import chronicle.{GenerationRows, StorageFailure}
import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.ManifestVectorForm
import scala.collection.mutable
import scala.util.chaining.*

/** Verification only. A complete independently built locator census precedes the first page.
  * The caller rechecks the full native witness around EVERY short read, including EOF. */
private[clickhouse] object ClickHouseTransferPublicationCore {
  import ChronicleKinds.{Batch, Gen, Job, JobKey, LSeg, LVer, PinRetirement, SGen, Src}
  import ClickHouseTransferPublicationCoreInventory as Inventory
  import ClickHouseTransferPublicationCoreIntervals as Intervals
  import ClickHouseTransferPublicationCoreValues.*
  import ClickHouseTransferRegistryBlocks as Blocks
  export ClickHouseTransferPublicationCoreValues.{admitGeneration, admitStage, effectivePlacement, flatPieces, publishedPointer}
  export ClickHouseTransferPublicationCoreIntervals.{admitIntervals, intervalRow}
  def generationRows(g: Admitted): Vector[Row] = g.rows
  def frozenCensus(placement: Placement, limits: Limits): ClickHouseTransferPublicationCorePreflight = new ClickHouseTransferPublicationCorePreflight(placement, limits)
  def filesFrozenCensus(placement: Placement, limits: Limits, parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationCorePreflight =
    ClickHouseTransferPublicationCorePreflight.files(placement, limits, parents)
  def cost(g: Admitted): ClickHouseTransferKindSeam.Cost = g.charge.seam
  def cost(interval: Record.Interval, units: ponygirls.clickhouse.UnitLimits, rowBytes: Long): ClickHouseTransferKindSeam.Cost = {
    val r = intervalRow(interval); val n = Measure.of(r); val price = Charge(1,n,n,RawFiles.maxControlLine(r)); price.fits(units,rowBytes,key(interval)); price.seam
  }
  trait WitnessedReads { def read[A](at: ExportWitness.Target)(f: ReadView => A): IO[A] }
  final case class Limits(scan: Inventory.Limits, locators: Int, locatorBytes: Long, flatPieces: Int, renderBytes: Long) {
    require(locators > 0 && locators <= 2048 && locatorBytes > 0L && locatorBytes <= 2L * BlockBytes)
    require(flatPieces >= 0 && flatPieces <= 8192 && renderBytes > 0 && renderBytes <= 6L * BlockBytes)
  }
  // Include indexes, sorted vectors, joins and the transient partition result, not just UTF-8 bytes.
  private[clickhouse] val AddressCharge = 1024L
  private val families = Vector(Gen -> Logical.Generation,LVer -> Logical.Generation,SGen -> Logical.StagedGeneration,Src -> Logical.Source,LSeg -> Logical.Interval)
  private val partitions = families.filterNot(_._1 == LSeg).flatMap { (t,l) => Inventory.prefixes.map(p => (t,l,p)) }
  private def checkAt(unit: ReadView, at: ExportWitness.Target, parents: Option[ClickHouseTransferArchiveParents]): Unit = {
    parents.fold(effectivePlacement(at.reservation.placement))(filesPlacement(at.reservation.placement, _))
    if (at.head.target != at.reservation.target || unit.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
  }
  private def kindKey(kind: Logical, raw: String): Key = {
    def uuid(s: String): UUID = { val id = UUID.fromString(s); if (id.toString != s) throw new IllegalArgumentException; id }
    try {
      val p = raw.split("/",-1); val head = Part.Id(uuid(p(0)))
      kind match {
        case Logical.Generation if p.length == 2 => Key(kind,Vector(head,Part.Id(uuid(p(1)))))
        case Logical.Source if p.length == 1 => Key(kind,Vector(head))
        case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind),Some(rangeOf(Key(kind,Vector(head)))))
      }
    } catch { case _: IllegalArgumentException => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
  }
  private def must[A](k: Key, a: Option[A]): A = a.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind),Some(rangeOf(k))))
  private def point(v: ReadView,t: Kind,raw: String,k: Key,l: Limits): Option[Row] = Inventory.point(v,t,raw,k,l.scan,Blocks.BodyBytes)
  private def generation(v: ReadView,source: UUID,id: UUID,l: Limits): StoredGeneration = {
    val k = generationKey(source,id); val r = must(k,point(v,Gen,GenRow.key(source,id),k,l)); checkSyntax(r.body,k)
    local(k) {
      val g = GenRow.value(r)
      val budget = ClickHouseTransferPublicationCoreValues.cost(g,g.cut.map(shape(_,k)),None,k)
      need(budget.bytes == Measure.of(r),k,Refusal.InvalidRecord)
      need(g.source == source && g.id == id && g.revision > 0 && g.pieces >= 0 && g.passages >= 0 && GenRow.row(g) == r,k,Refusal.InvalidRecord)
      need(!g.published || g.version.isDefined || (g.flat && g.cut.isEmpty),k,Refusal.InvalidRecord)
      g
    }
  }
  private def effective(v: ReadView,g: StoredGeneration,k: Key,l: Limits): Boolean = g.retired ||
    point(v,PinRetirement,PinRetirement.key(g.source,g.id),k,l).exists { row => local(k) {
      val mark = PinRetirementRow.value(row); need(PinRetirementRow.row(mark) == row,k,Refusal.InvalidRecord)
      point(v,Gen,GenRow.key(g.source,mark.witness.root),k,l).exists { r => checkSyntax(r.body,k); GenRow.value(r).activates(mark.witness) }
    }}
  private def checkedJob(v: ReadView,g: StoredGeneration,k: Key,l: Limits): Unit = {
    val raw = JobKey.key(g.source,g.revision,g.profile)
    val locator = point(v,JobKey,raw,k,l)
    val linked = locator.map { index => local(k) {
      val id = Stored.id(Job,index.body); val row = must(k,point(v,Job,Job.key(id),k,l)); val job = JobRows.value(Job,row.body)
      need(JobRows.rows(job).head == row,k,Refusal.InvalidRecord)
      need(index == Row(JobKey.name,raw,Job.key(id),ponygirls.clickhouse.Columns.empty) && job.id == id && job.source == g.source && job.profile == g.profile && job.revision == g.revision,k,Refusal.MissingLink)
      need(job.owner == source(v,g.source,l).owner,k,Refusal.MissingLink)
      id
    }}
    need(g.publishingJob.forall(linked.contains),k,Refusal.MissingLink)
  }
  private def source(v: ReadView,id: UUID,l: Limits): StoredSource = {
    val k = Key(Logical.Source,Vector(Part.Id(id))); val row = must(k,point(v,Src,Src.key(id),k,l)); local(k) {
      val s = SrcRow.value(row); need(SrcRow.row(s) == row && s.head > 0,k,Refusal.InvalidRecord); s
    }
  }

  /** Check on the actual named, own-origin rows; every piece must have its one link, all
    * ordinals exactly once. A missing last row is not a cheap way to reduce the Gen count. */
  private def flatEvidence(v: ReadView, g: StoredGeneration,k: Key,l: Limits): Unit = {
    val owner = source(v,g.source,l).owner
    need(g.pieces <= l.flatPieces,k,Refusal.Limit)
    val held = Generations.Held.version(owner,g,GenerationRows.Kind.Piece)
    val q = held.query("r.ordinal AS ord, r.link AS link, JSONExtractString(r.value, 'id') AS piece_id",(0,0L),Points.Open,l.flatPieces.toLong+1,"r.ordinal")
    val data = try v.select(q.copy(text = s"SELECT ord, if(length(link)<=32,link,'') AS linked, if(length(piece_id) = 36,piece_id,'') AS piece FROM (${q.text}) ORDER BY ord${l.scan.settings}"))(r => (r.whole("ord"),r.text("linked"),r.text("piece")))
      catch { case e: ponygirls.clickhouse.ClickHouseFailure if e.exception.exists(Set(158,241,307)) => throw TransferFailure(Refusal.Limit,Some(k.kind),Some(rangeOf(k))) }
    need(data.size <= l.flatPieces,k,Refusal.Limit)
    val ids = local(k)(data.map(r => Stored.id(ChronicleKinds.Batch,r._3)))
    need(ids.distinct.size == ids.size,k,Refusal.Duplicate)
    need(data.size == g.pieces && data.zipWithIndex.forall { case ((o, link, _), i) => o == i && (link.split(" ",-1) match {
      case Array(p,m) => p.toIntOption.exists(a => a >= 0 && a < g.passages && a.toString == p) && m.toIntOption.exists(n => n >= 0 && n.toString == m)
      case _ => false
    }) }, k, Refusal.InvalidDensity)
  }
  private def group(view: ReadView, g: Inventory.Group, pins: Intervals.Pins, l: Limits, imported: Boolean): Intervals.Group = {
    val segments = Inventory.intervals(view,g,l.scan)
    Intervals.admitIntervals(g.lineage,Intervals.lane(g.lane),segments.map(Intervals.record),pins,l.scan.groupRows,native = !imported)
  }
  private def pin(view: ReadView,raw: String,l: Limits, imported: Boolean): (StoredGeneration, Intervals.Pin) = {
    val k = kindKey(Logical.Generation,raw); val ids = k.parts.map(_.asInstanceOf[Part.Id].value)
    val g = generation(view,ids(0),ids(1),l)
    if (!g.published) {
      need(!imported,k,Refusal.UnrepresentableStaging)
      val stage = must(k,point(view,SGen,SGenRow.key(g.job,g.run),k,l)).pipe(r => local(k)(SGenRow.value(r)))
      need(stage.source==g.source && stage.lineage==g.lineage && stage.generation==g.id && stage.described && g.version.isEmpty,k,Refusal.UnrepresentableStaging)
      return g -> Intervals.Pin.native(g,false)
    }
    val retired = effective(view,g,k,l)
    checkedJob(view,g,k,l)
    if (g.flat && !retired) flatEvidence(view,g,k,l)
    g.cut.foreach { j => shape(j,k); window(j,g.source,g.id) }
    g.version.foreach { n =>
      need(n >= 0,k,Refusal.InvalidRecord)
      val actual = point(view,LVer,LVer.key(g.lineage,n),k,l)
      need(if (imported && retired) actual.isEmpty else actual == versionRow(g) || (retired && actual.isEmpty),k,Refusal.MissingLink)
    }
    g -> Intervals.Pin.native(g,retired)
  }
  // Charges, not field bytes or an expected frame. Bound to the same exact witnessed head as
  // the locator; a nonfitting page candidate is cut BEFORE its raw body is fetched.
  private final case class Price(frame: Long, plain: Option[Long])
  private final case class PricedPin(pin: Intervals.Pin, revision: Int, price: Price, half: Boolean)
  private def unframed(g: StoredGeneration,p: Intervals.Pin): Record.Generation = Record.Generation(p.id,g.revision,g.profile,g.formatLabel,g.passages,p.retired,g.publishingRun,
    g.version.map(n => Lineage(g.lineage,n,g.parent,g.cut.map(window(_,g.source,g.id)),None,g.pieces)))
  private def price(g: StoredGeneration,p: Intervals.Pin): Price = {
    val plain = g.cut.map(shape(_,p.key).plain); Price(frame(unframed(g,p),plain),plain)
  }
  /** One short read per partition, pin, reverse join or interval group. The result retains only
    * small locator facts, bound to this reservation AND head, never a generation body or a ReadView. */
  def census(at: ExportWitness.Target, limits: Limits, provider: WitnessedReads): IO[ClickHouseTransferPublicationCore] = IO.defer {
    collect[IO](at, limits, imported = false, None)([A] => (f: ReadView => A) => provider.read(at)(f))
  }
  def censusInView(at: ExportWitness.Target, limits: Limits, unit: ReadView): ClickHouseTransferPublicationCore =
    collect[Id](at, limits, imported = true, None)([A] => (f: ReadView => A) => f(unit))
  /** The Files entrances: `parents` are those of the reservation's selected directory placement; the published revision
    * is read through them, at this view, whichever revision the publication was made against. */
  def filesCensus(at: ExportWitness.Target, limits: Limits, provider: WitnessedReads, parents: ClickHouseTransferArchiveParents): IO[ClickHouseTransferPublicationCore] = IO.defer {
    collect[IO](at, limits, imported = false, Some(parents))([A] => (f: ReadView => A) => provider.read(at)(f))
  }
  def filesCensusInView(at: ExportWitness.Target, limits: Limits, unit: ReadView, parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationCore =
    collect[Id](at, limits, imported = true, Some(parents))([A] => (f: ReadView => A) => f(unit))

  private def collect[F[_]: Monad](at: ExportWitness.Target, limits: Limits, imported: Boolean, parents: Option[ClickHouseTransferArchiveParents])
    (run: [A] => (ReadView => A) => F[A]): F[ClickHouseTransferPublicationCore] = {
    def read[A](f: ReadView => A): F[A] = run(v => { checkAt(v,at,parents); f(v) })
    def serial[A,B](xs: Vector[A])(f: A => F[B]): F[Vector[B]] = xs.foldLeft(Vector.empty[B].pure[F])((xs,a) => xs.flatMap(bs => f(a).map(bs :+ _)))
    var room = limits.locators.min((limits.locatorBytes / AddressCharge).min(Int.MaxValue).toInt)
    val kinds = Map(Gen -> Logical.Generation,LVer -> Logical.Generation,Src -> Logical.Source,SGen -> Logical.StagedGeneration)
    for {
      audited <- serial(families) { (t,l) => read(v => t -> Inventory.audit(v,t,l,limits.scan)) }
      nonempty = audited.collect { case (t,n) if n != 0L => t }.toSet
      inv <- serial(partitions) { (t,l,p) =>
        if (nonempty(t)) read(v => { val rows = Inventory.addresses(v,t,l,p,room,limits.scan); room -= rows.size; (t,p) -> rows })
        else ((t,p) -> Vector.empty[String]).pure[F]
      }
      addresses = inv.toMap
      all = kinds.keysIterator.map(t => t -> Inventory.prefixes.flatMap(p => addresses(t -> p))).toMap
      _ = { val seen = mutable.HashSet.empty[UUID]; all(Gen).foreach { raw => val k=kindKey(Logical.Generation,raw)
        need(seen.add(k.parts(1).asInstanceOf[Part.Id].value),k,Refusal.Duplicate) } }
      // A mark is a fact of a generation that its source points at: a staged generation is no such one.
      gens <- serial(all(Gen))(raw => read { v => val (g,p) = pin(v,raw,limits,imported)
        need(g.published || g.pieceForm == ManifestVectorForm.Float32,p.key,Refusal.ManifestMismatch)
        Option.when(g.published)(PricedPin(p,g.revision,price(g,p),g.pieceForm == ManifestVectorForm.Float16)) })
      published = gens.flatten
      pins = Intervals.Pins(published.map(_.pin))
      prices = published.iterator.map(g => g.pin.id -> g.price).toMap
      sources <- serial(all(Src))(raw => read { v =>
        val k = kindKey(Logical.Source,raw); val id = k.parts.head.asInstanceOf[Part.Id].value; val s = source(v,id,limits)
        val projection = s.published.flatMap { p =>
          val g = must(k,pins.byId.get(p.generation)); need(!s.tombstone && g.id.session == id,k,Refusal.MissingLink)
          val gen = generation(v,id,p.generation,limits); need(gen.pointer == p && p.revision <= s.head,k,Refusal.MissingLink)
          frozenHead(g.id,g.retired)
          Option.when(imported)(parents.fold(ClickHouseTransferPublicationCoreImportRead.projection(v,s,gen,g.key,limits))(
            ClickHouseTransferPublicationCoreImportRead.filesProjection(v,s,gen,g.key,limits,_)))
        }
        (id, (s.head,s.tombstone), projection, s.published.map(_.generation))
      })
      _ <- if (imported) read(v => ClickHouseTransferPublicationCoreImportRead.projectionCoverage(v,sources.flatMap(_._3),limits)) else ().pure[F]
      _ = { val heads = sources.iterator.map((id, head, _, _) => id -> head).toMap; published.foreach { g =>
        requireLiveSource(g.pin.key, g.revision, heads.get(g.pin.id.session))
      }}
      // A half mark has no wire field of its own, so it must not be dropped with the frame: it is refused on any generation that
      // its source does not point at. (That the pointed one has the half installation, and the reverse, is the pieces readback's.)
      _ = { val pointed = sources.iterator.flatMap(_._4).toSet
        published.foreach(g => need(!g.half || pointed(g.pin.id.id),g.pin.key,Refusal.ManifestMismatch)) }
      _ <- serial(all(LVer))(raw => read { v =>
        val k = localNative(LVer,raw,Logical.Generation); val row = must(k,point(v,LVer,raw,k,limits)); val version = local(k)(LVerRow.value(row));
        need(pins.versions.get(version.lineage -> version.version).exists(_.id.id == version.generation),k,Refusal.MissingLink) })
      _ <- serial(all(SGen))(raw => read { v =>
        val k = localNative(SGen,raw,Logical.StagedGeneration); val row = must(k,point(v,SGen,raw,k,limits)); val s = local(k)(SGenRow.value(row))
        if (imported) need(false, Key(Logical.StagedGeneration, Vector(Part.Id(s.generation))), Refusal.UnrepresentableStaging)
        need(SGenRow.row(s)==row && !pins.byId.contains(s.generation),k,Refusal.UnrepresentableStaging)
        if (s.described) { val g=generation(v,s.source,s.generation,limits); need(!g.published && g.job==s.job && g.run==s.run && g.lineage==s.lineage && g.version.isEmpty,k,Refusal.UnrepresentableStaging) } })
      groups <- if (nonempty(LSeg)) read(Inventory.groupLocators(_,limits.scan.copy(groups=limits.scan.groups.min(room.max(1))))) else Vector.empty[Inventory.Group].pure[F]
      _ = if (imported && published.size + groups.iterator.map(_.rows.toLong).sum > ClickHouseTransferPublicationCoreImport.CoreRows)
        throw TransferFailure(Refusal.Limit,Some(Logical.Interval))
      _ = if (groups.size > room) throw TransferFailure(Refusal.Limit,Some(Logical.Interval))
      _ = { val actual = groups.map(g => (g.lineage,g.lane)).toSet
        for ((line,ps) <- pins.lines; if ps.exists(!_.retired); lane <- Points.kinds) need(actual(line -> lane),Intervals.groupKey(line,Intervals.lane(lane)),Refusal.MissingLink) }
      ends <- serial(groups)(g => read(v => group(v,g,pins,limits,imported).records.lastOption.map(key)))
    } yield new ClickHouseTransferPublicationCore(at.snapshot,limits,imported,pins,prices,addresses,groups,groups.zip(ends).collect { case (g,Some(last)) => g -> last },parents)
  }
  private def localNative(t: Kind,raw: String,kind: Logical): Key = {
    val prefix = raw.takeWhile(_!='/'); val id = try Stored.id(t,prefix) catch { case _: StorageFailure => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
    Key(kind,Vector(Part.Id(id)))
  }
}

private[clickhouse] final class ClickHouseTransferPublicationCore private(binding: Digest, limits: ClickHouseTransferPublicationCore.Limits, imported: Boolean,
  pins: ClickHouseTransferPublicationCoreIntervals.Pins, prices: Map[GenerationId, ClickHouseTransferPublicationCore.Price], addresses: Map[(Kind,String),Vector[String]], groups: Vector[ClickHouseTransferPublicationCoreInventory.Group],
  emitted: Vector[(ClickHouseTransferPublicationCoreInventory.Group, Key)], parents: Option[ClickHouseTransferArchiveParents]) {
  import ClickHouseTransferPublicationCore.*
  import ClickHouseTransferPublicationCoreValues.*
  import ClickHouseTransferPublicationCoreInventory as Inventory
  import ClickHouseTransferPublicationCoreIntervals as Intervals
  import ClickHouseTransferRegistryBlocks as Blocks
  import chronicle.storage.transfer.ImportClosure.BlockObligation
  val kinds = Set(Logical.Generation,Logical.Interval)
  private val generations = pins.byId.valuesIterator.toVector.sortBy(_.key)(using keyOrder)
  private def check(unit: ReadView, at: ExportWitness.Target): Unit = { checkAt(unit,at,parents); if (at.snapshot != binding) throw TransferFailure(Refusal.TargetChanged) }
  private def product(v: ReadView,p: Intervals.Pin,framed: Boolean,left: Long,render: Long): Option[(Record.Generation,Long,Long,Option[Bytes])] = {
    val measured = prices(p.id); val charge = cutRenderBytes(measured.plain,framed)
    if ((framed && measured.frame > left) || charge > render) None else {
      val g = generation(v,p.id.session,p.id.id,limits); val k = p.key
      need(g.published && Intervals.Pin.native(g,effective(v,g,k,limits)) == p && price(g,p) == measured,k,Refusal.ManifestMismatch)
      val actual = g.cut.map(canonicalJson); need(actual.map(_.size.toLong)==measured.plain,k,Refusal.InvalidBytes)
      val r = unframed(g,p); val value = g.cut.zip(actual).map(Blocks.value)
      val record: Record.Generation = r.copy(lineage=r.lineage.map(_.copy(cut=value)))
      if (framed) need(local(k)(encode(record)).size == measured.frame,k,Refusal.InvalidRecord)
      Some((record,measured.frame,charge,actual))
    }
  }
  private def locate[A](rows: Vector[A],k: Key)(address: A => Key): Int = {
    var lo = 0; var hi = rows.size
    while (lo < hi) { val m = lo + ((hi-lo) >>> 1); if (keyOrder.lt(address(rows(m)),k)) lo = m+1 else hi = m }
    if (!rows.lift(lo).exists(x => address(x)==k)) invalid(k.kind)
    lo
  }
  private def invalid(kind: Logical): Nothing = throw TransferFailure(Refusal.InvalidCursor,Some(kind))
  def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    check(v,at); after.foreach(_.check(kind,binding))
    val last = after.map(_.position match { case CursorPosition.Keyset(k) => k; case _ => invalid(kind) })
    val out = Vector.newBuilder[Record]; var count = 0; var bytes = bounds.bytes; var render = limits.renderBytes; var more = false
    def limit(k: Key): Unit = { if (count==0) need(false,k,Refusal.Limit); more=true }
    kind match {
      case Logical.Generation =>
        val start = last.fold(0)(k => locate(generations,k)(_.key)+1)
        val iter = generations.iterator.drop(start)
        while (!more && iter.hasNext && count < bounds.records) { val p = iter.next(); product(v,p,true,bytes,render) match {
          case Some((r,n,c,_)) => out += r; bytes -= n; render -= c; count += 1
          case None => limit(p.key)
        }}; more ||= iter.hasNext
      case Logical.Interval =>
        // A group's exact last wire key was witnessed in its census. That predecessor needs
        // no data read to authenticate it: crossing a lane therefore loads at most ONE group.
        val (index, predecessor) = last.fold((0,Option.empty[Key])) { k =>
          val i = locate(emitted,Key(kind,k.parts.take(2)))(p => Intervals.groupKey(p._1.lineage,Intervals.lane(p._1.lane)))
          if (emitted(i)._2 == k) (i+1,None) else (i,Some(k))
        }
        if (index < emitted.size) {
          val rows = group(v,emitted(index)._1,pins,limits,imported).records
          val it = rows.iterator.drop(predecessor.fold(0)(k => locate(rows,k)(key)+1))
          while (!more && it.hasNext && count < bounds.records) {
            val r = it.next(); val n = local(key(r))(encode(r)).size
            if (n > bytes) limit(key(r)) else { out+=r; bytes-=n; count+=1 }
          }
          more ||= it.hasNext || index+1 < emitted.size
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    }
    val records=out.result(); val page = Page(records,Option.when(more)(Cursor(kind,binding,CursorPosition.Keyset(key(records.last)))))
    page.check(kind,after,binding,bounds); page
  }
  def membership(v: ReadView, at: ExportWitness.Target, lineage: UUID, version: Int, lane: GenerationRows.Kind): Intervals.Membership = {
    check(v,at)
    val key = Intervals.groupKey(lineage,Intervals.lane(lane))
    group(v,must(key,groups.find(g => g.lineage == lineage && g.lane == lane)),pins,limits,imported).resolved(version)
  }
  def productBlock(v: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = {
    check(v,at); val k=o.parent
    need(o.binding==at.reservation.binding,k,Refusal.WrongReservation)
    need(k.kind==Logical.Generation && o.field==ValueField.Cut && o.form==ValueForm.SemanticJson && o.ref.length>BlockBytes && offset>=0 && offset<o.ref.length && offset%BlockBytes==0,k,Refusal.InvalidBytes)
    need(o.ref.length <= Blocks.ValueBytes && o.ref.length <= limits.renderBytes,k,Refusal.Limit)
    val p=k.parts match {
      case Vector(Part.Id(session),Part.Id(id)) => must(k,pins.byId.get(id).filter(_.id.session == session))
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(k.kind),Some(rangeOf(k)))
    }; val actual=product(v,p,false,0,limits.renderBytes).getOrElse(throw TransferFailure(Refusal.Limit,Some(k.kind),Some(rangeOf(k))))
    need(actual._1.lineage.flatMap(_.cut).contains(Value.Blocked(o.form,o.ref)),k,Refusal.InvalidBytes)
    Blocks.window(o,offset,actual._4.getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(k.kind),Some(rangeOf(k)))))
  }
  /** Reverse audit includes empty kinds, all actual keys and all private versionless stage
    * descriptions. A step rechecks its actual prefix against the independently prepared census. */
  def checkProducts(v: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    check(v,at)
    // The opening census already performed the one whole-kind malformed-key audit at THIS
    // exact witness. Do not pay for it again when walking the independent reverse prefixes.
    if (imported && after.isEmpty) return None
    if (imported) invalid(Logical.Generation)
    val total = partitions.size + 1 + groups.size
    def token(i: Int) = binding.bytes ++ java.nio.ByteBuffer.allocate(4).putInt(i).array().toVector
    val n = after.fold(0)(b => { if(b.size!=binding.bytes.size+4 || !b.startsWith(binding.bytes)) invalid(Logical.Generation)
      val i=java.nio.ByteBuffer.wrap(b.takeRight(4).toArray).getInt; if(i<=0 || i>=total || b!=token(i)) invalid(Logical.Generation); i })
    if (n < partitions.size) { val (t,l,p)=partitions(n); val expected=addresses(t->p)
      if(Inventory.addresses(v,t,l,p,limits.locators,limits.scan)!=expected) throw TransferFailure(Refusal.ManifestMismatch,Some(l)) }
    else if(n==partitions.size) {
      if(Inventory.groupLocators(v,limits.scan)!=groups) throw TransferFailure(Refusal.ManifestMismatch,Some(Logical.Interval))
    } else group(v,groups(n-partitions.size-1),pins,limits,imported)
    Option.when(n+1 < total)(token(n+1))
  }
}
