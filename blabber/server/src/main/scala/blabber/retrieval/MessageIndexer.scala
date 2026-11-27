package blabber.retrieval

import blabber.domain.{Message, MessageKind, Room}
import blabber.storage.{ChatTransaction, SearchSource}

/** Keeps the search index equal to what the messages and the senders' answers say: a Chat message whose sender's
  * messages are indexed has its projection; any other message has no searchable source. System messages are never
  * indexed. Called under the lock of the message's room, in the transaction that stores it or projects it again. */
final class MessageIndexer(policy: ProjectionPolicy, preferences: IndexingPreferences) {
  /** At the post: a message whose sender is not indexed writes nothing to the index. */
  def stored(transaction: ChatTransaction, room: Room, message: Message): Unit =
    if (message.kind == MessageKind.Chat && preferences.indexed(message.actor)) transaction.indexSource(MessageProjection.of(policy, room, message))
  /** At start: the projection under the current policy and answer; a message whose sender is not indexed (the
    * configuration changed since it was indexed) is hidden: its source is neither found nor embedded, nothing is created
    * for it, and retention purges what is left. */
  def reproject(transaction: ChatTransaction, room: Room, message: Message): Unit =
    if (message.kind == MessageKind.Chat) {
      if (preferences.indexed(message.actor)) transaction.indexSource(MessageProjection.of(policy, room, message))
      else transaction.hideSource(SearchSource.id(room.id, message.seq))
    }
}
