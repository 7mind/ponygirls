package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json

/** The read budget's measure on the ClickHouse storage. PostgreSQL measures a selected row inside the database, and
  * ReadBudgetPostgresTest holds its statements to the corpus that pins the measure (ReadBudgetCorpus). This storage
  * measures a row once, when it stores it, by the port's own function, and charges a read the stored number before
  * it fetches the row: what is held here is that the number stored for a row is the port's measure of the row as a
  * read returns it, for every string of the corpus as a message's text, as a description's values and as a tag. */
final class ReadBudgetClickHouseTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  protected def adapter: StoreAdapter = ClickHouseAdapter
  private val strings = ReadBudgetCorpus.strings.flatMap(_.json.asString)

  test("BA specified: a message's row costs a read what the port's measure gives the row a read returns, for every string of the corpus as its text; a page's charge is its rows' stored costs") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val original = request(strings)
    val id = storage.ingest("a", original).sessionId
    val stored = SnapshotProjection(original).messages
    val charged = new Charged
    val page = storage.messages("a", id, 0, 100, None, charged.budget)
    assertEquals(page.messages, stored)
    assertEquals(charged.taken, List(viewCharge(1, None), countCharge("message_count", strings.size) + stored.map(messageRow).sum))
    // Each row by itself, and the number the store keeps for it.
    val kept = storage.reading(view => Content.sizes(view, Content.Held("a", revisionOf(storage, id, 1)), 0, strings.size)).map(_.cost)
    ReadBudgetCorpus.strings.zip(page.messages).zip(kept).foreach { case ((value, message), cost) =>
      val one = new Charged
      assertEquals(storage.messages("a", id, page.messages.indexOf(message), 1, Some(ContentView(1, None)), one.budget).messages, List(message), value.label)
      val row = ReadBudget.bytes(Json.obj("value" -> Wire.encode(Message.codecJson, message)))
      assertEquals((one.taken.last - countCharge("message_count", strings.size), cost), (row, row), value.label)
    }
    // The text of a message costs what the corpus says of its string, within the row around it.
    val around = messageRow(stored.head.copy(text = "")) - 2L
    ReadBudgetCorpus.strings.zip(stored).foreach { (value, message) =>
      if (message.text == value.json.asString.get) assertEquals(messageRow(message.copy(id = stored.head.id, role = stored.head.role)) - around, value.bytes, value.label)
    }
  }}
  test("BA specified: a description's row costs a read what the port's measure gives the row a read returns, for every string of the corpus as its title, its project and a tag") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    strings.filter(text => SnapshotProjection.text(text).length <= 128).foreach { text =>
      val original = Fixtures.snapshot()
      val described = original.copy(metadata = original.metadata.copy(title = text, project = Some(text), tags = List(text)))
      val id = storage.ingest("a", described).sessionId
      val open = storage.readSession("a", id, None)
      assertEquals(open.session.metadata, SnapshotProjection(described).metadata)
      val charged = new Charged
      assertEquals(storage.readSession("a", id, None, charged.budget), open)
      assertEquals(charged.taken, List(viewCharge(1, None), descriptionRow(open.session)), text.map(char => f"U+${char.toInt}%04X").mkString(" "))
      assertEquals(revisionOf(storage, id, 1).described, descriptionRow(open.session) - ReadBudget.bytes(Json.obj("owner" -> Json.fromString("a"), "revision" -> Json.fromInt(1), "indexed" -> Json.Null)))
    }
  }}
  test("BA specified: a job's row costs a status page what the port's measure gives the row the page returns") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val original = Fixtures.snapshot()
    storage.ingest("a", original); storage.ingest("a", original.copy(requestId = java.util.UUID.randomUUID(), expectedRevision = 1)); storage.ingest("a", Fixtures.snapshot())
    val open = storage.statuses("a", 0, 100)
    assertEquals(open.jobs.map(_.state).sortBy(_.toString), List(JobState.Failed, JobState.Queued, JobState.Queued))
    val charged = new Charged
    assertEquals(storage.statuses("a", 0, 100, charged.budget), open)
    assertEquals(charged.taken, List(countCharge("count", 3) + open.jobs.map(jobRow).sum))
    open.jobs.zipWithIndex.foreach { (job, index) =>
      val one = new Charged
      assertEquals(storage.statuses("a", index, 1, one.budget).jobs, List(job)); assertEquals(one.taken, List(countCharge("count", 3) + jobRow(job)))
    }
  }}
}
