package blabber.storage

import blabber.application.PostLimiter
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.temporal.ChronoUnit
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{CandidatePolicy, RetrievalMode}
import ponygirls.runtime.{JdbcPoolSizing, RuntimeFailure}
import scala.concurrent.duration.*

/** The members of the storage composition that the service is built over and no other suite reads as the product
  * builds them ([[BlabberStorage]]): `background`, the store of retention and of the other work no request waits for,
  * and `index`, the index's units of work for the embedding worker. Each case builds the service as `Main` does, over
  * `storage.chat` for requests and `storage.background` for the rest, and a worker over `storage.index`. */
abstract class BlabberStorageContract extends ChatSuite {
  protected def label: String
  /** A storage on a store of its own, built as `Main` builds it. */
  protected def storage: Resource[IO, BlabberStorage]

  /** The service over the storage's two stores, as `Main` wires them. */
  protected def world(storage: BlabberStorage, setup: SearchSetup = SearchSetup.lexical, start: java.time.Instant = Fixtures.Start): IO[World] =
    World.create(storage.chat, storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true, setup, start)
  /** The Chat messages of the room as the request store reads them. */
  protected def stored(storage: BlabberStorage): IO[Vector[String]] = storage.chat.read(_.chatMessages(MainRoom, None, 0, 10).map(_.body))

  test(s"background is the chat data of chat: what a request stored, retention through background deletes, and the request store reads it no more [$label]") {
    run(storage.use { storage =>
      for {
        world <- world(storage)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.post(Alice, "pi:a1", "kept until its retention")
        before <- stored(storage)
        _ <- world.time.advance((RetentionDays + 1).days)
        swept <- world.service.sweep
        after <- stored(storage)
        history <- world.all()
        _ = assertEquals((before, swept.messages, swept.absent, after, history), (Vector("kept until its retention"), 1, 1, Vector.empty, Vector.empty))
      } yield ()
    })
  }
}

final class MemoryBlabberStorageSuite extends BlabberStorageContract {
  protected def label = "memory"
  protected def storage: Resource[IO, BlabberStorage] = Resource.eval(IO(MemoryAdapter.storage(IndexingPolicy.defaults)))

  test("in memory there is no index for a worker and no layout: index is empty, search by words finds what a request posted, and migrate keeps what the store holds [memory]") {
    run(storage.use { storage =>
      for {
        world <- world(storage)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.post(Alice, "pi:a1", "kestrel over the harbour")
        _ <- storage.migrate
        found <- world.find(Alice, "kestrel")
        kept <- stored(storage)
        _ = assertEquals((storage.index.isEmpty, found.hits.map(_.message.body), kept), (true, Vector("kestrel over the harbour"), Vector("kestrel over the harbour")))
      } yield ()
    })
  }
}

/** The PostgreSQL composition through the companion's constructor that `Main` calls, on an owned database that the
  * storage's own `migrate` laid out last. */
final class PostgresBlabberStorageSuite extends BlabberStorageContract {
  protected def label = "postgres"
  private def built(embedded: Boolean, sizing: JdbcPoolSizing, queued: Int): Resource[IO, PostgresBlabberStorage] = {
    val config = PostgresAdapter.config.copy(limits = PostgresAdapter.config.limits.copy(maxQueued = queued))
    PostgresAdapter.database(config, sizing).evalMap { database =>
      val storage = PostgresBlabberStorage(database, Projection, Option.when(embedded)(ScriptedEmbedding.space), IndexingPolicy.defaults, NoAccounts)
      storage.migrate.as(storage)
    }
  }
  protected def storage: Resource[IO, BlabberStorage] =
    built(embedded = false, JdbcPoolSizing.compatible(PostgresAdapter.config.limits), PostgresAdapter.config.limits.maxQueued).widen
  /** The service's clock starts at the time of the run: the library judges a claim's expiry by the real clock. */
  private def now: IO[java.time.Instant] = IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
  private def worker(storage: BlabberStorage, embedding: ScriptedEmbedding, world: World) =
    blabber.retrieval.SearchIndex.worker(storage.index.getOrElse(fail("a storage with an embedding profile has an index for the worker")), embedding.client, 4, 120, 500.millis,
      world.time.now, _ => IO.unit)

