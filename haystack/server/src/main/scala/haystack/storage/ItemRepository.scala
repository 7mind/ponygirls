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
  * `replay-conflict` and changes nothing. Of the commits that name the same identity or the same item, each is decided
  * against what the ones before it left, or fails with the store's `conflict-with-writer` and writes nothing: of
  * several that expect the same revision at most one writes, the first to be decided while it is current. A result or
  * a `Fault` of these codes is durable when the effect ends; any other failure leaves the outcome unknown (the whole
  * commit, or nothing), never permission to retry under a new identity: the same request is sent again. Of the
  * store's own failures ([[HaystackStorage]]) three say more: after `conflict-with-writer`, `unit-too-long` and
  * `unit-too-large` nothing of the commit exists; `outcome-unknown` is the code of a store that knows it could not
  * learn the outcome.
  *
  * '''Reads.''' Every operation but `commit` only reads: where the store can, it does not wait for a commit, nor a
  * commit for it, and after a failure it may be made again. Each read answers from one state between two commits,
  * except that `complete` may read its values and its ids at two. `history` is newest first. `search` is the exact Boolean browse of `haystack.query` over all current items: the
  * whole matching relation is ordered before a page is cut, by the sort field and then by key, texts compared by
  * their UTF-8 bytes; a cursor continues after the last summary of a page under the same query and sort. Where the
  * repository is bound to the accounts' indexing preferences, a free-text atom (words or a phrase) is false for an
  * item while its creator or the author of its current revision does not allow indexing; no other predicate and no
  * other operation depends on a preference. */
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
  /** One page of the unified search (`docs/drafts/20261204-2350-haystack-find-spec.md`), read in one unit of work that
    * only reads: the nearest sets of the input's search texts from the index of this store, the selection, the order,
    * `total`, `pending` and the evidence are all of one state between two commits (the in-memory repository: of one
    * state of the items and of the index's rows; an account's indexing preference is read at each use, and the
    * free-text atoms ask each account once a call). `input` is the service's plan of a
    * valid request; one that breaks its invariants is refused, never answered. A search text matches by its words,
    * which follow the accounts' indexing preferences as `search`'s free-text atoms do, by membership in its nearest
    * set, which follows the index's own rule for a publication, or by either, as `input.mode` says; no other
    * predicate depends on a preference. Rows are in relevance order (score, then newest, then key by UTF-8 bytes) or
    * in the column order of `search`; `more` says whether rows follow the page at that state. An input with vectors on
    * a repository that projects into no index, or whose index has no profile, fails
    * `RetrievalError.unavailable(NotConfigured)`. Every other failure is the store's own, as for `search`. */
  def find(input: haystack.query.FindInput): IO[haystack.query.FindPage]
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
