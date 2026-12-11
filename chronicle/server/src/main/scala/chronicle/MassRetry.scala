package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.{Connection,ResultSet}
import java.util.UUID
import scala.util.Using

/** The owner's mass retry of its failed indexing jobs on PostgreSQL: the plan and the apply of
  * [[OwnerMutations.massRetryPlan]] and [[OwnerUnit.massRetry]] (the operations `PreviewMassRetry` and
  * `ApplyMassRetry`).
  *
  * '''The selection''' is the one of the retry of failed jobs ([[RetryFailedJobs]], whose texts these statements
  * are made of): the owner's `Failed` jobs of the head revision of its sources that are not purged, at the owner's
  * target profile. It asks nothing of what a source publishes and reads no generation, chunk, search row or revision.
  * Each selected job has one of two ''treatments'', by the code of its recorded failure: ''renewed'' where that is
  * `annotation-decision-unmatched` ([[UnmatchedDecision.code]]), ''re-queued'' for every other.
  *
  * '''What an apply writes.''' Every selected job is queued as the retry of failed jobs queues it, by one update:
  * under the next fence and the next retry number, with no attempt, lease, transient failure or window count, as
  * bulk work that waits from the transaction's time. A re-queued job keeps its run and its recorded failure: the
  * rule of reuse or fail holds for it as it held. A renewed job gets another run and no recorded failure, and is made
  * a member of a rebuild's cohort under the request's id (`ch_reindex_requests`, `ch_reindex_members`, as an owner's
  * rebuild writes them, [[ReindexCohort]]) at the owner's target as it stands: its profile and its epoch, neither of
  * which the apply moves. So the run of a renewed job takes nothing of another run or of the publication, the
  * annotation model decides every window of it again, and the request's status is the cohort's
  * ([[ReindexCohort.status]]); the first publication of a member's session under that target at the member's
  * revision or a later one retires every other generation of the session, once ([[ReindexCohort.published]]). The
  * apply ends no job, retires nothing and writes no source, target, account or epoch. Every job it queues has its
  * retry number advanced, so a session that it selects is not pending by it (IndexProfiles, the waiting rule).
  *
  * '''The hash''' of a plan binds what an apply then does: the owner, its target profile and epoch, its indexing
  * epoch, and each selected job with its fence and its treatment, in the order of the jobs' ids. An apply captures
  * the selection under row locks, compares its hash with the plan's, and writes exactly the captured jobs. */
