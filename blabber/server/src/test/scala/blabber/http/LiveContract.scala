package blabber.http

import blabber.api
import blabber.application.LiveReads
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import org.http4s.websocket.WebSocketFrame
import scala.concurrent.duration.*

/** The live hub and its sockets on the service, without a listener: a test takes what a socket's sender would send
  * ([[LiveSocket.poll]]) once every commit was offered ([[LiveCommits.settled]]). The visibility of hints: a hint is sent
  * for a room exactly when the socket's account may read the room at the time it is sent; `rooms` when what it may read,
  * or its administrator role, changed. Run against every [[StoreAdapter]]. */
abstract class LiveContract(adapter: StoreAdapter) extends ChatSuite {
  private final class Live(val world: World, val hub: LiveHub, val sessions: TestSessions, val lines: Ref[IO, Vector[String]]) {
    /** A socket of `caller`'s session, opened once every commit so far was offered, whose first take (which only learns
      * what the account may read) has happened. */
    def socket(caller: Caller): Resource[IO, LiveSocket] = Resource.eval(eventually("every commit was offered")(world.commits.settled)) *> hub.register(caller).evalMap {
      case Some(socket) => socket.poll.map(first => assertEquals(first, Vector.empty)).as(socket)
      case None => IO.raiseError(new AssertionError("the socket was refused"))
    }
    /** What `socket` sends once every commit so far was offered. */
    def sent(socket: LiveSocket): IO[Vector[WebSocketFrame]] = eventually("every commit was offered")(world.commits.settled) *> socket.poll
  }
  private def check(name: String, limits: LiveLimits = Fixtures.live, reads: World => LiveReads = _.service)(body: Live => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") {
      run(adapter.store.use { store =>
        (for {
          world <- Resource.eval(World.create(store, Fixtures.limits))
          sessions <- Resource.eval(TestSessions.create)
          lines <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
          hub <- LiveHub.resource(reads(world), sessions, world.service, world.commits, limits, LiveTiming(Routes.Heartbeat), world.time, line => lines.update(_ :+ line))
        } yield new Live(world, hub, sessions, lines)).use(body)
      })
    }

  private def text(frame: WebSocketFrame): String = frame match {
    case WebSocketFrame.Text(value, true) => value
    case other => fail("not a text frame: " + other)
  }
  /** The exact text of a `room` hint: no other member has a value. */
  private def room(id: String, head: Int): String = s"""{"kind":"room","nonce":null,"clientTs":null,"serverTs":null,"room":"$id","head":$head}"""
  private val rooms = """{"kind":"rooms","nonce":null,"clientTs":null,"serverTs":null,"room":null,"head":null}"""
  private def texts(frames: Vector[WebSocketFrame]): Vector[String] = frames.map(text)
  private def closed(frames: Vector[WebSocketFrame]): Vector[Int] = frames.collect { case close: WebSocketFrame.Close => close.closeCode }

