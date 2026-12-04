package blabber.storage

import blabber.domain.*
import blabber.retrieval.MessageProjection
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import ponygirls.retrieval.{EpochSeconds, Principals, RetrievalMode, RetrievalQuery}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What [[ChatStore]] itself promises of its units of work, written once and run on the in-memory store and on
  * PostgreSQL through the port alone, without the service: the unit that only reads, exclusion as its effect, what an
  * acknowledgement is, what `expire` answers, and what is left of a unit that the store itself failed. A store that
  * cannot make a unit wait may fail it `conflict-with-writer`: the cases on exclusion accept that outcome and then
  * require that nothing of the unit exists. Neither store of today fails a unit so. */
abstract class ChatStoreContract(adapter: StoreAdapter) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = adapter.bound
  private def check(name: String)(body: ChatStore => IO[Unit]): Unit = test(s"$name [${adapter.label}]") { run(adapter.store.use(body)) }
  private val Racers = 12

  private def agent(store: ChatStore, room: String, owner: String, session: String, nick: String): IO[Participant] = store.transaction { t =>
    val found = t.lockOrCreateRoom(room, RetentionDays, owner, Start)
    t.insertParticipant(NewParticipant(found.id, owner, nick, ParticipantKind.Agent, "", Some(agentOf(session)), Some(session), "", Accept.Room, found.lastSeq, Some(Start), Start))
  }
  private def chat(room: String, seq: Int, sender: Participant, body: String, at: Instant): Message =
    Message(room, seq, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None, Vector.empty, body, None, at)
  /** Appends one message at the head the unit finds under the room's exclusion, with its projection; its sequence. */
  private def append(t: ChatTransaction, room: String, sender: Participant, body: String, at: Instant): Int = {
    val found = t.lockRoom(room).getOrElse(fail("the room is absent"))
    val message = chat(room, found.lastSeq + 1, sender, body, at)
    t.appendMessage(message, Some("request-" + message.seq), Vector.empty)
    t.indexSource(MessageProjection.of(Projection, found, message))
    message.seq
  }
  private def found(t: ChatReads, room: String, word: String): Long =
    t.searchIndex(RetrievalQuery(Principals.one(blabber.retrieval.Labels.room(room)), word, RetrievalMode.Lexical, Vector.empty, true, 0, 10, EpochSeconds.fromInstant(Start)), None).total
  private val Everything = Reader("root", anyRoom = true, othersDirect = true)
  /** What a reader of everything finds of the room: its head, its participants with their acknowledgements, its
    * messages, and what the index finds of them. */
  private def state(store: ChatStore, room: String, word: String): IO[(Option[Int], Vector[(String, Int, Boolean)], Vector[String], Long)] = store.read { t =>
    (t.room(room).map(_.lastSeq), t.participants(room).map(p => (p.handle.text, p.ackedSeq, p.active)),
      t.history(room, Everything, HistoryPage.Newest, 100).fold(Vector.empty[String])(_.messages.map(_.body)), found(t, room, word))
  }
  /** The outcomes of units that raced for one exclusion: those that took effect, and how many the store refused for
    * another writer. Any other failure fails the case. */
  private def raced[A](units: List[IO[A]]): IO[(List[A], Int)] = units.parTraverse(_.attempt).map { outcomes =>
    val refused = outcomes.collect { case Left(error) if StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) => error }
    val other = outcomes.collect { case Left(error) if !refused.contains(error) => error }
    assertEquals(other.map(_.getClass.getName), Nil)
    (outcomes.collect { case Right(value) => value }, refused.size)
  }

  check("a unit that only reads has a view that cannot write; it reads what the units that ended wrote, nothing of a unit whose work threw, and the same when it is made again") { store => for {
    alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
    _ <- store.transaction(append(_, MainRoom, alice, "harbour one", Start))
    thrown <- store.transaction { t => append(t, MainRoom, alice, "harbour two", Start); t.setTopic(MainRoom, "never"); throw new IllegalStateException("the work fails") }.attempt
    _ = assert(thrown.left.exists(_.isInstanceOf[IllegalStateException]), thrown.toString)
    writes <- store.read(view => view.isInstanceOf[ChatTransaction])
    _ = assertEquals(writes, false, "the view of a unit that only reads is no view that writes")
    first <- state(store, MainRoom, "harbour")
    again <- state(store, MainRoom, "harbour")
    topic <- store.read(_.room(MainRoom).map(_.topic))
    _ = assertEquals((first, again, topic), ((Some(1), Vector(("alice/api", 0, true)), Vector("harbour one"), 1L), first, Some("")))
    // A read whose work throws leaves the store as it was, and is made again.
    failed <- store.read[Int](_ => throw new IllegalStateException("the read fails")).attempt
    after <- state(store, MainRoom, "harbour")
    _ = assertEquals((failed.isLeft, after), (true, first))
  } yield () }

  check("of the units that take one room, each takes effect after another and appends at the head that one left, or is refused for another writer and leaves nothing") { store => for {
    alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
    (seqs, refused) <- raced((1 to Racers).toList.map(n => store.transaction(append(_, MainRoom, alice, s"harbour $n", Start))))
    (head, _, bodies, indexed) <- state(store, MainRoom, "harbour")
    _ = assertEquals((seqs.sorted, seqs.size + refused), ((1 to seqs.size).toList, Racers))
    _ = assertEquals((head, bodies.size, indexed), (Some(seqs.size), seqs.size, seqs.size.toLong))
  } yield () }

  check("of the units that create one room, one creates it and the others find it as that one left it") { store => for {
    (rooms, refused) <- raced((1 to Racers).toList.map(n => store.transaction { t =>
      val room = t.lockOrCreateRoom("fresh", RetentionDays, s"creator-$n", Start.plusSeconds(n.toLong))
      // The creator sets a topic; whoever comes after it finds that topic and keeps it.
      if (room.topic.isEmpty) t.setTopic(room.id, s"topic of ${room.createdBy}")
      room.createdBy
    }))
    kept <- store.read(_.room("fresh"))
    _ = assertEquals(rooms.size + refused, Racers)
    _ = assertEquals((rooms.distinct.size, kept.map(_.createdBy), kept.map(_.topic)), (1, rooms.headOption, rooms.headOption.map("topic of " + _)))
  } yield () }

  check("of the units that name one participant, each reads it as the one before left it: none of their writes is lost") { store => for {
    alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
    bob <- agent(store, MainRoom, "bob", "pi:b1", "reviewer")
    _ <- (1 to Racers).toList.traverse_(n => store.transaction(append(_, MainRoom, alice, s"harbour $n", Start)))
    // Each unit reads the acknowledged sequence after it named the participant and moves it one further.
    (marks, refused) <- raced((1 to Racers).toList.map(_ => store.transaction { t =>
      t.lockParticipants(Vector(bob.id))
      val acked = t.participants(MainRoom).find(_.id == bob.id).map(_.ackedSeq).getOrElse(fail("the participant is absent"))
      t.markRead(bob.id, acked + 1).getOrElse(fail("the participant is not active"))
    }))
    kept <- store.read(_.participants(MainRoom).find(_.id == bob.id).map(_.ackedSeq))
    _ = assertEquals((marks.sorted, marks.size + refused, kept), ((1 to marks.size).toList, Racers, Some(marks.size)))
  } yield () }

  check("an acknowledged sequence only grows and stops at the head, whatever the order of the acknowledgements; every later unit reads it, with the sight and the activity of the last one") { store => for {
    alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
    bob <- agent(store, MainRoom, "bob", "pi:b1", "reviewer")
    _ <- (1 to 3).toList.traverse_(n => store.transaction(append(_, MainRoom, alice, s"harbour $n", Start)))
    later = Start.plusSeconds(30)
    high <- store.transaction(_.seen(bob.id, 2, later, Some(Activity.Busy)))
    _ = assertEquals(high.map(s => (s.participant.ackedSeq, s.head, s.participant.lastSeenAt, s.participant.activity)), Some((2, 3, Some(later), Activity.Busy)))
    // A lower acknowledgement that takes effect later moves nothing back; it is the last sight, and it reports no activity.
    low <- store.transaction(_.seen(bob.id, 1, Start.plusSeconds(10), None))
    _ = assertEquals(low.map(s => (s.participant.ackedSeq, s.head, s.participant.lastSeenAt, s.participant.activity)), Some((2, 3, Some(Start.plusSeconds(10)), Activity.Busy)))
    beyond <- store.transaction(_.markRead(bob.id, 100))
    back <- store.transaction(_.markRead(bob.id, 1))
    _ = assertEquals((beyond, back), (Some(3), Some(3)))
    read <- store.read(_.roster(MainRoom, Everything).flatMap(_._2.find(_.id == bob.id)).map(p => (p.ackedSeq, p.lastSeenAt, p.activity)))
    _ = assertEquals(read, Some((3, Some(Start.plusSeconds(10)), Activity.Busy)))
    // A returning session's description changes; its acknowledgement is the one recorded, never touched.
    returned <- store.transaction(_.reattach(bob.id, "renamed", agentOf("pi:b1"), "", Accept.Own, None, later))
    _ = assertEquals((returned.ackedSeq, returned.activity, returned.accept, returned.lastSeenAt), (3, Activity.Busy, Accept.Own, Some(later)))
    // A participant that left is acknowledged nothing.
    _ <- store.transaction(_.leave(bob.id, later))
    gone <- store.transaction(t => (t.seen(bob.id, 3, later, None), t.markRead(bob.id, 3)))
    _ = assertEquals(gone, (None, None))
  } yield () }

  check("acknowledgements that race with posts never pass the head of the room: each answers a head the room had and a sequence the room has reached, and where the unit named the participant first the two are one state") { store =>
    val Posts = 24
    val Pulls = 12
    /** One acknowledgement of everything there is, in a unit of work of its own: whether the unit named the
      * participant first, the acknowledged sequence and the head it answers, and the head a later unit reads. */
    def acknowledged(id: Long, named: Boolean): IO[(Boolean, Int, Int, Int)] = for {
      seen <- store.transaction { t =>
        if (named) t.lockParticipants(Vector(id))
        t.seen(id, Int.MaxValue, Start, None).getOrElse(fail("the participant is not active"))
      }
      later <- store.read(_.room(MainRoom).map(_.lastSeq).getOrElse(fail("the room is absent")))
    } yield (named, seen.participant.ackedSeq, seen.head, later)
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      bob <- agent(store, MainRoom, "bob", "pi:b1", "reviewer")
      posts = (1 to Posts).toList.map(n => store.transaction(append(_, MainRoom, alice, s"harbour $n", Start)).as(Option.empty[(Boolean, Int, Int, Int)]))
      pulls = (1 to Pulls).toList.flatMap(n => List(acknowledged(bob.id, named = n % 2 == 0).map(Option(_)), acknowledged(bob.id, named = n % 2 == 1).map(Option(_))))
      // Two posts, then two acknowledgements, and so on: all of them at once.
      units = posts.grouped(2).toList.zipAll(pulls.grouped(2).toList, Nil, Nil).flatMap((p, a) => p ++ a)
      (outcomes, refused) <- raced(units)
      answers = outcomes.flatten
      _ = assertEquals(outcomes.size + refused, Posts + 2 * Pulls)
      _ = answers.foreach { case answer @ (named, acked, head, later) =>
        // It acknowledged at least up to the head it answers, and nothing the room had not reached.
        assert(head <= acked && acked <= later, answer.toString)
        // Named first: the participant and the head are of one state, so everything up to that head and no more.
        if (named) assertEquals(acked, head, answer.toString)
      }
      last <- acknowledged(bob.id, named = true)
      kept <- store.read(_.participants(MainRoom).find(_.id == bob.id).map(_.ackedSeq))
      // Nothing went back: what is kept is at least what any acknowledgement answered, and it is the head.
      _ = assertEquals((last._2, last._3, kept, kept.exists(k => answers.forall(_._2 <= k))), (last._4, last._4, Some(last._4), true))
      _ = assertEquals(last._4, outcomes.count(_.isEmpty))
    } yield ()
  }

  check("indexSources stores the projection of each of its sources as indexSource of each in their order does: every one of them is found, of two projections of one source the later is the one the index holds, no source is a call that changes nothing, and nothing of a unit whose work threw is kept") { store =>
    /** What the index finds of the room for each of the three words. */
    def words: IO[(Long, Long, Long)] = store.read(t => (found(t, MainRoom, "harbour"), found(t, MainRoom, "quay"), found(t, MainRoom, "lantern")))
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      // Three messages stored without a projection, each with the projection it would have.
      sources <- store.transaction { t => (1 to 3).toVector.map { n =>
        val room = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
        val message = chat(MainRoom, room.lastSeq + 1, alice, s"harbour $n", Start)
        t.appendMessage(message, Some("request-" + message.seq), Vector.empty)
        (room, message, MessageProjection.of(Projection, room, message))
      } }
      none <- words
      thrown <- store.transaction { t => t.indexSources(sources.map(_._3)); throw new IllegalStateException("the work fails") }.attempt
      dropped <- words
      _ <- store.transaction(_.indexSources(Vector.empty))
      nothing <- words
      _ = assertEquals((none, thrown.isLeft, dropped, nothing), ((0L, 0L, 0L), true, (0L, 0L, 0L), (0L, 0L, 0L)))
      _ <- store.transaction(_.indexSources(sources.map(_._3)))
      all <- words
      _ = assertEquals(all, (3L, 0L, 0L))
      // The first message projected twice in one call, under two further versions (another chunk size is another
      // version of a source) and with other words: what the index holds of it is what the later of the two says.
      (room, first, _) = sources.head
      again = Vector(4096 -> "quay first", 2048 -> "lantern second").map((chunk, body) => MessageProjection.of(blabber.retrieval.ProjectionPolicy(chunk), room, first.copy(body = body)))
      _ <- store.transaction(_.indexSources(again))
      later <- words
      _ = assertEquals(later, (2L, 0L, 1L))
    } yield ()
  }

  /** Retention of one room through `store`: three messages and a participant that are due, a message and a participant
    * that are not. `expire` is called in units of work of its own until it answers that nothing more is left: a store
    * may delete all of it in one call or a part in each. */
  private def expires(store: ChatStore): IO[Unit] = {
    val cutoff = Start.plusSeconds(100)
    val Due = 4
    def call: IO[ExpiredPart] = store.transaction { t => t.lockRoom(MainRoom); t.expire(MainRoom, cutoff) }
    def all(done: Vector[ExpiredPart]): IO[Vector[ExpiredPart]] = call.flatMap { part =>
      val answers = done :+ part
      val deleted = answers.map(a => a.messages + a.participants).sum
      // An answer never counts more than there was, so the calls end; one that says more has deleted something.
      assert(deleted <= Due, s"answers that count more than was due: $answers")
      if (!part.more) IO.pure(answers)
      else { assert(part.messages + part.participants > 0, s"an answer with more that deleted nothing: $answers"); all(answers) }
    }
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      bob <- agent(store, MainRoom, "bob", "pi:b1", "reviewer")
      _ <- (1 to 3).toList.traverse_(n => store.transaction(append(_, MainRoom, alice, s"harbour old $n", Start.plusSeconds(n.toLong))))
      _ <- store.transaction(append(_, MainRoom, alice, "harbour young", cutoff))
      _ <- store.transaction(_.leave(bob.id, Start.plusSeconds(50)))
      answers <- all(Vector.empty)
      _ = assertEquals((answers.map(_.messages).sum, answers.map(_.participants).sum), (3, 1), answers.toString)
      left <- state(store, MainRoom, "harbour")
      _ = assertEquals(left, (Some(4), Vector(("alice/api", 0, true)), Vector("harbour young"), 1L))
      again <- call
      _ = assertEquals(again, ExpiredPart(0, 0, more = false))
    } yield ()
  }

  check("expire, called until it answers that nothing more is left, deletes what it names and nothing else; its answers count what was deleted, and one that says more has deleted something")(expires)

  test(s"a store that deletes one row a call keeps the same: it is asked once for each row, and each answer but the last says more [${adapter.label}]") {
    // The store that deletes in parts where the adapter puts it: under the adapter's own store where that is one
    // around another, so that the units of the case reach the leg's store first.
    run(adapter.around(new RowByRowExpiryStore(_)).use { (store, partial) =>
      // Three messages and a participant, then the call that finds nothing.
      expires(store).map(_ => assertEquals(partial.calls.get, 5))
    })
  }

  check("a store refuses, by throwing, a write whose row breaks an invariant of the row itself, and nothing of the refused unit of work exists: a room out of shape, a participant whose columns do not match its kind, a message whose columns do not match its kind, a recipient named twice") { store =>
    val described = agentOf("pi:x1")
    def carol(kind: ParticipantKind, nick: String, displayName: String, agent: Option[AgentInfo], sessionKey: Option[String], accept: Accept): NewParticipant =
      NewParticipant(MainRoom, "carol", nick, kind, displayName, agent, sessionKey, "", accept, 0, None, Start)
    /** Appends `message` at the head the unit finds. */
    def appended(message: Message, requestId: Option[String])(t: ChatTransaction): Unit = {
      val found = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
      t.appendMessage(message.copy(seq = found.lastSeq + 1), requestId, Vector.empty)
    }
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      bob <- store.transaction(_.insertParticipant(NewParticipant(MainRoom, "bob", Syntax.PersonNick, ParticipantKind.Human, "Bob", None, None, "", Accept.Room, 0, None, Start)))
      _ <- store.transaction(append(_, MainRoom, alice, "harbour kept", Start))
      everything = (state(store, MainRoom, "harbour"), store.read(t => (t.roomIds, t.room(MainRoom).map(_.topic)))).tupled
      before <- everything
      said = chat(MainRoom, 0, alice, "harbour refused", Start)
      spoken = Message(MainRoom, 0, MessageKind.Chat, bob.owner, Some(Sender(bob.id, bob.handle.text, bob.kind)), None, None, Vector.empty, "harbour refused", None, Start)
      archived = Message(MainRoom, 0, MessageKind.System, "root", None, None, Some(SystemEvent.Archived), Vector.empty, "", None, Start)
      topic = Message(MainRoom, 0, MessageKind.System, alice.owner, Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, Some(SystemEvent.Topic), Vector.empty, "harbour", None, Start)
      toBob = Recipient(bob.id, bob.owner, bob.handle.text)
      writes = Vector[(String, ChatTransaction => Any)](
        "a room whose id is out of shape" -> (_.lockOrCreateRoom("Not A Room", RetentionDays, "alice", Start)),
        "a room retained for no day" -> (_.lockOrCreateRoom("no-retention", 0, "alice", Start)),
        "an agent session without its description" -> (_.insertParticipant(carol(ParticipantKind.Agent, "worker", "", None, Some("pi:x1"), Accept.Room))),
        "an agent session without a session key" -> (_.insertParticipant(carol(ParticipantKind.Agent, "worker", "", Some(described), None, Accept.Room))),
        "an agent session with neither" -> (_.insertParticipant(carol(ParticipantKind.Agent, "worker", "", None, None, Accept.Room))),
        "an agent session whose key is not its description's" -> (_.insertParticipant(carol(ParticipantKind.Agent, "worker", "", Some(described), Some("pi:other"), Accept.Room))),
        "an agent session with a display name" -> (_.insertParticipant(carol(ParticipantKind.Agent, "worker", "Carol", Some(described), Some("pi:x1"), Accept.Room))),
        "an agent session with the person's nick" -> (_.insertParticipant(carol(ParticipantKind.Agent, Syntax.PersonNick, "", Some(described), Some("pi:x1"), Accept.Room))),
        "a person with an agent's description" -> (_.insertParticipant(carol(ParticipantKind.Human, Syntax.PersonNick, "Carol", Some(described), None, Accept.Room))),
        "a person with a session key" -> (_.insertParticipant(carol(ParticipantKind.Human, Syntax.PersonNick, "Carol", None, Some("pi:x1"), Accept.Room))),
        "a person with another nick" -> (_.insertParticipant(carol(ParticipantKind.Human, "carol", "Carol", None, None, Accept.Room))),
        "a person that accepts its own account alone" -> (_.insertParticipant(carol(ParticipantKind.Human, Syntax.PersonNick, "Carol", None, None, Accept.Own))),
        "a person with an activity" -> (_.seen(bob.id, 0, Start, Some(Activity.Busy))),
        "a Chat message without a sender" -> appended(said.copy(sender = None, agent = None), Some("refused-1")),
        "a Chat message with an event" -> appended(said.copy(event = Some(SystemEvent.Topic)), Some("refused-2")),
        "an agent session's message without its description" -> appended(said.copy(agent = None), Some("refused-3")),
        "a person's message with an agent's description" -> appended(spoken.copy(agent = Some(described)), Some("refused-4")),
        "a System message without an event" -> appended(archived.copy(event = None), None),
        "a System message with a recipient" -> appended(archived.copy(to = Vector(toBob)), None),
        "a System message that replies" -> appended(archived.copy(replyTo = Some(1)), None),
        "an archive's message with a sender" -> appended(topic.copy(event = Some(SystemEvent.Archived), body = ""), None),
        "an archive's message with a body" -> appended(archived.copy(body = "harbour"), None),
        "a topic's message without a sender" -> appended(topic.copy(sender = None, agent = None), None),
        "a message that names a recipient twice" -> appended(said.copy(to = Vector(toBob, toBob)), Some("refused-5")))
      // Each in a unit of work of its own, which first changes the room's topic: what the store refused.
      refused <- writes.traverse { (what, write) =>
        store.transaction { t => t.lockRoom(MainRoom); t.setTopic(MainRoom, "refused"); write(t); () }.attempt.map(outcome => what -> outcome.isLeft)
      }
      _ = assertEquals(refused.filterNot(_._2).map(_._1), Vector.empty[String], "writes that the store did not refuse")
      after <- everything
      _ = assertEquals(after, before)
      // The rows as they should be are kept: the checks refuse the departures, not the kinds.
      _ <- store.transaction { t =>
        t.insertParticipant(carol(ParticipantKind.Agent, "worker", "", Some(described), Some("pi:x1"), Accept.Room))
        Vector(said.copy(to = Vector(toBob)) -> Some("kept-1"), spoken -> Some("kept-2"), topic -> None, archived -> None).foreach((message, requestId) => appended(message, requestId)(t))
      }
      kept <- store.read(t => (t.participants(MainRoom).map(_.handle.text), t.room(MainRoom).map(_.lastSeq)))
      _ = assertEquals(kept, (Vector("alice/api", "bob/human", "carol/worker"), Some(5)))
    } yield ()
  }

  check("a store refuses, by throwing, an agent session inserted with an acknowledged sequence below zero and a System message that carries a request id, and nothing of either unit of work exists; with the sequence at zero and without the request id each is kept") { store =>
    val session = NewParticipant(MainRoom, "carol", "worker", ParticipantKind.Agent, "", Some(agentOf("pi:x1")), Some("pi:x1"), "", Accept.Room, -1, None, Start)
    val archived = Message(MainRoom, 0, MessageKind.System, "root", None, None, Some(SystemEvent.Archived), Vector.empty, "", None, Start)
    def appended(requestId: Option[String])(t: ChatTransaction): Unit = {
      val found = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
      t.appendMessage(archived.copy(seq = found.lastSeq + 1), requestId, Vector.empty)
    }
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      _ <- store.transaction(append(_, MainRoom, alice, "harbour kept", Start))
      everything = (state(store, MainRoom, "harbour"), store.read(_.room(MainRoom).map(_.topic))).tupled
      before <- everything
      below <- store.transaction { t => t.lockRoom(MainRoom); t.setTopic(MainRoom, "refused"); t.insertParticipant(session); () }.attempt
      requested <- store.transaction { t => t.setTopic(MainRoom, "refused"); appended(Some("refused-1"))(t) }.attempt
      after <- everything
      _ = assertEquals((below.isLeft, requested.isLeft, after), (true, true, before))
      _ <- store.transaction { t => t.insertParticipant(session.copy(ackedSeq = 0)); appended(None)(t) }
      kept <- store.read(t => (t.participants(MainRoom).map(p => (p.handle.text, p.ackedSeq)), t.room(MainRoom).map(_.lastSeq)))
      _ = assertEquals(kept, (Vector(("alice/api", 0), ("carol/worker", 0)), Some(2)))
    } yield ()
  }

  check("a store refuses, by throwing, a second message of one sender and request id, and nothing of the refused unit of work exists; the request id of another sender, and another request id of the same sender, are kept, and the first post is still found by its request") { store =>
    /** Appends a message of `sender` at the head the unit finds, under `requestId`. */
    def requested(sender: Participant, body: String, requestId: String)(t: ChatTransaction): Int = {
      val found = t.lockRoom(sender.room).getOrElse(fail("the room is absent"))
      t.appendMessage(chat(sender.room, found.lastSeq + 1, sender, body, Start), Some(requestId), Vector.empty)
      found.lastSeq + 1
    }
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      bob <- agent(store, MainRoom, "bob", "pi:b1", "reviewer")
      first <- store.transaction(requested(alice, "stored once", "the-request"))
      everything = (store.read(t => (t.room(MainRoom).map(_.lastSeq), t.room(MainRoom).map(_.topic), t.history(MainRoom, Everything, HistoryPage.Newest, 100).fold(Vector.empty[String])(_.messages.map(_.body)))),
        store.read(_.postByRequest(alice.id, "the-request").map(post => (post.message.seq, post.message.body)))).tupled
      before <- everything
      // The refused unit wrote something else first: nothing of it is left either.
      again <- store.transaction { t => t.lockRoom(MainRoom); t.setTopic(MainRoom, "refused"); requested(alice, "stored twice", "the-request")(t) }.attempt
      after <- everything
      _ = assertEquals((first, again.isLeft, after, before._2), (1, true, before, Some((1, "stored once"))))
      other <- store.transaction(requested(bob, "another sender's", "the-request"))
      next <- store.transaction(requested(alice, "another request", "another-request"))
      kept <- store.read(t => (t.room(MainRoom).map(_.lastSeq), t.postByRequest(alice.id, "the-request").map(_.message.body), t.postByRequest(bob.id, "the-request").map(_.message.body),
        t.postByRequest(alice.id, "another-request").map(_.message.body)))
      _ = assertEquals((other, next, kept), (2, 3, (Some(3), Some("stored once"), Some("another sender's"), Some("another request"))))
    } yield ()
  }

  check("every participant of a room is read, however many it has: of sixteen sessions and a person, four of the sessions left, each is there once, in the order of their creation, by its session, in the room's roster and for the room list, which counts the active ones and those seen since") { store =>
    val Sessions = 16
    val seen = Start.plusSeconds(60)
    for {
      sessions <- (1 to Sessions).toVector.traverse(n => agent(store, MainRoom, s"owner$n", s"pi:s$n", s"nick$n"))
      person <- store.transaction(_.insertParticipant(NewParticipant(MainRoom, "owner1", Syntax.PersonNick, ParticipantKind.Human, "The First", None, None, "", Accept.Room, 0, None, Start)))
      // Every fourth session leaves; every third of the others is seen later than the rest.
      left = sessions.zipWithIndex.collect { case (session, index) if index % 4 == 3 => session }
      later = sessions.zipWithIndex.collect { case (session, index) if index % 4 != 3 && index % 3 == 0 => session }
      _ <- store.transaction { t => t.lockRoom(MainRoom); left.foreach(session => t.leave(session.id, Start.plusSeconds(30))); later.foreach(session => t.seen(session.id, 0, seen, None)) }
      read <- store.read { t =>
        (t.participants(MainRoom).map(p => (p.id, p.handle.text, p.active)),
          t.roster(MainRoom, Everything).map((_, participants) => participants.map(_.id)),
          sessions.map(session => t.participantBySession(MainRoom, session.owner, session.sessionKey.getOrElse(fail("a session without its key"))).map(_.id)),
          t.person(MainRoom, "owner1").map(_.id),
          t.rooms(Everything, seen, 1000).map(summary => (summary.room.id, summary.people, summary.agents, summary.peopleOnline, summary.agentsOnline)))
      }
      all = sessions :+ person
      _ = assertEquals(read, (all.map(p => (p.id, p.handle.text, !left.exists(_.id == p.id))), Some(all.map(_.id)), sessions.map(session => Option(session.id)), Some(person.id),
        Vector((MainRoom, 1, Sessions - left.size, 0, later.size))))
      _ = assertEquals((all.map(_.id), left.size, later.size), (all.map(_.id).sorted.distinct, 4, 4))
    } yield ()
  }

  check("a unit that the store refused for another writer, as too long or as too large leaves nothing: no room, participant, message, row of the index or acknowledgement") { plain =>
    val store = new FailingChatStore(plain)
    for {
      alice <- agent(store, MainRoom, "alice", "pi:a1", "api")
      _ <- store.transaction(append(_, MainRoom, alice, "harbour kept", Start))
      before <- state(store, MainRoom, "harbour")
      _ <- FailingChatStore.nothingExists.traverse_ { failure => for {
        _ <- store.failNext(StoreEntry.Transaction, failure, FailurePoint.Refused)
        refused <- store.transaction { t =>
          append(t, MainRoom, alice, "harbour refused", Start)
          t.seen(alice.id, 1, Start.plusSeconds(60), Some(Activity.Busy))
          t.setTopic(MainRoom, "refused")
          val other = t.lockOrCreateRoom("refused-room", RetentionDays, "alice", Start)
          t.insertParticipant(NewParticipant(other.id, "alice", "api", ParticipantKind.Agent, "", Some(agentOf("pi:a2")), Some("pi:a2"), "", Accept.Room, 0, None, Start))
        }.attempt
        _ = assertEquals(refused.left.toOption, Some(failure))
        after <- state(store, MainRoom, "harbour")
        rooms <- store.read(t => (t.roomIds, t.room(MainRoom).map(_.topic)))
        _ = assertEquals((after, rooms), (before, (Vector(MainRoom), Some(""))), failure.failureClass.code)
      } yield () }
      // The same unit made again takes effect.
      seq <- store.transaction(append(_, MainRoom, alice, "harbour again", Start))
      _ = assertEquals(seq, 2)
    } yield ()
  }

  check("a unit whose outcome the store could not tell took effect as a whole or not at all, and the next unit reads which") { plain =>
    val store = new FailingChatStore(plain)
    val unknown = FailingChatStore.failure(StorageFailureClass.OutcomeUnknown)
    def unit(body: String): IO[Either[Throwable, Int]] = store.transaction { t =>
      val seq = append(t, MainRoom, t.participants(MainRoom).head, body, Start)
      t.setTopic(MainRoom, body)
      seq
    }.attempt
    for {
      _ <- agent(store, MainRoom, "alice", "pi:a1", "api")
      _ <- store.failNext(StoreEntry.Transaction, unknown, FailurePoint.Refused)
      absent <- unit("harbour absent")
      nothing <- (state(store, MainRoom, "harbour"), store.read(_.room(MainRoom).map(_.topic))).tupled
      _ = assertEquals((absent.left.toOption, nothing), (Some(unknown), ((Some(0), Vector(("alice/api", 0, true)), Vector.empty[String], 0L), Some(""))))
      _ <- store.failNext(StoreEntry.Transaction, unknown, FailurePoint.AfterCommit)
      whole <- unit("harbour whole")
      all <- (state(store, MainRoom, "harbour"), store.read(_.room(MainRoom).map(_.topic))).tupled
      _ = assertEquals((whole.left.toOption, all), (Some(unknown), ((Some(1), Vector(("alice/api", 0, true)), Vector("harbour whole"), 1L), Some("harbour whole"))))
    } yield ()
  }
}

final class MemoryChatStoreSuite extends ChatStoreContract(MemoryAdapter)
final class PostgresChatStoreSuite extends ChatStoreContract(PostgresAdapter)
final class BatchingChatStoreSuite extends ChatStoreContract(BatchingAdapter)
final class ClickHouseChatStoreSuite extends ChatStoreContract(blabber.support.ClickHouseAdapter)
