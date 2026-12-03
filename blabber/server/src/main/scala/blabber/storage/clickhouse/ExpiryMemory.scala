package blabber.storage.clickhouse

import java.util.concurrent.ConcurrentHashMap
import ponygirls.storage.{StorageFailure, StorageFailureClass}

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
  * has deleted a message of or that got a message.
  *
  * '''How much a part of a room names.''' A part is a number of messages, the store's ([[StoreShape.expiryPart]]),
  * and not a weight: what a message's source holds in the index (a row for each batch of chunks the worker
  * accepted) is deleted in the part's unit, and a part of heavy sources can be more than a unit of the engine may
  * change or last. Such a unit is refused, nothing of it exists, and the same part would be refused again. So
  * the storage keeps for each room what its next part may name ([[part]]), by one rule: '''a room's part is halved,
  * down to one message, each time a unit that named some of the room for retention is refused as too large or too
  * long ([[refused]]), and is the store's part again after a part of the room that ended well and left nothing of it
  * ([[ended]])'''. While something of the room is left it does not grow: a size that was refused would be refused
  * again for sources as heavy, and a refusal costs the room the rest of its pass. A refusal is told from the
  * failure's class alone ([[ExpiryMemory.refusal]]), and the failure reaches the caller as it is. */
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
  /** What a room's next part may name, where it is less than the store's part: present only after a refusal. */
  private val lowered = new ConcurrentHashMap[String, Integer]
  /** How many messages and participants the room's next part names at the most: `whole`, the store's part, unless a
    * unit of the room's part was refused and nothing of the room has ended well with nothing left since. */
  def part(room: String, whole: Int): Int = { val held = lowered.get(room); if (held == null) whole else math.min(held.intValue, whole) }
  /** A unit that named `named` messages and participants of the room for retention was refused as too large or too
    * long: the room's next part names half as many, one at the least. Nothing for a unit that named none. */
  def refused(room: String, named: Int): Unit = if (named >= 1) { lowered.put(room, Integer.valueOf(math.max(named / 2, 1))); () }
  /** A part of the room ended well; `more`: whether something of it is left. With nothing left, the room's next
    * part is the store's again. */
  def ended(room: String, more: Boolean): Unit = if (!more) { lowered.remove(room); () }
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
private[clickhouse] object ExpiryMemory {
  /** Whether the failure of a unit says that the unit was more than the engine lets a unit change or last: the two
    * classes after which nothing of the unit exists and the same unit would fail the same way. */
  def refusal(failure: Throwable): Boolean =
    StorageFailure.classOf(failure).exists(found => found == StorageFailureClass.UnitTooLarge || found == StorageFailureClass.UnitTooLong)
}
