package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.*
import haystack.query.{FindBounds, FindInput, FindKernel, FindPage, Search, SearchInput, SearchResult}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.{CommitSuccess, ImportRules, ItemRepository, Mutation, RecordedWrite, RevisionSnapshot, StoreImport, TransferRefusal, TransferRefused}
import java.time.Instant
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine, Columns, ReadView, Row, WriteView}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** How the repository projects: under `policy`, into `index`, through the view of the unit that writes the item. */
final class ClickHouseProjection(val policy: ProjectionPolicy, val index: ClickHouseRetrieval)

/** The items on the ClickHouse engine (`shared/clickhouse-runtime`): rows of the kinds `haystack.*` in the service's
  * `control` table ([[HaystackKinds]]).
  *
  * '''Commit.''' One unit of the engine. It reads the recorded write of the identity and the current revision at the
  * head the unit opened at, decides (`Mutation.decide`, the decision of the other two repositories), and writes the
  * item, its revision, the revision's text, the recorded outcome, the identity it names and, where `projection` is
  * given, the item's projection through the index over the same view. The index reads the owners' indexing
  * preferences in that unit too: no adapter opens a unit of its own inside it. All of it is one block of the log, or
  * nothing. The unit commits only in the slot after the head it read, so the revision it decided against is the
  * current one when it lands: in one process commits run one after another, and a commit of another process that read
  * the same head fails `conflict-with-writer` and writes nothing, whatever it named.
  *
  * '''Reads.''' Each operation but `commit` is one unit that only reads: one state, the one at its opening read, and
  * no wait for a commit. `search`, `complete` and `observedValues` evaluate in this process over every current item
  * read at that state, with the definition the in-memory repository answers by (`haystack.query.Search`): the query
  * language compares numbers of any length exactly and walks pointers into a document, which the server's SQL does
  * not do. Their cost is that of reading every current item; `haystack/server/README.md` has what was measured.
  * `find` answers the same way (`haystack.query.FindKernel`) and reads, in its unit, the index's view of that state:
  * one statement of the index for each page of each nearest set, beside the read of every current item.
  * `indexing` binds the free-text atoms of `search` and of `find` to the accounts' indexing preferences, read in the
  * unit that searches.
  *
  * '''Failures.''' A refusal of the port is a `Fault`; a stored row this code cannot read is `unavailable`. The
  * store's own failures are the engine's, passed on as they are (`ponygirls.storage.StorageFailure` of the four
  * classes, `ClickHouseFailure`, `RuntimeFailure`): the routes answer `unit-too-large` `413 too-large` and each of
  * the others `503 unavailable`.
  *
  * `pageBytes`: the keys and bodies one statement of a read of all items asks for. An answer is at most twice that and
  * one more document (the server escapes a body), which must stay below the engine's answer bound. `projectionChunks`:
  * the chunks one unit of start-up stages at the most ([[ClickHouseItemRepository.ProjectionChunks]] in a server). */
final class ClickHouseItemRepository(engine: ClickHouseEngine, projection: Option[ClickHouseProjection], indexing: Option[IndexingPolicy], pageBytes: Long, projectionChunks: Long) extends ItemRepository {
  import ClickHouseItemRepository.*
  def this(engine: ClickHouseEngine, projection: Option[ClickHouseProjection], indexing: Option[IndexingPolicy], pageBytes: Long) = this(engine, projection, indexing, pageBytes, ClickHouseItemRepository.ProjectionChunks)
  require(pageBytes >= 1, "invalid page weight")
  require(projectionChunks >= 1, "invalid bound of a unit's chunks")

  /** The key of an item's rows; none for a key that has no qualified id (an empty component, text that is not Unicode):
    * no item has such a key. */
  private def keyOf(key: ItemKey): Option[String] = try Some(key.qualified) catch { case fault: Fault if fault.code == "invalid-id" => None }
  private def readCurrent(view: ReadView, key: String): Option[StoredItem] = view.get(HaystackKinds.Item, key).map(ItemRow.stored)
  private def everything(view: ReadView): Vector[StoredItem] = ItemRow.all(view, pageBytes)

