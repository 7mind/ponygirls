package chronicle.storage.clickhouse

import chronicle.StorageFailure
import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import ponygirls.clickhouse.{ClickHouseFailure, Columns, ReadView, Row, SnapshotQuery, SnapshotTable}
import scala.collection.mutable

private[clickhouse] object ClickHouseTransferWorkCohortsRead {
  import ClickHouseTransferWorkCohorts.*
  import ClickHouseTransferWorkCohortsFrames.*
  import ClickHouseTransferWorkCohortsProducts as Products

  private val NativeRows = 65536L
  private val NativeBytes = 32L * BlockBytes
  private val NativeMemory = 96L * BlockBytes
  private val NativeLimitCodes = Set(158, 241, 307)
  private val ReplyFrame = 256L
  private val EscapeRoom = 8L
  def byteRoom(answer: Long): Long = ((answer - ReplyFrame * KindRows) / EscapeRoom).min(GroupBytes).max(0L)

  final class Census(answer: Long) {
    private val seen = mutable.Map.empty[String, (Int, Long)].withDefaultValue(0 -> 0L)
    def add(k: Key, row: Row): Unit = {
      val (n, used) = seen(row.kind)
      val bytes = used + Measure.of(row)
      requireAt(k, n < KindRows && bytes <= byteRoom(answer), Refusal.Limit)
      seen.update(row.kind, (n + 1) -> bytes)
    }
  }

  private def checkHead(view: ReadView, at: ExportWitness.Target): Unit =
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)

  private def bounded[A](view: ReadView, kind: Kind, k: Logical, sql: String)(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s"SETTINGS max_threads=1, max_rows_to_read=$NativeRows, max_bytes_to_read=$NativeBytes, max_memory_usage=$NativeMemory, read_overflow_mode='throw'"
    try view.select(SnapshotQuery(s"$sql $settings", List(SnapshotTable("cohorts", kind.name, "")), Nil))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(NativeLimitCodes) => throw TransferFailure(Refusal.Limit, Some(k)) }
  }

  /** The complete kind (not merely the output LIMIT) is the narrowest census prefix for unexpected owners.
    * The request group is owner/request; the source history group is owner/source. At a late seek, the complete
    * census still visits the remaining suffix AND the preceding keys, plus physical index granules/versions. */
  private def rows(view: ReadView, k: Logical, kind: Kind): Vector[Row] = {
    val weight = s"${Measure.HeaderBytes + kind.name.length} + length(key) + length(body) + length(s1) + length(s2)"
    val (count, bytes, arrays) = bounded(view, kind, k,
      s"SELECT count() AS n, sum($weight) AS bytes, sum(length(a1) + length(a2)) AS arrays FROM cohorts") { r =>
      (r.whole("n"), r.whole("bytes"), r.whole("arrays"))
    }.head
    if (count > KindRows || bytes > byteRoom(view.maxAnswerBytes)) throw TransferFailure(Refusal.Limit, Some(k))
    if (arrays != 0L) throw TransferFailure(Refusal.InvalidRecord, Some(k))
    val loaded = bounded(view, kind, k, "SELECT key, body, s1, s2, n1, n2, t1 FROM cohorts") { r =>
      Row(kind.name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"),
        n1 = r.whole("n1"), n2 = r.whole("n2"), t1 = r.whole("t1")))
    }
    if (loaded.size != count || loaded.iterator.map(Measure.of).sum != bytes || loaded.map(_.key).distinct.size != count)
      throw TransferFailure(Refusal.InvalidRecord, Some(k))
    loaded
  }

  private def checked[A](view: ReadView, logical: Logical, codec: RowCodec[A])(keyOf: A => Key): Vector[(A, Row)] =
    rows(view, logical, codec.kind).map { row =>
      val a = try codec.value(row) catch { case _: StorageFailure => throw TransferFailure(Refusal.InvalidRecord, Some(logical)) }
      val k = keyOf(a)
      k.parts.headOption.collect { case Part.Text(owner) => requireText(k, owner) }
      requireAt(k, codec.row(a) == row, Refusal.InvalidRecord)
      a -> row
    }

  private def requests(view: ReadView) = checked(view, Logical.CohortRequest, CohortRequestRow)(q => requestKey(q.owner, q.request))
  private def members(view: ReadView) = checked(view, Logical.CohortMember, CohortMemberRow)(m => memberKey(m.ref))

  def check(view: ReadView, at: ExportWitness.Target): Unit = {
    checkHead(view, at)
    val requestsFound = requests(view).map(_._1)
    val indexed = requestsFound.map(q => requestKey(q.owner, q.request) -> q).toMap
    val membersFound = members(view).map(_._1)
    val requestGroups = membersFound.groupBy(m => requestKey(m.ref.owner, m.ref.request))
    val ownerGroups = requestsFound.groupBy(_.owner)
    val sources = membersFound.groupBy(m => (m.ref.owner, m.ref.source))
    val expectedLatest = ownerGroups.valuesIterator.map { qs =>
      val q = qs.reduce((a, b) => if (a.latest.after(b.latest)) a else b)
      val k = requestKey(q.owner, q.request)
      requireAt(k, qs.size <= OwnerRequests, Refusal.Limit)
      LatestRequestRow.row(q.owner -> q.latest) -> k
    }.toMap
    val sourceRows = sources.map { (id, ms) =>
      val k = memberKey(ms.head.ref)
      requireAt(k, ms.size <= SourceMembers, Refusal.Limit)
      id -> Products.readSource(view, id._2, k)
    }
    ownerGroups.foreach { (owner, requests) =>
      requireAt(requestKey(owner, requests.head.request), Users.get(view, owner).nonEmpty, Refusal.MissingLink)
    }
    requestsFound.foreach { q =>
      val k = requestKey(q.owner, q.request)
      val row = Products.project(q)
      requireAt(k, Products.request(row, Products.readReceipt(view, row)) == q, Refusal.InvalidRecord)
      val count = requestGroups.getOrElse(k, Vector.empty).size
      requireAt(k, count <= RequestMembers, Refusal.Limit)
      requireAt(k, q.acceptedTotal == count.toLong, Refusal.InvalidDensity)
    }
    val expectedRuns = mutable.Map.empty[Row, Key]
    val expectedSources = mutable.Map.empty[Row, Key]
    val scope = mutable.HashSet.empty[(String, java.util.UUID, java.util.UUID)]
    membersFound.foreach { m =>
      val k = memberKey(m.ref)
      val parent = requestKey(m.ref.owner, m.ref.request)
      val q = indexed.getOrElse(parent, refuse(k, Refusal.MissingLink))
      val row = Products.project(view, m)
      Products.checkNativeRun(view, row)
      val product = Products.member(row, parent, q.profile, sourceRows(row.owner -> row.session))
      requireAt(k, product.profile == m.profile && product.identityOnly == m.identityOnly, Refusal.InvalidRecord)
      requireAt(k, scope.add((m.ref.owner, m.job, m.run)), Refusal.Duplicate)
      CohortRows.memberRows(m).drop(1).foreach { posting =>
        if (posting.kind == RunMemberLinkRow.kind.name) expectedRuns.update(posting, k)
        else expectedSources.update(posting, k)
      }
    }
    def both[A](expected: Map[Row, Key], found: Vector[(A, Row)])(keyOf: A => Key): Unit = {
      found.foreach { (v, row) => requireAt(keyOf(v), expected.contains(row), Refusal.InvalidPosting) }
      val rows = found.iterator.map(_._2).toSet
      expected.foreach { (row, k) => requireAt(k, rows(row), Refusal.InvalidPosting) }
    }
    def latestKey(v: (String, LatestRequest)): Key = requestKey(v._1, v._2.request)
    both(expectedLatest, checked(view, Logical.CohortRequest, LatestRequestRow)(latestKey))(latestKey)
    both(expectedRuns.toMap, checked(view, Logical.CohortMember, RunMemberLinkRow)(r => memberKey(r.ref)))(r => memberKey(r.ref))
    both(expectedSources.toMap, checked(view, Logical.CohortMember, SourceMemberLinkRow)(r => memberKey(r.ref)))(r => memberKey(r.ref))
  }

  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    checkHead(view, at)
    val lower = after.map { cur =>
      cur.check(kind, at.snapshot)
      cur.position match {
        case CursorPosition.Keyset(last) => last
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      }
    }
    val native: Vector[Record] = kind match {
      case Logical.CohortRequest => requests(view).map((q, _) => Products.project(q))
      case Logical.CohortMember => members(view).map((m, _) => Products.project(view, m))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    val remaining = native.sortBy(key)(using keyOrder).iterator.filter(r => lower.forall(keyOrder.lt(_, key(r)))).buffered
    val result = Vector.newBuilder[Record]
    var room = bounds.bytes
    var count = 0
    var go = true
    while (go && count < bounds.records && remaining.hasNext) {
      val n = encode(remaining.head).size.toLong
      if (n > room) go = false
      else { result += remaining.next(); count += 1; room -= n }
    }
    val emitted = result.result()
    if (remaining.hasNext && emitted.isEmpty) refuse(key(remaining.head), Refusal.Limit)
    Page(emitted, Option.when(remaining.hasNext)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(emitted.last)))))
  }
}
