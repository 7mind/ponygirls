package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{textOrder,utf8}
import ponygirls.clickhouse.{KeyRange,Parameter,ReadView,Row,SnapshotQuery,SnapshotTable}

/** A bounded once-per-head census of actual authority prefixes, not a cursor per record. Prefixes are
  * discovered independently, including unexpected ones. All later range reads use a native startsWith.
  * The initial grouped projection still reads the kind: admission prices that work on the frozen rows. */
private[clickhouse] final class ClickHouseTransferControlPrefixes(val ceiling: Long,directoryBytes: Long) {
  import ClickHouseTransferRows.check
  private var fixed = Option.empty[NativeHead]
  private var held = Map.empty[(String,String,String),Vector[String]]
  private var totals = Map.empty[(String,String,String),Long]
  private var charge = 0L
  def apply(v: ReadView,h: NativeHead,kind: String,base: String,expr: String): Vector[String] = synchronized {
    if (!fixed.contains(h)) { fixed = Some(h); held = Map.empty; totals = Map.empty; charge = 0L }
    val key = (kind,base,expr)
    held.getOrElse(key,{
      val max = directoryBytes / 64L
      val q = SnapshotQuery(s"SELECT $expr AS part,count() AS n,sum(length(key)+length(body)+length(s1)+length(s2)) AS bytes " +
        s"FROM directory GROUP BY part ORDER BY part LIMIT ${max+1}",List(SnapshotTable("directory",kind,base)),Nil)
      val parts = v.select(q)(r => (r.text("part"),r.whole("n"),r.whole("bytes")))
      check(parts.size <= max && parts.iterator.map((_,n,b) => BigInt(n)*Measure.HeaderBytes+b).sum <= ceiling,Refusal.Limit)
      charge += parts.iterator.map(p => 64L + utf8(p._1).size).sum; check(charge <= directoryBytes,Refusal.Limit)
      totals = totals.updated(key,parts.iterator.map(_._2).sum)
      val names = parts.map(_._1); held = held.updated(key,names); names
    })
  }
  def nativeCount(v: ReadView,h: NativeHead,kind: String): Long = synchronized {
    val expr = "substringUTF8(key,1,2)"; apply(v,h,kind,"",expr); totals((kind,"",expr))
  }
  /** The shared account exporter still constructs and consumes its own opaque positions. Only its
    * native range is partitioned. A key shorter than two suffix characters is a point, not the range
    * containing every extension of that key. */
  def narrowed(v: ReadView,h: NativeHead): ReadView = new ReadView {
    export v.{head,stamp,maxAnswerBytes,get,getAll,select,staged}
    def range(r: KeyRange): Vector[Row] = {
      check(!r.reverse,Refusal.InvalidCursor)
      val expr = s"substringUTF8(key,${r.prefix.codePointCount(0,r.prefix.length)+1},2)"
      val parts = apply(v,h,r.kind,r.prefix,expr)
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
