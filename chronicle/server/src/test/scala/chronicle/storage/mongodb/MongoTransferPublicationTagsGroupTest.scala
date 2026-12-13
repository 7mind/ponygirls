package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.concurrent.duration.*

final class MongoTransferPublicationTagsGroupTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val one = Bounds(1, Bounds.Production.bytes)
  private final class Stopped extends RuntimeException
  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(s"chronicle-mongodb tags: $name ${(System.nanoTime() - start) / 1000000} ms load=$load")
  }
  private def witness(storage: MongoStorage): ExportWitness.Target = {
    val header = chronicle.storage.transfer.Fixtures.header(Placement.Store)
    val target = TargetId(UUID.randomUUID(), "owned", Backend.MongoDB)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze), target, Placement.Store), header), Digest.hash(Vector.empty))
    ExportWitness.Target(reservation, NativeHead(target, storage.reading(_.head), utf8("group witness")))
  }

  test("the admitted whole native tag group is measured and one more row refuses whole") { timed("native group at limit") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, 1, 1, 1, "pending")
    seam.outside { case (Units.PublishSwitch, 0) => throw new Stopped }
    intercept[Stopped](storage.publishProblems(claim, rootRows(claim, outline)))
    seam.reset()
    val parent = stagedOf(storage, claim).get.generation
    val existing = outline.tagCounts.size
    val limit = MongoTransferPublicationTags.GroupRows
    val tags = Vector.tabulate(limit - existing)(i => s"retained-$i")
    val deltas = TagCounts.deltas
    storage.writing { unit =>
      TagCounts.TagWrites(deltas, parent, tags.map(_ -> -3L).toMap, Map.empty).write(unit)
    }
    val at = witness(storage)
    val before = System.nanoTime()
    val native = storage.reading(MongoTransferPublicationTags.prepareNativeDeltas(_, at, parent))
    val elapsed = (System.nanoTime() - before) / 1000000
    assertEquals(native.preparationRows, existing + tags.size)
    assertEquals(native.preparationBytes, outline.tagCounts.toVector.map((tag, count) => ContentRows.size(deltas.document(parent, tag, count))).sum +
      tags.map(tag => ContentRows.size(deltas.document(parent, tag, -3L))).sum)
    val page = storage.reading(native.page(_, at, None, one))
    val expectedTag = (outline.tagCounts.keysIterator ++ tags.iterator).min(using textOrder)
    assertEquals(page.page.records, Vector(Record.TagDelta(parent, expectedTag, outline.tagCounts.getOrElse(expectedTag, -3L))))
    println(s"chronicle-mongodb tags: ${native.preparationRows} count rows, BSON ${native.preparationBytes}, whole prefix $elapsed ms")
    storage.writing(unit => deltas.collection.in(unit).insert(deltas.document(parent, "one more", -1L)))
    val after = witness(storage)
    val error = intercept[TransferFailure](storage.reading(MongoTransferPublicationTags.prepareNativeDeltas(_, after, parent)))
    assertEquals((error.code, error.kind, error.range), (Refusal.Limit, Some(Kind.TagDelta),
      Some(rangeOf(MongoTransferPublicationTags.parentKey(Kind.TagDelta, parent)))))
  } }}
}
