package chronicle.storage.clickhouse

import chronicle.{EpochWriter, Fixtures, MessageChain, ResumableSha256, Uploads, Wire as ChronicleWire}
import chronicle.storage.files.{BoundedBlocks, DiskImmutableBytes, OwnerIdentity, OwnerScope, WriterGeneration, WriterToken}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.util.Using

final class ClickHouseTransferExtentImportTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private final class Input(val records: Vector[Record]) extends ClickHouseTransferArchiveImportPlan.Input {
    def get(k: Key): Option[Record] = records.find(key(_) == k)
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = records.filter(r => r.kind == kind && key(r).parts.startsWith(prefix))
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = throw new NoSuchElementException(parent.toString)
  }
  private val owner = "a"
  private val path = "raw.jsonl"
  private def hash(b: Bytes): Digest = Digest.hash(b)
  private def ref(b: Bytes): ValueRef = ValueRef(b.size.toLong, hash(b))
  private def put(disk: DiskImmutableBytes, id: UUID, parts: Vector[Bytes]): Vector[Record.FileExtent] = {
    val file = FileId(ArchiveOrigin.Epoch(id), 0)
    var at = 0L
    parts.map { part =>
      val writer = UUID.randomUUID()
      val token = WriterToken(OwnerIdentity(id, OwnerScope.Writer, writer), WriterGeneration(writer), chronicle.storage.files.Shard(0))
      val p = disk.withStaging(token)(disk.put(token, BoundedBlocks(part.size.toLong, None, Iterator(part.toArray))))
      val extent = new Record.FileExtent(file, at, p.id, 0L, p.length, hash(part), disk.binding)
      at += p.length
      extent
    }
  }

  test("a multipart Files revision is imported without any wire FileBlock") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      Using.resource(directory.openExclusive(root)) { disk =>
        val id = UUID.randomUUID()
        val parts = Vector(utf8("{\"id\":"), utf8("\"next\"}\n"))
        val objects = put(disk, id, parts)
        val file = objects.head.file
        val raw = parts.flatten
        val rev = RevisionId(id, 1)
        val request = Fixtures.snapshot().copy(digest = hash(raw).hex, messages = Nil, files = Nil)
        val src = new Record.Source(id, owner, Uploads.sourceKey(request.source), 1, None, false)
        val prefix = Prefix(0, 1, raw.size.toLong, 0L, 0L, ResumableSha256().update(raw.toArray).state.toVector,
          Digest(MessageChain.initial.toVector), None)
        val row = new Record.Revision(rev, UUID.randomUUID(), file.origin, Some(hash(raw).hex),
          Value.SemanticJson(ChronicleWire.parse(EpochWriter.envelope(request))), Some(prefix), 0, 1)
        val input = new Input(Vector(src, row, Record.Origin(file.origin, id, Some(path), 0, 1), Record.File(file, ref(raw)),
          Record.RevisionFile(rev, 0, file, path, ref(raw)), Record.RecordKey(file.origin, 0, hash(utf8("next")))) ++ objects)
        val planned = ClickHouseTransferArchiveImportPlan.cut(input, src, row, None, fixture.limits)
        assert(!planned.plan.inserts.exists(_.table == ChronicleTables.Raw))
        assertEquals(RevRow.value(planned.row).segments, 2)
      }
    }
  }
}
