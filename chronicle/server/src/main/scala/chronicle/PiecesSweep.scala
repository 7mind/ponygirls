package chronicle

import cats.effect.IO
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.retrieval.RetrievalUnit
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
  enum Result {
    case Unchanged, Busy
    case Settled(removed: Boolean)
  }
  trait Lane {
    /** None means the seek itself was busy, rather than that there were no rows. */
    def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]]
    def examine(selected: Selected): Result
  }
  final class PortRefused(val session: UUID,val error: Throwable) extends RuntimeException(error)

  /** The lane holds Chronicle's guards and has reread the selected open row. */
  def examine(a: Attempt,latest: Attempt,index: RetrievalUnit,continues: => Boolean,
    anchor: => Boolean)(settle: (Boolean,Boolean) => Unit): Result = {
    lazy val life=index.incarnation(a.key.session.toString)
    val detached=a.binding.indexed.exists(_.incarnation!=life)
    val last=a.number==latest.number
    // A claimed omission can still complete on a foreign headless incarnation.
    val omission=a.state==State.NotIndexable && a.binding.origin!=Origin.PublishedFill
    if(last && (!detached || omission) && continues) Result.Unchanged
    else {
      val stageAnchor = !detached && a.stage.nonEmpty && anchor
      val portWork = !detached && (a.stage.nonEmpty || a.description.nonEmpty)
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

  def run(logger: logstage.IzLogger): IO[Unit] = IO.blocking(pass(logger))

  private[chronicle] def pass(logger: logstage.IzLogger): Unit = {
    val acquired=running.compareAndSet(false,true)
    val start=if(acquired) cursor else None
    var examined=0
    var retired=0
    var removed=0
    var busy=if(acquired) 0 else 1
    var refused=Option.empty[UUID]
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
    try {
      if(acquired && scan(start,None) && start.nonEmpty) scan(None,start)
    } catch { case failure: PortRefused => refused=Some(failure.session); throw failure.error }
    finally {
      if(acquired) running.set(false)
      if(retired>0 || removed>0 || busy>0 || refused.nonEmpty) {
        val session=refused.fold("")(id => s" refusedSession=$id")
        val line=s"pieces sweep: examined=$examined retired=$retired removed=$removed busy=$busy$session"
        logger.info(s"$line")
      }
    }
  }
}
