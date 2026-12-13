package blabber.storage.clickhouse

import blabber.application.SearchService
import blabber.domain.*
import blabber.http.{Accounts, Routes}
import blabber.retrieval.{MessageIndexer, PartBounds}
import blabber.storage.{ChatStore, ChatTransaction, HistoryPage, NewParticipant, Pending, Reading, SessionPull}
import blabber.support.{ChatSuite, ClickHouseAdapter, Fixtures, NoAccounts, World}
import blabber.support.Fixtures.{Alice, AlicePerson, Bob, MainRoom, RetentionDays, Start, agentOf}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, EngineConfig, Engines, Fault, FaultProxy, Held, KeyRange, TestDatabase, UnitLimits, Wire, WireAnswer, WireRequest}
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What only Blabber's storage on ClickHouse has, and what stands there in the place of PostgreSQL's waits
  * (`PostgresSemanticsSuite`): two engines over one database (two processes), where of two units that read the same
  * state one commits and the other fails `conflict-with-writer`; a unit held after its opening read, which reads the
  * state it opened at whatever commits meanwhile, and in one process holds the units that may write behind it; a
  * commit whose outcome the engine could not learn; the server killed around a commit; the engine's bounds of a
  * unit; the store's layout with production's bucket, a room's participants in pages and retention in the adapter's
  * own parts; and what the adapter asks of the engine for an operation, statement by statement. */
