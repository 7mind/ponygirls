package blabber.storage.clickhouse

import blabber.domain.*
import blabber.storage.{Acknowledgement, ChatTransaction, ExpiredPart, NewParticipant, RowChecks, SearchSource, Seen}
import java.time.Instant
import ponygirls.clickhouse.{KeyRange, Row, WriteView}
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit, SourceProjection}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

/** [[ChatTransaction]] over one unit of work of the engine that may write: the reads of [[ClickHouseChatReads]] and
  * the primitives that write. What the unit puts and deletes is one block of the engine's log when the unit ends, or
  * nothing.
  *
  * '''Exclusion''' (the design's B4). Every two units that may write are ordered by the engine: in this process they
  * run one at a time, each on the state the one before it left, and a unit of another process that read the same head
  * fails `conflict-with-writer`. So [[lockRoom]], [[lockOrCreateRoom]] and [[lockParticipants]] take nothing; the
  * first two are the occasion to read the room, its head and its participants in one statement, which every caller
  * asks for next.
  *
  * '''Uniqueness''' (B5) is a read at the unit's head: one participant of a room, an owner and a session key, and one
  * person of a room and an owner, are one key each; one active holder of a handle is decided over the room's
  * participants, which the unit has; one message of a sender and a request id is the row `blabber.request`.
  *
  * '''Acknowledgements''' ([[seen]], [[markRead]], [[touch]], [[withdraw]]) put the row `blabber.seen` of their
  * participant and nothing else. The participant and the head of its room are of the unit's one state, so the head
  * they use is the room's when the participant is written. Every other write of a participant puts its description,
  * whose count it raises ([[ChatUnit.describe]]).
  *
  * '''Identities.''' The first unit that names an account as a room's creator, as who archived it, as a
  * participant's owner, or as a message's account, a recipient's or the owner of a handle among the outlooks of its
  * post, puts the row `blabber.identity` of that account; no unit deletes it. An account that owns a participant of
  * the room has its row, so a post asks nothing.
  *
  * '''The index.''' A message's source is put through the retrieval adapter over this unit's view ([[indexSource]]).
  * A batch of projections ([[indexSources]]) asks the index which of them it does not hold as projected and writes
  * those alone: a batch that changes nothing reads two ranges of the index's keys and puts nothing. Retention purges
  * the sources of a part's messages in one call of the index ([[expire]]).
  *
  * `index`: the retrieval adapter, which writes a message's source through this unit's view. `memory`: what the
  * storage remembers of retention ([[ExpiryMemory]]); what this unit learns for it is [[learned]], for the storage
  * to take once the unit has ended well. */
