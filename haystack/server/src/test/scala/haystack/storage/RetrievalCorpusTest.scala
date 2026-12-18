package haystack.storage

import cats.effect.IO
import haystack.application.TestQueries
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import TestSupport.*

/** Blackbox-GoodCommunication: the production corpus policy through the actual shared worker, and the typed query-time
  * unavailable reasons of `RetrievalService.search`, on each storage. Controlled embedding client; no model or network. */
abstract class RetrievalCorpusContract(adapter: StorageAdapter) extends ContractSuite {
  private val space = EmbeddingSpace("synthetic-fixture", "v1", 3, false, "", "", "cosine")
  // The production values: includeMetadata true, no approved field prefixes.
  private val production = ProjectionPolicy("operator-approved-metadata-v1", true, Vector.empty, 8192)
  private val vector = List(1.0, 0.0, 0.0)
  /** A storage of the store as a server with this embedding client opens it (none: lexical only), and its retrieval. */
  private def retrieval(store: StoreUnderTest, embedding: Option[EmbeddingClient]): (HaystackStorage, HaystackRetrieval) = {
    val profile = embedding.map(_ => RetrievalProfile(space, production.id))
    val storage = store.open(production, profile, IndexingPolicy.defaults)
    storage -> new HaystackRetrieval(production, profile, storage.index, storage.background, embedding, 4)
  }

  test("H1: with the production policy the worker embeds title, description and tags only, never fields [" + adapter.label + "]") {
    val inputs = new ConcurrentLinkedQueue[String]()
    val capturing = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO { text.foreach(inputs.add); text.map(_ => vector) }
      def query(text: String): IO[List[Double]] = IO.pure(vector)
    }
    run(adapter.store.use { store => for {
      (storage, shared) <- IO(retrieval(store, Some(capturing)))
      _ <- storage.migrate(Activity)
      _ <- storage.initializeProjection
      fields = """{"top":"FIELD-CANARY-TOP","nested":{"deep":["FIELD-CANARY-NESTED"]}}"""
      _ <- storage.items.commit(op(document = doc("corpus title", fields, ""","tags":["first tag","second tag"]""")), Alice, Now)
      worker = shared.worker(_ => IO.unit).get
      _ <- worker.once.iterateWhile(identity)
      page <- TestQueries(shared).search("corpus", RetrievalMode.Semantic, Some("p"), false, 0, 10)
    } yield {
      assertEquals(inputs.asScala.toList.sorted, List("corpus title", "d", "first tag", "second tag"))
      assertEquals((page.hits.map(_.id), page.pending), (List("p:a"), 0L))
    } })
  }

  test("a failed delivery read never releases a hit; only a typed reason permits a defaulted fallback [" + adapter.label + "]") {
    val embedding = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.pure(vector)
    }
    val refused = RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    val storageFailure = StorageFailure(StorageFailureClass.UnitTooLong, None)
    val defect = new IllegalStateException("synthetic index defect")
    val failures = new StoreFailures
    // The rank read succeeds. The fresh eligibility read alone fails.
    def failDelivery(error: Throwable) = failures.failAfter(StorageOperation.IndexRead, 1, error, FailurePoint.Refused)
    run(adapter.store.use { store => for {
      (storage, binding) <- IO(retrieval(store, Some(embedding)))
      _ <- storage.migrate(Activity)
      _ <- storage.initializeProjection
      _ <- storage.items.commit(op(document = doc("witness")), Alice, Now)
      failing = new FailingStorage(storage, failures)
      service = TestQueries(new HaystackRetrieval(production, binding.profile, failing.index, failing.background, Some(embedding), 4)).retrieval
      defaulted = service.search("witness", None, Some("p"), false, 0, 10)
      _ <- failDelivery(refused)
      explicit <- service.search("witness", Some(RetrievalMode.Hybrid), Some("p"), false, 0, 10)
      _ = assertEquals(explicit.left.toOption, Some(refused))
      _ <- failDelivery(refused)
      fallback <- defaulted
      _ = assertEquals(fallback.toOption.map(r => (r.mode, r.fallback, r.page.hits.map(_.id))), Some((RetrievalMode.Lexical, refused.reason, List("p:a"))))
      _ <- failDelivery(storageFailure)
      failed <- defaulted
      _ = assertEquals(failed.left.toOption, Some(storageFailure))
      _ <- failDelivery(defect)
      crashed <- defaulted.attempt
      _ = assertEquals(crashed.left.toOption, Some(defect))
    } yield () })
  }

  test("U1: a failed query embedding is embedding-failed and an absent embedding is not-configured, never provider text [" + adapter.label + "]") {
    val failing = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(RetrievalError("model-http", "model returned HTTP 503"))
    }
    def reason(result: Either[Throwable, RetrievalPage]): Option[UnavailableReason] = result match {
      case Left(e: RetrievalError) if e.code == "unavailable" => e.reason
      case other => fail("expected typed unavailable, got " + other)
    }
    run(adapter.store.use { store => for {
      _ <- retrieval(store, None)._1.migrate(Activity)
      failed <- TestQueries(retrieval(store, Some(failing))._2).search("anything", RetrievalMode.Hybrid, None, false, 0, 10).attempt
      absent <- TestQueries(retrieval(store, None)._2).search("anything", RetrievalMode.Semantic, None, false, 0, 10).attempt
    } yield assertEquals((reason(failed), reason(absent)), (Some(UnavailableReason.EmbeddingFailed), Some(UnavailableReason.NotConfigured))) })
  }
}
class MemoryRetrievalCorpusTest extends RetrievalCorpusContract(MemoryStorageAdapter)
class PostgresRetrievalCorpusTest extends RetrievalCorpusContract(PostgresStorageAdapter)
class ClickHouseRetrievalCorpusTest extends RetrievalCorpusContract(ClickHouseStorageAdapter)
