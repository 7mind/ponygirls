package reins

import distage.ModuleDef
import distage.plugins.PluginConfig
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.Spec2
import reins.api.*
import reins.api.ClientFrame.*
import reins.api.ServerFrame.*
import zio.{IO, ZIO}

private[reins] object Examples {
  val project = "a" * 64
  val Time = "2026-03-04T00:02:00.000Z"
  def presence(session: String): Presence =
    Presence("workstation", "ada", "~/src/example", project, "Example", session, "Analyse", "Analyse the first result", Some(Time), false, Some(Time), true, true, "0")
  def said(text: String): Entry = Entry(Time, EntryKind.Assistant, "", text, false, false)
  val list = Command.ListInbox(pendingOnly = true, 0)
  val prompt = Command.Prompt("Check the first result")
  val ask = Call(1, Target.Project(project), list)
}

// Run the same conversation against the relay and a pair of HTTP-upgraded sockets.
private[reins] trait Client {
  def send(frame: ClientFrame): IO[Throwable, Unit]
  def read: IO[Throwable, ServerFrame]
  def close: IO[Throwable, Unit]
}
private[reins] trait Scene {
  def browser: IO[Throwable, Client]
  def bridge: IO[Throwable, Client]
}

trait SceneFactory {
  def start: ZIO[zio.Scope, Throwable, Scene]
}

abstract class Conversations extends Spec2[IO] {
  import Examples.*
  private def check(factory: SceneFactory)(test: Scene => IO[Throwable, Unit]): IO[Throwable, Unit] =
    ZIO.scoped(factory.start.flatMap(test)).timeoutFail(new AssertionError("no response from Reins"))(zio.Duration.fromSeconds(10))

