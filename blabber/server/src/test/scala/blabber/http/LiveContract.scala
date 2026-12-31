package blabber.http

import blabber.api
import blabber.application.{ChatFailure, LiveReads, StoreFailures}
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import org.http4s.websocket.WebSocketFrame
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailureClass
import ponygirls.wire.Ueba
import scala.concurrent.duration.*

/** The live hub and its sockets on the service, without a listener: the test is the socket's writer, taking one frame
  * at a time ([[LiveSocket.take]]) once every commit was offered ([[LiveCommits.whenSettled]]); a writer that does not take
  * is a stalled one. A hint is sent for a room exactly when the socket's account may read the room when that hint is
  * taken; `rooms` when a pending room was refused, or what the account may read, or its administrator role, changed.
  * Run against every [[StoreAdapter]]. */
abstract class LiveContract(adapter: StoreAdapter) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = adapter.bound
  /** A store read that a test can hold: armed, the next `readableRooms` completes `entered` and waits for `release`. */
  private final class Gate(val entered: Deferred[IO, Unit], val release: Deferred[IO, Unit])
  private final class Live(val world: World, val hub: LiveHub, val sessions: TestSessions, val lines: Ref[IO, Vector[String]], val gate: Ref[IO, Option[Gate]]) {
    /** A socket of `caller`'s session, opened once every commit so far was offered, whose first take (which only learns
      * what the account may read) has happened. */
    def socket(caller: Caller): Resource[IO, LiveSocket] = Resource.eval(world.commits.whenSettled) *> registered(caller).evalTap { socket =>
      socket.take.map(first => assertEquals(first, None))
    }
    /** A socket of `caller`'s session that has taken nothing yet. */
    def registered(caller: Caller): Resource[IO, LiveSocket] =
      hub.register(caller, sessions.standing(caller)).evalMap(_.fold(IO.raiseError[LiveSocket](new AssertionError("the socket was refused")))(IO.pure))
    /** What a writer that keeps taking sends, once every commit so far was offered. */
    def sent(socket: LiveSocket): IO[Vector[WebSocketFrame]] = world.commits.whenSettled *> drain(socket)
    def drain(socket: LiveSocket): IO[Vector[WebSocketFrame]] = socket.take.flatMap(_.fold(IO.pure(Vector.empty[WebSocketFrame]))(frame => drain(socket).map(frame +: _)))
    def offered: IO[Unit] = world.commits.whenSettled
    def presence(handle: String, room: String = MainRoom): IO[Presence] = world.participant(Root, handle, room).map(_.presence)
  }
  private def check(name: String, limits: LiveLimits = Fixtures.live, reads: (World, Ref[IO, Option[Gate]]) => LiveReads[CheckedIO] = gated)(body: Live => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") {
      run(adapter.store.use { store =>
        (for {
          world <- Resource.eval(World.create(store, Fixtures.limits))
          sessions <- Resource.eval(TestSessions.create)
          lines <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
          gate <- Resource.eval(Ref.of[IO, Option[Gate]](None))
          hub <- LiveHub.resource(reads(world, gate), world.chat, world.commits, limits, LiveTiming(Routes.Heartbeat), world.time, line => lines.update(_ :+ line))
        } yield new Live(world, hub, sessions, lines, gate)).use(body)
      })
    }
  /** The service's reads, with a gate a test can arm. */
  private def gated(world: World, gate: Ref[IO, Option[Gate]]): LiveReads[CheckedIO] = new LiveReads[CheckedIO] {
    def members(rooms: Set[String]): CheckedIO[ChatFailure, Map[String, Set[String]]] = world.chat.members(rooms)
    def readableRooms(caller: Caller): CheckedIO[ChatFailure, Map[String, Int]] =
      gate.getAndSet(None).flatMap(_.traverse_(held => held.entered.complete(()) *> held.release.get)) *> world.chat.readableRooms(caller)
  }

  import Routes.ping
  private def decoded(frame: WebSocketFrame): api.LiveFrame = frame match {
    case WebSocketFrame.Binary(data, true) => Ueba.decode(api.LiveFrame.codecUeba, data.toArray).fold(throw _, identity)
    case other => fail("not a binary frame: " + other)
  }
  /** The exact shape of a `room` hint: no other member has a value. */
  private def room(id: String, head: Int): api.LiveFrame = api.LiveFrame("room", None, None, None, Some(id), Some(head))
  private val rooms = api.LiveFrame("rooms", None, None, None, None, None)
  private def messages(frames: Vector[WebSocketFrame]): Vector[api.LiveFrame] = frames.map(decoded)
  private def closed(frames: Vector[WebSocketFrame]): Vector[Int] = frames.collect { case close: WebSocketFrame.Close => close.closeCode }

  check("a commit reaches a member's socket as a room hint with the head; a socket of an account that was never a member gets nothing") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(CarolPerson, room = "elsewhere")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "for the room")
    first <- sent(alice)
    _ = assertEquals(messages(first), Vector(room(MainRoom, 1)))
    nothing <- sent(carol)
    _ = assertEquals(nothing, Vector.empty)
  } yield () }

  check("a direct message between others gives a member who is no party the same frame as a room message, and its parties the same") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "between bob and carol", to = Vector("carol/worker"))
    direct <- (sent(alice), sent(carol)).tupled
    _ = assertEquals((messages(direct._1), messages(direct._2)), (Vector(room(MainRoom, 1)), Vector(room(MainRoom, 1))))
    _ <- world.post(Bob, "pi:b1", "for the room")
    toRoom <- (sent(alice), sent(carol)).tupled
    _ = assertEquals((messages(toRoom._1), messages(toRoom._2)), (Vector(room(MainRoom, 2)), Vector(room(MainRoom, 2))))
    read <- world.history(AlicePerson)
    _ = assertEquals(read.map(_.body), Vector("for the room"))
  } yield () }

  check("an account that left, or whose participant an administrator removed, is still a member: its hints go on as its reads do (R32)") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, bob) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- world.detachHandle(Root, "bob/reviewer")
    ended <- (sent(alice), sent(bob)).tupled
    _ = assertEquals((messages(ended._1), messages(ended._2)), (Vector(room(MainRoom, 0)), Vector(room(MainRoom, 0))))
    _ <- world.post(Carol, "pi:c1", "after they left")
    after <- (sent(alice), sent(bob)).tupled
    _ = assertEquals((messages(after._1), messages(after._2)), (Vector(room(MainRoom, 1)), Vector(room(MainRoom, 1))))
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
    _ <- world.post(Bob, "pi:b1", "pending for alice")
    _ <- offered
    expired <- world.service.sweep
    _ = assertEquals(expired.participants, 1)
    frames <- sent(alice)
    _ = assertEquals(messages(frames), Vector(rooms))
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
    _ = assertEquals(messages(frames), Vector(rooms))
  } yield () }

  check("a room offered while readable and lost before the socket's first take yields rooms") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- offered
    alice <- registered(AlicePerson).allocated.map(_._1)
    _ <- world.time.advance(RetentionDays.days + 1.second)
    _ <- world.pull(Bob, "pi:b1", after = 0)
    _ <- world.post(Bob, "pi:b1", "offered while alice may read")
    _ <- offered
    _ <- world.service.sweep
    frames <- sent(alice)
    _ = assertEquals(messages(frames), Vector(rooms))
  } yield () }

  check("access lost between two outgoing hints: the second is not sent, rooms is") { live => import live.*; for {
    _ <- world.join(AlicePerson, room = "r1")
    _ <- world.join(AlicePerson, room = "r2")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "r1")
    _ <- world.attach(Bob, "pi:b2", "reviewer", room = "r2")
    _ <- world.service.leave(AlicePerson, "r2")
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.time.advance(RetentionDays.days + 1.second)
    _ <- world.post(Bob, "pi:b1", "in r1", room = "r1")
    _ <- world.post(Bob, "pi:b2", "in r2", room = "r2")
    _ <- offered
    first <- alice.take
    _ = assertEquals(first.map(decoded), Some(room("r1", 1)))
    // The writer stalls; meanwhile retention removes Alice's participant in r2.
    _ <- world.service.sweep
    rest <- sent(alice)
    _ = assertEquals(messages(rest).headOption, Some(rooms))
    _ = assert(!messages(rest).exists(_.room.contains("r2")), messages(rest))
  } yield () }

  check("a session ended between two outgoing hints: the close goes next, nothing after it") { live => import live.*; for {
    _ <- world.join(AlicePerson, room = "r1")
    _ <- world.join(AlicePerson, room = "r2")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "r1")
    _ <- world.attach(Bob, "pi:b2", "reviewer", room = "r2")
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "in r1", room = "r1")
    _ <- world.post(Bob, "pi:b2", "in r2", room = "r2")
    _ <- offered
    first <- alice.take
    _ = assertEquals(first.map(decoded), Some(room("r1", 1)))
    _ <- hub.endSession(AlicePerson.credentialId)
    rest <- drain(alice)
    _ = assertEquals((closed(rest), rest.size), (Vector(LiveHub.SignedOut), 1))
  } yield () }

  check("a burst of commits in many readable rooms to a stalled writer stays within both bounds", limits = Fixtures.live.copy(queuedFrames = 3, queuedBytes = 400)) { live =>
    import live.*
    val many = (1 to 40).map(i => f"room-$i%02d").toVector
    for {
      root <- socket(Root).allocated.map(_._1)
      _ <- many.traverse_(id => world.attach(Bob, s"pi:$id", "reviewer", room = id))
      _ <- offered
      // Two pongs wait as well: with the frame being written they reach the bound of frames.
      _ <- root.receive(ping(None)) *> root.receive(ping(None))
      stalled <- root.unsent
      _ = assertEquals(stalled._1, 2)
      taken <- (1 to many.size + 3).toVector.traverse(_ => (root.take, root.unsent).tupled)
      _ = taken.foreach { case (_, (frames, bytes)) => assert(frames <= 3 && bytes <= 400, (frames, bytes)) }
      sent = taken.flatMap(_._1).map(decoded)
      _ = assertEquals(sent.count(_.kind == "pong"), 2)
      _ = assertEquals(sent.filter(_.kind == "room").toSet, many.map(room(_, 0)).toSet)
      _ = assertEquals(sent.count(_ == rooms), 1)
      last <- root.take
      _ = assertEquals(last, None)
    } yield ()
  }

  check("an administrator is offered every room; a hint pending while it is demoted is not sent, and rooms is; then nothing of rooms it is no member of") { live => import live.*; for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    root <- socket(Root).allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "seen by the administrator")
    first <- sent(root)
    _ = assertEquals(messages(first), Vector(room(MainRoom, 1)))
    _ <- world.post(Bob, "pi:b1", "pending while demoted")
    _ <- offered
    _ <- sessions.set(Root.credentialId, Some(Standing(administrator = false)))
    demoted <- sent(root)
    _ = assertEquals(messages(demoted), Vector(rooms))
    _ <- world.post(Bob, "pi:b1", "after the demotion")
    none <- sent(root)
    _ = assertEquals(none, Vector.empty)
    _ <- sessions.set(Root.credentialId, Some(Standing(administrator = true)))
    _ <- hub.accountChanged(Root.accountId)
    promoted <- sent(root)
    _ = assertEquals(messages(promoted), Vector(rooms))
    _ <- world.post(Bob, "pi:b1", "after the promotion")
    again <- sent(root)
    _ = assertEquals(messages(again), Vector(room(MainRoom, 4)))
  } yield () }

  check("a demotion while the room read is held: the read is discarded, rooms is sent and no hint for the room") { live => import live.*; for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    root <- socket(Root).allocated.map(_._1)
    held <- (Deferred[IO, Unit], Deferred[IO, Unit]).mapN(new Gate(_, _))
    _ <- world.post(Bob, "pi:b1", "for administrators only")
    _ <- offered
    _ <- gate.set(Some(held))
    taking <- root.take.start
    _ <- held.entered.get
    // The standing was captured as an administrator's; the demotion lands while the read waits.
    _ <- sessions.set(Root.credentialId, Some(Standing(administrator = false)))
    _ <- held.release.complete(())
    frame <- taking.joinWithNever
    _ = assertEquals(frame.map(decoded), Some(rooms))
    rest <- drain(root)
    _ = assertEquals(rest, Vector.empty)
  } yield () }

  check("a credential refused on the second check discards the read and restarts the take, including its control-frame priority") { live =>
    import live.*
    for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- offered
      refuseNext <- Ref.of[IO, Boolean](false)
      standing = refuseNext.getAndSet(false).flatMap(refuse => if (refuse) IO.pure(None) else sessions.standing(AlicePerson))
      _ <- hub.register(AlicePerson, standing).use { opened =>
        val alice = opened.getOrElse(fail("the socket was refused"))
        for {
          _ <- world.post(Bob, "pi:b1", "a hint waiting behind a pong")
          _ <- offered
          held <- (Deferred[IO, Unit], Deferred[IO, Unit]).mapN(new Gate(_, _))
          _ <- gate.set(Some(held))
          taking <- alice.take.start
          _ <- held.entered.get
          _ <- alice.receive(ping(None))
          _ <- refuseNext.set(true)
          _ <- held.release.complete(())
          first <- taking.joinWithNever
          _ = assertEquals(first.map(decoded), Some(api.LiveFrame("pong", Some("n"), Some(1.0), Some(Start.toEpochMilli.toDouble), None, None)))
          rest <- drain(alice)
          _ = assertEquals(messages(rest), Vector(room(MainRoom, 1)))
        } yield ()
      }
    } yield ()
  }

  check("a room created where an administrator is no member changes the administrator's list") { live => import live.*; for {
    root <- socket(Root).allocated.map(_._1)
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "fresh")
    frames <- sent(root)
    _ = assertEquals(messages(frames), Vector(rooms, room("fresh", 0)))
  } yield () }

  check("an archived room: its members keep its hints as they keep its reads (R32); an account that is no member gets none") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(CarolPerson, room = "elsewhere")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.archive(Root, archived = true)
    member <- sent(alice)
    _ = assertEquals(messages(member), Vector(room(MainRoom, 1)))
    none <- sent(carol)
    _ = assertEquals(none, Vector.empty)
    read <- world.history(AlicePerson)
    _ = assertEquals(read.map(_.event), Vector(Some(SystemEvent.Archived)))
  } yield () }

  check("joining a room changes the account's list: rooms and a hint") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- world.join(AlicePerson, room = "ops")
    frames <- sent(alice)
    _ = assertEquals(messages(frames), Vector(rooms, room("ops", 0)))
    _ <- world.attach(Alice, "pi:a1", "api", room = "builds")
    attached <- sent(alice)
    _ = assertEquals(messages(attached), Vector(rooms, room("builds", 0)))
  } yield () }

  check("a session that no longer authenticates while a hint is pending is closed with 4401 and sends no hint; so is an ended session") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.join(BobPerson)
    _ <- world.attach(Carol, "pi:c1", "worker")
    (alice, bob) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Carol, "pi:c1", "pending")
    _ <- offered
    _ <- sessions.set(AlicePerson.credentialId, None)
    _ <- hub.endSession(BobPerson.credentialId)
    frames <- (drain(alice), drain(bob)).tupled
    _ = assertEquals((closed(frames._1), frames._1.size), (Vector(LiveHub.SignedOut), 1))
    _ = assertEquals((closed(frames._2), frames._2.size), (Vector(LiveHub.SignedOut), 1))
    _ <- world.post(Carol, "pi:c1", "after the end")
    after <- (sent(alice), sent(bob)).tupled
    _ = assertEquals(after, (Vector.empty, Vector.empty))
  } yield () }

  check("a change of the account sends rooms") { live => import live.*; for {
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- hub.accountChanged(AlicePerson.accountId)
    frames <- drain(alice)
    _ = assertEquals(messages(frames), Vector(rooms))
  } yield () }

  check("sockets per session and per account are limited; a closed socket frees its place", limits = Fixtures.live.copy(socketsPerAccount = 3, socketsPerSession = 2)) { live =>
    import live.*
    val second = AlicePerson.copy(credentialId = "session-a2")
    hub.register(AlicePerson, sessions.standing(AlicePerson)).use { a1 =>
      hub.register(AlicePerson, sessions.standing(AlicePerson)).use { a2 =>
        hub.register(AlicePerson, sessions.standing(AlicePerson)).use { refused =>
          hub.register(second, sessions.standing(second)).use { b1 =>
            hub.register(second, sessions.standing(second)).use { refusedByAccount =>
              hub.register(BobPerson, sessions.standing(BobPerson)).use { other => for {
                _ <- IO(assertEquals(List(a1, a2, b1, other).map(_.nonEmpty), List(true, true, true, true)))
                _ <- IO(assertEquals((refused, refusedByAccount), (None, None)))
                open <- hub.open
                _ = assertEquals(open, 4)
              } yield () }
            }
          }
        }
      }
    } *> hub.open.map(open => assertEquals(open, 0)) *> hub.register(AlicePerson, sessions.standing(AlicePerson)).use(again => IO(assert(again.nonEmpty)))
  }

  check("control frames beyond the bound of frames or of bytes close the socket with 1013", limits = Fixtures.live.copy(queuedFrames = 2, queuedBytes = 300)) { live =>
    import live.*
    val big = ping(None, "雪" * LiveSocket.MaxNonceChars)
    for {
      (byCount, byBytes) <- (socket(AlicePerson), socket(BobPerson)).tupled.allocated.map(_._1)
      _ <- List.fill(3)(byCount.receive(ping(None))).sequence
      counted <- drain(byCount)
      _ = assertEquals(closed(counted), Vector(LiveHub.TryLater))
      // Two pongs of a three-byte-per-character nonce are within two frames and above 300 bytes.
      _ <- List.fill(2)(byBytes.receive(big)).sequence
      measured <- drain(byBytes)
      _ = assertEquals(closed(measured), Vector(LiveHub.TryLater))
    } yield ()
  }

  check("a legacy text ping and a valid ping queued behind it never report presence") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- alice.receive(WebSocketFrame.Text(s"""{"kind":"ping","nonce":"n","clientTs":1,"serverTs":null,"room":"$MainRoom","head":null}"""))
    _ <- alice.receive(ping(Some(MainRoom)))
    seen <- presence("alice/human")
    _ = assertEquals(seen, Presence.Away)
    frames <- drain(alice)
    _ = assertEquals((closed(frames), frames.size), (Vector(LiveHub.Unsupported), 1))
  } yield () }

  check("without a socket a commit costs no database read") { live => import live.*; for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- offered
    before <- world.store.used
    _ <- world.post(Bob, "pi:b1", "nobody listens")
    _ <- offered
    after <- world.store.used
    // The post's own transaction, nothing else.
    _ = assertEquals(after.ended - before.ended, 1)
  } yield () }

  check("when the members of a room cannot be read, every socket is offered its commit and each hint's authorisation decides alone",
    reads = (world, _) => new LiveReads[CheckedIO] {
      def members(rooms: Set[String]): CheckedIO[ChatFailure, Map[String, Set[String]]] = IO.raiseError(new IllegalStateException("members unavailable"))
      def readableRooms(caller: Caller): CheckedIO[ChatFailure, Map[String, Int]] = world.chat.readableRooms(caller)
    }) { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    (alice, carol) <- (socket(AlicePerson), socket(CarolPerson)).tupled.allocated.map(_._1)
    _ <- world.post(Bob, "pi:b1", "offered to everybody")
    member <- sent(alice)
    _ = assertEquals(messages(member), Vector(room(MainRoom, 1)))
    // Carol was never a member: the room she was offered is refused, and her list is to be read again.
    refused <- sent(carol)
    _ = assertEquals(messages(refused), Vector(rooms))
    logged <- lines.get
    _ = assert(logged.contains("blabber live dispatch failure error=IllegalStateException"), logged)
  } yield () }

  check("when what the account may read cannot be read, the socket closes with 1013 and the failure is logged without detail",
    reads = (world, _) => new LiveReads[CheckedIO] {
      def members(rooms: Set[String]): CheckedIO[ChatFailure, Map[String, Set[String]]] = world.chat.members(rooms)
      def readableRooms(caller: Caller): CheckedIO[ChatFailure, Map[String, Int]] = IO.raiseError(new IllegalStateException("password=hunter2"))
    }) { live => import live.*; for {
    socket <- registered(AlicePerson).allocated.map(_._1)
    frames <- drain(socket)
    _ = assertEquals(closed(frames), Vector(LiveHub.TryLater))
    logged <- lines.get
    _ = assertEquals(logged, Vector("blabber live failure step=send error=IllegalStateException"))
  } yield () }

  // A person's presence follows the live sockets' reports (ruling R31).

  check("a ping naming the room makes the person Online; a ping naming none makes it Away at once in the roster, the room list and the outlook, and keeps the last sight") { live =>
    import live.*
    for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      alice <- socket(AlicePerson).allocated.map(_._1)
      _ <- alice.receive(ping(Some(MainRoom)))
      online <- (presence("alice/human"), world.entry(Root).map(_.peopleOnline), world.post(Bob, "pi:b1", "to alice", to = Vector("alice/human")).map(_.recipients))
        .tupled
      _ = assertEquals(online, (Presence.Online, 1, Vector(RecipientOutlook("alice/human", Outlook.Present))))
      _ <- world.time.advance(1.second)
      _ <- alice.receive(ping(None))
      away <- (presence("alice/human"), world.entry(Root).map(_.peopleOnline), world.post(Bob, "pi:b1", "to alice again", to = Vector("alice/human")).map(_.recipients))
        .tupled
      _ = assertEquals(away, (Presence.Away, 0, Vector(RecipientOutlook("alice/human", Outlook.Away))))
      sight <- world.participant(Root, "alice/human")
      _ = assertEquals(sight.participant.lastSeenAt, Some(Start))
      // The withdrawal is a change of the roster: the room's members are told.
      frames <- sent(alice)
      _ = assert(messages(frames).contains(room(MainRoom, 2)), messages(frames))
      // A report after a withdrawal counts at once, whatever the refresh interval.
      _ <- alice.receive(ping(Some(MainRoom)))
      again <- presence("alice/human")
      _ = assertEquals(again, Presence.Online)
    } yield ()
  }

  check("a ping naming another room moves the report: Away in the first, Online in the second") { live => import live.*; for {
    _ <- world.join(AlicePerson, room = "r1")
    _ <- world.join(AlicePerson, room = "r2")
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- alice.receive(ping(Some("r1")))
    first <- (presence("alice/human", "r1"), presence("alice/human", "r2")).tupled
    _ = assertEquals(first, (Presence.Online, Presence.Away))
    _ <- alice.receive(ping(Some("r2")))
    moved <- (presence("alice/human", "r1"), presence("alice/human", "r2")).tupled
    _ = assertEquals(moved, (Presence.Away, Presence.Online))
  } yield () }

  check("a tab switching rooms withdraws only its account's last report for the old room") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    _ <- world.join(AlicePerson, room = "other")
    _ <- world.join(BobPerson)
    _ <- (socket(AlicePerson), socket(AlicePerson.copy(credentialId = "session-a2")), socket(BobPerson)).tupled.use { (first, second, bob) => for {
      _ <- first.receive(ping(Some(MainRoom)))
      _ <- second.receive(ping(Some("other")))
      _ <- bob.receive(ping(Some(MainRoom)))
      _ <- presence("alice/human").map(assertEquals(_, Presence.Online))
      _ <- first.receive(ping(Some("other")))
      _ <- second.receive(ping(None))
      kept <- (presence("alice/human"), presence("alice/human", "other"), presence("bob/human")).tupled
      _ = assertEquals(kept, (Presence.Away, Presence.Online, Presence.Online))
    } yield () }
  } yield () }

  check("another tab's report keeps the person Online; the person is Away when the last report ends") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    tabs <- (socket(AlicePerson), socket(AlicePerson.copy(credentialId = "session-a2"))).tupled.allocated
    ((first, second), closeBoth) = tabs
    _ <- first.receive(ping(Some(MainRoom))) *> second.receive(ping(Some(MainRoom)))
    _ <- first.receive(ping(None))
    kept <- presence("alice/human")
    _ = assertEquals(kept, Presence.Online)
    _ <- closeBoth
    gone <- presence("alice/human")
    _ = assertEquals(gone, Presence.Away)
  } yield () }

  check("a socket's end withdraws its report: released, cancelled, or the hub ending") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    released <- socket(AlicePerson).allocated
    _ <- released._1.receive(ping(Some(MainRoom)))
    _ <- presence("alice/human").map(assertEquals(_, Presence.Online))
    _ <- released._2
    _ <- presence("alice/human").map(assertEquals(_, Presence.Away))
    reporting <- Deferred[IO, Unit]
    cancelled <- socket(AlicePerson).use(socket => socket.receive(ping(Some(MainRoom))) *> reporting.complete(()) *> IO.never).start
    _ <- reporting.get
    _ <- presence("alice/human").map(assertEquals(_, Presence.Online))
    _ <- cancelled.cancel
    _ <- presence("alice/human").map(assertEquals(_, Presence.Away))
    // A hub of its own, ended while its socket still reports.
    otherCommits <- LiveCommits.create
    _ <- LiveHub.resource(world.chat, world.chat, otherCommits, Fixtures.live, LiveTiming(Routes.Heartbeat), world.time, _ => IO.unit).use { other =>
      other.register(AlicePerson, sessions.standing(AlicePerson)).allocated.flatMap { (socket, _) => socket.get.receive(ping(Some(MainRoom))) }
    }
    _ <- presence("alice/human").map(assertEquals(_, Presence.Away))
  } yield () }

  private def shutdownFailure(name: String, failure: Throwable, attempts: Int, logged: Boolean): Unit =
    test(s"hub shutdown withdraws the remaining reports after $name [${adapter.label}]") {
      run(adapter.around(new FailingChatStore(_)).use { (store, failures) =>
        val reports = List(AlicePerson -> MainRoom, AlicePerson -> "other", BobPerson -> MainRoom)
        for {
          world <- World.create(store, Fixtures.limits)
          sessions <- TestSessions.create
          lines <- Ref.of[IO, Vector[String]](Vector.empty)
          _ <- reports.traverse_((caller, room) => world.join(caller, room))
          presence = reports.traverse((caller, room) => world.participant(Root, s"${caller.accountId}/human", room).map(_.presence))
          closeTabs <- LiveHub.resource(world.chat, world.chat, world.commits, Fixtures.live, LiveTiming(Routes.Heartbeat), world.time,
            line => lines.update(_ :+ line)).use { hub =>
            // End the hub before the tabs. Each report has two tabs, so a duplicate withdrawal would mask the first failure.
            val tabs = (reports ++ reports).traverse_ { (caller, room) =>
              hub.register(caller, sessions.standing(caller)).evalMap(_.getOrElse(fail("the socket was refused")).receive(ping(Some(room))))
            }
            tabs.evalTap { _ =>
              world.commits.whenSettled *> presence.map(before => assert(before.forall(_ == Presence.Online))) *>
                failures.failNext(StoreEntry.Transaction, failure, FailurePoint.Refused, attempts)
            }.allocated.map(_._2)
          }
          _ <- (presence, lines.get).tupled.map { (after, messages) =>
            assertEquals(after.count(_ == Presence.Online), 1)
            assertEquals(after.count(_ == Presence.Away), reports.size - 1)
            assertEquals(messages, Option.when(logged)(s"blabber live failure step=withdraw error=${failure.getClass.getSimpleName}").toVector)
          }.guarantee(closeTabs)
        } yield ()
      })
    }

  shutdownFailure("an exhausted writer conflict", FailingChatStore.failure(StorageFailureClass.ConflictWithWriter), StoreFailures.Repeats + 1, logged = false)
  shutdownFailure("an unclassified failure", new IllegalStateException("synthetic detail not for logs"), 1, logged = true)

  check("the person's last tab goes away: a direct message to the person then answers Away, and the roster and the room list's online count agree") { live =>
    import live.*
    for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      tab <- socket(AlicePerson).allocated
      _ <- tab._1.receive(ping(Some(MainRoom)))
      shown <- (world.post(Bob, "pi:b1", "while shown", to = Vector("alice/human")).map(_.recipients), presence("alice/human"),
        world.entry(Root).map(_.peopleOnline)).tupled
      _ = assertEquals(shown, (Vector(RecipientOutlook("alice/human", Outlook.Present)), Presence.Online, 1))
      // The tab closes; no time passes.
      _ <- tab._2
      gone <- (world.post(Bob, "pi:b1", "after the tab", to = Vector("alice/human")).map(_.recipients), presence("alice/human"),
        world.entry(Root).map(_.peopleOnline)).tupled
      _ = assertEquals(gone, (Vector(RecipientOutlook("alice/human", Outlook.Away)), Presence.Away, 0))
    } yield ()
  }

  check("a pull's activity (R34) and a person's report touch only their own rows; the absence sweep measures from the last sight (R22), which a withdrawal keeps") { live =>
    import live.*
    for {
      _ <- world.join(AlicePerson)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.pull(Bob, "pi:b1", after = 0, activity = Activity.IdleBudgetSpent)
      bobBefore <- world.participant(Root, "bob/reviewer")
      tab <- socket(AlicePerson).allocated
      _ <- world.time.advance(1.day)
      _ <- tab._1.receive(ping(Some(MainRoom)))
      _ <- world.time.advance(1.day)
      _ <- tab._1.receive(ping(None))
      bobAfter <- world.participant(Root, "bob/reviewer")
      _ = assertEquals((bobAfter.participant.activity, bobAfter.participant.lastSeenAt, bobAfter.participant.reportedAt),
        (Activity.IdleBudgetSpent, bobBefore.participant.lastSeenAt, None))
      _ <- world.pull(Bob, "pi:b1", after = 0, activity = Activity.Busy)
      alice <- world.participant(Root, "alice/human")
      _ = assertEquals((alice.participant.activity, alice.participant.lastSeenAt, alice.participant.reportedAt), (Activity.Unknown, Some(Start.plusSeconds(86400)), None))
      // One retention after the last sight (one day after the join), not after the withdrawal, the person is absent.
      _ <- world.time.advance(RetentionDays.days - 1.day)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      _ <- world.service.sweep
      kept <- presence("alice/human")
      _ = assertEquals(kept, Presence.Away)
      _ <- world.time.advance(1.milli)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      _ <- world.service.sweep
      swept <- presence("alice/human")
      _ = assertEquals(swept, Presence.Left)
    } yield ()
  }

  check("a report that is never withdrawn ends with the presence window") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    alice <- socket(AlicePerson).allocated.map(_._1)
    _ <- alice.receive(ping(Some(MainRoom)))
    _ <- world.time.advance(PresenceWindow)
    inside <- presence("alice/human")
    _ = assertEquals(inside, Presence.Online)
    _ <- world.time.advance(1.milli)
    outside <- presence("alice/human")
    _ = assertEquals(outside, Presence.Away)
  } yield () }

  check("a session that ends between the socket's check and its read of the rooms closes the socket as signed out (4401), not as an outage") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    ended = new java.util.concurrent.atomic.AtomicBoolean(false)
    // The caller as the store's transaction reads it: unauthorized once the session has ended.
    caller = AlicePerson.copy(check = (admitted, _) => if (ended.get) throw Fault.unauthorized else admitted)
    socket <- registered(caller).allocated.map(_._1)
    entered <- Deferred[IO, Unit]
    release <- Deferred[IO, Unit]
    _ <- gate.set(Some(new Gate(entered, release)))
    taking <- socket.take.start
    _ <- entered.get
    _ = ended.set(true)
    _ <- release.complete(())
    first <- taking.joinWithNever
    _ = assertEquals(closed(first.toVector), Vector(LiveHub.SignedOut))
  } yield () }

  check("an unavailable credential check is an outage, both before the room read and in its transaction") { live =>
    import live.*
    val outage = Fault(FaultCode.Unavailable, "unavailable synthetic directory", None, None)
    val caller = AlicePerson.copy(check = (_, _) => throw outage)
    (hub.register(BobPerson, IO.raiseError(outage)), registered(caller)).tupled.use { (before, during) => for {
      first <- drain(before.getOrElse(fail("the socket was refused")))
      second <- drain(during)
      _ = assertEquals((closed(first), closed(second)), (Vector(LiveHub.TryLater), Vector(LiveHub.TryLater)))
      logged <- lines.get
      _ = assertEquals(logged.size, 2)
      _ = assert(!logged.exists(_.contains(outage.message)))
    } yield () }
  }

  check("an ended session's close wins over a close for another reason that is not yet written") { live => import live.*; for {
    _ <- world.join(AlicePerson)
    earlier <- socket(AlicePerson).allocated.map(_._1)
    _ <- earlier.close(LiveHub.TryLater)
    _ <- hub.endSession(AlicePerson.credentialId)
    frames <- drain(earlier)
    _ = assertEquals(closed(frames), Vector(LiveHub.SignedOut))
    // And once decided, no later close replaces it.
    other <- socket(AlicePerson).allocated.map(_._1)
    _ <- hub.endSession(AlicePerson.credentialId)
    _ <- other.close(LiveHub.TryLater)
    otherFrames <- drain(other)
    _ = assertEquals(closed(otherFrames), Vector(LiveHub.SignedOut))
  } yield () }
}

final class MemoryLiveSuite extends LiveContract(MemoryAdapter)
final class PostgresLiveSuite extends LiveContract(PostgresAdapter)
final class BatchingLiveSuite extends LiveContract(BatchingAdapter)
final class ClickHouseLiveSuite extends LiveContract(blabber.support.ClickHouseAdapter)
