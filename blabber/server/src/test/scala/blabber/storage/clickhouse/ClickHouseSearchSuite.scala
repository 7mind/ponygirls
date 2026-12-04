package blabber.storage.clickhouse

import blabber.application.PostLimiter
import blabber.domain.*
import blabber.retrieval.{Labels, MessageIndexer, PartBounds, SearchIndex}
import blabber.storage.{ChatTransaction, HistoryPage, NewParticipant, SearchSource}
import blabber.support.*
import blabber.support.Fixtures.{Alice, Bob, Carol, MainRoom, Projection, RetentionDays, Start, agentOf, limits}
import blabber.support.SearchScenario.{Common, Row}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, KeyRange, RecordingWire, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Search on Blabber's storage on ClickHouse at a chat's size, where the index holds a source for each message (the
  * design's section 5, with its amendments 13.6, 14 and 15): the projection at start that costs what changed, the id
  * prefixes of a query as the index uses them, a part of retention with the index's purge of its sources together and
  * the storage's memory of where its parts stopped, and the modes that need an embedding endpoint (a scripted one):
  * the worker's units through the adapter, an owner's preference that parks and frees a message's job, and a message
  * that expires while its job is queued. The counterpart, as far as the ports state it, of `PostgresSearchSuite` and
  * `PostgresIndexingPreferenceSuite`; what those hold of PostgreSQL's tables, locks and plans has none here. */
final class ClickHouseSearchSuite extends ChatSuite {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  private val Everything = Reader("root", anyRoom = true, othersDirect = true)
  /** The store's shape of a serving process: a batch of the projection is then one range of messages. */
  private val Production = StoreShape.production(64L * 1024 * 1024, 8192)
  /** A person may opt out and in again. */
  private val Choosing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  /** The configuration's answer off: nobody's messages are found or embedded. */
  private val Off = IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false)
  /** The configuration's answer off, with a person's choice to be indexed. */
  private val OffUnlessChosen = IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = true)
  private val BatchSize = 4
  private val LeaseSeconds = 120
  private val PollInterval = 500.millis

  private def index(policy: IndexingPolicy, embedded: Boolean): ClickHouseRetrieval =
    ClickHouseBlabberStorage.index(Projection, Option.when(embedded)(ScriptedEmbedding.space), policy)
  /** A storage over `engine`, laid out: a process's, with a memory of its own of where retention's parts stopped. */
  private def built(engine: ClickHouseEngine, shape: StoreShape = ClickHouseAdapter.Shape, index: ClickHouseRetrieval = index(IndexingPolicy.defaults, embedded = false)): IO[ClickHouseBlabberStorage] = {
    val storage = new ClickHouseBlabberStorage(engine, index, NoAccounts, Clock.systemUTC(), shape, ClickHouseAdapter.Admissions, StepHook.None)
    storage.migrate.as(storage)
  }
  private def recorded: Resource[IO, (ClickHouseEngine, RecordingWire)] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.recorded(_))
  /** What `operation` answered and the statements it sent. */
  private def sent[A](wire: RecordingWire)(operation: IO[A]): IO[(A, List[WireRequest])] =
    IO(wire.requests.size).flatMap(before => operation.flatMap(answer => IO(answer -> wire.requests.drop(before))))
  /** A statement by its form (`ClickHouseStorageSuite.named`); the adapter's statement over the typed columns of the
    * messages, which the start sends for the bodies too large to project, by its text. */
  private def names(requests: List[WireRequest]): List[String] = requests.map { request =>
    if (request.query.toMap.getOrElse("query", new String(request.body, java.nio.charset.StandardCharsets.UTF_8)).contains("FROM messages WHERE s2 = ")) "statement over the messages' columns"
    else ClickHouseStorageSuite.named(request)
  }
  /** The statements of each unit of the engine, a unit from its opening read on. */
  private def units(requests: List[WireRequest]): List[List[String]] = names(requests).foldLeft(List.empty[List[String]]) { (found, name) =>
    if (name == "opening read" || found.isEmpty) List(name) :: found else (name :: found.head) :: found.tail
  }.map(_.reverse).reverse
  /** The key beyond which each range of `blabber.due` among the statements began; none for the beginning of the room's rows. */
  private def dueFrom(requests: List[WireRequest]): List[Option[String]] =
    requests.filter(request => ClickHouseStorageSuite.named(request) == "range of blabber.due").map(_.query.toMap.get("param_beyond"))
  /** How many rows of each kind of the index the store holds, but the layout's. */
  private def held(engine: ClickHouseEngine): IO[Map[String, Int]] = engine.read { view =>
    ClickHouseRetrieval.Kinds.filterNot(_ == "retrieval.layout").map(kind => kind.stripPrefix("retrieval.") -> view.range(KeyRange(kind, "", None, 1000, reverse = false)).size).toMap
  }

  private def session(unit: ChatTransaction, owner: String, key: String, room: String = MainRoom): Participant = {
    val found = unit.lockOrCreateRoom(room, RetentionDays, owner, Start)
    unit.insertParticipant(NewParticipant(found.id, owner, key.replace(':', '-'), ParticipantKind.Agent, "", Some(agentOf(key)), Some(key), "", Accept.Room, found.lastSeq, Some(Start), Start))
  }
  private val indexer = new MessageIndexer(Projection, PartBounds.Production)
  /** The next Chat message of the sender's room, created at `at`; `indexed`: with its source, as a post stores it. */
  private def append(unit: ChatTransaction, sender: Participant, body: String, at: Instant, indexed: Boolean = true): Int = {
    val room = unit.lockRoom(sender.room).getOrElse(fail("the room is absent"))
    val message = Message(sender.room, room.lastSeq + 1, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None,
      Vector.empty, body, None, at)
    unit.appendMessage(message, Some(s"request-${message.seq}"), Vector.empty)
    if (indexed) indexer.stored(unit, room, message)
    message.seq
  }
  private def bodies(storage: ClickHouseBlabberStorage, room: String = MainRoom): IO[Vector[String]] =
    storage.chat.read(_.history(room, Everything, HistoryPage.Newest, 100).fold(Vector.empty)(_.messages.map(_.body)))
  /** One part of retention of the room, as the service's sweep makes it: what it deleted of messages and whether more is left. */
  private def part(storage: ClickHouseBlabberStorage, cutoff: Instant, room: String = MainRoom): IO[(Int, Boolean)] =
    storage.chat.transaction { unit => unit.lockRoom(room); val deleted = unit.expire(room, cutoff); (deleted.messages, deleted.more) }
  private def dueKey(seconds: Long, seq: Int, room: String = MainRoom): String = Keys.due(room, Start.plusSeconds(seconds), seq)

  test("the projection at start costs what changed: a start over messages the index does not hold stages each one's chunks, a batch a unit and a block; a start that changes nothing asks the index, for each batch, which of its projections it does not hold, in five statements a batch and without a block; a message stored since is the only one written") {
    run(recorded.use { (engine, wire) =>
      val batch = blabber.application.SearchService.ProjectionBatch
      val beyond = 44
      for {
        storage <- built(engine, Production)
        world <- World.create(storage.chat, limits)
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        // A batch of Chat messages and some more, stored without their sources: a store whose index is to be built.
        _ <- storage.chat.transaction(unit => (1 to batch + beyond).foreach(n => append(unit, alice, s"harbour $n", Start, indexed = false)))
        (_, everything) <- sent(wire)(world.search.reproject)
        (_, nothing) <- sent(wire)(world.search.reproject)
        _ <- storage.chat.transaction(append(_, alice, "harbour stored since", Start, indexed = false))
        (_, one) <- sent(wire)(world.search.reproject)
        found <- world.find(Alice, "harbour", limit = 1)
        sources <- held(engine)
        unchanged = List("opening read", "several reads", "range of blabber.message", "index: range of retrieval.source", "index: range of retrieval.publication")
        _ = assertEquals((names(everything).count(_ == "index: staged insert"), names(everything).count(_ == "block")), (batch + beyond, 2), "each message's chunks are staged, and each batch is one block")
        _ = assertEquals(units(nothing), List(
          List("opening read", "statement over the messages' columns", "engine: floor"), List("opening read", "range of blabber.room"),
          unchanged, unchanged, List("opening read", "several reads", "range of blabber.message")),
          "the two reads; the room's two batches, each the room, a range of its messages and the index's two ranges; the unit that finds no more")
        _ = assertEquals((names(one).count(_ == "index: staged insert"), names(one).count(_ == "block")), (1, 1),
          "the one message the index did not hold is staged, in the one unit that commits")
        _ = assertEquals((found.total, sources("source")), ((batch + beyond + 1).toLong, batch + beyond + 1))
      } yield ()
    })
  }

  test("the index reads under the id prefixes a query gives, which Blabber's are whole: with the prefixes of the rooms in its scope a query answers as without them, and with the prefix of one room alone it leaves the other room's message out, as the port lets a store that reads less; through the service every message of the caller's rooms is found") {
    run(ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val other = "other-room"
      val both = Principals.of(Set(Labels.room(MainRoom), Labels.room(other)))
      for {
        storage <- built(engine)
        world <- World.create(storage.chat, limits)
        _ <- world.attach(Alice, "pi:a1", "api") *> world.attach(Alice, "pi:a1", "api", room = other)
        _ <- world.post(Alice, "pi:a1", "harbour kestrel") *> world.post(Alice, "pi:a1", "harbour osprey", room = other)
        found = (under: Option[IdPrefixes]) => storage.chat.read(_.searchIndex(RetrievalQuery(both, Common, RetrievalMode.Lexical, Vector.empty, true, 0, 10,
          EpochSeconds.fromInstant(Start), under), None)).map(page => (page.hits.map(_.id).toSet, page.total))
        (first, second) = (SearchSource.id(MainRoom, 1), SearchSource.id(other, 1))
        without <- found(None)
        hinted <- found(Some(IdPrefixes.of(Set(SearchSource.prefix(MainRoom), SearchSource.prefix(other)))))
        narrowed <- found(Some(IdPrefixes.one(SearchSource.prefix(MainRoom))))
        _ = assertEquals((without, hinted, narrowed), ((Set(first, second), 2L), (Set(first, second), 2L), (Set(first), 1L)))
        served <- world.find(Alice, Common)
        _ = assertEquals(served.hits.map(hit => (hit.message.room, hit.message.seq)).toSet, Set((MainRoom, 1), (other, 1)))
      } yield ()
    })
  }

  test("a part of retention deletes its messages with their sources in one call of the index, in nine statements where its sources hold no more rows of a kind than one range of the index reads, and its range of what is due begins beyond the last row that the storage's earlier parts deleted: the first part of a storage reads from the beginning of the room's rows, each later one from where the one before stopped") {
    run(recorded.use { (engine, wire) =>
      val cutoff = Start.plusSeconds(100)
      for {
        storage <- built(engine, ClickHouseAdapter.Shape.copy(expiryPart = 3))
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        // Seven messages that are due, each with its source, and one that is not.
        _ <- (1 to 8).toVector.traverse(n => storage.chat.transaction(append(_, alice, s"harbour $n", if (n == 8) cutoff else Start.plusSeconds(n.toLong))))
        before <- held(engine)
        parts <- (1 to 4).toVector.traverse(_ => sent(wire)(part(storage, cutoff)))
        after <- held(engine)
        left <- bodies(storage)
        _ = assertEquals(parts.map(_._1), Vector((3, true), (3, true), (1, false), (0, false)))
        _ = assertEquals(parts.take(3).map((_, statements) => names(statements)).distinct, Vector(List("opening read", "several reads", "range of blabber.due",
          "index: range of retrieval.source", "index: range of retrieval.job", "index: range of retrieval.publication", "index: range of retrieval.accepted", "block", "read-back")),
          "the room with its participants, the range of what is due, the index's four ranges for the part's sources (a thousand rows a range: these sources hold one row each), the block")
        _ = assertEquals(parts.flatMap((_, statements) => dueFrom(statements)), Vector(None, Some(dueKey(3, 3)), Some(dueKey(6, 6)), Some(dueKey(7, 7))))
        _ = assertEquals((before("source"), after("source"), left), (8, 1, Vector("harbour 8")), "no source of a deleted message is left in the index")
        found <- storage.chat.read(_.searchIndex(RetrievalQuery(Principals.one(Labels.room(MainRoom)), Common, RetrievalMode.Lexical, Vector.empty, true, 0, 10,
          EpochSeconds.fromInstant(Start), None), None))
        _ = assertEquals(found.hits.map(_.id), List(SearchSource.id(MainRoom, 8)))
      } yield ()
    })
  }

  test("production's part of retention is 256 messages: of 300 that are due, a part of a storage of production's shape deletes the 256 created first and answers more, and the next deletes the rest") {
    run(ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      for {
        storage <- built(engine, Production)
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- storage.chat.transaction(unit => (1 to 300).foreach(n => append(unit, alice, s"harbour $n", Start.plusSeconds(n.toLong), indexed = false)))
        first <- part(storage, Start.plusSeconds(1000))
        left <- storage.chat.read(_.history(MainRoom, Everything, HistoryPage.Newest, 1).map(_.messages.map(_.seq)))
        second <- part(storage, Start.plusSeconds(1000))
        _ = assertEquals((Production.expiryPart, StoreShape.ProductionExpiryPart, first, second), (256, 256, (256, true), (44, false)))
        _ = assertEquals(left, Some(Vector(300)))
        oldest <- storage.chat.read(_.message(MainRoom, 257).map(_.body))
        _ = assertEquals(oldest, None)
      } yield ()
    })
  }

  test("a call of one source is the index's put of that source: a start whose indexer hands every message over by itself reads each unchanged source's row once, by its key, and puts nothing; a message stored since is written by the same call") {
    run(recorded.use { (engine, wire) =>
      for {
        storage <- built(engine, Production)
        // An indexer whose every call holds one projection, as a server's does for a batch of the largest bodies.
        world <- World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, Start, PartBounds(bodyBytes = 1, chunks = 1))
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- storage.chat.transaction(unit => (1 to 3).foreach(n => append(unit, alice, s"harbour $n", Start)))
        (_, nothing) <- sent(wire)(world.search.reproject)
        _ <- storage.chat.transaction(append(_, alice, "harbour stored since", Start, indexed = false))
        (_, one) <- sent(wire)(world.search.reproject)
        found <- world.find(Alice, "harbour", limit = 1)
        byKey = "index: key of retrieval.source"
        _ = assertEquals(units(nothing).drop(2), List(List("opening read", "several reads", "range of blabber.message", byKey, byKey, byKey),
          List("opening read", "several reads", "range of blabber.message")),
          "the room's batch: each source's row by its key, no range of the index and no block; then the unit that finds no more")
        _ = assertEquals((names(one).count(_ == byKey), names(one).count(_.startsWith("index: range of ")), names(one).count(_ == "index: staged insert"), names(one).count(_ == "block")), (4, 0, 1, 1))
        _ = assertEquals(found.total, 4L)
      } yield ()
    })
  }

  test("a start writes what the index holds otherwise, and not only what it lacks: messages stored under the configuration's answer off and without an endpoint are found by words, counted as pending and embedded after a start under the answer on with an endpoint; after a start under another chunk size each is found by a chunk of that size and embedded again; a second start under the same policy writes nothing") {
    run(recorded.use { (engine, wire) =>
      val small = blabber.retrieval.ProjectionPolicy(8)
      def spans(world: World): IO[Set[Int]] = world.find(Alice, Common).map(_.hits.map(hit => hit.chunkEnd - hit.chunkStart).toSet)
      for {
        at <- IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
        // A first run whose answer is off and which has no endpoint: the messages are projected, and nobody finds them.
        first <- built(engine, index = index(Off, embedded = false))
        before <- World.create(first.chat, first.chat, limits, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, at)
        _ <- before.attach(Alice, "pi:a1", "api") *> before.attach(Bob, "pi:b1", "reviewer")
        _ <- before.post(Alice, "pi:a1", "harbour first run") *> before.post(Bob, "pi:b1", "harbour first run for alice", to = Vector("alice/api"))
        hidden <- before.find(Alice, Common)
        _ = assertEquals(hidden.total, 0L)
        // The next start: the answer on, and an endpoint. The index holds both sources, as the first run left them.
        _ <- embeddedOver(engine, wire, IndexingPolicy.defaults, at) { e => for {
          (_, start) <- sent(wire)(e.world.search.reproject)
          lexical <- e.world.find(Alice, Common)
          pending <- answers(e.world, Alice, Common)
          embeddedNow <- e.drain
          semantic <- answers(e.world, Alice, Common)
          whole <- spans(e.world)
          (_, again) <- sent(wire)(e.world.search.reproject)
          idle <- e.drain
          _ = assertEquals((names(start).count(_ == "index: staged insert"), names(start).count(_ == "block")), (2, 1), "both sources are written again, in the room's one unit")
          _ = assertEquals((lexical.total, pending, embeddedNow, semantic), (2L, Vector.fill(2)((Set.empty[Int], 0L, 2L)), 2, Vector.fill(2)((Set(1, 2), 2L, 0L))))
          _ = assertEquals(whole, Set("harbour first run".length, "harbour first run for alice".length), "a message of this size is one chunk under the example's chunk size")
          _ = assertEquals((names(again).count(_ == "index: staged insert"), names(again).count(_ == "block"), idle, e.embedding.sent.size), (0, 0, 0, 2), "projecting again changes nothing and queues nothing")
        } yield () }
        // A start under another chunk size: every source is held, under the other policy.
        _ <- embeddedOver(engine, wire, IndexingPolicy.defaults, at, projection = small) { e => for {
          (_, start) <- sent(wire)(e.world.search.reproject)
          cut <- spans(e.world)
          pending <- answers(e.world, Alice, Common)
          embeddedNow <- e.drain
          semantic <- answers(e.world, Alice, Common)
          _ = assertEquals(names(start).count(_ == "block"), 1)
          _ = assert(cut.nonEmpty && cut.forall(_ <= small.maxChunkBytes), s"each message is found by a chunk of at most ${small.maxChunkBytes} bytes: $cut")
          _ = assertEquals((pending, embeddedNow, semantic), (Vector.fill(2)((Set.empty[Int], 0L, 2L)), 2, Vector.fill(2)((Set(1, 2), 2L, 0L))))
        } yield () }
      } yield ()
    })
  }

  test("a part that is more than a unit of the engine may change is refused with its class, and the room is not refused the same way again: the sweep leaves that room to its next pass and deletes the other room's messages in the same pass; the room's next parts name half as many and delete it; once nothing of it is left, its part is the store's again") {
    run(ClickHouseAdapter.database.flatMap { database =>
      // A unit of this engine changes at most 24 rows: a part of 8 messages, each with its request row, its due row
      // and its source, is 32.
      Resource.eval(IO(new RecordingWire(database.wire()))).flatMap(wire => ponygirls.clickhouse.Engines.over(database, ponygirls.clickhouse.Engines.Units.copy(rows = 24), wire).map(_ -> wire))
    }.use { (engine, wire) =>
      val (heavy, other) = ("a-room", "b-room")
      /** Of each range of what is due among the statements: the room, and how many rows it asked for, which is a part and one. */
      def asked(requests: List[WireRequest]): List[(String, Int)] = requests.filter(request => ClickHouseStorageSuite.named(request) == "range of blabber.due")
        .map(request => (request.query.toMap.apply("param_prefix").stripSuffix("/"), request.query.toMap.apply("param_limit").toInt))
      for {
        storage <- built(engine, ClickHouseAdapter.Shape.copy(expiryPart = 8))
        world <- World.create(storage.chat, limits.copy(postsPerMinute = 6000))
        _ <- world.attach(Alice, "pi:a1", "api", room = heavy) *> world.attach(Alice, "pi:a1", "api", room = other)
        _ <- (1 to 12).toVector.traverse(n => world.post(Alice, "pi:a1", s"harbour $n", room = heavy))
        _ <- (1 to 3).toVector.traverse(n => world.post(Alice, "pi:a1", s"harbour $n", room = other))
        _ <- world.time.advance(RetentionDays.days + 1.milli)
        // Alice's sessions are seen, so that the sweep does not take them for absent.
        _ <- world.pull(Alice, "pi:a1", 0, room = heavy) *> world.pull(Alice, "pi:a1", 0, room = other)
        (first, firstPass) <- sent(wire)(world.service.sweepRooms)
        between <- (bodies(storage, heavy), bodies(storage, other), held(engine)).tupled
        (second, secondPass) <- sent(wire)(world.service.sweepRooms)
        after <- (bodies(storage, heavy), held(engine)).tupled
        (third, thirdPass) <- sent(wire)(world.service.sweepRooms)
        _ = assertEquals((first.expired.messages, first.left), (3, Vector(heavy -> ponygirls.storage.StorageFailureClass.UnitTooLarge)),
          "the refused part's class reaches the sweep, which goes on with the other room")
        _ = assertEquals((asked(firstPass), between._1.size, between._2, between._3("source")), (List(heavy -> 9, other -> 9), 12, Vector.empty[String], 12), "nothing of the refused unit exists")
        _ = assertEquals((second.expired.messages, second.left), (12, Vector.empty[(String, ponygirls.storage.StorageFailureClass)]))
        _ = assertEquals(asked(secondPass), List(heavy -> 5, heavy -> 5, heavy -> 5, other -> 9), "the room's parts name four messages, half of what was refused; the other room's part is the store's")
        _ = assertEquals((after._1, after._2("source")), (Vector.empty[String], 0))
        _ = assertEquals((third.expired.messages, asked(thirdPass)), (0, List(heavy -> 9, other -> 9)), "after the part that left nothing of the room, its part is the store's again")
      } yield ()
    })
  }

  test("what a storage remembers of retention passes no row that is left: a part whose unit failed is not remembered; a message stored afterwards with an earlier creation time than the remembered one is deleted by the next part, which reads from the beginning again; a row of the cutoff's own millisecond that is not due yet is not passed by a later row that is") {
    run(recorded.use { (engine, wire) =>
      val first = Start.plusSeconds(100)
      val abandoned = new IllegalStateException("the case abandons this unit")
      for {
        storage <- built(engine, ClickHouseAdapter.Shape.copy(expiryPart = 3))
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- Vector(10L, 20L, 30L, 1000L).traverse(seconds => storage.chat.transaction(append(_, alice, s"harbour at $seconds", Start.plusSeconds(seconds))))
        // A part whose unit fails after it deleted: nothing of it exists, and nothing of it is remembered.
        failed <- storage.chat.transaction { unit => unit.lockRoom(MainRoom); unit.expire(MainRoom, first); throw abandoned }.attempt
        (again, afterFailure) <- sent(wire)(part(storage, first))
        _ = assertEquals((failed, again, dueFrom(afterFailure)), (Left(abandoned), (3, false), List(None)))
        // A message whose creation time is before the last one deleted: the next part finds it.
        _ <- storage.chat.transaction(append(_, alice, "harbour at 15, stored late", Start.plusSeconds(15)))
        (late, afterLate) <- sent(wire)(part(storage, first))
        _ = assertEquals((late, dueFrom(afterLate)), ((1, false), List(None)), "the storage gave up what it remembered of the room when the message was stored")
        // Two messages of one millisecond: the one stored first is created later within it.
        millisecond = Start.plusSeconds(200)
        _ <- storage.chat.transaction(append(_, alice, "harbour later in the millisecond", millisecond.plusNanos(500000)))
        _ <- storage.chat.transaction(append(_, alice, "harbour earlier in the millisecond", millisecond.plusNanos(100000)))
        between <- part(storage, millisecond.plusNanos(300000))
        halfway <- bodies(storage)
        (rest, afterRest) <- sent(wire)(part(storage, millisecond.plusSeconds(1)))
        left <- bodies(storage)
        _ = assertEquals((between, halfway), ((1, false), Vector("harbour at 1000", "harbour later in the millisecond")))
        _ = assertEquals((rest, left, dueFrom(afterRest)), ((1, false), Vector("harbour at 1000"), List(Some(dueKey(15, 5)))),
          "the range began at the last row before which nothing is left, not at the later row of the same millisecond")
      } yield ()
    })
  }

  test("after a start a storage remembers nothing: its first part reads from the beginning of the room's rows and deletes a due message that was written, while no process of this binary ran, with an earlier creation time than the earlier process had remembered") {
    run(recorded.use { (engine, wire) =>
      val cutoff = Start.plusSeconds(100)
      for {
        storage <- built(engine)
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- Vector(10L, 20L, 1000L).traverse(seconds => storage.chat.transaction(append(_, alice, s"harbour at $seconds", Start.plusSeconds(seconds))))
        // The fixture's part is one row: two parts delete the two due messages, and a third finds nothing.
        deleted <- (1 to 2).toVector.traverse(_ => part(storage, cutoff))
        (none, remembered) <- sent(wire)(part(storage, cutoff))
        _ = assertEquals((deleted, none, dueFrom(remembered)), (Vector((1, true), (1, false)), (0, false), List(Some(dueKey(20, 2)))))
        // The rows of a message as an import writes them, beside no serving process: its creation time is before the
        // remembered one. Nothing told the first storage.
        imported = StoredMessage(Message(MainRoom, 4, MessageKind.Chat, "alice", Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None, Vector.empty,
          "harbour at 15, imported", None, Start.plusSeconds(15)), None, Vector.empty)
        _ <- engine.write { view => view.put(BlabberRows.head(MainRoom, 4)); view.put(BlabberRows.message(imported, ClickHouseAdapter.Shape.bucket)); view.put(BlabberRows.due(imported)) }
        restarted <- built(engine)
        (found, afterStart) <- sent(wire)(part(restarted, cutoff))
        left <- bodies(restarted)
        _ = assertEquals((found, dueFrom(afterStart), left), ((1, false), List(None), Vector("harbour at 1000")))
      } yield ()
    })
  }

  test("what a storage remembers of retention is a room's own: a part of one room begins where that room's parts stopped, whatever another room's parts deleted since") {
    run(recorded.use { (engine, wire) =>
      val cutoff = Start.plusSeconds(100)
      val (early, late) = ("a-room", "b-room")
      for {
        storage <- built(engine)
        inEarly <- storage.chat.transaction(session(_, "alice", "pi:a1", room = early))
        inLate <- storage.chat.transaction(session(_, "alice", "pi:a2", room = late))
        _ <- Vector(inEarly, inLate).traverse(sender => Vector(10L, 20L, 1000L).traverse(seconds => storage.chat.transaction(append(_, sender, s"harbour at $seconds", Start.plusSeconds(seconds)))))
        // The room whose keys come later first: what is remembered of it lies beyond every row of the other room.
        turns <- Vector(late, early, late, early, late, early).traverse(room => sent(wire)(part(storage, cutoff, room)))
        left <- (bodies(storage, early), bodies(storage, late)).tupled
        _ = assertEquals(turns.map(_._1), Vector((1, true), (1, true), (1, false), (1, false), (0, false), (0, false)))
        _ = assertEquals(turns.flatMap((_, statements) => dueFrom(statements)), Vector(None, None, Some(dueKey(10, 1, late)), Some(dueKey(10, 1, early)),
          Some(dueKey(20, 2, late)), Some(dueKey(20, 2, early))))
        _ = assertEquals(left, (Vector("harbour at 1000"), Vector("harbour at 1000")))
      } yield ()
    })
  }

  /** A world on a database of its own whose index has the scripted endpoint's profile, the endpoint, and the worker
    * on the storage's index, on the world's clock, which starts at the time of the run. */
  private final class Embedded(val world: World, val storage: ClickHouseBlabberStorage, val engine: ClickHouseEngine, val wire: RecordingWire,
    val embedding: ScriptedEmbedding, val worker: IndexingWorker, val events: ConcurrentLinkedQueue[IndexingEvent], policy: IndexingPolicy) {
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
    /** The account plane's change of `owner`'s own choice, in a unit of the account storage. */
    def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, policy).setChoice(owner, choice)).void
    def sent: Set[String] = embedding.sent.toSet
  }
  private def embedded[A](policy: IndexingPolicy, othersDirectAllowed: Boolean = true)(body: Embedded => IO[A]): IO[A] =
    recorded.use((engine, wire) => IO.realTimeInstant.flatMap(at => embeddedOver(engine, wire, policy, at.truncatedTo(ChronoUnit.MILLIS), othersDirectAllowed)(body)))
  /** The same over an engine that is there: a start of a process on its store, under `policy` and `projection`, its
    * clock at `at`. */
  private def embeddedOver[A](engine: ClickHouseEngine, wire: RecordingWire, policy: IndexingPolicy, at: Instant, othersDirectAllowed: Boolean = true,
    projection: blabber.retrieval.ProjectionPolicy = Projection)(body: Embedded => IO[A]): IO[A] =
    for {
      storage <- built(engine, index = ClickHouseBlabberStorage.index(projection, Some(ScriptedEmbedding.space), policy))
      embedding = new ScriptedEmbedding
      world <- World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, projection), at)
      events = new ConcurrentLinkedQueue[IndexingEvent]
      worker = SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), embedding.client, BatchSize, LeaseSeconds, PollInterval, world.time.now,
        event => IO(events.add(event)).void)
      answer <- body(new Embedded(world, storage, engine, wire, embedding, worker, events, policy))
    } yield answer
  private val semantic = Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid)
  /** What `caller` gets for the query in each mode by meaning: the sequences found, the total and the pending count. */
  private def answers(world: World, caller: Caller, query: String): IO[Vector[(Set[Int], Long, Long)]] =
    semantic.traverse(mode => world.find(caller, query, mode).map(page => (page.hits.map(_.message.seq).toSet, page.total, page.pending)))

  for (mode <- semantic; othersDirectAllowed <- Vector(true, false)) {
    test(s"$mode, othersDirect ${if (othersDirectAllowed) "allowed" else "refused"} by the service: before the worker every caller finds nothing and pending counts only what it may see; after it, what history shows it") {
      run(embedded(IndexingPolicy.defaults, othersDirectAllowed)(e => for {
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

  test("the worker embeds a message through the storage's index in three units of the engine that write, a claim, an acceptance and a publication, each one block, with units that only read before and between them; a poll that finds nothing due is one unit that reads and puts nothing; the message counts as pending until it is published and is found by meaning afterwards, and the endpoint received its text once") {
    run(embedded(IndexingPolicy.defaults)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.post(Alice, "pi:a1", "harbour kestrel in the room")
      queued <- (answers(e.world, Alice, Common), held(e.engine)).tupled
      (worked, embedding) <- sent(e.wire)(e.worker.once)
      (idle, poll) <- sent(e.wire)(e.worker.once)
      published <- (answers(e.world, Alice, Common), held(e.engine)).tupled
      _ = assertEquals((worked, idle), (true, false))
      _ = assertEquals(queued, (Vector.fill(2)((Set.empty[Int], 0L, 1L)), Map("source" -> 1, "job" -> 1, "due" -> 1, "accepted" -> 0, "publication" -> 0)))
      // Whether a unit committed a block, and whether it staged rows: the look for a job that is due, which only
      // reads (the poll is the store's own claim); the claim; two units that only read (what the job has accepted,
      // and its chunks); the acceptance, which stages the vectors; the publication.
      _ = assertEquals(units(embedding).map(unit => (unit.count(_ == "block"), unit.count(_ == "index: staged insert"))), List((0, 0), (1, 0), (0, 0), (0, 0), (1, 1), (1, 0)), units(embedding).toString)
      // The poll is its opening read, the index's statement over its queue and the engine's statement after it.
      _ = assertEquals(units(poll).map(unit => (unit.size, unit.count(_ == "block"))), List((3, 0)), units(poll).toString)
      _ = assertEquals(published, (Vector.fill(2)((Set(1), 1L, 0L)), Map("source" -> 1, "job" -> 1, "due" -> 0, "accepted" -> 1, "publication" -> 1)))
      _ = assertEquals(e.embedding.sent, Vector("harbour kestrel in the room"))
      _ = assert(!e.events.asScala.exists(_.line.contains("harbour")), "no event of the worker holds a message's text")
    } yield ()))
  }

  test("an owner's preference parks and frees a message's job: while an account has paused, its messages wait in the queue, the endpoint receives no text of them and nobody finds or counts them; from its resume on the worker embeds them, each once") {
    run(embedded(Choosing)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api") *> e.world.attach(Bob, "pi:b1", "reviewer") *> e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "kestrel harbour plan") *> e.world.post(Carol, "pi:c1", "kestrel from carol")
      _ <- e.choose("bob", IndexingChoice.Disable)
      first <- e.drain
      _ <- e.world.post(Bob, "pi:b1", "kestrel posted while paused")
      second <- e.drain
      parked <- (answers(e.world, Alice, "kestrel"), held(e.engine)).tupled
      _ = assertEquals((first, second, e.sent), (1, 0, Set("kestrel from carol")), "only Carol's message was embedded; nothing of the paused account was sent")
      // Bob's two jobs are in the queue, unfinished; nobody finds or counts his messages.
      _ = assertEquals(parked, (Vector.fill(2)((Set(2), 1L, 0L)), Map("source" -> 3, "job" -> 3, "due" -> 2, "accepted" -> 1, "publication" -> 1)))
      _ <- e.choose("bob", IndexingChoice.Enable)
      resumed <- e.drain
      freed <- (answers(e.world, Alice, "kestrel"), held(e.engine)).tupled
      _ = assertEquals((resumed, e.embedding.sent.sorted), (2, Vector("kestrel from carol", "kestrel harbour plan", "kestrel posted while paused")), "after the resume Bob's messages were sent, each once")
      _ = assertEquals(freed, (Vector.fill(2)((Set(1, 2, 3), 3L, 0L)), Map("source" -> 3, "job" -> 3, "due" -> 0, "accepted" -> 3, "publication" -> 3)))
    } yield ()))
  }

  test("with the configuration's answer off every message's job is parked from its post on, and an account's choice to be indexed frees that account's jobs and no other's") {
    run(embedded(OffUnlessChosen)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api") *> e.world.attach(Bob, "pi:b1", "reviewer") *> e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "kestrel harbour plan") *> e.world.post(Carol, "pi:c1", "kestrel from carol")
      none <- e.drain
      parked <- held(e.engine)
      _ = assertEquals((none, e.sent, parked("due")), (0, Set.empty[String], 2))
      _ <- e.choose("bob", IndexingChoice.Enable)
      chosen <- e.drain
      found <- (answers(e.world, Alice, "kestrel"), held(e.engine)).tupled
      _ = assertEquals((chosen, e.sent), (1, Set("kestrel harbour plan")))
      _ = assertEquals(found, (Vector.fill(2)((Set(1), 1L, 0L)), Map("source" -> 2, "job" -> 2, "due" -> 1, "accepted" -> 1, "publication" -> 1)))
    } yield ()))
  }

  test("a message that expires while its job is queued is not embedded, and its job stays in the worker's queue until retention deletes the message: the part's purge takes the job and its row of the queue with the source, with the vectors and the publication of a message that was embedded, and the queue goes on with what is posted afterwards") {
    run(embedded(IndexingPolicy.defaults)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.post(Alice, "pi:a1", "harbour embedded in time")
      embeddedInTime <- e.drain
      _ <- e.world.post(Alice, "pi:a1", "harbour queued until it expired")
      // The retention passes with the second message's job still queued.
      _ <- e.world.time.advance(RetentionDays.days + 1.milli)
      idle <- e.drain
      expired <- (answers(e.world, Alice, Common), held(e.engine)).tupled
      _ = assertEquals((embeddedInTime, idle, e.sent), (1, 0, Set("harbour embedded in time")), "the expired message's text never reached the endpoint")
      _ = assertEquals(expired, (Vector.fill(2)((Set.empty[Int], 0L, 0L)), Map("source" -> 2, "job" -> 2, "due" -> 1, "accepted" -> 1, "publication" -> 1)),
        "nobody finds or counts either message; the queued job is still in the queue")
      // Alice's session is seen, so that the sweep does not take it for absent.
      _ <- e.world.pull(Alice, "pi:a1", 0)
      swept <- e.world.service.sweep
      purged <- held(e.engine)
      _ = assertEquals((swept.messages, purged), (2, Map("source" -> 0, "job" -> 0, "due" -> 0, "accepted" -> 0, "publication" -> 0)))
      _ <- e.world.post(Alice, "pi:a1", "harbour posted afterwards")
      next <- e.drain
      found <- answers(e.world, Alice, Common)
      _ = assertEquals((next, found), (1, Vector.fill(2)((Set(3), 1L, 0L))))
    } yield ()))
  }
}
