package blabber.storage.clickhouse

import blabber.domain.*
import blabber.storage.{ChatReads, HistoryPage, HistoryRead, Pending, Reading, RoomSummary, StoredPost}
import java.time.Instant
import ponygirls.clickhouse.{KeyRange, Parameter, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, RetrievalReads}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

/** [[ChatReads]] over one unit of work of the engine: every call answers from the unit's one state, the state at the
  * head the unit opened at, with the unit's own writes where it may write. So a list is one state with its counts and
  * a message with its recipients, whatever the number of statements a call makes, and a second call sees what the
  * first saw.
  *
  * '''Messages''' are read in ranges of their keys, which order by sequence, a page a statement
  * ([[StoreShape.page]]: as many of the heaviest rows the store may hold as one answer of the engine holds; every
  * such range is made in one place, [[page]]); the two visibility predicates of the model are evaluated here
  * over what a range returned. A read that selects by visibility goes on, page after page, until it has what it was
  * asked for or the room has no more: linear in what it has to pass, as a scan to a `LIMIT` is. One count is a
  * statement of this adapter over the typed columns of the messages ([[pending]]), and so is the search for bodies
  * of a size ([[chatMessagesOf]]). A message that is read by its key is a point read, alone or beside the rows of
  * its room in one call of several reads, which the engine bounds by what its rows measure ([[ChatUnit.read]]).
  *
  * '''Who may read a room''' is a point read: the row `blabber.member` of the reader's account and the room, which
  * exists exactly while the account has a participant there, active or left.
  *
  * `standing`: the caller's standing over the account rows as this unit reads them. `index`: the retrieval adapter,
  * whose reads take part in this unit through its view. */
