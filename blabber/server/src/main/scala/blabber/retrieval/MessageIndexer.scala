package blabber.retrieval

import blabber.domain.{Message, MessageKind, Room}
import blabber.storage.{ChatTransaction, SearchSource}

/** Keeps the search index equal to what the messages and the senders' answers say: a Chat message whose sender's
  * messages are indexed has its projection; any other message has no row in the index. System messages are never
  * indexed. Called in the transaction that stores the message or projects it again, under the lock of its room, so a
  * change of an answer that is applied room by room under the same lock leaves no message behind. */
final class MessageIndexer(policy: ProjectionPolicy, preferences: IndexingPreferences) {
  def project(transaction: ChatTransaction, room: Room, message: Message): Unit =
    if (message.kind == MessageKind.Chat) {
      if (preferences.indexed(message.actor)) transaction.indexSource(MessageProjection.of(policy, room, message))
      // Off: whatever the index held of the message, its vectors included, is deleted (design 8.2: not found, not embedded).
      else transaction.purgeSource(SearchSource.id(room.id, message.seq))
    }
}
