package blabber.retrieval

import blabber.domain.{Message, MessageKind, Room}
import blabber.storage.ChatTransaction

/** Keeps the search index equal to what the messages and the senders' answers say (ruling R48): every Chat message has
  * its projection, eligible (found by search, embedded) exactly while its sender's messages are indexed; a pause keeps
  * what was indexed. System messages are never indexed. Called in the transaction that stores the message or projects
  * it again, under the lock of its room, which records the room in `searchable` before an eligible source can commit. */
final class MessageIndexer(policy: ProjectionPolicy, preferences: IndexingPreferences, val searchable: SearchableRooms) {
  /** Whether the message's source is eligible after this; false for a System message. */
  def project(transaction: ChatTransaction, room: Room, message: Message): Boolean =
    message.kind == MessageKind.Chat && {
      val indexed = preferences.indexed(message.actor)
      if (indexed) searchable.add(message.actor, room.id)
      transaction.indexSource(MessageProjection.of(policy, room, message).copy(eligible = indexed))
      indexed
    }
}
