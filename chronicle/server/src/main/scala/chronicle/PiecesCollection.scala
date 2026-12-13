package chronicle

import cats.effect.IO
import java.time.{Clock,Duration,Instant}
import ponygirls.retrieval.{CollectionBacklog,ManifestCollection}

/** Paces the two independent manifest queues. Checkpoints belong to the port, not to this pass. */
private[chronicle] final class PiecesCollection(stepsPerNamespace: Int,clock: Clock,
    step: PiecesCollection.Namespace => IO[ManifestCollection],backlog: PiecesCollection.Namespace => IO[CollectionBacklog]) {
  import PiecesCollection.*

  require(stepsPerNamespace>0,"index collection needs a positive step budget")

  private final case class End(counts: Counts,advanced: Boolean,failure: Option[Throwable])

  /** A step that loses admission to a writer must leave its checkpoint unchanged and report contention;
    * the pass yields that namespace and still tries the other. Resolve an unknown commit by durable
    * readback before reporting progress; do not count a replay twice. Other failures surface.
    * Where collection runs alongside writers, admission must give writers priority across independent
    * handles before snapshots are opened, not just serialize calls on one handle. */
  private def collect(namespace: Namespace): IO[End] = {
    def loop(advanced: Int,reclaimed: Int): IO[End] = IO.defer(step(namespace)).attempt.flatMap {
      case Right(result) if !result.progressed => IO.pure(End(Counts(advanced+1,reclaimed,Ending.Idle),advanced>0,None))
      case Right(result) =>
        val next=advanced+1
        val parts=reclaimed+result.reclaimedParts
        if(next==stepsPerNamespace) IO.pure(End(Counts(next,parts,Ending.Behind),true,None))
        else loop(next,parts)
      case Left(error) if StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) =>
        IO.pure(End(Counts(advanced,reclaimed,Ending.Busy),advanced>0,None))
      case Left(error) => IO.pure(End(Counts(advanced,reclaimed,Ending.Failed),advanced>0,Some(error)))
    }
    loop(0,0)
  }

  def run(logger: logstage.IzLogger): IO[Unit] = for {
    pieces <- collect(Namespace.Pieces)
    heads <- collect(Namespace.Heads)
    pieceBacklog <- IO.defer(backlog(Namespace.Pieces)).attempt
    headBacklog <- IO.defer(backlog(Namespace.Heads)).attempt
    failures = pieces.failure.toList++heads.failure.toList++List(pieceBacklog,headBacklog).flatMap(_.left.toOption)
    outcome = failures.headOption.fold(IO.unit)(first => IO {
      failures.tail.filterNot(_ eq first).foreach(first.addSuppressed)
      throw first
    })
    _ <- outcome.guarantee(IO {
      def report(end: End,queued: Either[Throwable,CollectionBacklog]): Boolean =
        end.advanced || end.counts.ending.behind || queued.exists(_.items>0)
      if(report(pieces,pieceBacklog) || report(heads,headBacklog)) {
        val now=clock.instant()
        val line=s"index collection: ${fields(Namespace.Pieces,pieces.counts,pieceBacklog.toOption,now)}; ${fields(Namespace.Heads,heads.counts,headBacklog.toOption,now)}"
        logger.info(s"$line")
      }
    })
  } yield ()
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
