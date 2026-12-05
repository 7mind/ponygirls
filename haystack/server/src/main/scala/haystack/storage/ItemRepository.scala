package haystack.storage

import cats.effect.IO
import haystack.domain.*
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.retrieval.{IndexingAllowance, MemoryRetrieval, RetrievalUnit}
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
  /** The bounds a service gives `find` on this repository: how a nearest set is read from its index, which says how
    * many hits one read may carry ([[haystack.query.FindBounds]]). */
  def findBounds: haystack.query.FindBounds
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
  * collisions in the historical TypeScript dummy.
  *
  * `rows`: what the repository stores. Repositories over the same rows see the same items and recorded writes, as two
  * PostgreSQL repositories of one database do. `projection`: the corpus policy and the in-memory index that commits
  * project into; a commit then runs inside one unit of work of that index and keeps nothing when the index refuses the
  * projection. `indexing`: the accounts' indexing preferences that `search` and `find` read for free-text atoms.
  *
  * What it keeps of a revision is what every store keeps, the canonical text, and each read returns the item as that
  * text reads (`DocumentCodec.decodeStored`), never the document of the request that wrote it: the members of a
  * request's objects are in the order they were sent, those of the text in the order of their keys.
  *
  * Where it differs from PostgreSQL: commits run one at a time and take no time, so nothing waits for a lock, no
  * commit fails by the store itself and no failure leaves an outcome unknown; nothing survives the process; a stored
  * text is one this codec accepted, so the PostgreSQL adapter's refusals of rows stored under an earlier codec do not
  * occur; `complete` and `observedValues` are computed from all current items, where PostgreSQL bounds what it
  * reads. */
