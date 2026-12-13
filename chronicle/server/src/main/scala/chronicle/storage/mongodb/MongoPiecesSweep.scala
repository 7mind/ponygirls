package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{PiecesSweep, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.{Attempt, Origin}
import chronicle.api.JobState
import java.util.concurrent.atomic.AtomicBoolean
import logstage.IzLogger
import ponygirls.mongodb.ReadUnit
import scala.util.control.NonFatal

/** Independent bounded walks for obsolete journal records and open attempts. The open frontier is an in-process
  * hint: after a restart only committed journal state determines whether an attempt can be swept again. */
private[mongodb] final class MongoPiecesSweep(storage: MongoStorage, budget: Int = PiecesSweep.attemptsPerPass) {
  import MongoPiecesSweep.*
  import PiecesSweep.{PortRefused, Position, PruneKey, Result, Selected}

  require(budget > 0 && budget <= PiecesSweep.attemptsPerPass)
  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("pieces sweep without joined search", None))
  private val notices = new MongoPiecesSweepNotices.Lane(storage, search, budget)
  private val running = new AtomicBoolean
  private var cursor = Option.empty[Position]

  def run(logger: IzLogger): IO[Unit] = IO.blocking(pass(logger))

  def pass(logger: IzLogger): Unit = if (running.compareAndSet(false, true)) {
    val start = cursor
    var examined = 0
    var settled = 0
    var removed = 0
    var busy = false
    def scan(after: Option[Position], through: Option[Position]): Boolean = {
      val remaining = budget - examined
      val page = storage.reading(MongoPiecesSweepJournal.seek(_, after, through, remaining))
      val rows = page.iterator
      while (rows.hasNext && !busy) {
        val selected = rows.next()
        examined += 1
        examine(selected) match {
          case Result.Busy => busy = true
          case Result.Unchanged => cursor = Some(selected.position)
          case Result.Settled(deleted) =>
            cursor = Some(selected.position)
            settled += 1
            if (deleted) removed += 1
        }
      }
      !busy && page.size < remaining
    }
    var failure = Option.empty[Throwable]
    var failedNotices = Set.empty[PruneKey]
    var refusedSession = Option.empty[java.util.UUID]
    def record(error: Throwable): Unit = {
      val cause = error match {
        case refused: PortRefused =>
          refusedSession = Some(refused.session)
          refused.getSuppressed.filterNot(_ eq refused.error).foreach(refused.error.addSuppressed)
          refused.error
        case other => other
      }
      failure match {
        case None => failure = Some(cause)
        case Some(first) => if (first ne cause) first.addSuppressed(cause)
      }
    }
    def turn(walk: => Unit): Unit = try walk catch { case NonFatal(error) => record(error) }
    def noticeRefused(key: PruneKey, error: Throwable): Unit = {
      record(error)
      failedNotices += key
    }
    try {
      turn { notices.receiptPass(logger, noticeRefused) }
      turn { notices.anchorPass(logger, failedNotices, noticeRefused) }
      turn { if (scan(start, None) && start.nonEmpty) scan(None, start); () }
      failure.foreach(throw _)
    } finally {
      try {
        if (settled > 0 || busy || refusedSession.nonEmpty) {
          val refusal = refusedSession.fold("")(id => s" refusedSession=$id")
          val line = s"pieces sweep: examined=$examined retired=$settled removed=$removed busy=$busy$refusal"
          logger.info(s"$line")
        }
      } finally running.set(false)
    }
  }

  private def examine(selected: Selected): Result = try storage.unit(SettleUnit) { unit =>
    search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
      SearchNative.writing(unit, scope) { native =>
        val journal = new MongoPiecesSweepJournal.Writing(native)
        journal.open(selected).fold[Result](Result.Unchanged) { a =>
          PiecesSweep.examine(a, journal.latest(a.key), pieces, continues(unit, a), a.stage.exists(journal.isReplacement(a, _))) {
            (last, anchor) =>
              journal.settle(a, last, anchor)
              if (last && !anchor) MongoPiecesSweepNotices.retired(unit, native, a)
          }
        }
      }
    }
  } catch {
    case refused: PortRefused if refused.getSuppressed.isEmpty && conflict(refused.error) => Result.Busy
    case error if conflict(error) => Result.Busy
  }
}

private[mongodb] object MongoPiecesSweep {
  val SettleUnit = "sweepPiecesAttempt"

  def conflict(error: Throwable): Boolean = error.getSuppressed.isEmpty &&
    StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter)

  private def continues(unit: ReadUnit, a: Attempt): Boolean = {
    val b = a.binding
    Sources.get(unit, a.key.session).exists { source =>
      !source.tombstone && source.owner == b.owner && (b.origin match {
        case Origin.PublishedFill => source.published.exists(_.generation == a.key.candidate)
        case Origin.Claimed(job, run, fence, stamp) =>
          // Lease expiry and a newer archive head are not proof that this checkpoint is obsolete.
          JobDocs.get(unit, job).exists(j => j.source == a.key.session && j.revision == b.revision && j.profile == b.profile &&
            j.state == JobState.Running && j.run == run && j.fence == fence) &&
            StagedDocs.get(unit, job, run).exists(s => s.source == a.key.session && s.generation == a.key.candidate &&
              MongoPublicationPieces.ready(s) && MongoPublicationPieces.stageIdentity(s) == stamp) &&
            MongoPublicationPieces.binding(unit, a.key.session, b.revision).contains(b.revisionBinding)
      })
    }
  }
}
