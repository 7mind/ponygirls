package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.WriteUnit

/** What the ingest and the reads of content cost on this store, measured: run by hand on a server of its own,
  * `chronicleServer/Test/runMain chronicle.storage.mongodb.MongoContentMeasurement` under
  * `nix/tests/with-owned-mongodb.py`. A database of its own under production's limits; each line has what was done,
  * its time (a median where it says so) and the host's load. No case of a lane: it holds nothing and takes minutes. */
object MongoContentMeasurement {
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](work: => A): (A, Double) = { val from = System.nanoTime(); val value = work; (value, (System.nanoTime() - from) / 1000000.0) }
  private def median(times: Seq[Double]): String = f"${times.sorted.apply(times.size / 2)}%.1f"
  private def line(id: String, text: String): String = Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(id), "text" -> Json.fromString(text)).noSpaces
  /** A request of the messages `(id, text)`, with one raw file of a record for each. */
  private def request(source: SourceIdentity, expected: Int, messages: Vector[(String, String)]): IngestRequest = {
    val raw = ("""{"type":"session","id":"s","version":3}""" +: messages.map((id, text) => line(id, text))).mkString("", "\n", "\n")
    Fixtures.snapshot().copy(source = source, expectedRevision = expected, digest = Wire.hash(raw), files = List(RawFile("session.jsonl", Wire.hash(raw), raw)),
      messages = messages.zipWithIndex.map { case ((id, text), index) => Message(id, None, if (index % 2 == 0) "user" else "assistant", text, None, index + 1) }.toList)
  }
  private def identity(): SourceIdentity = SourceIdentity(UUID.randomUUID().toString, "native", SourceFormat.Pi, "session", None)
  /** The units that an ingest made, counted by the storage's seam. */
  private final class Counted extends UnitSeam {
    @volatile var units = 0
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = { units += 1; work }
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }

  def main(arguments: Array[String]): Unit = MongoFixture { fixture =>
    val config = Fixtures.config().copy(maxMessages = 200000, maxFileBytes = 1L << 30)
    val seam = new Counted
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    def say(what: String): Unit = println(s"chronicle-mongodb content: $what; load $load")
    def ingested(what: String, made: IngestRequest): UUID = {
      val bytes = made.messages.map(_.text.getBytes(UTF_8).length.toLong).sum + made.files.map(_.content.getBytes(UTF_8).length.toLong).sum
      val before = seam.units
      val (receipt, millis) = timed(storage.ingest("a", made))
      say(f"ingest, $what (${made.messages.size} messages, ${bytes / 1048576.0}%.1f MiB of texts and raw): ${seam.units - before} units that may write, $millis%.0f ms")
      receipt.sessionId
    }
    val words = Vector("alpha", "beta", "gamma", "delta", "kappa", "lambda", "omega", "привет", "мир", "данные", "строка", "поиск")
    val random = new scala.util.Random(11L)
    def prose(count: Int): String = Vector.fill(count)(words(random.nextInt(words.size))).mkString(" ")
    // A small ingest, and an append to it: medians of 51.
    val small = Vector.tabulate(20)(index => s"m$index" -> prose(40))
    val firsts = (0 until 51).map(_ => timed(storage.ingest("a", request(identity(), 0, small)))._2)
    say(s"ingest, a first revision of 20 messages of 300 bytes: one unit, median of 51: ${median(firsts)} ms")
    val of = identity()
    storage.ingest("a", request(of, 0, small))
    val appends = (1 to 51).map(head => timed(storage.ingest("a", request(of, head, small ++ Vector.tabulate(2 * head)(index => s"a$index" -> prose(40)))))._2)
    say(s"ingest, an append of 2 messages: one unit, median of 51: ${median(appends)} ms")
    // Larger ones, once each.
    val many = ingested("10 000 messages of 300 bytes", request(identity(), 0, Vector.tabulate(10000)(index => s"m$index" -> prose(40))))
    ingested("100 101 messages without a text", request(identity(), 0, Vector.tabulate(100101)(index => s"m$index" -> "")))
    val scanned = ingested("50 000 messages of 1 KiB", request(identity(), 0, Vector.tabulate(50000)(index => s"m$index" -> (prose(150) + (if (index % 500 == 0) " rareneedle" else "") + " common"))))
    val giant = ingested("one message of 20 MiB of two-byte letters", request(identity(), 0, Vector("big" -> ("яблоко " * (20 * 1024 * 1024 / 13)))))
    // Reads: medians of 21.
    def read(what: String)(work: => Any): Unit = { work; say(s"$what: median of 21: ${median((0 until 21).map(_ => timed(work)._2))} ms") }
    val view = ContentView(1, None)
    read("session")(storage.session("a", many))
    read("messages, a page of 100 at 0 of 10 000")(storage.messages("a", many, 0, 100, None))
    read("messages, a page of 100 at 9 900 of 10 000, admitted")(storage.messages("a", many, 9900, 100, None, ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = () })))
    read("messages, a page of 100 of 1 KiB each at 49 900 of 50 000")(storage.messages("a", scanned, 49900, 100, Some(view)))
    read("locateMessage, the last of 50 000")(storage.locateMessage("a", scanned, view, "m49999"))
    read("statuses, a page of 100 of 107 jobs of the reader")(storage.statuses("a", 0, 100))
    read("messages, the message of 20 MiB")(storage.messages("a", giant, 0, 1, Some(view)))
    read("Find, a literal that no message of 50 000 holds (59 MiB of folds)")(storage.searchSessionMessages("a", scanned, view, "absent-literal", None, 100))
    read("Find, a literal that every 500th of 50 000 holds, a page of 100")(storage.searchSessionMessages("a", scanned, view, "RARENEEDLE", None, 100))
    read("Find, a literal that every message holds, a page of 100")(storage.searchSessionMessages("a", scanned, view, "common", None, 100))
    read("Find, a literal that the message of 20 MiB does not hold")(storage.searchSessionMessages("a", giant, view, "absent-literal", None, 100))
    read("context, 2048 bytes a side across four messages")(storage.readMessageContext("a", scanned, view, Span("m500", 0, 0), 2048, 2048))
    read("context, 64 bytes a side in the message of 20 MiB")(storage.readMessageContext("a", giant, view, Span("big", 13 * 700000, 13 * 700000 + 12), 64, 64))
  }
}
