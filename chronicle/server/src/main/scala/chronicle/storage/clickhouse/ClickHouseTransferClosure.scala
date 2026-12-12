package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical,*}
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.clickhouse.{KeyRange,ReadView,Row,SnapshotQuery,SnapshotTable,WriteView}

/** A locator is not a record. Its named frame must restore and the recomputed address/aliases must agree.
  * An already restored backward link has a receipt-bound certificate; it need not fetch the payload twice. */
private[clickhouse] final class ClickHouseTransferClosure(unit: ReadView,val binding: Digest,val bounds: Bounds,
  family: Logical => ClickHouseTransferKindSeam,
  fetch: (String,ClickHouseTransferRows.StageProof,Int,Bounds) => Vector[ClickHouseTransferStage.Prepared]) extends ClickHouseTransferKindSeam.StageView {
  import ClickHouseTransferRows.{given,*}
  import ClickHouseTransferStage.*
  private var used = 0L
  private val logical = java.security.MessageDigest.getInstance("SHA-256")
  logical.update(utf8("chronicle-clickhouse-closure-work").toArray)
  private def note(tag: Byte,h: Digest): Unit = { logical.update(tag); logical.update(h.bytes.toArray) }
  def consumed(k: Key): Unit = note(3,Digest.hash(encodeKey(k)))
  def work(): Digest = Digest(logical.digest().toVector)
  private def charge(n: Long,kind: Logical): Unit = {
    check(n >= 0 && n <= bounds.bytes-used,Refusal.Limit,Some(kind)); used += n
  }
  def focus(p: Prepared): Unit = { charge(p.frameBytes,p.row.kind); note(1,p.logicalHash) }
  // Per-slice metadata only: no payload or view survives the checked unit. In particular a backwards
  // reference to the same restored user from a whole page needs one certificate/name probe, not 256.
  private var known = Map.empty[(String,String),Option[Row]]
  private val names = scala.collection.mutable.Map.empty[String,StageProof]
  def prime(items: Vector[Prepared]): Unit = {
    def load(ks: Vector[(String,String)]): Unit = keyPages(ks.distinct)(identity).foreach { batch =>
      known ++= batch.zip(unit.getAll(batch,Vector.empty).rows)
    }
    val links = items.flatMap(p => probes(binding,p.row).map(_.target)).distinct
    val entries = items.flatMap { p => Vector(Index -> p.keyId) ++ p.unique.map(Claim -> _) ++ alternate(p.row).map(l => Alias -> alias(l)) }
    load(entries ++ links.flatMap(l => Vector(Checked -> alias(l),(l match { case _: Link.Exact => Index; case _ => Alias }) -> alias(l))))
    load(links.collect { case l if !l.isInstanceOf[Link.Exact] => known(Alias -> alias(l)) }.flatten.map(r => Index -> r.body))
  }
  private def read(kind: String,k: String) = known.getOrElse(kind -> k,unit.get(kind,k))
  private def located(l: Link): Option[Row] = l match {
    case Link.Exact(k) => read(Index,id(k)); case other => read(Alias,alias(other)).flatMap(r => read(Index,r.body))
  }
  private def named(loc: Row): StageProof = {
    val proof = names.getOrElseUpdate(loc.columns.s1,{
      val n = unit.get(Named,loc.columns.s1).getOrElse(throw TransferFailure(Refusal.MissingLink))
      val p = unpack[StageProof](n.body); check(n.columns.s1 == p.at.id,Refusal.InvalidBytes,Some(p.kind)); p
    })
    val i = loc.columns.n1.toInt
    check(proof.keys.lift(i).contains(loc.key) && proof.frames.lift(i).exists(f => f.digest.hex == loc.columns.s2 && f.length == loc.columns.n2),Refusal.InvalidBytes,Some(proof.kind)); proof
  }
  private def restored(loc: Row): Record = {
    val proof = named(loc); charge(loc.columns.n2,proof.kind)
    val p = fetch(loc.columns.s1,proof,loc.columns.n1.toInt,Bounds(1,loc.columns.n2)).head
    check(p.keyId == loc.key,Refusal.InvalidBytes,Some(proof.kind)); note(2,p.logicalHash); p.row
  }
  def get(l: Link): Option[Record] = located(l).map { loc =>
    val row = restored(loc); close(ClosureProbe(binding,key(row),l),Some(binding -> row)); row
  }
  def next(kind: Logical,parts: Vector[Part],after: Option[Key]): Option[Record] = {
    check(after.forall(k => k.kind == kind && k.parts.startsWith(parts)),Refusal.InvalidCursor,Some(kind))
    if (kind.accountKind.isEmpty) ClickHouseTransferControlWalk.ordered(unit,kind,parts,after,bounds).map(restored)
    else if (parts.nonEmpty) {
      if (after.nonEmpty) None else unit.get(Index,id(Key(kind,parts))).map(restored)
    } else {
      // Opaque arrival order is unrelated to fingerprint order. Partition the primary key by its real
      // first fingerprint byte, the same fixed ranges priced in the census.
      val low = after.fold(0)(rangeOf); val stem = prefix(kind,parts)
      (low until 256).iterator.flatMap { n =>
        val pfx = stem + f"$n%02x"; unit.range(KeyRange(Index,pfx,after.filter(_ => n == low).map(id),1,false)).headOption
      }.nextOption().map(restored)
    }
  }
  def group(kind: Logical,parts: Vector[Part]): Vector[Record] = {
    val rule = family(kind).groups.getOrElse(kind,throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
    check(rule.prefixParts == parts.size,Refusal.InvalidCursor,Some(kind))
    val stem = id(Key(kind,parts))
    unit.get(Index,stem) match {
      case Some(loc) => check(loc.columns.n2 <= rule.bytes,Refusal.Limit,Some(kind)); Vector(restored(loc))
      case None =>
        val pfx = prefix(kind,parts)
        val q = SnapshotQuery("SELECT count() AS n, sum(n2) AS bytes, max(length(key)+length(s1)+length(s2)) AS address FROM locators",
          List(SnapshotTable("locators",Index,pfx)),Nil)
        val (n,bytes,address) = unit.select(q)(r => (r.whole("n"),r.whole("bytes"),r.whole("address"))).head
        check(n <= rule.rows && bytes <= rule.bytes,Refusal.Limit,Some(kind)); charge(bytes,kind)
        val slotBytes = Measure.HeaderBytes + Index.length + address
        val page = (bounds.bytes-used).min(ponygirls.clickhouse.ReadLimits.of(unit.maxAnswerBytes).answerBytes) / slotBytes
        check(n == 0 || page > 0,Refusal.Limit,Some(kind))
        val rows = Vector.newBuilder[Record]; var remaining = n; var after = Option.empty[String]
        while (remaining > 0) {
          val limit = remaining.min(page).min(Bounds.Production.records).toInt
          val locs = unit.range(KeyRange(Index,pfx,after,limit,false)); check(locs.size == limit,Refusal.InvalidDensity,Some(kind))
          // In primary order a group's members in one copy statement form one contiguous slice. Do not
          // allocate a group-wide second list of physical addresses to discover its contributing statements.
          var i = 0
          while (i < locs.size) {
            val head = locs(i); val proof = named(head); val low = head.columns.n1.toInt; val start = i
            var total = 0L
            while (i < locs.size && locs(i).columns.s1 == head.columns.s1) {
              val loc = locs(i); val at = low + i - start
              check(loc.columns.n1 == at && proof.frames.lift(at).exists(x => x.digest.hex == loc.columns.s2 && x.length == loc.columns.n2),Refusal.InvalidBytes,Some(kind))
              total += loc.columns.n2; i += 1
            }
            val values = fetch(head.columns.s1,proof,low,Bounds(i-start,total))
            check(values.size == i-start && values.indices.forall(j => values(j).keyId == locs(start+j).key),Refusal.InvalidBytes,Some(kind))
            values.foreach(p => note(2,p.logicalHash)); rows ++= values.map(_.row)
          }
          names.clear(); after = Some(locs.last.key); remaining -= locs.size
        }
        rows.result()
    }
  }
  def block(parent: Key,field: ValueField,offset: Long): Record.ValueBlock = get(Link.Exact(blockKey(parent,field,offset))).collect {
    case b: Record.ValueBlock => b
  }.getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(Logical.ValueBlock)))
  def validate(v: WriteView,p: Prepared,name: String,ord: Int): Unit = {
    val k = key(p.row); val loc = read(Index,p.keyId).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind)))
    check(loc.columns.s1 == name && loc.columns.n1 == ord,Refusal.InvalidBytes,Some(k.kind))
    val expected = locators(p,name,ord,ClickHouseTransfer.stageDigest(Vector(p.value)).digest,utf8(p.value).size)
    check(expected.forall(r => read(r.kind,r.key).contains(r)),Refusal.MissingLink,Some(k.kind))
    probes(binding,p.row).foreach { probe =>
      val actual = located(probe.target).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind)))
      // A certificate exists only after the actual named frame and all its recomputed locators were checked.
      // Include the probed alias in the certificate to prevent substituting a different certified target.
      val verified = read(Checked,alias(probe.target)).exists(r => r.columns == actual.columns && r.body == actual.key)
      if (verified) named(actual) else close(probe,get(probe.target).map(binding -> _))
    }
    val fields = obligations(binding,p.row)
    val semanticWindows = fields.iterator.filter(_.form == ValueForm.SemanticJson).map(o => BigInt((o.ref.length-1)/BlockBytes+1)).sum
    check(semanticWindows+1 <= bounds.records,Refusal.Limit,Some(k.kind))
    fields.foreach { o => ClickHouseTransferBlocks.validate(unit,this,o); v.put(ClickHouseTransferBlocks.start(o).copy(kind = ValidatingBlock)) }
    val change = p.row match {
      case b: Record.ValueBlock if ClickHouseTransferBlocks.advance(v,binding,b,proof = true) => -1L
      case _ => fields.size.toLong
    }
    if (change != 0L) {
      val n = Math.addExact(v.get(State,OpenBlocks).fold(0L)(_.columns.n1),change)
      check(n >= 0,Refusal.InvalidBytes,Some(k.kind)); v.put(empty(State,OpenBlocks).copy(columns = ponygirls.clickhouse.Columns.empty.copy(n1 = n)))
    }
    (Link.Exact(k) +: alternate(p.row)).foreach { l =>
      val cert = Row(Checked,alias(l),loc.key,loc.columns); v.put(cert); known = known.updated(cert.kind -> cert.key,Some(cert))
    }
  }
}
