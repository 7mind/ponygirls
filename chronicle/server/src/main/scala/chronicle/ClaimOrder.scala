package chronicle

import java.sql.{Connection,PreparedStatement,ResultSet}
import java.time.{Instant,OffsetDateTime}
import java.util.UUID
import scala.util.Using

/** The waiting claim order's selection (claim-order DESIGN §2), run by PostgresArchive.claimInLane after
  * `supersedeEndedLeases`. One transaction:
  *  - P1: the owners of today's claim (its statement), then EVERY one's `OwnerTargets.eligible` and
  *    `ChronicleIndexing.locked`, in owner order, before any source is locked: the eligible (owner, target profile) pairs,
  *    each with its target epoch and its indexing epoch;
  *  - P2: per pair, today's `lease-exhausted` cleanup (the statements of claimHead);
  *  - P3: the lane's steps in order, each a loop of probes. A probe, inside a savepoint, locks the source of the first
  *    candidate of the step in (`waiting_since`, `session_id`) order (FOR UPDATE OF s SKIP LOCKED), then its job
  *    (FOR UPDATE SKIP LOCKED): a job whose lock is held is passed (its source excluded, the next candidate of the same
  *    step); a job whose key or predicates changed since the candidate statement (revalidated on the locked row), or
  *    whose fenced UPDATE (claimHead's text) changes no row, restarts the same step on a fresh statement. A step's next
  *    step runs only when it has no candidate; `maxProbes` probes that did not claim end the claim `Contended`. */