  def current(key: ItemKey): IO[Option[StoredItem]] = keyOf(key).fold(IO.pure(Option.empty[StoredItem]))(item => engine.read(readCurrent(_, item)))
  def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]] = keyOf(key).filter(_ => revision >= 1 && revision <= Int.MaxValue).fold(IO.pure(Option.empty[StoredItem])) { item =>
    engine.read { view =>
      val at = Keys.revision(item, revision)
      view.get(HaystackKinds.Revision, at).map(RevisionRow.of).map { held =>
        val text = view.get(HaystackKinds.Document, at).getOrElse(Stored.broken("revision")).body
        StoredItem(key, revision, DocumentCodec.decodeStored(text), text, held.metadata)
      }
    }
  }
  def history(key: ItemKey): IO[Vector[RevisionMeta]] = keyOf(key).fold(IO.pure(Vector.empty[RevisionMeta])) { item =>
    engine.read(view => RevisionRow.newestFirst(view, item).map { row =>
      val held = RevisionRow.of(row)
      RevisionMeta(RevisionRow.number(row.key), held.metadata.modifiedAt, held.metadata.modifiedBy, held.token)
    })
  }
  def allCurrent(): IO[Vector[StoredItem]] = engine.read(everything)
  /** A set of values the port's definition does not have is refused before the store is read. */
  override def observedValues(field: String): IO[Vector[String]] =
    if (ValueSets(field)) super.observedValues(field) else IO.raiseError(Fault("not-found", "unknown value set"))
  /** The whole search in one unit: the items and, for a free-text atom, the preferences of the accounts an item names
    * are of one state. An invalid query, sort, limit or cursor is refused before the store is read. */
  override def search(input: SearchInput): IO[SearchResult] = IO(Search.search(Vector.empty, input)) *> engine.read { view =>
    indexing.fold(Search.search(everything(view), input)) { policy =>
      // Each account is asked once for a search.
      val asked = scala.collection.mutable.Map.empty[String, Boolean]
      def allows(owner: String): Boolean = asked.getOrElseUpdate(owner, ClickHouseAccounts.preference(view, IndexingService.Haystack, owner).enabled(policy))
      Search.search(everything(view), input, item => allows(item.metadata.createdBy) && allows(item.metadata.modifiedBy))
    }
  }

  /** A read of the index is one answer of the engine, under its bound, with the text of every hit's chunk: a page. */
  val findBounds: FindBounds = FindBounds.Paged
  /** The whole page in one unit: the items, the index's pages of each nearest set and, for a search text's words and a
    * negated atom, the preferences of the accounts an item names are of one state, the one at the unit's opening
    * read. The kernel answers in this process over every current item, as `search` does. */
  def find(input: FindInput): IO[FindPage] = engine.read { view =>
    // Each account is asked once for a find, as `search` asks.
    val asked = scala.collection.mutable.Map.empty[String, Boolean]
    val indexable: StoredItem => Boolean = indexing.fold((_: StoredItem) => true) { policy =>
      def allows(owner: String): Boolean = asked.getOrElseUpdate(owner, ClickHouseAccounts.preference(view, IndexingService.Haystack, owner).enabled(policy))
      item => allows(item.metadata.createdBy) && allows(item.metadata.modifiedBy)
    }
    FindKernel.answer(everything(view), input, projection.map(_.index.reads(view)), indexable)
  }
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] = engine.write { view =>
    val identity = Keys.write(principal, operation.requestId)
    view.get(HaystackKinds.Write, identity).map(WriteRow.of) match {
      case Some(recorded) =>
        // Two identities under one key would be a collision of the digest: never another write's outcome.
        if (recorded.user != principal.userId || recorded.token != principal.tokenId || recorded.request != operation.requestId) Stored.broken("replay")
        if (recorded.digest != operation.digest.hex) Left(Fault("replay-conflict", "request identity belongs to another operation"))
        else recorded.outcome.map(_.copy(replayed = true))
      case None =>
        val item = operation.key.qualified
        val outcome = Mutation.decide(operation, principal, now, readCurrent(view, item)).map { stored =>
          write(view, item, stored, principal.tokenId)
          CommitSuccess(stored.revision, stored.metadata, false)
        }
        view.put(WriteRow(principal.userId, principal.tokenId, operation.requestId, operation.digest.format, operation.digest.hex, outcome, now).row(identity))
        retain(view, principal.userId)
        outcome
    }
  }.flatMap(IO.fromEither)

  /** The item's own row and its weight: what a read of the current items goes by. */
  private def head(view: WriteView, stored: StoredItem): Unit = {
    val row = ItemRow.row(stored)
    view.put(row)
    view.put(WeightRow.row(row))
  }
  /** The revision's row and its text: what `history` and `revision` read. */
  private def revisionRows(view: WriteView, item: String, stored: StoredItem, token: String): Unit = {
    val at = Keys.revision(item, stored.revision)
    view.put(RevisionRow(stored.metadata, token).row(at))
    view.put(Row(HaystackKinds.Document, at, stored.documentCanonical, Columns.empty))
  }
  private def write(view: WriteView, item: String, stored: StoredItem, token: String): Unit = {
    head(view, stored)
    revisionRows(view, item, stored, token)
    // In the unit that writes the item: a projection the index refuses leaves neither the revision nor its recorded outcome.
    projection.foreach(shared => shared.index.on(view).put(shared.policy.project(stored)))
  }
  /** The principal of a recorded write, who is also the creator or the author of what the write committed, is an
    * identity the accounts retain: one row for each, written once. */
  private def retain(view: WriteView, identity: String): Unit = {
    val key = Keys.identity(Keys.folded(identity))
    if (view.get(HaystackKinds.Identity, key).isEmpty) view.put(Row(HaystackKinds.Identity, key, "", Columns.empty))
  }

  /** The revisions of one piece of an import, in the caller's unit ([[haystack.storage.StoreImport]]), by the rows a
    * commit writes: every revision's row and text, the item's own row and its weight with its current revision, and
    * the identities the revision names. No projection: the index is start-up's. `opened` and `reached` are what the
    * import's marker held before the piece; the answer is what it holds after it.
    *
    * An item arrives once, and the store's rows show it without a read of them for most items: the store was empty
    * when the import began and every item since came through here, in units that kept the greatest key of an item
    * (`reached`), so a key beyond it is the key of no item. A key at or before it is looked up, by the item's weight,
    * which every item has from the unit that took its current revision (and no item is begun before the one before it
    * has that). */
  private[clickhouse] def restore(view: WriteView, records: Vector[RevisionSnapshot], opened: Option[ImportRules.OpenItem], reached: String): (Option[ImportRules.OpenItem], String) = unreadable {
    var open = opened
    var high = reached
    val retained = scala.collection.mutable.Set.empty[String]
    records.foreach { record =>
      val begins = open.isEmpty
      val (next, stored) = ImportRules.next(open, record)
      val item = stored.key.qualified
      if (begins) {
        if (item.compareTo(high) > 0) high = item
        else if (view.get(HaystackKinds.Weight, item).nonEmpty) throw TransferRefused(TransferRefusal.Duplicate)
      }
      revisionRows(view, item, stored, record.tokenId)
      if (record.current) head(view, stored)
      Vector(stored.metadata.createdBy, stored.metadata.modifiedBy).foreach(name => if (retained.add(name)) retain(view, name))
      open = next
    }
    (open, high)
  }
  /** The recorded writes of one piece of an import, in the caller's unit, by the row a commit records: one for an
    * identity, which is looked up first, and the identity it names. */
  private[clickhouse] def restoreWrites(view: WriteView, records: Vector[RecordedWrite]): Unit = unreadable {
    val retained = scala.collection.mutable.Set.empty[String]
    records.foreach { record =>
      ImportRules.write(record)
      val identity = Keys.write(Principal(record.userId, "", record.tokenId), record.requestId)
      if (view.get(HaystackKinds.Write, identity).nonEmpty) throw TransferRefused(TransferRefusal.Duplicate)
      view.put(WriteRow(record.userId, record.tokenId, record.requestId, record.digest.format, record.digest.hex, record.outcome, record.at).row(identity))
      if (retained.add(record.userId)) retain(view, record.userId)
    }
  }
  /** A text the engine does not keep (one that UTF-8 cannot encode) is a record the store's readers do not read. */
  private def unreadable[A](body: => A): A = try body catch { case _: IllegalArgumentException => throw TransferRefused(TransferRefusal.InvalidRecord) }

  /** Start-up, where the repository projects: every current item in key order, page by page, each page in one unit
    * of the engine, which reads the page's items and decides at that one state what is left to do for them.
    *
    * '''A page''' is the items after the last one handled: at most `rows` of them and at most `pageBytes` of their
    * rows (always one), two ranges of keys ([[ItemRow.page]]). Each is projected under the policy, in this process,
    * and the index is asked which of the projections it does not hold already
    * (`ponygirls.retrieval.RetrievalReads.outstanding`): it answers from ranges of its own rows and refuses nothing.
    * Only the items it names are written through it: their projections in one call (`putAll`, which makes every
    * check `put` makes, so a version the index holds with other content is refused there and fails the start), and
    * a publication without owners its owners. An item the index holds as it is projected costs its share of the
    * page's reads and nothing else, and a page of such items changes nothing: its unit takes no slot.
    *
    * '''How a page is cut.''' A unit projects or attributes at most [[ClickHouseItemRepository.ProjectionItems]]
    * items, whose projections have at most `projectionChunks` chunks together (always one item): the statements that stage them stay far inside the engine's bound on a unit's duration, and its block is
    * two rows for each. A page with more to do ends before the first item beyond that, and the next page begins
    * there. `rows` is [[ClickHouseItemRepository.ProjectionItems]] for the first page and after every page that had
    * something to do, and twice the page before, up to [[ClickHouseItemRepository.SettledItems]], after a page that
    * had nothing to do: a store whose items are projected is read in few large pages, and one whose items are not is
    * read no further than a unit projects.
    *
    * '''A store in the middle of an import''' ([[haystack.storage.StoreImport]]) is not a server's to project. The
    * first page's unit reads the store's layout row before anything else, and while the row says that an import has
    * not ended the unit fails as a configuration fault: it has read no item and writes nothing. The row is read in
    * that unit, and not in a unit of its own before it, so that the refusal and the first read of items are of one
    * state. No later page asks again: an import begins only on a store that holds nothing, so a store in which the
    * first page found an item beside a layout that is not an import's will never be in the middle of one, and a
    * first page that found no item is the last. A start pays one statement for it (a row by its key), whatever the
    * store holds; a first page that is decided again reads the row again, as it reads everything again. The same
    * read refuses, as `migrate` does, a store that was left for the one it was filled from and a row of a layout
    * that is not this binary's (another build laid the store out after `migrate` had found it this one's): the unit
    * that opens the index is the one that makes sure the store is a server's to write.
    *
    * '''What a failure leaves.''' A unit is whole or absent, and each item is with its projection in the unit that
    * read it. A start that ends at any point, by this process or by the store, leaves the pages whose units
    * committed as a complete start leaves them: the next start finds them so and goes on with the rest. A unit that
    * another writer's commit refused (`conflict-with-writer`) has left nothing: its page is decided again from its
    * first read, with half as many items, [[ClickHouseItemRepository.ConflictRepeats]] times at the most, after
    * which the start fails with that refusal. Every other failure of a unit ends the start.
    *
    * '''Which failure a start meets first.''' A page's items are all read and decoded before the index is asked, and
    * a page is up to [[ClickHouseItemRepository.SettledItems]] items. An item whose stored text cannot be read
    * therefore fails its whole page (`unavailable`) before any of the page is projected, also ahead of an item
    * earlier in that page which the index would refuse (`conflict`). And what a refused or an unreadable item holds
    * back is the items of its unit that had something to do, up to
    * [[ClickHouseItemRepository.ProjectionItems]] less one, anywhere in its page: they stay unprojected at every
    * start until the fault is gone. */
  def initializeProjection(): IO[Unit] = openProjection(_ => ()).flatten
  /** `initializeProjection` in two parts. The effect is the first page, decided again as every page is: `opened` is
    * given the view of its unit, once in each unit that decides it, after the layout's row was read and the store
    * found a server's to project. What it puts is in the unit's block with the page's projections, and what it
    * throws fails the unit, which then writes nothing. The answer is the pages after the first. */
  def openProjection(opened: WriteView => Unit): IO[IO[Unit]] = projection.fold(IO.pure(IO.unit)) { shared =>
    /** One unit: the page of at most `rows` items after `after`. Where the next page begins and how many items it
      * may hold; none when no item follows. */
    def page(after: String, rows: Int): IO[Option[(String, Int)]] = engine.write { view =>
      // A store in the middle of an import is not a server's to project: its first unit says so. Nor is a store that
      // was left for the store it was filled from, or one of another layout: the one read of the layout's row says all.
      if (after.isEmpty) {
        view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).map(_.body) match {
          case Some(HaystackKinds.ImportingLayout) => throw Fault("config", StoreImport.UnfinishedText)
          case Some(body) if HaystackKinds.retiredLayout(body) => throw ClickHouseStorage.left(view)
          // Any other row than this binary's: another build laid the store out since `migrate` found it this one's.
          case Some(body) if body != HaystackKinds.LayoutVersion.toString => throw Fault("config", ClickHouseStorage.UnknownLayout)
          case _ => ()
        }
        opened(view)
      }
      val read = ItemRow.page(view, after, rows, pageBytes)
      val index = shared.index.on(view)
      val projected = read.items.map(shared.policy.project)
      val left = index.outstanding(projected)
      // The items in key order, as far as one unit goes: the first item that is due beyond its bounds ends the page.
      var (due, chunks, taken) = (0, 0L, 0)
      val cut = read.items.lazyZip(projected).exists { (_, source) =>
        val work = left.projection(source.id) || left.attribution(source.id)
        val beyond = work && due > 0 && (due == ProjectionItems || chunks + source.chunks.size > projectionChunks)
        if (!beyond) { taken += 1; if (work) { due += 1; chunks += source.chunks.size } }
        beyond
      }
      index.putAll(projected.take(taken).filter(source => left.projection(source.id)))
      read.items.take(taken).filter(stored => left.attribution(stored.key.qualified)).foreach { stored =>
        val item = stored.key.qualified
        HaystackRetrieval.attribute(index, stored, revision =>
          Option.when(revision >= 1 && revision <= Int.MaxValue)(Keys.revision(item, revision)).flatMap(view.get(HaystackKinds.Revision, _)).map(RevisionRow.of(_).metadata.modifiedBy))
      }
      read.items.take(taken).lastOption.filter(_ => cut || read.more).map(last => last.key.qualified -> (if (due > 0) ProjectionItems else (rows * 2).min(SettledItems)))
    }
    /** The page, decided again while another writer's commit refuses its unit. */
    def decided(after: String, rows: Int, refused: Int): IO[Option[(String, Int)]] = page(after, rows).recoverWith {
      case failure if refused < ConflictRepeats && StorageFailure.classOf(failure).contains(StorageFailureClass.ConflictWithWriter) => decided(after, (rows / 2).max(1), refused + 1)
    }
    def loop(after: String, rows: Int): IO[Unit] = decided(after, rows, 0).flatMap(following)
    def following(next: Option[(String, Int)]): IO[Unit] = next.fold(IO.unit)(loop(_, _))
    decided("", ProjectionItems, 0).map(following)
  }
}
object ClickHouseItemRepository {
  /** The sets of values `ItemRepository.observedValues` defines. */
  private val ValueSets = Set("type", "status", "importance", "tags")
  /** The keys and bodies one statement of a read of all items asks for: an answer of at most twice that and one
    * document, 18 MiB, well below the 64 MiB an engine with production's bounds accepts. */
  val PageBytes: Long = 8L * 1024 * 1024
  /** The items one unit of start-up projects or attributes at the most, and the items of the first page of a start
    * and of every page after one that had something to do: a unit lasts at most the engine's bound (60 s in
    * production), and an item whose projection changed costs a staged `INSERT`, synced. */
  val ProjectionItems = 32
  /** The chunks one unit of start-up stages at the most, unless one item alone has more: 40 statements of 500 chunks
    * beside the one each item has. An item of the measurements has 5 to 7 chunks. */
  val ProjectionChunks = 20000L
  /** The items of a page at the most: as many rows as one read of the index answers. */
  val SettledItems = 1000
  /** How often one page of start-up is decided again after another writer's commit refused its unit: twenty refusals
    * in a row say that the other writer does not stop (the indexing worker's bound for one unit of its own). */
  val ConflictRepeats = 20
}
