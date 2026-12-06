package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** The collectors' progress on the ClickHouse storage (slice A4a of the design; `ClickHouseCollectorProgress`): what a
  * report costs and that a report which is not newer sends no block; who may report; and the limit of an owner's
  * collectors between two engines, where PostgreSQL has a lock of the owner. What every store has of the reports is
  * CollectorProgressContract's, whose ClickHouse leg runs both of its cases. */
final class ClickHouseCollectorsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val at = Instant.parse("2026-10-26T00:00:00Z")
  private def report(id: String, sequence: Long): CollectorProgressUpdate =
    CollectorProgressUpdate(id, sequence, UUID.randomUUID(), CollectorPhase.Uploading, at.toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None)
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }

  test("a collector's report is one unit, which writes the collector's row when the report is newer than the one kept: six statements and a block of one row for a collector the owner did not have, four for one it has, and two statements and no block for a repeat or an older report; only an enabled user reports") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val collectors = new ClickHouseCollectorProgress(storage)
    val reads = List("opening read", "several reads")
    def cost(what: String, expected: List[String], blocks: Int)(work: => Unit): Unit = {
      val before = slots(fixture)
      val started = System.nanoTime(); val statements = sent(wire)(work); val millis = (System.nanoTime() - started) / 1000000
      println(s"chronicle-clickhouse cost: $what: ${statements.size}: ${statements.mkString(", ")}; ${slots(fixture) - before} blocks; $millis ms (one run; load ${java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')})")
      assertEquals(statements, expected, what)
      assertEquals(slots(fixture) - before, blocks.toLong, s"$what: blocks")
    }
    val first = report("collector", 7)
    // The engine's statement follows the storage's own, which counts the owner's collectors.
    cost("CollectorProgressStore.update, a collector the owner did not have", reads ++ List("statement: collectors of an owner", ClickHouseFixture.Floor, "block", "read-back"), 1)(assertEquals(collectors.update("a", first, at), CollectorProgressAck(7, true)))
    assertEquals(fixture.db.rows(s"SELECT count() AS rows FROM control WHERE seq = ${slots(fixture)} AND kind != 'commit'").head.whole("rows"), 1L)
    cost("CollectorProgressStore.update, a newer report of a collector", reads ++ List("block", "read-back"), 1)(assertEquals(collectors.update("a", first.copy(sequence = 9), at.plusSeconds(30)), CollectorProgressAck(9, true)))
    cost("CollectorProgressStore.update, a repeat", reads, 0)(assertEquals(collectors.update("a", first.copy(sequence = 9), at.plusSeconds(60)), CollectorProgressAck(9, false)))
    cost("CollectorProgressStore.update, an older report", reads, 0)(assertEquals(collectors.update("a", first, at.plusSeconds(90)), CollectorProgressAck(9, false)))
    cost("CollectorProgressStore.status", List("opening read", "range of ch.collector"), 0)(assertEquals(collectors.status("a"), List(first.copy(sequence = 9) -> at.plusSeconds(30))))
    // Another owner's collector of the same id is its own; an owner the store does not know, or a disabled one, reports nothing.
    assertEquals(collectors.update("b", first, at), CollectorProgressAck(7, true))
    assertEquals((collectors.status("b"), collectors.status("a").map(_._1.sequence)), (List(first -> at), List(9L)))
    assertEquals(intercept[DomainError](collectors.update("nobody", first, at)).code, "unauthorized")
    // A collector's id that no key of this store holds is refused, as the port's caller refuses one beyond 128 characters.
    assertEquals(intercept[DomainError](collectors.update("a", first.copy(collectorId = "c" * (Keys.MaxText + 1)), at)).code, "invalid")
    store(storage).disable("b")
    cost("CollectorProgressStore.update, a disabled owner", reads, 0)(assertEquals(intercept[DomainError](collectors.update("b", first.copy(sequence = 8), at)).code, "unauthorized"))
    assertEquals(collectors.status("b"), List(first -> at), "what a disabled owner's collectors reported stays")
  }}

  test("an owner's collectors are answered in the order of their ids' bytes whatever the ids hold, as PostgreSQL answers them by `ORDER BY collector_id` under the C collation: a key of this store writes an id's `/` as `%2F`, its `%` as `%25` and an empty id as `%`, so the keys' own order has `a/b` before `a-b` and `a.b` and the empty id after `#1`, the other way round than the ids' bytes") { ClickHouseFixture { fixture =>
    val collectors = new ClickHouseCollectorProgress(started(fixture))
    val ids = List("a/b", "a.b", "a-b", "a%b", "a0", "a", "#1", "", "\uFF21", "\uD83D\uDE00")
    ids.foreach(id => assertEquals(collectors.update("a", report(id, 1), at), CollectorProgressAck(1, true), id))
    val ordered = List("", "#1", "a", "a%b", "a-b", "a.b", "a/b", "a0", "\uFF21", "\uD83D\uDE00")
    assertEquals(ids.sorted(using Claims.textOrder), ordered, "the ids in the order of their UTF-8 bytes")
    assertEquals(ids.map(Keys.text).sorted(using Claims.textOrder).map(Keys.textOf), List("#1", "", "a", "a%b", "a/b", "a-b", "a.b", "a0", "\uFF21", "\uD83D\uDE00"), "the ids in the order of their keys")
    assertEquals(collectors.status("a").map(_._1.collectorId), ordered)
  }}

  test("the limit of an owner's collectors is of one head: of two engines that each report what would be the owner's hundredth collector, one makes it and the other's unit is refused for the other writer; made again it finds a hundred and is refused `invalid`, and the owner has a hundred") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val storage = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    storage.start(declared(), _ => ())
    val other = started(fixture)
    val (collectors, others) = (new ClickHouseCollectorProgress(storage), new ClickHouseCollectorProgress(other))
    (1 to 99).foreach(number => collectors.update("a", report(s"collector-$number", 1), at))
    // The other engine's report lands after this unit's opening read and before its work.
    gate.inside = name => if (name == Units.CollectorReport) { gate.inside = _ => (); assertEquals(others.update("a", report("theirs", 1), at), CollectorProgressAck(1, true)) }
    assertEquals(tried(collectors.update("a", report("ours", 1), at)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(intercept[DomainError](collectors.update("a", report("ours", 1), at)).code, "invalid")
    assertEquals((collectors.status("a").size, collectors.status("a").map(_._1.collectorId).contains("theirs"), collectors.status("a").map(_._1.collectorId).contains("ours")), (100, true, false))
    // A report of a collector the owner has is taken at the limit; a new one of another owner too.
    assertEquals(collectors.update("a", report("theirs", 2), at), CollectorProgressAck(2, true))
    assertEquals(others.update("b", report("ours", 1), at), CollectorProgressAck(1, true))
  }}
}
