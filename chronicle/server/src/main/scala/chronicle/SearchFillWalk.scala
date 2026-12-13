package chronicle

import cats.effect.{IO,Ref}
import cats.syntax.all.*
import java.util.UUID
import scala.concurrent.duration.*

private[chronicle] object SearchFillWalk {
  enum HeadOutcome { case Installed,Replaced,Current,Detached,Unrepresentable }
  enum PieceDecision { case Current,Absent,Fill }

  /** A jobless walk over materialized, strictly advancing UUID seeks. No snapshot survives a call.
    * Preflight verifies the prepared layout and deployment identity; it never adopts or repairs either.
    * Repair rereads authoritative source, upload and target state under its write guards; a walked row
    * is not a warrant to install it. `headBusy` recognizes only a clean, rolled-back refusal.
    * The driver calls beforeWrite/beforePieces before each write attempt, outside its storage unit;
    * pacing follows a new pieces install, not a replay, hold or omission. */
  trait Lane {
    def preflight(): Unit
    def heads(after: Option[UUID],limit: Int): List[(SearchFill.Source,Boolean)]
    def repairHead(source: SearchFill.Source): HeadOutcome
    def headBusy(error: Throwable): Boolean
    def unsafeLineages(): Long
    def pieces(after: Option[UUID],limit: Int): List[(UUID,PieceDecision)]
    def piece(id: UUID): PieceDecision
    def installPieces(id: UUID): PiecesFill.Outcome
  }

  val PageSize = 128
  private val ProgressEvery = 1000

  def run(lane: Lane,retries: Int,retryPause: FiniteDuration,pace: FiniteDuration,print: String => Unit,
    beforeWrite: UUID => IO[Unit],beforePieces: UUID => IO[Unit],pauseAfterPieces: FiniteDuration => IO[Unit]): IO[Boolean] = for {
    heads <- Ref.of[IO,Report](Report())
    pieces <- Ref.of[IO,PiecesReport](PiecesReport(Map.empty))
    complete <- {
      def report(prefix: String): IO[Unit] = (heads.get,pieces.get).mapN((h,p) => s"$prefix ${h.counts} ${p.counts}").flatMap(line => IO(print(line)))
      def recordedHead(row: SearchFill.Source,outcome: Option[HeadOutcome]): IO[Unit] = heads.updateAndGet(_.add(outcome)).flatMap { totals =>
        IO.whenA(outcome.contains(HeadOutcome.Unrepresentable))(IO(print(s"search-fill unrepresentable session=${row.id}"))) *>
          IO.whenA(totals.examined%ProgressEvery==0)(report("search-fill progress"))
      }
      def recordedPieces(id: UUID,outcome: PieceResult,revisiting: Boolean): IO[Unit] =
        pieces.updateAndGet(report => if(revisiting) report.replaceStale(outcome) else report.add(outcome)).flatMap { totals =>
          val diagnostic=outcome match {
            case PieceResult.Entrance(PiecesFill.Outcome.NotIndexed(reason)) => IO(print(s"search-fill pieces-not-indexed reason=$reason session=$id"))
            case PieceResult.Entrance(PiecesFill.Outcome.Held(PiecesFill.Hold.StoredForm)) => IO(print(s"search-fill pieces-held reason=StoredForm session=$id"))
            case _ => IO.unit
          }
          diagnostic *> IO.whenA(!revisiting && totals.examined%ProgressEvery==0)(report("search-fill progress"))
        }
      def reconcile(row: SearchFill.Source,left: Int): IO[Option[HeadOutcome]] = beforeWrite(row.id) *>
        IO.blocking(lane.repairHead(row)).map[Option[HeadOutcome]](Some(_)).handleErrorWith {
          case error if lane.headBusy(error) =>
            if(left==0) IO.pure(None) else IO.sleep(retryPause) *> IO.defer(reconcile(row,left-1))
          case error => IO.raiseError(error)
        }
      def page(after: Option[UUID]): IO[Unit] = IO.blocking(lane.heads(after,PageSize)).flatMap { rows =>
        rows.traverse_ { (row,needsWrite) =>
          (if(needsWrite) reconcile(row,retries) else IO.pure(Some(HeadOutcome.Current))).flatMap(recordedHead(row,_))
        } *> rows.lastOption.fold(IO.unit)(last => IO.defer(page(Some(last._1.id))))
      }
      def checkLineages: IO[Unit] = IO.blocking(lane.unsafeLineages()).flatMap { count =>
        IO.whenA(count!=0)(IO(print(s"search-fill pieces-unsafe-lineages=$count")) *>
          IO.raiseError(DomainError("invalid-published-lineage","future piece intervals in published lineages")))
      }
      (IO.blocking(lane.preflight()) *> page(None) *> checkLineages *> walkPieces(lane,retries,retryPause,pace,recordedPieces,beforePieces,pauseAfterPieces) *>
        (heads.get,pieces.get).mapN((h,p) => h.complete && p.complete)).guarantee(report("search-fill"))
    }
  } yield complete

  private def walkPieces(lane: Lane,retries: Int,retryPause: FiniteDuration,pace: FiniteDuration,
    record: (UUID,PieceResult,Boolean) => IO[Unit],beforePieces: UUID => IO[Unit],pauseAfterPieces: FiniteDuration => IO[Unit]): IO[Unit] = {
    def attempt(id: UUID,left: Int): IO[PieceResult] = beforePieces(id) *> IO.interruptible(lane.installPieces(id))
      .map(PieceResult.Entrance.apply).handleErrorWith {
        case error if piecesBusy(error) =>
          if(left==0) IO.pure(PieceResult.Deferred) else IO.sleep(retryPause) *> IO.defer(attempt(id,left-1))
        case error => IO.raiseError(error)
      }
    def result(id: UUID,decision: PieceDecision): IO[PieceResult] = decision match {
      case PieceDecision.Current => IO.pure(PieceResult.Current)
      case PieceDecision.Absent => IO.pure(PieceResult.Entrance(PiecesFill.Outcome.Absent))
      case PieceDecision.Fill => attempt(id,retries)
    }
    def settle(id: UUID,outcome: PieceResult,revisiting: Boolean): IO[Unit] = record(id,outcome,revisiting) *>
      IO.whenA(pace>Duration.Zero && outcome==PieceResult.Entrance(PiecesFill.Outcome.Installed))(pauseAfterPieces(pace))
    def page(after: Option[UUID],stale: List[UUID]): IO[List[UUID]] = IO.blocking(lane.pieces(after,PageSize)).flatMap { rows =>
      rows.foldLeftM(stale) { case (pending,(id,decision)) => result(id,decision).flatMap { outcome =>
        settle(id,outcome,revisiting=false).as(if(outcome==StalePieces) id::pending else pending)
      }}.flatMap(pending => rows.lastOption.fold(IO.pure(pending))(last => IO.defer(page(Some(last._1),pending))))
    }
    page(None,Nil).flatMap(_.reverse.traverse_ { id =>
      IO.blocking(lane.piece(id)).flatMap(result(id,_)).flatMap(outcome => settle(id,outcome,revisiting=true))
    })
  }

  // A rollback or observation failure can be attached before or after a storage boundary wraps the refusal.
  @scala.annotation.tailrec
  private def cleanRefusal(error: Throwable): Boolean = if(error.getSuppressed.nonEmpty) false else {
    val origin=StorageFailure.reported(error)
    (origin eq error) || cleanRefusal(origin)
  }
  private[chronicle] def piecesBusy(error: Throwable): Boolean = StorageFailure.classOf(error).exists {
    case StorageFailureClass.ConflictWithWriter | StorageFailureClass.LockTimeout => cleanRefusal(error)
    case _ => false
  }
  private enum PieceResult {
    case Current, Deferred
    case Entrance(outcome: PiecesFill.Outcome)
  }
  private val StalePieces = PieceResult.Entrance(PiecesFill.Outcome.Stale)
  private final case class PiecesReport(totals: Map[PieceResult,Long]) {
    import PieceResult.*
    import PiecesFill.Outcome as O
    private def count(result: PieceResult): Long = totals.getOrElse(result,0L)
    def examined: Long = totals.values.sum
    def complete: Boolean = count(Deferred)==0 && count(StalePieces)==0
    def add(outcome: PieceResult): PiecesReport = copy(totals.updated(outcome,count(outcome)+1))
    def replaceStale(outcome: PieceResult): PiecesReport = {
      val pending=count(StalePieces)
      Check(pending>0,"internal","no stale pieces outcome to revisit")
      copy(totals.updated(StalePieces,pending-1)).add(outcome)
    }
    def counts: String = {
      val held=PiecesFill.Hold.values.map(reason => s"pieces-held-$reason=${count(Entrance(O.Held(reason)))}")
      val omitted=PiecesPreparationJournal.Reason.values.map(reason => s"pieces-not-indexed-$reason=${count(Entrance(O.NotIndexed(reason)))}")
      (List(s"pieces-examined=$examined",s"pieces-current=${count(Current)}",s"pieces-installed=${count(Entrance(O.Installed))}",
        s"pieces-already-installed=${count(Entrance(O.AlreadyInstalled))}",s"pieces-absent=${count(Entrance(O.Absent))}",
        s"pieces-stale=${count(StalePieces)}",s"pieces-deferred=${count(Deferred)}") ++ held ++ omitted).mkString(" ")
    }
  }

  private final case class Report(installed: Long=0,replaced: Long=0,current: Long=0,detached: Long=0,unrepresentable: Long=0,deferred: Long=0) {
    def examined: Long = installed+replaced+current+detached+unrepresentable+deferred
    def complete: Boolean = unrepresentable==0 && deferred==0
    def counts: String = s"examined=$examined installed=$installed replaced=$replaced current=$current detached=$detached unrepresentable=$unrepresentable deferred=$deferred"
    def add(outcome: Option[HeadOutcome]): Report = outcome match {
      case Some(HeadOutcome.Installed) => copy(installed=installed+1)
      case Some(HeadOutcome.Replaced) => copy(replaced=replaced+1)
      case Some(HeadOutcome.Current) => copy(current=current+1)
      case Some(HeadOutcome.Detached) => copy(detached=detached+1)
      case Some(HeadOutcome.Unrepresentable) => copy(unrepresentable=unrepresentable+1)
      case None => copy(deferred=deferred+1)
    }
  }
}
