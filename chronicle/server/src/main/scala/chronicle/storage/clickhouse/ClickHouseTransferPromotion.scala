package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical,*}
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.clickhouse.{Parameter,Row,SnapshotQuery,SnapshotTable,Stage,StagedTable,StagedValue,Staging,WriteView}

private[clickhouse] object ClickHouseTransferPromotion {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferRows.{given,*}
  import ClickHouseTransferStage.*
  final case class Required(inserts: Vector[ProductInsert], kind: Logical) extends RuntimeException with scala.util.control.NoStackTrace
  final case class Sent(plan: ProductInsert, stage: Stage, proof: StageProof, characters: Long,referenceBytes: Int)
  /** Additional JSON line fields around the typed frame: coordinates, column names, separators and
    * newline. Measured values are charged separately; no copy of the engine’s INSERT encoder. */
  def wireRoom(table: StagedTable,namespace: String,source: String): Long =
    128L + Measure.json(namespace) + Measure.json(source) + SizedStage.length + table.columns.iterator.map(c => Measure.json(c.name)+2).sum
  /** The installing unit re-reads one whole product statement. Reserve room for JSONEachRow
    * ordinal/column names and use the runtime's conservative answer allowance (JSON escaping,
    * quoted numbers, framing). Do not use the write-unit ceiling as an HTTP response limit. */
  def verifiable(table: StagedTable,rows: Int,encoded: Long,answerBytes: Long): Boolean = {
    val envelope = 32L + table.columns.iterator.map(c => Measure.json(c.name)+2).sum
    BigInt(encoded) + BigInt(rows)*envelope <= ponygirls.clickhouse.ReadLimits.of(answerBytes).answerBytes
  }
  def evidence(p: ProductInsert): (StageContent,Vector[StageContent],Long) = {
    // Frame column types and ordinal; the hash covers exactly what is handed to Stage.insert.
    check(p.rows.forall(r => r.ordinal >= 0 && r.ordinal <= 0xffffffffL) && p.rows.map(_.ordinal).distinct.size == p.rows.size,Refusal.InvalidRecord)
    val frames = p.rows.sortBy(_.ordinal).map { r =>
      import io.circe.Json
      Json.arr(Json.fromLong(r.ordinal),Json.arr(r.values.map {
        case StagedValue.Text(s) => Json.fromString(s)
        case StagedValue.Texts(a) => Json.arr(a.map(Json.fromString)*)
        case StagedValue.Wholes(a) => Json.arr(a.map(Json.fromLong)*)
        case StagedValue.Vector(a) => Json.arr(a.map(f => Json.arr(Json.fromInt(java.lang.Float.floatToRawIntBits(f)),
          Json.fromFloat(f).getOrElse(throw TransferFailure(Refusal.InvalidBytes))))*)
      }*)).noSpaces
    }
    val characters = p.rows.iterator.flatMap(_.values).map {
      case StagedValue.Text(s) => s.length.toLong
      case StagedValue.Texts(a) => a.iterator.map(_.length.toLong).sum
      case StagedValue.Wholes(a) => a.iterator.map(_.toString.length.toLong).sum
      case StagedValue.Vector(a) => a.iterator.map(_.toString.length.toLong).sum
    }.sum
    (ClickHouseTransfer.stageDigest(frames),frames.map(s => ClickHouseTransfer.stageDigest(Vector(s))),characters)
  }
  /** Allow the serving codecs to join the final block, not to open/record a stage or to mutate the
    * control's own proof, reservation, locator, cursor or journal rows. */
  def products(v: TransferChanges): WriteView = new WriteView {
    export v.{head,stamp,maxAnswerBytes,unitLimits,get,getAll,range,select,staged,attempt,relyOnLease}
    def put(row: Row): Unit = { check(!row.kind.startsWith("ch.transfer."),Refusal.NotImporting); v.put(row) }
    def delete(kind: String,key: String): Unit = { check(!kind.startsWith("ch.transfer."),Refusal.NotImporting); v.delete(kind,key) }
    def staging: Staging = refuse(Refusal.NotImporting)
    def record(stage: Stage): String = refuse(Refusal.NotImporting)
  }
  /** Query the table's actual collector expression against this control unit's overlay. No receipt-only name. */
  def reference(v: TransferChanges,s: Sent): NamedStage = {
    val id = s.stage.id
    val found = s.plan.table.named.iterator.flatMap { rule =>
      v.changedRows.iterator.filter(_.kind == rule.kind).flatMap { row =>
        val q = SnapshotQuery(s"SELECT key FROM names WHERE key = {k:String} AND has(${rule.stages}, {id:String}) LIMIT 1",
          List(SnapshotTable("names",rule.kind,row.key)),List("k" -> Parameter.Text(row.key),"id" -> Parameter.Text(id)))
        v.select(q)(_.text("key")).map(k => utf8(rule.kind + ":" + k))
      }
    }.nextOption().getOrElse(throw TransferFailure(Refusal.MissingLink))
    check(found.size <= s.referenceBytes,Refusal.Limit,Some(s.proof.kind))
    NamedStage(s.proof.content,utf8(id),found)
  }
  /** Count the actual last-use work without changing a row. Do this before Required leaves the
    * planning read, and again in the installing unit. For a co-consumed parent its unconsumed
    * value windows are additional records too. Explicit windows in the same plan count once. */
  def checkConsumption(v: TransferChanges,view: ClickHouseTransferClosure,p: Prepared,plan: Promotion,priced: Erasures,
    family: Logical => ClickHouseTransferKindSeam): Vector[Record] = {
    val focus = key(p.row); val keys = plan.consumed; val done = plan.more.isEmpty
    def limit(ok: Boolean): Unit = if (!ok) throw TransferFailure(Refusal.Limit,Some(focus.kind),Some(rangeOf(focus)))
    limit(keys.size + (if (done) 1L else 0L) <= view.bounds.records)
    check(keys.distinct.size == keys.size && !keys.contains(focus),Refusal.InvalidRecord,Some(focus.kind))
    val ownExplicit = keys.count(k => k.kind == Logical.ValueBlock && k.parts.headOption.contains(Part.Parent(focus)))
    var windows = BigInt(ownExplicit); var extra = BigInt(keys.size - ownExplicit)
    def fits(): Unit = limit(windows <= priced.windows && extra <= priced.additional && windows+extra+(if (done) 1 else 0) <= view.bounds.records)
    fits()
    val others = keys.map { k =>
      val r = view.get(Link.Exact(k)).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind)))
      val owner = r match { case b: Record.ValueBlock => b.parent.kind; case x => x.kind }
      check(family(owner) == family(focus.kind),Refusal.InvalidRecord,Some(k.kind)); r
    }
    val explicit = others.zipWithIndex.collect { case (b: Record.ValueBlock,i) => (b.parent,b.field) -> (b.offset,i) }.groupMap(_._1)(_._2)
    val finished = if (done) others :+ p.row else others
    finished.zipWithIndex.foreach { (r,i) => obligations(view.binding,r).foreach { o =>
      val at = ClickHouseTransferBlocks.remaining(v,o)
      val prefix = explicit.getOrElse((o.parent,o.field),Vector.empty)
      val left = if (at == o.ref.length) 0L else (o.ref.length-1-at)/BlockBytes+1L
      check(prefix.size <= left && prefix.zipWithIndex.forall { case ((offset,j),n) => j < i && offset == at+n.toLong*BlockBytes },Refusal.InvalidBytes,Some(o.parent.kind))
      if (o.parent == focus) windows += left-prefix.size else extra += left-prefix.size
      fits()
    }}
    others
  }
  def consume(v: TransferChanges,view: ClickHouseTransferClosure,p: Prepared,other: Vector[Record],done: Boolean,
    family: Logical => ClickHouseTransferKindSeam): Unit = {
    var count = 0
    def erase(r: Record): Unit = {
      val k = key(r); view.consumed(k); count += 1; check(count <= view.bounds.records,Refusal.Limit,Some(k.kind))
      val pp = prepare(r,view.binding,family); val loc = v.get(Index,pp.keyId).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(k.kind)))
      val name = loc.columns.s1; val named = lookup(v,Remaining,name)
      check(named.columns.n1 > 0,Refusal.InvalidBytes,Some(k.kind))
      if (named.columns.n1 == 1) { v.delete(Named,name); v.delete(Remaining,name) } else v.put(named.copy(columns = named.columns.copy(n1 = named.columns.n1 - 1)))
      r match { case b: Record.ValueBlock => ClickHouseTransferBlocks.release(v,view.binding,b); case _ => () }
      v.delete(Index,pp.keyId); alternate(r).foreach(l => v.delete(Alias,alias(l))); pp.unique.foreach(k => v.delete(Claim,k))
      (Link.Exact(k) +: alternate(r)).foreach(l => v.delete(Checked,alias(l)))
      if (k.kind == Logical.Enrollment) pp.unique.foreach(k => v.delete(Enrollment,k))
    }
    def finish(r: Record): Unit = {
      val k = key(r)
      obligations(view.binding,r).foreach { o =>
        var offset = ClickHouseTransferBlocks.remaining(v,o)
        while (offset < o.ref.length) {
          val b = view.block(k,o.field,offset); erase(b); offset += b.bytes.size
        }
        val at = ClickHouseTransferBlocks.name(k,o.field)
        v.delete(BlockState,at); v.delete(ValidatingBlock,at)
      }
      erase(r)
    }
    other.foreach(finish)
    if (done) finish(p.row)
  }
}
