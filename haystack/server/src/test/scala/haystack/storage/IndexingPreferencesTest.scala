package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.application.TestQueries
import haystack.domain.{Principal, QualifiedId}
import haystack.query.SearchInput
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.postgres.{Migrations, PostgresItemRepository, PostgresStorage, Sql}
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.PostgresRetrieval
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import TestSupport.*

/** What the indexing-preference cases share: the production projection and worker over an index, synthetic content and
  * embeddings only. */
private[storage] trait IndexingPreferenceCases extends ContractSuite {
  protected val projection = ProjectionPolicy("indexing-preferences-test", true, Vector.empty, 4096)
  protected val profile = Some(RetrievalProfile(EmbeddingSpace("synthetic-fixture", "v1", 3, false, "", "", "cosine"), projection.id))
  protected val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val vector = List(1.0, 0.0, 0.0)
  protected val creator = Principal("Créator/雪", "human", "creator-token")
  protected val editor = Principal("Editör/雪", "human", "editor-token")

  /** The retrieval of a server over the index; every document text it embeds goes to `inputs`. */
  protected def retrieval(index: RetrievalStore, background: RetrievalStore, inputs: ConcurrentLinkedQueue[String]): HaystackRetrieval = {
    val embedding = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO { text.foreach(inputs.add); text.map(_ => vector) }
      def query(text: String): IO[List[Double]] = IO.pure(vector)
    }
    new HaystackRetrieval(projection, profile, index, background, Some(embedding), 4)
  }

  protected def once(retrieval: HaystackRetrieval): IO[Boolean] =
    retrieval.worker(event => IO.raiseError(new AssertionError(event.line))).get.once

  protected def page(retrieval: HaystackRetrieval, mode: RetrievalMode, ids: List[String], pending: Long): IO[RetrievalPage] =
    TestQueries(retrieval).search("witness", mode, Some("p"), false, 0, 10).map { result =>
      assertEquals((result.hits.map(_.id), result.total, result.pending), (ids, ids.size.toLong, pending))
      result
    }
}

/** The accounts' indexing preferences through the production projection and worker, on each storage. */
abstract class IndexingPreferencesContract(adapter: StorageAdapter) extends IndexingPreferenceCases {
  private def retrieval(storage: HaystackStorage, inputs: ConcurrentLinkedQueue[String]): HaystackRetrieval = retrieval(storage.index, storage.background, inputs)