final class MemoryItemRepository(rows: MemoryItemRepository.Rows, projection: Option[(ProjectionPolicy, MemoryRetrieval)], indexing: Option[IndexingAllowance]) extends ItemRepository {
  import MemoryItemRepository.*
  def this() = this(new MemoryItemRepository.Rows, None, None)
  private def revisions(key: ItemKey): Vector[(StoredItem, String)] = rows.state.items.getOrElse(key, Vector.empty)
  private def latest(state: State): Vector[StoredItem] = state.items.valuesIterator.map(_.last._1).toVector
  def current(key: ItemKey): IO[Option[StoredItem]] = IO(revisions(key).lastOption.map(_._1))
  def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]] = IO(revisions(key).find(_._1.revision == revision).map(_._1))
  def history(key: ItemKey): IO[Vector[RevisionMeta]] = IO(revisions(key).reverse.map { case (s, token) => RevisionMeta(s.revision, s.metadata.modifiedAt, s.metadata.modifiedBy, token) })
  def allCurrent(): IO[Vector[StoredItem]] = IO(latest(rows.state))
  override def search(input: haystack.query.SearchInput): IO[haystack.query.SearchResult] = indexing.fold(super.search(input)) { accounts =>
    IO.blocking {
      // Each account is asked once for a search, as one statement reads one state of the preferences.
      val asked = scala.collection.mutable.Map.empty[String, Boolean]
      def allows(owner: String): Boolean = asked.getOrElseUpdate(owner, accounts.allows(owner))
      haystack.query.Search.search(latest(rows.state), input, item => allows(item.metadata.createdBy) && allows(item.metadata.modifiedBy))
    }
  }
  /** The in-memory index bounds no answer; a repository that projects into no index reads no nearest set. */
  val findBounds: haystack.query.FindBounds = projection.fold(haystack.query.FindBounds.Paged)((policy, _) => haystack.query.FindBounds.weighed(policy))
  def find(input: haystack.query.FindInput): IO[haystack.query.FindPage] = IO.blocking {
    // Each account is asked once for a find, as `search` asks.
    val asked = scala.collection.mutable.Map.empty[String, Boolean]
    val indexable: StoredItem => Boolean = indexing.fold((_: StoredItem) => true) { accounts =>
      def allows(owner: String): Boolean = asked.getOrElseUpdate(owner, accounts.allows(owner))
      item => allows(item.metadata.createdBy) && allows(item.metadata.modifiedBy)
    }
    // No commit is in progress while the index is read: commits run inside a unit of work of the same index.
    projection match {
      case Some((_, index)) => index.read(view => haystack.query.FindKernel.answer(latest(rows.state), input, Some(view), indexable))
      case None => haystack.query.FindKernel.answer(latest(rows.state), input, None, indexable)
    }
  }
  /** One unit of work: alone on the rows and, where the repository projects, inside one unit of work of the index. */
  private def unit[A](work: Option[(ProjectionPolicy, RetrievalUnit)] => A): A = projection match {
    case Some((policy, index)) => index.unit(view => rows.synchronized(work(Some(policy -> view))))
    case None => rows.synchronized(work(None))
  }
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] = IO.blocking(unit { projected =>
    val held = rows.state
    val identity = (principal.userId, principal.tokenId, operation.requestId)
    held.replays.get(identity) match {
      case Some((digest, result, _)) =>
        if (digest != operation.digest) Left(Fault("replay-conflict", "request identity reused"))
        else result.map(_.copy(replayed = true))
      case None =>
        val decision = Mutation.decide(operation, principal, now, held.items.get(operation.key).flatMap(_.lastOption).map(_._1))
        // Before anything is kept: a projection the index refuses leaves neither the revision nor its recorded outcome.
        for (stored <- decision; (policy, index) <- projected) index.put(policy.project(stored))
        val result = decision.map(stored => CommitSuccess(stored.revision, stored.metadata, false))
        rows.state = held.copy(items = decision.fold(_ => held.items, stored => held.items.updated(operation.key, held.items.getOrElse(operation.key, Vector.empty) :+ (kept(stored) -> principal.tokenId))),
          replays = held.replays.updated(identity, (operation.digest, result, now)))
        result
    }
  }).flatMap(IO.fromEither)
  /** Start-up, where the repository projects: every current item in key order, each in a unit of work of its own, as
    * `HaystackRetrieval.reproject` states. Repeating it changes nothing. */
  def initializeProjection(): IO[Unit] = IO.blocking {
    rows.refuseUnfinished()
    val keys = rows.state.items.keys.toVector.sortWith { (a, b) =>
      val project = haystack.query.Search.compareSearchText(a.project, b.project)
      if (project != 0) project < 0 else haystack.query.Search.compareSearchText(a.item, b.item) < 0
    }
    if (projection.nonEmpty) keys.foreach { key => unit { projected =>
      val held = revisions(key)
      projected.foreach((policy, index) => HaystackRetrieval.reproject(index, policy, held.last._1, revision => held.find(_._1.revision == revision).map(_._1.metadata.modifiedBy)))
    } }
  }
}
object MemoryItemRepository {
  /** An import the rows are in the middle of, or were filled by. */
  private final case class Imported(source: ImportSource, progress: ImportProgress, open: Option[ImportRules.OpenItem], complete: Boolean)
  /** The revision as the rows keep it: its canonical text, and the document that text reads as. */
  private def kept(decided: StoredItem): StoredItem = decided.copy(document = DocumentCodec.decodeStored(decided.documentCanonical))
  private final case class State(items: Map[ItemKey, Vector[(StoredItem, String)]], replays: Map[(String, String, String), (OperationDigest, Either[Fault, CommitSuccess], Instant)],
  imported: Option[Imported])
  /** What repositories store: every revision of every item with the token that wrote it, and the recorded outcome of
    * every write with its instant. A commit replaces the whole state at once, so a read sees the state between two
    * commits.
    *
    * The rows are also what an export reads and an import fills ([[StoreExport]], [[StoreImport]]: the in-memory
    * storage composes them with its accounts). An export reads one state ([[Frozen]]), in the order of the items'
    * qualified ids and of the writes' identities, texts compared by code unit. An import keeps the rules of
    * [[ImportRules]] and refuses a second revision 1 of an item and a second write of an identity; each of its
    * calls replaces the whole state at once or refuses and changes nothing. */
  final class Rows {
    @volatile private[MemoryItemRepository] var state = State(Map.empty, Map.empty, None)
    /** How many writes are recorded, whatever their outcomes. */
    def recorded: Int = state.replays.size
    /** Whether the rows name the identity as the creator of an item, the author of a revision or the principal of a
      * recorded write, compared as the accounts compare a retained name: ASCII letters without case, `username` in
      * lower case. What Haystack adds to the identities the accounts retain. */
    def retained(username: String): Boolean = {
      val held = state
      def named(identity: String): Boolean = identity.map(c => if (c >= 'A' && c <= 'Z') (c + ('a' - 'A')).toChar else c) == username
      held.items.valuesIterator.exists(_.exists((item, _) => named(item.metadata.createdBy) || named(item.metadata.modifiedBy))) ||
        held.replays.keysIterator.exists(identity => named(identity._1))
    }

    /** One state of the rows, for an export. */
    def frozen: Frozen = new Frozen(state)
    /** Whether the rows hold no item and no recorded write and were never the target of an import. */
    def untouched: Boolean = { val held = state; held.items.isEmpty && held.replays.isEmpty && held.imported.isEmpty }
    /** The import the rows are in the middle of or were filled by; none for rows that commits alone wrote. */
    def imported: Option[(ImportSource, ImportProgress, Boolean)] = state.imported.map(held => (held.source, held.progress, held.complete))
    /** A server does not start on rows in the middle of an import. */
    def refuseUnfinished(): Unit = if (state.imported.exists(!_.complete)) throw Fault("config", StoreImport.UnfinishedText)

