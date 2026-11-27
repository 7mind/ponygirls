package blabber.storage

import blabber.application.{EmbeddingWorker, Found, PostLimiter, SearchPage}
import blabber.domain.*
import blabber.retrieval.{EmbeddingClients, IndexingPreferences, SearchIndex}
import blabber.support.*
import blabber.support.Fixtures.*
import blabber.support.SearchScenario.*
import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.retrieval.*
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.retrieval.postgres.{IndexingEvent, PostgresRetrieval}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.chaining.*

/** Search on PostgreSQL with the shared library's tables: the modes that need an embedding endpoint (a scripted one),
  * its worker, the transactions of a post, a sweep and a search, and what the tables hold. */
final class PostgresSearchSuite extends ChatSuite {
  /** The index with the scripted endpoint's profile and the production ranking window. */
  private val embeddedIndex: PostgresRetrieval = SearchIndex.create(Projection, Some(ScriptedEmbedding.space), CandidatePolicy.candidatesPerLeg)
  private val BatchSize = 4
  private val LeaseSeconds = 120
  private val PollInterval = 500.millis
  /** The service's clock starts at the time of the run: the library judges a claim's expiry by the real clock, the
    * service its searches by its own, so that no case depends on the date it runs on. */
  private def start: IO[Instant] = IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))

  /** A world whose index has the scripted endpoint's profile, the endpoint, and the worker on the world's clock. */
  private final class Embedded(val world: World, val database: JdbcDatabase, val embedding: ScriptedEmbedding, val worker: EmbeddingWorker,
    val events: ConcurrentLinkedQueue[IndexingEvent]) {
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
  }
  /** `queries`, `documents`: the clients of the two admissions; the direct scripted client for both when absent. */
  private def withEmbedded[A](database: JdbcDatabase, store: ChatStore, background: ChatStore, index: PostgresRetrieval, preferences: IndexingPreferences,
    othersDirectAllowed: Boolean, clients: Option[blabber.retrieval.EmbeddingClients], candidatesPerLeg: Int)(body: Embedded => IO[A]): IO[A] =
    start.flatMap(at => withEmbeddedAt(database, store, background, index, preferences, othersDirectAllowed, clients, candidatesPerLeg, at)(body))
  /** `at`: the start of the service's clock. */
  private def withEmbeddedAt[A](database: JdbcDatabase, store: ChatStore, background: ChatStore, index: PostgresRetrieval, preferences: IndexingPreferences,
    othersDirectAllowed: Boolean, clients: Option[blabber.retrieval.EmbeddingClients], candidatesPerLeg: Int, at: Instant)(body: Embedded => IO[A]): IO[A] = {
    val embedding = new ScriptedEmbedding
    val queries = clients.fold(embedding.client)(_.queries)
    val documents = clients.fold(embedding.client)(_.documents)
    World.create(store, background, limits, PostLimiter.Capacity, othersDirectAllowed,
      SearchSetup(preferences, Some(queries), candidatesPerLeg, Projection), at).flatMap { world =>
      val events = new ConcurrentLinkedQueue[IndexingEvent]
      val worker = new EmbeddingWorker(index, database, documents, preferences, BatchSize, LeaseSeconds, PollInterval, world.time, event => IO(events.add(event)).void)
      body(new Embedded(world, database, embedding, worker, events))
    }
  }
  private def withEmbedded[A](database: JdbcDatabase, store: ChatStore, preferences: IndexingPreferences, othersDirectAllowed: Boolean)(body: Embedded => IO[A]): IO[A] =
    withEmbedded(database, store, store, embeddedIndex, preferences, othersDirectAllowed, None, CandidatePolicy.candidatesPerLeg)(body)
  private def embeddedDatabase[A](body: JdbcDatabase => IO[A]): IO[A] =
    PostgresAdapter.database(PostgresAdapter.config).evalTap(SearchIndex.initialize(_, embeddedIndex)).use(body)
  private def fresh[A](preferences: IndexingPreferences, othersDirectAllowed: Boolean)(body: Embedded => IO[A]): IO[A] =
    embeddedDatabase(database => withEmbedded(database, new PostgresChatStore(database, embeddedIndex), preferences, othersDirectAllowed)(body))
  private def embedded(name: String, preferences: IndexingPreferences = IndexingPreferences.configured(defaultEnabled = true))(body: Embedded => IO[Unit]): Unit =
    test(name)(run(fresh(preferences, othersDirectAllowed = true)(body)))

  /** Rows of the namespace in every table of the library that has a namespace column, but its registered profiles. */
  private def held(database: JdbcDatabase): IO[Map[String, Long]] = database.transaction { c =>
    val tables = rows(c, """SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind='r'
      AND c.relname LIKE 'pony\_retrieval\_%' AND c.relname<>'pony_retrieval_profiles' AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attname='namespace' AND NOT a.attisdropped)""")(_.getString(1))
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
      run(fresh(IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed)(e => for {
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
        val store = new PostgresChatStore(database, embeddedIndex)
        withEmbeddedAt(database, store, store, embeddedIndex, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true, None,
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

  test("a message is searchable from the commit that stores it and not before; a post that rolls back leaves no row in any table of the index") {
    run(embeddedDatabase { database =>
      val plain = new PostgresChatStore(database, embeddedIndex)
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
      }
      withEmbedded(database, store, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ = failing.set(true)
        lost <- e.world.post(Alice, "pi:a1", "harbour lost").attempt
        _ = assert(lost.isLeft)
        _ = failing.set(false)
        nothing <- held(database)
        _ = assertEquals(nothing.filter(_._2 > 0), Map.empty[String, Long])
        _ <- e.world.post(Alice, "pi:a1", "harbour kept")
        _ = assertEquals(seenInside.get, Some(0L))
        after <- plain.transaction(_.searchIndex(query, None))
        _ = assertEquals(after.hits.map(_.id), List(SearchSource.id(MainRoom, 1)))
        stored <- held(database)
        _ = assertEquals((stored("pony_retrieval_sources"), stored("pony_retrieval_jobs")), (1L, 1L))
      } yield () }
    })
  }

  embedded("retention purges an embedded message from every table of the index: no row of the namespace is left and none names it") { e => for {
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
    _ = assertEquals(after.filter(_._2 > 0), Map.empty[String, Long])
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
      Some(now.plusMillis(ponygirls.retrieval.postgres.PostgresRetrieval.RetryBase.toMillis)), "model-http")))
    _ = assert(!e.events.asScala.exists(_.line.contains("harbour")))
    _ = e.embedding.failDocuments.set(false)
    early <- e.worker.once
    _ = assertEquals(early, false)
    pending <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
    _ = assertEquals((pending.total, pending.pending), (0L, 1L))
    _ <- e.world.time.advance(ponygirls.retrieval.postgres.PostgresRetrieval.RetryBase - 1.milli)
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
        val worker = new EmbeddingWorker(PostgresAdapter.index, database, embedding.client, IndexingPreferences.configured(defaultEnabled = true), BatchSize, LeaseSeconds,
          PollInterval, world.time, _ => IO.unit)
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
      val plain = new PostgresChatStore(database, embeddedIndex)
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
      }
      withEmbedded(database, store, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true) { e => for {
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
  test("the projection at start applies the current answers and the current profile to every retained message") {
    run(embeddedDatabase { database =>
      val off = IndexingPreferences.configured(defaultEnabled = false)
      for {
        // A first run whose every answer is off and which has no endpoint: nothing is indexed.
        at <- start
        first <- World.create(new PostgresChatStore(database, PostgresAdapter.index), database.background.pipe(PostgresAdapter.chatStore), limits, PostLimiter.Capacity,
          othersDirectAllowed = true, SearchSetup(off, None, CandidatePolicy.candidatesPerLeg, Projection), at)
        _ <- first.attach(Alice, "pi:a1", "api")
        _ <- first.attach(Bob, "pi:b1", "reviewer")
        _ <- first.post(Alice, "pi:a1", "harbour first run")
        _ <- first.post(Bob, "pi:b1", "harbour first run for alice", to = Vector("alice/api"))
        _ <- first.attach(Bob, "pi:b1", "reviewer", topic = Some("harbour topic"))
        // Projected, none eligible: nobody finds them.
        before <- first.find(Alice, "harbour")
        _ = assertEquals(before.total, 0L)
        // The next start: every answer on, and an endpoint, whose profile the start registered.
        _ <- withEmbedded(database, new PostgresChatStore(database, embeddedIndex), IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true) { e => for {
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
      assertEquals(rows(c, "SELECT string_agg(version::text, ',' ORDER BY version) FROM pony_retrieval_migrations")(_.getString(1)), Vector("1,2,3"))
      assertEquals(rows(c, "SELECT (extowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user))::text FROM pg_extension WHERE extname='vector'")(_.getString(1)), Vector("true"))
      // Blabber's own ledger and the library's, in one database.
      assertEquals(rows(c, "SELECT count(*)::text FROM ponygirls_runtime_migrations WHERE namespace='blabber'")(_.getString(1)), Vector("1"))
    }))
  }

  /** A store whose transactions that apply a change of bob's answer to the main room (their read of his messages there)
    * fail once while `failing` is set, and wait while `holding` holds a pair of gates (the first completed when the read
    * is held, the second releasing it). */
  private final class PassGate(underlying: ChatStore) extends ChatStore {
    val failing = new AtomicBoolean(false)
    val holding = new AtomicReference(Option.empty[(Deferred[IO, Unit], Deferred[IO, Unit])])
    def transaction[A](work: ChatTransaction => A): IO[A] = underlying.transaction(transaction => work(new ForwardingTransaction(transaction) {
      override def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] = {
        if (room == MainRoom && sender.contains("bob")) {
          if (failing.getAndSet(false)) throw new IllegalStateException("synthetic failure of a room's update")
          holding.getAndSet(None).foreach { (held, release) => (held.complete(()) *> release.get).unsafeRunSync() }
        }
        super.chatMessages(room, sender, after, limit)
      }
    }))
  }
  private def held(e: Embedded, gate: PassGate): IO[Deferred[IO, Unit]] = for {
    held <- Deferred[IO, Unit]
    release <- Deferred[IO, Unit]
    _ <- IO(gate.holding.set(Some(held -> release)))
  } yield release
  /** Bob and alice in the main room and in `second`, alice alone in `quiet`; each posts; everything embedded. */
  private def twoRooms(e: Embedded): IO[Unit] = for {
    _ <- Vector(MainRoom, "second").traverse_(room => e.world.attach(Alice, "pi:a1", "api", room = room) *> e.world.attach(Bob, "pi:b1", "reviewer", room = room))
    _ <- e.world.attach(Alice, "pi:a1", "api", room = "quiet")
    _ <- Vector(MainRoom, "second").traverse_(room => e.world.post(Bob, "pi:b1", s"harbour of bob in $room", room = room) *>
      e.world.post(Alice, "pi:a1", s"harbour of alice in $room", room = room))
    _ <- e.world.post(Alice, "pi:a1", "harbour of alice in quiet", room = "quiet")
    _ <- e.drain
  } yield ()

  test("R48: while a pause is applied room by room, a scope with a room not yet applied answers R44, the worker sends nothing of the sender; then nobody finds or counts its messages and what was indexed stays") {
    run(embeddedDatabase { database =>
      val plain = new PostgresChatStore(database, embeddedIndex)
      val gate = new PassGate(plain)
      TestPreferences.create(initial = true).flatMap { preferences =>
        withEmbedded(database, plain, gate, embeddedIndex, preferences, othersDirectAllowed = true, None, CandidatePolicy.candidatesPerLeg) { e => for {
          _ <- twoRooms(e)
          _ <- e.world.post(Bob, "pi:b1", "harbour not embedded yet of bob")
          stored <- held(e.database)
          sent = e.embedding.sent
          released <- held(e, gate)
          heldSignal = gate.holding.get.map(_._1).get
          // The held read blocks a JDBC thread: whatever happens here releases it before the follower is cancelled.
          _ <- e.world.search.follow.background.surround((for {
            _ <- preferences.set("bob", false)
            _ <- heldSignal.get
            // The pass holds the main room: neither it nor `second`, which it has not reached, may be searched.
            changing <- Vector(e.world.find(Alice, "harbour"), e.world.find(Alice, "harbour", room = Some("second")),
              e.world.find(Alice, "harbour", RetrievalMode.Semantic, room = Some(MainRoom)), e.world.find(Root, "harbour", room = Some("second"), othersDirect = true))
              .traverse(expectFault(_, FaultCode.Unavailable))
            _ = assertEquals(changing.map(fault => (fault.message, fault.retryAfterSeconds)).distinct, Vector(("what this search may see is changing; retry", Some(1L))))
            quiet <- e.world.find(Alice, "harbour", RetrievalMode.Semantic, room = Some("quiet"))
            _ = assertEquals(quiet.total, 1L)
            // Bob's pending source is still eligible in the index; its request is refused where it would reach the endpoint.
            worked <- e.worker.once.attempt
            _ = assert(worked.isLeft)
            _ = assertEquals(e.embedding.sent, sent)
            _ = assertEquals(e.events.asScala.toVector.map { case IndexingEvent.AttemptFailed(_, source, _, _, code) => (source, code); case other => fail(other.line) },
              Vector((SearchSource.id(MainRoom, 3), EmbeddingWorker.Paused)))
            _ <- released.complete(())
            applied <- e.world.reported
            _ = assertEquals(applied, "search preference applied account=bob")
          } yield ()).guarantee(released.complete(()).void))
          paused <- Vector(e.world.find(Alice, "harbour"), e.world.find(Alice, "harbour", RetrievalMode.Semantic), e.world.find(Alice, "harbour", RetrievalMode.Hybrid),
            e.world.find(Root, "harbour", room = Some(MainRoom), othersDirect = true)).sequence
          _ = assertEquals(paused.map(page => (page.total, page.pending, page.hits.map(_.message.actor).distinct)),
            Vector((3L, 0L, Vector("alice")), (3L, 0L, Vector("alice")), (3L, 0L, Vector("alice")), (1L, 0L, Vector("alice"))))
          kept <- held(e.database)
          _ = assertEquals(kept, stored)
        } yield () }
      }
    })
  }

  test("R48: a failed application of a pause keeps the rooms it did not apply answering R44, is reported without message text, and is retried on the service's clock") {
    run(embeddedDatabase { database =>
      val plain = new PostgresChatStore(database, embeddedIndex)
      val gate = new PassGate(plain)
      TestPreferences.create(initial = true).flatMap { preferences =>
        withEmbedded(database, plain, gate, embeddedIndex, preferences, othersDirectAllowed = true, None, CandidatePolicy.candidatesPerLeg) { e => for {
          _ <- twoRooms(e)
          _ <- e.world.search.follow.background.surround(for {
            _ <- IO(gate.failing.set(true))
            _ <- preferences.set("bob", false)
            failed <- e.world.reported
            _ = assertEquals(failed, "search preference failed account=bob error=IllegalStateException")
            _ <- expectFault(e.world.find(Alice, "harbour", room = Some(MainRoom)), FaultCode.Unavailable)
            _ <- e.world.time.sleeping(1)
            _ <- e.world.time.advance(blabber.application.SearchService.ReindexRetry - 1.milli)
            stillChanging <- expectFault(e.world.find(Alice, "harbour"), FaultCode.Unavailable)
            _ = assertEquals(stillChanging.retryAfterSeconds, Some(1L))
            _ <- e.world.time.advance(1.milli)
            applied <- e.world.reported
            _ = assertEquals(applied, "search preference applied account=bob")
          } yield ())
          paused <- e.world.find(Alice, "harbour")
          _ = assertEquals((paused.total, paused.hits.map(_.message.actor).distinct), (3L, Vector("alice")))
        } yield () }
      }
    })
  }

  test("R48: a document request queued behind the endpoint's only slot when its sender is answered off is never sent") {
    run(embeddedDatabase { database => for {
      transport <- ScriptedTransport.create
      preferences <- TestPreferences.create(initial = true)
      queuedSignals <- Queue.unbounded[IO, EmbeddingPurpose]
      telemetry = new EmbeddingTelemetry {
        def queued(purpose: EmbeddingPurpose): IO[Unit] = queuedSignals.offer(purpose)
        def started(purpose: EmbeddingPurpose): IO[Unit] = IO.unit
        def finished(purpose: EmbeddingPurpose, outcome: ModelOutcome): IO[Unit] = IO.unit
      }
      documents <- transport.embeddingClient(1, 1, telemetry)
      queries <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      plain = new PostgresChatStore(database, embeddedIndex)
      _ <- withEmbedded(database, plain, plain, embeddedIndex, preferences, othersDirectAllowed = true, Some(EmbeddingClients(queries, documents)),
        CandidatePolicy.candidatesPerLeg) { e => for {
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.post(Bob, "pi:b1", "harbour of bob")
        gate <- transport.hold
        // Another document request holds the only running slot at the transport.
        filler <- documents.documents(List("filler")).start
        _ <- queuedSignals.take
        _ <- transport.arrival
        working <- e.worker.once.attempt.start
        _ <- queuedSignals.take
        // Bob's request waits in the client's queue; bob is answered off, and nothing has applied it to the index yet.
        _ <- preferences.set("bob", false)
        _ <- transport.release(gate)
        _ <- filler.joinWithNever
        outcome <- working.joinWithNever
        _ = assert(outcome.isLeft)
        _ = assertEquals(transport.received.asScala.toVector, Vector(ScriptedTransport.DocumentPrefix + "filler"))
        _ = assertEquals(e.events.asScala.toVector.collect { case IndexingEvent.AttemptFailed(_, source, _, _, code) => (source, code) },
          Vector((SearchSource.id(MainRoom, 1), EmbeddingWorker.Paused)))
      } yield () }
    } yield () })
  }

  test("R48: a pause keeps what was indexed; resuming sends no unchanged text again and embeds what was posted meanwhile; retention purges regardless") {
    run(TestPreferences.create(initial = true).flatMap { preferences =>
      fresh(preferences, othersDirectAllowed = true) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.post(Bob, "pi:b1", "harbour kept of bob")
        _ <- e.world.post(Alice, "pi:a1", "harbour of alice")
        _ <- e.drain
        _ = assertEquals(e.embedding.sent.toSet, Set("harbour kept of bob", "harbour of alice"))
        stored <- held(e.database)
        _ <- e.world.search.follow.background.surround(for {
          _ <- preferences.set("bob", false)
          _ <- e.world.reported
          kept <- held(e.database)
          _ = assertEquals(kept, stored)
          paused <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
          _ = assertEquals((paused.total, paused.pending, paused.hits.map(_.message.actor)), (1L, 0L, Vector("alice")))
          _ <- e.world.post(Bob, "pi:b1", "harbour while paused of bob")
          idle <- e.drain
          _ = assertEquals((idle, e.embedding.sent.size), (0, 2))
          _ <- preferences.set("bob", true)
          _ <- e.world.reported
          resumed <- e.drain
          _ = assertEquals((resumed, e.embedding.sent.drop(2)), (1, Vector("harbour while paused of bob")))
          on <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
          _ = assertEquals((on.total, on.pending, on.hits.count(_.message.actor == "bob")), (3L, 0L, 2))
          _ <- preferences.set("bob", false)
          _ <- e.world.reported
        } yield ())
        _ <- e.world.time.advance(RetentionDays.days + 1.milli)
        swept <- e.world.service.sweep
        _ = assertEquals(swept.messages, 3)
        after <- held(e.database)
        _ = assertEquals(after.filter(_._2 > 0), Map.empty[String, Long])
      } yield () }
    })
  }

  test("U13-01, U13-07: sources hidden from the caller and nearer to the query than every visible one, more than the ranking window, change no hit, score, total or pending") {
    val Window = 4
    val small = SearchIndex.create(Projection, Some(ScriptedEmbedding.space), Window)
    run(PostgresAdapter.database(PostgresAdapter.config).evalTap(SearchIndex.initialize(_, small)).use { database =>
      val store = new PostgresChatStore(database, small)
      withEmbedded(database, store, store, small, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true, None, Window) { e =>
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
      transport <- ScriptedTransport.create
      queries <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      documents <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      plain = new PostgresChatStore(database, embeddedIndex)
      _ <- withEmbedded(database, plain, plain, embeddedIndex, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true,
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
          SearchSetup(IndexingPreferences.configured(defaultEnabled = true), Some(documents), CandidatePolicy.candidatesPerLeg, Projection), at)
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

  embedded("U13-04: after the wait for the query vector the caller is checked again; a revoked credential is unauthorized, a demoted administrator reads no others' direct messages") { e =>
    val revoked = new AtomicBoolean(false)
    val demoted = new AtomicBoolean(false)
    val alice: IO[Caller] = IO(if (revoked.get) throw Fault.unauthorized else Alice)
    val root: IO[Caller] = IO(if (demoted.get) Root.copy(accountAdministrator = false) else Root)
    for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.attach(Bob, "pi:b1", "reviewer")
      _ <- e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "harbour between bob and carol", to = Vector("carol/worker"))
      _ <- e.world.post(Alice, "pi:a1", "harbour of alice")
      _ <- e.drain
      before <- e.world.find(Root, "harbour", RetrievalMode.Semantic, room = Some(MainRoom), othersDirect = true, standing = Some(root))
      _ = assertEquals(before.total, 2L)
      _ = e.embedding.beforeQuery.set(IO(demoted.set(true)))
      _ <- expectFault(e.world.find(Root, "harbour", RetrievalMode.Semantic, room = Some(MainRoom), othersDirect = true, standing = Some(root)), FaultCode.NotFound)
      _ = demoted.set(false)
      // A member that loses the role: its own rooms, without others' direct messages.
      _ <- e.world.attach(RootToken, "pi:r1", "watcher")
      _ <- expectFault(e.world.find(Root, "harbour", RetrievalMode.Semantic, othersDirect = true, standing = Some(root)), FaultCode.Forbidden)
      _ = e.embedding.beforeQuery.set(IO(revoked.set(true)))
      _ <- expectFault(e.world.find(Alice, "harbour", RetrievalMode.Hybrid, standing = Some(alice)), FaultCode.Unauthorized)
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
        def transaction[A](work: ChatTransaction => A): IO[A] = database.transaction(connection => work(PostgresChatStore.on(recording(connection), embeddedIndex)))
      }
      withEmbedded(database, store, store, embeddedIndex, IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true, None,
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
