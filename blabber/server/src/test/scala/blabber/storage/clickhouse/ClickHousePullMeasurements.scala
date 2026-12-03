package blabber.storage.clickhouse

import blabber.domain.*
import blabber.http.Routes
import blabber.retrieval.{MessageIndexer, PartBounds}
import blabber.storage.{ChatStore, ChatTransaction, NewParticipant}
import blabber.support.{ClickHouseAdapter, ClickHouseHeld, Fixtures, HeldSteps, NoAccounts, ScriptedEmbedding, SearchSetup, World}
import blabber.support.Fixtures.{Alice, AlicePerson, MainRoom, Projection, RetentionDays, Start, agentOf}
import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.util.concurrent.atomic.AtomicLong
import org.http4s.Method
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, RecordingWire, TestDatabase}
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import scala.concurrent.duration.*

/** The figures of `blabber/README.md` for the pull in two parts on Blabber's storage on ClickHouse and for the
  * storage's admissions (the design's 3.3, 4.2, 4.3, 13.4, 13.5 and 15): how many units that only read the server
  * answers at once; what a step costs as a function of what it takes; what a post costs beside a room of waiting
  * sessions, and how many pulls a second such a room is answered; a burst of attaches against the queue of units
  * that may write; the standings that a step reads for pulls it decides again; the embedding worker's look and
  * claim beside posts. Not a suite: it asserts nothing and is run by hand, on an owned server, with production's
  * shape of the store, production's bounds of the engine and a serving process's admissions for a listener of 1 000
  * connections, each part by its name:
  *
  *   nix develop .#backend --command python3 nix/tests/with-owned-clickhouse.py \
  *     bash scripts/backend-sbt.sh 'blabberServer/Test/runMain blabber.storage.clickhouse.ClickHousePullMeasurements readers step pulls burst standings worker'
  *
  * Each line of its output names the host's 1-minute load when the figure was taken. */
