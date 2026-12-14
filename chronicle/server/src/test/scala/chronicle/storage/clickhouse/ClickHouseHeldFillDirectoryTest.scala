package chronicle.storage.clickhouse

import chronicle.*
import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.{Incarnation, StageProgress}

/** The key page of the held fill walk: a union of four roles with an exclusive continuation, no authority. */
final class ClickHouseHeldFillDirectoryTest extends munit.FunSuite {
  import ChronicleKinds.{HeldPieces, HeldRestoreAnchor, HeldRestore, Tombstone}
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHousePiecesFillFixtures.{Owner, World}
  import ClickHouseSearchFillFixture.{load, slots}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val start = System.nanoTime()
    val before = load
    try ClickHouseFixture(run)
    finally println(f"held fill directory: $name ${(System.nanoTime() - start) / 1e9}%.3f s, load $before to $load")
  }

  import ClickHouseHeldFillPlants.{checkpoint, erased}
  private def tombstone(id: UUID): Row = Row(Tombstone.name, Tombstone.key(id), Owner, Columns.empty)
  /** The directory reads only keys, so these journal rows carry no restore. */
  private def restore(id: UUID): Row = Row(HeldRestore.name, HeldRestore.key(id), "restore", Columns.empty.copy(s1 = UUID.randomUUID().toString))
  private def anchor(id: UUID): Row =
    Row(HeldRestoreAnchor.name, ClickHouseHeldRestoreRows.anchorKey(id, Incarnation(1L, true), "version"), "anchor", Columns.empty)

  private def plant(w: World, rows: Row*): Unit = {
    w.storage.writing(view => rows.foreach(view.put))
    // Independent observation of the stored form, before any reader is called.
    rows.foreach(row => assertEquals(w.independent.readSnapshot((view, _, _, _) => view.get(row.kind, row.key)), Some(row)))
  }
  private def seek(w: World, after: Option[UUID], limit: Int): List[UUID] =
    w.storage.reading(view => ClickHouseHeldFillDirectory.page(view, after, limit))
  private def pages(w: World, limit: Int): List[List[UUID]] = {
    val found = List.newBuilder[List[UUID]]
    var after = Option.empty[UUID]
    var more = true
    while (more) {
      val page = seek(w, after, limit)
      if (page.isEmpty) more = false else { found += page; after = Some(page.last) }
    }
    found.result()
  }

  check("keys of every role cross the UUID sign boundary once; erase nonces and anchors name nothing") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val live = key.session
    val e = new Earlier(f, w)
    e.seal(live) // a live source with a proof checkpoint and a current restore row
    val ended = new UUID(Long.MinValue, 7L)
    val orphan = new UUID(Long.MaxValue, 7L)
    val journal = new UUID(-1L, -1L)
    val both = new UUID(Long.MinValue, 8L)
    val nonce = new UUID(0L, 99L)
    val anchored = new UUID(0L, 5L)
    plant(w, tombstone(ended), checkpoint(orphan), restore(journal), tombstone(both), checkpoint(both), erased(nonce), anchor(anchored))
    val expected = List(live, ended, orphan, journal, both).sortBy(_.toString)
    assert(expected.exists(_.getMostSignificantBits < 0) && expected.exists(_.getMostSignificantBits >= 0))

    assertEquals(seek(w, None, 128), expected)
    val two = pages(w, 2)
    assert(two.forall(_.size <= 2) && two.size == 3)
    assertEquals(two.flatten, expected)
    assertEquals(seek(w, Some(expected.last), 128), Nil)
    assertEquals(seek(w, Some(expected.head), 1), List(expected(1)))
    for (size <- List(0, 129)) assertEquals(intercept[DomainError](seek(w, None, size)).code, "invalid")

    // A source that is both live and ended has two answers: the page that holds it is refused whole, a later one is not.
    val before = slots(f)
    plant(w, tombstone(live))
    val slot = slots(f)
    intercept[StorageFailure](seek(w, None, 128)) match {
      case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => ()
      case other => fail(s"expected a stored-row fault, got $other")
    }
    assertEquals(seek(w, Some(expected.maxBy(_.toString)), 128), Nil)
    assertEquals(slots(f), slot)
    assert(slot > before)
  }

  private def rewritten(answer: WireAnswer)(change: JsonObject => JsonObject): WireAnswer = answer.copy(body = new String(answer.body, UTF_8).linesIterator.filter(_.nonEmpty).map { line =>
    Json.fromJsonObject(change(io.circe.parser.parse(line).toOption.flatMap(_.asObject).get)).noSpaces + "\n"
  }.mkString.getBytes(UTF_8))
  private def dropLast(value: Option[Json]): Json = Json.arr(value.flatMap(_.asArray).get.dropRight(1)*)

  check("a frame that lost its lookahead, its line or its admission never advances the cursor") { f =>
    val w = world(f)
    val ids = Vector(new UUID(0L, 1L), new UUID(0L, 2L), new UUID(0L, 3L))
    plant(w, ids.map(tombstone)*)
    @volatile var mode = "whole"
    val engine = f.over(under => new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = under.send(request)
        if (!ClickHouseFixture.text(request).contains("held-fill keys")) answer else mode match {
          case "lookahead" => rewritten(answer)(o => o.add("keys", dropLast(o("keys"))).add("roles", dropLast(o("roles"))))
          case "line" => answer.copy(body = Array.emptyByteArray)
          case "admission" => rewritten(answer)(_.add("admitted", Json.fromInt(0)).add("keys", Json.arr()).add("roles", Json.arr()))
          case _ => answer
        }
      }
    })
    val storage = f.storage(engine, w.config)
    def read(after: Option[UUID], limit: Int) = storage.reading(view => ClickHouseHeldFillDirectory.page(view, after, limit))
    assertEquals(read(None, 2), ids.take(2).toList)
    val before = slots(f)
    for ((broken, code) <- List("lookahead" -> "held-fill-directory-unproved", "line" -> "held-fill-directory-unproved", "admission" -> "read-budget")) {
      mode = broken
      assertEquals(intercept[DomainError](read(None, 2)).code, code, broken)
      // An empty frame has no lookahead to lose; the other two must not pass for the end either.
      if (broken != "lookahead") assertEquals(intercept[DomainError](read(Some(ids.last), 128)).code, code, broken)
    }
    mode = "whole"
    assertEquals(read(Some(ids(1)), 128), List(ids(2)))
    assertEquals(slots(f), before)
  }
}

/** The stored forms the key page and the walk's orphan cases plant, each read back independently by its case. */
private[clickhouse] object ClickHouseHeldFillPlants {
  private def digest = "0" * 64
  /** A checkpoint as the proof journal writes one. */
  def checkpoint(id: UUID): Row = {
    val cursor = HeldPiecesJournal.Cursor(id, UUID.randomUUID(), 0L, HeldPiecesJournal.Phase.Seal)
    val row = HeldPiecesWork.Row(cursor, UUID.randomUUID(), "0" * 128, 0L, StageProgress(0, digest), HeldPiecesProof.Pairs(0, digest), "", 0, true, None)
    ClickHouseHeldPiecesRows.entry(id, UUID.randomUUID(), Some(row))
  }
  /** The nonce of a logical erase: a row with no checkpoint. */
  def erased(id: UUID): Row = ClickHouseHeldPiecesRows.entry(id, UUID.randomUUID(), None)
}
