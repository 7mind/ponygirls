package blabber.storage

import blabber.application.{Found, PostLimiter, SearchPage}
import blabber.domain.*
import blabber.retrieval.{EmbeddingClients, MessageProjection, ProjectionPolicy, SearchIndex}
import blabber.support.*
import blabber.support.Fixtures.*
import blabber.support.SearchScenario.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.retrieval.postgres.PostgresRetrieval
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.chaining.*

/** Search on PostgreSQL with the shared library's tables: the modes that need an embedding endpoint (a scripted one),
  * its worker, the transactions of a post, a sweep and a search, and what the tables hold. */
final class PostgresSearchSuite extends ChatSuite {
  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  /** The index with the scripted endpoint's profile and the production ranking window. */
  private val embeddedIndex: PostgresRetrieval = PostgresBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults)
  /** The configuration's answer off: no account's messages are found or embedded while none has chosen otherwise. */
  private val Off = IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false)
  private val embeddedOff: PostgresRetrieval = PostgresBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), Off)
  private val BatchSize = 4
  private val LeaseSeconds = 120
  private val PollInterval = 500.millis
  /** The service's clock starts at the time of the run: the library judges a claim's expiry by the real clock, the
    * service its searches by its own, so that no case depends on the date it runs on. */
  private def start: IO[Instant] = IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))

  /** A world whose index has the scripted endpoint's profile, the endpoint, and the worker on the world's clock. */
  private final class Embedded(val world: World, val database: JdbcDatabase, val embedding: ScriptedEmbedding, val worker: IndexingWorker,
    val events: ConcurrentLinkedQueue[IndexingEvent]) {
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
  }
  /** `queries`, `documents`: the clients of the two admissions; the direct scripted client for both when absent. */
  private def withEmbedded[A](database: JdbcDatabase, store: ChatStore, background: ChatStore, index: PostgresRetrieval,
    othersDirectAllowed: Boolean, clients: Option[blabber.retrieval.EmbeddingClients], candidatesPerLeg: Int)(body: Embedded => IO[A]): IO[A] =
    start.flatMap(at => withEmbeddedAt(database, store, background, index, othersDirectAllowed, clients, candidatesPerLeg, at)(body))
  /** `at`: the start of the service's clock. */
  private def withEmbeddedAt[A](database: JdbcDatabase, store: ChatStore, background: ChatStore, index: PostgresRetrieval,
    othersDirectAllowed: Boolean, clients: Option[blabber.retrieval.EmbeddingClients], candidatesPerLeg: Int, at: Instant)(body: Embedded => IO[A]): IO[A] = {
    val embedding = new ScriptedEmbedding
    val queries = clients.fold(embedding.client)(_.queries)
    val documents = clients.fold(embedding.client)(_.documents)
    World.create(store, background, limits, PostLimiter.Capacity, othersDirectAllowed,
      SearchSetup(Some(queries), candidatesPerLeg, Projection), at).flatMap { world =>
      val events = new ConcurrentLinkedQueue[IndexingEvent]
      val worker = SearchIndex.worker(PostgresAdapter.units(index, database), documents, BatchSize, LeaseSeconds, PollInterval, world.time.now, event => IO(events.add(event)).void)
      body(new Embedded(world, database, embedding, worker, events))
    }
  }
  private def withEmbedded[A](database: JdbcDatabase, store: ChatStore, othersDirectAllowed: Boolean)(body: Embedded => IO[A]): IO[A] =
    withEmbedded(database, store, store, embeddedIndex, othersDirectAllowed, None, CandidatePolicy.candidatesPerLeg)(body)
  private def embeddedDatabase[A](body: JdbcDatabase => IO[A]): IO[A] =
    PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(embeddedIndex)).use(body)
  /** A world on a database of its own over `index`, whose worker works on `index`. */
  private def fresh[A](index: PostgresRetrieval, othersDirectAllowed: Boolean)(body: Embedded => IO[A]): IO[A] =
    embeddedDatabase { database =>
      val store = PostgresAdapter.chatStore(database, index)
      withEmbedded(database, store, store, index, othersDirectAllowed, None, CandidatePolicy.candidatesPerLeg)(body)
    }
  private def embedded(name: String)(body: Embedded => IO[Unit]): Unit = test(name)(run(fresh(embeddedIndex, othersDirectAllowed = true)(body)))

  // The lexical identity belongs to the namespace, not to a message, so a purge leaves it bound.
  private val BoundEmpty = Map("pony_retrieval_lex_rules" -> 1L)
  /** Rows of the namespace in every table of the library that has a namespace column, but its registered profiles and
    * its record of adopted manifests: a profile's row and an adoption's stay when every source is purged. */
  private def held(database: JdbcDatabase): IO[Map[String, Long]] = database.transaction { c =>
    val tables = rows(c, """SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind='r'
      AND c.relname LIKE 'pony\_retrieval\_%' AND c.relname NOT IN ('pony_retrieval_profiles', 'pony_retrieval_manifests') AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attname='namespace' AND NOT a.attisdropped)""")(_.getString(1))
    // Table names come from the catalogue.
    tables.map(table => table -> rows(c, s"SELECT count(*) FROM $table WHERE namespace=?", encoded(SearchIndex.Namespace))(_.getLong(1)).head).toMap
  }
  /** The rows of every table of the library, as JSON text, that hold the encoded key anywhere. */
  private def mentioning(database: JdbcDatabase, key: String): IO[Vector[String]] = database.transaction { c =>
    val tables = rows(c, """SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind='r'
      AND c.relname LIKE 'pony\_retrieval\_%'""")(_.getString(1))
    tables.flatMap(table => rows(c, s"SELECT row_to_json(t)::text FROM $table t")(_.getString(1)).filter(_.contains("\"" + key + "\"")).map(table + " " + _))
  }
  /** How the library stores a key: base64url of its UTF-8 bytes, without padding. */
  private def encoded(value: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(value.getBytes(StandardCharsets.UTF_8))
  private def rows[A](c: Connection, sql: String, values: String*)(read: java.sql.ResultSet => A): Vector[A] = Using.resource(c.prepareStatement(sql)) { statement =>
    values.zipWithIndex.foreach((value, i) => statement.setString(i + 1, value))
    Using.resource(statement.executeQuery()) { result => val out = Vector.newBuilder[A]; while (result.next()) out += read(result); out.result() }
  }

  private val semantic = Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid)

  for (mode <- semantic; othersDirectAllowed <- Vector(true, false)) {
    test(s"$mode, othersDirect ${if (othersDirectAllowed) "allowed" else "refused"} by the service: before the worker every caller finds nothing and pending counts only what it may see; after it, what history shows it") {
      run(fresh(embeddedIndex, othersDirectAllowed)(e => for {
      _ <- SearchScenario.build(e.world, hidden = true)
      rows = SearchScenario.table(othersDirectAllowed).collect { case row @ Row(_, _, _, _, _, _, _, Right(words)) => row -> words }
      before <- rows.traverse((row, _) => SearchScenario.ask(e.world, row, Common, mode))
      _ = rows.zip(before).foreach { case ((row, words), answer) =>
        val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
        assertEquals((page.hits, page.total, page.pending), (Vector.empty, 0L, words.size.toLong), row.label)
      }
      // Eight Chat messages, each one source; the System message is not indexed.
      completed <- e.drain
      _ = assertEquals(completed, 8)
      _ <- SearchScenario.table(othersDirectAllowed).traverse_ { row =>
        SearchScenario.ask(e.world, row, Common, mode).map { answer =>
          row.expected match {
            case Right(words) =>
              val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
              assertEquals(SearchScenario.words(page).toSet, words, row.label)
              assertEquals((page.total, page.pending, page.countScope, page.rankingLimit), (words.size.toLong, 0L, CountScope.CandidateWindow,
                Some(CandidatePolicy.rankingLimit(mode))), row.label)
            case Left(code) => assertEquals(answer.left.toOption.map(fault => (fault.code, fault.reason)), Some((code, None)), row.label)
          }
        }
      }
    } yield ()))
    }
  }

  test("no semantic or hybrid hit, total or pending tells a non-party whether a direct message between others exists") {
    def observed(e: Embedded): IO[Vector[Either[(FaultCode, String), SearchPage]]] = (for {
      caller <- Vector(Alice, AlicePerson, Dave, Erin, Frank, Grace, Root, RootToken)
      room <- Vector(None, Some(MainRoom))
      query <- Vector(Common, Hidden, "carol")
      mode <- semantic
      direct <- Vector(None, Some(true))
    } yield e.world.find(caller, query, mode, room = room, direct = direct)).traverse(_.attempt.map {
      case Left(fault: Fault) => Left((fault.code, fault.message))
      case Left(other) => throw other
      case Right(page) => Right(page)
    })
    /** Both worlds start at the same time, so that their messages are stored at equal times. */
    def both(hidden: Boolean, at: Instant): IO[(Vector[Either[(FaultCode, String), SearchPage]], Vector[Either[(FaultCode, String), SearchPage]])] =
      embeddedDatabase { database =>
        val store = PostgresAdapter.chatStore(database, embeddedIndex)
        withEmbeddedAt(database, store, store, embeddedIndex, othersDirectAllowed = true, None,
          CandidatePolicy.candidatesPerLeg, at) { e => SearchScenario.build(e.world, hidden) *> (observed(e), e.drain *> observed(e)).tupled }
      }
    run(for {
      at <- start
      without <- both(hidden = false, at)
      present <- both(hidden = true, at)
      _ = List(present._1 -> without._1, present._2 -> without._2).foreach { (a, b) =>
        assertEquals(a.size, b.size)
        a.zip(b).zipWithIndex.foreach { case ((x, y), i) => assertEquals(x, y, s"probe $i") }
      }
      _ = assert(present._1.exists(_.exists(_.pending > 0)) && present._2.exists(_.exists(_.hits.nonEmpty)) && present._2.exists(_.isLeft))
    } yield ())
  }

  test("a message is searchable from the commit that stores it and not before; a post that rolls back leaves only the bound namespace rule") {
    run(embeddedDatabase { database =>
      val plain = PostgresAdapter.chatStore(database, embeddedIndex)
      val failing = new AtomicBoolean(false)
      val seenInside = new AtomicReference(Option.empty[Long])
      val query = RetrievalQuery(Principals.one(blabber.retrieval.Labels.room(MainRoom)), "harbour", RetrievalMode.Lexical, Vector.empty, true, 0, 10,
        EpochSeconds.fromInstant(Start))
      val store: ChatStore = new ChatStore {
        def transaction[A](work: ChatTransaction => A): IO[A] = plain.transaction { transaction =>
          val result = work(new ForwardingTransaction(transaction) {
            override def indexSource(source: SourceProjection): Unit = {
              super.indexSource(source)
              // Another transaction, while this one is open: the projection is not visible yet.
              seenInside.set(Some(plain.transaction(_.searchIndex(query, None)).unsafeRunSync().total))
            }
          })
          if (failing.get) throw new IllegalStateException("synthetic commit failure, rolled back") else result
        }
        def read[A](work: ChatReads => A): IO[A] = transaction(work)
        def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
      }
      withEmbedded(database, store, othersDirectAllowed = true) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ = failing.set(true)
        lost <- e.world.post(Alice, "pi:a1", "harbour lost").attempt
        _ = assert(lost.isLeft)
        _ = failing.set(false)
        nothing <- held(database)
        _ = assertEquals(nothing.filter(_._2 > 0), BoundEmpty)
        _ <- e.world.post(Alice, "pi:a1", "harbour kept")
        _ = assertEquals(seenInside.get, Some(0L))
        after <- plain.transaction(_.searchIndex(query, None))
        _ = assertEquals(after.hits.map(_.id), List(SearchSource.id(MainRoom, 1)))
        stored <- held(database)
        _ = assertEquals((stored("pony_retrieval_sources"), stored("pony_retrieval_jobs")), (1L, 1L))
      } yield () }
    })
  }

  embedded("retention purges an embedded message from the index: only the namespace rule is left and no row names the message") { e => for {
    _ <- e.world.attach(Alice, "pi:a1", "api")
    _ <- e.world.attach(Bob, "pi:b1", "reviewer")
    _ <- e.world.post(Alice, "pi:a1", "harbour to purge", to = Vector("bob/reviewer"))
    _ <- e.drain
    embedded <- held(e.database)
    _ = assert(List("pony_retrieval_sources", "pony_retrieval_audience", "pony_retrieval_attributes", "pony_retrieval_head_chunks", "pony_retrieval_jobs",
      "pony_retrieval_accepted", "pony_retrieval_generations", "pony_retrieval_chunks").forall(table => embedded(table) > 0), embedded.toString)
    _ <- e.world.time.advance(RetentionDays.days + 1.milli)
    _ <- e.world.pull(Alice, "pi:a1", 0)
    swept <- e.world.service.sweep
    _ = assertEquals(swept.messages, 1)
    after <- held(e.database)
    _ = assertEquals(after.filter(_._2 > 0), BoundEmpty)
    named <- mentioning(e.database, encoded(SearchSource.id(MainRoom, 1)))
    _ = assertEquals(named, Vector.empty)
  } yield () }

  embedded("the worker embeds through the endpoint; a failure is retried after the back-off on the service's clock, never earlier") { e => for {
    _ <- e.world.attach(Alice, "pi:a1", "api")
    _ <- e.world.post(Alice, "pi:a1", "harbour first")
    _ = e.embedding.failDocuments.set(true)
    failed <- e.worker.once.attempt
    _ = assert(failed.isLeft)
    now <- e.world.time.now
    _ = assertEquals(e.events.asScala.toVector, Vector(IndexingEvent.AttemptFailed(SearchIndex.Namespace, SearchSource.id(MainRoom, 1), 1,
      Some(now.plusMillis(ponygirls.retrieval.RetrievalUnit.RetryBase.toMillis)), "model-http")))
    _ = assert(!e.events.asScala.exists(_.line.contains("harbour")))
    _ = e.embedding.failDocuments.set(false)
    early <- e.worker.once
    _ = assertEquals(early, false)
    pending <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
    _ = assertEquals((pending.total, pending.pending), (0L, 1L))
    _ <- e.world.time.advance(ponygirls.retrieval.RetrievalUnit.RetryBase - 1.milli)
    stillEarly <- e.worker.once
    _ = assertEquals(stillEarly, false)
    _ <- e.world.time.advance(1.milli)
    retried <- e.worker.once
    _ = assertEquals(retried, true)
    found <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
    _ = assertEquals((SearchScenario.words(found), found.pending), (Vector("first"), 0L))
    _ = assertEquals(e.embedding.sent, Vector("harbour first", "harbour first"))
  } yield () }

  test("without an endpoint nothing is queued or embedded, the worker finds no work and only lexical search is served") {
    run(PostgresAdapter.database(PostgresAdapter.config).use { database =>
      World.create(PostgresAdapter.chatStore(database), limits).flatMap { world =>
        val embedding = new ScriptedEmbedding
        val worker = SearchIndex.worker(PostgresAdapter.units(PostgresAdapter.index, database), embedding.client, BatchSize, LeaseSeconds, PollInterval, world.time.now, _ => IO.unit)
        for {
          _ <- world.attach(Alice, "pi:a1", "api")
          _ <- world.post(Alice, "pi:a1", "harbour plain")
          rows <- held(database)
          _ = assertEquals((rows("pony_retrieval_sources"), rows("pony_retrieval_jobs")), (1L, 0L))
          worked <- worker.once
          _ = assertEquals((worked, embedding.sent), (false, Vector.empty))
          _ = assertEquals(world.search.capabilities.modes, Vector(RetrievalMode.Lexical))
          refused <- expectFault(world.find(Alice, "harbour", RetrievalMode.Hybrid), FaultCode.Unavailable)
          _ = assertEquals(refused.message, "semantic retrieval is not configured; lexical-only capability")
          lexical <- world.find(Alice, "harbour")
          _ = assertEquals(lexical.total, 1L)
        } yield ()
      }
    })
  }

  embedded("a query the endpoint cannot embed is unavailable with the fixed message; lexical search and an empty scope ask the endpoint nothing") { e => for {
    _ <- e.world.attach(Alice, "pi:a1", "api")
    _ <- e.world.post(Alice, "pi:a1", "harbour words")
    _ <- e.drain
    _ <- e.world.find(Alice, "harbour")
    _ <- e.world.find(Grace, "harbour", RetrievalMode.Semantic)
    _ = assertEquals(e.embedding.queries.asScala.toVector, Vector.empty)
    _ = e.embedding.failQueries.set(true)
    refused <- Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse(mode => expectFault(e.world.find(Alice, "harbour", mode), FaultCode.Unavailable))
    _ = assertEquals(refused.map(fault => (fault.message, fault.retryAfterSeconds)), Vector.fill(2)(("query embedding failed", None)))
    _ = assertEquals(e.world.search.capabilities.modes, Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid))
    _ = assertEquals(e.world.search.capabilities.directModes, e.world.search.capabilities.modes)
  } yield () }

  embedded("what commits while a search waits for its query vector decides the page: an archive, an expiry, a removal by retention") { e => for {
    _ <- e.world.attach(Erin, "pi:e1", "scout")
    _ <- e.world.attach(Bob, "pi:b1", "reviewer")
    _ <- e.world.attach(Alice, "pi:a1", "api", room = "other")
    _ <- e.world.post(Alice, "pi:a1", "harbour expiring", room = "other")
    _ <- e.world.detachSession(Erin, "pi:e1")
    _ <- e.world.time.advance(20.days)
    _ <- e.world.post(Bob, "pi:b1", "harbour later")
    _ <- e.drain
    _ <- e.world.find(Erin, "harbour", RetrievalMode.Semantic, room = Some(MainRoom)).map(page => assertEquals(page.total, 1L))
    _ = e.embedding.beforeQuery.set(e.world.time.advance(10.days + 1.milli))
    expired <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
    _ = assertEquals((expired.total, expired.pending), (0L, 0L))
    _ = e.embedding.beforeQuery.set(e.world.pull(Bob, "pi:b1", 0) *> e.world.service.sweep.void)
    _ <- expectFault(e.world.find(Erin, "harbour", RetrievalMode.Hybrid, room = Some(MainRoom)), FaultCode.NotFound)
    _ = e.embedding.beforeQuery.set(e.world.archive(Root, archived = true).void)
    archived <- e.world.find(Bob, "harbour", RetrievalMode.Semantic)
    _ = assertEquals(archived.total, 0L)
    _ = e.embedding.beforeQuery.set(IO.unit)
    included <- e.world.find(Bob, "harbour", RetrievalMode.Semantic, includeArchived = true)
    _ = assertEquals(SearchScenario.words(included), Vector("later"))
  } yield () }

  test("a scope that changes between its read and the index's answer discards the page and reads again; one that keeps changing is unavailable") {
    run(embeddedDatabase { database =>
      val plain = PostgresAdapter.chatStore(database, embeddedIndex)
      val asked = new AtomicInteger(0)
      val during = new AtomicReference[IO[Unit]](IO.unit)
      val found = new ConcurrentLinkedQueue[Long]
      val store: ChatStore = new ChatStore {
        def transaction[A](work: ChatTransaction => A): IO[A] = plain.transaction(transaction => work(new ForwardingTransaction(transaction) {
          override def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
            val page = super.searchIndex(query, vector)
            asked.incrementAndGet(); found.add(page.total)
            // Commits in other transactions while this one has read the scope and the index.
            during.get.unsafeRunSync()
            page
          }
        }))
        def read[A](work: ChatReads => A): IO[A] = transaction(work)
        def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
      }
      withEmbedded(database, store, othersDirectAllowed = true) { e => for {
        _ <- e.world.attach(Erin, "pi:e1", "scout")
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.detachSession(Erin, "pi:e1")
        _ <- e.world.time.advance(20.days)
        _ <- e.world.post(Bob, "pi:b1", "harbour later")
        _ <- e.world.time.advance(10.days + 1.milli)
        _ <- e.world.pull(Bob, "pi:b1", 0)
        _ = during.set(e.world.service.sweep.void)
        page <- e.world.find(Erin, "harbour")
        _ = during.set(IO.unit)
        _ = assertEquals((page.total, asked.get, found.asScala.toVector), (0L, 1, Vector(1L)))
        // The first read found the message, the sweep removed Erin's last participant: the page was discarded, and the
        // second read had no room in scope (an empty page, without asking the index).
        _ = asked.set(0)
        archived = new AtomicBoolean(false)
        // Every read of the index is followed by an archive or a reopening of the room.
        _ = during.set(IO(!archived.get).flatTap(value => IO(archived.set(value))).flatMap(value => e.world.archive(Root, value)).void)
        refused <- expectFault(e.world.find(Bob, "harbour", includeArchived = true), FaultCode.Unavailable)
        _ = assertEquals((refused.retryAfterSeconds, asked.get), (Some(1L), 3))
        _ = during.set(IO.unit)
      } yield () }
    })
  }
  test("the projection at start applies the current policy and profile to every retained message: what a first run under the answer off kept is found and embedded under it on") {
    run(embeddedDatabase { database =>
      val offLexical = PostgresBlabberStorage.index(Projection, None, Off)
      for {
        // A first run whose answer is off and which has no endpoint: the messages are projected, nobody finds them.
        at <- start
        first <- World.create(PostgresAdapter.chatStore(database, offLexical), PostgresAdapter.chatStore(database.background, offLexical), limits, PostLimiter.Capacity,
          othersDirectAllowed = true, SearchSetup(None, CandidatePolicy.candidatesPerLeg, Projection), at)
        _ <- first.attach(Alice, "pi:a1", "api")
        _ <- first.attach(Bob, "pi:b1", "reviewer")
        _ <- first.post(Alice, "pi:a1", "harbour first run")
        _ <- first.post(Bob, "pi:b1", "harbour first run for alice", to = Vector("alice/api"))
        _ <- first.attach(Bob, "pi:b1", "reviewer", topic = Some("harbour topic"))
        before <- first.find(Alice, "harbour")
        _ = assertEquals(before.total, 0L)
        // The next start: the answer on, and an endpoint, whose profile the start registered.
        _ <- withEmbedded(database, PostgresAdapter.chatStore(database, embeddedIndex), othersDirectAllowed = true) { e => for {
          _ <- e.world.search.reproject
          lexical <- e.world.find(Alice, "harbour")
          _ = assertEquals(lexical.total, 2L)
          pending <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
          _ = assertEquals((pending.total, pending.pending), (0L, 2L))
          _ <- e.drain
          semantic <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
          _ = assertEquals((semantic.total, semantic.pending), (2L, 0L))
          // Projecting again changes nothing and queues nothing.
          _ <- e.world.search.reproject
          again <- e.drain
          _ = assertEquals((again, e.embedding.sent.size), (0, 2))
        } yield () }
      } yield ()
    })
  }

  test("the library's schema is installed by the fixture's role without superuser rights; the vector extension was created by the provisioning") {
    run(embeddedDatabase(database => database.transaction { c =>
      assertEquals(rows(c, "SELECT rolsuper::text FROM pg_roles WHERE rolname=current_user")(_.getString(1)), Vector("false"))
      assertEquals(rows(c, "SELECT string_agg(version::text, ',' ORDER BY version) FROM pony_retrieval_migrations")(_.getString(1)), Vector("1,2,3,4,5,6"))
      assertEquals(rows(c, "SELECT (extowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user))::text FROM pg_extension WHERE extname='vector'")(_.getString(1)), Vector("true"))
      // Blabber's own ledger and the library's, in one database.
      assertEquals(rows(c, "SELECT count(*)::text FROM ponygirls_runtime_migrations WHERE namespace='blabber'")(_.getString(1)), Vector("1"))
    }))
  }

  test("the configured answer off: the endpoint receives nothing, nobody finds or counts a message in any mode; retention still deletes every row of it") {
    run(fresh(embeddedOff, othersDirectAllowed = true) { e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.attach(Bob, "pi:b1", "reviewer")
      _ <- e.world.post(Bob, "pi:b1", "harbour of bob")
      _ <- e.world.post(Alice, "pi:a1", "harbour for bob", to = Vector("bob/reviewer"))
      _ <- e.world.search.reproject
      worked <- e.drain
      _ = assertEquals((worked, e.embedding.sent), (0, Vector.empty))
      pages <- Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid).flatTraverse(mode =>
        Vector(e.world.find(Alice, "harbour", mode), e.world.find(Root, "harbour", mode, room = Some(MainRoom), othersDirect = true)).sequence)
      _ = assertEquals(pages.map(page => (page.total, page.pending)).distinct, Vector((0L, 0L)))
      _ <- e.world.time.advance(RetentionDays.days + 1.milli)
      swept <- e.world.service.sweep
      _ = assertEquals(swept.messages, 2)
      after <- held(e.database)
      _ = assertEquals(after.filter(_._2 > 0), BoundEmpty)
    } yield () })
  }

  test("the configured answer turned off between two starts hides what was indexed: nobody finds or counts it, nothing more is embedded; retention purges it") {
    run(embeddedDatabase { database =>
      val store = PostgresAdapter.chatStore(database, embeddedIndex)
      for {
        at <- start
        _ <- withEmbeddedAt(database, store, store, embeddedIndex, othersDirectAllowed = true, None,
          CandidatePolicy.candidatesPerLeg, at) { e => for {
          _ <- e.world.attach(Alice, "pi:a1", "api")
          _ <- e.world.post(Alice, "pi:a1", "harbour embedded")
          _ <- e.drain
          _ <- e.world.post(Alice, "pi:a1", "harbour not yet embedded")
        } yield () }
        _ <- withEmbeddedAt(database, PostgresAdapter.chatStore(database, embeddedOff), PostgresAdapter.chatStore(database, embeddedOff), embeddedOff, othersDirectAllowed = true, None,
          CandidatePolicy.candidatesPerLeg, at) { e => for {
          _ <- e.world.search.reproject
          worked <- e.drain
          _ = assertEquals((worked, e.embedding.sent), (0, Vector.empty))
          pages <- Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse(mode => e.world.find(Alice, "harbour", mode))
          _ = assertEquals(pages.map(page => (page.total, page.pending)).distinct, Vector((0L, 0L)))
          _ <- e.world.time.advance(RetentionDays.days + 1.milli)
          _ <- e.world.service.sweep
          after <- held(e.database)
          _ = assertEquals(after.filter(_._2 > 0), BoundEmpty)
        } yield () }
      } yield ()
    })
  }

  for (mode <- semantic) {
    test(s"F5, $mode: equal scores are ordered by numeric sequence across a digit boundary, whether or not a hidden message precedes them") {
      def ordered(hidden: Boolean, at: Instant): IO[Vector[(Int, String, Double)]] = embeddedDatabase { database =>
        val store = PostgresAdapter.chatStore(database, embeddedIndex)
        withEmbeddedAt(database, store, store, embeddedIndex, othersDirectAllowed = true, None,
          CandidatePolicy.candidatesPerLeg, at) { e => for {
          _ <- e.world.attach(Alice, "pi:a1", "api")
          _ <- e.world.attach(Bob, "pi:b1", "reviewer")
          _ <- e.world.attach(Carol, "pi:c1", "worker")
          _ <- (1 to 7).toVector.traverse_(i => e.world.post(Bob, "pi:b1", s"filler $i"))
          _ <- IO.whenA(hidden)(e.world.post(Bob, "pi:b1", "kestrel alpha", to = Vector("carol/worker")).void)
          _ <- e.world.post(Carol, "pi:c1", "kestrel alpha")
          _ <- e.world.post(Bob, "pi:b1", "alpha kestrel")
          _ <- e.world.post(Carol, "pi:c1", "kestrel alpha!")
          _ <- e.drain
          page <- e.world.find(Alice, "kestrel alpha", mode, room = Some(MainRoom))
        } yield page.hits.filter(_.message.body.contains("kestrel")).map(hit => (hit.message.seq, hit.message.body, hit.score)) }
      }
      run(for {
        at <- start
        without <- ordered(hidden = false, at)
        present <- ordered(hidden = true, at)
        // Semantic: the three have one distance. Hybrid: its reciprocal ranks part ties by the same order, so the hidden
        // message must leave every rank, and so every score, as it is.
        _ = if (mode == RetrievalMode.Semantic) assertEquals(without.map(_._3).distinct.size, 1, without)
        _ = assertEquals(without.map(hit => (hit._1, hit._2)), Vector(8 -> "kestrel alpha", 9 -> "alpha kestrel", 10 -> "kestrel alpha!"))
        _ = assertEquals(present.map(hit => (hit._1, hit._2)), Vector(9 -> "kestrel alpha", 10 -> "alpha kestrel", 11 -> "kestrel alpha!"))
        _ = assertEquals(present.map(_._3), without.map(_._3))
      } yield ())
    }
  }

  test("F10: a start refuses, naming the limit and the size it found, a retained message the configured chunk size cannot project") {
    run(embeddedDatabase { database =>
      val store = PostgresAdapter.chatStore(database, embeddedIndex)
      val roomy = limits.copy(bodyBytes = 1024 * 1024)
      val body = "a" * (4 * MessageProjection.MaxSourceChunks + 1)
      for {
        at <- start
        first <- World.create(store, store, roomy, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, at)
        _ <- first.attach(Alice, "pi:a1", "api")
        _ <- first.post(Alice, "pi:a1", body)
        smaller <- World.create(store, store, roomy, PostLimiter.Capacity, othersDirectAllowed = true,
          SearchSetup(None, CandidatePolicy.candidatesPerLeg, ProjectionPolicy(4)), at)
        refused <- smaller.search.reproject.attempt
        _ = assertEquals(refused.left.toOption.collect { case fault: ConfigFault => fault.message },
          Some(s"retrieval.maxChunkBytes: a retained message needs ${MessageProjection.MaxSourceChunks + 1} chunks, at most ${MessageProjection.MaxSourceChunks}"))
      } yield ()
    })
  }

  test("U13-01, U13-07: sources hidden from the caller and nearer to the query than every visible one, more than the ranking window, change no hit, score, total or pending") {
    val Window = 4
    val small = ponygirls.retrieval.postgres.WindowedIndex(SearchIndex.Namespace, Some(RetrievalProfile(ScriptedEmbedding.space, Projection.id)),
      ponygirls.auth.IndexingService.Blabber, IndexingPolicy.defaults, Window)
    run(PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(small)).use { database =>
      val store = PostgresAdapter.chatStore(database, small)
      withEmbedded(database, store, store, small, othersDirectAllowed = true, None, Window) { e =>
        val observe: IO[Vector[SearchPage]] = (for {
          mode <- semantic
          room <- Vector(None, Some(MainRoom))
          direct <- Vector(None, Some(false))
        } yield e.world.find(Alice, "kestrel", mode, room = room, direct = direct)).sequence
        // The query's own vector: nearer to it than any visible body, which holds other words too.
        val nearest = Vector("kestrel", "Kestrel", "KESTREL", "kestrel.", "kestrel!", "kestrel?")
        for {
          _ <- Vector(MainRoom, "elsewhere").traverse_(room => e.world.attach(Bob, "pi:b1", "reviewer", room = room) *> e.world.attach(Carol, "pi:c1", "worker", room = room))
          _ <- e.world.attach(Alice, "pi:a1", "api")
          _ <- Vector("harbour kestrel notes", "kestrel harbour plan", "harbour list kestrel").traverse_(body => e.world.post(Bob, "pi:b1", body))
          _ <- e.drain
          before <- observe
          _ = assertEquals(before.map(page => (page.hits.size, page.total, page.pending)).distinct, Vector((3, 3L, 0L)))
          // Twelve hidden sources: direct messages between bob and carol in alice's room, and room messages of a room alice is no member of.
          _ <- nearest.traverse_(body => e.world.post(Bob, "pi:b1", body, to = Vector("carol/worker")))
          _ <- nearest.traverse_(body => e.world.post(Bob, "pi:b1", body, room = "elsewhere"))
          pending <- observe
          _ = assertEquals(pending, before)
          completed <- e.drain
          _ = assertEquals(completed, 12)
          chunks <- held(e.database)
          _ = assertEquals(chunks("pony_retrieval_chunks"), 15L)
          after <- observe
          _ = assertEquals(after, before)
          // The hidden ones rank first for a caller that may see them: selected before authorisation, they would have filled the window.
          carol <- e.world.find(Carol, "kestrel", RetrievalMode.Semantic, room = Some(MainRoom))
          _ = assertEquals((carol.hits.size, carol.hits.forall(hit => nearest.contains(hit.message.body))), (Window, true))
        } yield ()
      }
    })
  }

  test("U13-02: with the worker's request holding the endpoint's only document slot, a query is served through its own admission") {
    run(embeddedDatabase { database => for {
      transport <- ScriptedTransport.create(temp)
      queries <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      documents <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      plain = PostgresAdapter.chatStore(database, embeddedIndex)
      _ <- withEmbedded(database, plain, plain, embeddedIndex, othersDirectAllowed = true,
        Some(EmbeddingClients(queries, documents)), CandidatePolicy.candidatesPerLeg) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.post(Alice, "pi:a1", "harbour kestrel")
        gate <- transport.hold
        working <- e.worker.once.start
        arrived <- transport.arrival
        _ = assertEquals(arrived, List(ScriptedTransport.DocumentPrefix + "harbour kestrel"))
        page <- e.world.find(Alice, "kestrel", RetrievalMode.Semantic)
        _ = assertEquals((page.hits, page.total, page.pending), (Vector.empty, 0L, 1L))
        query <- transport.arrival
        _ = assertEquals(query, List(ScriptedTransport.QueryPrefix + "kestrel"))
        // The control: one admission for both kinds of work, where the held document request takes the only slot.
        at <- e.world.time.now
        shared <- World.create(plain, plain, limits, PostLimiter.Capacity, othersDirectAllowed = true,
          SearchSetup(Some(documents), CandidatePolicy.candidatesPerLeg, Projection), at)
        refused <- expectFault(shared.find(Alice, "kestrel", RetrievalMode.Semantic), FaultCode.Unavailable)
        _ = assertEquals(refused.message, "query embedding failed")
        _ <- transport.release(gate)
        worked <- working.joinWithNever
        _ = assertEquals(worked, true)
        found <- e.world.find(Alice, "kestrel", RetrievalMode.Semantic)
        _ = assertEquals((found.total, found.pending), (1L, 0L))
      } yield () }
    } yield () })
  }

  embedded("U13-04: after the wait for the query vector the caller is checked again in the transaction that reads the page; a revoked credential is unauthorized, a demoted administrator reads no others' direct messages") { e =>
    val revoked = new AtomicBoolean(false)
    val demoted = new AtomicBoolean(false)
    val alice: Caller = Alice.copy(check = (caller, _) => if (revoked.get) throw Fault.unauthorized else caller)
    val root: Caller = Root.copy(check = (caller, _) => if (demoted.get) caller.copy(accountAdministrator = false) else caller)
    for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.attach(Bob, "pi:b1", "reviewer")
      _ <- e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "harbour between bob and carol", to = Vector("carol/worker"))
      _ <- e.world.post(Alice, "pi:a1", "harbour of alice")
      _ <- e.drain
      before <- e.world.find(root, "harbour", RetrievalMode.Semantic, room = Some(MainRoom), othersDirect = true)
      _ = assertEquals(before.total, 2L)
      _ = e.embedding.beforeQuery.set(IO(demoted.set(true)))
      _ <- expectFault(e.world.find(root, "harbour", RetrievalMode.Semantic, room = Some(MainRoom), othersDirect = true), FaultCode.NotFound)
      _ = demoted.set(false)
      // A member that loses the role: its own rooms, without others' direct messages.
      _ <- e.world.attach(RootToken, "pi:r1", "watcher")
      _ <- expectFault(e.world.find(root, "harbour", RetrievalMode.Semantic, othersDirect = true), FaultCode.Forbidden)
      _ = e.embedding.beforeQuery.set(IO(revoked.set(true)))
      _ <- expectFault(e.world.find(alice, "harbour", RetrievalMode.Hybrid), FaultCode.Unauthorized)
      _ = e.embedding.beforeQuery.set(IO.unit)
    } yield ()
  }

  test("U13-06: the library refuses one chunk more than the bound the configuration's check uses") {
    run(embeddedDatabase(database => database.transaction { c =>
      val chunks = (0 to blabber.retrieval.MessageProjection.MaxSourceChunks).map(i => InputChunk(i.toString, "x", ChunkProvenance("body", None, Some(i), Some(i + 1)))).toList
      val refused = intercept[RetrievalError](embeddedIndex.put(c, SourceProjection("bound/1", "v", chunks, Vector.empty, Set("r:bound"), true, false, None)))
      assertEquals(refused.code, "invalid")
    }))
  }

  test("U13-01: a semantic and a hybrid query choose no path by a count of the namespace and walk no approximate index") {
    run(embeddedDatabase { database =>
      val statements = new ConcurrentLinkedQueue[String]
      /** The connection of a transaction, recording the text of every statement it prepares. */
      def recording(connection: java.sql.Connection): java.sql.Connection = java.lang.reflect.Proxy.newProxyInstance(classOf[java.sql.Connection].getClassLoader,
        Array[Class[?]](classOf[java.sql.Connection]), (_, method, arguments) => {
          if (method.getName == "prepareStatement" || method.getName == "createStatement") Option(arguments).flatMap(_.headOption).foreach(sql => statements.add(sql.toString))
          try method.invoke(connection, Option(arguments).getOrElse(Array.empty[AnyRef])*) catch { case failed: java.lang.reflect.InvocationTargetException => throw failed.getCause }
        }).asInstanceOf[java.sql.Connection]
      val store: ChatStore = new ChatStore {
        def transaction[A](work: ChatTransaction => A): IO[A] = database.transaction(connection => work(PostgresAdapter.on(database, recording(connection), embeddedIndex)))
        def read[A](work: ChatReads => A): IO[A] = transaction(work)
        def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
      }
      withEmbedded(database, store, store, embeddedIndex, othersDirectAllowed = true, None,
        CandidatePolicy.candidatesPerLeg) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.post(Alice, "pi:a1", "harbour kestrel")
        _ <- e.drain
        _ = statements.clear()
        found <- Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse(mode => e.world.find(Alice, "kestrel", mode))
        _ = assertEquals(found.map(_.total), Vector(1L, 1L))
        recorded = statements.asScala.toVector
        _ = assert(recorded.exists(_.contains("pony_retrieval_chunks")), "the index was asked through the recorded connection")
        _ = assertEquals(recorded.filter(sql => sql.contains("hnsw") || sql.contains(") bounded")), Vector.empty)
      } yield () }
    })
  }
}