object ClickHousePullMeasurements {
  private val Shape = StoreShape.production(EngineConfig.ProductionAnswerBytes, Fixtures.limits.bodyBytes)
  private val Admissions = StoreAdmissions.production(1000)
  private val Limits = Fixtures.limits.copy(participantsPerRoom = 1024, postsPerMinute = 1000000)
  private def load: Double = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head.toDouble)
  /** The host is shared: a figure is taken once the 1-minute load is below 64, and names the load it was taken at. */
  private def quiet: IO[Unit] = IO.blocking { while (load >= 64) Thread.sleep(5000) }
  private def say(line: String): IO[Unit] = IO(println(line))
  private def ms(nanos: Long): String = f"${nanos / 1e6}%.0f"
  private def spread(samples: Vector[Long]): String = if (samples.isEmpty) "none" else {
    val sorted = samples.sorted
    s"median ${ms(sorted(sorted.size / 2))} ms, least ${ms(sorted.head)}, 9 in 10 within ${ms(sorted(((sorted.size * 9) / 10 - 1).max(0)))} (n=${sorted.size})"
  }
  private def timed[A](operation: IO[A]): IO[(A, Long)] = IO.monotonic.flatMap(start => operation.flatMap(answer => IO.monotonic.map(end => (answer, (end - start).toNanos))))
  private def caller(id: String): Caller = Caller(id, AccountType.Agent, id, CredentialKind.Bearer, "t1", accountAdministrator = false, CallerCheck.Admitted)
  private def named(statements: List[String]): String =
    statements.map(name => if (name.startsWith("account: ")) "account" else name).groupBy(identity).view.mapValues(_.size).toVector.sortBy(_._1).map((name, count) => s"$count $name").mkString(", ") +
      s" (${statements.size})"

  /** A storage over an engine of its own, its steps counted (and held where a part holds them). `recorded`: the
    * engine's statements are recorded, and its two admissions are production's of an engine (8 units that only read
    * at once, 64 waiting, 64 units that may write waiting), which the parts that count statements stay within; the
    * others have a serving process's ([[Admissions]], or what the part gives). */
  private final class Served(val database: TestDatabase, val engine: ClickHouseEngine, wire: Option[RecordingWire], val storage: ClickHouseBlabberStorage, val steps: HeldSteps) {
    val store: ChatStore = storage.chat
    private def requests: List[String] = wire.fold(List.empty[String])(_.requests.map(ClickHouseStorageSuite.named))
    def sent[A](operation: IO[A]): IO[(A, List[String])] = IO(requests.size).flatMap(before => operation.map(_ -> requests.drop(before)))
  }
  private def served(recorded: Boolean, admissions: StoreAdmissions = Admissions, embedded: Boolean = false, indexing: IndexingPolicy = IndexingPolicy.defaults): Resource[IO, Served] = for {
    database <- ClickHouseAdapter.database
    engine <- if (recorded) ClickHouseAdapter.recorded(database).map((engine, wire) => (engine, Option(wire)))
      else ClickHouseEngine.resource(admissions.over(Engines.config(database, Engines.Units))).map(_ -> Option.empty[RecordingWire])
    steps = new HeldSteps
    storage = new ClickHouseBlabberStorage(engine._1, ClickHouseBlabberStorage.index(Projection, Option.when(embedded)(ScriptedEmbedding.space), indexing), NoAccounts, java.time.Clock.systemUTC(),
      Shape, admissions, steps)
    _ <- Resource.eval(IO(steps.of(storage)) *> storage.migrate)
  } yield new Served(database, engine._1, engine._2, storage, steps)
  /** Waits for a state the system reaches by itself. */
  private def until(reached: IO[Boolean]): IO[Unit] = reached.flatMap(done => if (done) IO.unit else IO.sleep(2.millis) *> until(reached))

  /** `count` sessions of the room, each of an account of its own (`owner<n>`, `pi:s<n>`), in units of a hundred. */
  private def sessions(store: ChatStore, room: String, from: Int, count: Int): IO[Vector[Participant]] = (from until from + count).grouped(100).toVector.flatTraverse { group =>
    store.transaction { unit =>
      val found = unit.lockOrCreateRoom(room, RetentionDays, "owner1", Start)
      group.toVector.map(n => unit.insertParticipant(NewParticipant(found.id, s"owner$n", s"nick$n", ParticipantKind.Agent, "", Some(agentOf(s"pi:s$n")), Some(s"pi:s$n"), "", Accept.Room,
        found.lastSeq, Some(Start), Start)))
    }
  }

  /** How many units that only read the server answers at once: the read of a pull whose cursor is the head (the
    * opening read, and the participant's two rows with its room's two in one statement), by 1, 8, 16 and 32 at once. */
  private def readers: IO[Unit] = Vector(1, 8, 16, 32, 64).traverse_ { atOnce =>
    served(recorded = false, Admissions.copy(readers = AdmissionConfig(atOnce, 1000, 30.seconds), background = Admissions.background.copy(maxActive = Admissions.background.maxActive.min(atOnce)))).use { s =>
      val each = 150
      for {
        made <- sessions(s.store, MainRoom, 1, 64)
        read = (n: Int) => { val of = made(n % made.size); timed(s.store.read(_.participantBySession(MainRoom, of.owner, of.sessionKey.get))).map(_._2) }
        _ <- (0 until 20).toVector.traverse(read)
        _ <- quiet
        before <- IO(load)
        all <- timed((0 until atOnce).toVector.parTraverse(fiber => (0 until each).toVector.traverse(n => read(fiber * each + n))))
        samples = all._1.flatten
        _ <- say(f"readers: $atOnce%2d at once: ${samples.size * 1e9 / all._2}%.0f units that only read a second; one: ${spread(samples)} (load $before before, $load after)")
      } yield ()
    }
  }

  /** What a step costs as a function of what it takes: the pulls of `n` sessions of one room whose cursors are the
    * head, held until all wait and then taken by as many steps as their rows need; and, through the engine alone,
    * a unit shaped as a step of 256 pulls would be whose rows are read in three calls. */
  private def step: IO[Unit] = served(recorded = true).use { s =>
    val later = Start.plusSeconds(60)
    def pulls(of: Vector[Participant], at: java.time.Instant) = of.traverse(p => s.store.pull(blabber.storage.SessionPull(p.room, p.owner, p.sessionKey.get, 0, 50, at, None), _ => ()).start)
    def round(of: Vector[Participant], run: Int): IO[(Long, Vector[Int], List[String])] = for {
      before <- s.steps.steps
      _ <- s.steps.hold
      // A few at a time: the recorded engine admits 8 units that only read at once and 64 waiting.
      started <- of.grouped(48).toVector.foldLeftM(Vector.empty[cats.effect.FiberIO[Option[blabber.storage.Pending]]]) { (all, group) =>
        pulls(group, later.plusSeconds(run.toLong)).map(all ++ _).flatTap(now => until(s.steps.waiting.map(_ == now.size)))
      }
      measured <- s.sent(timed(s.steps.release *> started.traverse_(_.joinWithNever)))
      after <- s.steps.steps
    } yield (measured._1._2, after.drop(before.size), measured._2)
    for {
      made <- sessions(s.store, MainRoom, 1, 256)
      _ <- round(made.take(8), 0)
      _ <- Vector(1, 8, 32, 64, 127, 256).traverse_ { n =>
        quiet *> IO(load).flatMap { before =>
          (1 to 12).toVector.traverse(run => round(made.take(n), run)).flatMap { rounds =>
            say(s"step: the pulls of $n sessions of one room: ${spread(rounds.map(_._1))} from the first step's beginning to the last answer; steps of ${rounds.head._2.mkString(" and ")}; statements: ${named(rounds.head._3)}; " +
              f"${n * 1e9 / rounds.map(_._1).sorted.apply(rounds.size / 2)}%.0f acknowledgements a second (load $before before, $load after)")
          }
        }
      }
      // A step of 256 pulls, as the design first had it: its 514 rows in three calls, 256 rows put. Through the engine.
      keys = made.flatMap { p => val key = Keys.participant(p.room, p.owner, p.sessionKey); Vector(BlabberKinds.Participant -> key, BlabberKinds.Seen -> key) } ++ Vector(BlabberKinds.Room -> MainRoom, BlabberKinds.Head -> MainRoom)
      shaped = (rows: Int) => timed(s.engine.write { view =>
        keys.take(2 * rows + 2).grouped(256).foreach(call => view.getAll(call, Nil))
        made.take(rows).foreach(p => view.put(BlabberRows.seen(p.copy(lastSeenAt = Some(later)))))
      }).map(_._2)
      _ <- quiet
      before <- IO(load)
      one <- (1 to 12).toVector.traverse(_ => shaped(127))
      three <- (1 to 12).toVector.traverse(_ => shaped(256))
      _ <- say(s"step, through the engine: a unit that reads the rows of 127 sessions of one room in one call and puts 127: ${spread(one)}; one that reads those of 256 in three calls and puts 256: ${spread(three)} (load $before before, $load after)")
    } yield ()
  }

  /** A room of `waiting` sessions that wait, each in a long poll that a commit wakes, beside posts made one after
    * another and, where `reports`, a person's report every 100 ms: what a post costs, how many pulls a second are
    * answered, and what the steps took. */
  private def room(waiting: Int, reports: Boolean): IO[Unit] = served(recorded = false).use { s =>
    val posts = 20
    val (answered, delivered) = (new AtomicLong(0), new AtomicLong(0))
    for {
      world <- World.create(s.store, Limits)
      _ <- world.attach(Alice, "pi:a1", "api") *> world.join(AlicePerson)
      made <- sessions(s.store, MainRoom, 2, waiting)
      poll = (of: Participant) => {
        def from(cursor: Int): IO[Unit] = world.pull(caller(of.owner), of.sessionKey.get, after = cursor, waitMs = 20000).flatMap { pulled =>
          IO { answered.incrementAndGet(); delivered.addAndGet(pulled.messages.size.toLong) } *> from(pulled.next)
        }
        from(0)
      }
      polling <- made.grouped(64).toVector.flatTraverse(_.traverse(of => poll(of).start) <* IO.sleep(200.millis))
      // Every session has read once, found nothing and waits for a commit: its first acknowledgement is written.
      _ <- until(s.steps.steps.map(_.sum >= waiting)) *> until(s.steps.waiting.map(_ == 0))
      reporting <- (if (reports) (world.service.shows(AlicePerson, MainRoom).attempt *> IO.sleep(100.millis)).foreverM else IO.never[Unit]).start
      _ <- quiet
      before <- (IO(load), s.steps.steps).tupled
      run <- timed((1 to posts).toVector.traverse(n => timed(world.post(Alice, "pi:a1", s"message $n of the measurement")).map(_._2)))
      all <- timed(until(IO(delivered.get >= waiting.toLong * posts)) *> until(s.steps.waiting.map(_ == 0)))
      after <- s.steps.steps
      _ <- reporting.cancel *> polling.traverse_(_.cancel)
      taken = after.drop(before._2.size)
      elapsed = run._2 + all._2
      _ <- say(s"room of $waiting waiting sessions${if (reports) ", a person's report every 100 ms" else ""}: a post ${spread(run._1)}; $posts posts in ${ms(run._2)} ms, " +
        f"${posts * 1e9 / run._2}%.1f a second; every session has every message ${ms(all._2)} ms after the last post; ${taken.sum} pulls recorded in ${taken.size} steps " +
        f"(${if (taken.isEmpty) 0 else taken.sum / taken.size} a step, the largest ${taken.maxOption.getOrElse(0)}), ${taken.sum * 1e9 / elapsed}%.0f a second (load ${before._1} before, $load after)")
    } yield ()
  }
  private def pulls: IO[Unit] = Vector((0, false), (1, false), (64, false), (256, false), (1, true), (64, true), (256, true)).traverse_(room)

  /** The sessions of an installation attach again at once, as after a restart: `count` sessions in rooms of fifty,
    * each attach a unit in the queue of units that may write, which holds 1 016 waiting and each for 30 s. */
  private def burst: IO[Unit] = Vector(256, 1000).traverse_ { count =>
    served(recorded = false).use { s =>
      for {
        world <- World.create(s.store, Limits)
        made <- (0 until count by 50).toVector.flatTraverse(first => sessions(s.store, s"room-${first / 50}", first + 1, 50.min(count - first)))
        _ <- quiet
        before <- IO(load)
        run <- timed(made.parTraverse(of => timed(world.attach(caller(of.owner), of.sessionKey.get, of.nick, room = of.room)).attempt))
        (done, failed) = (run._1.collect { case Right((_, nanos)) => nanos }, run._1.collect { case Left(error) => error match { case failure: RuntimeFailure => failure.code; case other => other.getClass.getSimpleName } })
        _ <- say(s"burst of $count attaches at once: ${done.size} attached, the last after ${done.maxOption.fold("-")(ms)} ms; refused: ${if (failed.isEmpty) "none" else failed.groupBy(identity).view.mapValues(_.size).toVector.mkString(", ")}; " +
          s"all answered after ${ms(run._2)} ms (load $before before, $load after)")
      } yield ()
    }
  }

  /** The standings that a step reads: `count` pulls of sessions of one issued token wait, a unit ends their
    * participants, and the step decides each again, its caller judged again from the account rows. */
  private def standings: IO[Unit] = Vector(16, 64, 127).traverse_ { count =>
    (for {
      database <- ClickHouseAdapter.database
      recorded <- ClickHouseAdapter.recorded(database)
      (engine, wire) = recorded
      steps = new HeldSteps
      backend = ((clock, standing) => Resource.eval {
        val built = new ClickHouseBlabberStorage(engine, ClickHouseAdapter.index(IndexingPolicy.defaults), standing, clock, Shape, Admissions, steps)
        steps.of(built)
        built.migrate.as(built)
      }): blabber.http.Backend
      routes <- Routes.over(Limits, chat => steps.held(chat), Fixtures.live, backend, told = true, SearchSetup.lexical, None)
    } yield (wire, routes._1, routes._2)).use { (wire, routes, held) =>
      def ok(what: String)(reply: blabber.http.Reply): blabber.http.Reply = { if (reply.status != 200) throw new IllegalStateException(s"$what: ${reply.status}"); reply }
      for {
        session <- routes.session("alice")
        issued <- routes.account(Method.POST, "/tokens", Some(session.cookie), Some(Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api")))),
          Routes.ActorHeader -> session.actor).map(ok("token issue"))
        secret = issued.json.hcursor.get[String]("secret").fold(error => throw error, identity)
        _ <- (1 to count).toVector.traverse_(n => routes.attach(secret, s"pi:s$n", s"nick$n").map(ok("attach")))
        _ <- held.hold
        pulling <- (1 to count).toVector.grouped(32).toVector.flatTraverse(_.traverse(n => routes.pull(secret, s"pi:s$n", after = 0).start) <* IO.sleep(300.millis))
        _ <- until(held.waiting.map(_ == count))
        _ <- held.transaction { unit => unit.lockRoom(MainRoom); unit.participants(MainRoom).filter(_.active).foreach(of => unit.leave(of.id, Start.plusSeconds(5))) }
        _ <- quiet
        before <- (IO(load), IO(wire.requests.size), held.steps).tupled
        run <- timed(held.release *> until(held.steps.map(_.size > before._3.size)))
        statements = wire.requests.drop(before._2).map(ClickHouseStorageSuite.named)
        replies <- pulling.traverse(_.joinWithNever)
        // The step's unit: from its opening read to the next unit's.
        stepped = "opening read" :: statements.drop(statements.indexOf("opening read") + 1).takeWhile(_ != "opening read")
        _ <- say(s"standings: a step that decides $count pulls of an issued token again after their participants were ended: ${ms(run._2)} ms; its statements: ${named(stepped)}; the pulls answered ${replies.map(_.status).distinct.mkString(", ")} (load ${before._1} before, $load after)")
      } yield ()
    }
  }

  /** The worst step: as many pulls as a step takes ([[PullSteps.StepPulls]]) of one session of an issued token, 200
    * messages above their cursor, and an attach of the session as it is before the steps go on, so that the step
    * decides every pull again: its caller's standing from the account rows and a range of the 200 messages, each by
    * itself. And what a post that arrives when that step begins waits. */
  private def worst: IO[Unit] = (for {
    database <- ClickHouseAdapter.database
    recorded <- ClickHouseAdapter.recorded(database)
    (engine, wire) = recorded
    steps = new HeldSteps
    backend = ((clock, standing) => Resource.eval {
      val built = new ClickHouseBlabberStorage(engine, ClickHouseAdapter.index(IndexingPolicy.defaults), standing, clock, Shape, Admissions, steps)
      steps.of(built)
      built.migrate.as(built)
    }): blabber.http.Backend
    routes <- Routes.over(Limits, chat => steps.held(chat), Fixtures.live, backend, told = true, SearchSetup.lexical, None)
  } yield (wire, routes._1, routes._2)).use { (wire, routes, held) =>
    def ok(what: String)(reply: blabber.http.Reply): blabber.http.Reply = { if (reply.status != 200) throw new IllegalStateException(s"$what: ${reply.status}"); reply }
    val count = PullSteps.StepPulls
    for {
      session <- routes.session("alice")
      issued <- routes.account(Method.POST, "/tokens", Some(session.cookie), Some(Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api")))),
        Routes.ActorHeader -> session.actor).map(ok("token issue"))
      secret = issued.json.hcursor.get[String]("secret").fold(error => throw error, identity)
      _ <- routes.attach(secret, "pi:s1", "nick1").map(ok("attach"))
      sender <- sessions(held, MainRoom, 2, 1).map(_.head)
      _ <- (1 to 200).toVector.grouped(100).toVector.traverse_ { group =>
        held.transaction { unit =>
          group.foreach(seq => unit.appendMessage(Message(MainRoom, seq, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None, Vector.empty,
            s"message $seq of the measurement", None, Start), None, Vector.empty))
        }
      }
      _ <- held.hold
      // A few at a time, each group waiting before the next begins: the recorded engine admits 8 units that only
      // read at once and 64 waiting, and a request is several.
      pulling <- (1 to count).toVector.grouped(8).toVector.foldLeftM(Vector.empty[cats.effect.FiberIO[blabber.http.Reply]]) { (started, group) =>
        group.traverse(_ => routes.pull(secret, "pi:s1", after = 0).start).map(started ++ _).flatTap(all =>
          until(held.waiting.map(_ == all.size)).timeoutTo(60.seconds, IO.raiseError(new IllegalStateException("a pull did not come to wait"))))
      }
      _ <- routes.attach(secret, "pi:s1", "nick1").map(ok("attach again"))
      _ <- quiet
      before <- (IO(load), IO(wire.requests.size), held.steps).tupled
      // A post that arrives as the step begins: it waits for that one step.
      run <- timed(held.release *> (IO.sleep(50.millis) *> timed(routes.post(secret, "pi:s1", "a post behind the worst step"))).flatMap(posted => until(held.steps.map(_.size > before._3.size)).as(posted)))
      statements = wire.requests.drop(before._2).map(ClickHouseStorageSuite.named)
      replies <- pulling.traverse(_.joinWithNever)
      after <- held.steps
      _ <- say(s"worst step: $count pulls of one session of an issued token, 200 messages above their cursor, decided again after an attach of the session: steps of ${after.drop(before._3.size).mkString(" and ")}; " +
        s"a post that arrived 50 ms after the step began was answered ${run._1._1.status} after ${ms(run._1._2)} ms; statements from the release to the post's answer: ${named(statements)}; the pulls answered ${replies.map(_.status).distinct.mkString(", ")} (load ${before._1} before, $load after)")
    } yield ()
  }

  /** The embedding worker's poll beside posts, with Blabber's shape of index (account-controlled, the senders as
    * owners, messages that expire): the look of a poll that finds nothing to claim, where every queued job is parked
    * (its owner's indexing is off) or expired (its message's retention has passed and no sweep has deleted it), and
    * the claim of a job that is due, a unit in the queue of units that may write. */
  private def worker: IO[Unit] = Vector(("parked", IndexingPolicy.defaults.copy(defaultEnabled = false), false), ("expired", IndexingPolicy.defaults, true), ("due", IndexingPolicy.defaults, false)).traverse_ { (kind, indexing, beyond) =>
    served(recorded = true, embedded = true, indexing = indexing).use { s =>
      val messages = 3000
      val indexer = new MessageIndexer(Projection, PartBounds.Production)
      val now = if (beyond) Start.plus(java.time.Duration.ofDays(RetentionDays.toLong + 1)) else Start.plusSeconds(60)
      val index = s.storage.index.getOrElse(throw new IllegalStateException("an index without a profile"))
      def filled(unit: ChatTransaction, sender: Participant, group: Vector[Int]): Unit = {
        val found = unit.lockRoom(MainRoom).get
        group.foreach { seq =>
          val message = Message(MainRoom, seq, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None, Vector.empty, s"message $seq of the measurement", None, Start)
          unit.appendMessage(message, None, Vector.empty)
          indexer.stored(unit, found, message)
        }
      }
      for {
        world <- World.create(s.store, Limits)
        _ <- world.attach(Alice, "pi:a1", "api", room = "posts")
        sender <- sessions(s.store, MainRoom, 1, 1).map(_.head)
        _ <- (1 to messages).toVector.grouped(100).toVector.traverse_(group => s.store.transaction(filled(_, sender, group)))
        look = timed(index.claim(120, now))
        posting = (n: Int) => world.post(Alice, "pi:a1", s"post $n beside the worker", room = "posts")
        _ <- quiet
        before <- IO(load)
        first <- s.sent(look)
        alone <- (1 to 20).toVector.traverse(_ => look)
        poster <- (1 to 100000).toVector.traverse_(posting).start
        beside <- (1 to 20).toVector.traverse(_ => look <* IO.sleep(50.millis))
        _ <- poster.cancel
        _ <- say(s"worker, $messages queued jobs, each $kind: a poll ${if (alone.forall(_._1.isEmpty)) "finds nothing to claim (the look)" else s"claims a job (${alone.count(_._1.nonEmpty)} of ${alone.size})"}: alone ${spread(alone.map(_._2))}; " +
          s"beside posts made one after another ${spread(beside.map(_._2))}; statements of one: ${named(first._2)} (load $before before, $load after)")
      } yield ()
    }
  }

  def main(arguments: Array[String]): Unit = {
    println(s"pull measurements: shape $Shape, admissions $Admissions, load $load")
    val parts = Map[String, IO[Unit]]("readers" -> readers, "step" -> step, "pulls" -> pulls, "burst" -> burst, "standings" -> standings, "worst" -> worst, "worker" -> worker)
    arguments.toVector.foreach(name => parts.getOrElse(name, throw new IllegalArgumentException(s"no such part: $name")).unsafeRunSync())
    println(s"pull measurements: done, load $load")
  }
}
