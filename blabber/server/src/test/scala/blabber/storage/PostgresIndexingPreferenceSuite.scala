package blabber.storage

import blabber.application.{PostLimiter, SearchPage}
import blabber.domain.*
import blabber.retrieval.{EmbeddingClients, SearchIndex}
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreferenceSql, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.PostgresRetrieval
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The indexing preference per account (design 8.2, Q207, ruling R48) in the shared library's account-controlled form
  * (`IndexingService.Blabber`), as the account plane's `/indexing` changes it (`IndexingPreferenceSql`): what a pause
  * keeps, from when nobody finds or counts the paused account's messages, what never reaches the endpoint, what a resume
  * sends, that no answer depends on a hidden message, and that a change is one row that waits for no room and no other
  * account. */
final class PostgresIndexingPreferenceSuite extends ChatSuite {
  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  /** A person may opt out and in again (the shared policy members `allowOptIn`, `allowOptOut`). */
  private val Policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val index: PostgresRetrieval = PostgresBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), Policy)
  private val BatchSize = 4
  private val Modes = Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid)

  private final class Embedded(val world: World, val database: JdbcDatabase, val embedding: ScriptedEmbedding, val worker: IndexingWorker,
    val events: ConcurrentLinkedQueue[IndexingEvent], val hooks: HookedStore) {
    def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
    /** The account plane's change of `owner`'s own choice, in a transaction of its own. */
    def choose(owner: String, choice: IndexingChoice): IO[Unit] =
      database.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Blabber, Policy).setChoice(owner, choice)).void
  }
  /** A world on a database of its own; `documents`: the client the worker sends through (the scripted one by default). */
  private def embedded[A](documents: Option[EmbeddingClients])(body: Embedded => IO[A]): IO[A] =
    PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(index)).use { database =>
      IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS)).flatMap { at =>
        val embedding = new ScriptedEmbedding
        val store = new HookedStore(PostgresAdapter.chatStore(database, index))
        World.create(store, store, limits, PostLimiter.Capacity, othersDirectAllowed = true,
          SearchSetup(Some(documents.fold(embedding.client)(_.queries)), CandidatePolicy.candidatesPerLeg, Projection), at).flatMap { world =>
          val events = new ConcurrentLinkedQueue[IndexingEvent]
          val worker = SearchIndex.worker(PostgresAdapter.units(index, database), documents.fold(embedding.client)(_.documents), BatchSize, 120, 500.millis, world.time.now,
            event => IO(events.add(event)).void)
          body(new Embedded(world, database, embedding, worker, events, store))
        }
      }
    }
  private def check(name: String)(body: Embedded => IO[Unit]): Unit = test(name)(run(embedded(None)(body)))

  /** Rows of the namespace in every table of the library that has a namespace column, but its registered profiles and
    * its record of adopted manifests: a profile's row and an adoption's stay when every source is purged. */
  private def held(database: JdbcDatabase): IO[Map[String, Long]] = database.transaction { c =>
    val tables = rows(c, """SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relkind='r'
      AND c.relname LIKE 'pony\_retrieval\_%' AND c.relname NOT IN ('pony_retrieval_profiles', 'pony_retrieval_manifests') AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attname='namespace' AND NOT a.attisdropped)""")(_.getString(1))
    val namespace = Base64.getUrlEncoder.withoutPadding.encodeToString(SearchIndex.Namespace.getBytes(StandardCharsets.UTF_8))
    tables.map(table => table -> rows(c, s"SELECT count(*) FROM $table WHERE namespace=?", namespace)(_.getLong(1)).head).toMap
  }
  private def rows[A](c: Connection, sql: String, values: String*)(read: java.sql.ResultSet => A): Vector[A] = Using.resource(c.prepareStatement(sql)) { statement =>
    values.zipWithIndex.foreach((value, i) => statement.setString(i + 1, value))
    Using.resource(statement.executeQuery()) { result => val out = Vector.newBuilder[A]; while (result.next()) out += read(result); out.result() }
  }
  /** What `caller` gets for the query in every mode: the sequences found, the total and the pending count (no assertion
    * shows a message's text). */
  private def answers(world: World, caller: Caller, query: String, room: Option[String] = None, othersDirect: Boolean = false): IO[Vector[(Set[Int], Long, Long)]] =
    Modes.traverse(mode => world.find(caller, query, mode, room = room, othersDirect = othersDirect).map(page => (page.hits.map(_.message.seq).toSet, page.total, page.pending)))
  /** The texts the endpoint received, compared without printing them. */
  private def sentExactly(e: Embedded, expected: Set[String], what: String): Unit = assert(e.embedding.sent.toSet == expected, what)

  /** Alice and Carol in the room; Bob posts two room messages and one to Carol; Carol one room message. */
  private def scene(e: Embedded): IO[Unit] = for {
    _ <- e.world.attach(Alice, "pi:a1", "api")
    _ <- e.world.attach(Bob, "pi:b1", "reviewer")
    _ <- e.world.attach(Carol, "pi:c1", "worker")
    _ <- e.world.post(Bob, "pi:b1", "kestrel harbour plan")
    _ <- e.world.post(Bob, "pi:b1", "kestrel survey notes")
    _ <- e.world.post(Bob, "pi:b1", "kestrel for carol only", to = Vector("carol/worker"))
    _ <- e.world.post(Carol, "pi:c1", "kestrel from carol")
  } yield ()

  check("a pause keeps every row of the index, accepted vectors included; a resume finds again and sends no text again") { e =>
    for {
      _ <- scene(e)
      worked <- e.drain
      _ = assertEquals(worked, 4)
      before <- held(e.database)
      sent = e.embedding.sent
      _ <- e.choose("bob", IndexingChoice.Disable)
      paused <- held(e.database)
      _ = assertEquals(paused, before)
      _ = assert(before("pony_retrieval_accepted") > 0 && before("pony_retrieval_chunks") > 0, "accepted vectors and chunks exist")
      _ <- e.choose("bob", IndexingChoice.Enable)
      again <- e.drain
      _ = assertEquals(again, 0)
      _ = assert(e.embedding.sent == sent, "nothing sent again")
      found <- answers(e.world, Alice, "kestrel")
      // Bob's two room messages (1, 2) and Carol's (4); Bob's direct message to Carol (3) is not Alice's.
      _ = assertEquals(found.map(_._1), Vector.fill(3)(Set(1, 2, 4)))
    } yield ()
  }

  check("from the change on, nobody finds or counts the paused account's messages, in any mode, as a member, a party or an administrator; history still shows them") { e =>
    for {
      _ <- scene(e)
      // Bob's third room message is posted but not embedded yet: it counts as pending before the pause.
      _ <- e.drain
      _ <- e.world.post(Bob, "pi:b1", "kestrel not embedded yet")
      before <- answers(e.world, Alice, "kestrel")
      _ = assertEquals(before.map(a => (a._2, a._3)), Vector((4L, 0L), (3L, 1L), (3L, 1L)))
      _ <- e.choose("bob", IndexingChoice.Disable)
      alice <- answers(e.world, Alice, "kestrel")
      _ = assertEquals(alice, Vector.fill(3)((Set(4), 1L, 0L)))
      carol <- answers(e.world, CarolPerson, "kestrel")
      _ = assertEquals(carol.distinct, Vector((Set(4), 1L, 0L)))
      root <- answers(e.world, Root, "kestrel", room = Some(MainRoom), othersDirect = true)
      _ = assertEquals(root.distinct, Vector((Set(4), 1L, 0L)))
      bySender <- e.world.find(Root, "kestrel", room = Some(MainRoom), sender = Some("bob"), othersDirect = true)
      _ = assertEquals((bySender.hits.size, bySender.total), (0, 0L))
      shown <- e.world.history(Alice)
      _ = assertEquals(shown.count(_.actor == "bob"), 3)
      // A message the paused account posts now is not found either, and becomes findable with the resume.
      _ <- e.world.post(Bob, "pi:b1", "kestrel posted while paused")
      still <- answers(e.world, Alice, "kestrel")
      _ = assertEquals(still, alice)
      _ <- e.choose("bob", IndexingChoice.Inherit)
      lexical <- e.world.find(Alice, "kestrel")
      _ = assertEquals(lexical.total, 5L)
    } yield ()
  }

  check("no request to the endpoint carries a paused account's text: a message posted while paused, and nothing is embedded for it after the resume until the worker runs") { e =>
    for {
      _ <- scene(e)
      _ <- e.choose("bob", IndexingChoice.Disable)
      worked <- e.drain
      _ = sentExactly(e, Set("kestrel from carol"), "only Carol's message was sent")
      _ = assertEquals(worked, 1)
      _ <- e.world.post(Bob, "pi:b1", "kestrel posted while paused")
      none <- e.drain
      _ = assertEquals(none, 0)
      _ = sentExactly(e, Set("kestrel from carol"), "nothing of a paused account was sent")
      _ <- e.choose("bob", IndexingChoice.Enable)
      resumed <- e.drain
      _ = assertEquals(resumed, 4)
      _ = sentExactly(e, Set("kestrel from carol", "kestrel harbour plan", "kestrel survey notes", "kestrel for carol only", "kestrel posted while paused"),
        "after the resume Bob's messages were sent, each once")
    } yield ()
  }

  test("no request to the endpoint carries a paused account's text: one waiting in the client's queue at the change is not sent; an answer that arrives after the change is neither accepted nor published") {
    run(for {
      transport <- ScriptedTransport.create(temp)
      admitted = new AtomicInteger(0)
      second <- Deferred[IO, Unit]
      telemetry = new EmbeddingTelemetry {
        def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(new EmbeddingCall {
          def queued: IO[Unit] = IO(admitted.incrementAndGet()).flatMap(n => IO.whenA(n == 2)(second.complete(()).void))
          def started: IO[Unit] = IO.unit
          def left: IO[Unit] = IO.unit
          def ended(end: EmbeddingCallEnd): IO[Unit] = IO.unit
        })
      }
      // One running request and one waiting: the second worker's request waits in the queue while the first is held.
      documents <- transport.embeddingClient(1, 1, telemetry)
      queries <- transport.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      _ <- embedded(Some(EmbeddingClients(queries, documents))) { e => for {
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.attach(Carol, "pi:c1", "worker")
        _ <- e.world.post(Carol, "pi:c1", "kestrel from carol")
        _ <- e.world.post(Bob, "pi:b1", "kestrel from bob")
        gate <- transport.hold
        first <- e.worker.once.start
        arrived <- transport.arrival
        _ = assert(arrived == List(ScriptedTransport.DocumentPrefix + "kestrel from carol"), "Carol's request reached the transport")
        secondWorker = SearchIndex.worker(PostgresAdapter.units(index, e.database), documents, BatchSize, 120, 500.millis, e.world.time.now, _ => IO.unit)
        waiting <- secondWorker.once.attempt.start
        _ <- second.get
        _ <- e.choose("bob", IndexingChoice.Disable)
        _ <- transport.release(gate)
        _ <- first.joinWithNever
        _ <- waiting.joinWithNever
        _ = assert(transport.received.asScala.toVector == Vector(ScriptedTransport.DocumentPrefix + "kestrel from carol"), "Bob's queued request was not sent")
        // Bob resumes: his message is sent now, once.
        _ <- e.choose("bob", IndexingChoice.Enable)
        _ <- e.drain
        _ = assertEquals(transport.received.asScala.toVector.count(_.contains("kestrel from bob")), 1)
      } yield () }
      // An answer that arrives after the change: Bob's request is at the transport when he pauses.
      transport2 <- ScriptedTransport.create(temp)
      documents2 <- transport2.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      queries2 <- transport2.embeddingClient(1, 0, EmbeddingTelemetry.noop)
      _ <- embedded(Some(EmbeddingClients(queries2, documents2))) { e => for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.post(Bob, "pi:b1", "kestrel from bob")
        gate <- transport2.hold
        working <- e.worker.once.attempt.start
        _ <- transport2.arrival
        _ <- e.choose("bob", IndexingChoice.Disable)
        _ <- transport2.release(gate)
        _ <- working.joinWithNever
        rows <- held(e.database)
        _ = assertEquals((rows("pony_retrieval_accepted"), rows("pony_retrieval_chunks")), (0L, 0L))
        _ <- e.choose("bob", IndexingChoice.Enable)
        pending <- e.world.find(Alice, "kestrel", RetrievalMode.Semantic)
        _ = assertEquals((pending.total, pending.pending), (0L, 1L))
      } yield () }
    } yield ())
  }

  test("no answer of search differs because a message the caller may not read exists, its sender paused or not") {
    /** What Alice, no party of the direct message, gets for every mode, room and kind. */
    def observed(e: Embedded): IO[Vector[Either[(FaultCode, String), (Vector[(Int, String)], Long, Long)]]] = (for {
      mode <- Modes
      room <- Vector(None, Some(MainRoom))
      direct <- Vector(None, Some(true), Some(false))
    } yield e.world.find(Alice, "kestrel", mode, room = room, direct = direct)).traverse(_.attempt.map {
      case Left(fault: Fault) => Left((fault.code, fault.message))
      case Left(other) => throw other
      case Right(page) => Right((page.hits.map(hit => (hit.message.seq, hit.message.body)), page.total, page.pending))
    })
    def world(hidden: Boolean, paused: Boolean): IO[Vector[Either[(FaultCode, String), (Vector[(Int, String)], Long, Long)]]] = embedded(None) { e =>
      for {
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- e.world.attach(Carol, "pi:c1", "worker")
        _ <- e.world.post(Carol, "pi:c1", "kestrel one")
        _ <- IO.whenA(hidden)(e.world.post(Bob, "pi:b1", "kestrel kestrel kestrel", to = Vector("carol/worker")).void)
        _ <- e.world.post(Carol, "pi:c1", "kestrel two")
        _ <- IO.whenA(paused)(e.choose("bob", IndexingChoice.Disable))
        early <- observed(e)
        _ <- e.drain
        late <- observed(e)
      } yield early ++ late
    }
    run(for {
      without <- world(hidden = false, paused = false)
      present <- world(hidden = true, paused = false)
      paused <- world(hidden = true, paused = true)
      // Sequences differ by one where the hidden message took a number; the comparison is of what Alice can tell apart.
      // What Alice can tell apart, compared without printing a text: the texts' hashes in order, the total, the pending count.
      strip = (answers: Vector[Either[(FaultCode, String), (Vector[(Int, String)], Long, Long)]]) =>
        answers.map(_.map((hits, total, pending) => (hits.map(_._2.hashCode), total, pending)))
      _ = assertEquals(strip(present), strip(without))
      _ = assertEquals(strip(paused), strip(without))
    } yield ())
  }

  check("an opt-out that commits after the index was read and before the page is delivered: the page is read again, and nobody gets the account's hits or counts") { e =>
    for {
      _ <- scene(e)
      _ <- e.drain
      before <- answers(e.world, Alice, "kestrel")
      _ = assertEquals(before.map(_._1), Vector.fill(3)(Set(1, 2, 4)))
      raced <- Modes.traverse { mode =>
        // Bob opts out right after this mode's index read, inside the transaction that reads the page; on again after.
        e.hooks.afterSearchIndex(e.choose("bob", IndexingChoice.Disable)) *>
          e.world.find(Alice, "kestrel", mode).map(page => (page.hits.map(_.message.seq).toSet, page.total, page.pending)) <* e.choose("bob", IndexingChoice.Enable)
      }
      _ = assertEquals(raced, Vector.fill(3)((Set(4), 1L, 0L)))
    } yield ()
  }

  test("a change of the preference is one row: it waits neither for a room's lock nor for another account's change, however many messages the account has") {
    run(embedded(None) { e =>
      for {
        _ <- e.world.attach(Bob, "pi:b1", "reviewer")
        _ <- (1 to 40).toVector.traverse_(i => e.world.post(Bob, "pi:b1", s"kestrel $i", requestId = s"bulk-$i").void *> IO.whenA(i % 15 == 0)(e.world.time.advance(1.minute)))
        // The room's lock, held while the change runs; released on every way out.
        _ <- HeldLock.resource(e.database)(HeldLock.row("rooms", "id", MainRoom)).surround(e.choose("bob", IndexingChoice.Disable))
      } yield ()
    } *> embedded(None) { e =>
      // Bob's change, open; Carol's completes meanwhile.
      HeldLock.resource(e.database) { c => IndexingPreferenceSql.store(c, IndexingService.Blabber, Policy).setChoice("bob", IndexingChoice.Disable); () }
        .surround(e.choose("carol", IndexingChoice.Disable))
    })
  }
}
