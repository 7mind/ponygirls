package chronicle.storage.memory

import java.util.UUID
import scala.collection.immutable.TreeMap
import chronicle.HeldRestoreJournal.*
import ponygirls.retrieval.*
import MemoryRetrieval.{Cell,Joint}

private[memory] object MemoryHeldRestoreJournal {
  val keyOrder: Ordering[UUID]=Ordering.by(_.toString)
  final case class State(latest: TreeMap[UUID,Row],anchors: Map[(UUID,Incarnation,String),StageToken])
  val empty=State(TreeMap.empty(using keyOrder),Map.empty)
}
private[memory] final class MemoryHeldRestoreJournal(j: Joint,cell: Cell[MemoryHeldRestoreJournal.State],id: UUID,check: () => Unit) extends Journal {
  def current={ check(); j.get(cell).latest.get(id) }
  def anchor(life: Incarnation,version: String)={ check(); j.get(cell).anchors.get((id,life,version)) }
  def save(row: Row): Unit = {
    check(); require(row.cursor.session==id)
    val before=j.get(cell); val t=row.effective.target
    val anchors=row.stage.fold(before.anchors)(v => before.anchors.updated((id,t.incarnation,t.version),v.stage))
    j.set(cell,before.copy(latest=before.latest.updated(id,row),anchors=anchors))
  }
}
