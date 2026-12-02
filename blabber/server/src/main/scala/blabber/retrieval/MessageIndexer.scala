package blabber.retrieval

import blabber.domain.{Message, MessageKind, Room}
import blabber.storage.ChatTransaction

/** Keeps the search index equal to what the messages say: every Chat message has its projection, owned by its sender's
  * account; System messages are never indexed. Whether a sender's messages are found and embedded is the index's
  * account-controlled policy (`IndexingService.Blabber`), read by every query, claim, acceptance and publication of the
  * shared library: a preference that changes writes nothing here. Called under the lock of the message's room, in the
  * transaction that stores it or projects it again. */
final class MessageIndexer(policy: ProjectionPolicy) {
  /** At the post. */
  def stored(transaction: ChatTransaction, room: Room, message: Message): Unit =
    if (message.kind == MessageKind.Chat) transaction.indexSource(MessageProjection.of(policy, room, message))
  /** At start: the projections of `messages`, a unit's batch of one room, under the current projection policy and
    * profile, in the order of the messages and as one call of the store ([[ChatTransaction.indexSources]]): a store
    * whose index can say which of them it holds as projected then reads for the batch and not for each message. A
    * batch whose bodies are heavier than [[MessageIndexer.PartBodyBytes]] is handed over in parts, each within that
    * weight (or one message), one call a part in the order of the messages: each part's projections are built,
    * passed and released before the next part's are built, so that the unit never holds the projections of a whole
    * batch of large bodies. Nothing is asked of the index for a batch without a Chat message. */
  def reproject(transaction: ChatTransaction, room: Room, messages: Vector[Message]): Unit = {
    var rest = messages.filter(_.kind == MessageKind.Chat)
    while (rest.nonEmpty) {
      val (part, later) = rest.splitAt(MessageIndexer.part(rest.iterator.map(_.body)))
      // Built here, handed over and dropped before the next part is built: no more than a part's projections is alive.
      transaction.indexSources(part.map(MessageProjection.of(policy, room, _)))
      rest = later
    }
  }
}
object MessageIndexer {
  /** The most UTF-8 bytes of bodies whose projections one call of [[ChatTransaction.indexSources]] is given at start,
    * unless one body alone is heavier. A projection copies its body into chunks, with several objects a chunk, and a
    * batch is up to 256 messages of up to `limits.bodyBytes` each: built together, the projections of a batch of
    * the largest permitted bodies (1 MiB) would be 256 MiB of text and several times that in objects, where one
    * projection at a time was alive before the batch was one call. The bound is that largest permitted body: a call
    * holds the projections of at most as much text as one projection could hold at any time, whatever the
    * configuration, and at the largest bodies a part is one message. Ordinary messages are far lighter (256 bodies
    * of 4 KiB weigh as much): a batch of them is one part, and so one call. */
  val PartBodyBytes: Int = 1024 * 1024
  /** How many of `bodies`, from the first on, make one part: as many as weigh at most [[PartBodyBytes]] together, and
    * at least one. */
  def part(bodies: Iterator[String]): Int = {
    var count = 0; var bytes = 0L; var full = false
    while (!full && bodies.hasNext) {
      bytes += MessageProjection.bodyBytes(bodies.next())
      if (count == 0 || bytes <= PartBodyBytes) count += 1 else full = true
    }
    count
  }
}
