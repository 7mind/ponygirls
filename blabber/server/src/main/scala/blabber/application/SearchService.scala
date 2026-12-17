package blabber.application

import blabber.domain.*
import blabber.retrieval.{Labels, MessageProjection}
import blabber.storage.{ChatReads, SearchSource}
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import ponygirls.retrieval.*
import ponygirls.storage.StorageFailure

final case class Search(query: String, mode: RetrievalMode, room: Option[String], direct: Option[Boolean], sender: Option[String], includeArchived: Boolean,
  othersDirect: Boolean, offset: Int, limit: Int)
/** A message found, as it is now, with the UTF-16 offsets of the chunk that ranked best. */
final case class Found(message: Message, chunkStart: Int, chunkEnd: Int, score: Double)
final case class SearchPage(hits: Vector[Found], mode: RetrievalMode, countScope: CountScope, total: Long, rankingLimit: Option[Int], pending: Long)
/** `modes`: for room messages; `directModes`: for direct messages, which are indexed in the same index (Q207). */
final case class Capabilities(modes: Vector[RetrievalMode], directModes: Vector[RetrievalMode])
final case class SearchSettings(othersDirectAllowed: Boolean, candidatesPerLeg: Int)

type SearchFailure = Fault | StorageFailure | RetrievalError

/** One synchronous callback in one request read. A refusal fails the unit, just as a failed credential check does. */
trait SearchUnits[F[+_, +_]] {
  def read[A](work: ChatReads => Either[Fault, A]): F[SearchFailure, A]
}

/** The query client, with its own admission, outside any unit of work. */
trait SearchVectors[F[+_, +_]] {
  def configured: Boolean
  def vector(mode: RetrievalMode, query: String): F[UnavailableReason, Option[List[Double]]]
}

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
  * that caller reads it ([[Caller.current]]). A page is one unit of work that only reads ([[blabber.storage.ChatStore.read]]), and a
  * store may answer its calls from different states: the scope is read before the query and once more after it, with
  * every hit's message under the reader's own predicates, and when the two reads differ or a hit is gone or no longer
  * readable, the page is discarded whole and read again, at most [[SearchService.Attempts]] times, then R44. The query names the id
  * prefixes of its rooms' sources ([[blabber.storage.SearchSource.prefix]]) as a hint for the store's index and never
  * as a filter: whether a hit is shown is decided by the reader's predicates alone, for a hit under the prefixes and
  * for one that is not. A failure of the store itself reaches the route as the store gave it, without a retry. */
trait SearchService[F[+_, +_]] {
  def capabilities: Capabilities
  def rankingLimit(mode: RetrievalMode): Option[Int]
  def search(caller: Caller, command: Search): F[SearchFailure, SearchPage]
}

object SearchService {
  /** Design 7.6: a page of at most 50 hits, a query of at most 2048 UTF-16 units (the index's own bound), at most 512
    * rooms in the scope of one search (the bound of [[Principals]]: three labels per room). */
  val MaxLimit = 50
  val MaxQueryUnits = 2048
  val MaxRooms = 512
  /** How many times a page is read before a scope that keeps changing is answered `unavailable` (R44). */
  val Attempts = 3
  val RetryAfterSeconds = 1L

  def countScope(mode: RetrievalMode): CountScope = if (mode == RetrievalMode.Lexical) CountScope.ExactMatches else CountScope.CandidateWindow
  /** The two fixed texts of the contract. */
  def unavailable(reason: UnavailableReason): Fault = Fault(FaultCode.Unavailable, reason.text, None, None)
  /** R44: what the search may see changed on each of its bounded re-reads of the scope. */
  val Changing: Fault = Fault(FaultCode.Unavailable, "what this search may see is changing; retry", Some(RetryAfterSeconds), None)

  private val NoSuchRoom = Fault.notFound("no such room")
  private val OthersDirectRefused = Fault.forbidden("direct messages between other accounts are not available to this caller")
  private val MissingOffsets = new IllegalStateException("search invariant: a chunk without its offsets")
  private def check(condition: Boolean, message: => String): Either[Fault, Unit] = Either.cond(condition, (), Fault.invalid(message))
  /** R37: blank as the contract suite judges it, JavaScript's `trim` (white space: every space separator, tab, vertical
    * tab, form feed and U+FEFF; line terminators: line feed, carriage return, U+2028 and U+2029). */
  def blank(text: String): Boolean = text.forall(c => Character.getType(c) == Character.SPACE_SEPARATOR || JavaScriptSpace.indexOf(c) >= 0)
  private val JavaScriptSpace = "\t\u000B\f\uFEFF\n\r\u2028\u2029"

  private final case class Scope(caller: Caller, before: Map[String, Boolean], rooms: Vector[String])

  final class Impl[F[+_, +_]: Error2](store: SearchUnits[F], vectors: SearchVectors[F], now: F[Nothing, Instant], settings: SearchSettings)
    extends SearchService[F] {
    val capabilities: Capabilities = {
      val modes = if (vectors.configured) Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid) else Vector(RetrievalMode.Lexical)
      Capabilities(modes, modes)
    }
    /** R42, R43: the ranking window of the mode; none for Lexical, which counts every match. */
    def rankingLimit(mode: RetrievalMode): Option[Int] = mode match {
      case RetrievalMode.Lexical => None
      case RetrievalMode.Semantic => Some(settings.candidatesPerLeg)
      case RetrievalMode.Hybrid => Some(settings.candidatesPerLeg * 2)
    }

