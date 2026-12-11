package chronicle

import java.sql.SQLException
import scala.concurrent.duration.*
import ponygirls.storage.{StorageFailure as IndexFailure,StorageFailureClass as IndexFailureClass}

private[chronicle] final class PostgresPiecesSweep(db: Database,units: PostgresSearchUnits) extends PiecesSweep.Lane {
  import PiecesPreparationJournal.*
  import PiecesSweep.*
  import PostgresPiecesSweep.*

  def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]] = try {
    db.trySweepTransaction { c =>
      Sql.exec(c,"LOCK TABLE ch_pieces_preparation IN ACCESS SHARE MODE NOWAIT")
      new PostgresPiecesPreparation(c).seek(after,through,limit)
    }
  } catch { case error if busy(error) => None }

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
            PiecesSweep.examine(attempt,latest,index,continues,anchor)((last,keepStage) => journal.settle(attempt,last,keepStage))
          }
      }
    }
  }.getOrElse(Result.Busy) catch {
    case refused: PortRefused if busy(refused.error) => Result.Busy
    case error if busy(error) => Result.Busy
  }
}

private[chronicle] object PostgresPiecesSweep {
  private val lockWait=250.millis
  private def busy(error: Throwable): Boolean = error.getSuppressed.isEmpty && (error match {
    case failure: StorageFailure => failure.failureClass==StorageFailureClass.LockTimeout
    case IndexFailure(IndexFailureClass.ConflictWithWriter,None) => true
    case IndexFailure(IndexFailureClass.ConflictWithWriter,Some(sql: SQLException)) =>
      sql.getSuppressed.isEmpty && PostgresFailures.lockTimeout(sql)
    case _ => false
  })
}
