package chronicle

import java.sql.{Connection,ResultSet,SQLException}
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.storage.{StorageFailure as IndexFailure,StorageFailureClass as IndexFailureClass}

private[chronicle] final class PostgresPiecesSweep(db: Database,units: PostgresSearchUnits) extends PiecesSweep.AnchorLane {
  import PiecesPreparationJournal.*
  import PiecesSweep.*
  import PostgresPiecesSweep.*

  def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]] = try {
    db.trySweepTransaction { c =>
      Sql.exec(c,"LOCK TABLE ch_pieces_preparation IN ACCESS SHARE MODE NOWAIT")
      new PostgresPiecesPreparation(c).seek(after,through,limit)
    }
  } catch { case error if busy(error) => None }

  def seedPrunes(limit: Int): Boolean = try {
    units.writePrune(lockWait)(c => seed(c,limit)).isDefined
  } catch { case error if busy(error) => false }

  def seekPrunes(after: Option[PruneKey],through: Option[PruneKey],limit: Int): Option[Vector[PruneKey]] = try {
    db.trySweepTransaction { c =>
      Sql.exec(c,"LOCK TABLE ch_pieces_prune IN ACCESS SHARE MODE NOWAIT")
      def bound(operator: String,key: Option[PruneKey]): (String,List[Sql.Param]) = key match {
        case None => ("",Nil)
        case Some(k) => (s"AND (session_id,specific,candidate)$operator(?,?,?)",notice(k))
      }
      val (lower,a)=bound(">",after)
      val (upper,b)=bound("<=",through)
      Sql.rows(c,s"""SELECT session_id,specific,candidate FROM ch_pieces_prune WHERE true $lower $upper
        ORDER BY session_id,specific,candidate LIMIT ?""",(a++b:+limit)*)(r =>
        PruneKey(r.getObject(1,classOf[UUID]),Option.when(r.getBoolean(2))(r.getObject(3,classOf[UUID])))).toVector
    }
  } catch { case error if busy(error) => None }

  private def withNotice[A](c: Connection,key: PruneKey,missing: A,deferred: A)(work: (Boolean,Option[UUID]) => A): A = {
    Sql.exec(c,"LOCK TABLE ch_pieces_prune,ch_pieces_preparation IN ROW EXCLUSIVE MODE NOWAIT")
    Sql.exec(c,"LOCK TABLE ch_sources IN ROW SHARE MODE NOWAIT")
    Sql.exec(c,"LOCK TABLE ch_staged_generations IN ACCESS SHARE MODE NOWAIT")
    // Switch, purge, tombstone repair and fill.finish all take this guard. A late *open* fill checkpoint
    // can still commit; guarded retirement requeues any marker it leaves after acknowledgement.
    val source=Sql.one(c,"SELECT tombstone,published FROM ch_sources WHERE id=? FOR NO KEY UPDATE NOWAIT",key.session)(
      r => (r.getBoolean(1),PostgresPublicationPieces.uuid(r,2)))
    if(Sql.one(c,s"SELECT 1 FROM ch_pieces_prune $matchNotice FOR UPDATE NOWAIT",notice(key)*)(_ => true).isEmpty) missing
    else source match {
      case None => acknowledge(c,key); missing // The journal itself has the source FK.
      case Some((tombstone,published)) =>
        val obsolete=tombstone || key.candidate.exists { old =>
          // Notices prove former publication. The stage-to-pointer commit consumes that stage permanently.
          !published.contains(old) && Sql.one(c,"SELECT 1 FROM ch_staged_generations WHERE generation=?",old)(_ => true).isEmpty
        }
        if(obsolete) work(tombstone,published) else deferred
    }
  }

  def prune(key: PruneKey,after: Option[Position]): PruneResult = {
    var selected=Option.empty[Position]
    try units.writePrune(lockWait) { c =>
      withNotice(c,key,PruneResult.Unchanged,PruneResult.Deferred) { (_,_) =>
        val journal=new PostgresPiecesPreparation(c)
        selected=journal.nextPrunable(key,after)
        selected match {
          case Some(row) => if(journal.removePrunable(row)) PruneResult.Removed else PruneResult.Deferred
          case None if (after.nonEmpty && journal.nextPrunable(key,None).nonEmpty) || journal.hasOpenForPrune(key) => PruneResult.Deferred
          case None =>
            // Fast path for a notice with no replacements. Otherwise the bounded source walk owns acknowledgement.
            if(journal.nextAnchor(key.session,None).isEmpty) acknowledge(c,key)
            PruneResult.Unchanged
        }
      }
    }.getOrElse(PruneResult.Busy(None)) catch { case error if busy(error) => PruneResult.Busy(selected) }
  }

  def pruneAnchor(key: PruneKey,after: Option[AnchorWalk]): AnchorStep = {
    var selected=Option.empty[(AnchorWalk,Boolean)]
    try units.writeSweepJoined(lockWait) { (c,index) =>
      withNotice[AnchorStep](c,key,AnchorStep.End,AnchorStep.End) { (tombstone,published) =>
        val journal=new PostgresPiecesPreparation(c)
        val life=index.incarnation(key.session.toString)
        // New anchors behind this frontier can only name the current life. A detach invalidates the whole proof.
        val prior=after.filter(_.at(life))
        val moved=after.nonEmpty && prior.isEmpty
        journal.nextAnchor(key.session,prior.map(_.after)) match {
          case Some(row) =>
            val next=AnchorWalk(row,life.epoch,prior.exists(_.skipped))
            selected=Some((next,moved))
            val anchor=if(row.epoch<life.epoch) journal.lockAnchor(row).filter(detached(_,life)) else None
            anchor match {
              case None => AnchorStep.Next(next,false,false,moved)
              case Some(a) =>
                val candidate=a.key.candidate
                val knowsObsolete=tombstone || key.candidate.contains(candidate)
                if(!knowsObsolete && !tryOrdinalGuard(c,a.key)) AnchorStep.Next(next.copy(skipped=true),false,true,moved)
                else {
                  val keepOrdinal= !knowsObsolete && journal.latest(a.key).exists(_.number==a.number)
                  journal.removeAnchor(a,keepOrdinal)
                  if(keepOrdinal && !published.contains(candidate) && Sql.one(c,"""SELECT 1 FROM ch_generations
                      WHERE id=? AND session_id=? AND NOT EXISTS(SELECT 1 FROM ch_staged_generations WHERE generation=?)""",
                      candidate,key.session,candidate)(_ => true).nonEmpty) requeue(c,PruneKey(key.session,Some(candidate)))
                  AnchorStep.Next(next,true,false,moved)
                }
            }
          case None =>
            if(!prior.exists(_.skipped) && journal.nextPrunable(key,None).isEmpty && !journal.hasOpenForPrune(key)) acknowledge(c,key)
            AnchorStep.End
        }
      }
    }.getOrElse(AnchorStep.Busy) catch {
      case error if busy(error) => selected.fold[AnchorStep](AnchorStep.Busy) { (walk,moved) =>
        AnchorStep.Next(walk.copy(skipped=true),false,true,moved)
      }
    }
  }

  def examine(selected: Selected): Result = try units.writeSweepJoined(lockWait) { (c,index) =>
    val Position(key,_)=selected.position
    val jobGuard=selected.origin match {
      case Origin.Claimed(job,_,_,_) => Sql.one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",
        PostgresArchive.stagingLock(job))(_.getBoolean(1)).get
      case Origin.PublishedFill => true
    }
    if(!jobGuard) Result.Busy
    else {
      // Take relation locks before any row, and source before the job or the fill gate, like switch and purge.
      Sql.exec(c,"LOCK TABLE ch_pieces_preparation IN ROW EXCLUSIVE MODE NOWAIT")
      selected.origin match {
        case _: Origin.Claimed => Sql.exec(c,"LOCK TABLE ch_sources,ch_jobs,ch_staged_generations IN ROW SHARE MODE NOWAIT")
        case Origin.PublishedFill => Sql.exec(c,"LOCK TABLE ch_sources IN ROW SHARE MODE NOWAIT")
      }
      val source=Sql.one(c,"SELECT published FROM ch_sources WHERE id=? FOR NO KEY UPDATE NOWAIT",key.session)(
        r => PostgresPublicationPieces.uuid(r,1))
      source match {
        case None => Result.Unchanged // The source FK removes all of its journal rows with it.
        case Some(_) if selected.origin==Origin.PublishedFill && !PostgresPiecesFill.tryCheckpoint(c,key) => Result.Busy
        case Some(published) =>
          val journal=new PostgresPiecesPreparation(c)
          journal.lockOpen(selected.position).filter(_.binding.origin==selected.origin).fold(Result.Unchanged) { attempt =>
            val latest=journal.latest(key).get
            def continues: Boolean = attempt.binding.origin match {
              case Origin.PublishedFill => published.contains(key.candidate)
              case Origin.Claimed(job,run,fence,stamp) =>
                // Renewal and W do not take the staging advisory lock. The source/job guards serialize them;
                // the staged row also meets the legacy sweep. Neither absence nor a changed stamp can be undone.
                Sql.one(c,"SELECT state='Running' AND run_id=? AND fence=? FROM ch_jobs WHERE id=? FOR SHARE NOWAIT",
                  run,fence,job)(_.getBoolean(1)).contains(true) &&
                  Sql.one(c,"""SELECT xmin::text,ctid::text FROM ch_staged_generations
                    WHERE generation=? AND job_id=? AND run_id=? FOR SHARE NOWAIT""",key.candidate,job,run)(r =>
                    PostgresPublicationPieces.StagedWrite(r.getString(1),r.getString(2)).journalIdentity).contains(stamp)
            }
            def anchor: Boolean = attempt.stage.exists(t => journal.replacement(key,attempt.binding.origin==Origin.PublishedFill,
              t.version,t.incarnation).exists(_.number==attempt.number))
            PiecesSweep.examine(attempt,latest,index,continues,anchor) { (last,keepStage) =>
              journal.settle(attempt,last,keepStage)
              // A fill checkpoint can commit after the pointer has moved and its notice has found no open row.
              // A fill row itself proves former publication; pointer inequality alone proves nothing for a claim.
              if(last && !keepStage) {
                val tombstone=Sql.one(c,"SELECT tombstone FROM ch_sources WHERE id=?",key.session)(_.getBoolean(1)).get
                val obsolete=if(tombstone) Some(PruneKey(key.session,None))
                  else Option.when(attempt.binding.origin==Origin.PublishedFill && !published.contains(key.candidate))(
                    PruneKey(key.session,Some(key.candidate)))
                obsolete.foreach(requeue(c,_))
              }
            }
          }
      }
    }
  }.getOrElse(Result.Busy) catch {
    case refused: PortRefused if busy(refused.error) => Result.Busy
    case error if busy(error) => Result.Busy
  }
}

