package chronicle.storage.clickhouse

import chronicle.{DomainError, GenerationRows, ManifestSearch, ReadBudget, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.Chunk
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** Native slot evidence. Directory cardinality is proved independently of staged rows: a second claim cannot
  * disappear merely because it names a stage without a row for this owner and source. */
private[clickhouse] object ClickHouseManifestPayload {
  import ChronicleKinds.{Batch, LSeg, Rev}
  import ManifestSearch.mismatch
  private val Lane = GenerationRows.Kind.Piece
  private val ScanRows = 65536L
  private val ScanBytes = 32L * 1024 * 1024
  private val MemoryBytes = 64L * 1024 * 1024
  private val AnswerBytes = 32L * 1024 * 1024
  private val StatementBudget = 64
  private val LimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"

  private def refuse(): Nothing = throw DomainError("read-budget", "search payload exceeds the native read envelope")
  def bounded[A](read: => A): A = try read catch {
    case _: AnswerTooLarge => refuse()
    case e: ClickHouseFailure if e.exception.exists(LimitCodes) => refuse()
  }
  def one[A](rows: Vector[A]): A = rows match { case Vector(row) => row; case _ => mismatch() }
  def requireProof(ok: Boolean): Unit = if (!ok) mismatch()

  // Pay for each physical read envelope (including the remaining prefix and whole granules), not the number of
  // matches. Reserve hydration statements and framed body bytes too, before any body's statement is issued.
  final class Work(view: ReadView, within: Option[FiniteDuration]) {
    private var statements = StatementBudget
    private var bytes = AnswerBytes
    private def reserve(n: Int): Unit = {
      if (n > statements) refuse()
      statements -= n
    }
    def bodies(rawSizes: Iterator[Long]): Unit = rawSizes.foreach { size =>
      val framing = 128L
      requireProof(size >= 0L)
      val room = bytes.min(view.maxAnswerBytes)
      if (room < framing || size > (room - framing) / 6L) refuse()
      bytes -= framing + 6L * size
      reserve(1)
    }
    def read[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = {
      reserve(1)
      body(query)(decode)
    }
    def body[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = bounded {
      view.select(query.copy(text = query.text + Settings, within = within))(decode)
    }
  }

  final case class Revision(binding: String, cost: Long, bytes: Long)
  private def revisionQuery(source: UUID, revision: Int, fields: String): SnapshotQuery = {
    val key = RevRow.key(source, revision)
    SnapshotQuery(s"SELECT $fields FROM revisions WHERE key = {key:String}", List(SnapshotTable("revisions", Rev.name, key)),
      List("key" -> Parameter.Text(key)))
  }
  def revision(work: Work, source: UUID, revision: Int): Revision = one(work.read(revisionQuery(source, revision,
    "JSONExtractString(body,'binding') AS binding, n2 AS cost, length(body) AS bytes")) { r =>
    val cost = r.whole("cost")
    requireProof(cost > 0L)
    Revision(r.text("binding"), cost, r.whole("bytes"))
  })
  def description(work: Work, source: UUID, revision: Int): StoredRevision = one(work.body(revisionQuery(source, revision, "key, body")) { r =>
    decode(RevRow.value(Row(Rev.name, r.text("key"), r.text("body"), Columns.empty)))
  })

  final case class Slot(batch: StoredBatch, ordinal: Int, cost: Long, bytes: Long)
  private val Covers = "(toInt64(a1[1]),toInt64(a1[2])) <= (0,{slot:Int64}) AND (toInt64(a1[3]),toInt64(a1[4])) > (0,{slot:Int64})"
  private def origin(work: Work, gen: StoredGeneration, ordinal: Int): UUID = gen.version match {
    case None => gen.id
    case Some(version) =>
      val q = SnapshotQuery(s"SELECT key, s1, n1, n2, a1 FROM segments WHERE n1 <= {version:Int64} AND n2 > {version:Int64} AND $Covers LIMIT 2",
        List(SnapshotTable("segments", LSeg.name, LSeg.prefix(gen.lineage, Lane.sql))),
        List("version" -> Parameter.Whole(version.toLong), "slot" -> Parameter.Whole(ordinal.toLong)))
      val segment = one(work.read(q) { r =>
        decode(LSegRow.value(Row(LSeg.name, r.text("key"), "", Columns.empty.copy(s1 = r.text("s1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("a1")))))
      })
      requireProof(segment.lineage == gen.lineage && segment.kind == Lane && segment.lo._1 == 0 &&
        (segment.hi == Points.Open || segment.hi._1 == 0) && (version != 0 || segment.origin == gen.id))
      segment.origin
  }
  private def address(work: Work, gen: StoredGeneration, from: UUID, ordinal: Int): StoredBatch = {
    val q = SnapshotQuery(s"SELECT key, body, s1, s2, a1, a2 FROM batches WHERE $Covers LIMIT 2",
      List(SnapshotTable("batches", Batch.name, BatchRow.of(gen.lineage, Lane, from))), List("slot" -> Parameter.Whole(ordinal.toLong)))
    one(work.read(q) { r =>
      val row = Row(Batch.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"), a1 = r.texts("a1"), a2 = r.texts("a2")))
      val b = decode(BatchRow.value(row))
      requireProof(BatchRow.row(b) == row && b.lineage == gen.lineage && b.kind == Lane && b.origin == from &&
        b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0 && b.rows == b.hi._2 - b.lo._2 &&
        ClickHouseTransferSources.stageName(b.stage) && ClickHouseTransferSources.stageName(b.second))
      b
    })
  }
  private def pieceQuery(source: StoredSource, batch: StoredBatch, slot: Int, fields: String): SnapshotQuery = {
    val key = BatchRow.row(batch).key
    SnapshotQuery(s"SELECT $fields FROM ${ChronicleTables.Pieces.name} WHERE namespace = {owner:String} AND source = {source:String} " +
      "AND stage = {stage:String} AND ordinal = {slot:UInt32} AND stage IN (SELECT s1 FROM named_batch WHERE key = {key:String}) LIMIT 2",
      List(SnapshotTable("named_batch", Batch.name, key)), List("owner" -> Parameter.Text(source.owner), "source" -> Parameter.Text(source.id.toString),
        "stage" -> Parameter.Text(batch.stage), "slot" -> Parameter.Whole(slot.toLong), "key" -> Parameter.Text(key)))
  }
  def slot(view: ReadView, work: Work, source: StoredSource, gen: StoredGeneration, ref: ManifestSearch.Ref): Slot = {
    val from = origin(work, gen, ref.slot)
    if (from != gen.id) {
      val ancestor = evidence(CohortRetirement.generation(view, gen.source, from)).getOrElse(mismatch())
      requireProof(ancestor.id == from && ancestor.source == gen.source && ancestor.published && ancestor.lineage == gen.lineage &&
        ancestor.profile == gen.profile && !ancestor.retired && ancestor.revision <= gen.revision && ref.slot < ancestor.pieces &&
        ancestor.version.exists(v => v >= 0 && gen.version.exists(_ > v)))
      lineage(view, ancestor)
    }
    val batch = address(work, gen, from, ref.slot)
    val q = pieceQuery(source, batch, ref.slot, "JSONExtractString(value,'id') AS id, JSONExtractString(value,'sessionId') AS session, " +
      "toInt64OrNull(cost) AS measured, length(value) AS bytes")
    one(work.read(q) { r =>
      requireProof(r.text("id") == ref.chunk.toString && r.text("session") == source.id.toString)
      val cost = decode(r.whole("measured"))
      requireProof(cost > 0L)
      Slot(batch, ref.slot, cost, r.whole("bytes"))
    })
  }
  def chunk(work: Work, source: StoredSource, slot: Slot): Chunk = one(work.body(pieceQuery(source, slot.batch, slot.ordinal, "value")) { r =>
    val value = decode(Wire.parse(r.text("value")))
    requireProof(ReadBudget.bytes(Json.obj("value" -> value)) == slot.cost)
    decode(Wire.decode(Chunk.codecJson, value))
  })
  def lineage(view: ReadView, gen: StoredGeneration): Unit = gen.version.foreach { version =>
    requireProof(if (version == 0) gen.lineage == gen.id && gen.parent.isEmpty else version > 0 && gen.parent.nonEmpty)
    val key = ChronicleKinds.LVer.key(gen.lineage, version)
    requireProof(view.get(ChronicleKinds.LVer.name, key).map(row => decode(LVerRow.value(row)))
      .contains(StoredVersion(gen.lineage, version, gen.id, gen.publishingRun, gen.publishingJob)))
  }
  def evidence[A](read: => A): A = try read catch {
    case error: StorageFailure if error.failureClass == StorageFailureClass.Fault && error.state.contains("stored-row") => mismatch()
  }
  private def decode[A](read: => A): A = try read catch { case scala.util.control.NonFatal(_) => mismatch() }
}
