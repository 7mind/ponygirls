package blabber.storage

import blabber.application.Posted
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import java.sql.{Connection, DriverManager, SQLException}
import java.util.Properties
import ponygirls.runtime.{CredentialFile, JdbcConfig, JdbcDatabase}
import scala.concurrent.duration.*
import scala.util.Using

/** What only the production store can show: row locks, commit order, races and the schema's own refusals. */
final class PostgresSemanticsSuite extends ChatSuite {
  private val roomy = limits.copy(postsPerMinute = 6000, pullMaxLimit = 1000, historyMaxLimit = 1000)

  private def check(name: String, config: JdbcConfig = PostgresAdapter.config, limits: Limits = roomy)(body: (World, JdbcDatabase) => IO[Unit]): Unit =
    test(name) { run(PostgresAdapter.database(config).use(database => World.create(new PostgresChatStore(database), limits).flatMap(body(_, database)))) }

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
  private val MessageColumns = "room_id,seq,kind,sender_id,sender_owner,sender_handle,direct,body,reply_to,request_id,created_at," +
    "agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort"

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
        VALUES('$MainRoom',1,'chat',${bob.participant.participant.id},'bob','bob/reviewer',false,'holder',NULL,'holder-1',now(),'','','pi','b1','','')""")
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
      _ <- expectFault(world.post(Alice, "pi:a1", "beyond"), FaultCode.Conflict)
      _ <- expectFault(world.attach(Alice, "pi:a1", "api", topic = Some("beyond")), FaultCode.Conflict)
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
        VALUES('$MainRoom',2,'chat',$id,'alice','alice/api',false,'two',NULL,'call-1',now(),'','','pi','a1','','')"""))
      participant = (session: String, sessionId: String, nick: String) => execute(raw, s"""INSERT INTO participants(room_id,owner,nick,kind,
          agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort,session_key,about,state,accept,acked_seq,last_seen_at,activity,left_at)
        VALUES('$MainRoom','alice','$nick','human','','','pi','$sessionId','','','$session','','active','room',0,NULL,'unknown',NULL)""")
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

  check("the migration is recorded once and a second start changes nothing") { (world, database) =>
    session.use { raw => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- Migrations.initialize(database)
      _ <- Migrations.initialize(database)
      recorded <- number(raw, s"SELECT count(*) FROM ponygirls_runtime_migrations WHERE namespace = '${Migrations.Namespace}' AND name = '0001-initial'")
      rooms <- world.service.rooms(Root)
      _ = assertEquals((recorded, rooms.map(_.id)), (1L, Vector(MainRoom)))
    } yield () }
  }
}
