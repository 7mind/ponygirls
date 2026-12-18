package blabber.retrieval

import blabber.domain.{Limits, Message, MessageKind, Room}
import blabber.storage.ChatTransaction

/** What one call of [[ChatTransaction.indexSources]] is given at most at start ([[MessageIndexer.reproject]]):
  * `bodyBytes`, the UTF-8 bytes of the bodies whose projections it is given, and `chunks`, the chunks those
  * projections have together; one body that is beyond either by itself is a call of its own. Given where the indexer
  * is built: a serving process gives [[PartBounds.Production]], and a test that is to cross a bound gives a small
  * pair, which a few short messages cross. */
final case class PartBounds(bodyBytes: Int, chunks: Int)
object PartBounds {
  /** The bounds of a serving process, whatever its configuration: [[MessageIndexer.PartBodyBytes]] and
    * [[MessageIndexer.PartChunks]]. */
  val Production: PartBounds = PartBounds(MessageIndexer.PartBodyBytes, MessageIndexer.PartChunks)
}

trait BatchProjection {
  def reproject(transaction: ChatTransaction, room: Room, messages: Vector[Message]): Int
}

/** Keeps the search index equal to what the messages say: every Chat message has its projection, owned by its sender's
  * account; System messages are never indexed. Whether a sender's messages are found and embedded is the index's
  * account-controlled policy (`IndexingService.Blabber`), read by every query, claim, acceptance and publication of the
  * shared library: a preference that changes writes nothing here. Called under the lock of the message's room, in the
  * transaction that stores it or projects it again. `bounds`: what one call of the index is given at most at start
  * ([[reproject]]). */
final class MessageIndexer(policy: ProjectionPolicy, val bounds: PartBounds) extends BatchProjection {
  /** At the post. */
  def stored(transaction: ChatTransaction, room: Room, message: Message): Unit =
    if (message.kind == MessageKind.Chat) transaction.indexSource(MessageProjection.of(policy, room, message))
  /** At start: the projections of `messages`, a unit's batch of one room, under the current projection policy and
    * profile, in the order of the messages and as one call of the store ([[ChatTransaction.indexSources]]): a store
    * whose index can say which of them it holds as projected then reads for the batch and not for each message. A
    * batch whose bodies are heavier than `bounds.bodyBytes`, or whose projections have more chunks than
    * `bounds.chunks` (in a serving process [[MessageIndexer.PartBodyBytes]] and [[MessageIndexer.PartChunks]]), is
    * handed over in parts, each within both (or one message), one call a
    * part in the order of the messages: each part's projections are built,
    * passed and released before the next part's are built, so that the unit never holds the projections of a whole
    * batch of large bodies. Nothing is asked of the index for a batch without a Chat message. Answers how many
    * sources it gave the index: the batch's Chat messages. */
  def reproject(transaction: ChatTransaction, room: Room, messages: Vector[Message]): Int = {
    val sources = messages.filter(_.kind == MessageKind.Chat)
    var rest = sources
    while (rest.nonEmpty) {
      // A body's chunks are counted as its projection cuts them ([[MessageProjection.chunkCount]]), before it is built.
      val (part, later) = rest.splitAt(MessageIndexer.part(bounds, rest.iterator.map(m => (MessageProjection.bodyBytes(m.body), MessageProjection.chunkCount(m.body, policy.maxChunkBytes)))))
      // Built here, handed over and dropped before the next part is built: no more than a part's projections is alive.
      transaction.indexSources(part.map(MessageProjection.of(policy, room, _)))
      rest = later
    }
    sources.size
  }
}
object MessageIndexer {
  /** The most UTF-8 bytes of bodies whose projections one call of [[ChatTransaction.indexSources]] is given at the
    * start of a serving process ([[PartBounds.Production]]),
    * unless one body alone is heavier: the largest body a configuration permits. A projection copies its body into
    * chunks, with several objects a chunk, and a batch is up to 256 messages: built together, the projections of a
    * batch of the largest bodies would be 256 MiB of text and several times that in objects, where one projection
    * at a time was alive before the batch was one call. With this bound and [[PartChunks]] a call is given at most
    * as much text and at most as many chunks as one projection could be, whatever the configuration. Ordinary
    * messages are far lighter (256 bodies of 4 KiB weigh this bound): a batch of them at ordinary chunk sizes is one
    * part, and so one call.
    * Both bounds concern the projections of one call only. The unit of work still reads and holds the bodies of its
    * whole batch, up to 256 of them, as it did before the batch was one call: neither is a bound on a start's heap. */
  val PartBodyBytes: Int = Limits.MaxBodyBytes
  /** The most chunks that the projections of one call have together at the start of a serving process
    * ([[PartBounds.Production]]), unless one projection alone has more: as many
    * as the index accepts for one source ([[MessageProjection.MaxSourceChunks]]). With the smallest chunks a
    * configuration permits a light body is many chunks (4 KiB are 1,024 chunks of four bytes), and a batch within
    * [[PartBodyBytes]] could be 262,144 of them. */
  val PartChunks: Int = MessageProjection.MaxSourceChunks
  /** How many of a batch's bodies, from the first on, make one part. `weights`: of each body in the batch's order
    * its UTF-8 bytes and the chunks of its projection. As many as stay within `bounds.bodyBytes` and within
    * `bounds.chunks` together, and at least one: a body that is beyond a bound by itself is a part of its own. */
  def part(bounds: PartBounds, weights: Iterator[(Int, Int)]): Int = {
    var count = 0; var bytes = 0L; var chunks = 0L; var full = false
    while (!full && weights.hasNext) {
      val (bodyBytes, bodyChunks) = weights.next()
      bytes += bodyBytes; chunks += bodyChunks
      if (count == 0 || (bytes <= bounds.bodyBytes && chunks <= bounds.chunks)) count += 1 else full = true
    }
    count
  }
}
