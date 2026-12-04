package blabber.storage.clickhouse

import blabber.domain.*
import blabber.retrieval.{MessageIndexer, PartBounds, SearchIndex}
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, NewParticipant, Pending, SessionPull}
import blabber.support.{ClickHouseAdapter, Fixtures, ForwardingReads, NoAccounts, ScriptedEmbedding, World}
import blabber.support.Fixtures.{Projection, Start, agentOf}
import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.time.{Clock, Instant}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseEngine, Engines, TestDatabase, UnitLimits, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.{RetrievalMode, RetrievalPage, RetrievalQuery}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The figures of `blabber/README.md` for search on Blabber's storage on ClickHouse at a chat's size ("The storage on
  * ClickHouse": the projection at start, a query by words, retention's part). Not a suite: it asserts nothing and is
  * run by hand, on an owned server, with production's shape of the store and production's bounds of the engine:
  *
  *   nix develop .#backend --command python3 nix/tests/with-owned-clickhouse.py \
  *     bash scripts/backend-sbt.sh 'blabberServer/Test/runMain blabber.storage.clickhouse.ClickHouseSearchMeasurements 100000 size,profile,bound'
  *
  * Its arguments: how many messages the large store holds, and the sections to run. `size`: that store (1 024
  * rooms, as the shared index's own measurement of a chat's sources), a start that projects every message and one
  * that changes nothing, a query by words for members of 3, 128 and 512 rooms with the id prefixes and without, and
  * retention's parts over a burst of a room. `profile`: retention's part over messages that were embedded (jobs,
  * accepted vectors, publications) and over the same messages without a profile. `bound`: a batch of the projection
  * of the largest bodies a configuration admits against the engine's bound of a unit. `heavy`: retention's part of
  * 256 messages of the largest body, each embedded in batches of four chunks. Each section waits while the
  * host's 1-minute load is 64 or more, and each line names the load it was taken at. */
object ClickHouseSearchMeasurements {
  private def load: Double = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head.toDouble)
  private def quiet: IO[Unit] = IO.blocking { while (load >= 64) Thread.sleep(5000) }
  private def say(line: String): IO[Unit] = IO(println(line))
  private def ms(nanos: Long): String = f"${nanos / 1e6}%.0f"
  private def spread(samples: Vector[Long]): String = if (samples.isEmpty) "none" else {
    val sorted = samples.sorted
    s"median ${ms(sorted(sorted.size / 2))} ms, least ${ms(sorted.head)}, 9 in 10 within ${ms(sorted(((sorted.size * 9 + 9) / 10 - 1).max(0)))}, most ${ms(sorted.last)} (n=${sorted.size})"
  }
  private def timed[A](operation: IO[A]): IO[(A, Long)] = IO.monotonic.flatMap(start => operation.flatMap(answer => IO.monotonic.map(end => (answer, (end - start).toNanos))))

  /** Counts what the engine sends: statements, units (opening reads), blocks, staged `INSERT`s, and the rows the
    * server says it read (`X-ClickHouse-Summary`). */
  private final class CountingWire(inner: Wire) extends Wire {
    val statements, units, blocks, staged, rows = new AtomicLong
    private val Read = "\"read_rows\":\"(\\d+)\"".r
    def send(request: WireRequest): WireAnswer = {
      val name = ClickHouseStorageSuite.named(request)
      statements.incrementAndGet()
      if (name == "opening read") units.incrementAndGet() else if (name == "block") blocks.incrementAndGet() else if (name == "index: staged insert") staged.incrementAndGet()
      val answer = inner.send(request)
      answer.summary.flatMap(Read.findFirstMatchIn).foreach(found => rows.addAndGet(found.group(1).toLong))
      answer
    }
    def counts: Vector[Long] = Vector(statements.get, units.get, blocks.get, staged.get, rows.get)
  }
  private def counted[A](wire: CountingWire)(operation: IO[A]): IO[(A, Long, String)] = IO(wire.counts).flatMap { before =>
    timed(operation).flatMap { (answer, nanos) => IO(wire.counts).map { after =>
      val d = after.zip(before).map(_ - _)
      (answer, nanos, s"${d(0)} statements in ${d(1)} units, ${d(2)} blocks, ${d(3)} staged INSERTs, ${d(4)} rows read")
    } }
  }
  private def engineOf(database: TestDatabase, units: UnitLimits = Engines.Units): Resource[IO, (ClickHouseEngine, CountingWire)] =
    Resource.eval(IO(new CountingWire(database.wire()))).flatMap(wire => Engines.over(database, units, wire).map(_ -> wire))
  private def storageOf(engine: ClickHouseEngine, shape: StoreShape, index: ClickHouseRetrieval): IO[ClickHouseBlabberStorage] = {
    val storage = new ClickHouseBlabberStorage(engine, index, NoAccounts, Clock.systemUTC(), shape, ClickHouseAdapter.Admissions, StepHook.None)
    storage.migrate.as(storage)
  }
  private def lexical: ClickHouseRetrieval = ClickHouseBlabberStorage.index(Projection, None, IndexingPolicy.defaults)

  /** A store that times each unit that may write and each call of the index's query, and takes the id prefixes from
    * the queries while `strip` is set. */
  private final class TimedStore(inner: ChatStore) extends ChatStore {
    val writing, queries = new ConcurrentLinkedQueue[Long]
    val strip = new AtomicBoolean(false)
    def transaction[A](work: ChatTransaction => A): IO[A] = timed(inner.transaction(work)).flatMap((answer, nanos) => IO(writing.add(nanos)).as(answer))
    def read[A](work: ChatReads => A): IO[A] = inner.read(reads => work(new ForwardingReads(reads) {
      override def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
        val start = System.nanoTime()
        try super.searchIndex(if (strip.get) query.copy(under = None) else query, vector) finally { queries.add(System.nanoTime() - start); () }
      }
    }))
    def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = inner.pull(pull, judge)
    def taken(queue: ConcurrentLinkedQueue[Long]): Vector[Long] = { val all = queue.asScala.toVector; queue.clear(); all }
  }

  private val Words = 2000
  private def body(random: scala.util.Random, words: Int): String = Vector.fill(words)(s"word${random.nextInt(Words)}").mkString(" ")
  private def caller(id: String): Caller = Caller(id, AccountType.Agent, id, CredentialKind.Bearer, "t1", accountAdministrator = false, CallerCheck.Admitted)
  private def member(unit: ChatTransaction, room: String, owner: String, key: String): Participant =
    unit.insertParticipant(NewParticipant(room, owner, key.replace(':', '-'), ParticipantKind.Agent, "", Some(agentOf(key)), Some(key), "", Accept.Room, 0, Some(Start), Start))
  private def chat(room: String, seq: Int, sender: Participant, text: String, at: Instant): Message =
    Message(room, seq, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None, Vector.empty, text, None, at)
  private val indexer = new MessageIndexer(Projection, PartBounds.Production)
  /** Appends `count` messages to the room, `step` a unit; `indexed`: each with its source, as a post stores it. */
  private def fill(store: ChatStore, room: String, sender: Participant, count: Int, step: Int, text: Int => String, at: Int => Instant, indexed: Boolean): IO[Unit] =
    (1 to count).grouped(step).toVector.traverse_ { group =>
      store.transaction { unit =>
        val found = unit.lockRoom(room).get
        group.foreach { seq => val message = chat(room, seq, sender, text(seq), at(seq)); unit.appendMessage(message, None, Vector.empty); if (indexed) indexer.stored(unit, found, message) }
      }
    }
  /** The parts of retention of one room until nothing is left: for each the time of its unit, what it deleted and
    * the rows the server read. `storage`: the storage of each part (the same one: a process that remembers; a new
    * one each time: every part reads from the beginning of the room's rows). */
  private def parts(wire: CountingWire, room: String, cutoff: Instant, storage: IO[ClickHouseBlabberStorage]): IO[Vector[(Long, Int, Long)]] = {
    def next(done: Vector[(Long, Int, Long)]): IO[Vector[(Long, Int, Long)]] = storage.flatMap { store =>
      IO(wire.rows.get).flatMap(before => timed(store.chat.transaction { unit => unit.lockRoom(room); unit.expire(room, cutoff) }).flatMap { (part, nanos) =>
        IO(wire.rows.get).flatMap { after =>
          val all = done :+ (nanos, part.messages, after - before)
          if (part.more && part.messages > 0) next(all) else IO.pure(all)
        }
      })
    }
    next(Vector.empty)
  }
  private def shown(parts: Vector[(Long, Int, Long)]): String = {
    val whole = parts.filter(_._2 > 0)
    s"${parts.map(_._2).sum} messages in ${whole.size} parts, ${f"${parts.map(_._1).sum / 1e9}%.1f"} s in all; a part: ${spread(whole.map(_._1))}; the first ${ms(whole.head._1)} ms and ${whole.head._3} rows read, " +
      s"the last ${ms(whole.last._1)} ms and ${whole.last._3} rows read; ${parts.map(_._3).sum} rows read in all"
  }

  /** The large store: `size` messages of twenty words in 1 024 rooms (four of a tenth of them each, twenty of a
    * hundredth, a hundred of a five-hundredth, nine hundred that share the last fifth), spread over the key order. */
  private def large(size: Int): IO[Unit] = ClickHouseAdapter.database.flatMap(database => engineOf(database).map(database -> _)).use { case (_, (engine, wire)) =>
    val small = { val (each, more) = ((size / 5) / 900, (size / 5) % 900); Vector.tabulate(900)(i => each + (if (i < more) 1 else 0)) }
    val rooms = (Vector.fill(4)(size / 10) ++ Vector.fill(20)(size / 100) ++ Vector.fill(100)(size / 500) ++ small).zipWithIndex.map((count, k) => (f"room-${(k * 397) % 1024}%04d", count, k))
    // Who is a member of what: of 3 rooms (one of each of three sizes), of 128 (3, 15 and 110 of three sizes), of 512 (every second room).
    val askers = Vector(("asker3", Set(4, 24, 124)), ("asker128", (5 to 7).toSet ++ (25 to 39) ++ (125 to 234)), ("asker512", (0 until 1024 by 2).toSet))
    val shape = StoreShape.production(64L * 1024 * 1024, Fixtures.limits.bodyBytes)
    val far = Start.plusSeconds(365L * 86400)
    for {
      storage <- storageOf(engine, shape, lexical)
      timed = new TimedStore(storage.chat)
      world <- World.create(timed, Fixtures.limits)
      _ <- say(s"large store: $size messages in ${rooms.size} rooms, shape $shape, load $load")
      random = new scala.util.Random(20261203L)
      stamp = new AtomicLong
      loaded <- ClickHouseSearchMeasurements.timed(rooms.traverse_ { (room, count, k) =>
        storage.chat.transaction { unit =>
          unit.lockOrCreateRoom(room, Fixtures.RetentionDays, "writer", Start)
          val writer = member(unit, room, "writer", s"pi:w$k")
          askers.foreach((asker, of) => if (of(k)) member(unit, room, asker, s"pi:$asker"))
          writer
        }.flatMap(writer => fill(storage.chat, room, writer, count, 500, _ => body(random, 20), _ => Start.plusMillis(stamp.incrementAndGet()), indexed = false))
      })
      _ <- say(s"  the rooms, their participants and the messages without their sources: ${f"${loaded._2 / 1e9}%.0f"} s")
      scopes = askers.map((asker, of) => s"$asker ${of.size} rooms, ${rooms.collect { case (_, count, k) if of(k) => count }.sum} messages").mkString("; ")
      _ <- say(s"  members: $scopes")
      _ <- quiet
      before <- IO(load)
      (_, everything, sentEverything) <- counted(wire)(world.search.reproject)
      batches = timed.taken(timed.writing)
      _ <- say(s"a start that projects every message (load $before before, $load after): ${f"${everything / 1e9}%.0f"} s, ${f"${everything / 1e6 / size}%.1f"} ms a message; $sentEverything")
      _ <- say(s"  a batch's unit (at most 256 messages; the engine's bound of a unit is 60 s): ${spread(batches.filter(_ > 0))}")
      _ <- quiet
      again <- IO(load)
      (_, nothing, sentNothing) <- counted(wire)(world.search.reproject)
      unchanged = timed.taken(timed.writing)
      _ <- say(s"a start that changes nothing (load $again before, $load after): ${f"${nothing / 1e9}%.1f"} s; $sentNothing")
      _ <- say(s"  a batch's unit: ${spread(unchanged)}")
      // A query by one word, ten hits, through the service: with the id prefixes of the asker's rooms and without, in turn.
      words = Vector.tabulate(30)(i => s"word${(i * 61 + 7) % Words}")
      _ <- askers.traverse_ { (asker, _) =>
        quiet *> IO(load).flatMap { at =>
          def ask(strip: Boolean): IO[(Vector[Long], Vector[Long], Long, Long)] = IO(timed.strip.set(strip)) *> IO(timed.taken(timed.queries)) *> IO(wire.rows.get).flatMap { rowsBefore =>
            words.traverse(word => ClickHouseSearchMeasurements.timed(world.find(caller(asker), word, limit = 10))).flatMap { answers =>
              IO(wire.rows.get).map(rowsAfter => (answers.map(_._2), timed.taken(timed.queries), (rowsAfter - rowsBefore) / words.size, answers.map(_._1.total).sum / words.size))
            }
          }
          // Once each way before the figures are taken, then the thirty words each way.
          world.find(caller(asker), words.head, limit = 10) *> (ask(strip = false), ask(strip = true)).tupled.flatMap { (hinted, plain) =>
            say(s"a query by one word for $asker (load $at before, $load after; ${hinted._4} messages found a query):") *>
              say(s"  with the id prefixes: the search ${spread(hinted._1)}; of it the index's statement ${spread(hinted._2)}; ${hinted._3} rows read a search") *>
              say(s"  without them: the search ${spread(plain._1)}; of it the index's statement ${spread(plain._2)}; ${plain._3} rows read a search")
          }
        }
      }
      _ <- IO(timed.strip.set(false))
      // Retention over a burst: every message of a room is due at once. The four rooms of a tenth and four of a hundredth.
      big = rooms.take(4).map(_._1)
      mid = rooms.slice(4, 24).map(_._1)
      remembering = (part: Int) => storageOf(engine, shape.copy(expiryPart = part), lexical)
      burst = (label: String, room: String, storage: IO[ClickHouseBlabberStorage]) => quiet *> IO(load).flatMap(at => parts(wire, room, far, storage).flatMap(found => say(s"retention, $label (load $at before, $load after): ${shown(found)}")))
      _ <- remembering(256).flatMap(storage => burst(s"a room of ${size / 10} messages due at once, parts of 256, a storage that remembers", big(0), IO.pure(storage)) *>
        // The same storage once more, and a storage after a start: the room holds nothing due, and the rows of what was deleted.
        (ClickHouseSearchMeasurements.timed(storage.chat.transaction { unit => unit.lockRoom(big(0)); unit.expire(big(0), far) }), IO(wire.rows.get)).tupled.flatMap { case ((_, nanos), rows) =>
          IO(wire.rows.get).flatMap(after => say(s"  a part of that room afterwards, the same storage: ${ms(nanos)} ms")) } *>
        remembering(256).flatMap(fresh => IO(wire.rows.get).flatMap(rows => ClickHouseSearchMeasurements.timed(fresh.chat.transaction { unit => unit.lockRoom(big(0)); unit.expire(big(0), far) }).flatMap { (_, nanos) =>
          IO(wire.rows.get).flatMap(after => say(s"  the first part of that room after a start (nothing is due; it reads past what was deleted): ${ms(nanos)} ms, ${after - rows} rows read")) })))
      _ <- remembering(1024).flatMap(storage => burst(s"a room of ${size / 10} messages due at once, parts of 1 024, a storage that remembers", big(1), IO.pure(storage)))
      _ <- remembering(8).flatMap(storage => burst(s"a room of ${size / 10} messages due at once, parts of 8, a storage that remembers", big(2), IO.pure(storage)))
      _ <- burst(s"a room of ${size / 10} messages due at once, parts of 8, every part a storage that remembers nothing (as before this slice)", big(3), remembering(8))
      _ <- remembering(64).flatMap(storage => burst(s"a room of ${size / 100} messages due at once, parts of 64, a storage that remembers", mid(0), IO.pure(storage)))
      _ <- burst(s"a room of ${size / 100} messages due at once, parts of 256, every part a storage that remembers nothing", mid(1), remembering(256))
      _ <- remembering(256).flatMap(storage => burst(s"a room of ${size / 100} messages due at once, parts of 256, a storage that remembers", mid(2), IO.pure(storage)))
    } yield ()
  }

  /** Retention's part over messages that were embedded, and over the same messages in an index without a profile. */
  private def profile: IO[Unit] = Vector(true, false).traverse_ { embedded =>
    ClickHouseAdapter.database.flatMap(database => engineOf(database).map(database -> _)).use { case (database, (engine, wire)) =>
      val index = ClickHouseBlabberStorage.index(Projection, Option.when(embedded)(ScriptedEmbedding.space), IndexingPolicy.defaults)
      val shape = StoreShape.production(64L * 1024 * 1024, Fixtures.limits.bodyBytes)
      val rooms = Vector(("room-a", 1024, 256), ("room-b", 256, 64), ("room-c", 64, 8))
      val random = new scala.util.Random(7L)
      def lastBlock: String = {
        val row = database.rows("SELECT count() AS versions, sum(length(body) + length(key) + length(kind)) AS bytes FROM control WHERE seq = (SELECT max(seq) FROM control WHERE kind = 'commit')").head
        s"${row.whole("versions")} row versions, ${row.whole("bytes")} bytes of text"
      }
      for {
        storage <- storageOf(engine, shape, index)
        now <- IO.realTimeInstant
        _ <- rooms.traverse_ { (room, count, _) =>
          storage.chat.transaction { unit => unit.lockOrCreateRoom(room, Fixtures.RetentionDays, "writer", now); member(unit, room, "writer", s"pi:$room") }
            .flatMap(writer => fill(storage.chat, room, writer, count, 64, _ => body(random, 20), seq => now.plusMillis(seq.toLong), indexed = true))
        }
        embedding = new ScriptedEmbedding
        worked <- storage.index.fold(IO.pure((0, 0L))) { units =>
          val worker = SearchIndex.worker(units, embedding.client, 4, 120, 500.millis, IO.realTimeInstant, _ => IO.unit)
          def drain(done: Int): IO[Int] = worker.once.flatMap(more => if (more) drain(done + 1) else IO.pure(done))
          timed(drain(0))
        }
        _ <- say(s"retention's part, ${if (embedded) s"an index with a profile: ${worked._1} messages embedded by the worker in ${f"${worked._2 / 1e9}%.0f"} s (a job, an accepted vector and a publication each)" else "an index without a profile"}, load $load")
        _ <- rooms.traverse_ { (room, count, part) =>
          quiet *> IO(load).flatMap { at =>
            storageOf(engine, shape.copy(expiryPart = part), index).flatMap { sized =>
              IO(wire.counts).flatMap { before =>
                timed(sized.chat.transaction { unit => unit.lockRoom(room); unit.expire(room, now.plusSeconds(86400)) }).flatMap { (first, nanos) =>
                  (IO(wire.counts), IO.blocking(lastBlock)).tupled.flatMap { (after, block) =>
                    parts(wire, room, now.plusSeconds(86400), IO.pure(sized)).flatMap { rest =>
                      val all = (nanos, first.messages, after(4) - before(4)) +: rest
                      say(s"  a room of $count messages, parts of $part (load $at before, $load after): ${shown(all)}; the first part's unit: ${after(0) - before(0)} statements, its block $block")
                    }
                  }
                }
              }
            }
          }
        }
      } yield ()
    }
  }

  /** A batch of the projection of the largest bodies against the engine's bound of a unit. */
  private def bound: IO[Unit] = ClickHouseAdapter.database.use { database =>
    val shape = StoreShape.production(64L * 1024 * 1024, Limits.MaxBodyBytes)
    val random = new scala.util.Random(11L)
    // A body of the most bytes a configuration admits, of words.
    val largest = { val text = new StringBuilder; while (text.length < Limits.MaxBodyBytes - 16) text.append(s"word${random.nextInt(Words)} "); text.toString.trim }
    val limits = Fixtures.limits.copy(bodyBytes = Limits.MaxBodyBytes)
    def room(engine: ClickHouseEngine, id: String, count: Int): IO[Unit] = storageOf(engine, shape, lexical).flatMap { storage =>
      storage.chat.transaction { unit => unit.lockOrCreateRoom(id, Fixtures.RetentionDays, "writer", Start); member(unit, id, "writer", s"pi:$id") }
        .flatMap(writer => fill(storage.chat, id, writer, count, 16, _ => largest, seq => Start.plusMillis(seq.toLong), indexed = false))
    }
    def start(engine: ClickHouseEngine, wire: CountingWire, label: String): IO[Unit] = for {
      storage <- storageOf(engine, shape, lexical)
      timedStore = new TimedStore(storage.chat)
      world <- World.create(timedStore, limits)
      _ <- quiet
      at <- IO(load)
      (outcome, nanos, sent) <- counted(wire)(world.search.reproject.attempt)
      units = timedStore.taken(timedStore.writing)
      held <- storage.chat.read(_.searchIndex(RetrievalQuery(ponygirls.retrieval.Principals.of(Set("r:bound-a", "r:bound-b")), "word1", RetrievalMode.Lexical, Vector.empty, true, 0, 1,
        ponygirls.retrieval.EpochSeconds.fromInstant(Start), None), None).total)
      _ <- say(s"$label (load $at before, $load after): ${outcome.fold(error => s"FAILED ${StorageFailure.classOf(error).fold(error.getClass.getName)(_.code)}: ${error.getMessage}", _ => "ended well")} after ${f"${nanos / 1e9}%.1f"} s; $sent; " +
        s"its units that may write: ${units.map(ms).mkString(", ")} ms; messages the index finds by a word afterwards: $held")
    } yield ()
    engineOf(database).use { (engine, wire) =>
      say(s"a batch of the projection of the largest bodies (${largest.length} bytes each, ${blabber.retrieval.MessageProjection.chunkCount(largest, Projection.maxChunkBytes)} chunks of at most ${Projection.maxChunkBytes} bytes), shape $shape, load $load") *>
        room(engine, "bound-a", 256) *> start(engine, wire, "a start over one batch of 256 such messages, the engine's bound of a unit 60 s")
    }
  } *> ClickHouseAdapter.database.use { database =>
    // The same code, in a store of its own, under a bound of a unit that the batch crosses while it projects: what a
    // batch beyond the bound does.
    val shape = StoreShape.production(64L * 1024 * 1024, Limits.MaxBodyBytes)
    val random = new scala.util.Random(13L)
    val largest = { val text = new StringBuilder; while (text.length < Limits.MaxBodyBytes - 16) text.append(s"word${random.nextInt(Words)} "); text.toString.trim }
    engineOf(database).use { (engine, _) =>
      storageOf(engine, shape, lexical).flatMap { storage =>
        storage.chat.transaction { unit => unit.lockOrCreateRoom("bound-b", Fixtures.RetentionDays, "writer", Start); member(unit, "bound-b", "writer", "pi:bound-b") }
          .flatMap(writer => fill(storage.chat, "bound-b", writer, 64, 16, _ => largest, seq => Start.plusMillis(seq.toLong), indexed = false))
      }
    } *> engineOf(database, Engines.Units.copy(duration = 10.seconds)).use { (engine, wire) =>
      for {
        storage <- storageOf(engine, shape, lexical)
        world <- World.create(storage.chat, Fixtures.limits.copy(bodyBytes = Limits.MaxBodyBytes))
        _ <- quiet
        at <- IO(load)
        (outcome, nanos, sent) <- counted(wire)(world.search.reproject.attempt)
        held <- storage.chat.read(_.searchIndex(RetrievalQuery(ponygirls.retrieval.Principals.one("r:bound-b"), "word1", RetrievalMode.Lexical, Vector.empty, true, 0, 1,
          ponygirls.retrieval.EpochSeconds.fromInstant(Start), None), None).total)
        _ <- say(s"a start over one batch of 64 such messages, in a store of its own, with the engine's bound of a unit set to 10 s (load $at before, $load after): " +
          s"${outcome.fold(error => s"FAILED ${StorageFailure.classOf(error).fold(error.getClass.getName)(_.code)}", _ => "ended well")} after ${f"${nanos / 1e9}%.1f"} s; $sent; messages the index finds by a word afterwards: $held")
      } yield ()
    }
  }

  /** Retention's part of 256 messages of the largest body a configuration admits, each embedded by the worker in the
    * example's batches of four chunks: what a part costs where its sources hold many rows, and, counted from what the
    * engine measures of a row it deletes, from where on a part is more than a unit may change. */
  private def heavy: IO[Unit] = ClickHouseAdapter.database.flatMap(database => engineOf(database).map(database -> _)).use { case (database, (engine, wire)) =>
    val index = ClickHouseBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults)
    val shape = StoreShape.production(64L * 1024 * 1024, Limits.MaxBodyBytes)
    val random = new scala.util.Random(17L)
    val largest = { val text = new StringBuilder; while (text.length < Limits.MaxBodyBytes - 16) text.append(s"word${random.nextInt(Words)} "); text.toString.trim }
    val (room, messages, batch) = ("heavy", 256, 4)
    def lastBlock: String = {
      val row = database.rows("SELECT count() AS versions, sum(length(body) + length(key) + length(kind)) AS bytes FROM control WHERE seq = (SELECT max(seq) FROM control WHERE kind = 'commit')").head
      s"${row.whole("versions")} row versions, ${row.whole("bytes")} bytes of text"
    }
    for {
      storage <- storageOf(engine, shape, index)
      now <- IO.realTimeInstant
      writer <- storage.chat.transaction { unit => unit.lockOrCreateRoom(room, Fixtures.RetentionDays, "writer", now); member(unit, room, "writer", s"pi:$room") }
      _ <- fill(storage.chat, room, writer, messages, 4, _ => largest, seq => now.plusMillis(seq.toLong), indexed = true)
      embedding = new ScriptedEmbedding
      worker = SearchIndex.worker(storage.index.get, embedding.client, batch, 120, 500.millis, IO.realTimeInstant, _ => IO.unit)
      drain = { def more(done: Int): IO[Int] = worker.once.flatMap(worked => if (worked) more(done + 1) else IO.pure(done)); more(0) }
      (worked, embedded) <- timed(drain)
      accepted <- IO.blocking(database.rows("SELECT count() AS rows, max(lengthUTF8(key)) AS key FROM control WHERE kind = 'retrieval.accepted'").head)
      chunks = blabber.retrieval.MessageProjection.chunkCount(largest, Projection.maxChunkBytes)
      _ <- say(s"retention's part over the largest bodies with a profile: $worked messages of ${largest.length} bytes and $chunks chunks embedded by the worker in batches of $batch in ${f"${embedded / 1e9}%.0f"} s; " +
        s"the index holds ${accepted.whole("rows")} rows of accepted vectors, ${accepted.whole("rows") / messages} a message, load $load")
      _ <- quiet
      at <- IO(load)
      before <- IO(wire.counts)
      (part, nanos) <- timed(storage.chat.transaction { unit => unit.lockRoom(room); unit.expire(room, now.plusSeconds(86400)) })
      after <- IO(wire.counts)
      block <- IO.blocking(lastBlock)
      _ <- say(s"  a part of ${part.messages} such messages (load $at before, $load after): ${ms(nanos)} ms; ${after(0) - before(0)} statements, ${after(4) - before(4)} rows read; its block $block")
      // What the engine measures of a row a unit deletes: 512 bytes and the UTF-8 bytes of its kind and of its key.
      measure = 512L + "retrieval.accepted".length + accepted.whole("key")
      most = blabber.retrieval.MessageProjection.MaxSourceChunks.toLong
      _ <- say(s"  counted, not run: a deleted row of accepted vectors measures $measure bytes in a unit's block (its key is ${accepted.whole("key")} bytes here), and a unit may change ${UnitLimits.MaxBytes} bytes and ${UnitLimits.MaxRows} row versions. " +
        s"One source of the most chunks a configuration admits ($most), embedded in batches of one chunk: $most such rows, ${measure * most} bytes. " +
        s"A part is beyond a unit's bytes from ${UnitLimits.MaxBytes / measure} such rows on: ${UnitLimits.MaxBytes / measure / 256} a message for a part of 256, ${UnitLimits.MaxBytes / measure / 8} for a part of 8")
    } yield ()
  }

  def main(arguments: Array[String]): Unit = {
    val size = arguments.headOption.map(_.toInt).getOrElse(100000)
    val sections = arguments.lift(1).fold(Set("size", "profile", "bound"))(_.split(',').toSet)
    println(s"search measurements: sections ${sections.toVector.sorted.mkString(", ")}, load $load")
    def section(name: String, program: IO[Unit]): Unit = if (sections(name)) program.handleErrorWith(error => say(s"section $name FAILED: $error")).unsafeRunSync()
    section("bound", bound)
    section("heavy", heavy)
    section("profile", profile)
    section("size", large(size))
    println(s"search measurements: done, load $load")
  }
}