object MassRetry {
  import RetryFailedJobs.{aggregate,counts,each,eligibleJobs,ownedJobs,ownerEnabled,text}
  private val hashVersion="mass-retry-current-failed-v1"
  /** Whether the job `j` is renewed: its recorded failure is the code of a decision that does not verify. */
  private val renewedJob=s"coalesce(j.error='${UnmatchedDecision.code}',false)"
  /** The renewed jobs among `selected` rows that have `renewed` and `total_windows`: how many, the window counts
    * that they recorded added up (0 where none recorded one), and how many recorded none. */
  private def renewal(selected: String): String = s"""count(*) FILTER (WHERE $selected) AS renewed_jobs,
    coalesce(sum(total_windows) FILTER (WHERE $selected),0) AS renewed_windows,
    count(*) FILTER (WHERE $selected AND total_windows IS NULL) AS renewed_unknown"""
  private final case class Renewal(jobs: Long,windows: Long,unknown: Long)
  private def renewed(r: ResultSet): Renewal = Renewal(r.getLong("renewed_jobs"),r.getLong("renewed_windows"),r.getLong("renewed_unknown"))
  /** The owner's jobs as the plan counts them: the populations of the retry of failed jobs, each job with its
    * treatment and its recorded window count. */
  private val population=s"SELECT j.state,j.revision=s.revision AS revision_current,j.profile=? AS profile_current,$renewedJob AS renewed,j.total_windows $ownedJobs"
  private def result(totals: RetryFailedCounts,renewal: Renewal): MassRetryCounts =
    MassRetryCounts(totals.eligibleCurrentFailed-renewal.jobs,renewal.jobs,renewal.windows,renewal.unknown,totals)
  /** SHA-256 over the canonical JSON of the version, the owner, the target profile and epoch, the indexing epoch
    * and the rows of `sql` (`id`, `fence`, `renewed`), which it reads in the order of the jobs' ids. */
  private def selectionHash(c: Connection,owner: String,target: OwnerTarget,indexingEpoch: Long,sql: String,args: Sql.Param*): String = {
    val digest=MessageDigest.getInstance("SHA-256")
    def append(value: String): Unit = digest.update(value.getBytes(UTF_8))
    def string(value: String): String = Wire.canonical(Json.fromString(value))
    append(s"[${string(hashVersion)},${string(owner)},${string(target.profile)},${target.epoch},$indexingEpoch,[")
    var first=true
    each(c,sql,args*) { r =>
      if(!first) append(",")
      append(Wire.canonical(Json.arr(Json.fromString(r.getObject("id",classOf[UUID]).toString),Json.fromLong(r.getLong("fence")),Json.fromBoolean(r.getBoolean("renewed")))))
      first=false
    }
    append("]]")
    digest.digest().map(b => f"${b & 255}%02x").mkString
  }
  /** The temporary table of an apply's transaction that holds its captured selection, and the statement that makes
    * it: each selected job with the fence under which it was captured and its treatment (`renewed`, or re-queued).
    * It ends with its transaction. */
  private[chronicle] val selection="ch_mass_retry_selection"
  private[chronicle] val capture=s"CREATE TEMP TABLE $selection(id uuid PRIMARY KEY,fence bigint NOT NULL,renewed boolean NOT NULL) ON COMMIT DROP"
  /** [[OwnerMutations.massRetryPlan]] on a connection whose transaction reads one state (REPEATABLE READ). Refused
    * as the plan of the retry of failed jobs is: `unauthorized` for an owner that is not enabled, `forbidden` while
    * the owner's indexing is off. It writes nothing. */
  def preview(c: Connection,owner: String,defaultEnabled: Boolean): MassRetryPlan = {
    text(owner)
    Check(!c.getAutoCommit && Set(Connection.TRANSACTION_REPEATABLE_READ,Connection.TRANSACTION_SERIALIZABLE).contains(c.getTransactionIsolation),"internal","mass retry preview requires a repeatable-read transaction")
    ownerEnabled(c,owner,false)
    val target=OwnerTargets.read(c,owner,false)
    val epoch=ChronicleIndexing.requireEnabled(ChronicleIndexing.read(c,defaultEnabled,owner))
    val (totals,renewing)=Sql.one(c,s"SELECT $aggregate,${renewal("revision_current AND profile_current AND state='Failed' AND renewed")} FROM ($population) jobs",target.profile,owner)(r => (counts(r),renewed(r))).get
    val hash=selectionHash(c,owner,target,epoch,s"SELECT j.id,j.fence,$renewedJob AS renewed $eligibleJobs ORDER BY j.id",owner,target.profile)
    MassRetryPlan(target.profile,hash,result(totals,renewing))
  }
  /** [[OwnerUnit.massRetry]] on the connection of the owner's unit. The refusals are those of the apply of the retry
    * of failed jobs, in its order and with its texts: `invalid` for an owner or a target profile that is no text, a
    * hash that is none or a missing confirmation; `unauthorized` for an owner that is not enabled, whose row it
    * shares to the transaction's end; `unavailable` without the TEMP privilege on the database; `forbidden` while
    * the owner's indexing is off; and `conflict` for a plan that is no longer the selection. Then the target and
    * the indexing preference are held, the owner's sources locked in the order of their ids and the selection
    * captured under the locks of its jobs' rows, as that apply takes them. A refusal leaves its caller's transaction
    * to undo what the statements before it made. */
  def apply(c: Connection,owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean,defaultEnabled: Boolean): MassRetryResult = {
    text(owner); text(targetProfile)
    Check(request!=null && selectionHash!=null && selectionHash.matches("[0-9a-f]{64}") && confirm,"invalid","valid retry hash and explicit confirmation required")
    Check(!c.getAutoCommit,"internal","mass retry apply requires a transaction")
    ownerEnabled(c,owner,true)
    Check(Sql.one(c,"SELECT has_database_privilege(current_user,current_database(),'TEMP')")(_.getBoolean(1)).contains(true),"unavailable","bulk retry requires database TEMP privilege")
    val target=OwnerTargets.read(c,owner,true)
    val epoch=ChronicleIndexing.requireEnabled(ChronicleIndexing.locked(c,defaultEnabled,owner))
    each(c,"SELECT id FROM ch_sources WHERE owner=? AND NOT tombstone ORDER BY id FOR UPDATE",owner)(_ => ())
    Sql.exec(c,capture)
    val (totals,captured,renewing)=Sql.one(c,s"""WITH eligible AS MATERIALIZED (
      SELECT j.id,j.fence,$renewedJob AS renewed,j.total_windows $eligibleJobs ORDER BY j.id FOR UPDATE OF j
    ), captured AS (
      INSERT INTO pg_temp.$selection SELECT id,fence,renewed FROM eligible RETURNING id
    ), renewing AS (
      SELECT ${renewal("renewed")} FROM eligible
    ) SELECT $aggregate,(SELECT count(*) FROM captured) AS captured_count,
      (SELECT renewed_jobs FROM renewing) AS renewed_jobs,(SELECT renewed_windows FROM renewing) AS renewed_windows,(SELECT renewed_unknown FROM renewing) AS renewed_unknown
      FROM (${RetryFailedJobs.population}) jobs""",owner,target.profile,target.profile,owner) { r =>
      (counts(r),r.getLong("captured_count"),renewed(r))
    }.get
    val hash=MassRetry.selectionHash(c,owner,target,epoch,s"SELECT id,fence,renewed FROM pg_temp.$selection ORDER BY id")
    Check(target.profile==targetProfile && hash==selectionHash && captured==totals.eligibleCurrentFailed,"conflict","mass retry selection changed; preview again")
    Check(queue(c,owner,request,target,hash)==renewing.jobs,"internal","locked mass retry selection changed")
    Sql.exec(c,s"DROP TABLE pg_temp.$selection")
    MassRetryResult(request,target.profile,result(totals,renewing))
  }
  /** The one update of the captured jobs, each under the fence it was captured with and still `Failed`: lease
    * exhaustion can add failed jobs without the sources' locks, so exactly the captured set is written. They are
    * bulk work and all start waiting at this transaction's time (RetryFailedJobs.apply; claim-order spec §5.2 r5). */
  private val update=s"""UPDATE ch_jobs j SET state='Queued',attempts=0,lease_until=NULL,transient_failures=0,transient_range=NULL,
    fence=j.fence+1,annotation_retry_epoch=j.annotation_retry_epoch+1,completed_windows=0,total_windows=NULL,waiting_since=now(),bulk=true,
    run_id=CASE WHEN chosen.renewed THEN gen_random_uuid() ELSE j.run_id END,
    error=CASE WHEN chosen.renewed THEN NULL ELSE j.error END,failure_stage=CASE WHEN chosen.renewed THEN NULL ELSE j.failure_stage END
    FROM pg_temp.$selection chosen WHERE j.id=chosen.id AND j.fence=chosen.fence AND j.state='Failed'"""
  /** The writes of an apply, over the captured selection of its transaction ([[selection]]): the one update of the
    * captured jobs; the check that the update wrote as many jobs as the selection holds, of either treatment; and,
    * where a job is renewed, the request's row and a member's row for each renewed job that the update returned, at
    * `target`, with the generation that the member's session publishes. A selection without a renewed job names
    * neither of the cohort's tables. Returns the number of the members. A selection of which the update wrote
    * fewer jobs is the fault `internal`, and its caller's transaction keeps nothing. */
  private[chronicle] def queue(c: Connection,owner: String,request: UUID,target: OwnerTarget,selectionHash: String): Long = {
    val (selected,renewing)=Sql.one(c,s"SELECT count(*),count(*) FILTER (WHERE renewed) FROM pg_temp.$selection")(r => (r.getLong(1),r.getLong(2))).get
    val (written,members)=if(renewing==0) (Using.resource(c.prepareStatement(update))(_.executeLargeUpdate()),0L) else {
      // The request's result reads as a rebuild's, of the renewed jobs: a release before the mass retry treats the
      // cohort as a rebuild's, by the same statements.
      val cohort=OwnerReindexResult(request,target.profile,renewing,renewing,0L,0L)
      Sql.exec(c,"INSERT INTO ch_reindex_requests(owner,request_id,target_profile,selection_hash,result) VALUES(?,?,?,?,?::jsonb)",owner,request,target.profile,selectionHash,Wire.encode(OwnerReindexResult.codecJson,cohort).noSpaces)
      Sql.one(c,s"""WITH written AS (
        $update RETURNING j.id,j.session_id,j.revision,j.run_id,chosen.renewed
      ), members AS (
        INSERT INTO ch_reindex_members(owner,request_id,session_id,revision,job_id,run_id,target_epoch,previous_generation)
        SELECT ?,?,w.session_id,w.revision,w.id,w.run_id,?,s.published FROM written w JOIN ch_sources s ON s.id=w.session_id WHERE w.renewed RETURNING 1
      ) SELECT (SELECT count(*) FROM written),(SELECT count(*) FROM members)""",owner,request,target.epoch)(r => (r.getLong(1),r.getLong(2))).get
    }
    Check(written==selected && members==renewing,"internal","locked mass retry selection changed")
    members
  }
}