private[clickhouse] class ClickHouseChatReads(unit: ChatUnit, index: ClickHouseRetrieval, val standing: CallerStanding) extends ChatReads {
  import BlabberKinds.{Head, Member, Request}
  /** How many keys of rooms or of members one statement reads. */
  private val ListPage = 1000
  protected def invariant(what: String): Nothing = throw new IllegalStateException("store invariant: " + what)
  /** The index in this unit; a unit that may write gives the one it writes through. */
  protected def retrieval: RetrievalReads = searching
  private lazy val searching: RetrievalReads = index.reads(unit.view)

  /** Every key of `kind` under `prefix`, a page a statement. */
  private def keysUnder(kind: String, prefix: String): Vector[ponygirls.clickhouse.Row] = {
    def from(beyond: Option[String], found: Vector[ponygirls.clickhouse.Row]): Vector[ponygirls.clickhouse.Row] = {
      val page = unit.range(KeyRange(kind, prefix, beyond, ListPage, reverse = false))
      if (page.size < ListPage) found ++ page else from(Some(page.last.key), found ++ page)
    }
    from(None, Vector.empty)
  }
  /** The rooms in which the account has a participant, active or left, in the order of their ids. */
  private def roomsOf(account: String): Vector[String] =
    if (!Keys.part(account)) Vector.empty else keysUnder(Member, Keys.members(account)).map(row => Keys.memberRoom(account, row.key))
  private def memberKey(room: String, account: String): Vector[(String, String)] =
    if (Keys.part(account) && Keys.part(room)) Vector(Member -> Keys.member(account, room)) else Vector.empty
  private def member(room: String, account: String): Boolean = memberKey(room, account).exists((kind, key) => unit.get(kind, key).nonEmpty)

  def room(id: String): Option[Room] = unit.room(id)
  def roomIds: Vector[String] = keysUnder(BlabberKinds.Room, "").map(_.key)
  def readable(id: String, reader: Reader): Option[Room] = if (!Keys.part(id)) None else {
    // The room, its head and the reader's member row: one statement.
    unit.read(Vector(BlabberKinds.Room -> id, Head -> id) ++ (if (reader.anyRoom) Vector.empty else memberKey(id, reader.account)), Vector.empty)
    unit.room(id).filter(found => reader.anyRoom || member(found.id, reader.account))
  }
  def readableRooms(reader: Reader): Map[String, Int] =
    if (reader.anyRoom) keysUnder(Head, "").map(row => row.key -> row.columns.n1.toInt).toMap
    else {
      val rooms = roomsOf(reader.account)
      rooms.zip(unit.all(rooms.map(Head -> _))).map((room, head) => room -> head.getOrElse(invariant("a member of a room without a head")).columns.n1.toInt).toMap
    }
  def memberRooms(account: String): Map[String, Boolean] = {
    val rooms = roomsOf(account)
    unit.read(rooms.flatMap(room => Vector(BlabberKinds.Room -> room, Head -> room)), Vector.empty)
    rooms.map(id => id -> unit.room(id).getOrElse(invariant("a member of a room that is absent")).archived.nonEmpty).toMap
  }

  def participants(room: String): Vector[Participant] = unit.participants(room)
  def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] =
    if (!Keys.part(room) || !Keys.part(owner) || !Keys.session(sessionKey)) None
    else unit.participantAt(room, Keys.participant(room, owner, Some(sessionKey)))
  def person(room: String, owner: String): Option[Participant] =
    if (!Keys.part(room) || !Keys.part(owner)) None else unit.participantAt(room, Keys.participant(room, owner, None))
  def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])] = {
    // The room, its head, the reader's member row and the first page of the participants: one statement.
    unit.enter(room, if (reader.anyRoom) Vector.empty else memberKey(room, reader.account))
    unit.room(room).filter(found => reader.anyRoom || member(found.id, reader.account)).map(found => found -> unit.participants(found.id))
  }

  def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary] =
    (if (reader.anyRoom) roomIds else roomsOf(reader.account)).flatMap { id =>
      unit.enter(id)
      unit.room(id).map { found =>
        val present = unit.participants(found.id)
        val active = present.filter(_.active)
        // A person is online by its live tabs' report, an agent session by its last sight.
        def count(kind: ParticipantKind, online: Boolean): Int =
          active.count(p => p.kind == kind && (!online || (if (kind == ParticipantKind.Human) p.reportedAt else p.lastSeenAt).exists(!_.isBefore(onlineSince))))
        val reading = active.find(p => p.kind == ParticipantKind.Human && p.owner == reader.account).map { person =>
          val (unread, direct) = unreadOf(found, person, reader, unreadCap)
          Reading(person.ackedSeq, unread, direct)
        }
        RoomSummary(found, present.exists(_.owner == reader.account), count(ParticipantKind.Human, online = false), count(ParticipantKind.Agent, online = false),
          count(ParticipantKind.Human, online = true), count(ParticipantKind.Agent, online = true), newest(found, 1, _.visibleTo(reader)).headOption.map(_.createdAt), reading)
      }
    }
  /** How many Chat messages above the person's mark the reader may see and the person did not send, and how many of
    * them are addressed to the person, each counted up to `cap`: a page after another above the mark, until both
    * counts are full or the room has no more. */
  private def unreadOf(room: Room, person: Participant, reader: Reader, cap: Int): (Int, Int) = {
    def from(after: Int, unread: Int, direct: Int): (Int, Int) =
      if (after >= room.lastSeq || (unread >= cap && direct >= cap)) (unread.min(cap), direct.min(cap))
      else {
        val page = above(room.id, after, unit.messagePage)
        val counted = page.map(_.message).filter(m => m.kind == MessageKind.Chat && !m.sender.exists(_.participantId == person.id) && m.visibleTo(reader))
        val next = (unread + counted.size, direct + counted.count(_.to.exists(_.participantId == person.id)))
        if (page.size < unit.messagePage) (next._1.min(cap), next._2.min(cap)) else from(page.last.message.seq, next._1, next._2)
      }
    from(person.ackedSeq, 0, 0)
  }

  /** One range of the room's messages, of a page at the most: the one place that reads messages by a range. A page
    * is what one answer of the engine holds of the heaviest rows the store may hold ([[StoreShape.page]], counted
    * from the store's record of the largest body where the layout is learned), so a range that asks for no more is
    * answered, whatever its rows hold; one that asked for more could fail, the unit with it, and the same way at
    * every attempt. A reader that asks for more has broken that, and is refused here before anything is read. */
  private def page(room: String, beyond: Option[String], rows: Int, reverse: Boolean): Vector[StoredMessage] = {
    if (rows > unit.messagePage) invariant("a range of more messages than a page")
    unit.range(KeyRange(BlabberKinds.Message, Keys.messages(room), beyond, rows, reverse)).map(BlabberRows.message)
  }
  /** One page of the room's messages above the sequence `after`, in the order of their sequences. */
  private def above(room: String, after: Int, rows: Int): Vector[StoredMessage] =
    page(room, Option.when(after >= 0)(unit.messageKey(room, after.toLong)), rows, reverse = false)
  /** One page of the room's messages below the sequence `before`, the newest first. */
  private def below(room: String, before: Long, rows: Int): Vector[StoredMessage] = page(room, Some(unit.messageKey(room, before)), rows, reverse = true)
  /** How many rows the next page asks for: what is still wanted and a few more, since some of a page may not be
    * selected; never more than a page. */
  private def rows(wanted: Long, have: Int): Int = (wanted - have + ClickHouseChatReads.Spare).min(unit.messagePage.toLong).max(1L).toInt
  /** The oldest `wanted` messages above `after` that `select` holds, oldest first: pages until it has them or the room
    * has no more. */
  private def oldest(room: String, after: Int, wanted: Long, select: Message => Boolean): Vector[Message] = {
    def from(after: Int, found: Vector[Message]): Vector[Message] = if (found.size >= wanted) found else {
      val asked = rows(wanted, found.size)
      val page = above(room, after, asked)
      val all = found ++ page.map(_.message).filter(select)
      if (page.size < asked) all else from(page.last.message.seq, all)
    }
    from(after, Vector.empty).take(wanted.min(Int.MaxValue.toLong).toInt)
  }
  /** The newest `wanted` messages below `before` that `select` holds, oldest first. */
  private def newestBelow(room: String, before: Long, wanted: Int, select: Message => Boolean): Vector[Message] = {
    def from(before: Long, found: Vector[Message]): Vector[Message] = if (found.size >= wanted || before <= 1) found else {
      val asked = rows(wanted.toLong, found.size)
      val page = below(room, before, asked)
      val all = found ++ page.map(_.message).filter(select)
      if (page.size < asked) all else from(page.last.message.seq.toLong, all)
    }
    from(before, Vector.empty).take(wanted).reverse
  }
  /** The newest `wanted` messages of the room that `select` holds, oldest first. A room whose head is 0 has none. */
  private def newest(room: Room, wanted: Int, select: Message => Boolean): Vector[Message] =
    if (room.lastSeq == 0 || wanted <= 0) Vector.empty else newestBelow(room.id, room.lastSeq.toLong + 1, wanted, select)

  def message(room: String, seq: Int): Option[Message] = stored(room, seq).map(_.message)
  private def stored(room: String, seq: Int): Option[StoredMessage] =
    if (!Keys.part(room) || seq < 1) None else unit.get(BlabberKinds.Message, unit.messageKey(room, seq.toLong)).map(BlabberRows.message)
  def postByRequest(senderId: Long, requestId: String): Option[StoredPost] = if (senderId < 0) None else
    unit.get(Request, Keys.request(senderId, requestId)).map(BlabberRows.request).map { (room, seq) =>
      val found = stored(room, seq).getOrElse(invariant("a request without its message"))
      StoredPost(found.message, found.outlooks)
    }

  /** The newest `limit` deliverable messages above the cursor and not above `head`, and how many the limit left out.
    *  - The cursor is the head: no statement.
    *  - At most a page lies above the cursor: one range above it; the model's predicate decides over what it returned.
    *  - More: ranges backwards from the head until `limit` deliverable messages are in hand; and, unless they reached
    *    the cursor, one statement of this adapter over the typed columns of the window's buckets for the count of all
    *    of them (128 buckets a statement). The count's condition is [[Message.deliverableTo]] written over the columns
    *    a message's row has for it. */
  def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = room(participant.room).map { found =>
    val cursor = after.max(0)
    def deliverable(m: Message): Boolean = m.seq > cursor && m.seq <= head && m.deliverableTo(participant)
    if (cursor >= head) Pending(head, Vector.empty, 0)
    else if (head.toLong - cursor <= unit.messagePage) {
      val visible = above(found.id, cursor, head - cursor).map(_.message).filter(deliverable)
      Pending(head, visible.takeRight(limit), (visible.size - limit).max(0))
    } else {
      def from(before: Long, taken: Vector[Message]): (Vector[Message], Boolean) =
        if (taken.size >= limit) (taken, false) else {
          val page = below(found.id, before, unit.messagePage)
          val all = taken ++ page.map(_.message).filter(deliverable)
          if (page.size < unit.messagePage || page.last.message.seq <= cursor + 1) (all, true) else from(page.last.message.seq.toLong, all)
        }
      val (taken, exhausted) = from(head.toLong + 1, Vector.empty)
      val newestFirst = taken.take(limit)
      val all = if (exhausted) taken.size.toLong else deliverableCount(participant, cursor, head)
      Pending(head, newestFirst.reverse, Math.toIntExact((all - newestFirst.size).max(0L)))
    }
  }
  /** How many messages of the participant's room above `after` and not above `head` are deliverable to it: counted by
    * the server over the typed columns of the buckets that hold those sequences. */
  private def deliverableCount(participant: Participant, after: Int, head: Int): Long = {
    val size = unit.bucket
    val buckets = ((after.toLong + 1) / size to head.toLong / size).map(Keys.bucket(participant.room, _, size)).toList
    buckets.grouped(SnapshotTable.MaxPrefixes).map { prefixes =>
      unit.view.select(SnapshotQuery(
        """SELECT toUInt64(count()) AS found FROM messages
          |WHERE toInt64(substring(key, length(key) - 9)) > {after:Int64} AND toInt64(substring(key, length(key) - 9)) <= {head:Int64}
          |  AND n1 != {participant:Int64} AND (empty(a1) OR has(a1, {recipient:String})) AND ({admits:Int64} = 1 OR s1 = {owner:String})""".stripMargin,
        List(SnapshotTable.under("messages", BlabberKinds.Message, prefixes)),
        List("after" -> Parameter.Whole(after.toLong), "head" -> Parameter.Whole(head.toLong), "participant" -> Parameter.Whole(participant.id),
          "recipient" -> Parameter.Text(participant.id.toString), "admits" -> Parameter.Whole(if (participant.accept == Accept.Room) 1L else 0L),
          "owner" -> Parameter.Text(participant.owner))))(_.whole("found")).sum
    }.sum
  }

  def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead] = readable(room, reader).map { found =>
    val visible: Message => Boolean = _.visibleTo(reader)
    page match {
      case HistoryPage.Newest => HistoryRead(found.lastSeq, newest(found, limit, visible), more = false)
      case HistoryPage.Before(seq) => HistoryRead(found.lastSeq, if (limit <= 0) Vector.empty else newestBelow(found.id, seq.toLong, limit, visible), more = false)
      case HistoryPage.After(seq) =>
        val above = oldest(found.id, seq, limit.toLong + 1, visible)
        HistoryRead(found.lastSeq, above.take(limit), more = above.size > limit)
    }
  }
  def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] = {
    // The room, its head, the reader's member row and the message: one statement.
    if (Keys.part(room) && seq >= 1)
      unit.read(Vector(BlabberKinds.Room -> room, Head -> room, BlabberKinds.Message -> unit.messageKey(room, seq.toLong)) ++
        (if (reader.anyRoom) Vector.empty else memberKey(room, reader.account)), Vector.empty)
    readable(room, reader).flatMap(found => message(found.id, seq)).filter(_.visibleTo(reader))
  }
  def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] =
    if (!Keys.part(room) || limit <= 0) Vector.empty
    else oldest(room, after, limit.toLong, m => m.kind == MessageKind.Chat && sender.forall(_ == m.actor))

  /** One statement over the typed columns of every message for the keys, a thousand a statement, and then the rows
    * of those keys, a page of keys a call of several reads: the engine bounds such a call by what its rows measure,
    * and where a page's rows measure more they are read one by one ([[ChatUnit.read]]). */
  def chatMessagesOf(bytes: Int): Vector[Message] = {
    def keys(beyond: String, found: Vector[String]): Vector[String] = {
      val page = unit.view.select(SnapshotQuery(
        s"SELECT key FROM messages WHERE s2 = '${BlabberRows.ChatWord}' AND n2 >= {bytes:Int64} AND key > {beyond:String} ORDER BY key LIMIT {rows:UInt64}",
        List(SnapshotTable("messages", BlabberKinds.Message, "")),
        List("bytes" -> Parameter.Whole(bytes.toLong), "beyond" -> Parameter.Text(beyond), "rows" -> Parameter.Whole(ListPage.toLong))))(_.text("key"))
      if (page.size < ListPage) found ++ page else keys(page.last, found ++ page)
    }
    val found = keys("", Vector.empty)
    if (found.isEmpty) Vector.empty
    else found.grouped(unit.messagePage).flatMap(page => unit.all(page.map(BlabberKinds.Message -> _)).flatten.map(BlabberRows.message(_).message)).toVector
  }

  def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = retrieval.search(query, vector)
  def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = retrieval.visible(query, hit)
}
private[clickhouse] object ClickHouseChatReads {
  /** How many rows beyond what is still wanted a page of a selecting read asks for. */
  val Spare = 3L
}
