package chronicle.storage.clickhouse

import chronicle.Check
import chronicle.api.{JobState, RetryFailedCounts}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, SnapshotQuery, SnapshotTable}

private[clickhouse] object OwnerSelection {
  import ChronicleKinds.{Job, JobBy, SrcBy}
  private val PageRows = ReadLimits.MaxKeys
  // A page returns only two UUIDs and three integers per row, in JSONEachRow.
  private val SelectionRowBytes = 256

  final case class SelectedFailed(id: UUID, source: UUID, revision: Long, fence: Long, bodyBytes: Long) {
    def key: String = Job.key(id)
    def weight(ownerBytes: Long): Long = Math.addExact(Measure.deletion(Job.name, key),
      Math.addExact(bodyBytes, Math.addExact(ownerBytes, source.toString.length.toLong)))
  }
  final class Failed private[OwnerSelection] (view: ReadView, owner: String, val profile: String) {
    private val jobPrefix = JobBy.prefix(owner)
    private val pageRows = PageRows.toLong.min(view.maxAnswerBytes / SelectionRowBytes).max(1L)
    private val tables = List(SnapshotTable("jobs", JobBy.name, jobPrefix), SnapshotTable("heads", SrcBy.name, SrcBy.prefix(owner)))
    private val target = "JSONExtractString(j.body, 'profile') = {profile:String}"
    private val revision = "JSONExtractInt(j.body, 'revision') = h.n1"
    private val join = "FROM jobs AS j ALL INNER JOIN heads AS h ON j.s2 = substring(h.key, -36)"
    private val parameters = List("profile" -> Parameter.Text(profile))
    private def state(value: JobState): String = s"j.n1 = ${JobRows.state(value)}"

    def counts: RetryFailedCounts = {
      val failed = state(JobState.Failed)
      view.select(SnapshotQuery(s"""SELECT
        countIf($revision AND $target AND $failed) AS eligible,
        countIf(NOT ($revision) AND $target AND $failed) AS superseded,
        countIf($revision AND NOT ($target) AND $failed) AS obsolete,
        countIf(NOT ($revision) AND NOT ($target) AND $failed) AS both,
        countIf($revision AND $target AND ${state(JobState.Queued)}) AS queued,
        countIf($revision AND $target AND ${state(JobState.Running)}) AS running,
        countIf($revision AND $target AND ${state(JobState.Complete)}) AS complete
        $join""", tables, parameters))(row => RetryFailedCounts(row.whole("eligible"), row.whole("superseded"), row.whole("obsolete"),
        row.whole("both"), row.whole("queued"), row.whole("running"), row.whole("complete"))).head
    }

    private def page(after: String): Vector[SelectedFailed] = view.select(SnapshotQuery(s"""SELECT
      substring(j.key, -36) AS id, j.s2 AS source, h.n1 AS revision,
      JSONExtractInt(j.body, 'fence') AS fence, length(j.body) AS body_bytes
      $join WHERE j.key > {after:String} AND $revision AND $target AND ${state(JobState.Failed)}
      ORDER BY j.key LIMIT {size:UInt64}""", tables,
      parameters ++ List("after" -> Parameter.Text(after), "size" -> Parameter.Whole(pageRows)))) { row =>
      SelectedFailed(Stored.id(JobBy, row.text("id")), Stored.id(JobBy, row.text("source")), row.whole("revision"), row.whole("fence"), row.whole("body_bytes"))
    }

    /** Canonical job-id order. Full consumption checks the count against the same snapshot's populations. */
    def selected(expected: Long): Iterator[SelectedFailed] = new Iterator[SelectedFailed] {
      private var after = jobPrefix
      private var seen = 0L
      private var more = true
      private var pending: Iterator[SelectedFailed] = Iterator.empty
      def hasNext: Boolean = {
        if (!pending.hasNext && more) {
          val found = page(after)
          pending = found.iterator
          more = found.size.toLong == pageRows
        }
        if (pending.hasNext) true
        else {
          Check(seen == expected, "internal", "bulk retry populations and selection differ")
          false
        }
      }
      def next(): SelectedFailed = {
        if (!hasNext) throw new NoSuchElementException("failed job selection")
        val job = pending.next()
        val key = JobBy.key(owner, job.id)
        Check(key.compareTo(after) > 0, "internal", "bulk retry selection is not ordered")
        after = key
        seen = Math.incrementExact(seen)
        job
      }
    }

    /** Bounded canonical job lookup, in selection order, using the same view as the enumeration. */
    def load(selected: Iterator[SelectedFailed])(consume: (SelectedFailed, StoredJob) => Unit): Unit = {
      val limits = ReadLimits.of(view.maxAnswerBytes)
      val ownerBytes = owner.getBytes(UTF_8).length.toLong
      val pending = selected.buffered
      while (pending.hasNext) {
        val batch = Vector.newBuilder[SelectedFailed]
        var count = 0
        var weight = 0L
        while (pending.hasNext && count < limits.keys && pending.head.weight(ownerBytes) <= limits.answerBytes - weight) {
          val job = pending.next()
          weight = Math.addExact(weight, job.weight(ownerBytes))
          batch += job
          count += 1
        }
        // A single row can travel by point read even if the engine would refuse it in a getAll answer.
        val keys = if (count == 0) Vector(pending.next()) else batch.result()
        val loaded = if (count == 0) Vector(view.get(Job.name, keys.head.key)) else view.getAll(keys.map(job => Job.name -> job.key), Nil).rows
        keys.zip(loaded).foreach { (selected, row) =>
          val job = JobRows.value(Job, row.getOrElse(Stored.broken(Job)).body)
          Check(job.id == selected.id && job.owner == owner && job.source == selected.source && job.revision.toLong == selected.revision &&
            job.profile == profile && job.fence == selected.fence && job.state == JobState.Failed,
            "internal", "bulk retry job differs from its index")
          consume(selected, job)
        }
      }
    }
  }

  def failed(view: ReadView, owner: String, profile: String): Failed = new Failed(view, owner, profile)

  def reset(job: StoredJob, stamp: Long): StoredJob = job.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0,
    fence = Math.incrementExact(job.fence), retryEpoch = Math.incrementExact(job.retryEpoch), waitingSince = Some(JobWait.fromMillis(stamp)),
    bulk = Some(true), completed = 0, total = None, route = None, prefix = None)
}