  "A live project" should {
    "route a prompt only to its selected connection and return the bridge receipt to the sender" in { (factory: SceneFactory) =>
      check(factory) { s => for {
        browser <- s.browser
        zero <- browser.read
        _ <- ZIO.succeed(assert(zero == Roster(Nil)))
        a <- s.bridge
        b <- s.bridge
        _ <- a.send(Publish(presence("a")))
        _ <- browser.read
        _ <- b.send(Publish(presence("b")))
        both <- browser.read
        sessions = both.asInstanceOf[Roster].sessions
        _ <- ZIO.succeed(assert(sessions.map(_.presence.sessionId).toSet == Set("a", "b")))
        target = sessions.find(_.presence.sessionId == "b").get.route
        _ <- browser.send(Call(1, Target.Session(target), prompt))
        call <- b.read.map(_.asInstanceOf[Dispatch])
        _ <- ZIO.succeed(assert(call.command == prompt))
        _ <- b.send(Finish(call.ticket, Result.Submitted(true)))
        ack <- browser.read
        _ <- ZIO.succeed(assert(ack == Reply(1, Result.Submitted(true))))
        _ <- b.close
        one <- browser.read
        _ <- ZIO.succeed(assert(one.asInstanceOf[Roster].sessions.map(_.presence.sessionId) == List("a")))
        _ <- browser.send(Call(2, Target.Session(target), prompt))
        stale <- browser.read
        _ <- ZIO.succeed(assert(stale == Reply(2, Result.Refused(Failure.Offline))))
        _ <- browser.send(ask.copy(id = 3))
        inbox <- a.read.map(_.asInstanceOf[Dispatch])
        _ <- ZIO.succeed(assert(inbox.command == list))
        _ <- a.send(Finish(inbox.ticket, Result.Page(Nil, None)))
        page <- browser.read
        _ <- ZIO.succeed(assert(page == Reply(3, Result.Page(Nil, None))))
      } yield () }
    }

    "give a name to the one session it is sent to, whatever that session shares, and to no project" in { (factory: SceneFactory) =>
      check(factory) { s => for {
        browser <- s.browser
        _ <- browser.read
        a <- s.bridge
        b <- s.bridge
        _ <- a.send(Publish(presence("a")))
        _ <- browser.read
        // The other session of the project takes no prompts.
        _ <- b.send(Publish(presence("b").copy(prompts = false)))
        both <- browser.read
        target = both.asInstanceOf[Roster].sessions.find(_.presence.sessionId == "b").get.route
        rename = Command.Rename("importer")
        _ <- browser.send(Call(1, Target.Session(target), rename))
        call <- b.read.map(_.asInstanceOf[Dispatch])
        _ <- b.send(Finish(call.ticket, Result.Renamed("importer")))
        named <- browser.read
        // Sent to the project, either of its bridges could take the name: it is sent to neither.
        _ <- browser.send(Call(2, Target.Project(project), rename))
        unsent <- browser.read
        _ <- ZIO.succeed {
          assert(call.command == rename)
          assert(named == Reply(1, Result.Renamed("importer")))
          assert(unsent == Reply(2, Result.Refused(Failure.Offline)))
        }
      } yield () }
    }

    "report an interrupted write as uncertain and remove the last disconnected project" in { (factory: SceneFactory) =>
      check(factory) { s => for {
        browser <- s.browser
        _ <- browser.read
        a <- s.bridge
        _ <- a.send(Publish(presence("agent")))
        _ <- browser.read
        edit = Command.UpdateItem("Q12", 4, Change.Answer("Only the draft"))
        _ <- browser.send(ask.copy(command = edit))
        sent <- a.read
        _ <- ZIO.succeed(assert(sent.asInstanceOf[Dispatch].command == edit))
        _ <- a.close
        first <- browser.read
        second <- browser.read
        _ <- ZIO.succeed(assert(Set(first, second) == Set(Reply(1, Result.Refused(Failure.Uncertain)), Roster(Nil))))
        _ <- browser.send(ask.copy(id = 2))
        empty <- browser.read
        _ <- ZIO.succeed(assert(empty == Reply(2, Result.Refused(Failure.Offline))))
      } yield () }
    }

    "give a reader the tail its bridge sent and what follows, and keep nothing of a bridge that left" in { (factory: SceneFactory) =>
      check(factory) { s => for {
        browser <- s.browser
        _ <- browser.read
        a <- s.bridge
        _ <- a.send(Publish(presence("agent")))
        first <- browser.read.map(_.asInstanceOf[Roster].sessions.head)
        _ <- browser.send(Watch(Some(first.route)))
        unsent <- browser.read
        _ <- a.send(ClientFrame.Transcript(reset = true, List(said("one"), said("two"))))
        held <- browser.read
        _ <- a.send(ClientFrame.Transcript(reset = false, List(said("three"))))
        more <- browser.read
        _ <- a.send(ClientFrame.Transcript(reset = true, List(said("another branch"))))
        replaced <- browser.read
        // A reader that comes later is sent what the server kept.
        _ <- browser.send(Watch(None))
        _ <- browser.send(Watch(Some(first.route)))
        kept <- browser.read
        _ <- ZIO.succeed {
          assert(unsent == ServerFrame.Transcript(first.route, reset = true, Nil))
          assert(held == ServerFrame.Transcript(first.route, reset = true, List(said("one"), said("two"))))
          assert(more == ServerFrame.Transcript(first.route, reset = false, List(said("three"))))
          assert(replaced == ServerFrame.Transcript(first.route, reset = true, List(said("another branch"))))
          assert(kept == replaced)
        }
        _ <- a.close
        gone <- browser.read
        _ <- ZIO.succeed(assert(gone == Roster(Nil)))
        // The same session returns on another route. Nothing of the earlier connection is there to read.
        b <- s.bridge
        _ <- b.send(Publish(presence("agent")))
        second <- browser.read.map(_.asInstanceOf[Roster].sessions.head)
        _ <- ZIO.succeed(assert(second.route != first.route))
        _ <- browser.send(Watch(Some(first.route)))
        _ <- browser.send(Watch(Some(second.route)))
        nothing <- browser.read
        _ <- b.send(ClientFrame.Transcript(reset = true, List(said("sent again"))))
        again <- browser.read
        _ <- ZIO.succeed {
          assert(nothing == ServerFrame.Transcript(second.route, reset = true, Nil))
          assert(again == ServerFrame.Transcript(second.route, reset = true, List(said("sent again"))))
        }
      } yield () }
    }
  }
}

trait RelayEnv extends Spec2[IO] {
  override protected def config: TestConfig = super.config.copy(pluginConfig = PluginConfig.const(List(RelayPlugin)))
}

final class DirectConversations extends Conversations with RelayEnv {
  override protected def config: TestConfig = super.config.copy(moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
    make[SceneFactory].from[Direct]
  })
}

final class Direct(relay: Relay[IO]) extends SceneFactory {
  def start: ZIO[zio.Scope, Throwable, Scene] = ZIO.succeed(new Scene {
    def browser = connect(Side.Browser)
    def bridge = connect(Side.Bridge)
    private def connect(side: Side) = relay.open(Owner("me"), side).mapError(e => new IllegalStateException(e.toString)).map { peer =>
      new Client {
        def send(frame: ClientFrame) = relay.receive(peer, frame).mapError(e => new IllegalStateException(e.toString))
        def read = relay.next(peer).someOrFail(new IllegalStateException("disconnected"))
        def close = relay.close(peer)
      }
    }
  })
}

