package blabber.support

import blabber.domain.CallerStanding
import blabber.storage.*
import cats.effect.IO
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.SourceProjection

/** What one unit of work that may write asked the search index to store: the source of each call of
  * [[ChatTransaction.indexSource]], and the sources of each call of [[ChatTransaction.indexSources]] in the order the
  * call gave them, by their ids. */
final case class IndexCalls(single: Vector[String], together: Vector[Vector[String]])

/** A chat store that notes, for every unit of work that may write and whose work returned, the calls it made of the
  * two primitives that store projections, in the order of the units. Everything else is the inner store's. Tests
  * only. */
final class IndexCallsStore(inner: ChatStore) extends ChatStore {
  private val noted = new AtomicReference(Vector.empty[IndexCalls])
  private val weights = new AtomicReference(Vector.empty[(Int, Long)])
  /** The calls of each unit of work so far. */
  def units: IO[Vector[IndexCalls]] = IO(noted.get)
  /** What each call of either primitive was given, in the order of the calls, also of a unit whose work threw: how
    * many projections, and the UTF-8 bytes of their chunks' text (the bodies they copy). */
  def handed: IO[Vector[(Int, Long)]] = IO(weights.get)
  private def weighed(sources: Vector[SourceProjection]): Unit =
    weights.updateAndGet(_ :+ (sources.size, sources.iterator.flatMap(_.chunks).map(_.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong).sum))
  def transaction[A](work: ChatTransaction => A): IO[A] = inner.transaction { transaction =>
    var calls = IndexCalls(Vector.empty, Vector.empty)
    val result = work(new ForwardingTransaction(transaction) {
      override def indexSource(source: SourceProjection): Unit = { calls = calls.copy(single = calls.single :+ source.id); weighed(Vector(source)); super.indexSource(source) }
      override def indexSources(sources: Vector[SourceProjection]): Unit = { calls = calls.copy(together = calls.together :+ sources.map(_.id)); weighed(sources); super.indexSources(sources) }
    })
    noted.updateAndGet(_ :+ calls)
    result
  }
  def read[A](work: ChatReads => A): IO[A] = inner.read(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = inner.pull(pull, judge)
}