final class ClickHouseStorageSuite extends ChatSuite {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  private val Everything = Reader("root", anyRoom = true, othersDirect = true)
  private def storage(engine: ClickHouseEngine, shape: StoreShape = ClickHouseAdapter.Shape): ClickHouseBlabberStorage = ClickHouseAdapter.storage(engine, NoAccounts, shape = shape)
  private def migrated(engine: ClickHouseEngine, shape: StoreShape = ClickHouseAdapter.Shape): IO[ClickHouseBlabberStorage] = { val built = storage(engine, shape); built.migrate.as(built) }
  /** One process: a database, an engine over it and the storage laid out. */
  private def one(shape: StoreShape = ClickHouseAdapter.Shape): Resource[IO, (TestDatabase, ClickHouseBlabberStorage)] =
    ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).evalMap(migrated(_, shape)).map(database -> _))
  /** Two processes: two engines over one database, each with a storage of its own. */
  private def two: Resource[IO, (TestDatabase, ClickHouseBlabberStorage, ClickHouseBlabberStorage)] = for {
    database <- ClickHouseAdapter.database
    first <- ClickHouseAdapter.engine(database).evalMap(migrated(_))
    second <- ClickHouseAdapter.engine(database).evalMap(migrated(_))
  } yield (database, first, second)
  /** Where a unit stops after its opening read, holding its state, until the case lets its work go on. */
  private final class Gate {
    val opened = new CountDownLatch(1)
    val go = new CountDownLatch(1)
    def pass(): Unit = { opened.countDown(); Engines.await(go) }
  }
  /** A gate that holds nothing. */
  private def open: Gate = { val gate = new Gate; gate.go.countDown(); gate }
  private def awaited(latch: CountDownLatch): IO[Unit] = IO.blocking(Engines.await(latch))
  /** Both units open on the same state; then both go on. */
  private def together[A, B](first: Gate => IO[A], second: Gate => IO[B]): IO[(Either[Throwable, A], Either[Throwable, B])] = {
    val (one, other) = (new Gate, new Gate)
    for {
      left <- first(one).attempt.start
      right <- second(other).attempt.start
      _ <- awaited(one.opened) *> awaited(other.opened)
      _ <- IO { one.go.countDown(); other.go.countDown() }
      outcomes <- (left.joinWithNever, right.joinWithNever).tupled
    } yield outcomes
  }
  private def classOf(outcome: Either[Throwable, Any]): Option[StorageFailureClass] = outcome.left.toOption.flatMap(StorageFailure.classOf)
  private def session(unit: ChatTransaction, owner: String, key: String, room: String = MainRoom): Participant = {
    val found = unit.lockOrCreateRoom(room, RetentionDays, owner, Start)
    unit.insertParticipant(NewParticipant(found.id, owner, key.replace(':', '-'), ParticipantKind.Agent, "", Some(agentOf(key)), Some(key), "", Accept.Room, found.lastSeq, Some(Start), Start))
  }
  /** The next message of the sender's room, under `request`. */
  private def append(unit: ChatTransaction, sender: Participant, body: String, request: String, at: java.time.Instant = Start): Int = {
    val head = unit.lockRoom(sender.room).getOrElse(fail("the room is absent")).lastSeq
    unit.appendMessage(Message(sender.room, head + 1, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None,
      Vector.empty, body, None, at), Some(request), Vector.empty)
    head + 1
  }
  private def bodies(store: ChatStore, room: String = MainRoom): IO[Vector[String]] = store.read(_.history(room, Everything, HistoryPage.Newest, 100).fold(Vector.empty)(_.messages.map(_.body)))
  private def head(database: TestDatabase): Long = database.rows("SELECT ifNull(max(seq), 0) AS head FROM control WHERE kind = 'commit'").head.whole("head")
  private def versions(database: TestDatabase, kind: String): Long =
    database.rows(s"SELECT count() AS versions FROM control WHERE kind = '$kind'").head.whole("versions")

  test("migrate lays an empty store out with the storage's bucket and, made again, writes nothing; a storage built with another bucket finds the store's own; a layout of another number is refused and nothing is written") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      def bucket: IO[Option[Int]] = engine.read(StoreLayout.read)
      for {
        _ <- storage(engine).migrate
        laid <- (bucket, IO(head(database))).tupled
        _ <- storage(engine).migrate
        again <- IO(head(database))
        _ = assertEquals((laid._1, again), (Some(16), laid._2), "the layout's row holds the bucket, and a second migrate takes no slot")
        // A storage of production's shape over the same store keeps the store's bucket: its messages are found.
        suite = storage(engine)
        sender <- suite.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- suite.chat.transaction(append(_, sender, "kept under the store's own bucket", "r1"))
        other = storage(engine, StoreShape.production(64L * 1024 * 1024, 8192))
        _ <- other.migrate
        read <- (bucket, other.chat.read(_.message(MainRoom, 1).map(_.body)), bodies(other.chat)).tupled
        _ = assertEquals(read, (Some(16), Some("kept under the store's own bucket"), Vector("kept under the store's own bucket")))
        // Another layout: refused, by migrate and by a unit of a process that has not read the layout yet.
        _ <- engine.write(_.put(ponygirls.clickhouse.Row(BlabberKinds.Layout, BlabberKinds.LayoutKey, """{"layout":2,"bucket":16}""", ponygirls.clickhouse.Columns.empty)))
        before <- IO(head(database))
        refused <- storage(engine).migrate.attempt
        unread <- storage(engine).chat.read(_.message(MainRoom, 1)).attempt
        after <- IO(head(database))
        _ = assertEquals((refused, unread, after), (Left(ConfigFault("unknown database migration")), Left(ConfigFault("unknown database migration")), before))
      } yield ()
    })
  }

  test("what PostgreSQL's unique keys refuse, a read at the unit's head refuses here, and nothing of the refused unit exists: a second participant of a room, an owner and a session key; a second person of a room and an owner; a second active holder of a handle; a second message of a sender and a request id; a sequence that is not the head plus one; a sender that is a participant of another room") {
    run(one().use { (_, storage) =>
      def refused(work: ChatTransaction => Any): IO[Option[String]] = storage.chat.transaction { unit => work(unit); () }.attempt.map(_.left.toOption.map(_.getMessage))
      val person = NewParticipant(MainRoom, "alice", Syntax.PersonNick, ParticipantKind.Human, "Alice", None, None, "", Accept.Room, 0, None, Start)
      for {
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        elsewhere <- storage.chat.transaction(session(_, "bob", "pi:b1", room = "another-room"))
        _ <- storage.chat.transaction(append(_, alice, "stored once", "r1"))
        _ <- storage.chat.transaction(_.insertParticipant(person))
        answers <- Vector[ChatTransaction => Any](
          unit => session(unit, "alice", "pi:a1"),
          // A person that has left holds no handle, and is still the one person of its owner in the room.
          unit => { unit.leave(unit.person(MainRoom, "alice").getOrElse(fail("the person is absent")).id, Start.plusSeconds(1)); unit.insertParticipant(person) },
          // The handle alice/pi-a1 is held by the active session pi:a1.
          _.insertParticipant(NewParticipant(MainRoom, "alice", "pi-a1", ParticipantKind.Agent, "", Some(agentOf("pi:a2")), Some("pi:a2"), "", Accept.Room, 0, None, Start)),
          unit => append(unit, alice, "under a request id that is taken", "r1"),
          unit => unit.appendMessage(Message(MainRoom, 5, MessageKind.Chat, "alice", Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None, Vector.empty,
            "beyond the head", None, Start), Some("r5"), Vector.empty),
          unit => append(unit, elsewhere.copy(room = MainRoom), "from a participant of another room", "r6")).traverse(refused)
        _ = assertEquals(answers, Vector("session key taken", "second person", "active handle taken", "request id taken", "sequence is not the head plus one",
          "participant of another room").map(invariant => Option("store invariant: " + invariant)))
        left <- storage.chat.read(view => (view.participants(MainRoom).map(p => p.nick -> p.active), view.room(MainRoom).map(_.lastSeq), view.postByRequest(alice.id, "r1").map(_.message.body), view.postByRequest(alice.id, "r5")))
        _ = assertEquals(left, (Vector("pi-a1" -> true, Syntax.PersonNick -> true), Some(1), Some("stored once"), None))
      } yield ()
    })
  }

  test("two processes create one room on the same state: one creates it with its participant, the other fails conflict-with-writer and nothing of it exists; made again it finds the room, and its participant gets the next id") {
    run(two.use { (_, first, second) =>
      def attach(storage: ClickHouseBlabberStorage, owner: String)(gate: Gate): IO[Participant] = storage.chat.transaction { unit =>
        unit.lockOrCreateRoom(MainRoom, RetentionDays, owner, Start)
        gate.pass()
        session(unit, owner, "pi:" + owner)
      }
      for {
        outcomes <- together(attach(first, "alice"), attach(second, "bob"))
        winners = Vector(outcomes._1, outcomes._2).flatMap(_.toOption)
        _ = assertEquals((winners.size, Vector(classOf(outcomes._1), classOf(outcomes._2)).flatten), (1, Vector(StorageFailureClass.ConflictWithWriter)))
        left <- first.chat.read(view => (view.room(MainRoom).map(_.createdBy), view.participants(MainRoom).map(_.owner)))
        _ = assertEquals(left, (Some(winners.head.owner), Vector(winners.head.owner)))
        loser = if (winners.head.owner == "alice") "bob" else "alice"
        again <- attach(if (loser == "bob") second else first, loser)(open)
        now <- second.chat.read(view => (view.room(MainRoom).map(_.createdBy), view.participants(MainRoom).map(p => p.owner -> p.id)))
        _ = assertEquals((again.id, now), (winners.head.id + 1, (Some(winners.head.owner), Vector(winners.head.owner -> winners.head.id, loser -> again.id))))
      } yield ()
    })
  }

  test("two processes post to one room on the same head: one message is stored, the other unit fails conflict-with-writer and nothing of it exists; made again it reads the new head, and the sequence order is the commit order") {
    run(two.use { (_, first, second) =>
      def post(storage: ClickHouseBlabberStorage, sender: Participant, body: String)(gate: Gate): IO[Int] = storage.chat.transaction { unit =>
        unit.lockRoom(MainRoom)
        gate.pass()
        append(unit, sender, body, "request of " + body)
      }
      for {
        alice <- first.chat.transaction(session(_, "alice", "pi:a1"))
        bob <- first.chat.transaction(session(_, "bob", "pi:b1"))
        outcomes <- together(post(first, alice, "from the first process"), post(second, bob, "from the second process"))
        _ = assertEquals((Vector(outcomes._1, outcomes._2).flatMap(_.toOption), Vector(classOf(outcomes._1), classOf(outcomes._2)).flatten), (Vector(1), Vector(StorageFailureClass.ConflictWithWriter)))
        lost = if (outcomes._1.isLeft) (first, alice, "from the first process") else (second, bob, "from the second process")
        stored <- bodies(first.chat)
        _ = assertEquals(stored.size, 1, "nothing of the refused unit exists")
        again <- post(lost._1, lost._2, lost._3)(open)
        all <- bodies(second.chat)
        _ = assertEquals((again, all), (2, stored :+ lost._3))
      } yield ()
    })
  }

  test("a pull of one process and a detach of its session by another on the same state: the detach commits, the pull is decided again in its step after it, its caller judged a second time, and answers empty and records nothing; made again it answers empty, and no acknowledgement of a participant that left exists") {
    run(two.use { (_, first, second) =>
      for {
        alice <- first.chat.transaction(session(_, "alice", "pi:a1"))
        bob <- first.chat.transaction(session(_, "bob", "pi:b1"))
        _ <- first.chat.transaction(append(_, bob, "not acknowledged by a pull that lost", "r1"))
        gate = new Gate
        judged = new java.util.concurrent.atomic.AtomicInteger(0)
        asked = SessionPull(MainRoom, "alice", "pi:a1", 1, 10, Start.plusSeconds(5), Some(Activity.Busy))
        // The judgement is asked after the pull read its participant: the pull holds its state there.
        pulling <- first.chat.pull(asked, _ => { judged.incrementAndGet(); gate.pass() }).attempt.start
        _ <- awaited(gate.opened)
        _ <- second.chat.transaction(_.leave(alice.id, Start.plusSeconds(3)))
        _ <- IO(gate.go.countDown())
        refused <- pulling.joinWithNever
        recorded <- second.chat.read(_.participants(MainRoom).find(_.id == alice.id).map(p => (p.active, p.ackedSeq, p.lastSeenAt, p.activity)))
        again <- first.chat.pull(asked, _ => ())
        // The answer was read in the state before the detach; the step, a unit that began after it, found the
        // participant written, decided the pull again and judged its caller again: empty, and nothing of it exists.
        _ = assertEquals((refused, judged.get, recorded, again), (Right(Option.empty[Pending]), 2, Some((false, 0, Some(Start), Activity.Unknown)), Option.empty[Pending]))
      } yield ()
    })
  }

  test("a unit that only reads, held after its first read while a post commits, goes on reading the state it opened at: the head, the roster and the history are of one state; it held no writer back, and a unit that begins afterwards reads the post") {
    run(one().use { (_, storage) =>
      val gate = new Gate
      for {
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- storage.chat.transaction(append(_, alice, "before the read opened", "r1"))
        reading <- storage.chat.read { view =>
          val first = view.room(MainRoom).map(_.lastSeq)
          gate.pass()
          (first, view.readableRooms(Everything).get(MainRoom), view.history(MainRoom, Everything, HistoryPage.Newest, 10).map(read => read.head -> read.messages.map(_.body)),
            view.pending(alice.copy(id = 0L), 0, 2, 10).map(_.messages.size))
        }.start
        _ <- awaited(gate.opened)
        // The post does not wait for the unit that reads.
        _ <- storage.chat.transaction(append(_, alice, "while the read was open", "r2"))
        _ <- IO(gate.go.countDown())
        held <- reading.joinWithNever
        later <- storage.chat.read(_.room(MainRoom).map(_.lastSeq))
        _ = assertEquals((held, later), ((Some(1), Some(1), Some(1 -> Vector("before the read opened")), Some(1)), Some(2)))
      } yield ()
    })
  }

  test("in one process a unit that may write, held after its opening read, holds the next such unit behind it and no unit that only reads: when it goes on, the next reads what it left, and neither fails") {
    run(one().use { (_, storage) =>
      val gate = new Gate
      for {
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        first <- storage.chat.transaction { unit => unit.lockRoom(MainRoom); gate.pass(); append(unit, alice, "first", "r1") }.start
        _ <- awaited(gate.opened)
        second <- storage.chat.transaction(append(_, alice, "second", "r2")).start
        // A unit that only reads is answered while both wait: it reads the state before either.
        between <- storage.chat.read(_.room(MainRoom).map(_.lastSeq))
        ended <- second.join.as(true).timeoutTo(300.millis, IO.pure(false))
        _ <- IO(gate.go.countDown())
        seqs <- (first.joinWithNever, second.joinWithNever).tupled
        all <- bodies(storage.chat)
        _ = assertEquals((between, ended, seqs, all), (Some(0), false, (1, 2), Vector("first", "second")))
      } yield ()
    })
  }

  /** A storage whose engine's statements travel through a proxy before the owned server. */
  private def proxied(units: UnitLimits): Resource[IO, (TestDatabase, ClickHouseBlabberStorage, FaultProxy)] = for {
    database <- ClickHouseAdapter.database
    proxy <- Resource.make(IO(new FaultProxy(database.server.uri)))(proxy => IO.blocking(proxy.close()))
    config = Engines.config(database, units)
    engine <- ClickHouseAdapter.engine(database, config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
    built <- Resource.eval(migrated(engine))
  } yield (database, built, proxy)

  // Real time: how long a unit waits for a place of the background's admission, given short through the storage's
  // admissions; the production value is held by the next case.
  test("the background is the same store behind an admission of its units that only read: with each of its places held by an open unit, one more read through it waits, while a read and a pull through chat are answered and a part of retention through the background commits; a read beyond those that may wait is refused admission-full at once; the one that waits fails admission-timeout when it has waited as long as the admission says, and not before; and when a place is free a read through the background is answered") {
    val wait = 600.millis
    val admissions = ClickHouseAdapter.Admissions.copy(background = AdmissionConfig(2, 1, wait))
    run(ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).evalMap { engine =>
      val built = ClickHouseAdapter.storage(engine, NoAccounts, admissions = admissions)
      built.migrate.as(built)
    }.use { storage =>
      val gates = Vector.fill(2)(new Gate)
      for {
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- storage.chat.transaction(append(_, alice, "stored before", "r1"))
        holding <- gates.traverse(gate => storage.background.read(_ => gate.pass()).start)
        _ <- gates.traverse_(gate => awaited(gate.opened))
        began <- IO.monotonic
        waiting <- storage.background.read(_.roomIds).attempt.flatMap(outcome => IO.monotonic.map(outcome -> _)).start
        _ <- eventually("a third unit of the background waits for a place")(storage.backgroundReads.map(_ == 3))
        refused <- storage.background.read(_.roomIds).attempt
        // Beside the background's held places: the requests' store reads and pulls, and the background's own unit that may write commits.
        read <- storage.chat.read(_.roomIds)
        pulled <- storage.chat.pull(SessionPull(MainRoom, "alice", "pi:a1", 1, 10, Start.plusSeconds(5), None), _ => ())
        part <- storage.background.transaction(_.expire(MainRoom, Start.plusSeconds(10)))
        timed <- waiting.joinWithNever
        _ = assertEquals((refused.left.toOption, read, pulled.map(_.head), (part.messages, part.more), timed._1.left.toOption, timed._2 - began >= wait),
          (Option[Throwable](RuntimeFailure("admission-full")), Vector(MainRoom), Some(1), (1, false), Option[Throwable](RuntimeFailure("admission-timeout")), true))
        _ <- IO(gates.foreach(_.go.countDown())) *> holding.traverse_(_.joinWithNever)
        free <- (storage.background.read(_.roomIds), storage.backgroundReads).tupled
        _ = assertEquals(free, (Vector(MainRoom), 0))
      } yield ()
    })
  }

  test("collection inventory shares the background reader's place and gives it back before the pass") {
    val admissions = ClickHouseAdapter.Admissions.copy(background = AdmissionConfig(1, 0, StoreAdmissions.Wait))
    val opened = for {
      db <- ClickHouseAdapter.database
      proxy <- Resource.make(IO(new FaultProxy(db.server.uri)))(proxy => IO.blocking(proxy.close()))
      config = Engines.config(db, Engines.Units)
      engine <- ClickHouseAdapter.engine(db, config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
    } yield (engine, proxy)
    run(opened.use { (engine, proxy) =>
      val readers = new Places(admissions.background)
      val built = new ClickHouseBlabberStorage(engine, ClickHouseAdapter.index(ponygirls.auth.IndexingPolicy.defaults), NoAccounts,
        java.time.Clock.systemUTC(), ClickHouseAdapter.Shape, admissions, StepHook.None, readers)
      val collection = new StoreCollection(engine, readers)
      val reading = new Gate
      val granting = new Gate
      val check = (call: ponygirls.clickhouse.WireCall) => call.text.startsWith("CHECK GRANT ALTER DELETE ON")
      for {
        _ <- built.migrate
        _ <- built.background.read(_ => reading.pass()).background.use { _ =>
          (for {
            _ <- awaited(reading.opened)
            refused <- collection.once.attempt
            foreground <- built.chat.read(_.roomIds)
            _ = assertEquals(refused.left.toOption, Option[Throwable](RuntimeFailure("admission-full")))
            _ = assertEquals(foreground, Vector.empty)
            _ = assert(!proxy.calls.exists(check))
          } yield ()).guarantee(IO(reading.go.countDown()))
        }
        _ <- IO(proxy.arm(check, Fault.Pause(granting.opened, granting.go)))
        _ <- collection.once.background.use { answer =>
          (for {
            _ <- awaited(granting.opened)
            next <- built.background.read(_.roomIds)
            _ = assertEquals(next, Vector.empty)
          } yield ()).guarantee(IO(granting.go.countDown())) *> answer.flatMap(_.embedNever).map(pass => assert(pass.stageFloor > 0))
        }
      } yield ()
    })
  }

  test("a read through the background that waits for a place and is cancelled leaves the line at once, while each of the places is still held by an open unit: whoever cancelled it has returned and the background counts it no longer; a read that comes where it stood is admitted to the line, where a read beyond the line was refused admission-full before, and it is answered when one of the two units has ended, the other still open") {
    // The wait's time is the longest an admission takes: nothing in this case is the end of a wait's time.
    val admissions = ClickHouseAdapter.Admissions.copy(background = AdmissionConfig(2, 1, 10.minutes))
    run(ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).evalMap { engine =>
      val built = ClickHouseAdapter.storage(engine, NoAccounts, admissions = admissions)
      built.migrate.as(built)
    }.use { storage =>
      val gates = Vector.fill(2)(new Gate)
      for {
        _ <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        holding <- gates.traverse(gate => storage.background.read(_ => gate.pass()).start)
        _ <- gates.traverse_(gate => awaited(gate.opened))
        waiting <- storage.background.read(_.roomIds).start
        _ <- eventually("a third unit of the background waits for a place")(storage.backgroundReads.map(_ == 3))
        beyond <- storage.background.read(_.roomIds).attempt
        canceller <- waiting.cancel.start
        // Asked for no longer than half the time for which the fixture lets a unit stay open: both still are then.
        returned <- canceller.join.as(true).timeoutTo(10.seconds, IO.pure(false))
        counted <- storage.backgroundReads
        open <- holding.traverse(unit => unit.join.as(false).timeoutTo(1.milli, IO.pure(true)))
        _ = assertEquals((returned, counted, open), (true, 2, Vector(true, true)), "whoever cancelled the waiting read has returned, the background counts the two open units alone, and both are open")
        replacement <- storage.background.read(_.roomIds).attempt.start
        _ <- eventually("the read that came where it stood waits for a place")(storage.backgroundReads.map(_ == 3))
        // One of the two units ends; the other is still open.
        _ <- IO(gates(0).go.countDown()) *> holding(0).joinWithNever
        answered <- replacement.joinWithNever
        other <- storage.backgroundReads
        _ <- IO(gates(1).go.countDown()) *> holding(1).joinWithNever
        free <- storage.backgroundReads
        _ = assertEquals((beyond.left.toOption, answered, other, free), (Option[Throwable](RuntimeFailure("admission-full")), Right(Vector(MainRoom)), 1, 0))
      } yield ()
    })
  }

  test("a serving process's admissions follow the connections its listener takes: as many units that only read, units that may write (and 16 more for what no connection waits for) and pulls may wait as there are connections, 32 units read at once and 8 of them are the background's, each waits 30 s at the most, and the engine's configuration has the first two; the largest listener's stay within what an admission holds") {
    run(ClickHouseAdapter.database.use { database => IO {
      val production = EngineConfig.production(ClickHouseAdapter.config(database).endpoint)
      val admissions = StoreAdmissions.production(1000)
      assertEquals(admissions, StoreAdmissions(AdmissionConfig(32, 1000, 30.seconds), AdmissionConfig(1, 1016, 30.seconds), pulls = 1000, background = AdmissionConfig(8, 1000, 30.seconds)))
      val over = admissions.over(production)
      assertEquals((over.readers, over.writers, over.copy(readers = production.readers, writers = production.writers)), (admissions.readers, admissions.writers, production))
      over.validate()
      val largest = StoreAdmissions.production(65536)
      assertEquals((largest.readers.maxQueued, largest.writers.maxQueued, largest.pulls, largest.background.maxQueued), (65536, 65536, 65536, 65536))
      largest.over(production).validate()
    } })
  }

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  test("a post whose commit landed while its answer was lost, the server down beyond the unit's deadline: the service is told outcome-unknown, not that nothing was stored; sent again under its request id it is answered with the stored message, and one message exists") {
    run(proxied(Engines.Units.copy(duration = 2.seconds)).use { (database, storage, proxy) =>
      val killed = new CountDownLatch(1)
      for {
        world <- World.create(storage.chat, Fixtures.limits)
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { database.server.kill(); killed.countDown() })))
        pending <- world.post(Alice, "pi:a1", "stored once", requestId = "the-request").attempt.start
        _ <- awaited(killed)
        unknown <- pending.joinWithNever
        _ <- IO.blocking(database.server.start())
        again <- world.post(Alice, "pi:a1", "stored once", requestId = "the-request")
        all <- world.all()
        _ = assertEquals((classOf(unknown), again.seq, again.replayed, all.map(_.body), proxy.unused), (Some(StorageFailureClass.OutcomeUnknown), 1, true, Vector("stored once"), 0))
      } yield ()
    })
  }

  test("the server is killed before a post's block is whole there: the post fails as a store that is unavailable, without a class and never as a conflict; after the restart no message, no request row and no head of it exist, and the post made again is whole") {
    run(proxied(Engines.Units).use { (database, storage, proxy) =>
      val held = new Held
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        world <- World.create(storage.chat, Fixtures.limits)
        _ <- world.attach(Alice, "pi:a1", "api")
        // The first attempt reaches the server without its last bytes; the repeat waits in the proxy until the server is dead.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.Hold(held)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        pending <- world.post(Alice, "pi:a1", "not stored", requestId = "the-request").attempt.start
        _ <- awaited(held.arrived) *> awaited(parked)
        _ <- IO.blocking { database.server.kill(); gate.countDown(); held.abandon(); database.server.start() }
        absent <- pending.joinWithNever
        _ = assertEquals(absent.left.toOption.map { case failure: ClickHouseFailure => (failure.code, StorageFailure.classOf(failure)); case other => (other.toString, None) },
          Some(("store-unavailable", None)))
        nothing <- storage.chat.read(view => (view.room(MainRoom).map(_.lastSeq), view.message(MainRoom, 1), view.participants(MainRoom).flatMap(p => view.postByRequest(p.id, "the-request"))))
        _ = assertEquals(nothing, (Some(0), None, Vector.empty))
        again <- world.post(Alice, "pi:a1", "stored after the restart", requestId = "the-request")
        all <- world.all()
        _ = assertEquals((again.seq, again.replayed, all.map(_.body)), (1, false, Vector("stored after the restart")))
      } yield ()
    })
  }

  // Real time against the server's clock: the unit's duration, given short through the engine's configuration.
  test("the engine's bounds of a unit reach the caller as their classes, and nothing of such a unit exists: a unit that outlives the bound from its opening read fails unit-too-long, one that changes more rows than a block may hold fails unit-too-large") {
    run(ClickHouseAdapter.database.use { database =>
      val limits = Engines.Units.copy(duration = 1.second, rows = 12)
      ClickHouseAdapter.engine(database, Engines.config(database, limits)).evalMap(migrated(_)).use { storage =>
        def now: Long = database.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")
        for {
          alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
          late <- storage.chat.transaction { unit =>
            unit.lockRoom(MainRoom)
            val opened = now
            while (now <= opened + 1500) Thread.sleep(20)
            append(unit, alice, "too late", "r1")
          }.attempt
          large <- storage.chat.transaction(unit => (1 to 5).map(n => append(unit, alice, s"one of too many $n", s"many-$n")).last).attempt
          left <- bodies(storage.chat)
          whole <- storage.chat.transaction(append(_, alice, "within both bounds", "r2"))
          _ = assertEquals((classOf(late), classOf(large), left, whole), (Some(StorageFailureClass.UnitTooLong), Some(StorageFailureClass.UnitTooLarge), Vector.empty, 1))
        } yield ()
      }
    })
  }

  test("production's bucket of 1 024: 1 030 messages appended in one unit through the port are read across the boundary by their sequences, by ranges in both directions, by the count over the buckets' typed columns and by the size of a body; retention deletes 256 a call") {
    val shape = StoreShape.production(64L * 1024 * 1024, Fixtures.limits.bodyBytes)
    run(one(shape).use { (database, storage) =>
      val large = "x" * 3000
      for {
        _ <- IO(assertEquals(shape, StoreShape(1024, 256, 256, 256, 64L * 1024 * 1024, Fixtures.limits.bodyBytes)))
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        bob <- storage.chat.transaction(session(_, "bob", "pi:b1"))
        _ <- storage.chat.transaction { unit =>
          unit.lockRoom(MainRoom)
          (1 to 1030).foreach(seq => unit.appendMessage(Message(MainRoom, seq, MessageKind.Chat, "alice", Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None,
            if (seq % 2 == 0) Vector(Recipient(bob.id, "bob", bob.handle.text)) else Vector.empty, if (seq == 1025) large else s"message $seq", None, Start.plusSeconds(seq.toLong)),
            Some(s"request-$seq"), Vector.empty))
        }
        keys = database.rows("SELECT key FROM control WHERE kind = 'blabber.message' ORDER BY key").map(_.text("key"))
        _ = assertEquals((keys.size, keys(1022), keys(1023), keys.last), (1030, "deploy-sync/0000000/0000001023", "deploy-sync/0000001/0000001024", "deploy-sync/0000001/0000001030"))
        read <- storage.chat.read { view =>
          (view.message(MainRoom, 1023).map(_.body), view.message(MainRoom, 1024).map(_.to.map(_.owner)), view.postByRequest(alice.id, "request-1025").map(_.message.seq),
            view.history(MainRoom, Everything, HistoryPage.Before(1028), 6).map(_.messages.map(_.seq)), view.history(MainRoom, Everything, HistoryPage.After(1020), 6).map(h => h.messages.map(_.seq) -> h.more),
            view.chatMessages(MainRoom, Some("alice"), 1019, 8).map(_.seq), view.chatMessagesOf(3000).map(_.seq),
            // Bob's pull from the beginning: everything is deliverable to him. One that accepts only his own account's: nothing.
            view.pending(bob, 0, 1030, 5).map(p => (p.messages.map(_.seq), p.omitted)), view.pending(bob.copy(accept = Accept.Own), 0, 1030, 5).map(p => (p.messages.size, p.omitted)),
            // A third participant gets what was sent to the room alone: every second message.
            view.pending(bob.copy(id = bob.id + 100), 3, 1027, 4).map(p => (p.messages.map(_.seq), p.omitted)))
        }
        _ = assertEquals(read, (Some("message 1023"), Some(Vector("bob")), Some(1025), Some(Vector(1022, 1023, 1024, 1025, 1026, 1027)), Some(Vector(1021, 1022, 1023, 1024, 1025, 1026) -> true),
          Vector(1020, 1021, 1022, 1023, 1024, 1025, 1026, 1027), Vector(1025), Some((Vector(1026, 1027, 1028, 1029, 1030), 1025)), Some((0, 0)), Some((Vector(1021, 1023, 1025, 1027), 508))))
        // The cutoff is two parts and three seconds after the start: the messages created before it are two parts and two more.
        cutoff = Start.plusSeconds(2L * shape.expiryPart + 3)
        parts <- (1 to 2).toVector.traverse(_ => storage.chat.transaction { unit => unit.lockRoom(MainRoom); unit.expire(MainRoom, cutoff) })
        oldest <- storage.chat.read(_.history(MainRoom, Everything, HistoryPage.After(0), 2).map(_.messages.map(_.seq)))
        _ = assertEquals((parts.map(part => (part.messages, part.participants, part.more)), oldest), (Vector((256, 0, true), (256, 0, true)), Some(Vector(513, 514))))
      } yield ()
    })
  }

  test("a room of more participants than a page is read to its end, a page a statement: all of them in the order of their creation, a handle's active holder found on a later page, a session's participant found by its key alone") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.recorded(database)).use { (engine, wire) =>
      val built = storage(engine, ClickHouseAdapter.Shape.copy(participantPage = 3))
      for {
        _ <- built.migrate
        made <- (1 to 10).toVector.traverse(n => built.chat.transaction(session(_, s"owner$n", s"pi:s$n")))
        _ <- built.chat.transaction(_.leave(made(4).id, Start.plusSeconds(1)))
        before <- IO(wire.requests.size)
        listed <- built.chat.transaction(unit => unit.lockRoom(MainRoom).map(_ => unit.participants(MainRoom).map(p => p.id -> p.active)))
        entering = wire.requests.drop(before).map(ClickHouseStorageSuite.named)
        _ = assertEquals(listed, Some(made.map(p => p.id -> (p.id != made(4).id))))
        _ = assertEquals(entering, List("opening read", "several reads", "several reads", "several reads", "several reads"), "ten participants in pages of three, the room and its head in the first")
        // The holder of the handle is on the last page of the room's keys (owner9); a second active holder is refused there.
        taken <- built.chat.transaction { unit =>
          val found = unit.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
          unit.insertParticipant(NewParticipant(found.id, "owner9", "pi-s9", ParticipantKind.Agent, "", Some(agentOf("pi:other")), Some("pi:other"), "", Accept.Room, 0, None, Start))
        }.attempt
        _ = assertEquals(taken.left.toOption.map(_.getMessage), Some("store invariant: active handle taken"))
        from <- IO(wire.requests.size)
        found <- built.chat.read(_.participantBySession(MainRoom, "owner7", "pi:s7").map(_.id))
        _ = assertEquals((found, wire.requests.drop(from).map(ClickHouseStorageSuite.named)), (Some(made(6).id), List("opening read", "several reads")))
      } yield ()
    })
  }

  test("a pass removes expired message and projection bytes after their horizons, preserving the retained history") {
    val horizon = 5.seconds
    val opened = ClickHouseAdapter.database.flatMap(db => ClickHouseEngine.resource(Engines.collecting(db, 2.seconds, horizon, horizon)).map(db -> _))
    run(opened.use { (db, engine) =>
      val collect = new StoreCollection(engine, new Places(ClickHouseAdapter.Admissions.background))
      val expired = "collectionexpired"
      val retained = "collectionretained"
      val cutoff = Start.plusSeconds(1)
      def count(table: String, condition: String): IO[Long] =
        IO.blocking(db.rows(s"SELECT count() AS n FROM $table WHERE $condition").head.whole("n"))
      def counts = (count("control", s"kind = '${BlabberKinds.Message}'"),
        count("control", s"kind = '${BlabberKinds.Message}' AND position(body, '$expired') > 0"),
        count("retrieval_chunks_v3", s"position(body, '$expired') > 0")).tupled
      val indexer = new MessageIndexer(Fixtures.Projection, PartBounds.Production)
      def posted(unit: ChatTransaction, sender: Participant, body: String, at: java.time.Instant): Unit = {
        val seq = append(unit, sender, body, body, at)
        indexer.stored(unit, unit.lockRoom(MainRoom).get, unit.message(MainRoom, seq).get)
      }
      for {
        built <- migrated(engine)
        sender <- built.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- built.chat.transaction(posted(_, sender, expired, Start))
        _ <- built.chat.transaction(posted(_, sender, retained, cutoff.plusSeconds(1)))
        expiry <- built.background.transaction { unit => unit.lockRoom(MainRoom); unit.expire(MainRoom, cutoff) }
        deleted <- engine.read(_.head)
        early <- collect.once
        _ = assert(early.floorAfter < deleted, early.line)
        before <- counts
        kept <- bodies(built.chat)
        _ <- IO.sleep(horizon * 2 + 500.millis)
        pass <- collect.once
        after <- counts
        still <- bodies(built.chat)
      } yield {
        assertEquals(expiry.messages, 1)
        assertEquals((kept, still), (Vector(retained), kept))
        assertEquals((before._1, before._2), (3L, 1L))
        assert(before._3 > 0, "the expired projection is still staged before its horizon")
        assertEquals(after, (1L, 0L, 0L))
        assertEquals((pass.ended, pass.unfinished, pass.floorAfter >= deleted), (Nil, Nil, true))
        assertEquals(pass.staged.getOrElse("retrieval_chunks_v3", 0L), before._3)
      }
    })
  }

  test("retention in the adapter's own parts: a call deletes at most a part of messages, those created first, with their request rows, and then participants that left; it answers more exactly while something is left, and a participant's owner without another in the room is a member no longer while chat data still names it") {
    run(one(ClickHouseAdapter.Shape.copy(expiryPart = 3)).use { (database, storage) =>
      val cutoff = Start.plusSeconds(100)
      for {
        alice <- storage.chat.transaction(session(_, "alice", "pi:a1"))
        bob <- storage.chat.transaction(session(_, "bob", "pi:b1"))
        carol <- storage.chat.transaction(session(_, "carol", "pi:c1"))
        // Seven messages that are due, stored against the order of their times, and one that is not.
        _ <- (1 to 8).toVector.traverse(n => storage.chat.transaction(append(_, alice, s"message $n", s"r$n", if (n == 8) cutoff else Start.plusSeconds(50L - n))))
        _ <- storage.chat.transaction { unit => unit.leave(bob.id, Start.plusSeconds(10)); unit.leave(carol.id, cutoff) }
        parts <- (1 to 4).toVector.traverse(_ => storage.chat.transaction { unit =>
          unit.lockRoom(MainRoom)
          val part = unit.expire(MainRoom, cutoff)
          (part.messages, part.participants, part.more, unit.history(MainRoom, Everything, HistoryPage.Newest, 10).fold(Vector.empty)(_.messages.map(_.seq)))
        })
        _ = assertEquals(parts, Vector((3, 0, true, Vector(1, 2, 3, 4, 8)), (3, 0, true, Vector(1, 8)), (1, 1, false, Vector(8)), (0, 0, false, Vector(8))),
          "the messages created first go first, whatever their sequences")
        left <- storage.chat.read { view =>
          (view.participants(MainRoom).map(_.owner), view.postByRequest(alice.id, "r3"), view.postByRequest(alice.id, "r8").map(_.message.seq),
            view.readable(MainRoom, Reader("bob", anyRoom = false, othersDirect = false)).isEmpty, view.memberRooms("carol").keySet)
        }
        _ = assertEquals(left, (Vector("alice", "carol"), None, Some(8), true, Set(MainRoom)))
        named <- storage.declared((records, _) => assert(records.ownsChatData("bob") && !records.ownsChatData("nobody"))) match {
          case ponygirls.auth.DeclaredInstallation.Own(install) => install(Accounts.auth).attempt
          case _ => IO.pure(Left(new AssertionError("the storage's installation is its own")))
        }
        _ = assert(named.isRight, named.left.toOption.map(_.toString))
        // Deleted rows are tombstones of the engine's log until it collects them: every read above passed over them.
        _ = assert(versions(database, BlabberKinds.Due) > 8L, "the log holds a version for each deletion")
      } yield ()
    })
  }

  test("an operation is one unit of the engine, a pull two (the unit that reads its answer, and its step), and the adapter asks for the chat rows in a handful of statements: an attach, a post and each unit of a pull send one opening read, read the room with its participants or the participant with its room in one statement, and an attach, a post and a pull's step commit one block") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.recorded(database)).use { (engine, wire) =>
      def sent[A](operation: IO[A]): IO[List[String]] = IO(wire.requests.size).flatMap(before => operation *> IO(wire.requests.drop(before).map(ClickHouseStorageSuite.named)))
      def chat(statements: List[String]): List[String] = statements.filterNot(_.startsWith("index: "))
      for {
        built <- migrated(engine)
        world <- World.create(built.chat, Fixtures.limits)
        _ <- world.attach(Bob, "pi:b1", "api")
        attach <- sent(world.attach(Alice, "pi:a1", "api"))
        post <- sent(world.post(Alice, "pi:a1", "counted"))
        waiting <- sent(world.pull(Alice, "pi:a1", after = 1))
        pull <- sent(world.pull(Bob, "pi:b1", after = 0))
        history <- sent(world.history(Alice))
        _ = assertEquals(chat(attach), List("opening read", "several reads", "block", "read-back"), "the room, its head, the counter, the creator's identity and the participants in one statement")
        // The engine's two statements in the post's unit are of the index's work on the message's source: its statement
        // that holds the recorded floor of collection against the unit's head, after the index's statement over the
        // owners' preferences; and its own row, the stage floor, where the unit records the stage of the source's chunks.
        _ = assertEquals(chat(post), List("opening read", "several reads", "key of blabber.request", "engine: floor", "engine: stage floor", "block", "read-back"))
        _ = assertEquals(post.count(_.startsWith("index: ")) > 0, true, "the message's source is put through the index in the post's unit")
        // A pull is two units. The first only reads its answer: the opening read, the participant with its room in
        // one statement and, where messages lie above the cursor, their range. The second is its step: the opening
        // read, the rows it decides its pulls from in one statement, the block and the read-back.
        _ = assertEquals(waiting, List("opening read", "several reads", "opening read", "several reads", "block", "read-back"), "a pull whose cursor is the head reads no message")
        _ = assertEquals(pull, List("opening read", "several reads", "range of blabber.message", "opening read", "several reads", "block", "read-back"))
        _ = assertEquals(history, List("opening read", "several reads", "range of blabber.message"))
      } yield ()
    })
  }

  test("a chat unit judges a caller whose credential is a row in itself: the route identifies a browser session in units of its own, which read no chat row; the one unit that serves the request reads the account rows through its own view, between its opening read and its block") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.recorded(database)).flatMap { (engine, wire) =>
      Routes.create(Fixtures.limits, identity, Fixtures.live, ClickHouseAdapter.backend(engine), told = true).map(_ -> wire)
    }.use { (routes, wire) =>
      for {
        _ <- routes.session("alice")
        _ <- routes.browser("join", "alice", blabber.api.JoinRequest.codecJson, blabber.api.JoinRequest(MainRoom, "", None)).map(reply => assertEquals(reply.status, 200))
        before <- IO(wire.requests.size)
        said <- routes.browser("say", "alice", blabber.api.SayRequest.codecJson, blabber.api.SayRequest(MainRoom, Nil, "judged in its unit", None, "the-request"))
        sent = wire.requests.drop(before).map(ClickHouseStorageSuite.named)
        _ = assertEquals(said.status, 200)
        (identifying, serving) = sent.splitAt(sent.lastIndexOf("opening read"))
        _ = assert(identifying.nonEmpty && identifying.forall(statement => statement == "opening read" || statement.startsWith("account: ")), identifying.mkString(", "))
        // The standing of a credential in the account rows: the merged directory and two point reads, the account adapter's.
        _ = assertEquals((serving.count(_ == "opening read"), serving.count(_.startsWith("account: ")), serving.count(_ == "block"), serving.last), (1, 3, 1, "read-back"), serving.mkString(", "))
        _ = assertEquals(serving.take(2), List("opening read", "several reads"), "the room and its participants before the judgement")
      } yield ()
    })
  }

  /** The shape of a serving process for a service of `limits`, over an engine that takes answers of `answerBytes`. */
  private def serving(answerBytes: Long, limits: Limits): StoreShape = StoreShape.production(answerBytes, limits.bodyBytes)
  /** One process whose engine takes answers of `answerBytes` at the most, its storage of the shape of a serving
    * process for `limits` and laid out. */
  private def answering(answerBytes: Long, limits: Limits): Resource[IO, (ClickHouseEngine, ClickHouseBlabberStorage)] =
    ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database, ClickHouseAdapter.config(database).copy(maxAnswerBytes = answerBytes)))
      .evalMap(engine => migrated(engine, serving(answerBytes, limits)).map(engine -> _))
  /** What a read answered, or the code of the store's failure it ended with. */
  private def told[A](read: IO[A]): IO[Either[String, A]] = read.attempt.map(_.left.map(error => Engines.storeCode(error).getOrElse(error.toString)))

  // The review's example (A1 of S2-B1's review): answers of 1 MiB and bodies of 16 384 bytes, of which a page was ten.
  test("ten messages of the heaviest body the service admits, control characters to limits.bodyBytes, on an engine whose answer holds fewer of them: a history, a pull, the room list's unread count, the projection's read of the room and the projection at start answer as on any store") {
    val limits = Fixtures.limits.copy(bodyBytes = 16384, recipients = 2, participantsPerRoom = 4)
    // Each byte is a control character, which travels in the most bytes; the last differs, because the service
    // refuses a body that its sender repeats at once.
    def body(seq: Int): String = "\u0001" * (limits.bodyBytes - 1) + (0x0e + seq).toChar
    val posted = (1 to 10).toVector
    run(answering(1024L * 1024, limits).use { (_, storage) =>
      for {
        world <- World.create(storage.chat, limits)
        _ <- world.join(AlicePerson) *> world.attach(Alice, "pi:a1", "api") *> world.attach(Bob, "pi:b1", "api")
        _ <- posted.traverse_(seq => world.post(Bob, "pi:b1", body(seq)))
        history <- told(world.read(Alice, limit = 10).map(_.messages.map(message => message.seq -> (message.body == body(message.seq)))))
        pull <- told(world.pull(Alice, "pi:a1", after = 0).map(pulled => (pulled.messages.map(_.seq), pulled.omitted, pulled.next)))
        unread <- told(world.entry(AlicePerson).map(_.reading))
        room <- told(storage.chat.read(_.chatMessages(MainRoom, None, 0, SearchService.ProjectionBatch).map(_.seq)))
        start <- told(world.search.reproject)
        _ = assertEquals((history, pull, unread, room, start),
          (Right(posted.map(_ -> true)), Right((posted, 0, 10)), Right(Some(Reading(0, 10, 0))), Right(posted), Right(posted.size.toLong)))
      } yield ()
    })
  }

  /** The real wire with every answer weighed. `longest`: the server is told to spell an answer at its longest, with
    * 64-bit integers in quotes, which a profile of the server may ask for and the engine reads, and a slash escaped,
    * which is the server's default. `answers`: the statements in the order they were sent, each with the bytes of
    * its answer. */
  private final class WeighingWire(inner: Wire, longest: Boolean) extends Wire {
    private val spelling = if (longest) List("output_format_json_quote_64bit_integers" -> "1", "output_format_json_escape_forward_slashes" -> "1") else Nil
    private val weighed = new java.util.concurrent.CopyOnWriteArrayList[(String, Long)]
    def answers: Vector[(String, Long)] = Vector.from(weighed.toArray(Array.empty[(String, Long)]))
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request.copy(query = request.query ++ spelling))
      weighed.add(ClickHouseStorageSuite.named(request) -> answer.body.length.toLong)
      answer
    }
  }
  /** A room of the longest id and what the heaviest message of it names, through the port: a sender and `recipients`
    * recipients, sessions of one account, each with an id of nineteen digits (the counter of a store that has given
    * out nearly every id), a handle and an agent's description of the longest texts the service admits. */
  private final case class Heaviest(room: String, sender: Participant, recipients: Vector[Participant])
  private def heaviest(engine: ClickHouseEngine, storage: ClickHouseBlabberStorage, recipients: Int): IO[Heaviest] =
    engine.write(_.put(BlabberRows.counter(Long.MaxValue - 4096))) *> storage.chat.transaction { unit =>
      val room = unit.lockOrCreateRoom(MessageWeight.Room, RetentionDays, MessageWeight.Account, Start)
      val sessions = (0 to recipients).toVector.map { n =>
        val agent = MessageWeight.Agent.copy(sessionId = MessageWeight.Agent.sessionId.dropRight(3) + f"$n%03d")
        unit.insertParticipant(NewParticipant(room.id, MessageWeight.Account, MessageWeight.Nick.dropRight(3) + f"$n%03d", ParticipantKind.Agent, "", Some(agent),
          Some(agent.sessionKey), "", Accept.Room, 0, Some(Start), Start))
      }
      Heaviest(room.id, sessions.head, sessions.tail)
    }
  /** The heaviest Chat message a service admits whose bodies are of `bodyBytes` and whose rooms hold `outlooks` other
    * active participants, as the message `seq` of the room: what [[MessageWeight.chat]] counts, from the room's own
    * participants. Its request id is of quotes and backslashes, and no other sequence has the same. */
  private def chat(room: Heaviest, seq: Int, bodyBytes: Int, outlooks: Int): StoredMessage = StoredMessage(
    Message(room.room, seq, MessageKind.Chat, room.sender.owner, Some(Sender(room.sender.id, room.sender.handle.text, room.sender.kind)), room.sender.agent, None,
      room.recipients.map(recipient => Recipient(recipient.id, recipient.owner, recipient.handle.text)), MessageWeight.BodyCharacter.toString * bodyBytes, Some(Int.MaxValue),
      MessageWeight.Latest),
    Some(Vector.tabulate(MessageWeight.RequestId.length)(place => if (place < 31 && ((seq >> place) & 1) == 1) '\\' else '"').mkString),
    Vector.fill(outlooks)(RecipientOutlook(room.sender.handle.text, MessageWeight.Longest)))
  private def appended(storage: ClickHouseBlabberStorage, room: String, messages: Vector[StoredMessage]): IO[Unit] = storage.chat.transaction { unit =>
    unit.lockRoom(room)
    messages.foreach(stored => unit.appendMessage(stored.message, stored.requestId, stored.outlooks))
  }
  /** A character of every kind that the row's document or an answer spells in a way of its own: every control
    * character but U+0000, the quote, the backslash and the slash among the ASCII ones, the two line separators,
    * characters of two, three and four bytes. */
  private val EveryKind: String = (0x01 to 0x9f).map(_.toChar).mkString + "\u2028\u2029\u00e9\u20ac\ud83d\ude00"

  /** Stores, through the port, the heaviest Chat message a service of these limits admits, a message with a body of
    * [[EveryKind]] and the heaviest System message, in a store whose keys are the longest (a bucket of one sequence),
    * and weighs the answers that return each, the row alone in the answer of a range and in that of a point read: as
    * the server spells them at its longest, and as it spells them by default. */
  private def weighs(bodyBytes: Int, participantsPerRoom: Int, recipients: Int): Unit = run((for {
    database <- ClickHouseAdapter.database
    longest <- Resource.eval(IO(new WeighingWire(database.wire(), longest = true)))
    default <- Resource.eval(IO(new WeighingWire(database.wire(), longest = false)))
    engine <- Engines.over(database, Engines.Units, longest)
    other <- Engines.over(database, Engines.Units, default)
  } yield (database, engine, longest, other, default)).use { (database, engine, longest, other, default) =>
    val shape = StoreShape.production(ponygirls.clickhouse.ServerSuite.AnswerBytes, bodyBytes).copy(bucket = 1)
    val built = storage(engine, shape)
    def counted(stored: StoredMessage): Long = MessageWeight.line(BlabberRows.message(stored, shape.bucket))
    /** The first message and the last, each alone in the answer of a range, and each of the three by its key. */
    def answered(storage: ClickHouseBlabberStorage, wire: WeighingWire, room: String): IO[Vector[(String, Long)]] = for {
      before <- IO(wire.answers.size)
      read <- storage.chat.read { view =>
        (view.history(room, Everything, HistoryPage.Before(2), 1).map(_.messages.map(_.seq)), view.history(room, Everything, HistoryPage.After(2), 1).map(_.messages.map(_.seq)),
          (1 to 3).toVector.map(seq => view.message(room, seq).map(_.body.length)))
      }
      _ = assertEquals(read, (Some(Vector(1)), Some(Vector(3)), Vector(Some(bodyBytes), Some(EveryKind.length), Some(Syntax.MaxTopicChars))))
    } yield wire.answers.drop(before).filter(_._1.endsWith(BlabberKinds.Message))
    for {
      _ <- built.migrate
      room <- heaviest(engine, built, recipients)
      first = chat(room, 1, bodyBytes, participantsPerRoom - 1)
      second = first.copy(message = first.message.copy(seq = 2, body = EveryKind), requestId = Some("of every kind"))
      topic = StoredMessage(first.message.copy(seq = 3, kind = MessageKind.System, event = Some(SystemEvent.Topic), to = Vector.empty,
        body = MessageWeight.TopicCharacter.toString * Syntax.MaxTopicChars, replyTo = None), None, Vector.empty)
      _ <- appended(built, room.room, Vector(first, second, topic))
      // The rows as stored are, to the byte, the rows the page is counted from.
      _ = assertEquals((counted(first), counted(topic)), (MessageWeight.line(MessageWeight.chat(bodyBytes, participantsPerRoom, recipients)), MessageWeight.line(MessageWeight.system)))
      _ = assertEquals(counted(first).max(counted(topic)), MessageWeight.row(bodyBytes, participantsPerRoom, recipients))
      // A point read's answer names the slot of the row's version, which the count takes at twenty digits.
      slot = database.rows("SELECT DISTINCT seq FROM control WHERE kind = 'blabber.message'").map(_.whole("seq").toString.length).ensuring(_.size == 1).head
      alone = MessageWeight.Alone - (20 - slot)
      spelled <- answered(built, longest, room.room)
      _ = assertEquals(spelled, Vector("range of blabber.message" -> counted(first), "range of blabber.message" -> counted(topic),
        "key of blabber.message" -> (counted(first) + alone), "key of blabber.message" -> (counted(second) + alone), "key of blabber.message" -> (counted(topic) + alone)))
      // By default the server writes a 64-bit integer without quotes: two bytes less for each of the three of a row,
      // and for the slot in a point read.
      plain <- answered(storage(other, shape), default, room.room)
      _ = assertEquals(plain, spelled.map((statement, bytes) => statement -> (bytes - (if (statement.startsWith("range")) 6 else 8))))
    } yield ()
  })

  test("the heaviest row a service admits weighs in an answer what the page is counted from, to the byte: a Chat message with every text at its longest, a body of control characters, each recipient and each outlook, a body of every kind of character, and a topic of line separators, each alone in the answer of a range and of a point read, the server spelling at its longest") {
    weighs(bodyBytes = 1024, participantsPerRoom = 4, recipients = 2)
  }

  test("the heaviest row the largest configuration admits, a body of 1 MiB for 256 recipients in a room of 1 024, weighs 7 515 817 bytes in an answer, as counted") {
    assertEquals(MessageWeight.row(Limits.MaxBodyBytes, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients), 7515817L)
    weighs(Limits.MaxBodyBytes, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients)
  }

  test("a page of the heaviest rows on an engine whose answer holds that page and not a row more: nine are answered and ten are not, and a history in each direction, a pull's messages, the room list's unread count and the projection's read of the room pass over 19 of them") {
    // The heaviest rows by the count of a page, which takes the recipients and the outlooks at the most a
    // configuration admits whatever the limits say.
    val limits = Fixtures.limits.copy(bodyBytes = 1024, recipients = Limits.MaxRecipients, participantsPerRoom = Limits.MaxParticipantsPerRoom)
    val row = MessageWeight.row(limits.bodyBytes, limits.participantsPerRoom, limits.recipients)
    val seqs = (1 to 19).toVector
    assertEquals(row, 182950L)
    run(answering(9 * row, limits).use { (engine, storage) =>
      for {
        room <- heaviest(engine, storage, limits.recipients)
        person <- storage.chat.transaction(_.insertParticipant(NewParticipant(room.room, room.sender.owner, Syntax.PersonNick, ParticipantKind.Human, "Person", None, None, "", Accept.Room, 0, None, Start)))
        _ <- appended(storage, room.room, seqs.map(seq => chat(room, seq, limits.bodyBytes, limits.participantsPerRoom - 1)))
        // The engine's own range, of a page and of a row more.
        ranged <- Vector(9, 10).traverse(rows => told(engine.read(_.range(KeyRange(BlabberKinds.Message, Keys.messages(room.room), None, rows, reverse = false)).map(row => Keys.sequence(row.key)))))
        _ = assertEquals(ranged, Vector(Right(seqs.take(9)), Left("store-unavailable")))
        reader = Reader(person.owner, anyRoom = false, othersDirect = false)
        read <- storage.chat.read { view =>
          (view.history(room.room, reader, HistoryPage.Newest, 19).map(_.messages.map(_.seq)), view.history(room.room, reader, HistoryPage.After(0), 19).map(_.messages.map(_.seq)),
            view.pending(room.recipients.head, 0, 19, 19).map(pending => pending.messages.map(_.seq) -> pending.omitted),
            view.rooms(reader, Start, 1000).map(_.reading), view.chatMessages(room.room, None, 0, SearchService.ProjectionBatch).map(_.seq))
        }
        _ = assertEquals(read, (Some(seqs), Some(seqs), Some(seqs -> 0), Vector(Some(Reading(0, 19, 0))), seqs))
        _ = assertEquals(serving(9 * row, limits).page(limits.bodyBytes), 9, "each of them in pages of nine")
      } yield ()
    })
  }

  // The construction against the count that needs two starts (A2 of S2-B1-2's review), on answers of 2 MiB.
  test("a store served with bodies of 64 KiB and then started with limits.bodyBytes lowered to 8 KiB, its storage built for the lower limit and migrated again: a history, a pull, the room list's unread count, the projection's read of the room and the projection at start answer over the heavy rows the store holds, as the history did before") {
    val before = Fixtures.limits.copy(bodyBytes = 65536, recipients = 2, participantsPerRoom = 4)
    val after = before.copy(bodyBytes = 8192)
    val answer = 2L * 1024 * 1024
    // Each byte a control character; the last differs, because the service refuses a body its sender repeats at once.
    def body(seq: Int): String = "\u0001" * (before.bodyBytes - 1) + (0x0e + seq).toChar
    val posted = (1 to 8).toVector
    run(answering(answer, before).use { (engine, first) =>
      for {
        served <- World.create(first.chat, before)
        _ <- served.join(AlicePerson) *> served.attach(Alice, "pi:a1", "api") *> served.attach(Bob, "pi:b1", "api")
        _ <- posted.traverse_(seq => served.post(Bob, "pi:b1", body(seq)))
        earlier <- told(served.read(Alice, limit = 8).map(_.messages.map(_.seq)))
        // The next start: the same store, the limit of a body lowered, the storage built for it and migrated.
        second <- migrated(engine, serving(answer, after))
        world <- World.create(second.chat, after)
        history <- told(world.read(Alice, limit = 8).map(_.messages.map(message => message.seq -> (message.body == body(message.seq)))))
        pull <- told(world.pull(Alice, "pi:a1", after = 0).map(pulled => (pulled.messages.map(_.seq), pulled.omitted, pulled.next)))
        unread <- told(world.entry(AlicePerson).map(_.reading))
        room <- told(second.chat.read(_.chatMessages(MainRoom, None, 0, SearchService.ProjectionBatch).map(_.seq)))
        start <- told(world.search.reproject)
        _ = assertEquals((earlier, history, pull, unread, room, start),
          (Right(posted), Right(posted.map(_ -> true)), Right((posted, 0, 8)), Right(Some(Reading(0, 8, 0))), Right(posted), Right(posted.size.toLong)))
      } yield ()
    })
  }

  /** The shape of a serving process on production's answers for a service whose bodies are of `bodyBytes` at the most. */
  private def ofBodies(bodyBytes: Int): StoreShape = StoreShape.production(EngineConfig.ProductionAnswerBytes, bodyBytes)
  /** The store's layout row as it is in the store, and the slot of the newest unit. */
  private def laid(database: TestDatabase): (String, Long) =
    (database.rows("SELECT body FROM control WHERE kind = 'blabber.layout' ORDER BY seq DESC LIMIT 1").head.text("body"), head(database))

  test("the store records the largest limits.bodyBytes it was migrated with, in its layout row beside the bucket: an empty store is laid out with the storage's, a migrate for a larger limit raises the record in its unit, and one for the same or a smaller limit writes nothing") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      def migratedFor(bodyBytes: Int): IO[(String, Long)] = storage(engine, ofBodies(bodyBytes)).migrate *> IO(laid(database))
      for {
        first <- migratedFor(65536)
        same <- migratedFor(65536)
        lower <- migratedFor(8192)
        higher <- migratedFor(Limits.MaxBodyBytes)
        back <- migratedFor(65536)
        (before, after) = ("""{"layout":4,"bucket":1024,"bodyBytes":65536}""", """{"layout":4,"bucket":1024,"bodyBytes":1048576}""")
        _ = assertEquals(Vector(first, same, lower, higher, back), Vector(before -> first._2, before -> first._2, before -> first._2, after -> (first._2 + 1), after -> (first._2 + 1)))
        // The bucket is the store's own whatever a later storage was built with, and so is the record.
        _ <- storage(engine).migrate
        _ = assertEquals(laid(database), after -> (first._2 + 1))
      } yield ()
    })
  }

  test("a process whose limits.bodyBytes is above the store's record and that has not migrated is refused where it first needs the layout, by a read of a message, a history and a post, and nothing of it is written; once it has migrated the record is its limit and it serves, a body of that limit too") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      val fault = ConfigFault("the store's record of limits.bodyBytes is 8192, below this configuration's: migrate it first")
      for {
        small <- migrated(engine, ofBodies(8192))
        alice <- small.chat.transaction(session(_, "alice", "pi:a1"))
        _ <- small.chat.transaction(append(_, alice, "stored under the lower limit", "r1"))
        large = storage(engine, ofBodies(65536))
        before <- IO(laid(database))
        refused <- Vector(large.chat.read(_.message(MainRoom, 1)).void, large.chat.read(_.history(MainRoom, Everything, HistoryPage.Newest, 10)).void,
          large.chat.transaction(append(_, alice, "a" * 65536, "r2")).void).traverse(_.attempt.map(_.left.toOption))
        _ = assertEquals((refused, laid(database)), (Vector.fill(3)(Option[Throwable](fault)), before))
        // A process of the store's own limit, and one of a lower limit, need no migrate for it.
        lower <- storage(engine, ofBodies(1024)).chat.read(_.message(MainRoom, 1).map(_.body))
        _ = assertEquals(lower, Some("stored under the lower limit"))
        _ <- large.migrate
        stored <- large.chat.transaction(append(_, alice, "a" * 65536, "r2")) *> bodies(large.chat).map(_.map(_.length))
        _ = assertEquals((stored, laid(database)._1), (Vector(28, 65536), """{"layout":4,"bucket":1024,"bodyBytes":65536}"""))
      } yield ()
    })
  }

  test("a store whose record is of bodies that one answer of the engine no longer holds: a migrate and a serving process's first unit are refused with the weight of such a message, the engine's bound and the store's record by its name, and nothing is written") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      val fault = ConfigFault("the store's record of limits.bodyBytes, 1048576: a message it has admitted weighs up to 7515858 bytes in an answer of the store, and the store's engine takes answers of 4194304 bytes")
      for {
        _ <- storage(engine, ofBodies(Limits.MaxBodyBytes)).migrate
        before <- IO(laid(database))
        lowered = storage(engine, StoreShape.production(4L * 1024 * 1024, 8192))
        refused <- Vector(lowered.migrate, lowered.chat.read(_.message(MainRoom, 1)).void).traverse(_.attempt.map(_.left.toOption))
        _ = assertEquals((refused, laid(database)), (Vector.fill(2)(Option[Throwable](fault)), before))
        // The same limit of a body on an engine whose answer holds such a message: migrated without a write, and served.
        held = storage(engine, StoreShape.production(8L * 1024 * 1024, 8192))
        served <- held.migrate *> held.chat.read(_.message(MainRoom, 1))
        _ = assertEquals((served, laid(database)), (None, before))
      } yield ()
    })
  }

  test("a store of the first layout, whose row holds the bucket alone, one of a later number whose row holds what this layout's does, and a row of this layout's number without the record or with a record of no byte, are refused by migrate and by a unit that needs the layout, and nothing is written") {
    run(ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      val unknown = Option[Throwable](ConfigFault("unknown database migration"))
      for {
        _ <- engine.createTables(Nil)
        refused <- Vector("""{"layout":1,"bucket":16}""", """{"layout":5,"bucket":16,"bodyBytes":8192}""", """{"layout":4,"bucket":16}""", """{"layout":4,"bucket":16,"bodyBytes":0}""").traverse { body =>
          for {
            _ <- engine.write(_.put(ponygirls.clickhouse.Row(BlabberKinds.Layout, BlabberKinds.LayoutKey, body, ponygirls.clickhouse.Columns.empty)))
            before <- IO(laid(database))
            answers <- Vector(storage(engine).migrate, storage(engine).chat.read(_.message(MainRoom, 1)).void).traverse(_.attempt.map(_.left.toOption))
          } yield (answers, laid(database) == before, before._1 == body)
        }
        _ = assertEquals(refused, Vector.fill(4)((Vector(unknown, unknown), true, true)))
      } yield ()
    })
  }
}
object ClickHouseStorageSuite {
  /** What a statement of the engine is, by its text and its parameters: a statement of the engine's own (the opening
    * read, a block, its read-back), a read of the chat rows by its form and kind, or a statement of another adapter
    * in the same unit (`index: `, `account: `). */
  def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val text = parameters.getOrElse("query", new String(request.body, UTF_8))
    def count(prefix: String): Int = parameters.keysIterator.count(_.startsWith(prefix))
    val kinds = parameters.collect { case (name, value) if name.startsWith("param_") && (value.startsWith("blabber.") || value.startsWith("account.") || value.startsWith("retrieval.")) => value }.toVector
    def owner(form: String): String =
      if (kinds.nonEmpty && kinds.forall(_.startsWith("retrieval."))) "index: " + form
      else if (kinds.nonEmpty && kinds.forall(_.startsWith("account."))) "account: " + form
      else form
    if (text.startsWith("INSERT INTO incarnation")) "registration"
    else if (text.startsWith("SELECT ifNull((SELECT seq FROM control")) "opening read"
    else if (text == "INSERT INTO control FORMAT JSONEachRow") "block"
    else if (text.startsWith("SELECT groupArray(commit_id)")) "read-back"
    else if (text.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) "chain page"
    else if (text.startsWith("INSERT INTO retrieval_")) "index: staged insert"
    // The engine's own: its statement after each statement over declared tables and each staged read, and its row
    // as a unit that records a stage reads it.
    else if (text.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) "engine: floor"
    else if (parameters.get("param_kind").contains("engine.floor")) "engine: stage floor"
    else if (parameters.contains("param_kind") && parameters.contains("param_key")) owner(s"key of ${parameters("param_kind")}")
    else if (parameters.contains("param_kind") && parameters.contains("param_limit")) owner(s"range of ${parameters("param_kind")}")
    else if (count("param_k") + count("param_r") > 0) owner("several reads")
    else if (text.contains("retrieval") || text.contains("preferences")) "index: statement"
    else owner("statement")
  }
}
