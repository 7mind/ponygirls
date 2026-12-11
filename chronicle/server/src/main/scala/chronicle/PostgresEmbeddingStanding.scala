package chronicle

import chronicle.api.JobState
import java.sql.Connection
import java.util.UUID
import ponygirls.runtime.ServerTimeout
import scala.concurrent.duration.FiniteDuration

/** Standalone reads keep their existing admission and deadline classes; composable reads use [[on]] instead. */
final class PostgresEmbeddingStanding(db: Database,sources: PostgresArchive,deployment: IndexProfile,
    probeDeadline: FiniteDuration,readDeadline: FiniteDuration) extends EmbeddingStanding {
  import EmbeddingStanding.*

  private val minDeadlineMillis=1L
  Check(probeDeadline.toMillis>=minDeadlineMillis && readDeadline.toMillis>=minDeadlineMillis,
    "config","embedding standing requires Models deadlines of at least a millisecond")

  /** Use the caller's connection, snapshot and statement deadline; never open a nested transaction. The caller
    * must use at least repeatable-read isolation for `visible` (admission and counts are separate statements)
    * and apply the fresh indexing-epoch fence when exposing the result. */
  def on(c: Connection): EmbeddingStanding = new EmbeddingStanding {
    def visible(reader: String): Visible = {
      OwnerTargets.enabled(c,reader,false)
      val result=IndexProfiles.visible(c,reader,sources,deployment)
      Visible(result.unknown,result.progress)
    }
    def archive: Archive = {
      val result=IndexProfiles.archive(c,db.indexingDefaultEnabled,deployment)
      Archive(result.sessions,result.pieces)
    }
    def rebuilding: Boolean = IndexProfiles.rebuilding(c,db.indexingDefaultEnabled,deployment)
    def status(reader: String,session: UUID): ArchiveStatus =
      Sql.one(c,s"""SELECT j.state,j.indexing_epoch,${sources.indexingAllowed},${ChronicleIndexing.epochOwnerSql("s.owner")}
        FROM ch_sources s LEFT JOIN ch_owner_targets t ON t.owner=s.owner
        LEFT JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=t.profile
        WHERE s.id=? AND ${sources.visible}""",session,reader,reader,reader) { r =>
        val job=Option(r.getString(1)).map(state => (JobState.parse(state).getOrElse(throw DomainError("internal","invalid persisted job state")),r.getLong(2)))
        effective(job,r.getBoolean(3),r.getLong(4))
      }.getOrElse(throw DomainError("not-found","session not found"))
  }

  def visible(reader: String): Visible = IndexedRead.transaction(db)(c => on(c).visible(reader))
  def status(reader: String,session: UUID): ArchiveStatus = db.transaction(c => on(c).status(reader,session))
  private def within[A](lane: Database,deadline: FiniteDuration)(read: EmbeddingStanding => A): A = lane.transaction { c =>
    Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),deadline.toMillis)
    read(on(c))
  }
  def archive: Archive = within(db.background,probeDeadline)(_.archive)
  def rebuilding: Boolean = within(db,readDeadline)(_.rebuilding)
}
