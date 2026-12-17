package chronicle
import chronicle.api.*
import izumi.functional.bio.{Error2,F}
import java.time.Instant

trait CollectorProgressStore {
  def update(owner: String,report: CollectorProgressUpdate,receivedAt: Instant): CollectorProgressAck
  def status(owner: String): List[(CollectorProgressUpdate,Instant)]
}
final class PostgresCollectorProgressStore(db: Database) extends CollectorProgressStore {
  def update(owner: String,r: CollectorProgressUpdate,receivedAt: Instant): CollectorProgressAck = db.transaction { c =>
    Sql.lock(c,s"collector-progress:$owner")
    Check(Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled",owner)(_ => true).contains(true),"unauthorized","owner disabled")
    val old=Sql.one(c,"SELECT sequence FROM ch_collector_progress WHERE owner=? AND collector_id=?",owner,r.collectorId)(_.getLong(1))
    Check(old.nonEmpty || Sql.one(c,"SELECT count(*) FROM ch_collector_progress WHERE owner=?",owner)(_.getInt(1)).get<CollectorProgress.maxCollectors,"invalid","collector identity limit")
    if(old.exists(_>=r.sequence)) CollectorProgressAck(old.get,false)
    else {
      Sql.exec(c,"INSERT INTO ch_collector_progress(owner,collector_id,sequence,report,received_at) VALUES(?,?,?,?::jsonb,?::timestamptz) ON CONFLICT(owner,collector_id) DO UPDATE SET sequence=excluded.sequence,report=excluded.report,received_at=excluded.received_at",owner,r.collectorId,r.sequence,Wire.encode(CollectorProgressUpdate.codecJson,r).noSpaces,receivedAt.toString)
      CollectorProgressAck(r.sequence,true)
    }
  }
  def status(owner: String): List[(CollectorProgressUpdate,Instant)] = db.transaction { c =>
    Sql.rows(c,"SELECT report,received_at FROM ch_collector_progress WHERE owner=? ORDER BY collector_id LIMIT 100",owner)(r => (Wire.decode(CollectorProgressUpdate.codecJson,Sql.json(r,"report")),r.getTimestamp("received_at").toInstant))
  }
}

trait CollectorProgress[F[+_,+_]] {
  def update(i: Identity,r: CollectorProgressUpdate): F[CollectorProgress.Failure,CollectorProgressAck]
  def status(i: Identity): F[CollectorProgress.Failure,CollectorStatusResult]
}
object CollectorProgress {
  type Failure = DomainError | StorageFailure | ponygirls.storage.StorageFailure

  /** One operation of the selected CollectorProgressStore. The enabled-owner, capacity and sequence checks
    * belong to its atomic update; a rejected sequence never advances the receipt time. */
  trait Reports[F[+_,+_]] {
    def update(owner: String,report: CollectorProgressUpdate,receivedAt: Instant): F[Failure,CollectorProgressAck]
    def status(owner: String): F[Failure,List[(CollectorProgressUpdate,Instant)]]
  }

  final class Impl[F[+_,+_]: Error2](reports: Reports[F],now: F[Nothing,Instant]) extends CollectorProgress[F] {
    // Identity and the shared report validator signal refusals with DomainError. No other error is a refusal.
    private def checked(check: => Unit): F[DomainError,Unit] = F.fromEither {
      try Right(check) catch { case refused: DomainError => Left(refused) }
    }

    def update(i: Identity,r: CollectorProgressUpdate): F[Failure,CollectorProgressAck] = for {
      _ <- checked(i.requireScope(Scope.Ingest))
      _ <- F.ifThenFail(i.browser)(DomainError("forbidden","bearer transport required"))
      _ <- checked(validate(r))
      at <- now
      ack <- reports.update(i.user.id,r,at)
    } yield ack

    def status(i: Identity): F[Failure,CollectorStatusResult] = for {
      _ <- checked(i.requireScope(Scope.Read))
      observed <- now
      rows <- reports.status(i.user.id)
    } yield CollectorStatusResult(rows.map { case (r,at) => CollectorStatus(r,at.toString,observed.isAfter(at.plusSeconds(staleSeconds))) })
  }

  val maxCollectors=100
  val maxBodyBytes=64*1024
  val staleSeconds=120L
  private def identifier(value: String,max: Int): Boolean = value.nonEmpty && value.length<=max && value.matches("[A-Za-z0-9][A-Za-z0-9_.:-]*")
  def validate(r: CollectorProgressUpdate): Unit = {
    Check(identifier(r.collectorId,128) && r.error.forall(e => e.length<=64 && e.matches("[a-z][a-z0-9-]*")),"invalid","invalid collector identifier or error code")
    Check(r.sequence>0 && scala.util.Try(Instant.parse(r.startedAt)).isSuccess,"invalid","invalid collector sequence or timestamp")
    val c=r.counters
    Check(List(c.discovered,c.scanned,c.waiting,c.excluded,c.unchanged,c.enqueued,c.uploaded,c.uploadFailures,c.quarantined,c.pending,c.stopped,c.conflicts).forall(_>=0) && c.scannedBytes>=0,"invalid","invalid collector counters")
    Check(r.totalUploadBytes>=0 && r.uploadedBytes>=0 && r.uploadedBytes<=r.totalUploadBytes && r.currentUploadTotalBytes.forall(_>=0),"invalid","invalid collector byte counters")
  }
}
