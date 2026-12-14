package chronicle

import cats.effect.IO
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.retrieval.{Incarnation,RetrievalUnit}
import scala.collection.immutable.TreeMap
import scala.util.control.NonFatal

private[chronicle] object PiecesSweep {
  import PiecesPreparationJournal.*

  val attemptsPerPass=32

  final case class Position(key: Key,number: Int)
  object Position {
    def of(a: Attempt): Position = Position(a.key,a.number)
    // PostgreSQL uuid order is unsigned byte order.
    given Ordering[Position]=Ordering.by(p => (p.key.session.toString,p.key.candidate.toString,p.number))
  }
  final case class Selected(position: Position,origin: Origin)
  final case class PruneKey(session: UUID,candidate: Option[UUID])
  object PruneKey {
    given Ordering[PruneKey]=Ordering.by(k => (k.session.toString,k.candidate.fold("")(_.toString)))
  }
  enum PruneResult {
    case Removed, Deferred, Unchanged
    /** A busy row has a position; contention before selection applies to the whole notice. */
    case Busy(row: Option[Position])
  }
  enum Result {
    case Unchanged, Busy
    case Settled(removed: Boolean)
  }
  trait Lane {
    /** None means the seek itself was busy, rather than that there were no rows. */
    def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]]
    def examine(selected: Selected): Result
    def seedPrunes(limit: Int): Boolean
    def seekPrunes(after: Option[PruneKey],through: Option[PruneKey],limit: Int): Option[Vector[PruneKey]]
    def prune(key: PruneKey,after: Option[Position]): PruneResult
  }
  // Order the split seeks by the replacement index: within the prefix, ordinals run backwards.
  final case class AnchorPosition(row: Position,fill: Boolean,version: String,epoch: Long)
  object AnchorPosition {
    given Ordering[AnchorPosition]=Ordering.by(p =>
      (p.row.key.session.toString,p.row.key.candidate.toString,p.fill,p.version,p.epoch,-p.row.number))
    def of(a: Attempt): Option[AnchorPosition] = a.stage.map(t =>
      AnchorPosition(Position.of(a),a.binding.origin==Origin.PublishedFill,t.version,t.incarnation.epoch))
  }
  final case class AnchorWalk(after: AnchorPosition,epoch: Long,skipped: Boolean) {
    def at(life: Incarnation): Boolean = epoch==life.epoch
  }
  enum AnchorStep {
    case Next(walk: AnchorWalk,pruned: Boolean,busy: Boolean,yieldSource: Boolean)
    /** No row was selected. Neither advance nor discard a saved frontier. */
    case Busy
    case End
  }
  trait AnchorLane extends Lane {
    def pruneAnchor(key: PruneKey,after: Option[AnchorWalk]): AnchorStep
  }
  def detached(a: Attempt,at: Incarnation): Boolean = a.state==State.Abandoned && a.description.isEmpty &&
    a.receipt.isEmpty && a.stage.exists(_.incarnation.epoch<at.epoch)

  final class PortRefused(val session: UUID,val error: Throwable) extends RuntimeException(error)

  /** The lane holds Chronicle's guards and has reread the selected open row. */
  def examine(a: Attempt,latest: Attempt,index: RetrievalUnit,continues: => Boolean,
    anchor: => Boolean)(settle: (Boolean,Boolean) => Unit): Result = {
    val last=a.number==latest.number
    // A worker still entitled to finish must see its exact checkpoint and report any index race itself.
    if(last && continues) Result.Unchanged
    else {
      val namedLife=a.stage.map(_.incarnation).orElse(a.description.map(_.incarnation))
      val portWork=namedLife.exists(_==index.incarnation(a.key.session.toString))
      val stageAnchor=portWork && a.stage.nonEmpty && anchor
      if(portWork) try {
        a.stage match {
          case Some(token) => index.abandonStage(token)
          case None => index.abandonDescription(a.description.get)
        }
      } catch { case NonFatal(error) => throw new PortRefused(a.key.session,error) }
      settle(last,stageAnchor)
      Result.Settled(!last && !stageAnchor)
    }
  }

  /** Even a failed sweep must allow both collectors (and their reporting) to run. */
  def beforeCollection(sweep: IO[Unit],collection: IO[Unit]): IO[Unit] = sweep.attempt.flatMap {
    case Right(_) => collection
    case Left(first) => collection.attempt.flatMap { other => IO {
      other.left.toOption.filterNot(_ eq first).foreach(first.addSuppressed)
      throw first
    }}
  }
}

