package chronicle

import java.sql.{Connection,ResultSet}
import java.time.{Instant,OffsetDateTime}
import scala.util.Using

/** What a start does to the owners whose target is a profile of the deployment's annotation identity on another
  * embedding space (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 3: U7.R1 to U7.R6,
  * U7.R8, U7.R30): it retargets them. A profile's ''annotation identity'' is its policy and its descriptor; the
  * ''deployment's profile'' is the preferred profile of the declaration that the start is made for.
  *
  * [[retarget]] is the whole of it, in a start's first transaction ([[PostgresLifecycle]]), and these are all its
  * writes: the targets of the selected owners; of their live sources, the unfinished jobs of other profiles, which
  * end, with their partial answers and chain markers, which are deleted; the run of each job of another profile that
  * had failed at its source's head; for each head that has a job under its owner's earlier target, the job under the
  * deployment's profile; a row of ch_run_continuations for each such job that stands in the place of an unfinished
  * or a failed one; and one row of ch_embedding_space_changes. It writes nothing else. What follows from these writes
  * is done by code that exists: a staged generation of an ended job is abandoned by the maintenance pass, a member
  * of a rebuild's cohort whose job was ended reports superseded, a selection of a profile switch or of a rebuild
  * that was made before the start is refused afterwards (it names the earlier target and epoch), the embedding
  * parts of the runs that the ended and the failed jobs had are removed as those of any ended run, and the
  * claim-order fill of a start finds both values of every job written here.
  *
  * It is a one-way step for the release: no row keeps the targets that it replaces, and an earlier release would
  * treat the jobs that it queues as ordinary jobs and ask the annotation model for every window of them (the
  * specification above, 3.2; the preconditions of a start that retargets are the operator's and are stated in
  * docs/operations.md, "A change of the embedding model"). */
object EmbeddingSpaceChange {
  /** The error of a job that a retargeting ended: its owner's target moved to a profile of another embedding space
    * while the job was unfinished (U7.R4). No retry takes such a job: it is of a profile that is not its owner's
    * target. */
  val superseded = "embedding-space-superseded"
  /** The record of one retargeting, a row of ch_embedding_space_changes (U7.R8): `at`, the time of the start's first
    * transaction; `profile` and `space`, the deployment's profile then and its embedding space; `earlierProfiles`,
    * the distinct targets that the retargeted owners had; `owners`, the owners retargeted; `jobsEnded`, the
    * unfinished jobs that it ended; `jobsQueued`, the jobs that it queued under `profile`, one for each session that
    * will be embedded again or indexed under `space`; `failuresCarried`, the failed jobs that it wrote under
    * `profile` with their failure; `runsContinued`, the rows of ch_run_continuations that it wrote; `chainsDropped`,
    * the partial answers of the ended jobs that it deleted. The numbers are of the moment of the retargeting, not of
    * the progress since. */
  final case class Record(at: Instant,profile: String,space: String,earlierProfiles: Int,owners: Int,jobsEnded: Int,jobsQueued: Int,failuresCarried: Int,runsContinued: Int,chainsDropped: Int) {
    /** The line of a start's log for the latest record. */
    def line: String =
      s"embedding space last changed: at=$at profile=$profile space=$space earlierProfiles=$earlierProfiles owners=$owners jobsEnded=$jobsEnded jobsQueued=$jobsQueued failuresCarried=$failuresCarried runsContinued=$runsContinued chainsDropped=$chainsDropped"
  }
  object Record {
    /** The columns of ch_embedding_space_changes in the order [[read]] takes them. */
    val columns = "changed_at,profile,embedding_space,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped"
    def read(r: ResultSet): Record =
      Record(r.getObject(1,classOf[OffsetDateTime]).toInstant,r.getString(2),r.getString(3),r.getInt(4),r.getInt(5),r.getInt(6),r.getInt(7),r.getInt(8),r.getInt(9),r.getInt(10))
  }
  /** The record of the latest retargeting; none on a database that no start retargeted. */
  def latest(c: Connection): Option[Record] = Sql.one(c,s"SELECT ${Record.columns} FROM ch_embedding_space_changes ORDER BY id DESC LIMIT 1")(Record.read)

