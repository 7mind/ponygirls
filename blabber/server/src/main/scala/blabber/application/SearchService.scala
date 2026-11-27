package blabber.application

import blabber.domain.*
import blabber.retrieval.{IndexingPreferences, Labels, MessageIndexer, MessageProjection}
import blabber.storage.{ChatStore, ChatTransaction, SearchSource}
import cats.effect.IO
import cats.syntax.all.*
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.QueryVector
import scala.concurrent.duration.*

final case class Search(query: String, mode: RetrievalMode, room: Option[String], direct: Option[Boolean], sender: Option[String], includeArchived: Boolean,
  othersDirect: Boolean, offset: Int, limit: Int)
/** A message found, as it is now, with the UTF-16 offsets of the chunk that ranked best. */
final case class Found(message: Message, chunkStart: Int, chunkEnd: Int, score: Double)
final case class SearchPage(hits: Vector[Found], mode: RetrievalMode, countScope: CountScope, total: Long, rankingLimit: Option[Int], pending: Long)
/** `modes`: for room messages; `directModes`: for direct messages, which are indexed in the same index (Q207). */
final case class Capabilities(modes: Vector[RetrievalMode], directModes: Vector[RetrievalMode])

/** Search (design section 8, owner decisions Q206 to Q209). Visibility is a set of labels ([[Labels]]) that the index
  * matches against each source's audience inside its statement, before ranking, counting and paging:
  *
  *  - the rooms of a query: the named room when the caller may read it (an account with a participant record in it, or
  *    an administrator on a browser session), otherwise `not-found`; without a room, the rooms of which the caller's
  *    account is a member, for a token as for a browser session. Archived rooms only with `includeArchived`.
  *  - per room R: `r:R` and `d:R:<caller's account>`; `x:R` too when the caller asked for others' direct messages and
  *    may (an administrator on a browser session where `othersDirectAllowed`), otherwise the request is `forbidden`.
  *
  * The scope is read in the transaction of the query and once more after it, with every hit's message: when the two
  * reads differ or a hit's message is gone, the page is discarded whole and read again, at most [[Attempts]] times.
  * `embedding`: the client of the configured endpoint; without one only lexical search is served. `background`: the
  * store through the admission of work no request waits for (projection at start, a change of an answer). */
