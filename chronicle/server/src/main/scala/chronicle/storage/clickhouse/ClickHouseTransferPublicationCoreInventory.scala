package chronicle.storage.clickhouse

import chronicle.{GenerationRows, StorageFailure}
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}

/** A locator partition holds only UUID/lane addresses. Full intervals are read separately under the
  * one lane's complete prefix: a late one-row seek never loads all lanes of a lineage. */
private[clickhouse] object ClickHouseTransferPublicationCoreInventory {
  import ChronicleKinds.LSeg
  final case class Group(lineage: UUID, lane: GenerationRows.Kind, rows: Int)
  // Owned 1,900 live rows of each of Gen/LVer/LSeg/Src/SGen (9,500 products), same parts:
  // EACH whole-kind audit read 9,509 physical rows / 3,395,419 bytes. These are native reads,
  // not payload returned. The 10,000-interval group cost 7,147,807 measured row bytes,
  // and its exact group scan read 10,040 physical rows / 2,031,780 bytes. At the observed
  // mixed-part ratio, count × fixture physical/count (computed, NOT a production scan):
  // Gen 79,720 -> 398,978 rows / 142.5 MB; LVer 69,380 -> 347,229 / 124.0 MB;
  // LSeg 330,496 -> 1,654,046 / 590.6 MB; Src 24,454 -> 122,386 / 43.7 MB.
  // SGen has zero logical rows in the source count: even an empty prefix may read granules.
  final case class Limits(physicalRows: Long, physicalBytes: Long, groups: Int, groupRows: Int, groupBytes: Long) {
    require(physicalRows > 0 && physicalBytes > 0 && groups > 0 && groupRows > 0 && groupBytes > 0)
    require(physicalRows <= 131072 && physicalBytes <= 32L * M.BlockBytes && groups <= 256 && groupRows <= 10000 && groupBytes <= 16L * M.BlockBytes)
    def settings: String = s" SETTINGS max_rows_to_read = $physicalRows, max_bytes_to_read = $physicalBytes, read_overflow_mode = 'throw'"
  }
  private def refuse(reason: Refusal, range: Int): Nothing = throw TransferFailure(reason, Some(M.Kind.Interval), Some(range))
  private def checked[A](r: Int)(work: => A): A = try work catch {
    case e: StorageFailure if e.state.contains("stored-row") => refuse(Refusal.InvalidRecord, r)
    case e: ClickHouseFailure if e.exception.exists(Set(158, 159, 241, 307)) => refuse(Refusal.Limit, r)
    case _: ponygirls.clickhouse.AnswerTooLarge => refuse(Refusal.Limit, r)
  }
  private def bucket(id: UUID): Int = (id.getMostSignificantBits >>> 56).toInt
  // SQL projection of Measure.of; the caps also cover scanned physical versions and granules.
  private def weight(kind: Kind) = s"${Measure.HeaderBytes + kind.name.length} + length(key) + length(body) + length(s1) + length(s2) + arraySum(arrayMap(x -> length(x) + 16, arrayConcat(a1,a2)))"

  private val prefixAlphabet = "0123456789abcdef"
  val prefixes: Vector[String] = prefixAlphabet.toVector.map(_.toString)
  private val outsidePrefixes = "empty(key) OR position({alphabet:String}, substring(key, 1, 1)) = 0"

  /** A keys-only scalar, once per native kind at the caller's checked snapshot. No content/locator
    * crosses the wire. The audit covers exactly the complement of the prefix partitions; the
    * inventory codecs check the rest of each address. Bad first bytes, including an empty key,
    * have no logical UUID, so there is no truthful manifest range. */
  def audit(view: ReadView, kind: Kind, logical: M.Kind, limits: Limits): Long = {
    val (total,n) = try view.select(SnapshotQuery(s"SELECT count() AS total, countIf($outsidePrefixes) AS malformed FROM pub_key_audit${limits.settings}",
      List(SnapshotTable("pub_key_audit", kind.name, "")), List("alphabet" -> Parameter.Text(prefixAlphabet))))(r => r.whole("total") -> r.whole("malformed")).head
    catch { case e: ClickHouseFailure if e.exception.exists(Set(158, 159, 241, 307)) => throw TransferFailure(Refusal.Limit, Some(logical)) }
    if (n != 0L) throw TransferFailure(Refusal.InvalidRecord, Some(logical))
    total
  }

  /** Fixed leading UUID-hex prefixes. Native result limits are not physical scan limits. */
  def groups(view: ReadView, limits: Limits): Vector[Group] = {
    audit(view, LSeg, M.Kind.Interval, limits)
    groupLocators(view, limits)
  }
  def groupLocators(view: ReadView, limits: Limits): Vector[Group] = {
    val out = Vector.newBuilder[Group]
    var room = limits.groups
    for ((prefix, nibble) <- prefixes.zipWithIndex) checked(nibble << 4) {
      val r = nibble << 4
      val table = List(SnapshotTable("interval_keys", LSeg.name, prefix))
      val found = view.select(SnapshotQuery(s"SELECT if(length(raw) <= 64, raw, '') AS address, count() AS n " +
        s"FROM interval_keys GROUP BY substringIndex(key, '/', 2) AS raw ORDER BY raw LIMIT {take:UInt64}${limits.settings}", table, List("take" -> Parameter.Whole(room.toLong + 1)))) { row =>
        val loc = row.text("address").split("/", -1)
        if (loc.length != 2) refuse(Refusal.InvalidRecord, r)
        val id = Stored.id(LSeg, loc(0))
        val lane = Points.kind(LSeg, Stored.text(LSeg, loc(1)))
        if (LSeg.prefix(id, lane.sql) != row.text("address") + Keys.Separator) refuse(Refusal.InvalidRecord, bucket(id))
        val n = row.whole("n")
        if (n > limits.groupRows) refuse(Refusal.Limit, bucket(id))
        Group(id, lane, n.toInt)
      }
      if (found.size > room) refuse(Refusal.Limit, r)
      room -= found.size
      out ++= found
    }
    out.result().sortBy(g => g.lineage.toString -> g.lane.ordinal)
  }

  /** Only fixed-width native addresses are admitted in the locator census. Charge before
    * returning any key text, and keep each prefix's LIMIT distinct from its physical scan cap. */
  def addresses(view: ReadView, native: Kind, logical: M.Kind, prefix: String, room: Int, limits: Limits): Vector[String] = {
    require(prefixes.contains(prefix) && room >= 0)
    val r = prefixAlphabet.indexOf(prefix) << 4
    try {
      val result = view.select(SnapshotQuery(s"SELECT if(length(key) <= 128,key,'') AS address FROM pub_addresses ORDER BY key LIMIT {take:UInt64}${limits.settings}",
        List(SnapshotTable("pub_addresses",native.name,prefix)),List("take" -> Parameter.Whole(room.toLong+1))))(_.text("address"))
      if (result.size > room) throw TransferFailure(Refusal.Limit,Some(logical),Some(r))
      if (result.exists(_.isEmpty)) throw TransferFailure(Refusal.InvalidRecord,Some(logical),Some(r))
      result
    } catch { case e: ClickHouseFailure if e.exception.exists(Set(158,159,241,307)) => throw TransferFailure(Refusal.Limit,Some(logical),Some(r)) }
  }
  /** One exact key, including every repeated column. The SQL result never contains an oversized
    * body/array: the first statement measures before the next statement's allocation. */
  def point(view: ReadView, native: Kind, key: String, at: M.Key, limits: Limits, maxBytes: Long): Option[Row] = {
    val t = List(SnapshotTable("pub_point",native.name,key)); val params = List("key" -> Parameter.Text(key))
    val tail = s" FROM pub_point WHERE key = {key:String}${limits.settings}"
    try view.select(SnapshotQuery(s"SELECT ${weight(native)} AS bytes" + tail,t,params))(_.whole("bytes")).headOption.map { bytes =>
      ClickHouseTransferPublicationCoreValues.need(bytes <= maxBytes && bytes <= ponygirls.clickhouse.ReadLimits.of(view.maxAnswerBytes).answerBytes,at,Refusal.Limit)
      view.select(SnapshotQuery("SELECT body,s1,s2,n1,n2,t1,a1,a2" + tail,t,params))(r => Row(native.name,key,r.text("body"),
        Columns(r.text("s1"),r.text("s2"),r.whole("n1"),r.whole("n2"),r.whole("t1"),r.texts("a1"),r.texts("a2")))).head
    } catch { case e: ClickHouseFailure if e.exception.exists(Set(158,159,241,307)) => throw TransferFailure(Refusal.Limit,Some(at.kind),Some(M.rangeOf(at))) }
  }

  def intervals(view: ReadView, group: Group, limits: Limits): Vector[Segment] = checked(bucket(group.lineage)) {
    val t = List(SnapshotTable("interval_rows", LSeg.name, LSeg.prefix(group.lineage, group.lane.sql)))
    val (count, bytes) = view.select(SnapshotQuery(s"SELECT count() AS n, sum(${weight(LSeg)}) AS bytes FROM interval_rows${limits.settings}", t, Nil)) { row =>
      row.whole("n") -> row.whole("bytes")
    }.head
    if (count > limits.groupRows || bytes > limits.groupBytes || bytes > ponygirls.clickhouse.ReadLimits.of(view.maxAnswerBytes).answerBytes) refuse(Refusal.Limit, bucket(group.lineage))
    if (count != group.rows) refuse(Refusal.ManifestMismatch, bucket(group.lineage))
    view.select(SnapshotQuery(s"SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM interval_rows ORDER BY key${limits.settings}", t, Nil)) { row =>
      LSegRow.value(Row(LSeg.name, row.text("key"), row.text("body"), Columns(row.text("s1"), row.text("s2"), row.whole("n1"), row.whole("n2"), row.whole("t1"), row.texts("a1"), row.texts("a2"))))
    }
  }
}
