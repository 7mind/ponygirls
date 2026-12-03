package blabber.storage.clickhouse

import java.util.concurrent.ConcurrentHashMap

/** What one storage, which is one process's, remembers of retention (the design's amendment 13.6): for each room the
  * last key of `blabber.due` up to which a part of [[ClickHouseChatWrites.expire]] deleted every row it read, so that
  * the next part's range begins beyond it and does not read again the rows that earlier parts deleted, which stay in
  * the engine's log, a version and a delete each, until the engine collects them. It is held nowhere else: a start
  * has an empty memory, and the first part of each room then reads from the beginning of the room's rows.
  *
  * '''Why a row is never missed.''' The memory of a room is a key at or below which the store holds no row of the
  * room, and it is given up as soon as that may no longer be so.
  *  - It is taken only from a unit that ended well ([[deleted]]): what a unit that failed deleted may still be there.
  *  - It passes no row that was read and left: a part remembers the last key of the rows it deleted without a gap
  *    from where its range began, and a row of the cutoff's own millisecond that is not due yet ends that run.
  *  - A message's `due` row is written by [[ClickHouseChatWrites.appendMessage]] alone, and its key is the message's
  *    creation time, which the service's clock gives and which need not rise. So every unit of this storage that
  *    appends a message tells the memory when it does ([[appended]]), whatever becomes of the unit: a key at or below
  *    the remembered one gives the room's memory up, and the next part reads from the beginning.
  *  - Units that may write run one at a time in a process and each on the state the one before it left, but what a
  *    unit learned is taken after it has ended, when the next may already run. So a part takes with it the number of
  *    appends the room had seen when its range began ([[begin]]), and what it learned is dropped when the room has
  *    seen one since: the memory then stays where it was, which is still true.
  *
  * It holds for one serving process a database (owner decision Q293): a second process that appends a message with
  * an earlier creation time than this one remembers is not seen here, and its message would wait for this process's
  * next start. A room's entry is a key and a number, kept for the life of the process for each room that retention
  * has deleted a message of or that got a message. */
private[clickhouse] final class ExpiryMemory {
  private final case class Known(beyond: Option[String], appends: Long)
  private val rooms = new ConcurrentHashMap[String, Known]
  private val Nothing = Known(None, 0L)
  /** Where a range of the room's due rows may begin, none for the beginning, and the number of appends to give
    * back with what the part learns. */
  def begin(room: String): (Option[String], Long) = { val known = rooms.getOrDefault(room, Nothing); (known.beyond, known.appends) }
  /** A unit of this storage puts the `due` row `key` of the room: called when it does, whatever the unit's end. */
  def appended(room: String, key: String): Unit = {
    rooms.compute(room, (_, held) => { val known = if (held == null) Nothing else held; Known(known.beyond.filter(_ < key), known.appends + 1) })
    ()
  }
  /** A part that ended well deleted every `due` row of the room it read from where it began up to `last`; `appends`
    * is what [[begin]] gave it. */
  def deleted(room: String, last: String, appends: Long): Unit = {
    rooms.compute(room, (_, held) => {
      val known = if (held == null) Nothing else held
      if (known.appends != appends) known else Known(Some(known.beyond.fold(last)(before => if (before > last) before else last)), appends)
    })
    ()
  }
}
