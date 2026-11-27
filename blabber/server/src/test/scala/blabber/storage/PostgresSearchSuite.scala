package blabber.storage

import blabber.application.{Found, PostLimiter, SearchPage}
import blabber.domain.*
import blabber.retrieval.{IndexingPreferences, SearchIndex}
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
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{IndexingEvent, IndexingWorker, PostgresRetrieval}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.chaining.*

/** Search on PostgreSQL with the shared library's tables: the modes that need an embedding endpoint (a scripted one),
  * its worker, the transactions of a post, a sweep and a search, and what the tables hold. */
final class PostgresSearchSuite extends ChatSuite {
  /** The index with the scripted endpoint's profile. */
  private val embeddedIndex: PostgresRetrieval = SearchIndex.create(Projection, Some(ScriptedEmbedding.space))
  private val BatchSize = 4
  private val LeaseSeconds = 120
  private val PollInterval = 500.millis

  /** A world whose index has the scripted endpoint's profile, the endpoint, and the library's worker on the world's clock. */
  private final class Embedded(val world: World, val database: JdbcDatabase, val embedding: ScriptedEmbedding, val worker: IndexingWorker,
    val events: ConcurrentLinkedQueue[IndexingEvent]) {
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
  }
  private def withEmbedded[A](database: JdbcDatabase, store: ChatStore, preferences: IndexingPreferences, othersDirectAllowed: Boolean)(body: Embedded => IO[A]): IO[A] = {
    val embedding = new ScriptedEmbedding
    World.create(store, store, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(preferences, Some(embedding.client))).flatMap { world =>
      val events = new ConcurrentLinkedQueue[IndexingEvent]
      val worker = SearchIndex.worker(embeddedIndex, database, embedding.client, BatchSize, LeaseSeconds, PollInterval, world.time.now, event => IO(events.add(event)).void)
      body(new Embedded(world, database, embedding, worker, events))
    }
  }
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

  semantic.foreach { mode =>
    embedded(s"$mode: before the worker every caller finds nothing and pending counts only what it may see; after it, what history shows it") { e => for {
      _ <- SearchScenario.build(e.world, hidden = true)
      rows = SearchScenario.table(othersDirectAllowed = true).collect { case row @ Row(_, _, _, _, _, _, _, Right(words)) => row -> words }
      before <- rows.traverse((row, _) => SearchScenario.ask(e.world, row, Common, mode))
      _ = rows.zip(before).foreach { case ((row, words), answer) =>
        val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
        assertEquals((page.hits, page.total, page.pending), (Vector.empty, 0L, words.size.toLong), row.label)
      }
      // Six Chat messages, each one source; the System message is not indexed.
      completed <- e.drain
      _ = assertEquals(completed, 6)
      _ <- SearchScenario.table(othersDirectAllowed = true).traverse_ { row =>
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
    } yield () }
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
    def both(hidden: Boolean): IO[(Vector[Either[(FaultCode, String), SearchPage]], Vector[Either[(FaultCode, String), SearchPage]])] =
      fresh(IndexingPreferences.configured(defaultEnabled = true), othersDirectAllowed = true) { e =>
        SearchScenario.build(e.world, hidden) *> (observed(e), e.drain *> observed(e)).tupled
      }
    run(for {
      without <- both(hidden = false)
      present <- both(hidden = true)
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
        val worker = SearchIndex.worker(PostgresAdapter.index, database, embedding.client, BatchSize, LeaseSeconds, PollInterval, world.time.now, _ => IO.unit)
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

  test("the endpoint never receives a message of a sender whose answer is off; turning it on sends exactly those, off purges their vectors") {
    run(TestPreferences.create(initial = true).flatMap { preferences =>
      fresh(preferences, othersDirectAllowed = true) { e => for {
        _ <- preferences.set("bob", false)
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.post(Bob, "pi:b1", "harbour secret of bob")
        _ <- e.world.post(Bob, "pi:b1", "harbour direct secret of bob", to = Vector("alice/api"))
        _ <- e.world.post(Alice, "pi:a1", "harbour of alice")
        _ <- e.drain
        _ = assertEquals(e.embedding.sent, Vector("harbour of alice"))
        hidden <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
        _ = assertEquals((SearchScenario.words(hidden), hidden.pending), (Vector("of"), 0L))
        _ <- e.world.search.follow.background.surround(for {
          _ <- preferences.set("bob", true)
          _ <- eventually("bob's messages are projected")(e.world.find(Alice, "harbour").map(_.total == 3L))
          _ <- e.drain
          _ = assertEquals(e.embedding.sent.toSet, Set("harbour of alice", "harbour secret of bob", "harbour direct secret of bob"))
          on <- e.world.find(Alice, "harbour", RetrievalMode.Semantic)
          _ = assertEquals((on.total, on.pending), (3L, 0L))
          _ <- preferences.set("bob", false)
          _ <- eventually("bob's messages are purged")(held(e.database).map(_("pony_retrieval_sources") == 1L))
        } yield ())
        off <- e.world.find(Alice, "harbour", RetrievalMode.Hybrid)
        _ = assertEquals(off.hits.map(_.message.actor), Vector("alice"))
        named <- Vector(1, 2).flatTraverse(seq => mentioning(e.database, encoded(SearchSource.id(MainRoom, seq))))
        _ = assertEquals(named, Vector.empty)
      } yield () }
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
        first <- World.create(new PostgresChatStore(database, PostgresAdapter.index), database.background.pipe(PostgresAdapter.chatStore), limits, PostLimiter.Capacity,
          othersDirectAllowed = true, SearchSetup(off, None))
        _ <- first.attach(Alice, "pi:a1", "api")
        _ <- first.attach(Bob, "pi:b1", "reviewer")
        _ <- first.post(Alice, "pi:a1", "harbour first run")
        _ <- first.post(Bob, "pi:b1", "harbour first run for alice", to = Vector("alice/api"))
        _ <- first.attach(Bob, "pi:b1", "reviewer", topic = Some("harbour topic"))
        before <- held(database)
        _ = assertEquals(before("pony_retrieval_sources"), 0L)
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
}
