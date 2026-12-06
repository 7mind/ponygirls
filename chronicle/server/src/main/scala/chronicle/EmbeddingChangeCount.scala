package chronicle

import cats.effect.IO
import cats.syntax.all.*
import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.Adoption
import scala.util.control.NonFatal

/** The count before a change of the embedding space
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md): for each owner that a start under a
  * destination would retarget, what that start and the jobs it queues do to each of the owner's live sessions. It
  * reads `db`, the archive of the process of `config` under the embedding identity `resolution`, and writes nothing:
  * no row of the database, and nothing outside it. It calls no model. It keeps no state: stopped, it is run again
  * from its beginning.
  *
  * '''The destination''' is the profile that the counted change moves owners to, by its four values
  * ([[EmbeddingChangeCount.Destination]]), read from the configuration and from no registry row. It is the
  * preferred profile of `config` where the start's own selection, asked by those values
  * (`EmbeddingSpaceChange.selection`), selects an owner for it: a change that the next start of this configuration
  * performs (`pending`). Where it selects none, the destination is unknown: a profile of that policy and descriptor
  * whose id and whose embedding space's id this run makes and no stored row has, for which the selection selects
  * every owner whose target is a registered profile of that policy and descriptor (`new-space`).
  *
  * '''Units.''' The list and each session's walk are one transaction each on `db`, one at a time, in the list's
  * order. A unit is read-only at REPEATABLE READ, set before its first statement, and that statement fails the unit,
  * `internal`, unless PostgreSQL reports both ([[unit]]). So every statement of a unit sees one snapshot, and
  * PostgreSQL refuses a write. A snapshot and the locks of what a unit read end with the unit; nothing is held from
  * one unit to the next. A unit runs under the pool's limits of a statement, a lock and an idle transaction, and has
  * no bound of its own.
  *
  * '''A session's class''' ([[EmbeddingChangeCount.Outcome]]) is decided in the session's unit, on that unit's
  * snapshot, by the code that a start and a job run: the row of the retargeting for this one source, with the
  * selection evaluated again for its owner (`EmbeddingSpaceChange.heads`, `rowState`, `rowHeads`); and, for a head
  * that a start would queue a job for, that job's first attempt over its expected windows, with nothing recorded
  * ([[walk]]): what the job reads of the publication (`PublishedDecisions.published`), the windows that
  * `ProblemPassages.Source` cuts from the head's stored messages, each window's input (`ProblemPassages.input`), the
  * published decision for it (`PublishedDecisions.publishedDecision`), and the decision decoded and applied as the
  * worker decodes and applies one. The job of a queued row has a run that no row names, so its own accepted work
  * holds nothing at its first attempt and no rebuild's cohort names it: for an expected window it takes the
  * published decision or fails. What the job does beyond its expected windows is pending work and is not walked.
  *
  * '''Candidates.''' `candidates` are profile ids that the caller names beside the profile of a decision's job: a
  * session whose first unmatched window holds a decision of its published run's own that is not verified is walked
  * on with them ([[continuation]]), to tell how many such sessions a retired profile id accounts for. They change no
  * session's class: a job tries no candidate.
  *
  * `reading` gives a unit its reader of the published chain and of the values of a decision's job from the one that
  * asks the database at each call: [[EmbeddingChangeCount.once]] for the command, which reads each once a unit. One
  * snapshot makes that exact: what was read once is what a read at each window returns. */
