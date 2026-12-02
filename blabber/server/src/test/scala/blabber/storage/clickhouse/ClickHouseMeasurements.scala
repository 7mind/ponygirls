package blabber.storage.clickhouse

import blabber.domain.*
import blabber.storage.{HistoryPage, NewParticipant}
import blabber.support.{ClickHouseAdapter, Fixtures, NoAccounts, World}
import blabber.support.Fixtures.{Alice, Bob, MainRoom, Root, Start, agentOf}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import scala.concurrent.duration.*

/** The figures of `blabber/README.md` for Blabber's storage on ClickHouse: what an attach, a post and a pull cost in
  * statements and in time, as a function of the room's participants, and how far the heaviest units of a request are
  * from the engine's bounds of a unit. Not a suite: it asserts nothing and is run by hand, on an owned server, with
  * production's shape of the store and production's bounds of the engine:
  *
  *   nix develop .#backend --command python3 nix/tests/with-owned-clickhouse.py \
  *     bash scripts/backend-sbt.sh 'blabberServer/Test/runMain blabber.storage.clickhouse.ClickHouseMeasurements'
  *
  * Each line of its output names the host's 1-minute load when the figure was taken. */
object ClickHouseMeasurements {
  private val Shape = StoreShape.production(64L * 1024 * 1024, Limits.MaxBodyBytes)
  private val Runs = 30
  private def load: String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head)
  /** The host is shared: a figure is taken once the 1-minute load is below 64, and names the load it was taken at. */
  private def quiet: IO[Unit] = IO.blocking { while (load.toDouble >= 64) Thread.sleep(5000) }
  private def millis(nanos: Long): String = f"${nanos / 1e6}%.0f"
  private def spread(samples: Vector[Long]): String = {
    val sorted = samples.sorted
    s"median ${millis(sorted(sorted.size / 2))} ms, least ${millis(sorted.head)}, 9 in 10 within ${millis(sorted((sorted.size * 9) / 10 - 1))} (n=${sorted.size})"
  }
  private def timed[A](operation: IO[A]): IO[Long] = IO.monotonic.flatMap(start => operation *> IO.monotonic.map(end => (end - start).toNanos))

  def main(arguments: Array[String]): Unit = {
    println(s"measurements: shape $Shape, load $load")
    // The cost of an operation as a function of the room's participants: active sessions, and sessions that left.
    Vector((2, 0), (64, 0), (64, 1000)).foreach { (active, left) =>
      ClickHouseAdapter.database.flatMap(ClickHouseAdapter.recorded(_)).use { (engine, wire) =>
        val storage = ClickHouseAdapter.storage(engine, NoAccounts, shape = Shape)
        def sent[A](operation: IO[A]): IO[List[String]] = IO(wire.requests.size).flatMap(before => operation *> IO(wire.requests.drop(before).map(ClickHouseStorageSuite.named)))
        def shape(statements: List[String]): String = statements.groupBy(identity).view.mapValues(_.size).toVector.sortBy(_._1).map((name, count) => s"$count $name").mkString(", ") + s" (${statements.size})"
        for {
          _ <- storage.migrate
          world <- World.create(storage.chat, Fixtures.limits.copy(participantsPerRoom = 1024))
          _ <- world.attach(Alice, "pi:a1", "api") *> world.attach(Bob, "pi:b1", "api")
          // Further sessions through the port, in units of a hundred: the service's attach would be a unit each.
          _ <- (3 to active + left).grouped(100).toVector.traverse_ { group =>
            storage.chat.transaction { unit =>
              val room = unit.lockRoom(MainRoom).get
              group.foreach { n =>
                val made = unit.insertParticipant(NewParticipant(room.id, s"owner$n", s"nick$n", ParticipantKind.Agent, "", Some(agentOf(s"pi:s$n")), Some(s"pi:s$n"), "", Accept.Room, 0, Some(Start), Start))
                if (n > active) unit.leave(made.id, Start)
              }
            }
          }
          _ <- quiet
          before <- IO(load)
          attachShape <- sent(world.attach(Alice, "pi:a1", "api"))
          postShape <- sent(world.post(Alice, "pi:a1", "a message of the measurement"))
          pullShape <- sent(world.pull(Bob, "pi:b1", after = 0))
          waitingShape <- sent(world.pull(Bob, "pi:b1", after = 1))
          attaches <- (1 to Runs).toVector.traverse(_ => timed(world.attach(Alice, "pi:a1", "api")))
          posts <- (1 to Runs).toVector.traverse(n => timed(world.time.advance(4.seconds) *> world.post(Alice, "pi:a1", s"message $n of the measurement")))
          pulls <- (1 to Runs).toVector.traverse(n => timed(world.pull(Bob, "pi:b1", after = n)))
          waiting <- (1 to Runs).toVector.traverse(_ => timed(world.pull(Bob, "pi:b1", after = Runs + 1)))
          rosters <- (1 to Runs).toVector.traverse(_ => timed(world.service.roster(Root, MainRoom)))
          _ <- IO(println(
            s"""room of $active active and $left left participants (load $before before, $load after):
               |  attach of a session that is attached: ${spread(attaches)}; statements: ${shape(attachShape)}
               |  post to the room: ${spread(posts)}; statements: ${shape(postShape)}
               |  pull that delivers one message: ${spread(pulls)}; statements: ${shape(pullShape)}
               |  pull whose cursor is the head: ${spread(waiting)}; statements: ${shape(waitingShape)}
               |  roster (a unit that only reads): ${spread(rosters)}""".stripMargin))
        } yield ()
      }.unsafeRunSync()
    }
    // The heaviest units of a request against the engine's bounds: the archive of a room of 1 024 active participants
    // (the most the configuration admits), and a post of the largest body (1 MiB).
    ClickHouseAdapter.database.flatMap(database => ClickHouseAdapter.engine(database).map(database -> _)).use { (database, engine) =>
      val storage = ClickHouseAdapter.storage(engine, NoAccounts, shape = Shape)
      def lastBlock: (Long, Long) = {
        val row = database.rows("SELECT count() AS versions, sum(length(body) + length(key) + length(kind)) AS bytes FROM control WHERE seq = (SELECT max(seq) FROM control WHERE kind = 'commit')").head
        (row.whole("versions"), row.whole("bytes"))
      }
      for {
        _ <- storage.migrate
        world <- World.create(storage.chat, Fixtures.limits.copy(participantsPerRoom = 1024, bodyBytes = Limits.MaxBodyBytes))
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- (2 to 1024).grouped(100).toVector.traverse_ { group =>
          storage.chat.transaction { unit =>
            val room = unit.lockRoom(MainRoom).get
            group.foreach(n => unit.insertParticipant(NewParticipant(room.id, s"owner$n", s"nick$n", ParticipantKind.Agent, "", Some(agentOf(s"pi:s$n")), Some(s"pi:s$n"), "", Accept.Room, 0, Some(Start), Start)))
          }
        }
        _ <- quiet
        before <- IO(load)
        large <- timed(world.post(Alice, "pi:a1", "x" * Limits.MaxBodyBytes))
        largeBlock <- IO(lastBlock)
        post <- timed(world.time.advance(4.seconds) *> world.post(Alice, "pi:a1", "a post to a room of 1 024 active participants"))
        archive <- timed(world.archive(Root, archived = true))
        archiveBlock <- IO(lastBlock)
        left <- storage.chat.read(_.participants(MainRoom).count(!_.active))
        history <- timed(storage.chat.read(_.history(MainRoom, Reader("root", anyRoom = true, othersDirect = true), HistoryPage.Newest, 100)))
        _ <- IO(println(
          s"""the heaviest units of a request (load $before before, $load after), against a block of 1 048 448 rows and 268 402 943 bytes and a unit of 60 s:
             |  a post of a body of 1 MiB: ${millis(large)} ms; its block: ${largeBlock._1} row versions, ${largeBlock._2} bytes of text
             |  a post to a room of 1 024 active participants: ${millis(post)} ms
             |  the archive of that room, which ends its $left participants: ${millis(archive)} ms; its block: ${archiveBlock._1} row versions, ${archiveBlock._2} bytes of text
             |  a history of the room's newest messages, the body of 1 MiB among them: ${millis(history)} ms""".stripMargin))
      } yield ()
    }.unsafeRunSync()
    println(s"measurements: done, load $load")
  }
}