private[clickhouse] final class ClickHouseChatWrites(unit: ChatUnit, view: WriteView, shape: StoreShape, index: ClickHouseRetrieval, standing: CallerStanding,
    memory: ExpiryMemory) extends ClickHouseChatReads(unit, index, standing) with ChatTransaction {
  import BlabberKinds.{Counter, CounterKey, Due, Identity, Member, Request}
  /** A write that breaks an invariant of the store. */
  private def refuse(invariant: String): Nothing = throw new IllegalStateException("store invariant: " + invariant)
  private lazy val writing: RetrievalUnit = index.on(view)
  override protected def retrieval: RetrievalReads = writing

  private def existingRoom(id: String): Room = unit.room(id).getOrElse(refuse("unknown room"))
  private def existingParticipant(id: Long): Participant = unit.participantById(id).getOrElse(refuse("unknown participant"))
  /** Records that chat data names the account, unless it is known to be recorded: `named` when a participant of a
    * room the unit has read is the account's. */
  private def name(account: String, named: Boolean): Unit =
    if (!named && unit.get(Identity, Keys.identity(account)).isEmpty) unit.put(BlabberRows.identity(account))
  /** What takes the room's other participants to decide, and what the row breaks by itself. */
  private def check(participant: Participant): Unit = {
    val others = unit.participants(participant.room).filter(_.id != participant.id)
    if (participant.active && others.exists(other => other.active && other.handle == participant.handle)) refuse("active handle taken")
    if (participant.kind == ParticipantKind.Human && others.exists(other => other.kind == ParticipantKind.Human && other.owner == participant.owner)) refuse("second person")
    RowChecks.participant(participant).foreach(refuse)
  }

  def lockRoom(id: String): Option[Room] = { unit.enter(id); unit.room(id) }
  // Units that may write are ordered by the engine, whatever they name.
  def lockParticipants(ids: Vector[Long]): Unit = ()
  def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = {
    if (!Keys.part(id)) refuse("room shape")
    // The room, its head, the counter of participant ids, the creator's identity and the room's participants: one statement.
    unit.enter(id, Vector(Counter -> CounterKey, Identity -> Keys.identity(createdBy)))
    unit.room(id).getOrElse {
      RowChecks.room(id, retentionDays).foreach(refuse)
      val created = Room(id, "", retentionDays, 0, createdBy, createdAt, None)
      unit.put(BlabberRows.room(created))
      unit.put(BlabberRows.head(id, 0))
      name(createdBy, named = false)
      created
    }
  }
  def setTopic(room: String, topic: String): Unit = unit.put(BlabberRows.room(existingRoom(room).copy(topic = topic)))
  def setArchived(room: String, archived: Option[Archive]): Unit = {
    unit.put(BlabberRows.room(existingRoom(room).copy(archived = archived)))
    archived.foreach(archive => name(archive.by, named = false))
  }

  def insertParticipant(participant: NewParticipant): Participant = {
    existingRoom(participant.room)
    val present = unit.participants(participant.room)
    // Refused for an owner or a session key that a key cannot hold, before anything is written.
    Keys.participant(participant.room, participant.owner, participant.sessionKey)
    if (participant.sessionKey.exists(key => present.exists(other => other.owner == participant.owner && other.sessionKey.contains(key)))) refuse("session key taken")
    val id = unit.get(Counter, CounterKey).fold(1L)(_.columns.n1)
    val created = Participant(id, participant.room, participant.owner, participant.nick, participant.kind, participant.displayName, participant.agent,
      participant.sessionKey, participant.about, ParticipantState.Active, participant.accept, participant.ackedSeq, participant.lastSeenAt, participant.activeSince,
      Activity.Unknown, None, None)
    check(created)
    unit.put(BlabberRows.counter(id + 1))
    unit.describe(created, acknowledged = true)
    unit.put(BlabberRows.participantId(id, Keys.participant(created.room, created.owner, created.sessionKey)))
    val owned = present.count(_.owner == created.owner)
    unit.put(BlabberRows.member(created.owner, created.room, owned + 1))
    name(created.owner, named = owned > 0)
    created
  }
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = {
    val before = existingParticipant(id)
    if (before.kind != ParticipantKind.Agent) refuse("unknown participant")
    val after = before.copy(nick = nick, agent = Some(agent), about = about, accept = accept, activity = activity.getOrElse(before.activity),
      lastSeenAt = Some(seenAt), activeSince = seenAt, state = ParticipantState.Active, leftAt = None)
    check(after)
    // A write of the description whatever it changes: its count is raised.
    unit.describe(after, acknowledged = true)
    after
  }
  def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = {
    val before = existingParticipant(id)
    if (before.kind != ParticipantKind.Human) refuse("unknown participant")
    val after = before.copy(displayName = displayName, about = about, activeSince = at, state = ParticipantState.Active, leftAt = None)
    check(after)
    unit.describe(after, acknowledged = false)
    after
  }
  def leave(id: Long, at: Instant): Unit = {
    val after = existingParticipant(id).copy(state = ParticipantState.Left, leftAt = Some(at))
    RowChecks.participant(after).foreach(refuse)
    unit.describe(after, acknowledged = false)
  }

  /** The head of the participant's room in the unit's state, which is the room's when the participant is written. */
  private def head(participant: Participant): Int = existingRoom(participant.room).lastSeq
  private def acknowledge(participant: Participant): Unit = {
    RowChecks.participant(participant).foreach(refuse)
    unit.acknowledge(participant)
  }
  def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] =
    unit.participantById(id).filter(p => p.active && p.kind == ParticipantKind.Human && !p.reportedAt.exists(_.isAfter(unlessAfter))).map { participant =>
      acknowledge(participant.copy(lastSeenAt = Some(at), reportedAt = Some(at)))
      head(participant)
    }
  def withdraw(id: Long): Option[Int] = unit.participantById(id).filter(_.reportedAt.nonEmpty).map { participant =>
    acknowledge(participant.copy(reportedAt = None))
    head(participant)
  }
  def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] = unit.participantById(id).flatMap { participant =>
    // The rule answers nothing for a participant that is not active.
    val seen = Acknowledgement(id, after, at, activity).recorded(participant, head(participant))
    seen.foreach(recorded => acknowledge(recorded.participant))
    seen
  }
  def markRead(id: Long, seq: Int): Option[Int] = unit.participantById(id).filter(_.active).map { participant =>
    val marked = Acknowledgement.sequence[Acknowledgement.Read](participant.ackedSeq, seq, head(participant))
    acknowledge(participant.copy(ackedSeq = marked))
    marked
  }

  def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = {
    val room = existingRoom(message.room)
    if (room.lastSeq == Int.MaxValue || message.seq != room.lastSeq + 1) refuse("sequence is not the head plus one")
    val present = unit.participants(room.id)
    (message.sender.map(_.participantId).toVector ++ message.to.map(_.participantId)).foreach { id =>
      if (!present.exists(_.id == id)) refuse(if (unit.participantById(id).isEmpty) "unknown participant" else "participant of another room")
    }
    RowChecks.message(message, requestId).foreach(refuse)
    if (requestId.exists(id => message.sender.exists(sender => postByRequest(sender.participantId, id).nonEmpty))) refuse("request id taken")
    val stored = StoredMessage(message, requestId, outlooks)
    unit.put(BlabberRows.head(room.id, message.seq))
    unit.put(BlabberRows.message(stored, unit.bucket))
    for (id <- requestId; sender <- message.sender) unit.put(BlabberRows.request(sender.participantId, id, room.id, message.seq))
    val due = BlabberRows.due(stored)
    // Told now, whatever becomes of the unit: a key at or below what retention remembers of the room gives that up.
    memory.appended(room.id, due.key)
    unit.put(due)
    (message.actor +: (message.to.map(_.owner) ++ outlooks.map(outlook => Handle.ownerOf(outlook.handle)))).distinct
      .foreach(account => name(account, named = present.exists(_.owner == account)))
  }

  def indexSource(source: SourceProjection): Unit = writing.put(source)
  /** The index is asked which of the sources it does not hold as `put` would leave them (`outstanding`: ranges of its
    * keys, two for sources that are neighbours as a room's are, whatever their number), and those alone are written,
    * in their order and in one call (`putAll`, which makes every check of `put`, so what the index refuses it
    * refuses there). For every other source `put` would change nothing, so the index holds afterwards what the
    * calls one after another would leave. A batch that names a source twice is the calls one after another: the
    * index answers for each source as if it were the only one. So is a call of one source, which the start makes
    * for each message of a batch of the largest bodies: `put` reads that source's row once and writes what it
    * changes, where asking first would read it twice. */
  def indexSources(sources: Vector[SourceProjection]): Unit =
    // One source is `put` by itself, one read of its row: asked first, it would be read twice.
    if (sources.size == 1 || sources.map(_.id).distinct.size != sources.size) sources.foreach(indexSource)
    else if (sources.nonEmpty) {
      val changed = writing.outstanding(sources).projection
      val written = sources.filter(source => changed(source.id))
      if (written.nonEmpty) writing.putAll(written)
    }
  def purgeSource(id: String): Unit = writing.purge(id)

  def absent(room: String, seenBefore: Instant, at: Instant): Int = {
    val gone = unit.participants(room).filter(p => p.active && p.lastSeenAt.fold(p.activeSince)(seen => if (seen.isAfter(p.activeSince)) seen else p.activeSince).isBefore(seenBefore))
    gone.foreach(participant => leave(participant.id, at))
    gone.size
  }

  /** What this unit learned for the storage's memory of retention: for each room a part of it deleted messages of,
    * the last `due` key up to which it deleted every row it read, with the number of appends [[ExpiryMemory.begin]]
    * gave the part. The storage takes it once the unit has ended well, and only then. */
  private var deletedUpTo = Map.empty[String, (String, Long)]
  def learned: Map[String, (String, Long)] = deletedUpTo
  /** What this unit's parts of retention named, for each room: how many messages and participants, and whether
    * something of the room was left. The storage takes it when the unit has ended: from a unit that ended well
    * whether the room's part is the store's again, from one that was refused as too large or too long how many the
    * next part may name ([[ExpiryMemory]]). */
  private var named = Map.empty[String, (Int, Boolean)]
  def parted: Map[String, (Int, Boolean)] = named

  /** The rows of `blabber.due` of the room in the order of their keys, which is that of the creation times, from the
    * key `beyond` on (none: from the beginning of the room's rows), as far as it takes to find `most` whose messages
    * were created before `cutoff` or to reach the first row of a later millisecond than the cutoff's: every row
    * read, and those of them that are due, at most `most`. */
  private def due(room: String, cutoff: Instant, most: Int, beyond: Option[String]): (Vector[Row], Vector[Row]) = {
    val last = Math.floorDiv(Math.addExact(Math.multiplyExact(cutoff.getEpochSecond, 1000000000L), cutoff.getNano.toLong), 1000000L)
    val whole = cutoff.getNano % 1000000 == 0
    // No row of the cutoff's own millisecond is due when the cutoff is a whole millisecond, and none of a later one.
    def passed(row: Row): Boolean = { val millis = Keys.due(row.key)._1; millis > last || (whole && millis == last) }
    def from(beyond: Option[String], read: Vector[Row], found: Vector[Row]): (Vector[Row], Vector[Row]) = {
      val asked = most - found.size
      val page = unit.range(KeyRange(Due, Keys.dues(room), beyond, asked, reverse = false))
      val all = found ++ page.filter(BlabberRows.dueBefore(_, cutoff))
      if (all.size >= most || page.size < asked || page.lastOption.exists(passed)) (read ++ page, all) else from(Some(page.last.key), read ++ page, all)
    }
    from(beyond, Vector.empty, Vector.empty)
  }
  /** A part of what retention names: at most a part of messages, those created first, each with its request row,
    * its `due` row and its source in the index; then, where the part has room left, participants that left before
    * the cutoff, each with its rows. `more` exactly when the range of due rows returned one beyond the part or such
    * a participant is left: a call that answers it has deleted a whole part.
    *
    * '''How many a part names''' is the store's [[StoreShape.expiryPart]], or what the storage lowered it to for
    * this room after a unit of the room's part was refused as too large or too long ([[ExpiryMemory.part]]): a part
    * is counted in messages, and what it deletes of the index grows with what the messages' sources hold.
    *
    * '''The sources''' of the part's messages are purged in one call of the index (`purgeAll`): a room's sources are
    * neighbours in the index's keys, so the call reads four ranges for a part whose sources hold up to a thousand
    * rows of each kind, and a range more for each further thousand of the vectors' rows (one for each batch of
    * chunks the worker accepted), where a purge a message is four statements each. It deletes every such row in
    * this unit. A System message has no source, and its id is named in vain.
    *
    * '''Where the range begins.''' Beyond the last `due` key of the room up to which this storage's parts have
    * deleted every row ([[ExpiryMemory]]), so that a part does not read again what earlier parts deleted and the
    * engine has not collected; from the beginning of the room's rows where the storage remembers nothing of the
    * room: after a start, and after a message was stored with a creation time at or before the remembered one. */
  def expire(room: String, cutoff: Instant): ExpiredPart = if (unit.room(room).isEmpty) ExpiredPart(0, 0, more = false) else {
    val part = memory.part(room, shape.expiryPart)
    val (beyond, appends) = memory.begin(room)
    val (read, found) = due(room, cutoff, part + 1, beyond)
    val messages = found.take(part)
    // Noted before the index is asked: a unit that fails from here on named these.
    named = named.updated(room, (messages.size, true))
    messages.foreach { row =>
      unit.delete(BlabberKinds.Message, unit.messageKey(room, Keys.due(row.key)._2.toLong))
      BlabberRows.dueRequest(row).foreach(unit.delete(Request, _))
      unit.delete(Due, row.key)
    }
    if (messages.nonEmpty) writing.purgeAll(messages.map(row => SearchSource.id(room, Keys.due(row.key)._2)))
    // Every row the range read up to this key is deleted by this part: no row that was read and left lies before it.
    val deleted = messages.iterator.map(_.key).toSet
    read.takeWhile(row => deleted(row.key)).lastOption.foreach(row => deletedUpTo = deletedUpTo.updated(room, (row.key, appends)))
    val present = unit.participants(room)
    val left = present.filter(_.leftAt.exists(_.isBefore(cutoff)))
    val gone = left.take(part - messages.size)
    gone.foldLeft(present) { (remaining, participant) =>
      unit.forget(participant)
      val owned = remaining.count(other => other.owner == participant.owner && other.id != participant.id)
      if (owned == 0) unit.delete(Member, Keys.member(participant.owner, room)) else unit.put(BlabberRows.member(participant.owner, room, owned))
      remaining.filter(_.id != participant.id)
    }
    val more = found.size > part || left.size > gone.size
    named = named.updated(room, (messages.size + gone.size, more))
    ExpiredPart(messages.size, gone.size, more)
  }
}
