package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable}

/** Only native rows and the stages named at the witnessed head contribute to this inverse. */
private[clickhouse] object ClickHouseTransferWorkAcceptedRead {
  import ClickHouseTransferWorkAcceptedRows.*
  import ClickHouseTransferWorkAcceptedValues as Values
  val CensusRows = 512
  val PrefixRows = 64
  val RowBytes = 16 * 1024
  val CensusBytes = 2L * BlockBytes
  private val PhysicalRows = 65536
  private val PhysicalBytes = 32L * BlockBytes
  private val MemoryBytes = 96L * BlockBytes
  private val ReadLimitCodes = Set(158, 241, 307)

  private def select[A](v: ReadView, logical: Logical, k: Option[Key], table: Kind, prefix: String, sql: String,
    args: List[(String, Parameter)] = Nil)(read: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s" SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes, max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"
    try v.select(SnapshotQuery(sql + settings, List(SnapshotTable("work_rows", table.name, prefix)), args))(read)
    catch {
      case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) =>
        throw TransferFailure(Refusal.Limit, Some(logical), k.map(rangeOf))
    }
  }
  private def weight(kind: Kind) =
    s"${Measure.HeaderBytes + kind.name.length} + length(key) + length(body) + length(s1) + length(s2) + " +
      "arraySum(arrayMap(x -> length(x) + 16, a1)) + arraySum(arrayMap(x -> length(x) + 16, a2))"

  // Aggregate before returning keys or bodies. Scope is the whole prefix, not LIMIT output or a remaining suffix.
  private def keys(v: ReadView, logical: Logical, table: Kind, prefix: String, count: Int, k: Option[Key], partialOnly: Boolean = false): Vector[String] = {
    val (n, keyBytes, rowBytes, total) = select(v, logical, k, table, prefix,
      s"SELECT count() AS n, sum(length(key) + ${Measure.HeaderBytes}) AS keys, max(${weight(table)}) AS largest, sum(${weight(table)}) AS bytes FROM work_rows") { r =>
      (r.whole("n"), r.whole("keys"), r.whole("largest"), r.whole("bytes"))
    }.head
    if (n > count || total > CensusBytes || rowBytes > RowBytes || keyBytes > ReadLimits.of(v.maxAnswerBytes).answerBytes)
      throw TransferFailure(Refusal.Limit, Some(logical), k.map(rangeOf))
    if (n == 0L) Vector.empty
    else {
      val filter = if (partialOnly) "WHERE s1 != ''" else ""
      val found = select(v, logical, k, table, prefix, s"SELECT key FROM work_rows $filter ORDER BY key")(_.text("key"))
      if (found.size > n || (!partialOnly && found.size != n)) throw TransferFailure(Refusal.TargetChanged, Some(logical), k.map(rangeOf))
      found
    }
  }
  def point(v: ReadView, table: Kind, address: String, k: Key): Option[Row] = {
    val bytes = select(v, k.kind, Some(k), table, address, s"SELECT ${weight(table)} AS bytes FROM work_rows WHERE key={at:String}",
      List("at" -> Parameter.Text(address)))(_.whole("bytes"))
    bytes.headOption.map { n =>
      demand(n <= RowBytes && n <= ReadLimits.of(v.maxAnswerBytes).answerBytes, Refusal.Limit, k)
      val row = v.get(table.name, address).getOrElse(refuse(Refusal.TargetChanged, k))
      demand(Measure.of(row) == n, Refusal.TargetChanged, k)
      row
    }
  }
  def nativeJob(v: ReadView, id: UUID, k: Key): StoredJob = checked(k) {
    val r = point(v, JobRows.kind, JobRows.kind.key(id), k).getOrElse(refuse(Refusal.MissingLink, k))
    val held = JobRows.value(JobRows.kind, r.body)
    demand(held.id == id && JobRows.rows(held).head == r, Refusal.InvalidRecord, k)
    held
  }
  private def parsed[A](kind: Logical)(body: => A): A = try body catch {
    case _: chronicle.StorageFailure | _: IllegalArgumentException => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def locator(logical: Logical, text: String): Key = parsed(logical) {
    val n = native(logical)
    val p = Stored.parts(n, text)
    def id(i: Int) = Stored.id(n, p(i))
    def number(i: Int) = Stored.number(n, p(i), 10)
    def run(i: Int) = Run(id(i), id(i + 1))
    def prefix(i: Int) = Vector(Part.Id(id(i)), Part.Id(id(i + 1)))
    val k = logical match {
      case Logical.Continuation =>
        id(0)
        Key(logical, prefix(1))
      case Logical.Checkpoint | Logical.CheckpointRef =>
        val mark = Key(logical, prefix(0))
        checkpoint(CheckpointId(run(0), stage(CkptRow.stage(p(2)), mark), number(3), number(4))).copy(kind = logical)
      case Logical.Attempt | Logical.Partial | Logical.ActiveChain =>
        val retry = p(2).toLongOption.filter(n => n >= 0L && Keys.number(n, 19) == p(2)).getOrElse(Stored.broken(n))
        val parts = prefix(0) ++ Vector(Part.Num(retry), Part.Num(number(3)))
        Key(logical, if (logical == Logical.Attempt) parts :+ Part.Num(number(4)) else parts)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(logical))
    }
    k
  }
  private def named(v: ReadView, row: Row, name: String, n: Int, j: Holder, k: Key): String = {
    demand(n > 0 && n <= Values.MaxRows && name.nonEmpty && name.length <= ClickHouseTransferRows.SizedStage.length, Refusal.InvalidRecord, k)
    val args = List("owner" -> Parameter.Text(j.owner), "source" -> Parameter.Text(j.source.toString),
      "stage" -> Parameter.Text(name), "at" -> Parameter.Text(row.key))
    val from = s" FROM ${ChronicleTables.Values.name} WHERE namespace = {owner:String} AND source = {source:String} " +
      "AND stage = {stage:String} AND stage IN (SELECT s1 FROM work_rows WHERE key={at:String})"
    val (count, bytes, max) = select(v, k.kind, Some(k), native(k.kind), row.key,
      "SELECT count() AS n, sum(length(value)) AS bytes, max(length(value)) AS largest" + from, args)(r =>
      (r.whole("n"), r.whole("bytes"), r.whole("largest"))).head
    demand(count == n, Refusal.InvalidDensity, k)
    demand(bytes > 0 && bytes <= Values.MaxBytes && max > 0 && bytes <= (v.maxAnswerBytes - n * 128L) / 6L, Refusal.Limit, k)
    val held = select(v, k.kind, Some(k), native(k.kind), row.key, "SELECT ordinal, value" + from + " ORDER BY ordinal", args)(r =>
      r.whole("ordinal") -> r.text("value"))
    demand(held.size == n && held.zipWithIndex.forall { case ((i, part), p) => i == p && part.nonEmpty && part.length <= Work.ValueRowChars },
      Refusal.InvalidDensity, k)
    val text = held.iterator.map(_._2).mkString
    demand(utf8(text).size == bytes, Refusal.InvalidBytes, k)
    text
  }

  private def ledger(v: ReadView, window: AttemptWindow, j: Holder, k: Key): Vector[Record.Attempt] = {
    val table = AttRow.kind
    // Price the entire job/run prefix even if the caller wants one exact retry/window suffix.
    val run = table.prefix(window.run.job, window.run.run)
    val prefix = table.prefix(window.run.job, window.run.run, window.retry, window.window)
    val result = keys(v, Logical.Attempt, table, run, PrefixRows, Some(k)).filter(_.startsWith(prefix)).map { s =>
      val logical = locator(Logical.Attempt, s)
      val row = point(v, table, s, logical).getOrElse(refuse(Refusal.MissingLink, logical))
      checked(logical)(attempt(AttRow.value(row)))
    }
    checkLedger(result, window, j, k)
    result
  }
  private def posting(v: ReadView, c: StoredCheckpoint, j: Holder, k: Key): Unit = c.content.foreach { content =>
    val row = j.posting(c, content)
    keys(v, k.kind, CkHashRow.kind, CkHashRow.kind.prefix(j.source, j.profile, content), PrefixRows, Some(k))
    demand(point(v, CkHashRow.kind, row.key, k).contains(row), Refusal.MissingLink, k)
  }
  private def full(v: ReadView, k: Key, row: Row): (Option[Record], Option[Bytes]) = checked(k) {
    def job(id: UUID): StoredJob = nativeJob(v, id, k)
    def only(r: Record) = (Some(r), None)
    k.kind match {
      case Logical.Continuation =>
        val c = ContinuedRunRow.value(row)
        demand(job(c.run._1).source == c.source, Refusal.MissingLink, k)
        only(Record.Continuation(Run(c.run._1, c.run._2), Run(c.donor._1, c.donor._2)))
      case Logical.Checkpoint =>
        val c = CkptRow.value(row)
        val id = CheckpointId(Run(c.job, c.run), stage(c.stage, k), c.window, c.part)
        demand(point(v, CkRefRow.kind, refKey(id), k).isEmpty, Refusal.Duplicate, k)
        val j = holder(job(c.job))
        posting(v, c, j, k)
        val text = named(v, row, c.value, c.rows, j, k)
        val (value, bytes) = Values.emit(k, text)
        val r = Record.Checkpoint(id, c.input, c.output, c.content, value)
        Values.verify(r, text)
        Some(r) -> Some(bytes)
      case Logical.CheckpointRef =>
        val c = CkRefRow.value(row)
        val id = CheckpointId(Run(c.job, c.run), stage(c.stage, k), c.window, c.part)
        val donor = CheckpointId(Run(c.sourceJob, c.sourceRun), stage(c.sourceStage, k), c.sourceWindow, c.sourcePart)
        val r: Record.CheckpointRef = Record.CheckpointRef(id, donor, c.input, c.output)
        demand(point(v, CkptRow.kind, ckptKey(id), k).isEmpty, Refusal.Duplicate, k)
        val own = point(v, CkptRow.kind, c.named, k).map(CkptRow.value).getOrElse(refuse(Refusal.MissingLink, k))
        checkReference(r, holder(job(c.job)), own, holder(job(c.sourceJob)))
        only(r)
      case Logical.Attempt =>
        val a = attempt(AttRow.value(row))
        demand(ledger(v, a.window, holder(job(a.window.run.job)), k).contains(a), Refusal.InvalidDensity, k)
        only(a)
      case Logical.Partial | Logical.ActiveChain =>
        val w = PartialRow.value(row)
        demand(PartialRow.row(w) == row, Refusal.InvalidRecord, k)
        val j = job(w.job)
        val h = holder(j)
        val coordinates = scope(w)
        demand(j.kept && h.admitsEpoch(coordinates), Refusal.MissingLink, k)
        val m: Record.ActiveChain = Record.ActiveChain(coordinates, w.active)
        if (k.kind == Logical.ActiveChain) only(m)
        else w.partial match {
          case None => None -> None
          case Some(p) =>
            val text = named(v, row, p.value, p.rows, h, k)
            val (value, bytes) = Values.emit(k, text)
            val r = kept(w, p, value)
            checkPartial(r, m, ledger(v, r.window, h, k), h)
            Values.verify(r, text, requireCanonical = false)
            Some(r) -> Some(bytes)
        }
      case _ => refuse(Refusal.InvalidRecord, k)
    }
  }
  def checkHead(v: ReadView, at: ExportWitness.Target): Unit =
    if (v.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)

  def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    checkHead(v, at)
    val table = native(kind)
    val previous = after.map { c => c.check(kind, at.snapshot); c.position match {
      case CursorPosition.Keyset(k) => k
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }}
    val raw = keys(v, kind, table, "", CensusRows, previous, partialOnly = kind == Logical.Partial)
    val ordered = raw.map(s => locator(kind, s) -> s).sortBy(_._1)(using keyOrder)
    ordered.sliding(2).filter(_.size == 2).foreach { pair =>
      demand(keyOrder.lt(pair(0)._1, pair(1)._1), Refusal.Duplicate, pair(1)._1)
    }
    val remaining = ordered.iterator.dropWhile((k, _) => previous.exists(!keyOrder.lt(_, k)))
    remaining.nextOption().fold(Page(Vector.empty, None)) { (k, address) =>
      val row = point(v, table, address, k).getOrElse(refuse(Refusal.TargetChanged, k))
      val r = full(v, k, row)._1.getOrElse(refuse(Refusal.InvalidRecord, k))
      demand(key(r) == k, Refusal.InvalidRecord, k)
      demand(chronicle.storage.transfer.Manifest.encode(r).size <= bounds.bytes, Refusal.Limit, k)
      Page(Vector(r), Some(Cursor(kind, at.snapshot, CursorPosition.Keyset(k))))
    }
  }

  def block(v: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = {
    checkHead(v, at)
    val k = o.parent
    val table = native(k.kind)
    val address = k.parts match {
      case Vector(Part.Id(j), Part.Id(r), Part.Num(s), Part.Num(w), Part.Num(p)) if k.kind == Logical.Checkpoint =>
        table.key(j, r, Stage.values.lift(s.toInt).getOrElse(refuse(Refusal.InvalidRecord, k)).toString, w.toInt, p.toInt)
      case Vector(Part.Id(j), Part.Id(r), Part.Num(e), Part.Num(w)) if k.kind == Logical.Partial => table.key(j, r, e, w.toInt)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    demand(at.reservation.binding == o.binding && o.form == valueForm(k.kind, o.field), Refusal.InvalidBytes, k)
    val (record, bytes) = full(v, k, point(v, table, address, k).getOrElse(refuse(Refusal.MissingLink, k)))
    demand(record.exists(r => key(r) == k && ClickHouseTransferStage.obligationsAt(o.binding, r).contains(o)), Refusal.InvalidBytes, k)
    ClickHouseTransferRegistryBlocks.window(o, offset, bytes.getOrElse(refuse(Refusal.InvalidBytes, k)))
  }

  /** A posting without a checkpoint must not disappear behind the forward readback. */
  def postings(v: ReadView, at: ExportWitness.Target, after: Option[Bytes]): Option[Bytes] = {
    checkHead(v, at)
    val table = CkHashRow.kind
    val logical = Logical.Checkpoint
    val previous = after.map(b => ClickHouseTransferRegistryBlocks.text(b, Key(logical, Vector.empty)))
    keys(v, logical, table, "", CensusRows, None).find(s => previous.forall(p => textOrder.lt(p, s))).map { address =>
      val p = parsed(logical) { Stored.parts(table, address) }
      val k = parsed(logical) { checkpoint(CheckpointId(Run(Stored.id(table, p(4)), Stored.id(table, p(5))),
        stage(CkptRow.stage(p(3)), Key(logical, Vector.empty)), Stored.number(table, p(6), 10), Stored.number(table, p(7), 10))) }
      val row = point(v, table, address, k).getOrElse(refuse(Refusal.TargetChanged, k))
      val c = checked(k)(CkHashRow.value(row))
      val owned = checked(k)(point(v, CkptRow.kind, CkptRow.key(c.job, c.run, c.stage, c.window, c.part), k)
        .map(CkptRow.value).getOrElse(refuse(Refusal.MissingLink, k)))
      val job = holder(nativeJob(v, c.job, k))
      demand(owned.content.contains(c.content) && row == job.posting(owned, c.content), Refusal.MissingLink, k)
      utf8(address)
    }
  }
}