final class SearchService(store: ChatStore, background: ChatStore, indexer: MessageIndexer, preferences: IndexingPreferences, time: TimeSource,
  embedding: Option[EmbeddingClient], othersDirectAllowed: Boolean, report: String => IO[Unit]) {
  import SearchService.*

  val capabilities: Capabilities = {
    val modes = if (embedding.nonEmpty) Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid) else Vector(RetrievalMode.Lexical)
    Capabilities(modes, modes)
  }

  /** The rooms a request may cover, each with whether it is archived, before `includeArchived` is applied. */
  private def readable(transaction: ChatTransaction, caller: Caller, command: Search): Map[String, Boolean] = command.room match {
    case Some(id) => transaction.readable(id, Reader(caller.accountId, caller.administrator, othersDirect = false))
      .map(found => Map(id -> found.archived.nonEmpty)).getOrElse(throw NoSuchRoom)
    case None => transaction.memberRooms(caller.accountId)
  }
  /** The rooms in scope, in order; what the request may not ask is refused here, after readability. */
  private def scope(read: Map[String, Boolean], caller: Caller, command: Search): Vector[String] = {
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

  /** One read of the page, or None when the scope changed while it was read or a hit's message is gone. */
  private def attempt(caller: Caller, command: Search, vector: Option[List[Double]]): IO[Option[SearchPage]] = time.now.flatMap { now =>
    store.transaction { transaction =>
      val before = readable(transaction, caller, command)
      val rooms = scope(before, caller, command)
      if (rooms.isEmpty) Some(empty(command.mode))
      else {
        // The rooms' archive state is applied by the scope; the index holds no source as archived.
        val query = RetrievalQuery(principals(rooms, caller, command), command.query, command.mode, filters(command), includeArchived = true,
          command.offset, command.limit, EpochSeconds.fromInstant(now))
        val page = transaction.searchIndex(query, vector)
        val found = page.hits.map(hit => hit -> (SearchSource.parse(hit.id) match { case (room, seq) => transaction.message(room, seq) }))
        val after = readable(transaction, caller, command)
        Option.when(after == before && found.forall(_._2.nonEmpty)) {
          val reader = Reader(caller.accountId, anyRoom = false, othersDirect = command.othersDirect)
          SearchPage(found.map { case (hit, message) =>
            val shown = message.get
            // The labels decide; a hit beyond what history shows the caller is a defect of the projection, never an answer.
            if (shown.kind != MessageKind.Chat || !rooms.contains(shown.room) || !shown.visibleTo(reader)) throw new IllegalStateException("search invariant: a hit the caller may not see")
            Found(shown, hit.chunk.provenance.start.getOrElse(throw MissingOffsets), hit.chunk.provenance.end.getOrElse(throw MissingOffsets), hit.score)
          }.toVector, command.mode, page.countScope, page.total, page.rankingLimit, page.pending)
        }
      }
    }
  }

  def search(caller: Caller, command: Search): IO[SearchPage] = IO.defer {
    check(command.query.trim.nonEmpty && command.query.length <= MaxQueryUnits, s"query must have 1 to $MaxQueryUnits UTF-16 units and not be blank")
    check(command.offset >= 0, "offset must not be negative")
    check(command.limit >= 1 && command.limit <= MaxLimit, s"limit must be 1 to $MaxLimit")
    check(rankingLimit(command.mode).forall(command.offset < _), "offset beyond the ranking limit of the mode")
    check(command.room.forall(_.matches(Syntax.RoomId)), "invalid room id")
    check(command.sender.forall(_.matches(Syntax.UserId)), "invalid sender")
    // A first read decides what the request may ask, and answers an empty scope without asking the endpoint.
    store.transaction(transaction => scope(readable(transaction, caller, command), caller, command)).flatMap { rooms =>
      if (rooms.isEmpty) IO.pure(empty(command.mode))
      else QueryVector(embedding, command.mode, command.query).adaptError { case RetrievalError(_, _, Some(reason)) => unavailable(reason) }.flatMap { vector =>
        def read(left: Int): IO[SearchPage] = attempt(caller, command, vector).flatMap {
          case Some(page) => IO.pure(page)
          case None if left > 1 => read(left - 1)
          case None => IO.raiseError(ScopeChanged)
        }
        read(Attempts)
      }
    }
  }

  /** Projects every retained message again, room by room under each room's lock: at start, so that a changed policy, a
    * changed profile or a changed answer reaches every message. */
  def reproject: IO[Unit] = background.transaction(_.roomIds).flatMap(_.traverse_(room => projectRoom(room, None)))
  /** Applies the account's current answer to every retained message it sent. */
  def reindex(account: String): IO[Unit] = background.transaction(_.roomIds).flatMap(_.traverse_(room => projectRoom(room, Some(account))))
  private def projectRoom(id: String, sender: Option[String]): IO[Unit] = {
    def batch(after: Int): IO[Unit] = background.transaction { transaction =>
      transaction.lockRoom(id).flatMap { room =>
        val messages = transaction.chatMessages(room.id, sender, after, ProjectionBatch)
        messages.foreach(indexer.project(transaction, room, _))
        messages.lastOption.map(_.seq)
      }
    }.flatMap(_.traverse_(batch))
    batch(0)
  }
  /** Follows the changes of the answers. A failed application is reported (the account id and the error's class) and
    * retried after [[ReindexRetry]] until it succeeds: until then the account's messages keep their earlier state. */
  def follow: IO[Unit] = preferences.changes.evalMap { account =>
    def apply: IO[Unit] = reindex(account).handleErrorWith { error =>
      report(s"search reindex failed account=$account error=${error.getClass.getSimpleName}") *> time.sleep(ReindexRetry) *> apply
    }
    apply
  }.compile.drain
}

object SearchService {
  /** Design 7.6: a page of at most 50 hits, a query of at most 2048 UTF-16 units (the index's own bound), at most 512
    * rooms in the scope of one search (the bound of [[Principals]]: three labels per room). */
  val MaxLimit = 50
  val MaxQueryUnits = 2048
  val MaxRooms = 512
  /** How many times a page is read before a scope that keeps changing is answered `unavailable`. */
  val Attempts = 3
  val ProjectionBatch = 256
  val ReindexRetry: FiniteDuration = 5.seconds

  def countScope(mode: RetrievalMode): CountScope = if (mode == RetrievalMode.Lexical) CountScope.ExactMatches else CountScope.CandidateWindow
  def rankingLimit(mode: RetrievalMode): Option[Int] = Option.when(mode != RetrievalMode.Lexical)(CandidatePolicy.rankingLimit(mode))
  /** The two fixed texts of the contract. */
  def unavailable(reason: UnavailableReason): Fault = Fault(FaultCode.Unavailable, reason.text, None, None)

  private val NoSuchRoom = Fault.notFound("no such room")
  private val OthersDirectRefused = Fault.forbidden("direct messages between other accounts are not available to this caller")
  private val ScopeChanged = Fault(FaultCode.Unavailable, "the scope of the search changed while it was read; retry", Some(1L), None)
  private val MissingOffsets = new IllegalStateException("search invariant: a chunk without its offsets")
  private def check(condition: Boolean, message: => String): Unit = if (!condition) throw Fault.invalid(message)
}
