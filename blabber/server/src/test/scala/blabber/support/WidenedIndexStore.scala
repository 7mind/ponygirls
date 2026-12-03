package blabber.support

import blabber.domain.{CallerStanding, Message, Reader}
import blabber.storage.*
import cats.effect.IO
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery}

/** A chat store whose index answers another question than a search asked it: `widen` is applied to every query
  * before the inner store's index gets it, for the page and for the check of a hit at delivery alike, so that the
  * index returns hits that the query's own principals and id prefixes would not give. It notes every query as the
  * search gave it, and every message whose visibility to a reader was asked ([[ChatReads.visibleMessage]]: the
  * authorization of a hit), in the order of the calls. Everything else is the inner store's. Tests only: it shows by
  * what a search judges a hit that its index should not have returned. */
final class WidenedIndexStore(inner: ChatStore) extends ChatStore {
  val widen = new AtomicReference[RetrievalQuery => RetrievalQuery](identity)
  private val asked = new AtomicReference(Vector.empty[RetrievalQuery])
  private val judged = new AtomicReference(Vector.empty[(String, Int)])
  /** The queries of the searches so far, as the service built them. */
  def queries: IO[Vector[RetrievalQuery]] = IO(asked.get)
  /** The room and sequence of every message whose visibility to the reader was asked so far. */
  def judgements: IO[Vector[(String, Int)]] = IO(judged.get)
  def read[A](work: ChatReads => A): IO[A] = inner.read(reads => work(new ForwardingReads(reads) {
    override def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
      asked.updateAndGet(_ :+ query)
      super.searchIndex(widen.get()(query), vector)
    }
    override def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = super.deliverable(widen.get()(query), hit)
    override def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] = {
      judged.updateAndGet(_ :+ (room, seq))
      super.visibleMessage(room, seq, reader)
    }
  }))
  def transaction[A](work: ChatTransaction => A): IO[A] = inner.transaction(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = inner.pull(pull, judge)
}
