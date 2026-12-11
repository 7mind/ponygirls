package chronicle

import cats.effect.IO
import ponygirls.retrieval.ManifestCollection

/** Paces the two independent manifest queues. Checkpoints belong to the port, not to this pass. */
private[chronicle] final class PiecesCollection(stepsPerNamespace: Int,step: PiecesCollection.Namespace => IO[ManifestCollection]) {
  import PiecesCollection.*

  require(stepsPerNamespace>0,"index collection needs a positive step budget")

  private final case class End(counts: Counts,advanced: Boolean,failure: Option[Throwable])

  private def collect(namespace: Namespace): IO[End] = {
    def loop(advanced: Int,reclaimed: Int): IO[End] = IO.defer(step(namespace)).attempt.flatMap {
      case Right(result) if !result.progressed => IO.pure(End(Counts(advanced+1,reclaimed,false),advanced>0,None))
      case Right(result) =>
        val next=advanced+1
        val parts=reclaimed+result.reclaimedParts
        if(next==stepsPerNamespace) IO.pure(End(Counts(next,parts,true),true,None))
        else loop(next,parts)
      case Left(error) => IO.pure(End(Counts(advanced,reclaimed,false),advanced>0,Some(error)))
    }
    loop(0,0)
  }

  def run(logger: logstage.IzLogger): IO[Unit] = for {
    pieces <- collect(Namespace.Pieces)
    heads <- collect(Namespace.Heads)
    failure = pieces.failure.orElse(heads.failure)
    _ <- failure.fold(IO.unit)(IO.raiseError[Unit]).guarantee(
      IO.whenA(pieces.advanced || heads.advanced)(IO {
        val line=Summary(pieces.counts,heads.counts).line
        logger.info(s"$line")
      }))
  } yield ()
}

private[chronicle] object PiecesCollection {
  val stepsPerNamespace = 256

  enum Namespace(val label: String) {
    case Pieces extends Namespace(SessionProjection.piecesNamespace)
    case Heads extends Namespace(SessionProjection.headsNamespace)
  }

  /** Counts committed calls, including a final idle probe, but not a refused unit. */
  final case class Counts(steps: Int,reclaimedParts: Int,behind: Boolean)
  final case class Summary(pieces: Counts,heads: Counts) {
    def line: String = {
      def fields(ns: Namespace,c: Counts): String = s"${ns.label} steps=${c.steps} reclaimedParts=${c.reclaimedParts} behind=${c.behind}"
      s"index collection: ${fields(Namespace.Pieces,pieces)}; ${fields(Namespace.Heads,heads)}"
    }
  }
}