  /** The profile that owners are moved to, as the statements of this module read it: the relation `n` of its four
    * values, `(profile,embedding_space,policy,descriptor)`. `relation` is the query that gives the one row, for a
    * statement that names it `n` in its `WITH`; `joined` is the same row as a joined relation of that name. Two
    * forms, and the parts below ([[selection]], [[heads]], [[rowState]], [[rowHeads]]) are the same texts over
    * either. */
  final case class Destination private (relation: String,joined: String)
  object Destination {
    /** The registry's row of the profile that the form's one parameter names: what a start reads, which registers
      * the deployment's profile before it retargets. For a profile that no row registers there is no `n`, and nobody
      * is selected. */
    val registered: Destination = Destination("SELECT profile,embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile=?","ch_index_profiles n ON n.profile=?")
    /** The four values themselves, the form's four parameters in the relation's order, the descriptor as its JSON
      * text: for a reader that asks what a start under a profile would do before any row registers that profile
      * ([[EmbeddingChangeCount]]). A start registers its profile from the same four values, so both forms give one
      * `n` once it has. */
    val values: Destination = {
      val row="SELECT ?::text AS profile,?::text AS embedding_space,?::text AS policy,?::jsonb AS descriptor"
      Destination(row,s"($row) n ON true")
    }
  }
  /** Who is retargeted (U7.R1), over stored rows: the owners whose target `t` is a registered profile `p` of the
    * policy and the descriptor of the destination `n` (its form's parameters) on another embedding space, each with
    * that target, in the order of the owner ids. An owner whose target is of another policy or descriptor, or is not
    * a registered profile, is not selected and keeps its target. Apart from what the retargeting writes, so that a
    * reader can ask who a start would move. */
  def selection(n: Destination): String =
    s"""SELECT t.owner,t.profile FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile JOIN ${n.joined}
      WHERE t.profile<>n.profile AND p.policy=n.policy AND p.descriptor=n.descriptor AND p.embedding_space<>n.embedding_space ORDER BY t.owner"""
  /** The live sources of the selected owners (the parameter, an array of owner ids), their rows locked in the order
    * of their ids, as an owner's rebuild locks them (ReindexCohort): a purge, which takes no target row and marks its
    * source's row first, and a revision switch take effect before this or after it. */
  private val sourcesLocked =
    "SELECT count(*) FROM (SELECT s.id FROM ch_sources s WHERE s.owner=ANY(?::text[]) AND NOT s.tombstone ORDER BY s.id FOR UPDATE OF s) locked"
  /** Whether the source `s` is published under the destination's profile `n.profile` at its head: such a session is
    * embedded under the destination's space already, and gets no job (U7.R5). The profile is compared by its id
    * alone, so the answer is the same where no row registers it. */
  private[chronicle] val publishedAtHead = "EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=s.published AND g.profile=n.profile AND g.revision=s.revision)"
  /** The heads that a retargeting acts on (U7.R5), over `x_moved(owner,earlier)`, the selected owners with their
    * earlier targets, and the destination `n`: the live sources of those owners whose head revision has a job under
    * the owner's earlier target, unless the source is published under the destination's profile at its head
    * ([[publishedAtHead]]); each with that job's id, its run, its state and its place in the claim order, and with
    * `head_published`, whether the head revision is published under a registered profile of the destination's
    * policy and descriptor. `scope` narrows the sources: nothing for a start, which takes every one, and a
    * condition on `s` for a reader of one source. */
  private[chronicle] def heads(scope: String): String =
    s"""SELECT s.id,s.revision,j.id AS earlier_job,j.run_id AS earlier_run,j.state,j.attempts,j.error,j.failure_stage,j.waiting_since,j.bulk,
          EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles gp ON gp.profile=g.profile
            WHERE g.id=s.published AND g.revision=s.revision AND gp.policy=n.policy AND gp.descriptor=n.descriptor) AS head_published
        FROM x_moved m CROSS JOIN n JOIN ch_sources s ON s.owner=m.owner AND NOT s.tombstone
          JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=m.earlier
        WHERE NOT $publishedAtHead$scope"""
  /** The row of U7.R5 for a head `h` of [[heads]], in three parts that the retargeting and a reader of what it would
    * do compose alike. `carried`: the job under the earlier target had failed and the head is not published under
    * the destination's annotation identity, so the failure is carried: the job under the destination's profile is
    * Failed, with that job's error, failure stage and attempts. `rowState`: the state of the job that a head gets,
    * Failed where the failure is carried and Queued otherwise. `rowHeads`: the heads that get a job at all, which is
    * every head but one whose job under the earlier target is Complete while the head is not published under the
    * destination's annotation identity: nothing of that identity is published there to embed again, and no work is
    * pending. */
  private[chronicle] val carried = "h.state='Failed' AND NOT h.head_published"
  private[chronicle] val rowState = s"CASE WHEN $carried THEN 'Failed' ELSE 'Queued' END"
  private[chronicle] val rowHeads = "FROM heads h CROSS JOIN n WHERE NOT (h.state='Complete' AND NOT h.head_published)"
  /** The one statement that retargets (U7.R3 step 3, U7.R4, U7.R5, U7.R30, U7.R8). Its parameters: the selected owners
    * and their earlier targets, two arrays aligned by position (`x_moved`), and the deployment's profile (`n`, its
    * registered row). Every part reads the rows as they were before the statement.
    *  - `moved`: each target becomes the deployment's profile at its epoch plus one.
    *  - `heads`: the live sources of those owners whose head revision has a job under the owner's earlier target,
    *    unless the source is published under the deployment's profile at its head; with that job's id, the run and
    *    the state it has before the statement, and whether the head revision is published under a registered
    *    profile of the deployment's policy and descriptor ([[heads]]).
    *  - `ended`: every unfinished job of another profile than the deployment's (held, deferred and leased ones
    *    included) ends: Failed [[superseded]], no failure stage, its fence one higher, no lease, another run.
    *    `chains` and `markers`: its partial answers and chain markers go, as Jobs.supersede deletes them.
    *  - `closed`: every job of another profile that had failed at its source's head gets another run, and is
    *    otherwise unchanged. A Complete job and a job that failed below its source's head are not written.
    *  - `made`: the job of each head of `heads` under the deployment's profile, by the state that the job under the
    *    earlier target had. Unfinished: Queued, no attempt charged, with that job's `waiting_since` and `bulk` (now
    *    and fresh where they are NULL). Complete or Failed, the head published under the deployment's annotation
    *    identity: Queued, no attempt charged, as bulk work from the transaction's time. Failed, the head not so
    *    published: Failed, with that job's error, failure stage and attempts. Complete, the head not so published:
    *    none ([[carried]], [[rowState]], [[rowHeads]]). A row of that source, revision and profile that exists is
    *    written instead of inserted, as an owner's rebuild writes such a row: the fence one higher, another run, no
    *    lease, no transient count, its progress cleared, and its retry number 0. The job is this start's from here
    *    on: a retry that took the row in an earlier life of the profile (a return to an earlier space) does not
    *    count for the session's class (IndexProfiles, ''pending''), and the ledger of the row's annotation attempts
    *    and its partial answers, which are kept by job, run and retry number, hold nothing under the new run.
    *  - `continued`: the run of each job of `made` that stands in the place of an unfinished or a failed one
    *    continues the run that job had before the statement.
    *  - the statement itself inserts the record of the retargeting, with the transaction's time and the counts. */
  private val statement =
    s"""WITH x_moved(owner,earlier) AS MATERIALIZED (SELECT * FROM unnest(?::text[],?::text[])),
      n AS MATERIALIZED (${Destination.registered.relation}),
      moved AS (
        UPDATE ch_owner_targets t SET profile=n.profile,epoch=t.epoch+1 FROM x_moved m,n WHERE t.owner=m.owner RETURNING t.owner,m.earlier),
      heads AS MATERIALIZED (
        ${heads("")}),
      ended AS (
        UPDATE ch_jobs j SET state='Failed',error='$superseded',failure_stage=NULL,fence=j.fence+1,lease_until=NULL,run_id=gen_random_uuid()
        FROM ch_sources s JOIN x_moved m ON m.owner=s.owner CROSS JOIN n
        WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>n.profile AND j.state IN('Queued','Running') RETURNING j.id),
      chains AS (
        DELETE FROM ch_annotation_partials p USING ended e WHERE p.job_id=e.id RETURNING p.job_id),
      markers AS (
        DELETE FROM ch_annotation_active_chains a USING ended e WHERE a.job_id=e.id RETURNING a.job_id),
      closed AS (
        UPDATE ch_jobs j SET run_id=gen_random_uuid()
        FROM ch_sources s JOIN x_moved m ON m.owner=s.owner CROSS JOIN n
        WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>n.profile AND j.state='Failed' AND j.revision=s.revision RETURNING j.id),
      made AS (
        INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,error,failure_stage,waiting_since,bulk)
        SELECT gen_random_uuid(),h.id,h.revision,n.profile,
          $rowState,
          CASE WHEN $carried THEN h.attempts ELSE 0 END,
          CASE WHEN $carried THEN h.error END,
          CASE WHEN $carried THEN h.failure_stage END,
          CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.waiting_since,now()) ELSE now() END,
          CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.bulk,false) ELSE true END
        $rowHeads
        ON CONFLICT(session_id,revision,profile) DO UPDATE SET state=excluded.state,attempts=excluded.attempts,fence=ch_jobs.fence+1,run_id=gen_random_uuid(),
          annotation_retry_epoch=0,lease_until=NULL,transient_failures=0,transient_range=NULL,error=excluded.error,failure_stage=excluded.failure_stage,completed_windows=0,total_windows=NULL,
          waiting_since=excluded.waiting_since,bulk=excluded.bulk
        RETURNING id,run_id,session_id,revision,state),
      continued AS (
        INSERT INTO ch_run_continuations(job_id,run_id,ended_job,ended_run)
        SELECT made.id,made.run_id,h.earlier_job,h.earlier_run FROM made JOIN heads h ON h.id=made.session_id AND h.revision=made.revision
        WHERE h.state IN('Queued','Running','Failed') RETURNING job_id)
      INSERT INTO ch_embedding_space_changes(changed_at,profile,embedding_space,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped)
      SELECT now(),n.profile,n.embedding_space,(SELECT count(DISTINCT earlier) FROM moved),(SELECT count(*) FROM moved),(SELECT count(*) FROM ended),
        (SELECT count(*) FROM made WHERE state='Queued'),(SELECT count(*) FROM made WHERE state='Failed'),(SELECT count(*) FROM continued),(SELECT count(*) FROM chains)
      FROM n"""
  val readCommitted = "the owners of another embedding space are retargeted in a read-committed transaction"
  /** Retargets the owners that [[selection]] selects for the deployment's registered profile `profile`, in the caller's
    * transaction, which is a start's first one: after the profile is registered and every user has a target. In this
    * order (U7.R3):
    *  1. the target rows of the selected owners are locked FOR UPDATE, in the order of the owner ids;
    *  2. the live sources of those owners are locked FOR UPDATE, in the order of their ids;
    *  3. one statement moves the targets and writes the jobs, the continued runs and the record ([[statement]]).
    * A claim, every write of a claim, an ingest, a retry, a rebuild and a profile switch read the owner's target row
    * FOR SHARE or FOR UPDATE before they act, and a purge marks its source's row first: each of them takes effect
    * before the two locks or waits for the start's commit and then finds the new target and epoch, under which a
    * claim of the earlier target writes nothing. The third statement must read what those units committed, so the
    * transaction is READ COMMITTED, the level a start sets its first transaction to: a connection of another level,
    * whose snapshot could be older than its locks, is refused before anything is read, `internal`. The locks are row
    * locks; beside a serving process a start waits for, or is ended at, the table locks of its migrations before it
    * comes here (the specification above, 3.2 and 3.3; docs/operations.md, "A start beside a serving stand-by, after
    * the first application"), and a start that is ended has written nothing.
    *
    * With no owner selected nothing is locked and nothing is written, the record included: a start under the profile
    * that the owners target, a second start, a start whose owners are of another annotation identity. No temporary
    * table is made: the owners that step 1 selected are the parameters of the two statements after it. */
  def retarget(c: Connection,profile: String): Unit = {
    Check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"internal",readCommitted)
    val moved=Sql.rows(c,s"${selection(Destination.registered)} FOR UPDATE OF t",profile)(r => (r.getString(1),r.getString(2)))
    if(moved.nonEmpty) {
      def texts(values: List[String]): java.sql.Array = c.createArrayOf("text",values.toArray[AnyRef])
      Using.resource(c.prepareStatement(sourcesLocked)) { locking => locking.setArray(1,texts(moved.map(_._1))); Using.resource(locking.executeQuery())(_ => ()) }
      Using.resource(c.prepareStatement(statement)) { retargeting =>
        retargeting.setArray(1,texts(moved.map(_._1))); retargeting.setArray(2,texts(moved.map(_._2))); retargeting.setString(3,profile)
        retargeting.executeUpdate(); ()
      }
    }
  }
}
