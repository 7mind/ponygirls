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
  /** At start: the projection under the current projection policy and profile. */
  def reproject(transaction: ChatTransaction, room: Room, message: Message): Unit = stored(transaction, room, message)
}
