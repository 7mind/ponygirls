package chronicle.storage.memory

import scala.collection.mutable

/** An undo snapshot belongs to one lock acquisition (or savepoint inside it). Capture before running work;
  * on refusal restore values without evaluating any more store logic. */
private[memory] object MemoryUnit {
  /** The archive owns one scope, used under its reentrant lock. A nested savepoint leaves the outer write open. */
  final class Scope {
    private var writing=false

    def run[A](restore: => () => Unit)(work: => A): A = {
      val outer=writing
      writing=true
      try MemoryUnit.run(restore)(work) finally writing=outer
    }

    def requireCommitted(): Unit = if(writing) throw new IllegalStateException("archive write is open")
  }

  def run[A](restore: () => Unit)(work: => A): A =
    try work catch { case failure: Throwable => restore(); throw failure }

  def together(parts: (() => Unit)*): () => Unit = () => parts.foreach(_())

  def contents[A](rows: Iterable[A] & mutable.Clearable & mutable.Growable[A]): () => Unit = {
    val before=rows.iterator.toList
    () => { rows.clear(); rows++=before; () }
  }
  def map[K,V](rows: mutable.Map[K,V]): () => Unit = contents(rows)
  def entries[K,V](rows: mutable.Map[K,V],keys: IterableOnce[K]): () => Unit = {
    val before=keys.iterator.toSet.iterator.map((key: K) => key -> rows.get(key)).toList
    () => before.foreach {
      case (key,Some(value)) => rows(key)=value
      case (key,None) => rows.remove(key); ()
    }
  }
}
