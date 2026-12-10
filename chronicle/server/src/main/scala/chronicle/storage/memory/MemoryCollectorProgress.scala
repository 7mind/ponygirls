package chronicle.storage.memory

import chronicle.*
import chronicle.api.*
import java.time.Instant

final class MemoryCollectorProgress extends CollectorProgressStore {
  private var values=Map.empty[(String,String),(CollectorProgressUpdate,Instant)]
  def update(owner: String,r: CollectorProgressUpdate,now: Instant): CollectorProgressAck = synchronized {
    val old=values.get(owner->r.collectorId)
    Check(old.nonEmpty || values.keys.count(_._1==owner)<100,"invalid","collector identity limit")
    val accepted=old.forall(_._1.sequence<r.sequence)
    if(accepted) values=values.updated(owner->r.collectorId,(r,now))
    CollectorProgressAck(values(owner->r.collectorId)._1.sequence,accepted)
  }
  def status(owner: String): List[(CollectorProgressUpdate,Instant)] = synchronized { values.toList.filter(_._1._1==owner).sortBy(_._1._2).map(_._2) }
}
