package chronicle.storage.mongodb

import chronicle.{ArchiveStateFixtures, UploadFixtures}
import chronicle.storage.files.{DiskByteFixture, ObjectId, RootBinding}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.file.{Files, Path, StandardOpenOption}
import java.util.UUID
import scala.util.Using

final class MongoTransferExtentImportTest extends munit.FunSuite with MongoContentFixtures {
  import MongoTransferArchiveExtents.*

  private val owner = "extent-owner"
  private def measured(name: String)(run: => Unit): Unit = {
    def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val before = load
    val started = System.nanoTime()
    try run finally println(s"fl3 $name ms=${(System.nanoTime() - started) / 1000000L} load=$before->${load}")
  }
  private def refusal(expected: Refusal)(body: => Any): Unit = {
    val got = intercept[TransferFailure](body)
    assertEquals(got.code -> got.kind, expected -> Some(Kind.FileExtent))
  }

  test("the inverse refuses an object longer than its named extent even with the correct prefix") { measured("object-length") {
    MongoFixture { fixture =>
      DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { disk =>
        val bytes = DiskByteFixture.observed(disk)
        var objects = Vector.empty[ObjectId]
        bytes.afterPrepare = p => { objects :+= p.id }
        val product = new MongoExternalContractStore(config, fixture, Limits.production, root, bytes, new ExternalFileFaults)
        product.initialize()
        val receipt = product.archive.ingest(owner, UploadFixtures.request(identity(), 0, ArchiveStateFixtures.question))
        val db = fixture.store()
        val id = RevisionId(receipt.sessionId, receipt.revision)
        val native = db.read(r => Revisions.revision(Revisions.collection.in(r).get(Revisions.key(id.session, id.revision)).get))
        val cut = RevisionCut(id, owner, native.binding, ArchiveOrigin.Epoch(UUID.randomUUID()),
          native.files.map(f => ValueRef(f.bytes, Digest.parse(f.sha256))).toVector)
        val archive = Digest.hash(utf8(fixture.db.name))
        val borrow = new RootBorrow {
          def binding: RootBinding = root
          def requireUnchanged(): Unit = disk.confirmOrdinaryRoot()
          def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = disk.read(id, offset, count)
        }
        def seen(r: ponygirls.mongodb.ReadUnit): Witness = Witness(archive, r.head, root)
        def inverse(): Vector[Record.FileExtent] = {
          val plan = prepare(db, seen, Some(borrow), Vector(cut), Budget(MongoTransferArchiveNative.production, Bounds.Production.bytes))
          plan.page(db, seen, Some(borrow), None, Bounds.Production).records
        }
        assertEquals(inverse().map(_.objectId), objects)
        Files.write(DiskByteFixture.finalPath(dir.path, objects.head), Array[Byte](1), StandardOpenOption.APPEND)
        refusal(Refusal.InvalidBytes)(inverse())
      }}
    }
  }}
}
