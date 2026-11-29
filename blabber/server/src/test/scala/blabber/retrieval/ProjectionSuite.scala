package blabber.retrieval

import blabber.domain.*
import blabber.storage.SearchSource
import java.time.Instant
import ponygirls.retrieval.*

final class ProjectionSuite extends munit.FunSuite {
  private val at = Instant.parse("2026-11-27T16:00:00Z")
  private val room = Room("deploy-sync", "", 30, 7, "alice", at, None)
  private def message(to: Vector[Recipient], body: String, kind: MessageKind = MessageKind.Chat): Message =
    Message(room.id, 7, kind, "alice", Some(Sender(1, "alice/api", ParticipantKind.Agent)), Some(AgentInfo("", "", "pi", "a1", "", "")), None, to, body, None, at)

  test("a body is cut into chunks of at most maxChunkBytes UTF-8 bytes on code point boundaries, each with its UTF-16 offsets") {
    val body = "ab😀cdé" // 1+1+4+1+1+2 bytes; the emoji is two UTF-16 units
    val chunks = MessageProjection.chunks(body, 4)
    assertEquals(chunks.map(c => (c.text, c.provenance.start, c.provenance.end)), List(("ab", Some(0), Some(2)), ("😀", Some(2), Some(4)), ("cdé", Some(4), Some(7))))
    assertEquals(chunks.map(_.text).mkString, body)
    assert(chunks.forall(_.text.getBytes("UTF-8").length <= 4))
    assertEquals(MessageProjection.chunks(body, 8192).map(c => (c.text, c.provenance.start, c.provenance.end)), List((body, Some(0), Some(body.length))))
  }

  test("U13-06: no body of at most bodyBytes is cut into more chunks than maxChunks; alternating 1- and 4-byte code points reach it") {
    val budget = 600
    /** The longest prefix of `unit` repeated that fits the budget. */
    def filled(unit: String): String = {
      val out = new java.lang.StringBuilder
      Iterator.continually(unit.codePoints().toArray.toVector).flatten.takeWhile { point =>
        val fits = out.toString.getBytes("UTF-8").length + new String(Character.toChars(point)).getBytes("UTF-8").length <= budget
        if (fits) out.appendCodePoint(point)
        fits
      }.foreach(_ => ())
      out.toString
    }
    for (maxChunkBytes <- Vector(4, 5, 7, 16)) {
      val bound = MessageProjection.maxChunks(budget, maxChunkBytes)
      Vector(filled("a😀"), filled("a" * (maxChunkBytes - 3) + "😀"), filled("a"), filled("é"), filled("€"), filled("😀")).foreach { body =>
        assert(body.getBytes("UTF-8").length <= budget)
        val count = MessageProjection.chunks(body, maxChunkBytes).size
        assert(count <= bound, s"$maxChunkBytes: $count > $bound")
      }
    }
    assertEquals(MessageProjection.chunks(filled("a😀"), 4).size.toLong, MessageProjection.maxChunks(budget, 4) - 1)
  }

  test("a room message is for its room; a direct message for each party and for others' direct messages; nothing but the body is text") {
    val policy = ProjectionPolicy(8192)
    val roomMessage = MessageProjection.of(policy, room, message(Vector.empty, "harbour"))
    assertEquals((roomMessage.id, roomMessage.version, roomMessage.audience), (SearchSource.id("deploy-sync", 7), policy.id, Set("r:deploy-sync")))
    assertEquals(roomMessage.attributes.map(a => a.key.value -> a.value.value).toMap,
      Map("room" -> "deploy-sync", "direct" -> "false", "senderOwner" -> "alice", "senderKind" -> "agent"))
    assertEquals(roomMessage.chunks.map(_.text), List("harbour"))
    assertEquals(roomMessage.expiresAt, Some(EpochSeconds.fromInstant(at.plusSeconds(30L * 86400))))
    assertEquals((roomMessage.eligible, roomMessage.archived, roomMessage.owners), (true, false, Set("alice")))
    val direct = MessageProjection.of(policy, room, message(Vector(Recipient(2, "bob", "bob/reviewer"), Recipient(3, "alice", "alice/second")), "harbour"))
    assertEquals(direct.audience, Set("d:deploy-sync:bob", "d:deploy-sync:alice", "x:deploy-sync"))
    intercept[IllegalArgumentException](MessageProjection.of(policy, room, message(Vector.empty, "topic", MessageKind.System).copy(sender = None, agent = None,
      event = Some(SystemEvent.Topic))))
    assertNotEquals(ProjectionPolicy(4096).id, policy.id)
  }
}
