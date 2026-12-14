package chronicle.storage.clickhouse

import chronicle.{CollectorProgress, IndexingStage, Wire}
import chronicle.api.{CollectorProgressUpdate, JobState as ProductState}
import chronicle.storage.transfer.{Manifest as M, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{Columns, ReadView, Row, UnitLimits}

private[clickhouse] trait ClickHouseTransferWorkQueueCodec {
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferKindSeam.{Cost, NativeIdentity}
  import ChronicleKinds.{JobKey, JobQ}

  final class Plan private[ClickHouseTransferWorkQueueCodec](val key: Key, val rows: Vector[Row]) {
    import ClickHouseTransferWorkQueueScan.{LocatorBytes, NativeBytes}
    check(key, rows.forall(r => r.key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= LocatorBytes && Measure.of(r) <= NativeBytes), Refusal.Limit)
    val identities: Vector[NativeIdentity] = rows.map(r => NativeIdentity(r.kind, r.key))
    val cost: Cost = Cost(rows.size.toLong, rows.map(Measure.of).sum, rows.map(RawFiles.maxControlLine).max, 0, 0, Vector.empty, 0, Set.empty, 0)
    def admit(limits: UnitLimits): Unit = check(key, cost.versions + 1 <= limits.rows && cost.bytes + Measure.HeaderBytes <= limits.bytes && cost.largestRow <= limits.rowJson, Refusal.Limit)
    /** Call on the promoting writer before its first put. A pre-existing row is never replaced. */
    def checkFresh(unit: ReadView): Unit = {
      if (key.kind == Logical.Collector) {
        val owner = key.parts.head.asInstanceOf[Part.Text].value
        check(key, ClickHouseTransferWorkQueueScan.exists(unit, key, ChronicleKinds.User.name, ChronicleKinds.User.key(owner)), Refusal.MissingLink)
      }
      val addresses = if (key.kind != Logical.Job || rows.exists(_.kind == JobQ.name)) identities else identities :+ NativeIdentity(JobQ.name, rows.head.key)
      addresses.foreach { id => check(key, !ClickHouseTransferWorkQueueScan.exists(unit, key, id.kind, id.key), Refusal.Duplicate) }
    }
    def admitRead(answerBytes: Long): Unit = rows.foreach { r =>
      val reverseWidth = ClickHouseTransferWorkQueueScan.Lookahead
      val width = if (r.kind == JobRows.kind.name) ClickHouseTransferWorkQueueScan.InspectPerPage + 1 else reverseWidth
      check(key, Measure.of(r) <= (answerBytes - 512) / 8 && (key.kind != Logical.Job ||
        r.key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= (answerBytes - 128) / (width * 8L) - 32), Refusal.Limit)
    }
  }
  /** Frozen preflight. The primary key is already unique in manifest order; the native key for
    * (source, revision, profile) is another uniqueness requirement. Retain bounded keys, no rows. */
  final case class JobPopulation private (totals: Map[String,Long], buckets: Map[Int,Int], names: Set[String], keyBytes: Long) {
    def add(row: Record.Job, plan: Plan): JobPopulation = {
      import ClickHouseTransferWorkQueueScan as cap
      val k=key(row); check(k,k == plan.key)
      val bucket=rangeOf(k); val n=buckets.getOrElse(bucket,0)+1
      check(k,n <= cap.JobPrefix && names.size < cap.Jobs,Refusal.Limit)
      val unique=plan.identities.find(_.kind == JobKey.name).get.key
      check(k,!names(unique),Refusal.Duplicate)
      val charge=keyBytes + 128L + 4L*unique.length
      check(k,charge <= cap.PhysicalBytes,Refusal.Limit)
      val next=plan.rows.foldLeft(totals) { (cost,r) =>
        val bytes=cost.getOrElse(r.kind,0L)+Measure.of(r); check(k,bytes <= cap.PhysicalBytes,Refusal.Limit); cost.updated(r.kind,bytes)
      }
      JobPopulation(next,buckets.updated(bucket,n),names+unique,charge)
    }
  }
  object JobPopulation { def empty: JobPopulation = JobPopulation(Map.empty,Map.empty,Set.empty,0L) }
  private[clickhouse] def jobKey(j: StoredJob): Key = Key(Logical.Job, Vector(Part.Id(j.id)))
  private[clickhouse] def jobRows(job: StoredJob): Vector[Row] = JobRows.rows(job).toVector :+
    Row(JobKey.name, JobKey.key(job.source, job.revision, job.profile), JobRows.kind.key(job.id), Columns.empty)
  private[clickhouse] def record(j: StoredJob): Record.Job = {
    val k = jobKey(j)
    check(k, j.state != ProductState.Running, Refusal.LiveWork)
    check(k, j.state == ProductState.Queued || j.until.isEmpty)
    check(k, j.failureStage.forall(value => IndexingStage.values.exists(_.toString == value)))
    check(k, j.error.forall(_.length <= JobRows.ErrorChars), Refusal.Limit)
    check(k, j.waitingSince.forall(_.microseconds.isValidLong), Refusal.QueuePrecision)
    Record.Job(j.id, RevisionId(j.source, j.revision), j.profile, j.run, JobState.valueOf(j.state.toString), j.attempts, j.fence,
      j.until.map(ClickHouseJobTimes.instant), j.error, j.failureStage, j.completed, j.total, j.retryEpoch, j.consecutive, None, j.indexingEpoch,
      j.waitingSince.map(_.instant), j.bulk)
  }
  /** checkedSource must be the closed kind-18 link of this revision. A job installed before
    * its first native take has no lease authority. Later WORK promotion sets kept in the same
    * lifecycle as the installed window rows of the job/run/retry epoch, not from progress. */
  def prepareJob(row: Record.Job, checkedSource: Record.Source): Plan = {
    val k = key(row)
    check(k, !checkedSource.tombstone && checkedSource.session == row.revision.session && row.revision.revision > 0 && row.revision.revision <= checkedSource.revision, Refusal.MissingLink)
    check(k, row.transientRange.isEmpty, Refusal.UnrepresentableStaging)
    check(k, row.holdUntil.isEmpty || row.state == JobState.Queued)
    check(k, Keys.fits(checkedSource.owner) && Keys.fits(row.profile) && row.error.forall(_.length <= JobRows.ErrorChars), Refusal.Limit)
    check(k, row.failureStage.forall(s => IndexingStage.values.exists(_.toString == s)), Refusal.UnrepresentableStaging)
    check(k, java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(checkedSource.owner), Refusal.InvalidBytes)
    val hold = row.holdUntil.map(at => ClickHouseTransferUploadsChecks.micros(at, k)) // t1's range, not a body's range
    val wait = row.waitingSince.map(at => JobWait.fromMicros(checked(k, Refusal.QueuePrecision)(ClickHouseJobTimes.micros(at))))
    val job = StoredJob(row.job, row.revision.session, checkedSource.owner, row.revision.revision, row.profile, ProductState.parse(row.state.toString).get,
      row.fence, row.run, row.attempts, hold, row.error, row.failureStage, row.completedWindows, row.totalWindows, row.indexingEpoch, 0L, wait, row.bulk,
      row.transientFailures, row.retryEpoch)
    val rows = jobRows(job) ++ Option.when(job.unfinished)(JobRows.queue(job))
    checked(k, Refusal.InvalidRecord)(check(k, M.encode(record(JobRows.value(JobRows.kind, rows.head.body))) == M.encode(row)))
    new Plan(k, rows)
  }

  // The maximum 128 KiB report installed a 131,891-byte row (including engine row overhead).
  // Its preparation allocated 24.8 MB cumulatively; one read in the full order allocated 10.9 MB
  // on the reading thread, not live peaks. A route body is at most 64 KiB before decoding.
  val ReportBytes = 2L * CollectorProgress.maxBodyBytes
  val ReportBodyBytes = ReportBytes + 1024L
  private def canonical(json: Json, k: Key): Bytes = new ClickHouseTransferRegistryBlocks.Materialization(ReportBytes).canonical(json, k).getOrElse(refuse(k, Refusal.Limit))
  private[clickhouse] def collector(k: Key, row: Row): Record.Collector = {
    ClickHouseTransferRegistryBlocks.syntax(row.body, k)
    val (kept, expected) = checked(k, Refusal.InvalidRecord)(CollectorRow.checked(row, canonical(_, k)))
    val encoded = Wire.encode(CollectorProgressUpdate.codecJson, kept.report)
    check(k, expected == canonical(encoded, k), Refusal.UnrepresentableStaging)
    val result: Record.Collector = Record.Collector(kept.owner, kept.report.collectorId, kept.report.sequence, Value.SemanticJson(encoded), kept.received)
    check(k, key(result) == k && row.columns == Columns.empty.copy(n1 = result.sequence))
    result
  }
  def prepareCollector(row: Record.Collector): Plan = {
    ClickHouseTransferWorkQueueScan.locator(row)
    val k = key(row)
    val raw = row.report match {
      case Value.SemanticJson(json) => json
      case Value.Blocked(ValueForm.SemanticJson, _) => refuse(k, Refusal.Limit)
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    val expected = canonical(raw, k) // admit before decoding even numbers ignored by the decoder
    val report = checked(k, Refusal.InvalidRecord)(Wire.decode(CollectorProgressUpdate.codecJson, raw))
    check(k, row.collector == report.collectorId && row.sequence == report.sequence)
    val decoded = Wire.encode(CollectorProgressUpdate.codecJson, report)
    check(k, canonical(decoded,k) == expected, Refusal.UnrepresentableStaging)
    val native = CollectorRow.row(StoredReport(row.owner, report, row.receivedAt))
    check(k, native.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong <= ReportBodyBytes, Refusal.Limit)
    check(k, M.encode(collector(k,native)) == M.encode(row))
    new Plan(k, Vector(native))
  }
}
