package blabber.storage.clickhouse

import blabber.domain.*
import blabber.http.Accounts
import blabber.storage.{ChatStore, NewParticipant, Pending, PullFixture, SessionPull}
import blabber.support.{ClickHouseAdapter, ClickHouseHeld, Fixtures, HeldSteps, World}
import blabber.support.Fixtures.{Alice, Bob, MainRoom, RetentionDays, Root, Start, agentOf}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, EngineConfig, Engines, Fault, FaultProxy, RecordingWire, TestDatabase, UnitLimits}
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What only Blabber's storage on ClickHouse shows of a pull in two parts ([[PullSteps]]): the answer read at a
  * snapshot and the acknowledgements of the pulls that wait written together, a step at a time. The steps are held
  * through the hook the storage is built with ([[HeldSteps]]) where a case places something between a pull's answer
  * and its step; what falls inside a step is the engine's to show, by its own fixtures: a second engine over the
  * database, the server killed around the step's block, the engine's queue of units that may write full. The cases
  * that the store that writes later and this storage have in common are `blabber.storage.ClickHouseHeldPullSuite`.
  *
  * The last cases are of the order of one participant's pulls ([[PullSteps]], "One participant's pulls"; owner
  * decision Q405). There nothing holds the steps: an earlier pull's read is held, by a judgement at which its unit
  * that only reads stays open or by a unit of the case's own in the engine's one place for such units, and what a
  * case waits for is a state of the storage ([[ClickHouseBlabberStorage.pullsLined]]). */
final class ClickHousePullSuite extends PullFixture {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  private val later = Start.plusSeconds(60)

  /** A storage of a case, its steps in the case's hand, on a database and an engine of its own. */
  private final class One(val database: TestDatabase, val engine: ClickHouseEngine, val storage: ClickHouseBlabberStorage, val steps: HeldSteps) {
    val store: ChatStore = storage.chat
    def waits(pulls: Int): IO[Unit] = eventually(s"$pulls pulls have read their answers and wait for a step")(steps.waiting.map(_ == pulls))
  }
  private def one(admissions: StoreAdmissions = ClickHouseAdapter.Admissions, engine: EngineConfig => EngineConfig = identity): Resource[IO, One] = for {
    database <- ClickHouseAdapter.database
    made <- ClickHouseAdapter.engine(database, engine(ClickHouseAdapter.config(database)))
    built <- Resource.eval(ClickHouseHeld.built(made, admissions = admissions))
  } yield new One(database, made, built._1, built._2)
  /** The same through a proxy that a case arms with a fault of the wire. */
  private def proxied(units: UnitLimits): Resource[IO, (One, FaultProxy)] = for {
    database <- ClickHouseAdapter.database
    proxy <- Resource.make(IO(new FaultProxy(database.server.uri)))(proxy => IO.blocking(proxy.close()))
    config = Engines.config(database, units)
    made <- ClickHouseAdapter.engine(database, config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
    built <- Resource.eval(ClickHouseHeld.built(made))
  } yield (new One(database, made, built._1, built._2), proxy)
  /** Where a unit stops, holding its state, until the case lets its work go on. */
  private final class Gate {
    val opened = new CountDownLatch(1)
    val go = new CountDownLatch(1)
    def pass(): Unit = { opened.countDown(); Engines.await(go) }
  }
  private def awaited(latch: CountDownLatch): IO[Unit] = IO.blocking(Engines.await(latch))
  /** How many row versions of `kind` the store's table holds, and how many blocks. */
  private def written(database: TestDatabase, kind: String): IO[(Long, Long)] = IO.blocking((
    database.rows(s"SELECT count() AS versions FROM control WHERE kind = '$kind'").head.whole("versions"),
    database.rows("SELECT ifNull(max(seq), 0) AS head FROM control WHERE kind = 'commit'").head.whole("head")))
  /** The session attaches again as it is, at the instant of its first attach: no value of its participant moves. */
  private def reattached(store: ChatStore, of: Participant): IO[Participant] = store.transaction { unit =>
    unit.lockRoom(of.room)
    unit.lockParticipants(Vector(of.id))
    unit.reattach(of.id, of.nick, agentOf(of.sessionKey.getOrElse(fail("a participant without a session key"))), of.about, of.accept, None, Start)
  }
  private def classOf(outcome: Either[Throwable, Any]): Option[StorageFailureClass] = outcome.left.toOption.flatMap(StorageFailure.classOf)

  test("two pulls of one participant that one step took are one version of its acknowledged state in one block: each is answered, the acknowledged sequence is the larger of the two, the sight is that of the pull written last and the activity the one given last") {
    run(one().use { f => import f.*; for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- (1 to 3).toList.traverse_(n => post(store, alice, s"message $n"))
      before <- (written(database, "blabber.seen"), steps.steps).tupled
      _ <- steps.hold
      first <- pull(store, bob, after = 3, at = Start.plusSeconds(30), activity = Some(Activity.Busy)).start
      _ <- waits(1)
      second <- pull(store, bob, after = 1, at = Start.plusSeconds(10)).start
      _ <- waits(2)
      _ <- steps.release
      answers <- List(first, second).traverse(_.joinWithNever)
      after <- (written(database, "blabber.seen"), steps.steps, recorded(store, bob.id)).tupled
      _ = assertEquals(answers.map(_.map(pending => (pending.head, pending.messages.map(_.seq)))), List(Some((3, Vector.empty)), Some((3, Vector(2, 3)))))
      _ = assertEquals(after, ((before._1._1 + 1, before._1._2 + 1), before._2 :+ 2, (3, Some(Start.plusSeconds(10)), Activity.Busy, true)))
    } yield () })
  }