final class RelaySpec extends Spec2[IO] with RelayEnv {
  import Examples.*

  "The relay" should {
    "keep owners separate even with known routes, equal project keys and equal request numbers" in { (relay: Relay[IO]) =>
      for {
        agent <- relay.open(Owner("one"), Side.Bridge)
        _ <- relay.receive(agent, Publish(presence("agent")))
        other <- relay.open(Owner("two"), Side.Browser)
        roster <- relay.next(other)
        _ <- relay.receive(other, ask)
        read <- relay.next(other)
        _ <- relay.receive(other, Call(2, Target.Session(agent.id), prompt))
        write <- relay.next(other)
        _ <- ZIO.succeed {
          assert(roster.contains(Roster(Nil)))
          assert(read.contains(Reply(1, Result.Refused(Failure.Offline))))
          assert(write.contains(Reply(2, Result.Refused(Failure.Offline))))
        }
      } yield ()
    }
    "refuse role confusion, replays, route reassignment and replies from a different bridge" in { (relay: Relay[IO]) =>
      val owner = Owner("one")
      for {
        agent <- relay.open(owner, Side.Bridge)
        other <- relay.open(owner, Side.Bridge)
        browser <- relay.open(owner, Side.Browser)
        _ <- relay.receive(agent, Publish(presence("first")))
        fake <- relay.receive(browser, Publish(presence("fake"))).either
        wrong <- relay.receive(other, ask).either
        // A host's token is not a reader: a bridge cannot watch another session, nor a browser write a tail.
        peeking <- relay.receive(other, Watch(Some(agent.id))).either
        planted <- relay.receive(browser, ClientFrame.Transcript(reset = true, Nil)).either
        swapped <- relay.receive(agent, Publish(presence("another"))).either
        _ <- relay.receive(browser, ask)
        replay <- relay.receive(browser, ask).either
        sent <- relay.next(agent)
        ticket = sent.get.asInstanceOf[Dispatch].ticket
        forged <- relay.receive(other, Finish(ticket, Result.Page(Nil, None))).either
        _ <- relay.receive(agent, Finish(ticket, Result.Refused(Failure.Conflict)))
        got <- relay.next(browser)
        _ <- ZIO.succeed {
          assert(List(fake, wrong, peeking, planted, swapped, replay, forged).forall(_ == Left(Failure.Invalid)))
          assert(got.contains(Reply(1, Result.Refused(Failure.Conflict))))
        }
      } yield ()
    }
    "withdraw an undispatched prompt when a browser leaves or prompts are revoked, and keep a name that waits" in { (relay: Relay[IO]) =>
      val owner = Owner("one")
      val rename = Command.Rename("kept")
      for {
        agent <- relay.open(owner, Side.Bridge)
        _ <- relay.receive(agent, Publish(presence("s")))
        gone <- relay.open(owner, Side.Browser)
        send = Call(1, Target.Session(agent.id), prompt)
        _ <- relay.receive(gone, send)
        _ <- relay.close(gone)
        browser <- relay.open(owner, Side.Browser)
        _ <- relay.receive(browser, send)
        _ <- relay.receive(browser, Call(2, Target.Session(agent.id), rename))
        _ <- relay.receive(agent, Publish(presence("s").copy(prompts = false)))
        refused <- relay.next(browser)
        _ <- relay.receive(browser, ask.copy(id = 3))
        named <- relay.next(agent)
        // Checked before anything more is awaited: without the name nothing more would come.
        _ <- ZIO.succeed {
          assert(refused.contains(Reply(1, Result.Refused(Failure.Offline))))
          assert(named.get.asInstanceOf[Dispatch].command == rename)
        }
        delivered <- relay.next(agent)
        _ <- ZIO.succeed(assert(delivered.get.asInstanceOf[Dispatch].command == list))
      } yield ()
    }
    "wake a blocked consumer on disconnect and never revive an old handle" in { (relay: Relay[IO]) =>
      for {
        agent <- relay.open(Owner("here"), Side.Bridge)
        waiter <- relay.next(agent).fork
        _ <- relay.close(agent)
        closed <- waiter.join.timeoutFail(new AssertionError("blocked writer"))(zio.Duration.fromSeconds(3))
        _ <- relay.open(Owner("here"), Side.Bridge)
        revived <- relay.receive(agent, Publish(presence("gone"))).either
        _ <- ZIO.succeed(assert(closed.isEmpty && revived == Left(Failure.Invalid)))
      } yield ()
    }
    "show a tail to its owner's readers only, and hold one only for a session that is listed" in { (relay: Relay[IO]) =>
      val owner = Owner("one")
      for {
        agent <- relay.open(owner, Side.Bridge)
        unannounced <- relay.receive(agent, ClientFrame.Transcript(reset = true, List(said("early")))).either
        _ <- relay.receive(agent, Publish(presence("s")))
        _ <- relay.receive(agent, ClientFrame.Transcript(reset = true, List(said("private"))))
        stranger <- relay.open(Owner("two"), Side.Browser)
        _ <- relay.next(stranger)
        _ <- relay.receive(stranger, Watch(Some(agent.id)))
        _ <- relay.receive(stranger, ask)
        answer <- relay.next(stranger)
        // With its own answer read, the other account has nothing more to read: not the tail it asked to watch.
        leaked <- relay.next(stranger).timeout(zio.Duration.fromMillis(300))
        reader <- relay.open(owner, Side.Browser)
        _ <- relay.next(reader)
        _ <- relay.receive(reader, Watch(Some(agent.id)))
        shown <- relay.next(reader)
        _ <- ZIO.succeed {
          assert(unannounced == Left(Failure.Invalid))
          assert(answer.contains(Reply(1, Result.Refused(Failure.Offline))))
          assert(leaked.isEmpty)
          assert(shown.contains(ServerFrame.Transcript(agent.id, reset = true, List(said("private")))))
        }
      } yield ()
    }
    "bound a tail by entries and by size, restart a reader the tail left behind, and take a whole tail in one frame" in { () => ZIO.succeed {
      def entries(from: Int, count: Int, text: Int): List[Entry] = (from until from + count).toList.map(n => said(f"$n%06d" + "x" * (text - 6)))
      // What a browser is sent of the tail until it has nothing more to read, and the room after that.
      def sent(room: Room, id: String): (List[ServerFrame.Transcript], Room) = Iterator.unfold(room)(r => r.take(id) match {
        case (Some(frame: ServerFrame.Transcript), next) => Some((frame, next) -> next)
        case _ => None
      }).toList.unzip match { case (frames, rooms) => (frames, rooms.lastOption.getOrElse(room)) }
      val open = Room.Empty.open("pi", Side.Bridge).flatMap(_.open("user", Side.Browser))
        .flatMap(_.receive("pi", Publish(presence("agent")), 0L)).map(_.take("user")._2).toOption.get
      def send(room: Room, reset: Boolean, lines: List[Entry]): Room = room.receive("pi", ClientFrame.Transcript(reset, lines), 0L).toOption.get
      def watch(room: Room, id: String): Room = room.receive(id, Watch(Some("pi")), 0L).toOption.get
      // A session that has sent nothing reads as an empty tail, once.
      val (nothing, idle) = sent(watch(open, "user"), "user")
      assert(nothing == List(ServerFrame.Transcript("pi", reset = true, Nil)) && !idle.ready("user"))
      val (start, caught) = sent(watch(send(open, reset = true, entries(0, 10, 100)), "user"), "user")
      assert(start == List(ServerFrame.Transcript("pi", reset = true, entries(0, 10, 100))) && !caught.ready("user"))

      // More entries than a tail holds arrive while the reader is away: it gets the kept ones at once, as a restart.
      val (catchUp, level) = sent(send(caught, reset = false, entries(10, Room.MaxTailEntries + 50, 100)), "user")
      val kept = entries(60, Room.MaxTailEntries, 100)
      assert(catchUp == List(ServerFrame.Transcript("pi", reset = true, kept)))
      // A reader that keeps up is sent the new entries only.
      val (next, _) = sent(send(level, reset = false, entries(1000, 3, 100)), "user")
      assert(next == List(ServerFrame.Transcript("pi", reset = false, entries(1000, 3, 100))))
      // So is a reader that stopped exactly where the kept entries now begin: nothing between is missing.
      val (edge, _) = sent(send(level, reset = false, entries(1000, Room.MaxTailEntries, 100)), "user")
      assert(edge == List(ServerFrame.Transcript("pi", reset = false, entries(1000, Room.MaxTailEntries, 100))))
      // Each reader has its own place: one that starts now gets all that is kept, the other only what is new.
      val both = send(watch(level.open("late", Side.Browser).map(_.take("late")._2).toOption.get, "late"), reset = false, entries(2000, 1, 100))
      assert(sent(both, "user")._1 == List(ServerFrame.Transcript("pi", reset = false, entries(2000, 1, 100))))
      assert(sent(both, "late")._1 == List(ServerFrame.Transcript("pi", reset = true, kept.drop(1) ++ entries(2000, 1, 100))))

      // Large entries are dropped oldest first once the size bound is passed.
      val large = entries(0, 100, Room.MaxEntryText)
      val held = sent(send(level, reset = true, large), "user")._1.flatMap(_.entries)
      assert(held == large.takeRight(held.size) && held.size < large.size)
      assert(held.map(_.text.length).sum <= Room.MaxTailSize && (held.size + 1) * Room.MaxEntryText > Room.MaxTailSize)
      // A whole tail is one frame in both directions, so its largest forms have to pass: every character three
      // bytes long on the way in, where the frame is measured in bytes; every character an escape on the way out,
      // where the browser counts characters.
      def full(char: String): List[Entry] = List.fill(Room.MaxTailEntries)(said(char * (Room.MaxTailSize / Room.MaxTailEntries - Time.length)))
      val wide = Wire.encode(ClientFrame.codecJson, ClientFrame.Transcript(reset = true, full("語")))
      assert(wide.getBytes("UTF-8").length < Wire.FrameBytes && Wire.decode(ClientFrame.codecJson, wide) == Right(ClientFrame.Transcript(reset = true, full("語"))))
      val escaped = sent(send(level, reset = true, full("\"")), "user")._1
      assert(escaped == List(ServerFrame.Transcript("pi", reset = true, full("\""))) && Wire.encode(ServerFrame.codecJson, escaped.head).length < Wire.FrameBytes)
      // An entry over a limit is a protocol fault of the bridge, not something to cut silently. So is a control
      // character: tab and line feed are text, the rest is what a bridge removes.
      assert(level.receive("pi", ClientFrame.Transcript(reset = false, List(said("a\tb\nc"))), 0L).isRight)
      for (over <- List(said("x" * (Room.MaxEntryText + 1)), said("x").copy(label = "l" * 129), said("x").copy(at = "t" * 65),
        said("bell \u0007"), said("csi \u009b"), said("x").copy(label = "del \u007f"))) {
        assert(level.receive("pi", ClientFrame.Transcript(reset = false, List(over)), 0L) == Left(Failure.Invalid))
      }
      assert(level.receive("user", Watch(Some("r" * 65)), 0L) == Left(Failure.Invalid))
    }}
    "list a session only with one-line facts within their bounds" in { () => ZIO.succeed {
      val open = Room.Empty.open("pi", Side.Bridge).toOption.get
      def listed(p: Presence): Boolean = open.receive("pi", Publish(p), 0L).isRight
      val p = presence("agent")
      // A session that knows none of them says so with empty text.
      assert(listed(p) && listed(p.copy(user = "", cwd = "", name = "", firstMessage = "", startedAt = None, since = None)))
      for (bad <- List(p.copy(cwd = "~/a\nb"), p.copy(firstMessage = "one\ttwo"), p.copy(name = "bell \u0007"), p.copy(project = "csi \u009b"),
        p.copy(name = "first\u2028second"), p.copy(host = "node\n7"), p.copy(startedAt = Some("a\nb")), p.copy(since = Some("a\tb")),
        p.copy(user = "u" * 257), p.copy(cwd = "/" + "d" * 1024), p.copy(firstMessage = "m" * 257), p.copy(startedAt = Some("t" * 65)), p.copy(since = Some("t" * 65)))) {
        assert(!listed(bad))
      }
    }}
    "expire only at the deadline, never queue a timed-out request or reuse its reply" in { () => ZIO.succeed {
      assert(Room.ReplyDeadline.toSeconds == 30)
      val initial = Room.Empty.open("pi", Side.Bridge).flatMap(_.open("user", Side.Browser))
        .flatMap(_.receive("pi", Publish(presence("agent")), 0L)).flatMap(_.receive("user", ask, 0L)).toOption.get
      val deadline = Room.ReplyDeadline.toNanos
      val (sent, inFlight) = initial.expire(deadline - 1).take("pi")
      assert(sent.nonEmpty && initial.expire(deadline).take("pi")._1.isEmpty)
      val (response, timedOut) = inFlight.expire(deadline).take("user")
      assert(response.contains(Reply(1, Result.Refused(Failure.Uncertain))))
      val later = timedOut.receive("user", ask.copy(id = 2), deadline).toOption.get
      val (newDispatch, waiting) = later.take("pi")
      val ticket = sent.get.asInstanceOf[Dispatch].ticket
      assert(ticket != newDispatch.get.asInstanceOf[Dispatch].ticket)
      assert(waiting.receive("pi", Finish(ticket, Result.Page(Nil, None)), deadline) == Right(waiting))
    }}
  }
}
