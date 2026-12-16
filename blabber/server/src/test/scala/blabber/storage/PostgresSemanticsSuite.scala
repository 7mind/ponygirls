package blabber.storage

import blabber.application.{MarkRead, Posted}
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import cats.effect.unsafe.implicits.global
import java.lang.reflect.{InvocationHandler, InvocationTargetException, Proxy}
import java.sql.{Connection, DriverManager, PreparedStatement, SQLException}
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.runtime.{CredentialFile, JdbcConfig, JdbcDatabase, JdbcPoolSizing, RuntimeFailure}
import scala.concurrent.duration.*
import scala.util.Using

/** What only the production store can show: row locks, commit order, races and the schema's own refusals. */
final class PostgresSemanticsSuite extends ChatSuite {
  private val roomy = limits.copy(postsPerMinute = 6000, pullMaxLimit = 1000, historyMaxLimit = 1000)

  private def check(name: String, config: JdbcConfig = PostgresAdapter.config, limits: Limits = roomy)(body: (World, JdbcDatabase) => IO[Unit]): Unit =
    test(name) { run(PostgresAdapter.database(config).use(database => World.create(PostgresAdapter.chatStore(database), limits).flatMap(body(_, database)))) }

  /** A session of its own beside the service's pool, as another process would hold. Autocommit unless a test turns it off. */
  private val session: Resource[IO, Connection] = Resource.make(IO.blocking {
    val config = PostgresAdapter.config
    val properties = new Properties
    properties.setProperty("user", config.user)
    properties.setProperty("password", CredentialFile.read(config.passwordFile))
    properties.setProperty("connectTimeout", "5")
    properties.setProperty("socketTimeout", "15")
    DriverManager.getConnection(config.jdbcUrl, properties)
  })(connection => IO.blocking(connection.close()))
  private def execute(connection: Connection, sql: String): IO[Int] = IO.blocking(Using.resource(connection.createStatement())(_.executeUpdate(sql)))
  private def number(connection: Connection, sql: String): IO[Long] =
    IO.blocking(Using.resource(connection.createStatement())(statement => Using.resource(statement.executeQuery(sql)) { rows => rows.next(); rows.getLong(1) }))
  private def sqlState(work: IO[Int]): IO[Option[String]] = work.attempt.map(_.left.toOption.collect { case error: SQLException => error.getSQLState })
  /** Backends of this database that wait for a lock. */
  private def blocked(observer: Connection): IO[Long] =
    number(observer, "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")

  check("concurrent posts to one room get gapless, strictly increasing sequences, and no concurrent reader sees a sequence without its predecessors") { (world, _) =>
    val senders = (1 to 4).toList.flatMap(n => List(Alice -> s"pi:a$n", Bob -> s"pi:b$n"))
    val each = 25
    val total = senders.size * each
    /** Reads the whole room as the administrator: what it sees must be 1..k. */
    def snapshots(done: Ref[IO, Boolean], count: Int): IO[Int] = world.history(Root, limit = 1000).flatMap { messages =>
      assertEquals(seqs(messages), (1 to messages.size).toVector)
      done.get.flatMap(finished => if (finished && messages.size == total) IO.pure(count + 1) else snapshots(done, count + 1))
    }
    /** Follows the room by cursor as a participant: nothing below `next` may appear later. */
    def follow(done: Ref[IO, Boolean], cursor: Int, seen: Vector[Int]): IO[Vector[Int]] = world.pull(Carol, "pi:c1", after = cursor, limit = 1000).flatMap { pulled =>
      val got = seqs(pulled.messages)
      assertEquals(pulled.omitted, 0)
      assert(got.forall(seq => seq > cursor && seq <= pulled.next), s"after $cursor next ${pulled.next}: $got")
      done.get.flatMap(finished => if (finished && pulled.next == total) IO.pure(seen ++ got) else follow(done, pulled.next, seen ++ got))
    }
    for {
      _ <- senders.traverse_ { case (owner, key) => world.attach(owner, key, key.drop(3)) }
      _ <- world.attach(Carol, "pi:c1", "reader")
      done <- Ref.of[IO, Boolean](false)
      readers <- (snapshots(done, 0), follow(done, 0, Vector.empty)).parTupled.start
      posted <- senders.parTraverse { case (owner, key) => (1 to each).toList.traverse(n => world.post(owner, key, s"$key says $n")) }
      _ <- done.set(true)
      (reads, followed) <- readers.joinWithNever
      _ = posted.foreach(own => assertEquals(own.map(_.seq), own.map(_.seq).sorted.distinct))
      _ = assertEquals(posted.flatten.map(_.seq).sorted, (1 to total).toList)
      _ = assertEquals(followed, (1 to total).toVector)
      _ = assert(reads >= 1)
      roster <- world.service.roster(Root, MainRoom)
      _ = assertEquals(roster.room.lastSeq, total)
      stored <- world.history(Root, limit = 1000)
      _ = assertEquals(stored.map(m => m.seq -> m.body).sortBy(_._1), stored.map(m => m.seq -> m.body))
      _ = assertEquals(stored.map(_.body).toSet.size, total)
    } yield ()
  }

