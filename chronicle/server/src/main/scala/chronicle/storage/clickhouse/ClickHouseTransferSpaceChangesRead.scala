package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import ponygirls.clickhouse.{ClickHouseFailure, Columns, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseTransferSpaceChangesRead {
  import ClickHouseTransferSpaceChangesRows.*

  val MaxRows = 64
  val MaxRowBytes = 32L * 1024L
  val MaxNativeBytes = 128L * 1024L
  private val PhysicalRows = 65536L
  private val PhysicalBytes = 32L * BlockBytes
  private val MemoryBytes = 96L * BlockBytes
  private val LimitCodes = Set(158, 241, 307) // TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES

  final class Census(answer: Long) {
    private val room = MaxNativeBytes.min(ReadLimits.of(answer).answerBytes)
    private var count = 0
    private var bytes = 0L
    def add(focus: Key, weight: Long): Unit = {
      requireAt(count < MaxRows && weight > 0L && weight <= MaxRowBytes && weight <= room - bytes, Refusal.Limit, focus)
      count += 1
      bytes += weight
    }
  }

  private def select[A](view: ReadView, sql: String)(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s" SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes, max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"
    try view.select(SnapshotQuery(sql + settings, List(SnapshotTable("changes", native.name, "")), Nil))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(LimitCodes.contains) => invalid(Refusal.Limit) }
  }

  /** A small page still reads the kind prefix and its physical granules. Bound those server reads,
    * then count and weigh ALL live native rows before loading any bodies, even at empty EOF. */
  private def history(view: ReadView, at: ExportWitness.Target): Vector[Record.SpaceChange] = {
    if (view.head != at.head.generation) invalid(Refusal.TargetChanged)
    val census = new Census(view.maxAnswerBytes)
    val fixed = Measure.HeaderBytes + native.name.length
    val locators = select(view, s"SELECT if(length(key) <= $keyBytes, key, '') AS held, " +
      s"$fixed + length(key) + length(body) + length(s1) + length(s2) AS weight, length(a1) + length(a2) AS arrays " +
      s"FROM changes ORDER BY key LIMIT ${MaxRows + 1}")(r => (r.text("held"), r.whole("weight"), r.whole("arrays")))
    val sizes = locators.map { (held, weight, arrays) =>
      val focus = changeKey(idOf(held))
      requireAt(arrays == 0L, Refusal.InvalidRecord, focus)
      census.add(focus, weight)
      weight
    }
    if (locators.isEmpty) Vector.empty
    else {
      val rows = select(view, "SELECT key, body, s1, s2, n1, n2, t1 FROM changes ORDER BY key") { r =>
        Row(native.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"),
          n1 = r.whole("n1"), n2 = r.whole("n2"), t1 = r.whole("t1")))
      }
      if (rows.size != locators.size) invalid(Refusal.InvalidRecord)
      rows.zip(locators.zip(sizes)).map { (held, expected) =>
        val row = read(held)
        requireAt(held.key == expected._1._1 && Measure.of(held) == expected._2, Refusal.InvalidRecord, key(row))
        requireAt(RawFiles.maxControlLine(held) <= MaxRowBytes, Refusal.Limit, key(row))
        row
      }
    }
  }

  def check(view: ReadView, at: ExportWitness.Target): Unit = { history(view, at); () }

  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    if (kind != logical) invalid(Refusal.InvalidRecord)
    val lower = after.fold(0L) { c =>
      c.check(logical, at.snapshot)
      c.position match {
        case CursorPosition.Keyset(Key(`logical`, Vector(Part.Num(id)))) if id > 0L => id
        case _ => invalid(Refusal.InvalidCursor)
      }
    }
    // Canonical padded native keys are in numeric order. The witnessed seek still compares actual ids.
    val remaining = history(view, at).iterator.dropWhile(_.id <= lower).buffered
    val result = Vector.newBuilder[Record.SpaceChange]
    var room = bounds.bytes
    var count = 0
    var fits = true
    while (count < bounds.records && remaining.hasNext && fits) {
      val bytes = encode(remaining.head).size.toLong
      fits = bytes <= room
      if (fits) { result += remaining.next(); count += 1; room -= bytes }
    }
    val found = result.result()
    if (remaining.hasNext && found.isEmpty) refuse(Refusal.Limit, key(remaining.head))
    Page(found, Option.when(remaining.hasNext)(Cursor(logical, at.snapshot, CursorPosition.Keyset(key(found.last)))))
  }
}
