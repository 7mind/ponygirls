package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.math.Ordering.Implicits.*
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferPublicationPayloadRead {
  import ChronicleKinds.{Batch, Gen, LSeg, Rev, Src}
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferPublicationPayloadProof.*
  import ClickHouseTransferPublicationPayloadRows.*

  private val ReadLimitCodes = Set(158, 241, 307)
  private val QueryMemory = 64L * BlockBytes
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$QueryMemory, read_overflow_mode='throw', short_circuit_function_evaluation='force_enable'"
  private def select[A](view: ReadView, k: Key, sql: String, tables: List[SnapshotTable], args: List[(String, Parameter)])(read: ponygirls.clickhouse.Record => A): Vector[A] =
    try view.select(SnapshotQuery(sql + Settings, tables, args))(read)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) => refuse(k, Refusal.Limit) }
  private val AnswerRowRoom = 160L
  def room(answerBytes: Long, limit: Long, rows: Int): Long =
    limit.min(RetainedBytes).min(ReadLimits.of(answerBytes).answerBytes - rows * AnswerRowRoom).max(0L)
  def weight(r: StagedRow): Long = r.values.iterator.map {
    case StagedValue.Text(s) => utf8(s).size.toLong
    case _ => throw new IllegalArgumentException("publication payload columns must be text")
  }.sum

  /** Precharge variable-width fields before the HTTP answer. Every version under a declared prefix and the
    * granules ClickHouse actually reads are subject to execution guards, not to the result LIMIT. */
  private def controls(view: ReadView, k: Key, native: Kind, prefix: String, limit: Long, filter: String): Vector[Row] = {
    val query = s"SELECT if(ok,key,'') AS pkey, if(ok,body,'') AS pbody, if(ok,s1,'') AS ps1, if(ok,s2,'') AS ps2, " +
      "n1,n2,if(ok,a1,[]) AS pa1,if(ok,a2,[]) AS pa2,ok FROM " +
      s"(SELECT *,toUInt8(count() OVER () <= $CensusRows AND sum(weight) OVER () <= {budget:UInt64} " +
      s"AND sum(weight) OVER () + count() OVER () * $AnswerRowRoom <= {answer:UInt64}) AS ok FROM " +
      s"(SELECT *, length(key)+length(body)+length(s1)+length(s2)+arraySum(arrayMap(x -> length(x)+8,a1))+arraySum(arrayMap(x -> length(x)+8,a2)) AS weight " +
      s"FROM catalogue $filter ORDER BY key LIMIT ${CensusRows + 1}))"
    // As in the frozen census, charge each observed row, not every slot in the admitted directory.
    val args = List("budget" -> Parameter.Whole(limit.min(RetainedBytes)), "answer" -> Parameter.Whole(ReadLimits.of(view.maxAnswerBytes).answerBytes))
    select(view, k, query, List(SnapshotTable("catalogue", native.name, prefix)), args) { r =>
      check(k, r.whole("ok") == 1, Refusal.Limit)
      Row(native.name, r.text("pkey"), r.text("pbody"), Columns.empty.copy(s1 = r.text("ps1"), s2 = r.text("ps2"), n1 = r.whole("n1"), n2 = r.whole("n2"),
        a1 = r.texts("pa1"), a2 = r.texts("pa2")))
    }
  }
  private def decode[A](k: Key)(work: => A): A = checked(k, Refusal.InvalidRecord)(work)
  def generations(view: ReadView, k: Key, limit: Long): Vector[Pin] = {
    controls(view, k, Gen, "", limit, "").map { row =>
      // Cut data belongs to 41; only its native coordinates and counts are used here.
      val g = decode(k)(GenRow.value(row))
      val p = pin(g)
      check(p.key, row.key == GenRow.key(g.source, g.id) && g.published && row.columns.s2 == g.publishingRun.fold("")(_.toString),
        Refusal.UnrepresentableStaging)
      p
    }
  }
  def owner(view: ReadView, p: Pin, k: Key): String = {
    val held = Src.key(p.session)
    val q = "SELECT if(length(body)+length(s1) <= {room:UInt64}, body,'') AS body, if(length(body)+length(s1) <= {room:UInt64}, s1,'') AS owner, " +
      "n1 AS head, length(body)+length(s1) AS bytes FROM sources WHERE key = {held:String} LIMIT 2"
    val found = select(view, k, q, List(SnapshotTable("sources", Src.name, held)),
      List("held" -> Parameter.Text(held), "room" -> Parameter.Whole(room(view.maxAnswerBytes, RetainedBytes, 1)))) { r =>
      check(k, r.whole("bytes") <= room(view.maxAnswerBytes, RetainedBytes, 1), Refusal.Limit)
      val asserted = r.text("owner")
      val head = r.whole("head")
      val source = decode(k)(SrcRow.value(Row(Src.name, held, r.text("body"), Columns.empty.copy(s1 = asserted, n1 = head))))
      check(k, source.owner == asserted && source.head.toLong == head, Refusal.MissingLink)
      source
    }
    check(k, found.size == 1 && found.head.id == p.session && !found.head.tombstone && found.head.head >= p.revision, Refusal.MissingLink)
    found.head.owner
  }
  private def revision(view: ReadView, p: Pin, files: Option[ClickHouseTransferArchiveParents]): Unit = {
    val address = RevRow.key(p.session, p.revision)
    val sql = "SELECT key,s1,s2,n1 FROM revision_bind WHERE key = {held:String} LIMIT 2"
    val found = select(view, p.key, sql, List(SnapshotTable("revision_bind", Rev.name, address)), List("held" -> Parameter.Text(address))) { r =>
      decode(p.key)(RevRow.extent(r.text("key"), r.text("s1"), r.text("s2"), r.whole("n1")))
    }
    check(p.key, found.size == 1 && found.head.source == p.session, Refusal.MissingLink)
    // A directory archive: the revision the publication was made against is also the one its Files parent says it is.
    for (parents <- files) ClickHouseTransferUploadsChecks.identify(view, parents, RevisionId(p.session, p.revision), found.head, p.key)
  }
  private val PayloadOnly = "WHERE splitByChar('/',key)[2] != 'piece'"
  private def intervals(view: ReadView, limit: Long): Vector[Record.Interval] = {
    val k = Key(Logical.Interval, Vector.empty)
    controls(view, k, LSeg, "", limit, PayloadOnly).map { row =>
      val parsed = decode(k)(LSegRow.value(row))
      val r = decode(k)(interval(parsed))
      check(key(r), row.key == LSegRow.key(parsed) && payloadInterval(r), Refusal.InvalidInterval)
      r
    }
  }
  private def batches(view: ReadView, prefix: String, k: Key, limit: Long): Vector[StoredBatch] = {
    val rows = controls(view, k, Batch, prefix, limit, PayloadOnly).map { row =>
      val b = decode(k)(BatchRow.value(row))
      check(k, b.rows <= PhysicalStageRows, Refusal.Limit)
      check(k, row == BatchRow.row(b) && b.second.isEmpty && b.rows > 0 && ClickHouseTransferSources.stageName(b.stage) &&
        b.lo >= ((0, 0L)) && b.lo < b.hi && b.hi <= Points.Open, Refusal.InvalidInterval)
      b
    }
    check(k, rows.map(_.stage).distinct.size == rows.size, Refusal.Duplicate)
    rows.groupBy(b => (b.lineage, b.kind, b.origin)).values.foreach { same =>
      check(k, same.sortBy(_.lo).sliding(2).forall(v => v.size < 2 || v.head.hi <= v.last.lo), Refusal.InvalidInterval)
    }
    rows
  }
  def batchesOf(view: ReadView, p: Pin, k: Key, limit: Long): Vector[StoredBatch] =
    batches(view, BatchRow.of(p.lineage, lane(k.kind), p.id), k, limit)

  private final case class Named(batch: StoredBatch, session: UUID, owner: String)
  /** Authenticate the exact tuple as well as the collector's name. No filter on a passage's UUID here: that
    * column is not an index. Check the stage-local ordinal only for uniqueness, never for wire span order. */
  private def read(view: ReadView, named: Vector[Named], k: Key, limit: Long): Vector[Product] = if (named.isEmpty) Vector.empty else {
    val t = table(k.kind)
    val ids = named.map(e => e.batch.stage -> e).toMap
    val names = named.map(e => BatchRow.row(e.batch).key).toList
    val total = named.iterator.map(_.batch.rows).sum
    check(k, ids.size == named.size && total <= PhysicalStageRows, Refusal.Limit)
    val coords = named.indices.map(i => s"({owner$i:String},{source$i:String},{stage$i:String})").mkString(",")
    val args = named.zipWithIndex.flatMap { (e, i) => Vector("owner" + i -> Parameter.Text(e.owner),
      "source" + i -> Parameter.Text(e.session.toString), "stage" + i -> Parameter.Text(e.batch.stage)) }.toList
    val cols = t.columns.map(_.name)
    val cost = ("length(stage)" :: cols.map(n => s"length($n)")).mkString("+")
    val outputs = ("stage" :: cols).map(n => s"if(ok,$n,'') AS p_$n").mkString(",")
    val query = s"SELECT ordinal,$outputs,ok FROM (SELECT *,toUInt8(sum(weight) OVER () <= {budget:UInt64} AND count() OVER () <= $total) AS ok FROM " +
      s"(SELECT stage, ordinal, ${cols.mkString(",")}, $cost AS weight FROM ${t.name} " +
      s"WHERE (namespace,source,stage) IN ($coords) AND stage IN (SELECT s1 FROM named) ORDER BY stage,ordinal LIMIT ${total + 1}))"
    val physical = select(view, k, query, List(SnapshotTable.under("named", Batch.name, names)), args :+ ("budget" -> Parameter.Whole(room(view.maxAnswerBytes, limit, total.toInt)))) { r =>
      check(k, r.whole("ok") == 1, Refusal.Limit)
      r.text("p_stage") -> StagedRow(r.whole("ordinal"), cols.map(n => StagedValue.Text(r.text(s"p_$n"))))
    }.groupMap(_._1)(_._2)
    named.flatMap { e =>
      val b = e.batch
      val rows = physical.getOrElse(b.stage, Vector.empty)
      check(k, rows.size.toLong == b.rows && rows.map(_.ordinal).distinct.size == rows.size && rows.forall(r => r.ordinal >= 0L && r.ordinal <= 0xffffffffL),
        Refusal.InvalidDensity)
      val fresh = rows.filter { r =>
        val p = physicalPoint(k, r)
        check(k, p >= ((0,0L)) && p < b.hi, Refusal.InvalidInterval)
        p >= b.lo
      }
      check(k, fresh.nonEmpty && Points.after(fresh.map(physicalPoint(k, _)).max) == b.hi, Refusal.InvalidInterval)
      fresh.map(product(k, b.origin, _))
    }
  }

  def passageOrdinal(view: ReadView, p: Pin, owner: String, span: Record.Span, limit: Long): Int = {
    val k = Key(Logical.Passage, Vector(Part.Id(p.id)))
    val parents = read(view, batchesOf(view, p, k, limit).map(Named(_, p.session, owner)), k, limit)
    val pids = parents.map(_.record.asInstanceOf[Record.Passage]).filter(_.id == span.passage)
    check(key(span), pids.size == 1, Refusal.MissingLink)
    pids.head.position
  }

  def products(view: ReadView, kind: Logical, after: Option[Key], limit: Long): Vector[Product] = {
    val k = after.getOrElse(Key(kind, Vector.empty))
    val owned = batches(view, "", k, limit).filter(_.kind == lane(kind))
    if (owned.isEmpty) Vector.empty else {
      val origins = pins(generations(view, k, limit))
      val parents = owned.map(_.origin).distinct.map { id =>
        val p = origins.getOrElse(id, refuse(k, Refusal.MissingLink))
        id -> (p, owner(view, p, k))
      }.toMap
      val names = owned.map { b =>
        val (p, o) = parents(b.origin)
        check(k, !p.retired && b.lineage == p.lineage, Refusal.MissingLink)
        Named(b, p.session, o)
      }
      val values = read(view, names, k, limit).sortBy(p => key(p.record))(using keyOrder)
      check(k, values.map(p => key(p.record)).distinct.size == values.size, Refusal.Duplicate)
      values
    }
  }
  def prove(view: ReadView, limit: Long): Unit = proveIn(view, limit, None)
  /** The Files entrance: the same proof, and each published revision also identified through the parents. */
  def prove(view: ReadView, limit: Long, parents: ClickHouseTransferArchiveParents): Unit = proveIn(view, limit, Some(parents))
  private def proveIn(view: ReadView, limit: Long, files: Option[ClickHouseTransferArchiveParents]): Unit = {
    val g = generations(view, PublicationKey, limit)
    val i = intervals(view, limit)
    g.filterNot(_.retired).foreach { p => owner(view, p, p.key); revision(view, p, files) }
    val rows = lanes.flatMap { (kind, _) => products(view, kind, None, limit) }
    val census = new Census(limit)
    rows.foreach(r => census.record(r.record))
    val directory = new Directory(g, i, rows.map(_.record))
    val descriptions = rows.flatMap(r => r.description.map(key(r.record) -> _)).toMap
    directory.prove(Some(descriptions))
    rows.foreach { r => check(key(r.record), point(r.record, directory.ordinal(r.record)) == r.at, Refusal.MissingLink) }
  }
  /** The Files entrance: a directory reservation and the parents built for exactly it. */
  def fixed(view: ReadView, at: ExportWitness.Target, k: Key, parents: ClickHouseTransferArchiveParents): Unit = {
    check(k, view.head == at.head.generation, Refusal.TargetChanged)
    check(k, at.reservation.placement match { case files: Placement.Files => parents.placement == files; case _ => false }, Refusal.Placement)
  }
  def fixed(view: ReadView, at: ExportWitness.Target, k: Key): Unit = {
    check(k, view.head == at.head.generation, Refusal.TargetChanged)
    check(k, at.reservation.placement == Placement.Store, Refusal.Placement)
  }
}
