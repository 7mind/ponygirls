package blabber.application

import blabber.domain.*
import blabber.retrieval.{Labels, MessageIndexer, MessageProjection, ProjectionPolicy}
import blabber.storage.{ChatReads, ChatStore, SearchSource}
import cats.effect.IO
import cats.syntax.all.*
import ponygirls.retrieval.*

final case class Search(query: String, mode: RetrievalMode, room: Option[String], direct: Option[Boolean], sender: Option[String], includeArchived: Boolean,
  othersDirect: Boolean, offset: Int, limit: Int)
/** A message found, as it is now, with the UTF-16 offsets of the chunk that ranked best. */
final case class Found(message: Message, chunkStart: Int, chunkEnd: Int, score: Double)
final case class SearchPage(hits: Vector[Found], mode: RetrievalMode, countScope: CountScope, total: Long, rankingLimit: Option[Int], pending: Long)
/** `modes`: for room messages; `directModes`: for direct messages, which are indexed in the same index (Q207). */
final case class Capabilities(modes: Vector[RetrievalMode], directModes: Vector[RetrievalMode])

/** Search (design section 8, owner decisions Q206 to Q209, rulings R37 to R48). Visibility is a set of labels
  * ([[Labels]]) that the index matches against each source's audience inside its statement, before ranking, counting
  * and paging:
  *
  *  - the rooms of a query: the named room when the caller may read it (an account with a participant record in it, or
  *    an administrator on a browser session), otherwise `not-found`; without a room, the rooms of which the caller's
  *    account is a member, for a token as for a browser session. Archived rooms only with `includeArchived`.
  *  - per room R: `r:R` and `d:R:<caller's account>`; `x:R` too when the caller asked for others' direct messages and
  *    may (an administrator on a browser session where `othersDirectAllowed`), otherwise the request is `forbidden`.
  *
  * The caller is read again in each unit of work that reads the page (after the query vector, and at each retry), and
  * that caller reads it ([[Caller.current]]). A page is one unit of work that only reads ([[ChatStore.read]]), and a
  * store may answer its calls from different states: the scope is read before the query and once more after it, with
  * every hit's message under the reader's own predicates, and when the two reads differ or a hit is gone or no longer
  * readable, the page is discarded whole and read again, at most [[Attempts]] times, then R44. The query names the id
  * prefixes of its rooms' sources ([[blabber.storage.SearchSource.prefix]]) as a hint for the store's index and never
  * as a filter: whether a hit is shown is decided by the reader's predicates alone, for a hit under the prefixes and
  * for one that is not. A failure of the store
  * itself is raised as the store gave it: to the route for a search, and at start ([[reproject]]), where it ends the
  * start once a unit that the store refused for another writer has been made again in vain. `queries`: the query client of the configured endpoint; without one only
  * lexical search is served. `candidatesPerLeg`: the index's ranking window of a leg. `background`: the store through
  * the admission of work no request waits for (the projection at start). */