private[chronicle] object ClaimOrder {
  /** The server's line of its effective claim order, logged once it serves: `claim order mode=source-id lanes=L
    * largeLanes=N` or `claim order mode=waiting bulkLanes=B lanes=L largeLanes=N` (L = indexing.annotationSessions, N =
    * indexing.largeLanes). The large lanes stand at the line's end: a reader of the line as it was before them finds
    * the mode, the bulk lanes and the lanes where they were. */
  def startLine(config: Config): String = ClaimOrderMode.of(config) match {
    case ClaimOrderMode.SourceId => s"claim order mode=${ClaimOrderSetting.SourceId.key} lanes=${config.indexing.annotationSessions} largeLanes=${config.indexing.largeLanes}"
    case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => s"claim order mode=${ClaimOrderSetting.Waiting.key} bulkLanes=$bulkLanes lanes=${config.indexing.annotationSessions} largeLanes=$largeLanes"
  }
  /** Probes of one claim that may fail before it gives up (`Contended`). */
  val maxProbes = ClaimRule.maxProbes
  type Pair = ClaimRule.Pair
  val Pair = ClaimRule.Pair
  /** A point between a probe's candidate statement and its job lock, where tests let another transaction change the
    * candidate. */
  trait Race { def afterCandidate(job: UUID): Unit }
  object Race { val none: Race = new Race { def afterCandidate(job: UUID): Unit = () } }
  final case class Step(predicate: String,kind: ClaimStep)
  /** The steps of `lane` (ClaimRule.steps: a large lane sized jobs, then any; a class lane its class, then the other one, never a
    * sized job, which it defers when it sizes one above LargeJobs.windows, as today), each as its predicate on `j`. The
    * bulk predicates are equalities so that ch_jobs_class serves them in order. Include routing here so the candidate
    * statement filters before its LIMIT and the job lock rechecks it before the fenced update. */
  def steps(lane: ClaimLane,scope: ClaimScope = ClaimScope.AllOwners): List[Step] =
    ClaimRule.steps(lane).map(step => Step(predicate(step)+Jobs.laneFilter("j",scope),step.kind))
  /** What a step of the rule admits, as SQL on `j`: its class and its size, `true` for a step that admits any job. */
  private def predicate(step: ClaimRule.Step): String = {
    val bulk=step.bulk.map(value => s"j.bulk=$value")
    val sized=step.sized.map(value => if(value) Jobs.sized("j") else s"NOT ${Jobs.sized("j")}")
    val parts=bulk.toList++sized
    if(parts.isEmpty) "true" else parts.mkString(" AND ")
  }
  /** No older-revision job of the candidate's source and profile Running. OFFSET 0 keeps it a per-candidate probe of
    * ch_jobs_running: pulled up into an anti-join, the planner may read every Running row instead. */
  private val olderRunning = "NOT EXISTS(SELECT 1 FROM ch_jobs o WHERE o.session_id=j.session_id AND o.profile=j.profile AND o.state='Running' AND o.revision<j.revision OFFSET 0)"
  private val joinPairs = "JOIN unnest(?::text[],?::text[],?::bigint[],?::bigint[]) e(owner,profile,target_epoch,indexing_epoch) ON e.owner=s.owner AND e.profile=j.profile"
  private def bindPairs(c: Connection,statement: PreparedStatement,pairs: List[Pair]): Unit = {
    def array(kind: String,values: Seq[AnyRef]): java.sql.Array = c.createArrayOf(kind,values.toArray)
    statement.setArray(1,array("text",pairs.map(_.owner)))
    statement.setArray(2,array("text",pairs.map(_.profile)))
    statement.setArray(3,array("bigint",pairs.map(pair => java.lang.Long.valueOf(pair.targetEpoch))))
    statement.setArray(4,array("bigint",pairs.map(pair => java.lang.Long.valueOf(pair.indexingEpoch))))
  }
  /** The candidate statement of `step` (claim-order DESIGN §2). Five parameters whatever the number of owners: the pairs as
    * four arrays of one length, aligned by position (multi-argument unnest), and the sources passed so far in this claim. */
  def candidateSql(step: Step): String =
    s"""SELECT j.id,j.waiting_since,j.bulk,s.id AS source,s.revision,e.owner,e.profile,e.target_epoch,e.indexing_epoch
      FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id AND j.revision=s.revision AND NOT s.tombstone
      $joinPairs
      WHERE j.state IN('Queued','Running') AND (${step.predicate}) AND ${Jobs.claimable("j","e.indexing_epoch")} AND $olderRunning AND s.id<>ALL(?::uuid[])
      ORDER BY j.waiting_since,j.session_id FOR UPDATE OF s SKIP LOCKED LIMIT 1"""
  /** The candidate of `step`, its source locked. */
  private def candidate(c: Connection,step: Step,pairs: List[Pair],excluded: Vector[UUID]): Option[Candidate] =
    Using.resource(c.prepareStatement(candidateSql(step))) { statement =>
      bindPairs(c,statement,pairs)
      statement.setArray(5,c.createArrayOf("uuid",excluded.toArray[AnyRef]))
      Using.resource(statement.executeQuery()) { r =>
        Option.when(r.next())(Candidate(r.getObject("id",classOf[UUID]),instant(r,"waiting_since"),flag(r,"bulk"),r.getObject("source",classOf[UUID]),r.getInt("revision"),
          Pair(r.getString("owner"),r.getString("profile"),r.getLong("target_epoch"),r.getLong("indexing_epoch"))))
      }
    }
  /** The candidate's job locked, with what the claim records of it (ClaimFacts) and whether it still is a candidate of
    * the step: its predicates evaluated on the locked row (the claimability against `?`, the pair's indexing epoch). */
  private def lockedSql(step: Step): String =
    s"""SELECT j.session_id,j.revision,j.profile,j.state,j.lease_until,j.waiting_since,j.bulk,${Jobs.invalidated("j","?")} AS invalidated,
      ((${step.predicate}) AND ${Jobs.claimable("j","?")} AND $olderRunning) AS candidate
      FROM ch_jobs j WHERE j.id=? FOR UPDATE SKIP LOCKED"""
  private final case class Candidate(job: UUID,waitingSince: Option[Instant],bulk: Option[Boolean],source: UUID,revision: Int,pair: Pair)
  private def instant(r: ResultSet,column: String): Option[Instant] = Option(r.getObject(column,classOf[OffsetDateTime])).map(_.toInstant)
  private def flag(r: ResultSet,column: String): Option[Boolean] = Option(r.getObject(column,classOf[java.lang.Boolean])).map(_.booleanValue)
  private enum Probe {
    case Claimed(claim: Claim)
    /** The step has no candidate left. */
    case Empty
    /** The candidate's job lock is held: pass its source. */
    case Passed(source: UUID)
    /** The candidate changed between the statement and its locks: the same step again. */
    case Changed
  }

  def claim(archive: PostgresArchive,profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane,race: Race = Race.none): ClaimOutcome = archive.db.transaction { c =>
    val pairs=eligible(archive,c,profiles,scope)
    if(pairs.isEmpty) ClaimOutcome.Idle else {
      pairs.foreach(pair => leaseExhausted(c,pair))
      select(archive,c,pairs,scope,leaseSeconds,lane,race)
    }
  }
  /** P1: the statement and the locks of claimHead, for every owner before any source lock. */
  private def eligible(archive: PostgresArchive,c: Connection,profiles: Set[String],scope: ClaimScope): List[Pair] = {
    val db=archive.db
    profiles.foreach(IndexProfiles.registered(c,_))
    val scoped=Jobs.ownerFilter(scope)
    val placeholders=profiles.toList.sorted.map(_ => "?").mkString(",")
    val allowed=ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,"t.owner")
    val owners=Sql.rows(c,s"SELECT t.owner FROM ch_owner_targets t JOIN ch_users u ON u.id=t.owner AND u.enabled WHERE t.profile IN($placeholders)${scoped._1} AND $allowed ORDER BY t.owner",(profiles.toList.sorted++scoped._2)*)(_.getString(1))
    owners.flatMap { owner =>
      OwnerTargets.eligible(c,owner).filter(target => profiles.contains(target.profile)).flatMap { target =>
        val eligibility=ChronicleIndexing.locked(c,db.indexingDefaultEnabled,owner)
        Option.when(eligibility.enabled)(Pair(owner,target.profile,target.epoch,eligibility.epoch))
      }
    }
  }
  /** The same owner locks as a waiting claim, but no repairs and no change to the main attempt. Lock both the live
    * head and its job before taking the prefix. A token issued before an account change no longer excludes a take;
    * a token newer than this statement's view of the security epoch must not be stolen on a locked-row recheck. */
  def claimPrefix(archive: PostgresArchive,profiles: Set[String],leaseSeconds: Int): Option[PrefixLease] = archive.db.transaction { c =>
    val pairs=eligible(archive,c,profiles,ClaimScope.AllOwners)
    if(pairs.isEmpty) None else {
      val security=SecurityEpoch.current(c)
      val token=UUID.randomUUID()
      val sql=s"""WITH candidate AS MATERIALIZED (
        SELECT j.id,e.owner,e.target_epoch FROM ch_jobs j
        JOIN ch_sources s ON s.id=j.session_id AND s.revision=j.revision AND NOT s.tombstone
        $joinPairs
        WHERE j.prefix_target_epoch=e.target_epoch AND j.indexing_epoch=e.indexing_epoch AND ${Jobs.prefixEligible}
          AND (j.prefix_until IS NULL OR j.prefix_until<=clock_timestamp() OR j.prefix_security_epoch<?)
        ORDER BY j.id FOR NO KEY UPDATE OF s,j SKIP LOCKED LIMIT 1)
        UPDATE ch_jobs j SET prefix_token=?,prefix_lease_ready=j.prefix_ready,prefix_security_epoch=?,
          prefix_until=clock_timestamp()+make_interval(secs=>?)
        FROM candidate t WHERE j.id=t.id
        RETURNING j.id,j.session_id,j.revision,j.profile,j.run_id,j.indexing_epoch,j.prefix_first,j.prefix_ready,t.owner,t.target_epoch"""
      Using.resource(c.prepareStatement(sql)) { statement =>
        bindPairs(c,statement,pairs)
        statement.setLong(5,security)
        statement.setObject(6,token)
        statement.setLong(7,security)
        statement.setInt(8,leaseSeconds)
        Using.resource(statement.executeQuery()) { r =>
          Option.when(r.next()) {
            val source=r.getObject("session_id",classOf[UUID])
            val revision=r.getInt("revision")
            val (snap,binding,messages)=archive.claimedSnapshot(c,source,revision)
            val claim=Claim(r.getObject("id",classOf[UUID]),source,revision,-1L,r.getString("profile"),snap,r.getString("owner"),
              r.getLong("target_epoch"),r.getObject("run_id",classOf[UUID]),binding,messages,new PostgresAttempt(None),r.getLong("indexing_epoch"))
            PrefixLease(claim,token,r.getInt("prefix_first"),r.getInt("prefix_ready"))
          }
        }
      }
    }
  }
  /** P2: claimHead's `lease-exhausted` cleanup of the pair (its statements). */
  private def leaseExhausted(c: Connection,pair: Pair): Unit = {
    val exhausted=Sql.rows(c,s"""SELECT s.id FROM ch_sources s WHERE s.owner=? AND NOT s.tombstone AND EXISTS(
      SELECT 1 FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=? AND j.state='Running' AND j.indexing_epoch=? AND j.lease_until<clock_timestamp() AND j.attempts>=${Jobs.attemptLimit})
      ORDER BY s.id FOR UPDATE OF s SKIP LOCKED""",pair.owner,pair.profile,pair.indexingEpoch)(_.getObject(1,classOf[UUID]))
    exhausted.foreach { id =>
      Sql.exec(c,s"UPDATE ch_jobs SET state='Failed',error='lease-exhausted',failure_stage=NULL,lease_until=NULL,fence=fence+1 WHERE session_id=? AND profile=? AND state='Running' AND indexing_epoch=? AND lease_until<clock_timestamp() AND attempts>=${Jobs.attemptLimit}",id,pair.profile,pair.indexingEpoch)
    }
  }
  /** P3: the steps of the lane in order with one budget of failed probes. */
  private def select(archive: PostgresArchive,c: Connection,pairs: List[Pair],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane,race: Race): ClaimOutcome = {
    var failed=0
    var excluded=Vector.empty[UUID]
    def step(remaining: List[Step]): ClaimOutcome = remaining match {
      case Nil => ClaimOutcome.Idle
      case current::rest =>
        if(failed>=maxProbes) ClaimOutcome.Contended
        else probe(archive,c,pairs,scope,current,excluded,leaseSeconds,lane,race) match {
          case Probe.Claimed(claim) => ClaimOutcome.Claimed(claim)
          case Probe.Empty => step(rest)
          case Probe.Passed(source) => failed+=1; excluded:+=source; step(remaining)
          case Probe.Changed => failed+=1; step(remaining)
        }
    }
    step(steps(lane,scope))
  }
  private def probe(archive: PostgresArchive,c: Connection,pairs: List[Pair],scope: ClaimScope,step: Step,excluded: Vector[UUID],leaseSeconds: Int,lane: ClaimLane,race: Race): Probe = {
    val savepoint=c.setSavepoint()
    def undo(result: Probe): Probe = { c.rollback(savepoint); c.releaseSavepoint(savepoint); result }
    // Each step's partial index delivers its order: with few candidates the planner would rather sort a bitmap scan's rows
    // under LockRows, so a sort is ruled out for this statement only.
    Sql.exec(c,"SET LOCAL enable_sort=off")
    val found=candidate(c,step,pairs,excluded)
    Sql.exec(c,"SET LOCAL enable_sort TO DEFAULT")
    found match {
      case None => c.releaseSavepoint(savepoint); Probe.Empty
      case Some(found) =>
        val epoch=found.pair.indexingEpoch
        race.afterCandidate(found.job)
        Sql.one(c,lockedSql(step),epoch,epoch,found.job) { r =>
          val same=r.getObject("session_id",classOf[UUID])==found.source && r.getInt("revision")==found.revision && r.getString("profile")==found.pair.profile &&
            instant(r,"waiting_since")==found.waitingSince && flag(r,"bulk")==found.bulk && r.getBoolean("candidate")
          Option.when(same)(ClaimFacts(lane.index,step.kind,r.getString("state"),instant(r,"lease_until"),found.waitingSince,found.bulk,r.getBoolean("invalidated")))
        } match {
          case None => undo(Probe.Passed(found.source))
          case Some(None) => undo(Probe.Changed)
          case Some(Some(facts)) => claimed(archive,c,found,facts,scope,leaseSeconds) match {
            case None => undo(Probe.Changed)
            case Some(claim) => c.releaseSavepoint(savepoint); Probe.Claimed(claim)
          }
        }
    }
  }
  /** The fenced transition of claimHead (its UPDATE), with the pair's indexing epoch. */
  private def claimed(archive: PostgresArchive,c: Connection,found: Candidate,facts: ClaimFacts,scope: ClaimScope,leaseSeconds: Int): Option[Claim] = {
    val epoch=found.pair.indexingEpoch
    Sql.one(c,s"""UPDATE ch_jobs SET state='Running',attempts=attempts+CASE WHEN ${Jobs.invalidated("ch_jobs",epoch.toString)} THEN 0 ELSE 1 END,
      indexing_epoch=?,fence=fence+1,lease_until=clock_timestamp()+make_interval(secs=>?),completed_windows=0,total_windows=NULL${Jobs.takingLane(scope)}
      WHERE id=(SELECT id FROM ch_jobs WHERE session_id=? AND revision=? AND profile=? AND ${Jobs.claimable("ch_jobs",epoch)} FOR UPDATE SKIP LOCKED LIMIT 1)
      RETURNING id,fence,run_id,transient_range""",epoch,leaseSeconds,found.source,found.revision,found.pair.profile) { row =>
      (row.getObject("id",classOf[UUID]),row.getLong("fence"),row.getObject("run_id",classOf[UUID]),Option(row.getObject("transient_range",classOf[java.lang.Integer])).map(_.intValue))
    }.map { (id,fence,run,range) =>
      Check(id==found.job,"internal","claimed job is not the locked candidate")
      val (snap,binding,messages)=archive.claimedSnapshot(c,found.source,found.revision)
      Claim(id,found.source,found.revision,fence,found.pair.profile,snap,found.pair.owner,found.pair.targetEpoch,run,binding,messages,new PostgresAttempt(range),epoch,Some(facts))
    }
  }
}