  test("index is there exactly with an embedding profile: built with an endpoint's space, a worker over it embeds what a request posted and a semantic search finds it; built without, there is none [postgres]") {
    run(built(embedded = true, JdbcPoolSizing.compatible(PostgresAdapter.config.limits), PostgresAdapter.config.limits.maxQueued).use { storage =>
      val embedding = new ScriptedEmbedding
      for {
        at <- now
        world <- world(storage, SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Projection), at)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.post(Alice, "pi:a1", "kestrel over the harbour")
        before <- world.find(Alice, "kestrel", mode = RetrievalMode.Semantic)
        embedded <- worker(storage, embedding, world).once
        idle <- worker(storage, embedding, world).once
        after <- world.find(Alice, "kestrel", mode = RetrievalMode.Semantic)
        _ = assertEquals((before.hits.size, before.pending, embedded, idle, after.hits.map(_.message.body), after.pending),
          (0, 1L, true, false, Vector("kestrel over the harbour"), 0L))
      } yield ()
    })
    run(storage.use(storage => IO(assertEquals(storage.index.isEmpty, true, "a storage without an embedding profile has no index for a worker"))))
  }

  test("background and index run on capacity that requests cannot take: while the one request connection is held by an open unit of chat, retention through background and the worker through index go on, and a further request is refused [postgres]") {
    val sizing = JdbcPoolSizing.partitioned(PostgresAdapter.config.limits, Some(1), Some(2), 1).fold(refusal => fail(refusal), identity)
    run(built(embedded = true, sizing, queued = 0).use { storage =>
      val embedding = new ScriptedEmbedding
      val entered = new java.util.concurrent.CountDownLatch(1)
      val release = new java.util.concurrent.CountDownLatch(1)
      for {
        at <- now
        world <- world(storage, SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Projection), at)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.post(Alice, "pi:a1", "kestrel over the harbour")
        // The request admission's one connection, held by a unit of the request store until the case lets it end.
        held <- storage.chat.transaction { _ => entered.countDown(); release.await() }.start
        _ <- IO.blocking(entered.await())
        outcome <- (for {
          request <- storage.chat.read(_.roomIds).attempt
          embedded <- worker(storage, embedding, world).once
          _ <- world.time.advance((RetentionDays + 1).days)
          swept <- world.service.sweep
        } yield (request, embedded, swept.messages)).guarantee(IO(release.countDown()))
        _ <- held.joinWithNever
        _ = assertEquals(outcome, (Left(RuntimeFailure("admission-full")), true, 1))
        // The control: released, the request store serves again and reads what the background store left.
        left <- stored(storage)
        _ = assertEquals(left, Vector.empty)
      } yield ()
    })
  }
}
/** The ClickHouse composition through the companion's constructor that a server will call, on an owned database that
  * the storage's own `migrate` laid out. What only this store has is `blabber.storage.clickhouse.ClickHouseStorageSuite`. */
final class ClickHouseBlabberStorageSuite extends BlabberStorageContract {
  protected def label = "clickhouse"
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  protected def storage: Resource[IO, BlabberStorage] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).evalMap { engine =>
    val storage = clickhouse.ClickHouseBlabberStorage(engine, Projection, None, IndexingPolicy.defaults, NoAccounts, ClickHouseAdapter.Shape,
      ClickHouseAdapter.Admissions, clickhouse.StepHook.None)
    storage.migrate.as(storage)
  }
  test("background is chat's store behind a bound on its units that only read, and index is there exactly with an embedding profile: without one there is none for a worker, and search by words finds what a request posted [clickhouse]") {
    run(storage.use { storage =>
      for {
        world <- world(storage)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.post(Alice, "pi:a1", "kestrel over the harbour")
        found <- world.find(Alice, "kestrel")
        // One store, not a second one: a unit of the background that only reads holds what a request stored through chat.
        behind <- storage.background.read(_.chatMessages(MainRoom, None, 0, 10).map(_.body))
        _ = assertEquals((behind, storage.index.isEmpty, found.hits.map(_.message.body)), (Vector("kestrel over the harbour"), true, Vector("kestrel over the harbour")))
      } yield ()
    })
    run(ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val embedded = clickhouse.ClickHouseBlabberStorage(engine, Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults, NoAccounts, ClickHouseAdapter.Shape,
        ClickHouseAdapter.Admissions, clickhouse.StepHook.None)
      embedded.migrate.map(_ => assertEquals(embedded.index.map(_.namespace), Some("blabber"), "a storage with an embedding profile has an index for the worker"))
    })
  }
}