final class SearchService(store: ChatStore, background: ChatStore, indexer: MessageIndexer, policy: ProjectionPolicy, time: TimeSource,
  queries: Option[EmbeddingClient], othersDirectAllowed: Boolean, candidatesPerLeg: Int) {
  import SearchService.*

  val capabilities: Capabilities = {
    val modes = if (queries.nonEmpty) Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid) else Vector(RetrievalMode.Lexical)
    Capabilities(modes, modes)
  }
  /** R42, R43: the ranking window of the mode; none for Lexical, which counts every match. */
  def rankingLimit(mode: RetrievalMode): Option[Int] = mode match {
    case RetrievalMode.Lexical => None
    case RetrievalMode.Semantic => Some(candidatesPerLeg)
    case RetrievalMode.Hybrid => Some(candidatesPerLeg * 2)
  }

  /** R38, after the room's readability: the remaining members of the request. */
  private def validate(command: Search): Unit = {
    check(!blank(command.query) && command.query.length <= MaxQueryUnits, s"query must have 1 to $MaxQueryUnits UTF-16 units and not be blank")
    check(command.query.indexOf(0) < 0, "query must not contain NUL")
    check(command.limit >= 1 && command.limit <= MaxLimit, s"limit must be 1 to $MaxLimit")
    check(command.offset >= 0, "offset must not be negative")
    check(rankingLimit(command.mode).forall(command.offset < _), "offset beyond the ranking limit of the mode")
    check(command.sender.forall(_.matches(Syntax.UserId)), "invalid sender")
  }
  /** The rooms a request may cover, each with whether it is archived, before `includeArchived` is applied. */
  private def readable(transaction: ChatReads, caller: Caller, command: Search): Map[String, Boolean] = command.room match {
    case Some(id) => transaction.readable(id, Reader(caller.accountId, caller.administrator, othersDirect = false))
      .map(found => Map(id -> found.archived.nonEmpty)).getOrElse(throw NoSuchRoom)
    case None => transaction.memberRooms(caller.accountId)
  }
  /** The rooms in scope, in order, after the order of refusals of R38 that follows readability. */
  private def scope(read: Map[String, Boolean], caller: Caller, command: Search): Vector[String] = {
    validate(command)
    if (command.othersDirect && !(caller.administrator && othersDirectAllowed)) throw OthersDirectRefused
    val modes = if (command.direct.contains(true)) capabilities.directModes else capabilities.modes
    if (!modes.contains(command.mode)) throw unavailable(UnavailableReason.NotConfigured)
    val rooms = read.collect { case (room, archived) if command.includeArchived || !archived => room }.toVector.sorted
    check(rooms.size <= MaxRooms, s"more than $MaxRooms rooms in scope; name a room")
    rooms
  }
  private def principals(rooms: Vector[String], caller: Caller, command: Search): Principals =
    Principals.of(rooms.flatMap(room => Vector(Labels.room(room), Labels.party(room, caller.accountId)) ++ Option.when(command.othersDirect)(Labels.othersDirect(room))).toSet)
  private def filters(command: Search): Vector[AttributeFilter] =
    command.direct.map(direct => AttributeFilter.Equal(MessageProjection.DirectAttribute, MessageProjection.flag(direct))).toVector ++
      command.sender.map(sender => AttributeFilter.Equal(MessageProjection.SenderAttribute, AttributeValue(sender))).toVector

  private def empty(mode: RetrievalMode): SearchPage = SearchPage(Vector.empty, mode, countScope(mode), 0L, rankingLimit(mode), 0L)

  /** One read of the page, or None when the scope changed while it was read or a hit is gone, no longer readable or no
    * longer deliverable. */
  private def attempt(admitted: Caller, command: Search, vector: Option[List[Double]]): IO[Option[SearchPage]] = time.now.flatMap { now =>
    store.read { transaction =>
      // In the transaction that reads the page, after every wait: the credential, and the role this read is decided by.
      val caller = admitted.current(transaction.standing)
      val before = readable(transaction, caller, command)
      val rooms = scope(before, caller, command)
      if (rooms.isEmpty) Some(empty(command.mode))
      else {
        // The rooms' archive state is applied by the scope; the index holds no source as archived. The id prefixes
        // of the rooms are a hint of where the scope lies, for a store that reads less with it: every source the
        // principals may see is a message of one of these rooms, and its id begins with its room's prefix. They
        // decide nothing: each hit is judged below as it was before the query gave them.
        val query = RetrievalQuery(principals(rooms, caller, command), command.query, command.mode, filters(command), includeArchived = true,
          command.offset, command.limit, EpochSeconds.fromInstant(now), Some(IdPrefixes.of(rooms.map(SearchSource.prefix).toSet)))
        val page = transaction.searchIndex(query, vector)
        val reader = Reader(caller.accountId, caller.administrator, othersDirect = command.othersDirect)
        val found = page.hits.map(hit => hit -> (SearchSource.parse(hit.id) match { case (room, seq) => transaction.visibleMessage(room, seq, reader) }))
        // The shared library's own check of each hit at delivery, on a fresh snapshot, as Haystack's search makes it: a
        // hit whose owner opted out (or that is otherwise no longer visible to the query) since the page was read makes
        // the page, its counts included, read again.
        val deliverable = page.hits.forall(hit => transaction.deliverable(query, hit))
        val after = readable(transaction, caller, command)
        Option.when(after == before && deliverable && found.forall(_._2.nonEmpty)) {
          SearchPage(found.map { case (hit, message) =>
            val shown = message.get
            if (shown.kind != MessageKind.Chat || !rooms.contains(shown.room)) throw new IllegalStateException("search invariant: a hit outside the query's scope")
            Found(shown, hit.chunk.provenance.start.getOrElse(throw MissingOffsets), hit.chunk.provenance.end.getOrElse(throw MissingOffsets), hit.score)
          }.toVector, command.mode, page.countScope, page.total, page.rankingLimit, page.pending)
        }
      }
    }
  }

  def search(caller: Caller, command: Search): IO[SearchPage] = IO.defer {
    check(command.room.forall(_.matches(Syntax.RoomId)), "invalid room id")
    // A first read decides what the request may ask, and answers an empty scope without asking the endpoint.
    store.read { transaction =>
      val checked = caller.current(transaction.standing)
      scope(readable(transaction, checked, command), checked, command)
    }.flatMap { rooms =>
      if (rooms.isEmpty) IO.pure(empty(command.mode))
      else QueryVector(queries, command.mode, command.query).adaptError { case RetrievalError(_, _, Some(reason)) => unavailable(reason) }.flatMap { vector =>
        def read(left: Int): IO[SearchPage] = attempt(caller, command, vector).flatMap {
          case Some(page) => IO.pure(page)
          case None if left > 1 => read(left - 1)
          case None => IO.raiseError(Changing)
        }
        read(Attempts)
      }
    }
  }

  /** Projects every retained message again, room by room under each room's exclusion, in units of work of at most
    * [[ProjectionBatch]] messages: at start, so that a changed policy, a changed profile or a changed answer reaches
    * every message. First it refuses, as a configuration fault naming the
    * limit and the size found, a retained message the library could not accept under the configured chunk size (F10).
    * A batch gives the store its projections in one call ([[blabber.storage.ChatTransaction.indexSources]]), or in
    * one call for each part of a batch that is beyond a bound the indexer was built with: of the bytes of its bodies
    * (a server's: [[MessageIndexer.PartBodyBytes]]) or of the chunks of its projections (a server's:
    * [[MessageIndexer.PartChunks]]), as [[MessageIndexer.reproject]] says.
    * No client makes a unit of it again, and each is the same when it is made twice (a batch stores the projections
    * its messages have under the policy of this start): one that the store refused for another writer is made again
    * at once ([[StoreFailures.repeated]]). A store that goes on refusing, and any other failure of the store, ends
    * the start with that failure. Answers how many sources it gave the index, one for each retained Chat message:
    * under a profile that none of them was projected for before, each of them is queued to be embedded. */
  def reproject: IO[Long] = StoreFailures.repeated(background.read { transaction =>
    transaction.chatMessagesOf(ProjectionLimit.smallestRefusable(policy.maxChunkBytes)).iterator.map(m => MessageProjection.chunkCount(m.body, policy.maxChunkBytes))
      .find(_ > MessageProjection.MaxSourceChunks).foreach { chunks =>
        throw ConfigFault(s"retrieval.maxChunkBytes: a retained message needs $chunks chunks, at most ${MessageProjection.MaxSourceChunks}")
      }
  }) *> StoreFailures.repeated(background.read(_.roomIds)).flatMap(_.foldLeftM(0L) { (before, id) =>
    def batch(after: Int, projected: Long): IO[Long] = StoreFailures.repeated(background.transaction { transaction =>
      transaction.lockRoom(id).flatMap { room =>
        val messages = transaction.chatMessages(room.id, None, after, ProjectionBatch)
        val sources = indexer.reproject(transaction, room, messages)
        messages.lastOption.map(last => (last.seq, sources))
      }
    }).flatMap(_.fold(IO.pure(projected))((last, sources) => batch(last, projected + sources)))
    batch(0, before)
  })
}