    /** R38, after the room's readability: the remaining members of the request. */
    private def validate(command: Search): Either[Fault, Unit] = for {
      _ <- check(!blank(command.query) && command.query.length <= MaxQueryUnits, s"query must have 1 to $MaxQueryUnits UTF-16 units and not be blank")
      _ <- check(command.query.indexOf(0) < 0, "query must not contain NUL")
      _ <- check(command.limit >= 1 && command.limit <= MaxLimit, s"limit must be 1 to $MaxLimit")
      _ <- check(command.offset >= 0, "offset must not be negative")
      _ <- check(rankingLimit(command.mode).forall(command.offset < _), "offset beyond the ranking limit of the mode")
      _ <- check(command.sender.forall(_.matches(Syntax.UserId)), "invalid sender")
    } yield ()
    /** The rooms a request may cover, each with whether it is archived, before `includeArchived` is applied. */
    private def readable(transaction: ChatReads, caller: Caller, command: Search): Either[Fault, Map[String, Boolean]] = command.room match {
      case Some(id) => transaction.readable(id, Reader(caller.accountId, caller.administrator, othersDirect = false))
        .map(found => Map(id -> found.archived.nonEmpty)).toRight(NoSuchRoom)
      case None => Right(transaction.memberRooms(caller.accountId))
    }
    /** Inside every unit, after every wait: the credential and role now, then the order of refusals of R38. */
    private def scope(transaction: ChatReads, admitted: Caller, command: Search): Either[Fault, Scope] = {
      val caller = admitted.current(transaction.standing)
      for {
        read <- readable(transaction, caller, command)
        _ <- validate(command)
        _ <- Either.cond(!command.othersDirect || (caller.administrator && settings.othersDirectAllowed), (), OthersDirectRefused)
        modes = if (command.direct.contains(true)) capabilities.directModes else capabilities.modes
        _ <- Either.cond(modes.contains(command.mode), (), unavailable(UnavailableReason.NotConfigured))
        rooms = read.collect { case (room, archived) if command.includeArchived || !archived => room }.toVector.sorted
        _ <- check(rooms.size <= MaxRooms, s"more than $MaxRooms rooms in scope; name a room")
      } yield Scope(caller, read, rooms)
    }
    private def principals(rooms: Vector[String], caller: Caller, command: Search): Principals =
      Principals.of(rooms.flatMap(room => Vector(Labels.room(room), Labels.party(room, caller.accountId)) ++ Option.when(command.othersDirect)(Labels.othersDirect(room))).toSet)
    private def filters(command: Search): Vector[AttributeFilter] =
      command.direct.map(direct => AttributeFilter.Equal(MessageProjection.DirectAttribute, MessageProjection.flag(direct))).toVector ++
        command.sender.map(sender => AttributeFilter.Equal(MessageProjection.SenderAttribute, AttributeValue(sender))).toVector

    private def empty(mode: RetrievalMode): SearchPage = SearchPage(Vector.empty, mode, countScope(mode), 0L, rankingLimit(mode), 0L)

    /** One read of the page, or None when the scope changed while it was read or a hit is gone, no longer readable or no
      * longer deliverable. */
    private def attempt(admitted: Caller, command: Search, vector: Option[List[Double]]): F[SearchFailure, Option[SearchPage]] = now.flatMap { at =>
      store.read { transaction =>
        scope(transaction, admitted, command).flatMap { case Scope(caller, before, rooms) =>
          if (rooms.isEmpty) Right(Some(empty(command.mode)))
          else {
            // The rooms' archive state is applied by the scope; the index holds no source as archived. The id prefixes
            // of the rooms are a hint of where the scope lies, for a store that reads less with it: every source the
            // principals may see is a message of one of these rooms, and its id begins with its room's prefix. They
            // decide nothing: each hit is judged below as it was before the query gave them.
            val query = RetrievalQuery(principals(rooms, caller, command), command.query, command.mode, filters(command), includeArchived = true,
              command.offset, command.limit, EpochSeconds.fromInstant(at), Some(IdPrefixes.of(rooms.map(SearchSource.prefix).toSet)))
            val page = transaction.searchIndex(query, vector)
            val reader = Reader(caller.accountId, caller.administrator, othersDirect = command.othersDirect)
            val found = page.hits.map(hit => hit -> (SearchSource.parse(hit.id) match { case (room, seq) => transaction.visibleMessage(room, seq, reader) }))
            // The shared library's own check of each hit at delivery, on a fresh snapshot, as Haystack's search makes it: a
            // hit whose owner opted out (or that is otherwise no longer visible to the query) since the page was read makes
            // the page, its counts included, read again.
            val deliverable = page.hits.forall(hit => transaction.deliverable(query, hit))
            readable(transaction, caller, command).map { after =>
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
      }
    }

    def search(caller: Caller, command: Search): F[SearchFailure, SearchPage] = for {
      _ <- F.fromEither(check(command.room.forall(_.matches(Syntax.RoomId)), "invalid room id"))
      // A first read decides what the request may ask, and answers an empty scope without asking the endpoint.
      inScope <- store.read(transaction => scope(transaction, caller, command).map(_.rooms.nonEmpty))
      result <- if (!inScope) F.pure(empty(command.mode))
        else vectors.vector(command.mode, command.query).leftMap(unavailable).flatMap { vector =>
          def read(left: Int): F[SearchFailure, SearchPage] = attempt(caller, command, vector).flatMap {
            case Some(page) => F.pure(page)
            case None if left > 1 => read(left - 1)
            case None => F.fail(Changing)
          }
          read(Attempts)
        }
    } yield result
  }
}
