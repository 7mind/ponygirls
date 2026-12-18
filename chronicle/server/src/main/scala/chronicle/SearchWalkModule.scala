package chronicle

import cats.effect.{IO,Ref}
import distage.{Module,ModuleDef,Tag,TagKK}
import java.util.UUID
import ponygirls.retrieval.RetrievalError
import ponygirls.runtime.{CheckedIO,CheckedIOError}
import scala.concurrent.duration.FiniteDuration

private[chronicle] type WalkFailure = DomainError | StorageFailure | ponygirls.storage.StorageFailure | RetrievalError

/** A one-shot command owns one walk. Its already selected store supplies the synchronous lane, in memory
  * or on the real deployment. No transaction, reader or borrowed proof crosses an effect boundary. */
private[chronicle] object SearchWalkModule extends ModuleDef {
  include(logic[CheckedIO])
  make[SearchFillWalk.Steps[CheckedIO]].from[FillSteps]
  make[SearchFillWalk.Progress[CheckedIO]].from[FillProgress]
  make[Ref[IO,SearchFillWalk.Totals]].fromEffect(Ref.of[IO,SearchFillWalk.Totals](
    SearchFillWalk.Totals(SearchFillWalk.Report(),SearchFillWalk.PiecesReport(Map.empty))))
  make[HeldFillWalk.Steps[CheckedIO]].from[HeldFillSteps]
  make[SearchVerify.Steps[CheckedIO]].from[VerifySteps]
  make[HeldSearchVerify.Steps[CheckedIO]].from[HeldVerifySteps]

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[SearchFillWalk.Walk[F]].from[SearchFillWalk.Impl[F]]
    make[HeldFillWalk.Walk[F]].from[HeldFillWalk.Impl[F]]
    make[SearchVerify.Walk[F]].from[SearchVerify.Impl[F]]
    make[HeldSearchVerify.Walk[F]].from[HeldSearchVerify.Impl[F]]
  }
  private def command[W: Tag](inputs: Module)(run: W => IO[Boolean]): IO[Boolean] = IO.defer {
    ChronicleInjector().produceGet[W](this ++ inputs).use(run)
  }

  def fill(lane: SearchFillWalk.Lane,retries: Int,retryPause: FiniteDuration,pace: FiniteDuration,print: String => Unit,
      beforeWrite: UUID => IO[Unit],beforePieces: UUID => IO[Unit],pauseAfterPieces: FiniteDuration => IO[Unit]): IO[Boolean] = {
    val hooks=SearchFillWalk.Hooks[CheckedIO](line => IO(Right(print(line))),id => IO.defer(beforeWrite(id)).map(Right(_)),
      id => IO.defer(beforePieces(id)).map(Right(_)),IO.sleep(retryPause).map(Right(_)),d => IO.defer(pauseAfterPieces(d)).map(Right(_)))
    command[SearchFillWalk.Walk[CheckedIO]](new ModuleDef {
      make[SearchFillWalk.Lane].fromValue(lane)
      make[SearchFillWalk.Hooks[CheckedIO]].fromValue(hooks)
    })(walk => walk.run(retries,pace).flatMap(IO.fromEither).guarantee(walk.finish.void))
  }

  def verify(lane: SearchVerify.Lane,pause: IO[Unit],pieces: Boolean,report: SearchVerify.Reporting): IO[Boolean] =
    command[SearchVerify.Walk[CheckedIO]](new ModuleDef {
      make[SearchVerify.Lane].fromValue(lane)
      make[SearchVerify.Reporting].fromValue(report)
      make[IO[Unit]].fromValue(pause)
    })(_.run(pieces).flatMap(IO.fromEither))

  def heldFill(lane: HeldFillWalk.Lane,limits: HeldFillWalk.Limits,report: (UUID,HeldFillWalk.Result) => Unit): IO[Boolean] =
    command[HeldFillWalk.Walk[CheckedIO]](new ModuleDef {
      make[HeldFillWalk.Lane].fromValue(lane)
    })(_.run(limits,(id,result) => IO(Right(report(id,result)))).flatMap(IO.fromEither))

  // A caller resuming a single directory page needs only the stateless page algorithm, not a command graph.
  def heldPage(lane: HeldFillWalk.Lane,after: Option[UUID],limits: HeldFillWalk.Limits,
      report: (UUID,HeldFillWalk.Result) => Unit): IO[HeldFillWalk.Page] =
    HeldFillWalk.next[CheckedIO](new HeldFillSteps(lane),after,limits)((id,result) => IO(Right(report(id,result))))(using new CheckedIOError)
      .flatMap(IO.fromEither)

  def heldVerify(lane: HeldSearchVerify.Lane,pause: IO[Unit],bounds: HeldSearchVerify.Bounds,
      report: HeldSearchVerify.Finding => Unit): IO[Boolean] =
    command[HeldSearchVerify.Walk[CheckedIO]](new ModuleDef {
      make[HeldSearchVerify.Lane].fromValue(lane)
      make[HeldSearchVerify.Bounds].fromValue(bounds)
      make[IO[Unit]].fromValue(pause)
    })(_.run(finding => IO(Right(report(finding)))).flatMap(IO.fromEither))
}

