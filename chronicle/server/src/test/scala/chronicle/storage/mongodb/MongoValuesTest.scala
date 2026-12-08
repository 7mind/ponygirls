package chronicle.storage.mongodb

import chronicle.*
import io.circe.Json
import java.util.UUID
import org.bson.RawBsonDocument
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, MongoStore}
import scala.util.Random

/** The values of accepted work and of kept partial answers on the MongoDB storage (Values): how a value is cut, what
  * its chunks are as documents and where they are kept, that a value is read through its name alone and held to the
  * chunks the name states, and the bounds of a chunk and of a value, with production's numbers. What names a value
  * and when its chunks are written and deleted is MongoLedgerTest's and MongoWorkTest's. */
final class MongoValuesTest extends MongoCheckpointCases {
  /** One character of two UTF-16 units. */
  private val pair = "\uD83D\uDE00"

  test("a value is cut into chunks of at most the bound's UTF-16 units, none of which ends inside a character, and the chunks in their order are the value") {
    assertEquals(Values.cut("", 4), Vector.empty)
    assertEquals(Values.cut("abcd", 4), Vector("abcd"))
    assertEquals(Values.cut("abcde", 4), Vector("abcd", "e"))
    assertEquals(Values.cut("abc" + pair + "d", 4), Vector("abc", pair + "d"), "a chunk that would end inside a character ends before it")
    assertEquals(Values.cut(pair * 3, 2), Vector(pair, pair, pair))
    assertEquals(Values.cut(pair * 3, 3), Vector(pair, pair, pair))
    assertEquals(Values.cut("a" + pair * 2, 3), Vector("a" + pair, pair))
    assertEquals(Values.cut("ab\uDE00c", 2), Vector("ab", "\uDE00c"), "a unit that is half of no character is cut as any unit")
    val random = new Random(20261208L)
    val alphabet = Vector("a", "\u00E9", "\u20AC", pair, "\"", "\\")
    (1 to 200).foreach { _ =>
      val text = Vector.fill(random.nextInt(40))(alphabet(random.nextInt(alphabet.size))).mkString
      val bound = 2 + random.nextInt(7)
      val chunks = Values.cut(text, bound)
      assertEquals(chunks.mkString, text)
      assert(chunks.forall(chunk => chunk.nonEmpty && chunk.length <= bound), s"$bound: $chunks")
      assert(chunks.forall(chunk => !Character.isHighSurrogate(chunk.last) && !Character.isLowSurrogate(chunk.head)), s"$bound: $chunks")
      assert(chunks.dropRight(1).forall(_.length >= bound - 1), s"$bound: a chunk before the last is short of its bound by the half of a character at the most: $chunks")
    }
    assertEquals(intercept[IllegalArgumentException](Values.cut("abc", 1)).getMessage, "requirement failed: a chunk holds a character whole")
  }

  test("the bounds of the values: in production a chunk of 2^20 UTF-16 units and a value of 16 chunks, a window of 10 000 parts, 256 candidates of a reuse and 4096 documents removed of ended jobs in a unit; a chunk holds a character whole, the largest chunk that the limits admit is a document below 8 MiB, and what a unit removes of ended jobs holds a window with its kept parts") {
    assertEquals(CheckpointLimits.production, CheckpointLimits(chunkChars = 1048576, valueChunks = 16, windowParts = 10000, candidates = 256, superseded = 4096))
    assertEquals(Limits.production.jobs.checkpoints, CheckpointLimits.production)
    val most = (8 * 1024 * 1024 - 4096) / 3
    assertEquals(CheckpointLimits(most, 1, 1, 1, 2).chunkChars, most)
    assertEquals(intercept[IllegalArgumentException](CheckpointLimits(most + 1, 1, 1, 1, 2)).getMessage, "requirement failed: a chunk's document is at most 8 MiB")
    assertEquals(intercept[IllegalArgumentException](CheckpointLimits(1, 1, 1, 1, 2)).getMessage, "requirement failed: a chunk holds a character whole")
    List[() => CheckpointLimits](() => CheckpointLimits(2, 0, 1, 1, 2), () => CheckpointLimits(2, 1, 0, 1, 2), () => CheckpointLimits(2, 1, 1, 0, 2)).foreach { limits =>
      assertEquals(intercept[IllegalArgumentException](limits()).getMessage, "requirement failed: a value has a chunk, a window a part and a reuse a candidate")
    }
    assertEquals(CheckpointLimits(2, 16, 1, 1, 17).superseded, 17)
    List[() => CheckpointLimits](() => CheckpointLimits(2, 16, 1, 1, 16), () => CheckpointLimits(2, 1, 1, 1, 1), () => CheckpointLimits(2, 1, 1, 1, Int.MaxValue)).foreach { limits =>
      assertEquals(intercept[IllegalArgumentException](limits()).getMessage, "requirement failed: what one unit removes of ended jobs holds a window with its kept parts")
    }
  }

