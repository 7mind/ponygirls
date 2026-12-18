package chronicle

import cats.effect.IO
import cats.syntax.all.*
import izumi.functional.bio.{Error2,F}
import java.time.{Clock,Duration,Instant}
import logstage.LogIO2
import ponygirls.retrieval.{CollectionBacklog,ManifestCollection}
import ponygirls.runtime.{CheckedIO,CheckedIOError}

/** Paces the two independent manifest queues. Checkpoints belong to the port, not to this pass. */
private[chronicle] final class PiecesCollection(stepsPerNamespace: Int,clock: Clock,
    step: PiecesCollection.Namespace => IO[ManifestCollection],backlog: PiecesCollection.Namespace => IO[CollectionBacklog]) {
  import PiecesCollection.*

  require(stepsPerNamespace>0,"index collection needs a positive step budget")

  def run(logger: logstage.IzLogger): IO[Unit] = IO.defer {
    pass[CheckedIO](stepsPerNamespace,ns => StoreUnits.checked(IO.defer(step(ns))),ns => StoreUnits.checked(IO.defer(backlog(ns))),
      IO(Right(clock.instant())),EpochMaintenanceModule.logging(logger),new Pending)(using new CheckedIOError).rethrow
  }

  /** One sequential pass, never shared across invocations. Even a defect must let the other namespace and the
    * backlog probes run. Retain the original failures here, not in the business error channel. Cancellation is
    * not a failure. Report in the finalizer of the actual rethrow, so a failed log cannot hide the first error. */
  private final class Pending extends Failures[CheckedIO] {
    private val errors=List.newBuilder[Throwable]
    def observe[A](work: CheckedIO[StoreUnits.Failure,A]): CheckedIO[Nothing,Option[A]] = work.attempt.map { outcome =>
      outcome.flatten match {
        case Right(value) => Right(Some(value))
        case Left(error) => errors+=error; Right(None)
      }
    }
    def finish(report: CheckedIO[Nothing,Unit]): CheckedIO[StoreUnits.Failure,Unit] = StoreUnits.checked(IO.defer {
      errors.result() match {
        case Nil => IO.unit
        case first::others =>
          others.filterNot(_ eq first).foreach(first.addSuppressed)
          IO.raiseError(first)
      }
    }.guarantee(report.void))
  }
}

private[chronicle] object PiecesCollection {
  val stepsPerNamespace = 256

  enum Namespace(val label: String) {
    case Pieces extends Namespace(SessionProjection.piecesNamespace)
    case Heads extends Namespace(SessionProjection.headsNamespace)
  }
  private enum Ending(val label: String,val behind: Boolean) {
    case Idle extends Ending("idle",false)
    case Behind extends Ending("behind",true)
    case Busy extends Ending("busy",true)
    case Failed extends Ending("failed",false)
  }
  private enum Probe {
    case Busy
    case Committed(result: ManifestCollection)
  }
  private trait Failures[F[+_,+_]] {
    def observe[A](work: F[StoreUnits.Failure,A]): F[Nothing,Option[A]]
    def finish(report: F[Nothing,Unit]): F[StoreUnits.Failure,Unit]
  }
  private final case class End(counts: Counts,advanced: Boolean) {
    def report(queued: Option[CollectionBacklog]): Boolean = advanced || counts.ending.behind || queued.exists(_.items>0)
  }

  /** A step that loses admission to a writer must leave its checkpoint unchanged and report contention;
    * the pass yields that namespace and still tries the other. Resolve an unknown commit by durable
    * readback before reporting progress; do not count a replay twice. Other failures surface.
    * Where collection runs alongside writers, admission must give writers priority across independent
    * handles before snapshots are opened, not just serialize calls on one handle. */
  private def pass[F[+_,+_]: Error2](budget: Int,step: Namespace => F[StoreUnits.Failure,ManifestCollection],
      backlog: Namespace => F[StoreUnits.Failure,CollectionBacklog],now: F[Nothing,Instant],log: LogIO2[F],failures: Failures[F]): F[StoreUnits.Failure,Unit] = {
    def collect(namespace: Namespace): F[Nothing,End] = {
      def loop(advanced: Int,reclaimed: Int): F[Nothing,End] = {
        val probe=step(namespace).map[Probe](Probe.Committed(_)).catchSome {
          case error if StoreUnits.refused(error) => F.pure(Probe.Busy)
        }
        failures.observe(probe).flatMap {
          case Some(Probe.Committed(result)) if !result.progressed => F.pure(End(Counts(advanced+1,reclaimed,Ending.Idle),advanced>0))
          case Some(Probe.Committed(result)) =>
            val next=advanced+1
            val parts=reclaimed+result.reclaimedParts
            if(next==budget) F.pure(End(Counts(next,parts,Ending.Behind),true)) else loop(next,parts)
          case Some(Probe.Busy) => F.pure(End(Counts(advanced,reclaimed,Ending.Busy),advanced>0))
          case None => F.pure(End(Counts(advanced,reclaimed,Ending.Failed),advanced>0))
        }
      }
      loop(0,0)
    }
    for {
      pieces <- collect(Namespace.Pieces)
      heads <- collect(Namespace.Heads)
      pieceBacklog <- failures.observe(backlog(Namespace.Pieces))
      headBacklog <- failures.observe(backlog(Namespace.Heads))
      _ <- failures.finish(F.when(pieces.report(pieceBacklog) || heads.report(headBacklog))(now.flatMap { at =>
        val line=s"index collection: ${fields(Namespace.Pieces,pieces.counts,pieceBacklog,at)}; ${fields(Namespace.Heads,heads.counts,headBacklog,at)}"
        log.info(s"$line")
      }))
    } yield ()
  }

  /** Counts committed calls, including a final idle probe, but not a refused unit. */
  private final case class Counts(steps: Int,reclaimedParts: Int,ending: Ending)
  private def fields(ns: Namespace,c: Counts,backlog: Option[CollectionBacklog],now: Instant): String = {
    def age(field: String,origin: Option[Instant]): String =
      origin.fold("")(at => s" $field=${Duration.between(at,now).getSeconds.max(0L)}")
    val queued=backlog.fold("backlogItems=unknown")(b => s"backlogItems=${b.items}"+
      age("oldestSeconds",b.oldest)+age("oldestPurgeSeconds",b.oldestPurge))
    s"${ns.label} steps=${c.steps} reclaimedParts=${c.reclaimedParts} end=${c.ending.label} behind=${c.ending.behind} $queued"
  }
}
