package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical,textOrder,utf8}
import ponygirls.clickhouse.{KeyRange,ReadLimits,ReadView,Row,SnapshotQuery,SnapshotTable}

/** A bounded once-per-head census of actual authority prefixes, not a cursor per record. Prefixes are
  * discovered independently, including unexpected ones. All later range reads use a native startsWith.
  * The initial grouped projection still reads the kind: admission prices that work on the frozen rows. */
private[clickhouse] final class ClickHouseTransferControlPrefixes(val ceiling: Long,directoryBytes: Long) {
  import ClickHouseTransferRows.check
  private final case class Directory(parts: Vector[String],count: Long,largest: Long)
  private var fixed = Option.empty[NativeHead]
  private var held = Map.empty[(String,String,String,Option[String]),Directory]
  private var charge = 0L
  private def census(v: ReadView,h: NativeHead,kind: String,base: String,expr: String,rule: Option[(Logical,String)]): Directory = synchronized {
    if (!fixed.contains(h)) { fixed = Some(h); held = Map.empty; charge = 0L }
    val key = (kind,base,expr,rule.map(_._2))
    held.getOrElse(key,{
      val max = directoryBytes / 64L
      // Native control-row charge (also the weight enforced by ReadView.getAll).
      val weight = s"${Measure.deletion(kind,"")} + length(key)+length(body)+length(s1)+length(s2) + " +
        "arraySum(arrayMap(x -> length(x)+16,a1)) + arraySum(arrayMap(x -> length(x)+16,a2))"
      val invalid = rule.fold("0")((_,valid) => s"countIf(NOT ($valid))")
      val q = SnapshotQuery(s"SELECT $expr AS part,count() AS n,sum($weight) AS bytes,max($weight) AS largest,$invalid AS bad " +
        s"FROM directory GROUP BY part ORDER BY part LIMIT ${max+1}",List(SnapshotTable("directory",kind,base)),Nil)
      val parts = v.select(q)(r => (r.text("part"),r.whole("n"),r.whole("bytes"),r.whole("largest"),r.whole("bad")))
      check(parts.forall(_._5 == 0L),Refusal.InvalidRecord,rule.map(_._1))
      check(parts.size <= max && parts.iterator.map(p => BigInt(p._3)).sum <= ceiling,Refusal.Limit,rule.map(_._1))
      charge += parts.iterator.map(p => 64L + utf8(p._1).size).sum; check(charge <= directoryBytes,Refusal.Limit,rule.map(_._1))
      val result = Directory(parts.map(_._1),parts.iterator.map(_._2).sum,parts.iterator.map(_._4).maxOption.getOrElse(0L))
      held = held.updated(key,result); result
    })
  }
  /** Validate *all* actual addresses before using the re-encoded logical prefix to select a subset.
    * The census also proves how many of the largest actual primary row fit one multi-key answer. */
  def ordered(v: ReadView,h: NativeHead,kind: String,logical: Logical,expr: String,valid: String): (Vector[String],Int) = {
    val d = census(v,h,kind,"",expr,Some(logical -> valid)); val limits = ReadLimits.of(v.maxAnswerBytes)
    check(d.largest <= limits.answerBytes,Refusal.Limit,Some(logical))
    d.parts -> (limits.answerBytes / d.largest.max(1L)).min(limits.keys).max(1L).toInt
  }
  def nativeCount(v: ReadView,h: NativeHead,kind: String): Long = census(v,h,kind,"","substringUTF8(key,1,2)",None).count
  /** The shared account exporter still constructs and consumes its own opaque positions. Only its
    * native range is partitioned. A key shorter than two suffix characters is a point, not the range
    * containing every extension of that key. */
  def narrowed(v: ReadView,h: NativeHead): ReadView = new ReadView {
    export v.{head,stamp,maxAnswerBytes,get,getAll,select,staged}
    def range(r: KeyRange): Vector[Row] = {
      check(!r.reverse,Refusal.InvalidCursor)
      val expr = s"substringUTF8(key,${r.prefix.codePointCount(0,r.prefix.length)+1},2)"
      val parts = census(v,h,r.kind,r.prefix,expr,None).parts
      val rows = Vector.newBuilder[Row]; var left = r.limit
      val it = parts.iterator
      while (left>0 && it.hasNext) {
        val suffix = it.next(); val p = r.prefix + suffix
        if (r.beyond.forall(k => k.startsWith(p) || textOrder.gt(p,k))) {
          val got = if (suffix.codePointCount(0,suffix.length) < 2) {
            if (r.beyond.forall(textOrder.lt(_,p))) v.get(r.kind,p).toVector else Vector.empty
          } else v.range(r.copy(prefix = p,limit = left))
          rows ++= got; left -= got.size
        }
      }; rows.result()
    }
  }
}