private[chronicle] object PostgresPiecesSweep {
  import PiecesPreparationJournal.Key
  import PiecesSweep.{Position,PruneKey}

  private val lockWait=250.millis
  private val matchNotice="WHERE session_id=? AND specific=? AND candidate=?"
  private def acknowledge(c: Connection,key: PruneKey): Unit = {
    Sql.exec(c,s"DELETE FROM ch_pieces_prune $matchNotice",notice(key)*)
    ()
  }
  private def notice(key: PruneKey): List[Sql.Param] = List(key.session,key.candidate.nonEmpty,key.candidate.getOrElse(key.session))
  private def requeue(c: Connection,key: PruneKey): Unit = {
    Sql.exec(c,"LOCK TABLE ch_pieces_prune_seed IN ROW SHARE MODE NOWAIT")
    Sql.exec(c,"LOCK TABLE ch_pieces_prune IN ROW EXCLUSIVE MODE NOWAIT")
    // Source writers and pruners share the source guard. Only the upgrade seed inserts without it.
    Sql.one(c,"SELECT 1 FROM ch_pieces_prune_seed WHERE only_row FOR SHARE NOWAIT")(_ => true)
    Sql.exec(c,"INSERT INTO ch_pieces_prune VALUES(?,?,?) ON CONFLICT DO NOTHING",notice(key)*)
    ()
  }
  /** KEY SHARE does not exclude a checkpoint insert under our source guard. Use the same candidate's
    * fill gate and conflict with preparation's NO KEY UPDATE on the exact staged generation. A missing
    * staged UUID cannot be recreated. No wait is allowed: these writers can already hold a journal lock. */
  private def tryOrdinalGuard(c: Connection,key: Key): Boolean = {
    if(!PostgresPiecesFill.tryCheckpoint(c,key)) false
    else {
      Sql.exec(c,"LOCK TABLE ch_staged_generations IN ROW SHARE MODE NOWAIT")
      Sql.one(c,"SELECT 1 FROM ch_staged_generations WHERE generation=? FOR SHARE NOWAIT",key.candidate)(_ => true)
      true
    }
  }
  private def coordinates(p: Position): List[Sql.Param] = List(p.key.session,p.key.candidate,p.number)
  private def position(r: ResultSet,from: Int): Position =
    Position(Key(r.getObject(from,classOf[UUID]),r.getObject(from+1,classOf[UUID])),r.getInt(from+2))

  private def seed(c: Connection,limit: Int): Unit = {
    Sql.exec(c,"LOCK TABLE ch_pieces_prune_seed IN ROW EXCLUSIVE MODE NOWAIT")
    val cursor=Sql.one(c,"""SELECT high_session,high_candidate,high_attempt,after_session,after_candidate,after_attempt
      FROM ch_pieces_prune_seed WHERE only_row FOR UPDATE NOWAIT""")(r => (position(r,1),Option.when(r.getObject(4)!=null)(position(r,4))))
    cursor.foreach { (high,after) =>
      Sql.exec(c,"LOCK TABLE ch_sources,ch_generations,ch_staged_generations,ch_pieces_preparation IN ACCESS SHARE MODE NOWAIT")
      Sql.exec(c,"LOCK TABLE ch_pieces_prune IN ROW EXCLUSIVE MODE NOWAIT")
      val (lower,args)=after.fold(("",List.empty[Sql.Param]))(p => ("AND (session_id,candidate,attempt)>(?,?,?)",coordinates(p)))
      // A receipt or a fill row witnesses a past publication. For a claimed row without either, the legacy
      // generation survives its switch but not abandoned-stage removal (which deletes it with the staging row).
      // No source write lock is needed to seed: a move missed by this snapshot commits its own notice. A notice
      // seen here needs no insert, even if a concurrent prune now finishes it. The list has no source FK to lock.
      val last=Sql.one(c,s"""WITH batch AS MATERIALIZED (
          SELECT session_id,candidate,attempt,binding_kind,installed_pin,remaining_epoch FROM ch_pieces_preparation
          WHERE (session_id,candidate,attempt)<=(?,?,?) $lower ORDER BY session_id,candidate,attempt LIMIT ?
        ), notices AS (
          SELECT DISTINCT s.id AS session_id,NOT s.tombstone AS specific,
            CASE WHEN s.tombstone THEN s.id ELSE b.candidate END AS candidate
          FROM batch b JOIN ch_sources s ON s.id=b.session_id
          WHERE s.tombstone OR (s.published IS DISTINCT FROM b.candidate
            AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=b.candidate)
            AND (b.installed_pin IS NOT NULL OR b.remaining_epoch IS NOT NULL OR b.binding_kind='published-fill'
              OR EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=b.candidate AND g.session_id=s.id)))
        ), enqueue AS (
          INSERT INTO ch_pieces_prune SELECT n.* FROM notices n
          WHERE NOT EXISTS(SELECT 1 FROM ch_pieces_prune p WHERE (p.session_id,p.specific,p.candidate)=(n.session_id,n.specific,n.candidate))
          ON CONFLICT DO NOTHING
        ) SELECT session_id,candidate,attempt FROM batch ORDER BY session_id DESC,candidate DESC,attempt DESC LIMIT 1""",
        (coordinates(high)++args:+limit)*)(position(_,1))
      last.filter(_!=high) match {
        case None => Sql.exec(c,"DELETE FROM ch_pieces_prune_seed WHERE only_row")
        case Some(p) => Sql.exec(c,
          "UPDATE ch_pieces_prune_seed SET after_session=?,after_candidate=?,after_attempt=? WHERE only_row",coordinates(p)*)
      }
    }
  }

  private def busy(error: Throwable): Boolean = error.getSuppressed.isEmpty && (error match {
    case failure: StorageFailure => failure.failureClass==StorageFailureClass.LockTimeout
    case IndexFailure(IndexFailureClass.ConflictWithWriter,None) => true
    case IndexFailure(IndexFailureClass.ConflictWithWriter,Some(sql: SQLException)) =>
      sql.getSuppressed.isEmpty && PostgresFailures.lockTimeout(sql)
    case _ => false
  })
}
