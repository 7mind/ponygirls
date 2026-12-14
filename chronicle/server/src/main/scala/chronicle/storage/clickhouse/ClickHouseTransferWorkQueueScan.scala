package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, *}
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record as Answer, Row, SnapshotQuery, SnapshotTable}

/** Snapshot tables scan their declared prefixes (including versions and adjacent granules), not just
  * the LIMIT returned by a SELECT. All scans, including an empty kind or exact-key miss, have a
  * physical read ceiling. Variable-width replies are admitted by length before transmission. */
private[clickhouse] object ClickHouseTransferWorkQueueScan {
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  // Owned execution: at 32 / 1,024 jobs the early one-record page read 2.56 / 72.44 MB
  // across all product statements (one owner, 128 jobs in the hottest UUID prefix). Limits below
  // are for the demonstrated population, not a promise for the 146,786-job production census.
  val Jobs = 1024
  val JobPrefix = 128
  val InspectPerPage = 16
  val Lookahead = 8
  // At 128 keys of 240 native UTF-8 bytes the fixed-width survey admitted exactly 512 KiB
  // of ordering work. The one-over refusal answered 57 product bytes without any locator.
  val Collectors = 128
  val LocatorBytes = 16 * 1024
  val OrderBytes = 512 * 1024L
  val NativeBytes = 160 * 1024L
  val Versions = 131072
  val PhysicalBytes = 128L * 1024 * 1024
  private def settings(versions: Int, bytes: Long) = s" SETTINGS max_rows_to_read = $versions, max_bytes_to_read = $bytes"
  private val JobZero = Key(Logical.Job, Vector(Component.Id(new java.util.UUID(0,0))))
  val CollectorZero = Key(Logical.Collector, Vector(Component.Text(""), Component.Text("")))
  def focus(t: Kind): Key = if (t == ChronicleKinds.Collector) CollectorZero else JobZero

  def select[A](v: ReadView, k: Key, t: Kind, prefixes: List[String], sql: String, parameters: List[(String,Parameter)] = Nil, maxVersions: Int = Versions, maxBytes: Long = PhysicalBytes)(f: Answer => A): Vector[A] = try {
    v.select(SnapshotQuery(sql + settings(maxVersions,maxBytes), List(SnapshotTable.under("items",t.name,prefixes)), parameters))(f)
  } catch {
    case _: AnswerTooLarge => refuse(k, Refusal.Limit)
    case ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(158 | 307 | 159)) => refuse(k, Refusal.Limit)
    case e: ponygirls.storage.StorageFailure if e.failureClass == ponygirls.storage.StorageFailureClass.UnitTooLong || e.failureClass == ponygirls.storage.StorageFailureClass.UnitTooLarge => refuse(k, Refusal.Limit)
  }
  private def point(k: String) = List("wanted" -> Parameter.Text(k))
  def exists(v: ReadView, k: Key, name: String, key: String): Boolean = {
    val t = (Vector(ChronicleKinds.Rev, ChronicleKinds.User, ChronicleKinds.SrcBy, ChronicleKinds.Collector) ++ jobTables).find(_.name == name).get
    select(v,k,t,List(key),"SELECT 1 AS present FROM items WHERE key = {wanted:String}",point(key))(_.whole("present")).nonEmpty
  }
  val jobTables = Vector(ChronicleKinds.Job,ChronicleKinds.JobBy,ChronicleKinds.JobSrc,ChronicleKinds.JobKey,ChronicleKinds.JobQ)
  private val charge = "512 + length(key) + length(body) + length(s1) + length(s2) + arraySum(arrayMap(x -> length(x) + 16, a1)) + arraySum(arrayMap(x -> length(x) + 16, a2))"
  def row(v: ReadView, k: Key, t: Kind, key: String, maxBody: Long = NativeBytes): Option[Row] = {
    val cap = NativeBytes.min((v.maxAnswerBytes - 512) / 8)
    val size = s"$charge <= {cap:UInt64} AND length(body) <= $maxBody"
    val admitted = if (t == ChronicleKinds.Collector) s"if($size,length(JSONExtractRaw(body,'report')) <= ${ClickHouseTransferWorkQueue.ReportBytes},0)" else size
    select(v,k,t,List(key),s"SELECT ($admitted) AS ok, if(ok,body,'') AS payload, if(ok,s1,'') AS first, if(ok,s2,'') AS second, n1,n2,t1, if(ok,a1,[]) AS a, if(ok,a2,[]) AS b FROM items WHERE key = {wanted:String}",
      point(key) :+ ("cap" -> Parameter.Whole(cap.max(0)))) { r =>
      check(k,r.whole("ok") == 1,Refusal.Limit)
      Row(t.name,key,r.text("payload"),Columns(r.text("first"),r.text("second"),r.whole("n1"),r.whole("n2"),r.whole("t1"),r.texts("a"),r.texts("b")))
    }.headOption
  }
  def collectorKey(owner: String, id: String): Key = Key(Logical.Collector, Vector(Component.Text(owner),Component.Text(id)))
  def locator(row: Record.Collector): String = {
    if (!Keys.fits(row.owner) || !Keys.fits(row.collector)) {
      val first = row.owner.take(2).getBytes(UTF_8).headOption.fold(0)(_ & 255)
      throw TransferFailure(Refusal.Limit,Some(Logical.Collector),Some(first))
    }
    val native = ChronicleKinds.Collector.key(row.owner,row.collector)
    check(key(row), native.getBytes(UTF_8).length <= LocatorBytes, Refusal.Limit); native
  }
  final case class CollectorOrderCost(records: Int = 0, bytes: Long = 0) {
    def add(row: Record.Collector): CollectorOrderCost = {
      val n = locator(row).getBytes(UTF_8).length
      val next = CollectorOrderCost(records + 1, bytes + orderCharge(1,n))
      check(key(row),next.records <= Collectors && next.bytes <= OrderBytes,Refusal.Limit); next
    }
  }
  def admitOrder(cost: CollectorOrderCost, answerBytes: Long, at: Key): Unit = {
    val bytes = (cost.bytes - 256L * cost.records) / 16L
    check(at, bytes * 6 + 32L * cost.records <= answerBytes, Refusal.Limit)
  }
  private def orderCharge(rows: Long, bytes: Long): Long = 256L * rows + 16L * bytes
  def collectorOrder(v: ReadView): Vector[(Key,String)] = {
    val t = ChronicleKinds.Collector
    val k = CollectorZero
    val first = "multiIf(startsWith(key,'%/'),0,startsWith(key,'%2F'),47,ascii(key))"
    val (count,bytes,widest,last,wide) = select(v,k,t,List(""),s"SELECT count() AS n, sum(length(key)) AS bytes, max(length(key)) AS widest, max($first) AS last, argMax($first,length(key)) AS wide FROM items")(r => (r.whole("n"),r.whole("bytes"),r.whole("widest"),r.whole("last"),r.whole("wide"))).head
    if (widest > LocatorBytes || count > Collectors || orderCharge(count,bytes) > OrderBytes || 6 * bytes + 32 * count > v.maxAnswerBytes)
      throw TransferFailure(Refusal.Limit, Some(Logical.Collector), Some((if (widest > LocatorBytes) wide else last).toInt))
    select(v,k,t,List(""),"SELECT key FROM items") { r =>
      val native = r.text("key")
      val parts = checked(k,Refusal.InvalidRecord)(Stored.parts(t,native).map(Stored.text(t,_)))
      val key = collectorKey(parts(0),parts(1))
      check(key, Keys.fits(parts(0)) && Keys.fits(parts(1)) && t.key(parts(0),parts(1)) == native)
      (key, native, parts(0).getBytes(UTF_8), parts(1).getBytes(UTF_8))
    }.sortWith { (a,b) =>
      val owners = java.util.Arrays.compareUnsigned(a._3,b._3)
      owners < 0 || (owners == 0 && java.util.Arrays.compareUnsigned(a._4,b._4) < 0)
    }.map((k,id,_,_) => k -> id)
  }
  private val uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  def census(v: ReadView, t: Kind, maxVersions: Int = Versions, maxBytes: Long = PhysicalBytes): Unit = {
    require(maxVersions > 0 && maxVersions <= Versions && maxBytes > 0 && maxBytes <= PhysicalBytes)
    val id = t match {
      case ChronicleKinds.Job | ChronicleKinds.JobQ => "key"
      case ChronicleKinds.JobBy | ChronicleKinds.JobSrc => "substring(key,-36)"
      case ChronicleKinds.JobKey => "body"
      case _ => throw new IllegalArgumentException("not a job projection")
    }
    // Aggregate at most 256 UUID ranges (and one malformed group). The running counts use
    // canonical range order, just like frozen preflight. Only the first failing range travels.
    val prefixTest = if (t == ChronicleKinds.Job) s"n > $JobPrefix OR " else ""
    val sql = s"""SELECT bucket FROM (
      SELECT *, sum(n) OVER (ORDER BY bucket) AS population, sum(bytes) OVER (ORDER BY bucket) AS volume FROM (
        SELECT if(match($id,'^$uuid$$'), toInt16(reinterpretAsUInt8(unhex(substring($id,1,2)))), -1) AS bucket,
          count() AS n, sum($charge) AS bytes, max(length(key)) AS widest FROM items GROUP BY bucket))
      WHERE bucket < 0 OR $prefixTest population > $Jobs OR widest > $LocatorBytes OR volume > $PhysicalBytes
      ORDER BY bucket LIMIT 1"""
    select(v,JobZero,t,List(""),sql,maxVersions=maxVersions,maxBytes=maxBytes)(_.whole("bucket")).headOption.foreach { bucket =>
      if (bucket < 0) throw TransferFailure(Refusal.InvalidRecord,Some(Logical.Job))
      throw TransferFailure(Refusal.Limit,Some(Logical.Job),Some(bucket.toInt))
    }
  }
  /** B calls this on the frozen range summaries before any reservation; the projections have at most
    * one row per job each. The native body/line ceilings must also be checked on every prepared row. */
  def jobsCensus(ranges: Vector[RangeSummary]): Unit = {
    var total = 0L
    ranges.foreach { r =>
      if (r.count < 0 || r.count > JobPrefix || r.count > Jobs - total) throw TransferFailure(Refusal.Limit, Some(Logical.Job), Some(r.range))
      total += r.count
    }
  }
  def keys(v: ReadView, t: Kind, prefixes: List[String], after: Option[String], limit: Int): Vector[String] = {
    val where = after.fold("")(_ => " WHERE key > {after:String}")
    val room = ((v.maxAnswerBytes - 128) / (limit * 8L) - 32).min(LocatorBytes).max(0)
    select(v,focus(t),t,prefixes,s"SELECT length(key) <= $room AS ok,if(ok,key,'') AS locator FROM items$where ORDER BY key LIMIT $limit",after.toList.map("after" -> Parameter.Text(_))) { r =>
      check(focus(t),r.whole("ok") == 1,Refusal.Limit); r.text("locator")
    }
  }
  def jobIds(v: ReadView, after: Option[String], count: Int): Vector[String] = {
    val start = after.fold(0)(key => Integer.parseInt(key.take(2),16))
    val batches = (start until 256).grouped(16)
    val out = Vector.newBuilder[String]
    var left = count
    while (left > 0 && batches.hasNext) {
      val found = keys(v,ChronicleKinds.Job,batches.next().map(i => Integer.toHexString(i + 256).tail).toList,after,left)
      out ++= found; left -= found.size
    }
    out.result()
  }
}