private def blockingStep[A](unit: => A): CheckedIO[WalkFailure,A] = IO.blocking {
  try Right(unit) catch { case e: WalkFailure => Left(e) }
}

private final class FillSteps(lane: SearchFillWalk.Lane) extends SearchFillWalk.Steps[CheckedIO] {
  import SearchFillWalk.*
  def preflight = blockingStep(lane.preflight())
  def heads(after: Option[UUID],limit: Int) = blockingStep(lane.heads(after,limit))
  def repairHead(source: SearchFill.Source): CheckedIO[WalkFailure | HeadBusy.type,HeadOutcome] = IO.blocking {
    try Right(lane.repairHead(source)) catch {
      case e if lane.headBusy(e) => Left(HeadBusy)
      case e: WalkFailure => Left(e)
    }
  }
  def unsafeLineages = blockingStep(lane.unsafeLineages())
  def pieces(after: Option[UUID],limit: Int) = blockingStep(lane.pieces(after,limit))
  def piece(id: UUID) = blockingStep(lane.piece(id))
  def installPieces(id: UUID): CheckedIO[WalkFailure,PiecesFill.Outcome] = IO.interruptible {
    try Right(lane.installPieces(id)) catch { case e: WalkFailure => Left(e) }
  }
}

private final class FillProgress(totals: Ref[IO,SearchFillWalk.Totals]) extends SearchFillWalk.Progress[CheckedIO] {
  import SearchFillWalk.Totals
  def get = totals.get.map(Right(_))
  def update(change: Totals => Totals) = totals.updateAndGet(change).map(Right(_))
}

private final class HeldFillSteps(lane: HeldFillWalk.Lane) extends HeldFillWalk.Steps[CheckedIO] {
  import HeldFillWalk.*
  private def step[A](work: => A): CheckedIO[Failure,A] = IO.interruptible {
    try Right(work) catch { case e: Failure => Left(e) }
  }
  def seek(after: Option[UUID],limit: Int) = blockingStep(lane.seek(after,limit))
  def observe(id: UUID) = step(decision(lane,id))
  def detach(row: SearchFill.Source,point: PiecesSwitch.IndexPoint) = step(lane.detach(row,point))
  def cleanup(id: UUID,seen: Seen) = step(lane.cleanup(id,seen))
  def settle(key: PiecesPreparationJournal.Key) = step(lane.reconciliation.settle(key))
  def open(id: UUID) = step {
    val writer=new HeldRestoreWriter(lane.switch.preparation)
    Opening[CheckedIO](writer.open(id),(cursor,rows) => step(writer.advance(cursor,rows)))
  }
  def install(prepared: HeldRestorePreparation.Outcome.Prepared) = step { new HeldRestoreSwitch(lane.switch).install(prepared); () }
  def ordinary(id: UUID) = step(lane.ordinary(id))
  def omission(id: UUID,g: UUID,why: HeldPiecesProof.Reason) = step(recordOmission(lane,id,g,why))
}

private final class VerifySteps(lane: SearchVerify.Lane,pause: IO[Unit],listener: SearchVerify.Reporting) extends SearchVerify.Steps[CheckedIO] {
  export lane.{accountOrder,edgeOrder}
  def preflight = blockingStep(lane.preflight())
  def read[A](work: SearchVerify.Reading => A): CheckedIO[SearchVerify.Failure,A] = IO.blocking {
    try Right(lane.read(work)) catch { case e: SearchVerify.Failure => Left(e) }
  }
  def beforeSecondLook = pause.map(Right(_))
  def report[A](record: SearchVerify.Reporting => A): CheckedIO[Nothing,A] = IO(Right(record(listener)))
}

private final class HeldVerifySteps(lane: HeldSearchVerify.Lane,pause: IO[Unit]) extends HeldSearchVerify.Steps[CheckedIO] {
  import HeldSearchVerify.*
  def read[A](step: Step)(work: Reading => A): CheckedIO[Issue,A] = IO.blocking(observed(lane.read(step)(work)))
  def beforeSecondLook = pause.map(Right(_))
}
