package chronicle

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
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
    beforeWrite: UUID => IO[Unit],beforePieces: UUID => IO[Unit],pauseAfterPieces: FiniteDuration => IO[Unit]): IO[Boolean] =
    SearchWalkModule.fill(lane,retries,retryPause,pace,print,beforeWrite,beforePieces,pauseAfterPieces)

  case object HeadBusy
  trait Steps[F[+_,+_]] {
    def preflight: F[WalkFailure,Unit]
    def heads(after: Option[UUID],limit: Int): F[WalkFailure,List[(SearchFill.Source,Boolean)]]
    def repairHead(source: SearchFill.Source): F[WalkFailure | HeadBusy.type,HeadOutcome]
    def unsafeLineages: F[WalkFailure,Long]
    def pieces(after: Option[UUID],limit: Int): F[WalkFailure,List[(UUID,PieceDecision)]]
    def piece(id: UUID): F[WalkFailure,PieceDecision]
    def installPieces(id: UUID): F[WalkFailure,PiecesFill.Outcome]
  }
  final case class Hooks[F[+_,+_]](print: String => F[Nothing,Unit],beforeWrite: UUID => F[Nothing,Unit],
    beforePieces: UUID => F[Nothing,Unit],backoff: F[Nothing,Unit],pauseAfterPieces: FiniteDuration => F[Nothing,Unit])
  final case class Totals(heads: Report,pieces: PiecesReport)
  trait Progress[F[+_,+_]] {
    def get: F[Nothing,Totals]
    def update(change: Totals => Totals): F[Nothing,Totals]
  }
  trait Walk[F[+_,+_]] {
    def run(retries: Int,pace: FiniteDuration): F[WalkFailure,Boolean]
    def finish: F[Nothing,Unit]
  }
  final class Impl[F[+_,+_]: Error2](lane: Steps[F],progress: Progress[F],hooks: Hooks[F]) extends Walk[F] {
    private def report(prefix: String): F[Nothing,Unit] = progress.get.flatMap(t => hooks.print(s"$prefix ${t.heads.counts} ${t.pieces.counts}"))
    def finish: F[Nothing,Unit] = report("search-fill")

    def run(retries: Int,pace: FiniteDuration): F[WalkFailure,Boolean] = {
      def recordedHead(row: SearchFill.Source,outcome: Option[HeadOutcome]): F[Nothing,Unit] =
        progress.update(t => t.copy(heads=t.heads.add(outcome))).flatMap { totals =>
          F.when(outcome.contains(HeadOutcome.Unrepresentable))(hooks.print(s"search-fill unrepresentable session=${row.id}")) *>
            F.when(totals.heads.examined%ProgressEvery==0)(report("search-fill progress"))
        }
      def reconcile(row: SearchFill.Source,left: Int): F[WalkFailure,Option[HeadOutcome]] = hooks.beforeWrite(row.id) *>
        lane.repairHead(row).map(Option(_)).catchAll {
          case HeadBusy => if(left==0) F.pure(None) else hooks.backoff *> reconcile(row,left-1)
          case failed: WalkFailure => F.fail(failed)
        }
      def page(after: Option[UUID]): F[WalkFailure,Unit] = lane.heads(after,PageSize).flatMap { rows =>
        F.traverse_(rows) { (row,needsWrite) =>
          (if(needsWrite) reconcile(row,retries) else F.pure(Some(HeadOutcome.Current))).flatMap(recordedHead(row,_))
        } *> rows.lastOption.fold(F.unit)(last => page(Some(last._1.id)))
      }
      def checkLineages: F[WalkFailure,Unit] = lane.unsafeLineages.flatMap { count =>
        F.when(count!=0)(hooks.print(s"search-fill pieces-unsafe-lineages=$count") *>
          F.fail(DomainError("invalid-published-lineage","future piece intervals in published lineages")))
      }
      lane.preflight *> page(None) *> checkLineages *> walkPieces(retries,pace) *>
        progress.get.map(t => t.heads.complete && t.pieces.complete)
    }

    private def walkPieces(retries: Int,pace: FiniteDuration): F[WalkFailure,Unit] = {
      def attempt(id: UUID,left: Int): F[WalkFailure,PieceResult] = hooks.beforePieces(id) *>
        lane.installPieces(id).map(v => PieceResult.Entrance(v): PieceResult).catchAll {
          case error if piecesBusy(error) =>
            if(left==0) F.pure(PieceResult.Deferred) else hooks.backoff *> attempt(id,left-1)
          case error => F.fail(error)
        }
      def result(id: UUID,decision: PieceDecision): F[WalkFailure,PieceResult] = decision match {
        case PieceDecision.Current => F.pure(PieceResult.Current)
        case PieceDecision.Absent => F.pure(PieceResult.Entrance(PiecesFill.Outcome.Absent))
        case PieceDecision.Fill => attempt(id,retries)
      }
      def settle(id: UUID,outcome: PieceResult,revisiting: Boolean): F[Nothing,Unit] =
        progress.update(t => t.copy(pieces=if(revisiting) t.pieces.replaceStale(outcome) else t.pieces.add(outcome))).flatMap { totals =>
          val diagnostic=outcome match {
            case PieceResult.Entrance(PiecesFill.Outcome.NotIndexed(reason)) => hooks.print(s"search-fill pieces-not-indexed reason=$reason session=$id")
            case PieceResult.Entrance(PiecesFill.Outcome.Held(PiecesFill.Hold.StoredForm)) => hooks.print(s"search-fill pieces-held reason=StoredForm session=$id")
            case _ => F.unit
          }
          diagnostic *> F.when(!revisiting && totals.pieces.examined%ProgressEvery==0)(report("search-fill progress")) *>
            F.when(pace>Duration.Zero && outcome==PieceResult.Entrance(PiecesFill.Outcome.Installed))(hooks.pauseAfterPieces(pace))
        }
      def page(after: Option[UUID],stale: List[UUID]): F[WalkFailure,List[UUID]] = lane.pieces(after,PageSize).flatMap { rows =>
        F.foldLeft(rows)(stale) { case (pending,(id,decision)) => result(id,decision).flatMap { outcome =>
          settle(id,outcome,revisiting=false).as(if(outcome==StalePieces) id::pending else pending)
        }}.flatMap(pending => rows.lastOption.fold(F.pure(pending))(last => page(Some(last._1),pending)))
      }
      page(None,Nil).flatMap(stale => F.traverse_(stale.reverse) { id =>
        lane.piece(id).flatMap(result(id,_)).flatMap(outcome => settle(id,outcome,revisiting=true))
      })
    }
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
  enum PieceResult {
    case Current, Deferred
    case Entrance(outcome: PiecesFill.Outcome)
  }
  private val StalePieces = PieceResult.Entrance(PiecesFill.Outcome.Stale)
  final case class PiecesReport(totals: Map[PieceResult,Long]) {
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

  final case class Report(installed: Long=0,replaced: Long=0,current: Long=0,detached: Long=0,unrepresentable: Long=0,deferred: Long=0) {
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
