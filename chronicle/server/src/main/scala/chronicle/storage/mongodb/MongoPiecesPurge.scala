package chronicle.storage.mongodb

import chronicle.{AccountAdmission, PiecesPurge}
import chronicle.PiecesSweep.PruneKey
import java.util.UUID
import ponygirls.mongodb.WriteUnit

private[mongodb] final class MongoPiecesPurge {
  private val pending = new PiecesPurge.Pending
  private var sources = Vector.empty[UUID]

  def add(fact: AccountAdmission.Fact): Unit = pending.add(fact)
  def purge(source: UUID): Unit = {
    pending.purge(source)
    sources :+= source
  }
  def checkpoint: (Int, Int) = pending.checkpoint
  def rollback(mark: (Int, Int)): Unit = {
    pending.rollback(mark)
    sources = sources.take(mark._2)
  }

  def flush(unit: WriteUnit, search: MongoSearchUnits): Unit = {
    import MongoSearchUnits.Switches
    // Count only live incarnations, including headless drafts, in the same unit that will detach them.
    val switches = if (sources.isEmpty) Switches.Facts else search.jointOn(unit, Switches.Facts) { (_, pieces, heads) =>
      val ids = sources.distinct.map(_.toString)
      Switches(ids.count(pieces.incarnation(_).live), ids.count(heads.incarnation(_).live))
    }
    search.jointOn(unit, switches) { (scope, pieces, heads) =>
      pending.flush(pieces -> heads)
      SearchNative.writing(unit, scope) { native =>
        sources.distinct.foreach(source => MongoPiecesSweepNotices.enqueue(native, PruneKey(source, None)))
      }
    }
  }
}
