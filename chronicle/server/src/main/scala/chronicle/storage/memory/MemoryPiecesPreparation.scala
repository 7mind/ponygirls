package chronicle.storage.memory

import chronicle.Check
import chronicle.PiecesPreparationJournal.*
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}

private[memory] final class MemoryPiecesPreparation(joint: Joint,cell: Cell[Map[Key,Vector[Attempt]]]) extends Journal {
  def history(key: Key): Vector[Attempt] = joint.get(cell).getOrElse(key,Vector.empty)

  def record(attempt: Attempt,replaced: Option[Attempt]): Unit = {
    val held=history(attempt.key).filterNot(replaced.contains)
    Check(held.lastOption.forall(a => a.number!=attempt.number || a.receipt.isEmpty),"internal","cannot rewrite a pieces switch receipt")
    val next=if(held.lastOption.exists(_.number==attempt.number)) held.updated(held.size-1,attempt) else held :+ attempt
    joint.set(cell,joint.get(cell).updated(attempt.key,next))
  }
  def switched(attempt: Attempt,receipt: Receipt): Unit = {
    val held=history(attempt.key)
    Check(held.lastOption.contains(attempt) && attempt.receipt.isEmpty,"internal","pieces switch receipt not recorded")
    joint.set(cell,joint.get(cell).updated(attempt.key,held.updated(held.size-1,attempt.copy(receipt=Some(receipt)))))
  }
}
