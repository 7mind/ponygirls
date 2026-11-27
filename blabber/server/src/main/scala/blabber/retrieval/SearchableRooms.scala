package blabber.retrieval

import java.util.concurrent.atomic.AtomicReference

/** For each sender account, the rooms in which the search index may hold a source of its that is eligible (found by
  * search, claimable for embedding): a superset of the committed state, process-local like the room signals (one
  * replica). An entry is added under the room's lock before the transaction that makes a source eligible commits, and
  * removed only after a transaction that made every source of the account in the room ineligible committed, under the
  * room's lock, and only when no addition happened since that transaction took the lock ([[mark]]). A search fails
  * closed on a room where an account that is answered off may still be found ([[unsettled]]). */
final class SearchableRooms {
  private final case class Entry(rooms: Map[String, Long])
  private val state = new AtomicReference(Map.empty[String, Entry])
  private val additions = new java.util.concurrent.atomic.AtomicLong(0L)

  /** Under the room's lock, before the transaction that makes a source of `account` in `room` eligible commits. */
  def add(account: String, room: String): Unit = {
    val generation = additions.incrementAndGet()
    state.updateAndGet(current => current.updated(account, Entry(current.get(account).fold(Map.empty[String, Long])(_.rooms).updated(room, generation))))
    ()
  }
  /** Under the room's lock: the generation of the account's entry for the room, to be passed to [[settle]]. */
  def mark(account: String, room: String): Option[Long] = state.get.get(account).flatMap(_.rooms.get(room))
  /** After the transaction that made every source of `account` in `room` ineligible committed: removes the entry unless
    * an addition happened after `mark` was read. */
  def settle(account: String, room: String, marked: Option[Long]): Unit = {
    state.updateAndGet { current =>
      current.get(account) match {
        case Some(entry) if entry.rooms.get(room) == marked =>
          val rooms = entry.rooms - room
          if (rooms.isEmpty) current - account else current.updated(account, Entry(rooms))
        case _ => current
      }
    }
    ()
  }
  /** The rooms of `scope` in which an account whose messages `preferences` does not index now may still be found. */
  def unsettled(scope: Set[String], preferences: IndexingPreferences): Set[String] =
    state.get.iterator.collect { case (account, entry) if !preferences.indexed(account) => entry.rooms.keySet.intersect(scope) }.flatten.toSet
}
