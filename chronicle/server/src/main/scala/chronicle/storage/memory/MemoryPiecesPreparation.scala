package chronicle.storage.memory

import chronicle.PiecesPreparationJournal.*
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}

private[memory] final class MemoryPiecesPreparation(joint: Joint,cell: Cell[Map[Key,Vector[Attempt]]]) extends Journal {
  def history(key: Key): Vector[Attempt] = joint.get(cell).getOrElse(key,Vector.empty)

  def record(attempt: Attempt,replaced: Option[Attempt]): Unit = {
    val held=history(attempt.key).filterNot(replaced.contains)
    val next=if(held.lastOption.exists(_.number==attempt.number)) held.updated(held.size-1,attempt) else held :+ attempt
    joint.set(cell,joint.get(cell).updated(attempt.key,next))
  }
}