private[chronicle] final class PiecesSweep(lane: PiecesSweep.Lane,budget: Int) {
  import PiecesSweep.*

  require(budget>0,"pieces sweep needs a positive examination budget")
  private val running=new AtomicBoolean
  private var cursor=Option.empty[Position]
  private var pruneCursor=Option.empty[PruneKey]
  private var pruneResume=Option.empty[(PruneKey,Position)]
  private var anchorCursor=Option.empty[PruneKey]
  private var anchorResume=Option.empty[AnchorWalk]
  private var parkedAnchors=TreeMap.empty[PruneKey,AnchorWalk]
  private val lastCandidate=new UUID(-1L,-1L)

  def run(logger: logstage.IzLogger): IO[Unit] = IO.blocking(pass(logger))

  /** Seed and prune before retiring open attempts; collect only afterwards. An obsolete marker this sweep
    * creates is eligible in a later pass, even if its prior notice was already acknowledged. */
  private[chronicle] def pass(logger: logstage.IzLogger): Unit = {
    val acquired=running.compareAndSet(false,true)
    val start=if(acquired) cursor else None
    var examined=0
    var retired=0
    var removed=0
    var busy=if(acquired) 0 else 1
    var pruned=0
    var pruneExamined=0
    var deferred=0
    var pruneBusy=0
    var anchorExamined=0
    var anchorPruned=0
    var anchorBusy=0
    var seedBusy=false
    var refused=Option.empty[UUID]
    @annotation.tailrec
    def tryNotice(key: PruneKey,after: Option[Position]): Unit = if(pruneExamined<budget) {
      pruneCursor=Some(key)
      pruneResume=None
      pruneExamined+=1
      lane.prune(key,after) match {
        case PruneResult.Removed => pruned+=1
        case PruneResult.Deferred => deferred+=1
        case PruneResult.Busy(None) => pruneBusy+=1
        case PruneResult.Busy(Some(row)) =>
          pruneBusy+=1
          // A row tried and rolled back takes one place. Keep only the unfinished notice's frontier.
          pruneResume=Some((key,row))
          tryNotice(key,Some(row))
        case PruneResult.Unchanged => ()
      }
    }
    def scanPrunes(after: Option[PruneKey],through: Option[PruneKey],omit: Option[PruneKey]): Boolean = {
      val remaining=budget-pruneExamined
      if(remaining==0) false
      else lane.seekPrunes(after,through,remaining) match {
        case None => pruneBusy+=1; false
        case Some(page) =>
          page.iterator.filterNot(omit.contains).takeWhile(_ => pruneExamined<budget).foreach(tryNotice(_,None))
          page.size<remaining
      }
    }
    def scanAnchors(anchors: AnchorLane): Unit = {
      val from=anchorCursor
      val continuing=anchorResume.nonEmpty
      val order=summon[Ordering[PruneKey]]
      var wrap=false
      var more=true
      def yieldSource(key: PruneKey,walk: Option[AnchorWalk]): Unit = {
        walk.foreach(w => parkedAnchors=parkedAnchors.updated(key,w))
        // A switch can enqueue more notices for this source before the next pass. Skip its whole key range.
        anchorCursor=Some(PruneKey(key.session,Some(lastCandidate)))
        anchorResume=None
      }
      while(more && anchorExamined<budget) {
        val through=if(wrap) from else None
        val next=if(anchorResume.nonEmpty) anchorCursor
        else lane.seekPrunes(anchorCursor,through,1) match {
          case None => anchorBusy+=1; more=false; None
          case Some(page) =>
            // Merge parked frontiers with the notice seek: visiting a notice another sweeper took also forgets its cursor.
            val parked=anchorCursor.fold(parkedAnchors.iterator)(p => parkedAnchors.iteratorFrom(p).dropWhile(_._1==p))
              .nextOption().map(_._1).filter(k => through.forall(order.gteq(_,k)))
            (page.headOption++parked).minOption.filterNot(k => wrap && continuing && from.contains(k))
        }
        next match {
          case None if more && !wrap && from.nonEmpty => wrap=true; anchorCursor=None
          case None => more=false
          case Some(key) =>
            val prior=anchorResume.orElse(parkedAnchors.get(key))
            anchorCursor=Some(key)
            anchorExamined+=1
            val result=anchors.pruneAnchor(key,prior)
            parkedAnchors-=key
            result match {
              case AnchorStep.Next(walk,changed,busy,yielded) =>
                if(yielded) yieldSource(key,Some(walk)) else anchorResume=Some(walk)
                if(changed) anchorPruned+=1
                if(busy) anchorBusy+=1
              case AnchorStep.Busy =>
                anchorBusy+=1
                prior.foreach(w => parkedAnchors=parkedAnchors.updated(key,w))
                // Leave the cursor on this notice so the next seek can reach a later notice of the same source.
                anchorResume=None
              case AnchorStep.End => anchorResume=None
            }
        }
      }
    }
    def scan(after: Option[Position],through: Option[Position]): Boolean = {
      val remaining=budget-examined
      if(remaining==0) false
      else lane.seek(after,through,remaining) match {
        case None => busy+=1; false
        case Some(page) =>
          page.foreach { selected =>
            cursor=Some(selected.position)
            examined+=1
            lane.examine(selected) match {
              case Result.Unchanged => ()
              case Result.Busy => busy+=1
              case Result.Settled(row) => retired+=1; if(row) removed+=1
            }
          }
          page.size<remaining
      }
    }
    var failure=Option.empty[Throwable]
    def phase(work: => Unit): Unit = try work catch {
      case NonFatal(error) =>
        val cause=error match {
          case port: PortRefused => refused=Some(port.session); port.error
          case other => other
        }
        failure match {
          case None => failure=Some(cause)
          case Some(first) => if(first ne cause) first.addSuppressed(cause)
        }
    }
    try {
      if(acquired) {
        phase { seedBusy = !lane.seedPrunes(budget) }
        phase {
          val from=pruneCursor
          val resume=pruneResume
          resume.foreach((key,row) => tryNotice(key,Some(row)))
          if(scanPrunes(from,None,None) && from.nonEmpty) scanPrunes(None,from,resume.map(_._1))
        }
        // Separate budgets: inspecting retained replacements cannot spend the receipt or open-row budget.
        phase { lane match { case anchors: AnchorLane => scanAnchors(anchors); case _ => () } }
        // A notice deferred on open work is visited again after retirement has committed, never acknowledged early.
        phase { if(scan(start,None) && start.nonEmpty) scan(None,start); () }
      }
      failure.foreach(throw _)
    } finally {
      if(acquired) running.set(false)
      if(retired>0 || removed>0 || pruned>0 || deferred>0 || busy>0 || pruneBusy>0 || anchorPruned>0 || anchorBusy>0 || seedBusy || refused.nonEmpty) {
        val session=refused.fold("")(id => s" refusedSession=$id")
        val line=s"pieces sweep: examined=$examined retired=$retired removed=$removed pruneExamined=$pruneExamined pruned=$pruned pruneDeferred=$deferred pruneBusy=$pruneBusy anchorExamined=$anchorExamined anchorPruned=$anchorPruned anchorBusy=$anchorBusy seedBusy=$seedBusy busy=$busy$session"
        logger.info(s"$line")
      }
    }
  }
}
