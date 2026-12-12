package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ProblemPassages.Passage
import chronicle.PublicationFixtures.*
import chronicle.api.PassageInfo
import java.nio.charset.StandardCharsets.UTF_8

final class ClickHouseTransferPublicationPayloadTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("a product-written passage retains the opening bytes separately from the closed payload") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    val receipt = db.ingest("a", request(long(PassageStorage.rowsPerBatch + 36, PassageStorage.rowsPerBatch + 24)))
    var opening = Option.empty[Passage]
    var closing = Option.empty[Passage]
    val archive = new ForwardingArchive(db) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = db.publishProblems(claim, new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from) { (step, batch) =>
          opening = opening.orElse(batch.opened.find(_.ordinal == 0))
          closing = closing.orElse(batch.closed.find(_.ordinal == 0))
          write(step, batch)
        }
        def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = rows.pieces(from, stored)(write)
      })
    }
    assert(ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
    val open = opening.get
    val closed = closing.get
    assertNotEquals(open.initialSummary, closed.summary)
    assertEquals(closed.initialSummary, open.initialSummary)
    val reopened = started(fixture, fixture.engine())
    val pin = reopened.session("a", receipt.sessionId).view
    val served = store(reopened).reader.passages("a", receipt.sessionId, 0, 20, Some(pin)).passages
    assertEquals(served.count(_.id == closed.id), 1)
    val info = served.find(_.id == closed.id).get
    assertEquals(info, PassageStorage.info(closed))
    val actual = fixture.db.rows(s"SELECT value FROM ${ChronicleTables.Passages.name} WHERE passage_id = '${closed.id}'").map(_.text("value"))
    assertEquals(actual.size, 1)
    val inverse = Wire.decode(PassageInfo.codecJson, Wire.parse(actual.head))
    assertEquals(Wire.encode(PassageInfo.codecJson, inverse), Wire.encode(PassageInfo.codecJson, info))
    assertEquals(inverse.spanCount, closed.spanCount)
    assertEquals(inverse.summary.getBytes(UTF_8).toVector, open.initialSummary.getBytes(UTF_8).toVector)
  }}
}
