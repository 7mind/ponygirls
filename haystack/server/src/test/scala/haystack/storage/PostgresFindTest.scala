package haystack.storage

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import haystack.query.*
import haystack.storage.postgres.{Migrations, PostgresFind, PostgresItemRepository, Sql}
import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{PostgresCandidatePolicy, PostgresRetrieval, SemanticScan}
import ponygirls.runtime.JdbcFailure
import scala.util.Try
import TestSupport.*

class PostgresFindTest extends FindContract(PostgresStorageAdapter) {
  private val deploys = Vector(Record("p:one", "fact", "actual", "Deploy one", nearness(1), nearness(1), Vector.empty, Alice),
    Record("p:two", "fact", "actual", "Deploy two", nearness(2), nearness(2), Vector.empty, Alice))
  private val late = Record("p:late", "fact", "actual", "Deploy late", nearness(3), nearness(3), Vector.empty, Alice)
  private val postgres: Resource[IO, PostgresStorageAdapter.Store] = PostgresStorageAdapter.store.map { case store: PostgresStorageAdapter.Store => store }
  /** `work` on the connection of a transaction as the port opens one for a find. */
  private def atOneState[A](store: PostgresStorageAdapter.Store)(work: Connection => A): IO[A] = store.sql { c =>
    Sql.update(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
    work(c)
  }

  /** Five published records, nearest first, all but `p:three` with the tag of X1's context. */
  private val tagged = Vector("one", "two", "three", "four", "five").zipWithIndex.map((name, index) =>
    Record(s"p:$name", "fact", "actual", s"Deploy $name", nearness(index + 1), nearness(index + 1), if (name == "three") Vector.empty else Vector("ops"), Alice))

  // Blackbox-GoodCommunication below the port: the statements of one find, and commits and publications of another
  // connection that end after the first page of the index's ranking was read: before the verdicts of that page, the
  // second page of the ranking, the page and the evidence.
  check("X1: PostgresFind refuses a transaction that is not repeatable read; in one that is, commits between its statements change nothing of the answer; a find through the port passes") {
    val asked = input("tag:ops deploy", evidence = true)
    val indexing = IndexingPolicy.defaults
    // What the other connection commits and publishes: the nearest record leaves the context and is shown by another
    // title, and a record that the query selects is added between the second and the third nearest, so that it is
    // the first hit of the ranking's second page from then on.
    val revised = tagged.head.copy(title = "Deploy one, revised", tags = Vector.empty)
    val added = late.copy(rollback = (nearness(2) + nearness(3)) / 2, tags = Vector("ops"))
    run(postgres.use { store =>
      // The index of the storage, as `PostgresStorage` opens it over the same database.
      val index = new PostgresRetrieval(HaystackStorage.IndexNamespace, profile, IndexingService.Haystack, indexing, SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks))
      for {
        storage <- loaded(store, tagged)
        before <- storage.items.find(asked)
        _ = assertEquals((scored(before), before.total, before.pending), (Vector("p:one" -> sum(1, 1), "p:two" -> sum(1, 2), "p:four" -> sum(1, 3), "p:five" -> sum(1)), Some(4L), 0L))
        _ = assertEquals(before.rows.map(_.evidence.map(entry => (entry.kind, entry.excerpt))), Vector("one", "two", "four").map(name =>
          Vector((EvidenceKind.Words, s"Deploy $name"), (EvidenceKind.Meaning, s"Deploy $name"))) :+ Vector((EvidenceKind.Words, "Deploy five")))
        searches = new AtomicInteger
        // The index's reads on `c`; the first page of a ranking is followed by the two commits and their publication,
        // on other connections.
        interrupted = (c: Connection) => {
          val reads = index.reads(c)
          new RetrievalReads {
            export reads.{accepted, requireCurrent, visible, outstanding, values, facets}
            def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = throw new AssertionError("unexpected rank")
            def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = throw new AssertionError("unexpected membership")
            def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
              val page = reads.search(query, vector)
              if (searches.incrementAndGet() == 1)
                run(storage.items.commit(op(revised.key, 1L, revised.document), Alice, Now.plusSeconds(30)) *> commit(storage, added, 31) *> publish(storage, tagged :+ revised :+ added))
              page
            }
          }
        }
        refused <- store.sql(c => Try(PostgresFind.find(c, asked, Some(interrupted(c)), Some(indexing))))
        _ = assertEquals(refused.toEither.left.map(failure => (failure.getClass, failure.getMessage)), Left((classOf[IllegalStateException], PostgresFind.NoSnapshotText)))
        _ = assertEquals(searches.get, 0, "a refused find reads nothing")
        snapshot <- atOneState(store)(c => PostgresFind.find(c, asked, Some(interrupted(c)), Some(indexing)))
        _ = assertEquals(snapshot, before)
        _ = assertEquals(searches.get, 2, "the nearest set took two pages of the index, and the commits and publications ended after the first")
        after <- storage.items.find(asked)
      } yield assertEquals((scored(after), after.total, after.pending), (Vector("p:two" -> sum(1, 1), "p:late" -> sum(1, 2), "p:four" -> sum(1, 3), "p:five" -> sum(1)), Some(4L), 0L))
    })
  }
  /** PostgreSQL's SQLSTATE `read_only_sql_transaction`. */
  private val ReadOnlyTransaction = "25006"
  // Blackbox-GoodCommunication through the port: PostgreSQL itself says whether the transaction of a find may write.
  // In this case's own database the function that the statement of an `exists[...]` term calls is replaced by one
  // that moves a sequence, which PostgreSQL forbids in a transaction that only reads.
  check("X2: PostgreSQL refuses a statement of a find through the port that would write: the find's transaction only reads") {
    val probe = "find_write_probe"
    run(postgres.use { store =>
      for {
        storage <- loaded(store, deploys)
        _ <- store.sql { c =>
          Sql.update(c, s"CREATE SEQUENCE $probe")
          Sql.update(c, s"CREATE OR REPLACE FUNCTION haystack_exists(doc jsonb, path text[]) RETURNS boolean LANGUAGE sql AS 'SELECT nextval(''$probe'') > 0'")
        }
        answered <- storage.items.find(input("exists[\"/severity\"]")).attempt
        moved <- store.sql(c => Sql.rows(c, s"SELECT is_called FROM $probe")(_.getBoolean(1)).head)
      } yield {
        assertEquals(answered.left.map { case failure: JdbcFailure => failure.sqlState; case other => other }.map(keys), Left(Some(ReadOnlyTransaction)))
        assertEquals(moved, false, "the sequence was moved: a statement of the find wrote")
      }
    })
  }
  check("K1: PostgresFind answers a find without search text, and a lexical one, over an index none of whose members can be called") {
    val untouchable = new RetrievalReads {
      private def called: Nothing = throw new AssertionError("the index was called")
      def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = called
      def requireCurrent(claim: WorkClaim): Unit = called
      def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = throw new AssertionError("unexpected rank")
      def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = throw new AssertionError("unexpected membership")
      def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = called
      def visible(query: RetrievalQuery, id: String): Boolean = called
      def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = called
      def values(query: ValuesQuery): List[ValueCount] = called
      def facets(query: FacetsQuery): List[FacetValueCount] = called
      def outstanding(sources: Seq[SourceProjection]): Outstanding = called
    }
    val asked = Vector("type:fact", "", "mode:semantic type:fact", "mode:lexical deploy").map(input(_, evidence = true))
    run(postgres.use { store =>
      def below(input: FindInput): IO[FindPage] = atOneState(store)(c => PostgresFind.find(c, input, Some(untouchable), Some(IndexingPolicy.defaults)))
      for {
        storage <- loaded(store, deploys)
        throughThePort <- asked.traverse(storage.items.find)
        uncalled <- asked.traverse(below)
        // The view is the one a nearest set is read from.
        called <- below(input("deploy")).attempt
      } yield {
        assertEquals(throughThePort.map(page => (keys(page), page.pending)), Vector.fill(3)((Vector("p:one", "p:two"), 0L)) :+ (Vector("p:two", "p:one"), 0L))
        assertEquals(uncalled, throughThePort)
        assertEquals(called.left.map(failure => (failure.getClass, failure.getMessage)), Left((classOf[AssertionError], "the index was called")))
      }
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
