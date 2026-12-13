package chronicle

import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

/** A tombstone invalidates both manifest incarnations, including any without an installed head. */
private[chronicle] object PiecesPurge {
  /** Keep purge intents out of the retrieval scope until the legacy locks, deletions and receipt are done.
    * An owner savepoint can then discard its intents without rewinding retrieval writes. */
  final class Pending {
    val admission=new AccountAdmission.Pending
    private var sources=Vector.empty[UUID]
    def add(fact: AccountAdmission.Fact): Unit = admission.add(fact)
    def purge(source: UUID): Unit = sources :+= source

    def checkpoint: (Int,Int) = (admission.checkpoint,sources.size)
    def rollback(checkpoint: (Int,Int)): Unit = {
      val (facts,purges)=checkpoint
      admission.rollback(facts)
      sources=sources.take(purges)
    }

    def flush(views: => (RetrievalUnit,RetrievalUnit)): Unit = {
      lazy val joined=views
      admission.flush(joined)
      if(sources.nonEmpty) {
        val (pieces,heads)=joined
        sources.foreach { source =>
          val id=source.toString
          detach(pieces,id)
          detach(heads,id)
        }
      }
    }
  }

  def detach(unit: RetrievalUnit,id: String): Boolean = {
    val held=unit.incarnation(id)
    if(held.live) unit.purgeManifest(id,held)
    held.live
  }
}
