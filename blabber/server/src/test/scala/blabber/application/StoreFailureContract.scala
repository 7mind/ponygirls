package blabber.application

import blabber.domain.*
import blabber.storage.{Expired, TransferRefused}
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What the service does when its store itself fails a unit of work ([[blabber.storage.ChatStore]], "Failures of the
  * store"), class by class, written once and run on the in-memory store and on PostgreSQL behind a store that fails
  * where a case says ([[FailingChatStore]]): what is left and what is counted after a refusal, what a retention pass,
  * a person's report and the live hints' reads do when no client makes the unit again, and a store that deletes what
  * retention names in parts ([[RowByRowExpiryStore]]). Neither store of today raises one of the classes by itself.
  * Each case's test store is where the adapter puts it ([[StoreAdapter.around]]): on the leg of a store that writes a
  * pull's acknowledgement later it is under that store, which the service's units then reach first. */
abstract class StoreFailureContract(adapter: StoreAdapter) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = adapter.bound
  private final class Failing(val world: World, val store: FailingChatStore)
  private def check(name: String, limits: Limits = Fixtures.limits)(body: Failing => IO[Unit]): Unit = test(s"$name [${adapter.label}]") {
    run(adapter.around(new FailingChatStore(_)).use { (store, failing) =>
      World.create(store, limits).flatMap(world => body(new Failing(world, failing)))
    })
  }
  /** A case over a store that deletes what retention names one row a call, in place of the store that fails: the
    * world on the store the adapter gives the case (where the adapter's own store is one around another, the test
    * store goes under it, so that the leg's store stays the one the service's units reach), and that test store. */
  private def inParts(name: String)(body: (World, RowByRowExpiryStore) => IO[Unit]): Unit = test(s"$name [${adapter.label}]") {
    run(adapter.around(new RowByRowExpiryStore(_)).use { (store, partial) => World.create(store, Fixtures.limits).flatMap(body(_, partial)) })
  }
  private val conflict = FailingChatStore.failure(StorageFailureClass.ConflictWithWriter)
  private val unknown = FailingChatStore.failure(StorageFailureClass.OutcomeUnknown)
  private def bodies(messages: Vector[Message]): Vector[String] = messages.map(_.body)
  private def refuse(f: Failing, failure: StorageFailure, times: Int = 1): IO[Unit] = f.store.failNext(StoreEntry.Transaction, failure, FailurePoint.Refused, times)
  private def failed[A](program: IO[A]): IO[Option[Throwable]] = program.attempt.map(_.left.toOption)

  check("re-running one post returns refusals by identity, leaves defects on the fiber and replays a lost commit without announcing or charging it twice",
    Fixtures.limits.copy(postsPerMinute = 1)) { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    before <- world.announced
    command = Post(MainRoom, "pi:a1", Vector.empty, "one body", None, "one request")
    post = world.chat.post(Alice, command)
    _ <- refuse(f, conflict)
    invalid <- world.chat.post(Alice, command.copy(body = ""))
    _ = assertEquals(invalid.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.Invalid))
    // Validation did not consume the armed refusal, and the service must not make a client's write again.
    refused <- post
    _ = assert(refused.left.exists(_ eq conflict))
    _ <- store.failNext(StoreEntry.Transaction, TransferRefused.RetiredWrite, FailurePoint.Refused)
    retired <- post
    _ = assert(retired.left.exists(_ eq TransferRefused.RetiredWrite))
    _ = assertEquals(world.limiter.participants, 0)
    // These failures fire only if the synchronous callback returns normally. Both refusals must abort it.
    didNotAbort = new IllegalStateException("a refused unit returned normally")
    _ <- store.failNext(StoreEntry.Transaction, didNotAbort, FailurePoint.Refused)
    denied <- world.chat.post(Bob, command)
    _ = assertEquals(denied.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.Forbidden))
    _ <- store.failNext(StoreEntry.Read, didNotAbort, FailurePoint.Refused)
    hidden <- world.chat.history(Bob, History(MainRoom, None, None, 0, othersDirect = true))
    _ = assertEquals(hidden.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.NotFound))
    defect = new IllegalStateException("lost answer")
    _ <- store.failNext(StoreEntry.Transaction, defect, FailurePoint.AfterCommit)
    lost <- post.attempt
    _ = assert(lost.left.exists(_ eq defect))
    replay <- post
    _ = assert(replay.exists(p => p.seq == 1 && p.replayed))
    _ <- expectFault(world.post(Alice, "pi:a1", "another body"), FaultCode.RateLimited)
    stored <- world.all()
    after <- world.announced
    _ = assertEquals((bodies(stored), after), (Vector(command.body), before))
  } yield () }

  check("a refusal on the second read of a waiting pull ends that pull with the same failure and releases both the subscription and timer") { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    before <- world.store.used
    pull <- world.chat.pull(Alice, Pull(MainRoom, "pi:a1", 0, 1, limits.pullMaxWait.toMillis.toInt, Activity.Idle)).start
    _ <- eventually("the pull has read once and is waiting")((world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).mapN {
      (used, waiting, timers) => used == StoreUse(0, before.ended + 1) && waiting == 1 && timers.size == 1
    })
    _ <- refuse(f, conflict)
    _ <- world.signals.publish(MainRoom)
    result <- pull.joinWithNever
    _ = assert(result.left.exists(_ eq conflict))
    left <- (world.store.used, world.signals.rooms, world.time.sleepers).tupled
    _ = assertEquals(left, (StoreUse(0, before.ended + 2), 0, Vector.empty))
  } yield () }

  check("a post the store refused is not counted, whatever the refusal: nothing is stored, nobody is told, another request with the same body is no duplicate, and the minute's count is free",
    Fixtures.limits.copy(postsPerMinute = 2)) { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    told <- world.announced
    _ <- FailingChatStore.nothingExists.zipWithIndex.traverse_ { (failure, i) => for {
      _ <- refuse(f, failure)
      refused <- failed(world.post(Alice, "pi:a1", s"words $i", requestId = s"call-$i"))
      _ = assertEquals(refused, Some(failure), "the store's failure is raised as the store gave it")
      stored <- world.history(Alice)
      after <- world.announced
      _ = assertEquals((bodies(stored), after, world.limiter.participants), (Vector.empty, told, 0), failure.failureClass.code)
    } yield () }
    // Three refused posts were charged nothing: two posts fit the minute, the first with a body a refused one had.
    first <- world.post(Alice, "pi:a1", "words 0", requestId = "other-0")
    second <- world.post(Alice, "pi:a1", "words 1", requestId = "call-1")
    _ = assertEquals((first.seq, first.replayed, second.seq, second.replayed), (1, false, 2, false))
    _ <- expectFault(world.post(Alice, "pi:a1", "third words"), FaultCode.RateLimited)
  } yield () }

  check("a post whose outcome the store could not tell stays counted once: stored or not, the same request again is admitted on that count, and another request with its body is a duplicate",
    Fixtures.limits.copy(postsPerMinute = 2)) { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    // Not stored: the retry stores it.
    _ <- refuse(f, unknown)
    absent <- failed(world.post(Alice, "pi:a1", "first words", requestId = "call-1"))
    _ = assertEquals((absent, world.limiter.participants), (Some(unknown), 1))
    _ <- expectRefusal(world.post(Alice, "pi:a1", "first words", requestId = "call-9"), FaultCode.Conflict, FaultReason.DuplicateBody)
    retried <- world.post(Alice, "pi:a1", "first words", requestId = "call-1")
    _ = assertEquals((retried.seq, retried.replayed), (1, false))
    // Stored behind a lost answer: the retry is its replay.
    _ <- f.store.failNext(StoreEntry.Transaction, unknown, FailurePoint.AfterCommit)
    lost <- failed(world.post(Alice, "pi:a1", "second words", requestId = "call-2"))
    replayed <- world.post(Alice, "pi:a1", "second words", requestId = "call-2")
    _ = assertEquals((lost, replayed.seq, replayed.replayed), (Some(unknown), 2, true))
    // One count for each of the two posts, whatever their attempts: the minute is full.
    _ <- expectFault(world.post(Alice, "pi:a1", "third words"), FaultCode.RateLimited)
  } yield () }

  check("an attach, a join, a pull, a read mark, a detach, a leave and an archive that the store refused leave nothing and announce nothing, whatever the refusal; each made again takes effect") { f => import f.*
    def refused[A](failure: StorageFailure, what: String)(operation: IO[A]): IO[Unit] = for {
      before <- (world.all(), world.service.roster(Root, MainRoom).map(_.participants.map(v => (v.participant.handle.text, v.participant.active, v.participant.ackedSeq, v.participant.lastSeenAt))),
        world.entry(AlicePerson).map(e => (e.room.archived.nonEmpty, e.reading.map(_.readSeq))), world.announced, IO(world.limiter.participants)).tupled
      _ <- refuse(f, failure)
      raised <- failed(operation)
      after <- (world.all(), world.service.roster(Root, MainRoom).map(_.participants.map(v => (v.participant.handle.text, v.participant.active, v.participant.ackedSeq, v.participant.lastSeenAt))),
        world.entry(AlicePerson).map(e => (e.room.archived.nonEmpty, e.reading.map(_.readSeq))), world.announced, IO(world.limiter.participants)).tupled
      _ = assertEquals((raised, after), (Some(failure), before), s"$what ${failure.failureClass.code}")
    } yield ()
    for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Bob, "pi:b1", "one")
      _ <- world.time.advance(1.second)
      _ <- FailingChatStore.classified.filter(_ != unknown).traverse_ { failure =>
        refused(failure, "attach")(world.attach(Carol, "pi:c1", "worker", topic = Some("refused"))) *>
          refused(failure, "join")(world.join(CarolPerson)) *>
          refused(failure, "pull")(world.pull(Bob, "pi:b1", after = 1, activity = Activity.Busy)) *>
          refused(failure, "read mark")(world.service.markRead(AlicePerson, MarkRead(MainRoom, 1))) *>
          refused(failure, "detach")(world.detachSession(Bob, "pi:b1")) *>
          refused(failure, "leave")(world.service.leave(AlicePerson, MainRoom)) *>
          refused(failure, "archive")(world.archive(Root, true))
      }
      // The same calls again.
      pulled <- world.pull(Bob, "pi:b1", after = 1, activity = Activity.Busy)
      mark <- world.service.markRead(AlicePerson, MarkRead(MainRoom, 1))
      attached <- world.attach(Carol, "pi:c1", "worker", topic = Some("refused"))
      _ <- world.detachSession(Bob, "pi:b1")
      archived <- world.archive(Root, true)
      _ = assertEquals((pulled.next, mark, attached.room.lastSeq, archived.lastSeq), (1, 1, 2, 3))
    } yield ()
  }

  check("a retention pass makes a room's unit again when the store refused it for another writer: everything due is deleted, no room is left and nothing fails") { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "old")
    _ <- world.time.advance((RetentionDays + 1).days)
    _ <- refuse(f, conflict, times = StoreFailures.Repeats)
    // The read of the room ids is refused as often, and made again too.
    _ <- f.store.failNext(StoreEntry.Read, conflict, FailurePoint.Refused, times = StoreFailures.Repeats)
    before <- f.store.units(StoreEntry.Transaction)
    swept <- world.service.sweepRooms
    after <- f.store.units(StoreEntry.Transaction)
    pending <- f.store.pending
    _ = assertEquals((swept, after - before, pending), (Swept(Expired(1, 0, 1), Vector.empty), StoreFailures.Repeats + 1, 0))
    kept <- world.all()
    _ = assertEquals(kept, Vector.empty)
  } yield () }

  check("a room whose unit the store goes on refusing, or refuses as too long or too large, is left to the next pass with the store's code; the other rooms are swept, and the next pass sweeps it") { f => import f.*
    val rooms = Vector("a-first", "b-second")
    for {
      _ <- rooms.traverse_(room => world.attach(Alice, "pi:a1", "api", room = room) *> world.post(Alice, "pi:a1", s"old in $room", room = room))
      _ <- world.time.advance((RetentionDays + 1).days)
      // The first room's unit is refused once more than the service makes it again; then a bound of the store, which
      // the service does not make again.
      plans = Vector(conflict -> (StoreFailures.Repeats + 1)) ++ FailingChatStore.nothingExists.filter(_ != conflict).map(_ -> 1)
      _ <- plans.traverse_ { (failure, times) => for {
        _ <- refuse(f, failure, times)
        before <- f.store.units(StoreEntry.Transaction)
        swept <- world.service.sweepRooms
        after <- f.store.units(StoreEntry.Transaction)
        // The first room is left with everything it had; the second is swept in its one unit, at once or already.
        _ = assertEquals((swept.left, after - before), (Vector("a-first" -> failure.failureClass), times + 1), failure.failureClass.code)
        first <- world.all(room = "a-first")
        second <- world.all(room = "b-second")
        _ = assertEquals((bodies(first), second), (Vector("old in a-first"), Vector.empty), failure.failureClass.code)
      } yield () }
      next <- world.service.sweepRooms
      _ = assertEquals(next, Swept(Expired(1, 0, 1), Vector.empty))
    } yield ()
  }

  check("a retention pass ends on a failure of the store that leaves the outcome unknown; the sweeper reports rooms it left by number and code, a failed pass by the code, and nothing for a refusal it made good") { f => import f.*
    val Interval = SweepInterval
    for {
      sweeper <- world.sweeping.start
      reports = world.notices
      // The sweeper waits for its first interval before the clock moves: a barrier, not a poll.
      _ <- world.time.sleeping(_ == Start.plusMillis(Interval.toMillis))
      pass = (passes: Int) => eventually(s"$passes sweeps ended")((world.time.sleepers, world.time.now, world.store.used).mapN((timers, now, used) =>
        timers == Vector(now.plusMillis(Interval.toMillis)) && used.open == 0)) *> reports.getAndSet(Vector.empty)
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.post(Alice, "pi:a1", "old")
      // The first pass: the room's unit is refused for another writer once, and made again.
      _ <- refuse(f, conflict)
      _ <- world.time.advance((RetentionDays + 1).days)
      good <- pass(1)
      _ = assertEquals(good, Vector("sweep messages=1 participants=0 absent=1"))
      // A room the store refuses as too large is left: reported, not failed.
      _ <- refuse(f, FailingChatStore.failure(StorageFailureClass.UnitTooLarge))
      _ <- world.time.advance(Interval)
      left <- pass(2)
      _ = assertEquals(left, Vector("sweep left rooms=1 code=unit-too-large"))
      // An unknown outcome ends the pass; the loop goes on.
      _ <- refuse(f, unknown)
      _ <- world.time.advance(Interval)
      ended <- pass(3)
      _ = assertEquals(ended, Vector("sweep failed error=outcome-unknown"))
      _ <- world.time.advance(Interval)
      quiet <- pass(4)
      _ = assertEquals(quiet, Vector.empty)
      // Even an unclassified defect ends just this pass. Its message must not reach the report.
      defect = new IllegalStateException("private store detail")
      _ <- store.failNext(StoreEntry.Read, defect, FailurePoint.Refused)
      _ <- world.time.advance(Interval)
      failedPass <- pass(5)
      _ = assert(failedPass.exists(_.contains(defect.getClass.getSimpleName)) && !failedPass.exists(_.contains(defect.getMessage)))
      _ <- world.time.advance(Interval)
      resumed <- pass(6)
      _ = assertEquals(resumed, Vector.empty)
      _ <- sweeper.cancel
    } yield ()
  }

  inParts("a store that deletes what retention names in parts is asked again, each part in a unit of work of its own, until nothing is left; a pass counts all of it") { (world, partial) =>
    val parts = 3
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      // One message for each of the parts the store will delete in, and one that is not due.
      _ <- (1 to parts).toList.traverse_(n => world.post(Alice, "pi:a1", s"old $n") *> world.time.advance(10.seconds))
      _ <- world.post(Alice, "pi:a1", "young")
      _ <- world.pull(Alice, "pi:a1", after = 0)
      _ <- world.time.advance(RetentionDays.days - 5.seconds)
      before <- world.store.used
      swept <- world.service.sweepRooms
      after <- world.store.used
      kept <- world.all()
      // The room ids are one unit; then each part is one.
      _ = assertEquals((swept, partial.calls.get, after.ended - before.ended), (Swept(Expired(parts, 0, 0), Vector.empty), parts, parts + 1))
      _ = assertEquals(bodies(kept), Vector("young"))
    } yield ()
  }

  check("a person's report and its end are made again when the store refused them for another writer, and are raised once it goes on refusing; the live hints' reads likewise") { f => import f.*
    def presence: IO[Presence] = world.participant(Root, "alice/human").map(_.presence)
    for {
      _ <- world.join(AlicePerson)
      _ <- refuse(f, conflict, times = StoreFailures.Repeats)
      _ <- world.service.shows(AlicePerson, MainRoom)
      shown <- presence
      _ <- refuse(f, conflict, times = StoreFailures.Repeats)
      _ <- world.service.withdrawn(AlicePerson, MainRoom)
      withdrawn <- presence
      _ = assertEquals((shown, withdrawn), (Presence.Online, Presence.Away))
      // One refusal more than the service makes good: the caller learns of it, and nothing is recorded.
      _ <- refuse(f, conflict, times = StoreFailures.Repeats + 1)
      raised <- failed(world.service.shows(AlicePerson, MainRoom))
      still <- presence
      _ = assertEquals((raised, still), (Some(conflict), Presence.Away))
      // The reads behind the live hints.
      _ <- f.store.failNext(StoreEntry.Read, conflict, FailurePoint.Refused, times = StoreFailures.Repeats)
      members <- world.service.members(Set(MainRoom))
      _ <- f.store.failNext(StoreEntry.Read, conflict, FailurePoint.Refused, times = StoreFailures.Repeats)
      readable <- world.service.readableRooms(AlicePerson)
      _ = assertEquals((members, readable), (Map(MainRoom -> Set("alice")), Map(MainRoom -> 0)))
      _ <- f.store.failNext(StoreEntry.Read, conflict, FailurePoint.Refused, times = StoreFailures.Repeats + 1)
      beyond <- failed(world.service.readableRooms(AlicePerson))
      // A failure of another class is never made again: one unit, and the failure.
      _ <- refuse(f, unknown)
      before <- f.store.units(StoreEntry.Transaction)
      once <- failed(world.service.shows(AlicePerson, MainRoom))
      after <- f.store.units(StoreEntry.Transaction)
      _ = assertEquals((beyond, once, after - before), (Some(conflict), Some(unknown), 1))
    } yield ()
  }

  check("a read the store fails is raised as the store gave it and answers when it is made again: history, the roster, the room list and a search") { f => import f.*; for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "harbour one")
    reads = Vector[(String, IO[Any])]("history" -> world.history(Alice).map(bodies), "roster" -> world.service.roster(Alice, MainRoom).map(_.participants.size),
      "rooms" -> world.service.rooms(Alice).map(_.map(_.room.id)), "search" -> world.find(Alice, "harbour").map(_.total))
    _ <- (for { (what, read) <- reads; failure <- FailingChatStore.classified } yield (what, read, failure)).traverse_ { (what, read, failure) => for {
      expected <- read
      _ <- f.store.failNext(StoreEntry.Read, failure, FailurePoint.Refused)
      raised <- failed(read)
      again <- read
      _ = assertEquals((raised, again), (Some(failure), expected), s"$what ${failure.failureClass.code}")
    } yield () }
  } yield () }

  check("the projection at start makes a unit of work again when the store refused it for another writer, a batch as each of its reads; a store that goes on refusing, or fails in another way, ends the start with the store's failure") { f => import f.*
    /** One projection: what it raised, and how many units of work that only read and that may write it asked for. */
    def projected: IO[(Option[Throwable], Int, Int)] = for {
      reads <- f.store.units(StoreEntry.Read)
      writes <- f.store.units(StoreEntry.Transaction)
      raised <- failed(world.reproject)
      readsAfter <- f.store.units(StoreEntry.Read)
      writesAfter <- f.store.units(StoreEntry.Transaction)
    } yield (raised, readsAfter - reads, writesAfter - writes)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.post(Alice, "pi:a1", "harbour one")
      // Unfailed: two reads (the large messages, the room ids) and the room's two batches (its message, then no more).
      plain <- projected
      _ = assertEquals(plain, (None, 2, 2))
      // A batch refused as often as the service makes a unit again: the projection ends, every refusal met.
      _ <- refuse(f, conflict, times = StoreFailures.Repeats)
      batch <- projected
      _ = assertEquals(batch, (None, 2, 2 + StoreFailures.Repeats))
      // A read likewise.
      _ <- f.store.failNext(StoreEntry.Read, conflict, FailurePoint.Refused, times = StoreFailures.Repeats)
      read <- projected
      _ = assertEquals(read, (None, 2 + StoreFailures.Repeats, 2))
      // Refused once more than that: the start ends with the refusal.
      _ <- refuse(f, conflict, times = StoreFailures.Repeats + 1)
      beyond <- projected
      _ = assertEquals(beyond, (Some(conflict), 2, StoreFailures.Repeats + 1))
      // Any other failure of the store ends the start at once: its unit is not made again.
      _ <- FailingChatStore.classified.filter(_ != conflict).traverse_ { failure => for {
        _ <- f.store.failNext(StoreEntry.Read, failure, FailurePoint.Refused)
        reading <- projected
        _ <- refuse(f, failure)
        writing <- projected
        _ = assertEquals((reading, writing), ((Some(failure), 1, 0), (Some(failure), 2, 1)), failure.failureClass.code)
      } yield () }
      pending <- f.store.pending
      _ <- world.reproject
      found <- world.find(Alice, "harbour")
      _ = assertEquals((pending, found.total), (0, 1L))
    } yield ()
  }
}

final class MemoryStoreFailureSuite extends StoreFailureContract(MemoryAdapter)
final class PostgresStoreFailureSuite extends StoreFailureContract(PostgresAdapter)
final class BatchingStoreFailureSuite extends StoreFailureContract(BatchingAdapter)
final class ClickHouseStoreFailureSuite extends StoreFailureContract(ClickHouseAdapter)