  /** The account's own choice, as its account plane sets it. */
  private def choose(storage: HaystackStorage, principal: Principal, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction { accounts =>
    accounts.indexing(IndexingService.Haystack, policy).setChoice(principal.userId, choice)
    ()
  }

  test("creator and current editor each veto content search, pending and document embedding, but not exact filters or writes [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      storage <- IO(store.open(projection, profile, policy))
      _ <- storage.migrate(Activity)
      inputs = new ConcurrentLinkedQueue[String]()
      shared = retrieval(storage, inputs)
      repo = storage.items
      _ <- storage.initializeProjection
      _ <- choose(storage, creator, IndexingChoice.Disable)
      _ <- repo.commit(op("p:creator", document = doc("witness creator")), creator, Now)
      _ <- repo.commit(op("p:creator", 1L, doc("witness creator edited")), Alice, Later)
      _ <- repo.commit(op("p:editor", document = doc("witness editor original")), Alice, Now)
      _ <- repo.commit(op("p:editor", 1L, doc("witness editor", """{"body":"exact-only phrase"}""")), editor, Later)
      _ <- choose(storage, editor, IndexingChoice.Disable)
      // The genuine authors are enabled. These document fields are only data, not authoritative ownership.
      _ <- repo.commit(op("p:allowed", document = doc("witness allowed", s"""{"createdBy":"${creator.userId}","modifiedBy":"${editor.userId}"}""")), Alice, Now)
      _ <- page(shared, RetrievalMode.Semantic, Nil, 1L)
      processed <- once(shared); _ = assert(processed)
      more <- once(shared); _ = assert(!more)
      _ = assertEquals(inputs.asScala.toList.sorted, List("d", "witness allowed"))
      _ <- List(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse_(mode => page(shared, mode, List("p:allowed"), 0L))
      text <- repo.search(SearchInput("witness"))
      _ = assertEquals(text.items.map(_.item), Vector("allowed"))
      browse <- repo.search(SearchInput("""field["/body"] = "exact-only phrase""""))
      _ = assertEquals(browse.items.map(i => (i.item, i.revision)), Vector("editor" -> 2L))
      history <- repo.history(QualifiedId.decodeKey("p:editor"))
      _ = assertEquals(history.map(_.modifiedBy), Vector(editor.userId, Alice.userId))
    } yield () })
  }

  test("startup attributes an older publication to its exact revision author, retains it hidden, and rechecks pinned hits [" + adapter.label + "]") {
    run(adapter.store.use { store => for {
      storage <- IO(store.open(projection, profile, policy))
      _ <- storage.migrate(Activity)
      key = QualifiedId.decodeKey("p:caf%C3%A9%3Anote")
      inputs = new ConcurrentLinkedQueue[String]()
      // What a server left that did not bind its index to the accounts: unprojected items, heads and a publication without owners.
      (items, unbound) <- store.unbound(profile)
      legacy = retrieval(unbound, unbound, inputs)
      _ <- items.commit(op(key.qualified, document = doc("witness first")), creator, Now)
      _ <- items.commit(op(key.qualified, 1L, doc("witness prior")), editor, Later)
      prior <- items.current(key).map(_.get)
      _ <- unbound.unit(_.put(projection.project(prior).copy(owners = Set.empty)))
      processed <- once(legacy); _ = assert(processed)
      old <- page(legacy, RetrievalMode.Semantic, List(key.qualified), 0L).map(_.hits.head)
      _ <- items.commit(op(key.qualified, 2L, doc("witness current")), Alice, Later)
      current <- items.current(key).map(_.get)
      _ <- unbound.unit(_.put(projection.project(current).copy(owners = Set.empty)))
      _ <- choose(storage, editor, IndexingChoice.Disable)
      shared = retrieval(storage, inputs)
      _ <- storage.initializeProjection
      _ <- page(shared, RetrievalMode.Lexical, List(key.qualified), 0L)
      _ <- page(shared, RetrievalMode.Semantic, Nil, 1L)
      _ <- page(shared, RetrievalMode.Hybrid, Nil, 1L)
      _ <- choose(storage, editor, IndexingChoice.Inherit)
      restored <- page(shared, RetrievalMode.Semantic, List(key.qualified), 1L).map(_.hits.head)
      _ = assertEquals((restored.version, restored.generation, restored.chunk), (s"2/${projection.id}", old.generation, old.chunk))
      republished <- once(shared); _ = assert(republished)
      query = RetrievalQuery(Principals.one("authenticated"), "witness", RetrievalMode.Semantic, Vector.empty, false, 0, 10, EpochSeconds.fromInstant(Now))
      _ <- choose(storage, editor, IndexingChoice.Disable)
      pinned <- storage.index.unit(_.visible(query, restored))
      _ = assert(!pinned)
      fresh <- page(shared, RetrievalMode.Semantic, List(key.qualified), 0L).map(_.hits.head)
      _ = assertEquals(fresh.version, s"3/${projection.id}")
    } yield () })
  }
}
class MemoryIndexingPreferencesTest extends IndexingPreferencesContract(MemoryStorageAdapter)
class PostgresIndexingPreferencesTest extends IndexingPreferencesContract(PostgresStorageAdapter)
class ClickHouseIndexingPreferencesTest extends IndexingPreferencesContract(ClickHouseStorageAdapter)

/** PostgreSQL only: legacy data. The history of an item loses a revision's row by SQL, which no port can arrange. */
class PostgresIncompleteHistoryTest extends IndexingPreferenceCases {
  private def retrieval(storage: PostgresStorage, inputs: ConcurrentLinkedQueue[String]): HaystackRetrieval = retrieval(storage.index, storage.background, inputs)

  test("startup never substitutes the latest author when a legacy publication has no matching history") {
    run(emptyDatabase.use { db => for {
      _ <- Migrations.initialize(db, Activity)
      key = QualifiedId.decodeKey("p:a")
      inputs = new ConcurrentLinkedQueue[String]()
      unbound = new PostgresRetrieval("haystack", profile)
      legacy = retrieval(new PostgresStorage(db, projection, unbound, None), inputs)
      items = new PostgresItemRepository(db)
      _ <- db.transaction(unbound.initialize)
      _ <- items.commit(op(key.qualified, document = doc("witness prior")), creator, Now)
      prior <- items.current(key).map(_.get)
      _ <- db.transaction(c => unbound.put(c, projection.project(prior).copy(owners = Set.empty)))
      processed <- once(legacy); _ = assert(processed)
      _ <- items.commit(op(key.qualified, 1L, doc("witness current")), Alice, Later)
      // Model an incomplete legacy history while leaving the retained generation and authoritative head intact.
      _ <- db.transaction(c => Sql.update(c, "DELETE FROM item_revisions WHERE project_id = ? AND item_id = ? AND revision = 1", key.project, key.item))
      storage = new PostgresStorage(db, projection, new PostgresRetrieval("haystack", profile, IndexingService.Haystack, policy), None)
      shared = retrieval(storage, inputs)
      _ <- storage.initializeProjection
      _ <- page(shared, RetrievalMode.Lexical, List(key.qualified), 0L)
      _ <- page(shared, RetrievalMode.Semantic, Nil, 1L)
      refreshed <- once(shared); _ = assert(refreshed)
      fresh <- page(shared, RetrievalMode.Semantic, List(key.qualified), 0L).map(_.hits.head)
      _ = assertEquals(fresh.version, s"2/${projection.id}")
    } yield () })
  }
}
