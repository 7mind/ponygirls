package blabber.storage.clickhouse

import blabber.auth.BlabberAuth
import blabber.domain.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import ponygirls.auth.ImperativePolicy
import ponygirls.clickhouse.Row

/** What the page of a range of messages is counted from ([[MessageWeight]], [[StoreShape.page]]), as far as no
  * server is needed for it: that the row it counts is the heaviest the service admits (every character a body and a
  * topic may hold, every shape of `Syntax` whose text a message's row keeps), what that row weighs, and the page and
  * the refusal that follow. That the count is what the server sends is held on the server
  * (`ClickHouseStorageSuite`, which stores such rows and weighs the answers). */
final class MessageWeightSuite extends munit.FunSuite {
  private val MiB = 1024L * 1024
  private val Production = 64 * MiB
  /** The row of a message of a person to the room with `body`. */
  private def of(body: String): Row = BlabberRows.message(StoredMessage(Message("room", 1, MessageKind.Chat, "alice", Some(Sender(1L, "alice/human", ParticipantKind.Human)),
    None, None, Vector.empty, body, None, Instant.EPOCH), None, Vector.empty), StoreShape.ProductionBucket)
  /** What each character adds to the line of a row whose body holds it, by its code point; 0 for a code point that is
    * no character. Every character from U+0001 on, each in a row of its own: 1 111 999 rows. */
  private lazy val added: Array[Int] = {
    val empty = MessageWeight.line(of(""))
    Array.tabulate(Character.MAX_CODE_POINT + 1) { point =>
      if (point == 0 || (point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) 0 else (MessageWeight.line(of(Character.toString(point))) - empty).toInt
    }
  }
  private def bytes(point: Int): Int = Character.toString(point).getBytes(UTF_8).length
  private def named(points: Iterable[Int]): String = points.map(point => f"U+$point%04X").mkString(" ")
  /** What `text` adds to a line as one text of the row's document: the codec writes each as a JSON string. */
  private def inDocument(text: String): Long = MessageWeight.text(Json.fromString(text).noSpaces) - MessageWeight.text(Json.fromString("").noSpaces)

  test("a byte of a body is seven bytes of an answer at the most: of every character from U+0001 to U+10FFFF, in the body of a row, exactly the control characters without a short escape weigh that, and the body the heaviest row is counted with is of one of them") {
    val characters = added.indices.filter(added(_) > 0)
    assertEquals(characters.size, Character.MAX_CODE_POINT - (Character.MAX_SURROGATE - Character.MIN_SURROGATE + 1))
    val beyond = characters.filter(point => added(point) > 7 * bytes(point))
    assertEquals(named(beyond), "", "characters of more than seven bytes for a byte of their UTF-8 form")
    val heaviest = characters.filter(point => added(point) == 7 * bytes(point))
    assertEquals(named(heaviest), named((0x01 to 0x07) ++ Seq(0x0b) ++ (0x0e to 0x1f) ++ Seq(0x7f)))
    assert(heaviest.contains(MessageWeight.BodyCharacter.toInt))
    // What the first form of the page counted for a byte, six, is what the row's document holds of such a character:
    // the answer doubles its backslash.
    assertEquals((Json.fromString(MessageWeight.BodyCharacter.toString).noSpaces.length - 2, added(MessageWeight.BodyCharacter.toInt)), (6, 7))
  }

  test("a character of a topic is six bytes of an answer at the most: of every character a topic may hold, the two line separators weigh that, and the topic the heaviest System row is counted with is of one of them") {
    val admitted = added.indices.filter(point => added(point) > 0 && Syntax.plainText(Character.toString(point), 1))
    assert(admitted.size > 1000000 && !admitted.contains(MessageWeight.BodyCharacter.toInt), "a topic holds no control character")
    assertEquals(named(admitted.filter(added(_) > 6)), "", "characters of more than six bytes")
    assertEquals(named(admitted.filter(added(_) == 6)), named(Seq(0x2028, 0x2029)))
    assertEquals(MessageWeight.TopicCharacter.toInt, 0x2028)
    val topic = MessageWeight.TopicCharacter.toString * Syntax.MaxTopicChars
    assert(Syntax.plainText(topic, Syntax.MaxTopicChars) && !Syntax.plainText(topic + MessageWeight.TopicCharacter, Syntax.MaxTopicChars))
    assertEquals(MessageWeight.system.columns.s2, "topic", "the heaviest System message is a topic")
  }

  test("each text of the heaviest row is the heaviest its shape admits: the service admits it, admits none that is longer, and admits no character in its first or its last place that an answer writes in more bytes") {
    val agent = MessageWeight.Agent
    val shapes = Vector("the room" -> (MessageWeight.Room, Syntax.RoomId), "an account" -> (MessageWeight.Account, Syntax.UserId), "a nick" -> (MessageWeight.Nick, Syntax.Nick),
      "an agent's username" -> (agent.username, Syntax.Username), "its hostname" -> (agent.hostname, Syntax.Hostname), "its harness" -> (agent.harness, Syntax.Harness),
      "its session id" -> (agent.sessionId, Syntax.SessionId), "its model" -> (agent.model, Syntax.Model), "its effort" -> (agent.effort, Syntax.Effort),
      "a request id" -> (MessageWeight.RequestId, Syntax.RequestId))
    val characters = (Char.MinValue to Char.MaxValue).filterNot(Character.isSurrogate)
    shapes.foreach { case (name, (heaviest, shape)) =>
      assert(heaviest.matches(shape), s"$name is admitted")
      assert(characters.forall(more => !(heaviest + more).matches(shape) && !(more.toString + heaviest).matches(shape)), s"$name: a longer text is admitted")
      Vector(0, heaviest.length - 1).foreach { place =>
        val heavier = characters.filter(other => heaviest.updated(place, other).matches(shape) &&
          (inDocument(other.toString) > inDocument(heaviest(place).toString) || MessageWeight.text(other.toString) > MessageWeight.text(heaviest(place).toString)))
        assertEquals(named(heavier.map(_.toInt)), "", s"$name: heavier characters admitted in place $place")
      }
    }
    // An account is a declared id or a username of the account module; a handle is an account, a slash and a nick,
    // of which a person's is no longer than a session's; a session's key is its agent's.
    assert(MessageWeight.Account.matches(ImperativePolicy.UsernamePattern) && !(MessageWeight.Account + "a").matches(ImperativePolicy.UsernamePattern))
    assertEquals(Handle.parse(MessageWeight.Handle), Some(Handle(MessageWeight.Account, MessageWeight.Nick)))
    assert(Syntax.PersonNick.length <= MessageWeight.Nick.length && agent.sessionKey.matches(Syntax.SessionKey))
    // What the heaviest row holds of each: the row is built from them.
    val row = MessageWeight.chat(bodyBytes = 3, participantsPerRoom = 3, recipients = 2)
    val stored = BlabberRows.message(row)
    assertEquals(stored.message.copy(seq = 0, to = Vector.empty, createdAt = Instant.EPOCH, sender = None, replyTo = None),
      Message(MessageWeight.Room, 0, MessageKind.Chat, MessageWeight.Account, None, Some(agent), None, Vector.empty, MessageWeight.BodyCharacter.toString * 3, None, Instant.EPOCH))
    assertEquals((stored.message.sender.map(_.handle), stored.message.to.map(to => to.owner -> to.handle), stored.requestId, stored.outlooks.map(_.handle)),
      (Some(MessageWeight.Handle), Vector.fill(2)(MessageWeight.Account -> MessageWeight.Handle), Some(MessageWeight.RequestId), Vector.fill(2)(MessageWeight.Handle)))
    // Every number at its most digits; the latest time of which the store keeps a message, which is one to the
    // nanosecond: a time is written in 30 characters at the most, and its microseconds in 16 digits.
    assertEquals((stored.message.seq, stored.message.replyTo, stored.message.sender.map(_.participantId), stored.message.to.map(_.participantId), row.key.length),
      (Int.MaxValue, Some(Int.MaxValue), Some(Long.MaxValue), Vector.fill(2)(Long.MaxValue), MessageWeight.Room.length + 2 * 11))
    assertEquals((stored.message.createdAt, stored.message.createdAt.toString, row.columns.t1.toString.length), (MessageWeight.Latest, "2262-04-11T23:47:16.854775807Z", 16))
    assert(scala.util.Try(Keys.due(MessageWeight.Room, MessageWeight.Latest, 1)).isSuccess && scala.util.Try(Keys.due(MessageWeight.Room, MessageWeight.Latest.plusNanos(1), 1)).isFailure,
      "the latest time has a key, and a later one has none")
    val longest = Outlook.values.map(outlook => MessageWeight.line(BlabberRows.message(stored.copy(outlooks = Vector(RecipientOutlook(MessageWeight.Handle, outlook))), 1))).max
    assertEquals(MessageWeight.line(BlabberRows.message(stored.copy(outlooks = stored.outlooks.take(1)), 1)), longest, "the outlook of the longest word")
  }

  test("the heaviest row weighs seven bytes for each byte of the body, 215 for each recipient, 116 for each outlook and about 2 080 besides; a System message is the heavier only where bodies are below 52 bytes") {
    def digits(value: Int): Int = value.toString.length
    for (body <- Vector(52, 8192, 16384, Limits.MaxBodyBytes); participants <- Vector(2, 4, 64, Limits.MaxParticipantsPerRoom); recipients <- Vector(1, 2, 16, Limits.MaxRecipients))
      assertEquals(MessageWeight.row(body, participants, recipients), 2070L + digits(body) + 7L * body + 215L * recipients + 116L * (participants - 1), (body, participants, recipients).toString)
    // The largest configuration, and the suites' own limits.
    assertEquals((MessageWeight.row(Limits.MaxBodyBytes, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients), MessageWeight.row(8192, 64, 16)), (7515817L, 70166L))
    assertEquals(MessageWeight.Alone, 41L)
    // Without a body to speak of, the heaviest message is a topic of 200 characters set by an agent session.
    val topic = MessageWeight.line(MessageWeight.system)
    assertEquals((topic, MessageWeight.row(1, 2, 1), MessageWeight.row(51, 2, 1), MessageWeight.row(52, 2, 1)), (2765L, topic, topic, 2767L))
  }

  test("a page is as many of the heaviest rows as one answer of the engine holds, the shape's most rows at the most: 256 at the example's limit of a body and 8 at bodies of 1 MiB on production's answers, where the first form's ten rows are beyond the answer; the recipients and the outlooks are counted at the most a configuration admits") {
    assertEquals(StoreShape.production(Production, 8192), StoreShape(1024, 256, 256, 256, Production, 8192))
    /** The page of a store that was served with this limit of a body and no larger one. */
    def page(answer: Long, body: Int): Int = StoreShape.production(answer, body).page(body)
    assertEquals((page(Production, 8192), page(Production, 65536), page(Production, Limits.MaxBodyBytes)), (256, 105, 8))
    // The first form: the answer bound over six bytes for each byte of a body, and nothing else of a row.
    val before = (Production / (6L * Limits.MaxBodyBytes)).toInt
    assertEquals((before, before * MessageWeight.row(Limits.MaxBodyBytes, 2, 1) > Production), (10, true))
    // The review's example: answers of 1 MiB and bodies of 16 384 bytes.
    assertEquals(page(MiB, 16384), 3)
    // The suites' shape reads its seven rows a statement, which production's answers hold of every body.
    assertEquals(Vector(8192, Limits.MaxBodyBytes).map(body => StoreShape(16, 5, 7, 1, Production, body).page(body)), Vector(7, 7))
    // Whatever the limit and the answer: a page fits, and one row more would not, unless the page is the most rows.
    for (answer <- Vector(MiB, 8 * MiB, Production, 1024 * MiB); body <- Vector(1, 1024, 8192, 65536)) {
      val (rows, row) = (page(answer, body), MessageWeight.row(body, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients))
      assert(rows >= 1 && rows * row <= answer && (rows == StoreShape.PageRows || (rows + 1) * row > answer), (answer, body, rows, row).toString)
    }
  }

  test("a page is counted from the larger of the store's record of the largest body and the limit of this configuration: a record above the limit makes the page smaller, one at or below it changes nothing; a record whose heaviest message one answer cannot hold is refused by that weight, the engine's bound and the record's name") {
    val shape = StoreShape.production(Production, 65536)
    assertEquals(Vector(1, 8192, 65536, 65537, 262144, Limits.MaxBodyBytes).map(shape.page), Vector(105, 105, 105, 105, 33, 8))
    // The review's construction: a store served with bodies of 1 MiB, the limit then lowered to 64 KiB. Counted from
    // the limit alone a page is 105 rows, and ten of the rows that the store holds are beyond the answer.
    assert(10 * MessageWeight.row(Limits.MaxBodyBytes, 2, 1) > Production)
    // The suites' seven rows a statement are within production's answers whatever the record.
    assertEquals(StoreShape(16, 5, 7, 1, Production, 8192).page(Limits.MaxBodyBytes), 7)
    // The engine's bound lowered below what the store has taken.
    val lowered = StoreShape.production(4 * MiB, 8192)
    assertEquals((lowered.page(8192), lowered.page(65536)), (17, 6))
    assertEquals(intercept[ConfigFault](lowered.page(Limits.MaxBodyBytes)).message,
      "the store's record of limits.bodyBytes, 1048576: a message it has admitted weighs up to 7515858 bytes in an answer of the store, and the store's engine takes answers of 4194304 bytes")
  }

  test("a limit of a body whose heaviest message one answer of the engine cannot hold is refused where the shape is built, however it is built, by the weight of that message as a point read returns it and the engine's bound; at that weight the page is one row") {
    val alone = MessageWeight.row(Limits.MaxBodyBytes, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients) + MessageWeight.Alone
    assertEquals(alone, 7515858L)
    assertEquals(StoreShape.production(alone, Limits.MaxBodyBytes).page(Limits.MaxBodyBytes), 1)
    assertEquals(intercept[ConfigFault](StoreShape.production(alone - 1, Limits.MaxBodyBytes)).message,
      "limits.bodyBytes: a message it admits weighs up to 7515858 bytes in an answer of the store, and the store's engine takes answers of 7515857 bytes")
    // The same limit at an answer of 1 MiB, in the suites' form of a shape; and the example's limit at the least
    // answer that holds its heaviest message, and at one byte less, by a change of a shape that was built.
    assertEquals(intercept[ConfigFault](StoreShape(16, 5, 7, 1, MiB, Limits.MaxBodyBytes)).message,
      "limits.bodyBytes: a message it admits weighs up to 7515858 bytes in an answer of the store, and the store's engine takes answers of 1048576 bytes")
    val least = StoreShape.production(233167L, 8192)
    assertEquals(least.page(8192), 1)
    assertEquals(intercept[ConfigFault](least.copy(maxAnswerBytes = 233166L)).message,
      "limits.bodyBytes: a message it admits weighs up to 233167 bytes in an answer of the store, and the store's engine takes answers of 233166 bytes")
    intercept[IllegalArgumentException](StoreShape.production(Production, 0))
  }

  test("a page of participants is far within an answer by the same count: with every text at the longest the service admits, the row of a session that left weighs 2 853 bytes in an answer, a person's 2 066 and the row of an acknowledged state 372 at the most, so 256 of each are 0.8 MiB") {
    val (agent, latest, heaviest) = (MessageWeight.Agent, MessageWeight.Latest, MessageWeight.TopicCharacter.toString)
    assert(Syntax.plainText(heaviest * Syntax.MaxAboutChars, Syntax.MaxAboutChars) && Syntax.plainText(heaviest * BlabberAuth.MaxDisplayNameChars, BlabberAuth.MaxDisplayNameChars))
    val session = Participant(Long.MaxValue, MessageWeight.Room, MessageWeight.Account, MessageWeight.Nick, ParticipantKind.Agent, "", Some(agent), Some(agent.sessionKey),
      heaviest * Syntax.MaxAboutChars, ParticipantState.Left, Accept.Room, Int.MaxValue, Some(latest), latest, Activity.Unknown, Some(latest), None)
    val person = session.copy(nick = Syntax.PersonNick, kind = ParticipantKind.Human, displayName = heaviest * BlabberAuth.MaxDisplayNameChars, agent = None, sessionKey = None,
      reportedAt = Some(latest))
    val descriptions = Vector(session, person).map(participant => MessageWeight.line(BlabberRows.participant(participant, Long.MaxValue)))
    val seen = (for (participant <- Vector(session, person); activity <- Activity.values.toVector) yield MessageWeight.line(BlabberRows.seen(participant.copy(activity = activity)))).max
    assertEquals((descriptions, seen), (Vector(2853L, 2066L), 372L))
    // The two ranges of a page, each answered by itself where their rows measure more than one call may hold.
    assertEquals((StoreShape.PageRows * descriptions.max, StoreShape.PageRows * seen), (730368L, 95232L))
    assert(StoreShape.PageRows * (descriptions.max + seen) < MiB)
  }
}
