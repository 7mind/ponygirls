package haystack.storage

import cats.effect.IO
import haystack.domain.*
import java.time.Instant

final case class CommitSuccess(revision: Long, metadata: ItemMetadata, replayed: Boolean)
/** The items of one Haystack store, whatever keeps it. An item is one key (project and item, each an exact text: the
  * pair, never a joined string) with its revisions 1, 2, 3 and so on without a gap; the last one is current. Nothing is
  * ever removed.
  *
  * '''Commit.''' `commit` is one atomic unit of work. A write is identified by the user and the token of its principal and
  * by its request id (the user type is attribution only). The first commit under an identity is decided against the
  * current revision and its outcome is recorded: the new revision, or a refusal that is final (`conflict` with the
  * revision found, `not-found`, `invalid-document`). The new revision with the token that wrote it, the recorded outcome,
  * everything `search`, `complete` and `observedValues` read of the item and, where the repository projects into a
  * retrieval index, the item's projection with the job that embeds it take effect together or not at all: no reader
  * and no query sees one of them without the others. Every later commit under the same identity with the same operation
  * returns the recorded outcome, a success with `replayed` set, whatever was written since; with another operation it is
  * `replay-conflict` and changes nothing. Commits that name the same identity or the same item are decided one after
  * another: of several that expect the same revision exactly one writes. A result or a `Fault` of these codes is
  * durable when the effect ends; any other failure leaves the outcome unknown (the whole commit, or nothing), never
  * permission to retry under a new identity.
  *
  * '''Reads.''' Each read answers from one state between two commits. `history` is newest first. `search` is the exact
  * Boolean browse of `haystack.query` over all current items: the whole matching relation is ordered before a page is
  * cut, by the sort field and then by key, texts compared by their UTF-8 bytes; a cursor continues after the last
  * summary of a page under the same query and sort. Where the repository is bound to the accounts' indexing preferences,
  * a free-text atom (words or a phrase) is false for an item while its creator or the author of its current revision
  * does not allow indexing; no other predicate and no other operation depends on a preference. */
trait ItemRepository {
  def current(key: ItemKey): IO[Option[StoredItem]]
  def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]]
  def history(key: ItemKey): IO[Vector[RevisionMeta]]
  def allCurrent(): IO[Vector[StoredItem]]
  def search(input:haystack.query.SearchInput):IO[haystack.query.SearchResult]=allCurrent().map(haystack.query.Search.search(_,input))
  def complete(fragment:String):IO[Vector[String]]=allCurrent().map(haystack.query.Search.complete(_,fragment))
  def observedValues(field:String):IO[Vector[String]]=allCurrent().map { items=>
    val values=field match{
      case "type"=>items.map(_.document.docType)
      case "status"=>items.map(_.document.status)
      case "importance"=>items.map(_.document.importance)
      case "tags"=>items.flatMap(_.document.tags)
      case _=>throw Fault("not-found","unknown value set")
    }
    values.distinct.sortWith(haystack.query.Search.compareSearchText(_,_)<0).take(100)
  }
  /** Includes terminal validation/CAS outcomes. An IO failure is uncertain,
    * never permission to retry under a new identity. */
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess]
}

private[storage] object Mutation {
  def decide(operation: AcceptedOperation, principal: Principal, now: Instant, current: Option[StoredItem]): Either[Fault, StoredItem] =
    operation.document.flatMap { document =>
      if (operation.expectedRevision == 0 && current.nonEmpty) Left(Fault("conflict", "revision conflict", current.map(_.revision)))
      else if (operation.expectedRevision > 0 && current.isEmpty) Left(Fault("not-found", "item not found"))
      else if (current.exists(_.revision != operation.expectedRevision)) Left(Fault("conflict", "revision conflict", current.map(_.revision)))
      else if (current.exists(_.revision >= Int.MaxValue)) Left(Fault("conflict", "revision limit reached", current.map(_.revision)))
      else {
        val timestamp=now.truncatedTo(java.time.temporal.ChronoUnit.MICROS)
        val metadata = current.fold(ItemMetadata(timestamp, principal.userId, timestamp, principal.userId))(s => s.metadata.copy(modifiedAt = timestamp, modifiedBy = principal.userId))
        Right(StoredItem(operation.key, current.fold(1L)(_.revision + 1), document, operation.documentCanonical, metadata))
      }
    }
}

/** Handwritten atomic dummy. Tuple identities deliberately avoid concatenation
  * collisions in the historical TypeScript dummy. */
final class MemoryItemRepository extends ItemRepository {
  private var items = Map.empty[ItemKey, Vector[(StoredItem, String)]]
  private var replays = Map.empty[(String, String, String), (OperationDigest, Either[Fault, CommitSuccess])]
  def current(key: ItemKey): IO[Option[StoredItem]] = IO(synchronized(items.get(key).flatMap(_.lastOption).map(_._1)))
  def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]] = IO(synchronized(items.get(key).flatMap(_.find(_._1.revision == revision)).map(_._1)))
  def history(key: ItemKey): IO[Vector[RevisionMeta]] = IO(synchronized(items.getOrElse(key, Vector.empty).reverse.map { case (s, token) => RevisionMeta(s.revision, s.metadata.modifiedAt, s.metadata.modifiedBy, token) }))
  def allCurrent(): IO[Vector[StoredItem]] = IO(synchronized(items.valuesIterator.map(_.last._1).toVector))
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] = IO(synchronized {
    val identity = (principal.userId, principal.tokenId, operation.requestId)
    replays.get(identity) match {
      case Some((digest, result)) =>
        if (digest != operation.digest) Left(Fault("replay-conflict", "request identity reused"))
        else result.map(_.copy(replayed = true))
      case None =>
        val result = Mutation.decide(operation, principal, now, items.get(operation.key).flatMap(_.lastOption).map(_._1)).map { stored =>
          items += operation.key -> (items.getOrElse(operation.key, Vector.empty) :+ (stored -> principal.tokenId))
          CommitSuccess(stored.revision, stored.metadata, false)
        }
        replays += identity -> (operation.digest -> result)
        result
    }
  }).flatMap(IO.fromEither)
}
