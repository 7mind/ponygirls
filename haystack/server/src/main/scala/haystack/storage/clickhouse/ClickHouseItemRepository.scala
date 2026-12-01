package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.*
import haystack.query.{Search, SearchInput, SearchResult}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.{CommitSuccess, ItemRepository, Mutation}
import java.time.Instant
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine, Columns, ReadView, Row, WriteView}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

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
  * `indexing` binds the free-text atoms of `search` to the accounts' indexing preferences, read in the unit that
  * searches.
  *
  * '''Failures.''' A refusal of the port is a `Fault`; a stored row this code cannot read is `unavailable`. The
  * store's own failures are the engine's, passed on as they are (`ponygirls.storage.StorageFailure` of the four
  * classes, `ClickHouseFailure`, `RuntimeFailure`): the routes answer `unit-too-long` and `unit-too-large`
  * `413 too-large` and each of the others `503 unavailable`.
  *
  * `pageBytes`: the keys and bodies one statement of a read of all items asks for. An answer is at most twice that and
  * one more document (the server escapes a body), which must stay below the engine's answer bound. */
final class ClickHouseItemRepository(engine: ClickHouseEngine, projection: Option[ClickHouseProjection], indexing: Option[IndexingPolicy], pageBytes: Long) extends ItemRepository {
  import ClickHouseItemRepository.*
  require(pageBytes >= 1, "invalid page weight")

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

  private def write(view: WriteView, item: String, stored: StoredItem, token: String): Unit = {
    val at = Keys.revision(item, stored.revision)
    val row = ItemRow.row(stored)
    view.put(row)
    view.put(WeightRow.row(row))
    view.put(RevisionRow(stored.metadata, token).row(at))
    view.put(Row(HaystackKinds.Document, at, stored.documentCanonical, Columns.empty))
    // In the unit that writes the item: a projection the index refuses leaves neither the revision nor its recorded outcome.
    projection.foreach(shared => shared.index.on(view).put(shared.policy.project(stored)))
  }
  /** The principal of a recorded write, who is also the creator or the author of what the write committed, is an
    * identity the accounts retain: one row for each, written once. */
  private def retain(view: WriteView, identity: String): Unit = {
    val key = Keys.identity(Keys.folded(identity))
    if (view.get(HaystackKinds.Identity, key).isEmpty) view.put(Row(HaystackKinds.Identity, key, "", Columns.empty))
  }

  /** Start-up, where the repository projects: every current item in key order, [[ProjectionItems]] of them (and at
    * most `pageBytes`) in a unit of the engine, each projected through the index over the view that read it. A unit
    * that changes nothing takes no slot, so repeating it commits nothing. */
  def initializeProjection(): IO[Unit] = projection.fold(IO.unit) { shared =>
    /** One unit; the key to go on after, while items follow. */
    def batch(after: String): IO[Option[String]] = engine.write { view =>
      val read = ItemRow.page(view, after, ProjectionItems, pageBytes)
      read.items.foreach { stored =>
        val item = stored.key.qualified
        HaystackRetrieval.reproject(shared.index.on(view), shared.policy, stored, revision =>
          Option.when(revision >= 1 && revision <= Int.MaxValue)(Keys.revision(item, revision)).flatMap(view.get(HaystackKinds.Revision, _)).map(RevisionRow.of(_).metadata.modifiedBy))
      }
      read.items.lastOption.map(_.key.qualified).filter(_ => read.more)
    }
    def loop(after: String): IO[Unit] = batch(after).flatMap(_.fold(IO.unit)(loop))
    loop("")
  }
}
object ClickHouseItemRepository {
  /** The sets of values `ItemRepository.observedValues` defines. */
  private val ValueSets = Set("type", "status", "importance", "tags")
  /** The keys and bodies one statement of a read of all items asks for: an answer of at most twice that and one
    * document, 18 MiB, well below the 64 MiB an engine with production's bounds accepts. */
  val PageBytes: Long = 8L * 1024 * 1024
  /** The items one unit of start-up projects: a unit lasts at most the engine's bound (60 s in production), and an
    * item whose projection changed costs a staged `INSERT` and the index's reads. */
  val ProjectionItems = 32
}
