package blabber.storage

import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{IO, Ref}
import cats.effect.std.Queue
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What [[ChatStore.pull]] promises, sentence by sentence, written once and run through the port alone on the in-memory
  * store, on PostgreSQL and on a store that reads the answer in one state and writes the acknowledgement later, with
  * those of other pulls ([[BatchingPullStore]]): the answer, the judgement of the caller, the acknowledgement and when
  * it is recorded, pulls of one participant at the same time, pulls beside posts, and what is left of a pull that the
  * store itself failed. What only a store that writes later can show is in [[BatchingPullSuite]]; what only
  * PostgreSQL's locks can show is in [[PostgresSemanticsSuite]]. */
/** What the cases of a pull do through the port alone: participants, messages, a pull of a participant's session, and
  * what a later unit of work reads of a participant. */
trait PullFixture extends ChatSuite {
  protected val Everything: Reader = Reader("root", anyRoom = true, othersDirect = true)
  protected def agent(store: ChatStore, owner: String, session: String, nick: String, accept: Accept = Accept.Room): IO[Participant] = store.transaction { t =>
    val found = t.lockOrCreateRoom(MainRoom, RetentionDays, owner, Start)
    t.insertParticipant(NewParticipant(found.id, owner, nick, ParticipantKind.Agent, "", Some(agentOf(session)), Some(session), "", accept, found.lastSeq, Some(Start), Start))
  }
  /** One message of `sender` at the head its unit finds under the room's exclusion, to the room or to `to`; its sequence. */
  protected def post(store: ChatStore, sender: Participant, body: String, to: Vector[Participant] = Vector.empty): IO[Int] = store.transaction { t =>
    val found = t.lockRoom(sender.room).getOrElse(fail("the room is absent"))
    val message = Message(found.id, found.lastSeq + 1, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None,
      to.map(p => Recipient(p.id, p.owner, p.handle.text)), body, None, Start)
    t.appendMessage(message, Some("request-" + message.seq), Vector.empty)
    message.seq
  }
  /** A judgement that admits every caller. */
  protected val admitted: CallerStanding => Unit = _ => ()
  protected def asked(of: Participant, after: Int, limit: Int = 50, at: Instant = Start, activity: Option[Activity] = None): SessionPull =
    SessionPull(of.room, of.owner, of.sessionKey.getOrElse(fail("a participant without a session key")), after, limit, at, activity)
  protected def pull(store: ChatStore, of: Participant, after: Int, limit: Int = 50, at: Instant = Start, activity: Option[Activity] = None): IO[Option[Pending]] =
    store.pull(asked(of, after, limit, at, activity), admitted)
  /** What a unit of work that begins now reads of the participant: its acknowledged sequence, its sight, its activity
    * and whether it is active. */
  protected def recorded(store: ChatStore, id: Long): IO[(Int, Option[Instant], Activity, Boolean)] =
    store.read(_.participants(MainRoom).find(_.id == id).map(p => (p.ackedSeq, p.lastSeenAt, p.activity, p.active)).getOrElse(fail("the participant is absent")))
}

abstract class ChatPullContract(adapter: StoreAdapter) extends PullFixture {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = adapter.bound
  private def check(name: String)(body: ChatStore => IO[Unit]): Unit = test(s"$name [${adapter.label}]") { run(adapter.store.use(body)) }
  /** A case over a store that fails where the case says: the store the pulls go to, and the failing store. */
  private def failing(name: String)(body: (ChatStore, FailingChatStore) => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") { run(adapter.around(new FailingChatStore(_)).use(body.tupled)) }
  /** The outcomes of pulls that ran at once: those that took effect, and how many the store refused for another writer
    * (a store that cannot order two pulls of one participant may). Any other failure fails the case. */
  private def raced[A](pulls: List[IO[A]]): IO[(List[A], Int)] = pulls.parTraverse(_.attempt).map { outcomes =>
    val refused = outcomes.collect { case Left(error) if StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) => error }
    assertEquals(outcomes.collect { case Left(error) if !refused.contains(error) => error.getClass.getName }, Nil)
    (outcomes.collect { case Right(value) => value }, refused.size)
  }

