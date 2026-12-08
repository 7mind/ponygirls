package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressAck, CollectorProgressUpdate}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CountDownLatch, ExecutionException, FutureTask, TimeUnit}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, WriteUnit}

/** The collectors' reports on the MongoDB storage ([[MongoCollectorProgress]]): what the contract cannot arrange on
  * this store. What a report's unit reads and writes, and that one which is not newer moves no head; who may report;
  * what a document holds, and that one which is not this store's is never answered; the order of an owner's
  * collectors and whose they are, whatever the ids hold; the limit of an owner's collectors between two processes;
  * the precision of a time of receipt; a report beyond what a document holds. What every store has is
  * CollectorProgressContract's, whose MongoDB leg runs both cases. */
final class MongoCollectorsTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val at = Instant.parse("2026-10-26T00:00:00Z")
  private def report(id: String, sequence: Long): CollectorProgressUpdate =
    CollectorProgressUpdate(id, sequence, UUID.randomUUID(), CollectorPhase.Uploading, at.toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None)
  /** A storage of `of` over a store of its own, as a process has one, started. */
  private def started(fixture: MongoFixture, of: Config, seam: UnitSeam): MongoStorage = {
    val storage = fixture.storage(fixture.store(), of, Limits.production, seam)
    storage.start(ArchiveDeclaration.of(of, IndexProfileCatalog.current(of)), _ => ())
    storage
  }
  private def started(fixture: MongoFixture): MongoStorage = started(fixture, config, UnitSeam.none)
  /** The writing units that the store has committed. */
  private def head(storage: MongoStorage): Long = storage.reading(_.head)
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** The class and the state of the storage failure that `body` ends with. */
  private def failed(body: => Any): (StorageFailureClass, Option[String]) = {
    val error = intercept[Throwable](body)
    StorageFailure.classOf(error).getOrElse(throw error) -> StorageFailure.state(error)
  }
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  /** The median of the milliseconds that `work` took in `runs` runs, one after the other. */
  private def median(runs: Int)(work: Int => Unit): Double = {
    val took = (1 to runs).map { run => val began = System.nanoTime(); work(run); (System.nanoTime() - began) / 1e6 }.sorted
    took(runs / 2)
  }
  /** The statements of a report's unit and of a status, as the server names them ([[Statement.named]]): the read of
    * the owner's user, the read of the collector's kept sequence or of an owner's collectors, the count of an owner's
    * collectors, the collector's document put, and the change of the store's head. */
  private val User = "ch_users query"
  private val Read = "ch_collectors query"
  private val Count = "ch_collectors aggregate"
  private val Put = "ch_collectors update"
  private val Head = "ponygirls_store findAndModify"

  test("a collector's report is one unit, which writes the collector's document when the report is newer than the one kept: the owner's user, the kept sequence, the count of the owner's collectors, the document and the store's head for a collector the owner did not have, no count for one it has, and the two reads alone for a repeat or an older report, which move no head; no statement reads a collection without an index; only an enabled user reports, and what a disabled owner's collectors reported stays") { MongoFixture { fixture =>
    val storage = started(fixture)
    val collectors = storage.collectors
    val log = new StatementLog(fixture)
    try {
      def cost(what: String, expected: List[String], moved: Long)(work: => Unit): Unit = {
        val before = head(storage)
        val statements = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${statements.size}: ${statements.mkString("; ")}")
        assertEquals(statements.map(_.named).toList, expected, what)
        assert(!statements.exists(_.scanned), s"$what: $statements")
        assertEquals(head(storage) - before, moved, s"$what: the head")
      }
      val first = report("collector", 7)
      cost("CollectorProgressStore.update, a collector the owner did not have", List(User, Read, Count, Put, Head), 1)(assertEquals(collectors.update("a", first, at), CollectorProgressAck(7, true)))
      cost("CollectorProgressStore.update, a newer report of a collector", List(User, Read, Put, Head), 1)(assertEquals(collectors.update("a", first.copy(sequence = 9), at.plusSeconds(30)), CollectorProgressAck(9, true)))
      cost("CollectorProgressStore.update, a repeat", List(User, Read), 0)(assertEquals(collectors.update("a", first.copy(sequence = 9), at.plusSeconds(60)), CollectorProgressAck(9, false)))
      cost("CollectorProgressStore.update, an older report", List(User, Read), 0)(assertEquals(collectors.update("a", first, at.plusSeconds(90)), CollectorProgressAck(9, false)))
      cost("CollectorProgressStore.status", List(Read), 0)(assertEquals(collectors.status("a"), List(first.copy(sequence = 9) -> at.plusSeconds(30))))
      // Another owner's collector of the same id is its own; an owner the store does not know, or a disabled one, reports nothing.
      assertEquals(collectors.update("b", first, at), CollectorProgressAck(7, true))
      assertEquals((collectors.status("b"), collectors.status("a").map(_._1.sequence)), (List(first -> at), List(9L)))
      cost("CollectorProgressStore.update, an unknown owner", List(User), 0)(assertEquals(code(collectors.update("nobody", first, at)), "unauthorized"))
      assertEquals(collectors.status("nobody"), Nil)
      storage.writing(Users.enable(_, "b", false))
      cost("CollectorProgressStore.update, a disabled owner", List(User), 0)(assertEquals(code(collectors.update("b", first.copy(sequence = 8), at)), "unauthorized"))
      assertEquals(collectors.status("b"), List(first -> at), "what a disabled owner's collectors reported stays")
    } finally log.close()
    val runs = 51
    val newer = median(runs)(run => assertEquals(collectors.update("a", report("collector", 9L + run), at), CollectorProgressAck(9L + run, true)))
    val repeat = median(runs)(_ => assertEquals(collectors.update("a", report("collector", 9), at), CollectorProgressAck(9L + runs, false)))
    val status = median(runs)(_ => assertEquals(collectors.status("a").size, 1))
    println(f"chronicle-mongodb cost: CollectorProgressStore, medians of $runs: a newer report $newer%.1f ms, a repeat $repeat%.1f ms, status $status%.1f ms (load $load)")
  }}

  test("a collector's document holds the sequence as a 64-bit number, the report as the text of its wire JSON and the time of receipt in microseconds, under the owner's id and the collector's; a document that is not this store's is never answered: a report that the wire does not read, a sequence that is not the report's, a report of another collector than the document's key names and a missing field are each a storage failure of the class Fault, state stored-row") { MongoFixture { fixture =>
    val storage = started(fixture)
    val collectors = storage.collectors
    val beyond = 9007199254740993L
    val first = report("host/one", beyond).copy(counters = CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, beyond))
    assertEquals(collectors.update("a", first, at), CollectorProgressAck(beyond, true))
    val text = Wire.encode(CollectorProgressUpdate.codecJson, first).noSpaces
    assertEquals(fixture.db.rows("ch_collectors"), Vector[BsonDocument](Doc("_id" -> Doc.text("a/host%2Fone"), "sequence" -> Doc.long(beyond), "report" -> Doc.text(text), "received" -> Doc.long(at.getEpochSecond * 1000000L))))
    assertEquals(collectors.status("a"), List(first -> at))
    def planted(collector: String, change: BsonDocument => BsonDocument): Unit =
      storage.writing(_.in("ch_collectors").put(change(Doc("_id" -> Doc.text(s"b/$collector"), "sequence" -> Doc.long(1L), "report" -> Doc.text(Wire.encode(CollectorProgressUpdate.codecJson, report(collector, 1)).noSpaces), "received" -> Doc.long(0L)))))
    val broken = (StorageFailureClass.Fault, Some("stored-row"))
    planted("sound", identity)
    assertEquals(collectors.status("b").map(_._1.collectorId), List("sound"))
    planted("unread", _.append("report", Doc.text("{\"collectorId\":\"unread\"}")))
    assertEquals(failed(collectors.status("b")), broken)
    planted("unread", _.append("sequence", Doc.long(2L)))
    assertEquals(failed(collectors.status("b")), broken)
    planted("unread", _.append("report", Doc.text(Wire.encode(CollectorProgressUpdate.codecJson, report("another", 1)).noSpaces)))
    assertEquals(failed(collectors.status("b")), broken)
    planted("unread", document => { document.remove("received"); document })
    assertEquals(failed(collectors.status("b")), broken)
    // A newer report takes the document's place, whatever it held: the unit compares the sequence and reads no report.
    assertEquals(collectors.update("b", report("unread", 3), at), CollectorProgressAck(3, true))
    assertEquals(collectors.status("b").map(kept => kept._1.collectorId -> kept._1.sequence), List("sound" -> 1L, "unread" -> 3L))
  }}

  test("an owner's collectors are answered in the order of their ids' bytes whatever the ids hold, as PostgreSQL answers them by `ORDER BY collector_id` under the C collation, where the order of their keys has `a/b` before `a-b` and `a.b`; and they are the owner's own whatever the owners' ids hold: an id that begins another, holds the separator or its escape") { MongoFixture { fixture =>
    val owners = List("a", "a/b", "a%2Fb", "a%", "ab", "a0", "a.", "b")
    val of = config.copy(users = owners.map(owner => config.users.head.copy(id = owner, login = owner)))
    val collectors = started(fixture, of, UnitSeam.none).collectors
    val ids = List("a/b", "a.b", "a-b", "a%b", "a0", "a", "#1", "", "\uFF21", "\uD83D\uDE00")
    val ordered = List("", "#1", "a", "a%b", "a-b", "a.b", "a/b", "a0", "\uFF21", "\uD83D\uDE00")
    assertEquals(ids.sorted(using Keys.textOrder), ordered, "the ids in the order of their UTF-8 bytes")
    owners.foreach(owner => ids.foreach(id => assertEquals(collectors.update(owner, report(id, 1), at), CollectorProgressAck(1, true), s"$owner: $id")))
    assertEquals(fixture.db.rows("ch_collectors").map(_.getString("_id").getValue).filter(_.startsWith("b/")).map(_.stripPrefix("b/")),
      Vector("", "#1", "a", "a%25b", "a%2Fb", "a-b", "a.b", "a0", "\uFF21", "\uD83D\uDE00"), "the keys of an owner's collectors in the server's order")
    owners.foreach(owner => assertEquals(collectors.status(owner).map(_._1.collectorId), ordered, owner))
    // One owner's newer report is its own collector's alone.
    assertEquals(collectors.update("a", report("a/b", 2), at), CollectorProgressAck(2, true))
    assertEquals(owners.map(owner => collectors.status(owner).map(_._1.sequence).sum), 11L :: List.fill(owners.size - 1)(10L))
  }}

  /** A case's place after the work of a named unit and before the unit's end: `after` runs there, on the unit's thread. */
  private final class Meanwhile extends UnitSeam {
    @volatile var after: String => Unit = _ => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => { val answer = work(unit); after(name); answer }
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }

  test("the limit of an owner's collectors is of one state: of two processes that each report what would be the owner's hundredth collector, the one whose unit ends later is refused for the other writer and nothing of it exists; made again it finds a hundred and is refused `invalid`. Two processes that report one collector meet at its document: the one that writes it while the other's unit is open is refused there, and made again it finds the other's report") { MongoFixture { fixture =>
    val seam = new Meanwhile
    val storage = started(fixture, config, seam)
    val other = fixture.storage(config)
    val (collectors, others) = (storage.collectors, other.collectors)
    (1 to 99).foreach(number => assertEquals(collectors.update("a", report(s"collector-$number", 1), at), CollectorProgressAck(1, true)))
    // The other process's report is committed after this unit's work and before this unit's end.
    seam.after = name => if (name == Units.CollectorReport) { seam.after = _ => (); assertEquals(others.update("a", report("theirs", 1), at), CollectorProgressAck(1, true)) }
    assertEquals(failed(collectors.update("a", report("ours", 1), at))._1, StorageFailureClass.ConflictWithWriter)
    assertEquals(code(collectors.update("a", report("ours", 1), at)), "invalid")
    val kept = collectors.status("a").map(_._1.collectorId)
    assertEquals((kept.size, kept.contains("theirs"), kept.contains("ours")), (100, true, false))
    // A report of a collector the owner has is taken at the limit; a new one of another owner too.
    assertEquals(collectors.update("a", report("theirs", 2), at), CollectorProgressAck(2, true))
    assertEquals(others.update("b", report("ours", 1), at), CollectorProgressAck(1, true))

    // One collector: the other process's unit has written its document and is open.
    val (written, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val open = new FutureTask[Unit](() => other.writing { unit =>
      Collectors.put(unit, "c", report("same", 5), at)
      written.countDown()
      assert(release.await(30, TimeUnit.SECONDS))
    })
    val thread = new Thread(open, "mongo-collectors-test"); thread.setDaemon(true); thread.start()
    try {
      assert(written.await(30, TimeUnit.SECONDS))
      assertEquals(failed(collectors.update("c", report("same", 5), at.plusSeconds(1)))._1, StorageFailureClass.ConflictWithWriter)
      assertEquals(collectors.status("c"), Nil)
    } finally release.countDown()
    try open.get(30, TimeUnit.SECONDS) catch { case failed: ExecutionException => throw failed.getCause }
    assertEquals(collectors.update("c", report("same", 5), at.plusSeconds(1)), CollectorProgressAck(5, false))
    assertEquals(collectors.status("c").map(kept => kept._1.sequence -> kept._2), List(5L -> at))
  }}

  test("a time of receipt is kept in microseconds, cut and never rounded up, and one beyond what 64 bits of microseconds hold is refused before anything is written; a report beyond what a document holds fails its unit `unit-too-large`, and nothing of it exists") { MongoFixture { fixture =>
    val storage = started(fixture)
    val collectors = storage.collectors
    assertEquals(collectors.update("a", report("fine", 1), at.plusNanos(123456999L)), CollectorProgressAck(1, true))
    assertEquals(collectors.status("a").map(_._2), List(at.plusNanos(123456000L)))
    val before = head(storage)
    intercept[ArithmeticException](collectors.update("a", report("far", 1), Instant.MAX))
    // The id is in the document's key and in its report: twice nine MiB are more than a document holds.
    assertEquals(failed(collectors.update("a", report("c" * (9 * 1024 * 1024), 1), at))._1, StorageFailureClass.UnitTooLarge)
    assertEquals((head(storage), collectors.status("a").map(_._1.collectorId)), (before, List("fine")))
  }}
}