  test("an attach of the session, and messages, between a pull's answer and its step: the mark tells the attach, and the pull is decided again in its step, its caller judged again, and answers the room as it is then, beside a pull whose answer stands although the messages were stored; with more than a page of messages above its cursor the step reads none of them and fails that pull conflict-with-writer without judging its caller again, and nothing of it exists; made again it reads outside the queue of units that write and answers") {
    run(one().use { f => import f.*
      val page = ClickHouseAdapter.Shape.messagePage
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        carol <- agent(store, "carol", "pi:c1", "worker")
        judged <- IO((new AtomicInteger(0), new AtomicInteger(0)))
        _ <- steps.hold
        again <- store.pull(asked(bob, after = 0, at = Start.plusSeconds(5)), _ => { judged._1.incrementAndGet(); () }).start
        stands <- store.pull(asked(carol, after = 0, at = Start.plusSeconds(5)), _ => { judged._2.incrementAndGet(); () }).start
        _ <- waits(2)
        // As many messages as a page holds: decided again, the pull reads them in the step, in one statement.
        _ <- (1 to page).toList.traverse_(n => post(store, alice, s"message $n"))
        _ <- reattached(store, bob)
        _ <- steps.release
        answers <- (again.joinWithNever, stands.joinWithNever).tupled
        _ = assertEquals((answers._1.map(pending => (pending.head, pending.messages.map(_.seq))), answers._2.map(pending => (pending.head, pending.messages.map(_.seq))), judged._1.get, judged._2.get),
          (Some((page, (1 to page).toVector)), Some((0, Vector.empty)), 2, 1))
        // One message more above the cursor than a page holds.
        _ <- post(store, alice, "one more than a page")
        _ <- steps.hold
        refused <- store.pull(asked(bob, after = 0, at = later, activity = Some(Activity.Busy)), _ => { judged._1.incrementAndGet(); () }).attempt.start
        _ <- waits(1)
        _ <- reattached(store, bob)
        attached <- (recorded(store, bob.id), written(database, "blabber.seen")).tupled
        _ <- steps.release
        outcome <- refused.joinWithNever
        after <- (recorded(store, bob.id), written(database, "blabber.seen")).tupled
        // Judged in the unit that read its answer, the third time in all, and not in the step that failed it.
        _ = assertEquals((classOf(outcome), judged._1.get, after), (Some(StorageFailureClass.ConflictWithWriter), 3, attached))
        made <- pull(store, bob, after = 0, at = later)
        _ = assertEquals(made.map(pending => (pending.head, pending.messages.size)), Some((page + 1, page + 1)))
      } yield ()
    })
  }

  test("through the routes, a pull that its step fails conflict-with-writer in one process is answered 503 unavailable with Retry-After: 1 and without a failure line; the request made again is answered") {
    run(ClickHouseHeld.routes.use { (routes, store) =>
      val failures = (lines: Vector[String]) => lines.filter(_.startsWith("blabber failure"))
      for {
        _ <- routes.attach(Accounts.Alice, "pi:a1", "api").map(reply => assertEquals(reply.status, 200))
        _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer").map(reply => assertEquals(reply.status, 200))
        before <- routes.lines.get.map(failures)
        _ <- store.hold
        pulling <- routes.pull(Accounts.Bob, "pi:b1", after = 0).start
        _ <- eventually("the pull has read its answer and waits for a step")(store.waiting.map(_ == 1))
        // More messages than a page holds, and an attach of the pull's session, between its answer and its step.
        _ <- (1 to ClickHouseAdapter.Shape.messagePage + 1).toList.traverse_(n => routes.post(Accounts.Alice, "pi:a1", s"message $n").map(reply => assertEquals(reply.status, 200)))
        _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer").map(reply => assertEquals(reply.status, 200))
        _ <- store.release
        refused <- pulling.joinWithNever
        lines <- routes.lines.get.map(failures)
        again <- routes.pull(Accounts.Bob, "pi:b1", after = 0)
        _ = assertEquals(((refused.status, refused.code, refused.header("Retry-After")), lines, again.status), ((503, Some("unavailable"), Some("1")), before, 200))
      } yield ()
    })
  }

  test("an archive of the room, and the absence sweep, between a pull's answer and its step end the pull's participant in a unit that the mark tells: the pull is decided again in its step, its caller judged again, and comes out empty, and nothing of it exists, no version of its acknowledged state and no block") {
    run(one().use { f => import f.*
      World.create(store, Fixtures.limits).flatMap { world =>
        /** A pull of Bob's session in `room`, `ends` between its answer and its step: its answer, how often its
          * caller was judged, whether the step wrote anything, and whether Bob is active afterwards. */
        def gap(room: String, ends: IO[Unit]) = {
          def bob = store.read(_.participantBySession(room, "bob", "pi:b1").map(p => (p.ackedSeq, p.lastSeenAt, p.activity, p.active)))
          val judged = new AtomicInteger(0)
          for {
            _ <- world.attach(Alice, "pi:a1", "api", room = room)
            _ <- world.attach(Bob, "pi:b1", "reviewer", room = room)
            _ <- world.post(Alice, "pi:a1", "one", room = room)
            _ <- steps.hold
            pulling <- store.pull(SessionPull(room, "bob", "pi:b1", 1, 10, Start.plusSeconds(5), Some(Activity.Busy)), _ => { judged.incrementAndGet(); () }).start
            _ <- waits(1)
            _ <- ends
            ended <- (bob, written(database, "blabber.seen")).tupled
            _ <- steps.release
            answer <- pulling.joinWithNever
            after <- (bob, written(database, "blabber.seen")).tupled
          } yield (answer, judged.get, after == ended, after._1.map(_._4))
        }
        for {
          archived <- gap("r-archive", world.archive(Root, true, room = "r-archive").void)
          // A sweep at a time beyond the room's retention marks the sessions of the room as left for absence.
          swept <- gap("r-absent", world.time.advance((RetentionDays + 1).days) *> world.service.sweep.void)
          _ = assertEquals((archived, swept), ((Option.empty[Pending], 2, true, Some(false)), (Option.empty[Pending], 2, true, Some(false))))
        } yield ()
      }
    })
  }

  test("what the work of one pull throws after it wrote is that pull's alone: a pull that is decided again in a step, acknowledged there and then fails at a message it cannot read, fails with that, and its scope is dropped: nothing of it exists, the next pull of the same session is decided from the participant as it was, and the step records it and the pull of another session") {
    run(one().use { f => import f.*; for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      carol <- agent(store, "carol", "pi:c1", "worker")
      _ <- post(store, alice, "one") *> post(store, alice, "two")
      _ <- steps.hold
      // Bob's first pull reads the second message; his second is beyond the head and reads none; Carol's stands.
      failing <- pull(store, bob, after = 1, at = Start.plusSeconds(10), activity = Some(Activity.Busy)).attempt.start
      _ <- waits(1)
      second <- pull(store, bob, after = 100, at = Start.plusSeconds(20)).start
      _ <- waits(2)
      other <- pull(store, carol, after = 2, at = later).start
      _ <- waits(3)
      // Between the answers and the step: the second message's row becomes one that cannot be read, and Bob's
      // session attaches again, so that the step decides his pulls again and reads his messages itself.
      _ <- engine.write(_.put(ponygirls.clickhouse.Row(BlabberKinds.Message, Keys.message(MainRoom, 2, ClickHouseAdapter.Shape.bucket), "{", ponygirls.clickhouse.Columns.empty)))
      _ <- reattached(store, bob)
      before <- steps.steps
      _ <- steps.release
      outcomes <- (failing.joinWithNever, second.joinWithNever, other.joinWithNever).tupled
      after <- (recorded(store, bob.id), recorded(store, carol.id), steps.steps).tupled
      // The first pull had written its acknowledgement, with its activity, when it failed: none of it is left, in
      // the block or in what the unit answered the second pull from.
      _ = assertEquals((outcomes._1.isLeft, outcomes._1.left.toOption.flatMap(StorageFailure.classOf), outcomes._2.map(_.head), outcomes._3.map(_.head), after),
        (true, Option.empty[StorageFailureClass], Some(2), Some(2), ((2, Some(Start.plusSeconds(20)), Activity.Unknown, true), (2, Some(later), Activity.Unknown, true), before :+ 3)))
    } yield () })
  }

  test("a step is bounded by the pulls it takes as well as by the rows it reads: three hundred pulls of one session that wait, a message above their cursor, and an attach of the session as it is before the steps go on, are decided again in steps of at most 127, none of them fails, and a unit that may write which arrived while the first step ran stores its message after that one step: the pulls of the first step answer the room as it was, those of the next as that unit left it") {
    val Pulls = 300
    run(one(admissions = ClickHouseAdapter.Admissions.copy(pulls = Pulls)).use { f => import f.*
      val (gate, judged) = (new Gate, new AtomicInteger(0))
      // Every pull's caller is judged once where its answer is read; the next judgement is the first of a step,
      // which stays there, its unit open, until the case lets it go on.
      val judge: CallerStanding => Unit = _ => if (judged.incrementAndGet() == Pulls + 1) gate.pass()
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        before <- steps.steps
        _ <- steps.hold
        // A few at a time: the suites' engine admits 8 units that only read at once and 64 waiting.
        pulls <- (1 to Pulls).toVector.grouped(48).toVector.foldLeftM(Vector.empty[cats.effect.FiberIO[Either[Throwable, Option[Pending]]]]) { (started, group) =>
          group.traverse(_ => store.pull(asked(bob, after = 0, at = later), judge).attempt.start).map(started ++ _).flatTap(all => waits(all.size))
        }
        _ <- reattached(store, bob)
        _ <- steps.release
        _ <- awaited(gate.opened)
        // A unit that may write arrives while the first step's unit is open: the second message of the room.
        second = StoredMessage(Message(MainRoom, 2, MessageKind.Chat, alice.owner, Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None, Vector.empty, "two", None, Start), None, Vector.empty)
        stored <- Engines.arriving(engine) { view => view.put(BlabberRows.head(MainRoom, 2)); view.put(BlabberRows.message(second, ClickHouseAdapter.Shape.bucket)); view.put(BlabberRows.due(second)) }
        _ <- IO(gate.go.countDown())
        answers <- pulls.traverse(_.joinWithNever)
        _ <- stored
        after <- steps.steps
        heads = answers.map(_.map(_.map(pending => (pending.head, pending.messages.map(_.seq)))))
        _ = assertEquals((answers.count(_.isLeft), heads.count(_ == Right(Some((1, Vector(1))))), heads.count(_ == Right(Some((2, Vector(1, 2))))), after.drop(before.size), judged.get),
          (0, 127, Pulls - 127, Vector(127, 127, 46), 2 * Pulls))
        _ = assertEquals(PullSteps.StepPulls, 127, "the most pulls of a step in a serving process")
      } yield ()
    })
  }

  /** The outcome of a pull that was started, awaited no longer than a state that the system reaches by itself is: a
    * pull is not cancelable from its answer to its step's end, so a case never waits for one directly that a
    * stranded step could leave waiting. */
  private def outcome[A](pulling: cats.effect.FiberIO[A]): IO[A] =
    eventually("the pull is answered")(pulling.join.as(true).timeoutTo(100.millis, IO.pure(false))) *> pulling.joinWithNever

  test("a hook that throws where it is asked for the unit of a step, in the call and not in its effect, fails that step as a unit that failed does: the pull that waits for it fails with what was thrown, no pull is left waiting and nothing of it exists; and the steps go on: a pull that comes afterwards is answered") {
    run(one().use { f => import f.*
      val thrown = new IllegalStateException("thrown where the unit of a step is asked for")
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        _ <- post(store, alice, "one")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        before <- (recorded(store, bob.id), steps.steps).tupled
        _ <- steps.throwAtUnit(thrown)
        refused <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt.start.flatMap(outcome)
        nothing <- (recorded(store, bob.id), steps.steps, steps.waiting).tupled
        again <- pull(store, bob, after = 1, at = later).attempt.start.flatMap(outcome)
        _ = assertEquals((refused.left.toOption, nothing, again.map(_.map(_.head))), (Option[Throwable](thrown), (before._1, before._2, 0), Right(Some(1))))
      } yield ()
    })
  }

  test("a hook that throws where it is told what a step took, in the call and not in its effect, after the step's unit has ended well, is not heard: the pulls of the step are answered and recorded; and the steps go on: a pull that comes afterwards is answered") {
    run(one().use { f => import f.*
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        _ <- steps.hold
        pulls <- List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))).traverse(_.attempt.start)
        _ <- waits(2)
        _ <- steps.throwAtTaken(new IllegalStateException("thrown where a step tells what it took")) *> steps.release
        told <- pulls.traverse(outcome)
        made <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        again <- pull(store, bob, after = 1, at = later).attempt.start.flatMap(outcome)
        _ = assertEquals((told.map(_.map(_.map(_.head))), made, again.map(_.map(_.head))),
          (List.fill(2)(Right(Some(1))), ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true)), Right(Some(1))))
      } yield ()
    })
  }

  private val unknown = Option(StorageFailureClass.OutcomeUnknown)

  test("the effect of a step's unit that is cancelled before the step's work began, where no unit of work was asked for: the pull that waits for that step fails outcome-unknown, no pull is left waiting and nothing of it exists; and the steps go on: a pull that comes afterwards is taken by a later step and answered") {
    run(one().use { f => import f.*
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        _ <- post(store, alice, "one")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        before <- (recorded(store, bob.id), steps.steps).tupled
        _ <- steps.cancelAtUnit(HeldSteps.Cancelled.Unasked)
        told <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt.start.flatMap(outcome)
        nothing <- (recorded(store, bob.id), steps.steps, steps.waiting).tupled
        again <- pull(store, bob, after = 1, at = later).attempt.start.flatMap(outcome)
        after <- (recorded(store, bob.id), steps.steps).tupled
        _ = assertEquals((classOf(told), nothing, again.map(_.map(_.head)), after),
          (unknown, (before._1, before._2, 0), Right(Some(1)), ((1, Some(later), Activity.Unknown, true), before._2 :+ 1)))
      } yield ()
    })
  }

  test("the effect of a step's unit that is cancelled while its unit is open and before the step's work began in it: the pull that waits for that step fails outcome-unknown at once; the unit runs on, and its work, which begins when the step is over, takes no pull, not the one that waits by then either, and writes nothing; that pull is taken by the step after it and answered") {
    run(one().use { f => import f.*
      val open = new HeldSteps.Cancelled.Open(worked = false)
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        _ <- post(store, alice, "one")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        carol <- agent(store, "carol", "pi:c1", "worker")
        before <- (recorded(store, bob.id), recorded(store, carol.id), steps.steps, written(database, "blabber.seen")).tupled
        _ <- steps.cancelAtUnit(open)
        told <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt.start.flatMap(outcome)
        // The next pull reads its answer and waits: the unit of its step is behind the open one in the queue.
        next <- pull(store, carol, after = 1, at = later).attempt.start
        _ <- waits(1)
        _ <- IO(open.go.countDown())
        answered <- outcome(next)
        after <- (recorded(store, bob.id), recorded(store, carol.id), steps.steps, written(database, "blabber.seen")).tupled
        // One step's unit ended well, of one pull, and wrote one version of an acknowledged state in one block.
        _ = assertEquals((classOf(told), answered.map(_.map(_.head)), after),
          (unknown, Right(Some(1)), (before._1, (1, Some(later), Activity.Unknown, true), before._3 :+ 1, (before._4._1 + 1, before._4._2 + 1))))
      } yield ()
    })
  }

  test("the effect of a step's unit that is cancelled after the step's work began, its unit still open: every pull the step took fails outcome-unknown, at once and while nothing of them is written; the unit runs to its end, as the engine lets a unit that runs, and their acknowledgements are read afterwards; and the steps go on: a pull that came meanwhile is taken by the step after it and answered") {
    run(one().use { f => import f.*
      val open = new HeldSteps.Cancelled.Open(worked = true)
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        carol <- agent(store, "carol", "pi:c1", "worker")
        _ <- post(store, alice, "one")
        before <- (recorded(store, alice.id), recorded(store, bob.id), steps.steps).tupled
        _ <- steps.hold
        pulls <- List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))).traverse(_.attempt.start)
        _ <- waits(2)
        _ <- steps.cancelAtUnit(open) *> steps.release
        told <- pulls.traverse(outcome)
        unwritten <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        next <- pull(store, carol, after = 1, at = later).attempt.start
        _ <- waits(1)
        _ <- IO(open.go.countDown())
        answered <- outcome(next)
        after <- (recorded(store, alice.id), recorded(store, bob.id), recorded(store, carol.id), steps.steps).tupled
        _ = assertEquals((told.map(classOf), unwritten, answered.map(_.map(_.head)), after),
          (List.fill(2)(unknown), (before._1, before._2), Right(Some(1)),
            ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true), (1, Some(later), Activity.Unknown, true), before._3 :+ 1)))
      } yield ()
    })
  }

  test("a hook whose effect is cancelled where it is told what a step took, after the step's unit has ended well, is not heard: the pulls of the step are answered and recorded; and the steps go on: a pull that comes afterwards is answered") {
    run(one().use { f => import f.*
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        before <- steps.steps
        _ <- steps.hold
        pulls <- List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))).traverse(_.attempt.start)
        _ <- waits(2)
        _ <- steps.cancelAtTaken *> steps.release
        told <- pulls.traverse(outcome)
        made <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        again <- pull(store, bob, after = 1, at = later).attempt.start.flatMap(outcome)
        after <- steps.steps
        // The step whose hearing was cancelled told the fixture nothing; the one after it did.
        _ = assertEquals((told.map(_.map(_.map(_.head))), made, again.map(_.map(_.head)), after),
          (List.fill(2)(Right(Some(1))), ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true)), Right(Some(1)), before :+ 1))
      } yield ()
    })
  }

  test("the engine is closed while pulls wait for their step: the step cannot begin, each of them fails runtime-closed, the refusal of an engine that is closed, and none is left waiting; a pull that is made afterwards fails so where it reads") {
    val closing = for {
      database <- ClickHouseAdapter.database
      made <- Resource.eval(ClickHouseAdapter.engine(database).allocated)
      built <- Resource.eval(ClickHouseHeld.built(made._1))
    } yield (new One(database, made._1, built._1, built._2), made._2)
    run(closing.use { (f, close) => import f.*
      val closed = Option[Throwable](RuntimeFailure("runtime-closed"))
      (for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        _ <- steps.hold
        pulls <- List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))).traverse(_.attempt.start)
        _ <- waits(2)
        _ <- close
        _ <- steps.release
        told <- pulls.traverse(outcome)
        left <- steps.waiting
        afterwards <- pull(store, bob, after = 1, at = later).attempt.start.flatMap(outcome)
        _ = assertEquals((told.map(_.left.toOption), left, afterwards.left.toOption), (List.fill(2)(closed), 0, closed))
      } yield ()).guarantee(close.attempt.void)
    })
  }

  test("a step that the engine's queue of units that may write refuses has taken no pull when it fails: it then takes what waits at that moment, as far as a step reaches, and fails each of those pulls with the refusal, admission-full, which carries no class; no pull is left waiting, nothing of them exists, and made again they are recorded") {
    run(one(engine = config => config.copy(writers = AdmissionConfig(1, 1, 30.seconds))).use { f => import f.*
      val gate = new Gate
      def both(alice: Participant, bob: Participant) = List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)))
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        before <- (recorded(store, alice.id), recorded(store, bob.id), steps.steps).tupled
        _ <- steps.hold
        pulls <- both(alice, bob).traverse(_.attempt.start)
        _ <- waits(2)
        // The one unit that may write at a time is held open, and the one place behind it is taken.
        holding <- engine.write(_ => gate.pass()).start
        _ <- awaited(gate.opened)
        queued <- Engines.arriving(engine)(_ => ())
        _ <- steps.release
        _ <- eventually("no pull waits")(steps.waiting.map(_ == 0))
        outcomes <- pulls.traverse(_.joinWithNever)
        nothing <- (recorded(store, alice.id), recorded(store, bob.id), steps.steps).tupled
        _ = assertEquals((outcomes.map(_.left.toOption), nothing), (List.fill(2)(Option[Throwable](RuntimeFailure("admission-full"))), before))
        _ <- IO(gate.go.countDown()) *> holding.joinWithNever *> queued
        again <- both(alice, bob).sequence
        made <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        _ = assertEquals((again.map(_.map(_.head)), made), (List(Some(1), Some(1)), ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true))))
      } yield ()
    })
  }

  test("a pull beyond those the storage holds at once fails admission-full before it reads: its caller is not judged and nothing of it exists; the pulls that wait are answered when their step has ended, and a place is free again") {
    run(one(admissions = ClickHouseAdapter.Admissions.copy(pulls = 2)).use { f => import f.*; for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      carol <- agent(store, "carol", "pi:c1", "worker")
      _ <- post(store, alice, "one")
      before <- recorded(store, carol.id)
      judged = new AtomicInteger(0)
      _ <- steps.hold
      pulls <- List(pull(store, alice, after = 1), pull(store, bob, after = 1)).traverse(_.start)
      _ <- waits(2)
      beyond <- store.pull(asked(carol, after = 1, at = later, activity = Some(Activity.Busy)), _ => { judged.incrementAndGet(); () }).attempt
      nothing <- recorded(store, carol.id)
      _ = assertEquals((beyond.left.toOption, judged.get, nothing), (Option[Throwable](RuntimeFailure("admission-full")), 0, before))
      _ <- steps.release
      answers <- pulls.traverse(_.joinWithNever)
      made <- pull(store, carol, after = 1, at = later)
      _ = assertEquals((answers.map(_.map(_.head)), made.map(_.head)), (List(Some(1), Some(1)), Some(1)))
    } yield () })
  }

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  test("the server is killed when the block of a step has landed and before its read-back: no pull of the step is answered, each fails outcome-unknown; after the restart a unit reads every acknowledgement of the step, and the pulls made again are answered") {
    run(proxied(Engines.Units.copy(duration = 2.seconds)).use { (f, proxy) => import f.*
      val killed = new CountDownLatch(1)
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        _ <- steps.hold
        pulls <- List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))).traverse(_.attempt.start)
        _ <- waits(2)
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { database.server.kill(); killed.countDown() })))
        _ <- steps.release
        _ <- awaited(killed)
        outcomes <- pulls.traverse(_.joinWithNever)
        _ <- IO.blocking(database.server.start())
        whole <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        _ = assertEquals((outcomes.map(classOf), whole, proxy.unused),
          (List.fill(2)(Option(StorageFailureClass.OutcomeUnknown)), ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true)), 0))
        again <- (pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later)).tupled
        _ = assertEquals((again._1.map(_.head), again._2.map(_.head)), (Some(1), Some(1)))
      } yield ()
    })
  }

  test("the server is killed before the block of a step is whole there: every pull of the step fails as a store that is unavailable, without a class, and none is answered; after the restart nothing of them exists, and made again they are recorded") {
    run(proxied(Engines.Units).use { (f, proxy) => import f.*
      val held = new ponygirls.clickhouse.Held
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      def both(alice: Participant, bob: Participant) = List(pull(store, alice, after = 1, at = later), pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)))
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one")
        before <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        _ <- steps.hold
        pulls <- both(alice, bob).traverse(_.attempt.start)
        _ <- waits(2)
        // The first attempt reaches the server without its last bytes; the repeat waits in the proxy until the server is dead.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.Hold(held)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        _ <- steps.release
        _ <- awaited(held.arrived) *> awaited(parked)
        _ <- IO.blocking { database.server.kill(); gate.countDown(); held.abandon(); database.server.start() }
        outcomes <- pulls.traverse(_.joinWithNever)
        nothing <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        _ = assertEquals((outcomes.map(_.left.toOption.map { case failure: ClickHouseFailure => (failure.code, StorageFailure.classOf(failure)); case other => (other.toString, None) }), nothing),
          (List.fill(2)(Option(("store-unavailable", Option.empty[StorageFailureClass]))), before))
        again <- both(alice, bob).sequence
        made <- (recorded(store, alice.id), recorded(store, bob.id)).tupled
        _ = assertEquals((again.map(_.map(_.head)), made), (List(Some(1), Some(1)), ((1, Some(later), Activity.Unknown, true), (1, Some(later), Activity.Busy, true))))
      } yield ()
    })
  }

  test("two processes on one database, where the owner's decision has one (Q293): a step of the one that is open across a commit of the other fails conflict-with-writer, and each pull it took fails with it and records nothing, its participant's rows read through the other process as they were; made again each pull is answered by the state as it then is; and so the other way round") {
    val two = for {
      database <- ClickHouseAdapter.database
      first <- ClickHouseAdapter.engine(database).evalMap(ClickHouseHeld.built(_))
      second <- ClickHouseAdapter.engine(database).evalMap(ClickHouseHeld.built(_))
    } yield (first, second)
    run(two.use { (first, second) =>
      /** Two pulls from `cursor` that one step of `stepping` takes; the step's unit is held open after its read, in
        * the judgement of the pull it decides again, while `other` stores a message: the classes the pulls failed
        * with, whether what `other` reads of the two participants is as it was before the step, how many steps of
        * `stepping` ended well meanwhile, and the heads the pulls answer when they are made again, with the sequence
        * of the message that `other` stored. */
      def across(stepping: (ClickHouseBlabberStorage, HeldSteps), other: ClickHouseBlabberStorage, alice: Participant, bob: Participant, cursor: Int) = {
        val (storage, steps) = stepping
        val (gate, judged) = (new Gate, new AtomicInteger(0))
        def rows = other.chat.read(view => Vector(alice, bob).map(of => view.participants(MainRoom).find(_.id == of.id).map(p => (p.ackedSeq, p.lastSeenAt, p.activity, p.active))))
        for {
          ended <- steps.steps
          _ <- steps.hold
          // Alice's caller is judged a second time in the step, which decides her pull again after an attach of her
          // session: there the step's unit stays open.
          pulls <- List(storage.chat.pull(asked(alice, after = cursor, at = later), _ => if (judged.incrementAndGet() == 2) gate.pass()),
            storage.chat.pull(asked(bob, after = cursor, at = later, activity = Some(Activity.Busy)), admitted)).traverse(_.attempt.start)
          _ <- eventually("two pulls have read their answers and wait for a step")(steps.waiting.map(_ == 2))
          _ <- reattached(storage.chat, alice)
          before <- rows
          _ <- steps.release
          _ <- awaited(gate.opened)
          stored <- post(other.chat, bob, s"stored by the other process above $cursor")
          _ <- IO(gate.go.countDown())
          outcomes <- pulls.traverse(_.joinWithNever)
          after <- (rows, steps.steps).tupled
          again <- (storage.chat.pull(asked(alice, after = cursor, at = later), admitted), storage.chat.pull(asked(bob, after = cursor, at = later), admitted)).tupled
        } yield (outcomes.map(classOf), after._1 == before, after._2.size - ended.size, again._1.map(_.head), again._2.map(_.head), stored)
      }
      val conflict = List.fill(2)(Option(StorageFailureClass.ConflictWithWriter))
      for {
        alice <- agent(first._1.chat, "alice", "pi:a1", "api")
        bob <- agent(first._1.chat, "bob", "pi:b1", "reviewer")
        one <- across(first, second._1, alice, bob, cursor = 0)
        _ = assertEquals(one, (conflict, true, 0, Some(1), Some(1), 1))
        other <- across(second, first._1, alice, bob, cursor = 1)
        _ = assertEquals(other, (conflict, true, 0, Some(2), Some(2), 2))
      } yield ()
    })
  }

  test("a step at its size: the pulls of 127 sessions of one room are decided from the 256 keys that one call of several reads takes, and one step takes them, reads their rows in one statement and writes their acknowledgements in one block, while the pull of one more session waits for the next step; of sessions of as many rooms a step takes 64") {
    val recorded: Resource[IO, (TestDatabase, ClickHouseBlabberStorage, HeldSteps, RecordingWire)] = for {
      database <- ClickHouseAdapter.database
      engine <- ClickHouseAdapter.recorded(database)
      built <- Resource.eval(ClickHouseHeld.built(engine._1, admissions = ClickHouseAdapter.Admissions.copy(pulls = 128)))
    } yield (database, built._1, built._2, engine._2)
    run(recorded.use { (database, storage, steps, wire) =>
      val store = storage.chat
      /** `count` sessions, each of another account, the `i`-th in the room `room(i)`: made in one unit of work. */
      def sessions(count: Int, room: Int => String): IO[Vector[Participant]] = store.transaction { unit =>
        (1 to count).toVector.map { i =>
          val found = unit.lockOrCreateRoom(room(i), RetentionDays, s"owner$i", Start)
          unit.insertParticipant(NewParticipant(found.id, s"owner$i", s"nick$i", ParticipantKind.Agent, "", Some(agentOf(s"pi:s$i")), Some(s"pi:s$i"), "", Accept.Room,
            found.lastSeq, Some(Start), Start))
        }
      }
      /** A pull of each of `participants`, all waiting before the steps go on: how many pulls each step took, the
        * statements the steps sent, and how many versions of acknowledged states they wrote. */
      def stepped(participants: Vector[Participant]) = for {
        before <- (steps.steps, written(database, "blabber.seen")).tupled
        _ <- steps.hold
        // A few at a time: the suites' engine admits 8 units that only read at once and 64 waiting.
        pulls <- participants.grouped(32).toVector.foldLeftM(Vector.empty[cats.effect.FiberIO[Option[Pending]]]) { (started, group) =>
          group.traverse(of => store.pull(asked(of, after = 0, at = later), admitted).start).map(started ++ _).flatTap(all =>
            eventually(s"${all.size} pulls have read their answers and wait for a step")(steps.waiting.map(_ == all.size)))
        }
        sent <- IO(wire.requests.size)
        _ <- steps.release
        answers <- pulls.traverse(_.joinWithNever)
        after <- (steps.steps, written(database, "blabber.seen")).tupled
        _ = assertEquals(answers.count(_.exists(_.head == 0)), participants.size)
      } yield (after._1.drop(before._1.size), wire.requests.drop(sent).map(ClickHouseStorageSuite.named), after._2._1 - before._2._1, after._2._2 - before._2._2)
      val twoSteps = List("opening read", "several reads", "block", "read-back", "opening read", "several reads", "block", "read-back")
      for {
        _ = assertEquals(PullSteps.StepKeys, 256)
        room <- sessions(128, _ => MainRoom)
        one <- stepped(room)
        // Two rows of the room and two of each of 127 sessions are 256 keys: the 128th session's two are beyond a call.
        _ = assertEquals(one, (Vector(127, 1), twoSteps, 128L, 2L))
        rooms <- sessions(65, i => s"room-$i")
        many <- stepped(rooms)
        // Four rows a session where each is of another room: 64 sessions are 256 keys.
        _ = assertEquals(many, (Vector(64, 1), twoSteps, 65L, 2L))
      } yield ()
    })
  }

  // The order of one participant's pulls. Nothing holds the steps in these cases: a pull that has joined the queue
  // is written and answered, so one that is not answered while an earlier pull of its participant reads is held by
  // that pull alone.

  /** A judgement at which a pull's unit that only reads stays open until the case lets it go on. */
  private def heldAt(gate: Gate): CallerStanding => Unit = _ => gate.pass()
  /** A pull that was started: its fiber, and whether it has been answered or failed by now. */
  private final class Started(val fiber: cats.effect.FiberIO[Either[Throwable, Option[Pending]]], val ended: IO[Boolean])
  private def started(pulling: IO[Option[Pending]]): IO[Started] =
    IO.ref(false).flatMap(ended => (pulling.attempt <* ended.set(true)).start.map(new Started(_, ended.get)))
  /** Waits until a pull that was made while an earlier pull of its participant reads has read its own answer: it
    * then waits in its line, the one pull there whose answer is read; or, where nothing kept it there, it has been
    * answered, which the case that expects it to wait then finds. */
  private def hasRead(storage: ClickHouseBlabberStorage, pull: Started): IO[Unit] =
    eventually("the later pull has read its answer")((storage.pullsLined, pull.ended).mapN((lined, ended) => lined == (1, 1) || ended))
  /** Whether the fiber has ended, asked for no longer than a state that the system reaches by itself is. */
  private def ended(fiber: cats.effect.FiberIO[?]): IO[Boolean] = fiber.join.as(true).timeoutTo(100.millis, IO.pure(false))
  /** Asks for the cancellation of `fiber` and ends when it is asked for; the fiber it ends with waits for the
    * cancelled fiber's end. Whoever calls a fiber's `cancel` returns only when that fiber has ended, and a pull
    * that is cancelled while its unit waits for a reader's place ends only when the engine's admission gives it the
    * place (the shared runtime's `Admission`): a case that has the place given must know that the cancellation is
    * asked for by then, and cannot wait for the call to return. A fiber's `cancel` marks the fiber as cancelled in
    * its first step and waits for the fiber's end in its second, the first that is asynchronous (cats-effect 3.7.1,
    * `IOFiber`); `syncStep` runs an effect here and now as far as its first asynchronous step. Were that otherwise
    * in another version, the case that uses this would find the cancelled pull's caller judged. */
  private def cancelling(fiber: cats.effect.FiberIO[?]): IO[cats.effect.FiberIO[Unit]] =
    IO(fiber.cancel.syncStep(Int.MaxValue).unsafeRunSync()).flatMap(_.fold(identity, IO.pure).start)

  test("two pulls of one participant that overlap, the earlier one's read still open when the later one has read its answer: the later pull waits in its participant's line, outside the queue, and is neither written nor answered although nothing holds the steps; when the earlier read ends, the two join the queue in the order in which they reached the storage and one step writes them so: the later pull's sight and activity stand over the earlier one's") {
    run(one().use { f => import f.*
      val gate = new Gate
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- (1 to 3).toList.traverse_(n => post(store, alice, s"message $n"))
        before <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen")).tupled
        earlier <- store.pull(asked(bob, after = 3, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), heldAt(gate)).attempt.start
        _ <- awaited(gate.opened)
        later <- started(pull(store, bob, after = 1, at = Start.plusSeconds(10), activity = Some(Activity.Idle)))
        _ <- hasRead(storage, later)
        held <- (later.ended, storage.pullsLined, steps.waiting, steps.steps, recorded(store, bob.id), written(database, "blabber.seen")).tupled
        _ = assertEquals(held, (false, (1, 1), 0, before._2, before._1, before._3))
        _ <- IO(gate.go.countDown())
        answers <- List(earlier, later.fiber).traverse(outcome)
        after <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen"), storage.pullsLined).tupled
        _ = assertEquals(answers.map(_.map(_.map(pending => (pending.head, pending.messages.map(_.seq))))), List(Right(Some((3, Vector.empty))), Right(Some((3, Vector(2, 3))))))
        // One step took both, the earlier first: one version of the acknowledged state in one block, with the
        // earlier pull's sequence and, over its sight and its activity, the later pull's.
        _ = assertEquals(after, ((3, Some(Start.plusSeconds(10)), Activity.Idle, true), before._2 :+ 2, (before._3._1 + 1, before._3._2 + 1), (0, 0)))
      } yield ()
    })
  }

  test("an earlier pull that answers empty lets the later pull of its participant go: it read a state in which the session had no participant, and its unit is still open when the session has attached and the later pull has read its answer, which waits in the line meanwhile; when the earlier pull has ended, empty, the later one joins the queue and is answered, and its report stands") {
    run(one().use { f => import f.*
      val gate = new Gate
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        _ <- post(store, alice, "one")
        before <- steps.steps
        // The session has no participant yet: the earlier pull reads that state, and answers empty when it goes on.
        earlier <- store.pull(SessionPull(MainRoom, "bob", "pi:b1", 0, 50, Start.plusSeconds(30), Some(Activity.Busy)), heldAt(gate)).attempt.start
        _ <- awaited(gate.opened)
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        later <- started(pull(store, bob, after = 1, at = Start.plusSeconds(10), activity = Some(Activity.Idle)))
        _ <- hasRead(storage, later)
        held <- (later.ended, storage.pullsLined, steps.waiting).tupled
        _ = assertEquals(held, (false, (1, 1), 0))
        _ <- IO(gate.go.countDown())
        answers <- (outcome(earlier), outcome(later.fiber)).tupled
        after <- (recorded(store, bob.id), steps.steps, storage.pullsLined).tupled
        _ = assertEquals((answers._1, answers._2.map(_.map(_.head)), after),
          (Right(Option.empty[Pending]), Right(Some(1)), ((1, Some(Start.plusSeconds(10)), Activity.Idle, true), before :+ 1, (0, 0))))
      } yield ()
    })
  }

  test("an earlier pull that fails lets the later pull of its participant go: its judgement throws when its unit, open while the later pull has read its answer and waits in the line, goes on; when the earlier pull has failed with that, the later one joins the queue and is answered, and its report stands; nothing of the earlier pull exists") {
    run(one().use { f => import f.*
      val gate = new Gate
      val refused = new IllegalStateException("the caller of the earlier pull stands no longer")
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one") *> post(store, alice, "two")
        before <- steps.steps
        earlier <- store.pull(asked(bob, after = 2, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), _ => { gate.pass(); throw refused }).attempt.start
        _ <- awaited(gate.opened)
        later <- started(pull(store, bob, after = 1, at = Start.plusSeconds(10), activity = Some(Activity.Idle)))
        _ <- hasRead(storage, later)
        held <- (later.ended, storage.pullsLined, steps.waiting).tupled
        _ = assertEquals(held, (false, (1, 1), 0))
        _ <- IO(gate.go.countDown())
        answers <- (outcome(earlier), outcome(later.fiber)).tupled
        after <- (recorded(store, bob.id), steps.steps, storage.pullsLined).tupled
        // The earlier pull's cursor, 2, is acknowledged nowhere, and its activity is not the participant's.
        _ = assertEquals((answers._1.left.toOption, answers._2.map(_.map(_.messages.map(_.seq))), after),
          (Option[Throwable](refused), Right(Some(Vector(2))), ((1, Some(Start.plusSeconds(10)), Activity.Idle, true), before :+ 1, (0, 0))))
      } yield ()
    })
  }

  test("an earlier pull that is cancelled while it reads lets the later pull of its participant go: cancelled while its unit waits for the engine's one reader's place, it ends when that place is given to it, its caller never judged, and stands in its line no longer; the later pull, admitted behind it, then reads, joins the queue and is answered, and its report stands; nothing of the earlier pull exists") {
    run(one(engine = config => config.copy(readers = AdmissionConfig(1, 64, 30.seconds))).use { f => import f.*
      val (gate, judged) = (new Gate, new AtomicInteger(0))
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- post(store, alice, "one") *> post(store, alice, "two")
        before <- steps.steps
        // The engine's one place for a unit that only reads is held, by a unit of the case's own.
        holding <- engine.read(_ => gate.pass()).start
        _ <- awaited(gate.opened)
        earlier <- store.pull(asked(bob, after = 2, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), _ => { judged.incrementAndGet(); () }).start
        _ <- eventually("the earlier pull is admitted and stands in its line")(storage.pullsLined.map(_ == (1, 0)))
        later <- pull(store, bob, after = 1, at = Start.plusSeconds(10), activity = Some(Activity.Idle)).attempt.start
        _ <- eventually("the later pull is admitted and stands behind it")(storage.pullsLined.map(_ == (2, 0)))
        canceller <- cancelling(earlier)
        _ <- IO(gate.go.countDown()) *> holding.joinWithNever
        _ <- eventually("whoever cancelled the earlier pull has returned")(ended(canceller))
        cancelled <- earlier.join.map(_.isCanceled)
        answer <- outcome(later)
        after <- (recorded(store, bob.id), steps.steps, storage.pullsLined).tupled
        // The earlier pull's cursor, 2, is acknowledged nowhere, and its activity is not the participant's.
        _ = assertEquals((cancelled, judged.get, answer.map(_.map(_.messages.map(_.seq))), after),
          (true, 0, Right(Some(Vector(2))), ((1, Some(Start.plusSeconds(10)), Activity.Idle, true), before :+ 1, (0, 0))))
      } yield ()
    })
  }

  test("a pull that is cancelled while it waits in its line for an earlier pull of its participant leaves nothing: whoever cancelled it has returned while the earlier pull reads still, the pull stands in the line no longer, and nothing of it is written, then or later; a third pull of the participant, made afterwards, waits for the earlier pull alone, and when that one's read ends one step writes the two, in their order, as if the cancelled pull had never come") {
    run(one().use { f => import f.*
      val gate = new Gate
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- (1 to 3).toList.traverse_(n => post(store, alice, s"message $n"))
        before <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen")).tupled
        earlier <- store.pull(asked(bob, after = 1, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), heldAt(gate)).attempt.start
        _ <- awaited(gate.opened)
        // No other pull of the case has its cursor, 3, or its activity: what it wrote would show.
        waiting <- started(pull(store, bob, after = 3, at = Start.plusSeconds(20), activity = Some(Activity.Idle)))
        _ <- hasRead(storage, waiting)
        canceller <- waiting.fiber.cancel.start
        _ <- eventually("whoever cancelled the waiting pull has returned")(ended(canceller))
        left <- (waiting.fiber.join.map(_.isCanceled), storage.pullsLined, recorded(store, bob.id)).tupled
        third <- started(pull(store, bob, after = 2, at = Start.plusSeconds(10)))
        _ <- hasRead(storage, third)
        held <- (third.ended, storage.pullsLined, steps.waiting, steps.steps).tupled
        _ = assertEquals((left, held), ((true, (1, 0), before._1), (false, (1, 1), 0, before._2)))
        _ <- IO(gate.go.countDown())
        answers <- List(earlier, third.fiber).traverse(outcome)
        after <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen"), storage.pullsLined).tupled
        _ = assertEquals(answers.map(_.map(_.map(_.messages.map(_.seq)))), List(Right(Some(Vector(2, 3))), Right(Some(Vector(3)))))
        // The sequence is the third pull's and the activity the earlier one's, which the third, giving none, left:
        // one version of the acknowledged state in one block, by one step of two pulls.
        _ = assertEquals(after, ((2, Some(Start.plusSeconds(10)), Activity.Busy, true), before._2 :+ 2, (before._3._1 + 1, before._3._2 + 1), (0, 0)))
      } yield ()
    })
  }

  test("the order is each participant's own: while a pull's read is open, a pull of another session of the same account in the room and a pull of another account's session are each read, written by a step and answered, and their reports are read at once; nothing of the pull that reads still is written meanwhile, and it is answered when its read ends") {
    run(one().use { f => import f.*
      val gate = new Gate
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        second <- agent(store, "bob", "pi:b2", "second")
        carol <- agent(store, "carol", "pi:c1", "worker")
        _ <- post(store, alice, "one")
        before <- (recorded(store, bob.id), steps.steps).tupled
        open <- store.pull(asked(bob, after = 1, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), heldAt(gate)).attempt.start
        _ <- awaited(gate.opened)
        // One after the other, so that each has a step of its own.
        others <- List(second, carol).traverse { of => for {
          made <- started(pull(store, of, after = 1, at = later, activity = Some(Activity.Idle)))
          _ <- eventually(s"the pull of ${of.handle.text} has read its answer")((made.ended, storage.pullsLined).mapN((ended, lined) => ended || lined._2 > 0))
          now <- (made.ended, storage.pullsLined).tupled
          _ = assertEquals(now, (true, (1, 0)), s"the pull of ${of.handle.text} is answered while the read of bob/reviewer's pull is open")
          answer <- outcome(made.fiber)
          seen <- recorded(store, of.id)
        } yield (answer.map(_.map(_.head)), seen) }
        held <- (recorded(store, bob.id), steps.steps).tupled
        _ = assertEquals((others, held), (List.fill(2)((Right(Some(1)), (1, Some(later), Activity.Idle, true))), (before._1, before._2 ++ Vector(1, 1))))
        _ <- IO(gate.go.countDown())
        answer <- outcome(open)
        after <- (recorded(store, bob.id), steps.steps, storage.pullsLined).tupled
        _ = assertEquals((answer.map(_.map(_.head)), after), (Right(Some(1)), ((1, Some(Start.plusSeconds(30)), Activity.Busy, true), before._2 ++ Vector(1, 1, 1), (0, 0))))
      } yield ()
    })
  }

  test("three pulls of one participant that overlap, each admitted while the one before it reads, their reads ending in the reverse of that order: the third and then the second wait in the line with their answers, and nothing of them is written or answered; when the first read ends, one step writes the three in the order in which they reached the storage: the largest sequence, the activity of the second, which the third, giving none, left, and the sight of the third") {
    run(one().use { f => import f.*
      val gates = Vector.fill(3)(new Gate)
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        _ <- (1 to 3).toList.traverse_(n => post(store, alice, s"message $n"))
        before <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen")).tupled
        // Each is made when the one before it is in its read, where its caller is judged, and stays there.
        first <- store.pull(asked(bob, after = 1, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), heldAt(gates(0))).attempt.start <* awaited(gates(0).opened)
        second <- started(store.pull(asked(bob, after = 3, at = Start.plusSeconds(20), activity = Some(Activity.Idle)), heldAt(gates(1)))) <* awaited(gates(1).opened)
        third <- started(store.pull(asked(bob, after = 2, at = Start.plusSeconds(10)), heldAt(gates(2)))) <* awaited(gates(2).opened)
        _ <- IO(gates(2).go.countDown()) *> eventually("the third pull has read its answer")((storage.pullsLined, third.ended).mapN((lined, ended) => lined == (2, 1) || ended))
        _ <- IO(gates(1).go.countDown()) *> eventually("the second pull has read its answer")((storage.pullsLined, second.ended).mapN((lined, ended) => lined == (1, 2) || ended))
        held <- (List(second, third).traverse(_.ended), storage.pullsLined, steps.waiting, steps.steps, recorded(store, bob.id)).tupled
        _ = assertEquals(held, (List(false, false), (1, 2), 0, before._2, before._1))
        _ <- IO(gates(0).go.countDown())
        answers <- List(first, second.fiber, third.fiber).traverse(outcome)
        after <- (recorded(store, bob.id), steps.steps, written(database, "blabber.seen"), storage.pullsLined).tupled
        _ = assertEquals(answers.map(_.map(_.map(_.messages.map(_.seq)))), List(Right(Some(Vector(2, 3))), Right(Some(Vector.empty)), Right(Some(Vector(3)))))
        // Of the six orders in which a step could write the three, this is the one that leaves these two values.
        _ = assertEquals(after, ((3, Some(Start.plusSeconds(10)), Activity.Idle, true), before._2 :+ 3, (before._3._1 + 1, before._3._2 + 1), (0, 0)))
      } yield ()
    })
  }

  test("what a pull holds while it waits in its line: its place among the pulls the storage holds, and no place of the engine: with two pulls held at once and two places for units that only read, while the earlier pull reads and the later one waits behind it a pull of another participant fails admission-full before it reads, its caller not judged, and a unit that only reads has the second reader's place at once; when the two are answered a pull is admitted again") {
    run(one(admissions = ClickHouseAdapter.Admissions.copy(pulls = 2), engine = config => config.copy(readers = AdmissionConfig(2, 64, 30.seconds))).use { f => import f.*
      val (gate, judged) = (new Gate, new AtomicInteger(0))
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        carol <- agent(store, "carol", "pi:c1", "worker")
        _ <- post(store, alice, "one")
        before <- (recorded(store, bob.id), recorded(store, carol.id)).tupled
        earlier <- store.pull(asked(bob, after = 1, at = Start.plusSeconds(30), activity = Some(Activity.Busy)), heldAt(gate)).attempt.start
        _ <- awaited(gate.opened)
        waiting <- started(pull(store, bob, after = 1, at = Start.plusSeconds(10)))
        _ <- hasRead(storage, waiting)
        beyond <- store.pull(asked(carol, after = 1, at = later, activity = Some(Activity.Busy)), _ => { judged.incrementAndGet(); () }).attempt
        // The earlier pull's unit has one of the two readers' places; this unit has the other.
        read <- (recorded(store, bob.id), recorded(store, carol.id)).tupled
        held <- (waiting.ended, storage.pullsLined, steps.waiting).tupled
        _ = assertEquals((beyond.left.toOption, judged.get, read, held), (Option[Throwable](RuntimeFailure("admission-full")), 0, before, (false, (1, 1), 0)))
        _ <- IO(gate.go.countDown())
        answers <- List(earlier, waiting.fiber).traverse(outcome)
        made <- pull(store, carol, after = 1, at = later)
        _ = assertEquals((answers.map(_.map(_.map(_.head))), made.map(_.head)), (List(Right(Some(1)), Right(Some(1))), Some(1)))
      } yield ()
    })
  }
}