  test("the largest chunk that the limits admit, of characters of three bytes a unit under the longest key, is a document below 8 MiB, half of what a document holds") {
    val most = (8 * 1024 * 1024 - 4096) / 3
    val longest = Values.ofWork(Coordinates(UUID.randomUUID(), UUID.randomUUID(), IndexingStage.Publication, Int.MaxValue, Int.MaxValue)).key(Int.MaxValue)
    val document = Doc("_id" -> Doc.text(longest), "text" -> Doc.text("\u20AC" * most))
    val bytes = new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.remaining()
    assert(bytes <= 8 * 1024 * 1024 && bytes > 8 * 1024 * 1024 - 4096, bytes.toString)
    assertEquals(MongoStore.DocumentBytes, 2 * 8 * 1024 * 1024)
  }

  test("the chunks of a value are documents under the key of the document that names it, with the kind of that document after the job and the chunk's number: of accepted work under <job>/work/<run>/<stage>/<window>/<part>/<n>, of a window's kept parts under <job>/kept/<run>/<epoch>/<window>/<n>; written they are a document and an index entry each, read back in the order of their numbers they are the value, and removed they are gone, a value alone") { MongoFixture { fixture =>
    val storage = started(fixture)
    assertEquals(fixture.indexes("ch_values"), Set.empty)
    val (job, run) = (UUID.randomUUID(), UUID.randomUUID())
    val work = Values.ofWork(Coordinates(job, run, IndexingStage.Embedding, 3, 1))
    val window = Values.ofWindow(job, run, 2L, 7)
    val text = "{\"vectors\":[[1.0E-10,-0.0]],\"" + pair + "\":\"\u20AC\"}"
    val chunks = Values.cut(text, 4)
    val writes = Values.writing(work, chunks)
    assertEquals((chunks.size > 3, writes.documents, writes.indexEntries), (true, chunks.size.toLong, chunks.size.toLong))
    val before = head(storage)
    storage.writing { unit => writes.write(unit); Values.writing(window, Vector("kept")).write(unit) }
    assertEquals(head(storage), before + 1, "a value is written by the unit that names it")
    assertEquals(rows(fixture, Values.collection), Vector(Doc("_id" -> Doc.text(s"$job/kept/$run/${nineteen(2L)}/${ten(7)}/${ten(0)}"), "text" -> Doc.text("kept"))) ++
      chunks.zipWithIndex.map((chunk, number) => Doc("_id" -> Doc.text(s"$job/work/$run/Embedding/${ten(3)}/${ten(1)}/${ten(number)}"), "text" -> Doc.text(chunk))))
    assertEquals(storage.reading(unit => (Values.read(unit, work, chunks.size), Values.read(unit, window, 1))), (text, "kept"))
    // The value of another part, of another window, of another run and of another job is another range of keys.
    val others = List(Coordinates(job, run, IndexingStage.Embedding, 3, 2), Coordinates(job, run, IndexingStage.Embedding, 4, 1), Coordinates(job, run, IndexingStage.Annotation, 3, 1),
      Coordinates(job, UUID.randomUUID(), IndexingStage.Embedding, 3, 1), Coordinates(UUID.randomUUID(), run, IndexingStage.Embedding, 3, 1)).map(Values.ofWork)
    assertEquals(storage.reading(unit => others.map(Values.read(unit, _, 0))), List.fill(others.size)(""))
    val removal = Values.removing(work, chunks.size)
    assertEquals((removal.documents, removal.indexEntries, Values.removing(work, 0)), (chunks.size.toLong, chunks.size.toLong, JobWrites.none))
    storage.writing(removal.write)
    assertEquals(keys(fixture, Values.collection), Vector(window.key(0)))
    assertEquals(storage.reading(Values.read(_, window, 1)), "kept")
  }}

