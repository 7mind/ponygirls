package haystack.storage

import cats.effect.IO
import haystack.query.*
import haystack.storage.postgres.{Migrations, PostgresFind, PostgresItemRepository, Sql}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{PostgresRetrieval, SemanticScan}
import scala.util.Try
import TestSupport.*

class PostgresFindTest extends FindContract(PostgresStorageAdapter) {
  private val deploys = Vector(Record("p:one", "fact", "actual", "Deploy one", nearness(1), nearness(1), Vector.empty, Alice),
    Record("p:two", "fact", "actual", "Deploy two", nearness(2), nearness(2), Vector.empty, Alice))
  private val late = Record("p:late", "fact", "actual", "Deploy late", nearness(3), nearness(3), Vector.empty, Alice)

  // Blackbox-GoodCommunication below the port: the statements of one find, and a commit of another connection that
  // ends after the first of them.
  check("X1: PostgresFind refuses a transaction that is not repeatable read; in one that is, a commit between its statements changes nothing of the answer; a find through the port passes") {
    val asked = input("deploy", evidence = true)
    val indexing = IndexingPolicy.defaults
    run(PostgresStorageAdapter.store.use { opened =>
      val store = opened match { case postgres: PostgresStorageAdapter.Store => postgres }
      // The index of the storage, as `PostgresStorage` opens it over the same database.
      val index = new PostgresRetrieval(HaystackStorage.IndexNamespace, profile, IndexingService.Haystack, indexing, SemanticScan.Adaptive(CandidatePolicy.exactScanChunks))
      for {
        storage <- loaded(store, deploys)
        before <- storage.items.find(asked)
        _ = assertEquals((scored(before), before.total, before.pending), (Vector("p:one" -> sum(1, 1), "p:two" -> sum(1, 2)), Some(2L), 0L))
        committed = new AtomicBoolean(false)
        // The index's reads on `c`; the first page of a ranking is followed by the commit of `late`, on another connection.
        interrupted = (c: java.sql.Connection) => {
          val reads = index.reads(c)
          new RetrievalReads {
            export reads.{accepted, requireCurrent, visible, outstanding}
            def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
              val page = reads.search(query, vector)
              if (committed.compareAndSet(false, true)) run(commit(storage, late, 30))
              page
            }
          }
        }
        refused <- store.sql(c => Try(PostgresFind.find(c, asked, Some(interrupted(c)), Some(indexing))))
        _ = assertEquals(refused.toEither.left.map(failure => (failure.getClass, failure.getMessage)), Left((classOf[IllegalStateException], PostgresFind.NoSnapshotText)))
        _ = assert(!committed.get, "a refused find reads nothing")
        snapshot <- store.sql { c =>
          Sql.update(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
          PostgresFind.find(c, asked, Some(interrupted(c)), Some(indexing))
        }
        _ = assert(committed.get, "the commit ended between the statements of the find")
        _ = assertEquals(snapshot, before)
        after <- storage.items.find(asked)
      } yield assertEquals((scored(after), after.total, after.pending), (Vector("p:one" -> sum(1, 1), "p:two" -> sum(1, 2), "p:late" -> sum(1)), Some(3L), 1L))
    })
  }
  check("a repository that projects into no index answers lexical finds and refuses vectors as not configured") {
    run(emptyDatabase.use { database =>
      val repository = new PostgresItemRepository(database)
      for {
        _ <- Migrations.initialize(database, Activity)
        _ <- repository.commit(op(late.key, 0L, late.document), Alice, Now)
        lexical <- repository.find(input("mode:lexical deploy"))
        refused <- repository.find(input("deploy")).attempt
      } yield {
        assertEquals(scored(lexical), Vector("p:late" -> sum(1)))
        assertEquals(refused.left.map { case error: RetrievalError => error.reason; case other => other }, Left(Some(UnavailableReason.NotConfigured)))
      }
    })
  }
}