final class EmbeddingChangeCount(db: Database,config: Config,resolution: EmbeddingResolution,candidates: List[String],reading: PublishedDecisions.Reader => PublishedDecisions.Reader) {
  import EmbeddingChangeCount.*
  private val resolved: IndexProfile = db.profiles.preferred
  private val fetch=MessageFetch(config.maxIndexingBudgetBytes,admitted)
  /** One unit: a transaction of the pool that is read-only at REPEATABLE READ before its first statement, which is
    * the check that PostgreSQL has it so. */
  private def unit[A](work: Connection => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    Check(Sql.one(c,"SELECT current_setting('transaction_read_only'),current_setting('transaction_isolation')")(r => r.getString(1)=="on" && r.getString(2)=="repeatable read").contains(true),"internal",readOnly)
    work(c)
  }
  /** Whether a claim would ask the owner that the SQL expression `owner` names: its user is enabled and indexing is
    * on for it, by the claim's own two conditions with the deployment's default. */
  private def asked(owner: String): String =
    s"(EXISTS(SELECT 1 FROM ch_users u WHERE u.id=$owner AND u.enabled) AND ${ChronicleIndexing.allowsOwnerSql(db.indexingDefaultEnabled,owner)})"
  /** The selected owners for `destination`, each with its earlier target, whether a claim would ask it, and its live
    * sources, in the order of the owner ids and of the source ids. */
  private def selected(c: Connection,destination: Destination): List[Owner] =
    Sql.rows(c,s"""WITH x_moved(owner,earlier) AS MATERIALIZED (${EmbeddingSpaceChange.selection(EmbeddingSpaceChange.Destination.values)})
      SELECT m.owner,m.earlier,${asked("m.owner")},s.id FROM x_moved m LEFT JOIN ch_sources s ON s.owner=m.owner AND NOT s.tombstone
      ORDER BY m.owner,s.id""",destination.parameters*)(r => (r.getString(1),r.getString(2),r.getBoolean(3),Option(r.getObject(4,classOf[UUID]))))
      .foldRight(List.empty[Owner]) {
        case ((owner,_,_,source),head::rest) if head.id==owner => head.copy(sessions=source.toList++head.sessions)::rest
        case ((owner,earlier,indexing,source),owners) => Owner(owner,earlier,indexing,source.toList)::owners
      }
  /** The owners of live sources that the selection does not select for `destination`, by kind, each kind with its
    * owners and their published sources ([[Unselected]]). */
  private def unselected(c: Connection,destination: Destination): Unselected = {
    val counted=Sql.rows(c,s"""WITH n AS MATERIALIZED (${EmbeddingSpaceChange.Destination.values.relation}),
      x_moved(owner,earlier) AS MATERIALIZED (${EmbeddingSpaceChange.selection(EmbeddingSpaceChange.Destination.values)}),
      kept AS (
        SELECT w.owner,CASE WHEN p.profile IS NULL THEN 'unknown' WHEN p.policy<>n.policy OR p.descriptor<>n.descriptor THEN 'otherIdentity' ELSE 'atDestination' END AS kind
        FROM (SELECT DISTINCT s.owner FROM ch_sources s WHERE NOT s.tombstone) w CROSS JOIN n
          LEFT JOIN ch_owner_targets t ON t.owner=w.owner
          LEFT JOIN ch_index_profiles p ON p.profile=t.profile AND p.policy IN(${IndexProfiles.executablePolicies})
        WHERE NOT EXISTS(SELECT 1 FROM x_moved m WHERE m.owner=w.owner))
      SELECT k.kind,count(DISTINCT k.owner),
        count(*) FILTER (WHERE CASE WHEN k.kind='otherIdentity' THEN $ofAnotherSpace AND ${asked("k.owner")} ELSE s.published IS NOT NULL END)
      FROM kept k CROSS JOIN n JOIN ch_sources s ON s.owner=k.owner AND NOT s.tombstone GROUP BY k.kind""",(destination.parameters++destination.parameters)*)(r => r.getString(1) -> (r.getInt(2),r.getInt(3))).toMap
    def of(kind: String): (Int,Int) = counted.getOrElse(kind,(0,0))
    Unselected(of("atDestination")._1,of("atDestination")._2,of("otherIdentity")._1,of("otherIdentity")._2,of("unknown")._1,of("unknown")._2)
  }
  /** The list's unit: the destination, the selected owners with their live sources, and the owners that are not
    * selected. A source that arrives after it is not counted. Before anything of the archive is read it refuses,
    * `migration-required`, a database whose ledger of migrations has no row 33: the count runs no migration and
    * takes no start lock, and reads the ledger as it is. */
  private def listed(observe: Moment => Unit): Listed = unit { c =>
    // The newest migration that the count's statements need: the retargeting's heads read the claim order's columns.
    val migrated=Sql.one(c,"SELECT to_regclass('ch_schema_migrations') IS NOT NULL")(_.getBoolean(1)).contains(true) &&
      Sql.one(c,"SELECT EXISTS(SELECT 1 FROM ch_schema_migrations WHERE version=33)")(_.getBoolean(1)).contains(true)
    Check(migrated,"migration-required",migrationRequired)
    observe(Moment.Listing(c))
    val known=Destination(resolved.profile,resolved.embedding.id,resolved.policy.toString,resolved.descriptor.noSpaces,true)
    val pending=selected(c,known)
    val destination=if(pending.nonEmpty) known else known.copy(profile=s"count-embedding-change:profile:${UUID.randomUUID()}",space=s"count-embedding-change:space:${UUID.randomUUID()}",known=false)
    Listed(destination,if(pending.nonEmpty) pending else selected(c,destination),unselected(c,destination))
  }
  /** A source's row of the retargeting for `destination`, on its unit's snapshot: the head revision; the owner's
    * earlier target, where the selection still selects the owner; the state of the job that the start gives the
    * head, `Failed` or `Queued`, or none; and of what the source publishes, whether it is published under the
    * destination's profile at its head, whether it is of another space ([[ofAnotherSpace]]), and whether it is
    * published at its head by a generation whose profile no row registers. */
  private final case class Row(revision: Int,earlier: Option[String],state: Option[String],embedded: Boolean,another: Boolean,unregistered: Boolean)
  private def row(c: Connection,destination: Destination,id: UUID): Row =
    Sql.one(c,rowStatement,(destination.parameters++destination.parameters++List[Sql.Param](id,id,id))*) { r =>
      Row(r.getInt(1),Option(r.getString(2)),Option(r.getString(3)),r.getBoolean(4),r.getBoolean(5),r.getBoolean(6))
    }.getOrElse(throw DomainError("internal","a listed source has no row"))
  /** The reads of a session's messages in the session's unit: each on the unit's connection, inside a savepoint that
    * is rolled back and released when the read has ended. The rollback ends what the read set for the planner and
    * gives back the read's lock on the relation of the messages; the unit's snapshot and its other locks stay. */
  private def within(c: Connection,session: UUID,observe: Moment => Unit): StoredMessages.Reads = new StoredMessages.Reads {
    def apply[A](read: Connection => A): A = {
      val point=c.setSavepoint()
      def ended(): Unit = { c.rollback(point); c.releaseSavepoint(point) }
      // A read that failed keeps its own failure, whatever the end of its savepoint then meets.
      val answer=try read(c) catch { case failed: Throwable => try ended() catch { case NonFatal(more) => failed.addSuppressed(more) }; throw failed }
      ended()
      observe(Moment.Read(session,c))
      answer
    }
  }
  /** The first attempt of the job that a start queues for the head `revision` of `id`, over its expected windows,
    * for an owner whose earlier target is `earlier`: the session's class. `NothingExpected` where the job reads no
    * publication of the annotation identity that its revision continues, where that publication is of the
    * destination's own embedding space, and where the first window is not of published content. Else the windows
    * of the head from its start, each with the published decision for its input: `Verified` when the first window
    * that is not of published content, or the source's end, is reached; `Unmatched` at the first window that takes
    * no decision, by what stood in the decision's place. A decision that does not hash to its output hash, does not
    * decode or cannot be applied is `internal`, as the worker has it; a failure of the reader or of the cut keeps
    * its code. */
  private def walk(c: Connection,destination: Destination,id: UUID,revision: Int,earlier: String,observe: Moment => Unit): Outcome = {
    val content=RevisionContent.resolve(c,id,revision).getOrElse(throw DomainError("stale-claim","archive revision no longer exists"))
    val (_,_,count)=RevisionContent.claimed(c,content)
    // A job that a start has not made yet, and its run: no row names either.
    val published=PublishedDecisions.published(c,earlier,id,revision,count,UUID.randomUUID(),UUID.randomUUID())
    val compared=published.flatMap(_ => Sql.one(c,publicationSpace,earlier,id)(r => (r.getObject(1,classOf[UUID]),r.getString(2)))).collect { case (generation,space) if space!=destination.space => generation }
    (published,compared) match {
      case (Some(of),Some(generation)) =>
        val reader=reading(PublishedDecisions.asking(c))
        val source=ProblemPassages.Source(new StoredMessages(within(c,id,observe),content,count).reader(fetch))
        @annotation.tailrec def from(state: ProblemPassages.State,index: Int): Outcome = source.next(state.nextSource).filter(of.covers) match {
          case None => if(index>0) Outcome.Verified else Outcome.NothingExpected
          case Some(window) => PublishedDecisions.publishedDecision(c,reader,id,earlier,PublishedDecisions.noCandidates,generation,index,ProblemPassages.input(window,state.carry)) match {
            case Right(taken) => from(applied(state,window,taken.decision.value),index+1)
            case Left(unmatched) =>
              // Where the job stops. The class and the reason are fixed here, whatever a continuation then finds.
              val reason=Reason.of(unmatched)
              val continued=if(reason==Reason.Own && candidates.nonEmpty) continuation(c,id,earlier,generation,reader,source,of,state,index,observe) else Continued.Without
              Outcome.Unmatched(reason,unmatched.contentKey,continued)
          }
        }
        from(ProblemPassages.State.start(id,UUID.randomUUID()),0)
      case _ => Outcome.NothingExpected
    }
  }
  /** The continuation under candidates of a walk that stopped at the window `index` with the state `state`, where
    * the published run holds a decision of its own that is not verified for the window's input: the same walk from
    * that window on, in which the stored input hash of a decision may also be the one computed with a candidate in
    * the place of its job's profile (`PublishedDecisions.verified`), the candidates tried in their order after the
    * job's own. `Whole` when every expected window to the end of the walk then takes a decision, with the windows
    * that each candidate verified; `Short` at a window that takes none.
    *
    * It is a diagnostic of its own, in a savepoint of its own that is rolled back and released at its end: a
    * statement of it that ran or waited too long, and a failure of the walk's own code in it, end it `Unfinished`
    * and leave the unit as it was, so that the session keeps its class and the count its completeness. Any other
    * failure of the store ends the unit, as in the walk before. */
  private def continuation(c: Connection,id: UUID,earlier: String,generation: UUID,reader: PublishedDecisions.Reader,source: ProblemPassages.Source,of: PublishedContent,
      state: ProblemPassages.State,index: Int,observe: Moment => Unit): Continued = {
    val point=c.setSavepoint()
    try {
      observe(Moment.Continuing(id,c))
      @annotation.tailrec def from(state: ProblemPassages.State,index: Int,verified: Map[Int,Int]): Continued = source.next(state.nextSource).filter(of.covers) match {
        case None => Continued.Whole(verified)
        case Some(window) => PublishedDecisions.publishedDecision(c,reader,id,earlier,candidates,generation,index,ProblemPassages.input(window,state.carry)) match {
          case Right(taken) => from(applied(state,window,taken.decision.value),index+1,if(taken.place>0) verified.updated(taken.place,verified.getOrElse(taken.place,0)+1) else verified)
          case Left(_) => Continued.Short
        }
      }
      from(state,index,Map.empty)
    } catch {
      case _: DomainError => Continued.Unfinished
      case failed: java.sql.SQLException if PostgresFailures.statementCancelled(failed) || PostgresFailures.lockTimeout(failed) => Continued.Unfinished
    } finally { c.rollback(point); c.releaseSavepoint(point) }
  }
  /** The class of the source `id` for `destination`, as the unit of `c` finds the source: by its row of the
    * retargeting, and for a head that gets a queued job by that job's walk. */
  private def classed(c: Connection,destination: Destination,id: UUID,observe: Moment => Unit): Outcome = {
    val found=row(c,destination,id)
    found.state match {
      case None => Outcome.NoJob(found.embedded,found.another)
      case Some(_) if !destination.known && found.unregistered => Outcome.Unregistered
      case Some("Failed") => Outcome.CarriedFailed(found.another)
      case Some("Queued") => walk(c,destination,id,found.revision,found.earlier.getOrElse(throw DomainError("internal","a head of the retargeting without its owner's earlier target")),observe)
      case Some(_) => throw DomainError("internal","the retargeting gives a head no such state")
    }
  }
  /** A session's unit: its class for `destination`, or what ended the unit.
    *  - A failure of the walk's own code, a `DomainError` of [[classed]] that the session's job meets too: the
    *    session is `Faulty` under the failure's code.
    *  - A statement that ran or waited too long, which leaves the unit as the store's failure of the class
    *    `DeadlineExceeded` or `LockTimeout`: the session is `NotWalked`, and nothing is tried again.
    *  - Any other failure of the store (it cannot be reached, a lost connection, a fault), and any other exception,
    *    is raised: it ends the count. The unit's own check is among them: a unit that is not read-only at REPEATABLE
    *    READ is no session's fault. */
  private def session(destination: Destination,id: UUID,observe: Moment => Unit): Outcome =
    try unit { c =>
      observe(Moment.Begun(id,c))
      try classed(c,destination,id,observe) catch { case failed: DomainError => Outcome.Faulty(failed.code) }
    } catch {
      case failed: StorageFailure if failed.failureClass==StorageFailureClass.DeadlineExceeded => Outcome.NotWalked(Missed.Timeout)
      case failed: StorageFailure if failed.failureClass==StorageFailureClass.LockTimeout => Outcome.NotWalked(Missed.Lock)
    }
  /** One step of the count: a blocking section, which a stop does not interrupt, and after it a boundary at which a
    * stop that arrived meanwhile takes effect, before anything of the next step is done or printed. The boundary is
    * `IO.cede`. The runtime's loop ends a canceled fiber before its next node (cats-effect 3.7.1, `IOFiber.runLoop`:
    * `if (shouldFinalize())`), and what makes another thread's request visible to the loop is its read barrier,
    * which it makes when a fiber resumes ("insert a read barrier after every async boundary", `IOFiber.run`) and
    * otherwise only every `cancelationCheckThreshold` nodes: after a blocking section alone the request is seen in
    * practice, and after the boundary by the runtime's own rule. */
  private def step[A](work: => A): IO[A] = IO.blocking(work) <* IO.cede
  /** The count: the list, then each listed session in the list's order, each in a unit of its own; `print` is given
    * each line of [[EmbeddingChangeCount.Lines]] when what it says is complete, and `observe` each moment of the
    * walk ([[EmbeddingChangeCount.Moment]]). A stop takes effect when the step in hand has ended ([[step]]): the
    * list's unit, the lines that follow the list, a session's unit, an owner's line, the totals with the lines that
    * follow them, and the last line are a step each, and nothing is done or printed after the step in which the
    * stop arrived. The last line is a step of its own, so that a count that was stopped while its totals were being
    * written writes none. A failure of the list's unit, and what [[session]] raises, end the count where they
    * happen: no line follows, the last one included. Answers whether the count is complete: every listed session
    * was walked. An answer of an incomplete count, and no answer, decide nothing. */
  def run(observe: Moment => Unit,print: String => Unit): IO[Boolean] = IO.monotonic.flatMap { began =>
    step(listed(observe)).flatMap { list =>
      val identity=resolution.decision match {
        case _: Adoption.Kept => "kept"
        case _: Adoption.Adopted => "adopted"
        case _: Adoption.Unverified => "unverified"
      }
      val counted=step {
        Lines.head(list,resolved.profile,identity,candidates.size).foreach(print)
        observe(Moment.Listed)
      } *> list.owners.traverse { owner =>
        owner.sessions.traverse(id => step { observe(Moment.Before(id)); val outcome=session(list.destination,id,observe); observe(Moment.Classed(id,outcome)); outcome })
          .flatTap(outcomes => step(print(Lines.owner(owner,outcomes))))
          .map(owner -> _)
      }
      counted.flatMap { owners =>
        val complete=owners.forall(_._2.forall(outcome => !outcome.isInstanceOf[Outcome.NotWalked]))
        IO.monotonic.flatMap(ended => step(Lines.tail(owners,candidates.size).foreach(print)) *> step(print(Lines.last(owners,(ended-began).toSeconds))).as(complete))
      }
    }
  }
}
object EmbeddingChangeCount {
  /** The reader of a unit that reads the chain of a generation once, and once the values of each job that a decision
    * of the unit is compared under (the same specification, CC.R21): what `asked` answers is kept, an absent job's
    * answer too. The row of a decision and the row of a reference are not the reader's and are read at each window. */
  val once: PublishedDecisions.Reader => PublishedDecisions.Reader = asked => new PublishedDecisions.Reader {
    private var chains=Map.empty[UUID,List[PublishedDecisions.Version]]
    private var jobs=Map.empty[(String,UUID,UUID),Option[PublishedDecisions.JobValues]]
    def chain(generation: UUID): List[PublishedDecisions.Version] = chains.getOrElse(generation,{ val read=asked.chain(generation); chains+=generation->read; read })
    def values(profile: String,job: UUID,session: UUID): Option[PublishedDecisions.JobValues] =
      jobs.getOrElse((profile,job,session),{ val read=asked.values(profile,job,session); jobs+=(profile,job,session)->read; read })
  }
  val readOnly = "a unit of the count before a change of the embedding space is a read-only transaction at REPEATABLE READ"
  /** The refusal of a database below migration 033, in the words of the reseed of the claim order (ClaimOrderSeed). */
  val migrationRequired = "migration 033 is not applied; start this release (or run migrate) first"
  /** The candidates of the command's arguments: each a profile id of 64 lower-case hexadecimal digits, and none
    * given twice; `invalid` otherwise. Nothing is read to tell: the command judges its arguments before it reads
    * its configuration or the database. */
  def candidates(arguments: List[String]): List[String] = {
    Check(arguments.forall(_.matches("[0-9a-f]{64}")),"invalid","a candidate is a profile id of 64 lower-case hexadecimal digits")
    Check(arguments.distinct.size==arguments.size,"invalid","a candidate is given once")
    arguments
  }
  /** The command's admission of a large message's decode: at once, inside the unit. */
  private val admitted=new LargeDecodes { def apply[A](decode: => A): A = decode }
  /** The profile that the counted change moves owners to, by its four values, the descriptor as its JSON text;
    * `known`: it is the profile that the command resolved. */
  final case class Destination(profile: String,space: String,policy: String,descriptor: String,known: Boolean) {
    /** The parameters of `EmbeddingSpaceChange.Destination.values`, in its order. */
    def parameters: List[Sql.Param] = List(profile,space,policy,descriptor)
  }
  /** A selected owner of the list: its earlier target when the list's unit read it, whether a claim would ask it
    * then (`indexing`), and its live sources in the order of their ids. */
  final case class Owner(id: String,earlier: String,indexing: Boolean,sessions: List[UUID])
  /** The owners of live sources that the selection leaves, in three kinds, each with its owners and its published
    * sources. `unknown`: no target, or a target that is no registered profile of an executable policy; its
    * published sources are those whose `published` is not NULL. `otherIdentity`: a target that is such a profile of
    * another policy or descriptor than the destination's; its published sources are those of another space
    * ([[ofAnotherSpace]]) of owners that a claim would ask. `atDestination`: every other owner; its published
    * sources are those whose `published` is not NULL, and the count does not classify them. */
  final case class Unselected(atDestinationOwners: Int,atDestinationPublished: Int,otherIdentityOwners: Int,otherIdentityPublished: Int,unknownOwners: Int,unknownPublished: Int)
  final case class Listed(destination: Destination,owners: List[Owner],unselected: Unselected)
  /** Why an expected window took no decision, from what the read found in the decision's place: no version governs
    * the window because the published chain is not whole; the governing run holds nothing there; it holds a decision
    * of its own that is not verified for the input; it holds a reference. */
  enum Reason { case Chain,Absent,Own,Reference }
  object Reason {
    def of(unmatched: UnmatchedDecision): Reason = (unmatched.governingVersion,unmatched.stored) match {
      case (None,_) => Chain
      case (_,UnmatchedDecision.Held.Nothing) => Absent
      case (_,UnmatchedDecision.Held.Own) => Own
      case (_,UnmatchedDecision.Held.Reference) => Reference
    }
  }
  /** A session's class: what a start under the destination makes of its rows, and what the first attempt of a queued
    * job takes for its expected windows. */
  enum Outcome {
    /** The start makes no job for the source. `embedded`: it is published under the known destination's profile at
      * its head. `another`: it is published of another space, and is left out of semantic answers by the change. */
    case NoJob(embedded: Boolean,another: Boolean)
    /** Only with an unknown destination: published at its head by a generation whose profile no row registers, its
      * head's job under the earlier target unfinished or failed. What a start does depends on the destination. */
    case Unregistered
    /** The start carries the failure of the head's job. `another`: as for `NoJob`. */
    case CarriedFailed(another: Boolean)
    /** A queued job with no expected window: pending work as today. */
    case NothingExpected
    /** A queued job with expected windows, each of which takes its published decision. */
    case Verified
    /** A queued job that fails `annotation-decision-unmatched` at its first expected window without a decision.
      * `keyed`: the decision that was compared carries a content hash. `continued`: what the continuation under
      * candidates gave, which is no part of the class. */
    case Unmatched(reason: Reason,keyed: Boolean,continued: Continued)
    /** Its walk ended by a failure of the walk's own code, under the failure's `code`: the session's job meets the
      * same failure, which ends the worker where the code is `internal`. */
    case Faulty(code: String)
    /** Its unit ended by a statement that ran or waited too long: the session is not classed. */
    case NotWalked(why: Missed)
  }
  /** Why a session was not walked: a statement of its unit ran into the statement timeout, or waited out the lock
    * timeout. */
  enum Missed { case Timeout,Lock }
  /** What the continuation under candidates gave for an unmatched session (`EmbeddingChangeCount.continuation`). */
  enum Continued {
    /** There was none: no candidate was named, or the published run holds no decision of its own at the window. */
    case Without
    /** Every expected window to the end of the walk took a decision. `windows`: for each candidate that verified a
      * decision, by its place among the candidates from 1, the windows whose decision it verified. */
    case Whole(windows: Map[Int,Int])
    /** A window took no decision under the candidates either. */
    case Short
    /** A statement that ran or waited too long, or a failure of the walk's own code, ended it: what the candidates
      * account for is a lower bound. */
    case Unfinished
  }
  /** What the walk tells its observer, in the walk's own thread: the list's unit after its first statement; the
    * end of the list's unit; a session before its unit begins; a session's unit after its first statement; a read
    * of a session's messages that has ended; the beginning of a continuation under candidates, inside its
    * savepoint; a session's class. The command observes nothing. */
  enum Moment {
    case Listing(c: Connection)
    case Listed
    case Before(session: UUID)
    case Begun(session: UUID,c: Connection)
    case Read(session: UUID,c: Connection)
    case Continuing(session: UUID,c: Connection)
    case Classed(session: UUID,outcome: Outcome)
  }
  /** Whether the source `s` is published of another space than the destination `n`: by a generation of a registered
    * profile of an executable policy on another embedding space. Such a source is in no semantic answer under the
    * destination's space until it is embedded again. One published by a generation of the destination's space is
    * served, and one of a profile that is no such profile refuses its readers as before; neither is of another
    * space. */
  private val ofAnotherSpace =
    s"EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles gp ON gp.profile=g.profile AND gp.policy IN(${IndexProfiles.executablePolicies}) WHERE g.id=s.published AND gp.embedding_space<>n.embedding_space)"
  /** [[EmbeddingChangeCount.row]]'s statement: the parts of the retargeting's statement for one source, over the
    * destination by its values. Its parameters: the destination's four values twice (`n`; the selection), and the
    * source three times (its owner's selection; the scope of `heads`; the source itself). */
  private val rowStatement = {
    import EmbeddingSpaceChange.{heads,publishedAtHead,rowHeads,rowState,selection}
    s"""WITH n AS MATERIALIZED (${EmbeddingSpaceChange.Destination.values.relation}),
      x_moved(owner,earlier) AS MATERIALIZED (SELECT selected.* FROM (${selection(EmbeddingSpaceChange.Destination.values)}) selected JOIN ch_sources own ON own.owner=selected.owner AND own.id=?),
      heads AS MATERIALIZED (
        ${heads(" AND s.id=?")})
      SELECT s.revision,(SELECT m.earlier FROM x_moved m),(SELECT $rowState $rowHeads),$publishedAtHead,$ofAnotherSpace,
        EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=s.published AND g.revision=s.revision AND NOT EXISTS(SELECT 1 FROM ch_index_profiles gp WHERE gp.profile=g.profile))
      FROM ch_sources s CROSS JOIN n WHERE s.id=?"""
  }
  /** The published generation of a source and the embedding space of its profile, over the joins of
    * `PublishedDecisions.publication`: a job tells whether it is of another space by comparing that space with its
    * own registered profile's, and the count by comparing it with the destination's, which no row need register. */
  private val publicationSpace = s"SELECT p.id,held.embedding_space ${PublishedDecisions.publicationJoins}"
  /** The state after `window` with the stored decision `value`, decoded and applied as the worker does both: a
    * decision that does not decode, or cannot be applied, is the `internal` fault that ends the session's job. */
  private def applied(state: ProblemPassages.State,window: ProblemPassages.Window,value: io.circe.Json): ProblemPassages.State = {
    val decision=try ProblemPassages.decode(window,state.carry.nonEmpty,value) catch { case NonFatal(_) => throw DomainError("internal","invalid accepted checkpoint payload") }
    try ProblemPassages.accept(state,window,decision).state catch { case NonFatal(_) => throw DomainError("internal","invalid accepted annotation state") }
  }
  /** The numbers of an owner's line and of a total's, in the order in which a line has them. Each is a count of
    * sessions: `sessions` is the sum of the eight classes `verified`, `nothingExpected`, `unmatched`, `faulty`,
    * `carriedFailed`, `noJob`, `unregistered` and `notWalked`; `unmatched` is the sum of its four reasons, and
    * `notWalked` of its two. `unmatchedOwnKeyed` counts the `unmatchedOwn` sessions whose compared decision carries
    * a content hash; `unmatchedOwnCandidate` those whose continuation under candidates was whole, and
    * `unmatchedOwnCandidateUnfinished` those whose continuation did not end; `carriedFailedPublished` and
    * `noJobPublished` the sources of their classes that are published of another space; `noJobEmbedded` the `noJob`
    * sources that are published under the known destination's profile at their head. */
  enum Field {
    case sessions,verified,nothingExpected,unmatched,unmatchedChain,unmatchedAbsent,unmatchedOwn,unmatchedOwnKeyed,unmatchedOwnCandidate,unmatchedOwnCandidateUnfinished,
      unmatchedReference,faulty,carriedFailed,carriedFailedPublished,noJob,noJobEmbedded,noJobPublished,unregistered,notWalked,notWalkedTimeout,notWalkedLock
  }
  /** The numbers that a session of `outcome` is counted in. */
  def counted(outcome: Outcome): Set[Field] = Set(Field.sessions)++(outcome match {
    case Outcome.Verified => Set(Field.verified)
    case Outcome.NothingExpected => Set(Field.nothingExpected)
    case Outcome.Unmatched(reason,keyed,continued) => Set(Field.unmatched,reason match {
      case Reason.Chain => Field.unmatchedChain
      case Reason.Absent => Field.unmatchedAbsent
      case Reason.Own => Field.unmatchedOwn
      case Reason.Reference => Field.unmatchedReference
    })++Option.when(reason==Reason.Own && keyed)(Field.unmatchedOwnKeyed)++(continued match {
      case _: Continued.Whole => Set(Field.unmatchedOwnCandidate)
      case Continued.Unfinished => Set(Field.unmatchedOwnCandidateUnfinished)
      case Continued.Without | Continued.Short => Set.empty
    })
    case Outcome.CarriedFailed(another) => Set(Field.carriedFailed)++Option.when(another)(Field.carriedFailedPublished)
    case Outcome.NoJob(embedded,another) => Set(Field.noJob)++Option.when(embedded)(Field.noJobEmbedded)++Option.when(another)(Field.noJobPublished)
    case Outcome.Unregistered => Set(Field.unregistered)
    case Outcome.Faulty(_) => Set(Field.faulty)
    case Outcome.NotWalked(why) => Set(Field.notWalked,why match {
      case Missed.Timeout => Field.notWalkedTimeout
      case Missed.Lock => Field.notWalkedLock
    })
  })
  /** The lines of the count, on standard output. They hold owners' ids ([[Lines.ownerId]]), a profile's id, fixed
    * codes of the server, counts, and the ids of the faulty sessions and of those that were not walked; never the
    * id of another session, a candidate's id or text. */
  object Lines {
    private val prefix="embedding change count"
    private def numbers(outcomes: List[Outcome]): String = {
      val of=outcomes.flatMap(counted).groupMapReduce(identity)(_ => 1)(_+_)
      Field.values.map(field => s"$field=${of.getOrElse(field,0)}").mkString(" ")
    }
    /** What follows the list: what was counted, with the profile that the command resolved (for `pending` the
      * destination), how its identity was decided, the selected owners and their listed sessions; the owners that
      * are not selected; and, only where an owner at the destination has a published source, what the count does not
      * classify of them. */
    def head(list: Listed,resolved: String,identity: String,candidates: Int): List[String] = {
      val left=list.unselected
      List(s"$prefix: counted=${if(list.destination.known) "pending" else "new-space"} profile=$resolved identity=$identity candidates=$candidates owners=${list.owners.size} sessions=${list.owners.map(_.sessions.size).sum}",
        s"$prefix unselected atDestinationOwners=${left.atDestinationOwners} atDestinationPublished=${left.atDestinationPublished} otherIdentityOwners=${left.otherIdentityOwners} otherIdentityPublished=${left.otherIdentityPublished} unknownOwners=${left.unknownOwners} unknownPublished=${left.unknownPublished}")++
        Option.when(left.atDestinationPublished>0)(s"$prefix not classified: of the atDestinationPublished sources, those that wait today (published under another embedding space, no job of their head under the destination's profile queued or running) are in none of unmatched, carriedFailedPublished, noJobPublished and otherIdentityPublished, and are counted `waiting` by the read of a reader's progress (U7.R23)")
    }
    private def indexing(on: Boolean): String = if(on) "on" else "off"
    /** An owner's id as every line that has one holds it. An id may hold any character but U+0000
      * (DeclaredDirectoryRule), a line feed among them: it is written as it is where each of its characters is a
      * printable ASCII character other than the space, the double quote and the backslash, and otherwise as a JSON
      * string, in double quotes, with every character outside printable ASCII as `\u` and four hexadecimal digits
      * (one outside the Basic Multilingual Plane as its two surrogates). So a line is one line whatever an id
      * holds, an id is read back from its line exactly, and no id writes what reads as another line. */
    def ownerId(id: String): String =
      if(id.forall(char => char>' ' && char<='~' && char!='"' && char!='\\')) id
      else id.map {
        case '"' => "\\\""
        case '\\' => "\\\\"
        case char if char>=' ' && char<='~' => char.toString
        case char => f"\\u${char.toInt}%04x"
      }.mkString("\"","","\"")
    /** A selected owner's line, when its last session is done. */
    def owner(of: Owner,outcomes: List[Outcome]): String = s"$prefix owner=${ownerId(of.id)} indexing=${indexing(of.indexing)} ${numbers(outcomes)}"
    /** What follows the last owner, before the last line: the total of the owners that a claim would ask and the
      * total of the others; a line for each of the `candidates` candidates, in their order, by its place from 1,
      * with the sessions whose continuation was whole and in which it verified a decision, and the windows that it
      * verified in them; a line for each code under which a session was faulty, in the order of the codes; and
      * then the sessions that an operator must find, each named in a line of its own, in the list's order (the
      * owners' ids, then the sessions' ids): first each faulty session with its owner and the failure's code,
      * which is resolved before a change, then each session that was not walked with its owner and the reason,
      * which keeps a count incomplete. A line holds the failure's code and nothing of its detail, which can hold
      * sizes and values. */
    def tail(owners: List[(Owner,List[Outcome])],candidates: Int): List[String] = {
      val totals=List(true,false).map { on =>
        val of=owners.filter(_._1.indexing==on)
        s"$prefix total indexing=${indexing(on)} owners=${of.size} ${numbers(of.flatMap(_._2))}"
      }
      val outcomes=owners.flatMap(_._2)
      val whole=outcomes.collect { case Outcome.Unmatched(_,_,Continued.Whole(windows)) => windows }
      val verified=(1 to candidates).toList.map(place => s"$prefix candidate=$place sessions=${whole.count(_.contains(place))} windows=${whole.map(_.getOrElse(place,0)).sum}")
      val faulty=outcomes.collect { case Outcome.Faulty(code) => code }.groupMapReduce(identity)(_ => 1)(_+_).toList.sortBy(_._1).map((code,sessions) => s"$prefix faulty code=$code sessions=$sessions")
      val sessions=owners.flatMap((owner,of) => owner.sessions.zip(of).map((session,outcome) => (session,ownerId(owner.id),outcome)))
      val faultySessions=sessions.collect { case (session,owner,Outcome.Faulty(code)) => s"$prefix faulty session=$session owner=$owner code=$code" }
      val notWalked=sessions.collect { case (session,owner,Outcome.NotWalked(why)) => s"$prefix notWalked session=$session owner=$owner reason=${why match { case Missed.Timeout => "timeout"; case Missed.Lock => "lock" }}" }
      totals++verified++faulty++faultySessions++notWalked
    }
    /** The last line, which says `complete` only where every listed session was walked. */
    def last(owners: List[(Owner,List[Outcome])],seconds: Long): String = {
      val outcomes=owners.flatMap(_._2)
      val walked=outcomes.count(outcome => !outcome.isInstanceOf[Outcome.NotWalked])
      s"$prefix ${if(walked==outcomes.size) "complete" else "incomplete"}: $walked of ${outcomes.size} sessions walked in $seconds s"
    }
  }
}