  private def seqs(messages: Vector[Message]): Vector[Int] = messages.map(_.seq)
  private val MessageColumns = "room_id,seq,kind,sender_id,sender_owner,sender_handle,sender_kind,direct,body,reply_to,request_id,created_at," +
    "agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort,outlook_handles,outlooks"

  check("a post waits for the row lock of its room and takes the head it finds after the holder committed") { (world, _) =>
    (session, session).tupled.use { (holder, observer) => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      bob <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- IO.blocking(holder.setAutoCommit(false))
      _ <- number(holder, s"SELECT last_seq FROM rooms WHERE id = '$MainRoom' FOR UPDATE")
      post <- world.post(Alice, "pi:a1", "behind the lock").start
      _ <- eventually("the post waits for the lock")(blocked(observer).map(_ == 1))
      // What another post would do under the lock: one message, the head advanced with it.
      _ <- execute(holder, s"UPDATE rooms SET last_seq = 1 WHERE id = '$MainRoom'")
      _ <- execute(holder, s"""INSERT INTO messages($MessageColumns)
        VALUES('$MainRoom',1,'chat',${bob.participant.participant.id},'bob','bob/reviewer','agent',false,'holder',NULL,'holder-1',now(),'','','pi','b1','','','{}','{}')""")
      uncommitted <- world.history(Root)
      _ = assertEquals(uncommitted, Vector.empty)
      waitingStill <- blocked(observer)
      _ = assertEquals(waitingStill, 1L)
      _ <- IO.blocking(holder.commit())
      posted <- post.joinWithNever
      _ = assertEquals(posted.seq, 2)
      stored <- world.history(Root)
      _ = assertEquals(stored.map(m => m.seq -> m.body), Vector(1 -> "holder", 2 -> "behind the lock"))
    } yield () }
  }

  check("two identical requests that wait for the same lock store one message: one is the original, the other its replay") { (world, _) =>
    (session, session).tupled.use { (holder, observer) => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- IO.blocking(holder.setAutoCommit(false))
      _ <- number(holder, s"SELECT last_seq FROM rooms WHERE id = '$MainRoom' FOR UPDATE")
      first <- world.post(Alice, "pi:a1", "once", requestId = "call-1").start
      second <- world.post(Alice, "pi:a1", "once", requestId = "call-1").start
      _ <- eventually("both posts wait for the lock")(blocked(observer).map(_ == 2))
      _ <- IO.blocking(holder.commit())
      results <- List(first, second).traverse(_.joinWithNever)
      _ = assertEquals(results.map(r => (r.seq, r.createdAt)), List.fill(2)((1, Start)))
      _ = assertEquals(results.map(_.replayed).sorted, List(false, true))
      stored <- world.history(Root)
      _ = assertEquals(stored.map(m => m.seq -> m.body), Vector(1 -> "once"))
    } yield () }
  }

  check("identical requests that race freely store one message each time") { (world, _) =>
    val rounds = 30
    val racers = 4
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      results <- (1 to rounds).toList.traverse(round => List.fill(racers)(world.post(Alice, "pi:a1", s"round $round", requestId = s"call-$round")).parSequence)
      _ = results.zipWithIndex.foreach { case (round: List[Posted], index) =>
        assertEquals(round.map(_.seq), List.fill(racers)(index + 1))
        assertEquals(round.count(!_.replayed), 1)
      }
      stored <- world.history(Root, limit = 1000)
      _ = assertEquals(stored.map(m => m.seq -> m.body), (1 to rounds).toVector.map(round => round -> s"round $round"))
    } yield ()
  }

  check("at the i32 bound the service reports a conflict and the database itself refuses a larger head") { (world, _) =>
    session.use { raw => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.post(Alice, "pi:a1", "one")
      _ <- execute(raw, s"UPDATE rooms SET last_seq = 2147483647 WHERE id = '$MainRoom'")
      _ <- expectRefusal(world.post(Alice, "pi:a1", "beyond"), FaultCode.Conflict, FaultReason.SequenceExhausted)
      _ <- expectRefusal(world.attach(Alice, "pi:a1", "api", topic = Some("beyond")), FaultCode.Conflict, FaultReason.SequenceExhausted)
      refused <- sqlState(execute(raw, s"UPDATE rooms SET last_seq = last_seq + 1 WHERE id = '$MainRoom'"))
      _ = assertEquals(refused, Some("22003"))
      head <- number(raw, s"SELECT last_seq FROM rooms WHERE id = '$MainRoom'")
      messages <- number(raw, "SELECT count(*) FROM messages")
      _ = assertEquals((head, messages), (2147483647L, 1L))
    } yield () }
  }

  check("the schema refuses a second message of one sender and request id, a second active holder of a handle, a second participant of one session and a session key that is not the agent's") { (world, _) =>
    session.use { raw => for {
      alice <- world.attach(Alice, "pi:a1", "api")
      _ <- world.post(Alice, "pi:a1", "one", requestId = "call-1")
      id = alice.participant.participant.id
      message <- sqlState(execute(raw, s"""INSERT INTO messages($MessageColumns)
        VALUES('$MainRoom',2,'chat',$id,'alice','alice/api','agent',false,'two',NULL,'call-1',now(),'','','pi','a1','','','{}','{}')"""))
      participant = (session: String, sessionId: String, nick: String) => execute(raw, s"""INSERT INTO participants(room_id,owner,nick,kind,display_name,
          agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort,session_key,about,state,accept,acked_seq,last_seen_at,active_since,activity,left_at)
        VALUES('$MainRoom','alice','$nick','agent','','','','pi','$sessionId','','','$session','','active','room',0,NULL,now(),'unknown',NULL)""")
      handle <- sqlState(participant("pi:a2", "a2", "api"))
      sessionKey <- sqlState(participant("pi:a1", "a1", "other"))
      foreignKey <- sqlState(participant("pi:a3", "a4", "third"))
      leftWithoutTime <- sqlState(execute(raw, s"UPDATE participants SET state = 'left' WHERE id = $id"))
      _ = assertEquals((message, handle, sessionKey, foreignKey, leftWithoutTime), (Some("23505"), Some("23505"), Some("23505"), Some("23514"), Some("23514")))
    } yield () }
  }

  check("a waiting pull holds neither a connection nor an admission slot: a pool of one, with no queue, serves the post that wakes it",
    config = PostgresAdapter.config.copy(limits = PostgresAdapter.config.limits.copy(maxConnections = 1, maxQueued = 0))) { (world, _) => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- eventually("the pull waits")((world.store.used, world.signals.subscribers(MainRoom)).mapN((used, subscribers) => used == StoreUse(0, before.ended + 1) && subscribers == 1))
    _ <- world.history(Root)
    posted <- world.post(Alice, "pi:a1", "through the only connection")
    result <- pull.joinWithNever
    _ = assertEquals((result.messages.map(_.body), result.next), (Vector("through the only connection"), posted.seq))
  } yield () }

  /** A store whose transactions run `step` once, right after the `nth` statement they execute: what another session
    * commits between two statements of one READ COMMITTED transaction. */
  private final class InterleavedStore(database: JdbcDatabase, nth: Int, step: () => Unit) extends ChatStore {
    val executed = new AtomicInteger(0)
    private def after(result: AnyRef): AnyRef = { if (executed.incrementAndGet() == nth) step(); result }
    private def forwarding[A <: AnyRef](kind: Class[A], target: A)(replace: PartialFunction[(String, AnyRef), AnyRef]): A = {
      val handler: InvocationHandler = (_, method, arguments) => {
        val result = try method.invoke(target, Option(arguments).getOrElse(Array.empty[AnyRef])*) catch { case failed: InvocationTargetException => throw failed.getCause }
        replace.applyOrElse((method.getName, result), _ => result)
      }
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader, Array[Class[?]](kind), handler))
    }
    def transaction[A](work: ChatTransaction => A): IO[A] = database.transaction { connection =>
      work(PostgresAdapter.on(database, forwarding(classOf[Connection], connection) {
        case ("prepareStatement", statement: PreparedStatement) => forwarding(classOf[PreparedStatement], statement) {
          case ("executeQuery" | "executeUpdate" | "execute", result) => after(result)
        }
      }, PostgresAdapter.index))
    }
    def read[A](work: ChatReads => A): IO[A] = transaction(work)
    /** As the store runs it: the rule in one transaction, here on the watched connection. */
    def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
  }

  check("a read is one state of the database: retention that commits after any one of its statements neither empties the recipients of a returned direct message nor splits the count from the messages") { (world, database) =>
    val plain = PostgresAdapter.chatStore(database)
    val whole = Vector("to the room" -> Vector.empty[String], "to bob" -> Vector("bob/reviewer"))
    /** A room with a room message and a direct message; `read` runs with all of the room's messages deleted after its `nth` statement. */
    def interleaved[A](room: String, nth: Int)(read: World => IO[A]): IO[(A, Boolean)] = for {
      _ <- world.attach(Alice, "pi:a1", "api", room = room)
      _ <- world.attach(Bob, "pi:b1", "reviewer", room = room)
      _ <- world.post(Alice, "pi:a1", "to the room", room = room)
      _ <- world.post(Alice, "pi:a1", "to bob", to = Vector("bob/reviewer"), room = room)
      store = new InterleavedStore(database, nth, () => { plain.transaction(_.expire(room, Start.plusSeconds(86400))).unsafeRunSync(); () })
      reader <- World.create(store, limits)
      result <- read(reader)
    } yield (result, store.executed.get >= nth)
    for {
      histories <- (1 to 5).toList.traverse(nth => interleaved(s"history-$nth", nth)(_.history(Bob, room = s"history-$nth")))
      pulls <- (1 to 5).toList.traverse(nth => interleaved(s"pull-$nth", nth)(_.pull(Bob, "pi:b1", after = 0, room = s"pull-$nth")))
      _ = histories.foreach { case (messages, _) => assert(Set(whole, Vector.empty).contains(messages.map(m => m.body -> m.to.map(_.handle))), messages.toString) }
      _ = pulls.foreach { case (pulled, _) =>
        assert(Set(whole, Vector.empty).contains(pulled.messages.map(m => m.body -> m.to.map(_.handle))), pulled.toString)
        assertEquals((pulled.omitted, pulled.next), (0, 2))
      }
      // Retention ran inside every statement boundary there is: a history read is two statements (the room's readability,
      // then the read, which decides membership again with what it returns), a pull four (its participant, the lock of its
      // row, the acknowledgement, the read), and each saw both outcomes.
      _ = assertEquals((histories.map(_._2), pulls.map(_._2)), (List(true, true, false, false, false), List(true, true, true, true, false)))
      // The history read after its readability statement sees the room after retention: both outcomes, each whole.
      _ = assertEquals((histories.map(_._1.size), pulls.map(_._1.messages.size)), (List(0, 2, 2, 2, 2), List(0, 0, 0, 2, 2)))
    } yield ()
  }

  check("a pull applies what its participant accepts now: an attach that restricts it and a post of another owner, both after the pull found its participant, deliver nothing") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      other <- elsewhere
      // After the pull's first statement, which finds the participant: it now accepts its own owner only, and then
      // another owner's session writes to it.
      store = new InterleavedStore(database, 1, () => {
        (other.attach(Bob, "pi:b1", "reviewer", accept = Accept.Own) *> other.post(Alice, "pi:a1", "after the restriction", to = Vector("bob/reviewer"))).unsafeRunSync(); ()
      })
      reader <- World.create(store, limits)
      pulled <- reader.pull(Bob, "pi:b1", after = 0)
      _ = assertEquals((pulled.messages, pulled.omitted, pulled.next, store.executed.get), (Vector.empty, 0, 1, 4))
      bob <- world.participant(Alice, "bob/reviewer")
      _ = assertEquals(bob.participant.accept, Accept.Own)
    } yield ()
  }

  check("a reattach keeps what a pull committed after the attach looked its participant up: the reported activity and the acknowledgement, in the row and in its result") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- (1 to 3).toList.traverse_(n => world.post(Alice, "pi:a1", s"message $n"))
      _ <- world.pull(Bob, "pi:b1", after = 1, activity = Activity.Idle)
      other <- elsewhere
      // The attach's third statement reads the room's participants. Right after it a pull of the same session
      // commits a new activity and a higher acknowledgement; then the attach updates the participant.
      store = new InterleavedStore(database, 3, () => { other.pull(Bob, "pi:b1", after = 3, activity = Activity.Busy).unsafeRunSync(); () })
      attaching <- World.create(store, limits)
      attached <- attaching.attach(Bob, "pi:b1", "renamed", about = "new words")
      _ = assert(store.executed.get >= 3)
      row <- world.participant(Alice, "bob/renamed")
      _ = assertEquals((row.participant.activity, row.participant.ackedSeq, row.participant.about), (Activity.Busy, 3, "new words"))
      _ = assertEquals((attached.participant.participant.activity, attached.participant.participant.ackedSeq, attached.cursor), (Activity.Busy, 3, 3))
      _ = assertEquals(attached.roster.find(_.participant.owner == "bob").map(v => (v.participant.activity, v.participant.ackedSeq)), Some((Activity.Busy, 3)))
    } yield ()
  }

  check("membership is read with what it protects: an account that retention removes from a room during its read sees the room as it was, or nothing, never what came after") { (world, database) =>
    val plain = PostgresAdapter.chatStore(database)
    val elsewhere = World.create(plain, limits)
    /** Bob has left `room`; `read` runs with retention removing him, a post and a join after its `nth` statement. */
    def interleaved[A](room: String, nth: Int)(read: World => IO[A]): IO[(Either[Throwable, A], Boolean)] = for {
      _ <- world.attach(Alice, "pi:a1", "api", room = room)
      _ <- world.attach(Bob, "pi:b1", "reviewer", room = room)
      _ <- world.post(Alice, "pi:a1", "while bob was a member", room = room)
      _ <- world.detachSession(Bob, "pi:b1", room = room)
      other <- elsewhere
      store = new InterleavedStore(database, nth, () => {
        (plain.transaction(_.expire(room, Start.plusSeconds(86400))) *> other.post(Alice, "pi:a1", "after bob's access ended", room = room) *>
          other.attach(Carol, "pi:c1", "late", room = room)).unsafeRunSync(); ()
      })
      reader <- World.create(store, limits)
      result <- read(reader).attempt
    } yield (result, store.executed.get >= nth)
    def notFound(result: Either[Throwable, Any]): Boolean = result.left.exists { case fault: Fault => fault.code == FaultCode.NotFound; case _ => false }
    for {
      histories <- (1 to 3).toList.traverse(nth => interleaved(s"history-$nth", nth)(_.history(Bob, room = s"history-$nth")))
      rosters <- (1 to 3).toList.traverse(nth => interleaved(s"roster-$nth", nth)(_.service.roster(Bob, s"roster-$nth")))
      _ = histories.foreach { case (result, _) => assert(notFound(result) || result.map(_.map(_.body)) == Right(Vector("while bob was a member")), result.toString) }
      _ = rosters.foreach { case (result, _) =>
        assert(notFound(result) || result.map(r => (r.room.lastSeq, r.participants.map(_.participant.handle.text))) == Right((1, Vector("alice/api", "bob/reviewer"))), result.toString)
      }
      // A history read is two statements (readability, then the read that decides membership again), a roster one.
      _ = assertEquals((histories.map(_._2), rosters.map(_._2)), (List(true, true, false), List(true, false, false)))
      // Afterwards Bob's account is no member: both reads are refused as for a room that does not exist.
      refused <- List(world.history(Bob, room = "history-1").attempt, world.service.roster(Bob, "roster-1").attempt).sequence
      _ = assert(refused.forall(notFound), refused.toString)
    } yield ()
  }

  test("retention runs through the background admission: a sweep proceeds while the request admission is full") {
    val config = PostgresAdapter.config.copy(limits = PostgresAdapter.config.limits.copy(maxConnections = 4, maxQueued = 0))
    val sizing = JdbcPoolSizing.partitioned(config.limits, Some(1), Some(1), 0).fold(message => fail(message), identity)
    run(PostgresAdapter.database(config, sizing).use { database =>
      val requests = PostgresAdapter.chatStore(database)
      World.create(requests, PostgresAdapter.chatStore(database.background), limits).flatMap { world =>
        val entered = new CountDownLatch(1)
        val release = new CountDownLatch(1)
        for {
          _ <- world.attach(Alice, "pi:a1", "api")
          _ <- world.post(Alice, "pi:a1", "old")
          _ <- world.time.advance((RetentionDays + 1).days)
          // The one request connection is taken and nothing may queue.
          holder <- requests.transaction { _ => entered.countDown(); release.await() }.start
          // Whatever happens next, the held transaction ends: a failure here must not block the database's close.
          swept <- (for {
            _ <- IO.blocking(entered.await())
            refused <- world.history(Root).attempt
            _ = assertEquals(refused.left.toOption, Some(RuntimeFailure("admission-full")))
            swept <- world.service.sweep
          } yield swept).guarantee(IO(release.countDown()) *> holder.joinWithNever)
          _ = assertEquals((swept.messages, swept.participants), (1, 0))
          kept <- world.history(Root)
          _ = assertEquals(kept, Vector.empty)
        } yield ()
      }
    })
  }

  check("posts, says and System messages share one order: concurrent writers of every kind get gapless sequences in their own order") { (world, _) =>
    val agents = (1 to 4).toList.map(n => (if (n % 2 == 0) Alice else Bob) -> s"pi:s$n")
    val people = List(AlicePerson, BobPerson)
    val each = 20
    val topics = 10
    for {
      _ <- agents.traverse_ { case (owner, key) => world.attach(owner, key, key.drop(3)) }
      _ <- people.traverse_(world.join(_))
      _ <- world.attach(Carol, "pi:t1", "topics")
      written <- (agents.parTraverse { case (owner, key) => (1 to each).toList.traverse(n => world.post(owner, key, s"$key says $n").map(_.seq)) },
        people.parTraverse(person => (1 to each).toList.traverse(n => world.say(person, s"${person.accountId} says $n").map(_.seq))),
        (1 to topics).toList.traverse(n => world.attach(Carol, "pi:t1", "topics", topic = Some(s"topic $n")).map(_.room.lastSeq))).parTupled
      (posted, said, topicHeads) = written
      total = (agents.size + people.size) * each + topics
      _ = (posted ++ said :+ topicHeads).foreach(own => assertEquals(own, own.sorted.distinct))
      stored <- world.all(limit = 1000)
      _ = assertEquals(seqs(stored), (1 to total).toVector)
      _ = assertEquals((posted.flatten ++ said.flatten ++ topicHeads).sorted, (1 to total).toList)
      _ = assertEquals(stored.count(_.kind == MessageKind.System), topics)
    } yield ()
  }

  check("two identical says that race store one message: one is the original, the others its replay") { (world, _) => for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    results <- (1 to 20).toList.traverse(round => List.fill(4)(world.say(AlicePerson, s"round $round", requestId = s"say-$round")).parSequence)
    _ = results.zipWithIndex.foreach { case (round, index) =>
      assertEquals(round.map(_.seq), List.fill(4)(index + 1))
      assertEquals(round.count(!_.replayed), 1)
    }
    stored <- world.all(limit = 1000)
    _ = assertEquals(stored.size, 20)
  } yield () }

  /** Holds the room's row lock, lets `first` and then `second` queue behind it, and releases it: they run in that order. */
  private def queued[A, B](world: World, first: IO[A], second: IO[B]): IO[(Either[Throwable, A], Either[Throwable, B])] =
    (session, session).tupled.use { (holder, observer) => for {
      _ <- IO.blocking(holder.setAutoCommit(false))
      _ <- number(holder, s"SELECT last_seq FROM rooms WHERE id = '$MainRoom' FOR UPDATE")
      one <- first.attempt.start
      _ <- eventually("the first waits for the lock")(blocked(observer).map(_ == 1))
      two <- second.attempt.start
      _ <- eventually("the second waits for the lock")(blocked(observer).map(_ == 2))
      _ <- IO.blocking(holder.commit())
      results <- (one.joinWithNever, two.joinWithNever).tupled
    } yield results }

  check("a post committed just before an archive is replayed after it; one ordered after the archive is conflict, and so is its retry") { (world, _) => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    (postFirst, archiveSecond) <- queued(world, world.post(Alice, "pi:a1", "first", requestId = "first-1"), world.archive(Root, true))
    stored = postFirst.fold(throw _, identity)
    _ = assertEquals((stored.seq, archiveSecond.map(_.lastSeq)), (1, Right(2)))
    replay <- world.post(Alice, "pi:a1", "first", requestId = "first-1")
    _ = assertEquals(replay, stored.copy(replayed = true))
    _ <- world.archive(Root, false)
    _ <- world.attach(Alice, "pi:a1", "api")
    (archiveFirst, postSecond) <- queued(world, world.archive(Root, true), world.post(Alice, "pi:a1", "second", requestId = "second-1"))
    _ = assertEquals(archiveFirst.map(_.lastSeq), Right(4))
    _ = assertEquals(postSecond.left.toOption.collect { case fault: Fault => (fault.code, fault.message, fault.reason) },
      Some((FaultCode.Conflict, "room is archived", Some(FaultReason.RoomArchived))))
    _ <- expectRefusal(world.post(Alice, "pi:a1", "second", requestId = "second-1"), FaultCode.Conflict, FaultReason.RoomArchived)
    all <- world.all()
    _ = assertEquals(all.map(m => (m.seq, m.event, m.body)), Vector((1, None, "first"), (2, Some(SystemEvent.Archived), ""), (3, Some(SystemEvent.Unarchived), ""),
      (4, Some(SystemEvent.Archived), "")))
  } yield () }

  check("posts and archives that race freely: a post is stored before the archive and replayed after it, or refused with its retry; never a message after the archive") { (world, _) =>
    val rounds = 20
    (1 to rounds).toList.traverse { round =>
      val room = s"race-$round"
      for {
        _ <- world.attach(Alice, "pi:a1", "api", room = room)
        (posted, archived) <- (world.post(Alice, "pi:a1", "racing", requestId = s"race-$round", room = room).attempt, world.archive(Root, true, room = room)).parTupled
        retry <- world.post(Alice, "pi:a1", "racing", requestId = s"race-$round", room = room).attempt
        stored <- world.all(room = room)
      } yield {
        posted match {
          case Right(original) =>
            assertEquals((original.seq, archived.lastSeq), (1, 2))
            assertEquals(retry, Right(original.copy(replayed = true)))
            assertEquals(stored.map(_.kind), Vector(MessageKind.Chat, MessageKind.System))
          case Left(fault: Fault) =>
            assertEquals((fault.code, fault.reason, archived.lastSeq), (FaultCode.Conflict, Some(FaultReason.RoomArchived), 1))
            assertEquals(retry.left.toOption.collect { case f: Fault => (f.code, f.reason) }, Some((FaultCode.Conflict, Some(FaultReason.RoomArchived))))
            assertEquals(stored.map(_.kind), Vector(MessageKind.System))
          case Left(other) => fail("unexpected failure " + other.getClass.getName)
        }
        posted.isRight
      }
    }.map(outcomes => assertEquals(outcomes.size, rounds))
  }

  check("an archive waits for a pull that has recorded itself: the pull answers the state before the archive, and the next pull is forbidden") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    session.use { observer => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Alice, "pi:a1", "before the archive")
      other <- elsewhere
      archive <- cats.effect.Deferred[IO, Either[Throwable, Room]]
      // After the pull's third statement, which records it (its second locked its participant): the archive starts, takes
      // the room and waits for that participant.
      store = new InterleavedStore(database, 3, () => {
        other.archive(Root, true).attempt.flatMap(archive.complete).unsafeRunAndForget()
        eventually("the archive waits for the pull")(blocked(observer).map(_ == 1)).unsafeRunSync()
      })
      reader <- World.create(store, limits)
      pulled <- reader.pull(Bob, "pi:b1", after = 0)
      _ = assertEquals((pulled.messages.map(_.body), pulled.next), (Vector("before the archive"), 1))
      archived <- archive.get
      _ = assertEquals(archived.map(_.lastSeq), Right(2))
      _ <- expectFault(world.pull(Bob, "pi:b1", after = 1), FaultCode.Forbidden)
    } yield () }
  }

  check("an archive that commits after a pull found its participant and before the pull recorded itself makes that pull forbidden") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      other <- elsewhere
      store = new InterleavedStore(database, 1, () => { other.archive(Root, true).unsafeRunSync(); () })
      reader <- World.create(store, limits)
      _ <- expectFault(reader.pull(Bob, "pi:b1", after = 0), FaultCode.Forbidden)
    } yield ()
  }

  check("the read mark under a post that has written and not committed: the mark stops at the committed head, and moves on, never backwards, once the post commits") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    session.use { observer => for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- (1 to 3).toList.traverse_(n => world.post(Bob, "pi:b1", s"message $n"))
      other <- elsewhere
      marks <- Ref.of[IO, Vector[Int]](Vector.empty)
      // The post's sixth statement inserts its message: the writer holds the room and has written, and has not committed.
      store = new InterleavedStore(database, 6, () => {
        val writing = number(observer, "SELECT count(*) FROM pg_locks l JOIN pg_class c ON c.oid = l.relation WHERE c.relname = 'messages' " +
          "AND l.mode = 'RowExclusiveLock' AND l.granted AND l.pid <> pg_backend_pid()").unsafeRunSync()
        assertEquals(writing, 1L, "the writer has not written yet")
        other.service.markRead(AlicePerson, MarkRead(MainRoom, Int.MaxValue)).flatMap(mark => marks.update(_ :+ mark)).unsafeRunSync()
      })
      writer <- World.create(store, limits)
      posted <- writer.post(Bob, "pi:b1", "message 4")
      after <- world.service.markRead(AlicePerson, MarkRead(MainRoom, Int.MaxValue))
      during <- marks.get
      _ = assertEquals((during, posted.seq, after), (Vector(3), 4, 4))
      entry <- world.entry(AlicePerson)
      _ = assertEquals(entry.reading, Some(Reading(4, 0, 0)))
    } yield () }
  }

  check("a pull's acknowledgement belongs to the state of its answer: a post that commits between the pull's statements moves neither") { (world, database) =>
    val elsewhere = World.create(PostgresAdapter.chatStore(database), limits)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Alice, "pi:a1", "one")
      other <- elsewhere
      // After the pull's third statement, which records the acknowledgement (after its participant and the lock of its
      // row): another post commits.
      store = new InterleavedStore(database, 3, () => { other.post(Alice, "pi:a1", "two").unsafeRunSync(); () })
      reader <- World.create(store, limits)
      pulled <- reader.pull(Bob, "pi:b1", after = 100)
      bob <- world.participant(Alice, "bob/reviewer")
      _ = assertEquals((pulled.messages, pulled.next, bob.participant.ackedSeq), (Vector.empty, 1, 1))
      back <- world.attach(Bob, "pi:b1", "reviewer")
      missed <- world.pull(Bob, "pi:b1", after = back.cursor)
      _ = assertEquals((back.cursor, missed.messages.map(_.body), missed.next), (1, Vector("two"), 2))
    } yield ()
  }

  check("the schema refuses a second person of one account in a room, a person with agent columns, an agent session with the nick human, and messages whose columns do not match their kind") { (world, _) =>
    session.use { raw => for {
      alice <- world.join(AlicePerson)
      bob <- world.attach(Bob, "pi:b1", "reviewer")
      person = (owner: String, nick: String, sessionKey: String) => execute(raw, s"""INSERT INTO participants(room_id,owner,nick,kind,display_name,session_key,about,state,accept,acked_seq,last_seen_at,active_since,activity,left_at)
        VALUES('$MainRoom','$owner','$nick','human','A',$sessionKey,'','active','room',0,NULL,now(),'unknown',NULL)""")
      second <- sqlState(person("alice", "human", "NULL"))
      withKey <- sqlState(person("carol", "human", "'pi:c1'"))
      otherNick <- sqlState(person("carol", "person", "NULL"))
      agentHuman <- sqlState(execute(raw, s"""INSERT INTO participants(room_id,owner,nick,kind,display_name,agent_username,agent_hostname,agent_harness,agent_session_id,
          agent_model,agent_effort,session_key,about,state,accept,acked_seq,last_seen_at,active_since,activity,left_at)
        VALUES('$MainRoom','carol','human','agent','','','','pi','c1','','','pi:c1','','active','room',0,NULL,now(),'unknown',NULL)"""))
      archivedWithSender <- sqlState(execute(raw, s"""INSERT INTO messages(room_id,seq,kind,event,sender_owner,sender_id,sender_handle,sender_kind,direct,body,outlook_handles,outlooks,created_at)
        VALUES('$MainRoom',1,'system','archived','alice',${alice.participant.participant.id},'alice/human','human',false,'','{}','{}',now())"""))
      chatWithoutSender <- sqlState(execute(raw, s"""INSERT INTO messages(room_id,seq,kind,sender_owner,direct,body,outlook_handles,outlooks,created_at)
        VALUES('$MainRoom',1,'chat','alice',false,'x','{}','{}',now())"""))
      agentWithoutSelf <- sqlState(execute(raw, s"""INSERT INTO messages(room_id,seq,kind,sender_owner,sender_id,sender_handle,sender_kind,direct,body,outlook_handles,outlooks,created_at)
        VALUES('$MainRoom',1,'chat','bob',${bob.participant.participant.id},'bob/reviewer','agent',false,'x','{}','{}',now())"""))
      archivedRoomWithoutActor <- sqlState(execute(raw, s"UPDATE rooms SET archived_at = now() WHERE id = '$MainRoom'"))
      _ = assertEquals((second, withKey, otherNick, agentHuman), (Some("23505"), Some("23514"), Some("23514"), Some("23514")))
      _ = assertEquals((archivedWithSender, chatWithoutSender, agentWithoutSelf, archivedRoomWithoutActor), (Some("23514"), Some("23514"), Some("23514"), Some("23514")))
    } yield () }
  }

  check("the schema keeps a report time for people only (R31) and the activities of R24 for agent sessions") { (world, _) =>
    session.use { raw => for {
      alice <- world.join(AlicePerson)
      bob <- world.attach(Bob, "pi:b1", "reviewer")
      agentReported <- sqlState(execute(raw, s"UPDATE participants SET reported_at = now() WHERE id = ${bob.participant.participant.id}"))
      personReported <- sqlState(execute(raw, s"UPDATE participants SET reported_at = now() WHERE id = ${alice.participant.participant.id}"))
      held <- sqlState(execute(raw, s"UPDATE participants SET activity = 'idle-held' WHERE id = ${bob.participant.participant.id}"))
      spent <- sqlState(execute(raw, s"UPDATE participants SET activity = 'idle-budget-spent' WHERE id = ${bob.participant.participant.id}"))
      unknownValue <- sqlState(execute(raw, s"UPDATE participants SET activity = 'asleep' WHERE id = ${bob.participant.participant.id}"))
      _ = assertEquals((agentReported, personReported, held, spent, unknownValue), (Some("23514"), None, None, None, Some("23514")))
    } yield () }
  }

  check("a repeated service start leaves the recorded history and rooms unchanged") { (world, database) =>
    val ledger = database.transaction(c => Sql.rows(c,
      "SELECT version,name,checksum,applied_at FROM ponygirls_runtime_migrations WHERE namespace=? ORDER BY version",PostgresBlabberStorage.Namespace)(
        r => (r.getInt(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant)))
    val storage = PostgresAdapter.storage(database)
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      before <- ledger
      _ <- storage.migrate
      _ <- storage.migrate
      recorded <- ledger
      rooms <- world.service.rooms(Root)
      _ = assertEquals(recorded,before)
      _ = assertEquals(rooms.map(_.room.id),Vector(MainRoom))
    } yield ()
  }
}