object SearchService {
  /** Design 7.6: a page of at most 50 hits, a query of at most 2048 UTF-16 units (the index's own bound), at most 512
    * rooms in the scope of one search (the bound of [[Principals]]: three labels per room). */
  val MaxLimit = 50
  val MaxQueryUnits = 2048
  val MaxRooms = 512
  /** How many times a page is read before a scope that keeps changing is answered `unavailable` (R44). */
  val Attempts = 3
  /** How many messages one unit of work of the projection at start projects again. A constant of the service: a store
    * that bounds how long a unit lasts has to hold a batch of this size within its bound. */
  val ProjectionBatch = 256
  val RetryAfterSeconds = 1L

  def countScope(mode: RetrievalMode): CountScope = if (mode == RetrievalMode.Lexical) CountScope.ExactMatches else CountScope.CandidateWindow
  /** The two fixed texts of the contract. */
  def unavailable(reason: UnavailableReason): Fault = Fault(FaultCode.Unavailable, reason.text, None, None)
  /** R44: what the search may see changed on each of its bounded re-reads of the scope. */
  val Changing: Fault = Fault(FaultCode.Unavailable, "what this search may see is changing; retry", Some(RetryAfterSeconds), None)

  private val NoSuchRoom = Fault.notFound("no such room")
  private val OthersDirectRefused = Fault.forbidden("direct messages between other accounts are not available to this caller")
  private val MissingOffsets = new IllegalStateException("search invariant: a chunk without its offsets")
  private def check(condition: Boolean, message: => String): Unit = if (!condition) throw Fault.invalid(message)
  /** R37: blank as the contract suite judges it, JavaScript's `trim` (white space: every space separator, tab, vertical
    * tab, form feed and U+FEFF; line terminators: line feed, carriage return, U+2028 and U+2029). */
  def blank(text: String): Boolean = text.forall(c => Character.getType(c) == Character.SPACE_SEPARATOR || JavaScriptSpace.indexOf(c) >= 0)
  private val JavaScriptSpace = "\t\u000B\f\uFEFF\n\r\u2028\u2029"

  /** F10: the smallest body that could need more chunks than the library accepts, by [[MessageProjection.maxChunks]]. */
  private object ProjectionLimit {
    def smallestRefusable(maxChunkBytes: Int): Int = {
      // maxChunks(b) = 2 * (b / (maxChunkBytes + 1)) + 1 exceeds the bound from this many bytes on.
      val groups = (MessageProjection.MaxSourceChunks - 1) / 2 + 1
      math.min(Int.MaxValue.toLong, groups.toLong * (maxChunkBytes + 1)).toInt
    }
  }
}
