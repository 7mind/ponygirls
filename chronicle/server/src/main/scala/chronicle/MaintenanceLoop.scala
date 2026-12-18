package chronicle

import izumi.functional.bio.{Error2,F}
import logstage.LogIO2
import scala.concurrent.duration.FiniteDuration

private[chronicle] trait MaintenanceLoop[F[+_,+_]] {
  def interval: FiniteDuration
  def run: F[Nothing,Nothing]
}

private[chronicle] object MaintenanceLoop {
  /** In pass order. Each step is a distinct effect; no refusal is retried inside a pass. */
  enum Step {
    case PruneCandidates, DeletePurged, SweepUploads, Tune, SweepStaged, Retire, CollectIndex
  }
  trait Steps[F[+_,+_]] {
    def perform(step: Step): F[StoreUnits.Failure,Unit]
  }
  trait Schedule[F[+_,+_]] {
    def interval: FiniteDuration
    def next: F[Nothing,Unit]
    def reportDefects(pass: F[StoreUnits.Failure,Unit],log: LogIO2[F]): F[StoreUnits.Failure,Unit]
  }

  def failed[F[+_,+_]](log: LogIO2[F],interval: FiniteDuration,failure: Throwable): F[Nothing,Unit] = {
    val error=StorageFailure.reported(failure)
    log.warn(s"epoch maintenance pass failed, next pass in $interval: $error")
  }

  final class Impl[F[+_,+_]: Error2](steps: Steps[F],schedule: Schedule[F],log: LogIO2[F]) extends MaintenanceLoop[F] {
    val interval: FiniteDuration = schedule.interval
    def run: F[Nothing,Nothing] = {
      val wait=schedule.next
      val pass=F.traverse_(Step.values.toList)(steps.perform)
      val attempt=schedule.reportDefects(pass,log).catchAll(error => failed(log,interval,error))
      (wait *> attempt).forever
    }
  }
}