  check("a pull answers the head of the room and, of the messages above its cursor that its participant is to get, the newest up to its limit, oldest first, with the number the limit left out") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    carol <- agent(store, "carol", "pi:c1", "worker")
    own <- agent(store, "alice", "pi:a2", "own", accept = Accept.Own)
    _ <- post(store, alice, "one")
    _ <- post(store, alice, "to carol", Vector(carol))
    _ <- post(store, bob, "bob's own")
    _ <- post(store, alice, "four")
    _ <- post(store, alice, "to bob", Vector(bob))
    _ <- post(store, carol, "six")
    // The newest message is not for Bob: the head passes it.
    _ <- post(store, alice, "to carol again", Vector(carol))
    all <- pull(store, bob, after = 0)
    _ = assertEquals(all.map(p => (p.head, p.messages.map(m => (m.seq, m.body, m.to.map(_.handle))), p.omitted)),
      Some((7, Vector((1, "one", Vector.empty), (4, "four", Vector.empty), (5, "to bob", Vector("bob/reviewer")), (6, "six", Vector.empty)), 0)))
    newest <- pull(store, bob, after = 0, limit = 2)
    _ = assertEquals(newest.map(p => (p.head, p.messages.map(_.seq), p.omitted)), Some((7, Vector(5, 6), 2)))
    above <- pull(store, bob, after = 4)
    exact <- pull(store, bob, after = 4, limit = 2)
    _ = assertEquals((above.map(p => (p.messages.map(_.seq), p.omitted)), exact.map(p => (p.messages.map(_.seq), p.omitted))), (Some((Vector(5, 6), 0)), Some((Vector(5, 6), 0))))
    none <- pull(store, bob, after = 6)
    beyond <- pull(store, bob, after = 100)
    _ = assertEquals((none.map(p => (p.head, p.messages, p.omitted)), beyond.map(p => (p.head, p.messages, p.omitted))), (Some((7, Vector.empty, 0)), Some((7, Vector.empty, 0))))
    // A participant that accepts its own account alone gets that account's messages and no other's.
    owned <- pull(store, own, after = 0)
    _ = assertEquals(owned.map(p => (p.head, p.messages.map(_.seq))), Some((7, Vector(1, 4))))
  } yield () }

  check("a pull far behind its room, with a limit below what lies above its cursor: of forty messages it answers the newest up to its limit, oldest first, and counts every other one that its participant is to get and none that it is not: not its own, not those addressed to another, and for a session that accepts its own account alone none of another account") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    carol <- agent(store, "carol", "pi:c1", "worker")
    own <- agent(store, "alice", "pi:a2", "own", accept = Accept.Own)
    // Five kinds in turn, eight times: alice to the room, alice to carol, bob to the room, carol to the room, alice to bob.
    _ <- (1 to 40).toList.traverse_ { n => (n % 5) match {
      case 1 => post(store, alice, s"to the room $n")
      case 2 => post(store, alice, s"to carol $n", Vector(carol))
      case 3 => post(store, bob, s"bob's own $n")
      case 4 => post(store, carol, s"carol's own $n")
      case _ => post(store, alice, s"to bob $n", Vector(bob))
    } }
    // For Bob: alice's and carol's to the room and alice's to him, 24 of the 40; above his cursor 23, of which the limit leaves 20 out.
    reviewer <- pull(store, bob, after = 2, limit = 3)
    // For Carol: alice's and bob's to the room and alice's to her; above her cursor 18, of which the limit leaves 13 out.
    worker <- pull(store, carol, after = 10, limit = 5)
    // For the session that accepts its own account alone: alice's to the room, eight, sent by her other session.
    owned <- pull(store, own, after = 0, limit = 3)
    // The same windows without a limit below them: every message counted is one that would be delivered.
    whole <- (pull(store, bob, after = 2, limit = 40), pull(store, carol, after = 10, limit = 40), pull(store, own, after = 0, limit = 40)).tupled
    _ = assertEquals((reviewer.map(p => (p.head, p.messages.map(_.seq), p.omitted)), worker.map(p => (p.head, p.messages.map(_.seq), p.omitted)), owned.map(p => (p.head, p.messages.map(_.seq), p.omitted))),
      (Some((40, Vector(36, 39, 40), 20)), Some((40, Vector(32, 33, 36, 37, 38), 13)), Some((40, Vector(26, 31, 36), 5))))
    _ = assertEquals((whole._1.map(p => (p.messages.size, p.omitted)), whole._2.map(p => (p.messages.size, p.omitted)), whole._3.map(p => (p.messages.size, p.omitted))),
      (Some((23, 0)), Some((18, 0)), Some((8, 0))))
  } yield () }

  check("a pull acknowledges the smaller of its cursor and the answer's head, never backwards, with its sight and the activity where it gives one; once it has answered, every unit of work reads that: the roster, the room list, the absence sweep, a returning session") { store =>
    def roster(id: Long): IO[Option[(Int, Option[Instant], Activity)]] =
      store.read(_.roster(MainRoom, Everything).flatMap(_._2.find(_.id == id)).map(p => (p.ackedSeq, p.lastSeenAt, p.activity)))
    val later = Start.plusSeconds(30)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- (1 to 4).toList.traverse_(n => post(store, alice, s"message $n"))
      _ <- pull(store, bob, after = 2, at = later, activity = Some(Activity.Busy))
      first <- roster(bob.id)
      // Of the two sessions one was seen after the start: the room list counts by the sight.
      online <- store.read(_.rooms(Everything, Start.plusSeconds(1), 1000).find(_.room.id == MainRoom).map(_.agentsOnline))
      _ = assertEquals((first, online), (Some((2, Some(later), Activity.Busy)), Some(1)))
      // A lower cursor at an earlier time without an activity: the sequence and the activity stay, the sight is the one written last.
      _ <- pull(store, bob, after = 1, at = Start.plusSeconds(10))
      back <- roster(bob.id)
      _ = assertEquals(back, Some((2, Some(Start.plusSeconds(10)), Activity.Busy)))
      // A cursor beyond the head acknowledges the head the answer gives.
      ahead <- pull(store, bob, after = 1000, at = later, activity = Some(Activity.Idle))
      bounded <- roster(bob.id)
      _ = assertEquals((ahead.map(_.head), bounded), (Some(4), Some((4, Some(later), Activity.Idle))))
      // The sweep of those not seen since a time between the two sights marks Alice alone.
      swept <- store.transaction { t => t.lockRoom(MainRoom); t.absent(MainRoom, Start.plusSeconds(20), later) }
      active <- store.read(_.participants(MainRoom).map(p => (p.handle.text, p.active)))
      returned <- store.transaction(_.reattach(bob.id, "reviewer", agentOf("pi:b1"), "", Accept.Room, None, later))
      _ = assertEquals((swept, active, returned.ackedSeq, returned.activity), (1, Vector(("alice/api", false), ("bob/reviewer", true)), 4, Activity.Idle))
    } yield ()
  }

  check("the caller is judged once in every pull, whatever the pull finds; a pull without an active participant answers nothing and records nothing; what the judgement throws fails the pull, and nothing of the pull exists") { store =>
    val refusal = Fault.unauthorized
    /** The outcome of a pull whose caller is judged by `judgement`, and how often the pull asked for the judgement. */
    def judged(pull: SessionPull, judgement: CallerStanding => Unit = admitted): IO[(Either[Throwable, Option[Int]], Int)] = IO(new AtomicInteger(0)).flatMap { calls =>
      store.pull(pull, standing => { calls.incrementAndGet(); judgement(standing) }).map(_.map(_.head)).attempt.map(_ -> calls.get)
    }
    def refused(pull: SessionPull): IO[(Either[Throwable, Option[Int]], Int)] = judged(pull, _ => throw refusal)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      gone <- agent(store, "carol", "pi:c1", "worker")
      _ <- post(store, alice, "one")
      _ <- store.transaction(_.leave(gone.id, Start))
      left <- recorded(store, gone.id)
      answered <- judged(asked(bob, after = 0))
      // No participant of that session, no such room, a participant that left: judged all the same, and nothing.
      nobody <- judged(asked(bob, after = 0).copy(sessionKey = "pi:nobody"))
      nowhere <- judged(asked(bob, after = 0).copy(room = "no-such-room"))
      departed <- judged(asked(gone, after = 1, at = Start.plusSeconds(60), activity = Some(Activity.Busy)))
      still <- recorded(store, gone.id)
      _ = assertEquals((answered, nobody, nowhere, departed, still), ((Right(Some(1)), 1), (Right(None), 1), (Right(None), 1), (Right(None), 1), left))
      // A judgement that throws: with a participant and without one the pull fails with what it threw.
      before <- recorded(store, bob.id)
      thrown <- refused(asked(bob, after = 1, at = Start.plusSeconds(60), activity = Some(Activity.Busy)))
      unknown <- refused(asked(bob, after = 0).copy(sessionKey = "pi:nobody"))
      after <- recorded(store, bob.id)
      _ = assertEquals((thrown, unknown, after), ((Left(refusal), 1), (Left(refusal), 1), before))
    } yield ()
  }

  check("pulls of one participant at the same time all take effect: each answers, the acknowledged sequence is the largest that any of them decided, the sight is one of theirs, and the activity that only one of them gives stands") { store =>
    val Pulls = 12
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- (1 to Pulls).toList.traverse_(n => post(store, alice, s"message $n"))
      // Each acknowledges a cursor of its own at a time of its own; the seventh alone reports an activity.
      (answers, refused) <- raced((1 to Pulls).toList.map(n =>
        pull(store, bob, after = n, at = Start.plusSeconds(n.toLong), activity = Option.when(n == 7)(Activity.BlockedOnUser)).map(n -> _)))
      _ = assertEquals(answers.size + refused, Pulls)
      _ = answers.foreach { (n, answer) => assertEquals(answer.map(p => (p.head, p.messages.map(_.seq), p.omitted)), Some((Pulls, (n + 1 to Pulls).toVector, 0)), s"the pull after $n") }
      took = answers.map(_._1)
      kept <- recorded(store, bob.id)
      _ = assertEquals((kept._1, kept._3, kept._4), (took.max, if (took.contains(7)) Activity.BlockedOnUser else Activity.Unknown, true))
      _ = assert(kept._2.exists(sight => took.exists(n => Start.plusSeconds(n.toLong) == sight)), s"a sight that no pull gave: ${kept._2}")
    } yield ()
  }

  check("a pull and an attach of its session at the same time take effect one after the other: the attach is given the pull's acknowledgement, or the pull answers by what its participant accepts after the attach") { store =>
    val Rounds = 20
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      outcomes <- (1 to Rounds).toList.traverse { n =>
        for {
          session <- agent(store, "bob", s"pi:b$n", s"reviewer-$n")
          first <- post(store, alice, s"first of round $n")
          _ <- post(store, alice, s"second of round $n")
          // The pull acknowledges the first message and is to get the second; the attach makes the session accept its
          // own account alone, and answers the acknowledged sequence it found, as an attach gives it for a cursor.
          (answer, cursor) <- (pull(store, session, after = first), store.transaction { t =>
            t.lockRoom(MainRoom)
            t.lockParticipants(Vector(session.id))
            t.reattach(session.id, session.nick, agentOf(s"pi:b$n"), "", Accept.Own, None, Start).ackedSeq
          }).parTupled
        } yield (cursor - (first - 1), answer.map(_.messages.map(_.seq - first)))
      }
      // The pull first: it answered what its participant accepted then, and the attach read its acknowledgement. The
      // attach first: it read none, and the pull delivers nothing of another account. Never the one's half with the
      // other's.
      _ = outcomes.foreach(outcome => assert(Set((1, Option(Vector(1))), (0, Option(Vector.empty[Int]))).contains(outcome), outcome.toString))
    } yield ()
  }

  check("a pull beside posts answers nothing at or below its cursor and nothing above its head; followed by its head it meets every message once, and what it acknowledged never passes the head of the room") { store =>
    val Posts = 40
    /** Follows the room by the head of each answer, telling `heads` the head of every answer, until the posts have
      * ended and the head is the last of them. */
    def follow(of: Participant, cursor: Int, met: Vector[Int], done: Ref[IO, Boolean], heads: Queue[IO, Int]): IO[Vector[Int]] = for {
      answer <- pull(store, of, after = cursor, limit = Posts).map(_.getOrElse(fail("the participant is not active")))
      acked <- recorded(store, of.id).map(_._1)
      head <- store.read(_.room(MainRoom).map(_.lastSeq).getOrElse(fail("the room is absent")))
      seqs = answer.messages.map(_.seq)
      _ = assert(answer.omitted == 0 && seqs == seqs.sorted && seqs.forall(seq => seq > cursor && seq <= answer.head), s"after $cursor, head ${answer.head}: $seqs")
      // It acknowledged its cursor, which the answer's head had reached, and nothing the room has not reached.
      _ = assert(cursor <= acked && acked <= head && answer.head <= head, s"after $cursor: acknowledged $acked, answered ${answer.head}, the room at $head")
      _ <- heads.offer(answer.head)
      ended <- done.get
      all <- if (ended && answer.head == Posts) IO.pure(met ++ seqs) else follow(of, answer.head, met ++ seqs, done, heads)
    } yield all
    /** The follower has answered a head of at least `seq`. */
    def reached(seq: Int, heads: Queue[IO, Int]): IO[Unit] = heads.take.flatMap(head => if (head >= seq) IO.unit else reached(seq, heads))
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      done <- Ref.of[IO, Boolean](false)
      heads <- Queue.unbounded[IO, Int]
      following <- follow(bob, 0, Vector.empty, done, heads).start
      // The follower pulls without a pause while the posts go on; a message is posted once the follower has answered
      // the one before it, so that its pulls have cursors all along the room, whatever the scheduling.
      _ <- (1 to Posts).toList.traverse_(n => post(store, alice, s"message $n") *> IO.whenA(n < Posts)(IO.race(reached(n, heads), following.joinWithNever).void))
      _ <- done.set(true)
      met <- following.joinWithNever
      kept <- recorded(store, bob.id)
      _ = assertEquals((met, kept._1 <= Posts), ((1 to Posts).toVector, true))
    } yield ()
  }

  check("beside posts, a pull whose cursor is beyond the head acknowledges the head it answers and nothing that is stored meanwhile: right after each such pull a unit of work reads exactly that head as acknowledged") { store =>
    val Posts = 40
    /** Pulls with a cursor beyond every head, telling `heads` the head of each answer, until the posts have ended and
      * the head is the last of them: the head of each answer with what a unit of work read as acknowledged after it. */
    def follow(of: Participant, met: Vector[(Int, Int)], done: Ref[IO, Boolean], heads: Queue[IO, Int]): IO[Vector[(Int, Int)]] = for {
      answer <- pull(store, of, after = Int.MaxValue).map(_.getOrElse(fail("the participant is not active")))
      acked <- recorded(store, of.id).map(_._1)
      _ = assertEquals((answer.messages, answer.omitted), (Vector.empty, 0))
      _ <- heads.offer(answer.head)
      ended <- done.get
      all <- if (ended && answer.head == Posts) IO.pure(met :+ (answer.head -> acked)) else follow(of, met :+ (answer.head -> acked), done, heads)
    } yield all
    /** The follower has answered a head of at least `seq`. */
    def reached(seq: Int, heads: Queue[IO, Int]): IO[Unit] = heads.take.flatMap(head => if (head >= seq) IO.unit else reached(seq, heads))
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      done <- Ref.of[IO, Boolean](false)
      heads <- Queue.unbounded[IO, Int]
      following <- follow(bob, Vector.empty, done, heads).start
      // The follower pulls without a pause; a message is posted once it has answered the one before, so that posts
      // fall beside its pulls all along the room, whatever the scheduling.
      _ <- (1 to Posts).toList.traverse_(n => post(store, alice, s"message $n") *> IO.whenA(n < Posts)(IO.race(reached(n, heads), following.joinWithNever).void))
      _ <- done.set(true)
      met <- following.joinWithNever
      // Only this session's pulls acknowledge for it, one after another, and a head only grows: what a pull leaves
      // acknowledged is the head of its own answer, whatever was stored while it ran.
      _ = met.foreach((head, acked) => assertEquals(acked, head, s"a pull answered the head $head and left $acked acknowledged: $met"))
      _ = assertEquals(met.lastOption, Some(Posts -> Posts))
    } yield ()
  }

  failing("a pull that the store refused for another writer, as too long or as too large leaves nothing of itself: no acknowledgement, no sight, no activity; the failure is the store's, and the pull made again takes effect") { (store, failing) =>
    val later = Start.plusSeconds(60)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      before <- recorded(store, bob.id)
      _ <- FailingChatStore.nothingExists.traverse_ { failure => for {
        _ <- failing.failNext(StoreEntry.Transaction, failure, FailurePoint.Refused)
        refused <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt
        after <- recorded(store, bob.id)
        _ = assertEquals((refused.left.toOption, after), (Some(failure), before), failure.failureClass.code)
      } yield () }
      again <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy))
      kept <- recorded(store, bob.id)
      _ = assertEquals((again.map(_.head), kept), (Some(1), (1, Some(later), Activity.Busy, true)))
    } yield ()
  }

  failing("a pull whose outcome the store could not tell recorded all of its acknowledgement or nothing of it, and the next unit of work reads which") { (store, failing) =>
    val unknown = FailingChatStore.failure(StorageFailureClass.OutcomeUnknown)
    val later = Start.plusSeconds(60)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      before <- recorded(store, bob.id)
      _ <- failing.failNext(StoreEntry.Transaction, unknown, FailurePoint.Refused)
      absent <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt
      nothing <- recorded(store, bob.id)
      _ = assertEquals((absent.left.toOption, nothing), (Some(unknown), before))
      _ <- failing.failNext(StoreEntry.Transaction, unknown, FailurePoint.AfterCommit)
      whole <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).attempt
      all <- recorded(store, bob.id)
      _ = assertEquals((whole.left.toOption, all), (Some(unknown), (1, Some(later), Activity.Busy, true)))
    } yield ()
  }
}

final class MemoryChatPullSuite extends ChatPullContract(MemoryAdapter)
final class PostgresChatPullSuite extends ChatPullContract(PostgresAdapter)
final class BatchingChatPullSuite extends ChatPullContract(BatchingAdapter)
final class ClickHouseChatPullSuite extends ChatPullContract(blabber.support.ClickHouseAdapter)
/** The same contract on the test store in its second mode, in which a pull's answer stands beside a message that is
  * stored between it and its acknowledgement ([[BatchingPullStore.marking]]). */
final class BatchingByMarkChatPullSuite extends ChatPullContract(BatchingByMarkAdapter)