    private def refuse(refusal: TransferRefusal): Nothing = throw TransferRefused(refusal)
    /** One call of an import: on the import in progress, as the piece that follows the last one. */
    private def piece(sequence: Long, resume: String)(change: (State, Imported) => State): Unit = synchronized {
      val held = state
      val importing = held.imported.filter(!_.complete).getOrElse(refuse(TransferRefusal.NotImporting))
      if (sequence != importing.progress.sequence + 1) refuse(TransferRefusal.OutOfOrder)
      val changed = change(held, importing)
      state = changed.copy(imported = changed.imported.map(_.copy(progress = ImportProgress(sequence, resume))))
    }
    def beginImport(source: ImportSource, resume: String): Unit = synchronized {
      if (!untouched) refuse(TransferRefusal.TargetOccupied)
      state = state.copy(imported = Some(Imported(source, ImportProgress(0L, resume), None, complete = false)))
    }
    def restore(sequence: Long, records: Vector[RevisionSnapshot], resume: String): Unit = piece(sequence, resume) { (held, importing) =>
      records.foldLeft(held.copy(imported = Some(importing))) { (current, record) =>
        val open = current.imported.flatMap(_.open)
        val (next, stored) = ImportRules.next(open, record)
        if (open.isEmpty && current.items.contains(record.key)) refuse(TransferRefusal.Duplicate)
        current.copy(items = current.items.updated(record.key, current.items.getOrElse(record.key, Vector.empty) :+ (stored -> record.tokenId)),
          imported = current.imported.map(_.copy(open = next)))
      }
    }
    def restoreWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): Unit = piece(sequence, resume) { (held, _) =>
      records.foldLeft(held) { (current, record) =>
        ImportRules.write(record)
        val identity = (record.userId, record.tokenId, record.requestId)
        if (current.replays.contains(identity)) refuse(TransferRefusal.Duplicate)
        current.copy(replays = current.replays.updated(identity, (record.digest, record.outcome, record.at)))
      }
    }
    /** A piece of what the store keeps beside these rows (its accounts), numbered with the pieces of the rows: `take`
      * stores it or throws, and the progress is recorded when it is stored. */
    def restoreBeside(sequence: Long, resume: String)(take: => Unit): Unit = piece(sequence, resume) { (held, _) => take; held }
    def completeImport(sequence: Long): Unit = synchronized {
      val held = state
      val importing = held.imported.filter(!_.complete).getOrElse(refuse(TransferRefusal.NotImporting))
      if (sequence != importing.progress.sequence) refuse(TransferRefusal.OutOfOrder)
      if (importing.open.nonEmpty) refuse(TransferRefusal.BrokenChain)
      state = held.copy(imported = Some(importing.copy(complete = true)))
    }
  }

  /** The rows as they were at one moment: what an export reads, piece by piece, whatever commits meanwhile. A position
    * is the number of records before it. */
  final class Frozen private[MemoryItemRepository] (state: State) {
    private lazy val revisionsInOrder: Vector[RevisionSnapshot] = state.items.toVector.sortBy(_._1.qualified).flatMap { (key, revisions) =>
      // A stored history that is not 1 to its last revision cannot arise here: a commit appends the next number.
      revisions.map((item, token) => RevisionSnapshot(key, item.revision, item.documentCanonical, item.metadata, token, item.revision == revisions.last._1.revision))
    }
    private lazy val writesInOrder: Vector[RecordedWrite] = state.replays.toVector.sortBy(_._1).map { case ((user, token, request), (digest, outcome, at)) =>
      RecordedWrite(user, token, request, digest, outcome, at)
    }
    private def cut[A](all: Vector[A], after: Option[String], bounds: PieceBounds, weight: A => Long): ExportPiece[A] = {
      val from = after.fold(0)(position => position.toIntOption.filter(index => index >= 0 && index <= all.size).getOrElse(throw new IllegalArgumentException("invalid export position")))
      var weighed = 0L
      val records = all.drop(from).take(bounds.records).zipWithIndex.takeWhile { (record, index) => weighed += weight(record); index == 0 || weighed <= bounds.bytes }.map(_._1)
      val reached = from + records.size
      ExportPiece(records, Option.when(reached < all.size)(reached.toString))
    }
    def revisions(after: Option[String], bounds: PieceBounds): ExportPiece[RevisionSnapshot] =
      cut(revisionsInOrder, after, bounds, _.documentCanonical.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong)
    def writes(after: Option[String], bounds: PieceBounds): ExportPiece[RecordedWrite] = cut(writesInOrder, after, bounds, _ => 0L)
  }
}
