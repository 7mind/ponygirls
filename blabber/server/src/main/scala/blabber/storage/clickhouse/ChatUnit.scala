package blabber.storage.clickhouse

import blabber.domain.{Participant, Room}
import ponygirls.clickhouse.{AnswerTooLarge, Found, KeyRange, ReadLimits, ReadView, Row, WriteView}
import scala.collection.mutable

/** What one unit of work has read and written of the chat rows (the design's B3): every read of a unit is of one
  * state, the unit's, with its own writes, so a second read of a row is answered from the first and a write of the
  * unit replaces what it read. It is what makes an operation a handful of statements where the service makes a dozen
  * calls: the room and its participants are read once, by the call that excludes ([[enter]], B4), and every call by a
  * participant's id is answered from the participant the unit read by its session or with its room.
  *
  * A room's participants are read to the end in pages ([[StoreShape.participantPage]]): only the active ones are
  * bounded by the service, and one that left stays until retention's cutoff. Nothing here bounds a room by a limit
  * of a statement. A point read is one statement; several keys and the two ranges of a page are one
  * (`ReadView.getAll`), and where their rows measure more than one such call may be answered, the same keys and
  * ranges are read one by one.
  *
  * `view`: the unit's view of the engine; `writer`: the same view where the unit may write. */
private[clickhouse] final class ChatUnit(val view: ReadView, writer: Option[WriteView], shape: StoreShape, layout: StoreLayout) {
  import BlabberKinds.*
  private val known = mutable.HashMap.empty[(String, String), Option[Row]]
  /** The rooms whose participants the unit has read to the end, each with the keys of its participants. */
  private val entered = mutable.HashMap.empty[String, mutable.SortedSet[String]]
  /** The key of each participant the unit has read, by its id. */
  private val keys = mutable.HashMap.empty[Long, String]
  private def invariant(what: String): Nothing = throw new IllegalStateException("store invariant: " + what)

  /** The size of a bucket of this store's messages. */
  def bucket: Int = layout.bucket(view)
  /** How many messages one statement reads of this store ([[StoreShape.page]]). */
  def messagePage: Int = layout.messagePage(view)
  def messageKey(room: String, seq: Long): String = Keys.message(room, seq, bucket)

  /** The keys the unit does not know yet and the ranges, in one statement where one may hold them; the rows of each
    * range. A range is never answered from what the unit knows. */
  def read(keys: Vector[(String, String)], ranges: Vector[KeyRange]): Vector[Vector[Row]] = {
    val unknown = keys.distinct.filterNot(known.contains)
    def one(asked: Vector[(String, String)], ranged: Vector[KeyRange]): Vector[Vector[Row]] = {
      val found =
        if (asked.size == 1 && ranged.isEmpty) Found(Vector(view.get(asked.head._1, asked.head._2)), Vector.empty)
        else try view.getAll(asked, ranged) catch { case _: AnswerTooLarge => Found(asked.map((kind, key) => view.get(kind, key)), ranged.map(view.range)) }
      asked.zip(found.rows).foreach((key, row) => known(key) = row)
      found.ranges.foreach(_.foreach(row => known((row.kind, row.key)) = Some(row)))
      found.ranges
    }
    if (unknown.isEmpty && ranges.isEmpty) Vector.empty
    else {
      val calls = unknown.grouped(ReadLimits.MaxKeys).toVector
      val first = one(calls.headOption.getOrElse(Vector.empty), ranges)
      calls.drop(1).foreach(one(_, Vector.empty))
      first
    }
  }
  def get(kind: String, key: String): Option[Row] = { read(Vector(kind -> key), Vector.empty); known((kind, key)) }
  /** The rows of `keys`, each at the place of its key. */
  def all(keys: Vector[(String, String)]): Vector[Option[Row]] = { read(keys, Vector.empty); keys.map(known) }
  /** One range by the engine's range statement, which reads what it returns: a range inside a call of several reads
    * reads every version under its prefix, whatever its limit, so only a room's participants are read so. Its rows are
    * not kept: a page of messages is as heavy as its bodies. */
  def range(range: KeyRange): Vector[Row] = view.range(range)
  private def writing: WriteView = writer.getOrElse(invariant("a write in a unit of work that only reads"))
  def put(row: Row): Unit = { writing.put(row); known((row.kind, row.key)) = Some(row) }
  def delete(kind: String, key: String): Unit = { writing.delete(kind, key); known((kind, key)) = None }
  /** A scope of the unit (`WriteView.attempt`): `work` runs once, here and now. What it wrote is the unit's when it
    * returns; when it throws, the engine drops what it wrote and this unit forgets what it learned inside it, the
    * writes with it, so that what the unit answers afterwards is what it would have answered without the scope.
    * What `work` threw is passed on. A read that failed inside the scope has ended the unit, kept or dropped. */
  def attempt[A](work: => A): A = {
    val (rows, rooms, ids) = (known.clone(), entered.map((room, found) => room -> found.clone()), keys.clone())
    try writing.attempt(work)
    catch {
      case error: Throwable =>
        known.clear(); known ++= rows
        entered.clear(); entered ++= rooms
        keys.clear(); keys ++= ids
        throw error
    }
  }

  /** The room with its head, when the unit knows both rows or reads them now. */
  def room(id: String): Option[Room] = if (!Keys.part(id)) None else {
    val rows = all(Vector(BlabberKinds.Room -> id, Head -> id))
    rows(0).map(row => BlabberRows.room(row, rows(1).getOrElse(invariant("a room without its head"))))
  }

  /** Reads the room, its head and its participants, to the end, unless the unit has: one statement for a room of at
    * most a page of participants, with the keys of `also` in it, and one more for each further page. */
  def enter(room: String, also: Vector[(String, String)] = Vector.empty): Unit = if (Keys.part(room) && !entered.contains(room)) {
    val prefix = Keys.participants(room)
    def page(beyond: Option[String], with_ : Vector[(String, String)]): Vector[Row] = {
      val ranges = read(with_, Vector(KeyRange(BlabberKinds.Participant, prefix, beyond, shape.participantPage, reverse = false),
        KeyRange(Seen, prefix, beyond, shape.participantPage, reverse = false)))
      ranges(0)
    }
    val found = mutable.SortedSet.empty[String]
    var rows = page(None, Vector(BlabberKinds.Room -> room, Head -> room) ++ also)
    found ++= rows.map(_.key)
    while (rows.size == shape.participantPage) {
      rows = page(Some(rows.last.key), Vector.empty)
      found ++= rows.map(_.key)
    }
    entered(room) = found
  } else if (also.nonEmpty) { read(also, Vector.empty); () }
  def hasEntered(room: String): Boolean = entered.contains(room)

  private def decoded(key: String): Option[Participant] = known.get((BlabberKinds.Participant, key)).flatten.map { description =>
    val participant = BlabberRows.participant(description, known.get((Seen, key)).flatten.getOrElse(invariant("a participant without its acknowledged state")))
    keys(participant.id) = key
    participant
  }
  /** Every participant of the room, active or left, in the order of their ids, which is that of their creation. */
  def participants(room: String): Vector[Participant] = if (!Keys.part(room)) Vector.empty else {
    enter(room)
    entered(room).toVector.flatMap(decoded).sortBy(_.id)
  }
  /** The participant under `key` of `room`: from the room's participants where the unit has read them, otherwise its
    * two rows and the room's two in one statement. */
  def participantAt(room: String, key: String): Option[Participant] =
    if (entered.contains(room)) Option.when(entered(room).contains(key))(key).flatMap(decoded)
    else {
      read(Vector(BlabberKinds.Participant -> key, Seen -> key, BlabberKinds.Room -> room, Head -> room), Vector.empty)
      decoded(key)
    }
  /** The participant of an id: the one the unit read before under that id, otherwise through the row of its id. */
  def participantById(id: Long): Option[Participant] = if (id < 0) None else
    keys.get(id).orElse(get(ParticipantId, Keys.participantId(id)).map(_.body)).flatMap { key =>
      participantAt(Keys.participant(key)._1, key).filter(_.id == id)
    }
  /** The description row of a participant the unit has read. */
  def description(participant: Participant): Row =
    known.get((BlabberKinds.Participant, Keys.participant(participant.room, participant.owner, participant.sessionKey))).flatten
      .getOrElse(invariant("a participant the unit has not read"))
  /** The store's own mark of a participant the unit has read (the design's 2.6 (a)): its id, and the count of the
    * writes of its description, which every write of the participant that is no acknowledgement raises
    * ([[describe]]) and no acknowledgement touches. Two states of the store in which the participant of a session has
    * the same mark have between them no unit that wrote it otherwise than by an acknowledgement: an attach of the
    * session raises the count also where it changes no value, a detach, an archive and the absence sweep raise it,
    * and a participant that retention deleted is gone, or another one under the same key, with another id. */
  def mark(participant: Participant): ChatUnit.Mark = ChatUnit.Mark(participant.id, BlabberRows.writes(description(participant)))

  /** Writes the description of a participant (a write that is no acknowledgement: its count is raised) and, with
    * `acknowledged`, what acknowledgements write of it. */
  def describe(participant: Participant, acknowledged: Boolean): Unit = {
    val key = Keys.participant(participant.room, participant.owner, participant.sessionKey)
    val before = known.get((BlabberKinds.Participant, key)).flatten.fold(0L)(BlabberRows.writes)
    put(BlabberRows.participant(participant, before + 1))
    if (acknowledged) put(BlabberRows.seen(participant))
    entered.get(participant.room).foreach(_ += key)
    keys(participant.id) = key
  }
  /** Writes what an acknowledgement writes of a participant, and nothing else of it. */
  def acknowledge(participant: Participant): Unit = put(BlabberRows.seen(participant))
  /** Deletes a participant's rows. */
  def forget(participant: Participant): Unit = {
    val key = Keys.participant(participant.room, participant.owner, participant.sessionKey)
    delete(BlabberKinds.Participant, key)
    delete(Seen, key)
    delete(ParticipantId, Keys.participantId(participant.id))
    entered.get(participant.room).foreach(_ -= key)
    keys.remove(participant.id)
    ()
  }
}
private[clickhouse] object ChatUnit {
  /** A participant's id with the count of the writes of its description ([[ChatUnit.mark]]). */
  final case class Mark(id: Long, writes: Long)
}
