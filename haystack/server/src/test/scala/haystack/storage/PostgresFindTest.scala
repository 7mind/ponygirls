package haystack.storage

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import haystack.query.*
import haystack.application.TestQueries
import haystack.retrieval.HaystackRetrieval
import haystack.storage.postgres.{Migrations, PostgresFind, PostgresItemRepository, Sql}
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.sql.{Connection, Driver, DriverManager}
import java.time.Instant
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{ManifestAnnIndex, PostgresRetrieval, SemanticScan}
import ponygirls.runtime.{CredentialFile, JdbcConfig, JdbcFailure}
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}
import TestSupport.*

class PostgresFindTest extends FindContract(PostgresStorageAdapter) {
  private val deploys = Vector(Record("p:one", "fact", "actual", "Deploy one", nearness(1), nearness(1), Vector.empty, Alice),
    Record("p:two", "fact", "actual", "Deploy two", nearness(2), nearness(2), Vector.empty, Alice))
  private val late = Record("p:late", "fact", "actual", "Deploy late", nearness(3), nearness(3), Vector.empty, Alice)
  private val postgres: Resource[IO, PostgresStorageAdapter.Store] = PostgresStorageAdapter.store.map { case store: PostgresStorageAdapter.Store => store }
  /** As `postgres`, with the configuration that reaches the store's database: the vector index is built on a connection of its own. */
  private val postgresWithConfig: Resource[IO, (JdbcConfig, PostgresStorageAdapter.Store)] =
    TestSupport.emptyDatabaseWithConfig.map((config, database) => config -> new PostgresStorageAdapter.Store(database))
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
      val index = new PostgresRetrieval(HaystackStorage.IndexNamespace, profile, IndexingService.Haystack, indexing, SemanticScan.Exact)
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
  /** A JDBC driver ahead of PostgreSQL's that keeps the text of every statement a connection prepares
    * (`PostgresExportRowsTest` has the same one for the statements of an export). */
  private final class Recorder extends Driver {
    private val postgres = new org.postgresql.Driver
    val statements = new ConcurrentLinkedQueue[String]
    def connect(url: String, info: Properties): Connection = Option(postgres.connect(url, info)).map { opened =>
      classOf[Connection].cast(Proxy.newProxyInstance(getClass.getClassLoader, Array[Class[?]](classOf[Connection]), (_, method: Method, args: Array[AnyRef]) => {
        if (method.getName == "prepareStatement") statements.add(args(0).toString)
        try method.invoke(opened, (if (args == null) Array.empty[AnyRef] else args)*) catch { case failure: InvocationTargetException => throw failure.getCause }
      }))
    }.orNull
    def acceptsURL(url: String): Boolean = postgres.acceptsURL(url)
    def getPropertyInfo(url: String, info: Properties): Array[java.sql.DriverPropertyInfo] = postgres.getPropertyInfo(url, info)
    def getMajorVersion: Int = postgres.getMajorVersion
    def getMinorVersion: Int = postgres.getMinorVersion
    def jdbcCompliant: Boolean = postgres.jdbcCompliant
    def getParentLogger: java.util.logging.Logger = postgres.getParentLogger
  }
  /** The recorder ahead of the registered PostgreSQL driver while it is in use: a pool opened meanwhile opens its
    * connections through it. */
  private val recorded: Resource[IO, Recorder] = Resource.make(IO {
    val recorder = new Recorder
    val registered = DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(recorder)
    registered.foreach(DriverManager.registerDriver)
    recorder
  })(recorder => IO(DriverManager.deregisterDriver(recorder)))
  /** What the shared index sends on its approximate path and never on its exact scan, each statement by its kind, in
    * the order sent: a parameter of pgvector's HNSW scan; the statement that holds the expression the vector index is
    * built on, without which PostgreSQL can serve nothing from that index, and with it, in the adaptive page, the
    * bounded count of the chunks in the query's scope, by which the scan chooses its path (`count+index`). */
  private def approximate(statements: Vector[String]): Vector[String] = statements.flatMap { sql =>
    if (sql.contains("l2_normalize(")) Some(if (sql.contains("scan_choice AS MATERIALIZED(")) "count+index" else "index")
    else if (sql.contains(") bounded")) Some("count") else if (sql.contains("hnsw.")) Some("setting") else None
  }
  // Blackbox-GoodCommunication below the port: the statements of a read by meaning through the storage as `Main`
  // opens it, and those of the same read over the shared index's adaptive scan at bound 0, which with published chunks
  // in scope is above its bound and takes the approximate path: the four settings of the scan, then one page that holds
  // the count and the walk over the vector index, which is built for the control by the library's own statement. The
  // statements of the adaptive page are the same whichever arm PostgreSQL then takes, so the statements alone do not
  // show that a control reached the approximate leg; its refusal does. There are four controls, one for each read of
  // the storage: the find by meaning, the hybrid find, the retrieve by meaning and the hybrid retrieve. Each is
  // asked on its own before the index is built, and each must refuse, the index being absent: a control that
  // answered there took the exact arm. After the build each must succeed. The second sending is the control: it
  // shows that the kinds told apart here are those of the approximate path as the library sends it, so that the first
  // sending is compared with one it must differ from. Nothing of what the second read returned is asserted. Each read is one page of the index:
  // the bounds are production's, and five records are fewer than a page.
  // The two sendings are also compared in what they send through the index's chunks, which is every statement that
  // names their table (the index's rule gate names it in each statement of the index, the reads after a page
  // too): beside its path the control sends what the first sending sends beside its one ranked page, statement for
  // statement, each taken once. For a find that is nothing; for a retrieve it is the read of each hit after the page.
  // The retrieve's control is therefore the index's part of `RetrievalService.search`, asked of the adaptive index
  // in one unit of work: its query, then that read for each hit of the storage's page.
  check("X3: a find and a retrieve by meaning through the storage read the index's chunks by one ranked page each: no count chooses a scan, and no setting and no statement is of the vector index") {
    val indexing = IndexingPolicy.defaults
    val asking = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("a retrieve embeds no document"))
      def query(text: String): IO[List[Double]] = IO.pure(Rollback)
    }
    val finds = Vector("mode:semantic deploy", "deploy").map(input(_, bounds = FindBounds.Production))
    val modes = Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid)
    val reads = Vector("find by meaning", "hybrid find", "retrieve by meaning", "hybrid retrieve")
    val five = Vector("one", "two", "three", "four", "five").map("p:" + _)
    val walked = Vector("setting", "setting", "setting", "setting", "count+index")
    run(recorded.flatMap(recorder => postgresWithConfig.map(recorder -> _)).use { case (recorder, (config, store)) =>
      /** `read`, with the statements prepared from its beginning to its end. */
      def sent[A](read: IO[A]): IO[(A, Vector[String])] = IO(recorder.statements.clear()) *> read.map(_ -> recorder.statements.asScala.toVector)
      val adaptive = new PostgresRetrieval(HaystackStorage.IndexNamespace, profile, IndexingService.Haystack, indexing, SemanticScan.Adaptive(0))
      /** Those of `statements` that name the table of the index's chunks. */
      def chunks(statements: Vector[String]): Vector[String] = statements.filter(_.contains("pony_retrieval_chunks"))
      /** The control of each read of the storage, in the order of `reads`: the same ask, the same unit of work and, for a
        * retrieve, the visibility read of each hit of the storage's page, before the index is built and after it. */
      def controls(retrieved: Vector[RetrievalPage], now: Instant): Vector[IO[Vector[String]]] =
        finds.map(asked => sent(atOneState(store)(c => PostgresFind.find(c, asked, Some(adaptive.reads(c)), Some(indexing)))).map(_._2)) ++
          modes.zip(retrieved).map { case (mode, page) =>
            val query = RetrievalQuery(Principals.one("authenticated"), "deploy", mode, Vector.empty, false, 0, 10, EpochSeconds.fromInstant(now))
            sent(store.sql { c => val view = adaptive.reads(c); (view.search(query, Some(Rollback)), page.hits.map(view.visible(query, _))) }).map(_._2)
          }
      def refusal(result: Either[Throwable, ?]): Option[(String, Throwable)] = result.left.toOption.collect { case error: RetrievalError => (error.code, error.getCause) }
      for {
        storage <- loaded(store, tagged)
        retrieval = TestQueries(new HaystackRetrieval(policy, profile, storage.index, storage.background, Some(asking), 4))
        found <- finds.traverse(asked => sent(storage.items.find(asked)))
        retrieved <- modes.traverse(mode => sent(retrieval.search("deploy", mode, None, false, 0, 10)))
        now <- IO.realTimeInstant
        // Each control is run to its own end: one that answers, or fails otherwise, does not hide the others.
        absent <- controls(retrieved.map(_._1), now).traverse(_.attempt)
        _ <- IO.blocking {
          // `CREATE INDEX CONCURRENTLY` needs an autocommit connection; it keeps the fixture's own connection bounds.
          val limits = config.limits
          val properties = new Properties
          properties.setProperty("user", config.user)
          properties.setProperty("password", CredentialFile.read(config.passwordFile))
          properties.setProperty("loginTimeout", limits.connectTimeout.toSeconds.toString)
          properties.setProperty("socketTimeout", limits.socketTimeout.toSeconds.toString)
          properties.setProperty("options", s"-c statement_timeout=${limits.statementTimeout.toMillis} -c lock_timeout=${limits.lockTimeout.toMillis}")
          Using.resource(DriverManager.getConnection(config.jdbcUrl, properties))(c => Using.resource(c.createStatement())(_.execute(ManifestAnnIndex.buildSql(space.dimensions))))
        }
        overTheIndex <- controls(retrieved.map(_._1), now).traverse(_.attempt)
      } yield {
        for ((read, result) <- reads.zip(absent))
          assertEquals(refusal(result), Some(("config", ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))), s"the $read's control reaches the approximate leg: without the vector index it refuses")
        assertEquals(found.map((page, _) => scored(page)), Vector(five.zipWithIndex.map((key, index) => key -> sum(index + 1)), five.zipWithIndex.map((key, index) => key -> sum(1, index + 1))))
        assertEquals(retrieved.map((page, _) => page.total), Vector(5L, 5L))
        // Semantic: nearest first. Hybrid: the five titles hold the word alike, so the order of the five is the index's own.
        assertEquals(retrieved(0)._1.hits.map(_.id), five.toList)
        assertEquals(retrieved(1)._1.hits.map(_.id).sorted, five.sorted.toList)
        val controlled = reads.zip(overTheIndex).map {
          case (_, Right(statements)) => statements
          case (read, Left(failure)) => fail(s"the $read's control fails over the vector index", failure)
        }
        for (statements <- controlled) assertEquals(approximate(statements), walked, "the control: the adaptive scan above its bound")
        for ((statements, control) <- (found.map(_._2) ++ retrieved.map(_._2)).zip(controlled)) {
          assertEquals(approximate(statements), Vector.empty, "the statements of the index's approximate path")
          val beside = chunks(control).filter(sql => approximate(Vector(sql)).isEmpty)
          val (shared, own) = chunks(statements).partition(beside.contains)
          assertEquals(own.size, 1, "the statements through the index's chunks that the control does not send beside its path: a read by meaning sends one ranked page")
          assertEquals(shared.toSet, beside.toSet, "the statements through the index's chunks beside the ranked page: those the control sends beside its path")
        }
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
