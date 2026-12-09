package ponygirls.mongodb

import com.mongodb.MongoException
import org.bson.BSONException
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** Per open unit. All frames share one newest-first list: keeping a nested step never copies its preimages. */
private[mongodb] final class Attempts(charge: (Long, Long) => Unit) {
  private var undo = List.empty[() => Unit]
  private final class Frame {
    val mark = undo
    // Stores declare ahead of writing. Give every journal entry at least its document and _id charge, without
    // counting twice what the caller has already declared. Kept children's costs apply to this frame's undo too.
    var documents = 0L
    var entries = 0L
    var documentCredit = 0L
    var entryCredit = 0L
  }
  private var current = Option.empty[Frame]
  private var failed = Option.empty[Throwable]
  def active: Boolean = current.nonEmpty
  def check(): Unit = failed.foreach(throw _)

  /** Keep failures of unit calls distinct from failures of user code, even when both throw the same class. An
    * incomplete journal or replay cannot safely be followed by a commit, even if work catches its failure. */
  def call[A](work: => A): A = {
    check()
    if (!active) work
    else try work catch { case error: Throwable => failed = Some(error); throw error }
  }

  def declare(documents: Long, entries: Long): Unit = call {
    try charge(documents, entries) catch {
      case overflow: ArithmeticException if active => throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(overflow))
    }
    current.foreach { frame =>
      frame.documents += documents; frame.entries += entries
      frame.documentCredit += documents; frame.entryCredit += entries
    }
  }

  /** Charge before retaining any preimage. This also bounds a step that made no declarations. */
  def record(inverse: => Unit): Unit = {
    val frame = current.get
    val documents = if (frame.documentCredit == 0) 1L else 0L
    val entries = if (frame.entryCredit == 0) 1L else 0L
    charge(documents, entries)
    frame.documents += documents; frame.entries += entries
    frame.documentCredit -= 1 - documents; frame.entryCredit -= 1 - entries
    undo = (() => inverse) :: undo
  }

  private def domain(error: Throwable): Boolean = error match {
    case _: MongoException | _: BSONException | _: StorageFailure | _: MongoFailure | _: RuntimeFailure => false
    case _ => true
  }

  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = {
    check()
    val parent = current
    val frame = new Frame
    current = Some(frame)
    val answer = try {
      try { val result = step; check(); Right(result) } catch {
        case _: Throwable if failed.nonEmpty => throw failed.get
        case error: Throwable if domain(error) && refusal.isDefinedAt(error) =>
          call {
            if (undo ne frame.mark) charge(frame.documents, frame.entries)
            while (undo ne frame.mark) { undo.head(); undo = undo.tail }
          }
          Left(error)
        case error: Throwable if !domain(error) => failed = Some(error); throw error
      }
    } finally {
      current = parent
      // An unnamed failure may pass to an enclosing attempt that *does* name it.
      if (parent.isEmpty) undo = Nil
      else if (undo ne frame.mark) { parent.get.documents += frame.documents; parent.get.entries += frame.entries }
    }
    answer.fold(refusal, identity)
  }
}