  check("a commit reaches a member's socket as a room hint with the head; a socket of an account that was never a member gets nothing") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(CarolPerson, room = "elsewhere")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "for the room")
    first <- sent(alice)
    _ = assertEquals(texts(first), Vector(room(MainRoom, 1)))
    nothing <- sent(carol)
    _ = assertEquals(nothing, Vector.empty)
    // Nothing more waits: a take without a commit sends nothing.
    again <- alice.poll
    _ = assertEquals(again, Vector.empty)
  } yield () }

  check("a direct message between others gives a member who is no party the same frame as a room message, and its parties the same") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "between bob and carol", to = Vector("carol/worker"))
    direct <- (sent(alice), sent(carol)).tupled
    _ = assertEquals((texts(direct._1), texts(direct._2)), (Vector(room(MainRoom, 1)), Vector(room(MainRoom, 1))))
    _ <- world.post(Bob, "pi:b1", "for the room")
    toRoom <- (sent(alice), sent(carol)).tupled
    _ = assertEquals((texts(toRoom._1), texts(toRoom._2)), (Vector(room(MainRoom, 2)), Vector(room(MainRoom, 2))))
    // The non-party reads the room, never the direct message.
    read <- world.history(AlicePerson)
    _ = assertEquals(read.map(_.body), Vector("for the room"))
  } yield () }

  check("an account that left, or whose participant an administrator removed, is still a member: its hints go on as its reads do") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, bob) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- world.detachHandle(Root, "bob/reviewer")
    ended <- (sent(alice), sent(bob)).tupled
    _ = assertEquals((texts(ended._1), texts(ended._2)), (Vector(room(MainRoom, 0)), Vector(room(MainRoom, 0))))
    _ <- world.post(Carol, "pi:c1", "after they left")
    after <- (sent(alice), sent(bob)).tupled
    _ = assertEquals((texts(after._1), texts(after._2)), (Vector(room(MainRoom, 1)), Vector(room(MainRoom, 1))))
    reads <- (world.history(AlicePerson), world.history(BobPerson)).tupled
    _ = assertEquals((reads._1.map(_.body), reads._2.map(_.body)), (Vector("after they left"), Vector("after they left")))
  } yield () }

  check("a hint pending while retention removes the account's last participant is not sent, and rooms is") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- sent(alice)
    _ <- world.time.advance(RetentionDays.days + 1.second)
    _ <- world.pull(Bob, "pi:b1", after = 0)
    // Pending for Alice, who may still read the room: her participant left only just now by the clock of retention.
    _ <- world.post(Bob, "pi:b1", "pending for alice")
    _ <- eventually("the hint is pending")(world.commits.settled)
    expired <- world.service.sweep
    _ = assertEquals(expired.participants, 1)
    frames <- sent(alice)
    _ = assertEquals(texts(frames), Vector(rooms))
    _ <- expectFault(world.history(AlicePerson), FaultCode.NotFound)
    _ <- world.post(Bob, "pi:b1", "after alice is gone")
    none <- sent(alice)
    _ = assertEquals(none, Vector.empty)
  } yield () }

  check("losing the last participant without a pending hint sends rooms too") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.service.leave(AlicePerson, MainRoom)
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.time.advance(RetentionDays.days + 1.second)
    _ <- world.pull(Bob, "pi:b1", after = 0)
    _ <- world.service.sweep
    frames <- sent(alice)
    _ = assertEquals(texts(frames), Vector(rooms))
  } yield () }

  check("an administrator is offered every room; a hint pending while it is demoted is not sent, and rooms is; then nothing of rooms it is no member of") { live => import live.*; for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    root <- socket(Root).allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "seen by the administrator")
    first <- sent(root)
    _ = assertEquals(texts(first), Vector(room(MainRoom, 1)))
    _ <- world.post(Bob, "pi:b1", "pending while demoted")
    _ <- eventually("the hint is pending")(world.commits.settled)
    _ <- sessions.set(Root.credentialId, Some(Standing(administrator = false)))
    demoted <- sent(root)
    _ = assertEquals(texts(demoted), Vector(rooms))
    _ <- world.post(Bob, "pi:b1", "after the demotion")
    none <- sent(root)
    _ = assertEquals(none, Vector.empty)
    // Promoted again: the role is read when the socket sends, and the list changes back.
    _ <- sessions.set(Root.credentialId, Some(Standing(administrator = true)))
    _ <- hub.accountChanged(Root.accountId)
    promoted <- sent(root)
    _ = assertEquals(texts(promoted), Vector(rooms))
    _ <- world.post(Bob, "pi:b1", "after the promotion")
    again <- sent(root)
    _ = assertEquals(texts(again), Vector(room(MainRoom, 4)))
  } yield () }

  check("a room created where an administrator is no member changes the administrator's list") { live => import live.*; for {
    root <- socket(Root).allocated.map(_._1)
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "fresh")
    frames <- sent(root)
    _ = assertEquals(texts(frames), Vector(room("fresh", 0), rooms))
  } yield () }

  check("an archived room: its members keep its hints as they keep its reads; an account that is no member gets none") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(CarolPerson, room = "elsewhere")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.archive(Root, archived = true)
    member <- sent(alice)
    _ = assertEquals(texts(member), Vector(room(MainRoom, 1)))
    none <- sent(carol)
    _ = assertEquals(none, Vector.empty)
    read <- world.history(AlicePerson)
    _ = assertEquals(read.map(_.event), Vector(Some(SystemEvent.Archived)))
  } yield () }

  check("joining a room changes the account's list: a hint and rooms") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.join(AlicePerson, room = "ops")
    frames <- sent(alice)
    _ = assertEquals(texts(frames), Vector(room("ops", 0), rooms))
    // An agent session of the account makes it a member as well.
    _ <- world.attach(Alice, "pi:a1", "api", room = "builds")
    attached <- sent(alice)
    _ = assertEquals(texts(attached), Vector(room("builds", 0), rooms))
  } yield () }

  check("a session that no longer authenticates while a hint is pending is closed with 4401 and sends no hint; so is an ended session") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.join(BobPerson)
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, bob) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Carol, "pi:c1", "pending")
    _ <- eventually("the hint is pending")(world.commits.settled)
    _ <- sessions.set(AlicePerson.credentialId, None)
    _ <- hub.endSession(BobPerson.credentialId)
    frames <- (alice.poll, bob.poll).tupled
    _ = assertEquals((closed(frames._1), frames._1.size), (Vector(LiveHub.SignedOut), 1))
    _ = assertEquals((closed(frames._2), frames._2.size), (Vector(LiveHub.SignedOut), 1))
    _ <- world.post(Carol, "pi:c1", "after the end")
    after <- (sent(alice), sent(bob)).tupled
    _ = assertEquals(after, (Vector.empty, Vector.empty))
  } yield () }

  check("a change of the account sends rooms") { live => import live.*; for {
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- hub.accountChanged(AlicePerson.accountId)
    frames <- alice.poll
    _ = assertEquals(texts(frames), Vector(rooms))
  } yield () }

  check("sockets per session and per account are limited; a closed socket frees its place", limits = Fixtures.live.copy(socketsPerAccount = 3, socketsPerSession = 2)) { live =>
    import live.*
    val second = AlicePerson.copy(credentialId = "session-a2")
    hub.register(AlicePerson).use { a1 =>
      hub.register(AlicePerson).use { a2 =>
        hub.register(AlicePerson).use { refused =>
          hub.register(second).use { b1 =>
            hub.register(second).use { refusedByAccount =>
              hub.register(BobPerson).use { other => for {
                _ <- IO(assertEquals(List(a1, a2, b1, other).map(_.nonEmpty), List(true, true, true, true)))
                _ <- IO(assertEquals((refused, refusedByAccount), (None, None)))
                open <- hub.open
                _ = assertEquals(open, 4)
              } yield () }
            }
          }
        }
      }
    } *> hub.open.map(open => assertEquals(open, 0)) *> hub.register(AlicePerson).use(again => IO(assert(again.nonEmpty)))
  }

  check("control frames beyond the bound of frames or of bytes close the socket with 1013", limits = Fixtures.live.copy(queuedFrames = 2, queuedBytes = 300)) { live =>
    import live.*
    val ping = Wire.encode(api.LiveFrame.codecJson, api.LiveFrame("ping", Some("n"), Some(1.0), None, None, None)).noSpaces
    val big = Wire.encode(api.LiveFrame.codecJson, api.LiveFrame("ping", Some("n" * LiveSocket.MaxNonceChars), Some(1.0), None, None, None)).noSpaces
    for {
      (byCount, byBytes) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
      _ <- List.fill(3)(byCount.receive(WebSocketFrame.Text(ping))).sequence
      counted <- byCount.poll
      _ = assertEquals(closed(counted), Vector(LiveHub.TryLater))
      // Two pongs of the longest nonce are within two frames and above 300 bytes.
      _ <- List.fill(2)(byBytes.receive(WebSocketFrame.Text(big))).sequence
      measured <- byBytes.poll
      _ = assertEquals(closed(measured), Vector(LiveHub.TryLater))
    } yield ()
  }

  check("when the members of a room cannot be read, every socket is offered its commit and the check at send time decides alone",
    reads = world => new LiveReads {
      def members(rooms: Set[String]): IO[Map[String, Set[String]]] = IO.raiseError(new IllegalStateException("members unavailable"))
      def readableRooms(caller: Caller): IO[Map[String, Int]] = world.service.readableRooms(caller)
    }) { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "offered to everybody")
    member <- sent(alice)
    _ = assertEquals(texts(member), Vector(room(MainRoom, 1)))
    none <- sent(carol)
    _ = assertEquals(none, Vector.empty)
    logged <- lines.get
    _ = assert(logged.contains("blabber live dispatch failure error=IllegalStateException"), logged)
  } yield () }

  check("when what the account may read cannot be read, the socket closes with 1013 and the failure is logged without detail",
    reads = world => new LiveReads {
      def members(rooms: Set[String]): IO[Map[String, Set[String]]] = world.service.members(rooms)
      def readableRooms(caller: Caller): IO[Map[String, Int]] = IO.raiseError(new IllegalStateException("password=hunter2"))
    }) { live => import live.*; for {
    socket <- hub.register(AlicePerson).allocated.map(_._1.get)
    frames <- socket.poll
    _ = assertEquals(closed(frames), Vector(LiveHub.TryLater))
    logged <- lines.get
    _ = assertEquals(logged, Vector("blabber live failure step=send error=IllegalStateException"))
  } yield () }
}

final class MemoryLiveSuite extends LiveContract(MemoryAdapter)
final class PostgresLiveSuite extends LiveContract(PostgresAdapter)