  test("a value is held to the chunks that its name states: chunks that are not all there, that are more than the name says, that do not follow one another from 0, or that are no text are a fault of the store, stored-row, and never a value") { MongoFixture { fixture =>
    val storage = started(fixture)
    val place = Values.ofWindow(UUID.randomUUID(), UUID.randomUUID(), 0L, 0)
    storage.writing(Values.writing(place, Vector("ab", "cd", "ef")).write)
    def read(chunks: Int): (StorageFailureClass, Option[String]) = failed(storage.reading(Values.read(_, place, chunks)))
    assertEquals(storage.reading(Values.read(_, place, 3)), "abcdef")
    assertEquals(List(2, 4, 0).map(read), List.fill(3)((StorageFailureClass.Fault, Some("stored-row"))))
    storage.writing(unit => { Values.collection.in(unit).delete(place.key(1)); () })
    assertEquals(List(3, 2).map(read), List.fill(2)((StorageFailureClass.Fault, Some("stored-row"))), "a gap")
    storage.writing(_.in("ch_values").put(Doc("_id" -> Doc.text(place.key(1)), "text" -> Doc.int(7))))
    assertEquals(read(3), (StorageFailureClass.Fault, Some("stored-row")))
    storage.writing(_.in("ch_values").put(Doc("_id" -> Doc.text(place.key(1)), "text" -> Doc.text("cd"))))
    assertEquals(storage.reading(Values.read(_, place, 3)), "abcdef")
  }}

  test("a value of more chunks than a value may have is refused before its unit, unit-too-large, before the claim is judged and whatever the claim: nothing of the operation exists and no head moves; a value of exactly that many chunks is kept and read back") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 4, valueChunks = 3, windowParts = 10, candidates = 10, superseded = 4096)))
    val held = claimed(storage)
    /** A JSON text of `units` UTF-16 units in its compact form. */
    def sized(units: Int): Json = Json.fromString("x" * (units - 2))
    val (fits, beyond) = (sized(12), sized(13))
    assertEquals((fits.noSpaces.length, beyond.noSpaces.length), (12, 13))
    val before = (kept(fixture), head(storage))
    val refused = intercept[StorageFailure](storage.checkpoint(held.claim, part(held.claim, 0, 0), beyond))
    assertEquals((refused.failureClass, refused.state, refused.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("value-chunks"),
      "a value of 13 UTF-16 units is 4 chunks of 4, and one unit of this store writes a value of at most 3 chunks"))
    val gone = held.claim.copy(fence = held.claim.fence + 1)
    assertEquals(failed(storage.checkpoint(gone, part(gone, 0, 0), beyond)), (StorageFailureClass.UnitTooLarge, Some("value-chunks")))
    assertEquals(failed(storage.acceptAnnotation(held.claim, decision(held.claim, 0), 1, 0, beyond)), (StorageFailureClass.UnitTooLarge, Some("value-chunks")))
    assertEquals((kept(fixture), head(storage)), before)
    assertEquals(refusal(storage.checkpoint(gone, part(gone, 0, 0), fits)), stale)
    storage.checkpoint(held.claim, part(held.claim, 0, 0), fits)
    assertEquals(storage.checkpoint(held.claim, part(held.claim, 0, 0)), Some(fits))
    assertEquals(rows(fixture, Values.collection).map(_.getString("text").getValue), Vector("\"xxx", "xxxx", "xxx\""))
    assertEquals(head(storage), before._2 + 1)
  }}
}
