package chronicle.storage.memory

import chronicle.HeldPiecesWork.Row
import java.util.UUID
import scala.collection.immutable.TreeMap
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}

/** IDs only while scanning: unlike ch_chunks.id, the realized slot vector has no unique-index lookup.
  * Persistent map/set updates share the rest of the root. A refusal, replacement or seal releases the set. */
private[memory] final class MemoryHeldPiecesJournal(j: Joint,cell: Cell[TreeMap[UUID,(Row,Set[UUID])]],id: UUID,check: () => Unit) {
  def erase(): Unit = { check(); j.set(cell,j.get(cell)-id) }
  def get = { check(); j.get(cell).get(id) }
  def put(row: Row,seen: Set[UUID]): Unit = { check(); j.set(cell,j.get(cell).updated(id,(row,seen))) }
}
