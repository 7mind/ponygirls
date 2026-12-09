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
    var unnamed = Option.empty[Throwable]
    var documents = 0L
    var entries = 0L
    var documentCredit = 0L
    var entryCredit = 0L
  }
  private var frames = List.empty[Frame]
  private var failed = Option.empty[Throwable]
  def active: Boolean = frames.nonEmpty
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
    frames.headOption.foreach { frame =>
      frame.documentCredit += documents; frame.entryCredit += entries
    }
  }

  /** Spend the nearest available declarations, including those of enclosing steps, then charge any shortfall.
    * Replay belongs to the step that actually wrote, not the one that supplied its forward credit. */
  def observe(documents: Long, entries: Long): Unit = {
    var docsDue = documents
    var entriesDue = entries
    val ancestors = frames.iterator
    while ((docsDue > 0 || entriesDue > 0) && ancestors.hasNext) {
      val frame = ancestors.next()
      val docs = math.min(docsDue, frame.documentCredit); val keys = math.min(entriesDue, frame.entryCredit)
      docsDue -= docs; frame.documentCredit -= docs
      entriesDue -= keys; frame.entryCredit -= keys
    }
    charge(docsDue, entriesDue)
    frames.head.documents += documents; frames.head.entries += entries
  }

  def inverse(work: => Unit): Unit = undo = (() => work) :: undo
  def record(entries: Long)(work: => Unit): Unit = { observe(1, entries); inverse(work) }

  private def domain(error: Throwable): Boolean = error match {
    case _: MongoException | _: BSONException | _: StorageFailure | _: MongoFailure | _: RuntimeFailure | _: ReentrantUnit => false
    case _ => true
  }

  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = {
    check()
    val enclosing = frames
    val frame = new Frame
    frames = frame :: enclosing
    var reverted = false
    def escaping(error: Throwable): Nothing = {
      if (enclosing.isEmpty) failed = Some(error) else enclosing.head.unnamed = Some(error)
      throw error
    }
    val answer = try {
      try { val result = step; check(); frame.unnamed.foreach(throw _); Right(result) } catch {
        case _: Throwable if failed.nonEmpty => throw failed.get
        case error: Throwable if domain(error) && refusal.isDefinedAt(error) =>
          call {
            if (undo ne frame.mark) charge(frame.documents + frame.documentCredit, frame.entries + frame.entryCredit)
            while (undo ne frame.mark) { undo.head(); undo = undo.tail }
            reverted = true
          }
          Left(error)
        case error: Throwable if !domain(error) => failed = Some(error); throw error
      }
    } catch { case error: Throwable => escaping(error) } finally {
      frames = enclosing
      // An unnamed failure may pass to an enclosing attempt that *does* name it.
      if (enclosing.isEmpty) undo = Nil
      else if (!reverted) {
        val parent = enclosing.head
        parent.documents += frame.documents; parent.entries += frame.entries
        parent.documentCredit += frame.documentCredit; parent.entryCredit += frame.entryCredit
      }
    }
    try answer.fold(refusal, identity) catch { case error: Throwable => escaping(error) }
  }
}
