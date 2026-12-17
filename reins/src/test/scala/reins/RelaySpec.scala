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
  def presence(session: String): Presence = Presence("workstation", project, "Example", session, "Analyse", false, None, true, true, "0")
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
        swapped <- relay.receive(agent, Publish(presence("another"))).either
        _ <- relay.receive(browser, ask)
        replay <- relay.receive(browser, ask).either
        sent <- relay.next(agent)
        ticket = sent.get.asInstanceOf[Dispatch].ticket
        forged <- relay.receive(other, Finish(ticket, Result.Page(Nil, None))).either
        _ <- relay.receive(agent, Finish(ticket, Result.Refused(Failure.Conflict)))
        got <- relay.next(browser)
        _ <- ZIO.succeed {
          assert(List(fake, wrong, swapped, replay, forged).forall(_ == Left(Failure.Invalid)))
          assert(got.contains(Reply(1, Result.Refused(Failure.Conflict))))
        }
      } yield ()
    }
    "withdraw an undispatched prompt when a browser leaves or a capability is revoked" in { (relay: Relay[IO]) =>
      val owner = Owner("one")
      for {
        agent <- relay.open(owner, Side.Bridge)
        _ <- relay.receive(agent, Publish(presence("s")))
        gone <- relay.open(owner, Side.Browser)
        send = Call(1, Target.Session(agent.id), prompt)
        _ <- relay.receive(gone, send)
        _ <- relay.close(gone)
        browser <- relay.open(owner, Side.Browser)
        _ <- relay.receive(browser, send)
        _ <- relay.receive(agent, Publish(presence("s").copy(prompts = false)))
        refused <- relay.next(browser)
        _ <- relay.receive(browser, ask.copy(id = 2))
        delivered <- relay.next(agent)
        _ <- ZIO.succeed {
          assert(refused.contains(Reply(1, Result.Refused(Failure.Offline))))
          assert(delivered.get.asInstanceOf[Dispatch].command == list)
        }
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
